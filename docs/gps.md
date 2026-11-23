# GPS / NMEA 0183 Bridge (`gps_socket`)

- **Android Socket:** `/data/lindroid/mnt/gps_socket` (`AF_UNIX`, `SOCK_STREAM`, mode `0666`)
- **Container Path:** `/lindroid/gps_socket`
- **Host Implementation:** `GpsSocketServer.java` (`HardwareService` in `LindroidUI`)
- **Container Services:** `lindroid-gps-pty.service` + `gpsd.socket` (`gpsd.service.d/lindroid.conf`) + `geoclue.service`

## Behavior & Power Management
- **Zero idle drain:** `GpsSocketServer` only registers `LocationManager` (`FUSED_PROVIDER`, `GPS_PROVIDER`, and `OnNmeaMessageListener`) when at least one client is connected to `/lindroid/gps_socket`.
- **Hardware NMEA + Mock Location Support:** Streams raw hardware NMEA sentences verbatim; if hardware NMEA is silent for >1.5s (such as when using an Android mock/spoofed location provider), synthesizes valid checksummed `$GPRMC` and `$GPGGA` sentences from `Location` updates.
- **On-Demand Container Activation:** `gpsd.socket` listens on `127.0.0.1:2947` and spawns `lindroid-gps-pty.service` (`StopWhenUnneeded=yes`, bridging `/lindroid/gps_socket` to `/dev/lindroid-gps` via `socat`) only when a Linux client queries `gpsd`.

## Debian / Desktop Tooling Integration
- **Verify live NMEA stream:** `gpspipe -r 127.0.0.1:2947`
- **Interactive terminal monitor:** `cgps 127.0.0.1:2947` or `gpsmon 127.0.0.1:2947`
- **Desktop apps (KDE Marble, KStars, Firefox/Chromium GeoClue):** `geoclue.service` automatically reads from `gpsd` on `localhost:2947`.
- **Waydroid GPS passthrough:** Bind `/dev/lindroid-gps` into Waydroid's LXC config or feed Waydroid's GNSS HAL from `127.0.0.1:2947`.
