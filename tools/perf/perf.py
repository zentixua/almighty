#!/usr/bin/env python3
"""What Almighty costs a server: a real NeoForge 1.21.1 server from a built jar, fixed scenes, no model (README.md).

  python3 tools/perf/perf.py run --jar <almighty jar> --out runs/a (--installer <neoforge installer jar> | --install-from <server dir>)
      [--scenes idle,walk,...] [--seconds 60]
  python3 tools/perf/perf.py table runs/a [runs/b]      # one run's table, or two side by side
  python3 tools/perf/perf.py hot runs/a [scene]         # the methods behind the numbers

The server starts from a fresh world, runs every scene in one order (its JIT state is part of a scene) and stops. Each
scene writes <scene>.jfr; result.json holds the summary."""
import argparse
import json
import os
import re
import shutil
import statistics
import subprocess
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
LIVE = os.path.join(os.path.dirname(HERE), "live")
sys.path[:0] = [HERE, LIVE]
JAVA = os.environ.get("LIVE_JAVA", "java")
MC_PORT, BOTS_PORT = 25765, 25800
WARMUP = 15                     # s a scene's load runs before it is recorded
GATE_PLAYERS, GATE_LINES = 50, 3
SCENE_NAMES = ["idle", "walk", "game", "bots10", "bots", "calls", "build", "minds"]


def jdk(tool):
    return os.path.join(os.path.dirname(os.path.realpath(shutil.which(JAVA))), tool)


class Rig:
    def __init__(self, server, out):
        import common
        self.common, self.server, self.out = common, server, out
        self.pid = int(open(os.path.join(server, "server.pid")).read())
        self.rpc, self.bots = common.Rpc("driver", server), common.Bots()
        self.lock, self.times, self.recording = threading.Lock(), [], False

    def tool(self, name, args, label=None, timed=True):
        """One tool call as an agent makes it, over /mcp: its answer, its time and its size noted while a scene is recorded."""
        t = time.perf_counter()
        r = self.common.http(self.common.bridge_url(self.server) + "/mcp",
                             {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}},
                             {"authorization": f"Bearer {self.rpc.token}", "accept": "application/json, text/event-stream"}, 70)
        took = time.perf_counter() - t
        if "result" not in r:
            raise RuntimeError(f"{name}: {json.dumps(r)[:300]}")
        parts = [c.get("text", "") for c in r["result"]["content"]]
        text = "".join(parts)
        if r["result"].get("isError"):
            raise RuntimeError(f"{name}: {text[:300]}")
        if timed:
            self.note(label or name, took, len(text))
        return next((json.loads(x) for x in parts if x.startswith("{")), None)

    def note(self, label, seconds, size=None):
        with self.lock:
            if self.recording:
                self.times.append((label, seconds * 1000, size))

    def job(self, number):
        while True:
            r = self.rpc.call("job", {"id": number, "wait": 50})
            if r.get("state") not in ("queued", "running"):
                if r.get("state") != "done":
                    raise RuntimeError(f"job {number}: {json.dumps(r)[:300]}")
                return r

    def players(self, names):
        """Logged in on a grid of the same chunks every time, unhurt and in daylight."""
        self.bots.spawn(names)
        self.rpc.call("command", {"commands": [f"tp {n} {(i % 5) * 48} -60 {i // 5 * 48}" for i, n in enumerate(names)]})

    def ticks(self):
        out = json.dumps(self.rpc.call("command", {"commands": ["time query gametime"]}))
        return int(re.search(r"time is (\d+)", out).group(1))

    def jcmd(self, *args):
        r = subprocess.run([jdk("jcmd"), str(self.pid), *args], capture_output=True, text=True, check=True)
        if "Exception" in r.stdout or "Could not" in r.stdout:
            raise RuntimeError(r.stdout)
        return r.stdout

    def heap_mb(self):
        """What the whole server keeps once a scene is cleared away: the heap in use after a full collection."""
        self.jcmd("GC.run")
        return int(re.search(r"garbage-first heap.* used (\d+)K", self.jcmd("GC.heap_info")).group(1)) / 1024

    def record(self, scene, during):
        """Runs `during` under the flight recorder; the scene's summary."""
        jfr = os.path.join(self.out, scene + ".jfr")
        self.jcmd("GC.run")
        self.jcmd("JFR.start", "name=perf", "settings=" + os.path.join(HERE, "perf.jfc"))
        ticks, wall, mspt, end = self.ticks(), time.time(), [], threading.Event()

        def sample():
            while not end.wait(5):          # the server's mean over its last 100 ticks: 5 s
                mspt.append(self.rpc.call("status", {})["mspt"])
        sampler = threading.Thread(target=sample)
        sampler.start()
        self.times, self.recording = [], True
        try:
            during()
        finally:
            self.recording = False
            end.set()
            sampler.join()
            ticks, wall = self.ticks() - ticks, time.time() - wall
            self.jcmd("JFR.stop", "name=perf", "filename=" + jfr)
        read = json.loads(subprocess.run([jdk("java"), "-Xmx2g", os.path.join(HERE, "Read.java"), jfr], capture_output=True, text=True,
                                         check=True).stdout)
        return summary(read, ticks, statistics.mean(mspt), wall, self.times)

    def listed(self, method):
        r = self.rpc.call(method, {})
        return r if isinstance(r, list) else r[method]

    def working(self):
        """What of a scene's load is there: its rules that are on, its scripts and its bots' programs that run."""
        return (sum(r["name"].startswith("perf-") and r["state"] == "on" for r in self.listed("rules")),
                sum(j["kind"] == "script" and j["state"] == "running" for j in self.listed("jobs")),
                sum(b.get("running", False) or b.get("programs_queued", 0) > 0 for b in self.listed("bots")))

    def clear(self):
        """Nothing of a scene goes on in the next one. The scripts first: one that asks for a player ends when they leave."""
        for j in self.listed("jobs"):
            if j.get("state") in ("queued", "running"):
                self.rpc.call("cancel", {"id": j["id"]})
        self.bots.quit(list(self.bots.online()))
        self.common.close_minds(self.rpc)
        for r in self.listed("rules"):
            if r["name"].startswith("perf-"):      # never the server's own, which bring people's lines to their minds
                self.rpc.call("rule.remove", {"name": r["name"]})
        for b in self.listed("bots"):
            self.rpc.call("bot.remove", {"name": b["name"]})
        self.common.clear_world_files(self.rpc)
        for _ in range(2):                             # the second time what the first left lying
            self.rpc.call("command", {"commands": ["kill @e[type=!player]"]})
        for lease in self.listed("areas"):
            if lease.get("agent"):
                self.rpc.call("area.release", {"id": lease["id"]})
        time.sleep(5)


def summary(read, ticks, mspt, wall, times):
    """Shares of the samples, scaled by the tick time the server measured, and the bytes allocated, both per tick."""
    per_sample = mspt / read["cpu"]["ticking"] if read["cpu"]["ticking"] else 0
    per_byte = 1 / ticks / 1024

    def scale(d, by):
        return {k: v * by for k, v in d.items()}
    calls = {}
    for label, ms, size in times:
        calls.setdefault(label, []).append((ms, size))
    return {
        "ticks": ticks, "tps": ticks / wall, "mspt": mspt, "ms_per_sample": per_sample * ticks, "server_kb": read["alloc"]["all"] * per_byte,
        "ms": scale(read["cpu"]["packages"], per_sample), "kb": scale(read["alloc"]["packages"], per_byte),
        "others_ms": scale(read["others_cpu"]["packages"], per_sample),
        "others_kb": scale(read["others_alloc"]["packages"], per_byte),
        "samples": sum(read["cpu"]["packages"].values()), "gc_ms": read["gc_ms"] / ticks,
        "hot_ms": scale(read["cpu"]["methods"], per_sample), "hot_kb": scale(read["alloc"]["methods"], per_byte),
        "calls": {k: {"n": len(v), "p50": statistics.median(m for m, _ in v), "p95": sorted(m for m, _ in v)[int(len(v) * .95)],
                      "max": max(m for m, _ in v), "chars": statistics.mean(s for _, s in v) if v[0][1] is not None else None}
                  for k, v in sorted(calls.items())},
    }


def minds(p):
    """The load gate (tools/live/drive.py gate): 50 players, the real host, stub minds. Recorded from the host's start."""
    run = os.path.join(p.out, "gate")
    shutil.rmtree(run, ignore_errors=True)
    g = subprocess.Popen([sys.executable, os.path.join(LIVE, "drive.py"), "gate", "--run", run, "--players", str(GATE_PLAYERS),
                          "--lines", str(GATE_LINES), "--drain", "60"], stdout=subprocess.DEVNULL)
    try:
        steps = os.path.join(run, "steps.jsonl")
        while not (os.path.exists(steps) and "host_start" in open(steps).read()):
            if g.poll() is not None:
                raise RuntimeError("the gate ended before its host started")
            time.sleep(0.2)
        s = p.record("minds", g.wait)
    finally:
        if g.poll() is None:
            g.terminate()
            g.wait()
    import gate
    found = gate.analyze(run)
    if gate.gate(found):
        raise RuntimeError("the gate's run is void: " + "; ".join(gate.gate(found)))
    s["gate"] = gate.headline(found)
    return s


def run(a):
    out = os.path.abspath(a.out)
    server = os.path.join(out, "server")
    os.makedirs(out, exist_ok=True)
    shutil.rmtree(server, ignore_errors=True)
    os.environ.update(LIVE_SERVER=server, LIVE_BOTS_PORT=str(BOTS_PORT))
    if os.cpu_count() >= 4:      # the server and its load on cores of their own
        os.environ.setdefault("LIVE_SERVER_CPUS", "0-1")
        os.environ.setdefault("LIVE_GM_CPUS", "2-3")
        os.sched_setaffinity(0, range(2, os.cpu_count()))
    live = [sys.executable, os.path.join(LIVE, "server.py")]
    source = ["--installer", a.installer] if a.installer else ["--install-from", a.install_from]
    subprocess.run(live + ["prepare", "--jar", a.jar, "--mc-port", str(MC_PORT), "--bridge-port", str(MC_PORT + 25), *source], check=True)
    with open(os.path.join(server, "user_jvm_args.txt"), "a") as f:
        f.write("-XX:+UnlockDiagnosticVMOptions\n-XX:+DebugNonSafepoints\n-XX:FlightRecorderOptions=stackdepth=256\n")
    with open(os.path.join(server, "config", "almighty-common.toml"), "a") as f:
        f.write("[bots]\n\tmax = 40\n")
    bots = None
    result = {"jar": os.path.basename(a.jar), "seconds": a.seconds, "scenes": {}}
    try:
        subprocess.run(live + ["start"], check=True)
        import scenes
        bots = subprocess.Popen(["node", os.path.join(LIVE, "bots.js")], stdout=open(os.path.join(out, "bots.out"), "w"), stderr=subprocess.STDOUT,
                                env=dict(os.environ, MC_PORT=str(MC_PORT), BOTS_PORT=str(BOTS_PORT)))
        p = Rig(server, out)
        wait_bots(p)
        p.rpc.call("command", {"commands": ["gamerule doDaylightCycle false", "gamerule doWeatherCycle false", "gamerule doMobSpawning false",
                                            "time set day", "weather clear"]})
        for name in a.scenes.split(","):
            print(f"{name} ...", flush=True)
            if name == "minds":
                result["scenes"][name] = minds(p)
            else:
                prepare, load = scenes.SCENES[name]
                prepare(p)
                load(p, time.time() + WARMUP)
                before = p.working()
                result["scenes"][name] = p.record(name, lambda: load(p, time.time() + a.seconds))
                if p.working() != before:
                    raise RuntimeError(f"{name} is void: rules, scripts and programs {before} at its start, {p.working()} at its end")
            save(out, result)
            p.clear()
            result["scenes"][name]["heap_mb"] = p.heap_mb()
            save(out, result)
    finally:
        if bots:
            bots.terminate()
        subprocess.run(live + ["stop"], check=True)
    table(argparse.Namespace(runs=[out]))


def save(out, result):
    with open(os.path.join(out, "result.json"), "w") as f:
        json.dump(result, f, indent=1)


def wait_bots(p):
    for _ in range(60):
        try:
            return p.bots.online()
        except OSError:
            time.sleep(0.5)
    raise RuntimeError("bots.js did not listen")


# ---- reading --------------------------------------------------------------------------------------------------------

def load(run_dir):
    return json.load(open(os.path.join(run_dir, "result.json")))


def cells(values, form):
    """The value, or both and the change between them."""
    out = " -> ".join(form.format(v) for v in values)
    if len(values) == 2 and values[0]:
        out += f" ({(values[1] - values[0]) / values[0] * 100:+.0f} %)"
    return out


def table(a):
    results = [load(r) for r in a.runs]
    if len({(r["seconds"], tuple(r["scenes"])) for r in results}) > 1:
        print("NOT TO BE COMPARED: the runs played other scenes or for another time, so the JVM was warm to another degree.\n")
    runs = [r["scenes"] for r in results]
    names = [n for n in SCENE_NAMES if all(n in r for r in runs)]
    print("| Scene | Tick, ms | Almighty, ms per tick | Almighty KB per tick | Other threads, ms per tick | By package, ms per tick |")
    print("|---|---|---|---|---|---|")
    for n in names:
        s = [r[n] for r in runs]
        packages = sorted(set().union(*(x["ms"] for x in s)), key=lambda k: -max(x["ms"].get(k, 0) for x in s))
        print(f"| {n} | {cells([x['mspt'] for x in s], '{:.2f}')} | {cells([sum(x['ms'].values()) for x in s], '{:.3f}')} "
              f"| {cells([sum(x['kb'].values()) for x in s], '{:.1f}')} | {cells([sum(x['others_ms'].values()) for x in s], '{:.3f}')} | "
              + ", ".join(f"{k} {cells([x['ms'].get(k, 0) for x in s], '{:.3f}')}" for k in packages[:6]) + " |")
    print("\nHeap in use after each scene, MB: " + ", ".join(f"{n} {cells([r[n]['heap_mb'] for r in runs], '{:.0f}')}" for n in names if all("heap_mb" in r[n] for r in runs)))
    print("\n| Call | Scene | n | p50, ms | p95, ms | Answer, characters |\n|---|---|---|---|---|---|")
    for n in names:
        for label in runs[0][n]["calls"]:
            c = [r[n]["calls"].get(label) for r in runs]
            if None not in c:
                print(f"| {label} | {n} | {' -> '.join(str(x['n']) for x in c)} | {cells([x['p50'] for x in c], '{:.1f}')} | {cells([x['p95'] for x in c], '{:.1f}')} | "
                      + (cells([x["chars"] for x in c], "{:.0f}") if c[0]["chars"] is not None else "") + " |")
    if "minds" in names:
        g = [r["minds"]["gate"] for r in runs]
        print("\nFirst answer with 50 players and stub minds (2 s of it the stub's), s: "
              + ", ".join(f"{k[6:]} {cells([x[k] for x in g], '{:.2f}')}" for k in ("first_p50", "first_p90", "first_p95")))


def hot(a):
    for n, s in load(a.run)["scenes"].items():
        if a.scene in (None, n):
            for kind, unit in (("hot_ms", "ms"), ("hot_kb", "KB")):
                print(f"\n{n}, {unit} per tick on the server thread, by the innermost Almighty line")
                for k, v in list(s[kind].items())[:15]:
                    print(f"  {v:9.4f}  {k}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--jar", required=True)
    r.add_argument("--out", required=True)
    src = r.add_mutually_exclusive_group(required=True)
    src.add_argument("--installer")
    src.add_argument("--install-from")
    r.add_argument("--scenes", default=",".join(SCENE_NAMES))
    r.add_argument("--seconds", type=int, default=60, choices=range(10, 76), metavar="10..75",
                   help="a scene's recorded time; the bots' programs last for two minutes")
    t = sub.add_parser("table")
    t.add_argument("runs", nargs="+")
    h = sub.add_parser("hot")
    h.add_argument("run")
    h.add_argument("scene", nargs="?")
    a = ap.parse_args()
    {"run": run, "table": table, "hot": hot}[a.cmd](a)


if __name__ == "__main__":
    main()
