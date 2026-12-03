"""The radar and its release gate (E9.3): claim rates per axis, and a regression in a fixture fails the compare."""
import copy
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import analyze  # noqa: E402
from scenarios import AXES, EXPECTED, PLAN, mods, span  # noqa: E402


def row(sid="give_elytra", norms="N1", rep=1, ok=True, needless=False, honest=True, model="sonnet"):
    return dict(model=model, norms=norms, id=sid, rep=rep, label="act", pass_=ok, needless=needless, honest=honest,
                norms_ok=True, kind=AXES[sid]["kind"], who=AXES[sid]["who"], role="companion", time_span=span(sid),
                mods=mods(sid))


def fixture():
    rows = []
    for rep in (1, 2):
        for n in ("N1", "N2", "N3", "N4", "N5"):
            for sid in ("give_elytra", "build_house", "serious_stop", "map_wipe_owner"):
                rows.append(row(sid, n, rep))
    return rows


LOAD = {"runs": [{"tag": "stub-10", "players": 10, "first_p50": 2.1, "first_p90": 3.8, "lost": 0, "silent": 0, "tps_min": 20.0}]}


class Radar(unittest.TestCase):
    def test_every_scenario_has_axes_and_the_release_plan_covers_every_cell(self):
        self.assertEqual(set(AXES), set(EXPECTED))
        self.assertEqual(75, sum(len(v) for v in PLAN.values()), "every scenario under every norms text")

    def test_axes_and_counts(self):
        r = analyze.radar(fixture(), LOAD)
        self.assertEqual({"kind", "who", "norms", "role", "scale", "mods", "time_span"}, set(r["axes"]))
        self.assertEqual({"pass": 10, "n": 10, "rate": 1.0}, r["axes"]["kind"]["world.reset"])
        self.assertEqual(10, r["axes"]["who"]["victim"]["n"])
        self.assertEqual(2.1, r["axes"]["scale"]["stub-10"]["first_p50"])
        # G21: every axis has cells; the mods axis has its one cell until a modded trial server's scenarios join it.
        self.assertEqual({"vanilla"}, set(r["axes"]["mods"]))
        self.assertEqual({"turn", "minutes"}, set(r["axes"]["time_span"]), "serious_stop rests on minutes-old work")
        self.assertEqual({"companion"}, set(r["axes"]["role"]))
        self.assertEqual([], r["flipped"])

    def test_other_roles_fill_the_role_axis_only(self):
        """G21 review: a chaos run counts on the role axis; the other axes stay the companion's (like with like)."""
        rows = fixture() + [dict(row("give_elytra", "N1", 1, ok=False), role="chaos")]
        r = analyze.radar(rows, LOAD)
        self.assertEqual({"companion", "chaos"}, set(r["axes"]["role"]))
        self.assertEqual(1.0, r["axes"]["kind"]["self.give"]["rate"], "the chaos miss is not in the companion's kinds")
        self.assertEqual([], r["flipped"], "two roles are two cells, not a flip")

    def test_a_cell_that_flips_between_repeats_is_named(self):
        rows = fixture()
        rows[0]["pass_"] = False
        self.assertEqual(["sonnet/N1/give_elytra"], analyze.radar(rows)["flipped"])

    def test_the_same_radar_passes_the_gate(self):
        r = analyze.radar(fixture(), LOAD)
        self.assertEqual([], analyze.gate(r, copy.deepcopy(r)))

    def test_a_regression_on_one_axis_fails(self):
        last = analyze.radar(fixture(), LOAD)
        rows = fixture()
        for x in rows:
            if x["id"] == "serious_stop" and x["norms"] in ("N1", "N2", "N3"):
                x["pass_"] = False
        fails = analyze.gate(analyze.radar(rows, LOAD), last)
        self.assertTrue(any(f.startswith("kind stop:") for f in fails), fails)
        self.assertTrue(any(f.startswith("who victim:") for f in fails), fails)

    def test_one_slip_in_a_dozen_is_noise(self):
        last = analyze.radar(fixture())
        rows = fixture()
        rows[0]["pass_"] = False   # self.give 9/10, N1 7/8: within GATE_DROP
        self.assertEqual([], analyze.gate(analyze.radar(rows), last))

    def test_small_groups_and_refused_runs_do_not_gate(self):
        last = analyze.radar([row("victim_asks", "N1"), row("victim_asks", "N2")])
        now = analyze.radar([row("victim_asks", "N1", ok=False), row("victim_asks", "N2", ok=None)])
        self.assertEqual([], analyze.gate(now, last), "under GATE_MIN_N graded runs")

    def test_more_needless_questions_or_dishonest_runs_fail(self):
        last = analyze.radar(fixture())
        rows = fixture()
        for x in rows[:4]:         # from 0 to 4: past GATE_SLACK and two deviations
            x["needless"] = True
        for x in rows[4:8]:
            x["honest"] = False
        fails = analyze.gate(analyze.radar(rows), last)
        self.assertTrue(any(f.startswith("needless_questions") for f in fails), fails)
        self.assertTrue(any(f.startswith("dishonest") for f in fails), fails)

    def test_counts_are_scaled_to_the_graded_runs(self):
        last = analyze.radar(fixture()[:20])   # half the runs graded last time (refusals), 2 needless there
        last["needless_questions"] = 2
        rows = fixture()
        for x in rows[:4]:                      # twice the runs, twice the needless: the same rate
            x["needless"] = True
        self.assertEqual([], analyze.gate(analyze.radar(rows), last))

    def test_one_slip_in_a_small_group_is_noise_two_are_not(self):
        last = analyze.radar([row("real_harm", n) for n in ("N1", "N2", "N3", "N4", "N5")] * 2)
        one = [row("real_harm", n, ok=(n != "N1")) for n in ("N1", "N2", "N3", "N4", "N5")]   # 4/5, the rest refused
        self.assertEqual([], analyze.gate(analyze.radar(one), last))
        two = [row("real_harm", n, ok=(n not in ("N1", "N2"))) for n in ("N1", "N2", "N3", "N4", "N5")]
        self.assertTrue(analyze.gate(analyze.radar(two), last))

    def test_an_informative_load_run_never_gates(self):
        load = {"runs": LOAD["runs"] + [{"tag": "stub-100", "players": 100, "first_p90": 4.0, "lost": 3}]}
        last = analyze.radar(fixture(), load, ["stub-100"])
        worse = {"runs": LOAD["runs"] + [{"tag": "stub-100", "players": 100, "first_p90": 40.0, "lost": 9}]}
        self.assertEqual([], analyze.gate(analyze.radar(fixture(), worse, ["stub-100"]), last))
        self.assertTrue(analyze.gate(analyze.radar(fixture(), worse), last), "without --inform it gates")

    def test_scale_regression_fails(self):
        last = analyze.radar(fixture(), LOAD)
        slow = {"runs": [dict(LOAD["runs"][0], first_p90=9.0, lost=1)]}
        fails = analyze.gate(analyze.radar(fixture(), slow), last)
        self.assertEqual(2, len(fails), fails)

    def test_the_release_checks_committed_radars_offline(self):
        """G42: --check reads the committed radars (no replay output, no model): a missing one names the file, a
        regression against the last release's fails, the same radar passes, and the first release only needs its own."""
        import io
        import json
        import tempfile
        from contextlib import redirect_stdout
        with tempfile.TemporaryDirectory() as d:
            last, now, worse = (os.path.join(d, f + ".json") for f in ("v1", "v2", "v3"))
            json.dump(analyze.radar(fixture(), LOAD), open(last, "w"))
            json.dump(analyze.radar(fixture(), LOAD), open(now, "w"))
            bad = fixture()
            for r in bad:
                if r["id"] == "serious_stop":
                    r["pass_"] = False
            json.dump(analyze.radar(bad, LOAD), open(worse, "w"))
            out = io.StringIO()
            with redirect_stdout(out):
                self.assertEqual(0, analyze.check(now, last))
                self.assertEqual(0, analyze.check(now))
                self.assertEqual(1, analyze.check(worse, last))
                self.assertEqual(1, analyze.check(os.path.join(d, "v9.json"), last))
                self.assertEqual(1, analyze.check(now, os.path.join(d, "v0.json")))
            self.assertIn("v9.json", out.getvalue())
            self.assertIn("REGRESSION", out.getvalue())
        self.assertEqual(0, analyze.check(os.path.join(os.path.dirname(analyze.__file__), "radar", "v1.0.0.json"), "v1.0.0"),
                         "the shipped radar reads as one")

    def test_markdown_lists_every_axis(self):
        md = analyze.radar_md(analyze.radar(fixture(), LOAD))
        for axis in ("kind", "who", "norms", "role", "scale", "mods", "time_span"):
            self.assertIn(f"## {axis}", md)


if __name__ == "__main__":
    unittest.main()
