# Lindroid Hardware & System Bridges (`vendor/lindroid`)

Modular reference documentation for the Android 17 to Debian/KDE Plasma container bridges, native runtime, GPU acceleration, SELinux policy, and `lindroid-rootfs` builder integration:

- [**`lindroid-rootfs` Builder Integration Manifest**](rootfs-builder-integration.md) — Required Debian packages, file installation map, systemd units, D-Bus/udev/PC/SC rules, and KDE Plasma defaults
- [**Native `perspectived`, AIDL & LXC Runtime**](perspectived-and-lxc.md) — `IPerspective` console PTY logging, `cgroup.freeze` sleep/wake, `32G` ext4 loop image, and `/dev/dma_heap` + `/sys/fs/bpf` mounts
- [**Telephony, SMS & MMS Bridge (`telephony_socket`)**](telephony-and-mms.md) — `TelephonySocketServer`, `MmsPduProvider`, `lindroid-modem-bridge.py` (`ModemManager1`), and KDE Spacebar MMS integration
- [**Notifications, Contacts, Calendar & Alarms Bridges**](notifications-and-sync.md) — `LindroidNotificationListener` two-way KDE notifications, vCard contacts sync, iCalendar sync, and Android alarms CLI
- [**NFC, Media MPRIS2, Share/Intent & Sixaxis Bridges**](nfc-media-and-share.md) — `NfcSocketServer` + `pcscd` IFD driver, `MediaSocketServer` MPRIS2 daemon, bidirectional `ACTION_SEND`/`ACTION_VIEW` handoff, and `sixpair-hidraw`
- [**Flashlight & Camera Bridges (`flashlight_socket`, `camera0_socket`, `camera1_socket`)**](flashlight-and-camera.md) — `FlashlightSocketServer` torch control and `CameraSocketServer` V4L2 loopback pipeline
- [**GPS / GNSS Bridge (`gps_socket`)**](gps.md) — `LocationManager` -> `/usr/local/bin/lindroid-gps` & `gpsd`
- [**Haptics / Vibrator Bridge (`vibrator_socket`)**](vibrator.md) — `VibratorManager` -> `/usr/local/bin/lindroid-vibrate`
- [**Wi-Fi Control Bridge (`wifi_socket`)**](wifi.md) — `WifiManager` -> `/usr/local/bin/lindroid-wifi`
- [**Bluetooth Bridge & Gamepad Input (`bluetooth_socket`)**](bluetooth-and-input.md) — `IBluetoothManager` -> `/usr/local/bin/lindroid-bt`, `/dev/ttyHS0` `ueventd` rules, & `/dev/input` controller passthrough
- [**Fingerprint / Biometric Bridge (`biometric_socket`)**](fingerprint.md) — `BiometricPrompt` -> `/usr/local/bin/lindroid-fprint`, `net.reactivated.Fprint`, & `Priority: 800` `pam-auth-update` profile
- [**Power, Lifecycle & Hardware Key Routing (`power_socket`)**](power-and-lifecycle.md) — `systemd-logind` poweroff/reboot, `cgroup.freeze` sleep/wake, Recents confirmation dialog, and Power key routing
- [**Desktop UX Bridges (`volume_socket`, `clipboard_socket`, `ime_socket`, `settings_socket`)**](desktop-integration.md) — Shared Android volume, bidirectional clipboard, `adjustNothing` IME overlay, and Android `DENSITY_DPI`/`FONT_SCALE` -> KDE DPI sync
- [**Adreno GPU Acceleration (Turnip + Zink + Xwayland)**](graphics-and-gpu.md) — `/etc/environment` setup (`GALLIUM_DRIVER=zink`, `LIBGL_DRI3_DISABLE=1`)
- [**SELinux Policy Architecture (`perspectived` & `lindroid_domain`)**](selinux.md) — Enforcing-ready policy split across `system/sepolicy`, `vendor/lindroid`, and device sepolicy
