adbd is already running as root
#!/bin/sh

sync_v4l2_nodes() {
    for PAIR in "10:Lindroid Rear Camera" "11:Lindroid Front Camera"; do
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
}

sync_v4l2_nodes
systemctl restart lindroid-camera-bridge@0.service lindroid-camera-bridge@1.service 2>/dev/null || true

WD_DONE=0
while true; do
    if waydroid status 2>/dev/null | grep -q "RUNNING"; then
        D10=$(cat /sys/devices/virtual/video4linux/video10/dev 2>/dev/null || echo "81:0")
        D11=$(cat /sys/devices/virtual/video4linux/video11/dev 2>/dev/null || echo "81:1")
        if [ "$WD_DONE" -eq 0 ]; then
            sleep 3
            sync_v4l2_nodes
            systemctl restart lindroid-camera-bridge@0.service lindroid-camera-bridge@1.service
            sleep 1
            waydroid shell -- sh -c "
            for PAIR in '10:$D10' '11:$D11'; do
                N=\$(echo \"\$PAIR\" | cut -d: -f1)
                MAJ=\$(echo \"\$PAIR\" | cut -d: -f2)
                MIN=\$(echo \"\$PAIR\" | cut -d: -f3)
                umount \"/dev/video\$N\" 2>/dev/null || true
                rm -f \"/dev/video\$N\"
                mknod \"/dev/video\$N\" c \"\$MAJ\" \"\$MIN\"
                chown system:camera \"/dev/video\$N\"
                chmod 0666 \"/dev/video\$N\"
                chcon u:object_r:video_device:s0 \"/dev/video\$N\" 2>/dev/null || true
            done
            chmod 0666 /dev/socket/dnsproxyd 2>/dev/null || true
            sysctl -w net.ipv6.conf.all.disable_ipv6=1 >/dev/null 2>&1 || true
            settings delete global http_proxy 2>/dev/null || true
            settings delete global global_http_proxy_host 2>/dev/null || true
            settings delete global global_http_proxy_port 2>/dev/null || true
            settings put global private_dns_mode off
            stop vendor.camera-provider-2-7-ext
            stop cameraserver
            start vendor.camera-provider-2-7-ext
            start cameraserver
            " 2>/dev/null && WD_DONE=1
            su - lindroid -c "XDG_RUNTIME_DIR=/run/user/1000 DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus systemctl --user restart wireplumber" 2>/dev/null || true
        fi
        waydroid shell -- sh -c "
        iptables -t filter -C OUTPUT -d 192.168.240.1 -j ACCEPT 2>/dev/null || iptables -t filter -I OUTPUT 1 -d 192.168.240.1 -j ACCEPT 2>/dev/null || true
        iptables -t filter -C OUTPUT -p udp --dport 443 -j REJECT 2>/dev/null || iptables -t filter -A OUTPUT -p udp --dport 443 -j REJECT 2>/dev/null || true
            iptables -t nat -F OUTPUT 2>/dev/null || true
            iptables -t nat -A OUTPUT -d 192.168.240.0/24 -j RETURN 2>/dev/null || true
            iptables -t nat -A OUTPUT -d 127.0.0.0/8 -j RETURN 2>/dev/null || true
        fi
        " 2>/dev/null || true
    else
        WD_DONE=0
    fi
    sleep 4
done
