#!/bin/sh

for PAIR in "10:Lindroid Rear Camera" "11:Lindroid Front Camera" "12:Waydroid Rear Camera" "13:Waydroid Front Camera"; do
    N=$(echo "$PAIR" | cut -d: -f1)
    LABEL=$(echo "$PAIR" | cut -d: -f2)
    DEV_IDS=$(cat "/sys/devices/virtual/video4linux/video$N/dev" 2>/dev/null || true)
    [ -n "$DEV_IDS" ] || continue
    MAJ=$(echo "$DEV_IDS" | cut -d: -f1)
    MIN=$(echo "$DEV_IDS" | cut -d: -f2)

    CUR_RDEV=$(stat -c "%t:%T" "/dev/video$N" 2>/dev/null || echo "")
    WANT_HEX=$(printf "%x:%x" "$MAJ" "$MIN")
    if [ "$CUR_RDEV" != "$WANT_HEX" ]; then
        umount "/dev/video$N" 2>/dev/null || true
        rm -f "/dev/video$N"
        mknod "/dev/video$N" c "$MAJ" "$MIN"
    fi
    chown 1000:1006 "/dev/video$N" 2>/dev/null || true
    chmod 0666 "/dev/video$N"

    mkdir -p /run/udev/data
    cat << UDEV > "/run/udev/data/c$MAJ:$MIN"
I:1000000
E:DEVNAME=/dev/video$N
E:SUBSYSTEM=video4linux
E:ID_V4L_VERSION=2
E:ID_V4L_PRODUCT=$LABEL
E:ID_V4L_CAPABILITIES=:capture:
G:seat
G:uaccess
UDEV
done

systemctl restart --no-block lindroid-camera-bridge@0.service lindroid-camera-bridge@1.service lindroid-camera-bridge@2.service lindroid-camera-bridge@3.service 2>/dev/null || true
