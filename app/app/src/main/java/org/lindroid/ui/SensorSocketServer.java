package org.lindroid.ui;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Handler;
import android.os.HandlerThread;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SensorSocketServer implements SensorEventListener {
    private static final String TAG = "SensorSocketServer";
    private static final int[] FORWARDED_TYPES = new int[]{
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_MAGNETIC_FIELD,
            Sensor.TYPE_ORIENTATION,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_LIGHT,
            Sensor.TYPE_PRESSURE,
            Sensor.TYPE_PROXIMITY,
            Sensor.TYPE_STEP_COUNTER
    };

    private final SensorManager sensorManager;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private HandlerThread sensorThread;
    private Handler sensorHandler;
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private volatile boolean listening = false;

    public SensorSocketServer(Context context) {
        this.sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.SENSOR_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "Failed to delete old sensor socket");
                }
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_SEQPACKET, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.SENSOR_SOCKET_PATH));
                Os.chmod(Constants.SENSOR_SOCKET_PATH, 0666);
                Os.listen(socketFd, 16);

                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                Log.i(TAG, "Sensor server started at " + Constants.SENSOR_SOCKET_PATH);

                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    Log.i(TAG, "Sensor client connected");
                    clients.add(client);
                    updateSensorRegistration();
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) {
                    Log.e(TAG, "Sensor socket server error", e);
                }
            }
        });
    }

    private synchronized void updateSensorRegistration() {
        if (!clients.isEmpty() && !listening && sensorManager != null) {
            sensorThread = new HandlerThread("LindroidSensorThread");
            sensorThread.start();
            sensorHandler = new Handler(sensorThread.getLooper());
            for (int type : FORWARDED_TYPES) {
                Sensor s = sensorManager.getDefaultSensor(type);
                if (s != null) {
                    sensorManager.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME, sensorHandler);
                }
            }
            listening = true;
            Log.i(TAG, "Registered hardware sensor listeners");
        } else if (clients.isEmpty() && listening && sensorManager != null) {
            sensorManager.unregisterListener(this);
            if (sensorThread != null) {
                sensorThread.quitSafely();
                sensorThread = null;
            }
            listening = false;
            Log.i(TAG, "Unregistered hardware sensor listeners");
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (clients.isEmpty()) return;

        // 32-byte packet: int32 type, int32 accuracy, int64 timestampNs, float[4] values
        ByteBuffer buf = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(event.sensor.getType());
        buf.putInt(event.accuracy);
        buf.putLong(event.timestamp);
        for (int i = 0; i < 4; i++) {
            buf.putFloat(i < event.values.length ? event.values[i] : 0.0f);
        }
        byte[] packet = buf.array();

        for (LocalSocket client : clients) {
            try {
                OutputStream os = client.getOutputStream();
                os.write(packet);
            } catch (IOException e) {
                clients.remove(client);
                try { client.close(); } catch (IOException ignored) {}
                updateSensorRegistration();
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    public void stopServer() {
        isRunning = false;
        for (LocalSocket client : clients) {
            try { client.close(); } catch (IOException ignored) {}
        }
        clients.clear();
        updateSensorRegistration();
        acceptExecutor.shutdownNow();
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
    }
}
