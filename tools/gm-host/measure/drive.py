"""Live measurement driver for CRITERIA.md 2b checks 2-5 against the prototype host and a real trial server.

  python3 drive.py session --run DIR --ctx ctx_1,ctx_2 --lat lat_1 [--sonnet ctx_2,lat_1]   # checks 2 and 3
  python3 drive.py load    --run DIR --players pl_01,...,pl_10 [--minutes 20]               # check 4
  python3 drive.py restart --run DIR --player rs_1                                         # check 5

Every run directory keeps: host/ (host.jsonl, state.json, transcripts/), steps.jsonl (what each player sent and when),
samples.jsonl (MSPT/TPS every 5 s), botlog.json (what each player's client showed), audit.jsonl (the mod's audit)."""
import argparse
import glob
import json
import os
import shutil
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import (SERVER, CONTROL, Bots, HostLog, HostProc, Rpc, Sampler, children_of_dead_host, http, now_ms,  # noqa: E402
                    setup_players, write_jsonl)
import scripts as S  # noqa: E402

SONNET = "claude-sonnet-5-5"


class Run:
    def __init__(self, a, players, sonnet=()):
        self.dir = os.path.abspath(a.run)
        os.makedirs(self.dir, exist_ok=True)
        self.state = os.path.join(self.dir, "host")
        env = {"GM_MODEL_MAP": ",".join(sonnet) + "=" + SONNET} if sonnet else {}
        env["GM_PLAYERS"] = ",".join(players)
        if os.environ.get("GM_CONTROL_PORT"):
            env["GM_CONTROL_PORT"] = os.environ["GM_CONTROL_PORT"]
        if a.effort:
            env["GM_EFFORT"] = a.effort
        self.host = HostProc(self.state, env)
        self.log = HostLog(self.state)
        self.bots = Bots()
        self.rpc = Rpc("driver")
        self.players = players
        self.t_start = now_ms()
        self.steps = os.path.join(self.dir, "steps.jsonl")
        self.sampler = Sampler(os.path.join(self.dir, "samples.jsonl"))
        json.dump({"argv": sys.argv, "players": players, "sonnet": list(sonnet), "start": self.t_start},
                  open(os.path.join(self.dir, "run.json"), "w"), ensure_ascii=False)

    def begin(self):
        self.bots.spawn(self.players)
        setup_players(self.rpc, self.players)
        time.sleep(3)
        self.sampler.start()
        self.host.start(fresh=True)

    def say(self, player, step, **extra):
        t = self.bots.chat(player, "/gm " + step["text"])
        write_jsonl(self.steps, dict(step, player=player, t=t, **extra))
        return t

    def exchange(self, player, step, timeout=120, quiet=6.0, **extra):
        t = self.say(player, step, **extra)
        self.log.wait_reply(player, t, timeout=timeout, quiet=quiet)
        return t

    def end(self, drain=90):
        # Every line gets its chance to be answered before the host stops.
        t = time.time()
        while time.time() - t < drain:
            sent = [json.loads(l) for l in open(self.steps)] if os.path.exists(self.steps) else []
            if all(self.log.says_to(s["player"], s["t"]) for s in sent if "player" in s and "text" in s):
                break
            time.sleep(2)
        time.sleep(5)
        self.host.stop()
        self.sampler.stopping = True
        self.collect()

    def collect(self):
        json.dump(self.bots.log(self.t_start - 1000), open(os.path.join(self.dir, "botlog.json"), "w"), ensure_ascii=False)
        with open(os.path.join(self.dir, "audit.jsonl"), "w") as out:
            for f in sorted(glob.glob(os.path.join(SERVER, "logs", "almighty", "audit-*.jsonl"))):
                for line in open(f):
                    try:
                        e = json.loads(line)
                    except ValueError:
                        continue
                    t = e.get("time", "")
                    if t and time.mktime(time.strptime(t[:19], "%Y-%m-%dT%H:%M:%S")) - time.timezone >= self.t_start / 1000 - 5:
                        out.write(line)
        # Claude Code's own session files of every mind (the transcripts as the harness stores them)
        cc = os.path.join(os.environ.get("CLAUDE_CONFIG_DIR", os.path.expanduser("~/.claude")), "projects")
        dst = os.path.join(self.dir, "cc-sessions")
        os.makedirs(dst, exist_ok=True)
        for d in glob.glob(os.path.join(cc, "*")):
            key = os.path.basename(self.dir).replace("_", "-").replace(".", "-")
            if key in os.path.basename(d).replace("_", "-"):
                shutil.copytree(d, os.path.join(dst, os.path.basename(d)), dirs_exist_ok=True)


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
    http(CONTROL + "/compact", {"mind": mind})
    write_jsonl(run.steps, {"type": "compact", "player": p, "t": t_c})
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


def lat_player(run, p, t0):
    time.sleep(20)
    run.exchange(p, S.LAT_OPEN, phase="open")
    time.sleep(10)
    run.exchange(p, S.LAT_HEAVY, phase="heavy", quiet=4.0)
    mind = f"companion-{p}"
    for text in S.LAT_DURING:
        time.sleep(15)
        busy = bool(run.log.kinds("tasks", mind=mind) and run.log.kinds("tasks", mind=mind)[-1]["tasks"])
        run.exchange(p, {"type": "chat", "text": text}, phase="during", work_running=busy)
    t = time.time()
    while time.time() - t < 480:
        tasks = run.log.kinds("tasks", mind=mind)
        if tasks and not tasks[-1]["tasks"]:
            break
        time.sleep(5)
    for text in S.LAT_AFTER:
        time.sleep(15)
        tasks = run.log.kinds("tasks", mind=mind)
        run.exchange(p, {"type": "chat", "text": text}, phase="after", work_running=bool(tasks and tasks[-1]["tasks"]))


def cmd_session(a):
    ctx = [x for x in (a.ctx or "").split(",") if x]
    lat = [x for x in (a.lat or "").split(",") if x]
    sonnet = [x for x in (a.sonnet or "").split(",") if x]
    run = Run(a, ctx + lat, sonnet)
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
    run = Run(a, players, [x for x in (a.sonnet or "").split(",") if x])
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
    run = Run(a, [p], [p] if a.sonnet_player else [])
    run.begin()
    mind = f"companion-{p}"
    run.exchange(p, S.RS[0], phase="before")
    time.sleep(5)
    run.exchange(p, S.RS[1], phase="before", quiet=3.0)
    t = time.time()
    while time.time() - t < 60:   # the worker has started
        tasks = run.log.kinds("tasks", mind=mind)
        if tasks and tasks[-1]["tasks"]:
            break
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
    left = children_of_dead_host()
    write_jsonl(run.steps, {"type": "orphans", "player": p, "t": now_ms(), "procs": left})
    run.say(p, S.RS[4], phase="down")
    time.sleep(a.down)
    t_up = now_ms()
    run.host.start(fresh=False)
    write_jsonl(run.steps, {"type": "restart", "player": p, "t": t_up})
    time.sleep(a.after)
    run.end(drain=60)


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("session")
    s.add_argument("--ctx")
    s.add_argument("--lat")
    s.add_argument("--sonnet")
    l = sub.add_parser("load")
    l.add_argument("--players", required=True)
    l.add_argument("--minutes", type=float, default=20)
    l.add_argument("--sonnet")
    r = sub.add_parser("restart")
    r.add_argument("--player", required=True)
    r.add_argument("--sonnet-player", action="store_true")
    r.add_argument("--kill-after", type=float, default=1.5)
    r.add_argument("--down", type=float, default=10)
    r.add_argument("--after", type=float, default=120)
    for x in (s, l, r):
        x.add_argument("--run", required=True)
        x.add_argument("--effort")
    a = ap.parse_args()
    {"session": cmd_session, "load": cmd_load, "restart": cmd_restart}[a.cmd](a)


if __name__ == "__main__":
    main()
