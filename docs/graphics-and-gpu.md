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
