package org.lindroid.ui;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class BluetoothSocketServer {
    private static final String TAG = "BluetoothSocketServer";

    private final Context appContext;
    private final BluetoothAdapter adapter;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;

    public BluetoothSocketServer(Context context) {
        this.appContext = context.getApplicationContext().createAttributionContext("lindroid_bt");
        BluetoothManager bm = (BluetoothManager) appContext.getSystemService(Context.BLUETOOTH_SERVICE);
        this.adapter = (bm != null) ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();

        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.BLUETOOTH_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "Failed to delete old bluetooth socket");
                }
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.BLUETOOTH_SOCKET_PATH));
                Os.chmod(Constants.BLUETOOTH_SOCKET_PATH, 0666);
                Os.listen(socketFd, 8);

                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                Log.i(TAG, "Bluetooth control server started at " + Constants.BLUETOOTH_SOCKET_PATH);

                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    try { if (!clientExecutor.isShutdown()) clientExecutor.execute(() -> handleClient(client)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) {
                    Log.e(TAG, "Bluetooth socket server error", e);
                }
            }
        });
    }

    private boolean toggleBluetoothManager(boolean enable) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object binder = sm.getMethod("getService", String.class).invoke(null, "bluetooth_manager");
            if (binder == null) return false;
            Class<?> stub = Class.forName("android.bluetooth.IBluetoothManager$Stub");
            Object mgr = stub.getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
            String methodName = enable ? "enable" : "disable";
            Method m = mgr.getClass().getMethod(methodName, android.content.AttributionSource.class);
            Object res = m.invoke(mgr, appContext.getAttributionSource());
            return res instanceof Boolean && (Boolean) res;
        } catch (Exception e) {
            Log.w(TAG, "IBluetoothManager toggle failed", e);
        }
        return false;
    }

    @SuppressLint("MissingPermission")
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

    @SuppressLint("MissingPermission")
    private boolean isDeviceConnected(BluetoothDevice dev) {
        try {
            Method m = BluetoothDevice.class.getMethod("isConnected");
            Object res = m.invoke(dev);
            return res instanceof Boolean && (Boolean) res;
        } catch (Exception e) {
            return false;
        }
    }

    @SuppressLint("MissingPermission")
    private String processCommand(String cmdLine) {
        try {
            if (adapter == null) {
                return "{\"ok\":false,\"error\":\"BluetoothAdapter unavailable\"}";
            }
            List<String> parts = Arrays.asList(cmdLine.split("\\s+", 3));
            String op = parts.get(0).toLowerCase(Locale.US);

            switch (op) {
                case "status": {
                    JSONObject obj = new JSONObject();
                    obj.put("ok", true);
                    obj.put("enabled", adapter.isEnabled());
                    obj.put("name", adapter.getName() != null ? adapter.getName() : "");
                    obj.put("discovering", adapter.isDiscovering());
                    JSONArray bonded = new JSONArray();
                    if (adapter.isEnabled()) {
                        Set<BluetoothDevice> devs = adapter.getBondedDevices();
                        if (devs != null) {
                            for (BluetoothDevice d : devs) {
                                JSONObject item = new JSONObject();
                                item.put("name", d.getName() != null ? d.getName() : "");
                                item.put("address", d.getAddress());
                                item.put("connected", isDeviceConnected(d));
                                bonded.put(item);
                            }
                        }
                    }
                    obj.put("devices", bonded);
                    return obj.toString();
                }
                case "enable": {
                    boolean ok = toggleBluetoothManager(true) || adapter.enable();
                    return "{\"ok\":" + ok + ",\"enabled\":true}";
                }
                case "disable": {
                    boolean ok = toggleBluetoothManager(false) || adapter.disable();
                    return "{\"ok\":" + ok + ",\"enabled\":false}";
                }
                case "devices": {
                    JSONArray arr = new JSONArray();
                    if (adapter.isEnabled()) {
                        Set<BluetoothDevice> devs = adapter.getBondedDevices();
                        if (devs != null) {
                            for (BluetoothDevice d : devs) {
                                JSONObject item = new JSONObject();
                                item.put("name", d.getName() != null ? d.getName() : "");
                                item.put("address", d.getAddress());
                                item.put("connected", isDeviceConnected(d));
                                arr.put(item);
                            }
                        }
                    }
                    JSONObject obj = new JSONObject();
                    obj.put("ok", true);
                    obj.put("devices", arr);
                    return obj.toString();
                }
                case "scan": {
                    if (!adapter.isEnabled()) {
                        return "{\"ok\":false,\"error\":\"Bluetooth is disabled\"}";
                    }
                    int sec = 5;
                    if (parts.size() >= 2) {
                        try {
                            sec = Math.max(1, Math.min(20, Integer.parseInt(parts.get(1))));
                        } catch (NumberFormatException ignored) {}
                    }
                    Map<String, JSONObject> found = new LinkedHashMap<>();
                    CountDownLatch doneLatch = new CountDownLatch(1);
                    BroadcastReceiver rx = new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context ctx, Intent intent) {
                            String act = intent.getAction();
                            if (BluetoothDevice.ACTION_FOUND.equals(act)) {
                                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                                if (dev != null && dev.getAddress() != null) {
                                    short rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE);
                                    JSONObject item = new JSONObject();
                                    try {
                                        item.put("name", dev.getName() != null ? dev.getName() : "");
                                        item.put("address", dev.getAddress());
                                        item.put("rssi", rssi != Short.MIN_VALUE ? rssi : -100);
                                        item.put("bonded", dev.getBondState() == BluetoothDevice.BOND_BONDED);
                                        synchronized (found) {
                                            found.put(dev.getAddress(), item);
                                        }
                                    } catch (Exception ignored) {}
                                }
                            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(act)) {
                                doneLatch.countDown();
                            }
                        }
                    };
                    IntentFilter filter = new IntentFilter();
                    filter.addAction(BluetoothDevice.ACTION_FOUND);
                    filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
                    appContext.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
                    try {
                        if (adapter.isDiscovering()) adapter.cancelDiscovery();
                        adapter.startDiscovery();
                        doneLatch.await(sec, TimeUnit.SECONDS);
                    } finally {
                        if (adapter.isDiscovering()) adapter.cancelDiscovery();
                        try { appContext.unregisterReceiver(rx); } catch (Exception ignored) {}
                    }
                    JSONArray arr = new JSONArray();
                    synchronized (found) {
                        for (JSONObject item : found.values()) arr.put(item);
                    }
                    JSONObject obj = new JSONObject();
                    obj.put("ok", true);
                    obj.put("devices", arr);
                    return obj.toString();
                }
                case "pair":
                case "connect":
                case "disconnect":
                case "remove": {
                    if (parts.size() < 2 || parts.get(1).isEmpty()) {
                        return "{\"ok\":false,\"error\":\"Usage: " + op + " <MAC>\"}";
                    }
                    String mac = parts.get(1).toUpperCase(Locale.US);
                    BluetoothDevice dev = adapter.getRemoteDevice(mac);
                    boolean res = false;
                    if ("pair".equals(op)) {
                        res = dev.createBond();
                    } else if ("remove".equals(op)) {
                        Method m = BluetoothDevice.class.getMethod("removeBond");
                        Object r = m.invoke(dev);
                        res = r instanceof Boolean && (Boolean) r;
                    } else if ("connect".equals(op)) {
                        Method m = BluetoothDevice.class.getMethod("connect");
                        Object r = m.invoke(dev);
                        res = r instanceof Integer ? ((Integer) r) == 0 : (r instanceof Boolean && (Boolean) r);
                    } else {
                        Method m = BluetoothDevice.class.getMethod("disconnect");
                        Object r = m.invoke(dev);
                        res = r instanceof Integer ? ((Integer) r) == 0 : (r instanceof Boolean && (Boolean) r);
                    }
                    return "{\"ok\":" + res + ",\"address\":" + JSONObject.quote(mac) + "}";
                }
                default:
                    return "{\"ok\":false,\"error\":\"Unknown command: " + op + "\"}";
            }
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
