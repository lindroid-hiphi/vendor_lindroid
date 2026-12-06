package org.lindroid.ui;

import android.content.ComponentName;
import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.provider.Settings;
import android.system.Os;
import android.system.OsConstants;
import android.text.TextUtils;
import android.util.Log;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;

public class NotificationSocketServer {
    private static final String TAG = "NotificationSocketServer";
    private static volatile NotificationSocketServer instance;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;

    public static NotificationSocketServer getInstance() { return instance; }

    public NotificationSocketServer(Context context) {
        instance = this;
        ensureListenerEnabled(context.getApplicationContext());
        try { if (!executor.isShutdown()) executor.execute(this::listenLoop); } catch (Exception ignored) {}
    }

    private void ensureListenerEnabled(Context ctx) {
        try {
            ComponentName cn = new ComponentName(ctx, LindroidNotificationListener.class);
            String flat = cn.flattenToString();
            String cur = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            if (TextUtils.isEmpty(cur)) {
                Settings.Secure.putString(ctx.getContentResolver(), "enabled_notification_listeners", flat);
            } else if (!cur.contains(flat)) {
             Settings.Secure.putString(ctx.getContentResolver(), "enabled_notification_listeners", cur + ":" + flat);
         }
         android.service.notification.NotificationListenerService.requestRebind(cn);
        } catch (Exception e) { Log.w(TAG, "Failed auto-enabling notification listener", e); }
    }

    private void listenLoop() {
        try {
            File f = new File(Constants.NOTIFICATION_SOCKET_PATH);
            if (f.exists()) f.delete();
            FileDescriptor fd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
            Os.bind(fd, Constants.createUnixSocketAddressObj(Constants.NOTIFICATION_SOCKET_PATH));
            Os.chmod(Constants.NOTIFICATION_SOCKET_PATH, 0666);
            Os.listen(fd, 8);
            serverSocket = new LocalServerSocket(fd);
            isRunning = true;
            while (isRunning) {
                LocalSocket c = serverSocket.accept();
                clients.add(c);
                try { if (!executor.isShutdown()) executor.execute(() -> handleClient(c)); } catch (Exception ignored) {}
            }
        } catch (Exception e) { if (isRunning) Log.e(TAG, "Notification server error", e); }
    }

    public void broadcastNotification(String key, String pkg, String appName, String title, String text, boolean canReply) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("key", key);
            obj.put("pkg", pkg);
            obj.put("app", appName);
            obj.put("title", title);
            obj.put("text", text);
            obj.put("can_reply", canReply);
            byte[] msg = (obj.toString() + (char) 10).getBytes(StandardCharsets.UTF_8);
            for (LocalSocket c : clients) {
                try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); }
                catch (IOException e) { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
            }
        } catch (Exception ignored) {}
    }

    public void broadcastDismissed(String key) {
        try {
            byte[] msg = (new JSONObject().put("event", "dismissed").put("key", key).toString() + (char) 10).getBytes(StandardCharsets.UTF_8);
            for (LocalSocket c : clients) {
                try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); }
                catch (IOException e) { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
            }
        } catch (Exception ignored) {}
    }

    private void handleClient(LocalSocket c) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                String cmd = line.trim();
                LindroidNotificationListener nl = LindroidNotificationListener.getInstance();
                if (nl == null) continue;
                if (cmd.startsWith("DISMISS ")) nl.cancelByKey(cmd.substring(8).trim());
                else if (cmd.startsWith("OPEN ")) nl.openByKey(cmd.substring(5).trim());
                else if (cmd.startsWith("REPLY ")) {
                    String rest = cmd.substring(6).trim();
                    int sp = rest.indexOf(' ');
                    if (sp > 0) nl.replyByKey(rest.substring(0, sp).trim(), rest.substring(sp + 1));
                }
            }
        } catch (Exception ignored) {} finally { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
    }

    public void stopServer() {
        isRunning = false;
        instance = null;
        for (LocalSocket c : clients) { try { c.close(); } catch (IOException ignored) {} }
        clients.clear();
        executor.shutdownNow();
        if (serverSocket != null) { try { serverSocket.close(); } catch (IOException ignored) {} }
    }
}
