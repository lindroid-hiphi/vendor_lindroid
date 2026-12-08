#!/usr/bin/env python3
import glob, os, pwd, struct, threading, time
import dbus

EV_KEY = 0x01
KEY_MUTE = 113
KEY_VOLUMEDOWN = 114
KEY_VOLUMEUP = 115
FMT = "llHHi"
SIZE = struct.calcsize(FMT)

def find_lindroid_kbd():
    for path in sorted(glob.glob("/sys/class/input/event*/device/name")):
        try:
            if open(path).read().strip().startswith("Lindroid-Keyboard"):
                ev = "/dev/input/" + path.split("/")[4]
                if os.path.exists(ev):
                    return ev
        except Exception:
            pass
    return None

def get_kmix_iface():
    pw = pwd.getpwnam("lindroid")
    os.seteuid(pw.pw_uid)
    try:
        os.environ["XDG_RUNTIME_DIR"] = f"/run/user/{pw.pw_uid}"
        os.environ["DBUS_SESSION_BUS_ADDRESS"] = f"unix:path=/run/user/{pw.pw_uid}/bus"
        bus = dbus.SessionBus()
        obj = bus.get_object("org.kde.kglobalaccel", "/component/kmix")
        return dbus.Interface(obj, "org.kde.kglobalaccel.Component")
    finally:
        os.seteuid(0)

kmix_ref = [None]
lock = threading.Lock()
held_action = [None]
held_gen = [0]

def invoke_kmix(action):
    with lock:
        for _ in range(2):
            try:
                if kmix_ref[0] is None:
                    kmix_ref[0] = get_kmix_iface()
                kmix_ref[0].invokeShortcut(action)
                return
            except Exception:
                kmix_ref[0] = None

def start_repeat(action):
    with lock:
        held_action[0] = action
        held_gen[0] += 1
        gen = held_gen[0]
    invoke_kmix(action)
    def worker():
        time.sleep(0.35)
        while True:
            with lock:
                if held_gen[0] != gen or held_action[0] != action:
                    return
            invoke_kmix(action)
            time.sleep(0.075)
    threading.Thread(target=worker, daemon=True).start()

def stop_repeat(action):
    with lock:
        if held_action[0] == action:
            held_action[0] = None
            held_gen[0] += 1

while True:
    dev = find_lindroid_kbd()
    if not dev:
        time.sleep(1.5)
        continue
    try:
        with open(dev, "rb") as f:
            while True:
                data = f.read(SIZE)
                if not data or len(data) < SIZE:
                    break
                _, _, etype, code, val = struct.unpack(FMT, data)
                if etype != EV_KEY:
                    continue
                if code == KEY_VOLUMEUP:
                    if val == 1:
                        start_repeat("increase_volume_small")
                    elif val == 0:
                        stop_repeat("increase_volume_small")
                elif code == KEY_VOLUMEDOWN:
                    if val == 1:
                        start_repeat("decrease_volume_small")
                    elif val == 0:
                        stop_repeat("decrease_volume_small")
                elif code == KEY_MUTE and val == 1:
                    invoke_kmix("mute")
    except Exception:
        stop_repeat("increase_volume_small")
        stop_repeat("decrease_volume_small")
        time.sleep(1.0)
