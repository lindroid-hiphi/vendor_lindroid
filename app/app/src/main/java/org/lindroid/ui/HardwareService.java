package org.lindroid.ui;

import static org.lindroid.ui.NativeLib.nativeDisplayDestroyed;
import static org.lindroid.ui.NativeLib.nativeStopInputDevice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.camera2.CameraCharacteristics;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.annotation.Nullable;

public class HardwareService extends Service {

    private static HardwareService instance = null;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioSocketServer audioSocketServer;
    private SensorSocketServer sensorSocketServer;
    private CameraSocketServer camera0Server;
    private CameraSocketServer camera1Server;
    private PowerSocketServer powerSocketServer;
    private GpsSocketServer gpsSocketServer;
    private VibratorSocketServer vibratorSocketServer;
    private WifiSocketServer wifiSocketServer;
    private BluetoothSocketServer bluetoothSocketServer;
    private BiometricSocketServer biometricSocketServer;
    private NfcSocketServer nfcSocketServer;
    private ShareSocketServer shareSocketServer;
    private MediaSocketServer mediaSocketServer;
    private VolumeSocketServer volumeSocketServer;
    private ClipboardSocketServer clipboardSocketServer;
    private ImeSocketServer imeSocketServer;
    private SettingsSocketServer settingsSocketServer;
    private FlashlightSocketServer flashlightSocketServer;
    private NotificationSocketServer notificationSocketServer;
    private TelephonySocketServer telephonySocketServer;
    private boolean started = false;

    public void setPowerActionListener(PowerSocketServer.PowerActionListener listener) {
        if (powerSocketServer != null) powerSocketServer.setListener(listener);
    }
    public void notifyAppForegrounded() {
        if (camera0Server != null) camera0Server.onAppForegrounded();
        if (camera1Server != null) camera1Server.onAppForegrounded();
        if (clipboardSocketServer != null) clipboardSocketServer.onAppForegrounded();
    }

    public void notifyImeHidden() {
        if (imeSocketServer != null) imeSocketServer.notifyHidden();
    }

    public void setImeListener(ImeSocketServer.ImeListener listener) {
        if (imeSocketServer != null) imeSocketServer.setListener(listener);
    }

    public void relaunchDisplayWithPowerDialog(int displayId, String containerName) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (!ContainerManager.isRunning(containerName)) return;
            Intent relaunch = new Intent(this, PowerDialogActivity.class);
            relaunch.putExtra("displayID", displayId);
            relaunch.putExtra("containerName", containerName);
            relaunch.putExtra("show_power_dialog", true);
            relaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(relaunch);
        }, 350);
    }

    public static HardwareService getInstance() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel c = new NotificationChannel(Constants.NOTIFICATION_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        c.setBlockable(true);
        c.enableLights(false);
        c.enableVibration(false);
        c.setSound(null, null);
        c.setShowBadge(true);
        nm.createNotificationChannel(c);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                // Activity is supposed to clean us up, but if it doesn't happen, let's not
                // waste user's battery life. This happens if container stops itself while
                // activity is not in foreground.
                if (ContainerManager.isAtLeastOneRunning() == null)
                    stopSelf();
                else
                    handler.postDelayed(this, 30 * 1000);
            }
        }, 30 * 1000);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        if (!started) {
            started = true;
            if (instance != null) {
                throw new RuntimeException("detected bug/memory leak?");
            }
            instance = this;
            audioSocketServer = new AudioSocketServer();
            sensorSocketServer = new SensorSocketServer(this);
            camera0Server = new CameraSocketServer(this, CameraCharacteristics.LENS_FACING_BACK, Constants.CAMERA0_SOCKET_PATH);
            camera1Server = new CameraSocketServer(this, CameraCharacteristics.LENS_FACING_FRONT, Constants.CAMERA1_SOCKET_PATH);
            powerSocketServer = new PowerSocketServer(this);
            powerSocketServer.setListener(action -> handler.post(() -> {
                String target = ContainerManager.isAtLeastOneRunning();
                if (target != null) {
                    Intent i = new Intent(this, DisplayActivity.class);
                    i.putExtra("displayID", 0);
                    i.putExtra("containerName", target);
                    i.putExtra("reboot".equalsIgnoreCase(action) ? "trigger_reboot" : "trigger_shutdown", true);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    startActivity(i);
                }
            }));
            gpsSocketServer = new GpsSocketServer(this);
            vibratorSocketServer = new VibratorSocketServer(this);
            wifiSocketServer = new WifiSocketServer(this);
            bluetoothSocketServer = new BluetoothSocketServer(this);
            biometricSocketServer = new BiometricSocketServer(this);
            nfcSocketServer = new NfcSocketServer(this);
            shareSocketServer = new ShareSocketServer(this);
            mediaSocketServer = new MediaSocketServer(this);
            volumeSocketServer = new VolumeSocketServer(this);
            clipboardSocketServer = new ClipboardSocketServer(this);
            imeSocketServer = new ImeSocketServer();
            settingsSocketServer = new SettingsSocketServer(this);
            flashlightSocketServer = new FlashlightSocketServer(this);
            notificationSocketServer = new NotificationSocketServer(this);
            telephonySocketServer = new TelephonySocketServer(this);
        }
        startForeground(Constants.NOTIFICATION_ID,
                new Notification.Builder(this, Constants.NOTIFICATION_CHANNEL_ID)
                        .setContentTitle(getString(R.string.running_notif_title))
                        .setContentText(getString(R.string.running_notif_message))
                        .setSmallIcon(R.drawable.ic_cute_penguin)
                        .build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED | ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        return START_NOT_STICKY;
    }

    public synchronized void restartPowerSocketServer() {
        if (powerSocketServer != null) {
            powerSocketServer.stopServer();
            powerSocketServer = null;
        }
        powerSocketServer = new PowerSocketServer(this);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (audioSocketServer != null) {
            audioSocketServer.stopServer();
            audioSocketServer = null;
        }
        if (sensorSocketServer != null) {
            sensorSocketServer.stopServer();
            sensorSocketServer = null;
        }
        if (camera0Server != null) {
            camera0Server.stopServer();
            camera0Server = null;
        }
        if (camera1Server != null) {
            camera1Server.stopServer();
            camera1Server = null;
        }
        if (powerSocketServer != null) {
            powerSocketServer.stopServer();
            powerSocketServer = null;
        }
        if (gpsSocketServer != null) {
            gpsSocketServer.stopServer();
            gpsSocketServer = null;
        }
        if (vibratorSocketServer != null) {
            vibratorSocketServer.stopServer();
            vibratorSocketServer = null;
        }
        if (wifiSocketServer != null) {
            wifiSocketServer.stopServer();
            wifiSocketServer = null;
        }
        if (bluetoothSocketServer != null) {
            bluetoothSocketServer.stopServer();
            bluetoothSocketServer = null;
        }
        if (biometricSocketServer != null) {
            biometricSocketServer.stopServer();
            biometricSocketServer = null;
        }
        if (nfcSocketServer != null) {
            nfcSocketServer.stopServer();
            nfcSocketServer = null;
        }
        if (shareSocketServer != null) {
            shareSocketServer.stopServer();
            shareSocketServer = null;
        }
        if (mediaSocketServer != null) {
            mediaSocketServer.stopServer();
            mediaSocketServer = null;
        }
        instance = null;
        // these don't explode if display 0 doesn't exist
        nativeDisplayDestroyed(0);
        nativeStopInputDevice(0);
        started = false;
        super.onDestroy();
    }
}
