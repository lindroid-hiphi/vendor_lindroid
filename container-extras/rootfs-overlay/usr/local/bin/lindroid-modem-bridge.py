#!/usr/bin/env python3
import base64, datetime, json, re, socket, threading, time
import dbus, dbus.service, dbus.mainloop.glib
from gi.repository import GLib

dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
NL, SOCK = chr(10), "/lindroid/telephony_socket"
MM_BUS, MM_ROOT = "org.freedesktop.ModemManager1", "/org/freedesktop/ModemManager1"
MODEM_PATH, SIM_PATH = "/org/freedesktop/ModemManager1/Modem/0", "/org/freedesktop/ModemManager1/Sim/0"
IFACE_OM, IFACE_PROPS = "org.freedesktop.DBus.ObjectManager", "org.freedesktop.DBus.Properties"
IFACE_MODEM, IFACE_VOICE, IFACE_CALL = "org.freedesktop.ModemManager1.Modem", "org.freedesktop.ModemManager1.Modem.Voice", "org.freedesktop.ModemManager1.Call"
IFACE_MSG, IFACE_SMS = "org.freedesktop.ModemManager1.Modem.Messaging", "org.freedesktop.ModemManager1.Sms"
IFACE_3GPP, IFACE_SIM = "org.freedesktop.ModemManager1.Modem.Modem3gpp", "org.freedesktop.ModemManager1.Sim"

def send_cmd(cmd: str) -> dict:
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
            s.settimeout(3.0)
            s.connect(SOCK)
            s.sendall((cmd + NL).encode("utf-8"))
            line = s.makefile("r").readline().strip()
            return json.loads(line) if line else {"ok": False}
    except Exception as e:
        return {"ok": False, "error": str(e)}


def _encode_uintvar(val):
    out = [val & 0x7F]
    val >>= 7
    while val > 0:
        out.append(0x80 | (val & 0x7F))
        val >>= 7
    out.reverse()
    return bytes(out)

def _build_mms_retrieve_pdu(sender, text, attachments):
    import mimetypes, os
    hdr = bytearray()
    # X-Mms-Message-Type: m-retrieve-conf (0x8C 0x84)
    hdr += b"\x8c\x84"
    # X-Mms-Transaction-Id: lindroid-<ts>
    hdr += b"\x98lindroid-mms\x00"
    # X-Mms-MMS-Version: 1.2 (0x8D 0x92)
    hdr += b"\x8d\x92"
    # From: <sender>/TYPE=PLMN (0x89 <len> 0x80 <addr> 0x00)
    from_val = b"\x80" + (sender or "+0000000000").encode("utf-8", "ignore") + b"/TYPE=PLMN\x00"
    hdr += b"\x89" + bytes([len(from_val)]) + from_val
    # Content-Type: application/vnd.wap.multipart.related (0x84 0xB3)
    hdr += b"\x84\xb3"

    parts = []
    if text:
        ct = b"text/plain; charset=utf-8\x00"
        data = text.encode("utf-8", "ignore")
        parts.append((ct, data))
    for path in (attachments or []):
        if path and os.path.isfile(path):
            mime, _ = mimetypes.guess_type(path)
            mime = mime or "application/octet-stream"
            ct = mime.encode("ascii", "ignore") + b"\x00"
            try:
                with open(path, "rb") as f:
                    data = f.read()
                parts.append((ct, data))
            except Exception:
                pass

    body = bytearray(_encode_uintvar(len(parts)))
    for ct, data in parts:
        body += _encode_uintvar(len(ct))
        body += _encode_uintvar(len(data))
        body += ct
        body += data
    return bytes(hdr + body)



import sys
sys.path.insert(0, "/usr/local/lib")
from lindroid_mms_helper import start_mms_httpd, make_notification_ind, sync_spacebar_mmsc, deliver_incoming_mms_to_spacebar
IFACE_BEARER = "org.freedesktop.ModemManager1.Bearer"
BEARER_PATH = f"{MM_ROOT}/Bearer/0"
BEARER_XML = '<!DOCTYPE node PUBLIC "-//freedesktop//DTD D-BUS Object Introspection 1.0//EN" "http://freedesktop.org"><node><interface name="org.freedesktop.DBus.Introspectable"><method name="Introspect"><arg type="s" direction="out"/></method></interface><interface name="org.freedesktop.DBus.Properties"><method name="Get"><arg name="i" type="s" direction="in"/><arg name="p" type="s" direction="in"/><arg type="v" direction="out"/></method><method name="GetAll"><arg name="i" type="s" direction="in"/><arg name="a{sv}" direction="out"/></method><signal name="PropertiesChanged"><arg type="s"/><arg type="a{sv}"/><arg type="as"/></signal></interface><interface name="org.freedesktop.ModemManager1.Bearer"><method name="Connect"/><method name="Disconnect"/><property name="Interface" type="s" access="read"/><property name="Connected" type="b" access="read"/><property name="Suspended" type="b" access="read"/><property name="Multiplexed" type="b" access="read"/><property name="Ip4Config" type="a{sv}" access="read"/><property name="Ip6Config" type="a{sv}" access="read"/><property name="Stats" type="a{sv}" access="read"/><property name="ReloadStatsSupported" type="b" access="read"/><property name="IpTimeout" type="u" access="read"/><property name="BearerType" type="u" access="read"/><property name="ProfileId" type="i" access="read"/><property name="Properties" type="a{sv}" access="read"/></interface></node>'
SMS_XML = '<!DOCTYPE node PUBLIC "-//freedesktop//DTD D-BUS Object Introspection 1.0//EN" "http://freedesktop.org"><node><interface name="org.freedesktop.DBus.Introspectable"><method name="Introspect"><arg type="s" direction="out"/></method></interface><interface name="org.freedesktop.DBus.Properties"><method name="Get"><arg name="i" type="s" direction="in"/><arg name="p" type="s" direction="in"/><arg name="v" direction="out"/></method><method name="GetAll"><arg name="i" type="s" direction="in"/><arg name="a{sv}" direction="out"/></method><signal name="PropertiesChanged"><arg type="s"/><arg type="a{sv}"/><arg type="as"/></signal></interface><interface name="org.freedesktop.ModemManager1.Sms"><method name="Send"/><method name="Store"><arg name="storage" type="u" direction="in"/></method><property name="State" type="u" access="read"/><property name="PduType" type="u" access="read"/><property name="Number" type="s" access="read"/><property name="Text" type="s" access="read"/><property name="Data" type="ay" access="read"/><property name="SMSC" type="s" access="read"/><property name="Validity" type="(uv)" access="read"/><property name="Class" type="i" access="read"/><property name="TeleserviceId" type="u" access="read"/><property name="ServiceCategory" type="u" access="read"/><property name="DeliveryReportRequest" type="b" access="read"/><property name="MessageReference" type="u" access="read"/><property name="Timestamp" type="s" access="read"/><property name="DischargeTimestamp" type="s" access="read"/><property name="DeliveryState" type="u" access="read"/><property name="Storage" type="u" access="read"/></interface></node>'

def _detect_data_iface():
    import subprocess, re
    try:
        out = subprocess.check_output(["ip", "-4", "-o", "addr", "show"], text=True)
        cands = []
        for line in out.splitlines():
            m = re.match(r"^\d+:\s+(\S+)\s+inet\s+(\d+\.\d+\.\d+\.\d+)/(\d+)", line.strip())
            if m and m.group(1) != "lo":
                cands.append((0 if m.group(1).startswith("rmnet") else 1, m.group(1), m.group(2), int(m.group(3))))
        if cands:
            cands.sort()
            return cands[0][1], cands[0][2], cands[0][3]
    except Exception:
        pass
    return "wlan0", "127.0.0.1", 8

class BearerObj(dbus.service.Object):
    def __init__(self, bus):
        super().__init__(bus, BEARER_PATH)
        iface, ipaddr, pfx = "lo", "127.0.0.1", 8
        self.props = {"Interface": dbus.String(iface), "Connected": dbus.Boolean(True), "Suspended": dbus.Boolean(False), "Multiplexed": dbus.Boolean(False), "Ip4Config": dbus.Dictionary({"method": dbus.UInt32(2), "address": dbus.String(ipaddr), "prefix": dbus.UInt32(pfx), "gateway": dbus.String(ipaddr), "dns1": dbus.String("127.0.0.1")}, signature="sv"), "Ip6Config": dbus.Dictionary({"method": dbus.UInt32(0)}, signature="sv"), "Stats": dbus.Dictionary({}, signature="sv"), "ReloadStatsSupported": dbus.Boolean(False), "IpTimeout": dbus.UInt32(20), "BearerType": dbus.UInt32(1), "ProfileId": dbus.Int32(-1), "Properties": dbus.Dictionary({"apn": dbus.String("mms"), "apn-type": dbus.UInt32(5), "ip-type": dbus.UInt32(1)}, signature="sv")}
    def all_interfaces(self): return dbus.Dictionary({IFACE_BEARER: dbus.Dictionary(self.props, signature="sv")}, signature="sa{sv}")
    @dbus.service.method(dbus.INTROSPECTABLE_IFACE, in_signature="", out_signature="s")
    def Introspect(self): return BEARER_XML
    @dbus.service.method(IFACE_BEARER)
    def Connect(self): pass
    @dbus.service.method(IFACE_BEARER)
    def Disconnect(self): pass
    @dbus.service.method(IFACE_PROPS, in_signature="ss", out_signature="v")
    def Get(self, iface, prop): return self.props[prop]
    @dbus.service.method(IFACE_PROPS, in_signature="s", out_signature="a{sv}")
    def GetAll(self, iface):
        return dbus.Dictionary(self.props, signature="sv")
    @dbus.service.signal(IFACE_PROPS, signature="sa{sv}as")
    def PropertiesChanged(self, iface, changed, invalidated): pass

class CallObj(dbus.service.Object):
    def __init__(self, bus, path, number, direction, state):
        super().__init__(bus, path)
        self.props = {
            "State": dbus.Int32(state), "StateReason": dbus.Int32(0),
            "Direction": dbus.Int32(direction), "Number": dbus.String(number or ""),
            "Multiparty": dbus.Boolean(False), "AudioPort": dbus.String(""),
            "AudioFormat": dbus.Dictionary({}, signature="sv"),
        }

    def set_state(self, new_state: int, reason: int = 0):
        old = int(self.props["State"])
        if old == new_state: return
        self.props["State"], self.props["StateReason"] = dbus.Int32(new_state), dbus.Int32(reason)
        self.StateChanged(dbus.Int32(old), dbus.Int32(new_state), dbus.UInt32(reason))
        self.PropertiesChanged(IFACE_CALL, {"State": self.props["State"]}, dbus.Array([], signature="s"))

    @dbus.service.method(dbus.INTROSPECTABLE_IFACE, in_signature="", out_signature="s")
    def Introspect(self):
        return """<!DOCTYPE node PUBLIC "-//freedesktop//DTD D-BUS Object Introspection 1.0//EN"
"http://freedesktop.org">
<node>
  <interface name="org.freedesktop.DBus.Introspectable">
    <method name="Introspect"><arg type="s" direction="out"/></method>
  </interface>
  <interface name="org.freedesktop.DBus.Properties">
    <method name="Get"><arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="v" direction="out"/></method>
    <method name="GetAll"><arg type="s" direction="in"/><arg type="a{sv}" direction="out"/></method>
    <signal name="PropertiesChanged"><arg type="s"/><arg type="a{sv}"/><arg type="as"/></signal>
  </interface>
  <interface name="org.freedesktop.ModemManager1.Call">
    <method name="Start"/>
    <method name="Accept"/>
    <method name="Hangup"/>
    <method name="SendDtmf"><arg name="dtmf" type="s" direction="in"/></method>
    <signal name="StateChanged"><arg name="old" type="i"/><arg name="new" type="i"/><arg name="reason" type="u"/></signal>
    <property name="State" type="i" access="read"/>
    <property name="StateReason" type="i" access="read"/>
    <property name="Direction" type="i" access="read"/>
    <property name="Number" type="s" access="read"/>
    <property name="Multiparty" type="b" access="read"/>
    <property name="AudioPort" type="s" access="read"/>
    <property name="AudioFormat" type="a{sv}" access="read"/>
  </interface>
</node>"""

    def all_interfaces(self):
        return dbus.Dictionary({IFACE_CALL: dbus.Dictionary(self.props, signature="sv")}, signature="sa{sv}")

    @dbus.service.method(IFACE_CALL)
    def Start(self):
        if getattr(self, "_started", False): return
        self._started = True
        num = re.sub(r"[^\d+*#]", "", str(self.props["Number"]))
        print("MM Call.Start:", num, flush=True)
        if num: send_cmd(f"DIAL {num}")
        self.set_state(2)
        GLib.timeout_add(600, lambda: (self.set_state(4), False)[1])

    @dbus.service.method(IFACE_CALL)
    def Accept(self): send_cmd("ANSWER"); self.set_state(4)

    @dbus.service.method(IFACE_CALL)
    def Hangup(self):
        print("MM Call.Hangup", flush=True)
        send_cmd("HANGUP")
        self.set_state(7)
        try:
            om.modem.DeleteCall(self._object_path)
        except Exception:
            pass

    @dbus.service.method(IFACE_CALL, in_signature="s")
    def SendDtmf(self, dtmf):
        for ch in str(dtmf): send_cmd(f"DTMF {ch}")

    @dbus.service.signal(IFACE_CALL, signature="iiu")
    def StateChanged(self, old, new, reason): pass

    @dbus.service.method(IFACE_PROPS, in_signature="ss", out_signature="v")
    def Get(self, iface, prop): return self.props[prop]

    @dbus.service.method(IFACE_PROPS, in_signature="s", out_signature="a{sv}")
    def GetAll(self, iface):
        print("SmsObj.GetAll called:", iface, "data_len=", len(self.props["Data"]), flush=True)
        return dbus.Dictionary(self.props, signature="sv")

    @dbus.service.signal(IFACE_PROPS, signature="sa{sv}as")
    def PropertiesChanged(self, iface, changed, invalidated): pass

class SmsObj(dbus.service.Object):
    def __init__(self, bus, path, number, text, state=3, pdu_type=1, ts="", data=b""):
        super().__init__(bus, path)
        self.props = {
            "State": dbus.UInt32(state), "PduType": dbus.UInt32(pdu_type),
            "Number": dbus.String(number or ""), "Text": dbus.String(text or ""),
            "Data": dbus.Array([dbus.Byte(x) for x in (data or b"")], signature="y"), "SMSC": dbus.String(""),
            "Validity": dbus.Struct((dbus.UInt32(0), dbus.UInt32(0, variant_level=1)), signature="uv"),
            "Class": dbus.Int32(-1), "TeleserviceId": dbus.UInt32(0), "ServiceCategory": dbus.UInt32(0),
            "DeliveryReportRequest": dbus.Boolean(False), "MessageReference": dbus.UInt32(0),
            "Timestamp": dbus.String(ts or datetime.datetime.now().astimezone().isoformat()),
            "DischargeTimestamp": dbus.String(""), "DeliveryState": dbus.UInt32(0), "Storage": dbus.UInt32(1),
        }

    @dbus.service.method(dbus.INTROSPECTABLE_IFACE, in_signature="", out_signature="s")
    def Introspect(self): return SMS_XML

    def all_interfaces(self):
        return dbus.Dictionary({IFACE_SMS: dbus.Dictionary(self.props, signature="sv")}, signature="sa{sv}")

    @dbus.service.method(IFACE_SMS)
    def Send(self):
        if getattr(self, "_sent", False): return
        self._sent = True
        try:
            import base64
            num = "".join(ch for ch in str(self.props["Number"]) if ch.isdigit() or ch == "+")
            txt = str(self.props["Text"]).replace(chr(13), " ").replace(chr(10), " ").strip()
            raw = bytes([int(b) for b in self.props.get("Data", [])])
            print("MM Sms.Send:", num, txt, "pdu_len=", len(raw), flush=True)
            if raw:
                res = send_cmd("MMS_PDU " + base64.b64encode(raw).decode("ascii"))
                print("MM MMS_PDU res:", res, flush=True)
            elif num and txt:
                res = send_cmd(f"SMS {num} {txt}")
                print("MM SMS res:", res, flush=True)
            self.props["State"] = dbus.UInt32(5)
            self.PropertiesChanged(IFACE_SMS, {"State": self.props["State"]}, dbus.Array([], signature="s"))
        except Exception as e:
            print("MM Sms.Send ERR:", repr(e), flush=True)

    @dbus.service.method(IFACE_SMS)
    def Store(self, storage): pass

    @dbus.service.method(IFACE_PROPS, in_signature="ss", out_signature="v")
    def Get(self, iface, prop): return self.props[prop]

    @dbus.service.method(IFACE_PROPS, in_signature="s", out_signature="a{sv}")
    def GetAll(self, iface):
        print("SmsObj.GetAll called:", iface, "data_len=", len(self.props["Data"]), flush=True)
        return dbus.Dictionary(self.props, signature="sv")

    @dbus.service.signal(IFACE_PROPS, signature="sa{sv}as")
    def PropertiesChanged(self, iface, changed, invalidated): pass

class SimObj(dbus.service.Object):
    def __init__(self, bus, st: dict):
        super().__init__(bus, SIM_PATH)
        self.props = {
            "Active": dbus.Boolean(bool(st.get("simReady", True))),
            "SimIdentifier": dbus.String(""),
            "Imsi": dbus.String(""),
            "Eid": dbus.String(""),
            "OperatorIdentifier": dbus.String(st.get("simOperatorCode", "")),
            "OperatorName": dbus.String(st.get("simOperator", "")),
            "EmergencyNumbers": dbus.Array([], signature="s"),
            "PreferredNetworks": dbus.Array([], signature="(su)"),
            "Gid1": dbus.Array([], signature="y"), "Gid2": dbus.Array([], signature="y"),
            "SimType": dbus.UInt32(1), "EsimStatus": dbus.UInt32(0), "Removability": dbus.UInt32(1),
        }

    def all_interfaces(self):
        return dbus.Dictionary({IFACE_SIM: dbus.Dictionary(self.props, signature="sv")}, signature="sa{sv}")

    @dbus.service.method(IFACE_SIM, in_signature="s")
    def SendPin(self, pin): pass
    @dbus.service.method(IFACE_SIM, in_signature="ss")
    def SendPuk(self, puk, pin): pass
    @dbus.service.method(IFACE_SIM, in_signature="sb")
    def EnablePin(self, pin, enabled): pass
    @dbus.service.method(IFACE_SIM, in_signature="ss")
    def ChangePin(self, old_pin, new_pin): pass
    @dbus.service.method(IFACE_PROPS, in_signature="ss", out_signature="v")
    def Get(self, iface, prop): return self.props[prop]
    @dbus.service.method(IFACE_PROPS, in_signature="s", out_signature="a{sv}")
    def GetAll(self, iface):
        print("SmsObj.GetAll called:", iface, "data_len=", len(self.props["Data"]), flush=True)
        return dbus.Dictionary(self.props, signature="sv")

class LindroidModem(dbus.service.Object):
    def __init__(self, bus, st: dict):
        super().__init__(bus, MODEM_PATH)
        self.bus, self.calls, self.sms_list, self.call_seq, self.sms_seq = bus, {}, {}, 0, 0
        op = st.get("operator", "")
        op_code = st.get("operatorCode", "")
        own = [dbus.String(str(st['ownNumber']).lstrip('+'))] if st.get("ownNumber") else []
        self.modem_props = {
            "Sim": dbus.ObjectPath(SIM_PATH), "SimSlots": dbus.Array([dbus.ObjectPath(SIM_PATH)], signature="o"), "PrimarySimSlot": dbus.UInt32(1),
            "Bearers": dbus.Array([dbus.ObjectPath(BEARER_PATH)], signature="o"), "SupportedCapabilities": dbus.Array([dbus.UInt32(76)], signature="u"),
            "CurrentCapabilities": dbus.UInt32(76), "MaxBearers": dbus.UInt32(1), "MaxActiveBearers": dbus.UInt32(1),
            "MaxActiveMultiplexedBearers": dbus.UInt32(1), "Manufacturer": dbus.String("Lindroid"),
            "Model": dbus.String("Android Telephony Bridge"), "Revision": dbus.String("1.0"),
            "CarrierConfiguration": dbus.String(op), "CarrierConfigurationRevision": dbus.String(""),
            "HardwareRevision": dbus.String(""), "DeviceIdentifier": dbus.String("lindroid-modem-0"),
            "Device": dbus.String("lindroid"), "Physdev": dbus.String(SOCK),
            "Drivers": dbus.Array([dbus.String("lindroid-bridge")], signature="s"), "Plugin": dbus.String("Lindroid"),
            "PrimaryPort": dbus.String("telephony_socket"),
            "Ports": dbus.Array([dbus.Struct((dbus.String("telephony_socket"), dbus.UInt32(2)), signature="su")], signature="(su)"),
            "EquipmentIdentifier": dbus.String("lindroid-imei-0"), "UnlockRequired": dbus.UInt32(1),
            "UnlockRetries": dbus.Dictionary({}, signature="uu"), "State": dbus.Int32(11), "StateFailedReason": dbus.UInt32(0),
            "AccessTechnologies": dbus.UInt32(16384),
            "SignalQuality": dbus.Struct((dbus.UInt32(95), dbus.Boolean(True)), signature="ub"),
            "OwnNumbers": dbus.Array(own, signature="s"), "PowerState": dbus.UInt32(3),
            "SupportedModes": dbus.Array([], signature="(uu)"),
            "CurrentModes": dbus.Struct((dbus.UInt32(0), dbus.UInt32(0)), signature="uu"),
            "SupportedBands": dbus.Array([], signature="u"), "CurrentBands": dbus.Array([], signature="u"),
            "SupportedIpFamilies": dbus.UInt32(3),
        }
        self.voice_props = {"Calls": dbus.Array([], signature="o"), "EmergencyOnly": dbus.Boolean(False)}
        self.msg_props = {"Messages": dbus.Array([], signature="o"), "SupportedStorages": dbus.Array([dbus.UInt32(1)], signature="u"), "DefaultStorage": dbus.UInt32(1)}
        self.tgpp_props = {
            "Imei": dbus.String("lindroid-imei-0"), "RegistrationState": dbus.UInt32(1),
            "OperatorCode": dbus.String(op_code), "OperatorName": dbus.String(op),
            "EnabledFacilityLocks": dbus.UInt32(0), "SubscriptionState": dbus.UInt32(0),
            "EpsUeModeOperation": dbus.UInt32(0), "Pco": dbus.Array([], signature="(ubay)"),
            "InitialEpsBearer": dbus.ObjectPath("/"), "InitialEpsBearerSettings": dbus.Dictionary({}, signature="sv"),
            "PacketServiceState": dbus.UInt32(1), "Nr5gRegistrationSettings": dbus.Dictionary({}, signature="sv"),
        }

    @dbus.service.method(dbus.INTROSPECTABLE_IFACE, in_signature="", out_signature="s")
    def Introspect(self):
        return """<!DOCTYPE node PUBLIC "-//freedesktop//DTD D-BUS Object Introspection 1.0//EN"
"http://freedesktop.org">
<node>
  <interface name="org.freedesktop.DBus.Introspectable">
    <method name="Introspect"><arg type="s" direction="out"/></method>
  </interface>
  <interface name="org.freedesktop.DBus.Properties">
    <method name="Get"><arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="v" direction="out"/></method>
    <method name="GetAll"><arg type="s" direction="in"/><arg type="a{sv}" direction="out"/></method>
    <method name="Set"><arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="v" direction="in"/></method>
    <signal name="PropertiesChanged"><arg type="s"/><arg type="a{sv}"/><arg type="as"/></signal>
  </interface>
  <interface name="org.freedesktop.ModemManager1.Modem">
    <method name="Enable"><arg name="enable" type="b" direction="in"/></method>
    <method name="ListBearers"><arg type="ao" direction="out"/></method>
    <method name="CreateBearer"><arg name="properties" type="a{sv}" direction="in"/><arg type="o" direction="out"/></method>
    <method name="DeleteBearer"><arg name="bearer" type="o" direction="in"/></method>
    <method name="Reset"/>
    <method name="FactoryReset"><arg name="code" type="s" direction="in"/></method>
    <method name="SetPowerState"><arg name="state" type="u" direction="in"/></method>
    <method name="SetCurrentCapabilities"><arg name="capabilities" type="u" direction="in"/></method>
    <method name="SetCurrentModes"><arg name="modes" type="(uu)" direction="in"/></method>
    <method name="SetCurrentBands"><arg name="bands" type="au" direction="in"/></method>
    <method name="SetPrimarySimSlot"><arg name="sim_slot" type="u" direction="in"/></method>
    <method name="Command"><arg name="cmd" type="s" direction="in"/><arg name="timeout" type="u" direction="in"/><arg type="s" direction="out"/></method>
    <signal name="StateChanged"><arg name="old" type="i"/><arg name="new" type="i"/><arg name="reason" type="u"/></signal>
    <property name="Sim" type="o" access="read"/>
    <property name="SimSlots" type="ao" access="read"/>
    <property name="PrimarySimSlot" type="u" access="read"/>
    <property name="Bearers" type="ao" access="read"/>
    <property name="SupportedCapabilities" type="au" access="read"/>
    <property name="CurrentCapabilities" type="u" access="read"/>
    <property name="MaxBearers" type="u" access="read"/>
    <property name="MaxActiveBearers" type="u" access="read"/>
    <property name="MaxActiveMultiplexedBearers" type="u" access="read"/>
    <property name="Manufacturer" type="s" access="read"/>
    <property name="Model" type="s" access="read"/>
    <property name="Revision" type="s" access="read"/>
    <property name="CarrierConfiguration" type="s" access="read"/>
    <property name="CarrierConfigurationRevision" type="s" access="read"/>
    <property name="HardwareRevision" type="s" access="read"/>
    <property name="DeviceIdentifier" type="s" access="read"/>
    <property name="Device" type="s" access="read"/>
    <property name="Physdev" type="s" access="read"/>
    <property name="Drivers" type="as" access="read"/>
    <property name="Plugin" type="s" access="read"/>
    <property name="PrimaryPort" type="s" access="read"/>
    <property name="Ports" type="a(su)" access="read"/>
    <property name="EquipmentIdentifier" type="s" access="read"/>
    <property name="UnlockRequired" type="u" access="read"/>
    <property name="UnlockRetries" type="a{uu}" access="read"/>
    <property name="State" type="i" access="read"/>
    <property name="StateFailedReason" type="u" access="read"/>
    <property name="AccessTechnologies" type="u" access="read"/>
    <property name="SignalQuality" type="(ub)" access="read"/>
    <property name="OwnNumbers" type="as" access="read"/>
    <property name="PowerState" type="u" access="read"/>
    <property name="SupportedModes" type="a(uu)" access="read"/>
    <property name="CurrentModes" type="(uu)" access="read"/>
    <property name="SupportedBands" type="au" access="read"/>
    <property name="CurrentBands" type="au" access="read"/>
    <property name="SupportedIpFamilies" type="u" access="read"/>
  </interface>
  <interface name="org.freedesktop.ModemManager1.Modem.Modem3gpp">
    <method name="Register"><arg name="operator_id" type="s" direction="in"/></method>
    <method name="Scan"><arg type="aa{sv}" direction="out"/></method>
    <method name="SetEpsUeModeOperation"><arg name="mode" type="u" direction="in"/></method>
    <method name="SetInitialEpsBearerSettings"><arg name="settings" type="a{sv}" direction="in"/></method>
    <method name="DisableFacilityLock"><arg name="properties" type="(us)" direction="in"/></method>
    <method name="SetCarrierLock"><arg name="data" type="ay" direction="in"/></method>
    <property name="Imei" type="s" access="read"/>
    <property name="RegistrationState" type="u" access="read"/>
    <property name="OperatorCode" type="s" access="read"/>
    <property name="OperatorName" type="s" access="read"/>
    <property name="EnabledFacilityLocks" type="u" access="read"/>
    <property name="SubscriptionState" type="u" access="read"/>
    <property name="EpsUeModeOperation" type="u" access="read"/>
    <property name="Pco" type="a(ubay)" access="read"/>
    <property name="InitialEpsBearer" type="o" access="read"/>
    <property name="InitialEpsBearerSettings" type="a{sv}" access="read"/>
  </interface>
  <interface name="org.freedesktop.ModemManager1.Modem.Voice">
    <method name="CreateCall"><arg name="properties" type="a{sv}" direction="in"/><arg type="o" direction="out"/></method>
    <method name="DeleteCall"><arg name="path" type="o" direction="in"/></method>
    <method name="ListCalls"><arg type="ao" direction="out"/></method>
    <method name="HoldAndAccept"/>
    <method name="HangupAndAccept"/>
    <method name="HangupAll"/>
    <method name="Transfer"/>
    <method name="CallWaitingSetup"><arg name="enable" type="b" direction="in"/></method>
    <method name="CallWaitingQuery"><arg type="b" direction="out"/></method>
    <signal name="CallAdded"><arg name="path" type="o"/></signal>
    <signal name="CallDeleted"><arg name="path" type="o"/></signal>
    <property name="Calls" type="ao" access="read"/>
    <property name="EmergencyOnly" type="b" access="read"/>
  </interface>
  <interface name="org.freedesktop.ModemManager1.Modem.Messaging">
    <method name="Create"><arg name="properties" type="a{sv}" direction="in"/><arg type="o" direction="out"/></method>
    <method name="Delete"><arg name="path" type="o" direction="in"/></method>
    <method name="List"><arg type="ao" direction="out"/></method>
    <signal name="Added"><arg name="path" type="o"/><arg name="received" type="b"/></signal>
    <signal name="Deleted"><arg name="path" type="o"/></signal>
    <property name="Messages" type="ao" access="read"/>
    <property name="SupportedStorages" type="au" access="read"/>
    <property name="DefaultStorage" type="u" access="read"/>
  </interface>
</node>"""

    def all_interfaces(self):
        return dbus.Dictionary({
            IFACE_MODEM: dbus.Dictionary(self.modem_props, signature="sv"),
            IFACE_VOICE: dbus.Dictionary(self.voice_props, signature="sv"),
            IFACE_MSG: dbus.Dictionary(self.msg_props, signature="sv"),
            IFACE_3GPP: dbus.Dictionary(self.tgpp_props, signature="sv"),
        }, signature="sa{sv}")

    @dbus.service.method(IFACE_MODEM, in_signature="b")
    def Enable(self, enable): pass

    @dbus.service.method(IFACE_VOICE, in_signature="a{sv}", out_signature="o")
    def CreateCall(self, properties):
        print("MM CreateCall:", dict(properties), flush=True)
        self.call_seq += 1
        cpath = dbus.ObjectPath(f"{MM_ROOT}/Call/{self.call_seq}")
        cobj = CallObj(self.bus, cpath, str(properties.get("number", "")), direction=2, state=1)
        self.calls[cpath] = cobj
        self.voice_props["Calls"] = dbus.Array(list(self.calls.keys()), signature="o")
        self.PropertiesChanged(IFACE_VOICE, {"Calls": self.voice_props["Calls"]}, dbus.Array([], signature="s"))
        self.CallAdded(cpath)
        GLib.timeout_add(250, lambda: (cobj.Start(), False)[1])
        return cpath

    @dbus.service.method(IFACE_VOICE)
    def HangupAll(self):
        print("MM Voice.HangupAll", flush=True)
        send_cmd("HANGUP")
        for co in list(self.calls.values()): co.set_state(7)

    @dbus.service.method(IFACE_VOICE, out_signature="b")
    def CallWaitingQuery(self): return dbus.Boolean(True)

    @dbus.service.method(IFACE_VOICE, in_signature="b")
    def CallWaitingSetup(self, enable): pass

    @dbus.service.method(IFACE_VOICE)
    def HoldAndAccept(self): send_cmd("ANSWER")

    @dbus.service.method(IFACE_VOICE)
    def HangupAndAccept(self): send_cmd("ANSWER")

    @dbus.service.method(IFACE_VOICE)
    def Transfer(self): pass

    @dbus.service.method(IFACE_VOICE, out_signature="ao")
    def ListCalls(self): return dbus.Array(list(self.calls.keys()), signature="o")

    @dbus.service.method(IFACE_VOICE, in_signature="o")
    def DeleteCall(self, path):
        cobj = self.calls.pop(dbus.ObjectPath(path), None)
        if cobj:
            cobj.remove_from_connection()
            self.voice_props["Calls"] = dbus.Array(list(self.calls.keys()), signature="o")
            self.PropertiesChanged(IFACE_VOICE, {"Calls": self.voice_props["Calls"]}, dbus.Array([], signature="s"))
            self.CallDeleted(dbus.ObjectPath(path))

    @dbus.service.signal(IFACE_VOICE, signature="o")
    def CallAdded(self, path): pass
    @dbus.service.signal(IFACE_VOICE, signature="o")
    def CallDeleted(self, path): pass

    @dbus.service.method(IFACE_MSG, in_signature="a{sv}", out_signature="o")
    def Create(self, properties):
        import traceback
        try:
            return self._create_sms(properties)
        except Exception:
            traceback.print_exc()
            raise

    def _create_sms(self, properties):
        print("MM CreateSms:", dict(properties), flush=True)
        self.sms_seq += 1
        spath = dbus.ObjectPath(f"{MM_ROOT}/SMS/{self.sms_seq}")
        sobj = SmsObj(self.bus, spath, str(properties.get("number", "")), str(properties.get("text", "")), state=1, pdu_type=2)
        if "data" in properties and len(properties["data"]) > 0:
            sobj.props["Data"] = dbus.Array([dbus.Byte(b) for b in properties["data"]], signature="y")
        self.sms_list[spath] = sobj
        self.msg_props["Messages"] = dbus.Array(list(self.sms_list.keys()), signature="o")
        sobj.Send()
        try:
            self.Added(spath, dbus.Boolean(False))
            self.PropertiesChanged(IFACE_MSG, {"Messages": self.msg_props["Messages"]}, dbus.Array([], signature="s"))
        except Exception as e:
            print("MM CreateSms signal err:", e, flush=True)
        return spath

    @dbus.service.signal(IFACE_MODEM, signature="iiu")
    def StateChanged(self, old, new, reason): pass

    @dbus.service.method(IFACE_MODEM, out_signature="ao")
    def ListBearers(self):
        return dbus.Array([dbus.ObjectPath(BEARER_PATH)], signature="o")

    @dbus.service.method(IFACE_MSG, out_signature="ao")
    def List(self): return dbus.Array(list(self.sms_list.keys()), signature="o")

    @dbus.service.method(IFACE_MSG, in_signature="o")
    def Delete(self, path):
        sobj = self.sms_list.pop(dbus.ObjectPath(path), None)
        if sobj:
            sobj.remove_from_connection()
            self.msg_props["Messages"] = dbus.Array(list(self.sms_list.keys()), signature="o")
            self.Deleted(dbus.ObjectPath(path))

    @dbus.service.signal(IFACE_MSG, signature="ob")
    def Added(self, path, received): pass
    @dbus.service.signal(IFACE_MSG, signature="o")
    def Deleted(self, path): pass

    def handle_event(self, ev: dict):
        kind = ev.get("event")
        if kind == "CALL_STATE":
            st, num = ev.get("state", "IDLE"), ev.get("number", "")
            active = list(self.calls.values())[-1] if self.calls else None
            if st == "RINGING" and (active is None or int(active.props["State"]) == 7):
                self.call_seq += 1
                cpath = dbus.ObjectPath(f"{MM_ROOT}/Call/{self.call_seq}")
                cobj = CallObj(self.bus, cpath, num, direction=1, state=3)
                self.calls[cpath] = cobj
                self.voice_props["Calls"] = dbus.Array(list(self.calls.keys()), signature="o")
                self.CallAdded(cpath)
            elif st == "OFFHOOK" and active: active.set_state(4)
            elif st == "IDLE" and active: active.set_state(7)
        elif kind in ("SMS_RECEIVED", "MMS_RECEIVED"):
            self.sms_seq += 1
            spath = dbus.ObjectPath(f"{MM_ROOT}/SMS/{self.sms_seq}")
            sender = ev.get("sender", "")
            if kind == "SMS_RECEIVED":
                sobj = SmsObj(self.bus, spath, sender, ev.get("body", ""), state=3, pdu_type=1)
                self.sms_list[spath] = sobj
                self.msg_props["Messages"] = dbus.Array(list(self.sms_list.keys()), signature="o")
                self.Added(spath, dbus.Boolean(True))
            else:
                import importlib, lindroid_mms_helper; importlib.reload(lindroid_mms_helper)
                pdu_b64 = ev.get("pduBase64", "")
                if pdu_b64:
                    reannounce_bearer()
                    wap_pdu = lindroid_mms_helper.register_incoming_mms_wap_push(sender, pdu_b64)
                    sobj = SmsObj(self.bus, spath, sender, "", state=3, pdu_type=1, data=wap_pdu)
                    self.sms_list[spath] = sobj
                    self.msg_props["Messages"] = dbus.Array(list(self.sms_list.keys()), signature="o")
                    self.Added(spath, dbus.Boolean(True))
                    print("MM Added incoming MMS WAP Push:", spath, sender, "wap_len=", len(wap_pdu), flush=True)
                else:
                    lindroid_mms_helper.deliver_incoming_mms_to_spacebar(sender, ev.get("text", ""), ev.get("attachments", []))

    @dbus.service.method(IFACE_PROPS, in_signature="ss", out_signature="v")
    def Get(self, iface, prop):
        return (self.voice_props if iface == IFACE_VOICE else (self.msg_props if iface == IFACE_MSG else (self.tgpp_props if iface == IFACE_3GPP else self.modem_props)))[prop]

    @dbus.service.method(IFACE_PROPS, in_signature="s", out_signature="a{sv}")
    def GetAll(self, iface):
        d = self.voice_props if iface == IFACE_VOICE else (self.msg_props if iface == IFACE_MSG else (self.tgpp_props if iface == IFACE_3GPP else self.modem_props))
        return dbus.Dictionary(d, signature="sv")

    @dbus.service.signal(IFACE_PROPS, signature="sa{sv}as")
    def PropertiesChanged(self, iface, changed, invalidated): pass

class ObjectManager(dbus.service.Object):
    def __init__(self, bus):
        super().__init__(bus, MM_ROOT)
        self.root_props = {"Version": dbus.String("1.22.0")}
        st = send_cmd("STATUS")
        self.modem = LindroidModem(bus, st)
        self.sim = SimObj(bus, st)

    @dbus.service.method(MM_BUS)
    def ScanDevices(self): pass

    @dbus.service.method(MM_BUS, in_signature="s")
    def SetLogging(self, level): pass

    @dbus.service.method(IFACE_PROPS, in_signature="ss", out_signature="v")
    def Get(self, iface, prop): return self.root_props[prop]

    @dbus.service.method(IFACE_PROPS, in_signature="s", out_signature="a{sv}")
    def GetAll(self, iface): return dbus.Dictionary(self.root_props, signature="sv")

    @dbus.service.signal("org.freedesktop.DBus.ObjectManager", signature="oa{sa{sv}}")
    def InterfacesAdded(self, path, interfaces): pass

    @dbus.service.signal("org.freedesktop.DBus.ObjectManager", signature="oas")
    def InterfacesRemoved(self, path, interfaces): pass

    @dbus.service.method(IFACE_OM, out_signature="a{oa{sa{sv}}}")
    def GetManagedObjects(self):
        GLib.timeout_add(400, reannounce_bearer)
        objs = {dbus.ObjectPath(MODEM_PATH): self.modem.all_interfaces()}
        return dbus.Dictionary(objs, signature="oa{sa{sv}}")

    @dbus.service.signal(IFACE_OM, signature="oa{sa{sv}}")
    def InterfacesAdded(self, path, ifaces): pass
    @dbus.service.signal(IFACE_OM, signature="oas")
    def InterfacesRemoved(self, path, ifaces): pass

bus = dbus.SystemBus()
bus_name = dbus.service.BusName(MM_BUS, bus)
start_mms_httpd()
sync_spacebar_mmsc("311480", "US Mobile")
om = ObjectManager(bus)
om.bearer = BearerObj(bus)
om.InterfacesAdded(dbus.ObjectPath(MODEM_PATH), om.modem.all_interfaces())
om.InterfacesAdded(dbus.ObjectPath(SIM_PATH), om.sim.all_interfaces())
om.InterfacesAdded(dbus.ObjectPath(BEARER_PATH), om.bearer.all_interfaces())

def reannounce_bearer():
    try:
        om.bearer.PropertiesChanged(IFACE_BEARER, {"Connected": dbus.Boolean(True), "Interface": dbus.String("lo")}, dbus.Array([], signature="s"))
        om.modem.PropertiesChanged(IFACE_MODEM, {"State": dbus.Int32(11)}, dbus.Array([], signature="s"))
        om.modem.StateChanged(dbus.Int32(10), dbus.Int32(11), dbus.UInt32(0))
        om.modem.PropertiesChanged(IFACE_3GPP, {"OperatorCode": om.modem.tgpp_props["OperatorCode"]}, dbus.Array([], signature="s"))
    except Exception as e:
        print("reannounce_bearer err:", e, flush=True)
    return False

def socket_loop():
    while True:
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
                s.connect(SOCK)
                for line in s.makefile("r"):
                    if line.strip(): GLib.idle_add(om.modem.handle_event, json.loads(line.strip()))
        except Exception:
            time.sleep(2)

GLib.timeout_add_seconds(3, reannounce_bearer)
threading.Thread(target=socket_loop, daemon=True).start()
GLib.MainLoop().run()
