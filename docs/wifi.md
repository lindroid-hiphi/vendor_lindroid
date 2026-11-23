# Wi-Fi Control Bridge (`wifi_socket`)

- **Android Socket:** `/data/lindroid/mnt/wifi_socket` (`AF_UNIX`, `SOCK_STREAM`, mode `0666`)
- **Container Path:** `/lindroid/wifi_socket`
- **Host Implementation:** `WifiSocketServer.java` (`HardwareService` in `LindroidUI`, running as `android.uid.system`)
- **Container CLI:** `/usr/local/bin/lindroid-wifi`

## Protocol & Commands
Send one UTF-8 line per request; server replies with a single-line JSON response:
- `status` -> `{"ok":true,"enabled":true,"ssid":"...","bssid":"...","rssi":-52,"linkSpeedMbps":864,"freqMhz":5240,"ip":"192.168.1.119"}`
- `scan` -> Triggers `WifiManager.startScan()` and returns RSSI-sorted `networks` array (`ssid`, `bssid`, `rssi`, `freqMhz`, `capabilities`)
- `enable` / `disable` -> Toggles Android Wi-Fi radio (`WifiManager.setWifiEnabled`)
- `connect <ssid> <password>` (or `connect <ssid>` for open networks) -> Adds/enables network via `WifiManager`
- `disconnect` -> Disconnects current Wi-Fi network

## Debian / Desktop Tooling Integration
- **CLI usage:**
  - `lindroid-wifi status`
  - `lindroid-wifi scan`
  - `lindroid-wifi connect MySSID MyPassword`
  - `lindroid-wifi enable` / `lindroid-wifi disable`
- **Important:** Do **not** run `wpa_supplicant` or `iwd` directly inside the Debian container against `wlan0`; Android owns `wlan0` and routes container traffic over LXC networking. Use `lindroid-wifi` (or a NetworkManager dispatcher/plugin wrapping `lindroid-wifi`) so `wpa_supplicant` never suffers dual-client conflicts.
