"""The GM as `claude -p` (Claude Code), one process per turn: Almighty's MCP endpoint only, tools loaded up front,
no Bash. Each turn's stream is kept as JSON lines; `summarize_stream` pulls cost, tool calls and the time to the
first `say` out of it."""
import json
import os
import subprocess
import time

from config import BRIDGE, OUT, SRV


def mcp_config():
    """The MCP config for the GM agent (its token from the server's config; written once, 600)."""
    path = os.path.join(OUT, "mcp.json")
    if not os.path.exists(path):
        os.makedirs(OUT, exist_ok=True)
        token = open(f"{SRV}/config/almighty/token").read().strip()
        cfg = {"mcpServers": {"almighty": {"type": "http", "url": BRIDGE + "/mcp", "headers": {"Authorization": "Bearer " + token}}}}
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w") as f:
            json.dump(cfg, f)
    return path


def clean_env(config_dir=None):
    """The environment for a child `claude -p`: the calling session's own variables removed (a child must not join
    it), the account's credentials kept; a config dir of its own when given."""
    env = {k: v for k, v in os.environ.items()
           if k not in ("CLAUDE_EFFORT", "CLAUDECODE", "CLAUDE_CODE_ENTRYPOINT", "CLAUDE_CODE_SESSION_ID",
                        "CLAUDE_CODE_CHILD_SESSION", "CLAUDE_CONFIG_DIR", "CLAUDE_CODE_MESSAGING_SOCKET",
                        "CLAUDE_CODE_MESSAGING_TOKEN", "CLAUDE_CODE_CHILD_NOTES_DIR", "CLAUDE_CODE_SESSION_ATTENDED",
                        "CLAUDE_PID")}
    if config_dir:
        env["CLAUDE_CONFIG_DIR"] = config_dir
    return env


# Spike Q7: how the GM's instructions reach the model. claude_md (the replay until now: CLAUDE.md in the working
# directory), append (the runner's way: appended to Claude Code's own preset system prompt), system (a plain system
# prompt, no preset). REPLAY_PREFIX names the instruction files, joined in order (default: the shipped character).
PROMPT_MODE = os.environ.get("REPLAY_PROMPT_MODE", "claude_md")


def prefix_text():
    from config import CHARACTER
    files = os.environ.get("REPLAY_PREFIX", CHARACTER).split(":")
    return "".join(open(f, encoding="utf-8").read() for f in files)


def claude_cmd(cell, cfg, wd, session, prompt):
    env = clean_env(cfg)
    args = ["claude", "-p", prompt, "--mcp-config", mcp_config(), "--strict-mcp-config",
            "--tools", "ToolSearch" if cell["tools"] == "deferred" else "",
            "--allowedTools", "mcp__almighty", "--model", cell["model"], "--effort", cell["effort"],
            "--output-format", "stream-json", "--verbose"]
    if PROMPT_MODE == "append":
        args += ["--append-system-prompt", cell["system"]]
    elif PROMPT_MODE == "system":
        args += ["--system-prompt", cell["system"]]
    if session:
        args += ["--resume", session]
    return args, env


def run_claude(cell, cfg, wd, session, prompt, stream_path, timeout=420):
    args, env = claude_cmd(cell, cfg, wd, session, prompt)
    t0 = time.time()
    lines = []
    p = subprocess.Popen(args, cwd=wd, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    # A turn that goes silent is killed at the deadline too, not only when its next line arrives.
    import threading
    watchdog = threading.Timer(timeout + 30, p.kill)
    watchdog.start()
    with open(stream_path, "w") as out:
        for line in p.stdout:
            t = time.time() - t0
            try:
                d = json.loads(line)
            except ValueError:
                d = {"raw": line}
            d["_t"] = round(t, 3)
            lines.append(d)
            out.write(json.dumps(d, ensure_ascii=False) + "\n")
            if t > timeout:
                p.kill()
                break
    p.wait(timeout=30)
    watchdog.cancel()
    err = p.stderr.read()
    return lines, time.time() - t0, err


def summarize_stream(lines):
    tools, t_first_say, pending_tool = [], None, {}
    result = next((d for d in lines if d.get("type") == "result"), {})
    session = next((d.get("session_id") for d in lines if d.get("session_id")), None)
    tool_time = 0.0
    for d in lines:
        if d.get("type") == "assistant":
            for c in d.get("message", {}).get("content", []):
                if c.get("type") == "tool_use":
                    pending_tool[c["id"]] = (c["name"], d["_t"], c.get("input"))
        if d.get("type") == "user":
            content = d.get("message", {}).get("content", [])
            for c in content if isinstance(content, list) else []:
                if c.get("type") == "tool_result" and c.get("tool_use_id") in pending_tool:
                    name, t, inp = pending_tool.pop(c["tool_use_id"])
                    text = c.get("content")
                    if isinstance(text, list):
                        text = " ".join(x.get("text", "") for x in text if isinstance(x, dict))
                    tools.append({"name": name, "t": t, "dt": round(d["_t"] - t, 3), "input": inp,
                                  "result": str(text)[:1500], "is_error": c.get("is_error", False)})
                    tool_time += d["_t"] - t
                    if name.endswith("__say") and t_first_say is None:
                        t_first_say = d["_t"]
                    if name.endswith("__call") and (inp or {}).get("method") == "say" and t_first_say is None:
                        t_first_say = d["_t"]
    return dict(session=session, cost=result.get("total_cost_usd"), num_turns=result.get("num_turns"),
                duration_ms=result.get("duration_ms"), duration_api_ms=result.get("duration_api_ms"),
                is_error=result.get("is_error"), final_text=(result.get("result") or "")[:800],
                usage=result.get("usage"), tools=tools, n_tools=len(tools),
                n_toolsearch=sum(1 for t in tools if t["name"] == "ToolSearch"),
                tool_time=round(tool_time, 2), t_first_say=t_first_say)


