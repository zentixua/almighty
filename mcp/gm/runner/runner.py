#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.11"
# dependencies = [
#     "claude-agent-sdk>=0.2.172",
#     "httpx>=0.27",
# ]
# ///
"""The game master runner: Almighty's own harness for many players at once (README.md beside this file).

  uv run mcp/gm/runner/runner.py --config runner.toml          run (until SIGTERM or Ctrl-C)
  uv run mcp/gm/runner/runner.py --config runner.toml --check  settings, bridge and character, no model call

The bridge address and token: `url`/`token_file` in runner.toml, or ALMIGHTY_URL and ALMIGHTY_TOKEN /
ALMIGHTY_TOKEN_FILE. The model sessions authenticate as Claude Code does: API credits (ANTHROPIC_API_KEY or
`api_key_file`), a Claude subscription (CLAUDE_CODE_OAUTH_TOKEN from `claude setup-token`, or `oauth_token_file`), or a
cloud provider (CLAUDE_CODE_USE_BEDROCK, …): the owner's choice where the runner runs."""
import argparse
import asyncio
import json
import os
import signal
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import config  # noqa: E402
from bridge import Bridge, BridgeError  # noqa: E402
from budget import Budget  # noqa: E402
from consolidator import Consolidator  # noqa: E402
from runtime import Runner  # noqa: E402
from sessions import Factory, Pool, Starts  # noqa: E402

CHARACTER_NOTE = "almighty:base"          # the base alone (E7.2); the role comes with each request
OLD_CHARACTER_NOTE = "almighty:game_master"   # a mod before E7.2: the base and the default role, no role per request
GUIDE_NOTE = "almighty:requests"             # how to work a request (E7.4); a mod before it has none
CHARACTER_EVERY = 300                         # seconds between checks that the base did not change


async def guide(bridge):
    """The mod's note on working through requests, or None on a mod before E7.4 (the runner's own words then). A busy
    bridge is asked again a few times; only "no such note" means an older mod."""
    for attempt in range(5):
        try:
            note = await bridge.call("notes", {"id": GUIDE_NOTE})
            return (note or {}).get("text") or None
        except BridgeError as e:
            if e.status == 404:
                return None
        except Exception:
            pass   # the transport a moment: asked again
        await asyncio.sleep(1 + attempt)
    return None


async def watch_character(bridge, runner, current, log):
    """Re-reads the base every CHARACTER_EVERY seconds; a changed hash rebuilds the system prompt for new sessions."""
    while True:
        await asyncio.sleep(CHARACTER_EVERY)
        try:
            text = await character(bridge)
        except Exception as e:   # the bridge down a moment: the next check
            log(f"base not re-read: {e}")
            continue
        if text != current:
            current = text
            runner.refresh_character(text)
            log("the mod's base changed: new sessions start from the new one")


def log(msg):
    print(time.strftime("%H:%M:%S ") + msg, file=sys.stderr, flush=True)


def first_for_oom(adj):
    """The kernel's OOM killer takes GM processes first, never the Minecraft server (the study's D-50 lost the server
    to it); every model process the runner starts inherits this."""
    try:
        with open("/proc/self/oom_score_adj", "w") as f:
            f.write(str(adj))
    except OSError as e:
        log(f"oom_score_adj not set ({e}); on a shared host keep the server's cores and memory apart")


async def character(bridge):
    """The mod's base (the almighty:base note), as-is: one byte-stable prefix for every session and every GM (ADR-9);
    each GM's role comes first with its requests. A mod before E7.2 has no such note: its game_master note (base and
    default role) stands in, and it sends no role per request."""
    try:
        note = await bridge.call("notes", {"id": CHARACTER_NOTE})
    except BridgeError as e:
        if e.code != "not_found" and "No note" not in str(e):
            raise
        note = await bridge.call("notes", {"id": OLD_CHARACTER_NOTE})
    text = (note or {}).get("text") or ""
    if not text:
        raise RuntimeError(f"the server has no {CHARACTER_NOTE} note")
    return text


async def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--config", default=os.environ.get("ALMIGHTY_RUNNER_CONFIG", "runner.toml"))
    ap.add_argument("--check", action="store_true", help="check settings, bridge and character; no model call")
    a = ap.parse_args(argv)
    s = config.load(a.config)
    token = config.token(s)
    env = config.model_env(s)
    auth = config.auth_source(env)
    if not auth:
        log("no model credentials in the environment: every player's session has its own Claude config directory, so "
            "a `claude login` stored in ~/.claude is not seen there. Set ANTHROPIC_API_KEY (API credits) or "
            "CLAUDE_CODE_OAUTH_TOKEN from `claude setup-token` (a Claude subscription), or api_key_file / oauth_token_file")
    os.makedirs(s.state_dir, exist_ok=True)
    if config.check_state_dir(s):
        log(f"state_dir {s.state_dir} is on a network filesystem (allowed by allow_network_state_dir)")
    first_for_oom(s.oom_score_adj)
    bridge = Bridge(s.rpc, token, s.worker)
    try:
        status = await bridge.call("status")
        text = await character(bridge)
        if a.check:
            print(json.dumps({"bridge": s.url, "server": (status or {}).get("version"), "requests": (status or {}).get("requests"),
                              "character_chars": len(text), "front": vars(s.front), "master": vars(s.master),
                              "consolidator": vars(s.consolidator), "max_live": s.max_live, "max_workers": s.max_workers,
                              "budget_per_hour": s.budget_per_hour, "auth": auth or "none found in the environment"}, indent=1))
            return 0
        budget = Budget(s.budget_per_hour, ledger=s.ledger or None)
        budget.restore()   # the window survives a restart (E7.4): the last hour's spend read back from the ledger
        factory = Factory(s, token, env, Starts(s.max_starts))
        cons = Consolidator(s, bridge, factory, budget, log=log)
        runner = Runner(s, bridge, factory, budget, cons, text, log=log, guide=await guide(bridge))
        watcher = asyncio.create_task(watch_character(bridge, runner, text, log))
        stop = asyncio.Event()
        loop = asyncio.get_running_loop()
        for sig in (signal.SIGTERM, signal.SIGINT):
            loop.add_signal_handler(sig, stop.set)
        if s.session_mode == "stateless":
            n = config.pool_size(s)
            t0 = time.time()
            runner.pool = Pool(factory, n, runner.front_system, log=log)
            await runner.pool.fill()
            log(f"stateless: {n} warm processes in {time.time() - t0:.1f} s (max_live {s.max_live})")
        log(f"runner on {s.url}: front {s.front.model} {s.front.effort}, master {s.master.model} {s.master.effort}, "
            f"max_live {s.max_live}, max_workers {s.max_workers}, budget {s.budget_per_hour or 'none'}/h, "
            f"auth {auth or 'none in the environment'}")
        await cons.start_backlog()
        tasks = [asyncio.create_task(t) for t in (runner.dispatch(), runner.heartbeats(), runner.reap())]

        async def report():
            while True:
                await asyncio.sleep(60)
                log("state " + json.dumps(runner.describe()))
        tasks.append(asyncio.create_task(report()))
        tasks.append(watcher)
        await stop.wait()
        log("stopping: no new requests; running turns end, then every session is suspended")
        runner.stopping = True
        tasks[0].cancel()   # the take loop first: nothing new is taken while the rest ends
        await runner.stop()
        if runner.pool:
            await runner.pool.close()
        for t in tasks:
            t.cancel()
        await cons.drain()
        log("stopped " + json.dumps(runner.describe()))
        return 0
    finally:
        await bridge.close()


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
