#!/usr/bin/env python3
"""Run a command with the executor's own model credential (README, "Whose account the minds spend").

    python3 tools/live/with_token.py [--background LOG] -- bash build/live/batch.sh

The token is CLAUDE_CODE_OAUTH_TOKEN of the nearest ancestor process that has it (common.executor_token): the agent
session that runs this. It is resolved here, while that session is still an ancestor, and exported only into the
command's environment (never printed or written). Without it nothing runs (exit 3). Credentials that would outrank it
(ANTHROPIC_API_KEY, ...) are removed. --background detaches after the token is resolved, so a batch that outlives the
shell that started it (and so loses its ancestors) still runs on the same account; its output goes to LOG.
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import common  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--background", metavar="LOG")
    ap.add_argument("cmd", nargs=argparse.REMAINDER)
    a = ap.parse_args(argv)
    cmd = a.cmd[1:] if a.cmd[:1] == ["--"] else a.cmd
    if not cmd:
        ap.error("no command")
    token = common.executor_token()
    if not token:
        print(f"with_token: no {common.TOKEN_VAR} in any ancestor process: refusing to run", file=sys.stderr)
        return 3
    env = {k: v for k, v in os.environ.items() if k not in common.OUTRANKING}
    env[common.TOKEN_VAR] = token
    if a.background:
        if os.fork():
            return 0
        os.setsid()
        log = os.open(a.background, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o644)
        os.dup2(log, 1)
        os.dup2(log, 2)
        os.close(0)
    os.execvpe(cmd[0], cmd, env)


if __name__ == "__main__":
    sys.exit(main())
