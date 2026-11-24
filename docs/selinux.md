# SELinux Policy Architecture (`perspectived` & `lindroid_domain`)

## Overview
All processes inside the Debian LXC container inherit the `u:r:perspectived:s0` SELinux domain under the host Android kernel policy.

## Policy Split
1. **`system/sepolicy` (`lindroid_domain` attribute):**
   - Declares `attribute lindroid_domain;` in `public/attributes` and `private/attributes`.
   - Carves out `-lindroid_domain` from AOSP `neverallow` assertions in `private/domain.te`, `private/coredomain.te`, `private/shell.te`, `private/bpfloader.te`, `private/bpfdomain.te`, and `private/hal_graphics_allocator.te` so container `systemd`, `udev`, `mount`, `ptrace`, `binfmt_misc`, `bpf`, and Mesa/Adreno DMA-BUF operations pass `checkpolicy` without violations.
2. **`vendor/lindroid/sepolicy/` (`perspectived.te` & `file_contexts`):**
   - Labels `/system_ext/bin/lindroid-mount-lxc.sh` as `perspectived_exec` and `/dev/dri/renderD129` as `gpu_device`.
   - Grants `perspectived` container mount/namespace, `devpts` (`allowxperm` ioctls), `unlabeled` overlayfs rootfs, `tmpfs`, `sysfs_type`, `dmabuf_heap_device_type`, socket, and `hwservicemanager` permissions, with `dontaudit` on host-only `mnt_vendor_file` `MS_SLAVE` sweeps.
3. **Device-Specific Vendor HAL (`device/motorola/sm8475-common/sepolicy/private/perspectived.te`):**
   - Grants `hal_client_domain(perspectived, vendor_hal_qspmhal)` for Mesa/Qt QSPM HwBinder queries.
