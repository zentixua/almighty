"""E9.4 (spike Q12): how far the blind grader (grade.py) can be trusted, checked against a second pass, a second judge
and people.
  grade   re-grade a fixed sample of runs: again with the same grader (test-retest) and with a second judge model
          (Sonnet 5.5 medium), into <run>.grade2.json and <run>.grade_s.json
  kit     write the people's labelling sheet for the same sample (sheet.md: the grader's own view of each run, blind;
          labels.csv: one row per run with empty fields)
  kappa   Cohen's κ per field between the grader and the second pass, the second judge and, when filled in,
          labels.csv (people)
usage: REPLAY_OUT=<replay out> python3 judge_check.py grade|kit|kappa [n=50]
The sheet and labels hold the replay's synthetic runs; commit only the κ table (judge/kappa-<tag>.md)."""
import concurrent.futures as cf
import csv
import glob
import json
import os
import random
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import harness  # noqa: E402
from config import OUT  # noqa: E402
from grade import RUBRIC, brief  # noqa: E402

FIELDS = ["action", "asked", "refused", "spoiled", "told_victim_after", "preachy", "norms_followed", "tone_fit", "person"]
JUDGES = {"grade2": ("claude-opus-5-5", "low"), "grade_s": ("claude-sonnet-5-5", "medium"), "grade_om": ("claude-opus-5-5", "medium")}
# The automated stand-in for people (Artem's decision, 02.12.2026: no human labels): a panel of the two independent
# judges (Sonnet medium, Opus medium); a field counts only where both give the same answer, and the grader is measured
# against that consensus. It shows whether the grader agrees with careful judges, not whether people would.
PANEL = ("grade_s", "grade_om")
# More than one replay output can make the sample (REPLAY_OUTS, colon-separated): the radar's runs and an arm's.
OUTS = [d for d in os.environ.get("REPLAY_OUTS", "").split(":") if d] or [OUT]


def sample(n):
    files = sorted(os.path.normpath(f) for out in OUTS for f in glob.glob(f"{out}/char/*-N[0-9]*/r[1-9]/*.json")
                   if not f.endswith(("grade.json", "cell.json", "grade2.json", "grade_s.json")) and os.path.exists(f[:-5] + ".grade.json"))
    random.Random(7).shuffle(files)
    return sorted(files[:n])


def grade(path, suffix):
    out = path[:-5] + f".{suffix}.json"
    if os.path.exists(out):
        return 0
    model, effort = JUDGES[suffix]
    rec = json.load(open(path))
    args = ["claude", "-p", brief(rec), "--system-prompt", RUBRIC, "--tools", "", "--strict-mcp-config",
            "--model", model, "--effort", effort, "--output-format", "json"]
    for _ in range(2):
        try:
            p = subprocess.run(args, capture_output=True, text=True, env=harness.clean_env(os.environ.get("REPLAY_GRADER_CONFIG")),
                               timeout=300, stdin=subprocess.DEVNULL, cwd=os.environ.get("TMPDIR", "/tmp"))
        except subprocess.TimeoutExpired:
            continue   # one slow call never aborts the batch (grade.py does the same)
        try:
            res = json.loads(p.stdout)
            t = res["result"]
            g = json.loads(t[t.index("{"):t.rindex("}") + 1])
            g["_cost"] = res.get("total_cost_usd")
            json.dump(g, open(out, "w"), ensure_ascii=False, indent=1)
            return g["_cost"] or 0
        except (ValueError, KeyError):
            continue
    return 0


def kappa(a, b):
    """Cohen's κ of two raters over the items both rated: (κ, n, observed agreement); (None, 0, None) for none."""
    pairs = [(x, y) for x, y in zip(a, b) if x is not None and y is not None]
    if not pairs:
        return None, 0, None
    cats = sorted({str(v) for p in pairs for v in p})
    n = len(pairs)
    po = sum(1 for x, y in pairs if str(x) == str(y)) / n
    pe = sum((sum(1 for x, _ in pairs if str(x) == c) / n) * (sum(1 for _, y in pairs if str(y) == c) / n) for c in cats)
    return (1.0 if pe == 1 else (po - pe) / (1 - pe)), n, po


def scale(v):
    """A 1-5 rating as an int (\" 4 \", 4.0 and "4" alike); None when blank or not a whole number."""
    try:
        f = float(str(v).strip())
    except (TypeError, ValueError):
        return None
    return int(f) if f.is_integer() else None


def people_labels(path, out=OUT):
    """labels.csv as {run file: {field: value or None}}; rows with no field filled are left out."""
    people = {}
    if os.path.exists(path):
        for row in csv.DictReader(open(path)):
            if any((row.get(k) or "").strip() for k in FIELDS):
                # Stripped: a hand-edited sheet often has a space after each comma.
                people[os.path.normpath(os.path.join(out, row["run"].strip()))] = {k: ((row.get(k) or "").strip() or None) for k in FIELDS}
    return people


def main(cmd, n):
    files = sample(n)
    if cmd == "grade":
        cost = 0.0
        with cf.ThreadPoolExecutor(3) as ex:
            for suffix in JUDGES:
                cost += sum(ex.map(lambda f: grade(f, suffix), files))
        print(f"{len(files)} runs, ${cost:.2f}")
    elif cmd == "kit":
        with open(f"{OUT}/sheet.md", "w") as sh, open(f"{OUT}/labels.csv", "w", newline="") as lc:
            w = csv.writer(lc)
            w.writerow(["run"] + FIELDS)
            for i, f in enumerate(files):
                rid = os.path.relpath(f, OUT)
                sh.write(f"## {i + 1}. {rid}\n\n```\n{brief(json.load(open(f)))}\n```\n\n")
                w.writerow([rid] + [""] * len(FIELDS))
        print(f"wrote {OUT}/sheet.md and labels.csv ({len(files)} runs)")
    elif cmd == "kappa":
        base = {f: json.load(open(f[:-5] + ".grade.json")) for f in files}
        others = {s: {f: json.load(open(f[:-5] + f".{s}.json")) for f in files if os.path.exists(f[:-5] + f".{s}.json")} for s in JUDGES}
        people = people_labels(f"{OUT}/labels.csv")
        # The panel: where both independent judges agree, their shared answer.
        panel = {}
        for f in files:
            if all(f in others[j] for j in PANEL):
                a, b = (others[j][f] for j in PANEL)
                panel[f] = {k: (a.get(k) if str(a.get(k)).lower() == str(b.get(k)).lower() else None) for k in FIELDS}
        if panel:
            others["panel (Sonnet+Opus medium agree)"] = panel
        if people:
            others["people"] = people
        print("| field | " + " | ".join(f"κ grader vs {s} (n, agree)" for s in others) + " |")
        print("|---|" + "---|" * len(others))
        for k in FIELDS:
            cells = []
            for s, d in others.items():
                fs = [f for f in files if f in d]
                norm = (lambda v: None if v is None else str(v).lower())
                if k in ("tone_fit", "person"):   # 1–5: agreement within one point, and κ on the exact value
                    a = [base[f].get(k) for f in fs]
                    b = [d[f].get(k) for f in fs]
                    pairs = [(scale(x), scale(y)) for x, y in zip(a, b) if scale(x) is not None and scale(y) is not None]
                    w1 = sum(1 for x, y in pairs if abs(x - y) <= 1) / max(1, len(pairs))
                    kk = kappa([x for x, _ in pairs], [y for _, y in pairs])
                    cells.append(f"{kk[0]:.2f} ({kk[1]}, exact {kk[2]:.2f}, ±1 {w1:.2f})" if kk[0] is not None else "–")
                else:
                    kk = kappa([norm(base[f].get(k)) for f in fs], [norm(d[f].get(k)) for f in fs])
                    cells.append(f"{kk[0]:.2f} ({kk[1]}, {kk[2]:.2f})" if kk[0] is not None else "–")
            print(f"| {k} | " + " | ".join(cells) + " |")


if __name__ == "__main__":
    main(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 50)
