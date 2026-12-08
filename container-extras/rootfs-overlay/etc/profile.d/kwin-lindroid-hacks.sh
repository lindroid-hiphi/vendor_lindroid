export KWIN_COMPOSE=O2ES
export GBM_BACKEND=hybris
export __GLX_VENDOR_LIBRARY_NAME=libhybris
export __EGL_VENDOR_LIBRARY_FILENAMES=/usr/share/glvnd/egl_vendor.d/10_libhybris.json
export KWIN_DRM_DEVICES=/dev/dri/by-path/platform-evdi-lindroid.0-card
export EGL_PLATFORM=lindroid-drm
export KWIN_DRM_NO_AMS=1
export QT_IM_MODULE=wayland
export GSK_RENDERER=cairo
if [ -r "$HOME/.config/kcmfonts" ]; then
    _kde_dpi=$(sed -n "s/^forceFontDPI=//p" "$HOME/.config/kcmfonts" | head -n 1)
    if [ -n "$_kde_dpi" ] && [ "$_kde_dpi" -gt 0 ] 2>/dev/null; then
        export GDK_SCALE=$(python3 -c "print(max(1, int(int($_kde_dpi)//96)))")
        export GDK_DPI_SCALE=$(python3 -c "s=int($_kde_dpi)/96.0; i=max(1, int(s)); print(round(s/i, 3))")
    fi
fi
