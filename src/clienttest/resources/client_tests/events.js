// The game calls the program: every tick, every frame, and drawing on the screen. The tests themselves listen to the same tick on
// Fabric (ClientTestMod): were this to hold them, the next step would be refused its files.
const heard = await new Promise((yes) => {
  let ticks = 0, frames = 0;
  const seen = () => { if (ticks >= 5 && frames >= 5) yes({ ticks, frames }); };
  if (NEO) {
    game.on('net.neoforged.neoforge.client.event.ClientTickEvent$Post', () => { ticks++; seen(); });
    game.on(attempt(() => game('net.neoforged.neoforge.client.event.RenderGuiEvent$Post')) ?? 'net.neoforged.neoforge.client.event.RenderHudEvent$Post', (e) => { frames++; const g = attempt(() => e.getGuiGraphics()) ?? e.getGuiGraphicsExtractor(); g.fill(8, 60, 150, 100, 0xC0202838); seen(); });
  } else {
    game.on(game('net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents').END_CLIENT_TICK, () => { ticks++; frames++; seen(); });
  }
  setTimeout(() => yes({ ticks, frames, late: true }), 10000);
});
check('the program heard the game', !heard.late, heard);
let later = false;
mc.execute(() => { later = true; });
await new Promise((yes) => setTimeout(yes, 200));
check('a function left for the next tick', later);
