# `lindroid-rootfs` Builder Integration Manifest

Complete blueprint of container packages, installed scripts, systemd units, D-Bus/udev/PC/SC rules, and KDE Plasma defaults required by the Android 17 Lindroid hardware & desktop bridges.

## 1. Debian (`arm64`) Packages for `lindroid-rootfs`

- **Core Python, Apt & D-Bus:** `debian-archive-keyring`, `python3`, `python3-dbus`, `python3-gi`, `gir1.2-glib-2.0`, `dbus`, `systemd`
- **Desktop & Display:** `plasma-desktop`, `kwin-wayland`, `sddm`, `kscreen`, `kde-cli-tools`, `qdbus-qt6`, `xwayland`, `x11-xserver-utils`, `libgl4es` (or Turnip/Zink Mesa `>= 25.0`)
- **Audio & Media:** `pipewire`, `pipewire-pulse`, `wireplumber`, `pulseaudio-utils`
- **Telephony & Messaging:** `spacebar` (`>= 6.3` / `6.13`), `kpeople-vcard`
- **PIM Sync (Contacts & Calendar):** `kaddressbook`, `korganizer`, `kdepim-runtime` (`akonadi_ical_resource`, `akonadi_contacts_resource`)
- **Hardware Bridges:** `bluez`, `gpsd`, `gpsd-clients`, `fprintd`, `libpam-fprintd`, `pcscd`, `libpcsclite-dev`, `libusb-1.0-0`

## 2. Container File Installation Map

### Executables & Libraries
- `/usr/local/bin/`: `lindroid-alarms`, `lindroid-boot-sync.sh`, `lindroid-bt`, `lindroid-calendar-sync`, `lindroid-cam-sync.sh`, `lindroid-contacts-sync`, `lindroid-display-watch`, `lindroid-fprint`, `lindroid-media`, `lindroid-modem-bridge.py`, `lindroid-mpris.py`, `lindroid-nfc`, `lindroid-notifications`, `lindroid-open`, `lindroid-phone-ui`, `lindroid-power-notify`, `lindroid-power-watch.py`, `lindroid-session-power`, `lindroid-settings`, `lindroid-share`, `lindroid-share-watch`, `lindroid-sleep-watch`, `lindroid-telephony`, `lindroid-torch`, `lindroid-vibrate`, `lindroid-volkeys.py`, `lindroid-wake-pa`, `lindroid-wifi`
- `/usr/local/lib/`: `lindroid_mms_helper.py`
- `/usr/local/sbin/`: `lindroid-fprintd.py`
- `/usr/lib/pcsc/drivers/ifd-lindroid.bundle/Contents/Linux/libifd-lindroid.so` + `Info.plist` (`nfc-bridge/pcscd-lindroid.conf`)

### System Configs, D-Bus, udev & PAM
- `/etc/environment` (`GALLIUM_DRIVER=zink`, `LIBGL_DRI3_DISABLE=1`, `QT_HASH_SEED=0`, `QT_WAYLAND_RECONNECT=1`)
- `/etc/default/gpsd`, `/etc/sddm.conf.d/autologin.conf`, `/etc/pam.d/sddm-autologin`
- `/etc/dbus-1/system.d/net.reactivated.Fprint.conf`, `/etc/dbus-1/system.d/lindroid-power-watch.conf`
- `/etc/udev/rules.d/51-ignore-waydroid-cams.conf`, `/etc/udev/rules.d/50-pcscd-lindroid.rules`
- `/etc/systemd/system/gpsd.service.d/lindroid.conf`, `/etc/systemd/journald.conf.d/10-console-logs.conf`

### Systemd Units & Enablement
- **System units (`/etc/systemd/system/`):** `lindroid-boot-sync.service`, `lindroid-camera-bridge@.service`, `lindroid-cgroups-fix.service`, `lindroid-fprintd.service`, `lindroid-gps-pty.service`, `lindroid-modem-bridge.service`, `lindroid-power-watch.service`, `lindroid-poweroff-notify.service`, `lindroid-reboot-notify.service`, `lindroid-sleep-watch.service`, `lindroid-volkeys.service`
  - Enable via `systemctl enable ...` (plus `systemctl mask ModemManager.service` so `lindroid-modem-bridge.service` owns `org.freedesktop.ModemManager1`).
- **User units (`/etc/systemd/user/`):** `lindroid-calendar-sync.service` + `.timer`, `lindroid-contacts-sync.service` + `.timer`, `lindroid-display-watch.service`, `lindroid-mpris.service`, `lindroid-notifications.service`, `lindroid-session-power.service`, `lindroid-share-watch.service`, `lindroid-telephony.service`, `lindroid-wake-pa.service`
  - Enable via `systemctl --global enable ...`.
- Keep stock `/usr/bin/plasma-shutdown` ELF binary (do **not** wrap it, as Logout invokes `plasma-shutdown` without reboot arguments; Restart/Shut Down are intercepted via `lindroid-session-power` and `lindroid-power-watch.py`). Ensure all `.service`/`.timer`/`.path` unit files are `0644`.

### Default User Config (`/home/lindroid/.config/`)
- `kdeglobals` (`[General]` 14–18 pt fonts, `[WM]` `activeFont`/`inactiveFont` 32 pt), `breezerc` (`ButtonSize=ButtonTiny`), `kwinrc` (`[org.kde.kdecoration3]` `library=org.kde.breeze`, `theme=Breeze`), `kcmfonts`, `kcminputrc`, `plasmashellrc`, `plasma-org.kde.plasma.desktop-appletsrc`, `kwinoutputconfig.json`, `environment.d/90-hidpi-fonts.conf`, `spacebarrc` (`mmsc=http://127.0.0`, `mmsProxy=127.0.0.1`, `mmsPort=19876`, `autoDownload=true`).
- Shared directories: `/lindroid/shared` (`chmod 1777`), `/lindroid/mms` (`chmod 1777`).

## 3. Additional Rootfs Overrides & Package Manifest
- **Manual Package List:** Full list of 271 manually installed Debian packages exported in [`debian-manual-packages.txt`](debian-manual-packages.txt).
- **Akonadi Migration Stub:** Replace `/usr/bin/akonadi_migration_agent` (after `dpkg-divert` or backing up `.orig`) with `#!/bin/sh\nexit 0` (`0755`) to prevent first-login Akonadi migration hangs.
- **Systemd Drop-ins & Profile Scripts:** Includes `/etc/systemd/system/pcscd.service.d/lindroid.conf`, `/etc/systemd/user/pipewire.service.d/{lindroid,fast-stop}.conf`, `/etc/systemd/user/plasma-kwin_wayland.service.d/lindroid.conf`, `/etc/profile.d/{kwin-lindroid-hacks,ld_preload_tls_padding,qt-hash-seed}.sh`, and `/usr/share/sddm/themes/lindroid-osk/`.

## 4. Additional Systemd Drop-Ins, Shims & User Units
- **System drop-ins:** `/etc/systemd/system/pcscd.service.d/lindroid.conf` (`root`, `PrivateUsers=false`, `--disable-polkit`).
- **User drop-ins:** `/etc/systemd/user/pipewire.service.d/{lindroid.conf,fast-stop.conf}` (`/lindroid/audio_socket` wait + `2s` stop timeout), `/etc/systemd/user/plasma-kwin_wayland.service.d/lindroid.conf` (`O2ES`/hybris DRM flags + SDDM `kwin_wayland` handoff wait).
- **Additional user units & desktop entries:** `lindroid-kde-telephony.service`, `lindroid-contacts-sync.path`, `lindroid-calendar-sync.path`, `/usr/local/bin/gl4es`, `/usr/local/share/applications/supertuxkart.desktop`, and `/usr/local/src/lindroid-bridges/kamoso_devpath_shim.c`.

## 5. Apt Sources, Runtime Tuning & `/home/lindroid` Skeleton
- **Apt Repositories (`/etc/apt/`):** Preserve upstream `lindroid-production.list` untouched (required as-shipped to avoid apt GPG errors because the Lindroid signing key is unavailable) and add `/etc/apt/sources.list.d/debian.sources` (`trixie`, `trixie-updates`, `trixie-security` signed by `/usr/share/keyrings/debian-archive-keyring.gpg`).
- **System Tuning & Subsystems:** `/etc/pipewire/pipewire.conf.d/99-lindroid-quantum.conf`, `/etc/pipewire/pipewire-pulse.conf.d/99-lindroid-volume.conf`, `/etc/systemd/system/sys-fs-bpf.mount`, `/etc/sysctl.d/30-lxc-inotify.conf`, `/etc/tmpfiles.d/lindroid-vt.conf`, `/etc/polkit-1/rules.d/50-pcscd-lindroid.rules`, `/etc/reader.conf` + `/etc/reader.conf.d/lindroid-nfc.conf`, `/etc/xdg/kwinrc`, and `/etc/lindroid/{call-screener.conf,call-blacklist.txt}`.
- **User Skeleton (`/home/lindroid/`):** Pre-create standard XDG directories (`Desktop`, `Documents`, `Downloads`, `Music`, `Pictures`, `Videos`, `.local/share/contacts`, `.local/share/kpeoplevcard`, `.local/share/korganizer`, `.local/share/spacebar`, `.config/environment.d`) and deploy the minimal skeleton configs (`spacebarrc` MMS loopback settings, `defaultcalendarrc`, KDE/Breeze/KWin defaults, `Desktop/lindroid-phone.desktop`) from `container-extras/rootfs-overlay/home/lindroid/`.

- **KDE vs. Android Dialer & Modem-Shim Toggle (`lindroid-telephony-mode`):** Switches `SUPPRESS_DIALER` (`1`/`0`) and starts/stops `lindroid-modem-bridge.service`, updating the KDE desktop title/icon (`Telephony: KDE` vs `Telephony: Android`) alongside a static panel/menu toggle icon (`lindroid-tel-toggle`), and accessible from `LauncherActivity`, `PowerDialogActivity`, and KDE.

- **`gnome-calls` & Global GTK3/GTK4 Wayland/DPI Integration (`lindroid-contacts-sync`, `lindroid-modem-bridge.py`, `gtk-4.0/gtk.css`, `plasma-plasmashell.service.d`):** Exposes `/org/freedesktop/ModemManager1/Modem/0` (`Modem.Voice` + `CallWaitingQuery`) cleanly for `gnome-calls`, sets `QT_QUICK_BACKEND=software` on `plasma-plasmashell` (avoiding `libhybris` `QSGRenderThread` faults while keeping `kwin_wayland` and all apps hardware-accelerated) + `OOMScoreAdjust=-900` on `user@1000.service`, disables Akonadi/`kalendarac` autostart, masks `console-getty`/`getty@tty1`, scales GTK3/GTK4 decorations & controls dynamically from KDE `kcmfonts` `forceFontDPI`, and syncs Android contacts into Evolution Data Server (`EBookClient`) alongside KDE `kpeoplevcard`.

- **Dual KDE/GNOME Dialer Support (`plasma-dialer` & `gnome-calls`):** Both `plasma-dialer` and `gnome-calls` are included in `docs/debian-manual-packages.txt` against `/org/freedesktop/ModemManager1/Modem/0` (`lindroid-modem-bridge.py`) and Evolution Data Server / `kpeoplevcard` contacts (`lindroid-contacts-sync`).
