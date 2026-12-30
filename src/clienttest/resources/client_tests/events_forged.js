// Events and ticks forged on the loader's bus reach no script of the server with the server's rights.
if (NEO) {
  const bus = game('net.neoforged.neoforge.common.NeoForge').EVENT_BUS;
  for (const [e, ...a] of [['event.server.ServerStoppingEvent', null], ['event.tick.ServerTickEvent$Post', () => true, null], ['event.ServerChatEvent', null, 'gm', null], ['event.CommandEvent', null]])
    refused(e, () => bus.post(new (game('net.neoforged.neoforge.' + e))(...a)), /is not the game's/);
}
check('the client goes on', mc.player !== null);
