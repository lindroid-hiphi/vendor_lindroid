package org.lindroid.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.OnNmeaMessageListener;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class GpsSocketServer implements OnNmeaMessageListener, LocationListener {
    private static final String TAG = "GpsSocketServer";

    private final LocationManager locationManager;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private HandlerThread gpsThread;
    private Handler gpsHandler;
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private volatile boolean listening = false;
    private volatile long lastHardwareNmeaMs = 0L;

    public GpsSocketServer(Context context) {
        this.locationManager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.GPS_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "Failed to delete old gps socket");
                }
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.GPS_SOCKET_PATH));
                Os.chmod(Constants.GPS_SOCKET_PATH, 0666);
                Os.listen(socketFd, 8);

                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                Log.i(TAG, "GPS NMEA server started at " + Constants.GPS_SOCKET_PATH);

                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    Log.i(TAG, "GPS client connected");
                    clients.add(client);
                    updateGpsRegistration();
                    new Thread(() -> watchClientDisconnect(client), "GpsClientWatch").start();
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) {
                    Log.e(TAG, "GPS socket server error", e);
                }
            }
        });
    }

    private void watchClientDisconnect(LocalSocket client) {
        try {
            InputStream is = client.getInputStream();
            while (isRunning && is.read() >= 0) {
                // Drain any client bytes until EOF
            }
        } catch (IOException ignored) {
        } finally {
            if (clients.remove(client)) {
                Log.i(TAG, "GPS client disconnected");
                try { client.close(); } catch (IOException ignored) {}
                updateGpsRegistration();
            }
        }
    }

    @SuppressLint("MissingPermission")
    private synchronized void updateGpsRegistration() {
        if (!clients.isEmpty() && !listening && locationManager != null) {
            try {
                gpsThread = new HandlerThread("LindroidGpsThread");
                gpsThread.start();
                gpsHandler = new Handler(gpsThread.getLooper());
                if (locationManager.getAllProviders().contains(LocationManager.FUSED_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                            LocationManager.FUSED_PROVIDER, 1000L, 0.0f, this, gpsThread.getLooper());
                }
                if (locationManager.getAllProviders().contains(LocationManager.GPS_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER, 1000L, 0.0f, this, gpsThread.getLooper());
                } else if (locationManager.getAllProviders().contains(LocationManager.NETWORK_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                            LocationManager.NETWORK_PROVIDER, 1000L, 0.0f, this, gpsThread.getLooper());
                }
                locationManager.addNmeaListener(this, gpsHandler);
                listening = true;
                Log.i(TAG, "Registered GNSS / NMEA listeners");
            } catch (Exception e) {
                Log.e(TAG, "Failed to register GNSS / NMEA listeners", e);
            }
        } else if (clients.isEmpty() && listening && locationManager != null) {
            try {
                locationManager.removeNmeaListener(this);
                locationManager.removeUpdates(this);
            } catch (Exception ignored) {}
            if (gpsThread != null) {
                gpsThread.quitSafely();
                gpsThread = null;
            }
            listening = false;
            Log.i(TAG, "Unregistered GNSS / NMEA listeners (idle)");
        }
    }

    @Override
    public void onNmeaMessage(String message, long timestamp) {
        if (clients.isEmpty() || message == null || message.isEmpty()) return;
        lastHardwareNmeaMs = System.currentTimeMillis();
        String trimmed = message.trim();
        if (!trimmed.startsWith("$")) return;
        broadcastLine(trimmed + "\r\n");
    }

    @Override
    public void onLocationChanged(@NonNull Location loc) {
        if (clients.isEmpty()) return;
        // If hardware NMEA arrived within the last 1.5s, let native NMEA lead; otherwise synthesize GPRMC+GPGGA
        if (System.currentTimeMillis() - lastHardwareNmeaMs < 1500L) return;
        broadcastLine(formatGprmc(loc));
        broadcastLine(formatGpgga(loc));
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {}

    @Override
    public void onProviderEnabled(@NonNull String provider) {}

    @Override
    public void onProviderDisabled(@NonNull String provider) {}

    private void broadcastLine(String line) {
        byte[] bytes = line.getBytes(StandardCharsets.US_ASCII);
        for (LocalSocket client : clients) {
            try {
                OutputStream os = client.getOutputStream();
                os.write(bytes);
                os.flush();
            } catch (IOException e) {
                clients.remove(client);
                try { client.close(); } catch (IOException ignored) {}
                updateGpsRegistration();
            }
        }
    }

    private static String appendChecksum(String body) {
        int cs = 0;
        for (int i = 0; i < body.length(); i++) {
            cs ^= body.charAt(i);
        }
        return String.format(Locale.US, "$%s*%02X\r\n", body, cs & 0xFF);
    }

    private static String formatCoord(double deg, boolean isLat) {
        double abs = Math.abs(deg);
        int d = (int) abs;
        double min = (abs - d) * 60.0;
        if (isLat) {
            return String.format(Locale.US, "%02d%07.4f,%c", d, min, deg >= 0 ? 'N' : 'S');
        }
        return String.format(Locale.US, "%03d%07.4f,%c", d, min, deg >= 0 ? 'E' : 'W');
    }

    private static String formatGprmc(Location loc) {
        Date now = new Date(loc.getTime() > 0 ? loc.getTime() : System.currentTimeMillis());
        SimpleDateFormat tf = new SimpleDateFormat("HHmmss.SS", Locale.US);
        SimpleDateFormat df = new SimpleDateFormat("ddMMyy", Locale.US);
        tf.setTimeZone(TimeZone.getTimeZone("UTC"));
        df.setTimeZone(TimeZone.getTimeZone("UTC"));
        double knots = loc.hasSpeed() ? (loc.getSpeed() * 1.943844) : 0.0;
        double track = loc.hasBearing() ? loc.getBearing() : 0.0;
        String body = String.format(Locale.US, "GPRMC,%s,A,%s,%s,%.2f,%.2f,%s,,,A",
                tf.format(now), formatCoord(loc.getLatitude(), true), formatCoord(loc.getLongitude(), false),
                knots, track, df.format(now));
        return appendChecksum(body);
    }

    private static String formatGpgga(Location loc) {
        Date now = new Date(loc.getTime() > 0 ? loc.getTime() : System.currentTimeMillis());
        SimpleDateFormat tf = new SimpleDateFormat("HHmmss.SS", Locale.US);
        tf.setTimeZone(TimeZone.getTimeZone("UTC"));
        double alt = loc.hasAltitude() ? loc.getAltitude() : 0.0;
        double hdop = loc.hasAccuracy() ? Math.max(0.8, loc.getAccuracy() / 5.0) : 1.2;
        String body = String.format(Locale.US, "GPGGA,%s,%s,%s,1,08,%.1f,%.1f,M,0.0,M,,",
                tf.format(now), formatCoord(loc.getLatitude(), true), formatCoord(loc.getLongitude(), false),
                hdop, alt);
        return appendChecksum(body);
    }

    public void stopServer() {
        isRunning = false;
        for (LocalSocket client : clients) {
            try { client.close(); } catch (IOException ignored) {}
        }
        clients.clear();
        updateGpsRegistration();
        acceptExecutor.shutdownNow();
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
    }
}
