"""The release load gate (gate.py) on small made-up run directories: each number counts what its rule says and the
gate fails exactly the runs VISION's scale axis and the old gate's thresholds rule out (README.md, "Release load
gate")."""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import gate as G  # noqa: E402
from test_records import to_event  # noqa: E402
from test_score import write  # noqa: E402


def stub(read, redelivered=()):
    return "stub " + json.dumps({"read": list(read), "redelivered": list(redelivered)})


def reply(seq, t, player, read, redelivered=()):
    return to_event(seq, t, player, stub(read, redelivered), source=("mind", f"companion-{player}"))


def line(player, k, t):
    return {"type": "line", "player": player, "k": k, "text": f"load line {k}", "t": t}


HOST = [{"t": 0, "kind": "host_start", "stub_claude": 2000}]
SAMPLES = [{"t": 1000, "mspt": 4.0, "tps": 20.0}, {"t": 6000, "mspt": 8.0, "tps": 19.5}, {"t": 11000, "mspt": 6.0, "tps": 20.0}]


def deliveries(steps):
    """The host's hand-overs of the lines: each player's k-th line is delivery d<k> of companion-<player>."""
    out, k = [], {}
    for s in sorted((s for s in steps if s.get("type") == "line"), key=lambda s: s["t"]):
        k[s["player"]] = k.get(s["player"], 0) + 1
        out.append({"t": s["t"] + 50, "kind": "deliver", "mind": f"companion-{s['player']}", "delivery": f"d{k[s['player']]}",
                    "item": "line", "redelivered": False})
    return out


class Run:
    def __init__(self, steps, events, host=HOST, samples=SAMPLES, botlog=(), gate=None, delivered=None):
        self.tmp = tempfile.TemporaryDirectory()
        d = self.dir = self.tmp.name
        write(d, "steps.jsonl", steps)
        write(d, "events.jsonl", events)
        write(d, "host/host.jsonl", list(host) + (deliveries(steps) if delivered is None else delivered))
        write(d, "samples.jsonl", samples)
        json.dump(list(botlog), open(os.path.join(d, "botlog.json"), "w"))
        json.dump({"gate": dict({"tag": "stub-2", "stub_ms": 2000}, **(gate or {}))}, open(os.path.join(d, "run.json"), "w"))

    def __enter__(self):
        return G.analyze(self.dir)

    def __exit__(self, *a):
        self.tmp.cleanup()


GOOD_STEPS = [line("lt_01", 1, 1000), line("lt_02", 1, 1200), line("lt_01", 2, 8000), line("lt_02", 2, 9000)]
GOOD_EVENTS = [reply(1, 3100, "lt_01", ["d1"]), reply(2, 3700, "lt_02", ["d1"]),
               reply(3, 10200, "lt_01", ["d2"]), reply(4, 12000, "lt_02", ["d2"])]


class Numbers(unittest.TestCase):
    def test_first_answer_per_line_in_its_window_and_the_server(self):
        with Run(GOOD_STEPS, GOOD_EVENTS) as r:
            self.assertEqual((r["players"], r["lines"], r["answered"], r["lost"], r["late"]), (2, 4, 4, 0, 0))
            # 2.1, 2.5, 2.2, 3.0 s
            self.assertEqual(r["first_p50"], 2.35)
            self.assertEqual(r["first_max"], 3.0)
            self.assertEqual((r["mspt_p50"], r["mspt_max"], r["tps_min"]), (6.0, 8.0, 19.5))
            self.assertTrue(r["stub"])
            self.assertEqual(G.gate(r), [])

    def test_late_is_answered_after_the_next_line_lost_never(self):
        steps = [line("lt_01", 1, 1000), line("lt_01", 2, 5000), line("lt_01", 3, 9000)]
        events = [reply(1, 6000, "lt_01", ["d1"]), reply(2, 6500, "lt_01", ["d2"])]
        with Run(steps, events) as r:
            # line 1's answer came after line 2 was sent; nothing ever named line 3's delivery
            self.assertEqual((r["answered"], r["late"], r["lost"]), (2, 1, 1))
            self.assertEqual(r["first_max"], 5.0)
            self.assertEqual(r["detail"]["lost"], [{"player": "lt_01", "k": 3, "delivery": "d3"}])
            self.assertIn("1 line(s) lost (never answered)", G.gate(r))

    def test_a_line_is_answered_only_by_a_reply_naming_its_delivery(self):
        # line 2 is never answered; line 3's answer comes after it and must not count for it
        steps = [line("lt_01", 1, 1000), line("lt_01", 2, 5000), line("lt_01", 3, 130000)]
        events = [reply(1, 3000, "lt_01", ["d1"]), reply(2, 132000, "lt_01", ["d3"])]
        with Run(steps, events) as r:
            self.assertEqual((r["answered"], r["late"], r["lost"]), (2, 0, 1))
            self.assertEqual(r["detail"]["lost"], [{"player": "lt_01", "k": 2, "delivery": "d2"}])

    def test_a_line_that_never_became_a_delivery_is_lost(self):
        delivered = deliveries([line("lt_01", 1, 1000)])
        with Run([line("lt_01", 1, 1000), line("lt_01", 2, 5000)], [reply(1, 3000, "lt_01", ["d1"])], delivered=delivered) as r:
            self.assertEqual(r["detail"]["lost"], [{"player": "lt_01", "k": 2, "delivery": None}])

    def test_a_delivery_named_twice_in_one_host_life_is_answered_twice(self):
        events = GOOD_EVENTS + [reply(5, 10500, "lt_01", ["d2"])]
        with Run(GOOD_STEPS, events) as r:
            self.assertEqual(r["answered_twice"], 1)
            self.assertEqual(r["detail"]["answered_twice"], ["companion-lt_01:d2"])
            self.assertIn("1 delivery(ies) answered twice", G.gate(r))

    def test_answered_again_after_a_restart_is_counted_apart_and_not_gated(self):
        events = GOOD_EVENTS + [reply(5, 10500, "lt_01", ["d2", "d3"], redelivered=["d2"])]
        with Run(GOOD_STEPS, events) as r:
            self.assertEqual((r["answered_twice"], r["answered_again_after_restart"]), (0, 1))
            self.assertEqual(G.gate(r), [])

    def test_a_reply_that_is_not_a_stub_line_is_foreign(self):
        events = GOOD_EVENTS + [to_event(9, 3300, "lt_01", "Hello there!", source=("mind", "companion-lt_01"))]
        with Run(GOOD_STEPS, events) as r:
            self.assertEqual(r["foreign"], 1)
            self.assertIn("1 reply(ies) not from the stub", G.gate(r))

    def test_the_measurers_own_lines_and_other_players_do_not_count(self):
        events = GOOD_EVENTS + [to_event(9, 1500, "lt_01", "setup", source=("agent", "driver")),
                                to_event(10, 1500, "someone", "hi", source=("mind", "companion-someone"))]
        with Run(GOOD_STEPS, events) as r:
            self.assertEqual((r["foreign"], r["first_max"]), (0, 3.0))


class Verdict(unittest.TestCase):
    def test_a_run_that_measured_nothing_fails(self):
        with Run([], [], samples=[]) as r:
            fails = G.gate(r)
        self.assertIn("no line in the run (the bots did not play)", fails)
        self.assertIn("no TPS sample (the server's tick rate was not measured)", fails)

    def test_a_host_not_on_the_stub_fails(self):
        host = HOST + [{"t": 5000, "kind": "host_start", "stub_claude": 0}]
        with Run(GOOD_STEPS, GOOD_EVENTS, host=host) as r:
            self.assertFalse(r["stub"])
            self.assertIn("the host was not on the stub (stub_claude) for the whole run", G.gate(r))

    def test_tps_below_18_not_sent_and_kicks_fail(self):
        steps = GOOD_STEPS + [{"type": "not_sent", "player": "lt_02", "k": 3, "t": 15000}]
        samples = SAMPLES + [{"t": 16000, "mspt": 70.0, "tps": 14.2}]
        botlog = [{"t": 5000, "player": "lt_01", "kind": "kicked", "reason": "duplicate_login"}]
        with Run(steps, GOOD_EVENTS, samples=samples, botlog=botlog) as r:
            fails = G.gate(r)
        self.assertIn("TPS fell to 14.2 (gate 18.0)", fails)
        self.assertIn("1 line(s) never sent (a bot was offline)", fails)
        self.assertIn("1 kick(s) of a scripted player (a void run)", fails)

    def test_a_kill_run_that_killed_nothing_or_did_not_restart_fails(self):
        with Run(GOOD_STEPS, GOOD_EVENTS, gate={"kill_host_after": 40}) as r:
            self.assertIn("the host was to be killed and was not (the run proves nothing about a restart)", G.gate(r))
        kill = [{"type": "kill", "t": 4000}]
        with Run(GOOD_STEPS + kill, GOOD_EVENTS, gate={"kill_host_after": 40}) as r:
            self.assertIn("the killed host was not started again", G.gate(r))
        with Run(GOOD_STEPS + kill + [{"type": "restart_failed", "t": 9000}], GOOD_EVENTS, gate={"kill_host_after": 40}) as r:
            self.assertIn("the killed host was not started again", G.gate(r))
        with Run(GOOD_STEPS + kill + [{"type": "restart", "t": 9000}], GOOD_EVENTS, gate={"kill_host_after": 40}) as r:
            self.assertEqual(G.gate(r), [])

    def test_lines_a_player_never_typed_nor_recorded_are_missing(self):
        with Run(GOOD_STEPS, GOOD_EVENTS, gate={"players": 2, "lines": 3}) as r:
            self.assertEqual(r["missing"], 2)
            self.assertIn("2 line(s) missing (a player stopped before its last line)", G.gate(r))
        with Run(GOOD_STEPS, GOOD_EVENTS, gate={"players": 2, "lines": 2}) as r:
            self.assertEqual(G.gate(r), [])

    def test_a_mind_failure_the_host_told_fails(self):
        host = HOST + [{"t": 5000, "kind": "limit", "reason": "failed", "mind": "companion-lt_01", "detail": "x"}]
        with Run(GOOD_STEPS, GOOD_EVENTS, host=host) as r:
            self.assertIn("the host told 1 mind failure(s) (limit failed)", G.gate(r))

    def test_a_missing_run_directory_fails_instead_of_crashing(self):
        with tempfile.TemporaryDirectory() as d:
            r = G.analyze(os.path.join(d, "stub-100"))
        self.assertEqual((r["tag"], r["lines"]), ("stub-100", 0))
        self.assertIn("no line in the run (the bots did not play)", G.gate(r))

    def test_against_the_last_release_p90_and_tps(self):
        with Run(GOOD_STEPS, GOOD_EVENTS) as r:
            p90 = r["first_p90"]   # 2.85
            self.assertEqual(G.gate(r, {"first_p90": (p90 - 1) / 1.5 + 0.01, "tps_min": 20.0}), [])
            fails = G.gate(r, {"first_p90": (p90 - 1) / 1.5 - 0.1, "tps_min": 21.0})
        self.assertTrue(any(f.startswith("first answer p90") for f in fails))
        self.assertIn("TPS min 19.5 against 21.0 in the last release", fails)

    def test_cli_gate_exit_inform_and_baseline_file(self):
        ok = Run(GOOD_STEPS, GOOD_EVENTS)
        bad = Run([line("lt_01", 1, 1000)], [], gate={"tag": "stub-bad"})
        try:
            with tempfile.TemporaryDirectory() as out:
                j, md = os.path.join(out, "gate.json"), os.path.join(out, "gate.md")
                self.assertEqual(G.main([ok.dir, "--json", j, "--md", md, "--gate"]), 0)
                saved = json.load(open(j))["runs"][0]
                self.assertEqual((saved["tag"], saved["lines"], saved["first_p90"]), ("stub-2", 4, 2.85))
                self.assertIn("| stub-2 | 2 | 4 | 0 | 0 | 0 |", open(md).read())
                self.assertEqual(G.main([ok.dir, bad.dir, "--gate"]), 1)
                self.assertEqual(G.main([ok.dir, bad.dir, "--gate", "--inform", "stub-bad"]), 0)
                worse = os.path.join(out, "last.json")
                json.dump({"runs": [dict(saved, first_p90=0.5)]}, open(worse, "w"))
                self.assertEqual(G.main([ok.dir, "--gate", "--baseline", worse]), 1)
        finally:
            ok.tmp.cleanup()
            bad.tmp.cleanup()


if __name__ == "__main__":
    unittest.main()
