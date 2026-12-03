#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.11"
# dependencies = ["httpx>=0.27"]
# ///
"""The shipped runner (mcp/gm/runner/runner.py, unchanged) with stub model sessions: the rig's own check, no model.

  uv run tools/loadtest/stub.py --config runner.toml --truth truth.jsonl

Every stub session behaves like a model that answers right, after known delays: a new process takes START_S, a resumed
one RESUME_S, each turn TURN_S. It makes the bridge calls a model would make, with the request's lease: `say` (the
greeting, the question's answer, the facts back), `command` for night vision, and `handoff` for a build, whose master
builds a 5x5 floor beside the player. Each `say` is written to --truth with the time it was made, so the load test's
analysis can be checked against what the stub actually did (first reply, done, lost). Costs are made up
(COST per turn) so the owner's budget cap trips with stubs too.

--kill-every N (G41) kills every Nth front turn that is not a build mid-request, as a worker that crashed would: from
then on nothing of the runner's reaches the server for that lease (heartbeats, seen, done, handoff), so the lease runs
out and the request goes back to the queue, where the runner takes it again under a new lease and another turn answers
what is still unanswered. Kills alternate between before the turn's say (the next holder must answer) and after it (the
next holder must not answer again). KILL_HOLD_S later the killed turn tries its say once more with its dead lease, as a
late worker would; the server must refuse it. --truth records each say with its lease and the messages it answered,
each kill, and each late try, so analyze.py counts duplicate answers (the gate: zero)."""
import argparse
import asyncio
import json
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "..", "mcp", "gm", "runner"))

import runner  # noqa: E402
import scenario  # noqa: E402
from bridge import Bridge, BridgeError  # noqa: E402
from sessions import Starts, TurnResult  # noqa: E402

START_S, RESUME_S, TURN_S, MASTER_S, COST = 1.0, 0.3, 2.0, 4.0, 0.002
# A killed turn hangs past the mod's lease (60 s, Requests.LEASE_MS) and the runner's heartbeat (20 s) before it tries
# its late say.
KILL_HOLD_S = 75.0
TRUTH = None
KILL_EVERY = 0
# Leases of killed turns: the runner's calls about them never reach the server (the worker is gone).
KILLED = set()
LEASE_CALLS = ("requests.heartbeat", "requests.done", "requests.handoff")


def truth(**rec):
    if TRUTH:
        with open(TRUTH, "a") as f:
            f.write(json.dumps(dict(rec, t=round(time.time(), 3)), ensure_ascii=False) + "\n")


def cut_off(call):
    """Bridge.call as a crashed worker's: a killed lease's heartbeats, seen, done and handoff are lost on the way."""
    async def guarded(self, method, params=None, timeout=70.0):
        if method in LEASE_CALLS and (params or {}).get("lease") in KILLED:
            raise ConnectionError("stub: this worker was killed")
        return await call(self, method, params, timeout)
    return guarded


def request_json(text):
    """The request in a front turn's text: the JSON line after "New message from the game". A new session's text starts
    with the mod's guide and the GM's role (E7.2, E7.4), so it is not the second line."""
    lines = text.split("\n")
    for k, line in enumerate(lines[:-1]):
        if line.startswith("New message from the game"):
            return json.loads(lines[k + 1])
    raise ValueError("no request in the turn's text")


def msgs(d):
    """The messages a front turn answers, by their time (the mod's, per player): what a duplicate is counted on."""
    return [m.get("time") for m in d.get("messages") or []]


def should_kill(n, every):
    """Whether front turn number n (from 1) is killed, and where: 'before' or 'after' its say (alternating)."""
    if every <= 0 or n % every:
        return None
    return "after" if (n // every) % 2 else "before"


def reply_for(text, remembered):
    t = text.lower()
    for q, answers in scenario.QUESTIONS:
        if q.lower() in t:
            word = answers[0].replace(r"\b", "").replace("s?", "")
            return f"That one is {word}.", None
    if "night vision" in t:
        return "There you go: night vision for ten minutes.", "night_vision"
    if "memory check" in t:
        return "You told me: " + ", ".join(remembered) + ".", None
    return "Nice to meet you!", None


class StubSession:
    def __init__(self, f, lane, key, player, resume, handoff):
        self.f, self.lane, self.key, self.player, self.handoff = f, lane, key, player, handoff
        self.session_id, self.resumed = resume or f"stub-{key}-{time.time():.0f}", bool(resume)
        self.alive, self.context_tokens = False, 0

    async def start(self):
        t0 = time.time()
        async with self.f.starts:
            t1 = time.time()
            await asyncio.sleep(RESUME_S if self.resumed else START_S)
        self.slot_s, self.spawn_s = round(t1 - t0, 3), round(time.time() - t1, 3)
        self.alive = True

    async def turn(self, text, timeout, lease=None):
        # The runner hands every turn its lease (G120: sessions.Session.turn binds it to the tool calls); the stub's
        # own calls carry the lease the request text names, the same one.
        t_query = time.time()
        await asyncio.sleep(TURN_S if self.lane == "front" else MASTER_S)
        res = await self._turn(text)
        if res.said:
            res.say_s, res.tool_say_s = round(time.time() - t_query, 3), 0.0
        return res

    async def _turn(self, text):
        if self.lane == "master":
            lease = text.split("(lease ", 1)[1].split(";", 1)[0]
            player = text.split("Task for player ", 1)[1].split(" ", 1)[0]
            await self.f.bridge.call("command", {"commands": [f"execute at {player} run fill ~2 ~ ~2 ~6 ~ ~6 cobblestone"],
                                                 "lease": lease})
            await self.f.bridge.call("say", {"text": "Your floor is done.", "to": [player], "lease": lease})
            truth(kind="say", lane="master", player=player, lease=lease)
            return TurnResult(said=True, cost=COST * 3)
        d = request_json(text)
        words = " ".join(m["text"] for m in d["messages"])
        mem = self.f.memory.setdefault(d["player"], [])
        pet = next((p for p in scenario.PETS if p in words), None)
        if pet:
            mem[:] = [pet, next(c for c in scenario.COLOURS if f"colour is {c}" in words),
                      next(t for t in scenario.TOWNS if t in words)]
        if any(b.lower() in words.lower() for b in scenario.BUILDS):
            await self.f.bridge.call("say", {"text": "On its way!", "to": [d["player"]], "lease": d["lease"]})
            truth(kind="say", lane="front", player=d["player"], handoff=True, lease=d["lease"], msgs=msgs(d))
            await self.handoff("a 5x5 cobblestone floor beside " + d["player"])
            return TurnResult(said=True, handed_off=True, cost=COST)
        if scenario.FOLLOWUP.lower() in words.lower():
            # E8.1's follow-up after a build: a second layer on the master's floor (2 to 6 blocks off the player)
            await self.f.bridge.call("command", {"commands": [f"execute at {d['player']} run fill ~2 ~1 ~2 ~6 ~1 ~6 cobblestone"],
                                                 "lease": d["lease"]})
            await self.f.bridge.call("say", {"text": "Taller now!", "to": [d["player"]], "lease": d["lease"]})
            truth(kind="say", lane="front", player=d["player"], resumed=self.resumed, lease=d["lease"], msgs=msgs(d))
            return TurnResult(said=True, cost=COST)
        text_out, effect = reply_for(words, mem)
        self.f.turns += 1
        kill = should_kill(self.f.turns, KILL_EVERY)
        if kill == "before":
            return await self.killed(d, text_out, kill)
        if effect:
            await self.f.bridge.call("command", {"commands": [f"effect give {d['player']} {effect} 600"], "lease": d["lease"]})
        await self.f.bridge.call("say", {"text": text_out, "to": [d["player"]], "lease": d["lease"]})
        truth(kind="say", lane="front", player=d["player"], resumed=self.resumed, lease=d["lease"], msgs=msgs(d))
        if kill == "after":
            return await self.killed(d, text_out, kill)
        return TurnResult(said=True, cost=COST)

    async def killed(self, d, text_out, where):
        """The worker dies here: its lease is cut off from the server, and after KILL_HOLD_S its say comes late."""
        KILLED.add(d["lease"])
        truth(kind="kill", player=d["player"], lease=d["lease"], at=where, msgs=msgs(d))
        await asyncio.sleep(KILL_HOLD_S)
        try:
            await self.f.bridge.call("say", {"text": text_out, "to": [d["player"]], "lease": d["lease"]})
            truth(kind="late", ok=True, player=d["player"], lease=d["lease"], msgs=msgs(d))
        except BridgeError as e:
            truth(kind="late", ok=False, status=e.status, code=e.code, player=d["player"], lease=d["lease"])
        # Said or not, this turn is over: the runner's done for the dead lease is lost like its heartbeats.
        return TurnResult(said=True, cost=COST)

    async def clear(self):
        await asyncio.sleep(0.1)   # stateless pool (E8.2): /clear took 0.03-0.16 s (spike Q4.1)

    def kill(self):
        self.alive = False

    async def close(self):
        self.alive = False


class StubFactory:
    """runner.Factory's interface: (settings, token, env, starts)."""

    def __init__(self, settings, token, env, starts):
        self.s, self.starts = settings, starts
        self.bridge = Bridge(settings.rpc, token, settings.worker + "-stub")
        self.memory = {}
        self.turns = 0   # front turns that may be killed (--kill-every), counted from 1

    def session(self, lane, system, key, player=None, resume=None, handoff=None, worker=None):
        return StubSession(self, lane, key, player, resume, handoff)

    async def one_shot(self, lane, system, prompt, key):
        await asyncio.sleep(1.0)
        return json.dumps({"observations": ["talked to the GM during a load test"], "agreements": [], "drop": []}), COST / 4


def main():
    global TRUTH, KILL_EVERY
    ap = argparse.ArgumentParser()
    ap.add_argument("--config", required=True)
    ap.add_argument("--truth", required=True)
    ap.add_argument("--kill-every", type=int, default=0, help="kill every Nth front turn mid-request (G41; 0: none)")
    a = ap.parse_args()
    TRUTH, KILL_EVERY = a.truth, a.kill_every
    Bridge.call = cut_off(Bridge.call)
    runner.Factory = StubFactory
    runner.config.model_env = lambda s, env=None: {}
    return asyncio.run(runner.main(["--config", a.config]))


if __name__ == "__main__":
    sys.exit(main())
