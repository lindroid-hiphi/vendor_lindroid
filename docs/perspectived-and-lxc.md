# Native `perspectived`, AIDL & LXC Runtime Changes (Android 17)

Summary of native C++, AIDL, and LXC runtime changes on top of `origin/lindroid-21` (`448abc3`):

- **AIDL (`interfaces/composer`, `interfaces/perspective`):**
  - Updated `IComposer` to `android.hardware.graphics.common-V7`, added `IComposer.getUiRunning()`, and added `IComposerCallback.onAppForegroundChanged(sequenceId, display, foreground)` for DPMS / display-power state tracking.
  - Extended `IPerspective.start(id, capture_output)` and added `IPerspective.fetchLogs(id)` to stream live LXC console PTY output into `DisplayActivity` during container boot, reboot, and shutdown.
- **`perspectived` (`LXCContainerManager.cpp`, `perspectived.rc`):**
  - Allocates and polls LXC console PTY file descriptors (`console_getfd`) per container for `fetchLogs(id)`.
  - Sets `chown 1000:1000` and `chmod 0664` on `/sys/fs/cgroup/lxc.payload.<id>/cgroup.freeze` on container start so `DisplayActivity` (`system_app`) can freeze/thaw the container directly for instant sleep/wake.
  - Sends `SIGRTMIN+21` (systemd poweroff signal) to container `init_pid()` before `c->shutdown(c, 3)` and waits `350ms` for final systemd shutdown logs to drain before closing the console PTY.
  - Uncaps `pids.max` (`max`) in `/sys/fs/cgroup/system_ext/perspectived/pids.max` on service start.
- **LXC Storage & Device Mounts (`lxc/init.lindroid.rc`, `lxc/lindroid-mount-lxc.sh`, `lxc/template.sh`, `lindroid.mk`):**
  - Creates and loop-mounts a sparse `32G` ext4 image (`/data/lindroid/lxc.img`) onto `/data/lindroid/lxc` during `post-fs-data` (`lindroid_mount_lxc`) and in `template.sh` so container rootfs/overlayfs runs on native ext4 rather than Android FBE `/data`.
  - Bind-mounts `/dev/dri`, `/dev/dma_heap` (`c 249:* rwm`), `/dev/pvr_sync`, `/sys/fs/bpf`, and `/data/lindroid/mnt` -> `/lindroid`, and drops the obsolete bionic `libc.so` bind-mount.
  - Adds `Vendor_000a_Product_000d.idc` (`disabled.idc`) to prevent Android from consuming virtual Lindroid input devices.
