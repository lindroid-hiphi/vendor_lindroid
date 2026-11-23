#!/usr/bin/env python3
import socket
import subprocess

def notify_android(action: str) -> None:
    try:
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.settimeout(2.0)
        s.connect("/lindroid/power_socket")
        s.sendall((action + "\n").encode("ascii"))
        s.close()
    except Exception:
        pass

proc = subprocess.Popen(
    [
        "dbus-monitor",
        "--system",
        "type='method_call',interface='org.freedesktop.login1.Manager',member='PowerOff'",
        "type='method_call',interface='org.freedesktop.login1.Manager',member='Reboot'",
    ],
    stdout=subprocess.PIPE,
    text=True,
    bufsize=1,
)

for line in proc.stdout:
    if "member=PowerOff" in line:
        notify_android("poweroff")
    elif "member=Reboot" in line:
        notify_android("reboot")
