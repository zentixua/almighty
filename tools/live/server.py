#!/usr/bin/env python3
"""The live measurement's trial server: a NeoForge 1.21.1 dedicated server with this build's jar (README.md).

  python3 tools/live/server.py prepare --server ~/live-server --jar <almighty jar> \
      (--install-from <a NeoForge 1.21.1 server directory> | --installer <neoforge installer jar>)
  python3 tools/live/server.py start --server ~/live-server     # in the background; server.pid, server.out
  python3 tools/live/server.py stop --server ~/live-server      # SIGTERM to the recorded pid only

`prepare` writes a flat offline-mode world, the bridge port, the measurer's agent `driver` (owner: setup commands,
observer rules, every stream) and the host agent `gm`, and makes every scripted player an owner: the rights the
measured checks were defined with, and no policy reload during a run (an agent may not reload the policy, and a
bot player is not an op). The raid's arenas are zones from the start. `start` runs the server outside Gradle (the
installed server's own java command line, the jar-in-jar as owners run it), pinned to LIVE_SERVER_CPUS if set."""
import argparse
import glob
import hashlib
import json
import os
import secrets
import shutil
import signal
import subprocess
import sys
import time
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)


def offline_uuid(name):
    """An offline-mode player's UUID (version 3 of "OfflinePlayer:<name>"), as the server derives it."""
    h = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode()).digest())
    h[6] = h[6] & 0x0F | 0x30
    h[8] = h[8] & 0x3F | 0x80
    return str(uuid.UUID(bytes=bytes(h)))


def cast():
    """Every name a check's script logs in (drive.py's default names included)."""
    import modes
    import raid
    import replay
    names = [f"ctx_{k}" for k in range(1, 7)] + [f"lat_{k}" for k in range(1, 7)] + [f"pl_{k:02d}" for k in range(1, 11)]
    names += [f"lt_{k:02d}" for k in range(1, 101)]   # the load gate's players (drive.py gate)
    names += [f"rs_{k}" for k in range(1, 7)] + [f"smoke_{k}" for k in range(1, 4)] + [f"len_{k}" for k in range(1, 4)] + [replay.PLAYER, replay.CAM] + raid.PLAYERS
    for m in modes.MODES.values():
        names += m["cast"]
    return list(dict.fromkeys(names))


def policy(names):
    owners = "".join(f'  "{offline_uuid(n)}",  # {n}\n' for n in names)
    return f"""# Live measurement policy (tools/live/server.py prepare): offline identity, every scripted player an owner.
preset = "friends"
identity = "offline"
owners = [
{owners}]

# The GM host's agent ([minds] host_agent): each mind acts with its rights, capped by the person it serves.
[agents.gm]
ceiling = "owner"
floor = "owner"

# The measurer: world setup, observer rules, every stream. Never a player's request.
[agents.driver]
ceiling = "owner"
floor = "owner"

# Check 6, raid with a saved skill (rubric live-raid-skill.md).
[zones.arena_a]
from = [0, -64, 300]
to = [59, 40, 359]

[zones.arena_b]
from = [400, -64, 300]
to = [459, 40, 359]
"""


WORLD = """# The shipped default for a friends' survival server, setup already done (no setup questions in the measurement).
profile = "survival-friends"
setup = "done"
"""


def prepare(a):
    d = os.path.expanduser(a.server)
    os.makedirs(d, exist_ok=True)
    if a.install_from:
        src = os.path.expanduser(a.install_from)
        for f in ("libraries", "run.sh"):
            p = os.path.join(src, f)
            if os.path.isdir(p):
                if not os.path.exists(os.path.join(d, f)):
                    shutil.copytree(p, os.path.join(d, f))
            else:
                shutil.copy(p, d)
    elif a.installer:
        subprocess.run([a.java, "-jar", os.path.abspath(a.installer), "--installServer"], cwd=d, check=True)
    if not unix_args(d):
        sys.exit("no NeoForge install: pass --install-from <server dir> or --installer <neoforge installer jar>")
    open(os.path.join(d, "user_jvm_args.txt"), "w").write(f"-Xmx{a.xmx}\n")
    open(os.path.join(d, "eula.txt"), "w").write("eula=true\n")
    props = {"server-ip": "127.0.0.1", "server-port": a.mc_port, "online-mode": "false", "level-type": "minecraft\\:flat",
             "max-players": 120, "view-distance": 6, "simulation-distance": 6, "spawn-monsters": "false",
             "spawn-protection": 0, "motd": "Almighty live measurement", "enable-command-block": "false",
             "generate-structures": "false"}
    open(os.path.join(d, "server.properties"), "w").write("".join(f"{k}={v}\n" for k, v in props.items()))
    os.makedirs(os.path.join(d, "mods"), exist_ok=True)
    for old in glob.glob(os.path.join(d, "mods", "almighty-*.jar")):
        os.remove(old)
    shutil.copy(os.path.expanduser(a.jar), os.path.join(d, "mods"))
    cfg = os.path.join(d, "config")
    os.makedirs(os.path.join(cfg, "almighty", "agents"), exist_ok=True)
    open(os.path.join(cfg, "almighty-common.toml"), "w").write(f"[bridge]\n\tport = {a.bridge_port}\n")
    open(os.path.join(cfg, "almighty", "policy.toml"), "w").write(policy(cast()))
    tok = os.path.join(cfg, "almighty", "agents", "driver.token")
    if not os.path.exists(tok):
        fd = os.open(tok, os.O_WRONLY | os.O_CREAT, 0o600)
        os.write(fd, secrets.token_hex(32).encode())
        os.close(fd)
    os.makedirs(os.path.join(d, "world", "almighty"), exist_ok=True)
    open(os.path.join(d, "world", "almighty", "world.toml"), "w").write(WORLD)
    json.dump({"mc_port": a.mc_port, "bridge_port": a.bridge_port, "mc_version": "1.21.1"}, open(os.path.join(d, "live.json"), "w"))
    print(f"prepared {d}: mod {os.path.basename(a.jar)}, game port {a.mc_port}, bridge {a.bridge_port}")


def unix_args(d):
    found = sorted(glob.glob(os.path.join(d, "libraries", "net", "neoforged", "neoforge", "*", "unix_args.txt")))
    return os.path.relpath(found[-1], d) if found else None


def start(a):
    d = os.path.expanduser(a.server)
    pidf = os.path.join(d, "server.pid")
    if os.path.exists(pidf) and os.path.exists(f"/proc/{open(pidf).read().strip()}"):
        sys.exit(f"already running: pid {open(pidf).read().strip()}")
    argv = [a.java, "@user_jvm_args.txt", "@" + unix_args(d), "nogui"]
    if os.environ.get("LIVE_SERVER_CPUS"):
        argv = ["taskset", "-c", os.environ["LIVE_SERVER_CPUS"]] + argv
    out = open(os.path.join(d, "server.out"), "a")
    p = subprocess.Popen(argv, cwd=d, stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT, start_new_session=True)
    open(pidf, "w").write(str(p.pid))
    print(f"server pid {p.pid}; waiting for the bridge", flush=True)
    import common
    t = time.time()
    while time.time() - t < a.wait:
        if p.poll() is not None:
            sys.exit(f"the server exited ({p.returncode}): {d}/server.out")
        try:
            common.Rpc("driver", d).call("status", {}, 5)
            print(f"bridge up after {time.time() - t:.0f} s")
            return
        except Exception:  # noqa: BLE001 - not up yet
            time.sleep(3)
    sys.exit("the bridge did not answer in time")


def stop(a):
    d = os.path.expanduser(a.server)
    pid = int(open(os.path.join(d, "server.pid")).read().strip())
    os.kill(pid, signal.SIGTERM)   # the server saves the world on SIGTERM
    for _ in range(120):
        if not os.path.exists(f"/proc/{pid}"):
            break
        time.sleep(1)
    else:
        sys.exit(f"pid {pid} still running after 120 s")
    os.remove(os.path.join(d, "server.pid"))
    print(f"stopped pid {pid}")


def main(argv=None):
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("prepare")
    p.add_argument("--jar", required=True)
    p.add_argument("--install-from")
    p.add_argument("--installer")
    p.add_argument("--mc-port", type=int, default=25665)
    p.add_argument("--bridge-port", type=int, default=25690)
    p.add_argument("--xmx", default="3G")
    s = sub.add_parser("start")
    s.add_argument("--wait", type=int, default=240)
    t = sub.add_parser("stop")
    for x in (p, s, t):
        x.add_argument("--server", default=os.environ.get("LIVE_SERVER", "~/live-server"))
        x.add_argument("--java", default=os.environ.get("LIVE_JAVA", "java"))
    a = ap.parse_args(argv)
    {"prepare": prepare, "start": start, "stop": stop}[a.cmd](a)


if __name__ == "__main__":
    main()
