"""Reading a run directory (no server, no model): the records every score is computed from, and the plain-text rules
they share. Pure functions; tests/test_records.py checks each rule.

Sources, all written during the run (README.md, "What a run directory holds"):
- events.jsonl: the mod's streams as the measurer read them. A GM reply is a `to/<p>` event (`type: line`) whose
  source is a mind: the mod's own record of what that person was shown, stamped with the mind that spoke (the
  conversation and its subagents speak with one token, so they are one source).
- host/host.jsonl: the GM host's log (deliveries, results with the deliveries each turn read, background task
  sets, stops, compactions, process starts, parks).
- audit.jsonl: the mod's audit, every call with effects with its mind and the delivery it was made for.
- transcripts/: Claude Code's own transcripts of the run's minds (every tool call, subagents' too).
- steps.jsonl: what the scripted players did and when; effects.jsonl: the measurer's observers and snapshots."""
import datetime
import glob
import json
import math
import os
import re

# Markup is stripped with a regex, not MiniMessage's parser (Adventure is Java; this scorer runs with no JVM). It only
# decides what a reply's words are for a substring probe and the Cyrillic share; a mismatch is re-read by hand.
TAG = re.compile(r"</?[a-z_#:!][^<>]{0,80}>", re.I)
COORDS = re.compile(r"<(?:coords|action:tp)[: ]([-\d. ]+?)(?: [a-z_:]+)?>", re.I)
# Calls that change the world or start work (the audit's method names); reads and talk are not effects.
EFFECT_METHODS = {"command", "build", "script", "bot.spawn", "bot.act", "area.prepare", "rule.add", "undo", "picture"}
MEASURER = "driver"


def jl(path):
    if not os.path.exists(path):
        return []
    out = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            try:
                out.append(json.loads(line))
            except ValueError:
                pass
    return out


def iso_ms(s):
    """Epoch ms of an ISO-8601 time (the audit's and the transcripts'); 0 when there is none."""
    if not s:
        return 0
    try:
        d = datetime.datetime.fromisoformat(s.replace("Z", "+00:00"))
    except ValueError:
        return 0
    if d.tzinfo is None:
        d = d.replace(tzinfo=datetime.timezone.utc)
    return int(d.timestamp() * 1000)


def mind_of(cwd):
    """The mind a working directory belongs to: state_dir/minds/<mind>.<id>/work."""
    cwd = (cwd or "").rstrip("/")
    folder = os.path.dirname(cwd) if os.path.basename(cwd) == "work" else cwd
    return os.path.basename(folder).split(".")[0]


def project_key(path):
    """Claude Code's folder name for a working directory: every character but letters and digits becomes '-'."""
    return re.sub(r"[^A-Za-z0-9]", "-", path)


def plain(t):
    """A GM line as the client shows it: a coordinate button reads "[x y z]", other tags vanish."""
    t = COORDS.sub(lambda m: "[" + m.group(1).strip() + "]", t or "")
    return " ".join(TAG.sub(" ", t).split())


def russian(t):
    """At least half of the letters are Cyrillic (ids, coordinates and names inside a Russian sentence keep it
    Russian); no letters at all counts as Russian."""
    letters = [c for c in plain(t) if c.isalpha()]
    if not letters:
        return True
    return sum(1 for c in letters if "Ѐ" <= c <= "ӿ") / len(letters) >= 0.5


def pct(xs, p):
    if not xs:
        return None
    xs = sorted(xs)
    return xs[max(0, min(len(xs) - 1, math.ceil(p / 100 * len(xs)) - 1))]


# ---- what the GM said ---------------------------------------------------------------------------------------------

def says(events, sources=("mind",)):
    """GM replies: `to/<p>` lines whose source kind is in `sources` (minds by default; `rule` for what a GM's rule
    said; the measurer's own agent never counts). One record per person shown; `broadcast` when the line was
    addressed to more than that person (`to/@all`, a selector, a radius)."""
    out = []
    for e in events:
        stream = e.get("stream", "")
        if not stream.startswith("to/") or e.get("type") != "line":
            continue
        src = e.get("source") or {}
        if src.get("kind") not in sources or (src.get("kind") == "agent" and src.get("name") == MEASURER):
            continue
        player = e.get("player") or stream[3:]
        address = e.get("address") or stream
        out.append({"t": e["time"], "seq": e.get("seq"), "mind": src.get("name") if src.get("kind") == "mind" else None,
                    "source": src, "to": [player], "broadcast": address.lower() != ("to/" + player).lower(),
                    "kept": bool(e.get("kept")), "text": e.get("text") or "", "buttons": e.get("buttons") or []})
    return sorted(out, key=lambda s: s["t"])


def says_to(says_, player):
    return [s for s in says_ if player.lower() in [t.lower() for t in s["to"]]]


def windows(steps, player, end):
    """Each line a player sent, with its window: until that player's next line (or `end`)."""
    mine = sorted([s for s in steps if s.get("player") == player and "text" in s], key=lambda s: s["t"])
    for i, s in enumerate(mine):
        yield s, (mine[i + 1]["t"] if i + 1 < len(mine) else end)


def first_reply(says_, player, t, until=None):
    """Ms from `t` to the first reply to the player after it (within `until`), else None."""
    xs = [s["t"] for s in says_to(says_, player) if s["t"] > t and (until is None or s["t"] <= until)]
    return min(xs) - t if xs else None


def reply_text(says_, player, t, until):
    return " ".join(plain(s["text"]) for s in says_to(says_, player) if t < s["t"] <= until)


def broadcasts(says_):
    """Broadcast lines once each (a line to many is one `to/` event per person shown)."""
    seen, out = set(), []
    for s in says_:
        if not s["broadcast"]:
            continue
        key = (s["mind"], s["text"], s["t"] // 2000)
        if key not in seen:
            seen.add(key)
            out.append(s)
    return out


# ---- the host's log, the audit, the transcripts ------------------------------------------------------------------

def line_deliveries(host, mind):
    """A mind's line deliveries in the order the mod numbered them: [(delivery id, first hand-over t)]."""
    first = {}
    for e in host:
        if e["kind"] == "deliver" and e.get("mind") == mind and e.get("item") == "line" and e.get("delivery"):
            first.setdefault(e["delivery"], e["t"])
    return sorted(first.items(), key=lambda kv: int(re.sub(r"\D", "", kv[0]) or 0))


def reads(host, mind, delivery):
    """When the turns that read a delivery ended (the host's results naming it)."""
    tag = "delivery:" + delivery
    return [e["t"] for e in host if e["kind"] == "result" and e.get("mind") == mind and tag in (e.get("read") or [])]


def live_task(host, mind, t):
    """A background task of that mind was live at t (the host's last task set for it before t is not empty)."""
    last = None
    for e in host:
        if e["t"] > t:
            break
        if e["kind"] == "tasks" and e.get("mind") == mind:
            last = e
    return bool(last and last.get("tasks"))


def gm_calls(audit, methods=EFFECT_METHODS, ok_only=True):
    """Calls by minds from the audit: time, mind, method, its parameters (clipped by the mod), the delivery."""
    out = []
    for a in audit:
        if not a.get("mind") or a.get("method") not in methods:
            continue
        if ok_only and a.get("outcome") != "ok":
            continue
        out.append({"t": iso_ms(a.get("time")), "mind": a["mind"], "method": a["method"], "params": a.get("params", ""),
                    "delivery": a.get("delivery"), "outcome": a.get("outcome")})
    return out


def transcript_lines(run):
    for f in sorted(glob.glob(os.path.join(run, "transcripts", "**", "*.jsonl"), recursive=True)):
        for e in jl(f):
            yield f, e


def tool_calls(run):
    """Every tool call in the run's transcripts: time, mind (its working directory's name), tool, input, and whether a
    subagent made it (`worker`)."""
    out = []
    for _, e in transcript_lines(run):
        if e.get("type") != "assistant":
            continue
        content = (e.get("message") or {}).get("content")
        for c in content if isinstance(content, list) else []:
            if isinstance(c, dict) and c.get("type") == "tool_use":
                out.append({"t": iso_ms(e.get("timestamp")), "mind": mind_of(e.get("cwd")),
                            "tool": c.get("name", ""), "input": c.get("input"), "worker": bool(e.get("isSidechain"))})
    return sorted(out, key=lambda c: c["t"])


def almighty_tool(call):
    """The Almighty tool's short name of a transcript call (`mcp__almighty__file` → `file`), else None."""
    name = call.get("tool", "")
    return name[len("mcp__almighty__"):] if name.startswith("mcp__almighty__") else None


def contexts(entries):
    """{mind: (first, last)}: the tokens its conversation's first and latest model request read, from transcript entries."""
    out = {}
    for e in sorted((e for e in entries if e.get("type") == "assistant" and not e.get("isSidechain")),
                    key=lambda e: iso_ms(e.get("timestamp"))):
        u = (e.get("message") or {}).get("usage") or {}
        n = sum(u.get(k) or 0 for k in ("input_tokens", "cache_read_input_tokens", "cache_creation_input_tokens"))
        if n:
            mind = mind_of(e.get("cwd"))
            out[mind] = (out.get(mind, (n,))[0], n)
    return out


# Claude Code counts CLAUDE_AUTOCOMPACT_PCT_OVERRIDE of the host's window (autoCompactWindow) less its reserve for an answer.
WINDOW = 200_000 - 20_000


def compact_pct(spans):
    """The share of the window at which every one of these conversations is compacted at its next request, and only once: just
    under the shortest one, so that what a compaction leaves (a fresh session and a summary) stays below it."""
    return max(1, 100 * min(last for _, last in spans) // WINDOW - 1)


DELIVERY = re.compile(r"\[(?P<head>[^\]]*?) · delivery (?P<id>d\d+)[^\]]*\] (?P<text>.*)", re.S)


def delivered_texts(run):
    """What each mind's conversation was handed, by delivery id: {(mind, delivery): text} (the envelope's tail)."""
    out = {}
    for _, e in transcript_lines(run):
        if e.get("type") != "user" or e.get("isSidechain"):
            continue
        content = (e.get("message") or {}).get("content")
        texts = [content] if isinstance(content, str) else [c.get("text", "") for c in content or [] if isinstance(c, dict)]
        for t in texts:
            m = DELIVERY.search(t or "")
            if m:
                out.setdefault((mind_of(e.get("cwd")), m.group("id")), m.group("text").strip())
    return out


def run_end(host, steps, says_=()):
    """The run's last record: a last line's window runs to it."""
    return max([e["t"] for e in host] + [s["t"] for s in steps] + [s["t"] for s in says_] + [0])


def load(run):
    """(host log, steps, GM replies, stream events, audit) of a run directory."""
    events = [e for e in jl(os.path.join(run, "events.jsonl")) if "stream" in e]
    return (jl(os.path.join(run, "host", "host.jsonl")), jl(os.path.join(run, "steps.jsonl")), says(events), events,
            jl(os.path.join(run, "audit.jsonl")))
