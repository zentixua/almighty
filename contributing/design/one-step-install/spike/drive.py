#!/usr/bin/env python3
"""The spike's runs: a real NeoForge server with Almighty and the spike mod, on Linux, Windows or macOS, or in a container.

  python3 drive.py <work folder> --base <installed NeoForge server> --almighty <jar> --spike <jar> [--image <docker image>] [phases...]

No model: ANTHROPIC_BASE_URL is a stand-in here that starts an answer and never ends it, so a Claude Code stays busy."""
import argparse, glob, http.server, json, os, re, shutil, signal, subprocess, sys, threading, time, urllib.request
import psutil

ap = argparse.ArgumentParser()
ap.add_argument("work"); ap.add_argument("--base"); ap.add_argument("--almighty"); ap.add_argument("--spike")
ap.add_argument("--image"); ap.add_argument("--memory", default="4096"); ap.add_argument("--java", default="java")
ap.add_argument("--update", help="a newer almighty jar, for the phase update")
ap.add_argument("--home", help="the folder with .almighty-gm-host (default: this user's)"); ap.add_argument("--port", type=int, default=25650)
ap.add_argument("phases", nargs="*")
a = ap.parse_intermixed_args()
W = os.path.abspath(a.work); HOME = os.path.abspath(a.home or os.path.expanduser("~"))
RT = os.path.join(W, "almighty-host/runtime") if a.image else os.path.join(HOME, ".almighty-gm-host/runtime")
RT = os.path.normpath(RT)
WIN = os.name == "nt"


class Model(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"
    seen = 0
    def log_message(self, *_): pass
    def do_POST(self):
        self.rfile.read(int(self.headers.get("content-length", 0)))
        Model.seen += 1
        self.send_response(200); self.send_header("content-type", "text/event-stream"); self.end_headers()
        m = {"type": "message_start", "message": {"id": "m", "type": "message", "role": "assistant", "model": "x", "content": [], "stop_reason": None,
             "stop_sequence": None, "usage": {"input_tokens": 1, "output_tokens": 1}}}
        try:
            self.wfile.write(f"event: message_start\ndata: {json.dumps(m)}\n\n".encode()); self.wfile.flush()
            for _ in range(600):
                time.sleep(1); self.wfile.write(b'event: ping\ndata: {"type": "ping"}\n\n'); self.wfile.flush()
        except OSError: pass


srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Model); srv.daemon_threads = True
threading.Thread(target=srv.serve_forever, daemon=True).start()
MODEL = f"http://127.0.0.1:{srv.server_port}"
T0 = time.time()
def say(s): print(f"[{time.time() - T0:6.1f}] {s}", flush=True)


def env():
    e = {k: v for k, v in os.environ.items() if not re.match(r"(CLAUDE|ANTHROPIC|ALMIGHTY)", k, re.I)}
    return {**e, "ANTHROPIC_API_KEY": "not-a-key", "ANTHROPIC_BASE_URL": MODEL, **({"HOME": HOME} if a.home else {})}


def state(f): return sorted(glob.glob(RT + "/servers/*/state/" + f), key=os.path.getmtime)[-1]
def ver(): return os.path.basename(glob.glob(RT + "/host-*")[0])[5:]


def prepare():
    os.makedirs(W, exist_ok=True)
    for f in ("libraries",): shutil.copytree(os.path.join(a.base, f), os.path.join(W, f), dirs_exist_ok=True)
    os.makedirs(os.path.join(W, "mods"), exist_ok=True); os.makedirs(os.path.join(W, "config"), exist_ok=True)
    for j in (a.almighty, a.spike):
        if j: shutil.copy(j, os.path.join(W, "mods"))
    open(os.path.join(W, "config/almighty-common.toml"), "w").write(f"[bridge]\nport = {a.port}\n")
    open(os.path.join(W, "eula.txt"), "w").write("eula=true\n")
    open(os.path.join(W, "server.properties"), "w").write("server-ip=127.0.0.1\nserver-port=" + str(a.port - 100) + "\nonline-mode=false\nlevel-type=minecraft\\:flat\n"
        "generate-structures=false\nview-distance=4\nsimulation-distance=4\nsync-chunk-writes=false\n")


class Server:
    n = 0
    def __init__(self, *props):
        args = os.path.relpath(glob.glob(os.path.join(W if os.path.isdir(W + "/libraries") else a.base, "libraries/net/neoforged/neoforge/*/" + ("win" if WIN else "unix") + "_args.txt"))[0], W)
        java = ["-Xmx2G", f"-Dspike.port={a.port}", *([] if a.image else [f"-Duser.home={HOME}"]), *props, "@" + args.replace("\\", "/"), "nogui"]
        Server.n += 1; self.name = f"spike{Server.n}"
        cmd = [a.java, *java]
        if a.image:   # Wings: environment/docker/container.go
            caps = "setpcap mknod audit_write net_raw dac_override fowner fsetid net_bind_service sys_chroot setfcap".split()
            # A proxy of this machine reaches the container as it reaches this process.
            px = [x for k in ("HTTPS_PROXY", "https_proxy") if os.environ.get(k) for x in ("-e", f"{k}={os.environ[k]}")]
            extra = os.environ.get("SPIKE_DOCKER", "").split()
            cmd = ["docker", "run", "--rm", "-i", "--name", self.name, "--read-only", "--security-opt", "no-new-privileges",
                   *[x for c in caps for x in ("--cap-drop", c)], "--tmpfs", "/tmp:rw,exec,nosuid,size=100M", "--pids-limit", "512",
                   "--memory", a.memory + "m", "--memory-swap", a.memory + "m", "--user", f"{os.getuid() or 988}:{os.getgid() or 988}", "-v", f"{W}:/home/container",
                   "-w", "/home/container", "-e", "HOME=/home/container", "-e", "USER=container", "-e", "ANTHROPIC_API_KEY=not-a-key", "-e", f"ANTHROPIC_BASE_URL={MODEL}",
                   "--network", "host", *px, *extra, "--entrypoint", "java", a.image, *java]
        self.t = time.time()
        self.p = subprocess.Popen(cmd, cwd=W, env=env(), stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
        self.lines = []
        threading.Thread(target=self.read, daemon=True).start()
    def read(self):
        log = open(os.path.join(W, "drive.out"), "a", encoding="utf-8")
        for l in self.p.stdout:
            self.lines.append(l.rstrip()); log.write(l); log.flush()
            if "[spike" in l: say("  " + l[l.index("[spike"):].rstrip())
    def wait(self, what, s=240, after=0):
        end = time.time() + s
        while time.time() < end:
            for l in self.lines[after:]:
                if re.search(what, l): return l
            if self.p.poll() is not None: break
            time.sleep(.1)
        print("\n".join(self.lines[-40:])); [print(f, open(f, errors="replace").read()[-3000:]) for f in glob.glob(RT + "/*.log")]
        sys.exit(f"FAILED: no '{what}' (exit {self.p.poll()})")
    def type(self, s): self.p.stdin.write(s + "\n"); self.p.stdin.flush()
    def minds(self):
        n = len(self.lines); self.type("almighty minds"); self.wait("Almighty minds", 20, n); time.sleep(.5)
        say("  /almighty minds: " + " | ".join(re.sub(r"^\[.*?\]: ", "", l) for l in self.lines[n:] if "[spike" not in l)[:600])
    def connected(self):
        n = len(self.lines); self.wait("host connected"); say(f"CONNECTED {time.time() - self.t:.1f} s after the server's start command")
    def kill(self):
        if a.image: subprocess.run(["docker", "kill", self.name], stdout=subprocess.DEVNULL)
        else: psutil.Process(self.p.pid).kill()
        self.p.wait()
    def stop(self):
        t = time.time(); self.type("stop"); self.p.wait(90); say(f"server stopped by 'stop' in {time.time() - t:.1f} s")


def ours():
    """Every process of the host: by its command line or its folder."""
    out = []
    for p in psutil.process_iter(["pid", "name", "cmdline"]):
        try:
            cmd = " ".join(p.info["cmdline"] or [])
            try: cwd = p.cwd()
            except (psutil.Error, OSError): cwd = ""
            if p.pid != os.getpid() and "drive.py" not in cmd and not (p.info["name"] or "").startswith("java") and p.info["name"] not in ("docker", "docker.exe") and any(t.lower() in x.lower() for x in (cmd, cwd) for t in (["/home/container/almighty-host"] if a.image else [RT])): out.append(p)
        except psutil.Error: pass
    return out


def left(when, s=15):
    """How long any process of the host outlives the server."""
    t = time.time()
    while ours() and time.time() - t < s: time.sleep(.1)
    o = ours()
    say(f"{when}: " + (f"STILL THERE after {s} s: {[(p.pid, p.name()) for p in o]}" if o else f"no process of the host left after {time.time() - t:.1f} s"))
    for p in o:
        try: p.kill()
        except psutil.Error: pass


def call(name, args):
    tok = open(os.path.join(W, "config/almighty/token")).read().strip()
    q = urllib.request.Request("http://127.0.0.1:%d/mcp" % a.port, json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}}).encode(),
        {"authorization": "Bearer " + tok, "content-type": "application/json", "accept": "application/json, text/event-stream"})
    r = urllib.request.build_opener(urllib.request.ProxyHandler({})).open(q, timeout=30).read().decode()
    if '"isError":true' in r.replace(" ", ""): say("  " + r[:500])
    return r


def busy():
    """A mind with its Claude Code in the middle of an answer."""
    n = Model.seen; name = "probe"
    if not glob.glob(RT + "/servers/*/state/minds/probe*"): call("mind", {"action": "open", "name": name, "brief": "A probe."})
    call("say", {"deliveries": [{"to": "mind/" + name, "text": "hello"}]})
    t = time.time()
    while Model.seen == n and time.time() - t < 60: time.sleep(.1)
    say(f"  a mind is busy ({Model.seen - n} model calls); processes: {[(p.pid, p.name(), round(p.memory_info().rss / 1e6)) for p in ours()]}")
    if Model.seen == n: print(open(os.path.join(RT, "host.log"), errors="replace").read()[-2000:])


def phase_first():
    say("== first start"); s = Server(); s.connected(); s.minds(); time.sleep(10)
    say("  idle host: " + ", ".join(f"{p.name()} rss {p.memory_info().rss / 1e6:.0f} MB" for p in ours()))
    say(f"  on disk: {sum(os.path.getsize(os.path.join(d, f)) for d, _, fs in os.walk(RT) for f in fs if not os.path.islink(os.path.join(d, f))) / 1e6:.0f} MB")
    busy(); s.stop(); left("after stop")
def phase_kill():
    say("== second start, then the server killed hard"); s = Server(); s.connected(); busy()
    s.kill(); left("after kill -9 of the server")
def phase_crash():
    say("== start after the kill, then a crash of the JVM"); s = Server(); s.connected(); busy()
    if WIN: say("  (no SIGSEGV on Windows: the host itself is killed instead)")
    else: s.p.send_signal(signal.SIGSEGV); s.p.wait(); left("after a JVM crash (SIGSEGV)"); return
    s.stop(); left("after stop")
def phase_host():
    say("== the host alone killed hard"); s = Server(); s.connected(); busy(); time.sleep(1); n = len(s.lines)
    before = {p.pid for p in ours()}
    for p in ours():
        if p.name().startswith("node") and "launch.mjs" in " ".join(p.cmdline()): p.kill()
    t = time.time(); s.wait("host started", 30, n); s.wait("host connected|host started", 30, n); time.sleep(8)
    now = {p.pid for p in ours()}
    say(f"  host back; of the old processes still there: {before & now}; now {[(p.pid, p.name()) for p in ours()]}"); s.minds(); s.stop(); left("after stop")
def phase_both():
    say("== the server and the host killed in one moment (out of memory, power of a container)"); s = Server(); s.connected(); busy()
    for p in [psutil.Process(s.p.pid)] + [p for p in ours() if "launch.mjs" in " ".join(p.cmdline())]: p.kill()
    s.p.wait(); left("after both were killed"); s = Server(); s.connected(); time.sleep(3); say(f"  next start: {[(p.pid, p.name()) for p in ours()]}"); s.stop(); left("after stop")
def phase_update():
    say("== update: the jar replaced"); st = None
    
    s = Server(); s.connected(); busy(); time.sleep(3); s.stop(); st = state("host-state.json"); open(os.path.dirname(RT) + "/host.toml", "a").write("max_live = 3\n"); before = json.load(open(st))["minds"]; say(f"  before: {sorted(d for d in os.listdir(RT))}")
    for j in glob.glob(W + "/mods/almighty-1*.jar"): os.remove(j)
    shutil.copy(a.update, W + "/mods"); s = Server(); s.connected(); time.sleep(12)
    log = [json.loads(l) for l in open(state("host.jsonl"))]
    say(f"  after: {sorted(d for d in os.listdir(RT))}; host.toml: {open(os.path.dirname(RT) + '/host.toml').read().split()[-3:]}; max_live {[e['max_live'] for e in log if e['kind'] == 'host_start'][-2:]}")
    say(f"  sessions before {[m.get('session_id') for m in before.values()]}; last starts {[(e.get('mind'), e.get('resume')) for e in log if e['kind'] == 'mind_start'][-3:]}"); s.minds(); s.stop(); left("after stop")


if a.base: prepare()
if a.image and os.getuid() == 0: subprocess.run(["chown", "-R", "988:988", W])
for p in a.phases or ["first", "kill", "crash", "host", "both"]: globals()["phase_" + p]()
say("DONE")
