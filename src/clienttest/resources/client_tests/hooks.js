// A program in the game's own methods: before, after and instead, while the game itself calls them.
const wait = (ms) => new Promise((yes) => setTimeout(yes, ms));
const until = async (ok, ms = 3000) => { for (const to = Date.now() + ms; Date.now() < to && !ok();) await wait(50); return ok(); };
const LP = game('net.minecraft.client.player.LocalPlayer'), E = game('net.minecraft.world.entity.Entity'), Vec = game('net.minecraft.world.phys.Vec3');
// Every question makes the game wait: what was seen is taken away again.
const offs = [], hook = (...a) => { const off = game.hook(...a); offs.push(off); return off; }, clear = () => { while (offs.length) offs.pop()(); };
let before = 0, after = 0, own = null;
works('a hook around a method', () => hook(LP, 'tick', (self) => { before++; own = self === mc.player; }, (r, self) => { after++; }));
check('it is asked before and after', await until(() => before > 3 && after > 3), [before, after]);
check('its this is the player', own === true);
clear();
// Left out: the player's ticks stop, and go on when the answer changes.
let out = true;
works('one that leaves the method out', () => hook(mc.player, 'tick', () => out ? { result: null } : undefined));
let steps = 0;
works('heard below it', () => hook(LP, 'aiStep', () => { steps++; }));
await wait(200);
const still = steps; await wait(400);
same('nothing of it runs', steps, still);
out = false;
check('and it goes on', await until(() => steps > still));
clear();
// Another result, by a function and by a value alone.
let asked = 0;
works('another result', () => hook(mc.player, 'getHealth', null, (r, self) => { asked++; return { result: 7 }; }));
let seen = null;
works('seen by the game', () => hook(mc.player, 'isDeadOrDying', null, (r) => { seen = r; }));
check('the game asks', await until(() => asked > 2 && seen !== null), [asked, seen]);
same('a program that calls goes past hooks', mc.player.getHealth() === 7, false);
clear();
let height = null;
works('a value alone', () => hook(mc.player, 'isShiftKeyDown', { result: true }));
works('and what comes of it', () => hook(LP, 'aiStep', null, () => { height = mc.player.isCrouching(); }));
check('it is asked', await until(() => height !== null));
clear();
// Other arguments: what the method above it gets is the program's.
let moved = null;
works('other arguments', () => hook(LP, 'move', (self, type, by) => [type, new Vec(0, 0.125, 0)]));
works('heard below', () => hook(E, 'move', (self, type, by) => { if (self === mc.player) moved = by.y; }));
check('they arrive', await until(() => moved === 0.125), moved);
clear();
// An answer where the game sends the player's place: the packet still goes, and its program goes on.
works('an answer beside a packet', () => hook(LP, 'isControlledCamera', { result: true }));
await wait(500);
check('the connection stands', mc.player.connection.getConnection().isConnected());
clear();
// What the guard itself asks the game before a program hears: hooked, it ends nothing and nobody.
let asks = 0;
works('methods the guard asks', () => {
  hook(mc, 'getSingleplayerServer', () => {});
  const off = hook(game('net.minecraft.util.thread.BlockableEventLoop'), 'isSameThread', () => { if (++asks > 3) off(); }); // asked thousands of times
});
check('they are heard, and the game goes on', await until(() => asks > 3), asks);
clear();
// Two overloads: the program says which. And what cannot be.
const said = (name, f, by) => { try { f(); failed.push(name + ' was let through'); } catch (e) { check(name, by.test(e.message), e.message); } };
said('one of several', () => game.hook(Vec, 'add', () => {}), /say which/);
works('by its types', () => hook(Vec, 'add(double, double, double)', () => {}));
works('a method by its name and no types', () => hook(mc.player, 'getJumpPower()', null, r => ({result: r * 2})));
said('no such method', () => game.hook(LP, 'nothing', () => {}), /has no nothing/);
said('a constructor', () => game.hook(LP, '<init>', () => {}), /has no <init>/);
said('no function', () => game.hook(LP, 'tick'), /a function before/);
clear();
await wait(100);
const last = before;
await wait(300);
same('taken away, it is not asked', before, last);
