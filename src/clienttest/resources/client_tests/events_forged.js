// Events and ticks forged on the loader's bus reach no script of the server with the server's rights.
if (NEO) {
  const bus = game('net.neoforged.neoforge.common.NeoForge').EVENT_BUS;
  attempt(() => bus.post(new (game('net.neoforged.neoforge.event.server.ServerStoppingEvent'))(null)));
  attempt(() => bus.post(new (game('net.neoforged.neoforge.event.tick.ServerTickEvent$Post'))(() => true, null)));
}
check('the client goes on', mc.player !== null);
