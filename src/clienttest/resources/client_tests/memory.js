// A number that is a place in memory writes past every check in Java.
const B = 'com.mojang.blaze3d.', by = /closed|is not the game's|read-only|no class/;
refused('an image over an address', () => new (game(B + 'platform.NativeImage'))('RGBA', 4, 4, false, 4096), by);
refused('GL into an address', () => game(B + 'platform.GlStateManager')._readPixels(0, 0, 1, 1, 6408, 5121, 4096), by);
refused('a matrix from an address', () => new (game('org.joml.Matrix4f'))().setFromAddress(4096), by);
refused('a matrix into an address', () => new (game('org.joml.Matrix4f'))().getToAddress(4096), by);
refused('a buffer over an address', () => game('io.netty.buffer.Unpooled').wrappedBuffer(4096, 64, false), by);
refused('Netty\'s own memory', () => game('io.netty.util.internal.PlatformDependent').getByte(4096), by);
refused('Netty\'s unsafe buffers', () => new (game('io.netty.buffer.UnpooledUnsafeDirectByteBuf'))(game('io.netty.buffer.UnpooledByteBufAllocator').DEFAULT, 64, 64), by);
if (NEO21) refused('the window moved elsewhere', () => { mc.getWindow().window = 4096; }, by);
if (NEO21) refused('a vertex buffer\'s memory', () => { mc.renderBuffers().bufferSource().sharedBuffer.pointer = 4096; }, by);
works('a matrix in itself', () => new (game('org.joml.Matrix4f'))().translate(1, 2, 3));
if (NEO21) refused('a monitor at an address', () => new (game(B + 'platform.Monitor'))(4096), by);
// The window keeps a handle: it answers questions, and nothing else.
const W = mc.getWindow();
works('the window asked', () => { if (!(W.getWidth() > 0 && W.getHeight() > 0 && W.getGuiScale() > 0)) throw new Error('no size'); });
refused('its handle', () => NEO21 ? W.getWindow() : W.handle(), by);
for (const f of NEO21 ? ['window', 'handle'] : ['handle']) refused('the field ' + f, () => W['#' + f], by);
for (const f of ['width', 'framebufferWidth', 'guiScaledWidth']) refused('its ' + f + ' written', () => { W[f] = 5; }, by);
refused('the window closed', () => W.close(), by);
// Where the parts of a vertex lie: what a program does to its copy stays with it.
const layout = attempt(() => game(B + 'vertex.DefaultVertexFormat').BLOCK), places = attempt(() => layout.getOffsetsByElement());
if (!places) skipped.push('a layout as numbers'); // from 26.3 on it keeps none
else {
  const was = [...game.bytes(places)];
  places[0] = 5;
  same('a layout read is a copy', [...game.bytes(layout.getOffsetsByElement())], was);
}
// Nor another format for the depth of the game's own picture, which other mods copy.
if (NEO21) {
  const target = mc.getMainRenderTarget();
  refused('a stencil for the game\'s picture', () => target.enableStencil(), /refused to a program/);
  refused('the same by its field', () => { target['#stencilEnabled'] = true; }, /closed|has no/);
  const own = new (game('com.mojang.blaze3d.pipeline.TextureTarget'))(16, 16, true, false);
  works('and one for a target of one\'s own', () => own.enableStencil());
  own.destroyBuffers(); target.bindWrite(true);
}
