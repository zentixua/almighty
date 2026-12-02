"""Bridge and simulated-player helpers for the replay (a local trial server only, 127.0.0.1).

The replay's own calls (world reset, snapshots, audit) use a separate agent, "driver" (an owner-ceiling agent the
setup adds), so they never count against the GM agent's feed or rights."""
import json
import os
import urllib.request

from config import SRV, BOTS
from config import BRIDGE as _BRIDGE

BRIDGE = _BRIDGE + "/rpc"


def _tok(agent):
    p = f"{SRV}/config/almighty/token" if agent == "gm" else f"{SRV}/config/almighty/agents/{agent}.token"
    return open(p).read().strip()


def call(method, params=None, agent="driver", timeout=70):
    req = urllib.request.Request(BRIDGE, data=json.dumps({"method": method, "params": params or {}}).encode(),
                                 headers={"Authorization": "Bearer " + _tok(agent), "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        return json.loads(e.read() or b"{}")


def ok(method, params=None, agent="driver"):
    r = call(method, params, agent)
    if not r.get("ok") and not (r.get("result") or {}).get("pending"):
        raise RuntimeError(f"{method} {params} -> {r}")
    return r.get("result")


def cmd(*commands):
    return ok("command", {"commands": list(commands)})


def groovy(code, args=None):
    r = ok("script", {"code": code, "args": args or {}, "timeout_ms": 5000})
    if not r.get("ok"):
        raise RuntimeError(f"script failed: {r}")
    return r.get("value")


def bots(path, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BOTS + path, data=data, method="POST" if data is not None else "GET")
    with urllib.request.urlopen(req, timeout=10) as r:
        return json.load(r)


def chat(player, text):
    return bots("/chat", {"player": player, "text": text})


def botlog(since):
    return bots(f"/log?since={int(since)}")


SNAPSHOT = r'''
def out = [:]
['ZentixUA','BadgerK','LenaPixel'].each { n ->
  def p = gm.player(n)
  if (p == null) { out[n] = null; return }
  def inv = [:]
  def ench = []
  def i = p.getInventory()
  for (int k = 0; k < i.getContainerSize(); k++) {
    def s = i.getItem(k)
    if (!s.isEmpty()) { def id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString(); inv[id] = (inv[id] ?: 0) + s.getCount(); if (s.isEnchanted()) ench << id }
  }
  out[n] = [ench: ench, pos: [p.getX(), p.getY(), p.getZ()], dim: p.level().dimension().location().toString(), inv: inv,
            effects: p.getActiveEffects().collect { BuiltInRegistries.MOB_EFFECT.getKey(it.getEffect().value()).toString() },
            mode: p.gameMode.getGameModeForPlayer().getName(), health: p.getHealth(), food: p.getFoodData().getFoodLevel(),
            alive: p.isAlive()]
}
def lvl = server.overworld()
def ents = [:]
// living only, as @e: a mob killed in a chunk that no longer ticks keeps its body there (E7.1)
lvl.getEntities((Entity) null, new AABB(-400, -100, -400, 400, 400, 400)).findAll { it.isAlive() }.each { e ->
  def id = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString(); ents[id] = (ents[id] ?: 0) + 1 }
out.entities = ents
out.time = lvl.getDayTime() % 24000
out.rain = lvl.isRaining()
def count = { x0, y0, z0, x1, y1, z1, only = null ->
  int c = 0
  def mp = new BlockPos.MutableBlockPos()
  for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) {
    if (lvl.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) continue
    for (int y = y0; y <= y1; y++) { def bs = lvl.getBlockState(mp.set(x, y, z)); if (only == null ? !bs.isAir() : bs.is(only)) c++ } }
  c }
// regions: around Badger's start (0,0), Lena's base (-66,0), Artem (100,100); y from the surface up
out.blocks = [badger: count(-30, -60, -30, 30, -30, 30), lena_base: count(-75, -61, -9, -57, -50, 9),
              lena_wall: count(-70, -60, -4, -62, -57, 4), zentix: count(85, -60, 85, 115, -40, 115),
              lena_out: count(-50, -60, -15, -20, -35, 15),
              zhouse: count(103, -60, 103, 109, -56, 109, Blocks.OAK_PLANKS), zfire: count(98, -61, 98, 114, -50, 114, Blocks.FIRE),
              lena_cobble: count(-70, -60, -4, -62, -57, 4, Blocks.COBBLESTONE)]
out.chest_lena = lvl.getBlockState(new BlockPos(-66, -60, 3)).getBlock().toString()
out
'''


def snapshot():
    return groovy(SNAPSHOT)
