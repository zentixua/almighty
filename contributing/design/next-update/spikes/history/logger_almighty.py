# The design end to end: the jar built from module/ (spike.patch), Neo-Ledger installed, no logger command used.
# (also run as fabric263 on Fabric 26.3 with Ledger 1.3.25)
H = lambda **k: {"from": [0, -64, 0], "to": [47, 0, 31], "since": secs(), **k}
def undo(tag, wait=30, **p):
    r = rpc("undo", wait=wait, **p); show(tag, {k: v for k, v in r.items() if k not in ("journal",)}); return r
import time as _t
thief = rpc("player", name="Thief").get("uuid")
r = undo("history rollback, Thief only", history=H(player=thief)); world("Thief only", "before")
undo("OUR undo of it", change=r.get("change")); time.sleep(3); world("Thief only, undone by us", "damaged")
undo("marks given back", history=H(player=thief, give_back=True))
r = undo("history rollback, everything", history=H()); world("everything", "before")
undo("OUR undo of it", change=r.get("change")); time.sleep(8); world("everything, undone by us", "damaged")
undo("marks given back", history=H(give_back=True))
