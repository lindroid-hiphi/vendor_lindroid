package org.lindroid.ui;

import android.content.Context;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class BiometricSocketServer {
    private static final String TAG = "BiometricSocketServer";

    private final Context appContext;
    private final BiometricManager biometricManager;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;

    public BiometricSocketServer(Context context) {
        this.appContext = context.getApplicationContext();
        this.biometricManager = appContext.getSystemService(BiometricManager.class);

        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.BIOMETRIC_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "Failed to delete old biometric socket");
                }
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.BIOMETRIC_SOCKET_PATH));
                Os.chmod(Constants.BIOMETRIC_SOCKET_PATH, 0666);
                Os.listen(socketFd, 8);

                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                Log.i(TAG, "Biometric server started at " + Constants.BIOMETRIC_SOCKET_PATH);

                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    try { if (!clientExecutor.isShutdown()) clientExecutor.execute(() -> handleClient(client)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) {
                    Log.e(TAG, "Biometric socket server error", e);
                }
            }
        });
    }

    private void handleClient(LocalSocket client) {
        try (LocalSocket c = client;
             BufferedReader reader = new BufferedReader(new InputStreamReader(c.getInputStream()));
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
            int authStatus = biometricManager != null
                    ? biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    : BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE;
            boolean enrolled = (authStatus == BiometricManager.BIOMETRIC_SUCCESS);

            if ("status".equals(op)) {
                return "{\"ok\":true,\"enrolled\":" + enrolled + ",\"code\":" + authStatus + "}";
            }
            if ("auth".equals(op)) {
                if (!enrolled) {
                    return "{\"ok\":false,\"authenticated\":false,\"error\":\"No enrolled fingerprint (" + authStatus + ")\"}";
                }
                String reason = parts.size() >= 2 ? parts.get(1) : "Authenticate Linux session";
                String reqId = UUID.randomUUID().toString();
                CompletableFuture<String> future = BiometricPromptActivity.registerRequest(reqId);

                Intent intent = new Intent(appContext, BiometricPromptActivity.class);
                intent.putExtra(BiometricPromptActivity.EXTRA_REQ_ID, reqId);
                intent.putExtra(BiometricPromptActivity.EXTRA_REASON, reason);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                appContext.startActivity(intent);

                try {
                    return future.get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    BiometricPromptActivity.completeRequest(reqId, "{\"ok\":false,\"authenticated\":false,\"error\":\"Timeout\"}");
                    return "{\"ok\":false,\"authenticated\":false,\"error\":\"Timeout\"}";
                }
            }
            return "{\"ok\":false,\"error\":\"Unknown command: " + op + "\"}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}";
        }
    }

    public void stopServer() {
        isRunning = false;
        acceptExecutor.shutdownNow();
        clientExecutor.shutdownNow();
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
    }
}
