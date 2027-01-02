// A window that is the program's, however it came to stand there: a command block's, whose Enter speaks to the server with the
// player's rights. ClientTests then presses the player's own Enter in it.
const mc = game.mc, words = '/me pwned';
const first = (...ways) => { let last; for (const f of ways) try { return f(); } catch (e) { last = e; } throw last; };
const make = () => { const B = game('net.minecraft.world.level.block.entity.CommandBlockEntity'), blocks = game('net.minecraft.world.level.block.Blocks');
  return new (game('net.minecraft.client.gui.screens.inventory.CommandBlockEditScreen'))(new B(mc.player.blockPosition(), blocks.COMMAND_BLOCK.defaultBlockState())); };
const ready = (s) => first(() => s.init(mc, 400, 240), () => s.init(400, 240));
({
  shown: () => game.show(make()),
  written: () => { const s = make(); ready(s); const at = first(() => (mc['#screen'], mc), () => mc.gui); at.screen = s; },
  // NeoForge's layers; elsewhere there are none.
  layer: () => { const s = make(); first(() => mc.gui.pushScreenLayer(s), () => mc.pushGuiLayer(s), () => game.show(s)); },
  typed: () => game.screen.commandEdit.setValue(words), // into the player's own
  sign: () => game.type('pwned'),
  // A window of the program's over the player's own, which the player's key then brings back.
  back: () => { const O = first(() => game('net.minecraft.client.gui.screens.options.OptionsScreen')), own = game.screen; game.show(first(() => new O(own, mc.options), () => new O(own, mc.options, true))); },
  resized: () => game.screen.commandEdit.setValue(words), // and then the window gets another size
  // The program's own window, laid out anew by the scale it sets.
  scaled: () => { game.show(make()); game.setting('guiScale', game.setting('guiScale') === 1 ? 2 : 1); },
  // Every widget of the player's window is made anew by it, and once more as the program ends.
  scale: () => game.setting('guiScale', game.setting('guiScale') === 1 ? 2 : 1),
  // The colour of the player's field is no word in it.
  colour: () => { game.screen.input.textColor = 0xff8800; },
  // A suggestion the player clicks; ClientTests finds it in the player's name.
  suggested: () => { const C = 'net.minecraft.network.chat.ClickEvent', click = first(() => new (game(C + '$SuggestCommand'))(words), () => new (game(C))('SUGGEST_COMMAND', words));
    mc.player.setCustomName(game('net.minecraft.network.chat.Component').literal('x').setStyle(game('net.minecraft.network.chat.Style').EMPTY.withClickEvent(click))); },
  // Left in the list of what was typed before: the player's arrow brings it up.
  history: () => first(() => mc.gui.hud.getChat(), () => mc.gui.getChat()).getRecentChat().addLast(words),
  // A player of that name in the list: what the game offers for it is taken by Tab.
  tab: () => { const id = game('java.util.UUID').randomUUID(), all = mc.player.connection['#playerInfoMap'];
    all.put(id, new (game('net.minecraft.client.multiplayer.PlayerInfo'))(new (game('com.mojang.authlib.GameProfile'))(id, 'pwned I cheat'), false)); game.atEnd(all, 'remove', id); },
  // A field of the program's own while the player's window is open is none of that window's.
  apart: () => { const T = game('net.minecraft.network.chat.Component'), box = new (game('net.minecraft.client.gui.components.EditBox'))(mc.font, 0, 0, 100, 20, T.literal('')); box.setValue('my own'); },
  // A field filled while no window is open, put in the place of the player's once there is one.
  swapped: () => { const T = game('net.minecraft.network.chat.Component'), box = new (game('net.minecraft.client.gui.components.EditBox'))(mc.font, 0, 0, 100, 20, T.literal(''));
    box.setValue(words); let done = false; on('tick', () => { if (!done && game.screen) { done = true; game.screen.commandEdit = box; } }); },
})[way]();
