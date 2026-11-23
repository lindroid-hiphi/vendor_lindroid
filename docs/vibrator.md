# Vibration / Haptics Bridge (`vibrator_socket`)

- **Android Socket:** `/data/lindroid/mnt/vibrator_socket` (`AF_UNIX`, `SOCK_STREAM`, mode `0666`)
- **Container Path:** `/lindroid/vibrator_socket`
- **Host Implementation:** `VibratorSocketServer.java` (`HardwareService` in `LindroidUI`, backed by `VibratorManager`)
- **Container CLI:** `/usr/local/bin/lindroid-vibrate`

## Protocol & Commands
Send newline-delimited ASCII commands:
- `<duration_ms>\n` -> Vibrates at `VibrationEffect.DEFAULT_AMPLITUDE` for `duration_ms` (clamped to `10000 ms`)
- `<duration_ms> <amplitude_1_to_255>\n` -> Vibrates at explicit amplitude `1..255`
- `0\n` -> Cancels active vibration (`vibrator.cancel()`)

## Debian / Desktop Tooling Integration
- **CLI usage:**
  - `lindroid-vibrate 200` (200 ms default strength)
  - `lindroid-vibrate 150 220` (150 ms at strength 220/255)
  - `lindroid-vibrate 0` (stop)
- **KDE Plasma Notifications:** In *System Settings -> Notifications -> Application Settings -> Run Command*, point custom notification alerts to `/usr/local/bin/lindroid-vibrate 120 180`.
- **SDL2 / Gamepad Rumble (`uinput`):** A userspace `python3-evdev` `UInput` device with `EV_FF` (`FF_RUMBLE`) can forward `FF_EFFECT` upload/play events directly into `/lindroid/vibrator_socket` for SDL2 games.
