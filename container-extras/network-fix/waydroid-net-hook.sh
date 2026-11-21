#!/system/bin/sh
/data/lindroid/lxc/hooks/wd_bpf_uid_perm >/dev/null 2>&1 || true
/system/bin/iptables -C INPUT -i waydroid0 -j ACCEPT 2>/dev/null || /system/bin/iptables -I INPUT 1 -i waydroid0 -j ACCEPT
/system/bin/iptables -C FORWARD -i waydroid0 -j ACCEPT 2>/dev/null || /system/bin/iptables -I FORWARD 1 -i waydroid0 -j ACCEPT
/system/bin/iptables -C FORWARD -o waydroid0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT 2>/dev/null || /system/bin/iptables -I FORWARD 2 -o waydroid0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT
/system/bin/iptables -t nat -C POSTROUTING -s 192.168.240.0/24 ! -d 192.168.240.0/24 -j MASQUERADE 2>/dev/null || /system/bin/iptables -t nat -I POSTROUTING 1 -s 192.168.240.0/24 ! -d 192.168.240.0/24 -j MASQUERADE
