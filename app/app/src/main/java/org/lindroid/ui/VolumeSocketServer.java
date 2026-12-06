package org.lindroid.ui;

import android.content.*;
import android.media.AudioManager;
import android.net.*;
import android.system.*;
import android.util.Log;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class VolumeSocketServer {
    private static final String TAG = "VolumeSocketServer";
    private final Context context;
    private final AudioManager audioManager;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private int lastPct = -1;
    private volatile long ignoreRemoteUntil = 0L;
    private boolean lastMuted = false;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) { broadcast(false); }
    };

    public VolumeSocketServer(Context context) {
        this.context = context.getApplicationContext();
        this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
        IntentFilter f = new IntentFilter();
        f.addAction("android.media.VOLUME_CHANGED_ACTION");
        f.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
        this.context.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        try { if (!executor.isShutdown()) executor.execute(this::listenLoop); } catch (Exception ignored) {}
    }

    private void listenLoop() {
        try {
            File file = new File(Constants.VOLUME_SOCKET_PATH);
            if (file.exists()) file.delete();
            FileDescriptor fd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
            Os.bind(fd, Constants.createUnixSocketAddressObj(Constants.VOLUME_SOCKET_PATH));
            Os.chmod(Constants.VOLUME_SOCKET_PATH, 0666);
            Os.listen(fd, 8);
            serverSocket = new LocalServerSocket(fd);
            isRunning = true;
            while (isRunning) {
                LocalSocket client = serverSocket.accept();
                clients.add(client);
                try { if (!executor.isShutdown()) executor.execute(() -> handleClient(client)); } catch (Exception ignored) {}
            }
        } catch (ErrnoException | IOException e) {
            if (isRunning) Log.e(TAG, "Volume server error", e);
        }
    }

    private String stateLine() {
        if (audioManager == null) return "VOL 50 0\n";
        int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int pct = Math.round((audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100.0f) / max);
        boolean muted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC);
        return String.format(Locale.US, "VOL %d %d\n", pct, muted ? 1 : 0);
    }

    private void broadcast(boolean force) {
        if (audioManager == null) return;
        int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int pct = Math.round((audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100.0f) / max);
        boolean muted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC);
        if (!force && pct == lastPct && muted == lastMuted) return;
        lastPct = pct;
        lastMuted = muted;
        if (!force) ignoreRemoteUntil = android.os.SystemClock.uptimeMillis() + 650L;
        byte[] msg = String.format(Locale.US, "VOL %d %d\n", pct, muted ? 1 : 0).getBytes(StandardCharsets.UTF_8);
        for (LocalSocket c : clients) {
            try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); }
            catch (IOException e) { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
        }
    }

    private void handleClient(LocalSocket client) {
        try {
            OutputStream os = client.getOutputStream();
            os.write(stateLine().getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                String cmd = line.trim();
                if (cmd.isEmpty() || audioManager == null) continue;
                if ("GET".equalsIgnoreCase(cmd)) { os.write(stateLine().getBytes(StandardCharsets.UTF_8)); os.flush(); }
                else if (cmd.startsWith("SET ")) {
                    if (android.os.SystemClock.uptimeMillis() < ignoreRemoteUntil) continue;
                    int pct = Math.max(0, Math.min(100, Integer.parseInt(cmd.substring(4).trim())));
                    int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    int curPct = Math.round((audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100.0f) / max);
                    if (pct == 100 && curPct < 90) {
                        broadcast(true);
                        continue;
                    }
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round((pct / 100.0f) * max), 0);
                    broadcast(true);
                } else if (cmd.startsWith("STEP ")) {
                    int d = Integer.parseInt(cmd.substring(5).trim());
                    audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, d > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
                    broadcast(true);
                } else if (cmd.startsWith("MUTE ")) {
                    if (android.os.SystemClock.uptimeMillis() < ignoreRemoteUntil) continue;
                    String a = cmd.substring(5).trim();
                    int dir = "1".equals(a) ? AudioManager.ADJUST_MUTE : ("0".equals(a) ? AudioManager.ADJUST_UNMUTE : AudioManager.ADJUST_TOGGLE_MUTE);
                    audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0);
                    broadcast(true);
                }
            }
        } catch (Exception ignored) {
        } finally { clients.remove(client); try { client.close(); } catch (IOException ignored) {} }
    }

    public void stopServer() {
        isRunning = false;
        try { context.unregisterReceiver(receiver); } catch (Exception ignored) {}
        for (LocalSocket c : clients) { try { c.close(); } catch (IOException ignored) {} }
        clients.clear();
        executor.shutdownNow();
        if (serverSocket != null) { try { serverSocket.close(); } catch (IOException ignored) {} }
    }
}
