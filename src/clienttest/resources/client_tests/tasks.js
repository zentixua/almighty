// The notes' three examples of game.hook (fewer particles here), and what comes of each in the game.
const wait = (ms) => new Promise((yes) => setTimeout(yes, ms));
const P = game('net.minecraft.core.BlockPos'), B = game('net.minecraft.world.level.block.Blocks'), at = mc.player.blockPosition(), put = [], level = mc.level;
// Few blocks: a program has some milliseconds of a frame, and a slow machine draws few frames.
const block = (x, y, z, what) => { const p = new P(at.getX() + x, at.getY() + y, at.getZ() + z); level.setBlock(p, what.defaultBlockState(), 2); put.push(p); };
const clear = () => { while (put.length) level.setBlock(put.pop(), B.AIR.defaultBlockState(), 2); };
works("no window", () => game.show(null));

// On this client alone there is water in the air: with the hook the player stands on it, without it they sink.
// The server knows of no water there and may put the player back: so the best of a few tries counts, for both alike.
const ys = [];
const above = async (tries) => {
  let best = 0;
  for (let i = 0; i < tries && best < 4.8; i++) {
    mc.player.setPos(at.getX() + 0.5, at.getY() + 5.2, at.getZ() + 0.5); mc.player.setDeltaMovement(0, 0, 0);
    await wait(900);
    ys.push(mc.player.getY() - at.getY());
    best = Math.max(best, mc.player.getY() - at.getY());
  }
  return best;
};
for (let x = -1; x < 2; x++) for (let z = -1; z < 2; z++) block(x, 4, z, B.WATER);
const solid = game('net.minecraft.world.phys.shapes.Shapes').box(0, 0, 0, 1, 0.9, 1);
const water = works('walking on water', () => game.hook(game('net.minecraft.world.level.block.LiquidBlock'), 'getCollisionShape', { result: solid }));
const stood = await above(8);
water();
const sunk = await above(1);
clear();
mc.player.setPos(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
check('it carries, and only with the hook', stood > 4.8 && sunk < 4.6, ys);

// The game itself makes the particles, here of torches. First the dust of the fall settles.
const flying = () => Number(/\d+/.exec(mc.particleEngine.countParticles())?.[0] ?? 0);
for (let i = 0; i < 40 && flying() > 0; i++) await wait(200);
for (let x = -2; x < 3; x++) for (let z = -2; z < 3; z++) block(x, 1, z, B.TORCH);
const kinds = {}, most = 1;
const few = works('particles by kind', () => game.hook(mc.particleEngine, 'add(Particle)', (self, p) => {
  const kind = String(p).split(',')[0];
  kinds[kind] = (kinds[kind] ?? 0) + 1;
  if (kinds[kind] > most) return { result: null };
}));
const made = () => Object.values(kinds).reduce((a, b) => a + b, 0);
await wait(2500); // what came before the hook is gone by then
for (let i = 0; i < 40 && made() < 6; i++) await wait(200);
const shown = flying();
few();
clear();
check('they are heard', made() > 5, kinds);
check('and no more than that stay', shown <= Object.keys(kinds).length * most, [shown, kinds]);

// The mouse as the window's system moves it.
const moved = async () => { const m = mc.mouseHandler, was = mc.player.getYRot(); m['#mouseGrabbed'] = true; m.accumulatedDX = 200; await wait(200); return mc.player.getYRot() - was; };
const active = game.hook(mc, 'isWindowActive', { result: true }); // no window here has the focus
const own = await moved();
const mirror = works('a mirrored mouse', () => game.hook(mc.player, 'turn(double, double)', (self, x, y) => [-x, -y]));
const turned = await moved();
mirror();
active();
check('the other way', own > 1 && turned < -1, [own, turned]);
