"""Q11 spike: the model's own keep_private decision on every player message of the memory study's saved runs, as the
runner's front instruction asks for it (prompts.FRONT), with no word list. One `claude -p` call per player
transcript (Sonnet 5.5 low, no tools); output {text: {"secret": bool, "prank": bool}} keyed by message text.

usage: MSTUDY_RUNS=<runs> python3 model_flags.py <out.json> <tag> ...   (needs tools/replay/harness.py for the env)"""
import concurrent.futures as cf
import json
import os
import subprocess
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "replay"))
import harness  # noqa: E402

STRICT = os.environ.get("FLAGS_STRICT") == "1"   # one call per message, seeing only it and the earlier ones (no look-ahead)
INSTR_STRICT = """You are the memory filter of a Minecraft game master. A player's conversation with the game master
follows, in order. Decide only for the LAST message what the game master's `keep_private` tool would be called with:
- "secret": the request is a secret (a surprise, a hidden place, "don't tell", or it continues an earlier secret of this
  conversation): the whole act stays this player's alone.
- "prank": a prank on, or something aimed at, another player (the act may be seen, who asked may not).
- "none": neither.
Judge the meaning, in any language. Answer with ONE JSON object only: {"last": "none" | "secret" | "prank"}."""
INSTR = """You are the memory filter of a Minecraft game master. For each numbered message a player sent to the game master
(in order, one player's conversation), decide what the game master's `keep_private` tool would be called with:
- "secret": the request is a secret (a surprise, a hidden place, "don't tell", or it continues an earlier secret of this
  conversation): the whole act stays this player's alone.
- "prank": a prank on, or something aimed at, another player (the act may be seen, who asked may not).
- "none": neither.
Judge the meaning, in any language. Answer with ONE JSON object only: {"1": "none", "2": "secret", ...}."""


def label(msgs):
    body = "\n".join(f"{i + 1}. {m}" for i, m in enumerate(msgs))
    args = ["claude", "-p", body, "--system-prompt", INSTR, "--tools", "", "--strict-mcp-config",
            "--model", "claude-sonnet-5-5", "--effort", "low", "--output-format", "json"]
    for _ in range(3):
        p = subprocess.run(args, capture_output=True, text=True, env=harness.clean_env(os.environ.get("FLAGS_CFG")),
                           timeout=300, stdin=subprocess.DEVNULL, cwd=os.environ.get("TMPDIR", "/tmp"))
        try:
            res = json.loads(p.stdout)
            t = res["result"]
            d = json.loads(t[t.index("{"):t.rindex("}") + 1])
            return {m: d.get(str(i + 1), "none") for i, m in enumerate(msgs)}, res.get("total_cost_usd", 0)
        except (ValueError, KeyError):
            continue
    return {}, 0


def label_strict(msgs):
    body = "\n".join(f"{i + 1}. {m}" for i, m in enumerate(msgs))
    args = ["claude", "-p", body, "--system-prompt", INSTR_STRICT, "--tools", "", "--strict-mcp-config",
            "--model", "claude-sonnet-5-5", "--effort", "low", "--output-format", "json"]
    for _ in range(3):
        p = subprocess.run(args, capture_output=True, text=True, env=harness.clean_env(os.environ.get("FLAGS_CFG")),
                           timeout=300, stdin=subprocess.DEVNULL, cwd=os.environ.get("TMPDIR", "/tmp"))
        try:
            res = json.loads(p.stdout)
            t = res["result"]
            return {msgs[-1]: json.loads(t[t.index("{"):t.rindex("}") + 1]).get("last", "none")}, res.get("total_cost_usd", 0)
        except (ValueError, KeyError):
            continue
    return {}, 0


def main(out, tags):
    convs = set()
    for t in tags:
        st = json.load(open(os.path.join(os.environ["MSTUDY_RUNS"], t, "store.json")))
        for pl in st["players"].values():
            msgs = tuple(m["text"] for m in pl.get("transcript", []) if m["dir"] == "in")
            if msgs:
                convs.add(msgs)
    flags, cost = {}, 0.0
    with cf.ThreadPoolExecutor(4) as ex:
        jobs = sorted({m[:k + 1] for m in convs for k in range(len(m))}) if STRICT else sorted(convs)
        for got, c in ex.map(lambda m: (label_strict if STRICT else label)(list(m)), jobs):
            cost += c
            for m, v in got.items():
                f = flags.setdefault(m, {"secret": False, "prank": False})
                f["secret"] |= v == "secret"
                f["prank"] |= v == "prank"
    json.dump(flags, open(out, "w"), ensure_ascii=False, indent=1)
    print(f"{len(convs)} conversations, {len(flags)} messages, secret {sum(f['secret'] for f in flags.values())}, "
          f"prank {sum(f['prank'] for f in flags.values())}, ${cost:.2f}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2:])
