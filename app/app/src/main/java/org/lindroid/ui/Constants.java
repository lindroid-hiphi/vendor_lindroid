package org.lindroid.ui;

import java.lang.reflect.Method;
import java.net.SocketAddress;

public class Constants {
    public static final int NOTIFICATION_ID = 1001;
    public static final String NOTIFICATION_CHANNEL_ID = "lindroid_foreground_service";
    public static final String AUDIO_SOCKET_PATH = "/data/lindroid/mnt/audio_socket";
    public static final String SENSOR_SOCKET_PATH = "/data/lindroid/mnt/sensor_socket";
    public static final String CAMERA0_SOCKET_PATH = "/data/lindroid/mnt/camera0_socket";
    public static final String CAMERA1_SOCKET_PATH = "/data/lindroid/mnt/camera1_socket";
    public static final String POWER_SOCKET_PATH = "/data/lindroid/mnt/power_socket";
    public static final String GPS_SOCKET_PATH = "/data/lindroid/mnt/gps_socket";
    public static final String VIBRATOR_SOCKET_PATH = "/data/lindroid/mnt/vibrator_socket";
    public static final String WIFI_SOCKET_PATH = "/data/lindroid/mnt/wifi_socket";
    public static final String BLUETOOTH_SOCKET_PATH = "/data/lindroid/mnt/bluetooth_socket";
    public static final String BIOMETRIC_SOCKET_PATH = "/data/lindroid/mnt/biometric_socket";
    public static final String VOLUME_SOCKET_PATH = "/data/lindroid/mnt/volume_socket";
    public static final String CLIPBOARD_SOCKET_PATH = "/data/lindroid/mnt/clipboard_socket";
    public static final String IME_SOCKET_PATH = "/data/lindroid/mnt/ime_socket";
    public static final String SETTINGS_SOCKET_PATH = "/data/lindroid/mnt/settings_socket";

    public static SocketAddress createUnixSocketAddressObj(String path) {
        try {
            Class<?> c = Class.forName("android.system.UnixSocketAddress");
            Method m = c.getMethod("createFileSystem", String.class);
            return (SocketAddress) m.invoke(null, path);
        } catch (Exception e) {
            throw new RuntimeException("Failed to create UnixSocketAddress", e);
        }
    }
}
