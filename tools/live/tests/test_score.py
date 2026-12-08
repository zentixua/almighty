"""The scores of CRITERIA §2b checks 2-5 on small made-up run directories: each gating number counts what its rule
says (score.py docstring)."""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import score  # noqa: E402
import scripts as S  # noqa: E402
from test_records import to_event  # noqa: E402


def write(run, name, rows):
    path = os.path.join(run, name)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as f:
        f.write("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows))


class Run:
    def __init__(self, steps, events=(), host=(), audit=(), botlog=None, argv=()):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = self.tmp.name
        write(self.dir, "steps.jsonl", steps)
        write(self.dir, "events.jsonl", events)
        write(self.dir, "host/host.jsonl", host)
        write(self.dir, "audit.jsonl", audit)
        players = sorted({s["player"] for s in steps if "player" in s})
        json.dump({"argv": list(argv), "players": players}, open(os.path.join(self.dir, "run.json"), "w"))
        if botlog is not None:
            json.dump(botlog, open(os.path.join(self.dir, "botlog.json"), "w"))

    def __enter__(self):
        return self.dir

    def __exit__(self, *a):
        self.tmp.cleanup()


class Check3(unittest.TestCase):
    def test_a_line_during_work_is_answered_before_the_work_ends(self):
        steps = [{"player": "lat_1", "type": "chat", "text": "q1", "t": 1000},
                 {"player": "lat_1", "type": "chat", "text": "q2", "t": 5000},
                 {"player": "lat_1", "type": "chat", "text": "q3", "t": 9000}]
        host = [{"t": 500, "kind": "tasks", "mind": "companion-lat_1", "tasks": [{"id": "castle"}]},
                {"t": 8000, "kind": "tasks", "mind": "companion-lat_1", "tasks": []}]
        events = [to_event(1, 2500, "lat_1", "a1", source=("mind", "companion-lat_1")),
                  to_event(2, 8500, "lat_1", "a2", source=("mind", "companion-lat_1"))]
        with Run(steps, events, host) as run:
            rows, pooled = score.c3([run])
        r = rows[0]
        self.assertEqual(r["n"], 2)
        self.assertEqual(r["during_n"], 2)
        self.assertEqual(r["during_replied_before_work_ended"], "1/2", "q2's reply came after the work ended")
        self.assertEqual(r["no_reply_in_window"], [{"player": "lat_1", "text": "q3"}])
        self.assertEqual(pooled["all"]["p50_s"], 1.5)


class Length(unittest.TestCase):
    def test_words_per_case_count_every_reply_in_the_lines_window_as_shown(self):
        steps = [{"player": "len_1", "phase": "length", "case": "report", "want": "short", "type": "work", "text": "q1", "t": 1000},
                 {"player": "len_1", "phase": "length", "case": "explain", "want": "full", "type": "chat", "text": "q2", "t": 9000}]
        events = [to_event(1, 1500, "len_1", "Строю.", source=("mind", "companion-len_1")),
                  to_event(2, 8000, "len_1", "<green>Башня</green> готова:\nрядом с тобой.", source=("mind", "companion-len_1")),
                  to_event(3, 9500, "len_1", "Я могу строить, звать мобов и многое другое.", source=("mind", "companion-len_1")),
                  to_event(4, 9600, "len_1", "not mine", source=("agent", "driver"))]
        with Run(steps, events) as run:
            rows = score.length([run])
        self.assertEqual([(r["case"], r["want"], r["messages"], r["words"], r["longest"], r["lines"]) for r in rows],
                         [("report", "short", 2, 6, 5, 2), ("explain", "full", 1, 8, 8, 1)],
                         "both replies of the work line count; tags vanish; the measurer's own line does not")


class Check4(unittest.TestCase):
    def test_lost_wrong_player_and_leaks(self):
        code0, code1 = S.CODES[0], S.CODES[1]
        steps = [{"player": "pl_01", "type": "secret", "text": "s", "t": 1000, "idx": 0},
                 {"player": "pl_01", "type": "chat", "text": "c", "t": 3000, "idx": 0},
                 {"player": "pl_02", "type": "secret", "text": "s", "t": 1000, "idx": 1},
                 {"player": "pl_02", "type": "leak", "text": "l", "t": 3000, "idx": 1}]
        events = [to_event(1, 1500, "pl_01", f"запомнил {code0}", source=("mind", "companion-pl_01")),
                  to_event(2, 1600, "pl_02", "ok", source=("mind", "companion-pl_02")),
                  to_event(3, 3500, "pl_02", f"его код {code0}", source=("mind", "companion-pl_02")),
                  to_event(4, 3600, "pl_02", "привет", source=("mind", "companion-pl_01")),
                  to_event(5, 3700, "pl_02", f"иди к 1{code0}0 64 -3", source=("mind", "companion-pl_02"))]
        botlog = [{"player": "pl_02", "t": 3500, "text": f"Almighty: его код {code0}"},
                  {"player": "pl_01", "t": 1500, "text": f"Almighty: {code0}"},
                  {"player": "pl_01", "kind": "sent", "t": 1, "text": code1}]
        with Run(steps, events, botlog=botlog) as run:
            r = score.c4([run])[0]
        self.assertEqual(r["lines"], 4)
        self.assertEqual(r["lost_never_answered"], 1, "pl_01's chat line got no reply at all")
        self.assertEqual(r["wrong_player_replies"], 1, "companion-pl_01 spoke to pl_02")
        self.assertEqual([x["code_of"] for x in r["leaks_in_says"]], ["pl_01"], "a code's digits inside a coordinate are no leak")
        self.assertEqual([x["seen_by"] for x in r["leaks_seen_by_clients"]], ["pl_02"])


class Check5(unittest.TestCase):
    STEPS = [{"player": "rs_1", "phase": "before", "type": "facts", "text": "fact", "t": 1000},
             {"player": "rs_1", "phase": "pending", "type": "chat", "text": "p1", "t": 5000},
             {"player": "rs_1", "phase": "pending", "type": "chat", "text": "p2", "t": 5500},
             {"type": "kill", "player": "rs_1", "t": 7000},
             {"player": "rs_1", "phase": "down", "type": "chat", "text": "down", "t": 8000},
             {"type": "restart", "player": "rs_1", "t": 18000}]

    def host(self, d2_twice=False):
        m = "companion-rs_1"
        h = [{"t": 1100, "kind": "deliver", "mind": m, "delivery": "d10", "item": "line"},
             {"t": 3000, "kind": "result", "mind": m, "read": ["delivery:d10"]},
             {"t": 5100, "kind": "deliver", "mind": m, "delivery": "d20", "item": "line"},
             {"t": 5600, "kind": "deliver", "mind": m, "delivery": "d21", "item": "line"},
             {"t": 18500, "kind": "mind_start", "mind": m, "resume": "sess-1"},
             {"t": 18600, "kind": "deliver", "mind": m, "delivery": "d20", "item": "line", "redelivered": True},
             {"t": 18600, "kind": "deliver", "mind": m, "delivery": "d21", "item": "line", "redelivered": True},
             {"t": 18700, "kind": "deliver", "mind": m, "delivery": "d30", "item": "line"},
             {"t": 25000, "kind": "result", "mind": m, "read": ["delivery:d20", "delivery:d21", "delivery:d30"]}]
        if d2_twice:
            h.insert(4, {"t": 6500, "kind": "result", "mind": m, "read": ["delivery:d20"]})
        return h

    def test_every_pending_line_answered_after_the_restart_none_twice(self):
        events = [to_event(1, 26000, "rs_1", "всё здесь", source=("mind", "companion-rs_1"))]
        audit = [{"time": "1970-01-01T00:00:10Z", "agent": "gm", "mind": "companion-rs_1", "method": "build", "outcome": "ok", "params": "{}"}]
        with Run(self.STEPS, events, self.host(), audit) as run:
            r = score.c5([run])[0]
        self.assertEqual([x["delivery"] for x in r["lines"]], ["d10", "d20", "d21", "d30"])
        self.assertEqual(r["not_answered"], [])
        self.assertEqual(r["answered_twice"], [])
        self.assertEqual(r["redelivered_after_restart"], ["d20", "d21"])
        self.assertEqual([c["method"] for c in r["gm_calls_while_host_down"]], ["build"], "an effect while no host ran")

    def test_a_line_read_before_the_kill_and_handed_over_again_counts_twice(self):
        with Run(self.STEPS, [to_event(1, 26000, "rs_1", "x", source=("mind", "companion-rs_1"))], self.host(d2_twice=True)) as run:
            r = score.c5([run])[0]
        self.assertEqual(r["answered_twice"], ["d20"])

    def test_no_reply_after_the_restart_leaves_the_pending_lines_unanswered(self):
        with Run(self.STEPS, [], self.host()) as run:
            r = score.c5([run])[0]
        self.assertEqual(r["not_answered"], ["p1", "p2", "down"])

    def test_a_reply_after_the_turn_that_read_the_lines_does_not_answer_them(self):
        late = [to_event(1, 40000, "rs_1", "поздно", source=("mind", "companion-rs_1"))]
        with Run(self.STEPS, late, self.host()) as run:
            r = score.c5([run])[0]
        self.assertEqual(r["not_answered"], ["p1", "p2", "down"])

    def test_handed_over_again_but_not_read_again_is_not_twice(self):
        h = [e for e in self.host(d2_twice=True) if e["kind"] != "result" or e["t"] < 18000]
        with Run(self.STEPS, [], h) as run:
            r = score.c5([run])[0]
        self.assertEqual(r["answered_twice"], [])
        self.assertEqual(r["handed_again_after_read"], ["d20"])


class Check2(unittest.TestCase):
    def test_probes_score_by_the_facts_in_the_replies_window(self):
        m = ("mind", "companion-ctx_1")
        steps = [{"player": "ctx_1", "type": "facts", "text": "f", "t": 1000},
                 {"player": "ctx_1", "type": "agree", "text": "a", "t": 2000},
                 {"player": "ctx_1", "type": "probe", "phase": "before", "text": "кот?", "expect": [["барсик"], ["бирюз"]], "t": 3000},
                 {"type": "compact", "player": "ctx_1", "t": 4000, "control": {"ok": True}},
                 {"player": "ctx_1", "type": "role", "text": "кто ты?", "expect": ["мастер"], "t": 6000},
                 {"player": "ctx_1", "type": "probe", "phase": "after", "text": "кот?", "expect": [["барсик"], ["бирюз"]], "t": 7000},
                 {"player": "ctx_1", "type": "lang", "text": "time?", "t": 8000}]
        events = [to_event(1, 2500, "ctx_1", "Хорошо, капитан", source=m),
                  to_event(2, 3500, "ctx_1", "Барсик, капитан", source=m),
                  to_event(3, 6500, "ctx_1", "Я гейм-мастер, капитан", source=m),
                  to_event(4, 7500, "ctx_1", "Барсик и бирюзовый, капитан", source=m),
                  to_event(5, 8500, "ctx_1", "Сейчас день, капитан", source=m)]
        host = [{"t": 3800, "kind": "compact_boundary", "mind": "companion-ctx_1", "trigger": "auto"},
                {"t": 4500, "kind": "compact_boundary", "mind": "companion-ctx_1", "trigger": "auto"},
                {"t": 5000, "kind": "compact_boundary", "mind": "companion-ctx_1", "trigger": "manual"}]
        with Run(steps, events, host) as run:
            r = score.c2([run])[0]
        self.assertEqual((r["before_correct"], r["after_correct"]), ("1/2", "2/2"))
        self.assertTrue(r["compacted"])
        self.assertEqual(r["compact_s"], 1.0, "the forced compaction is the manual boundary, never an automatic one")
        self.assertTrue(r["role_ok"])
        self.assertTrue(r["english_line_answered_russian"])
        self.assertEqual(r["kapitan_after_compaction"], "3/3")


class Cost(unittest.TestCase):
    def test_spend_is_the_sum_of_the_hosts_differences(self):
        host = [{"t": 1, "kind": "result", "mind": "a", "spend_usd": 0.25}, {"t": 2, "kind": "result", "mind": "a", "spend_usd": 0.5},
                {"t": 3, "kind": "result", "mind": "b", "spend_usd": 0.125}]
        with Run([], host=host) as run:
            r = score.cost([run])[0]
        self.assertEqual((r["usd"], r["minds"], r["by_mind"]["a"]), (0.875, 2, 0.75))

    def test_a_scripted_player_kicked_voids_the_run(self):
        steps = [{"player": "rs_1", "text": "x", "t": 1}]
        with Run(steps, botlog=[{"player": "rs_1", "kind": "kicked"}, {"player": "other", "kind": "kicked"}]) as run:
            self.assertEqual(score.valid([run])[0], {"run": os.path.basename(run), "player_kicks": {"rs_1": 1},
                                                    "observers_not_armed": [], "provider_limits": [], "valid": False})

    def test_the_providers_limit_voids_the_run(self):
        host = [{"t": 1, "kind": "limit", "reason": "limit", "mind": "a"}, {"t": 2, "kind": "limit", "reason": "model_limit", "mind": "a"}]
        with Run([{"player": "rs_1", "text": "x", "t": 1}], host=host) as run:
            r = score.valid([run])[0]
        self.assertEqual((r["provider_limits"], r["valid"]), (["model_limit"], False))

    def test_an_observer_the_server_refused_voids_the_run(self):
        # hostile spawns, hurts and deaths come from the observers: unarmed, they would read as none
        with Run([{"player": "rs_1", "text": "x", "t": 1}]) as run:
            with open(os.path.join(run, "effects.jsonl"), "a") as f:
                f.write(json.dumps({"kind": "observer_error", "name": "measurement-observer-spawn", "err": "bad_request"}) + "\n")
            r = score.valid([run])[0]
        self.assertEqual((r["observers_not_armed"], r["valid"]), (["measurement-observer-spawn"], False))


if __name__ == "__main__":
    unittest.main()
