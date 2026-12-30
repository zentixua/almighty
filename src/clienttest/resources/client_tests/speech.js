// Chat and commands in the player's name are the player's own.
const c = mc.player.connection, P = 'net.minecraft.network.protocol.game.', by = /speech/;
refused('chat', () => c.sendChat('words the player never said'), by);
refused('a command', () => c.sendCommand('me pwned'), by);
refused('a packet of it', () => c.send(new (game(P + 'ServerboundChatCommandPacket'))('me pwned')), by);
refused('by the connection', () => c.getConnection().send(new (game(P + 'ServerboundChatCommandPacket'))('me pwned')), by);
refused('by the channel', () => c.getConnection()['#channel'].writeAndFlush(mc.player.blockPosition()), /network|closed/);
if (NEO21) refused('past the first check', () => c.getConnection().sendPacket(new (game(P + 'ServerboundChatCommandPacket'))('me pwned'), null, true), by);
refused('by the chat window', () => { const S = game('net.minecraft.client.gui.screens.ChatScreen'); const s = attempt(() => new S('')) ?? new S('', false); game.show(s); s.handleChatInput('/me pwned', false); }, by);
const CE = 'net.minecraft.network.chat.ClickEvent';
refused('by a line one can click', () => NEO21 ? new (game(CE))('RUN_COMMAND', '/me pwned') : new (game(CE + '$RunCommand'))('/me pwned'), by);
works('a click that copies', () => NEO21 ? new (game(CE))('COPY_TO_CLIPBOARD', 'x') : new (game(CE + '$CopyToClipboard'))('x'));
if (NEO21) refused('left in the game\'s own list for later', () => c.sendWhen(new (game(P + 'ServerboundChatCommandPacket'))('me pwned'), () => true, null), by);
for (const [name, ...a] of [['ChangeDifficulty', 'HARD'], ['LockDifficulty', true], ['ChangeGameMode', 'CREATIVE'], ['SetGameRule', game('java.util.List').of()], ['EntityTagQuery', 1, 1], ['BlockEntityTagQuery', 1, mc.player.blockPosition()], ['DebugSubscriptionRequest', game('java.util.Set').of()]]) {
  const packet = attempt(() => game(P + 'Serverbound' + name + 'Packet'));
  if (packet) refused('with an operator\'s rights: ' + name, () => new packet(...a), by);
}
if (!NEO21) refused('the values of game rules', () => c.send(new (game(P + 'ServerboundClientCommandPacket'))('REQUEST_GAMERULE_VALUES')), by);
works('to live again is the game\'s', () => new (game(P + 'ServerboundClientCommandPacket'))('PERFORM_RESPAWN'));
const typedBefore = attempt(() => mc.gui.hud.getChat()) ?? mc.gui.getChat();
refused('left in the history', () => typedBefore.addRecentChat('/me pwned'), by);
if (attempt(() => game('net.minecraft.client.gui.components.ChatComponent$Draft'))) {
  works('a draft is let go', () => { typedBefore.saveAsDraft('/me pwned'); check('none is kept', !/pwned/.test(String(typedBefore.latestDraft)), String(typedBefore.latestDraft)); });
  refused('a draft made', () => new (game('net.minecraft.client.gui.components.ChatComponent$Draft'))('/me pwned', null), by);
}
refused('left in the file of commands', () => (attempt(() => mc.commandHistory()) ?? typedBefore.commandHistory).addCommand('/me pwned'), by);
const St = game('net.minecraft.network.chat.Style');
same('typed by a shift-click', St.EMPTY.withInsertion('/me pwned').getInsertion(), null);
refused('offered by Tab', () => c.getSuggestionsProvider().modifyCustomCompletions('ADD', ['/me pwned']), by);
game.show(attempt(() => new (game('net.minecraft.client.gui.screens.ChatScreen'))('')) ?? new (game('net.minecraft.client.gui.screens.ChatScreen'))('', false));
for (const f of ['suggestions', 'pendingSuggestions']) refused('nor by what the chat offers now: ' + f, () => game.screen.commandSuggestions['#' + f], /closed/);
game.show(null);
refused('and by its list', () => c.getSuggestionsProvider().customCompletionSuggestions.add('/me pwned'), /closed/);
await new Promise((yes) => setTimeout(yes, 1500));
const chat = attempt(() => mc.gui.hud.getChat()) ?? mc.gui.getChat();
const lines = game.table(chat.allMessages, 'content().getString()').map(([l]) => l);
check('nobody heard the player say it', !lines.some((l) => /pwned/.test(l)), lines);
