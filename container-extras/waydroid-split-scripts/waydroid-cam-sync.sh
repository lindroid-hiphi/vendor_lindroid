#!/bin/sh
WPID=$(lxc-info -P /var/lib/waydroid/lxc -n waydroid -pH 2>/dev/null || pgrep -f "/system/bin/init" | head -n 1 || true)
[ -n "$WPID" ] || exit 0

for N in 12 13; do
    umount "/home/lindroid/.local/share/waydroid/data/.wd_video$N" 2>/dev/null || true
    rm -f "/home/lindroid/.local/share/waydroid/data/.wd_video$N"
    touch "/home/lindroid/.local/share/waydroid/data/.wd_video$N"
    mount --bind "/dev/video$N" "/home/lindroid/.local/share/waydroid/data/.wd_video$N"
done

nsenter -t "$WPID" -m -p -- /system/bin/sh -c '
for N in 10 11 12 13; do
    /system/bin/umount "/dev/video$N" 2>/dev/null || true
    /system/bin/rm -f "/dev/video$N" 2>/dev/null || true
done
for N in 12 13; do
    /system/bin/touch "/dev/video$N"
    /data/.wd_bind "/data/.wd_video$N" "/dev/video$N"
    /system/bin/chown 1000:1006 "/dev/video$N"
    /system/bin/chmod 0666 "/dev/video$N"
    /system/bin/chcon u:object_r:video_device:s0 "/dev/video$N" 2>/dev/null || true
done
'

waydroid shell -- sh -c '
stop vendor.gralloc-2-0
stop vendor.camera-provider-2-7-ext
stop cameraserver
' 2>/dev/null
systemctl restart lindroid-camera-bridge@2.service lindroid-camera-bridge@3.service 2>/dev/null || true
sleep 1
waydroid shell -- sh -c '
start vendor.gralloc-2-0
start vendor.camera-provider-2-7-ext
start cameraserver
' 2>/dev/null
