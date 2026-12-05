package org.lindroid.ui;

import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import androidx.annotation.NonNull;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;

public class FlashlightSocketServer {
    private static final String TAG = "FlashlightSocketServer";
    private final CameraManager cameraManager;
    private final String torchCameraId;
    private final int maxStrengthLevel;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private volatile boolean torchEnabled = false;

    private final CameraManager.TorchCallback torchCallback = new CameraManager.TorchCallback() {
        @Override public void onTorchModeChanged(@NonNull String id, boolean on) {
            if (torchCameraId != null && torchCameraId.equals(id)) { torchEnabled = on; broadcastState(); }
        }
        @Override public void onTorchModeUnavailable(@NonNull String id) {
            if (torchCameraId != null && torchCameraId.equals(id)) { torchEnabled = false; broadcastState(); }
        }
    };

    public FlashlightSocketServer(Context context) {
        this.cameraManager = (CameraManager) context.getApplicationContext().getSystemService(Context.CAMERA_SERVICE);
        String foundId = null;
        int maxLvl = 1;
        if (cameraManager != null) {
            try {
                for (String id : cameraManager.getCameraIdList()) {
                    CameraCharacteristics c = cameraManager.getCameraCharacteristics(id);
                    if (Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                        foundId = id;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            Integer m = c.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL);
                            if (m != null && m > 1) maxLvl = m;
                        }
                        Integer f = c.get(CameraCharacteristics.LENS_FACING);
                        if (f != null && f == CameraCharacteristics.LENS_FACING_BACK) break;
                    }
                }
                cameraManager.registerTorchCallback(torchCallback, new Handler(Looper.getMainLooper()));
            } catch (Exception e) { Log.w(TAG, "Torch probe failed", e); }
        }
        this.torchCameraId = foundId;
        this.maxStrengthLevel = maxLvl;
        try { if (!executor.isShutdown()) executor.execute(this::listenLoop); } catch (Exception ignored) {}
    }

    private void listenLoop() {
        try {
            File f = new File(Constants.FLASHLIGHT_SOCKET_PATH);
            if (f.exists()) f.delete();
            FileDescriptor fd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
            Os.bind(fd, Constants.createUnixSocketAddressObj(Constants.FLASHLIGHT_SOCKET_PATH));
            Os.chmod(Constants.FLASHLIGHT_SOCKET_PATH, 0666);
            Os.listen(fd, 8);
            serverSocket = new LocalServerSocket(fd);
            isRunning = true;
            while (isRunning) {
                LocalSocket c = serverSocket.accept();
                clients.add(c);
                try { if (!executor.isShutdown()) executor.execute(() -> handleClient(c)); } catch (Exception ignored) {}
            }
        } catch (Exception e) { if (isRunning) Log.e(TAG, "Torch server error", e); }
    }

    private String stateLine() { return "TORCH " + (torchEnabled ? "1 " : "0 ") + maxStrengthLevel + '\n'; }

    private void broadcastState() {
        byte[] msg = stateLine().getBytes(StandardCharsets.UTF_8);
        for (LocalSocket c : clients) {
            try { OutputStream os = c.getOutputStream(); os.write(msg); os.flush(); }
            catch (IOException e) { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
        }
    }

    private void setTorch(boolean on, int lvl) {
        if (cameraManager == null || torchCameraId == null) return;
        try {
            if (on && lvl > 1 && maxStrengthLevel > 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cameraManager.turnOnTorchWithStrengthLevel(torchCameraId, Math.max(1, Math.min(maxStrengthLevel, lvl)));
            } else { cameraManager.setTorchMode(torchCameraId, on); }
            torchEnabled = on;
            broadcastState();
        } catch (Exception e) { Log.w(TAG, "setTorch failed", e); }
    }

    private void handleClient(LocalSocket c) {
        try {
            OutputStream os = c.getOutputStream();
            os.write(stateLine().getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                String cmd = line.trim();
                if ("GET".equalsIgnoreCase(cmd)) { os.write(stateLine().getBytes(StandardCharsets.UTF_8)); os.flush(); }
                else if ("ON".equalsIgnoreCase(cmd) || "1".equals(cmd)) setTorch(true, 1);
                else if ("OFF".equalsIgnoreCase(cmd) || "0".equals(cmd)) setTorch(false, 0);
                else if ("TOGGLE".equalsIgnoreCase(cmd)) setTorch(!torchEnabled, 1);
                else if (cmd.regionMatches(true, 0, "LEVEL ", 0, 6)) {
                    int lvl = Integer.parseInt(cmd.substring(6).trim());
                    setTorch(lvl > 0, lvl);
                }
            }
        } catch (Exception ignored) {} finally { clients.remove(c); try { c.close(); } catch (IOException ignored) {} }
    }

    public void stopServer() {
        isRunning = false;
        if (cameraManager != null) {
            try { if (torchEnabled && torchCameraId != null) cameraManager.setTorchMode(torchCameraId, false); cameraManager.unregisterTorchCallback(torchCallback); } catch (Exception ignored) {}
        }
        for (LocalSocket c : clients) { try { c.close(); } catch (IOException ignored) {} }
        clients.clear();
        executor.shutdownNow();
        if (serverSocket != null) { try { serverSocket.close(); } catch (IOException ignored) {} }
    }
}
