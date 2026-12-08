#!/bin/sh
set -e

mount -o remount,rw /sys/fs/cgroup 2>/dev/null || true

for ctrl in cpu cpuacct; do
    if [ -L "/sys/fs/cgroup/$ctrl" ]; then
        rm -f "/sys/fs/cgroup/$ctrl"
        mkdir -p "/sys/fs/cgroup/$ctrl"
        mount --bind /sys/fs/cgroup/cpu,cpuacct "/sys/fs/cgroup/$ctrl"
    fi
done

if [ -d /sys/fs/cgroup/cpuset ]; then
    CPUS=$(cat /sys/fs/cgroup/cpuset/cpus 2>/dev/null || cat /sys/fs/cgroup/cpuset/cpuset.cpus 2>/dev/null || echo "0-7")
    MEMS=$(cat /sys/fs/cgroup/cpuset/mems 2>/dev/null || cat /sys/fs/cgroup/cpuset/cpuset.mems 2>/dev/null || echo "0")

    if mountpoint -q /sys/fs/cgroup/cpuset; then
        umount -l /sys/fs/cgroup/cpuset 2>/dev/null || true
    fi

    mount -t tmpfs -o mode=755 cgroup_cpuset /sys/fs/cgroup/cpuset
    echo "$CPUS" > /sys/fs/cgroup/cpuset/cpuset.cpus
    echo "$MEMS" > /sys/fs/cgroup/cpuset/cpuset.mems
    echo 1 > /sys/fs/cgroup/cpuset/cgroup.clone_children
    touch /sys/fs/cgroup/cpuset/tasks /sys/fs/cgroup/cpuset/cgroup.procs
fi
