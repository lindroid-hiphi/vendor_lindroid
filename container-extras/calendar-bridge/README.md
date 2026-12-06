# Lindroid Android Calendar -> KDE iCalendar Bridge (`lindroid-calendar-sync`)

Queries Android `CalendarContract.Instances` (`GET_CALENDAR`, -30d to +365d) from `TelephonySocketServer` over `/lindroid/telephony_socket` and writes an RFC 5545 `.ics` file to `~/.local/share/korganizer/lindroid.ics` for KOrganizer, Kontact, and the KDE Plasma panel clock popup.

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
3. Register the `.ics` resource in Akonadi / KOrganizer (`akonadi_ical_resource` pointing to `file://$HOME/.local/share/korganizer/lindroid.ics`) and enable **PIM Events Plugin** in KDE's Digital Clock settings.

## Notes

- Requires `GET_CALENDAR` in `TelephonySocketServer` (`org.lindroid.ui`) and `android.permission.READ_CALENDAR` in `AndroidManifest.xml`.
