# Lindroid Hardware & System Bridges (`vendor/lindroid`)

Modular reference documentation for the Android-to-Linux container bridges, GPU acceleration, and SELinux policy:

- [GPS / GNSS Bridge (`gps_socket`)](gps.md) — `LocationManager` -> `/usr/local/bin/lindroid-gps` & `gpsd`
- [Haptics / Vibrator Bridge (`vibrator_socket`)](vibrator.md) — `VibratorManager` -> `/usr/local/bin/lindroid-vibrate`
- [Wi-Fi Control Bridge (`wifi_socket`)](wifi.md) — `WifiManager` -> `/usr/local/bin/lindroid-wifi`
- [Bluetooth Bridge & Gamepad Input (`bluetooth_socket`)](bluetooth-and-input.md) — `IBluetoothManager` -> `/usr/local/bin/lindroid-bt`, `/dev/ttyHS0` `ueventd` rules, & `/dev/input` controller passthrough
- [Fingerprint / Biometric Bridge (`biometric_socket`)](fingerprint.md) — `BiometricPrompt` -> `/usr/local/bin/lindroid-fprint`, `net.reactivated.Fprint`, & `Priority: 800` `pam-auth-update` profile
- [Power, Lifecycle & Hardware Key Routing (`power_socket`)](power-and-lifecycle.md) — `systemd-logind` poweroff/reboot, Recents swipe-away confirmation dialog, and Power key routing
- [Desktop UX Bridges (`volume_socket`, `clipboard_socket`, `ime_socket`, `settings_socket`)](desktop-integration.md) — Shared Android volume, bidirectional clipboard, `adjustNothing` IME overlay with quick-dismiss, and KDE display/font/theme sync
- [Adreno GPU Acceleration (Turnip + Zink + Xwayland)](graphics-and-gpu.md) — `/etc/environment` setup (`GALLIUM_DRIVER=zink`, `LIBGL_DRI3_DISABLE=1`)
- [SELinux Policy Architecture (`perspectived` & `lindroid_domain`)](selinux.md) — Enforcing-ready policy split across `system/sepolicy`, `vendor/lindroid`, and device sepolicy
