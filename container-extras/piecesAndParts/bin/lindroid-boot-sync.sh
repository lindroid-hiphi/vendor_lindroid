#!/bin/sh
chmod 0666 /sys/class/leds/led:torch_*/brightness /sys/class/leds/led:switch_*/brightness 2>/dev/null || true
/usr/local/bin/lindroid-cam-sync.sh
rm -rf /home/lindroid/.local/state/wireplumber/* /home/lindroid/.config/pulse/* 2>/dev/null || true
sleep 2
su - lindroid -c "XDG_RUNTIME_DIR=/run/user/1000 DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus qdbus6 org.kde.kded6 /kded loadModule audioshortcuts 2>/dev/null || true; systemctl --user restart wireplumber pipewire-pulse.socket pipewire-pulse.service lindroid-volume" 2>/dev/null || true
