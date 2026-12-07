#!/usr/bin/env python3
import json, socket, dbus, dbus.service, dbus.mainloop.glib
from gi.repository import GLib

SOCK = "/lindroid/media_socket"
BUS_NAME = "org.mpris.MediaPlayer2.lindroid"
OBJ_PATH = "/org/mpris/MediaPlayer2"
ROOT_IFACE = "org.mpris.MediaPlayer2"
PLAYER_IFACE = "org.mpris.MediaPlayer2.Player"

def media_cmd(cmd: str) -> dict:
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
            s.settimeout(1.5); s.connect(SOCK)
            s.sendall((cmd + "\n").encode())
            return json.loads(s.recv(4096).decode().strip() or "{}")
    except Exception:
        return {"ok": False, "active": False}

class LindroidMpris(dbus.service.Object):
    def __init__(self, bus):
        super().__init__(bus, OBJ_PATH)
        self.last_sig = None

    def _props(self):
        st = media_cmd("status")
        playing = bool(st.get("playing"))
        status_str = "Playing" if playing else ("Paused" if st.get("active") else "Stopped")
        meta = dbus.Dictionary({
            "mpris:trackid": dbus.ObjectPath("/org/lindroid/track/current"),
            "xesam:title": dbus.String(st.get("title") or st.get("package") or "Android Media"),
            "xesam:artist": dbus.Array([dbus.String(st.get("artist") or "Android")], signature="s"),
            "xesam:album": dbus.String(st.get("album") or ""),
            "mpris:length": dbus.Int64(int(st.get("duration_ms", 0)) * 1000),
        }, signature="sv")
        return {
            "PlaybackStatus": dbus.String(status_str),
            "Metadata": meta,
            "Volume": dbus.Double(1.0),
            "Position": dbus.Int64(int(st.get("position_ms", 0)) * 1000),
            "CanGoNext": dbus.Boolean(True),
            "CanGoPrevious": dbus.Boolean(True),
            "CanPlay": dbus.Boolean(True),
            "CanPause": dbus.Boolean(True),
            "CanSeek": dbus.Boolean(False),
            "CanControl": dbus.Boolean(True),
        }

    @dbus.service.method(ROOT_IFACE)
    def Raise(self): pass
    @dbus.service.method(ROOT_IFACE)
    def Quit(self): pass
    @dbus.service.method(PLAYER_IFACE)
    def Next(self): media_cmd("next")
    @dbus.service.method(PLAYER_IFACE)
    def Previous(self): media_cmd("previous")
    @dbus.service.method(PLAYER_IFACE)
    def Pause(self): media_cmd("pause")
    @dbus.service.method(PLAYER_IFACE)
    def PlayPause(self): media_cmd("playpause")
    @dbus.service.method(PLAYER_IFACE)
    def Stop(self): media_cmd("stop")
    @dbus.service.method(PLAYER_IFACE)
    def Play(self): media_cmd("play")

    @dbus.service.method("org.freedesktop.DBus.Properties", in_signature="ss", out_signature="v")
    def Get(self, iface, prop):
        return self.GetAll(iface)[prop]

    @dbus.service.method("org.freedesktop.DBus.Properties", in_signature="s", out_signature="a{sv}")
    def GetAll(self, iface):
        if iface == ROOT_IFACE:
            return {"CanQuit": False, "CanRaise": False, "HasTrackList": False, "Identity": "Lindroid Android Media", "SupportedUriSchemes": dbus.Array([], signature="s"), "SupportedMimeTypes": dbus.Array([], signature="s")}
        return self._props()

    @dbus.service.signal("org.freedesktop.DBus.Properties", signature="sa{sv}as")
    def PropertiesChanged(self, iface, changed, invalidated): pass

    def poll(self):
        p = self._props()
        sig = (str(p["PlaybackStatus"]), str(p["Metadata"].get("xesam:title")), str(p["Metadata"].get("xesam:artist")))
        if sig != self.last_sig:
            self.last_sig = sig
            self.PropertiesChanged(PLAYER_IFACE, {"PlaybackStatus": p["PlaybackStatus"], "Metadata": p["Metadata"]}, [])
        return True

dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
bus = dbus.SessionBus()
name = dbus.service.BusName(BUS_NAME, bus)
obj = LindroidMpris(bus)
GLib.timeout_add(1500, obj.poll)
GLib.MainLoop().run()
