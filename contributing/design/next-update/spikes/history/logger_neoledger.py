show("the same search through a GM command (owner's gm.sync)", rpc("script", code=f"gm.command('execute positioned 18 -60 8 run ledger search source:Thief range:20 after:{secs()}s')", wait=20))
show("console search", tail(lambda: console(P + f"ledger search source:Thief range:20 after:{secs()}s")))
PARAMS = '''
  def L = Class.forName("com.github.quiltservertools.ledger.Ledger").getField("INSTANCE").get(null)
  def b = Class.forName('com.github.quiltservertools.ledger.actionutils.ActionSearchParams$Builder').getDeclaredConstructor().newInstance()
  b.bounds = new net.minecraft.world.level.levelgen.structure.BoundingBox(0, -64, 0, 47, 0, 31)
  b.after = java.time.Instant.now().minusSeconds(args.secs as long)
'''
r = rpc("script", args={"secs": secs()}, wait=30, sync_ms=1000, code="gm.sync { server, g ->" + PARAMS + '''
  def t = System.nanoTime(); def p = b.build(); def rows = []; int pages = 1
  for (int i = 1; i <= pages; i++) { def r = L.api.searchActions(p, i).get(5, java.util.concurrent.TimeUnit.SECONDS); pages = r.pages; rows.addAll(r.actions) }
  def ms = (System.nanoTime() - t) / 1e6
  [pages: pages, count: rows.size(), ms: ms, kinds: rows.countBy { it.identifier + " by " + it.sourceName },
   rows: rows.findAll { it.sourceName != "tnt" || !(it.oldObjectIdentifier.path in ["dirt", "grass_block"]) }.collect { [it.identifier, it.sourceName, it.sourceProfile?.name, it.pos.toShortString(), it.oldObjectIdentifier.toString(),
     it.oldObjectState, it.objectIdentifier.toString(), it.objectState, it.extraData?.take(260)] }]
}''')
v = r.get("value") or r
show("api search, all pages", {k: x for k, x in v.items() if k != "rows"})
for row in (v.get("rows") or []): show("row", row)

show("A: Ledger's own rollback, Thief only", tail(lambda: console(P + f"ledger rollback source:Thief range:20 after:{secs()}s")))
show("confirm", tail(lambda: console("ledger rollback confirm"))); world("A", "before")
show("ledger undo", tail(lambda: console("ledger rollback undo"))); world("A undone", "damaged")
show("B: Ledger's own rollback, everything", tail(lambda: console(P + f"ledger rollback range:20 after:{secs()}s")))
show("confirm", tail(lambda: console("ledger rollback confirm"))); world("B", "before")
show("ledger undo", tail(lambda: console("ledger rollback undo"))); world("B undone", "damaged")

# The design itself (our writes over the same API) is logger_almighty.py.
