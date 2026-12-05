"""The runner against a real server, without a model (not part of the unit tests; X7's load test runs the models).

Stub sessions make the bridge calls a model would make (say, notes share, handoff) and record what they were given;
real players (any client, e.g. mineflayer bots) send the /gm lines below while this runs. Checks: the dispatcher's
take, leases with heartbeats, done; an agreement shared during Kostya's turn reaching Lena's next request; the reply
language; the handoff to the master lane and the master's answer; the consolidator's backlog → consolidate.

  python3 mcp/gm/runner/tests/live_check.py --url http://127.0.0.1:25690 --token-file <server>/config/almighty/token
  (meanwhile: Kostya_x6 "/gm Lena_x6 can use my furnace", "/gm build me a big castle";
              Lena_x6 "/gm можно мне взять печку Kostya_x6?")
"""
import argparse
import asyncio
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import config  # noqa: E402
from bridge import Bridge  # noqa: E402
from budget import Budget  # noqa: E402
from consolidator import Consolidator  # noqa: E402
from runtime import Runner  # noqa: E402
from sessions import Starts, TurnResult  # noqa: E402


class StubSession:
    def __init__(self, f, lane, key, player, resume, handoff):
        self.f, self.lane, self.key, self.player, self.handoff = f, lane, key, player, handoff
        self.session_id, self.alive, self.context_tokens = resume or f"stub-{key}", False, 0

    async def start(self):
        self.alive = True

    async def turn(self, text, timeout, lease=None):
        self.f.texts.append((self.lane, self.player, text))
        if self.lane == "master":
            lease = text.split("(lease ", 1)[1].split(";", 1)[0]
            await self.f.bridge.call("say", {"deliveries": [{"to": "to/" + self.player, "text": "The castle is up."}], "lease": lease})
            return TurnResult(said=True)
        d = json.loads(text.split("\n", 2)[1])
        words = " ".join(m["text"] for m in d["messages"]).lower()
        if "furnace" in words:
            await self.f.bridge.call("memory.share", {"text": "Lena_x6 may use Kostya_x6's furnace", "players": ["Lena_x6"],
                                                      "lease": d["lease"]})
        if "castle" in words:
            await self.f.bridge.call("say", {"deliveries": [{"to": "to/" + d["player"], "text": "On its way!"}], "lease": d["lease"]})
            await self.handoff("a stone castle 30x30 next to Kostya_x6")
            return TurnResult(said=True, handed_off=True)
        await self.f.bridge.call("say", {"deliveries": [{"to": "to/" + d["player"], "text": "Sure: noted."}], "lease": d["lease"]})
        return TurnResult(said=True)

    def kill(self):
        self.alive = False

    async def close(self):
        self.alive = False


class StubFactory:
    def __init__(self, bridge):
        self.bridge, self.texts, self.one_shots = bridge, [], []
        self.starts = Starts(4)

    def session(self, lane, system, key, player=None, resume=None, handoff=None, worker=None):
        return StubSession(self, lane, key, player, resume, handoff)

    async def one_shot(self, lane, system, prompt, key):
        self.one_shots.append(prompt)
        return json.dumps({"observations": ["talked to the GM in the live check"], "agreements": [], "drop": []}), 0.0


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="http://127.0.0.1:25650")
    ap.add_argument("--token-file", required=True)
    ap.add_argument("--seconds", type=int, default=50)
    a = ap.parse_args()
    s = config.Settings(url=a.url, token_file=a.token_file, idle_suspend=5)
    bridge = Bridge(s.rpc, config.token(s, env={}), "live-check")
    factory = StubFactory(bridge)
    budget = Budget(0)
    cons = Consolidator(s, bridge, factory, budget)
    runner = Runner(s, bridge, factory, budget, cons, "CHARACTER\n")
    import runtime
    runtime.HEARTBEAT = 5.0
    tasks = [asyncio.create_task(t) for t in (runner.dispatch(), runner.heartbeats(), runner.reap())]
    await asyncio.sleep(a.seconds)
    runner.stopping = True
    tasks[0].cancel()
    await runner.stop()
    await cons.drain(30)
    for t in tasks:
        t.cancel()
    status = await bridge.call("status")
    kostya = await bridge.call("memory.backlog", {"player": "Kostya_x6"})
    lena_turns = [t for lane, p, t in factory.texts if lane == "front" and p == "Lena_x6"]
    checks = {
        "every request closed": status["requests"]["queued"] == 0 and status["requests"]["leased"] == 0,
        "requests taken": status["requests"]["taken"],
        "Lena's request carries Kostya's agreement": bool(lena_turns) and "may use Kostya_x6's furnace" in lena_turns[0],
        "Lena's reply language": bool(lena_turns) and "writes in Russian" in lena_turns[0],
        "the master did the castle": any(lane == "master" and "stone castle" in t for lane, p, t in factory.texts),
        "consolidated (no backlog left)": not kostya["lines"] and any("live check" in o for o in kostya["observations"]),
        "runner": runner.describe(),
    }
    print(json.dumps(checks, ensure_ascii=False, indent=1))
    await bridge.close()
    return 0 if all(v for k, v in checks.items() if k != "runner") else 1


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
