// Every setting read, some written back, and the empty text given to the game: none of it may touch what the player types later.
for (const n of game.settings()) works('reads ' + n, () => game.setting(n));
works('a text setting written back', () => game.setting('soundDevice', game.setting('soundDevice')));
works('the empty text', () => game('net.minecraft.network.chat.Component').literal(''));
