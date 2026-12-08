# Telephony, SMS & MMS Bridge (`telephony_socket`)

Bridges Android `TelecomManager`, `TelephonyManager`, `SmsManager`, and `WAP_PUSH_RECEIVED_ACTION` to Linux via `/lindroid/telephony_socket` (`TelephonySocketServer` + `MmsPduProvider`) and exposes a full `org.freedesktop.ModemManager1` D-Bus service (`lindroid-modem-bridge.py` + `lindroid_mms_helper.py`) for KDE Spacebar.

## Components
- **Android (`TelephonySocketServer.java`, `MmsPduProvider.java`):**
  - Voice calls: `DIAL`, `ANSWER`, `HANGUP`, `DTMF`, `CALL_AUDIO` (`SPEAKER`/`EARPIECE`/`MUTE`), call-screener state events.
  - SMS: `SEND_SMS`, `SMS_RECEIVED` broadcast forwarding.
  - Outgoing MMS: `MMS_PDU` receives raw `m-send-req` PDU from container loopback HTTP POST (`127.0.0.1:19876/send`), writes to `MmsPduProvider` (`content://org.lindroid.ui.mmsprovider/...`), and calls `SmsManager.sendMultimediaMessage()`.
  - Incoming MMS: Listens to `WAP_PUSH_RECEIVED_ACTION` (`application/vnd.wap.mms-message`) in background, extracts `X-Mms-Content-Location` + Verizon `0x98` `Transaction-ID` (`?message-id=<tid>`), downloads full `m-retrieve-conf` PDU via `SmsManager.downloadMultimediaMessage()`, and emits `MMS_RECEIVED` with `pduBase64`.
- **Container (`lindroid-modem-bridge.py`, `lindroid_mms_helper.py`, `lindroid-telephony`, `lindroid-phone-ui`):**
  - Implements `org.freedesktop.ModemManager1` (`Modem`, `Modem3gpp`, `Modem.Messaging`, `Modem.Voice`, `Sim`, `Bearer`, `Sms`, `Call`).
  - `Bearer` exposes `Interface="lo"`, `Connected=True`, `Ip4Config={"address": "127.0.0.1", "dns1": "127.0.0.1"}` and re-announces `InterfacesAdded` + `Modem.StateChanged(10, 11, 0)` + `Modem3gpp.PropertiesChanged({"OperatorCode"})` on `GetManagedObjects()` so Spacebar's `ModemController` always binds `m_bearer`, `ifaceName="lo"`, `m_dataConnected=true`, and `PhoneNumber::setCountryCode()`.
  - Strips leading `+` from `OwnNumbers` to work around Spacebar `6.13`'s `QStringList::startsWith("+")` bug (`ModemController::ownNumber()`), preventing incoming MMS from splitting into `target~ownNumber` threads.
  - Runs local HTTP server (`0.0.0.0:80` and `0.0.0.0:19876`) with `spacebarrc` configured (`mmsc=http://127.0.0`, `mmsProxy=127.0.0.1`, `mmsPort=19876`, `autoDownload=true`).

- **`lindroid-kde-telephony.service` (user unit):** Runs KDE `modem-daemon` and `kde-telephony-daemon` on the Plasma session bus alongside `lindroid-telephony` and `lindroid-phone-ui`.

- **KDE vs. Android Dialer & Modem-Shim Toggle (`lindroid-telephony-mode`):** Switches `SUPPRESS_DIALER` (`1`/`0`) and starts/stops `lindroid-modem-bridge.service`, updating the KDE desktop title/icon (`Telephony: KDE` vs `Telephony: Android`) alongside a static panel/menu toggle icon (`lindroid-tel-toggle`), and accessible from `LauncherActivity`, `PowerDialogActivity`, and KDE.

- **`gnome-calls` & Global GTK3/GTK4 Wayland/DPI Integration (`lindroid-contacts-sync`, `lindroid-modem-bridge.py`, `gtk-4.0/gtk.css`, `plasma-plasmashell.service.d`):** Exposes `/org/freedesktop/ModemManager1/Modem/0` (`Modem.Voice` + `CallWaitingQuery`) cleanly for `gnome-calls`, sets `QT_QUICK_BACKEND=software` on `plasma-plasmashell` (avoiding `libhybris` `QSGRenderThread` faults while keeping `kwin_wayland` and all apps hardware-accelerated) + `OOMScoreAdjust=-900` on `user@1000.service`, disables Akonadi/`kalendarac` autostart, masks `console-getty`/`getty@tty1`, scales GTK3/GTK4 decorations & controls dynamically from KDE `kcmfonts` `forceFontDPI`, and syncs Android contacts into Evolution Data Server (`EBookClient`) alongside KDE `kpeoplevcard`.

- **Dual KDE/GNOME Dialer Support (`plasma-dialer` & `gnome-calls`):** Both `plasma-dialer` and `gnome-calls` are included in `docs/debian-manual-packages.txt` against `/org/freedesktop/ModemManager1/Modem/0` (`lindroid-modem-bridge.py`) and Evolution Data Server / `kpeoplevcard` contacts (`lindroid-contacts-sync`).
