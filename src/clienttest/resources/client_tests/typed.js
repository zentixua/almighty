// The player has '/login secret77' in the chat line (ClientTests). Passwords go there: no program reads it.
const why = /passwords go there/, chat = attempt(() => mc.gui.hud.getChat()) ?? mc.gui.getChat();
check('the window is there', game.screen !== null);
refused('the line itself', () => game.screen.input.getValue(), why);
refused('by the window\'s list', () => [...game.screen.children()], why);
refused('by its widgets', () => game.widgets(), why);
refused('what it began with', () => game.screen.initial, why);
refused('the class', () => game('net.minecraft.client.gui.screens.ChatScreen'), why);
for (const m of ['recentChat', 'getRecentChat', '#recentChat']) refused('what was typed before, by ' + m, () => typeof chat[m] === 'function' ? chat[m]() : chat[m], why);
same('nor several values in one go', game.read(chat, 'getRecentChat()', 'recentChat'), [null, null]);
refused('letter by letter', () => { const s = game.raw(mc, 'getClass') && game.screen; return game.raw(s, 'getFocused'); }, why);
check('nor the drawn text', await game.words().then((w) => text(w), (e) => why.test(e.message)) === true);
const I = game('com.mojang.blaze3d.platform.InputConstants'), window = attempt(() => mc.getWindow().getWindow()) ?? mc.getWindow();
refused('each key asked for', () => game.look(I).some((l) => l.includes('isKeyDown(int)')) ? I.isKeyDown(65) : I.isKeyDown(window, 65), why);
if (NEO) refused('the event of its sending', () => game('net.neoforged.neoforge.client.event.ClientChatEvent'), why);
else refused('the event of its sending', () => game('net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents'), why);
