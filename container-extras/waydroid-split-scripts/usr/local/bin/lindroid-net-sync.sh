#!/bin/sh

# 1. Apply Android 17 netd BPF UID permissions & allowlist (requires /sys/fs/bpf mounted at /mnt/bpf in LXC config)
if [ -x /usr/local/sbin/wd_bpf_uid_perm ]; then
    /usr/local/sbin/wd_bpf_uid_perm >/dev/null 2>&1 || true
fi

# 2. Ensure per-interface IPv4 forwarding and routing rules survive Android netd updates
sysctl -w net.ipv4.ip_forward=1 >/dev/null 2>&1 || true
sysctl -w net.ipv4.conf.all.forwarding=1 >/dev/null 2>&1 || true
sysctl -w net.ipv4.conf.waydroid0.forwarding=1 >/dev/null 2>&1 || true
sysctl -w net.bridge.bridge-nf-call-iptables=0 >/dev/null 2>&1 || true

GW_LINE=$(ip route show table all | awk '/default via/ && (/wlan0/ || /rmnet_data/) {print $3, $5; exit}')
if [ -n "$GW_LINE" ]; then
    set -- $GW_LINE
    ip route replace default via "$1" dev "$2" 2>/dev/null || true
fi
ip rule show | grep -q "^94:.*from 192.168.240.0/24 lookup main" || \
    ip rule add pref 94 from 192.168.240.0/24 lookup main 2>/dev/null || true

# 3. Stamp waydroid0 packets with active Android netd NETID | PERMISSION_SYSTEM (0x20000 | netid) & MASQUERADE
IPT="/usr/sbin/iptables-legacy -w"
ACTIVE_MARK=$(ip rule show | awk '/fwmark 0x100[0-9a-f]+\/0x1ffff iif lo lookup / && $NF != "97" {
    for (i = 1; i <= NF; i++) {
        if ($i == "fwmark") {
            val = $(i + 1);
            sub(/\/0x1ffff$/, "", val);
            sub(/^0x1/, "0x2", val);
            print val;
            exit;
        }
    }
}')
[ -n "$ACTIVE_MARK" ] || ACTIVE_MARK="0x20064"

CUR_MARK=$($IPT -t mangle -S PREROUTING 2>/dev/null | awk '/-i waydroid0 -j MARK/ {print $NF; exit}')
if [ "$CUR_MARK" != "$ACTIVE_MARK/0xffffffff" ]; then
    [ -n "$CUR_MARK" ] && $IPT -t mangle -D PREROUTING -i waydroid0 -j MARK --set-xmark "$CUR_MARK" 2>/dev/null || true
    $IPT -t mangle -I PREROUTING 1 -i waydroid0 -j MARK --set-xmark "$ACTIVE_MARK/0xffffffff" 2>/dev/null || true
fi

$IPT -t nat -C POSTROUTING -s 192.168.240.0/24 ! -d 192.168.240.0/24 -j MASQUERADE 2>/dev/null || \
    $IPT -t nat -I POSTROUTING 1 -s 192.168.240.0/24 ! -d 192.168.240.0/24 -j MASQUERADE 2>/dev/null || true

# 4. Configure Waydroid guest routing, DNS, and QUIC/UDP-443 fallback
waydroid shell -- sh -c '
chmod 0666 /dev/socket/dnsproxyd 2>/dev/null || true
sysctl -w net.ipv6.conf.all.disable_ipv6=1 >/dev/null 2>&1 || true
settings delete global http_proxy 2>/dev/null || true
settings delete global global_http_proxy_host 2>/dev/null || true
settings delete global global_http_proxy_port 2>/dev/null || true
settings put global private_dns_mode off
iptables -t filter -C OUTPUT -d 192.168.240.1 -j ACCEPT 2>/dev/null || iptables -t filter -I OUTPUT 1 -d 192.168.240.1 -j ACCEPT 2>/dev/null || true
iptables -t filter -C OUTPUT -p udp --dport 443 -j REJECT 2>/dev/null || iptables -t filter -A OUTPUT -p udp --dport 443 -j REJECT 2>/dev/null || true
iptables -t nat -F OUTPUT 2>/dev/null || true
iptables -t nat -A OUTPUT -d 192.168.240.0/24 -j RETURN 2>/dev/null || true
iptables -t nat -A OUTPUT -d 127.0.0.0/8 -j RETURN 2>/dev/null || true
' 2>/dev/null || true
