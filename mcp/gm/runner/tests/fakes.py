"""Fakes for the runner's tests: a bridge that records calls and a session factory without the SDK or a model."""
import asyncio
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from bridge import BridgeError  # noqa: E402
from sessions import TurnResult  # noqa: E402


class Clock:
    def __init__(self, t=1000.0):
        self.t = t

    def __call__(self):
        return self.t


class FakeBridge:
    def __init__(self):
        self.calls = []
        self.takes = []          # take answers, in order; then {"request": None}
        self.answers = {}        # method -> result or callable(params) or BridgeError
        self.closed = []

    async def call(self, method, params=None, timeout=70.0):
        params = params or {}
        self.calls.append((method, params))
        await asyncio.sleep(0)
        if method == "requests.take":
            return self.takes.pop(0) if self.takes else {"request": None}
        a = self.answers.get(method)
        if isinstance(a, BridgeError):
            raise a
        if callable(a):
            return a(params)
        if a is not None:
            return a
        if method == "requests.done":
            return {"closed": True}
        return {}

    def of(self, method):
        return [p for m, p in self.calls if m == method]


class FakeSession:
    def __init__(self, factory, lane, key, player, resume, handoff):
        self.f, self.lane, self.key, self.player, self.handoff = factory, lane, key, player, handoff
        self.session_id = resume or f"sid-{key}-{len(factory.made)}"
        self.resumed_from = resume
        self.alive = False
        self.context_tokens = 0
        self.cost_seen = 0.0
        self.closed = self.killed = False
        self.texts = []
        self.last_used = 0

    async def start(self):
        async with self.f.starts:
            self.f.started += 1
            if self.f.fail_starts:
                self.f.fail_starts -= 1
                raise RuntimeError("Control request timeout: initialize")
            await asyncio.sleep(self.f.start_delay)
        self.alive = True

    async def turn(self, text, timeout):
        self.texts.append(text)
        self.f.turn_texts.append((self.key, text))
        script = self.f.script(self, text) if self.f.script else None
        await asyncio.sleep(self.f.turn_delay)
        if isinstance(script, Exception):
            self.alive = False
            return TurnResult(err=str(script))
        res = script or TurnResult(said=True, cost=self.f.cost)
        self.context_tokens = self.f.tokens
        return res

    def kill(self):
        self.killed, self.alive = True, False

    async def close(self):
        self.closed, self.alive = True, False


class FakeFactory:
    def __init__(self, starts):
        self.starts = starts
        self.made = []
        self.started = 0
        self.fail_starts = 0
        self.start_delay = 0
        self.turn_delay = 0
        self.turn_texts = []
        self.script = None      # callable(session, text) -> TurnResult | Exception | None
        self.cost = 0.0
        self.tokens = 1000
        self.one_shots = []
        self.one_shot_answer = '{"observations": ["likes oak"], "agreements": [], "drop": []}'
        self.one_shot_delay = 0

    def session(self, lane, system, key, player=None, resume=None, handoff=None, worker=None):
        s = FakeSession(self, lane, key, player, resume, handoff)
        s.system = system
        self.made.append(s)
        return s

    async def one_shot(self, lane, system, prompt, key):
        self.one_shots.append((lane, key, prompt))
        await asyncio.sleep(self.one_shot_delay)
        return self.one_shot_answer, 0.001


def take(player, lease, text="hi", lane="talk", context="Last messages with this player:\n[t] player: hi", language=None,
         follow_up=False, notes=None):
    r = {"request": "r-" + lease, "lease": lease, "player": player, "lane": lane, "ticket": "t-" + lease,
         "messages": [{"text": text, "time": 1}], "norms": {"set": False, "text": "Behave."}}
    if not follow_up:
        r["context"] = context
    if language:
        r["language"] = language
    if follow_up:
        r["follow_up"] = True
    if notes:
        r["notes"] = notes
    return r


# ---- the api backend on a stub transport ----------------------------------------------------------------------------
# The real api.ApiFactory and ApiSession (tool loop, cache breakpoints, the disk store, cost from usage), with
# `client.beta.messages.create` answered by StubModel and the MCP tools by StubMcp. The knobs are FakeFactory's, so the
# runner's tests run unchanged on both backends: a turn's `script` result becomes the model's responses (None: a `say`
# to the player; TurnResult(final, said=False): text only; handed_off: a `handoff` tool use; late_error: a say, then
# the API fails; an Exception: the API fails at once).
import contextvars  # noqa: E402
import dataclasses  # noqa: E402
import tempfile  # noqa: E402
import types  # noqa: E402

import api  # noqa: E402

CURRENT = contextvars.ContextVar("session")
STUB_PRICE = {"stub": (0.0, 1.0, 0.0)}   # one output token = one micro-dollar


def response(content, stop, usage):
    return types.SimpleNamespace(model="stub", content=content, stop_reason=stop, usage=usage)


class StubModel:
    def __init__(self, f):
        self.f = f
        self.requests = []
        self.beta = self.messages = self

    async def create(self, **kw):
        self.requests.append(kw)
        await asyncio.sleep(0)
        s = CURRENT.get(None)
        if s is None:   # a one-shot (the consolidator)
            return response([{"type": "text", "text": self.f.one_shot_answer}], "end_turn", {"output_tokens": 1000})
        nxt = s.plan.pop(0)
        if isinstance(nxt, Exception):
            raise nxt
        return nxt

    async def close(self):
        pass


class StubMcp:
    def __init__(self, bridge):
        self.bridge = bridge
        self.calls = []

    async def tools(self, worker):
        return [{"name": n, "description": f"the {n} tool", "input_schema": {"type": "object"}}
                for n in ("status", "command", "say", "notes", "call")]

    async def instructions(self, worker):
        return "Almighty: a Minecraft server's game master tools."

    async def call(self, name, args, worker):
        self.calls.append((name, args, worker))
        if self.bridge is not None and name == "say":
            await self.bridge.call("model.say", args)   # recorded apart from the runner's own `say` (rescue, told)
        return [{"type": "text", "text": "ok"}], False

    async def close(self):
        pass


class ApiFakeSession(api.ApiSession):
    def __init__(self, *a, **kw):
        super().__init__(*a, **kw)
        self.resumed_from = kw.get("resume")
        self.closed = self.killed = False
        self.texts = []
        self.plan = []

    async def start(self):
        self.f.started += 1
        if self.f.fail_starts:
            self.f.fail_starts -= 1
            raise RuntimeError("could not start")
        await asyncio.sleep(self.f.start_delay)
        await super().start()

    def make_plan(self, script):
        f, n = self.f, len(self.f.made)
        usage_first = {"input_tokens": 0, "output_tokens": int(round(f.cost * 1e6))}
        usage_last = {"input_tokens": f.tokens, "output_tokens": 0}
        say = {"type": "tool_use", "id": f"tu{n}-{len(self.texts)}", "name": "say",
               "input": {"text": "hi", "to": [self.player or "x"], "lease": "l"}}
        end = response([{"type": "text", "text": ""}], "end_turn", usage_last)
        if isinstance(script, Exception):
            return [script]
        if script is None:
            return [response([{"type": "thinking", "thinking": "", "signature": "sig"}, say], "tool_use", usage_first), end]
        if script.handed_off:
            ho = {"type": "tool_use", "id": f"ho{n}", "name": "handoff", "input": {"task": "a castle"}}
            return [response([ho], "tool_use", usage_first), end]
        if script.late_error:
            return [response([say], "tool_use", usage_first), RuntimeError(script.late_error)]
        if script.said:
            return [response([say], "tool_use", usage_first), end]
        return [response([{"type": "text", "text": script.final}], "end_turn",
                         dict(usage_first, input_tokens=f.tokens))]

    async def turn(self, text, timeout):
        self.texts.append(text)
        self.f.turn_texts.append((self.key, text))
        self.plan = self.make_plan(self.f.script(self, text) if self.f.script else None)
        await asyncio.sleep(self.f.turn_delay)
        token = CURRENT.set(self)
        try:
            return await super().turn(text, timeout)
        finally:
            CURRENT.reset(token)

    def kill(self):
        self.killed = True
        super().kill()

    async def close(self):
        self.closed = True
        await super().close()


class ApiFakeFactory(api.ApiFactory):
    def __init__(self, settings, starts, bridge=None):
        s = dataclasses.replace(settings, state_dir=tempfile.mkdtemp(prefix="runner-api-"), prices=STUB_PRICE)
        self.model = None
        super().__init__(s, "tok", "key", starts, client=True, mcp=StubMcp(bridge), log=lambda m: None)   # client: the property below
        self.made, self.turn_texts, self.one_shots = [], [], []
        self.started = self.fail_starts = 0
        self.start_delay = self.turn_delay = self.one_shot_delay = 0
        self.script = None
        self.cost = 0.0
        self.tokens = 1000
        self.one_shot_answer = '{"observations": ["likes oak"], "agreements": [], "drop": []}'
        self.tools = [{"name": n, "description": f"the {n} tool", "input_schema": {"type": "object"}}
                      for n in ("status", "command", "say", "notes", "call")]
        self.instructions = "Almighty: a Minecraft server's game master tools."

    @property
    def client(self):
        if self.model is None:
            self.model = StubModel(self)
        return self.model

    @client.setter
    def client(self, v):
        pass

    def session(self, lane, system, key, player=None, resume=None, handoff=None, worker=None):
        s = ApiFakeSession(self, lane, self.prefix(lane, system, handoff is not None), key, player=player,
                           resume=resume, handoff=handoff, worker=worker or f"{self.s.worker}-{key}")
        s.system = system
        self.live = [x for x in self.live if x.alive] + [s]
        self.made.append(s)
        return s

    async def one_shot(self, lane, system, prompt, key):
        self.one_shots.append((lane, key, prompt))
        await asyncio.sleep(self.one_shot_delay)
        text, _ = await super().one_shot(lane, system, prompt, key)
        return text, 0.001
