#!/bin/sh
set -e
python3 - << "PY"
import fcntl, os, struct
BINDER_CTL_ADD = 0xc1086201
os.makedirs("/dev/binderfs", exist_ok=True)
if not os.path.exists("/dev/binderfs/binder-control"):
    os.system("mount -t binder binder /dev/binderfs")
fd = os.open("/dev/binderfs/binder-control", os.O_RDONLY)
for name in [b"waydroid-binder", b"waydroid-hwbinder", b"waydroid-vndbinder"]:
    dev_path = f"/dev/binderfs/{name.decode()}"
    if not os.path.exists(dev_path):
        fcntl.ioctl(fd, BINDER_CTL_ADD, struct.pack("256sII", name, 0, 0))
    os.chmod(dev_path, 0o666)
os.close(fd)
PY
