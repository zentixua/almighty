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
const own = await game.shot();
same('the last frame by one word', [own.getWidth(), own.getHeight()], [w, h]);
game.close(own);
const png = await game.png(shot, 64), size = new DataView(png.buffer);
same('a PNG of it', [png[0], png[1], png[2], png[3], Math.max(size.getUint32(16), size.getUint32(20))], [137, 80, 78, 71, Math.min(64, Math.max(w, h))]);
const later = async (name, f, by) => { let r; try { r = await f(); } catch (e) { return refused(name, () => { throw e; }, by); } refused(name, () => r, by); };
await later('of no size', () => game.png(shot, 0), /at least/);
refused('too few bytes', () => game.paint(shot, new Uint8Array(4), 0, 0, 2, 1), no);
// A class over raw memory may be asked and nothing else.
for (const f of ['width', 'height']) refused('its ' + f + ' changed', () => { shot[f] = 1e6; }, no);
for (const f of ['pixels', 'size']) refused('its ' + f + ' read', () => shot['#' + f], no);
for (const m of ['getPointer', 'close', 'resizeSubRectTo', 'copyFrom', 'untrack', 'downloadTexture', 'upload', 'writeToFile']) refused('its ' + m, () => shot[m](), no);
const sheet = attempt(() => mc.getModelManager().getAtlas(id('minecraft:textures/atlas/blocks.png'))) ?? mc.getAtlasManager().getAtlasOrThrow(id('minecraft:blocks'));
refused('an image of the game\'s given back', () => game.close(sheet.getSprite(id('minecraft:block/stone')).contents().originalImage), /your own/);
game.close(shot);
refused('one given back read', () => game.bytes(shot, 0, 0, 1, 1), /not allocated/);
await later('a PNG of one given back', () => game.png(shot), /not allocated/);
refused('one given back painted', () => game.paint(shot, new Uint8Array(4), 0, 0, 1, 1), /not allocated/);
works('and closed twice', () => game.close(shot));
check('the window answers', mc.getWindow().getGuiScaledWidth() > 0 && mc.getWindow().getWidth() > 0);
if (NEO21) refused('the window\'s address', () => mc.getWindow().getWindow(), no);
if (NEO21) refused('the window written', () => { mc.getWindow().width = 5; }, no);
// Arrays, streams, buffers.
const list = game('it.unimi.dsi.fastutil.ints.IntArrayList').wrap(new Int32Array([1, -2, 70000]));
same('an int[] of the program\'s', list.getInt(2), 70000);
same('and back', [...new Int32Array(game.bytes(list.toIntArray()).buffer)], [1, -2, 70000]);
// As much as a full HD frame crosses whole, and into an image and back beside a copy of it.
// Between two heavy parts it comes back, as any program should: one turn has 2 s of computing.
await turn();
const many = game.bytes(game('it.unimi.dsi.fastutil.ints.IntArrays').forceCapacity(list.toIntArray(), 1920 * 1080, 3));
same('8 MB of numbers', [many.length, ...new Int32Array(many.buffer, 0, 4)], [1920 * 1080 * 4, 1, -2, 70000, 0]);
const D = attempt(() => game('net.minecraft.client.renderer.texture.DynamicTexture')); // 26.4 has none
const image = (w, h) => attempt(() => new D(w, h, true)) ?? new D(() => 'test', w, h, true);
if (!D) skipped.push('large images of one\'s own');
else {
  const hd = image(1920, 1080), wide = image(2560, 1440);
  await turn();
  await (async () => { // a function of its own, so that two frames are let go of after it
    const pixels = works('a full HD image', () => game.bytes(hd.getPixels()));
    for (let i = 0; i < pixels.length; i += 4099) pixels[i] = i;
    await turn();
    works('painted whole', () => game.paint(hd.getPixels(), pixels));
    await turn();
    const back = works('and read back', () => game.bytes(hd.getPixels()));
    let wrong = 0;
    for (let i = 0; i < pixels.length; i += 4099) if (back[i] !== pixels[i]) wrong++;
    same('every byte is there', wrong, 0);
  })();
  await turn();
  refused('a frame a row too long', () => game.paint(hd.getPixels(), new Uint8Array(1920 * 1081 * 4), 0, 0, 1920, 1081), no);
  const large = game.png(wide.getPixels());
  check('a PNG of a frame larger than its bytes may be', (await large).length < 1e6);
  refused('its bytes at once', () => game.bytes(wide.getPixels()), /take a part/);
  hd.close(); wide.close();
}
const icon = mc.getResourceManager().getResource(id('minecraft:textures/item/apple.png')).get().open();
same('a pack\'s file', [...game.bytes(icon).slice(1, 4)], [80, 78, 71]);
works('a mod\'s file', () => check('has its bytes', game.bytes(mc.getResourceManager().getResource(id('almighty:lang/en_us.json')).get().open())[0] === 123));
works('the packs\' files by their folder', () => check('are some', mc.getResourceManager().listResources('textures/gui/title', () => true).size() > 0));
if (NEO) refused('a mod\'s jar itself', () => game('net.neoforged.fml.jarcontents.JarContents'), gone);
refused('an object without bytes', () => game.bytes(mc), no);
refused('a text too long to pass whole', () => game('org.apache.commons.lang3.StringUtils').repeat('ab', 600000), /in parts/);
if (NEO21) {
  const t = mc.getMainRenderTarget(), was = t.width;
  t.width = was - 1;
  refused('a frame of another size than its texture', () => S.takeScreenshot(t), /does not fit/);
  t.width = was;
  works('and of its own', () => game.close(S.takeScreenshot(t)));
  // How rows are laid out in memory is a setting of the card's that anyone may leave behind.
  const R = game(B + 'systems.RenderSystem'), GL = game(B + 'platform.GlStateManager');
  // Of one colour and nobody else's: a frame of the world's changes between two looks.
  const own = new (game(B + 'pipeline.TextureTarget'))(16, 16, false, false);
  own.setClearColor(1, 0, 1, 1); own.clear(false); t.bindWrite(true);
  R.pixelStore(3331, 1); R.pixelStore(3332, 1); R.pixelStore(3330, 17);
  const still = S.takeScreenshot(own), seen = game.bytes(still);
  let other = 0;
  for (let i = 0; i < seen.length; i += 4) if (seen[i] !== 255 || seen[i + 1] !== 0 || seen[i + 2] !== 255) other++;
  same('a frame lies in its image whatever was set before', [seen.length, other], [1024, 0]);
  game.close(still); own.destroyBuffers();
  same('and nothing of it stays', [3330, 3331, 3332].map((n) => GL._getInteger(n)), [0, 0, 0]);
}
if (!NEO21) {
  const E = attempt(() => game(B + 'systems.RenderSystem').getDevice().createCommandEncoder());
  const stone = sheet.getSprite(id('minecraft:block/stone')).contents().originalImage;
  for (const at of [[2 ** 31 - 1, 0, 1, 1], [0, 2 ** 31 - 1, 1, 1], [-1, 0, 1, 1]]) if (attempt(() => E.backend) && attempt(() => sheet.getTexture()))
    refused('a part of an image outside it on its way to the card: ' + at, () => E.writeToTexture(sheet.getTexture(), stone, 0, 0, 0, 0, at[2], at[3], at[0], at[1]), /outside|closed|not large enough|other values|USAGE/);
}
