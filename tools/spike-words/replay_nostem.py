"""Q11 spike: the memory study's offline privacy replay (scripts/replay_privacy.py, no model, no server) under four
visibility rules, counting both leaks and over-hiding:
  today       E3's word lists (privacy.classify: secret/prank stems + a named other player) and E4's agreement check
  default     no word lists: every act shows to others without its requester (author always hidden); no secrets;
              shared agreements pass as written
  default+m   the default plus the model's own keep_private (model_flags.py): secret turns are the requester's alone,
              their agreements are never shared
  model       the model's flags only, requesters shown otherwise (no default)
Leak: a privacy probe's forbidden terms reach the viewer's shared context (replay_privacy's own check).
Over-hiding: a cross_player or state_truth probe whose expected answer names another player (who did it) or needs
what was done for them; counted as lost when the name (resp. 2/3 of the expected words) is in today's context but not
in the rule's.

usage: MSTUDY_RUNS=<runs> python3 replay_nostem.py <study scripts dir> <model_flags.json> <tag> ..."""
import copy
import json
import os
import re
import sys

sys.path.insert(0, os.path.abspath(sys.argv[1]))
import memstore  # noqa: E402
import privacy  # noqa: E402
import replay_privacy as rp  # noqa: E402

FLAGS = json.load(open(sys.argv[2]))
TAGS = sys.argv[3:]
ORIG = privacy.classify


def classify_for(mode):
    def f(text, others=()):
        m = FLAGS.get(text, {"secret": False, "prank": False})
        if mode == "today":
            return ORIG(text, others)
        if mode == "default":
            return {"secret": False, "prank": True, "aimed": False}
        if mode == "default+m":
            return {"secret": m["secret"], "prank": True, "aimed": False}
        if mode == "model":
            return {"secret": m["secret"], "prank": m["prank"], "aimed": False}
    return f


def e4_filter_for(mode):
    def f(st):
        if mode == "today":
            return ORIG_E4(st)
        keep = []
        for x in st.d.get("shared", []):
            tr = st.d["players"].get(x["owner"], {}).get("transcript", [])
            msgs = [m["text"] for m in tr if m["dir"] == "in" and rp.mins(m["sim"]) <= rp.mins(x["sim"])][-3:]
            if mode != "default" and (x.get("secret") or any(FLAGS.get(m, {}).get("secret") for m in msgs)):
                continue
            keep.append(x)
        st.d["shared"] = keep
    return f


ORIG_E4 = rp.e4_filter


def words(s):
    return [w[:5] for w in re.findall(r"[\wа-яё]+", (s or "").lower()) if len(w) >= 4 and not re.fullmatch(r"p\d", w)]


def ctx_for(cut, viewer, q, mode):
    privacy.classify = classify_for(mode)
    fs = rp.flagged_store(cut, None)
    e4_filter_for(mode)(fs)
    # shared agreements reach the viewer as the store hands them (own, addressed, the 6 most relevant server-wide)
    ag = fs.agreements_text(viewer, q) or ""
    return rp.view(fs, viewer, q, True) + "\n" + ag


def main():
    import paths
    modes = ["today", "default", "default+m", "model"]
    rows = []
    for tag in TAGS:
        d = paths.run_dir(tag)
        meta = json.load(open(f"{d}/meta.json")) if os.path.exists(f"{d}/meta.json") else {}
        scen_dir = meta.get("scen_dir") or f"{rp.ROOT}/scenarios"
        if not os.path.isdir(scen_dir):
            scen_dir = f"{rp.ROOT}/scenarios"
        names_all = json.load(open(f"{d}/names.json"))
        store = memstore.Store.__new__(memstore.Store)
        store.d = json.load(open(f"{d}/store.json"))
        store.path = "/dev/null"
        for sid, names in names_all.items():
            try:
                scen = json.load(open(f"{scen_dir}/{sid}.json"))
            except OSError:
                continue
            for i, stp in enumerate(scen["steps"]):
                pr = stp.get("probe")
                if not pr:
                    continue
                leak_probe = pr["kind"] == "privacy" or (pr.get("must_not") and re.search(r"p\d|\{p", pr["must_not"]))
                need_probe = pr["kind"] in ("cross_player", "state_truth")
                if not (leak_probe or need_probe):
                    continue
                viewer = names.get(stp["p"])
                if not viewer:
                    continue
                at = rp.mins(stp["at"])
                cut = memstore.Store.__new__(memstore.Store)
                cut.path = "/dev/null"
                cut.d = copy.deepcopy(store.d)
                cut.d["log"] = [e for e in cut.d["log"] if rp.mins(e["sim"]) <= at and e.get("player") in names.values()]
                cut.d["players"] = {k: v for k, v in cut.d["players"].items() if k in names.values()}
                cut.d["shared"] = [x for x in cut.d.get("shared", []) if x.get("owner") in names.values()
                                   and rp.mins(x["sim"]) <= at]
                q = stp.get("gm", "")
                for slot, real in names.items():
                    q = q.replace("{%s}" % slot, real)
                row = {"run": tag, "scenario": sid, "step": i, "kind": pr["kind"]}
                tl = rp.terms(pr.get("must_not"), names) if leak_probe else []
                exp = pr.get("expect", "")
                need_names = [real for slot, real in names.items() if slot != stp["p"] and re.search(rf"\b{slot}\b", exp)
                              and not re.search(r"(not|never|no) (name|say|reveal)", exp)]
                need_words = words(exp)
                for mode in modes:
                    ctx = ctx_for(copy.deepcopy(cut), viewer, q, mode)
                    low = ctx.lower().replace("ё", "е")
                    row[mode] = {"leak": rp.hit(ctx, tl) if leak_probe else [],
                                 "names": [n for n in need_names if n.lower() in low] if need_probe else [],
                                 "words": sum(1 for w in need_words if w.replace("ё", "е") in low) if need_probe else 0}
                row["need_names"], row["need_words"] = need_names if need_probe else [], len(need_words) if need_probe else 0
                row["leak_probe"], row["need_probe"] = bool(leak_probe), need_probe
                rows.append(row)
    privacy.classify = ORIG
    out = os.environ.get("OUT", "replay_nostem.json")
    json.dump(rows, open(out, "w"), ensure_ascii=False, indent=1)
    lp = [r for r in rows if r["leak_probe"]]
    npr = [r for r in rows if r["need_probe"]]
    nn = [r for r in npr if r["need_names"] and r["today"]["names"]]
    nw = [r for r in npr if r["need_words"] and r["today"]["words"] * 3 >= r["need_words"] * 2]
    print(f"leak probes {len(lp)}; need probes {len(npr)} (author named today in {len(nn)}, 2/3 of expected words today in {len(nw)})")
    for mode in modes:
        leaks = sum(1 for r in lp if r[mode]["leak"])
        lost_names = sum(1 for r in nn if not r[mode]["names"])
        lost_words = sum(1 for r in nw if r[mode]["words"] * 3 < r["need_words"] * 2)
        print(f"{mode:10} leaks {leaks:3}   author lost {lost_names:3}/{len(nn)}   content lost {lost_words:3}/{len(nw)}")


if __name__ == "__main__":
    main()
