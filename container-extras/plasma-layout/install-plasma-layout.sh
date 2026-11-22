#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE}")" && pwd)"

ldb "su - lindroid -c 'XDG_RUNTIME_DIR=/run/user/1000 systemctl --user stop plasma-plasmashell.service 2>/dev/null || killall plasmashell 2>/dev/null || true'"
ldb "mkdir -p /home/lindroid/.config/environment.d"
for f in kdeglobals kcmfonts breezerc kcminputrc plasmashellrc plasma-org.kde.plasma.desktop-appletsrc kwinoutputconfig.json; do
    [ -s "$DIR/config/$f" ] && ldb "cat > /home/lindroid/.config/$f" < "$DIR/config/$f"
done
ldb "cat > /home/lindroid/.config/environment.d/90-hidpi-fonts.conf" < "$DIR/config/environment.d/90-hidpi-fonts.conf"
[ -s "$DIR/Xresources" ] && ldb "cat > /home/lindroid/.Xresources" < "$DIR/Xresources"
ldb "chown -R lindroid:lindroid /home/lindroid/.config /home/lindroid/.Xresources"
ldb "su - lindroid -c 'XDG_RUNTIME_DIR=/run/user/1000 WAYLAND_DISPLAY=wayland-0 DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus systemctl --user start plasma-plasmashell.service 2>/dev/null || true'"
