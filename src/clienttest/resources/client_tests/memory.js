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
