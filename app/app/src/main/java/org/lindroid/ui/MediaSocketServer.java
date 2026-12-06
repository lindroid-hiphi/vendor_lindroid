package org.lindroid.ui;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MediaSocketServer {
    private static final String TAG = "MediaSocketServer";
    private final Context appContext;
    private final MediaSessionManager sessionManager;
    private final ComponentName listenerComponent;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;

    public MediaSocketServer(Context context) {
        this.appContext = context.getApplicationContext();
        this.sessionManager = appContext.getSystemService(MediaSessionManager.class);
        this.listenerComponent = new ComponentName(appContext, LindroidNotificationListener.class);
        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.MEDIA_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) Log.w(TAG, "Failed to delete old media socket");
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.MEDIA_SOCKET_PATH));
                Os.chmod(Constants.MEDIA_SOCKET_PATH, 0666);
                Os.listen(socketFd, 8);
                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    try { if (isRunning && !clientExecutor.isShutdown()) clientExecutor.execute(() -> handleClient(client)); else client.close(); } catch (Exception ignored) { try { client.close(); } catch (IOException ignored2) {} }
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) Log.e(TAG, "Media socket server error", e);
            }
        });
    }

    private void handleClient(LocalSocket client) {
        try (LocalSocket c = client;
             BufferedReader reader = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
             OutputStream os = c.getOutputStream()) {
            String line;
            while (isRunning && (line = reader.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    os.write((processCommand(line.trim()) + "\n").getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            }
        } catch (Exception ignored) {}
    }

    private MediaController getActiveController() {
        if (sessionManager == null) return null;
        try {
            List<MediaController> list = sessionManager.getActiveSessions(listenerComponent);
            if (list == null || list.isEmpty()) return null;
            for (MediaController mc : list) {
                PlaybackState ps = mc.getPlaybackState();
                if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) return mc;
            }
            return list.get(0);
        } catch (SecurityException e) {
            return null;
        }
    }

    private String processCommand(String cmdLine) {
        try {
            String op = cmdLine.split("\\s+", 2)[0].toLowerCase(Locale.US);
            MediaController mc = getActiveController();
            if ("status".equals(op)) {
                JSONObject obj = new JSONObject().put("ok", true).put("active", mc != null);
                if (mc != null) {
                    PlaybackState ps = mc.getPlaybackState();
                    MediaMetadata md = mc.getMetadata();
                    int st = ps != null ? ps.getState() : PlaybackState.STATE_NONE;
                    obj.put("package", mc.getPackageName())
                       .put("playing", st == PlaybackState.STATE_PLAYING)
                       .put("state", st)
                       .put("position_ms", ps != null ? ps.getPosition() : 0L)
                       .put("title", md != null && md.getString(MediaMetadata.METADATA_KEY_TITLE) != null ? md.getString(MediaMetadata.METADATA_KEY_TITLE) : "")
                       .put("artist", md != null && md.getString(MediaMetadata.METADATA_KEY_ARTIST) != null ? md.getString(MediaMetadata.METADATA_KEY_ARTIST) : "")
                       .put("album", md != null && md.getString(MediaMetadata.METADATA_KEY_ALBUM) != null ? md.getString(MediaMetadata.METADATA_KEY_ALBUM) : "")
                       .put("duration_ms", md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0L);
                }
                return obj.toString();
            }
            if (mc == null) return "{\"ok\":false,\"error\":\"No active media session\"}";
            MediaController.TransportControls tc = mc.getTransportControls();
            if ("play".equals(op)) { tc.play(); return "{\"ok\":true}"; }
            if ("pause".equals(op)) { tc.pause(); return "{\"ok\":true}"; }
            if ("playpause".equals(op)) {
                PlaybackState ps = mc.getPlaybackState();
                if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) tc.pause(); else tc.play();
                return "{\"ok\":true}";
            }
            if ("next".equals(op)) { tc.skipToNext(); return "{\"ok\":true}"; }
            if ("previous".equals(op) || "prev".equals(op)) { tc.skipToPrevious(); return "{\"ok\":true}"; }
            if ("stop".equals(op)) { tc.stop(); return "{\"ok\":true}"; }
            return "{\"ok\":false,\"error\":" + JSONObject.quote("Unknown command: " + op) + "}";
        } catch (Exception e) { return "{\"ok\":false,\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}"; }
    }

    public void stopServer() {
        isRunning = false;
        if (serverSocket != null) { try { serverSocket.close(); } catch (IOException ignored) {} }
        acceptExecutor.shutdownNow();
        clientExecutor.shutdownNow();
    }
}
