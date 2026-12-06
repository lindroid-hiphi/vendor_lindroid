# Lindroid Android Alarms CLI Bridge (`lindroid-alarms`)

Queries upcoming Android alarms (`GET_ALARMS`) and creates new alarms (`SET_ALARM`) via `TelephonySocketServer` over `/lindroid/telephony_socket`.

## Install & Usage

1. Install the CLI wrapper inside the container:
   ```bash
   install -Dm755 lindroid-alarms /usr/local/bin/lindroid-alarms
   ```
2. Query next alarm trigger and configured alarms:
   ```bash
   lindroid-alarms
   ```
3. Set a new alarm on Android from the container:
   ```bash
   lindroid-alarms set 07:30 "Morning Alarm"
   ```

## Notes

- Requires `GET_ALARMS` and `SET_ALARM` in `TelephonySocketServer` (`org.lindroid.ui`) plus `com.android.alarm.permission.SET_ALARM`.
