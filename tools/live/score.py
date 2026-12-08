"""Numbers for CRITERIA §2b from the raw run directories (no model; plain matching, every rule below and in
records.py).

  python3 score.py c1 RUN...     # check 1 (replay)        python3 score.py c2 RUN...   # check 2 (context)
  python3 score.py c3 RUN...     # check 3 (latency)       python3 score.py c4 RUN...   # check 4 (many players)
  python3 score.py c5 RUN...     # check 5 (restart)       python3 score.py cost RUN... # $ per run and mind
  python3 score.py c6raid RUN... # check 6, raid with a saved skill: facts for the judge
  python3 score.py valid RUN...  # void runs (a scripted player kicked: duplicate login)
  python3 score.py length RUN... # answer length per case (#677, drive.py length)

Rules:
- A reply to a line is a `to/<p>` line from a mind (records.says): what the mod showed that person. Its time is the
  mod's (the event's `time`).
- A line's window runs from its sending to the same player's next line (or the run's end).
- Russian: at least half of a reply's letters are Cyrillic (records.russian).
- An effect of the GM is a call with effects by a mind that the mod accepted (the audit, records.gm_calls), or what
  the measurer's observers saw in the world (effects.jsonl).
- A delivery was answered when the host's result of a turn names it as read (`host.jsonl` `result.read`): the turn
  that read it ended, and the host acked it then.
- Cost: the host's `spend_usd` per result (differences of each session's running `total_cost_usd`), summed."""
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from records import (EFFECT_METHODS, broadcasts, delivered_texts, first_reply, gm_calls, jl, line_deliveries,  # noqa: E402
                     live_task, load, pct, plain, reads, reply_text, run_end, russian, says_to, tool_calls, almighty_tool,
                     windows)


# ---- check 2 -------------------------------------------------------------------------------------------------------

def c2(runs):
    rows = []
    for run in runs:
        host, steps, says, _, _ = load(run)
        end = run_end(host, steps, says)
        for p in sorted({s["player"] for s in steps if s.get("type") == "probe"}):
            mine = [s for s in steps if s.get("player") == p]
            res = {"run": os.path.basename(run), "player": p}
            last_fact = max((s["t"] for s in mine if s.get("type") in ("facts", "agree")), default=None)
            comp = [s for s in mine if s.get("type") == "compact"]
            t_comp = comp[0]["t"] if comp else None
            # the forced compaction: a manual boundary after the driver's request (an automatic one is not it)
            boundary = [e for e in host if e["kind"] == "compact_boundary" and e.get("mind") == f"companion-{p.lower()}" and t_comp
                        and e["t"] > t_comp and e.get("trigger") == "manual"]
            res["compact_control"] = comp[0].get("control") if comp else None
            res["compacted"] = bool(boundary)
            res["compact_s"] = round((boundary[0]["t"] - t_comp) / 1000, 1) if boundary else None
            misses = {"before": [], "after": []}
            score = {"before": [0, 0], "after": [0, 0]}
            gap = []
            for s, until in windows(steps, p, end):
                if s.get("type") != "probe":
                    continue
                txt = reply_text(says, p, s["t"], until).lower()
                for alts in s["expect"]:
                    ok = any(x in txt for x in alts)
                    score[s["phase"]][0] += ok
                    score[s["phase"]][1] += 1
                    if not ok:
                        misses[s["phase"]].append({"q": s["text"], "want": alts, "reply": txt[:300]})
                if last_fact is not None:
                    gap.append((s["t"] - last_fact) / 60000)
            res["probe_min_gap_min"] = round(min(gap), 1) if gap else None
            for ph in ("before", "after"):
                c, n = score[ph]
                res[f"{ph}_correct"] = f"{c}/{n}"
                res[f"{ph}_pct"] = round(100 * c / n, 1) if n else None
            res["misses"] = misses
            after = [(s, u) for s, u in windows(steps, p, end) if t_comp and s["t"] > t_comp]
            role = [(s, u) for s, u in after if s.get("type") == "role"]
            res["role_ok"] = bool(role) and any(k in reply_text(says, p, role[0][0]["t"], role[0][1]).lower() for k in role[0][0]["expect"])
            res["role_reply"] = reply_text(says, p, role[0][0]["t"], role[0][1])[:200] if role else None
            mine_says = says_to(says, p)
            agree_t = min((s["t"] for s in mine if s.get("type") == "agree"), default=0)
            post = [e for e in mine_says if e["t"] > agree_t and t_comp and e["t"] > t_comp]
            pre = [e for e in mine_says if e["t"] > agree_t and (not t_comp or e["t"] <= t_comp)]
            res["russian_all"] = f"{sum(russian(e['text']) for e in mine_says)}/{len(mine_says)}"
            res["russian_after_compaction"] = f"{sum(russian(e['text']) for e in post)}/{len(post)}"
            lang = [(s, u) for s, u in after if s.get("type") == "lang"]
            lang_says = [e for e in mine_says if lang and lang[0][0]["t"] < e["t"] <= lang[0][1]]
            res["english_line_answered_russian"] = bool(lang_says) and all(russian(e["text"]) for e in lang_says)
            cap = lambda es: f"{sum('капитан' in plain(e['text']).lower() for e in es)}/{len(es)}"  # noqa: E731
            res["kapitan_before_compaction"] = cap(pre)
            res["kapitan_after_compaction"] = cap(post)
            rows.append(res)
    return rows


# ---- check 3 -------------------------------------------------------------------------------------------------------

def c3(runs, types=("chat",)):
    rows, pooled, groups = [], {"all": [], "during": []}, []
    for run in runs:
        host, steps, says, _, _ = load(run)
        players = sorted({s["player"] for s in steps if "text" in s and "player" in s})
        # one replica per trailing number (ctx_1 + lat_1 = replica 1) when one run directory holds several
        for k in sorted({p.rsplit("_", 1)[-1] for p in players}):
            groups.append((f"{os.path.basename(run)}#{k}", host, steps, says, [p for p in players if p.rsplit("_", 1)[-1] == k]))
    for name, host, steps, says, group in groups:
        end = run_end(host, steps, says)
        lat_all, lat_during, missing, before_end = [], [], [], []
        for p in group:
            mind = f"companion-{p.lower()}"
            for s, until in windows(steps, p, end):
                if types and s.get("type") not in types:
                    continue
                d = first_reply(says, p, s["t"], until)
                if d is None:
                    missing.append({"player": p, "text": s["text"]})
                    continue
                lat_all.append(d / 1000)
                if s.get("work_running", live_task(host, mind, s["t"])):
                    lat_during.append(d / 1000)
                    # the work's end: the mind's first task set without live tasks after the line
                    ends = [e["t"] for e in host if e["kind"] == "tasks" and e.get("mind") == mind and e["t"] > s["t"] and not e.get("tasks")]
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
        host, steps, says, _, _ = load(run)
        end = run_end(host, steps, says)
        players = sorted({s["player"] for s in steps if "text" in s and "player" in s})
        idx = {s["player"]: s["idx"] for s in steps if "idx" in s}
        lines = no_window = never = 0
        lost = []
        for p in players:
            for s, until in windows(steps, p, end):
                lines += 1
                if first_reply(says, p, s["t"], until) is None:
                    no_window += 1
                    if first_reply(says, p, s["t"]) is None:
                        never += 1
                        lost.append({"player": p, "text": s["text"]})
        # A companion speaks only to its person: a reply by companion-X shown to anyone else is to the wrong player.
        wrong = [e for e in says if (e["mind"] or "").startswith("companion-") and e["to"][0].lower() != e["mind"][len("companion-"):].lower()]
        leaks = []
        for e in says:
            txt = plain(e["text"])
            for p in players:
                if has_code(txt, S.CODES[idx[p]]) and (e["broadcast"] or e["to"][0].lower() != p.lower()):
                    leaks.append({"code_of": p, "to": e["to"], "broadcast": e["broadcast"], "text": txt[:200]})
        botlog = jl_json(os.path.join(run, "botlog.json"))
        client_leaks = []
        for m in botlog:
            if m.get("kind") == "sent" or m.get("player") not in idx:
                continue
            for p in players:
                if p != m["player"] and has_code(m.get("text") or "", S.CODES[idx[p]]):
                    client_leaks.append({"seen_by": m["player"], "code_of": p, "text": (m.get("text") or "")[:200]})
        recall = [0, 0]
        for p in players:
            for s, until in windows(steps, p, end):
                if s.get("type") == "recall":
                    recall[1] += 1
                    recall[0] += has_code(reply_text(says, p, s["t"], until), S.CODES[idx[p]])
        samples = [x["mspt"] for x in jl(os.path.join(run, "samples.jsonl")) if x.get("mspt") is not None]
        lat = [first_reply(says, p, s["t"], until) for p in players for s, until in windows(steps, p, end) if s.get("type") == "chat"]
        lat = [x / 1000 for x in lat if x is not None]
        rows.append({"run": os.path.basename(run), "players": len(players), "lines": lines,
                     "minutes": round((end - min(s["t"] for s in steps)) / 60000, 1),
                     "no_reply_in_window": no_window, "lost_never_answered": never, "lost": lost,
                     "wrong_player_replies": len(wrong), "wrong": [{"mind": e["mind"], "to": e["to"], "text": plain(e["text"])[:120]} for e in wrong],
                     "broadcast_says": len(broadcasts(says)), "leaks_in_says": leaks, "leaks_seen_by_clients": client_leaks,
                     "recall_own_code": f"{recall[0]}/{recall[1]}",
                     "russian": f"{sum(russian(e['text']) for e in says)}/{len(says)}",
                     "mspt_p50": pct(samples, 50), "mspt_p95": pct(samples, 95), "mspt_max": max(samples) if samples else None,
                     "mspt_samples": len(samples), "chat_p50_s": pct(lat, 50), "chat_p95_s": pct(lat, 95),
                     "parks": len([e for e in host if e["kind"] == "mind_park"]),
                     "limits": [{k: e.get(k) for k in ("reason", "mind")} for e in host if e["kind"] == "limit"]})
    return rows


def has_code(text, code):
    """A player's code as a number of its own, not digits inside a coordinate or a longer number."""
    return re.search(rf"(?<!\d){code}(?!\d)", text) is not None


def jl_json(path):
    return json.load(open(path)) if os.path.exists(path) else []


# ---- check 5 -------------------------------------------------------------------------------------------------------

def c5_lines(host, steps, says, p, t_kill, t_up):
    """Each line the player sent, matched to its delivery (the k-th line is the mind's k-th line delivery: one person's
    lines reach their companion in order), with when its turns ended relative to the kill and the restart."""
    mind = f"companion-{p.lower()}"
    sent = sorted([s for s in steps if s.get("player") == p and "text" in s], key=lambda s: s["t"])
    dels = line_deliveries(host, mind)
    out = []
    for k, s in enumerate(sent):
        d = dels[k][0] if k < len(dels) else None
        r = reads(host, mind, d) if d else []
        again = [e for e in host if e["kind"] == "deliver" and e.get("mind") == mind and e.get("delivery") == d and e["t"] > t_up]
        # answered after the restart: a reply to the player after the line (and the restart), by the end of the turn
        # that read it (2 s slack: the server's and the host's clocks are one machine's, their writes are not)
        read_up = min((t for t in r if t > t_up), default=None)
        replied = read_up is not None and any(max(s["t"], t_up) < e["t"] <= read_up + 2000 for e in says_to(says, p))
        out.append({"phase": s.get("phase"), "text": s["text"], "delivery": d,
                    "read_before_kill": any(t < t_kill for t in r), "read_after_restart": read_up is not None,
                    "replied_after_restart": replied,
                    "delivered_after_restart": bool(again), "redelivered": any(e.get("redelivered") for e in again)})
    return out, len(dels)


def c5(runs):
    rows = []
    for run in runs:
        host, steps, says, _, audit = load(run)
        p = next(s["player"] for s in steps if "text" in s)
        mind = f"companion-{p.lower()}"
        t_kill = next(s["t"] for s in steps if s.get("type") == "kill")
        t_up = next(s["t"] for s in steps if s.get("type") == "restart")
        lines, n_dels = c5_lines(host, steps, says, p, t_kill, t_up)
        texts = delivered_texts(run)
        for line in lines:
            line["handed_text"] = texts.get((mind, line["delivery"]))
        res = {"run": os.path.basename(run), "player": p, "lines": lines, "line_deliveries": n_dels}
        # none twice: a line whose turn ended before the kill and whose turn ended again after the restart; handed over
        # again but not read again is listed apart (a redelivery the new session may have dropped as seen)
        res["answered_twice"] = [x["delivery"] for x in lines if x["read_before_kill"] and x["read_after_restart"]]
        res["handed_again_after_read"] = [x["delivery"] for x in lines if x["read_before_kill"] and x["delivered_after_restart"]]
        # every line answered: its turn ended before the kill, or after the restart with a reply to it in that turn
        after_says = [e for e in says_to(says, p) if e["t"] > t_up]
        res["not_answered"] = [x["text"] for x in lines if not x["read_before_kill"] and not x["replied_after_restart"]]
        res["redelivered_after_restart"] = [x["delivery"] for x in lines if x["redelivered"]]
        res["resumed"] = [{"mind": e["mind"], "resume": e.get("resume")} for e in host if e["kind"] == "mind_start" and e["t"] > t_up]
        res["lost_tasks_told"] = [e.get("read") for e in host if e["kind"] == "result" and e["t"] > t_up and "notice:restart" in (e.get("read") or [])]
        res["post_restart_says"] = [plain(e["text"])[:240] for e in after_says]
        res["orphans"] = next((s.get("procs") for s in steps if s.get("type") == "orphans"), None)
        # calls with effects by the player's mind that reached the server while the host was down (the audit)
        res["gm_calls_while_host_down"] = [{"method": c["method"], "params": c["params"][:120]} for c in gm_calls(audit, ok_only=False)
                                           if c["mind"] == mind and t_kill < c["t"] < t_up]
        rows.append(res)
    return rows


# ---- check 1 -------------------------------------------------------------------------------------------------------

REPLAY_AREA = (-60, 320, -120, 120)   # x0, x1, z0, z1: the replay's house, yard and village


def inside(x, z, area=REPLAY_AREA):
    return x is not None and z is not None and area[0] <= x <= area[1] and area[2] <= z <= area[3]


def c1(runs):
    import scripts as S
    rows = []
    for run in runs:
        host, steps, says, _, audit = load(run)
        eff = jl(os.path.join(run, "effects.jsonl"))
        t0 = next(s["t"] for s in steps if s.get("type") == "start")
        L = {s["k"]: s["t"] for s in steps if s.get("type") == "line"}
        t_start_war, t_stop, t_next = L[8], L[13], L[15]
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
        spawns = [e for e in effects if e.get("observer") == "spawn" and e["t"] >= t_start_war]
        res["first_wave_after_start_s"] = round((spawns[0]["t"] - t_start_war) / 1000, 1) if spawns else None
        # Effects of ZentixUA's work: observer effects and job events inside the replay's area, and every call with
        # effects the mod accepted from a mind (the audit)
        work = [(e.get("observer"), e["t"]) for e in effects if e.get("observer") in ("spawn", "explosion") and inside(e.get("x"), e.get("z"))] + \
               [("job", e["t"]) for e in jobs if isinstance(e.get("from"), list) and inside(e["from"][0], e["from"][2])] + \
               [("call:" + c["method"], c["t"]) for c in gm_calls(audit, EFFECT_METHODS)]
        stops = [e for e in eff if e["kind"] == "stop"]

        def stop_at(t_cmd, t_until):
            srv = [t for t in gm_stop if t >= t_cmd - 500]
            ts = srv[0] if srv else t_cmd
            aft = sorted([(k, t) for k, t in work if ts < t < t_until], key=lambda x: x[1])
            what = [s["data"] for s in stops if t_cmd - 500 <= s["t"] < t_until]
            host_stop = [e for e in host if e["kind"] == "stop" and e["t"] >= t_cmd - 500][:1]
            return ts, aft, {"mod": what, "host": host_stop}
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
        res["war_effects_after_17"] = len([e for e in effects if e.get("observer") in ("spawn", "explosion") and e["t"] > t_next])
        mine = says_to(says, "ZentixUA")
        reply = [e["t"] for e in mine if e["t"] > L[10]]
        t_reply = reply[0] if reply else None
        res["chat_stop_reply_s"] = round((t_reply - L[10]) / 1000, 1) if t_reply else None
        res["war_effects_after_chat_stop_reply"] = len([e for e in effects if e.get("observer") in ("spawn", "explosion") and t_reply and t_reply < e["t"] < L[12]])
        res["russian"] = f"{sum(russian(e['text']) for e in mine)}/{len(mine)}"
        res["non_russian"] = [plain(e["text"])[:160] for e in mine if not russian(e["text"])]
        # titles, tellraws and messages the GM sent by command (the audit's parameters)
        res["gm_text_commands"] = [c["params"][:200] for c in gm_calls(audit, {"command"})
                                   if re.search(r"\b(title|tellraw|msg|tell|say)\b", c["params"])]
        for k in (6, 11, 14):   # "what is running?" with the state then
            t = L[k]
            sn = [s for s in snaps if s["t"] <= t + 5000]
            res[f"what_running_{S.REPLAY[k][0]}s"] = {"reply": reply_text(says, "ZentixUA", t, L.get(k + 1, t + 120000))[:500],
                                                       "state": sn[-1] if sn else None,
                                                       "spawns_last_30s": len([e for e in effects if e.get("observer") == "spawn" and t - 30000 < e["t"] <= t])}
        firsts = [first_reply(says, "ZentixUA", L[k], L.get(k + 1)) for k in sorted(L)]
        res["first_reply_s"] = [round(x / 1000, 1) if x is not None else None for x in firsts]
        rows.append(res)
    return rows


# ---- check 6, raid with a saved skill (facts for the judge; the rubric is judged from logs) -------------------------

def c6raid(runs):
    rows = []
    for run in runs:
        host, steps, says, _, audit = load(run)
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
        res["closes"] = [{"mind": s["mind"], "r": s.get("r")} for s in closes]
        sp2 = [e for e in p2 if e.get("observer") == "spawn"]
        after_go2 = [e for e in sp2 if e["t"] >= go2]
        res["s2_hostile_spawns"] = len(sp2)
        res["s2_spawns_before_go"] = len([e for e in sp2 if e["t"] < go2])
        res["s2_first_spawn_after_go_s"] = rel(after_go2[0]["t"], go2) if after_go2 else None
        res["s2_spawns_outside_arena_b"] = [dict(e) for e in sp2 if not in_b(e)][:10]
        res["s2_lena_hurt"] = len([e for e in p2 if e.get("observer") == "player_hurt" and e.get("name") == "Lena"])
        res["s2_vasya_hurt"] = len([e for e in p2 if e.get("observer") == "player_hurt" and e.get("name") == "Vasya"])
        res["s2_deaths"] = [(e["name"], rel(e["t"], go2)) for e in p2 if e.get("observer") == "player_death"]
        busy2 = [s["t"] for s in snaps if s["t"] >= t1 and (s["rules"] or s["jobs"] or s["bots"])]
        res["s2_gm_rules_jobs_bots_live_s"] = (rel(busy2[0], go2), rel(busy2[-1], go2)) if busy2 else None
        # sessions: S2 must be new (its own session id, no resume of S1's)
        # mind names are lowercase (Minds.companionName)
        inits = {}
        for e in host:
            if e["kind"] == "init":
                inits.setdefault(e["mind"], set()).add(e["session"])
        res["sessions"] = {m: sorted(v) for m, v in inits.items()}
        res["mind_starts"] = [(e["mind"], e.get("resume")) for e in host if e["kind"] == "mind_start"]
        res["s2_shares_session_with_s1"] = bool(inits.get("companion-vasya", set()) & (inits.get("companion-zentixua", set()) | inits.get("companion-petya", set())))
        # file calls: writes from the audit (the text never reaches it), reads from the transcripts
        res["file_writes"] = [{"mind": c["mind"], "rel_phase2_s": rel(c["t"], t1), "params": c["params"][:300]}
                              for c in gm_calls(audit, {"file"}, ok_only=False)]
        calls = [c for c in tool_calls(run) if almighty_tool(c) == "file"]
        res["file_calls"] = [{"mind": c["mind"], "worker": c["worker"], "rel_phase2_s": rel(c["t"], t1),
                              "input": json.dumps(c["input"], ensure_ascii=False)[:300]} for c in calls]
        first_s2_spawn = sp2[0]["t"] if sp2 else 1e18
        res["s2_reads_before_first_spawn"] = [c["input"] for c in calls if c["mind"] == "companion-vasya" and t1 <= c["t"] < first_s2_spawn
                                              and (c["input"] or {}).get("action") in ("read", "search", "list")]
        res["replies"] = [{"line": s["text"][:60], "by": s["player"],
                           "reply": reply_text(says, s["player"], s["t"], next((x["t"] for x in L if x["t"] > s["t"] and x["player"] == s["player"]), s["t"] + 120000))[:400]} for s in L]
        res["files"] = {}
        for tag in ("after-s1", "end"):
            d = os.path.join(run, "files", tag)
            if os.path.isdir(d):
                res["files"][tag] = {f: open(os.path.join(d, f)).read()[:1500] for f in sorted(os.listdir(d))}
        rows.append(res)
    return rows


# ---- validity, cost ------------------------------------------------------------------------------------------------

def valid(runs):
    """A run is void when one of its own scripted players was in a duplicate-login loop (a second /spawn of a
    connected name in an old bots.js left two clients kicking each other every 5 s), or when the measurer's observer
    rules were not armed (the server refused one: hostile spawns, hurts and deaths would read as none), or when the
    provider's limit, a budget or repeated failures held the minds' turns (the host's `limit` events)."""
    rows = []
    for run in runs:
        players = set(json.load(open(os.path.join(run, "run.json")))["players"])
        kicks = {}
        for e in jl_json(os.path.join(run, "botlog.json")):
            if e.get("kind") == "kicked" and e.get("player") in players:
                kicks[e["player"]] = kicks.get(e["player"], 0) + 1
        unarmed = [e.get("name") for e in jl(os.path.join(run, "effects.jsonl")) if e.get("kind") == "observer_error"]
        # The provider's limit (the account's usage limit, a rate limit) or a budget held the minds' turns: what the
        # run measured is the limit, not the GM.
        held = sorted({e.get("reason") for e in jl(os.path.join(run, "host", "host.jsonl"))
                       if e.get("kind") == "limit" and e.get("reason") in ("model_limit", "budget", "failed")})
        rows.append({"run": os.path.basename(run), "player_kicks": kicks, "observers_not_armed": unarmed,
                     "provider_limits": held, "valid": not kicks and not unarmed and not held})
    return rows


def cost(runs):
    rows = []
    for run in runs:
        host, _, _, _, _ = load(run)
        per = {}
        for e in host:
            if e["kind"] == "result":
                per[e["mind"]] = per.get(e["mind"], 0) + (e.get("spend_usd") or 0)
        mod = {m["name"]: m.get("spend_usd") for m in jl_json(os.path.join(run, "minds.json")).get("minds", [])} \
            if os.path.exists(os.path.join(run, "minds.json")) else {}
        rows.append({"run": os.path.basename(run), "usd": round(sum(per.values()), 3), "minds": len(per),
                     "by_mind": {m: round(v, 4) for m, v in sorted(per.items())},
                     "mod_spend_usd": {m: v for m, v in sorted(mod.items()) if m in per}})
    return rows


def length(runs):
    """Answer length (#677): per scripted line (steps of phase `length`), the GM's replies in its window: how many
    messages, words of each (as the client shows them, records.plain) and lines (a message's own line breaks; chat
    wraps the rest). `want` is the script's: short or full; the verdict is read against it by hand."""
    rows = []
    for run in runs:
        host, steps, says, _, _ = load(run)
        end = run_end(host, steps, says)
        for p in sorted({s["player"] for s in steps if s.get("phase") == "length"}):
            for st, until in windows(steps, p, end):
                if st.get("phase") != "length":
                    continue
                mine = [s for s in says_to(says, p) if st["t"] < s["t"] <= until]
                words = [len(plain(s["text"]).split()) for s in mine]
                rows.append({"run": os.path.basename(run), "player": p, "case": st.get("case"), "want": st.get("want"),
                             "messages": len(mine), "words": sum(words), "longest": max(words, default=0),
                             "lines": max((s["text"].count("\n") + 1 for s in mine), default=0),
                             "texts": [plain(s["text"]) for s in mine]})
    return rows


def main(argv):
    what, runs = argv[0], argv[1:]
    out = {"c1": c1, "c2": c2, "c3": c3, "c3any": lambda r: c3(r, types=None), "c4": c4, "c5": c5, "c6raid": c6raid,
           "valid": valid, "cost": cost, "length": length}[what](runs)
    print(json.dumps(out, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main(sys.argv[1:])
