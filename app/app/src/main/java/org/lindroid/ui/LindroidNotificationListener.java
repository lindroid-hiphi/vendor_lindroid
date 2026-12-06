package org.lindroid.ui;

import android.app.Notification;
import android.app.RemoteInput;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

public class LindroidNotificationListener extends NotificationListenerService {
    private static volatile LindroidNotificationListener instance;

    public static LindroidNotificationListener getInstance() { return instance; }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
    }

    @Override
    public void onListenerDisconnected() {
        instance = null;
        super.onListenerDisconnected();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.isOngoing()) return;
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.equals(getPackageName())) return;
        Notification n = sbn.getNotification();
        if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;

        Bundle extras = n.extras;
        CharSequence titleCs = extras != null ? extras.getCharSequence(Notification.EXTRA_TITLE) : null;
        CharSequence textCs = extras != null ? extras.getCharSequence(Notification.EXTRA_TEXT) : null;
        if (TextUtils.isEmpty(textCs) && extras != null) {
            textCs = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        }
        String title = titleCs != null ? titleCs.toString().trim() : "";
        String text = textCs != null ? textCs.toString().trim() : "";
        if (title.isEmpty() && text.isEmpty()) return;

        String appName = pkg;
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (!TextUtils.isEmpty(label)) appName = label.toString();
        } catch (Exception ignored) {}

        boolean canReply = findReplyAction(n) != null;
        NotificationSocketServer srv = NotificationSocketServer.getInstance();
        if (srv != null) {
            srv.broadcastNotification(sbn.getKey(), pkg, appName, title, text, canReply);
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        NotificationSocketServer srv = NotificationSocketServer.getInstance();
        if (srv != null) srv.broadcastDismissed(sbn.getKey());
    }

    private Notification.Action findReplyAction(Notification n) {
        if (n == null || n.actions == null) return null;
        for (Notification.Action act : n.actions) {
            if (act != null && act.getRemoteInputs() != null && act.getRemoteInputs().length > 0 && act.actionIntent != null) {
                return act;
            }
        }
        return null;
    }

    public void replyByKey(String key, String replyText) {
        try {
            for (StatusBarNotification sbn : getActiveNotifications()) {
                if (!sbn.getKey().equals(key)) continue;
                Notification.Action act = findReplyAction(sbn.getNotification());
                if (act == null) break;
                RemoteInput[] inputs = act.getRemoteInputs();
                Bundle results = new Bundle();
                for (RemoteInput ri : inputs) results.putCharSequence(ri.getResultKey(), replyText);
                Intent fill = new Intent();
                RemoteInput.addResultsToIntent(inputs, fill, results);
                act.actionIntent.send(this, 0, fill);
                break;
            }
        } catch (Exception ignored) {}
    }

    public void cancelByKey(String key) {
        try { cancelNotification(key); } catch (Exception ignored) {}
    }

    public void openByKey(String key) {
        try {
            for (StatusBarNotification sbn : getActiveNotifications()) {
                if (sbn.getKey().equals(key) && sbn.getNotification() != null && sbn.getNotification().contentIntent != null) {
                    sbn.getNotification().contentIntent.send();
                    break;
                }
            }
        } catch (Exception ignored) {}
    }
}
