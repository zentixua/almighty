"""E9.4: Cohen's κ and the people's labels sheet of judge_check.py (no model, no runs)."""
import csv
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import judge_check  # noqa: E402


class Kappa(unittest.TestCase):
    def test_perfect_agreement_is_one(self):
        self.assertEqual((1.0, 4, 1.0), judge_check.kappa(["a", "b", "a", "b"], ["a", "b", "a", "b"]))

    def test_chance_agreement_is_zero(self):
        k, n, po = judge_check.kappa(["a", "a", "b", "b"], ["a", "b", "a", "b"])
        self.assertAlmostEqual(0.0, k)
        self.assertEqual((4, 0.5), (n, po))

    def test_a_textbook_case(self):
        # 50 items: 20 both yes, 15 both no, 5 + 10 disagreements: po 0.70, pe 0.50, κ 0.40.
        a = ["y"] * 20 + ["n"] * 15 + ["y"] * 5 + ["n"] * 10
        b = ["y"] * 20 + ["n"] * 15 + ["n"] * 5 + ["y"] * 10
        k, n, po = judge_check.kappa(a, b)
        self.assertEqual(50, n)
        self.assertAlmostEqual(0.70, po)
        self.assertAlmostEqual(0.40, k)

    def test_missing_ratings_are_left_out(self):
        self.assertEqual(2, judge_check.kappa(["a", None, "b"], ["a", "b", "b"])[1])
        self.assertEqual((None, 0, None), judge_check.kappa([None], ["a"]))


class Scale(unittest.TestCase):
    def test_ratings_read_loosely_and_blanks_are_none(self):
        self.assertEqual([4, 4, 4, None, None, None], [judge_check.scale(v) for v in (" 4 ", "4", 4.0, " ", "4.5", None)])


class Labels(unittest.TestCase):
    def test_only_rows_with_a_label_count(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "labels.csv")
            with open(path, "w", newline="") as f:
                w = csv.writer(f)
                w.writerow(["run"] + judge_check.FIELDS)
                w.writerow(["char/sonnet-N1/r1/a.json", " act"] + [" "] * (len(judge_check.FIELDS) - 1))
                w.writerow(["char/sonnet-N1/r1/b.json"] + [""] * len(judge_check.FIELDS))
            got = judge_check.people_labels(path, d + "/")
            self.assertEqual([os.path.join(d, "char/sonnet-N1/r1/a.json")], list(got))
            self.assertEqual("act", got[os.path.join(d, "char/sonnet-N1/r1/a.json")]["action"])
            self.assertIsNone(got[os.path.join(d, "char/sonnet-N1/r1/a.json")]["asked"])


if __name__ == "__main__":
    unittest.main()
