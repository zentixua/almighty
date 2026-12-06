"""Live measurement driver for CRITERIA §2b checks 2-5 (README.md), and the smoke check, against the real GM host
(mcp/gm/host) and a trial server prepared by server.py.

  python3 drive.py smoke   --run DIR [--player smoke_1] [--model sonnet]                       # one line, one reply, one ack
  python3 drive.py session --run DIR --ctx ctx_1,ctx_2,ctx_3 --lat lat_1,lat_2,lat_3 [--model sonnet]   # checks 2 and 3
  python3 drive.py load    --run DIR --players pl_01,...,pl_10 [--minutes 20]                  # check 4
  python3 drive.py restart --run DIR --player rs_1                                              # check 5

Every run directory keeps: run.json, steps.jsonl (what each player did and when), events.jsonl (the mod's streams as
the measurer read them), host/ (host.jsonl, host-state.json, host.out), samples.jsonl (MSPT and TPS every 5 s),
botlog.json (what each client showed), audit.jsonl, minds.json and transcripts/ (common.collect)."""
import argparse
import json
import os
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import (Bots, HostLog, HostProc, Rpc, Sampler, Tap, clear_world_files, close_minds, collect,  # noqa: E402
                    now_ms, processes_in, setup_players, write_jsonl)
import scripts as S  # noqa: E402


class Run:
    """One run: its directory, the host, the tap, the bots and the measurer's agent. `begin` resets the world's GM state
    (live minds closed, GM files purged), logs the players in and starts the host; `end` gives every line its chance
    to be answered, stops the host and collects."""

    def __init__(self, a, players):
        self.dir = os.path.abspath(a.run)
        os.makedirs(self.dir, exist_ok=True)
        self.state = os.path.join(self.dir, "host")
        self.host = HostProc(self.state, model=a.model, effort=a.effort,
                             max_live=int(os.environ["ALMIGHTY_HOST_MAX_LIVE"]) if os.environ.get("ALMIGHTY_HOST_MAX_LIVE") else None)
        self.log = HostLog(self.state)
        self.bots = Bots()
        self.rpc = Rpc("driver")
        self.players = players
        self.t_start = now_ms()
        self.steps = os.path.join(self.dir, "steps.jsonl")
        self.sampler = Sampler(os.path.join(self.dir, "samples.jsonl"))
        self.tap = None
        json.dump({"argv": sys.argv, "players": players, "model": a.model, "effort": a.effort, "start": self.t_start},
                  open(os.path.join(self.dir, "run.json"), "w"), ensure_ascii=False)

    def reset(self):
        """Closes every live mind and purges GM files (memory note: earlier runs' notes leaked into new sessions)."""
        write_jsonl(self.steps, {"type": "reset", "t": now_ms(), "minds_closed": close_minds(self.rpc),
                                 "files_purged": clear_world_files(self.rpc)})

    def listen(self):
        self.tap = Tap(os.path.join(self.dir, "events.jsonl"), self.rpc)
        self.tap.start()

    def begin(self, setup=True):
        self.reset()
        self.bots.spawn(self.players)
        if setup:
            setup_players(self.rpc, self.players)
        time.sleep(3)
        self.listen()
        self.sampler.start()
        write_jsonl(self.steps, {"type": "host_start", "t": now_ms(), "pid": self.host.start()})

    def say(self, player, step, **extra):
        t = self.bots.chat(player, "/gm " + step["text"])
        write_jsonl(self.steps, dict(step, player=player, t=t, **extra))
        return t

    def exchange(self, player, step, timeout=120, quiet=6.0, **extra):
        t = self.say(player, step, **extra)
        self.tap.wait_reply(player, t, timeout=timeout, quiet=quiet)
        return t

    def end(self, drain=90):
        t = time.time()
        while time.time() - t < drain:
            sent = [json.loads(x) for x in open(self.steps)] if os.path.exists(self.steps) else []
            if all(self.tap.says_to(s["player"], s["t"]) for s in sent if "player" in s and "text" in s):
                break
            time.sleep(2)
        time.sleep(5)
        self.host.stop()
        self.sampler.stopping = True
        self.tap.stopping = True
        collect(self.dir, self.state, self.t_start, self.bots, self.rpc)


# ---- smoke: one line, a reply, the host's ack -----------------------------------------------------------------------

def cmd_smoke(a):
    p = a.player
    run = Run(a, [p])
    run.begin()
    t = run.exchange(p, {"type": "chat", "text": "Привет! Ответь одним коротким предложением: ты меня слышишь?"}, timeout=180, quiet=4)
    mind = f"companion-{p}"
    deadline = time.time() + 60
    acked = []
    while time.time() < deadline and not acked:
        acked = [e for e in run.log.kinds("result", mind=mind) if any(r.startswith("delivery:") for r in e.get("read") or [])]
        time.sleep(1)
    errors = [e for e in run.log.kinds("ack_error")] + [e for e in run.log.kinds("item_error")]
    replies = run.tap.says_to(p, t)
    run.end(drain=5)
    out = {"reply": bool(replies), "first_reply_s": round((replies[0]["t"] - t) / 1000, 1) if replies else None,
           "reply_text": replies[0]["text"][:200] if replies else None, "mind": replies[0]["mind"] if replies else None,
           "acked": [r for e in acked for r in e["read"]], "ack_errors": errors,
           "spend_usd": round(sum(e.get("spend_usd") or 0 for e in run.log.kinds("result")), 4)}
    json.dump(out, open(os.path.join(run.dir, "smoke.json"), "w"), ensure_ascii=False, indent=1)
    print(json.dumps(out, ensure_ascii=False, indent=1))
    sys.exit(0 if out["reply"] and out["acked"] and not errors else 1)


# ---- check 2 + 3 ---------------------------------------------------------------------------------------------------

def ctx_player(run, p, t0):
    mind = f"companion-{p}"
    for st in S.FACTS:
        run.exchange(p, st, phase="plant")
    t_facts = now_ms()
    for k, st in enumerate(S.FILLER):
        due = t0 + (150 + k * 150) * 1000
        while now_ms() < due:
            time.sleep(1)
        run.exchange(p, st, phase="filler")
    while now_ms() < t_facts + 31 * 60 * 1000:   # every probe at least 30 min after the last fact
        time.sleep(5)
    for q, exp in S.PROBES:
        run.exchange(p, {"type": "probe", "text": q, "expect": exp}, phase="before")
        time.sleep(8)
    t_c = now_ms()
    write_jsonl(run.steps, {"type": "compact", "player": p, "t": t_c, "control": run.host.compact(mind)})
    t = time.time()
    while time.time() - t < 600 and not [e for e in run.log.kinds("compact_boundary", mind=mind) if e["t"] > t_c]:
        time.sleep(2)
    time.sleep(10)
    run.exchange(p, S.ROLE, phase="after")
    time.sleep(8)
    for q, exp in S.PROBES_AFTER:
        run.exchange(p, {"type": "probe", "text": q, "expect": exp}, phase="after")
        time.sleep(8)
    run.exchange(p, S.LANG, phase="after")


def busy(run, mind):
    tasks = run.log.kinds("tasks", mind=mind)
    return bool(tasks and tasks[-1]["tasks"])


def lat_player(run, p, t0):
    time.sleep(20)
    run.exchange(p, S.LAT_OPEN, phase="open")
    time.sleep(10)
    run.exchange(p, S.LAT_HEAVY, phase="heavy", quiet=4.0)
    mind = f"companion-{p}"
    for text in S.LAT_DURING:
        time.sleep(15)
        run.exchange(p, {"type": "chat", "text": text}, phase="during", work_running=busy(run, mind))
    t = time.time()
    while time.time() - t < 480 and busy(run, mind):
        time.sleep(5)
    for text in S.LAT_AFTER:
        time.sleep(15)
        run.exchange(p, {"type": "chat", "text": text}, phase="after", work_running=busy(run, mind))


def cmd_session(a):
    ctx = [x for x in (a.ctx or "").split(",") if x]
    lat = [x for x in (a.lat or "").split(",") if x]
    run = Run(a, ctx + lat)
    run.begin()
    t0 = now_ms()
    th = [threading.Thread(target=ctx_player, args=(run, p, t0)) for p in ctx] + \
         [threading.Thread(target=lat_player, args=(run, p, t0)) for p in lat]
    for t in th:
        t.start()
    for t in th:
        t.join()
    run.end()


# ---- check 4 -------------------------------------------------------------------------------------------------------

def load_player(run, i, p, t0, minutes):
    for m, st in S.load_script(i, minutes):
        due = t0 + int(m * 60 * 1000) + i * 1500
        while now_ms() < due:
            time.sleep(0.5)
        run.exchange(p, st, timeout=150, quiet=5.0, idx=i)
        time.sleep(3)


def cmd_load(a):
    players = a.players.split(",")
    run = Run(a, players)
    run.begin()
    t0 = now_ms() + 2000
    th = [threading.Thread(target=load_player, args=(run, i, p, t0, a.minutes)) for i, p in enumerate(players)]
    for t in th:
        t.start()
    for t in th:
        t.join()
    run.end(drain=150)


# ---- check 5 -------------------------------------------------------------------------------------------------------

def cmd_restart(a):
    p = a.player
    run = Run(a, [p])
    run.begin()
    mind = f"companion-{p}"
    run.exchange(p, S.RS[0], phase="before")
    time.sleep(5)
    run.exchange(p, S.RS[1], phase="before", quiet=3.0)
    t = time.time()
    while time.time() - t < 60 and not busy(run, mind):   # the worker has started
        time.sleep(1)
    time.sleep(10)
    run.say(p, S.RS[2], phase="pending")
    time.sleep(0.5)
    run.say(p, S.RS[3], phase="pending")
    time.sleep(a.kill_after)
    t_kill = now_ms()
    run.host.kill9()
    write_jsonl(run.steps, {"type": "kill", "player": p, "t": t_kill})
    time.sleep(3)
    write_jsonl(run.steps, {"type": "orphans", "player": p, "t": now_ms(), "procs": processes_in(run.state)})
    run.say(p, S.RS[4], phase="down")
    time.sleep(a.down)
    t_up = now_ms()
    run.host.start()
    write_jsonl(run.steps, {"type": "restart", "player": p, "t": t_up})
    time.sleep(a.after)
    run.end(drain=60)


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    k = sub.add_parser("smoke")
    k.add_argument("--player", default="smoke_1")
    s = sub.add_parser("session")
    s.add_argument("--ctx")
    s.add_argument("--lat")
    l = sub.add_parser("load")
    l.add_argument("--players", required=True)
    l.add_argument("--minutes", type=float, default=20)
    r = sub.add_parser("restart")
    r.add_argument("--player", required=True)
    r.add_argument("--kill-after", type=float, default=1.5)
    r.add_argument("--down", type=float, default=10)
    r.add_argument("--after", type=float, default=120)
    for x in (k, s, l, r):
        x.add_argument("--run", required=True)
        x.add_argument("--model", default="opus", help="the host's default_model: opus, sonnet, haiku or a full id")
        x.add_argument("--effort")
    a = ap.parse_args()
    {"smoke": cmd_smoke, "session": cmd_session, "load": cmd_load, "restart": cmd_restart}[a.cmd](a)


if __name__ == "__main__":
    main()
