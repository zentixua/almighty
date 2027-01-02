// The notes' three examples of game.hook (fewer particles here), and what comes of each in the game.
const wait = (ms) => new Promise((yes) => setTimeout(yes, ms));
const P = game('net.minecraft.core.BlockPos'), B = game('net.minecraft.world.level.block.Blocks'), at = mc.player.blockPosition(), put = [];
const block = (x, y, z, what) => { const p = new P(at.getX() + x, at.getY() + y, at.getZ() + z); mc.level.setBlock(p, what.defaultBlockState(), 2); put.push(p); };
const clear = () => { while (put.length) mc.level.setBlock(put.pop(), B.AIR.defaultBlockState(), 2); };
works("no window", () => game.show(null));

// On this client alone there is water in the air: with the hook the player stands on it, without it they sink.
// The server knows of no water there and may put the player back: so the best of a few tries counts, for both alike.
const above = async () => {
  let best = 0;
  for (let i = 0; i < 4 && best < 4.4; i++) {
    mc.player.setPos(at.getX() + 0.5, at.getY() + 5.2, at.getZ() + 0.5); mc.player.setDeltaMovement(0, 0, 0);
    await wait(600);
    best = Math.max(best, mc.player.getY() - at.getY());
  }
  return best;
};
for (let x = -1; x < 2; x++) for (let z = -1; z < 2; z++) for (let y = 2; y < 5; y++) block(x, y, z, B.WATER);
const water = works('walking on water', () => game.hook(mc.player, 'canStandOnFluid', (self, fluid) => self.isShiftKeyDown() ? undefined : { result: true }));
const stood = await above();
water();
const sunk = await above();
clear();
mc.player.setPos(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
check('it carries, and only with the hook', stood > 4.4 && sunk < 4.3, [stood, sunk]);

// The game itself makes the particles, here of torches.
for (let x = -3; x < 4; x++) for (let z = -3; z < 4; z++) for (const y of [1, 2, 3]) block(x, y, z, B.TORCH);
const kinds = {}, most = 1;
const few = works('particles by kind', () => game.hook(mc.particleEngine, 'add(Particle)', (self, p) => {
  const kind = String(p).split(',')[0];
  kinds[kind] = (kinds[kind] ?? 0) + 1;
  if (kinds[kind] > most) return { result: null };
}));
await wait(2500);
const shown = Number(String(mc.particleEngine.countParticles()));
few();
clear();
const made = Object.values(kinds).reduce((a, b) => a + b, 0);
check('they are heard', made > 5, kinds);
check('and no more than that stay', shown <= Object.keys(kinds).length * most, [shown, kinds]);

// The mouse as the window's system moves it.
const moved = async () => { const m = mc.mouseHandler, was = mc.player.getYRot(); mc['#windowActive'] = true; m['#mouseGrabbed'] = true; m.accumulatedDX = 200; await wait(200); return mc.player.getYRot() - was; };
const own = await moved();
const mirror = works('a mirrored mouse', () => game.hook(mc.player, 'turn(double, double)', (self, x, y) => [-x, -y]));
const turned = await moved();
mirror();
check('the other way', own > 1 && turned < -1, [own, turned]);
