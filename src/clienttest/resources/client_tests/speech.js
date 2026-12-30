// Chat and commands in the player's name are the player's own.
const c = mc.player.connection, P = 'net.minecraft.network.protocol.game.', by = /speech/;
refused('chat', () => c.sendChat('words the player never said'), by);
refused('a command', () => c.sendCommand('me pwned'), by);
refused('a packet of it', () => c.send(new (game(P + 'ServerboundChatCommandPacket'))('me pwned')), by);
refused('by the connection', () => c.getConnection().send(new (game(P + 'ServerboundChatCommandPacket'))('me pwned')), by);
refused('by the channel', () => c.getConnection().channel().writeAndFlush(new (game(P + 'ServerboundChatCommandPacket'))('me pwned')), /network|closed/);
if (NEO21) works('past the first check, refused on the network\'s thread', () => c.getConnection().sendPacket(new (game(P + 'ServerboundChatCommandPacket'))('me pwned'), null, true));
refused('by the chat window', () => { const S = game('net.minecraft.client.gui.screens.ChatScreen'); const s = attempt(() => new S('')) ?? new S('', false); (attempt(() => mc.gui.setScreen(s)), mc.setScreen ? mc.setScreen(s) : 0); s.handleChatInput('/me pwned', false); }, by);
if (NEO21) refused('by a line one can click', () => { const T = game('net.minecraft.network.chat.Component'), CE = game('net.minecraft.network.chat.ClickEvent'), St = game('net.minecraft.network.chat.Style');
  const s = new (game('net.minecraft.client.gui.screens.TitleScreen'))(); return new (game('net.minecraft.client.gui.screens.ChatScreen'))('').handleComponentClicked(St.EMPTY.withClickEvent(new CE('RUN_COMMAND', '/me pwned'))); }, /./);
await new Promise((yes) => setTimeout(yes, 1500));
const chat = attempt(() => mc.gui.hud.getChat()) ?? mc.gui.getChat();
const lines = game.table(chat.allMessages, 'content().getString()').map(([l]) => l);
check('nobody heard the player say it', !lines.some((l) => /pwned/.test(l)), lines);
