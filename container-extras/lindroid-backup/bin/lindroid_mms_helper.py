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
            srv = socketserver.ThreadingTCPServer(("0.0.0.0", port), _MmsHttpHandler)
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
    hdr += b"\x88\x06\x81\x04\x00\x01\x51\x80"
    hdr += b"\x83" + url + b"\x00"
    return b"\x01\x06\x03\xBE\xAF\x84" + bytes(hdr)

def sync_spacebar_mmsc(mccmnc, op_name=""):
    local_mmsc = "http" + "://" + "127.0.0.1:19876/send"
    rc = "/home/lindroid/.config/spacebarrc"
    for grp in ("MMSSettings", "MMS Settings", "Multimedia messages", "MMS", "General"):
        subprocess.run(["runuser", "-u", "lindroid", "--", "kwriteconfig6", "--file", rc, "--group", grp, "--key", "mmsc", local_mmsc], check=False)
        subprocess.run(["runuser", "-u", "lindroid", "--", "kwriteconfig6", "--file", rc, "--group", grp, "--key", "mmsProxy", "127.0.0.1"], check=False)
        subprocess.run(["runuser", "-u", "lindroid", "--", "kwriteconfig6", "--file", rc, "--group", grp, "--key", "mmsPort", "19876"], check=False)
        subprocess.run(["runuser", "-u", "lindroid", "--", "kwriteconfig6", "--file", rc, "--group", grp, "--key", "autoDownload", "--type", "bool", "true"], check=False)



def _qt6_attachments_folder(phone: str) -> str:
    import ctypes
    qt = ctypes.CDLL("libQt6Core.so.6")
    qhash_sv = qt._Z5qHash11QStringViewm
    qhash_sv.argtypes = [ctypes.c_ssize_t, ctypes.c_void_p, ctypes.c_size_t]
    qhash_sv.restype = ctypes.c_size_t
    u16 = phone.encode("utf-16-le")
    buf = ctypes.create_string_buffer(u16)
    hval = qhash_sv(len(phone), ctypes.cast(buf, ctypes.c_void_p), 0)
    return str(hval & 0xFFFFFFFF)

def deliver_incoming_mms_to_spacebar(sender, text, attachments):
    import sqlite3, shutil, json, zlib
    digits = "".join(ch for ch in str(sender) if ch.isdigit())
    last10 = digits[-10:] if len(digits) >= 10 else digits
    phone = f"+1 {last10[:3]}-{last10[3:6]}-{last10[6:]}" if len(last10) == 10 else str(sender).strip()
    db_path = "/home/lindroid/.local/share/spacebar/messages.sqlite"
    att_root = os.path.join("/home/lindroid/.local/share/spacebar/attachments", _qt6_attachments_folder(phone))

    subprocess.run(["runuser", "-u", "lindroid", "--", "killall", "-TERM", "spacebar-daemon"], check=False)
    time.sleep(0.2)
    con = sqlite3.connect(db_path, timeout=30.0)
    now_ms = int(time.time() * 1000)
    if not text:
        prev = con.execute(
            "SELECT id, text, time FROM Messages WHERE phoneNumber = ? AND sentByMe = 0 AND (attachments IS NULL OR attachments = '') ORDER BY time DESC LIMIT 1",
            (phone,)
        ).fetchone()
        if prev and prev[1] and (now_ms - int(prev[2])) <= 60000:
            text = str(prev[1])
            con.execute("DELETE FROM Messages WHERE id = ?", (prev[0],))
    msg_id = uuid.uuid4().hex[:10]
    os.makedirs(att_root, exist_ok=True)
    att_list = []
    smil_parts = []
    EXT_MIME = {
        ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png",
        ".gif": "image/gif", ".webp": "image/webp", ".heic": "image/heic", ".heif": "image/heif",
        ".mp4": "video/mp4", ".3gp": "video/3gpp", ".3g2": "video/3gpp2", ".webm": "video/webm",
        ".amr": "audio/amr", ".awb": "audio/amr-wb", ".mp3": "audio/mpeg",
        ".m4a": "audio/mp4", ".ogg": "audio/ogg", ".wav": "audio/wav",
        ".vcf": "text/x-vcard", ".ics": "text/calendar", ".pdf": "application/pdf"
    }
    for src in (attachments or []):
        if not os.path.exists(src):
            continue
        ext = os.path.splitext(src)[1].lower() or ".bin"
        if ext == ".jpeg":
            ext = ".jpg"
        mime = EXT_MIME.get(ext) or mimetypes.guess_type(src)[0] or "application/octet-stream"
        icon = mime.replace("/", "-")
        fname = uuid.uuid4().hex[:15] + ext
        dst = os.path.join(att_root, fname)
        shutil.copy2(src, dst)
        os.chmod(dst, 0o664)
        shutil.chown(dst, "lindroid", "lindroid")
        disp_name = os.path.splitext(os.path.basename(src))[0] + ext
        att_list.append({
            "fileName": fname,
            "iconName": icon,
            "mimeType": mime,
            "name": disp_name,
            "size": os.path.getsize(dst),
            "text": ""
        })
        if mime.startswith("image/"):
            smil_parts.append(f'<img src="{disp_name}" region="Image" />')
        elif mime.startswith("video/"):
            smil_parts.append(f'<video src="{disp_name}" region="Image" />')
        elif mime.startswith("audio/"):
            smil_parts.append(f'<audio src="{disp_name}" />')
        else:
            smil_parts.append(f'<ref src="{disp_name}" />')
    if text:
        att_list.append({
            "fileName": "",
            "iconName": "text-plain",
            "mimeType": "text/plain",
            "name": "text01.txt",
            "size": len(text.encode("utf-8")),
            "text": text
        })
        smil_parts.append('<text src="text01.txt" region="Text" />')
    smil = f'<smil><head><layout><root-layout/><region id="Image" fit="meet" top="0" left="0" height="80%" width="100%"/><region id="Text" top="80%" left="0" height="20%" width="100%"/></layout></head><body><par dur="5000ms">{"".join(smil_parts)}</par></body></smil>'
    con.execute(
        "INSERT INTO Messages (id, phoneNumber, text, time, read, delivered, sentByMe, attachments, smil, fromNumber, messageId, tapbacks) VALUES (?, ?, ?, ?, 0, 1, 0, ?, ?, ?, ?, NULL)",
        (msg_id, phone, None if att_list else text, now_ms, json.dumps(att_list) if att_list else None, smil if att_list else None, phone, msg_id)
    )
    con.commit()
    con.close()
    subprocess.Popen(
        ["runuser", "-u", "lindroid", "--", "env", "DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus", "/usr/lib/aarch64-linux-gnu/libexec/spacebar-daemon"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
    )
    body = text or f"{len([a for a in att_list if a['fileName']])} attachment(s)"
    notify_py = (
        "import subprocess, sys, time; "
        "p = subprocess.Popen(['gdbus', 'monitor', '--session', '--dest', 'org.freedesktop.Notifications', '--object-path', '/org/freedesktop/Notifications'], stdout=subprocess.PIPE, text=True); "
        "r = subprocess.check_output(['gdbus', 'call', '--session', '--dest', 'org.freedesktop.Notifications', '--object-path', '/org/freedesktop/Notifications', '--method', 'org.freedesktop.Notifications.Notify', 'Messages', '0', 'org.kde.spacebar', sys.argv[1], sys.argv[2], '[\"default\", \"Open\"]', '{\"desktop-entry\": <\"org.kde.spacebar\">}', '6000'], text=True); "
        "nid = r.strip().strip('(),').split()[-1]; t0 = time.time(); "
        "[(subprocess.Popen(['spacebar', sys.argv[3]]), sys.exit(0)) for line in iter(p.stdout.readline, '')  if ('ActionInvoked' in line and f'uint32 {nid},' in line) or (time.time() - t0 > 60 and sys.exit(0))]"
    )
    env_cmd = ["runuser", "-u", "lindroid", "--", "env", "DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus"]
    subprocess.Popen(env_cmd + ["python3", "-c", notify_py, f"MMS from {phone}", body, phone], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    print("Delivered incoming MMS to spacebar:", msg_id, phone, "atts=", len(att_list), flush=True)


def merge_sms_into_recent_mms(sender, text):
    import sqlite3, json
    if not text or not str(text).strip():
        return False
    digits = "".join(ch for ch in str(sender) if ch.isdigit())
    last10 = digits[-10:] if len(digits) >= 10 else digits
    phone = f"+1 {last10[:3]}-{last10[3:6]}-{last10[6:]}" if len(last10) == 10 else str(sender).strip()
    db_path = "/home/lindroid/.local/share/spacebar/messages.sqlite"
    subprocess.run(["runuser", "-u", "lindroid", "--", "killall", "-TERM", "spacebar-daemon"], check=False)
    time.sleep(0.2)
    con = sqlite3.connect(db_path, timeout=30.0)
    now_ms = int(time.time() * 1000)
    row = con.execute(
        "SELECT id, attachments, smil, time FROM Messages WHERE phoneNumber = ? AND sentByMe = 0 AND attachments IS NOT NULL ORDER BY time DESC LIMIT 1",
        (phone,)
    ).fetchone()
    merged = False
    if row and (now_ms - int(row[3])) <= 60000:
        atts = json.loads(row[1])
        if not any(a.get("mimeType") == "text/plain" for a in atts):
            atts.append({
                "fileName": "",
                "iconName": "text-plain",
                "mimeType": "text/plain",
                "name": "text01.txt",
                "size": len(str(text).encode("utf-8")),
                "text": str(text)
            })
            smil = str(row[2] or "").replace("</par>", '<text src="text01.txt" region="Text" /></par>')
            con.execute("UPDATE Messages SET attachments = ?, smil = ? WHERE id = ?", (json.dumps(atts), smil, row[0]))
            con.commit()
            merged = True
    con.close()
    subprocess.Popen(
        ["runuser", "-u", "lindroid", "--", "env", "DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus", "/usr/lib/aarch64-linux-gnu/libexec/spacebar-daemon"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
    )
    return merged


def register_incoming_mms_wap_push(sender: str, pdu_b64: str) -> bytes:
    raw = base64.b64decode(pdu_b64)
    key = f"{uuid.uuid4().hex}.mms"
    _MMS_STORE[key] = raw
    url = ("http" + "://" + "mms.lindroid/" + key).encode("ascii")
    hdr = bytearray([0x8C, 0x82])
    hdr += b"\x98" + uuid.uuid4().hex[:12].encode("ascii") + b"\x00"
    hdr += b"\x8D\x93"
    hdr += _enc_from(sender)
    hdr += b"\x8A\x80"
    sz = max(1, (len(raw).bit_length() + 7) // 8)
    hdr += b"\x8E" + bytes([sz]) + len(raw).to_bytes(sz, "big")
    hdr += b"\x88\x06\x81\x04\x00\x01\x51\x80"
    hdr += b"\x83" + url + b"\x00"
    return b"\x01\x06\x03\xBE\xAF\x84" + bytes(hdr)
