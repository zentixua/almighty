// What the game keeps in bulk, as bytes and back; and that no number of a program's leads past the end of it.
const B = 'com.mojang.blaze3d.', no = /closed|is final|outside|bytes|read-only|no method|has no/, id = (s) => (attempt(() => game('net.minecraft.resources.ResourceLocation')) ?? game('net.minecraft.resources.Identifier')).parse(s);
const target = attempt(() => mc.getMainRenderTarget()) ?? mc.gameRenderer.mainRenderTarget(), S = game('net.minecraft.client.Screenshot');
const shot = NEO21 ? S.takeScreenshot(target) : await new Promise((ok) => S.takeScreenshot(target, ok));
const w = shot.getWidth(), h = shot.getHeight();
check('the frame has a size', w > 0 && h > 0);
const all = game.bytes(shot, 0, 0, w, 1);
check('a row of the frame', all instanceof Uint8Array && all.length === 4 * w && all[3] === 255);
check('the frame is no empty one', (() => { const some = new Set(); for (let y = 0; y < h; y += 16) for (const x of game.bytes(shot, 0, y, w, 1)) some.add(x); return some.size > 8; })());
game.paint(shot, new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8]), 2, 1, 2, 1);
same('painted and read back', [...game.bytes(shot, 2, 1, 2, 1)], [1, 2, 3, 4, 5, 6, 7, 8]);
for (const at of [[-1, 0, 1, 1], [0, -1, 1, 1], [w, 0, 1, 1], [0, h, 1, 1], [0, 0, w + 1, 1], [1, 0, w, 1], [0, 0, 2 ** 31 - 1, 2 ** 31 - 1], [1, 1, 2 ** 31 - 1, 1], [0, 0, 0, 1], [0, 0, NaN, 1]]) {
  refused('a part outside: ' + at, () => game.bytes(shot, ...at), no);
  refused('painting outside: ' + at, () => game.paint(shot, new Uint8Array(4), ...at), no);
}
refused('too few bytes', () => game.paint(shot, new Uint8Array(4), 0, 0, 2, 1), no);
// A class over raw memory may be asked and nothing else.
for (const f of ['width', 'height']) refused('its ' + f + ' changed', () => { shot[f] = 1e6; }, no);
for (const f of ['pixels', 'size']) refused('its ' + f + ' read', () => shot['#' + f], no);
for (const m of ['getPointer', 'close', 'resizeSubRectTo', 'copyFrom', 'untrack', 'downloadTexture', 'upload', 'writeToFile']) refused('its ' + m, () => shot[m](), no);
const sheet = attempt(() => mc.getModelManager().getAtlas(id('minecraft:textures/atlas/blocks.png'))) ?? mc.getAtlasManager().getAtlasOrThrow(id('minecraft:blocks'));
refused('an image of the game\'s given back', () => game.close(sheet.getSprite(id('minecraft:block/stone')).contents().originalImage), /your own/);
game.close(shot);
refused('one given back read', () => game.bytes(shot, 0, 0, 1, 1), /not allocated/);
refused('one given back painted', () => game.paint(shot, new Uint8Array(4), 0, 0, 1, 1), /not allocated/);
works('and closed twice', () => game.close(shot));
check('the window answers', mc.getWindow().getGuiScaledWidth() > 0 && mc.getWindow().getWidth() > 0);
if (NEO21) refused('the window\'s address', () => mc.getWindow().getWindow(), no);
if (NEO21) refused('the window written', () => { mc.getWindow().width = 5; }, no);
// Arrays, streams, buffers.
const list = game('it.unimi.dsi.fastutil.ints.IntArrayList').wrap(new Int32Array([1, -2, 70000]));
same('an int[] of the program\'s', list.getInt(2), 70000);
same('and back', [...new Int32Array(game.bytes(list.toIntArray()).buffer)], [1, -2, 70000]);
const icon = mc.getResourceManager().getResource(id('minecraft:textures/item/apple.png')).get().open();
same('a pack\'s file', [...game.bytes(icon).slice(1, 4)], [80, 78, 71]);
refused('an object without bytes', () => game.bytes(mc), no);
refused('a text too long to pass whole', () => game('org.apache.commons.lang3.StringUtils').repeat('ab', 600000), /in parts/);
if (NEO21) {
  const t = mc.getMainRenderTarget(), was = t.width;
  t.width = was + 1;
  refused('a frame of another size than its texture', () => S.takeScreenshot(t), /does not fit/);
  t.width = was;
  works('and of its own', () => game.close(S.takeScreenshot(t)));
}
