package org.lindroid.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Handler;
import android.os.HandlerThread;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

public class CameraSocketServer {
    private static final String TAG = "CameraSocketServer";
    private static final int MAGIC_LCAP = 0x5041434C; // "LCAP"
    private static final int MAGIC_LREQ = 0x5145524C; // "LREQ"
    private static final int MAGIC_LIMG = 0x474D494C; // "LIMG"
    private static final int DEFAULT_MAX_WIDTH = 1920;
    private static final int DEFAULT_MAX_HEIGHT = 1080;
    private static final int CHUNK_SIZE = 65536;

    private final Context appContext;
    private final CameraManager cameraManager;
    private final int lensFacing;
    private final String socketPath;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService sendExecutor = Executors.newSingleThreadExecutor();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private final AtomicReference<byte[]> pendingFrame = new AtomicReference<>(null);

    private LocalServerSocket serverSocket;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private ImageReader imageReader;
    private final Handler lifecycleHandler = new Handler(android.os.Looper.getMainLooper());
    private final Runnable delayedCloseRunnable = this::closeCameraLocked;
    private volatile boolean isRunning = false;
    private volatile boolean cameraActive = false;
    private volatile int warmupFramesRemaining = 0;

    private volatile int requestedWidth = 0;
    private volatile int requestedHeight = 0;
    private volatile int requestedMaxFps = 30;
    private volatile int activeWidth = 0;
    private volatile int activeHeight = 0;

    public CameraSocketServer(Context context, int lensFacing, String socketPath) {
        this.appContext = context.getApplicationContext();
        this.cameraManager = (CameraManager) appContext.getSystemService(Context.CAMERA_SERVICE);
        this.lensFacing = lensFacing;
        this.socketPath = socketPath;

        try { if (!sendExecutor.isShutdown()) sendExecutor.execute(this::sendLoop); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(socketPath);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "Failed to delete old camera socket: " + socketPath);
                }
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.setsockoptInt(socketFd, OsConstants.SOL_SOCKET, OsConstants.SO_SNDBUF, 4 * 1024 * 1024);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(socketPath));
                Os.chmod(socketPath, 0666);
                Os.listen(socketFd, 8);

                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                Log.i(TAG, "Camera server (" + lensFacing + ") started at " + socketPath);

                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    Log.i(TAG, "Camera client connected on " + socketPath);
                    sendCapabilitiesPacket(client);
                    new Thread(() -> handleClient(client), "CamClientWatch-" + lensFacing).start();
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) {
                    Log.e(TAG, "Camera socket server error on " + socketPath, e);
                }
            }
        });
    }

    private void handleClient(LocalSocket client) {
        try {
            InputStream is = client.getInputStream();
            client.setSoTimeout(250);
            byte[] cmdBuf = new byte[16];
            try {
                int read = readFullyTimeout(is, cmdBuf, 16);
                if (read == 16) {
                    ByteBuffer bb = ByteBuffer.wrap(cmdBuf).order(ByteOrder.LITTLE_ENDIAN);
                    int magic = bb.getInt();
                    int w = bb.getInt();
                    int h = bb.getInt();
                    int fps = bb.getInt();
                    if (magic == MAGIC_LREQ) {
                        if (w == 0 && h == 0) {
                            Log.i(TAG, "Capability probe completed on " + socketPath);
                            return;
                        }
                        Log.i(TAG, "Client requested mode " + w + "x" + h + "@" + fps + "fps on " + socketPath);
                        requestedWidth = w;
                        requestedHeight = h;
                        requestedMaxFps = fps > 0 ? fps : 30;
                    }
                }
            } catch (IOException ignored) {
            }
            client.setSoTimeout(0);
            clients.add(client);
            updateCameraState();

            while (isRunning) {
                int r = readFullyTimeout(is, cmdBuf, 16);
                if (r < 0) break;
                if (r == 16) {
                    ByteBuffer bb = ByteBuffer.wrap(cmdBuf).order(ByteOrder.LITTLE_ENDIAN);
                    if (bb.getInt() == MAGIC_LREQ) {
                        int w = bb.getInt();
                        int h = bb.getInt();
                        int fps = bb.getInt();
                        if (w > 0 && h > 0 && (w != activeWidth || h != activeHeight)) {
                            Log.i(TAG, "Client switched mode to " + w + "x" + h + "@" + fps + "fps on " + socketPath);
                            requestedWidth = w;
                            requestedHeight = h;
                            requestedMaxFps = fps > 0 ? fps : 30;
                            reconfigureCameraMode();
                        }
                    }
                }
            }
        } catch (IOException ignored) {
        } finally {
            if (clients.remove(client)) {
                Log.i(TAG, "Camera client disconnected on " + socketPath);
                try { client.close(); } catch (IOException ignored) {}
                updateCameraState();
            }
        }
    }

    private static int readFullyTimeout(InputStream is, byte[] buf, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int n = is.read(buf, got, len - got);
            if (n < 0) return got == 0 ? -1 : got;
            got += n;
        }
        return got;
    }

    private void sendCapabilitiesPacket(LocalSocket client) {
        try {
            String camId = findCameraId();
            if (camId == null) return;
            CameraCharacteristics chars = cameraManager.getCameraCharacteristics(camId);
            StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            List<Size> validSizes = new ArrayList<>();
            if (map != null) {
                Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
                if (sizes != null) {
                    Arrays.sort(sizes, (a, b) -> Integer.compare(b.getWidth() * b.getHeight(), a.getWidth() * a.getHeight()));
                    for (Size s : sizes) {
                        if (s.getWidth() >= 160 && s.getHeight() >= 120 && s.getWidth() <= 3840 && s.getHeight() <= 2160) {
                            validSizes.add(s);
                        }
                    }
                }
            }
            Range<Integer>[] fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            int numFps = fpsRanges != null ? fpsRanges.length : 0;
            int totalBytes = 12 + validSizes.size() * 8 + numFps * 8;
            ByteBuffer pkt = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN);
            pkt.putInt(MAGIC_LCAP);
            pkt.putInt(validSizes.size());
            pkt.putInt(numFps);
            for (Size s : validSizes) {
                pkt.putInt(s.getWidth());
                pkt.putInt(s.getHeight());
            }
            if (fpsRanges != null) {
                for (Range<Integer> r : fpsRanges) {
                    pkt.putInt(r.getLower());
                    pkt.putInt(r.getUpper());
                }
            }
            OutputStream os = client.getOutputStream();
            os.write(pkt.array());
            os.flush();
            Log.i(TAG, "Broadcasted LCAP (" + validSizes.size() + " modes, " + numFps + " fps ranges) on " + socketPath);
        } catch (Exception e) {
            Log.w(TAG, "Failed to send LCAP packet on " + socketPath, e);
        }
    }

    private synchronized void reconfigureCameraMode() {
        if (cameraActive) {
            closeCameraLocked();
        }
        updateCameraState();
    }

    private String findCameraId() throws CameraAccessException {
        if (cameraManager == null) return null;
        String fallback = null;
        String logicalMatch = null;
        for (String id : cameraManager.getCameraIdList()) {
            if (fallback == null) fallback = id;
            CameraCharacteristics chars = cameraManager.getCameraCharacteristics(id);
            Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == lensFacing) {
                if (logicalMatch == null) logicalMatch = id;
                if (chars.getPhysicalCameraIds().isEmpty()) {
                    return id;
                }
            }
        }
        if (logicalMatch != null) return logicalMatch;
        return lensFacing == CameraCharacteristics.LENS_FACING_BACK ? fallback : null;
    }

    private Size chooseBestSize(String camId) throws CameraAccessException {
        CameraCharacteristics chars = cameraManager.getCameraCharacteristics(camId);
        StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return new Size(1280, 720);
        Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
        if (sizes == null || sizes.length == 0) return new Size(1280, 720);

        int reqW = requestedWidth;
        int reqH = requestedHeight;
        if (reqW > 0 && reqH > 0) {
            for (Size s : sizes) {
                if (s.getWidth() == reqW && s.getHeight() == reqH) return s;
            }
            Size closest = sizes[0];
            long bestScore = Long.MAX_VALUE;
            for (Size s : sizes) {
                long dw = Math.abs((long) s.getWidth() - reqW);
                long dh = Math.abs((long) s.getHeight() - reqH);
                long score = dw * 1000L + dh * 1000L + Math.abs((long) s.getWidth() * s.getHeight() - (long) reqW * reqH) / 1000L;
                if (score < bestScore) {
                    bestScore = score;
                    closest = s;
                }
            }
            return closest;
        }

        for (Size s : sizes) {
            if (s.getWidth() == 1920 && s.getHeight() == 1080) return s;
        }
        Size best = null;
        for (Size s : sizes) {
            if (s.getWidth() <= DEFAULT_MAX_WIDTH && s.getHeight() <= DEFAULT_MAX_HEIGHT) {
                if (best == null || (s.getWidth() * s.getHeight() > best.getWidth() * best.getHeight())) {
                    best = s;
                }
            }
        }
        return best != null ? best : sizes[0];
    }

    private Range<Integer> chooseBestFpsRange(String camId) throws CameraAccessException {
        CameraCharacteristics chars = cameraManager.getCameraCharacteristics(camId);
        Range<Integer>[] ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        int target = requestedMaxFps > 0 ? requestedMaxFps : 30;
        if (ranges == null || ranges.length == 0) return new Range<>(15, 30);
        Range<Integer> best = null;
        for (Range<Integer> r : ranges) {
            if (r.getUpper() <= target) {
                if (best == null || r.getUpper() > best.getUpper() ||
                    (r.getUpper().equals(best.getUpper()) && r.getLower() < best.getLower())) {
                    best = r;
                }
            }
        }
        return best != null ? best : ranges[0];
    }

    @SuppressLint("MissingPermission")
    private synchronized void updateCameraState() {
        if (!clients.isEmpty()) {
            lifecycleHandler.removeCallbacks(delayedCloseRunnable);
        }
        if (!clients.isEmpty() && !cameraActive) {
            try {
                String camId = findCameraId();
                if (camId == null) {
                    Log.w(TAG, "No camera found for lensFacing=" + lensFacing);
                    return;
                }
                Size size = chooseBestSize(camId);
                Range<Integer> fpsRange = chooseBestFpsRange(camId);
                activeWidth = size.getWidth();
                activeHeight = size.getHeight();
                Log.i(TAG, "Opening camera " + camId + " at " + activeWidth + "x" + activeHeight + " fps=" + fpsRange);

                cameraActive = true;
                warmupFramesRemaining = (lensFacing == CameraCharacteristics.LENS_FACING_BACK) ? 6 : 3;
                cameraThread = new HandlerThread("LindroidCam-" + lensFacing);
                cameraThread.start();
                cameraHandler = new Handler(cameraThread.getLooper());

                imageReader = ImageReader.newInstance(activeWidth, activeHeight, ImageFormat.YUV_420_888, 3);
                imageReader.setOnImageAvailableListener(this::onImageAvailable, cameraHandler);

                cameraManager.openCamera(camId, new CameraDevice.StateCallback() {
                    @Override
                    public void onOpened(@NonNull CameraDevice camera) {
                        synchronized (CameraSocketServer.this) {
                            if (!cameraActive || clients.isEmpty() || imageReader == null || !imageReader.getSurface().isValid()) {
                                Log.w(TAG, "Camera opened after client disconnected; closing immediately");
                                try { camera.close(); } catch (Exception ignored) {}
                                return;
                            }
                            cameraDevice = camera;
                        }
                        startCaptureSession(camId, fpsRange);
                    }

                    @Override
                    public void onDisconnected(@NonNull CameraDevice camera) {
                        closeCameraLocked();
                    }

                    @Override
                    public void onError(@NonNull CameraDevice camera, int error) {
                        Log.e(TAG, "Camera open error: " + error);
                        closeCameraLocked();
                        if (!clients.isEmpty() && isRunning) {
                            lifecycleHandler.postDelayed(CameraSocketServer.this::updateCameraState, 500);
                        }
                    }
                }, cameraHandler);
            } catch (Exception e) {
                Log.e(TAG, "Failed to start camera", e);
                closeCameraLocked();
            }
        } else if (clients.isEmpty() && cameraActive) {
            lifecycleHandler.removeCallbacks(delayedCloseRunnable);
            lifecycleHandler.postDelayed(delayedCloseRunnable, 150);
        }
    }

    private void startCaptureSession(String camId, Range<Integer> fpsRange) {
        try {
            if (cameraDevice == null || imageReader == null) return;
            Surface surface = imageReader.getSurface();
            CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            builder.addTarget(surface);
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO);
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange);

            cameraDevice.createCaptureSession(Collections.singletonList(surface), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(@NonNull CameraCaptureSession session) {
                    captureSession = session;
                    try {
                        session.setRepeatingRequest(builder.build(), null, cameraHandler);
                        Log.i(TAG, "Camera streaming active on " + socketPath + " (" + activeWidth + "x" + activeHeight + ")");
                    } catch (CameraAccessException e) {
                        Log.e(TAG, "Failed repeating request", e);
                    }
                }

                @Override
                public void onConfigureFailed(@NonNull CameraCaptureSession session) {
                    Log.e(TAG, "Camera capture session configuration failed");
                }
            }, cameraHandler);
        } catch (Exception e) {
            Log.e(TAG, "Error creating capture session", e);
            closeCameraLocked();
        }
    }

    private void onImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null || clients.isEmpty()) return;

            if (warmupFramesRemaining > 0) {
                warmupFramesRemaining--;
                return;
            }
            int w = image.getWidth();
            int h = image.getHeight();
            int rotDeg = getCameraRotationDegrees();
            int ySize = w * h;
            int uvSize = ySize / 4;
            int payloadLen = ySize + uvSize * 2;

            byte[] frame = new byte[16 + payloadLen];
            ByteBuffer hdr = ByteBuffer.wrap(frame, 0, 16).order(ByteOrder.LITTLE_ENDIAN);
            hdr.putInt(MAGIC_LIMG);
            hdr.putInt(w);
            hdr.putInt(h);
            hdr.putInt(payloadLen);

            Image.Plane[] planes = image.getPlanes();
            if (rotDeg == 0) {
                copyPlane(planes[0], w, h, frame, 16);
                copyPlane(planes[1], w / 2, h / 2, frame, 16 + ySize);
                copyPlane(planes[2], w / 2, h / 2, frame, 16 + ySize + uvSize);
            } else if (rotDeg == 180) {
                copyPlaneRotate180(planes[0], w, h, frame, 16);
                copyPlaneRotate180(planes[1], w / 2, h / 2, frame, 16 + ySize);
                copyPlaneRotate180(planes[2], w / 2, h / 2, frame, 16 + ySize + uvSize);
            } else {
                int scaledH = h;
                int scaledW = Math.max(4, (h * h / w) & ~3);
                int xOff = ((w - scaledW) / 2) & ~3;
                copyPlanePillarbox(planes[0], w, h, scaledW, scaledH, xOff, frame, 16, (byte) 16, rotDeg == 90);
                copyPlanePillarbox(planes[1], w / 2, h / 2, scaledW / 2, scaledH / 2, xOff / 2, frame, 16 + ySize, (byte) 128, rotDeg == 90);
                copyPlanePillarbox(planes[2], w / 2, h / 2, scaledW / 2, scaledH / 2, xOff / 2, frame, 16 + ySize + uvSize, (byte) 128, rotDeg == 90);
            }

            pendingFrame.set(frame);
            synchronized (pendingFrame) {
                pendingFrame.notifyAll();
            }
        } finally {
            if (image != null) image.close();
        }
    }

    private void sendLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            byte[] frame = pendingFrame.getAndSet(null);
            if (frame == null) {
                synchronized (pendingFrame) {
                    try {
                        pendingFrame.wait(100);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                continue;
            }
            for (LocalSocket client : clients) {
                try {
                    OutputStream os = client.getOutputStream();
                    int offset = 0;
                    while (offset < frame.length) {
                        int len = Math.min(CHUNK_SIZE, frame.length - offset);
                        os.write(frame, offset, len);
                        offset += len;
                    }
                    os.flush();
                } catch (IOException e) {
                    clients.remove(client);
                    try { client.close(); } catch (IOException ignored) {}
                    updateCameraState();
                }
            }
        }
    }

    private int getCameraRotationDegrees() {
        try {
            android.view.WindowManager wm = (android.view.WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
            int displayDeg = 90;
            if (wm != null && wm.getDefaultDisplay() != null) {
                int r = wm.getDefaultDisplay().getRotation();
                if (r == android.view.Surface.ROTATION_0) displayDeg = 0;
                else if (r == android.view.Surface.ROTATION_90) displayDeg = 90;
                else if (r == android.view.Surface.ROTATION_180) displayDeg = 180;
                else if (r == android.view.Surface.ROTATION_270) displayDeg = 270;
            }
            String camId = findCameraId();
            int sensorOrientation = (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) ? 270 : 90;
            if (camId != null) {
                Integer so = cameraManager.getCameraCharacteristics(camId).get(CameraCharacteristics.SENSOR_ORIENTATION);
                if (so != null) sensorOrientation = so;
            }
            if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
                return (sensorOrientation + displayDeg) % 360;
            } else {
                return (sensorOrientation - displayDeg + 360) % 360;
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static void copyPlaneRotate180(Image.Plane plane, int width, int height, byte[] out, int outOffset) {
        ByteBuffer buf = plane.getBuffer();
        buf.rewind();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        byte[] src = new byte[width * height];
        byte[] rowBuf = new byte[rowStride];
        for (int r = 0; r < height; r++) {
            int bytesToRead = (r == height - 1) ? Math.min(rowStride, buf.remaining()) : rowStride;
            buf.get(rowBuf, 0, bytesToRead);
            for (int c = 0; c < width; c++) {
                src[r * width + c] = rowBuf[c * pixelStride];
            }
        }
        int total = width * height;
        for (int idx = 0; idx < total; idx++) {
            out[outOffset + idx] = src[total - 1 - idx];
        }
    }

    private static void copyPlanePillarbox(Image.Plane plane, int width, int height, int scaledW, int scaledH, int xOff, byte[] out, int outOffset, byte fillVal, boolean cw90) {
        java.util.Arrays.fill(out, outOffset, outOffset + width * height, fillVal);
        ByteBuffer buf = plane.getBuffer();
        buf.rewind();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        byte[] src = new byte[width * height];
        byte[] rowBuf = new byte[rowStride];
        for (int r = 0; r < height; r++) {
            int bytesToRead = (r == height - 1) ? Math.min(rowStride, buf.remaining()) : rowStride;
            buf.get(rowBuf, 0, bytesToRead);
            for (int c = 0; c < width; c++) {
                src[r * width + c] = rowBuf[c * pixelStride];
            }
        }
        int cropW = Math.max(4, (height * height / width) & ~3);
        int cropX0 = (width - cropW) / 2;
        for (int dstRow = 0; dstRow < height; dstRow++) {
            int rotRow = cropX0 + (dstRow * cropW) / height;
            for (int dstCol = 0; dstCol < width; dstCol++) {
                int rotCol = (dstCol * height) / width;
                int srcRow = cw90 ? (height - 1 - rotCol) : rotCol;
                int srcCol = cw90 ? rotRow : (width - 1 - rotRow);
                out[outOffset + dstRow * width + dstCol] = src[srcRow * width + srcCol];
            }
        }
    }

    private static void copyPlane(Image.Plane plane, int width, int height, byte[] out, int outOffset) {
        ByteBuffer buf = plane.getBuffer();
        buf.rewind();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        int pos = outOffset;

        if (pixelStride == 1 && rowStride == width) {
            buf.get(out, pos, width * height);
            return;
        }
        byte[] rowBuf = new byte[rowStride];
        for (int row = 0; row < height; row++) {
            int bytesToRead = (row == height - 1) ? Math.min(rowStride, buf.remaining()) : rowStride;
            buf.get(rowBuf, 0, bytesToRead);
            for (int col = 0; col < width; col++) {
                out[pos++] = rowBuf[col * pixelStride];
            }
        }
    }

    private synchronized void closeCameraLocked() {
        cameraActive = false;
        activeWidth = 0;
        activeHeight = 0;
        pendingFrame.set(null);
        if (captureSession != null) {
            try { captureSession.close(); } catch (Exception ignored) {}
            captureSession = null;
        }
        if (cameraDevice != null) {
            try { cameraDevice.close(); } catch (Exception ignored) {}
            cameraDevice = null;
        }
        if (imageReader != null) {
            try { imageReader.close(); } catch (Exception ignored) {}
            imageReader = null;
        }
        if (cameraThread != null) {
            cameraThread.quitSafely();
            cameraThread = null;
        }
        Log.i(TAG, "Closed camera on " + socketPath);
    }

    public synchronized void onAppForegrounded() {
        if (!clients.isEmpty()) {
            Log.i(TAG, "App foregrounded; refreshing active camera stream");
            closeCameraLocked();
            lifecycleHandler.postDelayed(this::updateCameraState, 250);
        }
    }

    public void stopServer() {
        isRunning = false;
        for (LocalSocket client : clients) {
            try { client.close(); } catch (IOException ignored) {}
        }
        clients.clear();
        closeCameraLocked();
        acceptExecutor.shutdownNow();
        sendExecutor.shutdownNow();
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
    }
}
