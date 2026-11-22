#!/bin/sh

# 1. Apply Android 17 netd BPF UID permissions & allowlist (requires /sys/fs/bpf bind-mounted in LXC config)
if [ -x /usr/local/sbin/wd_bpf_uid_perm ]; then
    /usr/local/sbin/wd_bpf_uid_perm >/dev/null 2>&1 || true
fi

# 2. Configure host-shared xtables (must use iptables-legacy to match Android netd)
IPT="/usr/sbin/iptables-legacy -w"
$IPT -C INPUT -i waydroid0 -j ACCEPT 2>/dev/null || \
    $IPT -I INPUT 1 -i waydroid0 -j ACCEPT 2>/dev/null || true
$IPT -C FORWARD -i waydroid0 -j ACCEPT 2>/dev/null || \
    $IPT -I FORWARD 1 -i waydroid0 -j ACCEPT 2>/dev/null || true
$IPT -C FORWARD -o waydroid0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT 2>/dev/null || \
    $IPT -I FORWARD 2 -o waydroid0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT 2>/dev/null || true
$IPT -t nat -C POSTROUTING -s 192.168.240.0/24 ! -d 192.168.240.0/24 -j MASQUERADE 2>/dev/null || \
    $IPT -t nat -I POSTROUTING 1 -s 192.168.240.0/24 ! -d 192.168.240.0/24 -j MASQUERADE 2>/dev/null || true

# 3. Configure Waydroid guest routing, DNS, and QUIC/UDP-443 fallback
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
