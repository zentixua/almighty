#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.11"
# dependencies = ["claude-agent-sdk>=0.2.172", "psutil>=5.9"]
# ///
"""Spike Q4.1 (throwaway): what one `claude` CLI process costs, idle vs mid-turn, with the runner's own options.

  uv run tools/spike/proccost.py [--mcp URL --token-file F] [--n 4] [--model claude-sonnet-5-5]

For each of N processes started one after another: connect time, RSS and PSS (proportional: shared pages split
between the processes) of the CLI's process tree right after start, after 10 s idle, peak during one small turn,
after it, and after a second turn carrying ~30k characters of context. PSS across N live processes tells whether a pool
would share memory (it would not if PSS ~ RSS)."""
import argparse
import asyncio
import json
import os
import statistics
import tempfile
import time

import psutil


def tree(pid):
    try:
        p = psutil.Process(pid)
        return [p] + p.children(recursive=True)
    except psutil.NoSuchProcess:
        return []


def mem(pid):
    rss = pss = 0
    for p in tree(pid):
        try:
            m = p.memory_full_info()
            rss += m.rss
            pss += m.pss
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            pass
    return round(rss / 2**20, 1), round(pss / 2**20, 1)


async def peak_during(pid, coro):
    peak = [0.0, 0.0]
    done = False

    async def sample():
        while not done:
            r, s = mem(pid)
            peak[0], peak[1] = max(peak[0], r), max(peak[1], s)
            await asyncio.sleep(0.1)
    t = asyncio.create_task(sample())
    try:
        out = await coro
    finally:
        done = True
        await t
    return out, peak


async def turn(client, text):
    from claude_agent_sdk import ResultMessage
    t0 = time.time()
    await client.query(text)
    cost = 0.0
    async for m in client.receive_response():
        if isinstance(m, ResultMessage):
            cost = m.total_cost_usd or 0.0
    return round(time.time() - t0, 2), cost


async def main():
    from claude_agent_sdk import ClaudeAgentOptions, ClaudeSDKClient
    ap = argparse.ArgumentParser()
    ap.add_argument("--n", type=int, default=4)
    ap.add_argument("--model", default="claude-sonnet-5-5")
    ap.add_argument("--mcp")
    ap.add_argument("--token-file")
    ap.add_argument("--out", default="proccost.json")
    a = ap.parse_args()
    servers = {}
    if a.mcp:
        servers = {"almighty": {"type": "http", "url": a.mcp,
                                "headers": {"Authorization": "Bearer " + open(a.token_file).read().strip()}}}
    env = {k: v for k, v in os.environ.items() if not k.startswith("CLAUDE") and k != "CLAUDECODE"}
    env["ENABLE_TOOL_SEARCH"] = "false"
    clients, rows = [], []
    big = "Context line about the server and its players, kept for the record. " * 450   # ~30k characters
    for i in range(a.n):
        cfg = tempfile.mkdtemp(prefix="pc-")
        opts = ClaudeAgentOptions(model=a.model, effort="low", tools=[], allowed_tools=["mcp__almighty"],
                                  mcp_servers=servers, strict_mcp_config=True, permission_mode="bypassPermissions",
                                  setting_sources=[], system_prompt={"type": "preset", "preset": "claude_code",
                                                                     "append": "You are a test. Reply in one word."},
                                  cwd=cfg, env=dict(env, CLAUDE_CONFIG_DIR=cfg))
        c = ClaudeSDKClient(opts)
        t0 = time.time()
        await c.connect()
        row = {"i": i, "connect_s": round(time.time() - t0, 2)}
        pid = c._transport._process.pid
        row["start"] = mem(pid)
        await asyncio.sleep(10)
        row["idle10"] = mem(pid)
        (row["turn1_s"], row["cost1"]), row["turn1_peak"] = await peak_during(pid, turn(c, "Say ok."))
        row["after1"] = mem(pid)
        (row["turn2_s"], row["cost2"]), row["turn2_peak"] = await peak_during(pid, turn(c, big + "\nSay ok."))
        row["after2"] = mem(pid)
        row["procs"] = len(tree(pid))
        print(json.dumps(row), flush=True)
        rows.append(row)
        clients.append((c, pid))
    allm = [mem(pid) for _, pid in clients]
    summary = {"live": a.n, "sum_rss_mb": round(sum(r for r, _ in allm), 1), "sum_pss_mb": round(sum(s for _, s in allm), 1),
               "per_proc_after2_rss_median": statistics.median(r["after2"][0] for r in rows),
               "connect_s_median": statistics.median(r["connect_s"] for r in rows),
               "cost": round(sum(r["cost1"] + r["cost2"] for r in rows), 4)}
    print(json.dumps(summary), flush=True)
    for c, _ in clients:
        await c.disconnect()
    json.dump({"rows": rows, "summary": summary}, open(a.out, "w"), indent=1)


asyncio.run(main())
