#!/bin/sh
/usr/local/bin/lindroid-cam-sync.sh
sleep 3
su - lindroid -c "XDG_RUNTIME_DIR=/run/user/1000 DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus systemctl --user restart wireplumber" 2>/dev/null || true
