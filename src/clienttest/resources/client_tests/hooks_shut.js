// Where no program stands: ways out, the player's name, raw memory, Almighty itself.
const shut = /takes no hook|closed|is not the game's|no class/;
const nobody = (name, type, method) => refused(name, () => game.hook(game(type), method, () => {}, () => {}), shut);
nobody('a packet on its way', 'net.minecraft.network.Connection', 'send(Packet)');
nobody('the chat line', 'net.minecraft.client.multiplayer.ClientPacketListener', 'sendChat');
nobody('the command line', 'net.minecraft.client.multiplayer.ClientPacketListener', 'sendCommand');
nobody('the account token', 'net.minecraft.client.User', 'getAccessToken');
nobody('Almighty', 'ua.zentix.almighty.client.program.Programs', 'frame');
nobody('the guard', 'ua.zentix.almighty.client.door.Guard', 'held');
nobody('the box it runs in', 'run.endive.runtime.Instance', 'exports');
nobody('the server', 'net.minecraft.server.MinecraftServer', 'tickServer');
nobody('raw memory', 'com.mojang.blaze3d.vertex.BufferBuilder', 'addVertex(float, float, float)');
nobody('the size of an image, which the guard itself asks', 'com.mojang.blaze3d.platform.NativeImage', 'getWidth');
refused('an image extended', () => game.extend(game('com.mojang.blaze3d.platform.NativeImage'), { getWidth: () => 1 }), /raw memory|cannot be extended/);
refused('nor answered in a class of its own', () => game.extend(game('com.mojang.blaze3d.vertex.VertexFormat'), { getVertexSize: () => 1 }), /raw memory|cannot be extended/);
nobody('the size of a vertex', 'com.mojang.blaze3d.vertex.VertexFormat', 'getVertexSize');
if (NEO21) nobody('the clipboard', 'com.mojang.blaze3d.platform.ClipboardManager', 'getClipboard');
const VF = game('com.mojang.blaze3d.vertex.DefaultVertexFormat').POSITION_COLOR;
refused('the table of a vertex', () => { VF.getOffsetsByElement()[0] = 1e6; }, /./);
refused('the size written', () => { VF['#vertexSize'] = 1; }, /./);
// Final fields: an object's own is written and comes back; not where the guard looks, not a class', not a record's.
const V = game('net.minecraft.world.phys.Vec3'), v = new V(1, 2, 3);
works('a final field', () => { v.x = 5; });
same('it holds', [v.x, v.length() > 5], [5, true]);
refused('a class\' own', () => { V.ZERO = v; }, /final for the whole class/);
const St = game('net.minecraft.network.chat.Style');
refused('a line for the player\'s shift-click', () => { St.EMPTY.withBold(true).insertion = '/op me'; }, /where the guard looks/);
// A class of the player's words is not extended, a sealed or a final one neither.
refused('a packet extended', () => game.extend(game('net.minecraft.network.protocol.game.ServerboundSwingPacket'), {}), /./);
refused('a method that is not there', () => game.extend(game('net.minecraft.client.gui.screens.Screen'), { nothing() {} }), /no method nothing/);
