"""Allow-list CONNECT proxy for a workshop (outside the boundary). Listens on a unix socket; only CONNECT to listed
hosts (exact or .suffix) passes, chained through an upstream HTTP proxy if UPSTREAM=host:port is set, else direct.
Usage: egress_proxy.py <unix-socket> <host>[,<host>...]   (e.g. api.anthropic.com,.example.com)"""
import os, socket, sys, threading
SOCK, ALLOW = sys.argv[1], [h.strip() for h in sys.argv[2].split(",") if h.strip()]
UP = os.environ.get("UPSTREAM")
def allowed(host):
    return any(host == a or (a.startswith(".") and (host.endswith(a) or host == a[1:])) for a in ALLOW)
def pipe(a, b):
    try:
        while (d := a.recv(65536)):
            b.sendall(d)
    except OSError:
        pass
    finally:
        for s in (a, b):
            try: s.shutdown(socket.SHUT_RDWR)
            except OSError: pass
def serve(c):
    try:
        head = b""
        while b"\r\n\r\n" not in head and len(head) < 8192:
            d = c.recv(4096)
            if not d: return
            head += d
        line = head.split(b"\r\n", 1)[0].decode("latin1").split()
        if len(line) < 2 or line[0] != "CONNECT":
            c.sendall(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n"); sys.stderr.write("egress: refused non-CONNECT %s\n" % line[:2]); return
        host, port = line[1].rsplit(":", 1)
        if not allowed(host):
            c.sendall(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n"); sys.stderr.write("egress: refused %s\n" % host); return
        if UP:
            h, p = UP.rsplit(":", 1); s = socket.create_connection((h, int(p)), 10)
            s.sendall(head.split(b"\r\n\r\n", 1)[0] + b"\r\n\r\n")   # forward the CONNECT; upstream answers 200
        else:
            s = socket.create_connection((host, int(port)), 10); c.sendall(b"HTTP/1.1 200 Connection established\r\n\r\n")
        sys.stderr.write("egress: allowed %s\n" % host)
        threading.Thread(target=pipe, args=(s, c), daemon=True).start(); pipe(c, s)
    except OSError as e:
        sys.stderr.write("egress: error %s\n" % e)
try: os.unlink(SOCK)
except FileNotFoundError: pass
srv = socket.socket(socket.AF_UNIX); srv.bind(SOCK); os.chmod(SOCK, 0o666); srv.listen(64)
while True:
    c, _ = srv.accept(); threading.Thread(target=serve, args=(c,), daemon=True).start()
