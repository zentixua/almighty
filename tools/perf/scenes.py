"""The fixed scenes of tools/perf (README.md): each prepares, then keeps one steady load going while perf.py records.

A scene is `prepare(p)` and `load(p, until)`; `p` is perf.py's Rig: the measurer's bridge calls (`p.rpc`), an agent's
tool calls over /mcp with their time (`p.tool`), the simulated players (`p.bots`). What a scene leaves behind, perf.py clears."""
import json
import random
import time
from concurrent.futures import ThreadPoolExecutor

Y = -60                                             # the flat world's surface
PLAYERS = [f"lt_{k:02d}" for k in range(1, 21)]
OWN = [f"perf_{k:02d}" for k in range(1, 31)]


def every(seconds, until, act):
    """Runs `act(k)` at a fixed pace until `until`, always the whole time: an act that takes longer than its turn delays the next."""
    k, due = 0, time.time()
    while due < until:
        time.sleep(max(0, due - time.time()))
        act(k)
        k += 1
        due = max(due + seconds, time.time())
    time.sleep(max(0, until - time.time()))


def together(*acts):
    """Side by side; what one throws ends the run."""
    with ThreadPoolExecutor(len(acts)) as pool:
        for f in [pool.submit(a) for a in acts]:
            f.result()


def sleep(p, until):
    time.sleep(max(0, until - time.time()))


# ---- players --------------------------------------------------------------------------------------------------------

def walk_prepare(p):
    p.players(PLAYERS)
    p.bots.walk(PLAYERS)


# What a game's rules do, by the audit of a real one: most are scripts on ticks and on events of the game, some only
# compare fields and run a command.
RULES = [
    {"on": "tick:1", "then": [{"script": "for (q in server.playerList.players) { if (q.y < -70) q.teleportTo(q.x, -60d, q.z) }"}]},
    {"on": "tick:5", "then": [{"script": "def n = 0; for (q in server.playerList.players) { if (q.isSprinting()) n++ }; state.n = n"}]},
    {"on": "tick:20", "then": [{"script": "def s = state.s ?: 0; state.s = s + 1; server.playerList.players.each { q -> q.tags.contains('red') }"}]},
    {"on": "tick:20", "then": [{"command": "execute as @a[tag=red] run effect give @s minecraft:glowing 2"}]},
    {"on": "tick:10", "then": [{"command": "execute as @a at @s if block ~ ~-1 ~ minecraft:gold_block run tag @s add red"}]},
    {"on": "LivingIncomingDamageEvent", "then": [{"script": "if (event.entity.tags.contains('safe')) event.setCanceled(true)"}]},
    {"on": "LivingDeathEvent", "then": [{"script": "if (event.entity.tags.contains('arena')) gm.emit([dead: event.entity.name.string])"}]},
    {"on": "EntityJoinLevelEvent", "then": [{"script": "if (event.entity.tags.contains('nospawn')) event.setCanceled(true)"}]},
    {"on": "chat", "when": {"text": {"contains": "ready"}}, "then": [{"command": "scoreboard players add ready perf 1"}]},
    {"on": "clock:every 5s", "then": [{"command": "scoreboard players add clock perf 1"}]},
]
SCRIPTS = [
    "while (true) { def s = gm.call('status', [player: 'lt_01']); gm.sleep(500) }",
    "int n = 0; while (true) { gm.command(\"scoreboard players set loop perf ${n++}\"); gm.sleep(250) }",
    "while (true) { gm.sync { server -> server.playerList.players.count { it.y > 0 } }; gm.sleep(200) }",
]


def game_prepare(p):
    walk_prepare(p)
    p.rpc.call("command", {"commands": ["scoreboard objectives add perf dummy"]})
    for i, r in enumerate(RULES):
        p.tool("rule", dict(r, action="add", name=f"perf-{i}"))
    for s in SCRIPTS:
        p.tool("script", {"code": s, "wait": 0, "timeout_s": 600})


def game_load(p, until):
    """20 people talk (a line each 10 s, a tenth of them says "ready") while an agent follows the streams."""
    def follow():
        after = p.tool("events", {"streams": ["chat", "game/*"], "limit": 1})["next"]
        while time.time() < until:
            after = p.tool("events", {"streams": ["chat", "game/*"], "after": after, "wait": min(5, max(1, int(until - time.time())))}, timed=False)["next"]
    together(follow, lambda: every(0.5, until, lambda k: p.bots.chat(
        PLAYERS[k % 20], "ready" if k % 10 == 0 else f"line {k} of the evening")))


# ---- the game master's own bots -------------------------------------------------------------------------------------

def bots_prepare(p, names=OWN, south=0):
    """30 bots among 120 mobs, as in the game of 29.12.2026: ten walk and dig, ten stand, ten fight with a sword in hand; of 10
    all walk and dig. `south`: ground of its own, since a scene leaves its holes and walls."""
    p.rpc.call("area.prepare", {"from": [-32, south + 368], "to": [272, south + 448], "ttl_seconds": 3600, "wait": 50})
    for i, n in enumerate(names):
        x = i % 10 * 24
        pos = {0: [x, Y, south + 400], 1: [x + 8, Y, 392], 2: [x + 16, Y, 392]}[i // 10]
        p.tool("bot", {"action": "spawn", "name": n, "pos": pos, "gamemode": "survival"})
        if i < 10:       # laps round a wall, so that every walk needs a way found, then a hole at the corner reached
            p.tool("build", {"ops": [{"op": "fill", "from": [x + 4, Y, south + 402], "to": [x + 5, Y + 3, south + 414], "block": "stone_bricks"}]})
            steps = []
            for lap in range(28):
                steps += [{"walk_to": [x + dx, south + z], "sprint": lap % 2 == 0} for dx, z in ((12, 408), (12, 416), (0, 416), (0, 404))]
                steps += [{"look": [90, 80]}, {"hold": "attack", "ticks": 30}, {"wait": 31}]
        elif i >= 20:    # strikes and steps to and fro, for two minutes
            steps = [{"slot": 0}] + [s for k in range(60) for s in (
                {"look": [k * 90 % 360, 0]}, {"hold": "forward", "ticks": 10}, {"click": "attack"}, {"wait": 40})]
        else:
            continue
        p.rpc.call("command", {"commands": [f"item replace entity {n} weapon.mainhand with minecraft:{'diamond_shovel' if i < 10 else 'diamond_sword'}",
                                            f"item replace entity {n} armor.chest with minecraft:iron_chestplate"]})
        p.tool("bot", {"action": "act", "name": n, "actions": steps, "wait": 0})
    for row in range(3):
        p.rpc.call("command", {"commands": [f"summon minecraft:{('cow', 'sheep', 'chicken')[k % 3]} {k * 6} {Y} {south + 386 + row * 12}" for k in range(40)]})


# ---- an agent's calls -----------------------------------------------------------------------------------------------

# What game masters called in the real game of 29.12.2026 (their transcripts: 3,970 calls), rounded to a burst of 50.
MIX = [
    (14, "file", lambda r, k: {"action": "write", "path": f"notes/perf-{k % 8}.md", "text": f"# Note {k}\n" + "What the players agreed on, and where.\n" * 9}),
    (3, "file", lambda r, k: {"action": "read", "path": f"notes/perf-{k % 8}.md"}),
    (1, "file", lambda r, k: {"action": "list", "path": "notes/"}),
    (1, "file", lambda r, k: {"action": "search", "query": "agreed"}),
    (8, "say", lambda r, k: {"deliveries": [{"to": "to/" + r.choice(PLAYERS), "text": f"<green>Wave {k}</green> comes from the north, hold the gate."}]}),
    (3, "events", lambda r, k: {"streams": ["chat", "game/*"], "limit": 50}),
    (2, "view", lambda r, k: {"kind": "blocks", "from": [k % 200, Y - 2, 0], "to": [k % 200 + 15, Y + 3, 15]}),
    (1, "view", lambda r, k: {"kind": "map", "center": [r.randrange(300), 0], "size": 64}),
    (1, "view", lambda r, k: {"kind": "eye", "eye": [r.randrange(200), Y + 40, 0], "yaw": 0, "pitch": 30}),
    (2, "script", lambda r, k: {"code": "def n = 0; (1..50).each { n += it }; gm.call('status', [player: 'lt_01']); n", "wait": 10}),
    (3, "rule", lambda r, k: {"action": "list", "detail": True}),
    (2, "job", lambda r, k: {}),
    (2, "status", lambda r, k: {"player": r.choice(PLAYERS)}),
    (1, "status", lambda r, k: {}),
    (2, "scope", lambda r, k: {"action": "list"}),
    (2, "command", lambda r, k: {"commands": [f"effect give {r.choice(PLAYERS)} minecraft:speed 5", "time query daytime", "scoreboard players add calls perf 1"]}),
    (1, "bot", lambda r, k: {"action": "list"}),
    (1, "entities", lambda r, k: {"center": [r.randrange(300), Y, 0], "radius": 48}),
]


def calls_prepare(p):
    p.players(PLAYERS)
    p.rpc.call("command", {"commands": ["scoreboard objectives add perf dummy"]})
    for i, r in enumerate(RULES[-4:]):
        p.tool("rule", dict(r, action="add", name=f"perf-{i}"))
    for k in range(8):
        p.tool("file", {"action": "write", "path": f"notes/perf-{k}.md", "text": "# Note\n"})


def calls_load(p, until):
    """Four agents, together 16 calls a second (an agent may make 20), in one seeded order."""
    deck = [(n, make) for count, n, make in MIX for _ in range(count)]

    def agent(seed):
        r = random.Random(seed)
        mine = deck[:]
        r.shuffle(mine)

        def one(k):
            name, make = mine[k % len(mine)]
            args = make(r, k * 4 + seed)
            p.tool(name, args, label=f"{name} {args.get('action') or args.get('kind') or ''}".strip())
        every(0.25, until, one)
    together(*(lambda s=s: agent(s) for s in range(4)))


# ---- a big build ----------------------------------------------------------------------------------------------------

def build_load(p, until):
    """64 x 32 x 64 = 131,072 blocks of three kinds, then its undo, every 12 s."""
    x, z = 800, 800

    def one(k):
        t = time.time()
        r = p.tool("build", {"ops": [
            {"op": "fill", "from": [x, Y, z], "to": [x + 63, Y + 9, z + 63], "block": "stone"},
            {"op": "fill", "from": [x, Y + 10, z], "to": [x + 63, Y + 20, z + 63], "block": "oak_planks"},
            {"op": "fill", "from": [x, Y + 21, z], "to": [x + 63, Y + 31, z + 63], "block": "glass"}], "wait": 0}, label="build: answer")
        done = p.job(r["id"])
        p.note("build 131,072 blocks: done", time.time() - t)
        t = time.time()
        p.job(p.tool("build", {"undo_change": done["change"], "wait": 0}, label="undo: answer")["jobs"][0])
        p.note("undo 131,072 blocks: done", time.time() - t)
    every(12, until, one)


SCENES = {
    "idle": (lambda p: None, sleep),
    "walk": (walk_prepare, sleep),
    "game": (game_prepare, game_load),
    "bots10": (lambda p: bots_prepare(p, OWN[:10], south=160), sleep),
    "bots": (bots_prepare, sleep),
    "calls": (calls_prepare, calls_load),
    "build": (lambda p: None, build_load),
}
