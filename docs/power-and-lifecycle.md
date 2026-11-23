# Container Power & Display Lifecycle (`power_socket`)

- **Android Socket:** `/data/lindroid/mnt/power_socket` (`AF_UNIX`, `SOCK_STREAM`, mode `0666`)
- **Container Path:** `/lindroid/power_socket`
- **Host Implementation:** `PowerSocketServer.java` + `DisplayActivity.java` (`LindroidUI`)
- **Container Service:** `/usr/local/bin/lindroid-power-watch.py` (`lindroid-power-watch.service`)

## How It Works (Event-Driven, Zero Polling)
1. `lindroid-power-watch.service` monitors system D-Bus (`org.freedesktop.login1.Manager` `PowerOff` / `Reboot` method calls) via `dbus-monitor`.
2. When KDE Plasma's **Shut Down** or **Reboot** button is confirmed, `lindroid-power-watch.py` immediately sends `poweroff\n` or `reboot\n` to `/lindroid/power_socket` before `systemd` stalls on LXC bind-mount unmounts.
3. `DisplayActivity` receives the callback:
   - **`poweroff` (or Back-button Yes):** Stops `HardwareService`, calls `ContainerManager.stop()`, and removes all `LindroidUI` tasks (`ActivityManager.removeTask` + `REMOVE_TASKS` permission) from Android Recents.
   - **`reboot` (or Back-button Reboot):** Rebuilds the `SurfaceView` log canvas, stops/restarts `HardwareService` and the container cleanly inside the existing window.
4. **Display Wake on Resume / Unlock:** `DisplayActivity.onWindowFocusChanged(true)` and `applySurfaceChanges()` pulse `nativeSetAppForeground` and send a 1px pointer wake nudge so KWin/EVDI renders immediately after returning from background or waking from lockscreen.
