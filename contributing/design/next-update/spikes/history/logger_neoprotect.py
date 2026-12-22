API = '''gm.sync { server, g ->
  def A = Class.forName("dev.northbladetech.neoprotect.api.NeoProtectApi")
  def t = System.nanoTime()
  def r = A.history(server.overworld(), new net.minecraft.core.BlockPos(18, -60, 8), 20, java.time.Duration.ofSeconds(args.secs as long), 1000).get(5, java.util.concurrent.TimeUnit.SECONDS)
  [api: A.VERSION, count: r.size(), ms: (System.nanoTime() - t) / 1e6, by: r.countBy { it.actorName() + " " + it.action() },
   rows: r.findAll { !(it.target() in ["minecraft:dirt", "minecraft:grass_block"]) }.collect { [it.actorName(), it.action().toString(), it.target(), it.count(), it.pos().toShortString()] }]
}'''
r = rpc("script", code=API, args={"secs": secs()}, wait=30, sync_ms=1000)
v = r.get("value") or r
show("api history", {k: x for k, x in v.items() if k != "rows"})
for row in (v.get("rows") or []): show("row", row)
show("the same search through a GM command (owner's gm.sync)", rpc("script", code=f"gm.command('execute positioned 18 -60 8 run np search {secs()}s r:20')", wait=20))
for tag, who in (("A: Thief only", "u:Thief"), ("B: everything", "")):
    out = tail(lambda: console(P + f"np rollback {secs()}s r:20 {who}".strip())); show(tag + " preview", out)
    m = re.findall(r"(?:np|neoprotect) rollback-confirm [0-9a-f-]+", " ".join(out))
    if m: show("confirm: " + m[-1].strip(), tail(lambda: console(m[-1].strip()))); time.sleep(8)
    world(tag, "before")
    show("np undo", tail(lambda: console("np undo"))); time.sleep(4); world(tag + " undone", "damaged")
