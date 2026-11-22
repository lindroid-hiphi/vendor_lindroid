#!/bin/sh

/usr/local/bin/lindroid-cam-sync.sh host

WD_DONE=0
while true; do
    if waydroid status 2>/dev/null | grep -q "RUNNING"; then
        if [ "$WD_DONE" -eq 0 ]; then
            sleep 3
            /usr/local/bin/lindroid-net-sync.sh
            /usr/local/bin/lindroid-cam-sync.sh waydroid && WD_DONE=1
            su - lindroid -c "XDG_RUNTIME_DIR=/run/user/1000 DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus systemctl --user restart wireplumber" 2>/dev/null || true
        else
            /usr/local/bin/lindroid-net-sync.sh
        fi
    else
        WD_DONE=0
    fi
    sleep 4
done
