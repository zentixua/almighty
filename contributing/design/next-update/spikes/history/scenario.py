# Runs inside run_logger.py. A "base" of blocks stands at z=8, y=-60; the bot Thief robs and breaks it as a player does.
OLD = not fabric   # 1.21.1 syntax; the Fabric run is 26.3
ITEM = 'diamond_sword[custom_name=\'"Heirloom"\',enchantments={levels:{"minecraft:sharpness":5}},damage=7]' if OLD \
    else 'diamond_sword[custom_name="Heirloom",enchantments={"minecraft:sharpness":5},damage=7]'
rpc("area.prepare", **{"from": [0, 0], "to": [47, 31], "wait": 20, "ttl_seconds": 900})
show("setup", [r.get("ok") for r in cmd(
    "forceload add 0 0 47 31", "time set day", "difficulty peaceful", "gamerule " + ("randomTickSpeed" if OLD else "random_tick_speed") + " 0",
    'setblock 10 -60 8 chest[facing=west]{CustomName:' + ('\'"Vault"\'' if OLD else '"Vault"') + '}', f"item replace block 10 -60 8 container.13 with {ITEM}",
    "item replace block 10 -60 8 container.3 with diamond 5",
    "setblock 14 -60 8 oak_stairs[facing=east,half=top]",
    'setblock 16 -60 8 oak_sign[rotation=6]{front_text:{messages:[\'"mine"\',\'""\',\'""\',\'""\']}}',
    "setblock 18 -60 8 furnace[facing=south]{cooking_time_spent:55s,cooking_total_time:200s}",
    "item replace block 18 -60 8 container.0 with raw_iron 9",
    "setblock 20 -60 8 barrel[facing=up]", f"item replace block 20 -60 8 container.5 with {ITEM}",
    "setblock 28 -60 8 oak_log[axis=x]", "setblock 21 -60 10 oak_log[axis=z]",
    "setblock 24 -60 8 gold_block")])
show("bot", str(rpc("bot.spawn", name="Thief", pos=[10.5, -60, 5.5], gamemode="survival"))[:200])
time.sleep(6)
world("before")
T0 = time.time(); time.sleep(3)
def act(*steps): return rpc("bot.act", name="Thief", actions=list(steps), wait=40)
cmd("give Thief netherite_axe", "give Thief dirt 5", "effect give Thief haste 60 5")
r = act({"slot": 1}, {"look_at": [10.5, -59.5, 8.5]}, {"click": "use"}, {"wait": 10}, {"menu": 3, "mode": "quick_move"}, {"wait": 5}, {"close": True}, {"wait": 25})
show("take 5 diamonds", str(r)[-500:])
def brk(x):
    cmd(f"tp Thief {x + .5} -60 5.8")
    return str(act({"wait": 10}, {"slot": 0}, {"look_at": [x + .5, -59.6, 8.5]}, {"hold": "attack"}, {"wait": 60}, {"release": "all"}, {"wait": 20}))[-260:]
show("break", {x: brk(x) for x in (10, 14, 16, 18, 28)})
cmd("tp Thief 40 -60 2"); time.sleep(1)
cmd("setblock 20 -60 10 tnt", "setblock 20 -60 11 redstone_block"); time.sleep(6)     # TNT by redstone beside barrel B
cmd("setblock 28 -60 8 bricks")   # someone built there since: a conflict for a rollback of Thief alone
cmd("fill 24 -60 8 24 -60 8 emerald_block")                                          # vanilla /fill
show("build", str(rpc("build", ops=[{"op": "set", "pos": [26, -60, 8], "block": "diamond_block"}], wait=20))[:300])
time.sleep(12)
world("damaged", "before")
P = "execute positioned 18 -60 8 run "
def secs(): return int(time.time() - T0) + 4
def tail(f):
    n = len(open(d + "/server.out").read()); f(); time.sleep(5); return [re.sub(r"^\[[^]]*\] \[[^]]*\] \[[^]]*\]: ", "", l) for l in open(d + "/server.out").read()[n:].splitlines()][:18]
exec(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "logger_" + ("almighty" if fabric else name) + ".py")).read())
