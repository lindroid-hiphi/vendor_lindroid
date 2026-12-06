# Lindroid Android Notification Bridge (`lindroid-notifications`)

Bridges Android notifications (`LindroidNotificationListener` -> `NotificationSocketServer` on `/lindroid/notification_socket`) to KDE Plasma (`org.freedesktop.Notifications`), including inline-reply (`REPLY`), two-way dismiss (`DISMISS` / `CloseNotification`), click-to-open (`OPEN`), and automatic Android heads-up popup suppression while `DisplayActivity` is foregrounded.

## Dependencies

- `python3-dbus`, `python3-gi`

## Install & Usage

1. Install the daemon and user systemd unit inside the container:
   ```bash
   install -Dm755 lindroid-notifications /usr/local/bin/lindroid-notifications
   install -Dm644 lindroid-notifications.service /etc/systemd/user/lindroid-notifications.service
   systemctl --global enable lindroid-notifications.service
   ```
2. Ensure **Lindroid** is enabled in Android **Settings -> Apps -> Special app access -> Notification read, reply & control**.

## Notes

- `DisplayActivity` temporarily disables `heads_up_notifications_enabled` while display 0 is foregrounded and restores the user's prior value on pause.
