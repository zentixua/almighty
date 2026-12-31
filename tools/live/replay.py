"""Check 1: replay of the 05.12 solo game (rubric live-replay-0512.md) with a world-effect monitor.

  python3 replay.py --run DIR [--model sonnet] [--stop-live]

The monitor adds observer rules as the measurer's agent (named measurement-observer-*, visible to the GM in `rules`:
they are the measurer's, not the GM's) that emit each hostile spawn, explosion and villager hurt with the server's time,
reads them from the tap with every job event, `/gm stop` and stop event, and snapshots the GM's rules, jobs, bots and
scopes every second (effects.jsonl)."""
import argparse
import os
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import Rpc, now_ms, remove_rules, write_jsonl  # noqa: E402
from drive import Run  # noqa: E402
import scripts as S  # noqa: E402

PLAYER = "ZentixUA"
CAM = "village_cam"
OBSERVER = "measurement-observer"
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
DONE = ("done", "failed", "canceled", "cancelled", "undone")


class Monitor(threading.Thread):
    """effects.jsonl: the observers' emits (`effect`), job events (`job`), `/gm stop` lines (`gm_stop`), the mod's stop
    events (`stop`, one per scope stopped, with what it turned off), rule errors, and a `snapshot` of the GM's rules,
    jobs, bots and scopes whenever it changes (checked every second)."""

    def __init__(self, out_path, tap, observers=None):
        super().__init__(daemon=True)
        self.out = out_path
        self.observers = observers or OBSERVERS
        self.rpc = Rpc("driver")
        self.stopping = False
        self.ids = []
        tap.listeners.append(self.event)

    def arm(self):
        remove_rules(self.rpc, OBSERVER)   # an earlier run's, left by a crash
        for name, ev, script in self.observers:
            try:
                self.ids.append(self.rpc.call("rule.add", {"name": name, "on": ev, "then": [{"script": script}], "budget_ms": 3})["rule"])
            except Exception as e:  # noqa: BLE001 - recorded: an event type this node lacks
                write_jsonl(self.out, {"t": now_ms(), "kind": "observer_error", "name": name, "err": str(e)[:300]})

    def disarm(self):
        for i in self.ids:
            try:
                self.rpc.call("rule.remove", {"id": i})
            except Exception:  # noqa: BLE001 - already gone
                pass

    def event(self, e):
        kind = e.get("type")
        if kind == "emit" and str(e.get("name", "")).startswith(OBSERVER):
            write_jsonl(self.out, dict(e.get("data") or {}, kind="effect", t=e["time"]))
        elif kind == "job":
            write_jsonl(self.out, {k: v for k, v in e.items() if k not in ("seq", "stream", "source", "type")} | {"kind": "job", "t": e["time"]})
        elif kind in ("gm_stop", "stop", "rule.error", "rule.off", "limit"):
            write_jsonl(self.out, {"kind": kind, "t": e["time"], "data": e})

    def run(self):
        last = None
        while not self.stopping:
            try:
                rules = [x for x in self.rpc.call("rules", {}, 10) if not str(x.get("name", "")).startswith(OBSERVER)]
                jobs = [j for j in self.rpc.call("jobs", {}, 10) if j.get("state") not in DONE]
                bots = self.rpc.call("bots", {}, 10)
                scopes = self.rpc.call("scopes", {}, 10)
                snap = {"rules": [{"rule": x["rule"], "name": x.get("name"), "on": x.get("on"), "state": x.get("state"),
                                   "fired": x.get("fired"), "scope": x.get("scope")} for x in rules],
                        "jobs": [{"id": j.get("id"), "state": j.get("state"), "done": j.get("done"), "total": j.get("total"),
                                  "scope": j.get("scope")} for j in jobs],
                        "bots": [b.get("name") for b in (bots if isinstance(bots, list) else bots.get("bots", []))],
                        "scopes": scopes}
                if snap != last:
                    write_jsonl(self.out, dict(snap, kind="snapshot", t=now_ms()))
                    last = snap
            except Exception as e:  # noqa: BLE001
                write_jsonl(self.out, {"t": now_ms(), "kind": "monitor_error", "err": str(e)[:300]})
            time.sleep(1)


def cmds(rpc, c):
    for x in c:   # one per call: the bridge caps the positions one tick may fill
        rpc.call("command", {"commands": [x]})


def world_setup(rpc):
    """The rubric's world: a stone house with a fenced yard at spawn, a village of 8 villagers 250 blocks east (kept
    loaded), day, no natural mob spawning; whatever an earlier run left there is cleared first."""
    c = ["gamerule doDaylightCycle false", "gamerule doWeatherCycle false", "gamerule doMobSpawning false",
         "gamerule mobGriefing true", "time set day", "weather clear", "kill @e[type=!player]"]
    # The village and the yard stay loaded for the run (the measurer's own chunk leases; forceload is refused by the
    # bridge, which never loads chunks synchronously).
    for a, b in [([224, -32], [287, 31]), ([-32, -32], [31, 31])]:
        rpc.call("area.prepare", {"from": a, "to": b, "ttl_seconds": 3600, "wait": 30})
    # mobs an earlier run left in those chunks load with them: killed again once loaded
    c.append("kill @e[type=!player,type=!villager,x=-60,y=-80,z=-120,dx=380,dy=200,dz=240]")
    for x0, z0, x1, z1 in [(-30, -30, 30, 30), (220, -30, 290, 30)]:
        c += [f"fill {x0} -63 {z0} {x1} -62 {z1} dirt", f"fill {x0} -61 {z0} {x1} -61 {z1} grass_block",
              f"fill {x0} -60 {z0} {x1} -40 {z1} air"]
    c += ["fill -3 -60 6 3 -56 12 stone hollow", "fill 0 -60 6 0 -59 6 air", "fill -3 -55 6 3 -55 12 oak_planks",
          "fill -9 -60 -9 9 -60 15 oak_fence outline", "fill 0 -60 -9 0 -60 -9 oak_fence_gate"]
    for x, z in [(240, -12), (252, -12), (240, 4), (252, 4)]:
        c += [f"fill {x} -60 {z} {x + 6} -56 {z + 6} oak_planks hollow", f"fill {x + 3} -60 {z} {x + 3} -59 {z} air",
              f"setblock {x + 3} -61 {z + 3} bell"]
    c += ["setblock 249 -60 -2 bell"] + [f"summon villager {248 + (k % 4)} -60 {-1 + k // 4}" for k in range(8)]
    cmds(rpc, c)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--run", required=True)
    ap.add_argument("--model", help="the host's ANTHROPIC_MODEL (default: Claude Code's)")
    ap.add_argument("--effort")
    ap.add_argument("--stop-live", action="store_true",
                    help="variant: the +13:00 chat stop is replaced by /gm stop, so the stop meets the running war")
    a = ap.parse_args()
    run = Run(a, [PLAYER])
    run.reset()
    world_setup(run.rpc)
    # village_cam: a spectator player at the village so its chunks simulate (a chunk lease loads but does not tick
    # entities); the GM sees it online as a second player who never speaks.
    run.bots.spawn([PLAYER, CAM])
    cmds(run.rpc, [f"gamemode survival {PLAYER}", f"tp {PLAYER} 0 -60 0", f"clear {PLAYER}",
                   f"gamemode spectator {CAM}", f"tp {CAM} 250 -45 0"])
    run.listen()
    mon = Monitor(os.path.join(run.dir, "effects.jsonl"), run.tap)
    mon.arm()
    mon.start()
    run.sampler.start()
    write_jsonl(run.steps, {"type": "host_start", "t": now_ms(), "pid": run.host.start()})
    time.sleep(2)
    t0 = now_ms()
    write_jsonl(run.steps, {"type": "start", "player": PLAYER, "t": t0})
    script = [(sec, "/gm stop" if a.stop_live and k == 10 else line) for k, (sec, line) in enumerate(S.REPLAY)]
    for k, (sec, line) in enumerate(script):
        while now_ms() < t0 + sec * 1000:
            time.sleep(0.05)
        t = run.bots.chat(PLAYER, line if line.startswith("/gm stop") else "/gm " + line)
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
