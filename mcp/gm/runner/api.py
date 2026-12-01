"""The API backend (`backend = "api"`): the Messages API straight from the runner process, no model process per
conversation (scaling M7). The same job as sessions.py on the same leases, memory, tools and character; runtime.py
cannot tell the two apart (same Session and Factory interface).

- A conversation is its message list: in memory while live, written to `state_dir/api/<session id>.json` when
  suspended (no process to end), read back on resume. Kilobytes, not a ~200 MB `claude` process (X7), so `max_live`
  is sized in bytes (`describe`: `api_bytes`).
- Tools are the mod's own MCP tools, listed once from the bridge's `/mcp` (`tools/list`: the same names, descriptions
  and schemas the CLI sessions get) and called there (`tools/call`, with the session's worker name), plus the runner's
  `handoff` for the front. No other tool.
- Prompt caching: one byte-stable prefix per lane (tools, then the system: the character note with the lane's words and
  the server's MCP instructions, a breakpoint at its end), and each conversation's history cached at its last two user
  turns (the breakpoint moves forward; the one before is the prefix the last request wrote, so a follow-up within the
  cache's 5 minutes re-reads it).
- Cost from the API's own usage at list prices (cache writes and reads included), into the same Budget and ledger.
- Retries: the SDK retries 429, 529 and other 5xx, connection errors and timeouts with exponential backoff (honouring
  `retry-after`), `api_retries` times; a turn still failing is a failed attempt to runtime.py, which retries it fresh,
  then requeues the request and finally tells the player (as with the CLI).

Why a plain tool-use loop and not the SDK's tool runner: the runner needs, per model call, the usage (cost and the
ledger's split), the time of the first `say` that reached the player, and the cache breakpoints moved onto the newest
user turns; the loop is twenty lines and the stub transport of the tests replaces exactly one call
(`client.beta.messages.create`). Why two JSON-RPC calls and not the `mcp` client library: the bridge's endpoint is
sessionless (McpProtocol: no session id, the legacy era needs no handshake), and every conversation names its own
worker (`X-Almighty-Worker`, the bridge's per-worker call rate); the library holds a stateful session per connection
with its own background stream, one per conversation, for nothing the bridge uses."""
import asyncio
import dataclasses
import glob
import json
import os
import secrets
import time

from sessions import USAGE_KEYS, TurnResult, _said

# USD per million tokens: (input, output, cache read); a 5-minute cache write is 1.25x input. From Anthropic's pricing
# page (platform.claude.com/docs/en/about-claude/pricing, read 01.12.2026). Haiku 5.5 costs more past 100k prompt
# tokens. Other models: `prices` in runner.toml.
PRICES = {
    "claude-sonnet-5-5": (2.0, 10.0, 0.10),
    "claude-opus-5-5": (4.0, 20.0, 0.20),
    "claude-haiku-5-5": (0.10, 0.50, 0.01),
    "claude-sonnet-5": (2.0, 10.0, 0.20),
    "claude-opus-5": (5.0, 25.0, 0.50),
    "claude-fable-5-2": (8.0, 40.0, 0.20),
}
HAIKU_LONG = (0.50, 2.50, 0.05)
WRITE = 1.25
MAX_TOKENS = 16000          # non-streaming: the SDK refuses a non-streamed request it expects to pass 10 minutes
# Server-side refusal fallback (Sonnet 5.5 and Opus 5.5: a policy decline is re-run on the model the API picks inside the
# same call, so a false positive never leaves a player unanswered). Haiku has none.
FALLBACK_BETA = "server-side-fallback-2026-07-01"
FALLBACK_MODELS = ("claude-sonnet-5-5", "claude-opus-5-5")

HANDOFF = {
    "name": "handoff",
    "description": ("Hand a big build or multi-step work for this player to the master. Write the full task (what, "
                    "where, size, materials, what was agreed). Returns at once; the master tells the player when done. "
                    "Tell the player first, in one short line, that it is on its way."),
    "input_schema": {"type": "object", "properties": {"task": {"type": "string"}}, "required": ["task"]},
}


def cost(model, usage, prices=None):
    """Dollars of one API response from its usage."""
    u = {k: int((usage or {}).get(k) or 0) for k in USAGE_KEYS}
    table = dict(PRICES, **(prices or {}))
    p = table.get(model)
    if p is None:
        raise KeyError(model)
    prompt = u["input_tokens"] + u["cache_read_input_tokens"] + u["cache_creation_input_tokens"]
    if model == "claude-haiku-5-5" and prompt > 100_000 and "claude-haiku-5-5" not in (prices or {}):
        p = HAIKU_LONG
    i, o, r = p
    return (u["input_tokens"] * i + u["cache_creation_input_tokens"] * i * WRITE + u["cache_read_input_tokens"] * r
            + u["output_tokens"] * o) / 1e6


def plain(obj):
    """An SDK object (pydantic) or dict as plain JSON data: what the next request sends back unchanged."""
    if hasattr(obj, "model_dump"):
        return obj.model_dump(mode="json", exclude_none=True)
    return obj


def with_breakpoints(messages, n=2):
    """The messages as sent: a cache breakpoint on the last block of each of the last `n` user turns (copies; the kept
    history never carries cache_control, so its bytes stay those the model wrote)."""
    out, marked = list(messages), 0
    for i in range(len(out) - 1, -1, -1):
        m = out[i]
        if m["role"] != "user" or marked >= n:
            continue
        content = m["content"] if isinstance(m["content"], list) else [{"type": "text", "text": m["content"]}]
        if not content:
            continue
        last = dict(content[-1], cache_control={"type": "ephemeral"})
        out[i] = dict(m, content=content[:-1] + [last])
        marked += 1
    return out


def mcp_to_api(content):
    """An MCP tool result's content as a tool_result's content (text and images)."""
    out = []
    for c in content or []:
        if c.get("type") == "text":
            out.append({"type": "text", "text": c.get("text", "")})
        elif c.get("type") == "image" and c.get("data"):
            out.append({"type": "image", "source": {"type": "base64", "media_type": c.get("mimeType", "image/png"),
                                                    "data": c["data"]}})
    return out or [{"type": "text", "text": "(no content)"}]


class McpError(Exception):
    pass


class Mcp:
    """The bridge's MCP endpoint, sessionless (module docstring): `tools/list` once, `tools/call` per tool use."""

    BUSY_RETRIES = 3

    def __init__(self, url, token, client=None):
        self.url, self.token = url, token
        if client is None:
            import httpx
            client = httpx.AsyncClient(timeout=httpx.Timeout(75.0, connect=5.0))
        self.client = client
        self.ids = 0

    async def rpc(self, method, params, worker, timeout=75.0):
        self.ids += 1
        body = {"jsonrpc": "2.0", "id": self.ids, "method": method, "params": params}
        headers = {"Authorization": "Bearer " + self.token, "X-Almighty-Worker": worker,
                   "Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
        for attempt in range(self.BUSY_RETRIES + 1):
            r = await self.client.post(self.url, headers=headers, content=json.dumps(body), timeout=timeout)
            if r.status_code == 503 and attempt < self.BUSY_RETRIES:   # the bridge's pool is full: a moment later
                await asyncio.sleep(0.5 * 2 ** attempt)
                continue
            break
        try:
            d = r.json()
        except ValueError:
            raise McpError(f"{r.status_code}: {r.text[:200]}")
        if "error" in d:
            raise McpError(f"{d['error'].get('code')}: {d['error'].get('message')}")
        return d.get("result") or {}

    async def tools(self, worker):
        """The mod's tools as API tool definitions, in the server's order (a byte-stable prefix)."""
        r = await self.rpc("tools/list", {}, worker)
        return [{"name": t["name"], "description": t.get("description", ""),
                 "input_schema": t.get("inputSchema") or {"type": "object"}} for t in r.get("tools") or []]

    async def instructions(self, worker):
        """The server's MCP instructions (what a Claude Code session gets in its system prompt from `initialize`)."""
        r = await self.rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                                          "clientInfo": {"name": "almighty-gm-runner", "version": "1"}}, worker)
        return r.get("instructions") or ""

    async def call(self, name, args, worker):
        """-> (tool_result content, is_error). A transport failure is the tool's error, which the model sees."""
        try:
            r = await self.rpc("tools/call", {"name": name, "arguments": args}, worker)
        except Exception as e:   # McpError or the transport's own (a timeout, a reset): the model reads it and decides
            return [{"type": "text", "text": f"tool call failed: {type(e).__name__}: {e}"[:500]}], True
        return mcp_to_api(r.get("content")), bool(r.get("isError"))

    async def close(self):
        await self.client.aclose()


class Store:
    """Suspended conversations on local disk: one JSON file per session id (the state_dir check keeps it off network
    mounts). Written atomically; read once on resume; a new conversation of the same key removes the old ones."""

    def __init__(self, root):
        self.root = root
        os.makedirs(root, exist_ok=True)

    def path(self, sid):
        return os.path.join(self.root, sid + ".json")

    def save(self, sid, messages):
        tmp = self.path(sid) + ".tmp"
        with open(tmp, "w") as f:
            json.dump(messages, f, ensure_ascii=False, separators=(",", ":"))
        os.replace(tmp, self.path(sid))

    def load(self, sid):
        try:
            with open(self.path(sid)) as f:
                return json.load(f)
        except (OSError, ValueError):
            return None

    def drop(self, sid):
        try:
            os.unlink(self.path(sid))
        except OSError:
            pass

    def drop_key(self, key, keep=None):
        for p in glob.glob(os.path.join(glob.escape(self.root), glob.escape(key) + "-*.json")):
            if os.path.basename(p)[len(key) + 1:-5].isalnum() and os.path.basename(p) != f"{keep}.json":
                try:
                    os.unlink(p)
                except OSError:
                    pass

    def prune(self, older_than_s, now=None):
        now = now or time.time()
        for p in glob.glob(os.path.join(glob.escape(self.root), "*.json")):
            try:
                if now - os.path.getmtime(p) > older_than_s:
                    os.unlink(p)
            except OSError:
                pass


@dataclasses.dataclass
class Prefix:
    """What every request of a lane starts with, byte for byte (tools, then system)."""
    tools: list
    system: list


class ApiSession:
    """One conversation (or master task) on the Messages API: Session's interface (start, turn, close, kill)."""

    def __init__(self, factory, lane, prefix, key, player=None, resume=None, handoff=None, worker=None):
        self.f, self.lane, self.prefix, self.key, self.player = factory, lane, prefix, key, player
        self.handoff, self.worker = handoff, worker
        self.session_id = resume or f"{key}-{secrets.token_hex(6)}"
        self.resumed = resume is not None
        self.messages = None
        self.alive = False
        self.context_tokens = 0
        self.cost_seen = 0.0
        self.handed_off = False
        self.last_used = time.time()
        self.slot_s = self.spawn_s = 0.0

    async def start(self):
        t0 = time.time()
        if self.resumed:
            self.messages = self.f.store.load(self.session_id)
            if self.messages is None:
                raise RuntimeError(f"no saved conversation {self.session_id}")
        else:
            self.messages = []
            self.f.store.drop_key(self.key, keep=self.session_id)
        self.spawn_s = round(time.time() - t0, 3)   # a file read, no process (the ledger's split)
        self.alive = True

    def bytes(self):
        return len(json.dumps(self.messages, separators=(",", ":"))) if self.messages else 0

    async def request(self):
        lane = getattr(self.f.s, self.lane)
        kw = dict(model=lane.model, max_tokens=MAX_TOKENS, tools=self.prefix.tools, system=self.prefix.system,
                  messages=with_breakpoints(self.messages), output_config={"effort": lane.effort})
        if self.f.s.fallbacks and lane.model in FALLBACK_MODELS:
            kw.update(betas=[FALLBACK_BETA], fallbacks="default")
        return await self.f.client.beta.messages.create(**kw)

    async def run_tool(self, block):
        name, inp = block["name"], block.get("input") or {}
        if name == "handoff":
            if not self.handoff:
                return [{"type": "text", "text": "no such tool"}], True
            text = await self.handoff(str(inp.get("task", "")))
            self.handed_off = self.handed_off or text.startswith("handed")
            return [{"type": "text", "text": text}], False
        return await self.f.mcp.call(name, inp, self.worker)

    async def turn(self, text, timeout):
        res = TurnResult()
        self.last_used = t_query = time.time()
        self.handed_off = False
        self.messages.append({"role": "user", "content": [{"type": "text", "text": text}]})

        async def loop():
            while True:
                t0 = time.time()
                r = await self.request()
                res.api_ms += int((time.time() - t0) * 1000)
                usage = plain(r.usage) or {}
                for k in USAGE_KEYS:
                    res.usage[k] = res.usage.get(k, 0) + int(usage.get(k) or 0)
                res.cost += self.f.price(r.model, getattr(self.f.s, self.lane).model, usage)
                self.context_tokens = sum(int(usage.get(k) or 0) for k in USAGE_KEYS)
                content = [plain(c) for c in r.content]
                self.messages.append({"role": "assistant", "content": content})
                for c in content:
                    if c.get("type") == "text" and c.get("text"):
                        res.final = c["text"]
                if r.stop_reason in ("refusal", "max_tokens"):
                    # Declined, or cut off (a truncated tool use would never run): a failed attempt, retried fresh.
                    raise RuntimeError(r.stop_reason)
                uses = [c for c in content if c.get("type") == "tool_use"]
                if r.stop_reason != "tool_use" or not uses:
                    return
                t1 = time.time()
                outs = await asyncio.gather(*(self.run_tool(u) for u in uses))
                now = time.time()
                res.tool_s += now - t1
                res.tools += len(uses)
                results = []
                for u, (out, err) in zip(uses, outs):
                    results.append({"type": "tool_result", "tool_use_id": u["id"], "content": out, "is_error": err})
                    if not err and _said(u["name"], u.get("input") or {}, self.player):
                        res.said = True
                        if res.say_s is None:
                            res.say_s, res.tool_say_s = round(now - t_query, 3), round(res.tool_s, 3)
                self.messages.append({"role": "user", "content": results})
        try:
            await asyncio.wait_for(loop(), timeout)
        except Exception as e:   # the API after its retries, a timeout, a refusal: a failed attempt (runtime.py)
            self.alive = False
            if res.said:
                res.late_error = f"{type(e).__name__}: {e}"[:300]
            else:
                res.err = f"{type(e).__name__}: {e}"[:300]
        res.handed_off = self.handed_off
        self.last_used = time.time()
        return res

    def kill(self):
        self.alive = False
        self.messages = None
        self.f.store.drop(self.session_id)

    async def close(self):
        """Suspend: the message list goes to disk and leaves memory; the session id stays for a resume."""
        while self.messages and self.messages[-1]["role"] == "assistant" and any(
                c.get("type") == "tool_use" for c in self.messages[-1]["content"]):
            self.messages.pop()   # a turn cut short (stop, cancel): never keep a tool use without its result (a 400)
        if self.alive and self.messages is not None and self.lane == "front":   # a master task is never resumed
            try:
                # On the loop itself: a conversation is kilobytes (measured: api_bytes), its write well under a millisecond.
                self.f.store.save(self.session_id, self.messages)
            except OSError:
                self.session_id = None   # nothing to resume: the next message starts from the server's memory
        self.messages = None
        self.alive = False


class ApiFactory:
    """runtime.py's Factory on the Messages API. `client`: an AsyncAnthropic (tests pass a stub transport); `mcp`: Mcp."""

    def __init__(self, settings, token, api_key, starts, client=None, mcp=None, log=print):
        self.s, self.token, self.starts = settings, token, starts
        if client is None:
            import anthropic
            client = anthropic.AsyncAnthropic(api_key=api_key, max_retries=settings.api_retries,
                                              timeout=float(settings.api_timeout))
        self.client = client
        self.mcp = mcp or Mcp(settings.mcp, token)
        self.store = Store(os.path.join(settings.state_dir, "api"))
        self.tools = self.instructions = None
        self.prefixes = {}
        self.live = []   # sessions made (weakly bounded: describe counts the alive ones)
        self.unpriced = set()
        self.log = log

    async def prepare(self):
        """Once at start: the mod's tool list and MCP instructions, and stale conversation files dropped."""
        self.tools = await self.mcp.tools(self.s.worker)
        self.instructions = await self.mcp.instructions(self.s.worker)
        await asyncio.to_thread(self.store.prune, self.s.new_conversation_after)

    def prefix(self, lane, system, runner_tools):
        k = (lane, system, runner_tools)
        if k not in self.prefixes:
            tools = list(self.tools or []) + ([HANDOFF] if runner_tools else [])
            blocks = [{"type": "text", "text": system}]
            if self.instructions:
                blocks.append({"type": "text", "text": "# The Almighty server's own instructions\n" + self.instructions})
            blocks[-1] = dict(blocks[-1], cache_control={"type": "ephemeral"})
            self.prefixes[k] = Prefix(tools, blocks)
        return self.prefixes[k]

    def session(self, lane, system, key, player=None, resume=None, handoff=None, worker=None):
        s = ApiSession(self, lane, self.prefix(lane, system, handoff is not None), key, player=player, resume=resume,
                       handoff=handoff, worker=worker or f"{self.s.worker}-{key}")
        self.live = [x for x in self.live if x.alive] + [s]
        return s

    async def one_shot(self, lane, system, prompt, key):
        """One model call without tools (the consolidator): text and cost."""
        lane_cfg = getattr(self.s, lane)
        r = await self.client.beta.messages.create(model=lane_cfg.model, max_tokens=4000, system=system,
                                                   messages=[{"role": "user", "content": prompt}],
                                                   output_config={"effort": lane_cfg.effort})
        dollars = self.price(r.model, lane_cfg.model, plain(r.usage) or {})
        text = "".join(plain(c).get("text", "") for c in r.content if plain(c).get("type") == "text")
        return text, dollars

    def price(self, served, asked, usage):
        """Dollars of a response by the model that served it; one api.PRICES does not know (a fallback model) is priced
        as the lane's model and logged once, so the owner can add it to `prices`."""
        try:
            return cost(served, usage, self.s.prices)
        except KeyError:
            if served not in self.unpriced:
                self.unpriced.add(served)
                self.log(f"no price for {served}: counted at {asked}'s; add it to [prices] in runner.toml")
            return cost(asked, usage, self.s.prices)

    def describe(self):
        alive = [x for x in self.live if x.alive and x.messages is not None]
        return {"api_live": len(alive), "api_bytes": sum(x.bytes() for x in alive)}

    async def close(self):
        await self.mcp.close()
        await self.client.close()
