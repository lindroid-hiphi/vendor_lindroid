package org.lindroid.ui;

import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class VibratorSocketServer {
    private static final String TAG = "VibratorSocketServer";

    private final Vibrator vibrator;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;

    public VibratorSocketServer(Context context) {
        VibratorManager vm = (VibratorManager) context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
        this.vibrator = (vm != null) ? vm.getDefaultVibrator() : null;

        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.VIBRATOR_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "Failed to delete old vibrator socket");
                }
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.VIBRATOR_SOCKET_PATH));
                Os.chmod(Constants.VIBRATOR_SOCKET_PATH, 0666);
                Os.listen(socketFd, 8);

                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                Log.i(TAG, "Vibrator server started at " + Constants.VIBRATOR_SOCKET_PATH);

                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    try { if (!clientExecutor.isShutdown()) clientExecutor.execute(() -> handleClient(client)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) {
                    Log.e(TAG, "Vibrator socket server error", e);
                }
            }
        });
    }

    private void handleClient(LocalSocket client) {
        try (LocalSocket c = client;
             BufferedReader reader = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
            String line;
            while (isRunning && (line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || vibrator == null || !vibrator.hasVibrator()) continue;
                String[] parts = trimmed.split("\\s+");
                long ms = Long.parseLong(parts.length > 0 ? parts.clone().length > 0 ? java.util.Arrays.asList(parts).get(0) : "0" : "0");
                int amp = VibrationEffect.DEFAULT_AMPLITUDE;
                if (parts.length >= 2) {
                    int parsed = Integer.parseInt(java.util.Arrays.asList(parts).get(1));
                    amp = Math.max(1, Math.min(255, parsed));
                }
                if (ms <= 0) {
                    vibrator.cancel();
                } else {
                    long clampedMs = Math.min(ms, 10000L);
                    vibrator.vibrate(VibrationEffect.createOneShot(clampedMs, amp));
                }
            }
        } catch (Exception ignored) {
        }
    }

    public void stopServer() {
        isRunning = false;
        if (vibrator != null) {
            try { vibrator.cancel(); } catch (Exception ignored) {}
        }
        acceptExecutor.shutdownNow();
        clientExecutor.shutdownNow();
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
    }
}
