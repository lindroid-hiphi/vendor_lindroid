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
        try { if (!exec.isShutdown()) exec.execute(this::listenLoop); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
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
                try { if (!exec.isShutdown()) exec.execute(() -> handleClient(c)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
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
            else if (cmd.regionMatches(true, 0, "UPSERT_CONTACT ", 0, 15)) return upsertContact(cmd.substring(15).trim());
            else if (cmd.regionMatches(true, 0, "UPSERT_EVENT ", 0, 13)) return upsertEvent(cmd.substring(13).trim());
            else if (cmd.regionMatches(true, 0, "DTMF ", 0, 5)) {
                String d = cmd.substring(5).trim();
                if (!d.isEmpty()) playDtmfChar(d.charAt(0));
                return new JSONObject().put("ok", true).toString();
            } else if (cmd.regionMatches(true, 0, "CALL_MUTE ", 0, 10) && audio != null) {
                boolean mute = "1".equals(cmd.substring(10).trim());
                audio.setMicrophoneMute(mute);
                return new JSONObject().put("ok", true).put("muted", mute).toString();
            } else if (cmd.regionMatches(true, 0, "SPEAKER ", 0, 8) && audio != null) {
                boolean spk = "1".equals(cmd.substring(8).trim());
                audio.setSpeakerphoneOn(spk);
                return new JSONObject().put("ok", true).put("speaker", spk).toString();
            } else if (cmd.regionMatches(true, 0, "GET_ALARMS", 0, 10)) return queryAlarms();
            else if (cmd.regionMatches(true, 0, "SET_ALARM ", 0, 10)) return setAlarm(cmd.substring(10).trim());
        } catch (Exception e) { return "{\"ok\":false}"; }
        return "{\"ok\":false}";
    }

    private String upsertContact(String jsonStr) throws Exception {
        JSONObject j = new JSONObject(jsonStr);
        String existingId = j.optString("id", "");
        String name = j.optString("name", "").trim();
        JSONArray phones = j.optJSONArray("phones");
        JSONArray emails = j.optJSONArray("emails");
        java.util.ArrayList<android.content.ContentProviderOperation> ops = new java.util.ArrayList<>();
        long rawId = 0;
        if (!existingId.isEmpty()) {
            try (Cursor c = ctx.getContentResolver().query(ContactsContract.RawContacts.CONTENT_URI,
                    new String[]{ContactsContract.RawContacts._ID}, ContactsContract.RawContacts.CONTACT_ID + "=?", new String[]{existingId}, null)) {
                if (c != null && c.moveToFirst()) rawId = c.getLong(0);
            }
        }
        if (rawId > 0) {
            ops.add(android.content.ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection(ContactsContract.Data.RAW_CONTACT_ID + "=? AND " + ContactsContract.Data.MIMETYPE + " IN (?,?,?)",
                            new String[]{String.valueOf(rawId), ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE}).build());
        } else {
            ops.add(android.content.ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build());
        }
        final long targetRawId = rawId;
        java.util.function.Function<String, android.content.ContentProviderOperation.Builder> ins = mime -> {
            android.content.ContentProviderOperation.Builder b = android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.MIMETYPE, mime);
            return targetRawId > 0 ? b.withValue(ContactsContract.Data.RAW_CONTACT_ID, targetRawId) : b.withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0);
        };
        if (!name.isEmpty()) ops.add(ins.apply(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name).build());
        if (phones != null) for (int i = 0; i < phones.length(); i++) {
            ops.add(ins.apply(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phones.getString(i))
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build());
        }
        if (emails != null) for (int i = 0; i < emails.length(); i++) {
            ops.add(ins.apply(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, emails.getString(i))
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_HOME).build());
        }
        android.content.ContentProviderResult[] res = ctx.getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
        if (!existingId.isEmpty() && rawId > 0) return new JSONObject().put("ok", true).put("id", existingId).toString();
        long newRawId = android.content.ContentUris.parseId(res[0].uri);
        String contactId = "";
        try (Cursor c = ctx.getContentResolver().query(ContactsContract.RawContacts.CONTENT_URI,
                new String[]{ContactsContract.RawContacts.CONTACT_ID}, ContactsContract.RawContacts._ID + "=?", new String[]{String.valueOf(newRawId)}, null)) {
            if (c != null && c.moveToFirst()) contactId = c.getString(0);
        }
        return new JSONObject().put("ok", true).put("id", contactId).toString();
    }

    private String upsertEvent(String jsonStr) throws Exception {
        JSONObject j = new JSONObject(jsonStr);
        long id = j.optLong("id", 0), calId = 1;
        try (Cursor c = ctx.getContentResolver().query(CalendarContract.Calendars.CONTENT_URI,
                new String[]{CalendarContract.Calendars._ID},
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + ">=" + CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR, null, null)) {
            if (c != null && c.moveToFirst()) calId = c.getLong(0);
        }
        android.content.ContentValues cv = new android.content.ContentValues();
        cv.put(CalendarContract.Events.CALENDAR_ID, calId);
        cv.put(CalendarContract.Events.TITLE, j.optString("title", "(No title)"));
        cv.put(CalendarContract.Events.DESCRIPTION, j.optString("description", ""));
        cv.put(CalendarContract.Events.EVENT_LOCATION, j.optString("location", ""));
        cv.put(CalendarContract.Events.DTSTART, j.getLong("begin_ms"));
        cv.put(CalendarContract.Events.DTEND, j.getLong("end_ms"));
        cv.put(CalendarContract.Events.ALL_DAY, j.optBoolean("all_day", false) ? 1 : 0);
        cv.put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().getID());
        if (id > 0 && ctx.getContentResolver().update(
                android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), cv, null, null) > 0) {
            return new JSONObject().put("ok", true).put("id", id).toString();
        }
        android.net.Uri u = ctx.getContentResolver().insert(CalendarContract.Events.CONTENT_URI, cv);
        long newId = u != null ? android.content.ContentUris.parseId(u) : 0;
        return new JSONObject().put("ok", newId > 0).put("id", newId).toString();
    }

    private String queryAlarms() throws Exception {
        JSONObject root = new JSONObject().put("event", "ALARMS");
        android.app.AlarmManager am = ctx.getSystemService(android.app.AlarmManager.class);
        android.app.AlarmManager.AlarmClockInfo next = am != null ? am.getNextAlarmClock() : null;
        root.put("next_trigger_ms", next != null ? next.getTriggerTime() : 0L);
        JSONArray arr = new JSONArray();
        try (Cursor c = ctx.getContentResolver().query(Uri.parse("content://com.android.deskclock/alarms"),
                new String[]{"_id", "hour", "minutes", "daysofweek", "enabled", "label"}, null, null, "hour ASC, minutes ASC")) {
            while (c != null && c.moveToNext()) {
                arr.put(new JSONObject().put("id", c.getLong(0)).put("hour", c.getInt(1)).put("minutes", c.getInt(2))
                        .put("days_mask", c.getInt(3)).put("enabled", c.getInt(4) == 1)
                        .put("label", c.getString(5) != null ? c.getString(5) : ""));
            }
        } catch (Exception ignored) {}
        return root.put("items", arr).toString();
    }

    private String setAlarm(String jsonStr) throws Exception {
        JSONObject j = new JSONObject(jsonStr);
        Intent i = new Intent(android.provider.AlarmClock.ACTION_SET_ALARM)
                .putExtra(android.provider.AlarmClock.EXTRA_HOUR, j.getInt("hour"))
                .putExtra(android.provider.AlarmClock.EXTRA_MINUTES, j.getInt("minutes"))
                .putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, j.optString("label", ""))
                .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
        return new JSONObject().put("ok", true).toString();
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
            String mmsSender = queryMmsSender(latest);
            JSONObject o = new JSONObject().put("event", "MMS_RECEIVED").put("id", latest)
                    .put("sender", mmsSender).put("name", lookupContact(mmsSender))
                    .put("date", System.currentTimeMillis())
                    .put("text", text.toString()).put("attachments", files);
            byte[] msg = (o.toString() + (char) 10).getBytes(StandardCharsets.UTF_8);
            for (LocalSocket c : clients) {
                try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private void playDtmfChar(char ch) {
        int tone = -1;
        switch (Character.toUpperCase(ch)) {
            case '0': tone = android.media.ToneGenerator.TONE_DTMF_0; break;
            case '1': tone = android.media.ToneGenerator.TONE_DTMF_1; break;
            case '2': tone = android.media.ToneGenerator.TONE_DTMF_2; break;
            case '3': tone = android.media.ToneGenerator.TONE_DTMF_3; break;
            case '4': tone = android.media.ToneGenerator.TONE_DTMF_4; break;
            case '5': tone = android.media.ToneGenerator.TONE_DTMF_5; break;
            case '6': tone = android.media.ToneGenerator.TONE_DTMF_6; break;
            case '7': tone = android.media.ToneGenerator.TONE_DTMF_7; break;
            case '8': tone = android.media.ToneGenerator.TONE_DTMF_8; break;
            case '9': tone = android.media.ToneGenerator.TONE_DTMF_9; break;
            case '*': tone = android.media.ToneGenerator.TONE_DTMF_S; break;
            case '#': tone = android.media.ToneGenerator.TONE_DTMF_P; break;
        }
        if (tone >= 0) {
            try {
                android.media.ToneGenerator tg = new android.media.ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80);
                tg.startTone(tone, 180);
                new Handler(Looper.getMainLooper()).postDelayed(tg::release, 250);
            } catch (Exception ignored) {}
        }
    }

    private String queryMmsSender(long mid) {
        try (Cursor c = ctx.getContentResolver().query(
                Uri.parse("content://mms/" + mid + "/addr"),
                new String[]{"address"}, "type=137", null, null)) {
            if (c != null && c.moveToFirst()) {
                String addr = c.getString(0);
                if (addr != null && !"insert-address-token".equals(addr)) return addr;
            }
        } catch (Exception ignored) {}
        return "";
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
