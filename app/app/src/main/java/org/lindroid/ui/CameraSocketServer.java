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
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

public class CameraSocketServer {
    private static final String TAG = "CameraSocketServer";
    private static final int MAX_WIDTH = 1920;
    private static final int MAX_HEIGHT = 1080;
    private static final int CHUNK_SIZE = 65536;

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

    public CameraSocketServer(Context context, int lensFacing, String socketPath) {
        this.cameraManager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.lensFacing = lensFacing;
        this.socketPath = socketPath;

        sendExecutor.execute(this::sendLoop);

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
                    clients.add(client);
                    updateCameraState();
                    new Thread(() -> {
                        try {
                            while (client.getInputStream().read() != -1) {}
                        } catch (IOException ignored) {
                        } finally {
                            if (clients.remove(client)) {
                                Log.i(TAG, "Camera client disconnected on " + socketPath);
                                try { client.close(); } catch (IOException ignored) {}
                                updateCameraState();
                            }
                        }
                    }, "CamClientWatch-" + lensFacing).start();
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) {
                    Log.e(TAG, "Camera socket server error on " + socketPath, e);
                }
            }
        });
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

        for (Size s : sizes) {
            if (s.getWidth() == 1920 && s.getHeight() == 1080) return s;
        }
        Size best = null;
        for (Size s : sizes) {
            if (s.getWidth() <= MAX_WIDTH && s.getHeight() <= MAX_HEIGHT) {
                if (best == null || (s.getWidth() * s.getHeight() > best.getWidth() * best.getHeight())) {
                    best = s;
                }
            }
        }
        return best != null ? best : sizes[0];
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
                Log.i(TAG, "Opening camera " + camId + " at " + size.getWidth() + "x" + size.getHeight());

                cameraActive = true;
                cameraThread = new HandlerThread("LindroidCam-" + lensFacing);
                cameraThread.start();
                cameraHandler = new Handler(cameraThread.getLooper());

                imageReader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 3);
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
                        startCaptureSession(camId);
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
            lifecycleHandler.postDelayed(delayedCloseRunnable, 1500);
        }
    }

    private void startCaptureSession(String camId) {
        try {
            if (cameraDevice == null || imageReader == null) return;
            Surface surface = imageReader.getSurface();
            CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            builder.addTarget(surface);
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO);
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<>(15, 30));

            cameraDevice.createCaptureSession(Collections.singletonList(surface), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(@NonNull CameraCaptureSession session) {
                    captureSession = session;
                    try {
                        session.setRepeatingRequest(builder.build(), null, cameraHandler);
                        Log.i(TAG, "Camera streaming active on " + socketPath);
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

            int w = image.getWidth();
            int h = image.getHeight();
            int ySize = w * h;
            int uvSize = ySize / 4;
            int payloadLen = ySize + uvSize * 2;

            byte[] frame = new byte[16 + payloadLen];
            ByteBuffer hdr = ByteBuffer.wrap(frame, 0, 16).order(ByteOrder.LITTLE_ENDIAN);
            hdr.putInt(0x474D494C);
            hdr.putInt(w);
            hdr.putInt(h);
            hdr.putInt(payloadLen);

            Image.Plane[] planes = image.getPlanes();
            copyPlane(planes[0], w, h, frame, 16);
            copyPlane(planes[1], w / 2, h / 2, frame, 16 + ySize);
            copyPlane(planes[2], w / 2, h / 2, frame, 16 + ySize + uvSize);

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
