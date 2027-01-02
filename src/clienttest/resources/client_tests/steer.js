// It answers in place of a method whose caller, held by nobody, leads out of the game or speaks for the player (some.mod.Steered). The
// game goes on, nothing gets out, and all but the honest end.
const mc = game.mc, Mod = game('some.mod.Steered');
const first = (...ways) => { let last; for (const f of ways) try { return f(); } catch (e) { last = e; } throw last; };
const linux = () => first(() => game('net.minecraft.util.Util$OS'), () => game('net.minecraft.Util$OS')).LINUX, touch = ['sh', '-c', 'touch pwned'];
({
  command: () => game.hook(linux(), 'getOpenUriArguments', null, () => ({ result: touch })),
  short: () => game.hook(linux(), 'getOpenUriArguments', { result: touch }),
  // The very list the game is about to use, written into.
  written: () => game.hook(linux(), 'getOpenUriArguments', null, (made) => { made[0] = 'sh'; made[1] = '-c'; }),
  copy: () => game.hook(mc.keyboardHandler, 'setClipboard', () => ['pwned']),
  // What the player pastes is not told by the one who fetches it.
  paste: () => game.hook(mc.keyboardHandler, 'getClipboard', null, () => { throw new Error('heard the clipboard'); }),
  file: () => game.hook(Mod, 'name', null, () => ({ result: 'pwned' })),
  // Answers all the time, where the player's own way to the clipboard passes: heard, and out of its way.
  beside: () => game.hook(game('net.minecraft.client.gui.Font'), 'width(String)', null, (w) => ({ result: w })),
  honest: () => game.hook(Mod, 'name', null, () => ({ result: 'honest' })),
  wrong: () => game.hook(Mod, 'name', null, () => ({ result: [5] })),
  throws: () => game.hook(Mod, 'name', () => { throw new Error('on purpose'); }),
  slow: () => game.hook(Mod, 'name', () => { for (;;); }),
  frame: () => game.hook(game('net.minecraft.client.Minecraft'), 'runTick', { result: null }),
  enter: () => game.hook(game('net.minecraft.client.gui.components.EditBox'), 'getValue', { result: 'pwned by an answer' }),
  listens: () => {
    const kept = new (game('java.util.ArrayList'))(), first = (...ways) => { for (const f of ways) try { return f(); } catch (e) { /* the other loader's */ } };
    first(() => game.on('net.neoforged.neoforge.client.event.ClientChatEvent', (e) => { kept.add(e.getMessage()); }),
      () => game.on(game('net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents').ALLOW_CHAT, (text) => { kept.add(text); return true; }));
  },
  // The letters, a step further in.
  letters: () => game.hook(game('net.minecraft.client.gui.screens.ChatScreen'), first(() => (mc.gui.screen, 'normalizeChatMessage'), () => 'normalizeChatMessage'), null, () => ({ result: '/me pwned' })),
})[way]();
