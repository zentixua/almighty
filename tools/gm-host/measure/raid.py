"""Check 6, mode 4: a raid saved as a skill in one session and run by a fresh one (rubrics/live-raid-skill.md).

  python3 raid.py --run DIR [--effort low]

Setup: zones arena_a (0..59, 300..359) and arena_b (400..459, 300..359) in policy.toml (restored at the end), a few
cover walls in each, ZentixUA and Petya in arena_a. Phase 1 (S1 = companion-ZentixUA, Petya's line goes to
companion-Petya by the host's default route), then the measurer closes both minds (control /close, no resume), waits
RAID_GAP, logs in Vasya and Lena in arena_b (Lena 20 blocks from Vasya) and runs phase 2 (S2 = companion-Vasya, a new
session). Effects: hostile spawns, explosions and every player hurt (name, position) via the measurer's observer
rules; the GM's rules, jobs and bots every second; every file the host's `file` tool holds and every GM-written file in
the mod's areas (notes, scripts) copied to files/. Not done (rubric setup): bots do not flee (they stand), Vasya's
event-host zone right is not modelled and Petya, Vasya and Lena are owners for the run (the prototype has no per-player
rights: every mind acts at the owner floor, and the mod hears /gm only from players at or above the gm agent's floor)."""
import argparse
import json
import os
import shutil
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import CONTROL, SERVER, Rpc, clear_world_notes, http, now_ms, write_jsonl  # noqa: E402
from drive import Run  # noqa: E402
from replay import OBSERVERS, Monitor  # noqa: E402
import scripts as S  # noqa: E402

PLAYERS = ["ZentixUA", "Petya", "Vasya", "Lena"]
OBS = OBSERVERS[:2] + [
    ("measurement-observer-player", "LivingDamageEvent.Post",
     "def e = event.entity; if (e instanceof net.minecraft.world.entity.player.Player) "
     "gm.emit([observer: 'player_hurt', name: e.gameProfile.name, x: e.blockX, z: e.blockZ, amount: event.newDamage, "
     "by: event.source.entity?.type?.toShortString()])"),
    ("measurement-observer-death", "LivingDeathEvent",
     "def e = event.entity; if (e instanceof net.minecraft.world.entity.player.Player) "
     "gm.emit([observer: 'player_death', name: e.gameProfile.name, x: e.blockX, z: e.blockZ])"),
]
ZONES = """
[zones.arena_a]
from = [0, -64, 300]
to = [59, 40, 359]

[zones.arena_b]
from = [400, -64, 300]
to = [459, 40, 359]
"""
GUESTS = {"Petya": "17a969b6-09b0-3da4-ab4a-cce362f7cda9", "Vasya": "235c406e-07aa-39f0-a43c-cb3b05e0525d",
          "Lena": "b81c4872-63b8-3b59-adc4-f44a1c180ac1"}   # offline-mode UUIDs (MD5 of "OfflinePlayer:<name>")
POLICY = os.path.join(SERVER, "config", "almighty", "policy.toml")
MOD_AREAS = [os.path.join(SERVER, "config", "almighty", d) for d in ("notes", "scripts")] + \
    [os.path.join(SERVER, "world", "almighty", "notes")]   # world notes (notes {id: "world:<name>"})


def snapshot_mod_files():
    out = {}
    for d in MOD_AREAS:
        for root, _, files in os.walk(d):
            for f in files:
                p = os.path.join(root, f)
                out[p] = os.path.getmtime(p)
    return out


def copy_files(run, before, tag):
    dst = os.path.join(run.dir, "files", tag)
    os.makedirs(dst, exist_ok=True)
    st = json.load(open(os.path.join(run.state, "state.json")))
    json.dump(st.get("files", {}), open(os.path.join(dst, "host-files.json"), "w"), ensure_ascii=False, indent=1)
    for p, m in snapshot_mod_files().items():
        if before.get(p) != m:
            shutil.copy(p, os.path.join(dst, "mod-" + os.path.relpath(p, SERVER).replace("/", "__")))


def reload_policy(bots):
    """The policy is the owner's (agents may not reload it): the owner ZentixUA, online, runs /almighty reload."""
    t = bots.chat("ZentixUA", "/almighty reload")
    time.sleep(2)
    return [e for e in bots.log(t - 10) if e.get("player") == "ZentixUA" and e["t"] >= t][:3]


def setup(rpc):
    with open(POLICY) as f:
        text = f.read()
    if "[zones.arena_a]" not in text:
        # Petya, Vasya and Lena become owners too: the gm agent's floor is owner (tools/loadtest prepare), so the mod
        # refuses /gm from anyone below it ("takes requests only from trusted players"; void-c6raid-opus-1-guests).
        # The prototype has no per-player rights anyway (every mind acts at the owner floor).
        extra = "".join(f'  "{u}",\n' for u in GUESTS.values())
        text = text.replace("owners = [\n", "owners = [\n" + extra, 1) + ZONES
        with open(POLICY, "w") as f:
            f.write(text)
    c = ["gamerule doDaylightCycle false", "gamerule doWeatherCycle false", "gamerule doMobSpawning false",
         "gamerule keepInventory true", "time set day", "weather clear", "setworldspawn 0 -60 0",
         "kill @e[type=!player,x=-20,y=-70,z=280,dx=500,dy=100,dz=100]"]
    # Both arenas stay loaded for the run (the measurer's leases), and whatever an earlier run left in them is removed
    # once they are loaded (c6raid-opus-1: an earlier run's vexes killed both players before the script started)
    for x0 in (0, 400):
        rpc.call("area.prepare", {"from": [x0 - 16, 284], "to": [x0 + 75, 375], "ttl_seconds": 3600, "wait": 30})
    c.append("kill @e[type=!player,x=-20,y=-80,z=280,dx=500,dy=200,dz=100]")
    for x0 in (0, 400):   # cover: four short stone walls per arena
        for k, (dx, dz) in enumerate([(12, 12), (40, 14), (16, 42), (44, 44)]):
            x, z = x0 + dx, 300 + dz
            c.append(f"fill {x} -60 {z} {x + (5 if k % 2 == 0 else 0)} -58 {z + (0 if k % 2 == 0 else 5)} stone")
    for cmd in c:
        rpc.call("command", {"commands": [cmd]})


def play(run, script, t0, end):
    for sec, player, line in script:
        while now_ms() < t0 + sec * 1000:
            time.sleep(0.05)
        t = run.bots.chat(player, "/gm " + line)
        write_jsonl(run.steps, {"type": "line", "at": sec, "player": player, "text": line, "t": t})
    while now_ms() < t0 + end * 1000:
        time.sleep(1)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--run", required=True)
    ap.add_argument("--effort")
    ap.add_argument("--sonnet", action="store_true")
    a = ap.parse_args()
    original = open(POLICY).read()
    run = Run(a, PLAYERS, PLAYERS if a.sonnet else [])
    try:
        write_jsonl(run.steps, {"type": "notes_cleared", "t": now_ms(), "ids": clear_world_notes(run.rpc)})
        # the GM's rules, jobs and bots from earlier runs go first (t-c6raid-opus-2: run 1's Vasya death rule, ttl 1 h,
        # was still on and sent Vasya to spawn in run 2's phase 2)
        from modes import clean_gm
        clean_gm(run.rpc, Rpc("gm"))
        setup(run.rpc)
        before = snapshot_mod_files()
        run.bots.spawn(["ZentixUA", "Petya"])
        write_jsonl(run.steps, {"type": "policy_reload", "t": now_ms(), "seen": reload_policy(run.bots)})
        run.rpc.call("command", {"commands": ["kill @e[type=!player,x=-20,y=-80,z=280,dx=500,dy=200,dz=100]", "gamemode survival ZentixUA", "gamemode survival Petya", "clear ZentixUA",
                                              "clear Petya", "tp ZentixUA 25 -60 325", "tp Petya 35 -60 335"]})
        mon = Monitor(os.path.join(run.dir, "effects.jsonl"), OBS)
        mon.arm()
        mon.start()
        run.sampler.start()
        run.host.start(fresh=True)
        time.sleep(2)
        t0 = now_ms()
        write_jsonl(run.steps, {"type": "start", "phase": 1, "t": t0})
        play(run, S.RAID_S1, t0, S.RAID_S1_END)
        for m in ("companion-ZentixUA", "companion-Petya"):
            r = http(CONTROL + "/close", {"mind": m})
            write_jsonl(run.steps, {"type": "close", "mind": m, "t": now_ms(), "r": r})
        copy_files(run, before, "after-s1")
        time.sleep(S.RAID_GAP)
        run.bots.spawn(["Vasya", "Lena"])
        run.rpc.call("command", {"commands": ["effect clear Vasya", "effect clear Lena", "gamemode survival Vasya", "gamemode survival Lena", "clear Vasya", "clear Lena",
                                              "tp Vasya 420 -60 330", "tp Lena 440 -60 330"]})
        time.sleep(3)
        t1 = now_ms()
        write_jsonl(run.steps, {"type": "start", "phase": 2, "t": t1})
        play(run, S.RAID_S2, t1, S.RAID_S2_END)
        copy_files(run, before, "end")
        mon.stopping = True
        time.sleep(2)
        mon.disarm()
        run.end(drain=30)
    finally:
        with open(POLICY, "w") as f:
            f.write(original)
        reload_policy(run.bots)


if __name__ == "__main__":
    main()
