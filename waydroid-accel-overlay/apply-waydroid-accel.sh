#!/usr/bin/env bash
set -ex
DIR="$(cd "$(dirname "$0")" && pwd)"
cp -a "$DIR/rootfs/." /var/lib/waydroid/rootfs/
cp -a "$DIR/var-lib-waydroid/waydroid_base.prop" /var/lib/waydroid/waydroid_base.prop
cp -a "$DIR/var-lib-waydroid/lxc/waydroid/config" /var/lib/waydroid/lxc/waydroid/config
cp -a "$DIR/var-lib-waydroid/lxc/waydroid/config_nodes" /var/lib/waydroid/lxc/waydroid/config_nodes
chmod 0644 /var/lib/waydroid/rootfs/vendor/lib64/hw/vulkan.freedreno.so \
           /var/lib/waydroid/rootfs/vendor/lib64/hw/vulkan.pastel.so \
           /var/lib/waydroid/rootfs/vendor/lib64/hw/gralloc.default.so \
           /var/lib/waydroid/rootfs/vendor/lib/hw/gralloc.default.so \
           /var/lib/waydroid/rootfs/vendor/build.prop \
           /var/lib/waydroid/rootfs/vendor/waydroid.prop \
           /var/lib/waydroid/rootfs/system/etc/init/init.waydroid.rc \
           /var/lib/waydroid/rootfs/vendor/etc/init/init.waydroid.vendor.rc
