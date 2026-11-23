#!/usr/bin/env python3
import select, socket, struct, threading

def connect_ipv4(host, port, timeout=10):
    infos = socket.getaddrinfo(host, port, socket.AF_INET, socket.SOCK_STREAM)
    last_err = None
    for fam, stype, proto, _, sa in infos:
        s = socket.socket(fam, stype, proto)
        s.settimeout(timeout)
        try:
            s.connect(sa)
            s.settimeout(None)
            return s
        except Exception as e:
            last_err = e
            s.close()
    raise last_err or OSError("connect failed")

def parse_tls_sni(data):
    try:
        if len(data) < 43 or data[0] != 0x16 or data[5] != 0x01:
            return None
        pos = 43
        sid_len = data[pos]
        pos += 1 + sid_len
        if pos + 2 > len(data):
            return None
        cs_len = struct.unpack("!H", data[pos:pos+2])[0]
        pos += 2 + cs_len
        if pos + 1 > len(data):
            return None
        cm_len = data[pos]
        pos += 1 + cm_len
        if pos + 2 > len(data):
            return None
        ext_end = pos + 2 + struct.unpack("!H", data[pos:pos+2])[0]
        pos += 2
        while pos + 4 <= ext_end and pos + 4 <= len(data):
            etype, elen = struct.unpack("!HH", data[pos:pos+4])
            pos += 4
            if etype == 0x0000 and pos + 5 <= len(data):
                sni_len = struct.unpack("!H", data[pos+3:pos+5])[0]
                return data[pos+5:pos+5+sni_len].decode("ascii")
            pos += elen
    except Exception:
        pass
    return None

def parse_http_host(data):
    try:
        head = data.split(b"\r\n\r\n", 1)[0].decode("latin1")
        for ln in head.split("\r\n")[1:]:
            if ln.lower().startswith("host:"):
                hp = ln.split(":", 1)[1].strip()
                if ":" in hp:
                    h, p = hp.rsplit(":", 1)
                    return h, int(p)
                return hp, 80
    except Exception:
        pass
    return None, 80

def is_aaaa_query(pkt):
    try:
        if len(pkt) < 17:
            return False
        idx = 12
        while idx < len(pkt) and pkt[idx] != 0:
            ln = pkt[idx]
            if ln >= 192:
                idx += 2
                break
            idx += 1 + ln
        else:
            idx += 1
        if idx + 2 <= len(pkt):
            qtype = struct.unpack("!H", pkt[idx:idx+2])[0]
            return qtype == 28
    except Exception:
        pass
    return False

def dns_loop():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("0.0.0.0", 1053))
    while True:
        data, addr = s.recvfrom(4096)
        threading.Thread(target=handle_dns, args=(s, data, addr), daemon=True).start()

def handle_dns(srv, data, addr):
    if is_aaaa_query(data):
        resp = data[:2] + b"\x81\x80\x00\x01\x00\x00\x00\x00\x00\x00" + data[12:]
        srv.sendto(resp, addr)
        return
    u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    u.settimeout(3.0)
    try:
        u.sendto(data, ("8.8.8.8", 53))
        resp, _ = u.recvfrom(4096)
        srv.sendto(resp, addr)
    except Exception:
        pass
    finally:
        u.close()

def relay(a, b):
    try:
        while True:
            rd, _, _ = select.select([a, b], [], [], 60)
            if not rd:
                break
            for s in rd:
                data = s.recv(16384)
                if not data:
                    return
                (b if s is a else a).sendall(data)
    except Exception:
        pass

def recv_initial(c):
    buf = c.recv(4096)
    if not buf:
        return b""
    if buf[0] == 0x16 and len(buf) >= 5:
        rec_len = struct.unpack("!H", buf[3:5])[0] + 5
        while len(buf) < rec_len and len(buf) < 32768:
            chunk = c.recv(4096)
            if not chunk:
                break
            buf += chunk
    elif b"\r\n\r\n" not in buf:
        while b"\r\n\r\n" not in buf and len(buf) < 16384:
            chunk = c.recv(4096)
            if not chunk:
                break
            buf += chunk
    return buf

def handle_transparent(c, default_port):
    r = None
    try:
        c.settimeout(5.0)
        first = recv_initial(c)
        if not first:
            return
        c.settimeout(None)
        sni = parse_tls_sni(first)
        if sni:
            r = connect_ipv4(sni, default_port)
        else:
            host, port = parse_http_host(first)
            if not host:
                print(f"UNPARSED port={default_port} len={len(first)} head={first[:16].hex()}", flush=True)
                return
            r = connect_ipv4(host, port)
        r.sendall(first)
        relay(c, r)
    except Exception as e:
        print(f"PROXY_ERR port={default_port}: {e}", flush=True)
    finally:
        c.close()
        if r:
            try: r.close()
            except Exception: pass

def serve_port(local_port, default_port):
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", local_port))
    srv.listen(256)
    while True:
        conn, _ = srv.accept()
        threading.Thread(target=handle_transparent, args=(conn, default_port), daemon=True).start()

threading.Thread(target=dns_loop, daemon=True).start()
threading.Thread(target=serve_port, args=(12380, 80), daemon=True).start()
threading.Thread(target=serve_port, args=(12853, 853), daemon=True).start()
serve_port(12443, 443)
