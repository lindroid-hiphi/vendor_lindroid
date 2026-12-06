package org.lindroid.ui;

import android.net.*;
import android.os.*;
import android.system.*;
import android.util.Log;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;

public class ImeSocketServer {
    public interface ImeListener { void onImeCommand(String command); }
    private static final String TAG = "ImeSocketServer";
    private final ExecutorService exec = Executors.newCachedThreadPool();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private LocalServerSocket server;
    private volatile boolean running = false;
    private volatile ImeListener listener;

    public void setListener(ImeListener l) { this.listener = l; }

    public ImeSocketServer() {
        exec.execute(() -> {
            try {
                File f = new File(Constants.IME_SOCKET_PATH);
                if (f.exists()) f.delete();
                FileDescriptor fd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(fd, Constants.createUnixSocketAddressObj(Constants.IME_SOCKET_PATH));
                Os.chmod(Constants.IME_SOCKET_PATH, 0666);
                Os.listen(fd, 8);
                server = new LocalServerSocket(fd);
                running = true;
                while (running) {
                    LocalSocket c = server.accept();
                    try { if (!exec.isShutdown()) exec.execute(() -> handleClient(c)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
                }
            } catch (ErrnoException | IOException e) { if (running) Log.e(TAG, "IME error", e); }
        });
    }

    private void handleClient(LocalSocket c) {
        clients.add(c);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                String cmd = line.trim().toUpperCase();
                if ("SHOW".equals(cmd) || "HIDE".equals(cmd) || "TOGGLE".equals(cmd)) {
                    ImeListener l = listener;
                    if (l != null) main.post(() -> l.onImeCommand(cmd));
                }
            }
        } catch (IOException ignored) {
        } finally {
            clients.remove(c);
            try { c.close(); } catch (IOException ignored) {}
        }
    }

    public void notifyHidden() {
        new Thread(() -> {
            byte[] payload = "HIDDEN\n".getBytes(StandardCharsets.UTF_8);
            for (LocalSocket c : clients) {
                try {
                    c.getOutputStream().write(payload);
                    c.getOutputStream().flush();
                } catch (IOException e) {
                    clients.remove(c);
                }
            }
        }).start();
    }

    public void stopServer() {
        running = false;
        for (LocalSocket c : clients) {
            try { c.close(); } catch (IOException ignored) {}
        }
        clients.clear();
        exec.shutdownNow();
        if (server != null) { try { server.close(); } catch (IOException ignored) {} }
    }
}
