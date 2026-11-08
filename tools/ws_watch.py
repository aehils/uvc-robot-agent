#!/usr/bin/env python3
"""Watch the agent's WS /v1/stream from the laptop, standard library only.

  ws_watch.py <host> <port> [--secs N] [--lease CONTROLLER] [--raw]

The token, if any, comes from $AGENT_TOKEN (--token T also works, but shows in `ps`).

One line per second (or every message with --raw). --lease sends {"lease": CONTROLLER}
every 2 s on the stream, as the phone can instead of POST /v1/lease. Answers pings.
"""
import base64, hashlib, json, os, socket, struct, sys, time

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def args():
    a = sys.argv[1:]
    if len(a) < 2:
        print(__doc__); sys.exit(2)
    opt = {"host": a[0], "port": int(a[1]), "secs": 0, "token": os.environ.get("AGENT_TOKEN") or None, "lease": None, "raw": False}
    i = 2
    while i < len(a):
        k = a[i]
        if k == "--raw": opt["raw"] = True; i += 1; continue
        opt[k[2:]] = a[i + 1]; i += 2
    opt["secs"] = float(opt["secs"])
    return opt


def recv_exact(s, n):
    b = b""
    while len(b) < n:
        c = s.recv(n - len(b))
        if not c: raise EOFError
        b += c
    return b


def send(s, opcode, payload=b""):
    mask = os.urandom(4)
    n = len(payload)
    head = bytes([0x80 | opcode])
    if n < 126: head += bytes([0x80 | n])
    elif n < 65536: head += bytes([0x80 | 126]) + struct.pack(">H", n)
    else: head += bytes([0x80 | 127]) + struct.pack(">Q", n)
    s.sendall(head + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(payload)))


def frame(s):
    b0, b1 = recv_exact(s, 2)
    n = b1 & 0x7F
    if n == 126: n = struct.unpack(">H", recv_exact(s, 2))[0]
    elif n == 127: n = struct.unpack(">Q", recv_exact(s, 8))[0]
    return b0 & 0x0F, recv_exact(s, n)


def line(st):
    l, se, r = st["lamp"], st["sensor"], st["robot"]
    return "lamp %s left %ss cd %ss | sensor %s mask %02X person %s | batt %s estop %s | controller %s | faults %s | off: %s" % (
        l["state"], (l.get("leftMs") or 0) // 1000, (l.get("countdownMs") or 0) // 1000, se["mode"], se["mask"], se["person"],
        r["battery"], r["estop"], st.get("controller"), ",".join(st["faults"]) or "none", l["lastOffReason"])


def main():
    o = args()
    s = socket.create_connection((o["host"], o["port"]), timeout=5)
    key = base64.b64encode(os.urandom(16)).decode()
    req = "GET /v1/stream HTTP/1.1\r\nHost: %s:%d\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" \
          "Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n" % (o["host"], o["port"], key)
    if o["token"]: req += "Authorization: Bearer %s\r\n" % o["token"]
    s.sendall((req + "\r\n").encode())
    head = b""
    while not head.endswith(b"\r\n\r\n"): head += recv_exact(s, 1)
    status = head.split(b" ")[1].decode()
    want = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
    if status != "101" or want.encode() not in head:
        print("stream refused: " + head.decode(errors="replace").splitlines()[0]); sys.exit(1)
    t0 = last_print = last_lease = time.time()
    n = n_window = 0
    while not o["secs"] or time.time() - t0 < o["secs"]:
        if o["lease"] and time.time() - last_lease >= 2:
            msg = {"lease": o["lease"]}
            if o["token"]: msg["token"] = o["token"]
            send(s, 0x1, json.dumps(msg).encode()); last_lease = time.time()
        try:
            op, p = frame(s)
        except socket.timeout:
            print("%s no message for 5 s" % time.strftime("%T")); continue
        except EOFError:
            print("%s stream closed by the agent" % time.strftime("%T")); break
        if op == 0x9: send(s, 0xA, p); continue
        if op == 0x8:
            code = struct.unpack(">H", p[:2])[0] if len(p) >= 2 else None
            print("%s closed: %s %s" % (time.strftime("%T"), code, p[2:].decode(errors="replace"))); break
        if op != 0x1: continue
        m = json.loads(p)
        if "lease" in m:
            if not m["ok"] or o["raw"]: print("%s lease %s: %s %s" % (time.strftime("%T"), m["lease"], m["ok"], m.get("reasons")))
            continue
        n += 1; n_window += 1
        if o["raw"]: print(p.decode()); continue
        if time.time() - last_print >= 1:
            print("%s %.1f/s %s" % (time.strftime("%T"), n_window / (time.time() - last_print), line(m)))
            last_print = time.time(); n_window = 0
    print("%d state messages in %.1f s (%.1f/s)" % (n, time.time() - t0, n / max(time.time() - t0, 0.001)))


if __name__ == "__main__":
    main()
