# Lindroid Two-Way Android Calendar <-> KDE iCalendar Bridge (`lindroid-calendar-sync`)

Synchronizes calendar events bidirectionally between Android `CalendarContract` (`GET_CALENDAR` / `UPSERT_EVENT` on `/lindroid/telephony_socket`) and KDE KOrganizer / Kontact / Plasma Digital Clock (`~/.local/share/korganizer/lindroid.ics`).

## Install & Usage

1. Install the sync script and user systemd timer inside the container:
   ```bash
   install -Dm755 lindroid-calendar-sync /usr/local/bin/lindroid-calendar-sync
   install -Dm644 lindroid-calendar-sync.service /etc/systemd/user/lindroid-calendar-sync.service
   install -Dm644 lindroid-calendar-sync.timer /etc/systemd/user/lindroid-calendar-sync.timer
   systemctl --global enable lindroid-calendar-sync.timer
   ```
2. Trigger an immediate sync:
   ```bash
   lindroid-calendar-sync
   ```
3. Register `file://$HOME/.local/share/korganizer/lindroid.ics` as an **iCal Calendar File** resource (`akonadi_ical_resource`) in KOrganizer and enable **PIM Events Plugin** in KDE's Digital Clock settings.

## Notes

- Requires `GET_CALENDAR` and `UPSERT_EVENT` in `TelephonySocketServer` (`org.lindroid.ui`) plus `READ_CALENDAR` / `WRITE_CALENDAR`.
- Events created or modified inside KOrganizer's `lindroid.ics` calendar are pushed back to Android automatically on each sync.
