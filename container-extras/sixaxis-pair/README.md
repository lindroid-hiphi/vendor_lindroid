# Sixaxis / DualShock 3 USB OTG Pairing Tool (`sixpair-hidraw`)

Pairs Sony PlayStation 3 Sixaxis / DualShock 3 controllers to the Android host Bluetooth adapter over USB-C OTG using Linux `hidraw` feature reports (`0xf2`, `0xf4`, `0xf5`).

## Build (static arm64)

```bash
gcc -O2 -static sixpair_hidraw.c -o sixpair-hidraw
```

## Usage

1. Switch `adb` to TCP/IP (`adb tcpip 5555 && adb connect <PHONE_IP>:5555`) so the USB-C port is free for OTG.
2. Push the prebuilt binary to the host device:
   ```bash
   adb push sixpair-hidraw /data/local/tmp/sixpair-hidraw
   adb shell chmod 755 /data/local/tmp/sixpair-hidraw
   ```
3. Plug each Sixaxis / DualShock 3 controller into USB-C OTG and write the phone's Bluetooth MAC address:
   ```bash
   BT_MAC=\$(adb shell settings get secure bluetooth_address | tr -d \('\r'\))
   adb shell "/data/local/tmp/sixpair-hidraw /dev/hidraw0 \$BT_MAC"
   ```
4. Unplug the controller and press the **PS button**.

## Notes

- Requires `CONFIG_HIDRAW=y`, `CONFIG_HID_SONY=y`, and `CONFIG_SONY_FF=y` in the host kernel.
- Requires the `packages/modules/Bluetooth` interop patch (`[INTEROP_DISABLE_AUTH_FOR_HID_POINTING]` in `interop_database.conf` + `hidh_conn.cc`) so Android accepts incoming unauthenticated L2CAP HID channels (`PSM 0x0011` / `0x0013`) from Sony controller OUIs (`04:76:6E`, `00:1B:FB`, `00:19:C1`, `00:26:5C`) without demanding legacy PIN pairing.
