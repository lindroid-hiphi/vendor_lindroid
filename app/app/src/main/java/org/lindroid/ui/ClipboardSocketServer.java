package org.lindroid.ui;

import android.content.*;
import android.net.*;
import android.os.*;
import android.system.*;
import android.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;

public class ClipboardSocketServer {
    private static final String TAG = "ClipboardSocketServer";
    private final ClipboardManager cm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newCachedThreadPool();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private LocalServerSocket server;
    private volatile boolean running = false;
    private volatile String lastText = "";
    private final ClipboardManager.OnPrimaryClipChangedListener listener = this::onClipChanged;

    public ClipboardSocketServer(Context ctx) {
        cm = (ClipboardManager) ctx.getApplicationContext().getSystemService(Context.CLIPBOARD_SERVICE);
        main.post(() -> {
            if (cm != null) {
                cm.addPrimaryClipChangedListener(listener);
                String init = readClip();
                if (init != null) lastText = init;
            }
        });
        try { if (!exec.isShutdown()) exec.execute(this::listenLoop); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
        try { if (!exec.isShutdown()) exec.execute(this::pollClipLoop); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    private void pollClipLoop() {
        while (running) {
            try {
                Thread.sleep(700);
                main.post(this::onClipChanged);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void listenLoop() {
        try {
            File f = new File(Constants.CLIPBOARD_SOCKET_PATH);
            if (f.exists()) f.delete();
            FileDescriptor fd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
            Os.bind(fd, Constants.createUnixSocketAddressObj(Constants.CLIPBOARD_SOCKET_PATH));
            Os.chmod(Constants.CLIPBOARD_SOCKET_PATH, 0666);
            Os.listen(fd, 8);
            server = new LocalServerSocket(fd);
            running = true;
            while (running) {
                LocalSocket c = server.accept();
                clients.add(c);
                try { if (!exec.isShutdown()) exec.execute(() -> handleClient(c)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
            }
        } catch (ErrnoException | IOException e) { if (running) Log.e(TAG, "Clipboard error", e); }
    }

    private String readClip() {
        if (cm == null || !cm.hasPrimaryClip()) return null;
        ClipData d = cm.getPrimaryClip();
        if (d == null || d.getItemCount() == 0) return null;
        CharSequence cs = d.getItemAt(0).getText();
        return cs != null ? cs.toString() : null;
    }

    private void onClipChanged() {
        String txt = readClip();
        if (txt == null || txt.equals(lastText)) return;
        lastText = txt;
        String b64 = Base64.encodeToString(txt.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        byte[] msg = ("CLIP " + b64 + "\n").getBytes(StandardCharsets.UTF_8);
        exec.execute(() -> {
            for (LocalSocket c : clients) {
                try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); }
                catch (IOException e) { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
            }
        });
    }

    private void handleClient(LocalSocket c) {
        try {
            OutputStream os = c.getOutputStream();
            if (!lastText.isEmpty()) {
                os.write(("CLIP " + Base64.encodeToString(lastText.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP) + "\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("SET ")) {
                    String txt = new String(Base64.decode(line.substring(4).trim(), Base64.DEFAULT), StandardCharsets.UTF_8);
                    if (!txt.equals(lastText) && cm != null) {
                        lastText = txt;
                        main.post(() -> {
                            ClipData clip = ClipData.newPlainText("Lindroid", txt);
                            PersistableBundle extras = new PersistableBundle();
                            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                            clip.getDescription().setExtras(extras);
                            cm.setPrimaryClip(clip);
                        });
                    }
                }
            }
        } catch (Exception ignored) {
        } finally { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
    }

    public void onAppForegrounded() {
        main.post(this::onClipChanged);
    }

    public void stopServer() {
        running = false;
        main.post(() -> { if (cm != null) try { cm.removePrimaryClipChangedListener(listener); } catch (Exception ignored) {} });
        for (LocalSocket c : clients) { try { c.close(); } catch (IOException ignored) {} }
        clients.clear();
        exec.shutdownNow();
        if (server != null) { try { server.close(); } catch (IOException ignored) {} }
    }
}
