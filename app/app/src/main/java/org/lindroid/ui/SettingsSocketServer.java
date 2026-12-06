package org.lindroid.ui;

import android.content.*;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.net.*;
import android.os.*;
import android.provider.Settings;
import android.system.*;
import android.text.format.DateFormat;
import android.util.Log;
import androidx.annotation.NonNull;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class SettingsSocketServer {
    private static final String TAG = "SettingsSocketServer";
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newCachedThreadPool();
    private static volatile SettingsSocketServer instance;
    private static volatile int lastRotationDeg = 0;
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private LocalServerSocket server;
    private volatile boolean running = false;
    private String lastSnap = "";

    private final ContentObserver obs = new ContentObserver(main) {
        @Override public void onChange(boolean self) { broadcast(false); }
    };
    private final ComponentCallbacks cfgCb = new ComponentCallbacks() {
        @Override public void onConfigurationChanged(@NonNull Configuration c) { broadcast(false); }
        @Override public void onLowMemory() {}
    };

    public SettingsSocketServer(Context context) {
        instance = this;
        ctx = context.getApplicationContext();
        main.post(() -> {
            try {
                ctx.getContentResolver().registerContentObserver(Settings.System.getUriFor(Settings.System.FONT_SCALE), false, obs);
                ctx.getContentResolver().registerContentObserver(Settings.Secure.getUriFor("display_density_forced"), false, obs);
                ctx.getContentResolver().registerContentObserver(Settings.System.getUriFor(Settings.System.TIME_12_24), false, obs);
                ctx.registerComponentCallbacks(cfgCb);
            } catch (Exception e) { Log.w(TAG, "Observer error", e); }
        });
        try { if (!exec.isShutdown()) exec.execute(this::listenLoop); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    public static void broadcastRotation(int deg) {
        lastRotationDeg = deg;
        SettingsSocketServer srv = instance;
        if (srv == null) return;
        byte[] msg = ("ROTATION " + deg + (char) 10).getBytes(StandardCharsets.UTF_8);
        for (LocalSocket c : srv.clients) {
            try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); } catch (Exception ignored) {}
        }
    }

    private void listenLoop() {
        try {
            File f = new File(Constants.SETTINGS_SOCKET_PATH);
            if (f.exists()) f.delete();
            FileDescriptor fd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
            Os.bind(fd, Constants.createUnixSocketAddressObj(Constants.SETTINGS_SOCKET_PATH));
            Os.chmod(Constants.SETTINGS_SOCKET_PATH, 0666);
            Os.listen(fd, 8);
            server = new LocalServerSocket(fd);
            running = true;
            while (running) {
                LocalSocket c = server.accept();
                clients.add(c);
                try { if (!exec.isShutdown()) exec.execute(() -> handleClient(c)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
            }
        } catch (ErrnoException | IOException e) { if (running) Log.e(TAG, "Settings error", e); }
    }

    private String snap() {
        Configuration cfg = ctx.getResources().getConfiguration();
        int dpi = cfg.densityDpi > 0 ? cfg.densityDpi : 420;
        float fscale = cfg.fontScale > 0 ? cfg.fontScale : 1.0f;
        boolean dark = (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return String.format(Locale.US, "DENSITY_DPI=%d\nFONT_SCALE=%.2f\nDARK_MODE=%d\nTIME_24H=%d\nEND\n",
                dpi, fscale, dark ? 1 : 0, DateFormat.is24HourFormat(ctx) ? 1 : 0);
    }

    private void broadcast(boolean force) {
        String s = snap();
        if (!force && s.equals(lastSnap)) return;
        lastSnap = s;
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        exec.execute(() -> {
            for (LocalSocket c : clients) {
                try { OutputStream os = c.getOutputStream(); os.write(b); os.flush(); }
                catch (IOException e) { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
            }
        });
    }

    private void handleClient(LocalSocket c) {
        try {
            OutputStream os = c.getOutputStream();
            os.write(snap().getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                String cmd = line.trim();
                if ("GET".equalsIgnoreCase(cmd)) { os.write(snap().getBytes(StandardCharsets.UTF_8)); os.flush(); }
                else if ("shutdown".equalsIgnoreCase(cmd) || "reboot".equalsIgnoreCase(cmd)) {
                    final String extra = "shutdown".equalsIgnoreCase(cmd) ? "trigger_shutdown" : "trigger_reboot";
                    main.post(() -> {
                        Intent i = new Intent(ctx, DisplayActivity.class);
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        i.putExtra(extra, true);
                        ctx.startActivity(i);
                    });
                }
            }
        } catch (IOException ignored) {
        } finally { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
    }

    public void stopServer() {
        running = false;
        main.post(() -> {
            try { ctx.getContentResolver().unregisterContentObserver(obs); } catch (Exception ignored) {}
            try { ctx.unregisterComponentCallbacks(cfgCb); } catch (Exception ignored) {}
        });
        for (LocalSocket c : clients) { try { c.close(); } catch (IOException ignored) {} }
        clients.clear();
        exec.shutdownNow();
        if (server != null) { try { server.close(); } catch (IOException ignored) {} }
    }
}
