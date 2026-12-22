"""Throwaway spike: one real NeoForge 1.21.1 server with one logging mod and Almighty; the same damage for each.

usage: run_logger.py <name> <port> <almighty.jar> <base server dir: NeoForge installed, or fabric-server.jar> <mod jars...>
Leaves the server directory in place (database, log). Prints JSON lines: what stood, what a rollback gave back.
"""
import json, os, re, shutil, subprocess, sys, time, urllib.request, glob

name, port, almighty, base, jars = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4], sys.argv[5:]
d = f"/opt/dl/history/server/{name}"
shutil.rmtree(d, ignore_errors=True)
os.makedirs(d + "/mods"); os.makedirs(d + "/config")
fabric = os.path.exists(base + "/fabric-server.jar")   # else a NeoForge server directory
if not fabric: os.symlink(base + "/libraries", d + "/libraries")
for j in [almighty, *jars]: shutil.copy(j, d + "/mods")
open(d + "/eula.txt", "w").write("eula=true\n")
open(d + "/server.properties", "w").write(f"server-ip=127.0.0.1\nserver-port={port}\nonline-mode=false\nlevel-type=minecraft\\:flat\n"
    "view-distance=5\nsimulation-distance=5\nspawn-monsters=false\nspawn-protection=0\ngenerate-structures=false\nmax-tick-time=-1\n")
open(d + "/config/almighty-common.toml", "w").write(f"[bridge]\n\tport = {port + 100}\n")
os.makedirs(d + "/config/almighty/agents")
open(d + "/config/almighty/policy.toml", "w").write('preset = "friends"\nidentity = "offline"\nowners = []\n[agents.driver]\nceiling = "owner"\nfloor = "owner"\n')
open(d + "/config/almighty/agents/driver.token", "w").write("0123456789abcdef" * 4); os.chmod(d + "/config/almighty/agents/driver.token", 0o600)
run = ["/opt/jdk25/bin/java", "-Xmx2G", "-jar", base + "/fabric-server.jar"] if fabric else ["/usr/lib/jvm/java-21-openjdk-amd64/bin/java", "-Xmx2G",
    "@" + os.path.relpath(glob.glob(base + "/libraries/net/neoforged/neoforge/*/unix_args.txt")[0], base)]
out = open(d + "/server.out", "w")
srv = subprocess.Popen([*run, "nogui"], cwd=d, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT, text=True)
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

def rpc(method, **params):
    tok = open(d + "/config/almighty/agents/driver.token").read().strip()
    r = urllib.request.Request(f"http://127.0.0.1:{port + 100}/rpc", json.dumps({"method": method, "params": params}).encode(),
                               {"Authorization": "Bearer " + tok, "Content-Type": "application/json"})
    try:
        return json.load(opener.open(r, timeout=70))["result"]
    except urllib.error.HTTPError as e:
        return {"HTTP": e.code, "body": e.read().decode()[:600]}

def cmd(*c, **kw):
    r = rpc("command", commands=list(c), **kw)
    return r if isinstance(r, list) else r.get("commands") or r.get("results") or [r]
def console(line): srv.stdin.write(line + "\n"); srv.stdin.flush()
def data(x, y=-60, z=8): return [r.get("output") or r.get("errors") for r in cmd(f"data get block {x} {y} {z}")][0]
def show(k, v): print(json.dumps({k: v}, ensure_ascii=False), flush=True)
def state(x, z=8, y=-60):
    b = rpc("blocks", **{"from": [x, y, z], "to": [x, y, z]})
    return b.get("palette", b)
NAMES = {"chest": 10, "stairs": 14, "sign": 16, "furnace": 18, "barrel": 20, "gold->emerald": 24, "gm build": 26, "log->bricks": 28}
KEEP = re.compile(r"""Items: \[.*?\}\](?=, |\})|CustomName: (?:'[^']*'|"[^"]*")|front_text: \{.*?\]\}""")
def snap():
    out = {}
    for k, x in NAMES.items():
        st = list(state(x).values()) or ["air"]
        nbt = KEEP.findall(str((data(x) or [""])[0]))
        out[k] = [st[0], *nbt] if nbt else st[0]
    out["rotated log by TNT"] = (list(state(21, 10).values()) or ["air"])[0]
    out["crater dirt/grass"] = sum(1 for r in cmd(*[f"execute if block {x} {y} {z} air" for x in range(17, 24) for y in (-61, -62) for z in range(8, 14)]) if r.get("result"))
    e = rpc("script", code="gm.sync { server -> def l=[:]; server.overworld().getAllEntities().each { if (it instanceof net.minecraft.world.entity.item.ItemEntity) { def k=it.item.item.toString(); l[k]=(l[k]?:0)+it.item.count } }; l }", wait=20, sync_ms=1000)
    out["drops lying"] = e.get("value", e)
    out["thief holds"] = [r.get("result") for r in cmd("clear Thief diamond 0", "clear Thief diamond_sword 0", "clear Thief raw_iron 0")]
    return out
BASE = {}
def world(tag, against=None):
    s = snap(); BASE[tag] = s
    if against: show(tag + " vs " + against, {k: {"was": BASE[against][k], "now": v} if v != BASE[against][k] else "same" for k, v in s.items()})
    else: show(tag, s)

try:
    for _ in range(100):
        if srv.poll() is not None: sys.exit("server died: " + "".join(open(d + "/server.out").readlines()[-30:]))
        try:
            if "HTTP" not in rpc("status"): break
        except Exception: pass
        time.sleep(2)
    show("mods", rpc("status").get("server", "up"))
    exec(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "scenario.py")).read())
finally:
    console("stop")
    try: srv.wait(60)
    except subprocess.TimeoutExpired: srv.kill()
