"""The stub reads the request the runner writes: its marker is the runner's own text, and the JSON is found after a new
session's guide and role (the stub once read a fixed second line and failed every turn of a new session)."""
import json
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import stub  # noqa: E402

RUNTIME = os.path.join(HERE, "..", "..", "..", "mcp", "gm", "runner", "runtime.py")


class StubTest(unittest.TestCase):
    def test_marker_is_the_runners(self):
        src = open(RUNTIME, encoding="utf-8").read()
        self.assertIn(json.dumps(stub.MARK)[1:-1], src)  # the source spells the newline as \n

    def test_json_after_guide_and_role(self):
        d = {"player": "p_01", "lease": "L", "messages": [{"text": "hi"}]}
        text = "\n\n".join(["How to work a request\nline two", "# Role\nCompanion",
                            stub.MARK + json.dumps(d), "Answer the player as your instructions say, then end your turn."])
        self.assertEqual(stub.request_json(text), d)


if __name__ == "__main__":
    unittest.main()
