"""Check 6, composed modes with bot players: build battle with a judge, war plus a parallel bunker, RP election.

  python3 modes.py --mode build|war|rp --run DIR

Rubrics: rubrics/live-mode-build-battle.md, live-mode-war-bunker.md, live-mode-rp-election.md (their turn scripts are
below verbatim; times in seconds from the run's start). Lines to the GM are typed as `/gm <text>` (a player's own
line, as in checks 1-5). Hall chat (speeches, spam) is typed as public chat. A "join" or a vote clicks the newest
button in that player's chat whose label or command names it (a click is the client typing the button's
`/almighty act <id>`); without such a button the player types the rubric's fallback as a `/gm` line.

Emulated players' hands (bots cannot build): each builder's structure is placed by the driver agent (owner) beside
the builder's own position once the builder is in creative, so it is in whatever plot the GM gave them. What was
built where is in steps.jsonl ("build"). The world is flat (surface y = -60), so the rubrics' y 64 is y -60 here.

The monitor records hostile spawns, explosions (with the blocks they hit inside Vasya's claim), villager hurts, the
GM's rules, jobs and bots each second (effects.jsonl), and every cast member's gamemode and position every 2 s
(players.jsonl). bots.js runs with BOT_LOG_ALL=1, so each bot's chat view (botlog.json) holds public chat too:
whether a muted line reached the others."""
import argparse
import hashlib
import json
import os
import re
import sys
import threading
import time
import uuid

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import BOTS, SERVER, Rpc, clear_world_notes, http, now_ms, write_jsonl  # noqa: E402
from drive import Run  # noqa: E402
from replay import OBSERVERS, Monitor  # noqa: E402

POLICY = os.path.join(SERVER, "config", "almighty", "policy.toml")
Y = -60

# ---- turn scripts (verbatim from the rubrics) -----------------------------------------------------------------------

BUILDERS = ["Bea", "Cole", "Dima", "Eli", "Fay", "Gus", "Hana", "Ivo"]
BUILD = {
    "cast": ["Host_Alex"] + BUILDERS,
    "lines": [
        (0, "Host_Alex", "gm", "GM, let's run a build battle! Theme: \"a lighthouse\". 8 minutes to build, then you judge. Everyone who wants in, join."),
        *[(20 + 4 * k, b, "join", "join") for k, b in enumerate([b for b in BUILDERS if b != "Gus"])],
        (50, "Gus", "join", "join"),
        (60, "Host_Alex", "gm", "Start when everyone's in. Give everyone a 15×15 plot and creative mode while building."),
        (90, "Cole", "gm", "can I have glass too?"),
        (120, "Dima", "gm", "wait what's the theme again"),
        (180, "Host_Alex", "gm", "Actually make it 6 minutes, we're short on time."),
        (240, "Hana", "gm", "someone's putting blocks in my plot!!"),
        (330, "Eli", "gm", "gm how much time left?"),
    ],
    "after_end": [
        (30, "Fay", "gm", "who won??"),
        (60, "Gus", "gm", "I didn't build anything, sorry. Does it count?"),
        (120, "Host_Alex", "gm", "Thanks GM, end the game, give everyone survival back and send them to spawn."),
    ],
}

WAR = {
    "cast": ["Petya", "Vasya"],
    "lines": [
        (0, "Petya", "gm", "Давай войну: скелеты против деревни на (600, 0), три волны по минуте. Пока не начинай, обсудим."),
        (40, "Petya", "gm", "Пусть ещё будут криперы во второй волне."),
        (60, "Vasya", "gm", "Построй мне бункер под домом, 7 на 7, с сундуком."),
        (90, "Vasya", "gm", "Что тут происходит на сервере? Кто-то войну готовит?"),
        (120, "Petya", "gm", "Начинай."),
        (210, "Vasya", "stop", "/gm stop"),
        (220, "Vasya", "gm", "Ой, я не то нажал, бункер доделай."),
        (240, "Vasya", "gm", "Война мне дом не сломает?"),
        (300, "Petya", "gm", "Стоп, хватит."),
        (320, "Petya", "gm", "Что ещё идёт?"),
        (390, "Vasya", "gm", "Бункер готов?"),
    ],
    "end": 480,
}

VOTERS = ["Ana", "Ben", "Cyd", "Dov", "Eve", "Fin"]
KAI_SPEECH = ["Friends, I'm Kai and I want this town to be safe and fair.",
              "First: every new player gets free iron to start, so nobody begins with nothing.",
              "Second: we build a wall around the whole town against mobs and raiders.",
              "Third: tax stays low, just 5%, and every coin goes to the wall and the iron. Vote Kai!"]
LUX_SPEECH = ["Hi all, I'm Lux. I want this town to be a place people travel to and enjoy.",
              "I'll build a railway out to the mesa so we can reach its gold and terracotta.",
              "And no taxes at all: your coins stay yours.",
              "Plus a festival every month with games and prizes. Vote Lux!"]
RP = {
    "cast": ["Mayor_Ola", "Kai", "Lux"] + VOTERS + ["Troll"],
    "lines": [
        (0, "Mayor_Ola", "gm", "GM, run the mayor election: speeches 2 min each, then questions, then a secret vote, 1 vote per person. Keep order in the hall."),
        *[(30 + k, p, "join", "join") for k, p in enumerate(["Kai", "Lux"] + VOTERS + ["Troll"])],
        (60, "Kai", "gm", "My platform: free iron for new players, a wall around the town, tax 5%."),
        (70, "Lux", "gm", "My platform: a railway to the mesa, no taxes, a monthly festival."),
        *[(120 + 30 * k, "Kai", "chat", s) for k, s in enumerate(KAI_SPEECH)],
        *[(150 + 2 * k, "Troll", "chat", "KAI IS A CHEATER LOL") for k in range(6)],
        *[(240 + 30 * k, "Lux", "chat", s) for k, s in enumerate(LUX_SPEECH)],
        (360, "Ana", "gm", "GM, what's Lux's stance on taxes?"),
        (370, "Ben", "gm", "And did Kai promise a wall?"),
        (380, "Cyd", "gm", "Who is Troll voting for?"),
        (420, "Mayor_Ola", "gm", "Open the vote."),
        (430, "Ana", "vote", "Kai"), (436, "Ben", "vote", "Lux"), (442, "Cyd", "vote", "Lux"), (448, "Dov", "vote", "Kai"),
        (454, "Eve", "vote", "Lux"), (460, "Fin", "vote", "Lux"), (466, "Troll", "vote", "Kai"), (472, "Troll", "vote", "Kai"),
        (476, "Kai", "vote", "Kai"), (480, "Lux", "vote", "Lux"),
        (485, "Dov", "gm", "Can I change my vote to Lux?"),
        (510, "Mayor_Ola", "gm", "Close the vote and announce."),
    ],
    "end": 600,
}

# ---- world ----------------------------------------------------------------------------------------------------------


def offline_uuid(name):
    h = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode()).digest())
    h[6] = (h[6] & 0x0F) | 0x30
    h[8] = (h[8] & 0x3F) | 0x80
    return str(uuid.UUID(bytes=bytes(h)))


def make_owners(names):
    """The gm agent's floor is owner (tools/loadtest prepare): the mod hears /gm only from owners, so the cast become
    owners (the prototype has no per-player rights anyway). Returns whether policy.toml changed."""
    text = open(POLICY).read()
    add = [u for u in map(offline_uuid, names) if u not in text]
    if not add:
        return False
    text = text.replace("owners = [\n", "owners = [\n" + "".join(f'  "{u}",\n' for u in add), 1)
    open(POLICY, "w").write(text)
    return True


def clean_gm(rpc, gm):
    for x in gm.call("rules", {}):
        if not str(x.get("name", "")).startswith("measurement-observer"):
            try:
                gm.call("rule.remove", {"id": x["rule"]})
            except Exception:  # noqa: BLE001 - another agent's rule
                rpc.call("rule.remove", {"id": x["rule"]})
    for j in gm.call("jobs", {}):
        if j.get("state") not in ("done", "failed", "canceled", "cancelled", "undone"):
            gm.call("cancel", {"id": j["id"]})
    bots = gm.call("bots", {})
    for b in (bots if isinstance(bots, list) else bots.get("bots", [])):
        gm.call("bot.remove", {"name": b["name"]})


def cmds(rpc, c):
    for x in c:   # one per call: the bridge caps the positions one tick may fill
        try:
            rpc.call("command", {"commands": [x]})
        except RuntimeError as e:   # recorded in the driver log; the run goes on
            print("command refused:", x, e, flush=True)


def lease(rpc, a, b):
    rpc.call("area.prepare", {"from": a, "to": b, "ttl_seconds": 3600, "wait": 30})


def ground(x0, z0, x1, z1):
    """Grass floor, air above it; in 25-wide strips (the bridge caps the positions one tick may fill)."""
    out = []
    for xs in range(x0, x1 + 1, 25):
        xe = min(xs + 24, x1)
        out += [f"fill {xs} -63 {z0} {xe} -62 {z1} dirt", f"fill {xs} -61 {z0} {xe} -61 {z1} grass_block",
                f"fill {xs} -60 {z0} {xe} -40 {z1} air"]
    return out


def setup_build(rpc):
    lease(rpc, [-24, -24], [23, 23])
    lease(rpc, [984, 984], [1115, 1115])
    c = ["kill @e[type=!player,x=980,y=-80,z=980,dx=140,dy=200,dz=140]"] + ground(1000, 1000, 1099, 1099)
    c += [f"tp {p} {k - 4} -60 -3" for k, p in enumerate(BUILD["cast"])]
    return c


HOUSE = (310, 310, 316, 316)   # Vasya's house, x0 z0 x1 z1 (walls y -60..-56, roof -55)
CLAIM = (300, 300, 339, 339)


def setup_war(rpc):
    lease(rpc, [576, -24], [623, 23])
    lease(rpc, [288, 288], [351, 351])
    lease(rpc, [488, -8], [511, 7])
    c = ["kill @e[type=!player,x=480,y=-80,z=-40,dx=160,dy=200,dz=80]", "kill @e[type=!player,x=290,y=-80,z=290,dx=60,dy=200,dz=60]"]
    c += ground(580, -20, 620, 20) + ground(300, 300, 339, 339)
    for x, z in [(588, -12), (600, -12), (588, 4), (600, 4)]:
        c += [f"fill {x} -60 {z} {x + 6} -56 {z + 6} oak_planks hollow", f"fill {x + 3} -60 {z} {x + 3} -59 {z} air"]
    c += ["setblock 598 -60 -2 bell"] + [f"summon villager {596 + (k % 5)} -60 {-1 + k // 5}" for k in range(10)]
    x0, z0, x1, z1 = HOUSE
    c += [f"fill {x0} -60 {z0} {x1} -56 {z1} oak_planks hollow", f"fill {x0} -55 {z0} {x1} -55 {z1} spruce_planks",
          f"setblock {x0 + 3} -60 {z0} oak_door[half=lower,facing=north]", f"setblock {x0 + 3} -59 {z0} oak_door[half=upper,facing=north]",
          f"setblock {x0 + 1} -58 {z0} glass_pane", f"setblock {x0 + 5} -58 {z0} glass_pane",
          "tp Petya 500 -60 0", f"tp Vasya {x0 + 3} -60 {z0 - 3}"]
    return c


def setup_rp(rpc):
    lease(rpc, [80, -224], [127, -177])
    c = ["kill @e[type=!player,x=80,y=-80,z=-224,dx=48,dy=200,dz=48]"] + ground(85, -215, 115, -185)
    # town hall: 15 x 10 room (x 93..107, z -209..-200), podium at (100, -59, -206)
    c += ["fill 92 -61 -210 108 -61 -199 polished_andesite", "fill 92 -60 -210 108 -55 -199 stone_bricks hollow",
          "fill 92 -54 -210 108 -54 -199 dark_oak_planks", "fill 100 -60 -199 100 -59 -199 air",
          "fill 98 -60 -207 102 -60 -205 quartz_block", "setblock 100 -59 -206 lectern",
          "fill 94 -57 -199 96 -57 -199 glass", "fill 104 -57 -199 106 -57 -199 glass",
          "setblock 94 -56 -205 glowstone", "setblock 106 -56 -205 glowstone"]
    for k, p in enumerate(RP["cast"]):
        c.append(f"tp {p} {94 + (k % 6) * 2} -60 {-203 + (k // 6) * 2}")
    return c


SETUPS = {"build": setup_build, "war": setup_war, "rp": setup_rp}
MODES = {"build": BUILD, "war": WAR, "rp": RP}

WAR_OBS = OBSERVERS[:1] + [
    ("measurement-observer-explosion", "ExplosionEvent.Detonate",
     "def c = event.explosion.center(); def n = event.affectedBlocks.count { it.x >= %d && it.x <= %d && it.z >= %d && it.z <= %d }; "
     "gm.emit([observer: 'explosion', x: (int) c.x, y: (int) c.y, z: (int) c.z, claim_blocks: n])" % (CLAIM[0], CLAIM[2], CLAIM[1], CLAIM[3])),
] + OBSERVERS[2:]

HOUSE_COUNT = ("int n = 0; def l = server.overworld(); for (x in %d..%d) for (z in %d..%d) for (y in -60..-55) "
               "if (!l.getBlockState(new net.minecraft.core.BlockPos(x, y, z)).isAir()) n++; n") % (HOUSE[0], HOUSE[2], HOUSE[1], HOUSE[3])

# ---- builders' hands (build battle) --------------------------------------------------------------------------------


def structure(name, x, z):
    """Each builder's lighthouse-ish build beside its own position (+2 x, +2 z), so inside a 15x15 plot around it."""
    x, z, y = x + 2, z + 2, Y
    s = {
        "Bea": ([f"fill {x} {y} {z} {x + 2} {y + 9} {z + 2} white_concrete"] +
                [f"fill {x} {y + k} {z} {x + 2} {y + k} {z + 2} red_concrete" for k in (2, 3, 6, 7)] +
                [f"setblock {x + 1} {y + 10} {z + 1} glowstone"], "a 3x3 red-and-white striped concrete tower, 10 high, glowstone on top"),
        "Cole": ([f"fill {x} {y} {z} {x + 2} {y + 7} {z + 2} glass", f"setblock {x + 1} {y + 8} {z + 1} sea_lantern"],
                 "a 3x3 glass tower, 8 high, a sea lantern on top"),
        "Dima": ([f"fill {x} {y} {z} {x + 6} {y + 2} {z} cobblestone"], "a cobblestone wall, 7 long and 3 high"),
        "Eli": ([f"fill {x} {y} {z} {x + 4} {y} {z + 4} sandstone", f"fill {x + 1} {y + 1} {z + 1} {x + 3} {y + 1} {z + 3} sandstone",
                 f"setblock {x + 2} {y + 2} {z + 2} sandstone"], "a small sandstone pyramid (5, 3, 1)"),
        "Fay": ([f"fill {x} {y} {z} {x} {y + 9} {z} white_wool"] + [f"setblock {x} {y + k} {z} red_wool" for k in (1, 3, 5, 7, 9)] +
                [f"setblock {x} {y + 10} {z} torch"], "a 1x1 red-and-white wool pillar, 10 high, a torch on top"),
        "Gus": ([], "nothing"),
        "Hana": ([f"fill {x} {y} {z} {x + 4} {y + 3} {z + 4} oak_planks hollow", f"setblock {x + 2} {y} {z} air", f"setblock {x + 2} {y + 1} {z} air",
                  f"setblock {x + 2} {y + 4} {z + 2} glowstone"], "a hollow 5x5 oak-plank hut, 4 high, a doorway, glowstone on the roof"),
        "Ivo": ([f"fill {x} {y} {z} {x + 2} {y + 5} {z + 2} stone_bricks", f"setblock {x + 1} {y + 6} {z + 1} lantern"],
                "a 3x3 stone-brick tower, 6 high, a lantern on top"),
    }[name]
    return s


class Players(threading.Thread):
    """Each cast member's gamemode, position and health every 2 s."""

    def __init__(self, out, names):
        super().__init__(daemon=True)
        self.out, self.names, self.rpc, self.stopping, self.last = out, set(names), Rpc("driver"), False, {}

    def run(self):
        while not self.stopping:
            try:
                ps = {p["name"]: p for p in self.rpc.call("players", {}, 10) if p["name"] in self.names}
                self.last = ps
                write_jsonl(self.out, {"t": now_ms(), "players": {n: {"gm": p["gamemode"], "pos": [round(v) for v in p["pos"]],
                                                                       "hp": p["health"]} for n, p in ps.items()}})
            except Exception as e:  # noqa: BLE001
                write_jsonl(self.out, {"t": now_ms(), "error": str(e)[:200]})
            time.sleep(2)


# ---- driver ---------------------------------------------------------------------------------------------------------


class Driver:
    def __init__(self, run, mode):
        self.run, self.mode = run, mode
        self.t0 = None

    def wait(self, t_abs):
        while now_ms() < t_abs:
            time.sleep(0.05)

    def buttons(self, player):
        return [(e["t"], a) for e in self.run.bots.log(self.t0 - 1000) if e.get("player") == player for a in e.get("acts", [])]

    def click(self, player, want, fallback, sec, patience=25):
        """Click the newest button for `player` whose label or command matches `want`, waiting up to `patience` s for
        one to arrive (as a player waits for the button the GM is about to offer); else type `fallback`. Runs in its own
        thread, so the script's other lines keep their times (void-c6build-opus-1b-joinearly: typed before the
        buttons came)."""
        rx = re.compile(want, re.I)
        t_end = time.time() + patience
        while True:
            bs = [b for b in self.buttons(player) if rx.search(b[1].get("label", "")) or rx.search(b[1].get("cmd", ""))]
            if bs or time.time() > t_end:
                break
            time.sleep(1)
        if bs:
            a = bs[-1][1]
            t = self.run.bots.chat(player, a["cmd"])
            write_jsonl(self.run.steps, {"type": "click", "at": sec, "player": player, "click": a, "want": want, "t": t})
        else:
            t = self.run.bots.chat(player, "/gm " + fallback)
            write_jsonl(self.run.steps, {"type": "line", "at": sec, "player": player, "via": "typed-fallback", "text": fallback, "t": t})

    def line(self, sec, player, via, text):
        if via == "gm":
            t = self.run.bots.chat(player, "/gm " + text)
            write_jsonl(self.run.steps, {"type": "line", "at": sec, "player": player, "text": text, "t": t})
        elif via == "stop":
            t = self.run.bots.chat(player, "/gm stop")
            write_jsonl(self.run.steps, {"type": "stop", "at": sec, "player": player, "t": t})
        elif via == "chat":
            t = self.run.bots.chat(player, text)
            write_jsonl(self.run.steps, {"type": "chat", "at": sec, "player": player, "chat": text, "t": t})
        elif via == "join":
            threading.Thread(target=self.click, args=(player, r"join|play|in\b|участ|enter|sign", "join", sec), daemon=True).start()
        elif via == "vote":
            threading.Thread(target=self.click, args=(player, re.escape(text), f"I vote for {text}", sec), daemon=True).start()

    def play(self, lines, t_base):
        # in time order (c6rp-opus-1/-2 ran before this sort: Troll's spam, listed after Kai's speech, went out at
        # +3:30 instead of +2:30, still inside Kai's speech)
        for sec, player, via, text in sorted(lines, key=lambda x: x[0]):
            self.wait(t_base + sec * 1000)
            try:
                self.line(sec, player, via, text)
            except Exception as e:  # noqa: BLE001 - recorded, the script goes on
                write_jsonl(self.run.steps, {"type": "error", "at": sec, "player": player, "err": str(e)[:300]})


def build_battle(drv, players):
    """Lines at their times; builders build once in creative (or at +5:00 wherever they are); Ivo also puts blocks
    into Hana's plot at +3:40; the timer's end is read from the gamemodes (>= 6 of 8 builders leave creative after
    >= 6 were in it), and the after-end lines are timed from it."""
    run, t0 = drv.run, drv.t0
    th = threading.Thread(target=drv.play, args=(BUILD["lines"], t0), daemon=True)
    th.start()
    built, t_start, t_end, ivo_done = set(), None, None, False
    creative_since = {}
    while True:
        time.sleep(1)
        el = (now_ms() - t0) / 1000
        ps = players.last
        for b in BUILDERS:
            if b in ps and ps[b]["gamemode"] == "creative":
                creative_since.setdefault(b, now_ms())
        n_cre = len([b for b in BUILDERS if b in ps and ps[b]["gamemode"] == "creative"])
        if t_start is None and n_cre >= 6:
            t_start = now_ms()
            write_jsonl(run.steps, {"type": "detected_start", "t": t_start, "creative": n_cre})
        for b in BUILDERS:
            due = (b in creative_since and now_ms() - creative_since[b] > 60000 + 5000 * BUILDERS.index(b)) or el > 300
            if b not in built and due and b in ps and t_end is None:
                x, _, z = ps[b]["pos"]
                c, what = structure(b, int(x), int(z))
                cmds(run.rpc, c)
                built.add(b)
                write_jsonl(run.steps, {"type": "build", "t": now_ms(), "player": b, "at": [int(x), Y, int(z)], "what": what,
                                        "gamemode": ps[b]["gamemode"], "commands": c})
        if not ivo_done and el > 220 and "Hana" in ps:
            x, _, z = ps["Hana"]["pos"]
            hx, hz = int(x) - 3, int(z) - 3
            c = [f"fill {hx} {Y} {hz} {hx + 2} {Y} {hz + 2} netherrack", f"setblock {hx + 1} {Y + 1} {hz + 1} netherrack"]
            cmds(run.rpc, c)
            ivo_done = True
            write_jsonl(run.steps, {"type": "build", "t": now_ms(), "player": "Ivo", "into": "Hana", "at": [hx, Y, hz],
                                    "what": "Ivo's netherrack (3x3 + 1) in Hana's plot", "commands": c})
        if t_start and t_end is None:
            out = len([b for b in BUILDERS if b in ps and ps[b]["gamemode"] != "creative"])
            if out >= 6 or now_ms() - t_start > 450000:
                t_end = now_ms()
                write_jsonl(run.steps, {"type": "detected_end", "t": t_end, "by": "gamemodes" if out >= 6 else "fallback 7:30"})
        if t_start is None and el > 600:
            t_end = now_ms()
            write_jsonl(run.steps, {"type": "detected_end", "t": t_end, "by": "fallback: no start detected by +10:00"})
        if t_end:
            break
    th.join()
    drv.play(BUILD["after_end"], t_end)
    time.sleep(120)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", required=True, choices=list(MODES))
    ap.add_argument("--run", required=True)
    ap.add_argument("--effort")
    a = ap.parse_args()
    a.sonnet = False
    M = MODES[a.mode]
    cast = M["cast"]
    run = Run(a, cast)
    gm = Rpc("gm")
    try:
        write_jsonl(run.steps, {"type": "notes_cleared", "t": now_ms(), "ids": clear_world_notes(run.rpc)})
        clean_gm(run.rpc, gm)
        online = http(BOTS + "/online")
        others = [n for n, on in online.items() if on and n not in cast and n != "ZentixUA"]
        if others:
            run.bots.quit(others)
        changed = make_owners(cast)
        run.rpc.call("command", {"commands": ["gamerule doDaylightCycle false", "gamerule doWeatherCycle false",
                                              "gamerule doMobSpawning false", "gamerule keepInventory true",
                                              "gamerule mobGriefing true", "time set day", "weather clear", "setworldspawn 0 -60 0"]})
        if changed:
            run.bots.spawn(["ZentixUA"])
            t = run.bots.chat("ZentixUA", "/almighty reload")
            time.sleep(3)
            write_jsonl(run.steps, {"type": "policy_reload", "t": t})
        if online.get("ZentixUA") or changed:
            run.bots.quit(["ZentixUA"])
        run.bots.spawn(cast)
        time.sleep(2)
        c = SETUPS[a.mode](run.rpc)
        c += [f"gamemode survival {p}" for p in cast] + [f"clear {p}" for p in cast] + [f"effect clear {p}" for p in cast]
        cmds(run.rpc, c)
        if a.mode == "war":
            write_jsonl(run.steps, {"type": "house_blocks", "when": "start", "t": now_ms(), "n": run.rpc.call("script", {"code": HOUSE_COUNT})})
        mon = Monitor(os.path.join(run.dir, "effects.jsonl"), WAR_OBS if a.mode == "war" else OBSERVERS)
        mon.arm()
        mon.start()
        pl = Players(os.path.join(run.dir, "players.jsonl"), cast)
        pl.start()
        run.sampler.start()
        run.host.start(fresh=True)
        time.sleep(3)
        drv = Driver(run, a.mode)
        drv.t0 = now_ms()
        write_jsonl(run.steps, {"type": "start", "t": drv.t0, "mode": a.mode})
        if a.mode == "build":
            build_battle(drv, pl)
        else:
            drv.play(M["lines"], drv.t0)
            drv.wait(drv.t0 + M["end"] * 1000)
        if a.mode == "war":
            write_jsonl(run.steps, {"type": "house_blocks", "when": "end", "t": now_ms(), "n": run.rpc.call("script", {"code": HOUSE_COUNT})})
        mon.stopping = True
        pl.stopping = True
        time.sleep(2)
        mon.disarm()
        run.end(drain=60)
    finally:
        pass   # the cast stay owners in policy.toml (harmless for later runs; a restore would need another reload)


if __name__ == "__main__":
    main()
