"""The stub's kill mode (G41): which turns die, and that a dead worker's lease calls never reach the server.

  python3 -m unittest discover -s tools/loadtest/tests"""
import asyncio
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import stub  # noqa: E402


class Reading(unittest.TestCase):
    def test_the_stub_reads_the_request_the_runner_writes(self):
        """The runner's own turn text (a new session: the mod's guide and the role come first, E7.2/E7.4)."""
        sys.path.insert(0, os.path.join(stub.HERE, "..", "..", "mcp", "gm", "runner", "tests"))
        import config
        import fakes
        import runtime
        from budget import Budget
        from consolidator import Consolidator
        from sessions import Starts
        s = config.Settings(worker="runner")
        bridge, clock = fakes.FakeBridge(), fakes.Clock()
        factory = fakes.FakeFactory(Starts(s.max_starts))
        budget = Budget(s.budget_per_hour, clock=clock)
        r = runtime.Runner(s, bridge, factory, budget, Consolidator(s, bridge, factory, budget, log=lambda m: None),
                           "CHARACTER\n", log=lambda m: None, clock=clock)
        r.guide = "How to work a request.\nSecond line."
        r.refresh_character("CHARACTER\n")
        item = runtime.Item(lease="l1", request="r1", player="Ann", role="## Your role\nCompanion",
                            messages=[{"text": "hi", "time": 5}])
        d = stub.request_json(r.message(runtime.Conversation("Ann"), item, True))
        self.assertEqual(("Ann", "l1", [5]), (d["player"], d["lease"], stub.msgs(d)))

    def test_the_stub_takes_every_argument_the_runner_passes_a_turn(self):
        """A stub run measures the shipped runner (README): its session must take the real session's turn arguments
        (the lease since G120), or every turn fails and the release's load gate measures nothing."""
        import inspect
        from sessions import Session
        self.assertEqual(list(inspect.signature(Session.turn).parameters),
                         list(inspect.signature(stub.StubSession.turn).parameters))


class Kill(unittest.TestCase):
    def test_every_nth_turn_dies_alternating_before_and_after_its_say(self):
        self.assertEqual([None, None, None, "after", None, None, None, "before", None, None, None, "after"],
                         [stub.should_kill(n, 4) for n in range(1, 13)])
        self.assertEqual({None}, {stub.should_kill(n, 0) for n in range(1, 20)}, "0: no kills")

    def test_a_killed_lease_is_cut_off_from_the_server(self):
        sent = []

        class Fake:
            async def call(self, method, params=None, timeout=70.0):
                sent.append((method, (params or {}).get("lease")))
                return {}

        Fake.call = stub.cut_off(Fake.call)
        stub.KILLED.add("dead")
        try:
            run = asyncio.run
            for method in stub.LEASE_CALLS:
                with self.assertRaises(ConnectionError):
                    run(Fake().call(method, {"lease": "dead"}))
                run(Fake().call(method, {"lease": "live"}))
            run(Fake().call("say", {"lease": "dead", "text": "late"}))
        finally:
            stub.KILLED.discard("dead")
        self.assertEqual([(m, "live") for m in stub.LEASE_CALLS] + [("say", "dead")], sent,
                         "only its heartbeats, seen, done and handoff are lost; its late say still goes out")


if __name__ == "__main__":
    unittest.main()
