#!/usr/bin/env python3
import json
import socket
import threading
import dbus
import dbus.service
import dbus.mainloop.glib
from gi.repository import GLib

BUS_NAME = "net.reactivated.Fprint"
MGR_PATH = "/net/reactivated/Fprint/Manager"
DEV_PATH = "/net/reactivated/Fprint/Device/0"

def query_android(cmd):
    s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    s.settimeout(35.0)
    s.connect("/lindroid/biometric_socket")
    s.sendall((cmd + "\n").encode("utf-8"))
    data = b""
    while not data.endswith(b"\n"):
        chunk = s.recv(4096)
        if not chunk:
            break
        data += chunk
    s.close()
    return json.loads(data.decode("utf-8", "replace").strip())

class FprintManager(dbus.service.Object):
    @dbus.service.method("net.reactivated.Fprint.Manager", out_signature="ao")
    def GetDevices(self):
        return [dbus.ObjectPath(DEV_PATH)]

    @dbus.service.method("net.reactivated.Fprint.Manager", out_signature="o")
    def GetDefaultDevice(self):
        return dbus.ObjectPath(DEV_PATH)

class FprintDevice(dbus.service.Object):
    @dbus.service.method("net.reactivated.Fprint.Device", in_signature="s")
    def Claim(self, username):
        pass

    @dbus.service.method("net.reactivated.Fprint.Device")
    def Release(self):
        pass

    @dbus.service.method("net.reactivated.Fprint.Device", in_signature="s", out_signature="as")
    def ListEnrolledFingers(self, username):
        st = query_android("status")
        return ["right-index-finger"] if st.get("enrolled") else []

    @dbus.service.method("net.reactivated.Fprint.Device", in_signature="s")
    def VerifyStart(self, finger_name):
        def worker():
            try:
                res = query_android("auth Authenticate Linux session")
                ok = bool(res.get("authenticated"))
                GLib.idle_add(self.VerifyStatus, "verify-match" if ok else "verify-no-match", True)
            except Exception:
                GLib.idle_add(self.VerifyStatus, "verify-unknown-error", True)
        threading.Thread(target=worker, daemon=True).start()

    @dbus.service.method("net.reactivated.Fprint.Device")
    def VerifyStop(self):
        pass

    @dbus.service.signal("net.reactivated.Fprint.Device", signature="sb")
    def VerifyStatus(self, result, done):
        pass

    @dbus.service.method("org.freedesktop.DBus.Properties", in_signature="ss", out_signature="v")
    def Get(self, iface, prop):
        if prop == "name":
            return dbus.String("Lindroid Android Biometric Sensor")
        if prop == "num-enroll-stages":
            return dbus.Int32(1)
        if prop == "scan-type":
            return dbus.String("press")
        return dbus.String("")

    @dbus.service.method("org.freedesktop.DBus.Properties", in_signature="s", out_signature="a{sv}")
    def GetAll(self, iface):
        return {
            "name": dbus.String("Lindroid Android Biometric Sensor"),
            "num-enroll-stages": dbus.Int32(1),
            "scan-type": dbus.String("press"),
        }

dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
bus = dbus.SystemBus()
name = dbus.service.BusName(BUS_NAME, bus)
mgr = FprintManager(bus, MGR_PATH)
dev = FprintDevice(bus, DEV_PATH)
GLib.MainLoop().run()
