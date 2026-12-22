import threading
rpc("area.prepare", **{"from": [0, 0], "to": [47, 31], "wait": 20, "ttl_seconds": 900})
show("setup", [r.get("ok") for r in cmd("forceload add 0 0 47 31","time set day","difficulty peaceful",
  "setblock 10 -60 8 chest[facing=north,type=left]","setblock 11 -60 8 chest[facing=north,type=right]","item replace block 10 -60 8 container.4 with diamond 5","item replace block 11 -60 8 container.4 with emerald 5",
  "setblock 20 -60 8 chest[facing=north]","item replace block 20 -60 8 container.4 with diamond 7")])
rpc("bot.spawn", name="Thief", pos=[10.5, -60, 5.5], gamemode="survival"); time.sleep(6)
T0=time.time(); time.sleep(2)
def act(*s): return rpc("bot.act", name="Thief", actions=list(s), wait=40)
def items(x): return data(x)
def both(t): show(t, {"10": str(items(10))[-150:], "11": str(items(11))[-150:], "20": str(items(20))[-120:], "holds": [r.get("result") for r in cmd("clear Thief diamond 0","clear Thief emerald 0")]})
both("start")

act({"look_at":[10.8,-59.5,8.5]},{"click":"use"},{"wait":10},{"menu":31,"mode":"quick_move"},{"wait":5},{"close":True},{"wait":25}); time.sleep(12); both("robbed one half")
H=lambda x1,x2,**k: {"from":[x1,-64,0],"to":[x2,0,31],"since":int(time.time()-T0)+5,**k}
def undo(tag, **p):
    t=time.time(); r=rpc("undo", wait=30, **p); show(tag+" %.1fs"%(time.time()-t), {k:v for k,v in r.items() if k not in("journal","job","note")}); return r
r=undo("rollback", history=H(8,13)); both("after rollback"); undo("our undo", change=r.get("change")); time.sleep(2); both("after our undo (want = robbed one half)")
undo("give back", history=H(8,13,give_back=True))
console("save-off"); time.sleep(2); undo("rollback while save-off", history=H(8,13)); console("save-on"); time.sleep(5); both("after save-on, nothing written")
undo("rollback again: rows left?", history=H(8,13)); both("end")
cmd("setblock 40 -60 8 tnt","give Thief flint_and_steel","tp Thief 40 -60 5.5"); show("light", str(act({"wait":10},{"slot":0},{"look_at":[40.5,-59.5,8.5]},{"click":"use"},{"wait":5}))[-300:]); cmd("tp Thief 2 -60 2"); time.sleep(15)
show("tnt rows", tail(lambda: console("execute positioned 40 -60 8 run ledger search range:10")) if False else "")
n=len(open(d+"/server.out").read()); console("execute positioned 40 -60 8 run ledger search range:10 after:60s"); time.sleep(4); show("search", open(d+"/server.out").read()[n:].splitlines()[:8])
