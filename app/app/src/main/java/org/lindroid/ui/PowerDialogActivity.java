package org.lindroid.ui;

import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class PowerDialogActivity extends AppCompatActivity {
    private static final String TAG = "PowerDialogActivity";
    private int displayId = 0;
    private String containerName;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        displayId = getIntent().getIntExtra("displayID", 0);
        containerName = getIntent().getStringExtra("containerName");
        if (containerName == null) {
            containerName = ContainerManager.isAtLeastOneRunning();
        }
        if (containerName == null || !ContainerManager.isRunning(containerName)) {
            finishAndRemoveTask();
            return;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.stop_title)
                .setMessage(R.string.stop_message)
                .setCancelable(false)
                .setPositiveButton(R.string.yes, (d, w) -> performShutdown())
                .setNeutralButton(R.string.reboot, (d, w) -> performReboot())
                .setNegativeButton(R.string.no, (d, w) -> returnToDisplay())
                .show();
    }

    private void performShutdown() {
        final String target = containerName;
        new Thread(() -> {
            try {
                if (target != null) {
                    ContainerManager.stop(target);
                }
                stopService(new Intent(PowerDialogActivity.this, HardwareService.class));
            } catch (Exception e) {
                Log.e(TAG, "Failed stopping container", e);
            } finally {
                runOnUiThread(() -> {
                    finishAndRemoveTask();
                    finishAffinity();
                });
                try { Thread.sleep(200); } catch (InterruptedException ignored) {}
                System.exit(0);
            }
        }, "LindroidDialogShutdown").start();
    }

    private void performReboot() {
        final String target = containerName;
        final int dId = displayId;
        new Thread(() -> {
            try {
                stopService(new Intent(PowerDialogActivity.this, HardwareService.class));
                if (target != null) {
                    ContainerManager.stop(target);
                }
                Thread.sleep(800);
                startForegroundService(new Intent(PowerDialogActivity.this, HardwareService.class));
                if (target != null) {
                    ContainerManager.start(target);
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed rebooting container", e);
            } finally {
                runOnUiThread(this::returnToDisplay);
            }
        }, "LindroidDialogReboot").start();
    }

    private void returnToDisplay() {
        if (containerName != null && ContainerManager.isRunning(containerName)) {
            Intent i = new Intent(this, DisplayActivity.class);
            i.putExtra("displayID", displayId);
            i.putExtra("containerName", containerName);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        }
        finishAndRemoveTask();
    }
}
