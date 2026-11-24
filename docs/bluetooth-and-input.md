# Bluetooth Control Bridge (`bluetooth_socket`) & Gamepad Input

- **Android Socket:** `/data/lindroid/mnt/bluetooth_socket` (`AF_UNIX`, `SOCK_STREAM`, mode `0666`)
- **Container Path:** `/lindroid/bluetooth_socket`
- **Host Implementation:** `BluetoothSocketServer.java` (`HardwareService` in `LindroidUI`, invoking `IBluetoothManager` with `attributionTag="lindroid_bt"`)
- **Container CLI:** `/usr/local/bin/lindroid-bt`

## Protocol & Commands
Send one UTF-8 line per request; server replies with a single-line JSON response:
- `status` -> `{"ok":true,"enabled":true,"name":"...","discovering":false,"devices":[...]}`
- `enable` / `disable` -> Toggles Android Bluetooth via `IBluetoothManager`
- `scan [seconds]` -> Runs Bluetooth Classic/LE discovery (`1..20s`, default `5s`) and returns discovered devices (`address`, `name`, `rssi`, `bonded`)
- `devices` -> Lists paired/bonded devices (`address`, `name`, `connected`)
- `pair <MAC>` / `connect <MAC>` / `disconnect <MAC>` / `remove <MAC>` -> Manages device bonding and profile connections on the Android host

## Debian / Container Requirements & Gamepad Passthrough
- **Keep BlueZ & `systemd-rfkill` disabled/masked inside LXC:** Android (`com.android.bluetooth`) owns `hci0`. Keep `bluetooth.service` disabled and `systemd-rfkill.service` / `systemd-rfkill.socket` masked inside the container so LXC never soft-blocks `/sys/class/rfkill/rfkill0`.
- **Host `/dev/ttyHS0` ueventd rule:** `ueventd.rc` must set `/dev/ttyHS0 0660 bluetooth net_bt` so uevents triggered during container boot or BT toggles never reset `/dev/ttyHS0` to `0600 root:root`.
- **Gamepad / Sixaxis Passthrough:** Paired Bluetooth controllers appear as native Linux kernel `/dev/input/event*` and `/dev/input/js*` devices bind-mounted into the container, usable directly by SDL2, SuperTuxKart, and RetroArch.
