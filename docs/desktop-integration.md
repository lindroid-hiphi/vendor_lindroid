# Desktop UX Bridges (Volume, Clipboard, IME Overlay & Settings Sync)

## 1. Shared Android Volume (`volume_socket`)
- **Android (`VolumeSocketServer`):** Listens to `AudioManager` (`STREAM_MUSIC`) volume/mute broadcasts (`VOL <pct> <muted>`) and accepts `GET`, `SET <0..100>`, `STEP <+1|-1>`, and `MUTE <0|1|TOGGLE>`. `DisplayActivity` delegates hardware volume keys directly to Android.
- **Debian (`/usr/local/bin/lindroid-volume`):** Syncs `/lindroid/volume_socket` with PipeWire/PulseAudio (`pactl get-sink-volume` / `set-sink-volume`).

## 2. Bidirectional Shared Clipboard (`clipboard_socket`)
- **Android (`ClipboardSocketServer`):** Streams `ClipboardManager` updates as `CLIP <base64_utf8>` and applies `SET <base64_utf8>` from Linux.
- **Debian (`/usr/local/bin/lindroid-clipboard`):** Bridges `/lindroid/clipboard_socket` with `wl-paste` and `wl-copy` with deduplication.

## 3. Android IME Bottom Overlay (`ime_socket` + `DisplayActivity`)
- **Android (`ImeSocketServer` & `DisplayActivity`):** Uses `android:windowSoftInputMode="adjustNothing"` so the Wayland `SurfaceView` never resizes or rebuilds when the soft keyboard opens. An invisible `EditText` forwards `InputConnection` commits/keycodes via `nativeKeyEvent` (with clipboard-paste fallback for non-ASCII characters), paired with a floating **"Hide Keyboard"** quick-dismiss button.
- **Debian (`/usr/local/bin/lindroid-ime`):** Watches `org.kde.kwin.VirtualKeyboard` `activeChanged` signals (and supports CLI `SHOW` / `HIDE` / `TOGGLE`).

## 4. Android -> KDE Settings Sync (`settings_socket`)
- **Android (`SettingsSocketServer`):** Pushes `DENSITY_DPI`, `FONT_SCALE`, `DARK_MODE`, and `TIME_24H` snapshots on connect and on `Settings` / `Configuration` changes.
- **Debian (`/usr/local/bin/lindroid-settings`):** Applies `kwriteconfig6` `forceFontDPI`, `kscreen-doctor` output scale, and `plasma-apply-colorscheme` (`BreezeDark` / `BreezeLight`).

## Hardware Volume Keys & Android Back Gesture Routing
- **Decoupled Audio Volume (`lindroid-volkeys.py`, `lindroid-volkeys.service`):** Android volume sync (`lindroid-volume`) is removed so KDE PipeWire volume supports >100% boost without clamping. While `DisplayActivity` is foregrounded, `dispatchKeyEvent` captures `KEYCODE_VOLUME_UP` (`115`), `KEYCODE_VOLUME_DOWN` (`114`), and `KEYCODE_VOLUME_MUTE` (`113`), and `lindroid-volkeys.py` invokes `kmix` `increase_volume_small` / `decrease_volume_small` (1% steps with `350ms` hold delay and `75ms` repeat rate) or `mute`.
- **Android Back Button / Edge-Swipe Gesture (`DisplayActivity`):** `OnBackPressedCallback` injects `KEY_BACK` (`158` -> `XF86Back`) into `Lindroid-Keyboard-0` so Android Back gestures navigate backward inside KDE apps.
