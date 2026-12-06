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
        # Until exec the child's /proc environ is still the parent's copy: wait for it to be sleep.
        import time
        deadline = time.time() + 5
        while time.time() < deadline:
            try:
                if open(f"/proc/{p.pid}/cmdline", "rb").read().startswith(b"sleep"):
                    break
            except OSError:
                pass
            time.sleep(0.01)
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


class ModelEnv(unittest.TestCase):
    """model_env: a model-spawning child gets the token and nothing that outranks it or links to the executor's own
    session; mind_roots: only the host's direct mind processes are checked, not their (token-stripped) tools."""

    def test_outranking_credentials_and_session_links_are_dropped(self):
        env = common.model_env("t", {"PATH": "/bin", "ANTHROPIC_API_KEY": "k", "CLAUDE_CODE_USE_BEDROCK": "1",
                                     "CLAUDE_CODE_API_KEY_FILE_DESCRIPTOR": "3", "CLAUDE_CODE_SESSION_ID": "s",
                                     "CLAUDECODE": "1", "CLAUDE_CODE_OAUTH_TOKEN": "other"})
        self.assertEqual(env, {"PATH": "/bin", "CLAUDE_CODE_OAUTH_TOKEN": "t"})

    def test_only_roots_among_the_procs_are_checked(self):
        parents = {10: 1, 11: 10, 12: 11, 20: 1}
        procs = [{"pid": p} for p in (10, 11, 12, 20)]
        self.assertEqual([x["pid"] for x in common.mind_roots(procs, parents.get)], [10, 20])


@unittest.skipUnless(sys.platform.startswith("linux"), "/proc")
class WithToken(unittest.TestCase):
    """with_token.py: the command gets the ancestor's token (and no outranking key); without one nothing runs."""

    def run_it(self, outer_env, *cmd):
        # bash holds the env as the ancestor; with_token runs without the variable in its own environment
        line = " ".join(["env", "-u", common.TOKEN_VAR, "python3", "with_token.py", "--", *cmd])
        return subprocess.run(["bash", "-c", line + "; true"], env=outer_env, cwd=HERE, capture_output=True, text=True)

    def test_the_command_gets_the_token_and_no_key(self):
        show = ["python3", "-c", "'import os; print(os.environ.get(\"CLAUDE_CODE_OAUTH_TOKEN\"), os.environ.get(\"ANTHROPIC_API_KEY\"))'"]
        out = self.run_it(dict(os.environ, CLAUDE_CODE_OAUTH_TOKEN="ancestor-token", ANTHROPIC_API_KEY="k"), *show)
        self.assertEqual(out.stdout.strip(), "ancestor-token None", out.stderr)

    def test_nothing_runs_without_a_token(self):
        # No ancestor may have it: the walk is pointed at a fake /proc chain by running the check in isolation.
        orig = common.executor_token
        common.executor_token = lambda: None
        try:
            import with_token
            self.assertEqual(with_token.main(["--", "true"]), 3)
        finally:
            common.executor_token = orig
