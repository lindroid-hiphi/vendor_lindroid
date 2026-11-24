# Lindroid Hardware & System Bridges (`vendor/lindroid`)

Modular reference documentation for the Android-to-Linux container bridges implemented in `LindroidUI` (`HardwareService`) and the Debian LXC container:

- [GPS / GNSS Bridge (`gps_socket`)](gps.md) — `LocationManager` -> `/usr/local/bin/lindroid-gps` & `gpsd`
- [Haptics / Vibrator Bridge (`vibrator_socket`)](vibrator.md) — `VibratorManager` -> `/usr/local/bin/lindroid-vibrate`
- [Wi-Fi Control Bridge (`wifi_socket`)](wifi.md) — `WifiManager` -> `/usr/local/bin/lindroid-wifi`
- [Bluetooth Bridge & Gamepad Input (`bluetooth_socket`)](bluetooth-and-input.md) — `IBluetoothManager` -> `/usr/local/bin/lindroid-bt`, `/dev/ttyHS0` `ueventd` rules, & `/dev/input` controller passthrough
- [Fingerprint / Biometric Bridge (`biometric_socket`)](fingerprint.md) — `BiometricPrompt` -> `/usr/local/bin/lindroid-fprint` & `net.reactivated.Fprint` (`pam_fprintd`)
- [Power, Lifecycle & Hardware Key Routing (`power_socket`)](power-and-lifecycle.md) — `systemd-logind` poweroff/reboot, Recents swipe-away confirmation dialog, and Volume/Power key routing
