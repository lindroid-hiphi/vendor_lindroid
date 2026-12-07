#!/usr/bin/env python3
import os, socket, threading, time
import dbus, dbus.mainloop.glib
from gi.repository import GLib

dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
NL = chr(10)
lock = threading.Lock()
intent = ["poweroff"]

def trace(msg: str) -> None:
    try:
        ts = time.strftime("%H:%M:%S")
        with open("/var/log/lindroid-power.log", "a", encoding="utf-8") as f:
            f.write(f"{ts} [SYS] {msg}\n")
    except Exception:
        pass

def notify_android(action: str) -> None:
    trace(f"notify_android({action})")
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
            s.settimeout(2.0)
            s.connect("/lindroid/power_socket")
            s.sendall((action + NL).encode("ascii"))
    except Exception as e:
        trace(f"notify_android error: {e}")

trace("starting lindroid-power-watch")
mon_bus = dbus.SystemBus(private=True)
mon_obj = mon_bus.get_object("org.freedesktop.DBus", "/org/freedesktop/DBus")
dbus.Interface(mon_obj, "org.freedesktop.DBus.Monitoring").BecomeMonitor(
    dbus.Array([], signature="s"),
    dbus.UInt32(0)
)

def on_msg(conn, msg):
    mtype = msg.get_type()
    iface = msg.get_interface() or ""
    path = msg.get_path() or ""
    member = msg.get_member() or ""
    if mtype == 1 and any(k in (iface + path + member).lower() for k in ("reboot", "poweroff", "halt", "suspend", "sleep", "lock", "unit", "login1")):
        args = []
        try:
            args = [str(a) for a in msg.get_args_list()[:3]]
        except Exception:
            pass
        trace(f"CALL iface={iface} path={path} member={member} args={args}")
        if member.startswith("Reboot") or (member == "StartUnit" and args and "reboot" in args[0]):
            with lock:
                intent[0] = "reboot"
            trace("-> intent set to reboot")
        elif member.startswith("PowerOff") or member.startswith("Halt") or (member == "StartUnit" and args and ("poweroff" in args[0] or "halt" in args[0])):
            with lock:
                intent[0] = "poweroff"
            trace("-> intent set to poweroff")
        elif member.startswith("Suspend") or member.startswith("Hibernate"):
            notify_android("CONTAINER_SLEEP")
        elif member.startswith("Suspend") or member.startswith("Hibernate"):
            notify_android("CONTAINER_SLEEP")
    return dbus.lowlevel.HANDLER_RESULT_HANDLED

mon_bus.add_message_filter(on_msg)

bus = dbus.SystemBus()
login1 = bus.get_object("org.freedesktop.login1", "/org/freedesktop/login1")
fd_holder = [dbus.Interface(login1, "org.freedesktop.login1.Manager").Inhibit(
    "shutdown", "LindroidPowerBridge", "Notify Android before Wayland teardown", "delay"
)]

def on_prepare_for_shutdown(active):
    trace(f"PrepareForShutdown({active}) intent={intent[0]}")
    if active:
        with lock:
            act = intent[0]
        notify_android(act)
        time.sleep(0.3)
        if fd_holder[0] is not None:
            os.close(fd_holder[0].take())
            fd_holder[0] = None

bus.add_signal_receiver(
    on_prepare_for_shutdown,
    signal_name="PrepareForShutdown",
    dbus_interface="org.freedesktop.login1.Manager",
)

GLib.MainLoop().run()
