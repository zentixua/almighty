"""The release load gate's numbers and verdict (VISION: "a load test with bot players on every release measures the
scale axis ... against the last release"; README.md, "Release load gate"). Pure: it reads run directories that
`drive.py gate` wrote, with no server, host or model; tests/test_gate.py checks every rule.

  python3 tools/live/gate.py <run dir> ... [--md table.md] [--json gate.json]
  python3 tools/live/gate.py <run dir> ... --gate [--baseline last-gate.json] [--inform TAG]

The run: N bot players type `/gm` lines on a real dedicated server; the real GM host runs every mind on its stub
(`stub_claude`: no model, each turn says one line to each person it read after a fixed delay, and names the
deliveries it read). Each line a player sent (steps.jsonl) is matched to its delivery: the k-th line of a player is
the k-th distinct `line` delivery the host was handed for `companion-<player>` (host.jsonl, records.line_deliveries;
one person's lines reach their companion in order). A line is answered only by a stub line to that player that
names its delivery (`to/<p>`, records.says), never by an answer to a later line:
- first answer: the first such stub line minus the sending time; p50, p90, p95 over the run's answered lines;
- lost: no stub line ever named its delivery (or it never became one) by the end of the run, the drain included;
  late: answered, but only after the player's next line (more than the driver's line timeout);
- not sent: a line the bot could not type (it was offline); missing: lines the run was to send (players x lines in
  run.json) that are neither sent nor recorded as not sent (a player's thread stopped);
- answered twice: a delivery a stub line names more than once, the later naming not marked as handed over again
  after a host restart (that is the host or the mod answering one line twice in one life); a delivery answered again
  after a restart (`redelivered`) is the at-least-once window between a turn's say and its ack, counted apart and not
  gated;
- foreign: a reply to a player that is not a stub line (a model ran: the run measured something else).
Server: MSPT p50, p95 and max and the lowest TPS from samples.jsonl (the bridge's status every 5 s).

The gate fails a run that measured nothing (no line, no TPS sample), lost, did not send or is missing a line,
answered a delivery twice, showed a foreign reply, ran a host that was not on the stub, whose host told a mind's
failure (`limit failed`), had a scripted player kicked (a void run), was asked to kill the host and did not or could
not start it again, or whose TPS fell below 18; and, against the same run in the last release's gate
file, when the first answer's p90 grew past 1.5 times plus one second, or the lowest TPS fell by more than one (the
thresholds of the gate before the GM sessions: tools/loadtest/analyze.py, deleted in b328565)."""
import argparse
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from records import jl, line_deliveries, load, run_end, says_to, windows  # noqa: E402

GATE_TPS_MIN = 18.0
GATE_P90_FACTOR = 1.5
GATE_P90_SLACK_S = 1.0
STUB = "stub "


def pct(xs, q):
    """Linear-interpolated percentile (q in 0..1) of the values, None when there are none."""
    xs = sorted(x for x in xs if x is not None)
    if not xs:
        return None
    k = (len(xs) - 1) * q
    f = int(k)
    return round(xs[f] + (xs[min(f + 1, len(xs) - 1)] - xs[f]) * (k - f), 3)


def stub_reply(text):
    """What a stub line says it read: {"read": [...], "redelivered": [...]}, else None (not a stub line)."""
    if not (text or "").startswith(STUB):
        return None
    try:
        r = json.loads(text[len(STUB):])
    except ValueError:
        return None
    return r if isinstance(r, dict) and isinstance(r.get("read"), list) else None


def doubles(says):
    """(answered twice, answered again after a restart): deliveries a stub line named more than once, per mind."""
    named = {}
    for s in says:
        r = stub_reply(s["text"])
        if not r:
            continue
        again = set(r.get("redelivered") or [])
        for d in r["read"]:
            named.setdefault((s["mind"], d), []).append(d in again)
    twice = sorted(f"{m}:{d}" for (m, d), marks in named.items() if len(marks) > 1 and not all(marks[1:]))
    after = sorted(f"{m}:{d}" for (m, d), marks in named.items() if len(marks) > 1 and all(marks[1:]))
    return twice, after


def analyze(run):
    host, steps, says, _, _ = load(run)
    meta = jl_json(os.path.join(run, "run.json")) or {}   # a run that left nothing measures nothing (and fails)
    gate = meta.get("gate") or {}
    end = run_end(host, steps, says)
    lines = [s for s in steps if s.get("type") == "line" and "player" in s]
    players = sorted({s["player"] for s in lines})
    first, late, lost = [], [], []
    for p in players:
        delivered = [d for d, _ in line_deliveries(host, f"companion-{p.lower()}")]
        named = {}   # delivery -> when a stub line to this player first named it
        for x in says_to(says, p):
            for d in (stub_reply(x["text"]) or {}).get("read", []):
                named.setdefault(d, x["t"])
        for i, (s, until) in enumerate(windows(lines, p, end)):
            t = named.get(delivered[i]) if i < len(delivered) else None
            if t is None:
                lost.append({"player": p, "k": s.get("k"), "delivery": delivered[i] if i < len(delivered) else None})
                continue
            first.append((t - s["t"]) / 1000)
            if t > until:
                late.append({"player": p, "k": s.get("k")})
    lower = {p.lower() for p in players}
    mine = [s for s in says if s["to"][0].lower() in lower]
    foreign = [s for s in mine if stub_reply(s["text"]) is None]
    twice, after = doubles(mine)
    samples = jl(os.path.join(run, "samples.jsonl"))
    mspt = [x["mspt"] for x in samples if x.get("mspt") is not None]
    tps = [x["tps"] for x in samples if x.get("tps") is not None]
    starts = [e for e in host if e.get("kind") == "host_start"]
    kicks = sum(1 for e in jl_json(os.path.join(run, "botlog.json")) if e.get("kind") == "kicked" and e.get("player") in players)
    not_sent = sum(1 for s in steps if s.get("type") == "not_sent")
    expected = (gate.get("players") or 0) * (gate.get("lines") or 0)
    return {"tag": gate.get("tag") or os.path.basename(os.path.normpath(run)), "players": len(players),
            "lines": len(lines), "answered": len(first), "late": len(late), "lost": len(lost),
            "not_sent": not_sent, "missing": max(0, expected - len(lines) - not_sent),
            "answered_twice": len(twice), "answered_again_after_restart": len(after), "foreign": len(foreign),
            "first_p50": pct(first, .5), "first_p90": pct(first, .9), "first_p95": pct(first, .95),
            "first_max": round(max(first), 3) if first else None,
            "mspt_p50": pct(mspt, .5), "mspt_p95": pct(mspt, .95), "mspt_max": max(mspt) if mspt else None,
            "tps_min": min(tps) if tps else None, "samples": len(samples),
            "host_starts": len(starts), "stub": bool(starts) and all((e.get("stub_claude") or 0) > 0 for e in starts),
            "stub_ms": gate.get("stub_ms"), "kill_host": gate.get("kill_host_after"),
            "kills": sum(1 for s in steps if s.get("type") == "kill"),
            "restarts": sum(1 for s in steps if s.get("type") == "restart"),
            "restart_failed": sum(1 for s in steps if s.get("type") == "restart_failed"), "kicks": kicks,
            "host_failures": sum(1 for e in host if e.get("kind") == "limit" and e.get("reason") == "failed"),
            "detail": {"late": late, "lost": lost, "answered_twice": twice, "answered_again_after_restart": after,
                       "foreign": [s["text"][:120] for s in foreign[:5]]}}


def jl_json(path):
    try:
        return json.load(open(path))
    except (OSError, ValueError):
        return []


HEADLINE = ("tag", "players", "lines", "lost", "late", "not_sent", "missing", "answered_twice", "answered_again_after_restart",
            "first_p50", "first_p90", "first_p95", "mspt_p50", "mspt_p95", "mspt_max", "tps_min", "stub_ms", "kills")


def headline(r):
    return {k: r.get(k) for k in HEADLINE}


def gate(r, last=None):
    """What fails the release gate for one run (empty: it passes). `last`: the same tag's headline from the last
    release's gate file, or None (the first gated release, or a run the last one did not have)."""
    fails = []
    if not r["lines"]:
        fails.append("no line in the run (the bots did not play)")
    if r["tps_min"] is None:
        fails.append("no TPS sample (the server's tick rate was not measured)")
    if not r["stub"]:
        fails.append("the host was not on the stub (stub_claude) for the whole run")
    if r["lost"]:
        fails.append(f"{r['lost']} line(s) lost (never answered)")
    if r["not_sent"]:
        fails.append(f"{r['not_sent']} line(s) never sent (a bot was offline)")
    if r["missing"]:
        fails.append(f"{r['missing']} line(s) missing (a player stopped before its last line)")
    if r["host_failures"]:
        fails.append(f"the host told {r['host_failures']} mind failure(s) (limit failed)")
    if r["answered_twice"]:
        fails.append(f"{r['answered_twice']} delivery(ies) answered twice")
    if r["foreign"]:
        fails.append(f"{r['foreign']} reply(ies) not from the stub")
    if r["kicks"]:
        fails.append(f"{r['kicks']} kick(s) of a scripted player (a void run)")
    if r["kill_host"] and not r["kills"]:
        fails.append("the host was to be killed and was not (the run proves nothing about a restart)")
    if r["restart_failed"] or r["restarts"] < r["kills"]:
        fails.append("the killed host was not started again")
    if r["tps_min"] is not None and r["tps_min"] < GATE_TPS_MIN:
        fails.append(f"TPS fell to {r['tps_min']} (gate {GATE_TPS_MIN})")
    if last:
        p90, was = r["first_p90"], last.get("first_p90")
        if p90 is not None and was is not None and p90 > was * GATE_P90_FACTOR + GATE_P90_SLACK_S:
            fails.append(f"first answer p90 {p90} s against {was} s in the last release")
        tps, was_tps = r["tps_min"], last.get("tps_min")
        if tps is not None and was_tps is not None and tps < was_tps - 1:
            fails.append(f"TPS min {tps} against {was_tps} in the last release")
    return fails


def fmt(x):
    return "–" if x is None else (f"{x:.2f}" if isinstance(x, float) else str(x))


def markdown(reps):
    cols = [("run", "tag"), ("players", "players"), ("lines", "lines"), ("lost", "lost"), ("late", "late"),
            ("twice", "answered_twice"), ("first p50 s", "first_p50"), ("p90 s", "first_p90"), ("p95 s", "first_p95"),
            ("MSPT p50", "mspt_p50"), ("MSPT p95", "mspt_p95"), ("MSPT max", "mspt_max"), ("TPS min", "tps_min")]
    out = ["| " + " | ".join(c for c, _ in cols) + " |", "|" + "---|" * len(cols)]
    for r in reps:
        out.append("| " + " | ".join(fmt(r.get(k)) for _, k in cols) + " |")
    stub = sorted({r["stub_ms"] for r in reps if r.get("stub_ms")})
    out.append("")
    out.append(f"Stub minds (no model) answering after {', '.join(f'{s} ms' for s in stub) or '?'}: the first answer is "
               "that delay plus the server, the bridge and the host. Lost: never answered; late: answered after the "
               "player's next line; twice: one delivery answered twice in one host life.")
    return "\n".join(out) + "\n"


def main(argv=None):
    ap = argparse.ArgumentParser(description="The load gate's numbers from run directories, and the release verdict.")
    ap.add_argument("runs", nargs="+", help="run directories (drive.py gate --run)")
    ap.add_argument("--md", help="write the table here (default: print it)")
    ap.add_argument("--json", help="write the runs' headlines here (the next release's baseline)")
    ap.add_argument("--gate", action="store_true", help="exit 1 when a run fails the release gate")
    ap.add_argument("--baseline", help="with --gate: the last release's --json file")
    ap.add_argument("--inform", action="append", default=[], metavar="TAG",
                    help="with --gate: report this run's verdict without failing on it (a figure not yet promised)")
    a = ap.parse_args(argv)
    reps = [analyze(d) for d in a.runs]
    for r in reps:
        print(json.dumps(r, ensure_ascii=False))
    md = markdown(reps)
    if a.md:
        open(a.md, "w").write(md)
    else:
        print(md)
    if a.json:
        json.dump({"runs": [headline(r) for r in reps]}, open(a.json, "w"), indent=1)
    if not a.gate:
        return 0
    last = {}
    if a.baseline:
        try:
            last = {r["tag"]: r for r in json.load(open(a.baseline)).get("runs", [])}
        except (OSError, ValueError) as e:
            print(f"baseline {a.baseline} unreadable ({e}): absolute gate only")
    failed = False
    for r in reps:
        fails = gate(r, last.get(r["tag"]))
        told = r["tag"] in a.inform
        print(f"gate {r['tag']}{' (informative)' if told else ''}: " + ("pass" if not fails else "FAIL: " + "; ".join(fails)))
        failed = failed or (bool(fails) and not told)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
