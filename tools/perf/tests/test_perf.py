"""The rig's rules that need no server (python3 -m unittest discover -s tools/perf/tests)."""
import os
import sys
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import perf  # noqa: E402
import scenes  # noqa: E402


class Perf(unittest.TestCase):
    def test_a_pace_fills_its_time(self):
        """Work per tick is work by time: the time must not end with the last act."""
        start, acts = time.time(), []
        scenes.every(0.1, start + 0.35, acts.append)
        self.assertEqual([0, 1, 2, 3], acts)
        self.assertGreaterEqual(time.time(), start + 0.35)

    def test_shares_are_scaled_by_the_measured_tick(self):
        side = {"all": 100, "ticking": 80, "packages": {"bot": 20}, "methods": {}}
        read = {"cpu": side, "others_cpu": side, "alloc": dict(side, all=2048 * 1200, packages={"bot": 1024 * 1200}),
                "others_alloc": side, "gc_ms": 0}
        s = perf.summary(read, 1200, 4.0, 60, [("say", 5.0, 70), ("say", 7.0, 72)])
        self.assertAlmostEqual(1.0, s["ms"]["bot"])     # a quarter of the ticking samples, of a 4 ms tick
        self.assertAlmostEqual(1.0, s["kb"]["bot"])
        self.assertAlmostEqual(20, s["tps"])
        self.assertEqual((2, 6.0, 71), tuple(s["calls"]["say"][k] for k in ("n", "p50", "chars")))

    def test_two_runs_show_the_change(self):
        self.assertEqual("2.0 -> 1.0 (-50 %)", perf.cells([2, 1], "{:.1f}"))
        self.assertEqual("0.0 -> 1.0", perf.cells([0, 1], "{:.1f}"))

    def test_the_calls_are_a_burst_of_50(self):
        self.assertEqual(50, sum(n for n, _, _ in scenes.MIX))


if __name__ == "__main__":
    unittest.main()
