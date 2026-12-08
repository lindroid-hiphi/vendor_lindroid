# Flashlight & Camera Bridges (`flashlight_socket`, `camera0_socket`, `camera1_socket`)

## 1. Flashlight / Torch Bridge (`flashlight_socket`)
- **Android (`FlashlightSocketServer.java`):** Listens on `/data/lindroid/mnt/flashlight_socket`, queries rear camera unit with `CameraCharacteristics.FLASH_INFO_AVAILABLE`, registers `CameraManager.TorchCallback` to track torch state, and toggles `CameraManager.setTorchMode(cameraId, enabled)` on `ON` / `OFF` / `TOGGLE` / `STATUS` commands.
- **Container (`lindroid-torch`, `lindroid-boot-sync.sh`):** CLI wrapper that sends torch commands over `/lindroid/flashlight_socket` and sets `chmod 0666` on `/sys/class/leds/led:torch_*/brightness` and `/sys/class/leds/led:switch_*/brightness` at boot.

## 2. Camera2 V4L2 Loopback Bridge (`camera0_socket`, `camera1_socket`)
- **Android (`CameraSocketServer.java`):** Exposes rear (`LENS_FACING_BACK` -> `camera0_socket`) and front (`LENS_FACING_FRONT` -> `camera1_socket`) Camera2 pipelines with full-width portrait center-crop, ISP warmup alignment, and foreground lifecycle awareness (`DisplayActivity` -> `HardwareService.notifyAppForegrounded()`).
- **Container (`lindroid-camera-bridge.c` -> `lindroid-camera-bridge`, `lindroid-camera-bridge@.service`, `lindroid-cam-sync.sh`, `51-ignore-waydroid-cams.conf`):** Streams Android camera frames into `v4l2loopback` video devices inside the container and hides stale Waydroid virtual camera nodes via udev (`ENV{ID_V4L_CAPABILITIES}=""`).

### GStreamer / PipeWire Camera Path Shim (`kamoso_devpath_shim.c`)
- `LD_PRELOAD` shim intercepting `gst_structure_get_string()` and `gst_structure_get_value()` to fall back from `"device.path"` to `"api.v4l2.path"`, allowing PipeWire-backed GStreamer apps (such as Kamoso) to open `v4l2loopback` nodes.
