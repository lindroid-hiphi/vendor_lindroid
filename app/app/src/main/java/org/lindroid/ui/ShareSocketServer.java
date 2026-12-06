package org.lindroid.ui;

import android.content.Context;
import android.content.Intent;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.Uri;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.webkit.MimeTypeMap;

import androidx.core.content.FileProvider;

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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ShareSocketServer {
    private static final String TAG = "ShareSocketServer";
    public static final String SHARED_HOST_DIR = "/data/lindroid/mnt/shared";
    public static final String SHARED_CONT_DIR = "/lindroid/shared";

    private static volatile ShareSocketServer instance;
    private final Context appContext;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private volatile String lastSharedJson = "";

    public ShareSocketServer(Context context) {
        instance = this;
        this.appContext = context.getApplicationContext();
        new File(SHARED_HOST_DIR).mkdirs();
        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.SHARE_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) Log.w(TAG, "Failed to delete old share socket");
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.SHARE_SOCKET_PATH));
                Os.chmod(Constants.SHARE_SOCKET_PATH, 0666);
                Os.listen(socketFd, 8);
                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    clients.add(client);
                    try { if (isRunning && !clientExecutor.isShutdown()) clientExecutor.execute(() -> handleClient(client)); else client.close(); } catch (Exception ignored) { try { client.close(); } catch (IOException ignored2) {} }
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) Log.e(TAG, "Share socket server error", e);
            }
        });
    }

    public static void notifyIncomingShare(String kind, String value, String mime) {
        try {
            JSONObject obj = new JSONObject().put("event", "shared").put("kind", kind)
                    .put("mime", mime != null ? mime : "text/plain");
            if ("file".equals(kind)) obj.put("path", value); else obj.put("text", value);
            String line = obj.toString() + "\n";
            ShareSocketServer srv = instance;
            if (srv == null) return;
            srv.lastSharedJson = line;
            byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
            for (LocalSocket c : srv.clients) {
                try { OutputStream os = c.getOutputStream(); os.write(bytes); os.flush(); }
                catch (IOException e) { srv.clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
            }
        } catch (Exception e) { Log.e(TAG, "notifyIncomingShare error", e); }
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
        } catch (Exception ignored) {
        } finally { clients.remove(client); }
    }

    private String processCommand(String cmdLine) {
        try {
            List<String> parts = Arrays.asList(cmdLine.split("\\s+", 2));
            String op = parts.get(0).toLowerCase(Locale.US);
            if ("last".equals(op)) return lastSharedJson.isEmpty() ? "{\"ok\":true,\"empty\":true}" : lastSharedJson.trim();
            if ("open".equals(op) && parts.size() >= 2) {
                Intent chooser = Intent.createChooser(new Intent(Intent.ACTION_VIEW, Uri.parse(parts.get(1).trim())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Open with");
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appContext.startActivity(chooser);
                return "{\"ok\":true}";
            }
            if ("share_text".equals(op) && parts.size() >= 2) {
                Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, parts.get(1));
                Intent chooser = Intent.createChooser(send, "Share text").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appContext.startActivity(chooser);
                return "{\"ok\":true}";
            }
            if ("share_file".equals(op) && parts.size() >= 2) {
                String p = parts.get(1).trim();
                p = p.startsWith(SHARED_CONT_DIR + "/") ? SHARED_HOST_DIR + p.substring(SHARED_CONT_DIR.length()) : (p.startsWith("/") ? p : SHARED_HOST_DIR + "/" + p);
                File f = new File(p);
                if (!f.isFile()) return "{\"ok\":false,\"error\":\"File not found in /lindroid/shared\"}";
                String ext = MimeTypeMap.getFileExtensionFromUrl(Uri.fromFile(f).toString());
                String mime = ext != null ? MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.US)) : null;
                Uri uri = FileProvider.getUriForFile(appContext, appContext.getPackageName() + ".fileprovider", f);
                Intent send = new Intent(Intent.ACTION_SEND).setType(mime != null ? mime : "*/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                Intent chooser = Intent.createChooser(send, "Share file").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                appContext.startActivity(chooser);
                return "{\"ok\":true}";
            }
            return "{\"ok\":false,\"error\":" + JSONObject.quote("Invalid command: " + op) + "}";
        } catch (Exception e) { return "{\"ok\":false,\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}"; }
    }

    public void stopServer() {
        isRunning = false;
        instance = null;
        for (LocalSocket c : clients) { try { c.close(); } catch (IOException ignored) {} }
        clients.clear();
        if (serverSocket != null) { try { serverSocket.close(); } catch (IOException ignored) {} }
        acceptExecutor.shutdownNow();
        clientExecutor.shutdownNow();
    }
}
