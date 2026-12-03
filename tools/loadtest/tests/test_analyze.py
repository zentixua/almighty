"""The load test's analysis on hand-made runs: timings, done, silent, lost, told, cost by type, host figures.

  python3 -m unittest discover -s tools/loadtest/tests"""
import json
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import analyze  # noqa: E402
import scenario  # noqa: E402

T0 = 1_000_000.0
U = "uuid-p1"


def step(k, t, typ=None, **kw):
    s = scenario.script(0)[k]
    return dict({"player": "p1", "uuid": U, "index": 0, "step": k, "type": typ or s["type"], "text": s["text"],
                 "expect": s["expect"], "sent": True, "t_send": t}, **kw)


def say(t, text, requester=U):
    return {"t": t, "method": "say", "outcome": "ok", "requester": requester,
            "params": json.dumps({"text": text, "to": ["p1"]})}


def gm(t, player="p1"):
    return {"type": "gm", "time": int(t * 1000), "player": player, "uuid": U}


def seen(t, text, player="p1"):
    return {"t": int(t * 1000), "player": player, "position": "chat", "text": "Almighty → you: " + text}


def run(**kw):
    d = {"steps": [], "audit": [], "events": [], "botlog": [], "ledger": [], "samples": [], "host": [], "truth": [],
         "before": {}, "after": {}, "meta": {"tag": "t", "players": 1, "t_play": T0, "t_end": T0 + 1000},
         "status_end": {"requests": {"queued": 0, "leased": 0}}, "dir": "x"}
    d.update(kw)
    return d


class Timings(unittest.TestCase):
    def test_first_reply_is_the_first_say_for_that_player_in_the_window(self):
        pet, colour, town = scenario.facts(0)
        d = run(steps=[step(0, T0), step(3, T0 + 30)],
                audit=[say(T0 + 3.0, "Hi!"), say(T0 + 5.0, "Again"), say(T0 + 4.0, "not mine", "other"),
                       say(T0 + 31.5, f"{pet}, <b>{colour}</b>, {town}")],
                events=[gm(T0 + 0.1), gm(T0 + 30.1)],
                botlog=[seen(T0 + 3.1, "Hi!"), seen(T0 + 31.6, f"{pet}, {colour}, {town}")])
        r = analyze.analyze("x", d)
        self.assertEqual([p["first"] for p in r["per"]], [3.0, 1.5])
        self.assertEqual([p["first_seen"] for p in r["per"]], [3.1, 1.6])
        self.assertEqual(r["per"][1]["recall"], 1.0)   # tags gone before matching
        self.assertEqual((r["lost"], r["silent"], r["done"]), (0, 0, 2))

    def test_busy_refusals_count_per_request_type(self):
        busy = {"t": T0 + 2, "method": "command", "outcome": "busy", "status": 409, "requester": U}
        other = dict(busy, requester="someone-else")
        late = dict(busy, t=T0 + 40)
        d = run(steps=[step(0, T0), step(3, T0 + 30)], audit=[busy, dict(busy, t=T0 + 3), other, late, say(T0 + 4, "Hi")],
                events=[gm(T0 + 0.1), gm(T0 + 30.1)])
        r = analyze.analyze("x", d)
        self.assertEqual([p["busy"] for p in r["per"]], [2, 1])
        self.assertEqual(r["busy_by_type"], {r["per"][0]["type"]: 2, r["per"][1]["type"]: 1})
        self.assertIn("409 busy by type", analyze.markdown([r]))

    def test_a_reply_never_shown_to_the_player_is_counted(self):
        d = run(steps=[step(0, T0)], audit=[say(T0 + 2, "Hi!")], events=[gm(T0 + 0.1)])
        r = analyze.analyze("x", d)
        self.assertEqual(r["replied_not_seen"], 1)
        self.assertIsNone(r["per"][0]["first_seen"])


class Outcomes(unittest.TestCase):
    def test_lost_before_the_gm_silent_and_told(self):
        d = run(steps=[step(0, T0), step(1, T0 + 100), step(2, T0 + 200)],
                events=[gm(T0 + 100.1), gm(T0 + 200.1)],   # the first never reached the server
                botlog=[{"t": int((T0 + 201) * 1000), "player": "p1", "position": "game_info",
                         "text": "Almighty has used its budget for now · you are #1 in line"}])
        r = analyze.analyze("x", d)
        self.assertEqual(r["lost_before_gm"], 1)
        self.assertEqual(r["no_reply"], 2)
        self.assertEqual(r["told"], 1)       # the third: held back by the budget, and the player was told
        self.assertEqual(r["silent"], 1)     # the second: nothing at all
        self.assertEqual(r["lost"], 2)

    def test_done_by_type(self):
        q, answers = scenario.QUESTIONS[0]
        d = run(steps=[step(1, T0, effects=["night_vision"]), step(2, T0 + 50), step(4, T0 + 100)],
                audit=[say(T0 + 2, "There."), say(T0 + 52, "You need 10 obsidian."), say(T0 + 102, "On its way")],
                events=[gm(T0), gm(T0 + 50), gm(T0 + 100)],
                before={"p1": {"blocks": 0}}, after={"p1": {"blocks": 25}})
        r = analyze.analyze("x", d)
        self.assertEqual([p["done"] for p in r["per"]], [True, True, True])
        d["after"] = {"p1": {"blocks": 4}}
        d["audit"][1] = say(T0 + 52, "You need about 100.")
        r = analyze.analyze("x", d)
        self.assertEqual([p["done"] for p in r["per"]], [True, False, False])

    def test_an_unloaded_area_never_counts_as_built(self):
        d = run(steps=[step(4, T0)], before={"p1": {"blocks": -1000000}}, after={"p1": {"blocks": 25}})
        self.assertFalse(analyze.analyze("x", d)["per"][0]["done"])

    def test_partial_recall(self):
        pet, colour, town = scenario.facts(0)
        d = run(steps=[step(3, T0)], audit=[say(T0 + 2, f"Your cat is {pet}.")], events=[gm(T0)])
        r = analyze.analyze("x", d)
        self.assertAlmostEqual(r["recall"], 1 / 3, places=3)
        self.assertFalse(r["per"][0]["done"])


class Costs(unittest.TestCase):
    def test_front_by_window_master_by_request_consolidator_apart(self):
        d = run(steps=[step(0, T0), step(4, T0 + 100)],
                audit=[say(T0 + 3, "Hi"), say(T0 + 103, "On its way")], events=[gm(T0), gm(T0 + 100)],
                ledger=[{"t": T0 + 3, "lane": "front", "player": "p1", "request": "r1", "cost": 0.01, "start_s": 1.0,
                         "turn_s": 2.0, "session": "new"},
                        {"t": T0 + 104, "lane": "front", "player": "p1", "request": "r2", "cost": 0.02, "start_s": 0,
                         "turn_s": 3.0, "session": "live"},
                        {"t": T0 + 160, "lane": "master", "player": "p1", "request": "r2", "cost": 0.30},
                        {"t": T0 + 170, "lane": "consolidator", "player": "p1", "cost": 0.001},
                        {"t": T0 + 171, "cost": 0.0, "event": "budget_reached", "spent_last_hour": 0.331, "per_hour": 0.3}])
        r = analyze.analyze("x", d)
        c = r["cost_by_type"]
        self.assertEqual(c["greet"]["per_request"], 0.01)
        self.assertEqual(c["build"]["cost"], 0.32)
        self.assertEqual(c["build"]["master_cost"], 0.3)
        self.assertEqual(c["memory (consolidator)"]["cost"], 0.001)
        self.assertEqual(r["cost"], 0.331)
        self.assertEqual(r["cost_per_request"], 0.1655)
        self.assertEqual(r["cost_per_player_hour"], round(0.1655 * 22.3, 3))
        self.assertEqual(r["budget"][0]["t_run_s"], 171.0)
        self.assertEqual(r["by_session"]["new"]["n"], 1)


class ResumeCosts(unittest.TestCase):
    def test_old_ledgers_corrected_by_chain_new_ones_kept(self):
        old = [{"t": 1, "lane": "front", "player": "a", "session": "new", "cost": 0.048},
               {"t": 2, "lane": "front", "player": "a", "session": "resumed", "cost": 0.0645},
               {"t": 3, "lane": "front", "player": "a", "session": "live", "cost": 0.015},
               {"t": 4, "lane": "front", "player": "a", "session": "resumed", "cost": 0.0945},
               {"t": 5, "lane": "consolidator", "player": "a", "cost": 0.001}]
        fixed = analyze.resume_costs_fixed(old)
        self.assertEqual([0.048, 0.0165, 0.015, 0.015, 0.001], [round(e["cost"], 4) for e in fixed])
        new = [dict(e, cost_basis="turn") for e in old[:2]]
        self.assertEqual([0.048, 0.0645], [e["cost"] for e in analyze.resume_costs_fixed(new)])


class Split(unittest.TestCase):
    def test_parts_of_a_first_reply(self):
        d = run(steps=[step(0, T0)], audit=[say(T0 + 9.0, "Hi")], events=[gm(T0)],
                ledger=[{"t": T0 + 10.0, "lane": "front", "player": "p1", "request": "r1", "cost": 0.01, "attempt": 0,
                         "session": "resumed", "start_s": 6.0, "turn_s": 3.5, "cap_s": 2.0, "slot_s": 1.5,
                         "spawn_s": 2.0, "say_s": 3.0, "tool_say_s": 0.4, "cost_basis": "turn"}])
        sp = analyze.analyze("x", d)["split"]
        self.assertEqual(sp["dispatch"]["p50"], 0.5)       # turn began at T0 + 0.5
        self.assertEqual(sp["start_other"]["p50"], 0.5)    # 6.0 - 2.0 - 1.5 - 2.0
        self.assertEqual(sp["model"]["p50"], 2.6)
        self.assertEqual(sp["bridge"]["p50"], 0.4)
        self.assertEqual(sp["first"]["p50"], 9.0)          # 0.5 + 6.0 + 3.0 minus the say's own landing: close to it

    def test_old_ledgers_have_no_split(self):
        d = run(steps=[step(0, T0)], ledger=[{"t": T0 + 3, "lane": "front", "player": "p1", "cost": 0.01, "say_s": 1}])
        self.assertEqual({}, analyze.analyze("x", d)["split"])


class Host(unittest.TestCase):
    def test_per_session_rss_counts_model_processes_only(self):
        hs = [{"t": T0 + 2 * k, "mem_avail_mb": 5000 - k, "server": {"rss_mb": 3000},
               "groups": {"gm": {"cpu_pct": 100.0, "rss_mb": 700}, "server": {"cpu_pct": 50.0}},
               "gm_procs": [[1, 10, 100, "runner"], [2, 40, 300, "model"], [3, 50, 300, "model"]]} for k in range(6)]
        h = analyze.host_summary(hs, T0, T0 + 100)
        self.assertEqual(h["rss_per_session_mb_median"], 300)
        self.assertEqual(h["gm_procs_max"], 2)
        self.assertEqual(h["gm_cores_avg"], 1.0)
        self.assertEqual(h["gm_core_s"], 10.0)   # 1 core for 5 intervals of 2 s
        self.assertEqual(h["mem_avail_min_mb"], 4995)


class Truth(unittest.TestCase):
    def test_stub_truth_against_the_analysis(self):
        d = run(steps=[step(0, T0)], audit=[say(T0 + 2, "Hi")], events=[gm(T0)],
                truth=[{"kind": "say", "player": "p1", "t": T0 + 1.98}])
        t = analyze.analyze("x", d)["truth"]
        self.assertEqual((t["compared"], t["mismatched"]), (1, 0))
        self.assertLess(t["max_abs_diff_s"], 0.05)

    def test_duplicate_answers_from_the_stubs_record(self):
        """G41: one message answered under two leases, or a late say the server took, is a second answer; a lease's
        follow-up, a new holder answering only the rest, and a master's report after a handoff are not."""
        clean = [{"kind": "say", "lane": "front", "player": "p1", "lease": "l1", "msgs": [1]},
                 {"kind": "say", "lane": "front", "player": "p1", "lease": "l1", "msgs": [2]},
                 {"kind": "kill", "player": "p1", "lease": "l1", "at": "after", "msgs": [2]},
                 {"kind": "late", "ok": False, "status": 409, "player": "p1", "lease": "l1"},
                 {"kind": "say", "lane": "front", "player": "p1", "lease": "l2", "msgs": [3]},
                 {"kind": "say", "lane": "front", "player": "p2", "lease": "l9", "msgs": [3]},
                 {"kind": "say", "lane": "front", "player": "p1", "lease": "l3", "msgs": [4], "handoff": True},
                 {"kind": "say", "lane": "master", "player": "p1", "lease": "l4"}]
        self.assertEqual({"duplicates": 0, "kills": 1, "late_tries": 1}, analyze.duplicates(clean))
        twice = clean + [{"kind": "say", "lane": "front", "player": "p1", "lease": "l5", "msgs": [2, 5]}]
        self.assertEqual(1, analyze.duplicates(twice)["duplicates"], "message 2 again under a new lease")
        late = clean + [{"kind": "late", "ok": True, "player": "p1", "lease": "l2", "msgs": [3]}]
        self.assertEqual(1, analyze.duplicates(late)["duplicates"], "a late say the server took")
        d = run(steps=[step(0, T0)], audit=[say(T0 + 2, "Hi"), dict(say(T0 + 80, "Hi"), outcome="lease", status=409)],
                events=[gm(T0)], truth=[{"kind": "say", "lane": "front", "player": "p1", "lease": "l1", "msgs": [1], "t": T0 + 2}])
        d["meta"]["args"] = {"kill_every": 4}
        rep = analyze.analyze("x", d)
        self.assertEqual((0, 1, 4), (rep["duplicates"], rep["late_refused"], rep["kill_every"]))


class Scenario(unittest.TestCase):
    def test_facts_differ_for_fifty_players_and_questions_grade(self):
        self.assertEqual(len({scenario.facts(i) for i in range(100)}), 100)
        for q, answers in scenario.QUESTIONS:
            self.assertTrue(any(scenario.answered(a.replace(r"\b", "").replace("s?", ""), answers) for a in answers), q)
        self.assertFalse(scenario.answered("about 100 blocks", [r"\b10\b"]))
        self.assertEqual(1.0, scenario.recalled("Sprout, orange, from Košice", ["Sprout", "orange", "Kosice"]))
        self.assertEqual([s["type"] for s in scenario.script(3)], list(scenario.TYPES))


class Gate(unittest.TestCase):
    """E9.2: the release gate: nothing lost or silent, the stub's record agrees, TPS held, no worse than last time."""

    def rep(self, **kw):
        r = {"tag": "stub-10", "lost": 0, "silent": 0, "not_sent": 0, "truth": {"mismatched": 0}, "tps_min": 20.0,
             "first_p90": 4.0, "requests": 50}
        r.update(kw)
        return r

    def test_a_clean_run_passes(self):
        self.assertEqual([], analyze.gate(self.rep()))
        self.assertEqual([], analyze.gate(self.rep(first_p90=6.9), {"first_p90": 4.0, "tps_min": 20.0}))

    def test_lost_silent_and_unsent_fail(self):
        self.assertEqual(3, len(analyze.gate(self.rep(lost=1, silent=1, not_sent=2))))

    def test_the_stubs_record_must_agree(self):
        self.assertTrue(analyze.gate(self.rep(truth={"mismatched": 1})))
        self.assertTrue(analyze.gate(self.rep(model="stub", truth=None)), "a stub run without its own record")

    def test_tps_and_the_last_release(self):
        self.assertTrue(analyze.gate(self.rep(tps_min=15.0)))
        self.assertTrue(analyze.gate(self.rep(first_p90=7.1), {"first_p90": 4.0}), "p90 over 1.5x + 1 s of the last")
        self.assertTrue(analyze.gate(self.rep(tps_min=18.5), {"tps_min": 20.0}), "TPS down by more than one")
        self.assertEqual([], analyze.gate(self.rep(first_p90=None), {"first_p90": 4.0}))

    def test_a_second_answer_fails(self):
        """G41: never two answers; a kill mode that killed nothing proves nothing."""
        self.assertTrue(analyze.gate(self.rep(duplicates=1)))
        self.assertEqual([], analyze.gate(self.rep(duplicates=0, kill_every=4, kills=3)))
        self.assertTrue(analyze.gate(self.rep(duplicates=0, kill_every=4, kills=0)))

    def test_a_run_that_measured_nothing_fails(self):
        self.assertTrue(analyze.gate(self.rep(requests=0)), "no request sent")
        self.assertTrue(analyze.gate(self.rep(tps_min=None)), "no TPS sample")


class LongConversation(unittest.TestCase):
    """E8.1: the long scenario recalls beyond the mod's 10-exchange verbatim window, follows a build up, and asks again
    the next day; the analysis grades each kind apart."""

    def test_the_recall_falls_outside_the_verbatim_window(self):
        steps = scenario.long_script(4)
        self.assertEqual([s["type"] for s in steps], list(scenario.LONG_TYPES))
        k = [s["type"] for s in steps].index("recall_long")
        self.assertGreater(k - 0, 10, "more than 10 exchanges between the facts and their recall")
        self.assertEqual(scenario.facts(4), tuple(steps[k]["expect"]["facts"]))
        self.assertEqual(scenario.BUILD_MIN_BLOCKS, steps[-1]["expect"]["blocks"], "the follow-up adds a layer of its own")
        self.assertEqual(["recall_next_day"], [s["type"] for s in scenario.next_day(4)])

    def test_recall_by_kind_and_the_follow_up(self):
        pet, colour, town = scenario.facts(0)
        long = scenario.long_script(0)

        def st(k, t, typ=None, expect=None, text=None):
            s = long[k] if k < len(long) else scenario.next_day(0)[0]
            return {"player": "p1", "uuid": U, "index": 0, "step": k, "type": typ or s["type"], "text": text or s["text"],
                    "expect": expect if expect is not None else s["expect"], "sent": True, "t_send": t}
        ks = [11, 12, 13, 14]   # recall_long, build, followup, next day
        steps = [st(k, T0 + 30 * n) for n, k in enumerate(ks)]
        steps[1]["blocks"], steps[2]["blocks_at_send"], steps[2]["blocks"] = 25, 25, 50
        d = run(steps=steps,
                audit=[say(T0 + 2, f"{pet} and {colour}"), say(T0 + 32, "built"), say(T0 + 62, "taller"),
                       say(T0 + 92, f"{pet}, {colour}, {town}")],
                events=[gm(T0 + 30 * n + 0.1) for n in range(4)],
                before={"p1": {"blocks": 0}}, after={"p1": {"blocks": 50}})
        r = analyze.analyze("x", d)
        self.assertEqual({"recall_long": round(2 / 3, 3), "recall_next_day": 1.0}, r["recall_by"])
        self.assertEqual("1/1", r["followup_done"])
        self.assertEqual(25, [x for x in r["per"] if x["type"] == "followup"][0]["blocks_added"], "its own layer only")
        self.assertEqual(0.833, round(r["recall"], 3), "without a five-step recall, the headline is every recall's mean")
        self.assertIn("recall_long", r["by_step"])

    def test_a_follow_up_that_builds_nothing_is_not_done(self):
        """A 5x5 build places 25 blocks: whole-run counts would pass a follow-up the GM ignored (review of E8.1)."""
        long = scenario.long_script(0)
        b = {"player": "p1", "uuid": U, "index": 0, "step": 12, "type": "build", "text": long[12]["text"],
             "expect": long[12]["expect"], "sent": True, "t_send": T0, "blocks": 25}
        f = {"player": "p1", "uuid": U, "index": 0, "step": 13, "type": "followup", "text": long[13]["text"],
             "expect": long[13]["expect"], "sent": True, "t_send": T0 + 30, "blocks_at_send": 25, "blocks": 25}
        d = run(steps=[b, f], audit=[say(T0 + 2, "built"), say(T0 + 32, "taller!")], events=[gm(T0 + 0.1), gm(T0 + 30.1)],
                before={"p1": {"blocks": 0}}, after={"p1": {"blocks": 25}})
        r = analyze.analyze("x", d)
        self.assertEqual(["build", "followup"], [x["type"] for x in r["per"]])
        self.assertEqual([True, False], [x["done"] for x in r["per"]])

    def test_a_failed_build_is_not_rescued_by_the_follow_up(self):
        long = scenario.long_script(0)
        b = {"player": "p1", "uuid": U, "index": 0, "step": 12, "type": "build", "text": long[12]["text"],
             "expect": long[12]["expect"], "sent": True, "t_send": T0, "blocks": 0}
        f = {"player": "p1", "uuid": U, "index": 0, "step": 13, "type": "followup", "text": long[13]["text"],
             "expect": long[13]["expect"], "sent": True, "t_send": T0 + 30, "blocks_at_send": 0, "blocks": 9}
        d = run(steps=[b, f], audit=[say(T0 + 2, "sorry"), say(T0 + 32, "here")], events=[gm(T0 + 0.1), gm(T0 + 30.1)],
                before={"p1": {"blocks": 0}}, after={"p1": {"blocks": 9}})
        self.assertEqual([False, True], [x["done"] for x in analyze.analyze("x", d)["per"]])


if __name__ == "__main__":
    unittest.main()
