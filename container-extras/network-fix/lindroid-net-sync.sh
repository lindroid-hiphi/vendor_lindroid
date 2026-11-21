adbd is already running as root
#!/bin/sh
mountpoint -q /sys/fs/bpf || mount -t bpf bpffs /sys/fs/bpf 2>/dev/null || true
[ -x /usr/local/bin/wd_bpf_uid_perm ] && /usr/local/bin/wd_bpf_uid_perm >/dev/null 2>&1 || true

while true; do
    ip rule show | grep -q "^1:.*iif waydroid0 lookup main" || \
        ip rule add pref 1 iif waydroid0 lookup main 2>/dev/null || true
    ip rule show | grep -q "^2:.*from 192.168.240.0/24 lookup main" || \
        ip rule add pref 2 from 192.168.240.0/24 lookup main 2>/dev/null || true
    ip rule show | grep -q "^3:.*to 192.168.240.0/24 lookup main" || \
        ip rule add pref 3 to 192.168.240.0/24 lookup main 2>/dev/null || true
    ip rule show | grep -q "^10:.*from all lookup main" || \
        ip rule add pref 10 from all lookup main 2>/dev/null || true

    GW_LINE=$(ip route show table all | awk '/default via/ && (/wlan0/ || /rmnet_data/) {print $3, $5; exit}')
    if [ -n "$GW_LINE" ]; then
        set -- $GW_LINE
        ip route replace default via "$1" dev "$2" 2>/dev/null || true
    fi

    iptables-legacy -C INPUT -i waydroid0 -j ACCEPT 2>/dev/null || \
        iptables-legacy -I INPUT 1 -i waydroid0 -j ACCEPT 2>/dev/null || true
    iptables-legacy -C FORWARD -i waydroid0 -j ACCEPT 2>/dev/null || \
        iptables-legacy -I FORWARD 1 -i waydroid0 -j ACCEPT 2>/dev/null || true
    iptables-legacy -C FORWARD -o waydroid0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT 2>/dev/null || \
        iptables-legacy -I FORWARD 2 -o waydroid0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT 2>/dev/null || true
    iptables-legacy -t nat -C POSTROUTING -s 192.168.240.0/24 ! -d 192.168.240.0/24 -j MASQUERADE 2>/dev/null || \
        iptables-legacy -t nat -I POSTROUTING 1 -s 192.168.240.0/24 ! -d 192.168.240.0/24 -j MASQUERADE 2>/dev/null || true

    sleep 5
done
