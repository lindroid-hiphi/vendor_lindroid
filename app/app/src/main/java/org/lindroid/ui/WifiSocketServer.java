package org.lindroid.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class WifiSocketServer {
    private static final String TAG = "WifiSocketServer";

    private final WifiManager wifiManager;
    private final ExecutorService acceptExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private LocalServerSocket serverSocket;
    private volatile boolean isRunning = false;

    public WifiSocketServer(Context context) {
        this.wifiManager = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        acceptExecutor.execute(() -> {
            try {
                File socketFile = new File(Constants.WIFI_SOCKET_PATH);
                if (socketFile.exists() && !socketFile.delete()) {
                    Log.w(TAG, "Failed to delete old wifi socket");
                }
                FileDescriptor socketFd = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
                Os.bind(socketFd, Constants.createUnixSocketAddressObj(Constants.WIFI_SOCKET_PATH));
                Os.chmod(Constants.WIFI_SOCKET_PATH, 0666);
                Os.listen(socketFd, 8);

                serverSocket = new LocalServerSocket(socketFd);
                isRunning = true;
                Log.i(TAG, "Wi-Fi control server started at " + Constants.WIFI_SOCKET_PATH);

                while (isRunning) {
                    LocalSocket client = serverSocket.accept();
                    try { if (!clientExecutor.isShutdown()) clientExecutor.execute(() -> handleClient(client)); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
                }
            } catch (ErrnoException | IOException e) {
                if (isRunning) {
                    Log.e(TAG, "Wi-Fi socket server error", e);
                }
            }
        });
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

    @SuppressLint({"MissingPermission", "deprecation"})
    private String processCommand(String cmdLine) {
        try {
            if (wifiManager == null) {
                return "{\"ok\":false,\"error\":\"WifiManager unavailable\"}";
            }
            List<String> parts = Arrays.asList(cmdLine.split("\\s+", 3));
            String op = parts.get(0).toLowerCase(Locale.US);

            switch (op) {
                case "status": {
                    JSONObject obj = new JSONObject();
                    obj.put("ok", true);
                    obj.put("enabled", wifiManager.isWifiEnabled());
                    WifiInfo info = wifiManager.getConnectionInfo();
                    if (info != null && info.getNetworkId() != -1) {
                        String ssid = info.getSSID();
                        if (ssid != null && ssid.startsWith("\"") && ssid.endsWith("\"") && ssid.length() >= 2) {
                            ssid = ssid.substring(1, ssid.length() - 1);
                        }
                        obj.put("ssid", ssid != null ? ssid : "");
                        obj.put("bssid", info.getBSSID() != null ? info.getBSSID() : "");
                        obj.put("rssi", info.getRssi());
                        obj.put("linkSpeedMbps", info.getLinkSpeed());
                        obj.put("freqMhz", info.getFrequency());
                        int ip = info.getIpAddress();
                        obj.put("ip", String.format(Locale.US, "%d.%d.%d.%d",
                                (ip & 0xff), (ip >> 8 & 0xff), (ip >> 16 & 0xff), (ip >> 24 & 0xff)));
                    }
                    return obj.toString();
                }
                case "enable": {
                    boolean ok = wifiManager.setWifiEnabled(true);
                    return "{\"ok\":" + ok + ",\"enabled\":true}";
                }
                case "disable": {
                    boolean ok = wifiManager.setWifiEnabled(false);
                    return "{\"ok\":" + ok + ",\"enabled\":false}";
                }
                case "scan": {
                    wifiManager.startScan();
                    List<ScanResult> results = new ArrayList<>(wifiManager.getScanResults());
                    Collections.sort(results, Comparator.comparingInt((ScanResult r) -> r.level).reversed());
                    JSONArray arr = new JSONArray();
                    for (ScanResult r : results) {
                        if (r.SSID == null || r.SSID.isEmpty()) continue;
                        JSONObject item = new JSONObject();
                        item.put("ssid", r.SSID);
                        item.put("bssid", r.BSSID != null ? r.BSSID : "");
                        item.put("rssi", r.level);
                        item.put("freqMhz", r.frequency);
                        item.put("capabilities", r.capabilities != null ? r.capabilities : "");
                        arr.put(item);
                    }
                    JSONObject obj = new JSONObject();
                    obj.put("ok", true);
                    obj.put("networks", arr);
                    return obj.toString();
                }
                case "connect": {
                    if (parts.size() < 2 || parts.get(1).isEmpty()) {
                        return "{\"ok\":false,\"error\":\"Usage: connect <ssid> [password]\"}";
                    }
                    String ssid = parts.get(1);
                    String pass = parts.size() >= 3 ? parts.get(2) : "";
                    WifiConfiguration cfg = new WifiConfiguration();
                    cfg.SSID = "\"" + ssid + "\"";
                    if (pass.isEmpty()) {
                        cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                    } else {
                        cfg.preSharedKey = "\"" + pass + "\"";
                    }
                    int netId = wifiManager.addNetwork(cfg);
                    if (netId == -1) {
                        for (WifiConfiguration existing : wifiManager.getConfiguredNetworks()) {
                            if (cfg.SSID.equals(existing.SSID)) {
                                netId = existing.networkId;
                                break;
                            }
                        }
                    }
                    boolean enabled = netId != -1 && wifiManager.enableNetwork(netId, true);
                    boolean reconnected = enabled && wifiManager.reconnect();
                    return "{\"ok\":" + reconnected + ",\"ssid\":" + JSONObject.quote(ssid) + "}";
                }
                case "disconnect": {
                    boolean ok = wifiManager.disconnect();
                    return "{\"ok\":" + ok + "}";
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
