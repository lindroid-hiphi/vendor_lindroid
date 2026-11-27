package org.lindroid.ui;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.SystemClock;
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

    private void stopWithHardKill(String target) {
        if (target == null) return;
        ContainerManager.stop(target);
        long deadline = SystemClock.uptimeMillis() + 1000L;
        while (ContainerManager.isRunning(target) && SystemClock.uptimeMillis() < deadline) {
            try { Thread.sleep(150); } catch (InterruptedException ignored) { break; }
        }
        if (ContainerManager.isRunning(target)) {
            Log.w(TAG, "Forcing termination of container " + target + " after 1s timeout");
            ContainerManager.stop(target);
            try { Thread.sleep(250); } catch (InterruptedException ignored) {}
        }
    }

    private void performShutdown() {
        if (containerName != null && ContainerManager.isRunning(containerName)) {
            Intent i = new Intent(this, DisplayActivity.class);
            i.putExtra("displayID", displayId);
            i.putExtra("containerName", containerName);
            i.putExtra("trigger_shutdown", true);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        }
        finishAndRemoveTask();
    }

    private void performReboot() {
        if (containerName != null && ContainerManager.isRunning(containerName)) {
            Intent i = new Intent(this, DisplayActivity.class);
            i.putExtra("displayID", displayId);
            i.putExtra("containerName", containerName);
            i.putExtra("trigger_reboot", true);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        }
        finishAndRemoveTask();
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
