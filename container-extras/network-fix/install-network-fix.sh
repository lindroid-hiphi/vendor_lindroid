#!/bin/bash
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE}")" && pwd)"

# 1. Ensure /sys/fs/bpf is bind-mounted into the live Lindroid container config
adb shell '
LCFG="/data/lindroid/lxc/container/d/config"
if [ -f "$LCFG" ]; then
    sed -i "/waydroid-net-hook\.sh/d" "$LCFG"
    grep -q "/sys/fs/bpf" "$LCFG" || echo "lxc.mount.entry = /sys/fs/bpf sys/fs/bpf none rbind,optional,rw,create=dir" >> "$LCFG"
fi
'

# 2. Compile & install wd_bpf_uid_perm inside the Lindroid container
ldb "cat > /tmp/wd_bpf_uid_perm.c && gcc -O2 /tmp/wd_bpf_uid_perm.c -o /usr/local/sbin/wd_bpf_uid_perm && chmod 755 /usr/local/sbin/wd_bpf_uid_perm && rm -f /tmp/wd_bpf_uid_perm.c" \
    < "$DIR/wd_bpf_uid_perm.c"

# 3. Install container sync scripts and restart systemd units
ldb "cat > /usr/local/bin/lindroid-net-sync.sh && chmod 755 /usr/local/bin/lindroid-net-sync.sh" < "$DIR/lindroid-net-sync.sh"
ldb "cat > /usr/local/bin/lindroid-boot-sync.sh && chmod 755 /usr/local/bin/lindroid-boot-sync.sh" < "$DIR/lindroid-boot-sync.sh"
if [ -f "$DIR/lindroid-cam-sync.sh" ]; then
    ldb "cat > /usr/local/bin/lindroid-cam-sync.sh && chmod 755 /usr/local/bin/lindroid-cam-sync.sh" < "$DIR/lindroid-cam-sync.sh"
fi

ldb << 'INNER_EOF'
systemctl daemon-reload
systemctl restart lindroid-net-sync.service lindroid-boot-sync.service 2>/dev/null || true
INNER_EOF
