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

    async def turn(self, text, timeout, lease=None):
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

    async def clear(self):
        self.cleared = getattr(self, "cleared", 0) + 1
        self.session_id = f"{self.session_id}-c{self.cleared}"
        self.context_tokens = 0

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
