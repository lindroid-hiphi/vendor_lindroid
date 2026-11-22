#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

adb shell "mkdir -p /data/lindroid/lxc/hooks"
adb push "$DIR/wd_bpf_uid_perm" /data/lindroid/lxc/hooks/wd_bpf_uid_perm
adb push "$DIR/waydroid-net-hook.sh" /data/lindroid/lxc/hooks/waydroid-net-hook.sh
adb shell '
chmod 755 /data/lindroid/lxc/hooks/wd_bpf_uid_perm /data/lindroid/lxc/hooks/waydroid-net-hook.sh
chcon -R u:object_r:lindroid_file:s0 /data/lindroid/lxc/hooks
for LCFG in /data/lindroid/lxc/container/debian/config /data/lindroid/lxc/config; do
    if [ -f "$LCFG" ]; then
        grep -q "waydroid-net-hook.sh" "$LCFG" || echo "lxc.hook.start-host = /data/lindroid/lxc/hooks/waydroid-net-hook.sh" >> "$LCFG"
    fi
done
/data/lindroid/lxc/hooks/waydroid-net-hook.sh
'

ldb "cat > /tmp/wd_bpf_uid_perm.c && gcc -O2 /tmp/wd_bpf_uid_perm.c -o /usr/local/sbin/wd_bpf_uid_perm && chmod 755 /usr/local/sbin/wd_bpf_uid_perm && rm -f /tmp/wd_bpf_uid_perm.c" < "$DIR/wd_bpf_uid_perm.c"

ldb "cat > /usr/local/bin/lindroid-net-sync.sh && chmod 755 /usr/local/bin/lindroid-net-sync.sh" < "$DIR/lindroid-net-sync.sh"
ldb "cat > /usr/local/bin/lindroid-boot-sync.sh && chmod 755 /usr/local/bin/lindroid-boot-sync.sh" < "$DIR/lindroid-boot-sync.sh"
ldb << 'EOF'
grep -q "^persist.waydroid.fake_wifi=" /var/lib/waydroid/rootfs/vendor/build.prop || \
    echo "persist.waydroid.fake_wifi=*" >> /var/lib/waydroid/rootfs/vendor/build.prop
if ! grep -q "chmod 0666 /dev/socket/fwmarkd" /var/lib/waydroid/rootfs/system/etc/init/init.waydroid.rc; then
    sed -i '/chmod 0755 \/sys\/kernel\/debug\/tracing/a \    chmod 0666 /dev/socket/fwmarkd\n    chmod 0666 /dev/socket/dnsproxyd' /var/lib/waydroid/rootfs/system/etc/init/init.waydroid.rc
fi
systemctl restart lindroid-net-sync.service lindroid-boot-sync.service 2>/dev/null || true
EOF
