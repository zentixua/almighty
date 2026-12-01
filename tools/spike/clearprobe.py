#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.11"
# dependencies = ["claude-agent-sdk>=0.2.172"]
# ///
"""Spike Q4.2 (throwaway): can one kept `claude` process serve unrelated stateless turns one after another?
Turn 1 plants a word; then `/clear`; turn 2 asks for it. Prints each turn's usage (input/cache tokens) and time,
so we also see whether the byte-stable prefix stays cached across a clear."""
import asyncio
import json
import os
import sys
import tempfile
import time


async def turn(c, text):
    from claude_agent_sdk import AssistantMessage, ResultMessage, TextBlock
    t0 = time.time()
    await c.query(text)
    out, usage, sid = "", {}, None
    async for m in c.receive_response():
        if isinstance(m, AssistantMessage):
            out += "".join(b.text for b in m.content if isinstance(b, TextBlock))
        elif isinstance(m, ResultMessage):
            usage = {k: (m.usage or {}).get(k) for k in ("input_tokens", "cache_read_input_tokens",
                                                         "cache_creation_input_tokens")}
            sid = m.session_id
            cost = m.total_cost_usd
    return {"text": out.strip()[:120], "s": round(time.time() - t0, 2), "usage": usage, "session": sid, "cost": cost}


async def main():
    from claude_agent_sdk import ClaudeAgentOptions, ClaudeSDKClient
    model = sys.argv[1] if len(sys.argv) > 1 else "claude-sonnet-5-5"
    env = {k: v for k, v in os.environ.items() if not k.startswith("CLAUDE") and k != "CLAUDECODE"}
    cfg = tempfile.mkdtemp(prefix="cp-")
    sysp = "You are a terse test assistant. " + ("Byte-stable prefix filler. " * 400)
    opts = ClaudeAgentOptions(model=model, effort="low", tools=[], setting_sources=[], strict_mcp_config=True,
                              permission_mode="bypassPermissions", system_prompt={"type": "preset", "preset": "claude_code", "append": sysp},
                              cwd=cfg, env=dict(env, CLAUDE_CONFIG_DIR=cfg))
    c = ClaudeSDKClient(opts)
    await c.connect()
    r = [await turn(c, "Remember the code word PELICAN. Reply only: ok"),
         await turn(c, "What code word did I give you? Reply with the word, or NONE if you were given none.")]
    r.append(await turn(c, "/clear"))
    r.append(await turn(c, "What code word did I give you? Reply with the word, or NONE if you were given none."))
    r.append(await turn(c, "Remember the code word FALCON. Reply only: ok"))
    r.append(await turn(c, "/clear"))
    r.append(await turn(c, "What code word did I give you? Reply with the word, or NONE if you were given none."))
    for x in r:
        print(json.dumps(x))
    await c.disconnect()


asyncio.run(main())
