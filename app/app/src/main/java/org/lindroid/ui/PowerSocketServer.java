package org.lindroid.ui;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.BatteryManager;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PowerSocketServer {
    private static final String TAG = "PowerSocketServer";

    public interface PowerActionListener {
        void onPowerAction(String action);
    }

    private final Context appContext;
    private final BatteryManager batteryManager;
    private final ExecutorService acceptExecutor = Executors.newCachedThreadPool();
    private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
    private volatile PowerActionListener listener;
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private volatile String lastBatLine = "BAT 100 5 1 250 4200 2 1 4000000 4000000 0\n";

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateBatteryFromIntent(intent);
        }
    };

    public PowerSocketServer() {
        this(null);
    }

    public PowerSocketServer(Context context) {
        this.appContext = context != null ? context.getApplicationContext() : null;
        this.batteryManager = appContext != null ? (BatteryManager) appContext.getSystemService(Context.BATTERY_SERVICE) : null;
        if (appContext != null) {
            IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent sticky = appContext.registerReceiver(batteryReceiver, filter, Context.RECEIVER_EXPORTED);
            if (sticky != null) {
                updateBatteryFromIntent(sticky);
            }
        }
        try { if (!acceptExecutor.isShutdown()) acceptExecutor.execute(this::listenLoop); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
        try { if (!acceptExecutor.isShutdown()) acceptExecutor.execute(this::pollBatteryLoop); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    private void listenLoop() {
        try {
            File socketFile = new File(Constants.POWER_SOCKET_PATH);
            if (socketFile.exists() && !socketFile.delete()) {
                Log.w(TAG, "Failed to delete old power socket");
            }
            FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
            Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.POWER_SOCKET_PATH));
            Os.chmod(Constants.POWER_SOCKET_PATH, 0666);
            Os.listen(socketFd, 8);

            serverSocket = new LocalServerSocket(socketFd);
            isRunning = true;
            Log.i(TAG, "Power server started at " + Constants.POWER_SOCKET_PATH);

            while (isRunning) {
                LocalSocket client = serverSocket.accept();
                clients.add(client);
                try { if (!acceptExecutor.isShutdown()) acceptExecutor.execute(() -> handleClient(client)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
            }
        } catch (ErrnoException | IOException e) {
            if (isRunning) {
                Log.e(TAG, "Power socket server error", e);
            }
        }
    }

    private void handleClient(LocalSocket client) {
        try {
            OutputStream os = client.getOutputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                String action = line.trim();
                if (action.isEmpty()) continue;
                if ("GET".equalsIgnoreCase(action)) {
                    os.write(lastBatLine.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                } else if ("CONTAINER_SLEEP".equalsIgnoreCase(action) || "SLEEP".equalsIgnoreCase(action) || "SUSPEND".equalsIgnoreCase(action)) {
                    Log.i(TAG, "Received container sleep over socket: " + action);
                    PowerActionListener cb = listener;
                    if (cb != null) cb.onPowerAction("sleep"); else DisplayActivity.dispatchPowerAction("sleep");
                } else {
                    Log.i(TAG, "Received power action over socket: " + action);
                    try { client.close(); } catch (IOException ignored) {}
                    PowerActionListener cb = listener;
                    if (cb != null) {
                        cb.onPowerAction(action);
                    } else {
                        DisplayActivity.dispatchPowerAction(action);
                    }
                    break;
                }
            }
        } catch (IOException ignored) {
        } finally {
            clients.remove(client);
            try { client.close(); } catch (IOException ignored) {}
        }
    }

    private void pollBatteryLoop() {
        while (isRunning) {
            try {
                Thread.sleep(5000);
                if (appContext != null) {
                    Intent sticky = appContext.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                    if (sticky != null) updateBatteryFromIntent(sticky);
                }
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void updateBatteryFromIntent(Intent intent) {
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = Math.max(1, intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
        int pct = level >= 0 ? Math.max(0, Math.min(100, Math.round((level * 100.0f) / scale))) : 100;
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250);
        int voltage = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 4000);
        int health = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD);
        int present = intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) ? 1 : 0;

        long chargeUah = 0;
        long fullUah = 4500000L;
        long currentUa = 0;
        if (batteryManager != null) {
            long c = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
            long cap = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            long cur = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            if (c > 0 && c != Long.MIN_VALUE) chargeUah = c;
            if (chargeUah > 0 && cap > 0) fullUah = (chargeUah * 100L) / cap;
            if (cur != Long.MIN_VALUE) currentUa = cur;
        }
        if (chargeUah <= 0) chargeUah = (fullUah * pct) / 100L;

        String line = String.format(Locale.US, "BAT %d %d %d %d %d %d %d %d %d %d\n",
                pct, status, plugged, temp, voltage, health, present, chargeUah, fullUah, currentUa);
        if (!line.equals(lastBatLine)) {
            lastBatLine = line;
            byte[] payload = line.getBytes(StandardCharsets.UTF_8);
            for (LocalSocket c : clients) {
                try {
                    OutputStream os = c.getOutputStream();
                    os.write(payload);
                    os.flush();
                } catch (IOException e) {
                    clients.remove(c);
                    try { c.close(); } catch (IOException ignored) {}
                }
            }
        }
    }

    private void triggerAndroidSleep() {
        if (appContext == null) return;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                pm.getClass().getMethod("goToSleep", long.class).invoke(pm, android.os.SystemClock.uptimeMillis());
                Log.i(TAG, "Triggered Android goToSleep() from container sleep action");
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to trigger Android goToSleep()", e);
        }
    }

    public void setListener(PowerActionListener listener) {
        this.listener = listener;
    }

    public void stopServer() {
        isRunning = false;
        if (appContext != null) {
            try { appContext.unregisterReceiver(batteryReceiver); } catch (Exception ignored) {}
        }
        for (LocalSocket c : clients) {
            try { c.close(); } catch (IOException ignored) {}
        }
        clients.clear();
        acceptExecutor.shutdownNow();
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
