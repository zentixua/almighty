"""The consolidator (the study's single writer, E″): off the reply path, a cheap model turns a player's new transcript
lines into dated observations and scoped agreements, written through the mod (`memory.backlog` → model →
`memory.consolidate`). At most `consolidators` at once, plus a lane of `urgent_consolidators` for lines that may carry
an agreement for someone else (the study's P08: a permission waited 87 s behind routine ones); one per player at a
time, and a player marked again while one runs gets another pass after it."""
import asyncio
import contextlib
import re
import time

import prompts
from bridge import BridgeError

# A message that may bind someone else: a rule, permission, promise, announcement, relay, or a nickname others use
# (the study's AGREE_RE; plain stems, as the mod's Privacy: a known exception to "parse, do not pattern-match", natural
# language). It only hurries a consolidation; what may be shared is the prompt's rule and the mod's check (E4).
AGREE = re.compile(r"нельз|не надо|не взрыв|разреш|можно|правил|договор|обещ|анонс|объяв|передай|скажи (ему|ей)|"
                   r"зови(те)? меня|называй|все зовут|запрет|только (мне|я)|дозвол|не можна|скажи йому|передай|"
                   r"allow|rule|promise|announce|tell (him|her|them)|call me|may use|can use", re.I)
EVERY = 8   # transcript lines between consolidations while a conversation runs


# Seconds one consolidation's model call may take (it holds a process slot meanwhile).
ONE_SHOT_TIMEOUT = 300


def urgent(text, others):
    t = (text or "").lower()
    return bool(AGREE.search(t)) or any(len(n) >= 3 and n.lower() in t for n in others)


class Consolidator:
    def __init__(self, settings, bridge, factory, budget, log=print):
        self.bridge, self.factory, self.budget, self.log = bridge, factory, budget, log
        self.normal = asyncio.Semaphore(settings.consolidators)
        self.fast = asyncio.Semaphore(settings.urgent_consolidators)
        self.tasks, self.dirty, self.lines = {}, set(), {}
        self.running = self.peak = 0
        self.pressure = lambda: False   # the runner sets its own (Runner.pressure)
        # A process slot inside the runner's max_live (Runner.process; E0.14): a one-shot is a process too.
        self.slot = lambda urgent=False: contextlib.nullcontext()
        self.yielded = 0
        self.urgent = set()

    def counted(self, player, n, text="", others=()):
        """After a turn: `n` transcript lines more; consolidates every EVERY lines, at once when urgent."""
        self.lines[player] = self.lines.get(player, 0) + n
        hurry = urgent(text, others)
        if hurry or self.lines[player] >= EVERY:
            self.soon(player, hurry)

    def soon(self, player, hurry=False):
        self.dirty.add(player)
        if hurry:
            self.urgent.add(player)   # a pass already yielding for this player stops yielding (review of X7)
        t = self.tasks.get(player)
        if not t or t.done():
            self.tasks[player] = asyncio.create_task(self._run(player, hurry))

    async def _run(self, player, hurry):
        if not hurry:
            await self.yield_to_replies(player)
        async with (self.fast if hurry else self.normal):
            self.running += 1
            self.peak = max(self.peak, self.running)
            try:
                while player in self.dirty:
                    self.dirty.discard(player)
                    self.lines[player] = 0
                    if self.budget.reached():
                        return   # a consolidation is a model call too; the backlog stays in the mod for later
                    if not hurry:
                        await self.yield_to_replies(player)
                    now_urgent = hurry or player in self.urgent
                    self.urgent.discard(player)
                    try:
                        await self.once(player, now_urgent)
                    except Exception as e:   # never fatal: the lines stay in the mod's backlog for the next pass
                        self.log(f"consolidation of {player} failed: {type(e).__name__}: {e}")
            finally:
                self.running -= 1

    async def yield_to_replies(self, player):
        """Routine consolidation waits while players' turns wait for a slot (the runner's `pressure`); one that may bind
        someone else (the urgent lane, or a pass whose player since said such a line) never waits. Its lines stay in
        the mod's backlog meanwhile: nothing is lost."""
        while self.pressure() and player not in self.urgent:
            self.yielded += 1
            await asyncio.sleep(2)

    async def once(self, player, hurry=False):
        backlog = await self.bridge.call("memory.backlog", {"player": player})
        if not backlog.get("lines"):
            return
        t0 = time.time()
        # Inside the runner's one process bound: a routine pass waits for a slot like any process; an urgent one goes
        # first (its own semaphore still reserves it a place among the consolidations).
        async with self.slot(urgent=hurry):
            # Bounded: a hung one-shot would hold a max_live slot for good.
            out, cost = await asyncio.wait_for(self.factory.one_shot(
                "consolidator", prompts.CONSOLIDATOR_SYSTEM, prompts.consolidator_prompt(backlog),
                "cons-" + re.sub(r"[^A-Za-z0-9_]", "_", player)), ONE_SHOT_TIMEOUT)
        self.budget.add(cost, lane="consolidator", player=player, turn_s=round(time.time() - t0, 3),
                        lines=len(backlog.get("lines") or []))
        got = prompts.parse_consolidation(out)
        if got is None:
            raise ValueError("the model wrote no JSON object")
        params = dict(got, player=player, upto=backlog.get("upto", 0))
        for attempt in range(3):
            try:
                await self.bridge.call("memory.consolidate", params)
                return
            except BridgeError as e:
                if e.code != "busy" or attempt == 2:
                    raise
                await asyncio.sleep(2)

    async def start_backlog(self):
        """At start: every player the mod holds unconsolidated lines for (a restart or a kill lost nothing)."""
        try:
            r = await self.bridge.call("memory.backlog", {})
        except Exception as e:
            self.log(f"backlog not read: {e}")
            return
        for p in r.get("players") or []:
            self.soon(p["player"])

    async def drain(self, timeout=120):
        tasks = [t for t in self.tasks.values() if not t.done()]
        if tasks:
            await asyncio.wait(tasks, timeout=timeout)
