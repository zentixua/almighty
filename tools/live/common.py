"""Shared pieces of the live measurement (README.md): the bridge as the measurer's own agent, the bot players
(bots.js over HTTP), the mod's streams as the measurer reads them (the tap), the GM host as a child process with its
log and control socket, the MSPT sampler, and the world resets every run starts with."""
import atexit
import glob
import json
import tempfile
import os
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
HOST_DIR = os.path.join(REPO, "mcp", "gm", "host")
sys.path.insert(0, HERE)
import records  # noqa: E402

SERVER = os.path.expanduser(os.environ.get("LIVE_SERVER", "~/live-server"))
BOTS = "http://127.0.0.1:" + os.environ.get("LIVE_BOTS_PORT", "25700")
# What the measurer reads: people's lines, what each person was shown (the GM's replies), system events (jobs,
# stops, limits), game events (the observer rules' emits), the server's own and public chat.
TAP_STREAMS = ["player/*", "to/*", "system", "game/*", "server", "chat"]


def now_ms():
    return int(time.time() * 1000)


def ends(server=SERVER):
    """The server's ports, as `server.py prepare` wrote them."""
    return json.load(open(os.path.join(server, "live.json")))


def bridge_url(server=SERVER):
    return f"http://127.0.0.1:{ends(server)['bridge_port']}"


def token_path(agent, server=SERVER):
    """The host agent (`gm`) has the server's default token; every other agent its own file."""
    cfg = os.path.join(server, "config", "almighty")
    return os.path.join(cfg, "token") if agent == "gm" else os.path.join(cfg, "agents", f"{agent}.token")


def http(url, body=None, headers=None, timeout=60):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, headers=dict({"content-type": "application/json"}, **(headers or {})),
                                 method="POST" if data is not None else "GET")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:   # the bridge answers refusals as JSON with a 4xx status
        return json.loads(e.read() or b"null")


class Rpc:
    """The bridge's /rpc as one agent: `driver` (the measurer, owner) unless named."""

    def __init__(self, agent="driver", server=SERVER):
        self.url = bridge_url(server) + "/rpc"
        self.token = open(token_path(agent, server)).read().strip()

    def call(self, method, params=None, timeout=70):
        r = http(self.url, {"method": method, "params": params or {}}, {"authorization": f"Bearer {self.token}"}, timeout)
        if not r.get("ok"):
            raise RuntimeError(f"{method}: {r.get('error')}")
        return r["result"]


class Bots:
    def spawn(self, names):
        http(BOTS + "/spawn", {"names": names})
        t = time.time()
        while time.time() - t < 90:
            on = http(BOTS + "/online")
            if all(on.get(n) for n in names):
                return
            time.sleep(2)
        raise RuntimeError(f"not online: {[n for n in names if not http(BOTS + '/online').get(n)]}")

    def chat(self, player, text):
        r = http(BOTS + "/chat", {"player": player, "text": text})
        if not r.get("ok"):
            raise RuntimeError(f"chat {player}: {r}")
        return r["t"]

    def log(self, since=0):
        return http(BOTS + f"/log?since={since}")

    def online(self):
        return http(BOTS + "/online")

    def quit(self, names):
        http(BOTS + "/quit", {"names": names})


def write_jsonl(path, obj):
    with open(path, "a") as f:
        f.write(json.dumps(obj, ensure_ascii=False) + "\n")


class Tap(threading.Thread):
    """The mod's streams as the measurer reads them (`events`, long poll), from now on: every event goes to
    `events.jsonl` in the run directory and to the listeners. The GM's replies are the `to/<p>` events
    (records.says): the mod's own record of what each person was shown, whoever in the mind spoke."""

    def __init__(self, out_path, rpc=None, streams=TAP_STREAMS):
        super().__init__(daemon=True)
        self.out = out_path
        self.rpc = rpc or Rpc("driver")
        self.streams = streams
        self.events = []
        self.listeners = []
        self.lock = threading.Lock()
        self.stopping = False
        r = self.rpc.call("events", {"streams": streams, "after": 0, "limit": 1000})
        while r.get("events"):
            r = self.rpc.call("events", {"streams": streams, "after": r["next"], "limit": 1000})
        self.cursor = r["next"]

    def run(self):
        while not self.stopping:
            try:
                r = self.rpc.call("events", {"streams": self.streams, "after": self.cursor, "limit": 1000, "wait": 5}, 30)
            except Exception as e:  # noqa: BLE001 - a missed read is recorded; the cursor keeps the place
                write_jsonl(self.out, {"tap_error": str(e)[:300], "t": now_ms()})
                time.sleep(1)
                continue
            self.cursor = r["next"]
            with self.lock:
                for e in r.get("events", []):
                    self.events.append(e)
                    write_jsonl(self.out, e)
            for e in r.get("events", []):
                for f in self.listeners:
                    f(e)

    def says_to(self, player, after):
        with self.lock:
            return [s for s in records.says(self.events) if player.lower() in [t.lower() for t in s["to"]] and s["t"] > after]

    def wait_reply(self, player, after, timeout=120, quiet=6.0):
        """Wait for the first reply to the player after `after`, then until the GM has been quiet for `quiet` s."""
        t = time.time()
        while time.time() - t < timeout:
            s = self.says_to(player, after)
            if s and now_ms() - s[-1]["t"] > quiet * 1000:
                return s
            time.sleep(0.5)
        return self.says_to(player, after)


class HostLog:
    """The host's append-only log (`host.jsonl`), read as it grows."""

    def __init__(self, state_dir):
        self.path = os.path.join(state_dir, "host.jsonl")
        self.pos = 0
        self.events = []
        self.lock = threading.Lock()

    def poll(self):
        with self.lock:
            if not os.path.exists(self.path):
                return
            with open(self.path, "rb") as f:
                f.seek(self.pos)
                chunk = f.read()
            cut = chunk.rfind(b"\n") + 1   # only whole lines
            self.pos += cut
            for line in chunk[:cut].decode().splitlines():
                try:
                    self.events.append(json.loads(line))
                except ValueError:
                    pass

    def kinds(self, kind, **match):
        self.poll()
        with self.lock:
            return [e for e in self.events if e["kind"] == kind and all(e.get(k) == v for k, v in match.items())]


class Sampler(threading.Thread):
    """Server MSPT and TPS every 5 s (the bridge's status)."""

    def __init__(self, out_path):
        super().__init__(daemon=True)
        self.out = out_path
        self.rpc = Rpc("driver")
        self.stopping = False

    def run(self):
        while not self.stopping:
            try:
                s = self.rpc.call("status", {}, 20)
                write_jsonl(self.out, {"t": now_ms(), "mspt": s.get("mspt"), "mspt_max": s.get("mspt_max"),
                                       "tps": s.get("tps"), "players": len(s.get("players") or [])})
            except Exception as e:  # noqa: BLE001 - a missed sample is recorded, not fatal
                write_jsonl(self.out, {"t": now_ms(), "error": str(e)[:200]})
            time.sleep(5)


class HostProc:
    """The real GM host (mcp/gm/host, built with `npm run build`) as a child process: `node dist/src/main.js` itself,
    so a SIGKILL hits the host and nothing between. Its settings file is written into the state directory: the server's
    bridge and host-agent token, `default_model`, `max_live` (ALMIGHTY_HOST_MAX_LIVE wins, as for any host), the
    local control socket (check 2's `/compact`) and, for the load gate, `stub_claude` (stub minds, no model). LIVE_GM_CPUS pins it (taskset), apart from the server."""

    def __init__(self, state_dir, model="opus", effort=None, max_live=None, stub_ms=0):
        self.state_dir = state_dir
        self.stub = bool(stub_ms)
        self.p = None
        if not self.stub:
            executor_token()   # found while the launching session is still an ancestor (kept for start())
        # a short private directory: a Unix socket path past 107 bytes is refused (a run directory can be deeper)
        self.socket = os.path.join(tempfile.mkdtemp(prefix="alm-ctl-"), "control.sock")
        cfg = {"url": bridge_url(), "token_file": token_path("gm"), "state_dir": state_dir, "default_model": model,
               "control_socket": self.socket}
        if effort:
            cfg["effort"] = effort
        if max_live is not None:
            cfg["max_live"] = max_live
        if stub_ms:
            cfg["stub_claude"] = stub_ms   # the load gate: every mind on the host's stub, no model
        os.makedirs(state_dir, exist_ok=True)
        self.config = os.path.join(state_dir, "host.json")
        json.dump(cfg, open(self.config, "w"), indent=1)

    def start(self):
        main = os.path.join(HOST_DIR, "dist", "src", "main.js")
        if not os.path.exists(main):
            raise SystemExit(f"{main} missing: cd mcp/gm/host && npm ci && npm run build")
        argv = ["node", main, "--config", self.config]
        if os.environ.get("LIVE_GM_CPUS"):
            argv = ["taskset", "-c", os.environ["LIVE_GM_CPUS"]] + argv
        # Another host on this machine polls the same bridge as the same host agent: it would take this run's
        # deliveries, ack them and report its own sessions (a driver that died once left its host running).
        others = host_processes()
        if others:
            raise RuntimeError(f"another GM host is running (pids {others}): stop it first (server.py stop does not)")
        env = dict(os.environ)
        if not self.stub:
            # Fail closed: the minds spend the executor's own account (its token), never a machine login or a key.
            token = executor_token()
            if not token:
                raise SystemExit(f"refusing to start the host: no {TOKEN_VAR} in any ancestor process (the minds would "
                                 "spend whatever account is logged in on this machine)")
            env = model_env(token)
        out = open(os.path.join(self.state_dir, "host.out"), "a")
        self.p = subprocess.Popen(argv, cwd=HOST_DIR, stdout=out, stderr=subprocess.STDOUT, start_new_session=True, env=env)
        if not self.stub:
            threading.Thread(target=self._watch_auth, daemon=True).start()
        # The host never outlives its driver: an exception, the end of the script or `timeout`'s SIGTERM stops it
        # (the handler stops it at once: atexit runs only after the players' threads end).
        atexit.register(self.stop)
        STARTED.append(self)
        if threading.current_thread() is threading.main_thread() and signal.getsignal(signal.SIGTERM) is signal.SIG_DFL:
            signal.signal(signal.SIGTERM, _terminated)
        time.sleep(3)
        if self.p.poll() is not None:
            raise RuntimeError(f"the host exited at start ({self.p.returncode}): {self.state_dir}/host.out")
        return self.p.pid

    def _watch_auth(self):
        """Every 2 s while the host runs: each mind process (working in state_dir/minds/) must carry the executor's
        token and no outranking credential; one that does not ends the host at once (fail closed) and is recorded in
        auth.jsonl (counts, never the token). score.py valid voids a run with any such record."""
        p = self.p
        log = os.path.join(self.state_dir, "auth.jsonl")
        seen = set()
        while p.poll() is None:
            procs = mind_roots(processes_in(self.state_dir))
            bad = [x["pid"] for x in procs if has_token(x["pid"]) is False]
            new = [x["pid"] for x in procs if x["pid"] not in seen]
            seen.update(new)
            if new or bad:
                with open(log, "a") as f:
                    f.write(json.dumps({"t": now_ms(), "minds_procs": len(procs), "with_token": len(procs) - len(bad),
                                        "without_token": len(bad)}) + "\n")
            if bad:
                try:
                    os.killpg(p.pid, signal.SIGKILL)
                except OSError:
                    pass
                return
            time.sleep(2)

    def compact(self, mind):
        """Claude Code's /compact for one mind, through the host's control socket."""
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
            s.settimeout(10)
            s.connect(self.socket)
            s.sendall((json.dumps({"compact": mind}) + "\n").encode())
            return json.loads(s.makefile().readline())

    def kill9(self):
        """A crash of the host as the shipped systemd unit sees it: the host and its minds' processes (one process
        group here, the service's control group there) end at once. A host killed alone leaves its minds running; the
        next host ends those itself (mcp/gm/host/src/leftovers.ts, tested there)."""
        os.killpg(self.p.pid, signal.SIGKILL)
        self.p.wait()

    def stop(self):
        if self.p and self.p.poll() is None:
            self.p.send_signal(signal.SIGTERM)
            try:
                self.p.wait(20)
            except subprocess.TimeoutExpired:
                os.killpg(self.p.pid, signal.SIGKILL)   # with its minds' processes, as kill9
                self.p.wait()


STARTED = []

TOKEN_VAR = "CLAUDE_CODE_OAUTH_TOKEN"
# Credentials or providers Claude Code would prefer over the executor's token: never passed to a live run's minds.
OUTRANKING = ("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_FOUNDRY_API_KEY", "ANTHROPIC_FOUNDRY_AUTH_TOKEN",
              "ANTHROPIC_AWS_API_KEY", "AWS_BEARER_TOKEN_BEDROCK")
# The executor's own session links: a mind must not attach to (or pose as) the agent session that started the run.
SESSION_LINKS = ("CLAUDE_CODE_MESSAGING_TOKEN", "CLAUDE_CODE_MESSAGING_SOCKET", "CLAUDE_CODE_CHILD_SESSION",
                 "CLAUDE_CODE_SESSION_ID", "CLAUDECODE")


def outranking(name):
    """Whether environment variable `name` would make Claude Code use another credential or provider than the token:
    the keys above, any CLAUDE_CODE_USE_* provider switch and any *_FILE_DESCRIPTOR credential."""
    return name in OUTRANKING or name.startswith("CLAUDE_CODE_USE_") or name.endswith("_FILE_DESCRIPTOR")


def model_env(token, base=None):
    """The environment for a process that may start `claude`: `base` (os.environ) without anything that outranks the
    token or links to the executor's session, plus the token."""
    env = {k: v for k, v in (os.environ if base is None else base).items()
           if not outranking(k) and k not in SESSION_LINKS}
    env[TOKEN_VAR] = token
    return env


def _environ(pid):
    with open(f"/proc/{pid}/environ", "rb") as f:
        return f.read().split(b"\0")


def _ppid(pid):
    stat = open(f"/proc/{pid}/stat").read()
    return int(stat[stat.rindex(")") + 2:].split()[1])


_TOKEN = []


def executor_token():
    """The model credential of the agent session that runs this driver: CLAUDE_CODE_OAUTH_TOKEN of the nearest
    ancestor process that has it (Claude Code strips it from its tools' subprocesses, so this process and its shell
    lack it). None when no ancestor has it. A live run's minds must spend that account and nothing else: without
    the variable a `claude` process falls back to whatever account is logged in on the machine. Never printed.
    Found once and kept: a driver whose launching shell exits loses its ancestors, so a later host (check 5's
    restart) still starts on the same account."""
    if not _TOKEN:
        tok = _find_token()
        if tok:
            _TOKEN.append(tok)
    return _TOKEN[0] if _TOKEN else None


def _find_token():
    key = TOKEN_VAR.encode() + b"="
    pid = os.getpid()
    while pid >= 1:
        try:
            for e in _environ(pid):
                if e.startswith(key) and len(e) > len(key):
                    return e[len(key):].decode()
            if pid == 1:
                return None
            pid = _ppid(pid)
        except (OSError, ValueError):
            return None
    return None


def has_token(pid):
    """Whether process `pid` carries CLAUDE_CODE_OAUTH_TOKEN (non-empty) and none of the credentials that outrank it."""
    try:
        env = _environ(pid)
    except OSError:
        return None
    key = TOKEN_VAR.encode() + b"="
    ok = any(e.startswith(key) and len(e) > len(key) for e in env)
    return ok and not any(outranking(e.split(b"=", 1)[0].decode(errors="replace")) for e in env if e)


def mind_roots(procs, parent=None):
    """The processes the host started in the minds' directories: those with no ancestor among `procs`. Their
    descendants (a mind's Bash and other tools, which Claude Code strips of the token by design, wherever they work)
    are not checked."""
    parent = parent or _parent
    pids = {x["pid"] for x in procs}

    def nested(pid):
        q, hops = parent(pid), 0
        while q and q > 1 and hops < 64:
            if q in pids:
                return True
            q, hops = parent(q), hops + 1
        return False
    return [x for x in procs if not nested(x["pid"])]


def _parent(pid):
    try:
        return _ppid(pid)
    except (OSError, ValueError):
        return None


def _terminated(*_):
    for h in STARTED:
        h.stop()
    os._exit(143)


def host_processes():
    """PIDs of GM host processes of this checkout (`node <HOST_DIR>/dist/src/main.js`), read from /proc by command line
    (an exact path, never a name pattern)."""
    main = os.path.join(HOST_DIR, "dist", "src", "main.js").encode()
    out = []
    for d in glob.glob("/proc/[0-9]*"):
        try:
            argv = open(os.path.join(d, "cmdline"), "rb").read().split(b"\0")
        except OSError:
            continue
        pid = int(os.path.basename(d))
        if pid == os.getpid() or len(argv) < 2:
            continue
        try:   # `npm start` or `node dist/src/main.js` in the host's folder: a relative path
            cwd = os.readlink(os.path.join(d, "cwd"))
        except OSError:
            cwd = "/"
        if any(os.path.join(cwd.encode(), x) == main for x in argv if x):
            out.append(pid)
    return out


def processes_in(state_dir):
    """Processes whose working directory is a mind's (Claude Code started by the host): after the host was killed,
    any left would go on working unseen. Read from /proc by working directory, never by a name pattern."""
    minds = os.path.join(os.path.realpath(state_dir), "minds") + os.sep
    out = []
    for d in glob.glob("/proc/[0-9]*"):
        try:
            cwd = os.readlink(os.path.join(d, "cwd")) + os.sep
            if cwd.startswith(minds):
                cmd = open(os.path.join(d, "cmdline"), "rb").read().replace(b"\0", b" ").decode(errors="replace")
                out.append({"pid": int(os.path.basename(d)), "cwd": cwd.rstrip(os.sep), "cmd": cmd[:200]})
        except OSError:
            pass
    return out


# ---- resets every run starts with (memory note "live measurement isolation") -------------------------------------

def setup_players(rpc, names, x0=int(os.environ.get("LIVE_X0", "1000")), spacing=64):
    """Each player on their own spot, survival, day, clear weather."""
    cmds = ["gamerule doDaylightCycle false", "gamerule doWeatherCycle false", "gamerule doMobSpawning false",
            "time set day", "weather clear"]
    for i, n in enumerate(names):
        cmds += [f"gamemode survival {n}", f"tp {n} {x0 + i * spacing} -60 0", f"clear {n}", f"effect clear {n}"]
    for k in range(0, len(cmds), 40):
        rpc.call("command", {"commands": cmds[k:k + 40]})


def close_minds(rpc):
    """Every live mind of earlier runs is closed (its scope stops: rules, jobs, bots, minds it opened), so a new host
    gets no redelivery of another run's lines and no run starts with another run's work in the world."""
    gone = []
    for m in rpc.call("minds", {}).get("minds", []):
        if m.get("state") != "closed":
            try:
                rpc.call("mind.close", {"name": m["name"]})
            except RuntimeError as e:
                if "not_found" not in str(e):   # closed with the mind that opened it (its scope stopped)
                    raise
            gone.append(m["name"])
    return gone


GM_FOLDERS = ("notes/", "skills/", "memory/", "games/", "world/")


def gm_files(rpc):
    """The world files a GM may have written (conventional folders; the jar's manual and the owner's tables aside)."""
    files = rpc.call("file", {"action": "list", "path": ""}).get("files", [])
    return [f["path"] for f in files if not f.get("read_only") and f["path"].startswith(GM_FOLDERS)]


def clear_world_files(rpc):
    """Files earlier runs' minds wrote reach every new session (the instructions list notes, skills are found by
    search): purged before a run, so no run starts with another run's facts. A file the measurer may not purge is
    emptied (removed, its history kept); one it cannot even see (private to a mind) is left and cannot leak to it."""
    gone = []
    for _ in range(20):
        paths = [p for p in gm_files(rpc) if p not in gone]
        if not paths:
            break
        for p in paths:
            try:
                rpc.call("file", {"action": "purge", "path": p})
            except RuntimeError:
                rpc.call("file", {"action": "write", "path": p, "text": ""})
            gone.append(p)
    return gone


def save_files(rpc, dst):
    """Every GM-written file the measurer can read, as text, into `dst` (check 6: what a session saved)."""
    os.makedirs(dst, exist_ok=True)
    out = []
    for p in gm_files(rpc):
        try:
            r = rpc.call("file", {"action": "read", "path": p})
        except RuntimeError:
            continue
        with open(os.path.join(dst, p.replace("/", "__")), "w") as f:
            f.write(r.get("text", ""))
        out.append(p)
    return out


def remove_rules(rpc, prefix):
    for x in rpc.call("rules", {}):
        if str(x.get("name", "")).startswith(prefix):
            rpc.call("rule.remove", {"id": x["rule"]})


def collect(run_dir, state_dir, t_start, bots, rpc):
    """What the run leaves beside the tap's events.jsonl and the host's own files: what each client showed
    (botlog.json), the mod's audit since the start (audit.jsonl: every call with effects, its mind and delivery),
    every mind's spend as the mod counts it (minds.json) and Claude Code's transcripts of the run's minds
    (transcripts/: every tool call with its input, subagents' too, and the compaction boundaries)."""
    json.dump(bots.log(t_start - 1000), open(os.path.join(run_dir, "botlog.json"), "w"), ensure_ascii=False)
    with open(os.path.join(run_dir, "audit.jsonl"), "w") as out:
        for f in sorted(glob.glob(os.path.join(SERVER, "logs", "almighty", "audit-*.jsonl"))):
            for line in open(f):
                try:
                    e = json.loads(line)
                except ValueError:
                    continue
                if records.iso_ms(e.get("time", "")) >= t_start - 5000:
                    out.write(line)
    try:
        json.dump(rpc.call("minds", {}), open(os.path.join(run_dir, "minds.json"), "w"), ensure_ascii=False, indent=1)
    except RuntimeError as e:
        write_jsonl(os.path.join(run_dir, "steps.jsonl"), {"type": "error", "t": now_ms(), "err": str(e)[:300]})
    projects = os.path.join(os.environ.get("CLAUDE_CONFIG_DIR", os.path.expanduser("~/.claude")), "projects")
    key = records.project_key(os.path.join(os.path.realpath(state_dir), "minds"))
    dst = os.path.join(run_dir, "transcripts")
    for d in glob.glob(os.path.join(projects, key + "*")):
        shutil.copytree(d, os.path.join(dst, os.path.basename(d)), dirs_exist_ok=True)
