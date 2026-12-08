# Camera, Sensors & Audio Bridges

## 1. Camera (`camera0_socket` / `camera1_socket`)
- **Sockets:** `/lindroid/camera0_socket` (rear) -> `/dev/video10` (YU12) & `/dev/video12` (MJPG); `/lindroid/camera1_socket` (front) -> `/dev/video11` (YU12) & `/dev/video13` (MJPG)
- **Protocol:** `CameraSocketServer.java` broadcasts hardware capabilities (`LCAP` packet with supported `YUV_420_888` resolutions and AE FPS ranges) on connect, saved to `/run/lindroid/video10.caps` / `video11.caps`. `lindroid-camera-bridge` negotiates requested resolution/FPS (`LREQ` packet) when an app opens V4L2, keeping a `3000 ms` warm idle grace so switching cameras in Kamoso/OBS/browsers never races Camera2 HAL teardown.
- **Standard Debian tools:** `v4l2-ctl --list-devices`, `kamoso`, PipeWire (`wpctl status`), Firefox/Chromium WebRTC.

## 2. Sensors (`sensor_socket`)
- **Socket:** `/lindroid/sensor_socket` (`AF_UNIX`, `SOCK_SEQPACKET`)
- **Behavior:** `SensorSocketServer.java` registers Android hardware sensors (`ACCELEROMETER`, `MAGNETIC_FIELD`, `ORIENTATION`, `GYROSCOPE`, `LIGHT`, `PRESSURE`, `PROXIMITY`, `STEP_COUNTER`) only when a container bridge client is connected.

## 3. Audio (`audio_socket`)
- **Socket:** `/lindroid/audio_socket` (`AF_UNIX`, `SOCK_SEQPACKET`)
- **Behavior:** `AudioSocketServer.java` bridges 48 kHz stereo PCM playback (`0x01` prefix -> `AudioTrack`) and 48 kHz mono mic capture (`0x02` prefix <- `AudioRecord`) to PipeWire/PulseAudio inside the container.

## PipeWire Startup & Teardown Drop-Ins (`/etc/systemd/user/pipewire.service.d/`)
- `lindroid.conf`: `ExecStartPre` waits up to 5s (`50 x 0.1s`) for `/lindroid/audio_socket` before starting PipeWire so `module-lindroid-audio` never races container startup.
- `fast-stop.conf`: Sets `TimeoutStopSec=2s` so container shutdown and reboot complete promptly.
