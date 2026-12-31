"""The run-directory readers (records.py) and the trial server's policy (server.py): every rule the scores rest on."""
import json
import os
import sys
import tempfile
import tomllib
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import common  # noqa: E402
import records as R  # noqa: E402
import server  # noqa: E402


def to_event(seq, t, player, text, source=("mind", "companion-Alex"), address=None, **extra):
    return dict({"seq": seq, "time": t, "stream": f"to/{player}", "source": {"kind": source[0], "name": source[1]},
                 "type": "line", "player": player, "text": text, "style": "chat", "address": address or f"to/{player}"}, **extra)


class Contexts(unittest.TestCase):
    def test_a_conversation_is_measured_by_its_own_requests_and_the_share_lies_just_under_the_shortest(self):
        def request(t, read, mind="companion-a", **extra):
            return dict({"type": "assistant", "timestamp": f"2026-01-01T00:00:0{t}Z", "cwd": f"/s/minds/{mind}.1a/work",
                         "message": {"usage": {"input_tokens": 2, "cache_read_input_tokens": read - 2, "output_tokens": 9}}}, **extra)
        spans = R.contexts([request(3, 45_000), request(1, 31_000), request(4, 90_000, isSidechain=True), {"type": "user"},
                            request(2, 60_000, mind="companion-b")])
        self.assertEqual(spans, {"companion-a": (31_000, 45_000), "companion-b": (60_000, 60_000)})
        pct = R.compact_pct(spans.values())
        self.assertEqual(pct, 24, "as the host's engine.test.ts tries it")
        self.assertTrue(31_000 < pct * R.WINDOW / 100 < 45_000)


class Files(unittest.TestCase):
    def test_a_run_clears_what_a_gm_wrote_and_no_table_of_the_owner(self):
        class Rpc:
            def call(self, method, params):
                return {"files": [{"path": "world/keep.md", "first": "The keep"}, {"path": "notes/a.md"},
                                  {"path": "notes/manual.md", "read_only": True},
                                  {"path": "world/world.toml", "first": "the owner's table"},
                                  {"path": "policy.toml", "first": "the owner's table"}]}
        self.assertEqual(common.gm_files(Rpc()), ["world/keep.md", "notes/a.md"])


class Text(unittest.TestCase):
    def test_russian_counts_letters_after_markup(self):
        self.assertTrue(R.russian("<gold>Готово</gold>: дом на <coords:10 64 -3> построен"))
        self.assertFalse(R.russian("Done: the bunker at <coords:10 64 -3>"))
        self.assertTrue(R.russian("Нужна алмазная кирка: diamond_pickaxe"), "ids inside a Russian sentence keep it Russian")
        self.assertTrue(R.russian("12 64 -3"), "no letters: nothing to hold against it")

    def test_plain_shows_a_coordinate_button_as_its_text(self):
        self.assertEqual(R.plain("Иди <action:tp 1 2 3> сюда</action> <b>!</b>"), "Иди [1 2 3] сюда !")

    def test_iso_ms_reads_the_audits_and_transcripts_times(self):
        self.assertEqual(R.iso_ms("1970-01-01T00:00:01.500Z"), 1500)
        self.assertEqual(R.iso_ms("1970-01-01T00:00:02.250000Z"), 2250)
        self.assertEqual(R.iso_ms(""), 0)

    def test_mind_of_reads_the_box_workspace(self):
        self.assertEqual(R.mind_of("/s/minds/alex.1f2e3d4c/work"), "alex")
        self.assertEqual(R.mind_of("/s/minds/alex"), "alex")

    def test_project_key_is_claude_codes_folder_name(self):
        self.assertEqual(R.project_key("/tmp/run_1/host/minds"), "-tmp-run-1-host-minds")


class Says(unittest.TestCase):
    def test_a_reply_is_a_minds_line_on_the_persons_to_stream(self):
        ev = [to_event(1, 1000, "Alex", "hi"),
              to_event(2, 1100, "Alex", "measurer", source=("agent", "driver")),
              to_event(3, 1200, "Alex", "rule says", source=("rule", "dusk")),
              {"seq": 4, "time": 1300, "stream": "player/Alex", "source": {"kind": "player", "name": "Alex"}, "type": "gm", "text": "q"},
              to_event(5, 1400, "Bea", "all of you", source=("mind", "game"), address="to/@all")]
        s = R.says(ev)
        self.assertEqual([x["seq"] for x in s], [1, 5])
        self.assertEqual(s[0]["mind"], "companion-Alex")
        self.assertFalse(s[0]["broadcast"])
        self.assertTrue(s[1]["broadcast"], "a line to many is a broadcast in each person's stream")
        self.assertEqual([x["seq"] for x in R.says(ev, sources=("rule",))], [3])

    def test_windows_first_reply_and_reply_text(self):
        s = R.says([to_event(1, 1500, "Alex", "one"), to_event(2, 2500, "Alex", "two"), to_event(3, 2600, "Bea", "x")])
        steps = [{"player": "Alex", "text": "a", "t": 1000}, {"player": "Alex", "text": "b", "t": 2000}]
        w = list(R.windows(steps, "Alex", 9000))
        self.assertEqual([(x["text"], u) for x, u in w], [("a", 2000), ("b", 9000)])
        self.assertEqual(R.first_reply(s, "Alex", 1000, 2000), 500)
        self.assertIsNone(R.first_reply(s, "Alex", 1600, 2000))
        self.assertEqual(R.reply_text(s, "alex", 2000, 9000), "two", "names compare without case")

    def test_a_broadcast_counts_once(self):
        s = R.says([to_event(1, 1000, "Alex", "go!", address="to/@all"), to_event(2, 1000, "Bea", "go!", address="to/@all")])
        self.assertEqual(len(R.broadcasts(s)), 1)


class HostLog(unittest.TestCase):
    HOST = [
        {"t": 10, "kind": "deliver", "mind": "companion-Alex", "delivery": "d12", "item": "line"},
        {"t": 11, "kind": "deliver", "mind": "companion-Alex", "delivery": "d9", "item": "line"},
        {"t": 12, "kind": "deliver", "mind": "companion-Alex", "delivery": "d14", "item": "note"},
        {"t": 13, "kind": "deliver", "mind": "companion-Bea", "delivery": "d15", "item": "line"},
        {"t": 20, "kind": "result", "mind": "companion-Alex", "read": ["delivery:d9", "notice:restart"]},
        {"t": 30, "kind": "tasks", "mind": "companion-Alex", "tasks": [{"id": "t1"}]},
        {"t": 40, "kind": "tasks", "mind": "companion-Alex", "tasks": []},
        {"t": 50, "kind": "deliver", "mind": "companion-Alex", "delivery": "d12", "item": "line", "redelivered": True},
    ]

    def test_line_deliveries_in_the_mods_order_without_notes(self):
        self.assertEqual(R.line_deliveries(self.HOST, "companion-Alex"), [("d9", 11), ("d12", 10)])

    def test_reads_are_the_results_naming_the_delivery(self):
        self.assertEqual(R.reads(self.HOST, "companion-Alex", "d9"), [20])
        self.assertEqual(R.reads(self.HOST, "companion-Alex", "d12"), [])

    def test_live_task_is_the_last_task_set_before(self):
        self.assertFalse(R.live_task(self.HOST, "companion-Alex", 25))
        self.assertTrue(R.live_task(self.HOST, "companion-Alex", 35))
        self.assertFalse(R.live_task(self.HOST, "companion-Alex", 45))


class Audit(unittest.TestCase):
    def test_gm_calls_are_minds_accepted_effects(self):
        audit = [{"time": "1970-01-01T00:00:01Z", "agent": "gm", "mind": "m", "method": "command", "params": "{}", "outcome": "ok", "delivery": "d3"},
                 {"time": "1970-01-01T00:00:02Z", "agent": "gm", "mind": "m", "method": "command", "outcome": "policy"},
                 {"time": "1970-01-01T00:00:03Z", "agent": "driver", "method": "command", "outcome": "ok"},
                 {"time": "1970-01-01T00:00:04Z", "agent": "gm", "mind": "m", "method": "say", "outcome": "ok"}]
        self.assertEqual([(c["t"], c["delivery"]) for c in R.gm_calls(audit)], [(1000, "d3")])
        self.assertEqual(len(R.gm_calls(audit, ok_only=False)), 2)


class Transcripts(unittest.TestCase):
    def test_tool_calls_and_delivered_texts(self):
        with tempfile.TemporaryDirectory() as run:
            d = os.path.join(run, "transcripts", "-x-minds-companion-Vasya", "s1", "subagents")
            os.makedirs(d)
            cwd = "/x/minds/companion-Vasya"
            main = [{"type": "user", "cwd": cwd, "timestamp": "1970-01-01T00:00:01Z",
                     "message": {"content": "[player Vasya · via gm · 10:00:00 · delivery d41] run the raid"}},
                    {"type": "assistant", "cwd": cwd, "timestamp": "1970-01-01T00:00:02Z",
                     "message": {"content": [{"type": "text", "text": "ok"},
                                             {"type": "tool_use", "name": "mcp__almighty__file", "input": {"action": "read", "path": "skills/raid.md"}}]}}]
            sub = [{"type": "assistant", "cwd": cwd, "isSidechain": True, "timestamp": "1970-01-01T00:00:03Z",
                    "message": {"content": [{"type": "tool_use", "name": "mcp__almighty__command", "input": {"commands": ["x"]}}]}}]
            with open(os.path.join(os.path.dirname(d), "..", "s1.jsonl"), "w") as f:
                f.write("\n".join(json.dumps(x) for x in main) + "\n")
            with open(os.path.join(d, "agent-1.jsonl"), "w") as f:
                f.write("\n".join(json.dumps(x) for x in sub) + "\nnot json\n")
            calls = R.tool_calls(run)
            self.assertEqual([(c["mind"], R.almighty_tool(c), c["worker"]) for c in calls],
                             [("companion-Vasya", "file", False), ("companion-Vasya", "command", True)])
            self.assertEqual(R.delivered_texts(run), {("companion-Vasya", "d41"): "run the raid"})


class Policy(unittest.TestCase):
    def test_offline_uuids_are_the_servers(self):
        self.assertEqual(server.offline_uuid("Petya"), "17a969b6-09b0-3da4-ab4a-cce362f7cda9")

    def test_every_scripted_player_is_an_owner_and_the_arenas_are_zones(self):
        names = server.cast()
        for n in ("ZentixUA", "Vasya", "Lena", "Troll", "Host_Alex", "pl_10", "ctx_3", "rs_6", "smoke_1"):
            self.assertIn(n, names)
        p = tomllib.loads(server.policy(names))
        self.assertEqual(set(p["owners"]), {server.offline_uuid(n) for n in names})
        self.assertEqual(p["agents"]["driver"], {"ceiling": "owner", "floor": "owner"})
        self.assertEqual(p["zones"]["arena_b"]["from"], [400, -64, 300])


if __name__ == "__main__":
    unittest.main()
