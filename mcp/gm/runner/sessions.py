"""Model sessions: one Claude Agent SDK client (one `claude` process) per live conversation or master task, and
one-shot calls for the consolidator. The only module that imports the SDK (lazily), so the runner's logic is tested
without it (tests/fakes.py).

Tools: only Almighty's MCP tools (the server's `web.read` among them through `call`, gated by the mod's policy,
feedback F20) and, for the front, the runner's own `handoff`. No built-in tool at all (`tools=[]`: no Bash, no file
reads or writes, no web fetch, no subagents), no settings files, no other MCP servers; every tool definition upfront
(`ENABLE_TOOL_SEARCH=false`, config.model_env)."""
import asyncio
import dataclasses
import json
import os
import re
import time

# Built-in tools named again as refused, should a CLI version ever ignore `tools=[]`.
REFUSED = ["Bash", "BashOutput", "KillShell", "Read", "Write", "Edit", "MultiEdit", "NotebookEdit", "Glob", "Grep",
           "WebFetch", "WebSearch", "Task", "Agent", "TodoWrite", "Skill", "SlashCommand"]


USAGE_KEYS = ("input_tokens", "output_tokens", "cache_read_input_tokens", "cache_creation_input_tokens")


_MODEL_LIMIT = re.compile(r"rate[ _-]?limit|overloaded|\b(429|529)\b", re.I)


def model_limited(text):
    """Whether a failure's text is the provider's rate limit or overload (G2), not this request's own fault."""
    return bool(text and _MODEL_LIMIT.search(text))


@dataclasses.dataclass
class TurnResult:
    final: str = ""
    said: bool = False       # a `say` reached the requester (or everyone) and the server took it
    tools: int = 0
    err: str | None = None
    cost: float = 0.0
    handed_off: bool = False
    late_error: str | None = None   # failed after the reply reached the player: not retried
    usage: dict = dataclasses.field(default_factory=dict)   # tokens the turn reported (input, output, cache read/write)
    api_ms: int = 0                 # time the model API took (the CLI's own count: cumulative across a resume)
    tool_s: float = 0.0             # time between each tool call and its result (the bridge, through MCP)
    say_s: float | None = None      # from the turn's start to the first say reaching the player
    tool_say_s: float | None = None # of it, tool calls (the say's own included); the rest is the model
    shared: bool = False            # the turn recorded an agreement for others (`notes {share}`): consolidate soon
    model_limit: bool = False       # the provider refused for its rate limit or overload (G2): the player is told


def options(settings, lane, system, token, worker, env, cfg_dir, resume=None, runner_tools=False):
    """The session's options as plain data (tests check them without the SDK): model and effort of the lane, the
    character plus the lane's words appended to Claude Code's own system prompt (the measured setup), Almighty's MCP
    endpoint with this worker's name, nothing else."""
    lane_cfg = getattr(settings, lane)
    servers = {"almighty": {"type": "http", "url": settings.mcp,
                            "headers": {"Authorization": "Bearer " + token, "X-Almighty-Worker": worker}}}
    allowed = ["mcp__almighty"]
    if runner_tools:
        allowed.append("mcp__runner")
    return {
        "model": lane_cfg.model, "effort": lane_cfg.effort, "tools": [], "allowed_tools": allowed,
        "disallowed_tools": list(REFUSED), "mcp_servers": servers, "strict_mcp_config": True,
        "permission_mode": "bypassPermissions", "setting_sources": [], "resume": resume,
        # E7.4: "plain" sends the mod's base as the whole system prompt; "preset" appends it to Claude Code's own.
        "system_prompt": system if getattr(settings, "system_prompt", "preset") == "plain"
        else {"type": "preset", "preset": "claude_code", "append": system},
        "cwd": cfg_dir, "env": dict(env, CLAUDE_CONFIG_DIR=cfg_dir),
    } if getattr(settings, "tools", "none") != "workshop" else workshop(settings, lane_cfg, servers, allowed, system, env, cfg_dir, resume)


# The workshop's own tools (E8.7): files and shell, nothing that leaves through another door (web, subagents, skills).
WORKSHOP_TOOLS = ["Bash", "BashOutput", "KillShell", "Read", "Write", "Edit", "MultiEdit", "Glob", "Grep", "TodoWrite"]


def workshop_dir(settings, cfg_dir):
    """A session's own work folder, outside the runner's state (where the config directories hold credentials)."""
    return os.path.join(settings.state_dir + "-workshop", os.path.basename(cfg_dir))


def workshop(settings, lane_cfg, servers, allowed, system, env, cfg_dir, resume):
    """The workshop session (E8.7, spike Q9): Claude Code's file and shell tools inside its sandbox (bubblewrap) in
    dontAsk, never bypassPermissions (spike Q9: it turns the sandbox's network allow list off). Reads and writes of the
    runner's state (every session's config directory and credentials), the bridge token, the model credential files
    and the owner's workshop_deny paths are denied (deny rules feed the sandbox's own denyRead/denyWrite); writes are
    allowed only in the session's work folder; the network only to workshop_domains. The OS boundary (the hardened
    unit: own user, private /tmp and /proc, process and memory caps, egress proxy) is the second layer: the sandbox
    alone leaves reads open by default, passes env secrets and caps no processes."""
    work = workshop_dir(settings, cfg_dir)
    os.makedirs(work, exist_ok=True)
    token_file = settings.token_file or os.environ.get("ALMIGHTY_TOKEN_FILE", "")
    # The token's whole folder: the server's config/almighty holds every agent's token, sign-in state and the policy.
    secret = [settings.state_dir, token_file, os.path.dirname(os.path.abspath(token_file)) if token_file else "",
              getattr(settings, "api_key_file", ""), getattr(settings, "oauth_token_file", "")]
    deny = []
    for p in [x for x in secret if x] + list(getattr(settings, "workshop_deny", ())):
        a = os.path.abspath(os.path.expanduser(p))
        deny += [f"Read(/{a}/**)", f"Edit(/{a}/**)", f"Read(/{a})", f"Edit(/{a})"]
    rules = {"permissions": {"deny": deny, "allow": [f"Edit(/{os.path.abspath(work)}/**)"]}}
    return {
        "model": lane_cfg.model, "effort": lane_cfg.effort, "tools": list(WORKSHOP_TOOLS),
        "allowed_tools": allowed + list(WORKSHOP_TOOLS),
        "disallowed_tools": [t for t in REFUSED if t not in WORKSHOP_TOOLS], "mcp_servers": servers, "strict_mcp_config": True,
        "permission_mode": "dontAsk", "setting_sources": [], "resume": resume,
        "system_prompt": system if getattr(settings, "system_prompt", "preset") == "plain"
        else {"type": "preset", "preset": "claude_code", "append": system},
        "sandbox": {"enabled": True, "autoAllowBashIfSandboxed": True, "allowUnsandboxedCommands": False,
                    "network": {"allowedDomains": list(getattr(settings, "workshop_domains", ()))}},
        "settings": json.dumps(rules),
        # Tools never see a secret in their environment: Claude Code strips the model credential from its tool processes
        # (CLAUDE_CODE_SUBPROCESS_ENV_SCRUB), and the bridge token's variables are not passed at all.
        "cwd": work, "env": dict({k: v for k, v in env.items() if not k.startswith("ALMIGHTY_")}, CLAUDE_CONFIG_DIR=cfg_dir,
                                 CLAUDE_CODE_SUBPROCESS_ENV_SCRUB="1"),
    }


# How long a process may take to start (the SDK's initialize handshake, which it reads from this variable in the runner's
# own environment; the SDK passes the runner's environment on, so the CLI sees it too, where it only lengthens a wait
# for a stream to close). The SDK's 60 s default killed starts that were only slow on a
# loaded host, and each retry started another process (X7, 30 players: 8 starts killed, the retries killed again, the
# third passing in 2 s once the load fell). Waiting longer for the same process is cheaper than starting another.
START_TIMEOUT = 180
os.environ.setdefault("CLAUDE_CODE_STREAM_CLOSE_TIMEOUT", str(START_TIMEOUT * 1000))


class Starts:
    """At most `n` process starts at once (the study's E-50: 50 CLI starts on two cores timed out "initialize")."""

    def __init__(self, n):
        self.sem = asyncio.Semaphore(n)
        self.now = self.peak = 0
        self.waiting = 0   # starts queued for a slot (the consolidator yields while any wait)

    async def __aenter__(self):
        self.waiting += 1
        try:
            await self.sem.acquire()
        finally:
            self.waiting -= 1
        self.now += 1
        self.peak = max(self.peak, self.now)

    async def __aexit__(self, *exc):
        self.now -= 1
        self.sem.release()


def turn_cost(total, seen):
    """A turn's dollars from the CLI's running total for the session (from the session's start, also across a resume:
    `seen` is what was already counted, carried over by the runner) -> (this turn's cost, new seen). A total below what
    was seen (a CLI that counts per process) is this process's own spend."""
    total = total or 0.0
    return (total - seen if total >= seen else total), total


def _shared(name, inp):
    """A `notes {share}` call (or `call` of `memory.share`): the front recorded an agreement that binds someone else."""
    short = name.split("__")[-1]
    if short == "call":
        return inp.get("method") == "memory.share"
    return short == "notes" and isinstance(inp, dict) and bool(inp.get("share"))


def _said(name, inp, player):
    short = name.split("__")[-1]
    method = inp.get("method") if short == "call" else short
    params = inp.get("params", {}) if short == "call" else inp
    if method != "say" or not isinstance(params, dict):
        return False
    # A delivery to the player alone or to everyone online reaches them (selectors and @near may not: not counted).
    wanted = {"to/all", "to/" + (player or "").lower()}
    return any(isinstance(d, dict) and str(d.get("to", "")).lower() in wanted for d in params.get("deliveries") or [])


def with_lease(tool_name, tool_input, lease):
    """G120: the held lease written into an Almighty tool call that carries neither `lease` nor `for`, so the call is
    bound to its request by code (the server marks a reply answered only then), never by the model remembering it.
    None when nothing changes."""
    if not lease or not str(tool_name).startswith("mcp__almighty__"):
        return None
    inp = dict(tool_input or {})
    if "lease" in inp or "for" in inp:
        return None
    inp["lease"] = lease
    return inp


class Session:
    """One kept SDK session. `handoff` (front only) is the runner's callback for the in-process `handoff` tool."""

    def __init__(self, opts, starts, label, player=None, handoff=None, log=None):
        self.opts, self.starts, self.label, self.player = opts, starts, label, player
        self.handoff = handoff
        self.log = log or (lambda *a: None)
        self.client = None
        self.alive = False
        self.session_id = opts.get("resume")
        self.context_tokens = 0
        self.cost_seen = 0.0
        self.last_used = time.time()
        self.handed_off = False
        self.slot_s = self.spawn_s = 0.0
        self.lease = None               # the request this turn answers (G120: written into its tool calls)

    def _sdk_options(self):
        from claude_agent_sdk import ClaudeAgentOptions, HookMatcher, create_sdk_mcp_server, tool
        o = dict(self.opts)
        session = self

        async def _bind(data, tool_use_id, context):
            updated = with_lease(data.get("tool_name"), data.get("tool_input"), session.lease)
            if updated is None:
                return {}
            return {"hookSpecificOutput": {"hookEventName": "PreToolUse", "permissionDecision": "allow", "updatedInput": updated}}
        o["hooks"] = {"PreToolUse": [HookMatcher(matcher="mcp__almighty__.*", hooks=[_bind])]}
        if "mcp__runner" in o["allowed_tools"]:

            @tool("handoff", "Hand a big build or multi-step work for this player to the master. Write the full task "
                  "(what, where, size, materials, what was agreed). Returns at once; the master tells the player when "
                  "done. Tell the player first, in one short line, that it is on its way.", {"task": str})
            async def _handoff(args):
                text = await session.handoff(str(args.get("task", "")))
                session.handed_off = session.handed_off or text.startswith("handed")
                return {"content": [{"type": "text", "text": text}]}
            o["mcp_servers"] = dict(o["mcp_servers"], runner=create_sdk_mcp_server("runner", "1.0", tools=[_handoff]))
        os.makedirs(o["cwd"], exist_ok=True)
        return ClaudeAgentOptions(**o)

    async def start(self):
        from claude_agent_sdk import ClaudeSDKClient
        self.client = ClaudeSDKClient(self._sdk_options())
        t0 = time.time()
        async with self.starts:
            t1 = time.time()
            await asyncio.wait_for(self.client.connect(), START_TIMEOUT + 15)
        # For the ledger: waiting for a start slot, and the process start itself (X7's split of a first reply).
        self.slot_s, self.spawn_s = round(t1 - t0, 3), round(time.time() - t1, 3)
        self.alive = True

    async def turn(self, text, timeout, lease=None):
        self.lease = lease
        from claude_agent_sdk import AssistantMessage, ResultMessage, TextBlock, ToolResultBlock, ToolUseBlock, UserMessage
        res = TurnResult()
        self.last_used = t_query = time.time()
        self.handed_off = False
        pending, used_at = {}, {}
        try:
            await self.client.query(text)

            async def consume():
                async for m in self.client.receive_response():
                    if isinstance(m, AssistantMessage):
                        if getattr(m, "error", None) == "rate_limit":
                            res.model_limit = True
                        for c in m.content:
                            if isinstance(c, ToolUseBlock):
                                pending[c.id] = (c.name, c.input or {})
                                used_at[c.id] = time.time()
                            elif isinstance(c, TextBlock):
                                res.final = c.text
                    elif isinstance(m, UserMessage):
                        for c in (m.content if isinstance(m.content, list) else []):
                            if isinstance(c, ToolResultBlock):
                                name, inp = pending.pop(c.tool_use_id, ("", {}))
                                res.tools += 1
                                now = time.time()
                                res.tool_s += now - used_at.pop(c.tool_use_id, now)
                                if not c.is_error and _shared(name, inp):
                                    res.shared = True
                                if not c.is_error and _said(name, inp, self.player):
                                    res.said = True
                                    if res.say_s is None:
                                        res.say_s = round(now - t_query, 3)
                                        res.tool_say_s = round(res.tool_s, 3)
                    elif isinstance(m, ResultMessage):
                        self.session_id = m.session_id
                        cost, self.cost_seen = turn_cost(m.total_cost_usd, self.cost_seen)
                        res.cost += cost
                        usage = m.usage or {}
                        for k in USAGE_KEYS:
                            res.usage[k] = res.usage.get(k, 0) + int(usage.get(k) or 0)
                        res.api_ms += int(m.duration_api_ms or 0)
                        last = (usage.get("iterations") or [usage])[-1]
                        self.context_tokens = (last.get("input_tokens", 0) + last.get("cache_read_input_tokens", 0)
                                               + last.get("cache_creation_input_tokens", 0))
                        if m.is_error:
                            raise RuntimeError(f"result error {m.subtype}")
            await asyncio.wait_for(consume(), timeout)
        except Exception as e:  # a killed process, a timeout, an API error: a failed attempt, retried by the caller
            self.alive = False
            if res.said:
                # The player already has the answer: retrying would reply twice (review of #172). The session is
                # spent; the next message starts a new one from the server's memory.
                res.late_error = f"{type(e).__name__}: {e}"[:300]
            else:
                res.err = f"{type(e).__name__}: {e}"[:300]
            if model_limited(str(e)):
                res.model_limit = True
        res.handed_off = self.handed_off
        self.last_used = time.time()
        return res

    async def clear(self):
        """`/clear` on a kept process (stateless pool, E8.2): a new session id, nothing of the last conversation; the
        cached prefix stays (spike Q4.1: 0.03-0.16 s). The CLI's cost total restarts with the session."""
        from claude_agent_sdk import ResultMessage
        await self.client.query("/clear")
        async for m in self.client.receive_response():
            if isinstance(m, ResultMessage):
                self.session_id = m.session_id
        self.cost_seen = 0.0
        self.context_tokens = 0

    def kill(self):
        try:
            proc = self.client._transport._process  # the SDK keeps the child here; no public kill
            proc.kill()
        except Exception:
            pass
        self.alive = False

    async def close(self):
        """Suspend: the process ends, the session id stays for a resume."""
        try:
            if self.client and self.alive:
                await asyncio.wait_for(self.client.disconnect(), 15)
        except Exception:
            self.kill()
        self.alive = False


class Pool:
    """The stateless mode's warm front processes (E8.2, ADR-10; spike Q4.2), shared by every conversation: `get` hands
    out an idle one, waiting while all are busy (the hard bound on front processes); `put` gives it back; a dead one is
    replaced in the background. The runner counts the pool inside max_live (Runner.live)."""

    def __init__(self, factory, n, system, log=None):
        self.factory, self.n, self.system = factory, n, system
        self.log = log or (lambda *a: None)
        self.idle = asyncio.Queue()
        self.all = []
        self.waits = 0
        self.waiting = 0   # get() calls now waiting for a process (G48: the dispatcher takes no more meanwhile)
        self.peak_busy = 0
        self.replacing = 0
        self.closed = False

    async def _one(self, i):
        base = getattr(getattr(self.factory, "s", None), "worker", "runner")
        s = self.factory.session("front", self.system, f"pool{i}", worker=f"{base}-pool{i}", handoff=_unbound_handoff)
        await s.start()
        s.pool_index, s.used = i, 0
        return s

    async def fill(self):
        procs = await asyncio.gather(*(self._one(i) for i in range(self.n)))
        for s in procs:
            self.all.append(s)
            self.idle.put_nowait(s)

    async def get(self):
        if self.idle.empty():
            self.waits += 1
        self.waiting += 1
        try:
            while True:
                s = await self.idle.get()
                if s.alive:
                    break
                self.put(s)   # died while idle: replaced, never handed out
        finally:
            self.waiting -= 1
        self.peak_busy = max(self.peak_busy, self.n - self.idle.qsize())
        return s

    def put(self, s):
        if self.closed:
            s.kill()
        elif s.alive:
            self.idle.put_nowait(s)
        else:
            s.kill()   # a timed-out turn leaves its CLI running: end it before its slot gets a new one
            self.replacing += 1
            asyncio.ensure_future(self._replace(s))

    async def _replace(self, dead):
        """A new process in the dead one's slot. Retried with capped backoff until it starts or the pool closes: a slot
        is never dropped, or an outage would shrink the pool to nothing and every request would wait forever."""
        try:
            attempt = 0
            while not self.closed:
                try:
                    s = await self._one(dead.pool_index)
                except Exception as e:
                    self.log(f"pool {dead.pool_index} attempt {attempt + 1}: {e}")
                    await asyncio.sleep(min(60, 2 + 3 * attempt))
                    attempt += 1
                    continue
                self.all = [x for x in self.all if x is not dead] + [s]
                if self.closed:
                    await s.close()   # started after close: closed here, close() already went through the list
                else:
                    self.idle.put_nowait(s)
                return
        finally:
            self.replacing -= 1

    def free(self):
        """Idle processes no get() is already waiting for."""
        return self.idle.qsize() - self.waiting

    def live(self):
        """Processes the pool holds now (alive, or being replaced: a start counts as live)."""
        return len(self.all)

    async def close(self):
        self.closed = True
        for s in list(self.all):
            await s.close()


async def _unbound_handoff(task):
    return "nothing handed off: no request"


class Factory:
    """Makes sessions and one-shot calls for the runner; tests swap in a fake with the same methods."""

    def __init__(self, settings, token, env, starts):
        self.s, self.token, self.env, self.starts = settings, token, env, starts

    def cfg(self, key):
        return os.path.join(self.s.state_dir, "cfg", key)

    def session(self, lane, system, key, player=None, resume=None, handoff=None, worker=None):
        opts = options(self.s, lane, system, self.token, worker or f"{self.s.worker}-{key}", self.env, self.cfg(key),
                       resume=resume, runner_tools=handoff is not None)
        return Session(opts, self.starts, key, player=player, handoff=handoff)

    async def one_shot(self, lane, system, prompt, key):
        """One model call without tools (the consolidator): text and cost. Its own config directory per key: one-shots
        sharing one raced on .claude.json in the study (D-50)."""
        from claude_agent_sdk import AssistantMessage, ClaudeAgentOptions, ResultMessage, TextBlock, query
        lane_cfg = getattr(self.s, lane)
        cfg = self.cfg(key)
        os.makedirs(cfg, exist_ok=True)
        opts = ClaudeAgentOptions(model=lane_cfg.model, effort=lane_cfg.effort, tools=[], setting_sources=[],
                                  strict_mcp_config=True, system_prompt=system, cwd=cfg,
                                  env=dict(self.env, CLAUDE_CONFIG_DIR=cfg))
        out, cost = "", 0.0
        # Not under the start limiter (it would hold a start slot for the whole call): the consolidator holds one of the
        # runner's max_live process slots around it instead (Runner.process).
        async for m in query(prompt=prompt, options=opts):
            if isinstance(m, AssistantMessage):
                out += "".join(c.text for c in m.content if isinstance(c, TextBlock))
            elif isinstance(m, ResultMessage):
                cost += m.total_cost_usd or 0.0
        return out, cost
