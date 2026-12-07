import time
import http.server, socketserver, threading, uuid, mimetypes, os, subprocess, base64, socket

_MMS_STORE = {}
SOCK_PATH = "/lindroid/telephony_socket"

def _forward_mms_pdu(raw_bytes):
    try:
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.settimeout(5.0)
        s.connect(SOCK_PATH)
        cmd = "MMS_PDU " + base64.b64encode(raw_bytes).decode("ascii") + "\n"
        s.sendall(cmd.encode("ascii"))
        resp = s.recv(4096).decode("utf-8", "ignore").strip()
        s.close()
        print("Loopback MMS_PDU -> Android:", resp, flush=True)
        return resp
    except Exception as e:
        print("Loopback MMS_PDU err:", e, flush=True)
        return ""

class _MmsHttpHandler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        key = self.path.rsplit("/", 1)[-1]
        data = _MMS_STORE.get(key)
        print("Loopback MMS GET:", key, "found=", bool(data), flush=True)
        if not data:
            self.send_response(404); self.end_headers(); return
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.wap.mms-message")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def do_POST(self):
        ln = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(ln) if ln > 0 else b""
        print("Loopback MMS POST received len=", len(body), "hex=", body.hex(), flush=True)
        if len(body) > 32:
            _forward_mms_pdu(body)
        conf = b"\x8c\x81\x98lindroid-ok\x00\x8d\x92\x92\x80"
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.wap.mms-message")
        self.send_header("Content-Length", str(len(conf)))
        self.end_headers()
        self.wfile.write(conf)
    def log_message(self, *args): pass

def _start_local_dns():
    try:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.bind(("127.0.0.1", 53))
        def _loop():
            while True:
                data, addr = sock.recvfrom(512)
                if len(data) < 12: continue
                # Echo transaction ID, standard query response, 1 question, 1 answer -> 127.0.0.1
                qend = 12
                while qend < len(data) and data[qend] != 0:
                    qend += data[qend] + 1
                qend += 5
                qsec = data[12:qend]
                resp = data[:2] + b"\x81\x80\x00\x01\x00\x01\x00\x00\x00\x00" + qsec
                resp += b"\xc0\x0c\x00\x01\x00\x01\x00\x00\x00\x3c\x00\x04\x7f\x00\x00\x01"
                sock.sendto(resp, addr)
        threading.Thread(target=_loop, daemon=True).start()
        print("Local DNS listening on 127.0.0.1:53", flush=True)
    except Exception as e:
        print("Local DNS err:", e, flush=True)

def start_mms_httpd():
    _start_local_dns()
    for port in (80, 19876):
        try:
            socketserver.ThreadingTCPServer.allow_reuse_address = True
            srv = socketserver.ThreadingTCPServer(("127.0.0.1", port), _MmsHttpHandler)
            threading.Thread(target=srv.serve_forever, daemon=True).start()
            print("MMS httpd listening on 127.0.0.1:" + str(port), flush=True)
        except Exception as e:
            print("MMS httpd err port", port, e, flush=True)

def _uvar(v):
    out = [v & 0x7F]; v >>= 7
    while v > 0: out.append(0x80 | (v & 0x7F)); v >>= 7
    out.reverse(); return bytes(out)

def _enc_from(sender):
    addr = (sender or "+0000000000").encode("utf-8", "ignore") + b"/TYPE=PLMN\x00"
    enc = bytes([len(addr) + 1, 0x83]) + addr
    val = b"\x80" + enc
    return b"\x89" + bytes([len(val)]) + val

def build_retrieve_pdu(sender, text, attachments):
    hdr = bytearray([0x8C, 0x84])
    hdr += b"\x98" + uuid.uuid4().hex[:12].encode("ascii") + b"\x00"
    hdr += b"\x8D\x93"
    hdr += _enc_from(sender)
    hdr += b"\x99\x80"
    hdr += b"\x84\xA3"
    parts = []
    if text:
        ct = b"\x03\x83\x81\xEA\x8Etext0.txt\x00"
        parts.append((ct, text.encode("utf-8", "ignore")))
    for idx, p in enumerate(attachments or []):
        if p and os.path.isfile(p):
            mime = mimetypes.guess_type(p)[0] or "application/octet-stream"
            fname = os.path.basename(p) or f"part{idx}.bin"
            try:
                with open(p, "rb") as f: data = f.read()
                if mime == "image/jpeg":
                    ct = b"\x9E\x8E" + fname.encode("ascii", "ignore") + b"\x00"
                elif mime == "image/png":
                    ct = b"\xA0\x8E" + fname.encode("ascii", "ignore") + b"\x00"
                else:
                    ct = mime.encode("ascii", "ignore") + b"\x00\x8E" + fname.encode("ascii", "ignore") + b"\x00"
                parts.append((ct, data))
            except Exception as e:
                print("MMS attach read err:", p, e, flush=True)
    body = bytearray(_uvar(len(parts)))
    for ct, data in parts:
        body += _uvar(len(ct)) + _uvar(len(data)) + ct + data
    return bytes(hdr + body)

def make_notification_ind(sender, text, attachments):
    pdu = build_retrieve_pdu(sender, text, attachments)
    key = f"{uuid.uuid4().hex}.mms"
    _MMS_STORE[key] = pdu
    url = ("http" + "://" + "mms.lindroid/" + key).encode("ascii")
    hdr = bytearray([0x8C, 0x82])
    hdr += b"\x98" + uuid.uuid4().hex[:12].encode("ascii") + b"\x00"
    hdr += b"\x8D\x93"
    hdr += _enc_from(sender)
    hdr += b"\x8A\x80"
    sz = max(1, (len(pdu).bit_length() + 7) // 8)
    hdr += b"\x8E" + bytes([sz]) + len(pdu).to_bytes(sz, "big")
    hdr += b"\x88\x06\x80\x04\x70\xdb\xd8\x80"
    hdr += b"\x83" + url + b"\x00"
    return b"\x01\x06\x03\xBE\xAF\x84" + bytes(hdr)

def sync_spacebar_mmsc(mccmnc, op_name=""):
    local_mmsc = "http" + "://" + "127.0.0.1:19876/send"
    rc = "/home/lindroid/.config/spacebarrc"
    for grp in ("MMSSettings", "MMS Settings", "Multimedia messages", "MMS", "General"):
        subprocess.run(["runuser", "-u", "lindroid", "--", "kwriteconfig6", "--file", rc, "--group", grp, "--key", "mmsc", local_mmsc], check=False)
        subprocess.run(["runuser", "-u", "lindroid", "--", "kwriteconfig6", "--file", rc, "--group", grp, "--key", "mmsProxy", ""], check=False)
        subprocess.run(["runuser", "-u", "lindroid", "--", "kwriteconfig6", "--file", rc, "--group", grp, "--key", "mmsPort", "80"], check=False)
        subprocess.run(["runuser", "-u", "lindroid", "--", "kwriteconfig6", "--file", rc, "--group", grp, "--key", "autoDownload", "--type", "bool", "true"], check=False)


def deliver_incoming_mms_to_spacebar(sender, text, attachments):
    import sqlite3, shutil, json, zlib
    phone = "".join(ch for ch in str(sender) if ch.isdigit() or ch == "+")
    if len(phone) == 10 and phone.isdigit():
        phone = "+1" + phone
    db_path = "/home/lindroid/.local/share/spacebar/messages.sqlite"
    att_root = "/home/lindroid/.local/share/spacebar/attachments"

    subprocess.run(["runuser", "-u", "lindroid", "--", "killall", "-TERM", "spacebar-daemon"], check=False)
    time.sleep(0.15)

    con = sqlite3.connect(db_path, timeout=10.0)
    con.execute("PRAGMA busy_timeout = 5000")
    for (p,) in con.execute("SELECT DISTINCT phoneNumber FROM Messages").fetchall():
        digits = "".join(ch for ch in str(p or "") if ch.isdigit())
        if digits and digits[-10:] == phone[-10:]:
            phone = p
            break

    sub = None
    for (att_str,) in con.execute("SELECT attachments FROM Messages WHERE phoneNumber = ? AND attachments LIKE '%fileName%' ORDER BY time DESC LIMIT 10", (phone,)).fetchall():
        try:
            for item in json.loads(att_str):
                fn = item.get("fileName", "")
                if fn and os.path.isdir(att_root):
                    for d in os.listdir(att_root):
                        if os.path.isfile(os.path.join(att_root, d, fn)):
                            sub = d
                            break
                if sub: break
        except Exception:
            pass
        if sub: break
    if not sub:
        # Qt6 qHash(QString) uses SipHash/DJB-style seed 0; check via python/ctypes or fallback to crc32
        sub = str(zlib.crc32(phone.encode("utf-16le")) & 0x7fffffff)
    dst_dir = os.path.join(att_root, sub)
    os.makedirs(dst_dir, exist_ok=True)

    atts_json = []
    smil_parts = []
    total_sz = 0
    for src in (attachments or []):
        if not os.path.isfile(src):
            continue
        ext = os.path.splitext(src)[1].lower() or ".jpg"
        if ext == ".jpeg":
            ext = ".jpg"
        mime = mimetypes.guess_type(src)[0] or "image/jpeg"
        icon = mime.replace("/", "-")
        fname = uuid.uuid4().hex[:15] + ext
        disp_name = os.path.splitext(os.path.basename(src))[0] + ext
        dst = os.path.join(dst_dir, fname)
        shutil.copy2(src, dst)
        os.chmod(dst, 0o664)
        sz = os.path.getsize(dst)
        total_sz += sz
        atts_json.append({
            "fileName": fname,
            "iconName": icon,
            "mimeType": mime,
            "name": disp_name,
            "size": sz,
            "text": ""
        })
        if mime.startswith("image/"):
            smil_parts.append(f'<img src="{disp_name}" region="Image" />')
        elif mime.startswith("video/"):
            smil_parts.append(f'<video src="{disp_name}" region="Image" />')
        else:
            smil_parts.append(f'<ref src="{disp_name}" />')

    clean_text = (text or "").strip()
    if clean_text:
        tb = clean_text.encode("utf-8")
        total_sz += len(tb)
        atts_json.append({
            "fileName": "",
            "iconName": "text-plain",
            "mimeType": "text/plain",
            "name": "text01.txt",
            "size": len(tb),
            "text": clean_text
        })
        smil_parts.append('<text src="text01.txt" region="Text" />')

    smil = '<smil><head><layout><root-layout/><region id="Image" fit="meet" top="0" left="0" height="80%" width="100%"/><region id="Text" top="80%" left="0" height="20%" width="100%"/></layout></head><body><par dur="5000ms">' + "".join(smil_parts) + '</par></body></smil>'
    msg_id = uuid.uuid4().hex[:10]
    now_ms = int(time.time() * 1000)

    con.execute(
        "INSERT INTO Messages (id, phoneNumber, text, time, read, delivered, sentByMe, attachments, smil, fromNumber, messageId, deliveryReport, readReport, pendingDownload, contentLocation, expires, size) VALUES (?, ?, ?, ?, 0, 1, 0, ?, ?, ?, ?, 0, 0, 0, ?, 0, ?)",
        (msg_id, phone, "", now_ms, json.dumps(atts_json), smil, phone, msg_id, "", total_sz)
    )
    con.commit()
    con.close()

    subprocess.run(["chown", "-R", "lindroid:lindroid", att_root, db_path], check=False)
    env_cmd = ["runuser", "-u", "lindroid", "--", "env", "XDG_RUNTIME_DIR=/run/user/1000", "DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus"]
    subprocess.run(env_cmd + ["gdbus", "call", "--session", "--dest", "org.kde.spacebar.Daemon", "--object-path", "/Daemon", "--method", "org.freedesktop.DBus.Peer.Ping"], check=False)
    subprocess.run(env_cmd + ["gdbus", "emit", "--session", "--object-path", "/Daemon", "--signal", "org.kde.spacebar.Daemon.messageAdded", phone, msg_id], check=False)
    body = clean_text if clean_text else f"{len(attachments or [])} Attachment(s)"
    subprocess.run(env_cmd + ["gdbus", "call", "--session", "--dest", "org.freedesktop.Notifications", "--object-path", "/org/freedesktop/Notifications", "--method", "org.freedesktop.Notifications.Notify", "Messages", "0", "org.kde.spacebar", f"MMS from {phone}", body, "[]", "{}", "5000"], check=False)
    print("Delivered incoming MMS to spacebar:", msg_id, phone, "atts=", len(atts_json), flush=True)
