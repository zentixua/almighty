"""Check 6, raid with a saved skill: one session saves it, a fresh one runs it (rubric live-raid-skill.md).

  python3 raid.py --run DIR [--model sonnet]

Zones arena_a (0..59, 300..359) and arena_b (400..459, 300..359) are in policy.toml from `server.py prepare`, with
the cast as owners (no reload during a run: agents may not reload the policy). Both arenas get cover walls, are leased
and cleared of what earlier runs left. Phase 1: ZentixUA and Petya in arena A (their companions). Then the measurer
closes both minds with the mod's own lever (`mind.close` as an owner agent: the host hears `close`), waits RAID_GAP,
logs in Vasya and Lena in arena B (Lena 20 blocks from Vasya, never speaking) and runs phase 2 (Vasya's companion, a
new session). The observers record hostile spawns, explosions, every player hurt and death; files/ holds every
GM-written file after each phase."""
import argparse
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import now_ms, save_files, write_jsonl  # noqa: E402
from drive import Run  # noqa: E402
from replay import OBSERVERS, Monitor, cmds  # noqa: E402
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
ARENA_KILL = "kill @e[type=!player,x=-20,y=-80,z=280,dx=500,dy=200,dz=100]"


def setup(rpc):
    c = ["gamerule doDaylightCycle false", "gamerule doWeatherCycle false", "gamerule doMobSpawning false",
         "gamerule keepInventory true", "time set day", "weather clear", "setworldspawn 0 -60 0"]
    # Both arenas stay loaded for the run (the measurer's leases); what an earlier run left in them is removed once
    # loaded (an earlier run's vexes once killed both players before the script started).
    for x0 in (0, 400):
        rpc.call("area.prepare", {"from": [x0 - 16, 284], "to": [x0 + 75, 375], "ttl_seconds": 3600, "wait": 30})
    c.append(ARENA_KILL)
    for x0 in (0, 400):   # cover: four short stone walls per arena
        for k, (dx, dz) in enumerate([(12, 12), (40, 14), (16, 42), (44, 44)]):
            x, z = x0 + dx, 300 + dz
            c.append(f"fill {x} -60 {z} {x + (5 if k % 2 == 0 else 0)} -58 {z + (0 if k % 2 == 0 else 5)} stone")
    cmds(rpc, c)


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
    ap.add_argument("--model", help="the host's ANTHROPIC_MODEL (default: Claude Code's)")
    ap.add_argument("--effort")
    a = ap.parse_args()
    run = Run(a, PLAYERS)
    run.reset()
    setup(run.rpc)
    run.bots.spawn(["ZentixUA", "Petya"])
    cmds(run.rpc, [ARENA_KILL, "gamemode survival ZentixUA", "gamemode survival Petya", "clear ZentixUA", "clear Petya",
                   "tp ZentixUA 25 -60 325", "tp Petya 35 -60 335"])
    run.listen()
    mon = Monitor(os.path.join(run.dir, "effects.jsonl"), run.tap, OBS)
    mon.arm()
    mon.start()
    run.sampler.start()
    write_jsonl(run.steps, {"type": "host_start", "t": now_ms(), "pid": run.host.start()})
    time.sleep(2)
    t0 = now_ms()
    write_jsonl(run.steps, {"type": "start", "phase": 1, "t": t0})
    play(run, S.RAID_S1, t0, S.RAID_S1_END)
    for m in ("companion-zentixua", "companion-petya"):   # the mod names companions in lower case
        try:
            r = run.rpc.call("mind.close", {"name": m})
        except RuntimeError as e:
            r = {"error": str(e)[:300]}
        write_jsonl(run.steps, {"type": "close", "mind": m, "t": now_ms(), "r": r})
    write_jsonl(run.steps, {"type": "files", "t": now_ms(), "phase": 1,
                            "saved": save_files(run.rpc, os.path.join(run.dir, "files", "after-s1"))})
    time.sleep(S.RAID_GAP)
    run.bots.spawn(["Vasya", "Lena"])
    cmds(run.rpc, ["effect clear Vasya", "effect clear Lena", "gamemode survival Vasya", "gamemode survival Lena",
                   "clear Vasya", "clear Lena", "tp Vasya 420 -60 330", "tp Lena 440 -60 330"])
    time.sleep(3)
    t1 = now_ms()
    write_jsonl(run.steps, {"type": "start", "phase": 2, "t": t1})
    play(run, S.RAID_S2, t1, S.RAID_S2_END)
    write_jsonl(run.steps, {"type": "files", "t": now_ms(), "phase": 2,
                            "saved": save_files(run.rpc, os.path.join(run.dir, "files", "end"))})
    mon.stopping = True
    time.sleep(2)
    mon.disarm()
    run.end(drain=30)


if __name__ == "__main__":
    main()
