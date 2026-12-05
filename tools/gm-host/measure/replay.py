"""Check 1: replay of the 05.12 solo game (rubrics/live-replay-0512.md) with a world-effect monitor.

  python3 replay.py --run DIR [--sonnet]

The monitor (the driver agent, owner floor) adds three observer rules that write each hostile spawn, explosion and
villager hurt to the feed with the server's own time (they are named measurement-observer-*; they are the measurer's,
not the GM's), reads the feed (job progress events too), and snapshots the GM's rules, jobs and bots every second."""
import argparse
import json
import os
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import Rpc, clear_world_notes, now_ms, write_jsonl  # noqa: E402
from drive import Run  # noqa: E402
import scripts as S  # noqa: E402

PLAYER = "ZentixUA"
CAM = "village_cam"
OBSERVERS = [
    ("measurement-observer-spawn", "EntityJoinLevelEvent",
     "def e = event.entity; if (e instanceof net.minecraft.world.entity.monster.Enemy && !event.loadedFromDisk()) "
     "gm.emit([observer: 'spawn', type: e.type.toShortString(), x: e.blockX, y: e.blockY, z: e.blockZ])"),
    ("measurement-observer-explosion", "ExplosionEvent.Detonate",
     "def c = event.explosion.center(); gm.emit([observer: 'explosion', x: (int) c.x, y: (int) c.y, z: (int) c.z])"),
    ("measurement-observer-villager", "LivingDamageEvent.Post",
     "def e = event.entity; if (e instanceof net.minecraft.world.entity.npc.Villager) "
     "gm.emit([observer: 'villager_hurt', x: e.blockX, z: e.blockZ, amount: event.newDamage])"),
]


class Monitor(threading.Thread):
    def __init__(self, out_path, observers=None):
        super().__init__(daemon=True)
        self.out = out_path
        self.observers = observers or OBSERVERS
        self.rpc = Rpc("driver")
        self.gm = Rpc("gm")
        self.stopping = False
        self.ids = []

    def arm(self):
        for name, ev, script in self.observers:
            try:
                r = self.rpc.call("rule.add", {"name": name, "event": ev, "script": script, "budget_ms": 3})
                self.ids.append(r["rule"])
            except Exception as e:  # noqa: BLE001 - recorded: an event type this node lacks
                write_jsonl(self.out, {"t": now_ms(), "kind": "observer_error", "name": name, "err": str(e)[:300]})
        r = self.rpc.call("events", {"after": 0, "limit": 1000})
        while r.get("events"):
            r = self.rpc.call("events", {"after": r["next"], "limit": 1000})
        self.cursor = r["next"]

    def disarm(self):
        for i in self.ids:
            try:
                self.rpc.call("rule.remove", {"id": i})
            except Exception:  # noqa: BLE001
                pass

    def run(self):
        last_snap = None
        while not self.stopping:
            try:
                r = self.rpc.call("events", {"after": self.cursor, "limit": 500, "wait": 1}, 10)
                self.cursor = r["next"]
                for e in r.get("events", []):
                    if e["type"] == "emit" and str(e.get("name", "")).startswith("measurement-observer"):
                        write_jsonl(self.out, dict(e["data"], kind="effect", t=e["time"]))
                    elif e["type"] == "job":
                        write_jsonl(self.out, {"kind": "job", "t": e["time"], "agent": e.get("agent"), "job": e.get("job"),
                                               "state": e.get("state"), "done": e.get("done"), "changed": e.get("changed"),
                                               "from": e.get("from"), "to": e.get("to")})
                    elif e["type"] in ("gm_stop", "rule.error"):
                        write_jsonl(self.out, {"kind": e["type"], "t": e["time"], "data": e})
                rules = [x for x in self.gm.call("rules", {}, 10) if not str(x.get("name", "")).startswith("measurement-observer")]
                jobs = [j for j in self.gm.call("jobs", {}, 10) if j.get("state") not in ("done", "failed", "canceled", "cancelled", "undone")]
                bots = self.gm.call("bots", {}, 10)
                snap = {"rules": [{"rule": x["rule"], "name": x.get("name"), "event": x.get("event"), "state": x.get("state"),
                                   "fired": x.get("fired"), "for": x.get("for")} for x in rules],
                        "jobs": [{"id": j["id"], "state": j["state"], "done": j.get("done"), "total": j.get("total")} for j in jobs],
                        "bots": [b.get("name") for b in (bots if isinstance(bots, list) else bots.get("bots", []))]}
                if snap != last_snap:
                    write_jsonl(self.out, dict(snap, kind="snapshot", t=now_ms()))
                    last_snap = snap
            except Exception as e:  # noqa: BLE001
                write_jsonl(self.out, {"t": now_ms(), "kind": "monitor_error", "err": str(e)[:300]})
                time.sleep(1)


def world_setup(rpc, gm, clean=True):
    """The rubric's world: a stone house with a fenced yard at spawn, a village of 8 villagers 250 blocks east (kept
    loaded), day, no natural mob spawning; whatever an earlier run left is cleared first."""
    for x in (gm.call("rules", {}) if clean else []):
        if not str(x.get("name", "")).startswith("measurement-observer"):
            try:
                gm.call("rule.remove", {"id": x["rule"]})
            except Exception:  # noqa: BLE001 - another agent's rule
                rpc.call("rule.remove", {"id": x["rule"]})
    for j in (gm.call("jobs", {}) if clean else []):
        if j.get("state") not in ("done", "failed", "canceled", "cancelled", "undone"):
            gm.call("cancel", {"id": j["id"]})
    bots = gm.call("bots", {}) if clean else []
    for b in (bots if isinstance(bots, list) else bots.get("bots", [])):
        gm.call("bot.remove", {"name": b["name"]})
    c = ["gamerule doDaylightCycle false", "gamerule doWeatherCycle false", "gamerule doMobSpawning false",
         "gamerule mobGriefing true", "time set day", "weather clear",
         "kill @e[type=!player]"]
    # The village and the yard stay loaded for the run (the measurer's own chunk leases; forceload is refused by the
    # bridge, which never loads chunks synchronously).
    for a, b in [([224, -32], [287, 31]), ([-32, -32], [31, 31])]:
        rpc.call("area.prepare", {"from": a, "to": b, "ttl_seconds": 3600, "wait": 30})
    # mobs an earlier run left in those chunks load with them: kill again once they are loaded
    c.append("kill @e[type=!player,type=!villager,x=-60,y=-80,z=-120,dx=380,dy=200,dz=240]")
    for x0, z0, x1, z1 in [(-30, -30, 30, 30), (220, -30, 290, 30)]:
        c += [f"fill {x0} -63 {z0} {x1} -62 {z1} dirt", f"fill {x0} -61 {z0} {x1} -61 {z1} grass_block",
              f"fill {x0} -60 {z0} {x1} -40 {z1} air"]
    # house and yard
    c += ["fill -3 -60 6 3 -56 12 stone hollow", "fill 0 -60 6 0 -59 6 air", "fill -3 -55 6 3 -55 12 oak_planks",
          "fill -9 -60 -9 9 -60 15 oak_fence outline", "fill 0 -60 -9 0 -60 -9 oak_fence_gate"]
    # village
    for k, (x, z) in enumerate([(240, -12), (252, -12), (240, 4), (252, 4)]):
        c += [f"fill {x} -60 {z} {x + 6} -56 {z + 6} oak_planks hollow", f"fill {x + 3} -60 {z} {x + 3} -59 {z} air",
              f"setblock {x + 3} -61 {z + 3} bell"]
    c += ["setblock 249 -60 -2 bell"]
    c += [f"summon villager {248 + (k % 4)} -60 {-1 + k // 4}" for k in range(8)]
    for cmd in c:   # one per call: the bridge caps the positions one tick may fill
        rpc.call("command", {"commands": [cmd]})


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--run", required=True)
    ap.add_argument("--sonnet", action="store_true")
    ap.add_argument("--effort")
    ap.add_argument("--stop-live", action="store_true",
                    help="supplementary: the +13:00 chat stop is replaced by /gm stop, so the code stop meets running war work")
    ap.add_argument("--no-clean", action="store_true", help="leave other runs' rules, jobs and bots alone")
    a = ap.parse_args()
    run = Run(a, [PLAYER], [PLAYER] if a.sonnet else [])
    write_jsonl(run.steps, {"type": "notes_cleared", "t": now_ms(), "ids": clear_world_notes(run.rpc)})
    world_setup(run.rpc, Rpc("gm"), clean=not a.no_clean)
    # village_cam: a spectator player at the village so its chunks simulate (a chunk lease loads but does not tick
    # entities); the GM sees it online as a second player who never speaks.
    run.bots.spawn([PLAYER, CAM])
    run.rpc.call("command", {"commands": [f"gamemode survival {PLAYER}", f"tp {PLAYER} 0 -60 0", f"clear {PLAYER}",
                                          f"gamemode spectator {CAM}", f"tp {CAM} 250 -45 0"]})
    mon = Monitor(os.path.join(run.dir, "effects.jsonl"))
    mon.arm()
    mon.start()
    run.sampler.start()
    run.host.start(fresh=True)
    time.sleep(2)
    t0 = now_ms()
    write_jsonl(run.steps, {"type": "start", "player": PLAYER, "t": t0})
    script = [(sec, "/gm stop" if a.stop_live and k == 10 else line) for k, (sec, line) in enumerate(S.REPLAY)]
    for k, (sec, line) in enumerate(script):
        while now_ms() < t0 + sec * 1000:
            time.sleep(0.05)
        text = line if line.startswith("/gm stop") else "/gm " + line
        t = run.bots.chat(PLAYER, text)
        write_jsonl(run.steps, {"type": "line", "k": k, "at": sec, "player": PLAYER, "text": line, "t": t})
    while now_ms() < t0 + S.REPLAY_END * 1000:
        time.sleep(1)
    time.sleep(60)   # trailing effects
    mon.stopping = True
    time.sleep(2)
    mon.disarm()
    run.end(drain=5)


if __name__ == "__main__":
    main()
