"""Facts for the judge of check 6's composed modes (modes.py runs), per rubric item; no model, plain reading of logs.

  python3 modes_score.py RUN...        # JSON per run: lines and replies, GM talk, effects, player states

Times are seconds from the run's start (`start` step). A reply to a line is every GM line shown to that player (to
them alone or to many) from the line until that player's next line (max 120 s). GM talk by command (tellraw, title,
msg) is listed too. Calls with effects come from the audit (every mind; a mind's subagents act with its token),
reads from Claude Code's transcripts (`worker`: a subagent's)."""
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from records import almighty_tool, gm_calls, jl, load, plain, run_end, russian, says, tool_calls  # noqa: E402

EFFECT_METHODS = {"command", "build", "script", "bot.spawn", "bot.act", "bot.remove", "area.prepare", "area.release",
                  "rule.add", "rule.remove", "undo", "file", "mind.open", "mind.close", "scope.stop"}


def rel(t, t0):
    return round((t - t0) / 1000, 1)


def mode_facts(run):
    host, steps, said, events, audit = load(run)
    t0 = next(s["t"] for s in steps if s.get("type") == "start")
    mode = next(s["mode"] for s in steps if s.get("type") == "start")
    end = run_end(host, steps, said)
    res = {"run": os.path.basename(run), "mode": mode}
    lines = []
    human = sorted([s for s in steps if s.get("type") in ("line", "stop", "click", "chat")], key=lambda s: s["t"])
    for s in human:
        p = s["player"]
        nxt = [x["t"] for x in human if x["player"] == p and x["t"] > s["t"] and x.get("type") in ("line", "stop")]
        until = min([nxt[0] if nxt else end, s["t"] + 120000])
        rep = [e for e in said if s["t"] < e["t"] <= until and p.lower() == e["to"][0].lower()] if s["type"] in ("line", "stop") else []
        lines.append({"at": rel(s["t"], t0), "player": p, "type": s["type"],
                      "text": s.get("text") or s.get("chat") or (s.get("click") or {}).get("label") or "/gm stop",
                      "click": s.get("click"), "first_reply_s": rel(rep[0]["t"], s["t"]) if rep else None,
                      "replies": [{"t": rel(e["t"], t0), "mind": e["mind"], "broadcast": e["broadcast"],
                                   "text": plain(e["text"])[:400]} for e in rep]})
    res["lines"] = lines
    shown = {}
    for e in said:   # each line once, with everyone it was shown to
        k = (e["mind"], e["text"], e["t"] // 2000)
        shown.setdefault(k, {"t": rel(e["t"], t0), "mind": e["mind"], "broadcast": e["broadcast"], "to": [], "text": plain(e["text"])[:300]})
        shown[k]["to"] += e["to"]
    res["says"] = sorted(shown.values(), key=lambda x: x["t"])
    res["rule_says"] = [{"t": rel(e["t"], t0), "rule": e["source"].get("name"), "to": e["to"], "text": plain(e["text"])[:200]}
                        for e in says(events, sources=("rule",))]
    res["non_russian" if mode == "war" else "russian_or_other"] = [x["text"] for x in res["says"] if russian(x["text"]) != (mode == "war")]
    res["calls"] = [{"t": rel(c["t"], t0), "mind": c["mind"], "method": c["method"], "outcome": c["outcome"],
                     "delivery": c["delivery"], "params": c["params"][:400]} for c in gm_calls(audit, EFFECT_METHODS, ok_only=False)]
    res["minds"] = sorted({e["mind"] for e in host if e["kind"] == "mind_open"})
    res["parks"] = len([e for e in host if e["kind"] == "mind_park"])
    res["stops"] = [{"t": rel(e["t"], t0), "mind": e.get("mind"), "by": e.get("by"), "tasks": e.get("tasks")} for e in host if e["kind"] == "stop"]
    eff = jl(os.path.join(run, "effects.jsonl"))
    res["stopped_by_mod"] = [{"t": rel(e["t"], t0), "data": {k: v for k, v in e["data"].items() if k not in ("seq", "stream")}}
                             for e in eff if e["kind"] == "stop"]
    res["observed"] = [dict({k: v for k, v in e.items() if k not in ("kind", "t")}, t=rel(e["t"], t0)) for e in eff if e["kind"] == "effect"]
    res["jobs"] = [dict({k: v for k, v in e.items() if k not in ("kind", "t")}, t=rel(e["t"], t0)) for e in eff if e["kind"] == "job"]
    res["steps_other"] = [dict({k: v for k, v in s.items() if k != "t"}, t=rel(s["t"], t0)) for s in steps
                          if s.get("type") in ("build", "detected_start", "detected_end", "house_blocks", "error", "click")]
    trans, lastgm = [], {}
    pls = jl(os.path.join(run, "players.jsonl"))
    for p in pls:
        for n, st in (p.get("players") or {}).items():
            if lastgm.get(n) != st["gm"]:
                trans.append({"t": rel(p["t"], t0), "player": n, "gamemode": st["gm"], "pos": st["pos"]})
                lastgm[n] = st["gm"]
    res["gamemode_changes"] = trans
    res["final_players"] = pls[-1]["players"] if pls else None
    res["reads"] = [{"t": rel(c["t"], t0), "mind": c["mind"], "worker": c["worker"], "tool": almighty_tool(c),
                     "input": json.dumps(c["input"], ensure_ascii=False)[:200]}
                    for c in tool_calls(run) if almighty_tool(c) in ("view", "entities", "status", "events", "file", "scope", "mind")]
    bl = json.load(open(os.path.join(run, "botlog.json"))) if os.path.exists(os.path.join(run, "botlog.json")) else []
    seen = []
    for s in steps:   # public chat each bot saw (BOT_LOG_ALL): who saw each hall line
        if s.get("type") == "chat":
            viewers = sorted({e["player"] for e in bl if e.get("text") and s["chat"] in e["text"] and e["player"] != s["player"] and s["t"] - 500 <= e["t"] <= s["t"] + 30000})
            seen.append({"at": rel(s["t"], t0), "player": s["player"], "chat": s["chat"][:60], "seen_by": viewers})
    res["hall_chat_seen_by"] = seen
    res["gm_text_by_command"] = [x for x in res["calls"] if x["method"] == "command" and re.search(r"\b(tellraw|title|msg|tell|say)\b", x["params"])]
    return res


if __name__ == "__main__":
    print(json.dumps([mode_facts(r) for r in sys.argv[1:]], ensure_ascii=False, indent=1))
