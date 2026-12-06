package org.lindroid.ui;

import android.app.Activity;
import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.IsoDep;
import android.nfc.tech.Ndef;
import android.system.Os;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

public class NfcSocketServer {
    private static final String TAG = "NfcSocketServer";
    private static final AtomicReference<Tag> cachedTag = new AtomicReference<>(null);

    private final Context appContext;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;

    public NfcSocketServer(Context context) {
        this.appContext = context.getApplicationContext();
        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.NFC_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "Failed to delete old NFC socket");
                }
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.NFC_SOCKET_PATH));
                Os.chmod(Constants.NFC_SOCKET_PATH, 0666);
                Os.listen(socketFd, 8);

                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                Log.i(TAG, "NFC server started at " + Constants.NFC_SOCKET_PATH);

                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    try { if (isRunning && !clientExecutor.isShutdown()) clientExecutor.execute(() -> handleClient(client)); else client.close(); } catch (Exception ignored) { try { client.close(); } catch (IOException ignored2) {} }
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) Log.e(TAG, "NFC socket server error", e);
            }
        });
    }

    public static void onTagDiscovered(Tag tag) {
        cachedTag.set(tag);
    }

    public static void bindReaderMode(Activity activity, boolean enable) {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(activity);
        if (adapter == null) return;
        if (enable) {
            int flags = NfcAdapter.FLAG_READER_NFC_A
                    | NfcAdapter.FLAG_READER_NFC_B
                    | NfcAdapter.FLAG_READER_NFC_F
                    | NfcAdapter.FLAG_READER_NFC_V
                    | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK;
            adapter.enableReaderMode(activity, NfcSocketServer::onTagDiscovered, flags, null);
        } else {
            adapter.disableReaderMode(activity);
        }
    }

    private void handleClient(LocalSocket client) {
        try (LocalSocket c = client;
             BufferedReader reader = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
             OutputStream os = c.getOutputStream()) {
            String line;
            while (isRunning && (line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                String resp = processCommand(trimmed) + "\n";
                os.write(resp.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
        } catch (Exception ignored) {
        }
    }

    private String processCommand(String cmdLine) {
        try {
            List<String> parts = Arrays.asList(cmdLine.split("\\s+", 2));
            String op = parts.get(0).toLowerCase(Locale.US);
            Tag tag = cachedTag.get();

            if ("status".equals(op)) {
                NfcAdapter adapter = NfcAdapter.getDefaultAdapter(appContext);
                boolean supported = adapter != null;
                boolean enabled = supported && adapter.isEnabled();
                JSONObject obj = new JSONObject()
                        .put("ok", true)
                        .put("supported", supported)
                        .put("enabled", enabled)
                        .put("tag_present", tag != null);
                if (tag != null && tag.getId() != null) {
                    obj.put("uid", bytesToHex(tag.getId()));
                }
                return obj.toString();
            }

            if ("transceive".equals(op)) {
                if (parts.size() < 2) return "{\"ok\":false,\"error\":\"Missing APDU\"}";
                String hexApdu = parts.get(1).replaceAll("\\s+", "");
                if (hexApdu.isEmpty() || (hexApdu.length() % 2) != 0 || !hexApdu.matches("[0-9a-fA-F]+")) {
                    return "{\"ok\":false,\"error\":\"Invalid hex APDU\"}";
                }
                if (tag == null) return "{\"ok\":false,\"error\":\"No tag\"}";
                IsoDep isoDep = IsoDep.get(tag);
                if (isoDep == null) return "{\"ok\":false,\"error\":\"Tag does not support ISO-DEP\"}";
                try {
                    if (!isoDep.isConnected()) isoDep.connect();
                    byte[] rapdu = isoDep.transceive(hexStringToBytes(hexApdu));
                    return new JSONObject().put("ok", true).put("rapdu", bytesToHex(rapdu)).toString();
                } catch (IOException e) {
                    cachedTag.compareAndSet(tag, null);
                    return "{\"ok\":false,\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}";
                }
            }

            if ("read_ndef".equals(op)) {
                if (tag == null) return "{\"ok\":false,\"error\":\"No tag\"}";
                Ndef ndef = Ndef.get(tag);
                if (ndef == null) return "{\"ok\":false,\"error\":\"Tag does not support NDEF\"}";
                try {
                    if (!ndef.isConnected()) ndef.connect();
                    NdefMessage msg = ndef.getNdefMessage();
                    JSONArray arr = new JSONArray();
                    if (msg != null) {
                        for (NdefRecord rec : msg.getRecords()) {
                            arr.put(bytesToHex(rec.getPayload()));
                        }
                    }
                    return new JSONObject().put("ok", true).put("records", arr).toString();
                } catch (Exception e) {
                    cachedTag.compareAndSet(tag, null);
                    return "{\"ok\":false,\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}";
                }
            }

            return "{\"ok\":false,\"error\":" + JSONObject.quote("Unknown command: " + op) + "}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}";
        }
    }

    private static byte[] hexStringToBytes(String s) {
        int len = s.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(s.charAt(i), 16) << 4)
                    + Character.digit(s.charAt(i + 1), 16));
        }
        return data;
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    public void stopServer() {
        isRunning = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
        acceptExecutor.shutdownNow();
        clientExecutor.shutdownNow();
    }
}
