"""The replay's MCP config follows the server's current token (a stale one left the GM with no tools)."""
import json
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))


class McpConfigTest(unittest.TestCase):
    def test_token_change_rewrites_the_config(self):
        with tempfile.TemporaryDirectory() as srv, tempfile.TemporaryDirectory() as out:
            os.makedirs(os.path.join(srv, "config", "almighty"))
            tok = os.path.join(srv, "config", "almighty", "token")
            open(tok, "w").write("aaa\n")
            saved = {k: os.environ.get(k) for k in ("REPLAY_SRV", "REPLAY_OUT")}
            self.addCleanup(lambda: [os.environ.pop(k, None) if v is None else os.environ.__setitem__(k, v) for k, v in saved.items()])
            self.addCleanup(lambda: (sys.modules.pop("config", None), sys.modules.pop("harness", None)))
            os.environ["REPLAY_SRV"], os.environ["REPLAY_OUT"] = srv, out
            sys.modules.pop("config", None)
            sys.modules.pop("harness", None)
            import harness
            path = harness.mcp_config()
            self.assertIn("Bearer aaa", open(path).read())
            self.assertEqual(oct(os.stat(path).st_mode & 0o777), "0o600")
            open(tok, "w").write("bbb\n")
            harness.mcp_config()
            cfg = json.load(open(path))
            self.assertEqual(cfg["mcpServers"]["almighty"]["headers"]["Authorization"], "Bearer bbb")


if __name__ == "__main__":
    unittest.main()
