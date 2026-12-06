"""A live run's minds spend the executor's own account (HostProc, common.executor_token): the token is found in an
ancestor process, a process carrying it (and no credential that outranks it) passes the check, any other fails."""
import os
import subprocess
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import common  # noqa: E402

HERE = os.path.join(os.path.dirname(__file__), "..")


@unittest.skipUnless(sys.platform.startswith("linux"), "/proc")
class Auth(unittest.TestCase):
    def spawn(self, env):
        p = subprocess.Popen(["sleep", "30"], env=env)
        self.addCleanup(p.kill)
        return p.pid

    def test_a_process_with_the_token_passes_and_others_fail(self):
        base = {"PATH": os.environ.get("PATH", "")}
        self.assertTrue(common.has_token(self.spawn(dict(base, CLAUDE_CODE_OAUTH_TOKEN="t"))))
        self.assertFalse(common.has_token(self.spawn(base)))
        self.assertFalse(common.has_token(self.spawn(dict(base, CLAUDE_CODE_OAUTH_TOKEN=""))))
        # an API key would win over the token in Claude Code's order
        self.assertFalse(common.has_token(self.spawn(dict(base, CLAUDE_CODE_OAUTH_TOKEN="t", ANTHROPIC_API_KEY="k"))))

    def test_the_token_comes_from_an_ancestor_when_the_process_lacks_it(self):
        # bash holds the token, its child python does not (as Claude Code's tools' subprocesses lack it)
        code = "import common; print(common.executor_token() == 'ancestor-token')"
        out = subprocess.run(["bash", "-c", f"env -u {common.TOKEN_VAR} python3 -c \"{code}\"; true"],
                             env=dict(os.environ, CLAUDE_CODE_OAUTH_TOKEN="ancestor-token"), cwd=HERE, capture_output=True, text=True)
        self.assertEqual(out.stdout.strip(), "True", out.stderr)
