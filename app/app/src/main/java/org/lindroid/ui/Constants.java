package org.lindroid.ui;

import android.annotation.SuppressLint;
import android.net.Uri;
import android.os.Build;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.SocketAddress;

public class Constants {
    public static final String PERSPECTIVE_SERVICE_NAME = "perspective";
    public static final String SOCKET_PATH = "/data/lindroid/mnt/audio_socket";
    public static final String SENSOR_SOCKET_PATH = "/data/lindroid/mnt/sensor_socket";
    public static final String CAMERA0_SOCKET_PATH = "/data/lindroid/mnt/camera0_socket";
    public static final String CAMERA1_SOCKET_PATH = "/data/lindroid/mnt/camera1_socket";
    public static final String POWER_SOCKET_PATH = "/data/lindroid/mnt/power_socket";
    public static final String GPS_SOCKET_PATH = "/data/lindroid/mnt/gps_socket";
    public static final String VIBRATOR_SOCKET_PATH = "/data/lindroid/mnt/vibrator_socket";
    public static final String WIFI_SOCKET_PATH = "/data/lindroid/mnt/wifi_socket";
    public static final String BLUETOOTH_SOCKET_PATH = "/data/lindroid/mnt/bluetooth_socket";
    public static final String BIOMETRIC_SOCKET_PATH = "/data/lindroid/mnt/biometric_socket";

    public static final String NFC_SOCKET_PATH = "/data/lindroid/mnt/nfc_socket";
    public static final String SHARE_SOCKET_PATH = "/data/lindroid/mnt/share_socket";
    public static final String MEDIA_SOCKET_PATH = "/data/lindroid/mnt/media_socket";
    public static final String VOLUME_SOCKET_PATH = "/data/lindroid/mnt/volume_socket";
    public static final String CLIPBOARD_SOCKET_PATH = "/data/lindroid/mnt/clipboard_socket";
    public static final String IME_SOCKET_PATH = "/data/lindroid/mnt/ime_socket";
    public static final String SETTINGS_SOCKET_PATH = "/data/lindroid/mnt/settings_socket";
    public static final String FLASHLIGHT_SOCKET_PATH = "/data/lindroid/mnt/flashlight_socket";
    public static final String NOTIFICATION_SOCKET_PATH = "/data/lindroid/mnt/notification_socket";
    public static final String TELEPHONY_SOCKET_PATH = "/data/lindroid/mnt/telephony_socket";
    public static final String NOTIFICATION_CHANNEL_ID = "service";
    public static final int NOTIFICATION_ID = 1;

    @SuppressLint({ "PrivateApi", "BlockedPrivateApi" })
    public static SocketAddress createUnixSocketAddressObj(String path) {
        try {
            Class<?> myClass = Class.forName("android.system.UnixSocketAddress");
            Method method = myClass.getDeclaredMethod("createFileSystem", String.class);
            return (SocketAddress) method.invoke(null, path);
        } catch (NoSuchMethodException | ClassNotFoundException | IllegalAccessException |
                 InvocationTargetException e) {
            throw new RuntimeException(e);
        }
    }

    public static Uri getDownloadUriForCurrentArch() {
        return switch (Build.SUPPORTED_ABIS[0]) {
            case "arm64-v8a" ->
                    Uri.parse("https://github.com");
            case "x86_64" ->
                    Uri.parse("https://github.com");
            case "armeabi-v7a" ->
                    Uri.parse("https://github.com");
            default ->
                    throw new UnsupportedOperationException("Lindroid does not seem to support this architecture: " + Build.SUPPORTED_ABIS[0]);
        };
    }
}
