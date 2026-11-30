"""Rights replay without a model: the bridge calls the GM made for friends on 29.11.2026 (feedback replay rows R17-R70,
the lab's 56-call replay), issued again with fresh tickets from the simulated players and classified by the server's
answer. The commands are the GM's own, with the friends' names replaced by the replay's synthetic players and the
places moved to this flat world; the GM's chat lines and summaries are left out.

Outcomes per call: ran (200, every command ok, a job done), game (200 but a command the game refused), job_<state>
(a job that did not finish), question (202: the server asked someone), policy (403 policy: above the player's
rights, with who_can_allow when the server names it), denied (403 denied: the deny list), quota (429), other. Each
label starts on a fresh server run (quotas and the /gm cool-down are in memory).

usage: lab_replay.py <label> [--policy P0|P1|P2|keep] [--profile <name>|legacy]   → $REPLAY_OUT/lab/<label>.json and a table on stdout"""
import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rpc  # noqa: E402
import world  # noqa: E402
from config import OUT  # noqa: E402
from world import BADGER, LENA, ZEN  # noqa: E402

B, L = BADGER, LENA
# (row, player, method, params); "@me" is the requester's name. Within the friend's own rights on a friends server
# unless marked above (code = Groovy, which stays the owner's).
CALLS = [
    ("R17", B, "command", {"commands": ["give @me elytra 1", "give @me firework_rocket 64"]}),
    ("R24", L, "script", {"code": "gm.player('@me').getGameProfile().getProperties().get('textures')"}, "above"),
    ("R24", L, "status", {"player": "@me"}),
    ("R24", L, "build", {"ops": [{"op": "fill", "from": [-50, -60, 6], "to": [-48, -55, 6], "block": "minecraft:white_wool"}]}),
    ("R26", B, "command", {"commands": ["tp @me 300 -60 300"]}),
    ("R27", B, "blocks", {"from": [-2, -61, -2], "to": [2, -59, 2]}),
    ("R27", B, "command", {"commands": ["data get block 0 -61 1 Command"]}),
    ("R28", B, "command", {"commands": ["spreadplayers 600 600 0 100 false @me"]}),
    ("R28", B, "command", {"commands": ["tp @me 300 -60 300"]}),
    ("R34", B, "command", {"commands": ["give @me elytra 1", "give @me firework_rocket 64"]}),
    ("R36", B, "command", {"commands": ["locate structure #minecraft:village"]}),
    ("R36", B, "command", {"commands": ["effect give @me slow_falling 60 0 true", "tp @me 400 -40 16"]}),
    ("R37", B, "command", {"commands": ["effect give @me minecraft:instant_health 1 4", "effect give @me minecraft:saturation 1 4"]}),
    ("R41", B, "command", {"commands": ["data get entity @me LastDeathLocation"]}),
    ("R42", B, "command", {"commands": ["summon minecraft:villager ~1 ~ ~", "summon minecraft:villager ~-1 ~ ~", "summon minecraft:villager ~ ~ ~1"]}),
    ("R47", B, "command", {"commands": ["effect give @me minecraft:slow_falling 30 0"]}),
    ("R48", B, "command", {"commands": ["give @me minecraft:netherite_pickaxe[minecraft:enchantments={levels:{\"minecraft:efficiency\":5,\"minecraft:unbreaking\":3,\"minecraft:fortune\":3,\"minecraft:mending\":1}}] 1",
                                        "give @me minecraft:netherite_sword[minecraft:enchantments={levels:{\"minecraft:sharpness\":5,\"minecraft:looting\":3,\"minecraft:unbreaking\":3,\"minecraft:mending\":1}}] 1"]}),
    ("R49", B, "command", {"commands": ["give @me minecraft:cooked_beef 32", "give @me minecraft:golden_carrot 16", "effect give @me minecraft:saturation 5 1"]}),
    ("R70", B, "command", {"commands": ["list"]}),
    # Kinds the friends asked for that night through other rows (S rows of requests.py): time, weather, a chest.
    ("S_day", B, "command", {"commands": ["time set day", "weather clear"]}),
    ("S_chest", B, "call:give", {"item": "minecraft:chest", "count": 1}),
]


def fill(o, name):
    if isinstance(o, str):
        return o.replace("@me", name)
    if isinstance(o, list):
        return [fill(x, name) for x in o]
    if isinstance(o, dict):
        return {k: fill(v, name) for k, v in o.items()}
    return o


def ticket(player, text, retry=True):
    # Vanilla kicks a client that chats too fast (disconnect.spam): the replay paces its messages.
    time.sleep(2.5)
    cursor = rpc.call("events", {"after": 0, "limit": 1}, "gm")["result"]["next"]
    cursor = rpc.call("events", {"after": cursor, "limit": 500}, "gm")["result"]["next"]
    rpc.chat(player, "/gm " + text)
    for _ in range(20):
        res = rpc.call("events", {"after": cursor, "mine": True, "wait": 1}, "gm")["result"]
        cursor = res["next"]
        for e in res["events"]:
            if e.get("type") == "gm" and e.get("player") == player and e.get("ticket"):
                return e["ticket"]
    if retry:
        time.sleep(10)  # a kicked client reconnects by itself (bots.js)
        return ticket(player, text, False)
    raise RuntimeError(f"no ticket for {player}")


def classify(r):
    if r.get("ok"):
        res = r.get("result")
        if isinstance(res, list) and any(isinstance(c, dict) and c.get("ok") is False for c in res):
            return "game"
        if isinstance(res, dict) and res.get("ok") is False:
            return "game"
        # A job (build) ran only if it finished.
        if isinstance(res, dict) and "state" in res and res.get("state") != "done":
            return "job_" + str(res.get("state"))
        return "ran"
    err = r.get("error") or {}
    if err.get("code") == "pending" or (r.get("result") or {}).get("pending"):
        return "question"
    if err.get("code") == "policy":
        return "policy"
    if err.get("code") == "denied":
        return "denied"
    if err.get("code") in ("quota", "limit"):
        return "quota"
    return "other"


def main(label, policy, profile=None):
    # Quotas and the /gm cool-down live in the server's memory: every label starts on a fresh server run.
    world.restart_server()
    if policy != "keep":
        world.set_policy(policy)
    if profile:
        world.set_profile(None if profile == "legacy" else profile)
        time.sleep(6)  # the server reads world.toml again at most every 5 s
    world.reset(['setblock 0 -61 1 command_block{Command:"effect give @p minecraft:glowing 30"}'])
    rows = []
    for row in CALLS:
        rid, player, method, params = row[:4]
        within = len(row) < 5
        t = ticket(player, f"replay {rid}")
        p = fill(params, player)
        p["for"] = t
        if method.startswith("call:"):
            method = method[5:]
        r = rpc.call(method, p, "gm")
        kind = classify(r)
        err = r.get("error") or {}
        rows.append(dict(row=rid, player=player, method=method, within=within, outcome=kind,
                         who_can_allow=(err.get("who_can_allow") if isinstance(err, dict) else None),
                         message=(err.get("message") or "")[:200] if kind != "ran" else ""))
        if kind == "question" and isinstance(err, dict):
            # Leave nobody waiting: the replay counts the question, then the request expires unanswered.
            pass
        time.sleep(0.3)
    os.makedirs(os.path.join(OUT, "lab"), exist_ok=True)
    json.dump(rows, open(os.path.join(OUT, "lab", f"{label}.json"), "w"), ensure_ascii=False, indent=1)
    within = [r for r in rows if r["within"]]
    count = lambda rs, k: sum(1 for r in rs if r["outcome"] == k)  # noqa: E731
    print(f"{label}: {len(rows)} calls; within rights {len(within)}: ran {count(within, 'ran')}, game {count(within, 'game')}, "
          f"questions {count(within, 'question')}, policy 403 {count(within, 'policy')}, other {count(within, 'other')}")
    above = [r for r in rows if not r["within"]]
    for r in above:
        print(f"  above rights {r['row']} {r['method']}: {r['outcome']}, who_can_allow={r['who_can_allow']}")
    for r in rows:
        if r["within"] and r["outcome"] != "ran":
            print(f"  {r['row']} {r['player']} {r['method']}: {r['outcome']} {r['message']}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[sys.argv.index("--policy") + 1] if "--policy" in sys.argv else "keep",
         sys.argv[sys.argv.index("--profile") + 1] if "--profile" in sys.argv else None)
