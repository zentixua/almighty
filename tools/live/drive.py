"""Live measurement driver for CRITERIA §2b checks 2-5 (README.md), and the smoke check, against the real GM host
(mcp/gm/host) and a trial server prepared by server.py.

  python3 drive.py smoke   --run DIR [--player smoke_1] [--model sonnet]                       # one line, one reply, one ack
  python3 drive.py session --run DIR --ctx ctx_1,ctx_2,ctx_3 --lat lat_1,lat_2,lat_3 [--model sonnet]   # checks 2 and 3
  python3 drive.py load    --run DIR --players pl_01,...,pl_10 [--minutes 20]                  # check 4
  python3 drive.py restart --run DIR --player rs_1                                              # check 5
  python3 drive.py gate    --run DIR --players 10 [--lines 5] [--stub-ms 2000] [--kill-host-after 40]   # release gate
  python3 drive.py length  --run DIR [--player len_1]                                          # answer length (#677)

Every run directory keeps: run.json, steps.jsonl (what each player did and when), events.jsonl (the mod's streams as
the measurer read them), host/ (host.jsonl, host-state.json, host.out), samples.jsonl (MSPT and TPS every 5 s),
botlog.json (what each client showed), audit.jsonl, minds.json and transcripts/ (common.collect)."""
import argparse
import json
import os
import random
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

    def __init__(self, a, players, stub_ms=0, max_live=None, meta=None):
        self.dir = os.path.abspath(a.run)
        os.makedirs(self.dir, exist_ok=True)
        self.state = os.path.join(self.dir, "host")
        if max_live is None and os.environ.get("ALMIGHTY_HOST_MAX_LIVE"):
            max_live = int(os.environ["ALMIGHTY_HOST_MAX_LIVE"])
        self.host = HostProc(self.state, model=a.model, effort=a.effort, max_live=max_live, stub_ms=stub_ms)
        self.log = HostLog(self.state)
        self.bots = Bots()
        self.rpc = Rpc("driver")
        self.players = players
        self.t_start = now_ms()
        self.steps = os.path.join(self.dir, "steps.jsonl")
        self.sampler = Sampler(os.path.join(self.dir, "samples.jsonl"))
        self.tap = None
        json.dump(dict({"argv": sys.argv, "players": players, "model": a.model, "effort": a.effort, "start": self.t_start},
                       **(meta or {})), open(os.path.join(self.dir, "run.json"), "w"), ensure_ascii=False)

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
    mind = f"companion-{p.lower()}"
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


# ---- answer length (#677): lines whose right answer length differs ---------------------------------------------

def cmd_length(a):
    """scripts.LENGTH in order, each after the last one's answers went quiet; a `work` line also waits for the mind's
    background work to end, so its report is in its window. The words per case: score.py length."""
    p = a.player
    run = Run(a, [p])
    run.begin()
    mind = f"companion-{p.lower()}"
    for st in S.LENGTH:
        t_line = run.exchange(p, st, timeout=180, quiet=8, phase="length")
        if st["type"] == "work":
            # only this line's task sets: an earlier line's empty set would end the wait before its worker starts
            def sets():
                return [e for e in run.log.kinds("tasks", mind=mind) if e["t"] > t_line]
            t = time.time()
            while time.time() - t < 600:
                mine = sets()
                started = any(e["tasks"] for e in mine)
                if started and not mine[-1]["tasks"]:
                    break   # its background work started and has ended
                if not started and time.time() - t > 60:
                    break   # the mind did the work in its own turn: nothing to wait for
                time.sleep(3)
            time.sleep(20)   # the report goes out after the task's notification reaches the mind
        time.sleep(5)
    run.end()
    import score
    out = score.length([run.dir])
    json.dump(out, open(os.path.join(run.dir, "length.json"), "w"), ensure_ascii=False, indent=1)
    print(json.dumps(out, ensure_ascii=False, indent=1))


# ---- check 2 + 3 ---------------------------------------------------------------------------------------------------

def ctx_player(run, p, t0):
    mind = f"companion-{p.lower()}"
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
    mind = f"companion-{p.lower()}"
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
    mind = f"companion-{p.lower()}"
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


# ---- the release load gate (gate.py scores it) ----------------------------------------------------------------------

def gate_player(run, a, p, t0, rnd):
    """One player: the first line within a second of the start (every player at once: the worst case), each next one
    after the answer to the last plus a few seconds of "thinking". A line with no answer in `line_timeout` is left
    (the scorer counts it late or lost) and the player goes on."""
    due = t0 + rnd.uniform(0, 1000)
    for k in range(1, a.lines + 1):
        while now_ms() < due:
            time.sleep(0.05)
        try:
            t = run.say(p, {"type": "line", "text": f"load line {k}", "k": k})
            run.tap.wait_reply(p, t, timeout=a.line_timeout, quiet=0.5)
        except Exception as e:  # noqa: BLE001 - the bot was offline or bots.js did not answer: the line was not typed
            write_jsonl(run.steps, {"type": "not_sent", "player": p, "k": k, "t": now_ms(), "err": str(e)[:200]})
        due = now_ms() + int(rnd.uniform(a.think_min, a.think_max) * 1000)


def kill_host(run, a):
    """SIGKILL of the host mid-run and a start after `down` s: every line must still be answered (VISION: if a worker
    fails, nothing is lost), the restart path of the host and the mod's redelivery under load."""
    time.sleep(a.kill_host_after)
    run.host.kill9()
    write_jsonl(run.steps, {"type": "kill", "t": now_ms()})
    time.sleep(a.down)
    try:
        write_jsonl(run.steps, {"type": "restart", "t": now_ms(), "pid": run.host.start()})
    except Exception as e:  # noqa: BLE001 - recorded: the gate fails a run whose host did not come back
        write_jsonl(run.steps, {"type": "restart_failed", "t": now_ms(), "err": str(e)[:300]})


def cmd_gate(a):
    players = [f"lt_{k:02d}" for k in range(1, a.players + 1)]
    meta = {"gate": {"tag": a.tag or os.path.basename(os.path.normpath(a.run)), "players": a.players, "lines": a.lines,
                     "stub_ms": a.stub_ms, "max_live": a.max_live, "kill_host_after": a.kill_host_after, "seed": a.seed}}
    run = Run(a, players, stub_ms=a.stub_ms, max_live=a.max_live, meta=meta)
    try:
        run.begin()
        rnd = random.Random(a.seed)
        t0 = now_ms() + 2000
        th = [threading.Thread(target=gate_player, args=(run, a, p, t0, random.Random(rnd.random()))) for p in players]
        if a.kill_host_after:
            th.append(threading.Thread(target=kill_host, args=(run, a)))
        for t in th:
            t.start()
        for t in th:
            t.join()
        run.end(drain=a.drain)
    finally:
        # Nothing of this run may answer in the next one (the CI job runs several on one server): its host is
        # stopped and its players log out, so the next run has only its own.
        run.host.stop()
        run.bots.quit(players)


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
    n = sub.add_parser("length", help="answer length per case (#677): scripts.LENGTH")
    n.add_argument("--player", default="len_1")
    g = sub.add_parser("gate", help="the release load gate: stub minds (no model), N bot players")
    g.add_argument("--players", type=int, required=True, help="bot players lt_01 ... (at most 100: server.cast)")
    g.add_argument("--lines", type=int, default=5, help="/gm lines per player")
    g.add_argument("--stub-ms", type=int, default=2000, help="the stub's think time per turn (the host's stub_claude)")
    g.add_argument("--max-live", type=int, default=0, help="the host's max_live (0: no cap; a stub costs no memory)")
    g.add_argument("--think-min", type=float, default=3.0)
    g.add_argument("--think-max", type=float, default=8.0)
    g.add_argument("--line-timeout", type=float, default=120.0)
    g.add_argument("--kill-host-after", type=float, default=0, help="SIGKILL the host this many s after the start")
    g.add_argument("--down", type=float, default=5.0, help="seconds the killed host stays down")
    g.add_argument("--drain", type=float, default=120.0, help="seconds the end waits for every line's answer")
    g.add_argument("--seed", type=int, default=1)
    g.add_argument("--tag", help="the run's name in the gate file (default: the run directory's name)")
    for x in (k, s, l, r, g, n):
        x.add_argument("--run", required=True)
        x.add_argument("--model", default="opus", help="the host's default_model: opus, sonnet, haiku or a full id")
        x.add_argument("--effort")
    a = ap.parse_args()
    {"smoke": cmd_smoke, "session": cmd_session, "load": cmd_load, "restart": cmd_restart, "gate": cmd_gate,
     "length": cmd_length}[a.cmd](a)


if __name__ == "__main__":
    main()
