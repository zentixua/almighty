"""Shared pieces of the live measurement driver: bot players (tools/loadtest/bots.js over HTTP), the bridge as the
driver agent, the host's log, the MSPT sampler and the host process."""
import json
import os
import signal
import subprocess
import threading
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
HOST_DIR = os.path.dirname(HERE)
REPO = os.path.dirname(os.path.dirname(HOST_DIR))
SERVER = os.path.expanduser(os.environ.get("LT_SERVER", "~/lt-server"))
BRIDGE = "http://127.0.0.1:25690"
BOTS = "http://127.0.0.1:" + os.environ.get("BOTS_PORT", "25700")
CONTROL = "http://127.0.0.1:" + os.environ.get("GM_CONTROL_PORT", "25710")


def now_ms():
    return int(time.time() * 1000)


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
    def __init__(self, agent="driver"):
        f = os.path.join(SERVER, "config", "almighty", "token" if agent == "gm" else f"agents/{agent}.token")
        self.token = open(f).read().strip()

    def call(self, method, params=None, timeout=70):
        r = http(BRIDGE + "/rpc", {"method": method, "params": params or {}}, {"authorization": f"Bearer {self.token}"}, timeout)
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

    def quit(self, names):
        http(BOTS + "/quit", {"names": names})


class HostLog:
    """Reads the host's append-only log (host.jsonl) as it grows."""

    def __init__(self, state_dir):
        self.path = os.path.join(state_dir, "host.jsonl")
        self.pos = 0
        self.events = []
        self.lock = threading.Lock()

    def poll(self):
        with self.lock:
            if not os.path.exists(self.path):
                return
            with open(self.path) as f:
                f.seek(self.pos)
                chunk = f.read()
            # only whole lines
            cut = chunk.rfind("\n") + 1
            self.pos += len(chunk[:cut].encode())
            for line in chunk[:cut].splitlines():
                try:
                    self.events.append(json.loads(line))
                except ValueError:
                    pass

    def says_to(self, player, after):
        self.poll()
        return [e for e in self.events if e["kind"] == "say" and player in (e.get("to") or []) and e["t"] > after]

    def wait_reply(self, player, after, timeout=120, quiet=6.0):
        """Wait for the first say to the player after `after`, then until the mind has been quiet for `quiet` s."""
        t = time.time()
        while time.time() - t < timeout:
            s = self.says_to(player, after)
            if s:
                last = s[-1]["t"]
                if now_ms() - last > quiet * 1000:
                    return s
            time.sleep(0.5)
        return self.says_to(player, after)

    def kinds(self, kind, **match):
        self.poll()
        return [e for e in self.events if e["kind"] == kind and all(e.get(k) == v for k, v in match.items())]


class Sampler(threading.Thread):
    """Server MSPT and TPS every 5 s (the bridge's status, as tools/loadtest does)."""

    def __init__(self, out_path):
        super().__init__(daemon=True)
        self.out = open(out_path, "a")
        self.rpc = Rpc("driver")
        self.stopping = False

    def run(self):
        while not self.stopping:
            try:
                s = self.rpc.call("status", {}, 20)
                self.out.write(json.dumps({"t": now_ms(), "mspt": s.get("mspt"), "mspt_max": s.get("mspt_max"),
                                           "tps": s.get("tps"), "players": len(s.get("players") or [])}) + "\n")
                self.out.flush()
            except Exception as e:  # noqa: BLE001 - a missed sample is recorded, not fatal
                self.out.write(json.dumps({"t": now_ms(), "error": str(e)[:200]}) + "\n")
            time.sleep(5)


class HostProc:
    """The host as a child process: node --import tsx src/host.ts (its pid is the host's own, so SIGKILL hits it)."""

    def __init__(self, state_dir, env_extra=None):
        self.state_dir = state_dir
        self.env_extra = env_extra or {}
        self.p = None

    def start(self, fresh=False):
        os.makedirs(self.state_dir, exist_ok=True)
        env = dict(os.environ, GM_STATE=self.state_dir, **self.env_extra)
        if fresh:
            env["GM_FROM_NOW"] = "1"
        out = open(os.path.join(self.state_dir, "host.out"), "a")
        self.p = subprocess.Popen(["taskset", "-c", "2-3", "node", "--import", "tsx", "src/host.ts"], cwd=HOST_DIR, env=env,
                                  stdout=out, stderr=subprocess.STDOUT, start_new_session=True)
        time.sleep(3)
        return self.p.pid

    def kill9(self):
        os.kill(self.p.pid, signal.SIGKILL)
        self.p.wait()

    def stop(self):
        if self.p and self.p.poll() is None:
            self.p.send_signal(signal.SIGTERM)
            try:
                self.p.wait(15)
            except subprocess.TimeoutExpired:
                self.p.kill()


def children_of_dead_host():
    """Claude Code processes left from a killed host (their pids), to show none keeps working silently."""
    out = subprocess.run(["pgrep", "-af", "claude"], capture_output=True, text=True).stdout
    return [l for l in out.splitlines() if "gm-host-state" in l or "/minds/" in l]


def write_jsonl(path, obj):
    with open(path, "a") as f:
        f.write(json.dumps(obj, ensure_ascii=False) + "\n")


def setup_players(rpc, names, x0=int(os.environ.get("MEASURE_X0", "1000")), spacing=64):
    """Each player on their own spot, survival, day, clear weather (as tools/loadtest's setup)."""
    cmds = ["gamerule doDaylightCycle false", "gamerule doWeatherCycle false", "gamerule doMobSpawning false",
            "time set day", "weather clear"]
    for i, n in enumerate(names):
        cmds += [f"gamemode survival {n}", f"tp {n} {x0 + i * spacing} -60 0", f"clear {n}", f"effect clear {n}"]
    for k in range(0, len(cmds), 40):
        rpc.call("command", {"commands": cmds[k:k + 40]})


def clear_world_notes(rpc):
    """World notes the GM wrote in earlier runs reach every new session (the mod's MCP instructions list each note's
    first line): removed before a run so no run starts with another run's facts (empty text removes a note)."""
    r = rpc.call("notes", {})
    notes = r.get("notes", r) if isinstance(r, dict) else r
    gone = []
    for n in notes or []:
        if str(n.get("id", "")).startswith("world:"):
            rpc.call("notes", {"id": n["id"], "text": ""})
            gone.append(n["id"])
    return gone
