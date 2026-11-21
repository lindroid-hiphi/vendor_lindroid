#!/system/bin/sh
set -eu

IMG_PATH="/data/lindroid/lxc.img"
MOUNT_DIR="/data/lindroid/lxc"
IMG_SIZE="32G"

mkdir -p /data/lindroid "${MOUNT_DIR}"

# 1. Create and format sparse ext4 image on first boot if missing
if [ ! -f "${IMG_PATH}" ]; then
    /system/bin/truncate -s "${IMG_SIZE}" "${IMG_PATH}"
    /system/bin/mkfs.ext4 -F "${IMG_PATH}"
fi

# 2. Mount onto /data/lindroid/lxc in init's root mount namespace if not mounted
if ! /system/bin/grep -qs " ${MOUNT_DIR} " /proc/mounts; then
    /system/bin/mount -t ext4 -o loop,rw,noatime "${IMG_PATH}" "${MOUNT_DIR}"
fi

# 3. Ensure required LXC directory hierarchy exists on the ext4 volume
for sub in log run rootfs rootfs_ro container hooks; do
    /system/bin/mkdir -p "${MOUNT_DIR}/${sub}"
    /system/bin/chown system:system "${MOUNT_DIR}/${sub}"
    /system/bin/chmod 0770 "${MOUNT_DIR}/${sub}"
done

# 4. Apply Waydroid/Lindroid BPF & NAT network hook if installed on LXC volume
if [ -x "${MOUNT_DIR}/hooks/waydroid-net-hook.sh" ]; then
    (
        sleep 10
        "${MOUNT_DIR}/hooks/waydroid-net-hook.sh" >/dev/null 2>&1 || true
    ) &
fi
