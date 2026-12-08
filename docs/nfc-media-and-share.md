# NFC, Media MPRIS2, Share/Intent & Sixaxis Bridges

## 1. NFC PC/SC Smartcard Bridge (`nfc_socket`)
- **Android (`NfcSocketServer.java`, `DisplayActivity`):** Binds `NfcAdapter.enableReaderMode()` while `DisplayActivity` is foregrounded and exchanges ISO-DEP (`IsoDep`) / `NfcA` / `NfcB` APDUs over `/lindroid/nfc_socket`.
- **Container (`nfc-bridge/ifd_lindroid.c` -> `libifd-lindroid.so`, `pcscd-lindroid.conf`, `50-pcscd-lindroid.rules`, `lindroid-nfc`):** Provides a native `pcscd` IFD handler bundle (`/usr/lib/pcsc/drivers/ifd-lindroid.bundle/`) exposing Android's NFC reader to Linux PC/SC clients (`pcsc_scan`, GPG/YubiKey/smartcard tools).

## 2. Media Session MPRIS2 Bridge (`media_socket`)
- **Android (`MediaSocketServer.java`):** Reads active `MediaSessionManager` controllers (title, artist, album, playback state) and dispatches `TransportControls` (`play`, `pause`, `playpause`, `next`, `previous`, `stop`).
- **Container (`lindroid-mpris.py`, `lindroid-mpris.service`, `lindroid-media`):** Registers `org.mpris.MediaPlayer2.lindroid` on the user session D-Bus so KDE Plasma's Media Player widget and media keys control Android audio/video playback.

## 3. Bidirectional Share & Intent Handoff (`share_socket`)
- **Android (`ShareSocketServer.java`, `ShareReceiverActivity.java`):** Accepts `ACTION_SEND` / `ACTION_SEND_MULTIPLE` from Android apps, copies shared files into `/data/lindroid/mnt/shared/`, and emits share events over `/lindroid/share_socket`. Accepts `OPEN` / `SHARE` commands from Linux to fire `ACTION_VIEW` / `ACTION_SEND` via `org.lindroid.ui.fileprovider`.
- **Container (`lindroid-share-watch`, `lindroid-share-watch.service`, `lindroid-open`, `lindroid-share`):** Watches `/lindroid/shared/` and opens incoming Android shares in KDE (`xdg-open`), or pushes Linux URLs/files back to Android.

## 4. DualShock 3 / Sixaxis USB Pairing (`sixaxis-pair`)
- **Container (`sixpair_hidraw.c` -> `sixpair-hidraw`):** Pairs PS3 Sixaxis controllers over USB `hidraw` to the active Bluetooth adapter MAC for wireless gamepad use.

### `pcscd` Container Drop-In (`/etc/systemd/system/pcscd.service.d/lindroid.conf`)
- Overrides `pcscd.service` to run as `root` with `PrivateUsers=false`, `CapabilityBoundingSet=CAP_DAC_OVERRIDE`, and `--disable-polkit -c /etc/reader.conf` so `libifd-lindroid.so` can connect to `/lindroid/nfc_socket` inside the LXC user namespace without Polkit denials.
