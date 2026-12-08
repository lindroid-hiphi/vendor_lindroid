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
    private static volatile TelephonySocketServer instance;
    private static volatile boolean suppressDialer = true;

    public static boolean isSuppressDialer(Context c) {
        if (c != null) {
            suppressDialer = c.getApplicationContext().getSharedPreferences("lindroid_prefs", Context.MODE_PRIVATE)
                    .getBoolean("suppress_dialer", suppressDialer);
        }
        return suppressDialer;
    }

    public static void setSuppressDialer(Context c, boolean enabled) {
        suppressDialer = enabled;
        if (c != null) {
            c.getApplicationContext().getSharedPreferences("lindroid_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("suppress_dialer", enabled).apply();
        }
        TelephonySocketServer inst = instance;
        if (inst != null) {
            inst.broadcastEvent("SUPPRESS_DIALER", Arrays.asList("enabled", enabled ? "1" : "0"));
        }
    }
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
            if (body.toString().trim().isEmpty()) return;
            broadcastEvent("SMS_RECEIVED", Arrays.asList("sender", sender, "name", lookupContact(sender), "body", body.toString()));
        }
    };

    private final ContentObserver mmsObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { exec.execute(() -> checkNewMms()); }
    };

    public TelephonySocketServer(Context context) {
        this.ctx = context.getApplicationContext();
        instance = this;
        isSuppressDialer(this.ctx);
        this.telecom = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
        this.telephony = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
        this.audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        new File("/data/lindroid/mnt/mms").mkdirs();
        lastMmsId = queryLatestMmsId();
        try (Cursor c = ctx.getContentResolver().query(Uri.parse("content://mms/inbox"), new String[]{"_id"}, null, null, null)) {
            while (c != null && c.moveToNext()) exportedMediaMmsIds.add(c.getLong(0));
        } catch (Exception ignored) {}
        if (telephony != null) telephony.listen(phoneListener, PhoneStateListener.LISTEN_CALL_STATE);
        ctx.registerReceiver(smsReceiver, new IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION), Context.RECEIVER_EXPORTED);
        ctx.getContentResolver().registerContentObserver(Uri.parse("content://mms-sms/"), true, mmsObserver);
        ctx.getContentResolver().registerContentObserver(Uri.parse("content://mms/"), true, mmsObserver);
        try {
            IntentFilter wapFilter = new IntentFilter(Telephony.Sms.Intents.WAP_PUSH_RECEIVED_ACTION);
            wapFilter.addDataType("application/vnd.wap.mms-message");
            ctx.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) {
                    byte[] pdu = intent.getByteArrayExtra("data");
                    exec.execute(() -> {
                        handleWapPushMms(pdu);
                        checkNewMms();
                    });
                }
            }, wapFilter, Context.RECEIVER_EXPORTED);
            ctx.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) {
                    String path = intent.getStringExtra("pdu_path");
                    String fallbackSender = intent.getStringExtra("sender");
                    if (path != null) exec.execute(() -> parseAndEmitDownloadedMmsPdu(new File(path), fallbackSender));
                }
            }, new IntentFilter("org.lindroid.ui.MMS_DOWNLOADED"), Context.RECEIVER_NOT_EXPORTED);
        } catch (Exception ignored) {}
        try {
            Runtime.getRuntime().exec(new String[]{"sh", "-c",
                "dumpsys deviceidle whitelist +com.android.messaging; " +
                "cmd appops set com.android.messaging RECEIVE_WAP_PUSH allow; " +
                "cmd appops set com.android.messaging RECEIVE_MMS allow; " +
                "cmd appops set com.android.messaging RUN_IN_BACKGROUND allow; " +
                "cmd appops set com.android.messaging RUN_ANY_IN_BACKGROUND allow; " +
                "cmd appops set com.android.messaging START_FOREGROUND allow; " +
                "am set-standby-bucket com.android.messaging active"});
        } catch (Exception ignored) {}
        try { if (!exec.isShutdown()) exec.execute(this::listenLoop); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    private void handleDialerSuppression(int state) {
        if ((state == TelephonyManager.CALL_STATE_RINGING || state == TelephonyManager.CALL_STATE_OFFHOOK)
                && suppressDialer && DisplayActivity.isForeground) {
            if (state == TelephonyManager.CALL_STATE_RINGING && audio != null && savedRingerMode < 0) {
                savedRingerMode = audio.getRingerMode();
                try { audio.setRingerMode(AudioManager.RINGER_MODE_SILENT); } catch (Exception ignored) {}
            }
            Handler h = new Handler(Looper.getMainLooper());
            for (long delay : new long[]{250L, 650L}) {
                h.postDelayed(() -> {
                    if (!suppressDialer) return;
                    Intent i = new Intent(ctx, DisplayActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    try { ctx.startActivity(i); } catch (Exception ignored) {}
                }, delay);
            }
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

    private String[] queryActiveMmsApn() {
        String mmsc = "", proxy = "", port = "80";
        try (Cursor c = ctx.getContentResolver().query(
                Uri.parse("content://telephony/carriers"),
                new String[]{"mmsc", "mmsproxy", "mmsport", "type"},
                "current=1", null, null)) {
            while (c != null && c.moveToNext()) {
                String type = c.getString(3);
                String u = c.getString(0);
                if (u != null && !u.isEmpty() && (type == null || type.contains("mms") || type.contains("*"))) {
                    mmsc = u;
                    proxy = c.getString(1) != null ? c.getString(1) : "";
                    String pt = c.getString(2);
                    port = (pt != null && !pt.isEmpty()) ? pt : "80";
                    if (type != null && type.contains("mms")) break;
                }
            }
        } catch (Exception e) { Log.w(TAG, "queryActiveMmsApn failed", e); }
        return new String[]{mmsc, proxy, port};
    }

    private String processCommand(String cmd) {
        try {
            if ("STATUS".equalsIgnoreCase(cmd)) {
                String op = telephony != null && telephony.getNetworkOperatorName() != null ? telephony.getNetworkOperatorName() : "";
                String opCode = telephony != null && telephony.getNetworkOperator() != null ? telephony.getNetworkOperator() : "";
                String simOp = telephony != null && telephony.getSimOperatorName() != null ? telephony.getSimOperatorName() : op;
                String simCode = telephony != null && telephony.getSimOperator() != null ? telephony.getSimOperator() : opCode;
                String ownNum = "";
                try { if (telephony != null && telephony.getLine1Number() != null) ownNum = telephony.getLine1Number(); } catch (Exception ignored) {}
                int simState = telephony != null ? telephony.getSimState() : TelephonyManager.SIM_STATE_UNKNOWN;
                return new JSONObject().put("event", "STATUS").put("state", lastCallState)
                        .put("number", lastCallNumber).put("operator", op).put("operatorCode", opCode)
                        .put("simOperator", simOp).put("simOperatorCode", simCode)
                        .put("ownNumber", ownNum).put("simReady", simState == TelephonyManager.SIM_STATE_READY)
                        .put("mmsc", queryActiveMmsApn()[0]).put("mmsProxy", queryActiveMmsApn()[1])
                        .put("mmsPort", queryActiveMmsApn()[2])
                        .put("suppressDialer", suppressDialer).toString();
            } else if (cmd.regionMatches(true, 0, "SUPPRESS_DIALER ", 0, 16)) {
                boolean en = !"0".equals(cmd.substring(16).trim());
                setSuppressDialer(ctx, en);
                return new JSONObject().put("event", "SUPPRESS_DIALER").put("enabled", en).toString();
            } else if (cmd.regionMatches(true, 0, "DIAL ", 0, 5) && telecom != null) {
                telecom.placeCall(Uri.fromParts("tel", cmd.substring(5).trim(), null), new Bundle());
                if (suppressDialer && DisplayActivity.isForeground) {
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        Intent i = new Intent(ctx, DisplayActivity.class);
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        try { ctx.startActivity(i); } catch (Exception ignored) {}
                    }, 450);
                }
                return new JSONObject().put("ok", true).toString();
            } else if ("ANSWER".equalsIgnoreCase(cmd) && telecom != null) {
                telecom.acceptRingingCall();
                return new JSONObject().put("ok", true).toString();
            } else if ("HANGUP".equalsIgnoreCase(cmd) || "REJECT".equalsIgnoreCase(cmd)) {
                boolean ended = false;
                if (telecom != null) {
                    try { ended = telecom.endCall(); } catch (Exception ignored) {}
                }
                if (!ended) {
                    try { Runtime.getRuntime().exec(new String[]{"input", "keyevent", "6"}); } catch (Exception ignored) {}
                }
                return new JSONObject().put("ok", true).toString();
            } else if (cmd.regionMatches(true, 0, "SMS ", 0, 4)) {
                String rest = cmd.substring(4).trim();
                int sp = rest.indexOf(' ');
                if (sp > 0) {
                    SmsManager sm = ctx.getSystemService(SmsManager.class);
                    if (sm == null) sm = SmsManager.getDefault();
                    sm.sendMultipartTextMessage(rest.substring(0, sp).trim(), null, sm.divideMessage(rest.substring(sp + 1)), null, null);
                    return new JSONObject().put("ok", true).toString();
                }
            } else if (cmd.regionMatches(true, 0, "MMS_PDU ", 0, 8)) {
                byte[] pdu = android.util.Base64.decode(cmd.substring(8).trim(), android.util.Base64.DEFAULT);
                new File("/data/lindroid/mnt/mms").mkdirs();
                File pduFile = new File("/data/lindroid/mnt/mms/outgoing_" + System.currentTimeMillis() + ".pdu");
                try (FileOutputStream fos = new FileOutputStream(pduFile)) { fos.write(pdu); }
                Uri contentUri = Uri.parse("content://org.lindroid.ui.mmsprovider/" + pduFile.getName());
                android.app.PendingIntent sentPi = android.app.PendingIntent.getBroadcast(
                        ctx, (int) (System.currentTimeMillis() & 0xffff),
                        new Intent("org.lindroid.ui.MMS_SENT"),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
                SmsManager sm = ctx.getSystemService(SmsManager.class);
                if (sm == null) sm = SmsManager.getDefault();
                Log.i(TAG, "Sending MMS PDU len=" + pdu.length + " uri=" + contentUri);
                sm.sendMultimediaMessage(ctx, contentUri, null, null, sentPi);
                return new JSONObject().put("ok", true).toString();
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
        } catch (Exception e) { Log.e(TAG, "Command failed", e); return "{\"ok\":false,\"error\":\"" + String.valueOf(e).replace("\"", "'") + "\"}"; }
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

    private final java.util.Set<Long> exportedMediaMmsIds = new java.util.HashSet<>();


    private final java.util.Set<String> seenContentLocations = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private String parseMmsFrom(byte[] data, int limit) {
        for (int i = 0; i < Math.min(data.length, limit) - 4; i++) {
            if ((data[i] & 0xFF) == 0x89) {
                int vlen = data[i + 1] & 0xFF;
                if (vlen > 2 && i + 2 + vlen <= data.length && (data[i + 2] & 0xFF) == 0x80) {
                    int end = i + 3;
                    while (end < i + 2 + vlen && data[end] != 0) end++;
                    String raw = new String(data, i + 3, end - (i + 3), StandardCharsets.ISO_8859_1);
                    int slash = raw.indexOf('/');
                    return slash > 0 ? raw.substring(0, slash) : raw;
                }
            }
        }
        return "";
    }

    private void handleWapPushMms(byte[] pdu) {
        Log.i(TAG, "WAP_PUSH received len=" + (pdu != null ? pdu.length : -1));
        if (pdu == null || pdu.length < 8) return;
        try {
            String loc = null;
            try {
                Class<?> parserCls = Class.forName("com.google.android.mms.pdu.PduParser");
                Object parser = parserCls.getConstructor(byte[].class, boolean.class).newInstance(pdu, false);
                Object genPdu = parserCls.getMethod("parse").invoke(parser);
                if (genPdu != null) {
                    byte[] cl = (byte[]) genPdu.getClass().getMethod("getContentLocation").invoke(genPdu);
                    if (cl != null && cl.length > 0) loc = new String(cl, StandardCharsets.ISO_8859_1).trim();
                }
            } catch (Throwable ignored) {}
            if (loc == null || loc.isEmpty()) {
                String rawAscii = new String(pdu, StandardCharsets.ISO_8859_1);
                int hIdx = rawAscii.indexOf("http://");
                if (hIdx < 0) hIdx = rawAscii.indexOf("https://");
                if (hIdx >= 0) {
                    int end = hIdx;
                    while (end < pdu.length && pdu[end] != 0 && (pdu[end] & 0xFF) >= 0x21 && (pdu[end] & 0xFF) <= 0x7E) end++;
                    loc = rawAscii.substring(hIdx, end);
                    if (loc.endsWith("=") && end < pdu.length) {
                        int start2 = end;
                        while (start2 < pdu.length && ((pdu[start2] & 0xFF) < 0x21 || (pdu[start2] & 0xFF) > 0x7E)) start2++;
                        int end2 = start2;
                        while (end2 < pdu.length && (pdu[end2] & 0xFF) >= 0x21 && (pdu[end2] & 0xFF) <= 0x7E) end2++;
                        if (end2 > start2) loc += rawAscii.substring(start2, end2);
                    }
                }
            }
            if (loc == null) {
                StringBuilder hex = new StringBuilder();
                for (byte b : pdu) hex.append(String.format("%02x", b));
                Log.i(TAG, "WAP_PUSH loc=null hex=" + hex);
                return;
            }
            SmsManager sm = ctx.getSystemService(SmsManager.class);
            if (sm == null) sm = SmsManager.getDefault();
            android.os.Bundle cfg = null;
            try { cfg = sm.getCarrierConfigValues(); } catch (Throwable ignored) {}
            if (loc.endsWith("message-id=")) {
                for (int i = 0; i < pdu.length - 4; i++) {
                    if ((pdu[i] & 0xFF) == 0x98) {
                        int end = i + 1;
                        while (end < pdu.length && pdu[end] != 0) end++;
                        String tid = new String(pdu, i + 1, end - (i + 1), StandardCharsets.ISO_8859_1).trim();
                        if (!tid.isEmpty()) {
                            if (cfg == null || !cfg.getBoolean("appendTransactionId", false)) {
                                loc = loc + tid;
                            }
                            break;
                        }
                    }
                }
            }
            if (!seenContentLocations.add(String.valueOf(java.util.Arrays.hashCode(pdu)))) {
                Log.i(TAG, "WAP_PUSH duplicate loc=" + loc);
                return;
            }
            new File("/data/lindroid/mnt/mms").mkdirs();
            File outPdu = new File("/data/lindroid/mnt/mms/incoming_" + System.currentTimeMillis() + ".pdu");
            Uri contentUri = Uri.parse("content://org.lindroid.ui.mmsprovider/" + outPdu.getName());
            Intent cbIntent = new Intent("org.lindroid.ui.MMS_DOWNLOADED").setPackage(ctx.getPackageName())
                    .putExtra("pdu_path", outPdu.getAbsolutePath()).putExtra("sender", parseMmsFrom(pdu, pdu.length));
            android.app.PendingIntent dlPi = android.app.PendingIntent.getBroadcast(
                    ctx, (int) (System.currentTimeMillis() & 0xffff), cbIntent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_MUTABLE);
            Log.i(TAG, "Downloading incoming MMS from " + loc + " -> " + outPdu.getName());
            sm.downloadMultimediaMessage(ctx, loc, contentUri, cfg, dlPi);
        } catch (Exception e) { Log.w(TAG, "handleWapPushMms err", e); }
    }

    private String mimeToExt(String ct) {
        if (ct == null) return "bin";
        String m = ct.split(";")[0].trim().toLowerCase(java.util.Locale.US);
        switch (m) {
            case "image/jpeg": case "image/jpg": return "jpg";
            case "image/png": return "png";
            case "image/gif": return "gif";
            case "image/webp": return "webp";
            case "image/heic": return "heic";
            case "image/heif": return "heif";
            case "video/mp4": return "mp4";
            case "video/3gpp": return "3gp";
            case "video/3gpp2": return "3g2";
            case "video/webm": return "webm";
            case "audio/amr": return "amr";
            case "audio/amr-wb": return "awb";
            case "audio/mpeg": case "audio/mp3": return "mp3";
            case "audio/mp4": case "audio/aac": case "audio/m4a": return "m4a";
            case "audio/ogg": case "application/ogg": return "ogg";
            case "audio/wav": case "audio/x-wav": return "wav";
            case "text/x-vcard": case "text/vcard": return "vcf";
            case "text/calendar": return "ics";
            case "application/pdf": return "pdf";
            default:
                int slash = m.indexOf('/');
                return slash > 0 ? m.substring(slash + 1).replaceAll("[^a-z0-9]", "") : "bin";
        }
    }

    private void saveMmsPart(String ct, byte[] partData, StringBuilder text, JSONArray files, long ts, int idx) {
        if (partData == null || partData.length == 0) return;
        String m = ct != null ? ct.split(";")[0].trim().toLowerCase(java.util.Locale.US) : "";
        if (m.contains("smil")) return;
        if ("text/plain".equals(m)) {
            String s = new String(partData, StandardCharsets.UTF_8).trim();
            if (!s.isEmpty()) {
                if (text.length() > 0) text.append("\n");
                text.append(s);
            }
            return;
        }
        String ext = mimeToExt(m);
        if (ext.isEmpty()) ext = "bin";
        File out = new File("/data/lindroid/mnt/mms/dl_" + ts + "_" + idx + "." + ext);
        try (FileOutputStream fos = new FileOutputStream(out)) { fos.write(partData); }
        catch (Exception ignored) { return; }
        if (out.exists() && out.length() > 0) {
            out.setReadable(true, false);
            files.put("/lindroid/mms/" + out.getName());
        }
    }

    private int[] readUintvar(byte[] d, int off) {
        int val = 0, i = off;
        while (i < d.length) {
            int b = d[i++] & 0xFF;
            val = (val << 7) | (b & 0x7F);
            if ((b & 0x80) == 0) break;
        }
        return new int[]{val, i};
    }

    private String decodeWspContentType(byte[] d, int off, int end) {
        if (off >= end) return "application/octet-stream";
        String[] wk = {"*/*","text/*","text/html","text/plain","text/x-hdml","text/x-ttml","text/x-vCalendar","text/x-vCard",
            "text/vnd.wap.wml","text/vnd.wap.wmlscript","text/vnd.wap.wta-event","multipart/*","multipart/mixed",
            "multipart/form-data","multipart/byterantes","multipart/alternative","application/*","application/java-vm",
            "application/x-www-form-urlencoded","application/x-hdmlc","application/vnd.wap.wmlc","application/vnd.wap.wmlscriptc",
            "application/vnd.wap.wta-eventc","application/vnd.wap.uaprof","application/vnd.wap.wtls-ca-certificate",
            "application/vnd.wap.wtls-user-certificate","application/x-x509-ca-cert","application/x-x509-user-cert",
            "image/*","image/gif","image/jpeg","image/tiff","image/png","image/vnd.wap.wbmp","application/vnd.wap.multipart.*",
            "application/vnd.wap.multipart.mixed","application/vnd.wap.multipart.form-data","application/vnd.wap.multipart.byteranges",
            "application/vnd.wap.multipart.alternative","application/xml","text/xml","application/vnd.wap.wbxml",
            "application/x-x968-cross-cert","application/x-x968-ca-cert","application/x-x968-user-cert","text/vnd.wap.si",
            "application/vnd.wap.sic","text/vnd.wap.sl","application/vnd.wap.slc","text/vnd.wap.co","application/vnd.wap.coc",
            "application/vnd.wap.multipart.related","application/vnd.wap.sia","text/vnd.wap.connectivity-xml",
            "application/vnd.wap.connectivity-wbxml","application/pkcs7-mime","application/vnd.wap.hashed-certificate",
            "application/vnd.wap.signed-certificate","application/vnd.wap.cert-response","application/xhtml+xml",
            "application/wml+xml","text/css","application/vnd.wap.mms-message","application/vnd.wap.rollover-certificate",
            "application/vnd.wap.locc+wbxml","application/vnd.wap.loc+xml","application/vnd.syncml.dm+wbxml",
            "application/vnd.syncml.dm+xml","application/vnd.syncml.notification","application/vnd.wap.xhtml+xml",
            "application/vnd.wv.csp.cir","application/vnd.oma.dd+xml","application/vnd.oma.drm.message",
            "application/vnd.oma.drm.content","application/vnd.oma.drm.rights+xml","application/vnd.oma.drm.rights+wbxml"};
        int first = d[off] & 0xFF;
        if (first <= 31) {
            off = (first == 31) ? readUintvar(d, off + 1)[1] : (off + 1);
            if (off >= end) return "application/octet-stream";
            first = d[off] & 0xFF;
        }
        if ((first & 0x80) != 0) {
            int code = first & 0x7F;
            return code < wk.length ? wk[code] : "application/octet-stream";
        }
        int sEnd = off;
        while (sEnd < end && d[sEnd] != 0) sEnd++;
        return new String(d, off, sEnd - off, StandardCharsets.ISO_8859_1).trim();
    }

    private void parseAndEmitDownloadedMmsPdu(File pduFile, String fallbackSender) {
        try {
            if (!pduFile.exists() || pduFile.length() < 16) return;
            byte[] data = java.nio.file.Files.readAllBytes(pduFile.toPath());
            String parsed = parseMmsFrom(data, 512);
            String sender = !parsed.isEmpty() ? parsed : (fallbackSender != null ? fallbackSender : "");
            JSONArray files = new JSONArray();
            StringBuilder text = new StringBuilder();
            long ts = System.currentTimeMillis();
            int idx = 0;

            try {
                Class<?> parserCls = Class.forName("com.google.android.mms.pdu.PduParser");
                Object parser = parserCls.getConstructor(byte[].class, boolean.class).newInstance(data, false);
                Object genPdu = parserCls.getMethod("parse").invoke(parser);
                if (genPdu != null) {
                    Object body = genPdu.getClass().getMethod("getBody").invoke(genPdu);
                    if (body != null) {
                        int n = (Integer) body.getClass().getMethod("getPartsNum").invoke(body);
                        for (int i = 0; i < n; i++) {
                            Object part = body.getClass().getMethod("getPart", int.class).invoke(body, i);
                            byte[] ctB = (byte[]) part.getClass().getMethod("getContentType").invoke(part);
                            byte[] pB = (byte[]) part.getClass().getMethod("getData").invoke(part);
                            String ct = ctB != null ? new String(ctB, StandardCharsets.ISO_8859_1) : "application/octet-stream";
                            saveMmsPart(ct, pB, text, files, ts, idx++);
                        }
                    }
                }
            } catch (Throwable ignored) {}

            if (files.length() == 0 && text.length() == 0) {
                // Binary WSP multipart fallback: locate Content-Type (0x84) near end of MMS headers
                int bodyOff = -1;
                for (int i = 2; i < Math.min(data.length - 4, 1024); i++) {
                    if ((data[i] & 0xFF) == 0x84) {
                        int v = data[i + 1] & 0xFF;
                        if (v <= 31) {
                            int[] u = (v == 31) ? readUintvar(data, i + 2) : new int[]{v, i + 2};
                            int nxt = u[1], vlen = u[0];
                            if (nxt < data.length) {
                                int ctCode = data[nxt] & 0xFF;
                                if (ctCode == 0xB3 || ctCode == 0xA3 || ctCode == 0xA2 || ctCode == 0xA6) {
                                    bodyOff = nxt + vlen;
                                    break;
                                }
                            }
                        } else if (v == 0xB3 || v == 0xA3 || v == 0xA2 || v == 0xA6) {
                            bodyOff = i + 2;
                            break;
                        }
                    }
                }
                if (bodyOff > 0) {
                    int[] cnt = readUintvar(data, bodyOff);
                    int pCount = cnt[0], pos = cnt[1];
                    for (int p = 0; p < pCount && pos < data.length; p++) {
                        int[] hLen = readUintvar(data, pos);
                        int[] dLen = readUintvar(data, hLen[1]);
                        int hStart = dLen[1], hEnd = hStart + hLen[0], dEnd = hEnd + dLen[0];
                        if (dEnd > data.length) break;
                        String ct = decodeWspContentType(data, hStart, hEnd);
                        byte[] slice = java.util.Arrays.copyOfRange(data, hEnd, dEnd);
                        saveMmsPart(ct, slice, text, files, ts, idx++);
                        pos = dEnd;
                    }
                }
            }

            if (files.length() == 0 && text.length() == 0) return;
            JSONObject o = new JSONObject().put("event", "MMS_RECEIVED").put("id", ts)
                    .put("sender", sender).put("name", lookupContact(sender))
                    .put("date", ts).put("text", text.toString()).put("attachments", files)
                    .put("pduBase64", android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP));
            byte[] msg = (o.toString() + (char) 10).getBytes(StandardCharsets.UTF_8);
            for (LocalSocket c : clients) {
                try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); } catch (Exception ignored) {}
            }
            Log.i(TAG, "Emitted background downloaded MMS sender=" + sender + " files=" + files.length() + " textLen=" + text.length());
            pduFile.delete();
        } catch (Exception e) { Log.w(TAG, "parseAndEmitDownloadedMmsPdu err", e); }
    }

    private synchronized void checkNewMms() {
        java.util.List<Long> pendingIds = new java.util.ArrayList<>();
        try (Cursor c = ctx.getContentResolver().query(Uri.parse("content://mms/inbox"), new String[]{"_id"}, null, null, "_id ASC")) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                if (!exportedMediaMmsIds.contains(id)) pendingIds.add(id);
            }
        } catch (Exception ignored) {}
        for (long latest : pendingIds) {
        try {
            StringBuilder text = new StringBuilder();
            JSONArray files = new JSONArray();
            for (int attempt = 0; attempt < 40; attempt++) {
                if (attempt > 0) Thread.sleep(500);
                text.setLength(0);
                files = new JSONArray();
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
                            } catch (Exception ignored) {}
                            if (out.exists() && out.length() > 0) {
                                out.setReadable(true, false);
                                files.put("/lindroid/mms/" + out.getName());
                            }
                        }
                    }
                }
                if (files.length() > 0) break;
            }
            if (text.length() == 0 && files.length() == 0) continue;
            if (files.length() == 0 && latest <= lastMmsId) continue;
            lastMmsId = Math.max(lastMmsId, latest);
            if (files.length() > 0) exportedMediaMmsIds.add(latest);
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
