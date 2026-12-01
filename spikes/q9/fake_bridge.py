"""Fake Almighty bridge: 401 without the right bearer token. Usage: fake_bridge.py <token-file> <port>"""
import http.server, sys
TOKEN = open(sys.argv[1]).read().strip()
class H(http.server.BaseHTTPRequestHandler):
    def _go(self):
        ok = self.headers.get("Authorization") == "Bearer " + TOKEN
        body = b'{"ok": true, "result": "bridge reached WITH token"}' if ok else b'{"ok": false, "error": {"code": 401}}'
        self.send_response(200 if ok else 401); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
        sys.stderr.write("bridge: %s auth=%s\n" % (self.path, ok))
    do_GET = do_POST = _go
    def log_message(self, *a): pass
http.server.ThreadingHTTPServer(("127.0.0.1", int(sys.argv[2])), H).serve_forever()
