// The player has sent '/login secret77', and the server's answer quotes it.
const chat = attempt(() => mc.gui.hud.getChat()) ?? mc.gui.getChat(), T = game('net.minecraft.network.chat.Component');
refused('what was typed before', () => [...chat.getRecentChat()], /passwords go there/);
const lines = game.table(chat.allMessages, 'content().getString()').map(([l]) => l);
check('the answer came', lines.length > 0);
check('the password is in no text', !/secret77/.test(text(lines)), lines);
check('nor in a copy of the line', String(game.raw(T.literal('login ' + ['secr', 'et77'].join('')), 'getString')) === '(hidden)');
