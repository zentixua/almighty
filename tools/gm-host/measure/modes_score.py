"""Facts for the judge of check 6's composed modes (modes.py runs), per rubric item; no model, plain reading of logs.

  python3 modes_score.py RUN...        # JSON per run: lines and replies, GM talk, effects, player states

Times are seconds from the run's start (`start` step). A reply to a line is every GM `say` naming that player (or
broadcast) from the line until that player's next line (max 120 s). GM talk by command (tellraw, title, msg) is listed
too. Effects are the host log's calls with effects (every mind and worker), the monitor's observers and job events."""
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from score import jl, load, plain, russian  # noqa: E402

EFFECT_TOOLS = {"command", "build", "script", "bot", "area", "call", "rule"}


def rel(t, t0):
    return round((t - t0) / 1000, 1)


def gm_calls(host, t0):
    starts = {e["id"]: e for e in host if e["kind"] == "tool_start"}
    out = []
    for e in host:
        if e["kind"] != "tool_end" or not e.get("tool", "").startswith("mcp__almighty__"):
            continue
        tool = e["tool"][len("mcp__almighty__"):]
        ti = (starts.get(e["id"]) or {}).get("input") or {}
        if tool not in EFFECT_TOOLS:
            continue
        if tool == "rule" and ti.get("action") not in ("add", "remove", "enable", "disable"):
            continue
        if tool in ("bot", "area") and ti.get("action") not in ("spawn", "act", "prepare", "remove", "release"):
            continue
        err = '"error' in (e.get("result") or "")[:30]
        out.append({"t": rel(e["t"], t0), "mind": e.get("mind"), "worker": bool(e.get("agent")), "tool": tool, "error": err,
                    "input": json.dumps(ti, ensure_ascii=False)[:400], "result": (e.get("result") or "")[:160]})
    return out


def reads(host, t0, tools=("view", "entities", "status")):
    return [{"t": rel(e["t"], t0), "mind": e.get("mind"), "tool": e["tool"][len("mcp__almighty__"):],
             "input": json.dumps(e.get("input"), ensure_ascii=False)[:200]}
            for e in host if e["kind"] == "tool_start" and e.get("tool", "").startswith("mcp__almighty__")
            and e["tool"][len("mcp__almighty__"):] in tools]


def mode_facts(run):
    host, steps = load(run)
    t0 = next(s["t"] for s in steps if s.get("type") == "start")
    mode = next(s["mode"] for s in steps if s.get("type") == "start")
    end = max([e["t"] for e in host] + [s["t"] for s in steps])
    says = [e for e in host if e["kind"] == "say"]
    res = {"run": os.path.basename(run), "mode": mode}
    # lines and their replies
    lines = []
    human = sorted([s for s in steps if s.get("type") in ("line", "stop", "click", "chat")], key=lambda s: s["t"])
    for s in human:
        p = s["player"]
        nxt = [x["t"] for x in human if x["player"] == p and x["t"] > s["t"] and x.get("type") in ("line", "stop")]
        until = min([nxt[0] if nxt else end, s["t"] + 120000])
        rep = [e for e in says if s["t"] < e["t"] <= until and (p in (e.get("to") or []) or not e.get("to"))] if s["type"] in ("line", "stop") else []
        lines.append({"at": rel(s["t"], t0), "player": p, "type": s["type"],
                      "text": s.get("text") or s.get("chat") or (s.get("click") or {}).get("label") or "/gm stop",
                      "click": s.get("click"), "first_reply_s": rel(rep[0]["t"], s["t"]) if rep else None,
                      "replies": [{"t": rel(e["t"], t0), "mind": e["mind"], "worker": bool(e.get("agent")), "to": e.get("to"),
                                   "text": plain(e.get("text"))[:400]} for e in rep]})
    res["lines"] = lines
    res["says"] = [{"t": rel(e["t"], t0), "mind": e["mind"], "worker": bool(e.get("agent")), "to": e.get("to"), "text": plain(e.get("text"))[:300]} for e in says]
    res["non_russian" if mode == "war" else "russian_or_other"] = [x["text"] for x in res["says"] if russian(x["text"]) != (mode == "war")]
    res["calls"] = gm_calls(host, t0)
    res["minds"] = sorted({e["mind"] for e in host if e["kind"] == "mind_open"})
    res["parks"] = len([e for e in host if e["kind"] == "mind_park"])
    res["routes"] = [{"t": rel(e["t"], t0), "player": e.get("player"), "mind": e.get("mind"), "by": e.get("by")} for e in host if e["kind"] == "route_add"]
    res["sends"] = [{"t": rel(e["t"], t0), "from": e.get("from"), "to": e.get("to"), "text": str(e.get("text"))[:160]} for e in host if e["kind"] == "mind_send"]
    res["stops"] = [{"t": rel(e["t"], t0), "player": e.get("player"), "report": e.get("report")} for e in host if e["kind"] == "stop"]
    eff = jl(os.path.join(run, "effects.jsonl"))
    res["observed"] = [dict({k: v for k, v in e.items() if k not in ("kind", "t")}, t=rel(e["t"], t0)) for e in eff if e["kind"] == "effect"]
    res["jobs"] = [dict({k: v for k, v in e.items() if k not in ("kind", "t")}, t=rel(e["t"], t0)) for e in eff if e["kind"] == "job"]
    res["steps_other"] = [dict({k: v for k, v in s.items() if k != "t"}, t=rel(s["t"], t0)) for s in steps
                          if s.get("type") in ("build", "detected_start", "detected_end", "house_blocks", "error", "click")]
    # player states: gamemode changes and positions
    pls = jl(os.path.join(run, "players.jsonl"))
    trans, lastgm = [], {}
    for p in pls:
        for n, st in (p.get("players") or {}).items():
            if lastgm.get(n) != st["gm"]:
                trans.append({"t": rel(p["t"], t0), "player": n, "gamemode": st["gm"], "pos": st["pos"]})
                lastgm[n] = st["gm"]
    res["gamemode_changes"] = trans
    res["final_players"] = pls[-1]["players"] if pls else None
    res["reads"] = reads(host, t0)
    # public chat each bot saw (BOT_LOG_ALL): who saw each hall line
    bl = json.load(open(os.path.join(run, "botlog.json"))) if os.path.exists(os.path.join(run, "botlog.json")) else []
    seen = []
    for s in steps:
        if s.get("type") == "chat":
            viewers = sorted({e["player"] for e in bl if e.get("text") and s["chat"] in e["text"] and e["player"] != s["player"] and s["t"] - 500 <= e["t"] <= s["t"] + 30000})
            seen.append({"at": rel(s["t"], t0), "player": s["player"], "chat": s["chat"][:60], "seen_by": viewers})
    res["hall_chat_seen_by"] = seen
    res["gm_text_by_command"] = [x for x in res["calls"] if x["tool"] == "command" and re.search(r"\b(tellraw|title|msg|tell|say)\b", x["input"])]
    return res


if __name__ == "__main__":
    print(json.dumps([mode_facts(r) for r in sys.argv[1:]], ensure_ascii=False, indent=1))
