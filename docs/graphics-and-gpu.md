# Adreno GPU Acceleration (Turnip + Zink + Xwayland)

## Container `/etc/environment` Configuration
To enable hardware-accelerated Vulkan (Turnip) and desktop OpenGL 4.6 (Zink) inside the Debian LXC container without falling back to `llvmpipe`:

```ini
TU_DEBUG=noconform
LIBGL_DRIVERS_PATH=/usr/lib/aarch64-linux-gnu/dri
VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/freedreno_icd.json
GALLIUM_DRIVER=zink
LIBGL_DRI3_DISABLE=1
```

## Notes
- **Native Wayland (`kwin_wayland`, `vkcube`, Wayland apps):** Uses Turnip Vulkan (`/dev/kgsl-3d0`) + `evdi-lindroid` (`/dev/dri/renderD129`) directly with full DMA-BUF zero-copy presentation.
- **Xwayland GLX Apps (`glxgears`, legacy X11 OpenGL):** Xwayland's GLAMOR DRI3 prime import does not support Turnip UBWC tiled modifiers on `evdi-lindroid`, resulting in black X11 GLX windows unless `LIBGL_DRI3_DISABLE=1` is set in `/etc/environment`.

## KWin Wayland Compositor & `gl4es` Overrides
- **`/etc/systemd/user/plasma-kwin_wayland.service.d/lindroid.conf`:** Launches `kwin_wayland_wrapper --xwayland --no-global-shortcuts --no-lockscreen --inputmethod /usr/local/bin/maliit-keyboard-wayland --locale1` with `KWIN_COMPOSE=O2ES`, `GBM_BACKEND=hybris`, `EGL_PLATFORM=lindroid-drm`, `KWIN_DRM_DEVICES=/dev/dri/by-path/platform-evdi-lindroid.0-card`, `KWIN_DRM_NO_DIRECT_SCANOUT=1`, `KWIN_USE_BUFFER_AGE=0`, `KWIN_EXPLICIT_SYNC=0`, `KWIN_DRM_USE_MODIFIERS=0`, `KWIN_TRIPLE_BUFFER=1`, `UnsetEnvironment=HYBRIS_PATCH_TLS`, and an `ExecStartPre` wait loop for SDDM greeter `kwin_wayland` teardown on VT handoff.
- **`/usr/local/bin/gl4es`:** Wrapper exporting `LIBGL_ES=2`, `LD_LIBRARY_PATH=/usr/lib/aarch64-linux-gnu/gl4es`, and `__EGL_VENDOR_LIBRARY_FILENAMES=/usr/share/glvnd/egl_vendor.d/10_libhybris.json` for legacy OpenGL applications (e.g. `supertuxkart.desktop`).
