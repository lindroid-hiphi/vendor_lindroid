package org.lindroid.ui;

import android.annotation.SuppressLint;
import android.content.*;
import android.database.*;
import android.media.AudioManager;
import android.net.*;
import android.os.*;
import android.provider.*;
import android.system.*;
import android.telecom.TelecomManager;
import android.telephony.*;
import android.util.Log;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

@SuppressLint("MissingPermission")
public class TelephonySocketServer {
    private static final String TAG = "TelephonySocketServer";
    private static final int BUF_LEN = 4096;
    private final Context ctx;
    private final TelecomManager telecom;
    private final TelephonyManager telephony;
    private final AudioManager audio;
    private final ExecutorService exec = Executors.newCachedThreadPool();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private LocalServerSocket serverSocket;
    private volatile boolean running = false;
    private volatile boolean suppressDialer = true;
    private volatile int savedRingerMode = -1;
    private volatile String lastCallState = "IDLE";
    private volatile String lastCallNumber = "";
    private volatile long lastMmsId = 0;

    private final PhoneStateListener phoneListener = new PhoneStateListener() {
        @Override public void onCallStateChanged(int state, String incomingNumber) {
            String st = state == TelephonyManager.CALL_STATE_RINGING ? "RINGING" :
                        (state == TelephonyManager.CALL_STATE_OFFHOOK ? "OFFHOOK" : "IDLE");
            if (incomingNumber != null && !incomingNumber.isEmpty()) lastCallNumber = incomingNumber;
            lastCallState = st;
            handleDialerSuppression(state);
            broadcastEvent("CALL_STATE", Arrays.asList("state", st, "number", lastCallNumber, "name", lookupContact(lastCallNumber)));
        }
    };

    private final BroadcastReceiver smsReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            SmsMessage[] msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent);
            if (msgs == null || msgs.length == 0) return;
            String sender = "";
            StringBuilder body = new StringBuilder();
            for (SmsMessage m : msgs) {
                if (sender.isEmpty() && m.getOriginatingAddress() != null) sender = m.getOriginatingAddress();
                if (m.getMessageBody() != null) body.append(m.getMessageBody());
            }
            broadcastEvent("SMS_RECEIVED", Arrays.asList("sender", sender, "name", lookupContact(sender), "body", body.toString()));
        }
    };

    private final ContentObserver mmsObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { exec.execute(() -> checkNewMms()); }
    };

    public TelephonySocketServer(Context context) {
        this.ctx = context.getApplicationContext();
        this.telecom = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
        this.telephony = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
        this.audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        new File("/data/lindroid/mnt/mms").mkdirs();
        lastMmsId = queryLatestMmsId();
        if (telephony != null) telephony.listen(phoneListener, PhoneStateListener.LISTEN_CALL_STATE);
        ctx.registerReceiver(smsReceiver, new IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION), Context.RECEIVER_EXPORTED);
        ctx.getContentResolver().registerContentObserver(Uri.parse("content://mms-sms/"), true, mmsObserver);
        exec.execute(this::listenLoop);
    }

    private void handleDialerSuppression(int state) {
        if (state == TelephonyManager.CALL_STATE_RINGING && suppressDialer && ContainerManager.isAtLeastOneRunning() != null) {
            if (audio != null && savedRingerMode < 0) {
                savedRingerMode = audio.getRingerMode();
                try { audio.setRingerMode(AudioManager.RINGER_MODE_SILENT); } catch (Exception ignored) {}
            }
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                Intent i = new Intent(ctx, DisplayActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                try { ctx.startActivity(i); } catch (Exception ignored) {}
            }, 350);
        } else if (state == TelephonyManager.CALL_STATE_IDLE && savedRingerMode >= 0 && audio != null) {
            try { audio.setRingerMode(savedRingerMode); } catch (Exception ignored) {}
            savedRingerMode = -1;
        }
    }

    private String lookupContact(String num) {
        if (num == null || num.isEmpty()) return "";
        try (Cursor c = ctx.getContentResolver().query(
                Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num)),
                new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return "";
    }

    private void listenLoop() {
        try {
            File f = new File(Constants.TELEPHONY_SOCKET_PATH);
            if (f.exists()) f.delete();
            FileDescriptor fd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
            Os.bind(fd, Constants.createUnixSocketAddressObj(Constants.TELEPHONY_SOCKET_PATH));
            Os.chmod(Constants.TELEPHONY_SOCKET_PATH, 0666);
            Os.listen(fd, 8);
            serverSocket = new LocalServerSocket(fd);
            running = true;
            while (running) {
                LocalSocket c = serverSocket.accept();
                clients.add(c);
                exec.execute(() -> handleClient(c));
            }
        } catch (Exception e) { if (running) Log.e(TAG, "Telephony server error", e); }
    }

    private void broadcastEvent(String ev, List<String> kv) {
        try {
            JSONObject o = new JSONObject().put("event", ev).put("suppressDialer", suppressDialer);
            for (int i = 0; i + 1 < kv.size(); i += 2) o.put(kv.get(i), kv.get(i + 1));
            byte[] msg = (o.toString() + (char) 10).getBytes(StandardCharsets.UTF_8);
            for (LocalSocket c : clients) {
                try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); }
                catch (IOException e) { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
            }
        } catch (Exception ignored) {}
    }

    private void handleClient(LocalSocket c) {
        try {
            OutputStream os = c.getOutputStream();
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                String cmd = line.trim();
                if (cmd.isEmpty()) continue;
                String resp = processCommand(cmd);
                if (resp != null) { os.write((resp + (char) 10).getBytes(StandardCharsets.UTF_8)); os.flush(); }
            }
        } catch (Exception ignored) {} finally { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
    }

    private String processCommand(String cmd) {
        try {
            if ("STATUS".equalsIgnoreCase(cmd)) {
                String op = telephony != null ? telephony.getNetworkOperatorName() : "";
                return new JSONObject().put("event", "STATUS").put("state", lastCallState)
                        .put("number", lastCallNumber).put("operator", op).put("suppressDialer", suppressDialer).toString();
            } else if (cmd.regionMatches(true, 0, "SUPPRESS_DIALER ", 0, 16)) {
                suppressDialer = !"0".equals(cmd.substring(16).trim());
                return new JSONObject().put("event", "SUPPRESS_DIALER").put("enabled", suppressDialer).toString();
            } else if (cmd.regionMatches(true, 0, "DIAL ", 0, 5) && telecom != null) {
                telecom.placeCall(Uri.fromParts("tel", cmd.substring(5).trim(), null), new Bundle());
                return new JSONObject().put("ok", true).toString();
            } else if ("ANSWER".equalsIgnoreCase(cmd) && telecom != null) {
                telecom.acceptRingingCall();
                return new JSONObject().put("ok", true).toString();
            } else if (("HANGUP".equalsIgnoreCase(cmd) || "REJECT".equalsIgnoreCase(cmd)) && telecom != null) {
                telecom.endCall();
                return new JSONObject().put("ok", true).toString();
            } else if (cmd.regionMatches(true, 0, "SMS ", 0, 4)) {
                String rest = cmd.substring(4).trim();
                int sp = rest.indexOf(' ');
                if (sp > 0) {
                    SmsManager sm = ctx.getSystemService(SmsManager.class);
                    sm.sendMultipartTextMessage(rest.substring(0, sp).trim(), null, sm.divideMessage(rest.substring(sp + 1)), null, null);
                    return new JSONObject().put("ok", true).toString();
                }
            } else if (cmd.regionMatches(true, 0, "GET_CALLS", 0, 9)) return queryCallLog(25);
            else if (cmd.regionMatches(true, 0, "GET_SMS", 0, 7)) return querySmsLog(25);
            else if (cmd.regionMatches(true, 0, "GET_CONTACTS", 0, 12)) return queryContacts();
            else if (cmd.regionMatches(true, 0, "GET_CALENDAR", 0, 12)) return queryCalendar();
        } catch (Exception e) { return "{\"ok\":false}"; }
        return "{\"ok\":false}";
    }

    private String queryCalendar() throws Exception {
        long now = System.currentTimeMillis();
        long startMs = now - 30L * 86400_000L;
        long endMs = now + 365L * 86400_000L;
        android.net.Uri.Builder ub = CalendarContract.Instances.CONTENT_URI.buildUpon();
        android.content.ContentUris.appendId(ub, startMs);
        android.content.ContentUris.appendId(ub, endMs);
        JSONArray arr = new JSONArray();
        try (Cursor c = ctx.getContentResolver().query(
                ub.build(),
                new String[]{
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.DESCRIPTION,
                    CalendarContract.Instances.EVENT_LOCATION,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY
                },
                CalendarContract.Instances.VISIBLE + " = 1",
                null,
                CalendarContract.Instances.BEGIN + " ASC")) {
            while (c != null && c.moveToNext() && arr.length() < 500) {
                arr.put(new JSONObject()
                        .put("id", c.getLong(0))
                        .put("title", c.getString(1) != null ? c.getString(1) : "")
                        .put("description", c.getString(2) != null ? c.getString(2) : "")
                        .put("location", c.getString(3) != null ? c.getString(3) : "")
                        .put("begin_ms", c.getLong(4))
                        .put("end_ms", c.getLong(5))
                        .put("all_day", c.getInt(6) == 1));
            }
        }
        return new JSONObject().put("event", "CALENDAR").put("items", arr).toString();
    }

    private String queryContacts() throws Exception {
        java.util.Map<String, JSONObject> map = new java.util.LinkedHashMap<>();
        try (Cursor c = ctx.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                },
                null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")) {
            while (c != null && c.moveToNext()) {
                String id = c.getString(0) != null ? c.getString(0) : "";
                String name = c.getString(1) != null ? c.getString(1) : "";
                String num = c.getString(2) != null ? c.getString(2) : "";
                JSONObject item = map.get(id);
                if (item == null) {
                    item = new JSONObject().put("id", id).put("name", name)
                            .put("phones", new JSONArray()).put("emails", new JSONArray());
                    map.put(id, item);
                }
                if (!num.isEmpty()) item.getJSONArray("phones").put(num);
            }
        }
        try (Cursor c = ctx.getContentResolver().query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                new String[]{
                    ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Email.ADDRESS
                },
                null, null, null)) {
            while (c != null && c.moveToNext()) {
                String id = c.getString(0) != null ? c.getString(0) : "";
                String name = c.getString(1) != null ? c.getString(1) : "";
                String email = c.getString(2) != null ? c.getString(2) : "";
                JSONObject item = map.get(id);
                if (item == null) {
                    item = new JSONObject().put("id", id).put("name", name)
                            .put("phones", new JSONArray()).put("emails", new JSONArray());
                    map.put(id, item);
                }
                if (!email.isEmpty()) item.getJSONArray("emails").put(email);
            }
        }
        JSONArray arr = new JSONArray();
        for (JSONObject obj : map.values()) arr.put(obj);
        return new JSONObject().put("event", "CONTACTS").put("items", arr).toString();
    }

    private String queryCallLog(int limit) throws Exception {
        JSONArray arr = new JSONArray();
        try (Cursor c = ctx.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                new String[]{CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION},
                null, null, CallLog.Calls.DATE + " DESC")) {
            while (c != null && c.moveToNext() && arr.length() < limit) {
                arr.put(new JSONObject().put("number", c.getString(0)).put("name", c.getString(1) != null ? c.getString(1) : "")
                        .put("type", c.getInt(2)).put("date", c.getLong(3)).put("duration", c.getLong(4)));
            }
        }
        return new JSONObject().put("event", "CALL_LOG").put("items", arr).toString();
    }

    private String querySmsLog(int limit) throws Exception {
        JSONArray arr = new JSONArray();
        try (Cursor c = ctx.getContentResolver().query(Telephony.Sms.CONTENT_URI,
                new String[]{Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.TYPE, Telephony.Sms.DATE},
                null, null, Telephony.Sms.DATE + " DESC")) {
            while (c != null && c.moveToNext() && arr.length() < limit) {
                String addr = c.getString(0) != null ? c.getString(0) : "";
                arr.put(new JSONObject().put("number", addr).put("name", lookupContact(addr))
                        .put("body", c.getString(1)).put("type", c.getInt(2)).put("date", c.getLong(3)));
            }
        }
        return new JSONObject().put("event", "SMS_LOG").put("items", arr).toString();
    }

    private long queryLatestMmsId() {
        try (Cursor c = ctx.getContentResolver().query(Uri.parse("content://mms/inbox"), new String[]{"_id"}, null, null, "_id DESC")) {
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (Exception ignored) {}
        return 0;
    }

    private void checkNewMms() {
        long latest = queryLatestMmsId();
        if (latest <= lastMmsId) return;
        lastMmsId = latest;
        try {
            StringBuilder text = new StringBuilder();
            JSONArray files = new JSONArray();
            try (Cursor p = ctx.getContentResolver().query(Uri.parse("content://mms/part"),
                    new String[]{"_id", "ct", "text"}, "mid=" + latest, null, null)) {
                while (p != null && p.moveToNext()) {
                    long pid = p.getLong(0);
                    String ct = p.getString(1);
                    if ("text/plain".equals(ct) && p.getString(2) != null) text.append(p.getString(2));
                    else if (ct != null && !ct.contains("smil")) {
                        String ext = ct.contains("/") ? ct.substring(ct.indexOf('/') + 1) : "bin";
                        File out = new File("/data/lindroid/mnt/mms/" + latest + "_" + pid + "." + ext);
                        try (InputStream is = ctx.getContentResolver().openInputStream(Uri.parse("content://mms/part/" + pid));
                             FileOutputStream fos = new FileOutputStream(out)) {
                            byte[] buf = new byte[BUF_LEN]; int n;
                            while (is != null && (n = is.read(buf)) > 0) fos.write(buf, 0, n);
                            files.put("/lindroid/mms/" + out.getName());
                        } catch (Exception ignored) {}
                    }
                }
            }
            JSONObject o = new JSONObject().put("event", "MMS_RECEIVED").put("id", latest)
                    .put("text", text.toString()).put("attachments", files);
            byte[] msg = (o.toString() + (char) 10).getBytes(StandardCharsets.UTF_8);
            for (LocalSocket c : clients) {
                try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    public void stopServer() {
        running = false;
        try { if (telephony != null) telephony.listen(phoneListener, PhoneStateListener.LISTEN_NONE); } catch (Exception ignored) {}
        try { ctx.unregisterReceiver(smsReceiver); } catch (Exception ignored) {}
        try { ctx.getContentResolver().unregisterContentObserver(mmsObserver); } catch (Exception ignored) {}
        for (LocalSocket c : clients) { try { c.close(); } catch (IOException ignored) {} }
        clients.clear();
        exec.shutdownNow();
        if (serverSocket != null) { try { serverSocket.close(); } catch (IOException ignored) {} }
    }
}
