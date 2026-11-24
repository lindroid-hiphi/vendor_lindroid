# Fingerprint / Biometric Bridge (`biometric_socket`)

- **Android Socket:** `/data/lindroid/mnt/biometric_socket` (`AF_UNIX`, `SOCK_STREAM`, mode `0666`)
- **Container Path:** `/lindroid/biometric_socket`
- **Host Implementation:** `BiometricSocketServer.java` + `BiometricPromptActivity.java` (`HardwareService` in `LindroidUI`, backed by `BiometricManager` / `BiometricPrompt`)
- **Container CLI & Daemon:** `/usr/local/bin/lindroid-fprint` and `/usr/local/sbin/lindroid-fprintd.py` (`lindroid-fprintd.service`)

## Protocol & Commands
Send one UTF-8 line per request; server replies with a single-line JSON response:
- `status` -> `{"ok":true,"enrolled":true,"code":0}` (queries `BiometricManager.canAuthenticate(BIOMETRIC_STRONG)`)
- `auth [reason]` -> Opens transparent `BiometricPromptActivity` to trigger the Android system biometric prompt (side power-button capacitive sensor on `hiphi`) and returns `{"ok":true,"authenticated":true}` on match or `{"ok":false,"authenticated":false,"error":"..."}` on failure/cancel/timeout (`30s`).

## Debian / PAM / KDE Plasma Integration
- **CLI testing:**
  - `lindroid-fprint status`
  - `lindroid-fprint auth "Unlock session"`
- **Standard Linux `fprintd` D-Bus & PAM (`libpam-fprintd`):**
  - `lindroid-fprintd.service` exposes `net.reactivated.Fprint` (`/net/reactivated/Fprint/Manager` and `/net/reactivated/Fprint/Device/0`) on the container's system D-Bus (`etc/dbus-1/system.d/net.reactivated.Fprint.conf`).
  - With `libpam-fprintd` enabled (`pam-auth-update --enable fprintd`), `sudo`, `polkit`, `fprintd-verify`, and KDE Plasma's lockscreen (`kscreenlocker`) automatically authenticate via the Android fingerprint sensor without re-enrolling prints inside the container.

## Persistent `pam-auth-update` Profile (Survives `apt-get upgrade`)
To ensure biometric authentication always runs **before** password authentication across `sddm`, `kde`, `sudo`, and `polkit`—and is not overwritten when `libpam-runtime` runs `pam-auth-update --package`—install `/usr/share/pam-configs/fprintd` with `Priority: 800` (higher than `unix` at `256`) and remove duplicate `pam_fprintd.so` lines from `/etc/pam.d/sddm` and `/etc/pam.d/kde`:

```ini
Name: Fingerprint authentication
Default: yes
Priority: 800
Auth-Type: Primary
Auth:
	[success=1 default=ignore]	pam_succeed_if.so use_authtok quiet
	[success=end default=ignore]	pam_fprintd.so max-tries=1 timeout=10
```

Then run `pam-auth-update --package` inside the container.
