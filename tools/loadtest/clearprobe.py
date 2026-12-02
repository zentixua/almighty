#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.11"
# dependencies = ["claude-agent-sdk>=0.2.172"]
# ///
"""The stateless pool's premise (E8.1; spike Q4.1, whose output was not saved): one kept `claude` process serves
unrelated turns one after another. A turn plants a word; `/clear`; the next turn asks for it (the answer must be
NONE). Each turn's usage (input and cache tokens) and time are printed and saved as JSON lines, so the run also shows
whether the byte-stable prefix stays cached across a clear (cache_read_input_tokens after the clear).

  uv run tools/loadtest/clearprobe.py [model] [--out results/clearprobe.jsonl]"""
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
    out, usage, sid, cost = "", {}, None, None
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
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    model = args[0] if args and args[0] != (sys.argv[sys.argv.index("--out") + 1] if "--out" in sys.argv else None) else "claude-sonnet-5-5"
    out_path = sys.argv[sys.argv.index("--out") + 1] if "--out" in sys.argv else None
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
    labels = ["plant PELICAN", "ask (same session)", "/clear", "ask after clear", "plant FALCON", "/clear", "ask after clear"]
    r = [dict(x, step=lab, model=model) for lab, x in zip(labels, r)]
    for x in r:
        print(json.dumps(x))
    if out_path:
        os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
        with open(out_path, "w") as f:
            for x in r:
                f.write(json.dumps(x) + "\n")
    await c.disconnect()


asyncio.run(main())
