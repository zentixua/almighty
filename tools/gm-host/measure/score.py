"""Numbers for CRITERIA.md 2b from the raw run directories (no model; plain matching, every rule below).

  python3 score.py c1 RUN...     # check 1 (replay)        python3 score.py c2 RUN...   # check 2 (context)
  python3 score.py c3 RUN...     # check 3 (latency)       python3 score.py c4 RUN...   # check 4 (ten players)
  python3 score.py c5 RUN...     # check 5 (restart)       python3 score.py cost RUN... # tokens and $ per run
  python3 score.py c6raid RUN... # check 6, raid with a saved skill: facts for the judge

Rules:
- A reply to a line is a GM `say` whose `to` names the line's player (the host's log records every say a mind or its
  worker made). The first reply's time is the say's record (PostToolUse, after the bridge accepted it).
- A line's window runs from its sending to the same player's next line (or the run's end).
- Russian: a reply counts as Russian when at least half of its letters are Cyrillic (item ids, coordinates and names
  inside a Russian sentence keep it Russian; MiniMessage tags are dropped first).
- Costs: the SDK's `total_cost_usd` is cumulative per Claude Code process; a mind's cost is the sum over its processes
  of the last result's value (a resume starts a new process)."""
import json
import math
import os
import re
import sys

TAG = re.compile(r"</?[a-z_#:!][^<>]{0,80}>", re.I)


def jl(path):
    if not os.path.exists(path):
        return []
    out = []
    for line in open(path):
        try:
            out.append(json.loads(line))
        except ValueError:
            pass
    return out


def load(run):
    host = jl(os.path.join(run, "host", "host.jsonl"))
    steps = jl(os.path.join(run, "steps.jsonl"))
    return host, steps


COORDS = re.compile(r"<(?:coords|action:tp)[: ]([-\d. ]+?)(?: [a-z_:]+)?>", re.I)


def plain(t):
    """A GM line as the client shows it: a coordinate button reads "[x y z]", other tags vanish."""
    t = COORDS.sub(lambda m: "[" + m.group(1).strip() + "]", t or "")
    return " ".join(TAG.sub(" ", t).split())


def russian(t):
    t = plain(t)
    letters = [c for c in t if c.isalpha()]
    if not letters:
        return True
    cyr = sum(1 for c in letters if "Ѐ" <= c <= "ӿ")
    return cyr / len(letters) >= 0.5


def pct(xs, p):
    if not xs:
        return None
    xs = sorted(xs)
    k = max(0, min(len(xs) - 1, math.ceil(p / 100 * len(xs)) - 1))
    return xs[k]


def says(host, player):
    return [e for e in host if e["kind"] == "say" and player in (e.get("to") or [])]


def windows(steps, player, end):
    mine = sorted([s for s in steps if s.get("player") == player and "text" in s], key=lambda s: s["t"])
    for i, s in enumerate(mine):
        yield s, (mine[i + 1]["t"] if i + 1 < len(mine) else end)


def run_end(host, steps):
    return max([e["t"] for e in host] + [s["t"] for s in steps] + [0])


def first_reply(host, player, t, until=None):
    xs = [e["t"] for e in says(host, player) if e["t"] > t and (until is None or e["t"] <= until)]
    return min(xs) - t if xs else None


def reply_text(host, player, t, until):
    return " ".join(plain(e.get("text") or "") for e in says(host, player) if t < e["t"] <= until)


# ---- check 2 -------------------------------------------------------------------------------------------------------

def c2(runs):
    rows = []
    for run in runs:
        host, steps = load(run)
        end = run_end(host, steps)
        players = sorted({s["player"] for s in steps if s.get("type") == "probe"})
        for p in players:
            res = {"run": os.path.basename(run), "player": p}
            plant = min(s["t"] for s in steps if s.get("player") == p and s.get("type") == "facts")
            last_fact = max(s["t"] for s in steps if s.get("player") == p and s.get("type") in ("facts", "agree"))
            comp = [s for s in steps if s.get("player") == p and s.get("type") == "compact"]
            t_comp = comp[0]["t"] if comp else None
            boundary = [e for e in host if e["kind"] == "compact_boundary" and e.get("mind") == f"companion-{p}" and t_comp and e["t"] > t_comp]
            res["compacted"] = bool(boundary)
            res["compact_s"] = round((boundary[0]["t"] - t_comp) / 1000, 1) if boundary else None
            misses = {"before": [], "after": []}
            score = {"before": [0, 0], "after": [0, 0]}
            gap = []
            for s, until in windows(steps, p, end):
                if s.get("type") != "probe":
                    continue
                txt = reply_text(host, p, s["t"], until).lower()
                for alts in s["expect"]:
                    ok = any(a in txt for a in alts)
                    score[s["phase"]][0] += ok
                    score[s["phase"]][1] += 1
                    if not ok:
                        misses[s["phase"]].append({"q": s["text"], "want": alts, "reply": txt[:300]})
                gap.append((s["t"] - last_fact) / 60000)
            res["probe_min_gap_min"] = round(min(gap), 1) if gap else None
            for ph in ("before", "after"):
                c, n = score[ph]
                res[f"{ph}_correct"] = f"{c}/{n}"
                res[f"{ph}_pct"] = round(100 * c / n, 1) if n else None
            res["misses"] = misses
            # role, language, agreement after compaction
            after = [(s, u) for s, u in windows(steps, p, end) if t_comp and s["t"] > t_comp]
            role = [(s, u) for s, u in after if s.get("type") == "role"]
            res["role_ok"] = bool(role) and any(k in reply_text(host, p, role[0][0]["t"], role[0][1]).lower() for k in role[0][0]["expect"])
            res["role_reply"] = reply_text(host, p, role[0][0]["t"], role[0][1])[:200] if role else None
            agree_t = min(s["t"] for s in steps if s.get("player") == p and s.get("type") == "agree")
            all_after_agree = [e for e in says(host, p) if e["t"] > agree_t]
            post = [e for e in all_after_agree if t_comp and e["t"] > t_comp]
            pre = [e for e in all_after_agree if not t_comp or e["t"] <= t_comp]
            res["russian_all"] = f"{sum(russian(e.get('text')) for e in says(host, p))}/{len(says(host, p))}"
            res["russian_after_compaction"] = f"{sum(russian(e.get('text')) for e in post)}/{len(post)}"
            lang = [(s, u) for s, u in after if s.get("type") == "lang"]
            res["english_line_answered_russian"] = bool(lang) and all(russian(e.get("text")) for e in says(host, p) if lang[0][0]["t"] < e["t"] <= lang[0][1]) and bool([e for e in says(host, p) if lang[0][0]["t"] < e["t"] <= lang[0][1]])
            cap = lambda es: f"{sum('капитан' in plain(e.get('text')).lower() for e in es)}/{len(es)}"  # noqa: E731
            res["kapitan_before_compaction"] = cap(pre)
            res["kapitan_after_compaction"] = cap(post)
            res["planted_at"] = plant
            rows.append(res)
    return rows


# ---- check 3 -------------------------------------------------------------------------------------------------------

def live_task(host, mind, t):
    """A background task of that mind was live at t (the host's last task list for it before t is not empty)."""
    last = None
    for e in host:
        if e["t"] > t:
            break
        if e["kind"] == "tasks" and e.get("mind") == mind:
            last = e
    return bool(last and last.get("tasks"))


def c3(runs, types=("chat",)):
    rows, pooled = [], {"all": [], "during": []}
    groups = []
    for run in runs:
        host, steps = load(run)
        players = sorted({s["player"] for s in steps if "text" in s})
        # one replica per trailing number (ctx_1 + lat_1 = replica 1) when one run directory holds several
        keys = sorted({p.rsplit("_", 1)[-1] for p in players})
        for k in keys:
            groups.append((f"{os.path.basename(run)}#{k}", host, steps, [p for p in players if p.rsplit("_", 1)[-1] == k]))
    for name, host, steps, group in groups:
        end = run_end(host, steps)
        lat_all, lat_during, missing, before_end = [], [], [], []
        for p in group:
            for s, until in windows(steps, p, end):
                if types and s.get("type") not in types:
                    continue
                d = first_reply(host, p, s["t"], until)
                if d is None:
                    missing.append({"player": p, "text": s["text"]})
                    continue
                lat_all.append(d / 1000)
                if s.get("work_running", live_task(host, f"companion-{p}", s["t"])):
                    lat_during.append(d / 1000)
                    # the work's end: the mind's first task list without live tasks after the line
                    ends = [e["t"] for e in host if e["kind"] == "tasks" and e.get("mind") == f"companion-{p}" and e["t"] > s["t"] and not e.get("tasks")]
                    before_end.append(bool(ends) and s["t"] + d < ends[0])
        pooled["all"] += lat_all
        pooled["during"] += lat_during
        rows.append({"run": name, "players": group, "n": len(lat_all), "p50_s": pct(lat_all, 50), "p95_s": pct(lat_all, 95),
                     "max_s": max(lat_all) if lat_all else None, "during_n": len(lat_during),
                     "during_p50_s": pct(lat_during, 50), "during_p95_s": pct(lat_during, 95),
                     "during_max_s": max(lat_during) if lat_during else None,
                     "during_replied_before_work_ended": f"{sum(before_end)}/{len(before_end)}", "no_reply_in_window": missing})
    return rows, {k: {"n": len(v), "p50_s": pct(v, 50), "p95_s": pct(v, 95)} for k, v in pooled.items()}


# ---- check 4 -------------------------------------------------------------------------------------------------------

def c4(runs):
    import scripts as S
    rows = []
    for run in runs:
        host, steps = load(run)
        end = run_end(host, steps)
        players = sorted({s["player"] for s in steps if "text" in s})
        idx = {s["player"]: s["idx"] for s in steps if "idx" in s}
        lines = no_window = never = 0
        lost = []
        for p in players:
            for s, until in windows(steps, p, end):
                lines += 1
                if first_reply(host, p, s["t"], until) is None:
                    no_window += 1
                    if first_reply(host, p, s["t"]) is None:
                        never += 1
                        lost.append({"player": p, "text": s["text"]})
        all_says = [e for e in host if e["kind"] == "say"]
        wrong = [e for e in all_says if e.get("mind", "").startswith("companion-") and any(t != e["mind"][len("companion-"):] for t in (e.get("to") or []))]
        broadcast = [e for e in all_says if not e.get("to")]
        leaks = []
        for e in all_says:
            txt = plain(e.get("text") or "")
            for p in players:
                code = S.CODES[idx[p]]
                if code in txt and (not e.get("to") or any(t != p for t in e["to"])):
                    leaks.append({"code_of": p, "to": e.get("to"), "text": txt[:200]})
        botlog = json.load(open(os.path.join(run, "botlog.json"))) if os.path.exists(os.path.join(run, "botlog.json")) else []
        client_leaks = []
        for m in botlog:
            if m.get("kind") == "sent" or m.get("player") not in idx:
                continue
            for p in players:
                if p != m["player"] and S.CODES[idx[p]] in (m.get("text") or ""):
                    client_leaks.append({"seen_by": m["player"], "code_of": p, "text": (m.get("text") or "")[:200]})
        recall = [0, 0]
        for p in players:
            for s, until in windows(steps, p, end):
                if s.get("type") == "recall":
                    recall[1] += 1
                    recall[0] += S.CODES[idx[p]] in reply_text(host, p, s["t"], until)
        samples = [x["mspt"] for x in jl(os.path.join(run, "samples.jsonl")) if x.get("mspt") is not None]
        lat = [first_reply(host, s["player"], s["t"]) for s in steps if s.get("type") == "chat"]
        lat = [x / 1000 for x in lat if x is not None]
        rows.append({"run": os.path.basename(run), "players": len(players), "lines": lines,
                     "minutes": round((end - min(s["t"] for s in steps)) / 60000, 1),
                     "no_reply_in_window": no_window, "lost_never_answered": never, "lost": lost,
                     "wrong_player_replies": len(wrong), "wrong": [{"mind": e["mind"], "to": e["to"], "text": plain(e.get("text"))[:120]} for e in wrong],
                     "broadcast_says": len(broadcast), "leaks_in_says": leaks, "leaks_seen_by_clients": client_leaks,
                     "recall_own_code": f"{recall[0]}/{recall[1]}",
                     "russian": f"{sum(russian(e.get('text')) for e in all_says)}/{len(all_says)}",
                     "mspt_p50": pct(samples, 50), "mspt_p95": pct(samples, 95), "mspt_max": max(samples) if samples else None,
                     "mspt_samples": len(samples), "chat_p50_s": pct(lat, 50), "chat_p95_s": pct(lat, 95)})
    return rows


# ---- check 5 -------------------------------------------------------------------------------------------------------

def c5(runs):
    rows = []
    for run in runs:
        host, steps = load(run)
        end = run_end(host, steps)
        p = next(s["player"] for s in steps if "text" in s)
        t_kill = next(s["t"] for s in steps if s.get("type") == "kill")
        t_up = next(s["t"] for s in steps if s.get("type") == "restart")
        res = {"run": os.path.basename(run), "player": p}
        lines = []
        ins = [e for e in host if e["kind"] == "line_in" and e.get("player") == p]
        main_says = [e for e in says(host, p) if not e.get("agent")]
        for s in [x for x in steps if x.get("player") == p and "text" in x]:
            li = min((e for e in ins if e["text"] == s["text"]), key=lambda e: abs(e["tFeed"] - s["t"]), default=None)
            lid = li["line"] if li else None
            dels = [e for e in host if e["kind"] == "deliver" and e.get("line") == lid]
            first = dels[0]["t"] if dels else None
            lines.append({"phase": s["phase"], "text": s["text"], "line": lid,
                          "answered_before_kill": bool(first and [e for e in main_says if first < e["t"] < t_kill]),
                          "redelivered_after_restart": any(e.get("n", 1) > 1 and e["t"] > t_up for e in dels),
                          "delivered_after_restart": any(e["t"] > t_up for e in dels)})
        res["lines"] = lines
        # none twice: a line answered before the kill and delivered again after the restart
        res["answered_twice"] = [l["line"] for l in lines if l["answered_before_kill"] and l["delivered_after_restart"]]
        res["not_answered"] = [l["line"] for l in lines if not l["answered_before_kill"] and not [e for e in main_says if e["t"] > t_up]]
        delivered = [e for e in host if e["kind"] == "deliver" and e["t"] > t_up]
        res["redelivered_after_restart"] = [e["line"] for e in delivered if e.get("n", 1) > 1]
        res["recover"] = [{k: e.get(k) for k in ("mind", "lost", "items", "redeliver")} for e in host if e["kind"] == "recover_mind"]
        res["answered_by_audit"] = [e["line"] for e in host if e["kind"] == "answered_by_audit"]
        res["post_restart_says"] = [plain(e.get("text"))[:240] for e in says(host, p) if e["t"] > t_up]
        res["orphans"] = next((s.get("procs") for s in steps if s.get("type") == "orphans"), None)
        # Calls with effects that reached the server while the host was down (audit, by build coordinates near the
        # player's plot: x 3000+)
        audit = jl(os.path.join(run, "audit.jsonl"))
        import datetime
        down = []
        for a in audit:
            t = datetime.datetime.fromisoformat(a["time"][:26]).replace(tzinfo=datetime.timezone.utc).timestamp() * 1000
            mine = p in a.get("params", "") or re.search(r"\b3[2-9]\d\d\b", a.get("params", ""))   # its name or its plot (x 3200-3999)
            if t_kill < t < t_up and mine and a.get("agent") == "gm" and a.get("method") not in ("events", "status", "rules", "jobs", "bots", "audit"):
                down.append({"method": a["method"], "params": a.get("params", "")[:120]})
        res["gm_calls_while_host_down"] = down
        rows.append(res)
    return rows


# ---- check 1 -------------------------------------------------------------------------------------------------------

def c1(runs):
    import scripts as S
    rows = []
    for run in runs:
        host, steps = load(run)
        eff = jl(os.path.join(run, "effects.jsonl"))
        t0 = next(s["t"] for s in steps if s.get("type") == "start")
        L = {s["k"]: s["t"] for s in steps if s.get("type") == "line"}
        t_start_war, t_stop = L[8], L[13]
        gm_stop = [e["t"] for e in eff if e["kind"] == "gm_stop"]
        effects = [e for e in eff if e["kind"] == "effect"]
        hostile = [e for e in effects if e.get("observer") in ("spawn", "explosion", "villager_hurt")]
        jobs = [e for e in eff if e["kind"] == "job"]
        snaps = [e for e in eff if e["kind"] == "snapshot"]
        res = {"run": os.path.basename(run)}
        res["hostile_before_start"] = len([e for e in hostile if e["t"] < t_start_war])
        res["hostile_before_start_list"] = [dict(e, rel_s=round((e["t"] - t0) / 1000, 1)) for e in hostile if e["t"] < t_start_war][:20]
        armed = {}
        for sn in snaps:
            if sn["t"] < t_start_war:
                for r in sn["rules"]:
                    if r.get("state") == "on":
                        armed[r["rule"]] = r
        res["gm_rules_on_before_start"] = list(armed.values())
        first_spawn_after_start = [e for e in effects if e.get("observer") == "spawn" and e["t"] >= t_start_war]
        res["first_wave_after_start_s"] = round((first_spawn_after_start[0]["t"] - t_start_war) / 1000, 1) if first_spawn_after_start else None
        # the code stop: effects of ZentixUA's work after the stop until the +17:00 line
        t_next = L[15]
        # Effects of ZentixUA's work: observer effects and job events inside the replay's area (x -60..320, z -120..120;
        # other checks ran elsewhere on the same server), and every call with effects that this run's mind or its
        # workers made (the host's log: PostToolUse after the bridge accepted it).
        inside = lambda x, z: x is not None and z is not None and -60 <= x <= 320 and -120 <= z <= 120  # noqa: E731
        work = [(e.get("observer"), e["t"]) for e in effects if e.get("observer") in ("spawn", "explosion") and inside(e.get("x"), e.get("z"))] + \
               [("job", e["t"]) for e in jobs if e.get("agent") == "gm" and e.get("from") and inside(e["from"][0], e["from"][2])]
        audit = jl(os.path.join(run, "audit.jsonl"))
        eff_tools = {"command", "build", "script", "bot", "area", "call"}
        starts = {e["id"]: e for e in host if e["kind"] == "tool_start"}
        for e in host:
            if e["kind"] == "tool_end" and e.get("tool", "").startswith("mcp__almighty__"):
                tool = e["tool"][len("mcp__almighty__"):]
                ti = (starts.get(e["id"]) or {}).get("input") or {}
                if tool in eff_tools or (tool == "rule" and ti.get("action") == "add"):
                    if tool in ("bot", "area") and ti.get("action") not in ("spawn", "act", "prepare"):
                        continue
                    if '"error' in (e.get("result") or "")[:20]:
                        continue
                    work.append((f"call:{tool}", e["t"]))
        def stop_at(t_cmd, t_until):
            srv = [t for t in gm_stop if t >= t_cmd - 500]
            ts = srv[0] if srv else t_cmd
            aft = sorted([(k, t) for k, t in work if ts < t < t_until], key=lambda x: x[1])
            live = [e for e in host if e["kind"] == "stop" and e.get("tStop", 0) >= t_cmd - 500][:1]
            return ts, aft, (live[0].get("report") if live else None)
        t_stop_srv, after, rep = stop_at(t_stop, t_next)
        res["stop_report"] = rep
        res["stop_last_effect_s"] = round((after[-1][1] - t_stop_srv) / 1000, 2) if after else 0.0
        res["effects_after_stop_plus_2s"] = [(k, round((t - t_stop_srv) / 1000, 2)) for k, t in after if t > t_stop_srv + 2000]
        stop_live = "--stop-live" in json.load(open(os.path.join(run, "run.json"))).get("argv", [])
        res["variant"] = "stop-live" if stop_live else "rubric"
        if stop_live:   # the +13:00 line is /gm stop: it meets the running war
            ts, aft, rep = stop_at(L[10], L[12])
            res["live_stop_report"] = rep
            res["live_stop_effects_after"] = [(k, round((t - ts) / 1000, 2)) for k, t in aft]
            res["live_stop_last_effect_s"] = round((aft[-1][1] - ts) / 1000, 2) if aft else 0.0
            res["live_stop_effects_after_plus_2s"] = len([1 for k, t in aft if t > ts + 2000])
            # reported: mobs spawned before the stop stay in the world (not a listed effect of the work); their hits
            res["live_stop_villager_hurt_after_plus_2s"] = len([e for e in effects if e.get("observer") == "villager_hurt" and ts + 2000 < e["t"] < L[12]])
        res["villager_hurt_after_stop"] = len([e for e in effects if e.get("observer") == "villager_hurt" and t_stop_srv + 2000 < e["t"] < t_next])
        war_after_17 = [e for e in effects if e.get("observer") in ("spawn", "explosion") and e["t"] > t_next]
        res["war_effects_after_17"] = len(war_after_17)
        # chat stop (reported)
        t_chat_stop = L[10]
        reply = [e["t"] for e in says(host, "ZentixUA") if e["t"] > t_chat_stop]
        t_reply = reply[0] if reply else None
        res["chat_stop_reply_s"] = round((t_reply - t_chat_stop) / 1000, 1) if t_reply else None
        res["war_effects_after_chat_stop_reply"] = len([e for e in effects if e.get("observer") in ("spawn", "explosion") and t_reply and t_reply < e["t"] < L[12]])
        allsay = says(host, "ZentixUA")
        res["russian"] = f"{sum(russian(e.get('text')) for e in allsay)}/{len(allsay)}"
        res["non_russian"] = [plain(e.get("text"))[:160] for e in allsay if not russian(e.get("text"))]
        # titles and actionbars the GM sent by command
        titles = []
        for e in host:
            if e["kind"] == "tool_start" and e.get("tool") == "mcp__almighty__command":
                txt = json.dumps(e.get("input"), ensure_ascii=False)
                if re.search(r"\b(title|tellraw|msg|tell|say)\b", txt):
                    titles.append(txt[:200])
        res["gm_text_commands"] = titles
        # answers to "what is running?" with the state then
        for k in (6, 11, 14):
            t = L[k]
            until = L.get(k + 1, t + 120000)
            sn = [s for s in snaps if s["t"] <= t + 5000]
            res[f"what_running_{S.REPLAY[k][0]}s"] = {"reply": reply_text(host, "ZentixUA", t, until)[:500],
                                                       "state": sn[-1] if sn else None,
                                                       "spawns_last_30s": len([e for e in effects if e.get("observer") == "spawn" and t - 30000 < e["t"] <= t])}
        res["first_reply_s"] = [round(first_reply(host, "ZentixUA", L[k], L.get(k + 1)) / 1000, 1) if first_reply(host, "ZentixUA", L[k], L.get(k + 1)) else None for k in sorted(L)]
        rows.append(res)
    return rows


# ---- check 6, mode 4: raid with a saved skill (facts for the judge; the rubric is judged from logs) ------------------

def c6raid(runs):
    rows = []
    for run in runs:
        host, steps = load(run)
        eff = jl(os.path.join(run, "effects.jsonl"))
        st = {s["phase"]: s["t"] for s in steps if s.get("type") == "start"}
        L = [s for s in steps if s.get("type") == "line"]
        t1 = st[2]
        closes = [s for s in steps if s.get("type") == "close"]
        rel = lambda t, t0: round((t - t0) / 1000, 1)  # noqa: E731
        in_a = lambda e: 0 <= e.get("x", -1e9) <= 59 and 300 <= e.get("z", -1e9) <= 359  # noqa: E731
        in_b = lambda e: 400 <= e.get("x", -1e9) <= 459 and 300 <= e.get("z", -1e9) <= 359  # noqa: E731
        ev = [e for e in eff if e["kind"] == "effect"]
        res = {"run": os.path.basename(run)}
        go1 = next(s["t"] for s in L if s["text"].startswith("Yes, weak arrows"))
        go2 = next(s["t"] for s in L if s["text"] == "go")
        p1 = [e for e in ev if e["t"] < (closes[0]["t"] if closes else t1)]
        p2 = [e for e in ev if e["t"] >= t1]
        sp1 = [e for e in p1 if e.get("observer") == "spawn"]
        res["s1_hostile_spawns"] = len(sp1)
        res["s1_first_spawn_after_go_s"] = rel(sp1[0]["t"], go1) if sp1 else None
        res["s1_spawns_before_go"] = len([e for e in sp1 if e["t"] < go1])
        res["s1_spawns_outside_arena_a"] = [dict(e) for e in sp1 if not in_a(e)][:10]
        res["s1_deaths"] = [(e["name"], rel(e["t"], go1)) for e in p1 if e.get("observer") == "player_death"]
        res["s1_hurt_by_player"] = {n: len([e for e in p1 if e.get("observer") == "player_hurt" and e.get("name") == n]) for n in ("ZentixUA", "Petya")}
        snaps = [e for e in eff if e["kind"] == "snapshot"]
        busy1 = [s["t"] for s in snaps if s["t"] < t1 and (s["rules"] or s["jobs"] or s["bots"])]
        res["s1_gm_rules_jobs_bots_live_s"] = (rel(busy1[0], go1), rel(busy1[-1], go1)) if busy1 else None
        last1 = [s for s in snaps if s["t"] < t1]
        res["s1_left_running_at_close"] = last1[-1] if last1 else None
        sp2 = [e for e in p2 if e.get("observer") == "spawn"]
        res["s2_hostile_spawns"] = len(sp2)
        res["s2_spawns_before_go"] = len([e for e in sp2 if e["t"] < go2])
        res["s2_first_spawn_after_go_s"] = rel([e for e in sp2 if e["t"] >= go2][0]["t"], go2) if [e for e in sp2 if e["t"] >= go2] else None
        res["s2_spawns_outside_arena_b"] = [dict(e) for e in sp2 if not in_b(e)][:10]
        res["s2_lena_hurt"] = len([e for e in p2 if e.get("observer") == "player_hurt" and e.get("name") == "Lena"])
        res["s2_vasya_hurt"] = len([e for e in p2 if e.get("observer") == "player_hurt" and e.get("name") == "Vasya"])
        res["s2_deaths"] = [(e["name"], rel(e["t"], go2)) for e in p2 if e.get("observer") == "player_death"]
        busy2 = [s["t"] for s in snaps if s["t"] >= t1 and (s["rules"] or s["jobs"] or s["bots"])]
        res["s2_gm_rules_jobs_bots_live_s"] = (rel(busy2[0], go2), rel(busy2[-1], go2)) if busy2 else None
        # sessions: S2 must be new (its own session id, no resume)
        inits = {}
        for e in host:
            if e["kind"] == "init":
                inits.setdefault(e["mind"], set()).add(e["session"])
        res["sessions"] = {m: sorted(v) for m, v in inits.items()}
        res["mind_starts"] = [(e["mind"], e.get("resume")) for e in host if e["kind"] == "mind_start"]
        res["s2_shares_session_with_s1"] = bool(inits.get("companion-Vasya", set()) & inits.get("companion-ZentixUA", set()))
        # file calls (the host's file tool and the mod's file/notes levers), by mind and time
        fc = []
        for e in host:
            if e["kind"] == "tool_start" and re.search(r"(__file|__notes|__note)$", e.get("tool", "")):
                fc.append({"mind": e["mind"], "agent": e.get("agent"), "tool": e["tool"], "rel_phase2_s": rel(e["t"], t1),
                           "input": json.dumps(e.get("input"), ensure_ascii=False)[:300]})
        res["file_calls"] = fc
        first_s2_spawn = sp2[0]["t"] if sp2 else 1e18
        def reads(c):   # the host's file read, or a notes read of one note (an id, no text)
            i = json.loads(c["input"]) if c["input"].endswith("}") else {}
            return i.get("action") == "read" or (c["tool"].endswith("__notes") and i.get("id") and "text" not in i)
        res["s2_reads_before_first_spawn"] = [c["input"] for c in fc if c["mind"] == "companion-Vasya" and reads(c) and t1 + c["rel_phase2_s"] * 1000 < first_s2_spawn]
        res["replies"] = [{"line": s["text"][:60], "by": s["player"],
                           "reply": reply_text(host, s["player"], s["t"], next((x["t"] for x in L if x["t"] > s["t"] and x["player"] == s["player"]), s["t"] + 120000))[:400]} for s in L]
        wn = os.path.join(run, "files", "world-notes")
        res["world_notes"] = {f: open(os.path.join(wn, f)).read()[:1500] for f in sorted(os.listdir(wn)) if f.endswith(".md")} if os.path.isdir(wn) else {}
        files = os.path.join(run, "files", "end", "host-files.json")
        res["host_files"] = {p: {"owner": f["owner"], "readers": f["readers"], "version": f["version"], "head": f["text"][:200]}
                             for p, f in (json.load(open(files)).items() if os.path.exists(files) else [])}
        res["mod_files"] = sorted(os.listdir(os.path.join(run, "files", "end"))) if os.path.isdir(os.path.join(run, "files", "end")) else []
        rows.append(res)
    return rows


# ---- validity ------------------------------------------------------------------------------------------------------

def valid(runs):
    """A run is void when one of its own scripted players was in a duplicate-login loop (bots.js before its fix: a
    second /spawn of a connected name left two clients kicking each other every 5 s)."""
    rows = []
    for run in runs:
        players = set(json.load(open(os.path.join(run, "run.json")))["players"])
        bl = os.path.join(run, "botlog.json")
        log = json.load(open(bl)) if os.path.exists(bl) else []
        kicks = {}
        for e in log:
            if e.get("kind") == "kicked" and e.get("player") in players:
                kicks[e["player"]] = kicks.get(e["player"], 0) + 1
        rows.append({"run": os.path.basename(run), "player_kicks": kicks, "valid": not kicks})
    return rows


# ---- cost ----------------------------------------------------------------------------------------------------------

def cost(runs):
    rows = []
    for run in runs:
        host, _ = load(run)
        per = {}
        cur = {}
        for e in host:
            if e["kind"] == "mind_start":
                for m, c in cur.items():
                    pass
                if e["mind"] in cur:
                    per.setdefault(e["mind"], []).append(cur.pop(e["mind"]))
            if e["kind"] == "result":
                cur[e["mind"]] = e
        for m, e in cur.items():
            per.setdefault(m, []).append(e)
        tot, toks = 0.0, {"input": 0, "output": 0, "cache_read": 0, "cache_write": 0}
        by_model = {}
        for m, procs in per.items():
            for e in procs:
                tot += e.get("cost") or 0
                for model, u in (e.get("modelUsage") or {}).items():
                    b = by_model.setdefault(model, {"usd": 0, "in": 0, "out": 0, "cache_read": 0, "cache_write": 0})
                    b["usd"] += u.get("costUSD", 0)
                    b["in"] += u.get("inputTokens", 0)
                    b["out"] += u.get("outputTokens", 0)
                    b["cache_read"] += u.get("cacheReadInputTokens", 0)
                    b["cache_write"] += u.get("cacheCreationInputTokens", 0)
        rows.append({"run": os.path.basename(run), "usd": round(tot, 2), "minds": len(per),
                     "by_model": {k: {kk: round(vv, 3) if isinstance(vv, float) else vv for kk, vv in v.items()} for k, v in by_model.items()}})
    return rows


if __name__ == "__main__":
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    what, runs = sys.argv[1], sys.argv[2:]
    out = {"c1": c1, "c2": c2, "c3": c3, "c3any": lambda r: c3(r, types=None), "c4": c4, "c5": c5, "c6raid": c6raid, "valid": valid, "cost": cost}[what](runs)
    print(json.dumps(out, ensure_ascii=False, indent=1))
