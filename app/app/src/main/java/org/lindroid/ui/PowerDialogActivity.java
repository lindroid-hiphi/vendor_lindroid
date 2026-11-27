package org.lindroid.ui;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Window;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class PowerDialogActivity extends AppCompatActivity {
    private static final String TAG = "PowerDialogActivity";
    private int displayId = 0;
    private String containerName;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        if (getWindow() != null) {
            getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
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
        runOnUiThread(this::finishAndRemoveTask);
        new Thread(() -> {
            try {
                stopService(new Intent(getApplicationContext(), HardwareService.class));
                if (target != null) {
                    ContainerManager.stop(target);
                    for (int i = 0; i < 6 && ContainerManager.isRunning(target); i++) {
                        Thread.sleep(300);
                        ContainerManager.stop(target);
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed stopping container", e);
            }
        }, "LindroidDialogShutdown").start();
    }

    private void performReboot() {
        final String target = containerName;
        new Thread(() -> {
            try {
                stopService(new Intent(getApplicationContext(), HardwareService.class));
                if (target != null) {
                    ContainerManager.stop(target);
                    for (int i = 0; i < 6 && ContainerManager.isRunning(target); i++) {
                        Thread.sleep(300);
                        ContainerManager.stop(target);
                    }
                }
                Thread.sleep(500);
                startForegroundService(new Intent(getApplicationContext(), HardwareService.class));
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
