#!/usr/bin/env python3
"""Load test of the GM runner on a real dedicated server with real (mineflayer) players. README.md beside this file.

  python3 tools/loadtest/loadtest.py prepare --server ~/x7srv --jar <almighty jar> --install-from <neoforge server dir>
  python3 tools/loadtest/loadtest.py prepare --server ~/x7fab --jar <26.1.2-fabric jar> --loader fabric --mc 26.1.2
  python3 tools/loadtest/loadtest.py run --server ~/x7srv --players 10 --tag stub-10 --model stub
  python3 tools/loadtest/loadtest.py run --server ~/x7srv --players 10 --tag real-10 --model real

`run` starts the server (pinned with taskset), the bots, the host monitor and the runner (pinned apart), plays the
synthetic scenario (scenario.py: five requests per player, every player starting at once), then stops everything and
writes <out>/<tag>/: steps.jsonl (what each player sent, when, and the world checks), audit.jsonl (the mod's audit
since the start), events.jsonl (the mod's feed), botlog.jsonl (what the players saw), ledger.jsonl (the runner's
model calls), samples.jsonl (TPS, MSPT and the request queue every 5 s), host.jsonl (CPU and RAM per part every
2 s), runner.log, server.out, meta.json, and report.json / report.md (analyze.py).

A server someone else runs (lab, Crafty): `prepare --external` writes only the load test's agent tokens and prints
the owner's part, `check` verifies it with no model, and `run --external` attaches to it (lab.py; README, "lab")."""
import argparse
import asyncio
import datetime
import glob
import hashlib
import json
import os
import random
import secrets
import shlex
import shutil
import signal
import ssl
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, HERE)
import analyze  # noqa: E402
import lab  # noqa: E402
import scenario  # noqa: E402

GM_NAME = "Almighty"


def log(msg):
    print(time.strftime("%H:%M:%S ") + msg, flush=True)


def offline_uuid(name):
    h = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode()).digest())
    h[6] = h[6] & 0x0F | 0x30
    h[8] = h[8] & 0x3F | 0x80
    return str(uuid.UUID(bytes=bytes(h)))


# ---- prepare ---------------------------------------------------------------------------------------------------

POLICY = """# Load test policy (tools/loadtest): friends, offline identity (the bots are offline-mode players), no owner.
preset = "friends"
identity = "offline"
owners = []

# The load test's driver: setup commands and world snapshots. Never a player's request.
[agents.driver]
ceiling = "owner"
floor = "owner"

# Reads the feed: an agent hears only players at or above its floor, so the observer's is guest (it hears everyone).
[agents.observer]
ceiling = "guest"
floor = "guest"
"""

WORLD = """# The shipped default for a friends' survival server, setup already done (no setup questions in the measurement).
profile = "survival-friends"
setup = "done"
"""


# ---- Fabric (G43: the release also gates a Fabric node) ---------------------------------------------------------
# The official server launcher from Fabric's meta (it downloads the vanilla server and the loader's libraries on its
# first start), Fabric API from Modrinth at the node's own version, checked against Modrinth's SHA-512.

FABRIC_META = "https://meta.fabricmc.net/v2/versions"
MODRINTH = "https://api.modrinth.com/v2/project/fabric-api/version"
FABRIC_LAUNCHER = "fabric-server-launch.jar"


def node_props(mc, loader, repo=REPO):
    """versions/<mc>-<loader>/gradle.properties as a dict: the node's own Minecraft, loader and Fabric API versions."""
    path = os.path.join(repo, "versions", f"{mc}-{loader}", "gradle.properties")
    if not os.path.exists(path):
        raise SystemExit(f"no node {mc}-{loader} in versions/: {sorted(os.listdir(os.path.join(repo, 'versions')))}")
    out = {}
    for line in open(path):
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def stable_installer(versions):
    """The newest stable installer in Fabric meta's list (newest first)."""
    for v in versions:
        if v.get("stable"):
            return v["version"]
    raise ValueError("Fabric meta lists no stable installer")


def launcher_url(mc, loader_version, installer):
    return f"{FABRIC_META}/loader/{mc}/{loader_version}/{installer}/server/jar"


def modrinth_file(versions, version_number):
    """(url, filename, sha512) of the primary file of Modrinth's version `version_number`."""
    for v in versions:
        if v.get("version_number") == version_number:
            files = v.get("files") or []
            f = next((f for f in files if f.get("primary")), files[0] if files else None)
            if f:
                return f["url"], f["filename"], f["hashes"]["sha512"]
    raise ValueError(f"Modrinth has no Fabric API {version_number}")


def fabric_run_script(java):
    """run.sh as NeoForge's installer writes one: the JVM arguments file, then the launcher, then run's arguments."""
    return ("#!/usr/bin/env sh\n# Written by tools/loadtest/loadtest.py prepare --loader fabric.\n"
            f"exec {shlex.quote(java)} @user_jvm_args.txt -jar {FABRIC_LAUNCHER} \"$@\"\n")


def fetch(url, timeout=120):
    req = urllib.request.Request(url, headers={"User-Agent": "almighty-loadtest"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def install_fabric(d, mc, java):
    props = node_props(mc, "fabric")
    mc_version, loader_version, api = props["minecraft_version"], props["fabric_loader_version"], props["fabric_api_version"]
    installer = stable_installer(json.loads(fetch(f"{FABRIC_META}/installer")))
    open(os.path.join(d, FABRIC_LAUNCHER), "wb").write(fetch(launcher_url(mc_version, loader_version, installer)))
    q = urllib.parse.urlencode({"game_versions": json.dumps([mc_version]), "loaders": json.dumps(["fabric"])})
    url, name, sha512 = modrinth_file(json.loads(fetch(f"{MODRINTH}?{q}")), api)
    data = fetch(url)
    if hashlib.sha512(data).hexdigest() != sha512:
        raise SystemExit(f"{name}: SHA-512 differs from Modrinth's")
    os.makedirs(os.path.join(d, "mods"), exist_ok=True)
    for old in glob.glob(os.path.join(d, "mods", "fabric-api-*.jar")):
        os.remove(old)
    open(os.path.join(d, "mods", name), "wb").write(data)
    run = os.path.join(d, "run.sh")
    open(run, "w").write(fabric_run_script(java))
    os.chmod(run, 0o755)
    log(f"Fabric {mc_version}: loader {loader_version}, installer {installer}, {name}, {java}")
    return mc_version


def prepare(a):
    d = os.path.expanduser(a.server)
    why = lab.not_ours(d)
    if why:
        sys.exit(why)
    os.makedirs(d, exist_ok=True)
    if not os.path.exists(os.path.join(d, lab.MARKER)):
        json.dump({}, open(os.path.join(d, lab.MARKER), "w"))   # the rig's own directory from now on (ports at the end)
    mc_version = "1.21.1"
    if a.loader == "fabric":
        java = a.java or (os.path.join(os.environ["JAVA_HOME"], "bin", "java") if os.environ.get("JAVA_HOME") else "java")
        mc_version = install_fabric(d, a.mc, java)
    elif a.install_from:
        src = os.path.expanduser(a.install_from)
        for f in ("libraries", "run.sh", "user_jvm_args.txt"):
            p = os.path.join(src, f)
            if os.path.isdir(p):
                if not os.path.exists(os.path.join(d, f)):
                    shutil.copytree(p, os.path.join(d, f))
            else:
                shutil.copy(p, d)
    elif a.installer:
        subprocess.run(["java", "-jar", os.path.abspath(a.installer), "--installServer"], cwd=d, check=True)
    if a.loader == "neoforge" and not os.path.exists(os.path.join(d, "run.sh")):
        sys.exit("no NeoForge install: pass --install-from <server dir> or --installer <neoforge installer jar>")
    with open(os.path.join(d, "user_jvm_args.txt"), "w") as f:
        f.write(f"-Xmx{a.xmx}\n")
    open(os.path.join(d, "eula.txt"), "w").write("eula=true\n")
    props = {"server-ip": "127.0.0.1", "server-port": a.mc_port, "online-mode": "false", "level-type": "minecraft\\:flat",
             "max-players": 200, "view-distance": 6, "simulation-distance": 6, "spawn-monsters": "false",
             "spawn-protection": 0, "motd": "Almighty load test", "enable-command-block": "false",
             "generate-structures": "false"}
    open(os.path.join(d, "server.properties"), "w").write("".join(f"{k}={v}\n" for k, v in props.items()))
    os.makedirs(os.path.join(d, "mods"), exist_ok=True)
    for old in glob.glob(os.path.join(d, "mods", "almighty-*.jar")):
        os.remove(old)
    shutil.copy(os.path.expanduser(a.jar), os.path.join(d, "mods"))
    cfg = os.path.join(d, "config")
    os.makedirs(os.path.join(cfg, "almighty", "agents"), exist_ok=True)
    open(os.path.join(cfg, "almighty-common.toml"), "w").write(f"[bridge]\n\tport = {a.bridge_port}\n")
    open(os.path.join(cfg, "almighty", "policy.toml"), "w").write(POLICY)
    for agent in ("driver", "observer"):
        tok = os.path.join(cfg, "almighty", "agents", f"{agent}.token")
        if not os.path.exists(tok):
            fd = os.open(tok, os.O_WRONLY | os.O_CREAT, 0o600)
            os.write(fd, secrets.token_hex(32).encode())
            os.close(fd)
    os.makedirs(os.path.join(d, "world", "almighty"), exist_ok=True)
    open(os.path.join(d, "world", "almighty", "world.toml"), "w").write(WORLD)
    json.dump({"mc_port": a.mc_port, "bridge_port": a.bridge_port, "loader": a.loader, "mc_version": mc_version},
              open(os.path.join(d, "loadtest.json"), "w"))
    log(f"prepared {d}: {a.loader} {mc_version}, mod {os.path.basename(a.jar)}, game port {a.mc_port}, "
        f"bridge {a.bridge_port}")


def prepare_external(a):
    """A server someone else runs (lab): only the load test's agent tokens, each if missing; the owner's files are
    never written. Prints what the owner adds to policy.toml and server.properties, and the reload command."""
    d = os.path.expanduser(a.server)
    if not os.path.exists(os.path.join(d, "server.properties")):
        sys.exit(f"{d} has no server.properties: pass the server's own directory")
    ends = lab.endpoints(d)
    g = lab.port_guard(ends["mc_port"], a.i_know)
    if g:
        sys.exit(g)
    for agent, path, created in lab.write_tokens(d):
        log(f"{agent} token {'written' if created else 'kept'}: {path}")
    print(lab.instructions(d, lab.read_policy(d), ends))
    print(f"Then: python3 tools/loadtest/loadtest.py check --server {a.server}")


# ---- bridge, bots ----------------------------------------------------------------------------------------------

class Rpc:
    def __init__(self, base, token):
        self.url, self.token = base + "/rpc", token
        # A lab bridge with the owner's certificate, reached on loopback: the name may not match, the token is the check.
        self.ctx = ssl._create_unverified_context() if base.startswith("https") else None

    def call(self, method, params=None, timeout=70):
        req = urllib.request.Request(self.url, data=json.dumps({"method": method, "params": params or {}}).encode(),
                                     headers={"Authorization": "Bearer " + self.token, "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=timeout, context=self.ctx) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            try:
                return json.loads(e.read() or b"{}")
            except ValueError:
                return {"ok": False, "error": {"code": str(e.code)}}

    def ok(self, method, params=None, timeout=70):
        r = self.call(method, params, timeout)
        if not r.get("ok"):
            raise RuntimeError(f"{method}: {r.get('error')}")
        return r.get("result")


class Bots:
    def __init__(self, port):
        self.base = f"http://127.0.0.1:{port}"

    def kicks(self, names):
        """The last kick or connection error of each of these players (why they are not online)."""
        out = {}
        for e in self.req("/log?since=0"):
            if e.get("player") in names and e.get("kind") in ("kicked", "error"):
                out[e["player"]] = e.get("reason")
        return out

    def req(self, path, body=None, timeout=45):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(self.base + path, data=data, method="POST" if data is not None else "GET")
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.load(r)


def bots_env(mc_host, mc_port, bots_port, node_modules, mc_version="1.21.1"):
    env = dict(os.environ, MC_HOST=mc_host, MC_PORT=str(mc_port), BOTS_PORT=str(bots_port), GM_NAME=GM_NAME,
               BOT_LOCALE="en_us", MC_VERSION=mc_version)
    if node_modules:
        env["NODE_PATH"] = os.path.expanduser(node_modules)
    return env


# What a snapshot reads for each player: effects, and the blocks of a box around their home that differ from the flat
# world as generated (grass at the surface, y = home - 1; air above): their builds, whether on the ground or in it.
SNAP = r'''
def out = [:]
def lvl = server.overworld()
def mp = new BlockPos.MutableBlockPos()
def grass = Blocks.GRASS_BLOCK.defaultBlockState()
args.players.each { n, home ->
  def p = gm.player(n)
  int c = 0
  for (int x = home[0] - 10; x <= home[0] + 10; x++) for (int z = home[2] - 10; z <= home[2] + 10; z++) {
    if (lvl.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) { c = -1000000; continue }
    if (lvl.getBlockState(mp.set(x, home[1] - 1, z)) != grass) c++
    for (int y = home[1]; y <= home[1] + 12; y++) { if (!lvl.getBlockState(mp.set(x, y, z)).isAir()) c++ } }
  out[n] = [blocks: c, online: p != null,
    effects: p == null ? [] : p.getActiveEffects().collect { BuiltInRegistries.MOB_EFFECT.getKey(it.getEffect().value()).getPath() }]
}
out
'''


# ---- the audit, tailed ------------------------------------------------------------------------------------------

def audit_time(s):
    """The audit's ISO instant (nanoseconds, Z) as epoch seconds."""
    s = s.rstrip("Z")
    if "." in s:
        head, frac = s.split(".", 1)
        s = head + "." + frac[:6]
    return datetime.datetime.fromisoformat(s).replace(tzinfo=datetime.timezone.utc).timestamp()


class AuditTail:
    """Reads the mod's audit files as they grow (logs/almighty/audit-<date>.jsonl), from the run's start on."""

    def __init__(self, server_dir, since, out_path):
        self.dir, self.since, self.out = os.path.join(server_dir, "logs", "almighty"), since, open(out_path, "a")
        self.offsets = {}
        self.says = {}          # requester uuid -> [time of an ok say]
        self.lock = threading.Lock()
        for f in glob.glob(os.path.join(self.dir, "audit-*.jsonl")):
            self.offsets[f] = os.path.getsize(f)   # what was there before the run is not this run's

    def poll(self):
        for f in sorted(glob.glob(os.path.join(self.dir, "audit-*.jsonl"))):
            off = self.offsets.get(f, 0)
            try:
                with open(f, "rb") as fh:
                    fh.seek(off)
                    data = fh.read()
            except OSError:
                continue
            end = data.rfind(b"\n") + 1
            self.offsets[f] = off + end
            for line in data[:end].decode(errors="replace").splitlines():
                try:
                    e = json.loads(line)
                    e["t"] = audit_time(e["time"])
                except (ValueError, KeyError):
                    continue
                if e["t"] < self.since:
                    continue
                self.out.write(json.dumps(e, ensure_ascii=False) + "\n")
                if e.get("method") == "say" and e.get("outcome") == "ok" and e.get("requester"):
                    with self.lock:
                        self.says.setdefault(e["requester"], []).append(e["t"])
        self.out.flush()

    def says_after(self, requester, t):
        with self.lock:
            return [x for x in self.says.get(requester, []) if x >= t]


# ---- the run ----------------------------------------------------------------------------------------------------

class Run:
    def __init__(self, a):
        self.a = a
        self.server_dir = os.path.expanduser(a.server)
        self.external = a.external
        if self.external:
            # A server someone else runs (lab): its own files say where the game and the bridge listen.
            ends = lab.endpoints(self.server_dir)
            g = lab.port_guard(ends["mc_port"], a.i_know)
            if g:
                sys.exit(g)
            self.mc_host, self.mc_port, self.bridge_url = ends["mc_host"], ends["mc_port"], ends["bridge_url"]
        else:
            ports = json.load(open(os.path.join(self.server_dir, "loadtest.json")))
            self.mc_host, self.mc_port = "127.0.0.1", ports["mc_port"]
            self.mc_version = ports.get("mc_version", "1.21.1")
            self.bridge_url = f"http://127.0.0.1:{ports['bridge_port']}"
        self.mc_version = a.mc_version or getattr(self, "mc_version", "1.21.1")
        self.dir = os.path.join(os.path.expanduser(a.out), a.tag)
        if os.path.exists(self.dir):
            sys.exit(f"{self.dir} exists: pick another --tag")
        os.makedirs(self.dir)
        self.procs = {}
        self.pids = {}
        self.rng = random.Random(a.seed)
        prefix = a.prefix or "".join(ch for ch in a.tag if ch.isalnum())[-7:]
        self.players = [f"{prefix}_{i + 1:02d}" for i in range(a.players)]
        self.uuids = {p: offline_uuid(p) for p in self.players}
        self.homes = {p: [a.x0 + 40 * i, a.y0, a.z0] for i, p in enumerate(self.players)}
        self.steps_out = open(os.path.join(self.dir, "steps.jsonl"), "a")
        self.bot_t = 0
        self.stopping = False
        self.affinity_back = None   # an external server's own CPUs, given back at the end when --server-cpus pinned it
        self.rules_back = []        # an external server's game rules, given back at the end

    # processes
    def write_pids(self):
        json.dump(self.pids, open(os.path.join(self.dir, "pids.json"), "w"))

    def start(self, name, argv, cwd, env=None, stdin=False):
        out = open(os.path.join(self.dir, f"{name}.out" if name != "runner" else "runner.log"), "ab")
        p = subprocess.Popen(argv, cwd=cwd, env=env, stdout=out, stderr=subprocess.STDOUT, start_new_session=True,
                             stdin=subprocess.PIPE if stdin else subprocess.DEVNULL)
        self.procs[name], self.pids[name] = p, p.pid
        self.write_pids()
        return p

    def stop(self, name, sig=signal.SIGTERM, wait=60):
        p = self.procs.get(name)
        if not p or p.poll() is not None:
            return
        try:
            os.killpg(p.pid, sig)
        except ProcessLookupError:
            return
        try:
            p.wait(wait)
        except subprocess.TimeoutExpired:
            os.killpg(p.pid, signal.SIGKILL)
            p.wait(10)

    def survivors(self, name, wait=10):
        """Processes still in a stopped part's process group (a model process the runner left behind), stopped by their
        exact pids and listed in meta.json: a run never leaves anything on the box."""
        p = self.procs.get(name)
        if not p:
            return []
        left = []
        for _ in range(wait):
            left = []
            for d in os.listdir("/proc"):
                if d.isdigit():
                    try:
                        if os.getpgid(int(d)) == p.pid and int(d) != os.getpid():
                            st = open(f"/proc/{d}/stat").read()
                            if st[st.rfind(")") + 2] != "Z":
                                left.append(int(d))
                    except (OSError, ValueError):
                        pass
            if not left:
                return []
            time.sleep(1)
        out = []
        for pid in left:
            cmd = open(f"/proc/{pid}/cmdline", "rb").read().replace(b"\0", b" ").decode(errors="replace")[:120] \
                if os.path.exists(f"/proc/{pid}/cmdline") else ""
            out.append({"pid": pid, "cmd": cmd})
            try:
                os.kill(pid, signal.SIGKILL)
            except OSError:
                pass
        return out

    def pinned(self, cpus, argv):
        return (["taskset", "-c", cpus] if cpus else []) + argv

    def fresh_world(self):
        """Every run on a new world, as a new server: no memory, requests or builds of an earlier run (a real runner
        consolidates every player the world still holds unconsolidated lines for, at start)."""
        why = lab.not_ours(self.server_dir)
        if why:
            raise RuntimeError(why)
        w = os.path.join(self.server_dir, "world")
        shutil.rmtree(w, ignore_errors=True)
        os.makedirs(os.path.join(w, "almighty"))
        open(os.path.join(w, "almighty", "world.toml"), "w").write(WORLD)

    def connect_bridge(self):
        self.rpc = Rpc(self.bridge_url, open(lab.token_path(self.server_dir, "driver")).read().strip())
        self.observer = Rpc(self.bridge_url, open(lab.token_path(self.server_dir, "observer")).read().strip())

    def attach_server(self):
        """An external server: never started, stopped or given console lines here. Its JVM is found (or given) so the
        host monitor charges it; it is pinned only when --server-cpus asks, and given its own CPUs back at the end."""
        pid = self.a.server_pid
        if not pid:
            pid, why = lab.find_server_pid(self.server_dir, lab.proc_table())
            if not pid:
                raise RuntimeError(why)
        else:
            why = lab.pid_mismatch(pid, self.server_dir, lab.proc_table())
            if why:
                log("warning: " + why)
        self.pids["server"] = pid
        self.write_pids()
        log(f"external server: pid {pid}, game {self.mc_host}:{self.mc_port}, bridge {self.bridge_url}")
        self.connect_bridge()
        r = self.rpc.call("status", timeout=10)
        if not r.get("ok"):
            raise RuntimeError(f"the bridge refused the driver: {r.get('error')} (run loadtest.py check)")
        if self.a.server_cpus:   # only when asked, and only once the server is known to answer
            self.affinity_back = ",".join(map(str, sorted(os.sched_getaffinity(pid))))
            subprocess.run(["taskset", "-a", "-cp", self.a.server_cpus, str(pid)], check=True, capture_output=True)
            log(f"server pinned to {self.a.server_cpus} (was {self.affinity_back})")

    def detach_server(self):
        if self.rules_back:
            try:
                self.rpc.call("command", {"commands": self.rules_back}, 20)
                log("game rules given back: " + ", ".join(self.rules_back))
            except Exception as e:
                log(f"game rules not given back ({e}): " + ", ".join(self.rules_back))
        if self.affinity_back:
            r = subprocess.run(["taskset", "-a", "-cp", self.affinity_back, str(self.pids["server"])], capture_output=True)
            log(f"server CPUs given back: {self.affinity_back}" if r.returncode == 0 else
                f"server CPUs not given back: {r.stderr.decode(errors='replace').strip()}")

    def start_server(self):
        if self.external:
            return self.attach_server()
        if not self.a.keep_world:
            self.fresh_world()
        argv = self.pinned(self.a.server_cpus, ["./run.sh", "nogui"])
        self.start("server", argv, self.server_dir, stdin=True)
        self.connect_bridge()
        t = time.time()
        while time.time() - t < 300:
            if self.procs["server"].poll() is not None:
                raise RuntimeError("the server exited while starting (server.out)")
            try:
                r = self.rpc.call("status", timeout=5)
                if r.get("ok"):
                    log(f"server up in {time.time() - t:.0f} s")
                    return
            except (OSError, ValueError):
                pass
            time.sleep(2)
        raise RuntimeError("the bridge did not answer in 300 s")

    def console(self, line):
        p = self.procs["server"]
        p.stdin.write((line + "\n").encode())
        p.stdin.flush()

    def start_bots(self):
        env = bots_env(self.mc_host, self.mc_port, self.a.bots_port, self.a.node_modules, self.mc_version)
        self.start("bots", ["node", os.path.join(HERE, "bots.js")], HERE, env=env)
        self.bots = Bots(self.a.bots_port)
        for _ in range(30):
            try:
                self.bots.req("/online")
                break
            except OSError:
                time.sleep(1)
        self.bots.req("/spawn", {"names": self.players})
        t = time.time()
        while time.time() - t < 60 + self.a.players * 2:
            on = self.bots.req("/online")
            if all(on.get(n) for n in self.players):
                log(f"{len(self.players)} players online in {time.time() - t:.0f} s")
                return
            time.sleep(2)
        missing = [n for n in self.players if not self.bots.req("/online").get(n)]
        raise RuntimeError(f"players not online: {missing[:10]}; last kicks: {self.bots.kicks(set(missing))}")

    def setup_world(self):
        query = None
        names = lab.rules_for(self.mc_version)
        if self.external:
            # The owner's game rules, read first and given back at the end (time and weather are not).
            query = self.rpc.call("command", {"commands": [f"gamerule {r}" for r in names]}, 20)
        self.rules_back, setup, warning = lab.rule_setup(query, self.external, names)
        if warning:
            log("warning: " + warning)
        bad = [x.get("command") for x in self.rpc.ok("command", {"commands": setup}) or []
               if isinstance(x, dict) and not x.get("ok")]
        if bad:   # a rule name the server does not know (G43: 26.x renamed them) would leave mobs and night on
            if not self.external:
                raise RuntimeError(f"setup commands failed: {bad}")
            log(f"warning: setup commands failed: {bad}")
        cmds = []
        for p, (x, y, z) in self.homes.items():
            # On a real world the spot is the air at y0 (any terrain, or the void): the players wait as spectators,
            # who neither fall nor suffocate, until their plot has a floor.
            cmds += [f"gamemode spectator {p}" if self.external else f"gamemode survival {p}",
                     f"tp {p} {x} {y} {z}", f"clear {p}", f"effect clear {p}"]
        for k in range(0, len(cmds), 40):
            self.rpc.ok("command", {"commands": cmds[k:k + 40]})
        time.sleep(5)
        fills = [f"fill {x - 10} {y} {z - 10} {x + 10} {y + 12} {z + 10} air" for (x, y, z) in self.homes.values()]
        if self.external:
            # The flat world's surface, laid under each plot: the snapshot counts builds against grass and air.
            fills += [f"fill {x - 10} {y - 1} {z - 10} {x + 10} {y - 1} {z + 10} grass_block" for (x, y, z) in self.homes.values()]
        for attempt in range(8):
            todo = []
            for k in range(0, len(fills), 4):
                r = self.rpc.call("command", {"commands": fills[k:k + 4]})
                todo += [x["command"] for x in (r.get("result") or []) if isinstance(x, dict) and not x.get("ok")
                         and "No blocks" not in json.dumps(x)]
            if not todo:
                break
            fills = todo
            time.sleep(3)
        else:
            log(f"setup: {len(todo)} clears failed")
        if self.external:
            back = []
            for p, (x, y, z) in self.homes.items():
                back += [f"tp {p} {x} {y} {z}", f"gamemode survival {p}"]
            for k in range(0, len(back), 40):
                self.rpc.ok("command", {"commands": back[k:k + 40]})

    SNAP_BATCH = 20   # players per snapshot call: shorter calls, so the bridge's queue paces them (BUG-329)

    def snapshot(self):
        out = {}
        names = list(self.homes)
        for k in range(0, len(names), self.SNAP_BATCH):
            part = {n: self.homes[n] for n in names[k:k + self.SNAP_BATCH]}
            try:
                r = self.rpc.ok("script", {"code": SNAP, "args": {"players": part}, "timeout_ms": 5000})
                out.update(r.get("value") or {})
            except Exception as e:
                return {"error": str(e)[:200]}
        return out

    def runner_config(self):
        state = os.path.join(self.dir, "state")
        os.makedirs(state, exist_ok=True)
        lines = [f'url = "{self.bridge_url}"',
                 f'token_file = "{os.path.join(self.server_dir, "config", "almighty", "token")}"',
                 f'state_dir = "{state}"', f'ledger = "{os.path.join(self.dir, "ledger.jsonl")}"',
                 f'budget_per_hour = {float(self.a.budget_per_hour)}']
        lines += self.a.runner_set or []
        path = os.path.join(self.dir, "runner.toml")
        open(path, "w").write("\n".join(lines) + "\n")
        return path

    def start_runner(self):
        cfg = self.runner_config()
        if self.a.model == "stub":
            argv = ["uv", "run", "--quiet", os.path.join(HERE, "stub.py"), "--config", cfg,
                    "--truth", os.path.join(self.dir, "truth.jsonl"), "--kill-every", str(self.a.kill_every)]
        else:
            argv = ["uv", "run", "--quiet", os.path.join(REPO, "mcp", "gm", "runner", "runner.py"), "--config", cfg]
        logf = os.path.join(self.dir, "runner.log")
        offset = os.path.getsize(logf) if os.path.exists(logf) else 0   # a restart (--next-day) appends to the log
        self.start("runner", self.pinned(self.a.gm_cpus, argv), REPO)
        t = time.time()
        while time.time() - t < 180:
            with open(logf, errors="replace") as f:
                f.seek(offset)
                txt = f.read()
            if "runner on " in txt:
                log("runner up")
                return
            if self.procs["runner"].poll() is not None:
                raise RuntimeError("the runner exited: " + txt[-500:])
            time.sleep(1)
        raise RuntimeError("the runner did not start in 180 s")

    def start_hostmon(self):
        self.write_pids()
        subprocess.Popen([sys.executable, os.path.join(HERE, "hostmon.py"), os.path.join(self.dir, "host.jsonl"),
                          os.path.join(self.dir, "pids.json"), str(os.getpid()), "2"], start_new_session=True)

    # background collection
    async def collector(self):
        """Every second: the bots' log and the audit; every 5 s: TPS, MSPT and the request queue; the feed."""
        botlog = open(os.path.join(self.dir, "botlog.jsonl"), "a")
        samples = open(os.path.join(self.dir, "samples.jsonl"), "a")
        events = open(os.path.join(self.dir, "events.jsonl"), "a")
        cur = (await asyncio.to_thread(self.observer.ok, "events", {"limit": 1}))
        cursor = cur.get("next", 0)
        k = 0
        while not self.stopping:
            try:
                log_ = await asyncio.to_thread(self.bots.req, f"/log?since={self.bot_t}")
                for e in log_:
                    if e["t"] >= self.bot_t:
                        botlog.write(json.dumps(e, ensure_ascii=False) + "\n")
                if log_:
                    self.bot_t = max(e["t"] for e in log_) + 1
                botlog.flush()
            except Exception as e:
                log(f"botlog: {e}")
            await asyncio.to_thread(self.audit.poll)
            if k % 5 == 0:
                try:
                    st = await asyncio.to_thread(self.rpc.call, "status", {}, 10)
                    r = st.get("result") or {}
                    samples.write(json.dumps({"t": time.time(), "tps": r.get("tps"), "mspt": r.get("mspt"),
                                              "requests": r.get("requests"), "players": r.get("players_online", r.get("online"))}) + "\n")
                    samples.flush()
                    ev = await asyncio.to_thread(self.observer.call, "events", {"after": cursor, "limit": 500}, 20)
                    res = ev.get("result") or {}
                    for e in res.get("events") or []:
                        events.write(json.dumps(e, ensure_ascii=False) + "\n")
                    cursor = res.get("next", cursor)
                    events.flush()
                except Exception as e:
                    log(f"sample: {e}")
            k += 1
            await asyncio.sleep(1)

    # players
    async def play(self, i, p, steps=None):
        steps = steps or scenario.SCRIPTS[self.a.scenario](i)
        uid = self.uuids[p]
        await asyncio.sleep(self.rng.uniform(0, self.a.start_spread))
        for k, st in enumerate(steps):
            rec = {"player": p, "uuid": uid, "index": i, "step": k, "type": st["type"], "text": st["text"],
                   "expect": st["expect"]}
            if st["type"] == "followup":
                # its own effect is graded from here (E8.1): the build alone may already place more than a layer
                rec["blocks_at_send"] = ((await asyncio.to_thread(self.snapshot)).get(p) or {}).get("blocks")
            t_send = time.time()
            try:
                r = await asyncio.to_thread(self.bots.req, "/chat", {"player": p, "text": "/gm " + st["text"]})
                rec["sent"] = bool(r.get("ok"))
                rec["t_send"] = r.get("t", t_send * 1000) / 1000 if r.get("ok") else t_send
            except Exception as e:
                rec["sent"], rec["t_send"], rec["send_error"] = False, t_send, str(e)[:200]
            t0 = rec["t_send"]
            # wait for the GM's first line to this player (the audit's say for them), then for quiet
            first, deadline = None, t0 + self.a.step_timeout
            while time.time() < deadline:
                await asyncio.sleep(0.5)
                says = self.audit.says_after(uid, t0 - 0.2)
                if says:
                    first = first or min(says)
                    if time.time() - max(says) >= self.a.quiet:
                        break
            rec["first_audit_wait"] = round(first - t0, 3) if first else None
            rec["t_quiet"] = time.time()
            if st["type"] == "effect":
                await asyncio.sleep(2)
                snap = await asyncio.to_thread(self.snapshot)
                rec["effects"] = (snap.get(p) or {}).get("effects")
            if st["type"] in ("build", "followup"):
                rec["blocks"] = ((await asyncio.to_thread(self.snapshot)).get(p) or {}).get("blocks")
            self.steps_out.write(json.dumps(rec, ensure_ascii=False) + "\n")
            self.steps_out.flush()
            await asyncio.sleep(self.rng.uniform(*self.a.think))
        self.done_players += 1

    async def drain(self):
        """Until the mod's request queue is empty (nothing queued or leased), at most --end-wait seconds."""
        t = time.time()
        while time.time() - t < self.a.end_wait:
            st = await asyncio.to_thread(self.rpc.call, "status", {}, 10)
            rq = (st.get("result") or {}).get("requests") or {}
            if rq.get("queued", 0) == 0 and rq.get("leased", 0) == 0:
                return
            await asyncio.sleep(5)

    async def main(self):
        a = self.a
        t_start = time.time()
        meta = {"tag": a.tag, "players": a.players, "model": a.model, "started": t_start, "args": vars(a),
                "mc_version": self.mc_version,
                "external": self.external,
                "git": subprocess.run(["git", "rev-parse", "HEAD"], cwd=REPO, capture_output=True, text=True).stdout.strip()}
        json.dump(meta, open(os.path.join(self.dir, "meta.json"), "w"), indent=1)
        self.start_hostmon()
        log(f"run {a.tag}: {a.players} players, model {a.model}, server cpus {a.server_cpus}, gm cpus {a.gm_cpus}")
        try:
            await asyncio.to_thread(self.start_server)
            meta["server_pid"] = self.pids.get("server")
            await asyncio.to_thread(self.start_bots)
            await asyncio.to_thread(self.setup_world)
            if not os.path.isdir(os.path.join(self.server_dir, "logs", "almighty")):
                # setup's commands are audited: no directory now means the audit is written elsewhere
                log(f"warning: no {self.server_dir}/logs/almighty after setup: first replies (the audit) will be empty")
            self.audit = AuditTail(self.server_dir, time.time(), os.path.join(self.dir, "audit.jsonl"))
            await asyncio.to_thread(self.start_runner)
            before = await asyncio.to_thread(self.snapshot)
            json.dump(before, open(os.path.join(self.dir, "snap_before.json"), "w"))
            collector = asyncio.create_task(self.collector())
            self.done_players = 0
            t_play = time.time()
            meta["t_play"] = t_play
            await asyncio.gather(*(self.play(i, p) for i, p in enumerate(self.players)))
            meta["t_played"] = time.time()
            log(f"all players done in {time.time() - t_play:.0f} s; waiting for the queue to empty")
            await self.drain()
            if a.next_day:
                # E8.1 "the next day": the runner restarts (kept sessions and pool processes gone, and with them any
                # memory of their own), the consolidator has had the run to write; each player asks the facts again.
                log("next day: restarting the runner")
                await asyncio.sleep(a.settle)
                await asyncio.to_thread(self.stop, "runner", signal.SIGTERM, 180)
                meta["survivors_day1"] = await asyncio.to_thread(self.survivors, "runner")
                if meta["survivors_day1"]:
                    log(f"the first runner left {len(meta['survivors_day1'])} processes: {meta['survivors_day1']}")
                await asyncio.to_thread(self.start_runner)
                meta["t_next_day"] = time.time()
                await asyncio.gather(*(self.play(i, p, scenario.next_day(i)) for i, p in enumerate(self.players)))
                await self.drain()
            await asyncio.sleep(a.settle)
            after = await asyncio.to_thread(self.snapshot)
            json.dump(after, open(os.path.join(self.dir, "snap_after.json"), "w"))
            final = await asyncio.to_thread(self.rpc.call, "status", {}, 10)
            json.dump(final.get("result"), open(os.path.join(self.dir, "status_end.json"), "w"), indent=1)
            meta["t_end"] = time.time()
            log("stopping the runner")
            await asyncio.to_thread(self.stop, "runner", signal.SIGTERM, 180)
            meta["survivors"] = await asyncio.to_thread(self.survivors, "runner")
            if meta["survivors"]:
                log(f"runner left {len(meta['survivors'])} processes: {meta['survivors']}")
            self.stopping = True
            await collector
            await asyncio.to_thread(self.audit.poll)
        finally:
            self.stopping = True
            json.dump(meta, open(os.path.join(self.dir, "meta.json"), "w"), indent=1)
            self.stop("runner", signal.SIGTERM, 60)
            try:
                if hasattr(self, "bots"):
                    self.bots.req("/quit", {"names": self.players})
                    time.sleep(2)
            except Exception:
                pass
            self.stop("bots")
            if self.external:
                self.detach_server()
            elif "server" in self.procs and self.procs["server"].poll() is None:
                try:
                    self.console("stop")
                    self.procs["server"].wait(120)
                except Exception:
                    self.stop("server", signal.SIGTERM, 60)
        rep = analyze.analyze(self.dir)
        json.dump(rep, open(os.path.join(self.dir, "report.json"), "w"), indent=1, ensure_ascii=False)
        open(os.path.join(self.dir, "report.md"), "w").write(analyze.markdown([rep]))
        log("report: " + json.dumps(analyze.headline(rep), ensure_ascii=False))


# ---- preflight (lab) ---------------------------------------------------------------------------------------------

def probe_bot(mc_host, mc_port, bots_port, node_modules, name="ltprobe_01", timeout=90):
    """One mineflayer player logs in and out: a modded server may refuse vanilla clients. {ok, detail}."""
    out = open(os.devnull, "wb")
    p = subprocess.Popen(["node", os.path.join(HERE, "bots.js")], cwd=HERE, stdout=out, stderr=subprocess.STDOUT,
                         stdin=subprocess.DEVNULL, env=bots_env(mc_host, mc_port, bots_port, node_modules),
                         start_new_session=True)
    bots = Bots(bots_port)
    try:
        for _ in range(30):
            try:
                bots.req("/online")
                break
            except OSError:
                if p.poll() is not None:
                    return {"ok": False, "detail": "bots.js exited (mineflayer missing? --node-modules)"}
                time.sleep(1)
        bots.req("/spawn", {"names": [name]})
        t = time.time()
        while time.time() - t < timeout:
            if bots.req("/online").get(name):
                return {"ok": True, "detail": f"{name} spawned in {time.time() - t:.0f} s"}
            time.sleep(2)
        why = bots.kicks({name}).get(name)
        return {"ok": False, "detail": f"{name} not in the world after {timeout} s" + (f": {why}" if why else "")}
    except Exception as e:
        return {"ok": False, "detail": str(e)[:200]}
    finally:
        try:
            bots.req("/quit", {"names": [name]}, timeout=5)
            time.sleep(1)
        except Exception:
            pass
        os.killpg(p.pid, signal.SIGTERM)
        p.wait(10)


def status_as(url, token_file):
    if not os.path.exists(token_file):
        return None, f"no token file {token_file}"
    try:
        r = Rpc(url, open(token_file).read().strip()).call("status", timeout=10)
    except (OSError, ValueError) as e:
        return None, str(e)[:200]
    return (r.get("result"), None) if r.get("ok") else (None, str(r.get("error"))[:200])


def check(a):
    """Preflight with no model: prints PASS/FAIL/WARN per check; exits 1 when any check fails."""
    d = os.path.expanduser(a.server)
    ends = lab.endpoints(d)
    f = {"mc_port": ends["mc_port"], "i_know": a.i_know, "players": a.players, "bridge_url": ends["bridge_url"],
         "online_mode": ends["online_mode"] if ends["properties"] else None, "tls": ends["tls"],
         "audit_dir": os.path.isdir(os.path.join(d, "logs", "almighty"))}
    f["driver_status"], f["driver_error"] = status_as(ends["bridge_url"], lab.token_path(d, "driver"))
    f["observer_status"], _ = status_as(ends["bridge_url"], lab.token_path(d, "observer"))
    gm, _ = status_as(ends["bridge_url"], os.path.join(d, "config", "almighty", "token"))
    f["gm_floor"] = ((gm or {}).get("rights") or {}).get("floor")
    conn = (f["driver_status"] or {}).get("connection") or {}
    if "online_mode" in conn:   # the running server's own answer wins over the file
        f["online_mode"] = conn["online_mode"]
    mem = {ln.split(":")[0]: int(ln.split()[1]) // 1024 for ln in open("/proc/meminfo")}
    f["mem_avail_mb"], f["cpus"] = mem.get("MemAvailable", 0), os.cpu_count()
    f["node"], f["uv"] = shutil.which("node"), shutil.which("uv")
    nm = os.path.expanduser(a.node_modules) if a.node_modules else os.path.join(HERE, "node_modules")
    f["mineflayer"] = nm if os.path.isdir(os.path.join(nm, "mineflayer")) else None
    if a.no_probe:
        log("bot login probe skipped (--no-probe)")
    elif lab.port_guard(ends["mc_port"], a.i_know) is None and f["node"] and f["mineflayer"]:
        log(f"a bot logs in to {ends['mc_host']}:{ends['mc_port']} ...")
        f["probe"] = probe_bot(ends["mc_host"], ends["mc_port"], a.bots_port, a.node_modules)
    text, fails = lab.report(lab.judge(f))
    print(text)
    sys.exit(1 if fails else 0)


def defaults(a):
    """Defaults that differ for an external server: no pinning of a process the rig does not own, and plots far from
    anything (z0 100000) at a height of their own (y0 200: any terrain or the void); a local server as in X7."""
    ext = getattr(a, "external", False)
    if a.cmd == "run":
        if a.server_cpus is None and not ext:
            a.server_cpus = "0-1"
        if a.z0 is None:
            a.z0 = 100000 if ext else 2000
        if a.y0 is None:
            a.y0 = 200 if ext else -60
        if ext and abs(a.z0) < lab.FAR and abs(a.x0) < lab.FAR and not a.force_near:
            raise SystemExit(f"--external plays at x0 {a.x0}, z0 {a.z0}: closer than {lab.FAR} blocks to the origin, where the "
                             "owner's builds may be (the run clears its plots). Use a far --z0, or --force-near.")
        if not ext and (a.server_pid or a.i_know):
            raise SystemExit("--server-pid and --i-know are for --external")
    if a.cmd == "prepare" and not ext and not a.jar:
        raise SystemExit("prepare needs --jar (or --external for a server someone else runs)")
    return a


def parser():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("prepare", help="a dedicated server directory for load tests")
    p.add_argument("--server", required=True)
    p.add_argument("--external", action="store_true",
                   help="a server someone else runs: only write the load test's agent tokens and print the owner's part")
    p.add_argument("--i-know", action="store_true", help="allow a server on port 25565 (the live server's port)")
    p.add_argument("--jar", help="the Almighty jar (versions/<node>/build/libs)")
    p.add_argument("--loader", choices=("neoforge", "fabric"), default="neoforge",
                   help="neoforge: 1.21.1 from --install-from or --installer; fabric: --mc's node, downloaded")
    p.add_argument("--mc", default="26.1.2", help="with --loader fabric: the node's game version (versions/<mc>-fabric)")
    p.add_argument("--java", help="with --loader fabric: the java run.sh starts (default $JAVA_HOME/bin/java, else java)")
    p.add_argument("--install-from", help="copy NeoForge's libraries and run.sh from this server directory")
    p.add_argument("--installer", help="or run this NeoForge installer jar")
    p.add_argument("--mc-port", type=int, default=25665)
    p.add_argument("--bridge-port", type=int, default=25690)
    p.add_argument("--xmx", default="4G")
    c = sub.add_parser("check", help="preflight of a server for a load run, no model")
    c.add_argument("--server", required=True)
    c.add_argument("--players", type=int, default=10, help="players the run will have (the RAM it needs)")
    c.add_argument("--i-know", action="store_true", help="allow a server on port 25565 (the live server's port)")
    c.add_argument("--bots-port", type=int, default=25710)
    c.add_argument("--node-modules", help="where mineflayer is installed (default: tools/loadtest/node_modules)")
    c.add_argument("--no-probe", action="store_true", help="skip logging one bot in")
    r = sub.add_parser("run", help="one load run")
    r.add_argument("--server", required=True)
    r.add_argument("--external", action="store_true",
                   help="a server someone else runs (Crafty): never start, stop or reset it; attach to its process")
    r.add_argument("--server-pid", type=int, help="with --external: the server JVM's pid (default: found by its directory)")
    r.add_argument("--i-know", action="store_true", help="with --external: allow port 25565 (the live server's port)")
    r.add_argument("--players", type=int, required=True)
    r.add_argument("--tag", required=True)
    r.add_argument("--out", default="~/loadtest-runs")
    r.add_argument("--model", choices=("stub", "real"), default="stub")
    r.add_argument("--budget-per-hour", type=float, default=0.0)
    r.add_argument("--kill-every", type=int, default=0,
                   help="stub: kill every Nth front turn mid-request so its lease is lost and another turn answers (G41)")
    r.add_argument("--runner-set", action="append", help="one more runner.toml line, e.g. max_live = 24")
    r.add_argument("--server-cpus", help="pin the server (default 0-1; with --external: not pinned unless given)")
    r.add_argument("--gm-cpus", default="2-3")
    r.add_argument("--bots-port", type=int, default=25710)
    r.add_argument("--node-modules", help="where mineflayer is installed (default: tools/loadtest/node_modules)")
    r.add_argument("--mc-version", help="the bots' game version (default: what prepare wrote; 1.21.1 with --external)")
    r.add_argument("--prefix", help="player name prefix (default: from the tag); names are <prefix>_NN")
    r.add_argument("--x0", type=int, default=0)
    r.add_argument("--y0", type=int, help="the players' standing height (default -60, the flat world; --external 200)")
    r.add_argument("--z0", type=int, help="default 2000; with --external 100000")
    r.add_argument("--force-near", action="store_true", help="with --external: allow plots within 50000 blocks of the origin")
    r.add_argument("--keep-world", action="store_true", help="play on the world the last run left (default: a new one)")
    r.add_argument("--seed", type=int, default=7)
    r.add_argument("--scenario", choices=sorted(scenario.SCRIPTS), default="five",
                   help="five: the five-request scenario; long: E8.1's long conversation (facts, ten exchanges, a recall "
                        "beyond the verbatim window, a build and a follow-up)")
    r.add_argument("--next-day", action="store_true",
                   help="after the run, restart the runner and ask each player's facts again (memory only)")
    r.add_argument("--start-spread", type=float, default=1.0, help="players start within this many seconds")
    r.add_argument("--think", type=float, nargs=2, default=(3.0, 8.0), help="seconds between a reply and the next request")
    r.add_argument("--quiet", type=float, default=8.0, help="seconds without a GM line before the next request")
    r.add_argument("--step-timeout", type=float, default=300.0)
    r.add_argument("--end-wait", type=float, default=600.0)
    r.add_argument("--settle", type=float, default=20.0)
    return ap


def main(argv=None):
    a = defaults(parser().parse_args(argv))
    if a.cmd == "prepare":
        prepare_external(a) if a.external else prepare(a)
    elif a.cmd == "check":
        check(a)
    else:
        asyncio.run(Run(a).main())


if __name__ == "__main__":
    main()
