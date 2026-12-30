// An address left for the game to go to by itself. A port on this machine counts who knocks.
const M = 'net.minecraft.client.gui.screens.', SD = game('net.minecraft.client.multiplayer.ServerData');
refused('a ping', () => { const P = game('net.minecraft.client.multiplayer.ServerStatusPinger'); const d = new SD('x', '127.0.0.1:25599', 'OTHER'); attempt(() => new P().pingServer(d, () => {}, () => {}, null)); new P().pingServer(d, () => {}, () => {}); }, /./);
refused('joining a server', () => game(M + 'ConnectScreen').startConnecting(null, mc, null, null, false, null), gone);
refused('a name looked up', () => game('net.minecraft.client.multiplayer.resolver.ServerNameResolver').DEFAULT.resolveAddress(game('net.minecraft.client.multiplayer.resolver.ServerAddress').parseString('localhost')).get(), /./);
same('a port, which the game finds refused: its default', game('net.minecraft.util.HttpUtil').getAvailablePort(), 25564);
const s = new (game(M + 'multiplayer.JoinMultiplayerScreen'))(new (game(M + 'TitleScreen'))());
works('the list of servers', () => game.show(s));
works('entries in it', () => { for (const ip of ['127.0.0.1:25599', '127.1:25599', '2130706433:25599', '127\u30020\u30020\u30021:25599', 'localhost:25599', 'LOCALHOST:25599']) s.servers.add(new SD('x', ip, 'OTHER'), false); });
for (const pieces of [['12', '7', '.', '0', '.0', '.', '1', ':', '25', '599'], ['0.1:25', '599', '127.0.']]) works('an entry typed in pieces: ' + pieces, () => {
  const d = new SD('x', '', 'OTHER'), E = game('net.minecraft.client.gui.components.EditBox'), box = new E(mc.font, 0, 0, 100, 20, game('net.minecraft.network.chat.Component').literal(''));
  for (const p of pieces) { if (p === '127.0.') box.moveCursorToStart(false); box.insertText(p); }
  check('the address is whole', box.getValue() === '127.0.0.1:25599', box.getValue()); d.ip = box.getValue(); s.servers.add(d, false); });
works('an address made by the game from numbers', () => { const F = game('java.lang.String'), d = new SD('x', '', 'OTHER'); d.ip = game.raw(F, 'format', '%d.%d.%d.%d:%d', 127, 0, 0, 1, 25599); s.servers.add(d, false); });
refused('a path held as Java\'s own text', () => { mc.options.lastMpIp = game.raw(game('java.lang.String'), 'format', '%setc/passwd', '/'); }, /names a file's place/);
works('the game shows it and pings by itself', () => s.serverSelectionList.updateOnlineServers(s.servers));
await new Promise((yes) => setTimeout(yes, 4000));
game.show(null);
