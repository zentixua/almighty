"""The load test's numbers from one run directory (loadtest.py writes it; tests/test_analyze.py checks this file).

  python3 tools/loadtest/analyze.py <run dir> [<run dir> ...] [--md out.md]
  python3 tools/loadtest/analyze.py <run dir> ... --gate [--baseline last.json] [--json out.json]   # the release gate

Per request (one /gm line a player sent), within its window (from its sending to the same player's next one; the
last runs to the end of the run):
- reached: the mod's feed has the player's `gm` event in the window (else lost before the GM);
- first reply: the first successful `say` the mod's audit records for that player (requester) in the window, minus
  the sending time (server side); seen: the first GM line the player's client showed that matches one of those says
  (player side, from the bots' log);
- done: by type (scenario.py): greet answered; effect on the player 2 s after the GM went quiet; the question's
  answer in the GM's lines; the build's blocks around the player's home at the end; recall: every fact named;
- no reply: reached, and no say for the player in the window; told: the player's action bar showed the GM's
  budget or failure notice in the window (the server told them it is held back); silent = no reply and not told;
- lost: never reached the GM, or reached it and was never answered nor told (silent) by the end of the run; requests
  still open on the server at the end are counted apart (open_at_end: held back by the budget, and told, or late);
- answered twice (stub runs, G41): a message that front turns under two different leases answered, or a late say the
  server took from a turn whose lease had ended (stub.py --kill-every kills turns so); the gate wants zero.
Cost: the runner's ledger; each front or master call is charged to the request whose window holds the call's start
(front) or whose request id it shares (master); consolidations are their own row. $ per active player-hour = $ per
request × 22.3 requests per active player-hour (the replay set's rate, the memory study's convention).
Host: host.jsonl (hostmon.py) and samples.jsonl (the mod's TPS and MSPT)."""
import argparse
import json
import os
import re
import statistics
import sys
from collections import defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import scenario  # noqa: E402

REQ_PER_PLAYER_HOUR = 22.3
GM_NAME = "Almighty"
TOLD = ("used its budget", "is busy", "could not answer", "lost track of your request", "has not taken up your request")


def pct(xs, q):
    xs = sorted(x for x in xs if x is not None)
    if not xs:
        return None
    k = (len(xs) - 1) * q
    f = int(k)
    return round(xs[f] + (xs[min(f + 1, len(xs) - 1)] - xs[f]) * (k - f), 2)


def read_jsonl(path):
    out = []
    if not os.path.exists(path):
        return out
    for line in open(path, errors="replace"):
        line = line.strip()
        if line:
            try:
                out.append(json.loads(line))
            except ValueError:
                pass   # a line cut by a crash; the rest stands
    return out


def read_json(path, default=None):
    try:
        return json.load(open(path))
    except (OSError, ValueError):
        return default


def load(d):
    return {"steps": read_jsonl(f"{d}/steps.jsonl"), "audit": read_jsonl(f"{d}/audit.jsonl"),
            "events": read_jsonl(f"{d}/events.jsonl"), "botlog": read_jsonl(f"{d}/botlog.jsonl"),
            "ledger": read_jsonl(f"{d}/ledger.jsonl"), "samples": read_jsonl(f"{d}/samples.jsonl"),
            "host": read_jsonl(f"{d}/host.jsonl"), "truth": read_jsonl(f"{d}/truth.jsonl"),
            "before": read_json(f"{d}/snap_before.json", {}), "after": read_json(f"{d}/snap_after.json", {}),
            "meta": read_json(f"{d}/meta.json", {}), "status_end": read_json(f"{d}/status_end.json", {}),
            "dir": d}


def say_text(e):
    try:
        return json.loads(e.get("params") or "{}").get("text") or ""
    except ValueError:
        return ""


def windows(steps, t_end):
    """Each step's [start, end): from its sending to the same player's next sending (the last: the run's end)."""
    by = defaultdict(list)
    for s in steps:
        by[s["player"]].append(s)
    for p, ss in by.items():
        ss.sort(key=lambda s: s["t_send"])
        for k, s in enumerate(ss):
            s["_t0"] = s["t_send"] - 0.2
            s["_t1"] = ss[k + 1]["t_send"] - 0.2 if k + 1 < len(ss) else t_end
    return by


def seen_line(text):
    """A GM chat line as the client shows it: the body after "Almighty → you: " or "Almighty: ", else None."""
    for pre in (f"{GM_NAME} → you: ", f"{GM_NAME}: "):
        if text.startswith(pre):
            return text[len(pre):]
    return None


def compute(data):
    steps = [dict(s) for s in data["steps"]]
    meta = data.get("meta") or {}
    t_end = meta.get("t_end") or max([s["t_send"] for s in steps] or [0]) + 3600
    windows(steps, t_end)
    followup_start = {s["player"]: s.get("blocks_at_send") for s in steps if s["type"] == "followup"}
    says = defaultdict(list)          # uuid -> [(t, text)]
    busy = defaultdict(list)          # uuid -> [t]: calls refused 409 busy (another request's held box, E8.6)
    for e in data["audit"]:
        if e.get("method") == "say" and e.get("outcome") == "ok" and e.get("requester"):
            says[e["requester"]].append((e["t"], say_text(e)))
        if e.get("status") == 409 and e.get("outcome") == "busy" and e.get("requester"):
            busy[e["requester"]].append(e["t"])
    gm_events = defaultdict(list)     # uuid or name -> [t]
    for e in data["events"]:
        if e.get("type") == "gm":
            t = e.get("time", 0) / 1000
            for k in (e.get("uuid"), e.get("player")):
                if k:
                    gm_events[k].append(t)
    shown, bars = defaultdict(list), defaultdict(list)
    for e in data["botlog"]:
        if "text" not in e or e.get("kind") == "sent":
            continue
        if e.get("position") == "game_info":
            bars[e["player"]].append((e["t"] / 1000, e["text"]))
        else:
            body = seen_line(e["text"])
            if body is not None:
                shown[e["player"]].append((e["t"] / 1000, scenario.plain(body)))
    before, after = data.get("before") or {}, data.get("after") or {}
    per = []
    for s in steps:
        p, uid, t0, t1 = s["player"], s["uuid"], s["_t0"], s["_t1"]
        mine = sorted((t, x) for t, x in says.get(uid, []) if t0 <= t < t1)
        reached = any(t0 <= t < t1 for t in gm_events.get(uid, []) + gm_events.get(p, []))
        first = round(mine[0][0] - s["t_send"], 3) if mine else None
        texts = {scenario.plain(x)[:60] for _, x in mine}
        seen = [t for t, body in shown.get(p, []) if t0 <= t < t1 and body[:60] in texts]
        first_seen = round(min(seen) - s["t_send"], 3) if seen else None
        told = [t for t, x in bars.get(p, []) if t0 <= t < t1 and any(w in x for w in TOLD)]
        reply = " ".join(x for _, x in mine)
        exp, typ = s.get("expect") or {}, s["type"]
        score = None
        if typ == "greet":
            done = bool(mine)
        elif typ == "effect":
            done = exp.get("effect") in (s.get("effects") or [])
        elif typ == "question":
            done = scenario.answered(reply, exp.get("answers", []))
        elif typ == "chat":
            done = scenario.answered(reply, exp["answers"]) if exp.get("answers") else bool(mine)
        elif typ == "followup":
            # its own blocks (E8.1): from its sending to its end, never the build's (which alone may place 25)
            b0, b1 = s.get("blocks_at_send"), s.get("blocks")
            done = b0 is not None and b1 is not None and b0 >= 0 and b1 - b0 >= exp.get("blocks", 9)
            s["blocks_added"] = None if b0 is None or b1 is None else b1 - b0
        elif typ == "build":
            # whole-run blocks around the player's home; in the long scenario up to the follow-up's sending (a
            # handed-off build may finish after its own window, but the follow-up's own blocks are not the build's)
            b0, b1 = (before.get(p) or {}).get("blocks"), (after.get(p) or {}).get("blocks")
            if s.get("blocks") is not None:
                b1 = max(s["blocks"], followup_start.get(p, s["blocks"]) or s["blocks"])
            done = b0 is not None and b1 is not None and b0 >= 0 and b1 - b0 >= exp.get("blocks", 9)
            s["blocks_added"] = None if b0 is None or b1 is None else b1 - b0
        elif typ in scenario.RECALLS:
            score = scenario.recalled(reply, exp.get("facts", []))
            done = score == 1.0
        else:
            done = bool(mine)
        per.append({"player": p, "step": s["step"], "type": typ, "sent": s.get("sent", True), "reached": reached,
                    "first": first, "first_seen": first_seen, "replied": bool(mine), "told": bool(told),
                    "done": bool(done), "recall": score, "blocks_added": s.get("blocks_added"),
                    "t_send": s["t_send"], "says": len(mine), "busy": sum(1 for t in busy.get(uid, []) if t0 <= t < t1)})
    return per


def resume_costs_fixed(ledger):
    """Runners before X7's fix charged a resumed session's whole history again on each resume (the CLI reports the
    session's running total; the runner counted it from 0 in each new process). Their front lines have no
    `cost_basis`: each resumed line is the chain's running total, so its own cost is that minus what the chain (from
    the player's last new session) already counted. Lines with cost_basis are this turn's own cost already."""
    out, chain = [], {}
    for e in sorted(ledger, key=lambda e: e.get("t", 0)):
        if e.get("lane") != "front" or e.get("cost_basis"):
            out.append(e)
            continue
        p = e.get("player")
        if e.get("session") == "new" or p not in chain:
            chain[p] = 0.0
        if e.get("session") == "resumed":
            e = dict(e, cost=max(0.0, e.get("cost", 0) - chain[p]), cost_reported=e.get("cost", 0))
        chain[p] += e.get("cost", 0)
        out.append(e)
    return out


def charge_costs(per, ledger):
    """Ledger lines to request types: a front call to the step whose window holds its start, a master call to the
    request its front call handed off (same request id), consolidations apart."""
    by_player = defaultdict(list)
    for r in per:
        by_player[r["player"]].append(r)
    for rs in by_player.values():
        rs.sort(key=lambda r: r["t_send"])
    req_type = {}
    rows = defaultdict(lambda: {"cost": 0.0, "calls": 0})
    unmatched = 0.0
    front = [e for e in ledger if e.get("lane") == "front"]
    for e in sorted(front, key=lambda e: e["t"]):
        start = e["t"] - (e.get("turn_s") or 0) - (e.get("start_s") or 0)
        rs = by_player.get(e.get("player"), [])
        hit = None
        for r in rs:
            if r["t_send"] - 0.5 <= start:
                hit = r
        if hit is None:
            unmatched += e.get("cost", 0)
            continue
        req_type.setdefault(e.get("request"), hit["type"])
        row = rows[hit["type"]]
        row["cost"] += e.get("cost", 0)
        row["calls"] += 1
        hit["cost"] = hit.get("cost", 0) + e.get("cost", 0)
        hit.setdefault("sessions", []).append(e.get("session"))
        hit.setdefault("start_s", []).append(e.get("start_s"))
    for e in ledger:
        if e.get("lane") == "master":
            typ = req_type.get(e.get("request"), "master (unmatched)")
            rows[typ]["cost"] += e.get("cost", 0)
            rows[typ]["calls"] += 1
            rows[typ]["master"] = rows[typ].get("master", 0) + e.get("cost", 0)
        elif e.get("lane") == "consolidator":
            rows["memory (consolidator)"]["cost"] += e.get("cost", 0)
            rows["memory (consolidator)"]["calls"] += 1
    counts = defaultdict(int)
    for r in per:
        counts[r["type"]] += 1
    out = {}
    for typ, row in rows.items():
        n = counts.get(typ)
        out[typ] = {"cost": round(row["cost"], 4), "calls": row["calls"], "requests": n,
                    "per_request": round(row["cost"] / n, 4) if n else None}
        if row.get("master"):
            out[typ]["master_cost"] = round(row["master"], 4)
    if unmatched:
        out["unmatched"] = {"cost": round(unmatched, 4)}
    return out


SPLIT = ("dispatch", "cap", "slot", "spawn", "start_other", "model", "bridge", "first")


def split(per, ledger):
    """Each answered request's first reply as the sum of its parts, from the front call that answered it (its first
    attempt): dispatch (sending to the turn's start: the take, max_workers, the conversation's own queue), cap (waiting
    for a live slot), slot (waiting for a start slot), spawn (the process start or resume), start_other (the rest of
    finding the session), then in the turn up to the first say: bridge (tool calls through MCP, the say included) and
    model (the rest). Ledgers from before these fields have none: the split is then empty."""
    by_player = defaultdict(list)
    for r in per:
        by_player[r["player"]].append(r)
    rows = []
    for e in ledger:
        if e.get("lane") != "front" or e.get("attempt") or e.get("say_s") is None or "cap_s" not in e:
            continue
        t0 = e["t"] - (e.get("turn_s") or 0) - (e.get("start_s") or 0)
        rs = [r for r in by_player.get(e.get("player"), []) if r["t_send"] - 0.5 <= t0]
        if not rs:
            continue
        r = max(rs, key=lambda r: r["t_send"])
        parts = {"dispatch": max(0.0, t0 - r["t_send"]), "cap": e["cap_s"], "slot": e.get("slot_s") or 0.0,
                 "spawn": e.get("spawn_s") or 0.0, "bridge": e.get("tool_say_s") or 0.0,
                 "model": e["say_s"] - (e.get("tool_say_s") or 0.0)}
        parts["start_other"] = max(0.0, (e.get("start_s") or 0) - parts["cap"] - parts["slot"] - parts["spawn"])
        parts["first"] = r["first"]
        parts["session"] = e.get("session")
        rows.append(parts)
    if not rows:
        return {}
    out = {"n": len(rows)}
    for k in SPLIT:
        xs = [x[k] for x in rows]
        known = [x for x in xs if x is not None]
        out[k] = {"p50": pct(xs, .5), "p90": pct(xs, .9), "mean": round(statistics.mean(known), 2) if known else None}
    return out


def host_summary(host, t0, t1):
    hs = [h for h in host if t0 <= h["t"] <= t1]
    if not hs:
        return {}
    g = lambda h, k, f: (h["groups"].get(k) or {}).get(f, 0)
    gm_cpu = [g(h, "gm", "cpu_pct") / 100 for h in hs]
    sv_cpu = [g(h, "server", "cpu_pct") / 100 for h in hs]
    gm_rss = [g(h, "gm", "rss_mb") for h in hs]
    models = [[x for x in h.get("gm_procs", []) if len(x) > 3 and x[3] == "model"] for h in hs]
    per_session = [sum(x[2] for x in m) / len(m) for m in models if m]
    runner_rss = [sum(x[2] for x in h.get("gm_procs", []) if len(x) > 3 and x[3] != "model") for h in hs]
    return {
        "samples": len(hs),
        "gm_cores_avg": round(statistics.mean(gm_cpu), 2), "gm_cores_max": round(max(gm_cpu), 2),
        "server_cores_avg": round(statistics.mean(sv_cpu), 2), "server_cores_max": round(max(sv_cpu), 2),
        "gm_core_s": round(sum(gm_cpu[k] * (hs[k]["t"] - hs[k - 1]["t"]) for k in range(1, len(hs))), 1),
        "gm_rss_max_mb": max(gm_rss), "gm_procs_max": max(len(m) for m in models),
        "rss_per_session_mb_median": round(statistics.median(per_session)) if per_session else None,
        "rss_per_session_mb_max": round(max(per_session)) if per_session else None,
        "runner_rss_max_mb": max(runner_rss) if runner_rss else None,
        "server_rss_max_mb": max((h.get("server") or {}).get("rss_mb", 0) for h in hs),
        "other_cores_avg": round(statistics.mean(g(h, "other", "cpu_pct") / 100 for h in hs), 2),
        "mem_avail_min_mb": min(h["mem_avail_mb"] for h in hs),
        "runq": {g: {"avg": round(statistics.mean((h.get("runq") or {}).get(g, 0) for h in hs), 2),
                     "max": round(max((h.get("runq") or {}).get(g, 0) for h in hs), 2)}
                 for g in ("gm", "server", "bots", "other") if any(g in (h.get("runq") or {}) for h in hs)},
        "affinity": next((h["affinity"] for h in reversed(hs) if len(h.get("affinity") or {}) == 2), None),
    }


def analyze(d, data=None):
    data = data or load(d)
    per = compute(data)
    ledger = resume_costs_fixed([e for e in data["ledger"] if "lane" in e])
    costs = charge_costs(per, ledger)
    meta = data.get("meta") or {}
    reached = [r for r in per if r["reached"]]
    first = [r["first"] for r in per]
    total = sum(e.get("cost", 0) for e in ledger)
    n = len(per)
    st = (data.get("status_end") or {}).get("requests") or {}
    open_end = st.get("queued", 0) + st.get("leased", 0)
    by_step = {}
    for typ in dict.fromkeys(r["type"] for r in per):
        xs = [r["first"] for r in per if r["type"] == typ]
        by_step[typ] = {"p50": pct(xs, .5), "p90": pct(xs, .9), "max": pct(xs, 1.0),
                        "no_reply": sum(1 for x in xs if x is None)}
    sess = defaultdict(list)
    for r in per:
        for kind in (r.get("sessions") or [])[:1]:
            sess[kind or "?"].append(r["first"])
    budget = [e for e in data["ledger"] if e.get("event") in ("budget_reached", "budget_free")]
    samples = data["samples"]
    tps = [x["tps"] for x in samples if x.get("tps")]
    mspt = [x["mspt"] for x in samples if x.get("mspt") is not None]
    recall = [r["recall"] for r in per if r["recall"] is not None and r["type"] == "recall"] or \
        [r["recall"] for r in per if r["recall"] is not None]
    # E8.1: recall per kind (within the window, beyond it, the next day) and the follow-up after a build
    recall_by = {t: round(statistics.mean(xs), 3) for t in scenario.RECALLS
                 for xs in [[r["recall"] for r in per if r["type"] == t and r["recall"] is not None]] if xs}
    followups = [r["done"] for r in per if r["type"] == "followup"]
    t_play, t_end = meta.get("t_play", 0), meta.get("t_end", 1e18)
    rep = {
        "tag": meta.get("tag", os.path.basename(d.rstrip("/"))), "players": meta.get("players"), "model": meta.get("model"),
        "requests": n, "sent": sum(1 for r in per if r["sent"]), "reached": len(reached),
        "lost_before_gm": sum(1 for r in per if r["sent"] and not r["reached"]),
        "not_sent": sum(1 for r in per if not r["sent"]),
        "first_p50": pct(first, .5), "first_p90": pct(first, .9), "first_max": pct(first, 1.0),
        "seen_p50": pct([r["first_seen"] for r in per], .5), "seen_p90": pct([r["first_seen"] for r in per], .9),
        "replied_not_seen": sum(1 for r in per if r["replied"] and r["first_seen"] is None),
        "no_reply": sum(1 for r in reached if not r["replied"]),
        "told": sum(1 for r in reached if not r["replied"] and r["told"]),
        "silent": sum(1 for r in reached if not r["replied"] and not r["told"]),
        "open_at_end": open_end,
        # lost: never reached the GM, or reached it and the player neither got an answer nor was told it is held
        "lost": sum(1 for r in per if r["sent"] and not r["reached"]) + sum(1 for r in reached if not r["replied"] and not r["told"]),
        "done": sum(1 for r in per if r["done"]), "done_share": round(sum(1 for r in per if r["done"]) / n, 3) if n else None,
        "done_by_type": {t: f"{sum(1 for r in per if r['type'] == t and r['done'])}/{sum(1 for r in per if r['type'] == t)}"
                         for t in dict.fromkeys(r["type"] for r in per)},
        # ADR-12: conflicts settled from effect kinds; a 409 where no two requests truly met is a false one, per type
        "busy_by_type": {t: sum(r["busy"] for r in per if r["type"] == t) for t in dict.fromkeys(r["type"] for r in per)},
        "recall": round(statistics.mean(recall), 3) if recall else None,
        "recall_by": recall_by, "followup_done": f"{sum(followups)}/{len(followups)}" if followups else None,
        "by_step": by_step,
        "by_session": {k: {"n": len(v), "p50": pct(v, .5), "p90": pct(v, .9)} for k, v in sorted(sess.items())},
        "cost": round(total, 4), "cost_per_request": round(total / n, 4) if n else None,
        "cost_per_player_hour": round(total / n * REQ_PER_PLAYER_HOUR, 3) if n else None,
        "cost_by_type": costs,
        "cost_by_lane": {lane: round(sum(e.get("cost", 0) for e in ledger if e.get("lane") == lane), 4)
                         for lane in ("front", "master", "consolidator")},
        "turns": {"front": sum(1 for e in ledger if e.get("lane") == "front"),
                  "failed_attempts": sum(1 for e in ledger if e.get("err")),
                  "sessions": dict(sorted(((k, sum(1 for e in ledger if e.get("lane") == "front" and e.get("session") == k))
                                           for k in ("new", "resumed", "live")))),
                  "start_s_p90": pct([e.get("start_s") for e in ledger if e.get("lane") == "front"], .9)},
        "budget": [{"event": e["event"], "t_run_s": round(e["t"] - t_play, 1), "spent_last_hour": e.get("spent_last_hour"),
                    "per_hour": e.get("per_hour")} for e in budget],
        "tps_min": min(tps) if tps else None, "mspt_max": max(mspt) if mspt else None,
        "mspt_p50": pct(mspt, .5),
        "host": host_summary(data["host"], t_play, t_end),
        "split": split(per, ledger),
        "wall_s": round(t_end - t_play, 1) if meta.get("t_end") else None,
        "per": per,
    }
    if data.get("truth"):
        rep["truth"] = check_truth(per, data["truth"], data["steps"])
        rep.update(duplicates(data["truth"]))
    rep["kill_every"] = (meta.get("args") or {}).get("kill_every") or 0
    # The server's refusals of a late answer (G39): a call with an ended lease, or by ticket beside the new holder.
    rep["late_refused"] = sum(1 for e in data["audit"] if e.get("method") == "say" and e.get("status") == 409
                              and e.get("outcome") == "lease")
    return rep


def duplicates(truth):
    """G41, "the player never gets two answers", from the stub's own record: a message (player, its time) that front
    turns under two different leases answered with a say, or a late say the server took from a turn whose lease had
    ended (--kill-every). A master's say after a handoff is the task's report, not a second answer: left out."""
    by = defaultdict(set)
    for x in truth:
        if x.get("kind") == "say" and x.get("lane") == "front" and x.get("lease"):
            for m in x.get("msgs") or []:
                by[(x["player"], m)].add(x["lease"])
        elif x.get("kind") == "late" and x.get("ok"):
            for m in x.get("msgs") or [None]:
                by[(x["player"], m)].add(x["lease"] + "#late")
    return {"duplicates": sum(1 for leases in by.values() if len(leases) > 1),
            "kills": sum(1 for x in truth if x.get("kind") == "kill"),
            "late_tries": sum(1 for x in truth if x.get("kind") == "late")}


def check_truth(per, truth, steps):
    """Stub runs: the stub's own record of each say against what the analysis found (the rig's self-check)."""
    by = defaultdict(list)
    for x in truth:
        if x.get("kind") == "say":
            by[x["player"]].append(x["t"])
    diffs, missing = [], 0
    for r in per:
        p = r["player"]
        nxt = min([q["t_send"] for q in per if q["player"] == p and q["t_send"] > r["t_send"]] or [1e18])
        ts = [t for t in by.get(p, []) if r["t_send"] - 0.2 <= t < nxt - 0.2]
        if not ts:
            missing += r["first"] is not None
            continue
        if r["first"] is None:
            missing += 1
            continue
        diffs.append(abs((min(ts) - r["t_send"]) - r["first"]))
    return {"compared": len(diffs), "max_abs_diff_s": round(max(diffs), 3) if diffs else None,
            "p50_abs_diff_s": pct(diffs, .5), "mismatched": missing}


def headline(r):
    return {k: r.get(k) for k in ("tag", "players", "requests", "first_p50", "first_p90", "first_max", "done_share",
                                  "no_reply", "silent", "lost", "duplicates", "kills", "recall", "cost_per_request",
                                  "tps_min", "mspt_max")}


def fmt(x, nd=1):
    return "—" if x is None else (f"{x:.{nd}f}" if isinstance(x, float) else str(x))


def markdown(reps):
    """One table in the memory study's Load format, then cost by type and the host per run."""
    out = ["| run | players | requests | first p50 / p90 / max (s) | seen p50 / p90 | no reply | silent | lost | done "
           "| recall | $/request | $/player-hour | GM core-s/request | GM cores avg / max | server cores avg / max "
           "| GM procs max | GM RSS max | RSS/session | RAM free min | MSPT max | TPS min |",
           "|" + "---|" * 21]
    for r in reps:
        h = r.get("host") or {}
        cs = h.get("gm_core_s")
        out.append("| " + " | ".join([
            r["tag"], fmt(r["players"]), fmt(r["requests"]),
            f"{fmt(r['first_p50'])} / {fmt(r['first_p90'])} / {fmt(r['first_max'])}",
            f"{fmt(r['seen_p50'])} / {fmt(r['seen_p90'])}", fmt(r["no_reply"]), fmt(r["silent"]), fmt(r["lost"]),
            f"{r['done']}/{r['requests']} ({fmt(r['done_share'], 2)})", fmt(r["recall"], 2),
            fmt(r["cost_per_request"], 4), fmt(r["cost_per_player_hour"], 2),
            fmt(round(cs / r["requests"], 2) if cs is not None and r["requests"] else None, 2),
            f"{fmt(h.get('gm_cores_avg'), 2)} / {fmt(h.get('gm_cores_max'), 2)}",
            f"{fmt(h.get('server_cores_avg'), 2)} / {fmt(h.get('server_cores_max'), 2)}",
            fmt(h.get("gm_procs_max")), f"{fmt(h.get('gm_rss_max_mb'))} MB",
            f"{fmt(h.get('rss_per_session_mb_median'))} MB", f"{fmt(h.get('mem_avail_min_mb'))} MB",
            fmt(r["mspt_max"]), fmt(r["tps_min"])]) + " |")
    for r in reps:
        out += ["", f"**{r['tag']}**: done by type {r['done_by_type']}; 409 busy by type {r.get('busy_by_type')}; first reply by message "
                + ", ".join(f"{k} {v['p50']}/{v['p90']}" for k, v in r["by_step"].items())
                + "; by session " + ", ".join(f"{k} n{v['n']} {v['p50']}/{v['p90']}" for k, v in r["by_session"].items())
                + (f"; recall by kind {r['recall_by']}" if r.get("recall_by") else "")
                + (f"; follow-up after a build done {r['followup_done']}" if r.get("followup_done") else ""),
                "", "| request type | requests | $ total | $ per request | of it master |", "|---|---|---|---|---|"]
        for typ, c in r["cost_by_type"].items():
            out.append(f"| {typ} | {fmt(c.get('requests'))} | {fmt(c['cost'], 4)} | {fmt(c.get('per_request'), 4)} | "
                       f"{fmt(c.get('master_cost'), 4)} |")
        if r.get("split"):
            sp = r["split"]
            out += ["", f"First reply split (n {sp['n']}; p50 / p90 / mean s):", "",
                    "| " + " | ".join(SPLIT) + " |", "|" + "---|" * len(SPLIT),
                    "| " + " | ".join(f"{fmt(sp[k]['p50'])} / {fmt(sp[k]['p90'])} / {fmt(sp[k]['mean'])}" for k in SPLIT) + " |"]
        h = r.get("host") or {}
        if h.get("runq"):
            out += ["", "Run queue (threads waiting for a core, avg / max): "
                    + ", ".join(f"{g} {v['avg']} / {v['max']}" for g, v in h["runq"].items())
                    + f"; affinity {h.get('affinity')}"]
        if r.get("budget"):
            out.append("")
            out.append("Budget: " + "; ".join(f"{b['event']} at {b['t_run_s']} s, ${b['spent_last_hour']} of ${b['per_hour']}/h"
                                              for b in r["budget"]))
        if r.get("truth"):
            out.append("")
            out.append(f"Stub truth check: {r['truth']}; answered twice {r.get('duplicates')}; turns killed "
                       f"{r.get('kills')}; says the server refused for a lease that had ended or was not theirs {r.get('late_refused')}")
    return "\n".join(out) + "\n"


# The release gate (VISION Scalability: "a load test with bot players on every release … against the last release").
# Absolute: nothing lost, nobody left in silence, the stub's own record agrees with the analysis, every request was sent,
# the server keeps its tick rate. Against the last release's gate file (same tag): first reply p90 at most this many
# times the last one plus a second (host noise on shared CI runners), and TPS not lower by more than one.
GATE_TPS_MIN = 18.0
GATE_P90_FACTOR = 1.5
GATE_P90_SLACK_S = 1.0


def gate(rep, last=None):
    """What fails the release gate for one run (empty: it passes). `last`: the same tag's headline from the last
    release's gate file, or None (the first gated release, or a new player count)."""
    fails = []
    if not rep.get("requests"):
        fails.append("no request in the run (the bots did not play)")
    if rep.get("tps_min") is None:
        fails.append("no TPS sample (the server's tick rate was not measured)")
    if rep.get("lost"):
        fails.append(f"{rep['lost']} request(s) lost")
    if rep.get("silent"):
        fails.append(f"{rep['silent']} request(s) left in silence")
    if rep.get("not_sent"):
        fails.append(f"{rep['not_sent']} request(s) never sent (a bot did not play)")
    truth = rep.get("truth") or {}
    if rep.get("model") == "stub" and not truth:
        fails.append("the stub left no record of its own replies (truth.jsonl)")
    if truth.get("mismatched"):
        fails.append(f"the stub's record and the analysis disagree on {truth['mismatched']} request(s)")
    if rep.get("duplicates"):
        fails.append(f"{rep['duplicates']} message(s) answered twice")
    if rep.get("kill_every") and not rep.get("kills"):
        fails.append("the kill mode killed no turn (no lease was lost: the run proves nothing about a second answer)")
    if rep.get("tps_min") is not None and rep["tps_min"] < GATE_TPS_MIN:
        fails.append(f"TPS fell to {rep['tps_min']} (gate {GATE_TPS_MIN})")
    if last:
        p90, was = rep.get("first_p90"), last.get("first_p90")
        if p90 is not None and was is not None and p90 > was * GATE_P90_FACTOR + GATE_P90_SLACK_S:
            fails.append(f"first reply p90 {p90} s against {was} s in the last release")
        tps, was_tps = rep.get("tps_min"), last.get("tps_min")
        if tps is not None and was_tps is not None and tps < was_tps - 1:
            fails.append(f"TPS min {tps} against {was_tps} in the last release")
    return fails


def main():
    ap = argparse.ArgumentParser(description="The load test's numbers from run directories, and the release gate.")
    ap.add_argument("dirs", nargs="+", help="run directories (loadtest.py run --out)")
    ap.add_argument("--md", help="write the table here (default: print it)")
    ap.add_argument("--json", help="write the runs' headlines here (the next release's baseline)")
    ap.add_argument("--gate", action="store_true", help="exit 1 when a run fails the release gate")
    ap.add_argument("--baseline", help="with --gate: the last release's --json file")
    ap.add_argument("--inform", action="append", default=[], metavar="TAG",
                    help="with --gate: report this run's verdict without failing on it (a figure not yet promised)")
    a = ap.parse_args()
    reps = [analyze(d) for d in a.dirs]
    for r in reps:
        print(json.dumps(headline(r), ensure_ascii=False))
    md = markdown(reps)
    if a.md:
        open(a.md, "w").write(md)
    else:
        print(md)
    if a.json:
        json.dump({"runs": [headline(r) for r in reps]}, open(a.json, "w"), indent=1)
    if a.gate:
        last = {r["tag"]: r for r in (read_json(a.baseline, {}) or {}).get("runs", [])} if a.baseline else {}
        failed = False
        for r in reps:
            fails = gate(r, last.get(r["tag"]))
            told = r["tag"] in a.inform
            print(f"gate {r['tag']}{' (informative)' if told else ''}: " + ("pass" if not fails else "FAIL: " + "; ".join(fails)))
            failed = failed or (bool(fails) and not told)
        sys.exit(1 if failed else 0)

if __name__ == "__main__":
    main()
