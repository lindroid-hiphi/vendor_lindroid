#!/bin/sh
# Wait briefly for waydroid0 bridge to exist
for i in 1 2 3 4 5; do
    ip link show waydroid0 >/dev/null 2>&1 && break
    sleep 1
done

ip addr replace 192.168.240.1/24 dev waydroid0 2>/dev/null || true
ip link set waydroid0 up 2>/dev/null || true

pkill -f "dnsmasq.*waydroid0" 2>/dev/null || true
dnsmasq --interface=waydroid0 --bind-interfaces --listen-address=192.168.240.1 \
  --dhcp-range=192.168.240.10,192.168.240.200,255.255.255.0,12h \
  --dhcp-option=option:router,192.168.240.1 \
  --dhcp-option=option:dns-server,192.168.240.1 \
  --server=8.8.8.8 --server=1.1.1.1 --no-resolv

pkill -f "tinyproxy" 2>/dev/null || true
tinyproxy -c /etc/tinyproxy/tinyproxy.conf
