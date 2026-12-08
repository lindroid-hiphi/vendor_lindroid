# Notifications, Contacts, Calendar & Alarms Bridges

## 1. Two-Way Notifications (`notification_socket`)
- **Android (`LindroidNotificationListener.java`, `NotificationSocketServer.java`):** Streams posted/removed `StatusBarNotification` entries (including `RemoteInput` reply actions and app icons) and handles `DISMISS`, `OPEN`, and `REPLY` commands from Linux. `DisplayActivity` suppresses `heads_up_notifications_enabled` while display 0 is foregrounded and restores it on pause.
- **Container (`lindroid-notifications`, `lindroid-notifications.service`):** Publishes notifications to `org.freedesktop.Notifications` with inline reply (`NotificationReplied`), click-to-open (`ActionInvoked`), and two-way dismissal (`NotificationClosed`).

## 2. Two-Way Contacts (`telephony_socket` -> `GET_CONTACTS` / `UPSERT_CONTACT`)
- **Container (`lindroid-contacts-sync`, `lindroid-contacts-sync.service` + `.timer`):** Syncs Android `ContactsContract` with `~/.local/share/contacts`, `.local/share/kpeoplevcard/*.vcf` and `~/.local/share/kpeoplevcard/*.vcf` (`KPeopleVCard.so`) for KAddressBook / Akonadi.

## 3. Two-Way Calendar (`telephony_socket` -> `GET_CALENDAR` / `UPSERT_EVENT`)
- **Container (`lindroid-calendar-sync`, `lindroid-calendar-sync.service` + `.timer`):** Syncs Android `CalendarContract` with `~/.local/share/korganizer/lindroid.ics` for KOrganizer and Plasma Digital Clock PIM events.

## 4. Alarms Bridge (`telephony_socket` -> `GET_ALARMS` / `SET_ALARM`)
- **Container (`lindroid-alarms`):** Queries next alarm trigger (`AlarmManager.getNextAlarmClock()`) and creates alarms (`AlarmClock.ACTION_SET_ALARM`).
