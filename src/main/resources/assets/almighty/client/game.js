// The `game` part of a program: the body of a function of `call` (BoxPart.js). An object of the running game looks like
// an object of JavaScript: o.field, o.field = v, o.method(...), new Class(...), for (const x of list), array[i]. Below
// the door itself stand the helpers for events, settings, commands, screens and keys: each is a few lines through the
// same door, and shows how to go past it.
// A program holds thousands of them in its 32 MiB (Box.MAX_HANDLES), so each is as small as can be: a Proxy over one shared
// target, with its handle for the traps. `this` is the handle; under '.name' it remembers that name is a method.
const target = function () {};
class GameObject extends call.Handle {
  get(t, n) {
    if (n === Symbol.iterator) return () => call('list', this)[Symbol.iterator]();
    if (n === Symbol.toPrimitive) return () => call('call', this, 'toString', []);
    if (typeof n === 'symbol' || n === 'then' || n === 'toJSON') return undefined;
    if (!this['.' + n]) {
      const v = call('get', this, n);
      if (typeof v !== 'object' || !v?.method) return v; // an object of the game is a 'function'
      this['.' + n] = true;
    }
    return (...a) => call('call', this, n, a);
  }
  set(t, n, v) { call('set', this, n, v); return true; }
  apply() { throw new Error(call('call', this, 'toString', []) + ' is an object, not a method'); }
  construct(t, a) { return Object(call('new', this, a)); }
  has() { return true; }
  // What would change the shared target.
  defineProperty() { return false; }
  preventExtensions() { return false; }
  setPrototypeOf() { return false; }
}
call.Handle = GameObject;
call.wrap = (handle) => new Proxy(target, handle);

const game = (name) => call('class', name);                     // a class of the game, a mod or the JDK's plain data
game.look = (o) => call('look', o);                              // what an object or a class has
game.raw = (o, n, ...a) => call('raw', o, n, a);                 // a call whose answer stays Java's own object, even a number
game.like = (o, v) => call('like', o, v);                        // v as a Java object of the same type as o
game.as = (type, fn) => call('as', type, fn);                    // a function as an object of that interface, or of what that array holds
game.read = (o, ...paths) => call('read', o, paths);              // several values in one go: game.read(player, 'getHealth()', 'position().x')
game.table = (list, ...paths) => call('table', list, paths);     // the same of every element: rows; '' is the element itself
const Bytes = Uint8Array, viewed = (v) => v instanceof ArrayBuffer ? new Bytes(v) : new Bytes(v.buffer, v.byteOffset, v.byteLength);
const taken = (r) => {                                            // a large one comes piece by piece: in one go its text would not fit into the program's memory
  if (r instanceof Bytes) return r;
  const all = new Bytes(r[1]);
  for (let i = 0; i < all.length;) { const p = call('piece', r[0], i); all.set(p, i); i += p.length; }
  return all;
};
game.bytes = (o, ...at) => taken(call('bytes', o, ...at));       // an image (RGBA, by rows), an array of numbers or a stream as Uint8Array; of an image also a part: x, y, width, height
game.png = async (image, side = 1008) => taken(await call('png', image, side)); // a promise of an image as a PNG file, its longer side at most that many pixels; the image is read at once and may be closed
game.paint = (o, bytes, ...at) => {                              // RGBA bytes into an image, or a part of it; its texture shows them after upload()
  const [x, y, w, h] = call('part', o, ...at), b = ArrayBuffer.isView(bytes) || bytes instanceof ArrayBuffer ? viewed(bytes) : [];
  if (b.length !== 4 * w * h) throw new RangeError(`paint takes ${4 * w * h} bytes for ${w} x ${h} pixels: red, green, blue, alpha of each`);
  const rows = Math.max(1, Math.floor((1 << 20) / (4 * w)));
  for (let i = 0; i < h; i += rows) { const n = Math.min(rows, h - i); call('paint', o, b.subarray(4 * w * i, 4 * w * (i + n)), x, y + i, w, n); }
};
game.close = (image) => { call('close', image); };                // gives back the memory of an image your call made: do it with every screenshot
game.shot = async () => {                                        // the last frame as an image of your own: game.close it. 1.21.1 answers at once, later versions a frame later
  const S = game('net.minecraft.client.Screenshot'), old = maybe(() => game.mc.getMainRenderTarget()), target = old ?? game.mc.gameRenderer.mainRenderTarget();
  try { return S.takeScreenshot(target); } catch (e) { if (!/takes other values/.test(e.message)) throw e; }
  return new Promise((ok) => S.takeScreenshot(target, ok));
};
game.atEnd = (o, n, ...a) => { call('atEnd', o, n, a); };        // a call to make when the program ends
// In the game's own method: before(self, ...args) gives nothing, a list of new arguments or {result: value} to leave the method out,
// after(result, self, ...args) nothing or {result: value}. {result: value} in place of a function answers without asking the program.
// It gives a function that takes the hook away; the program's end does too.
game.hook = (where, name, before, after) => { const h = call('hook', where, name, before ?? null, after ?? null); return () => { call('unhook', h); }; };
// A class of the game with functions in place of its methods: {name(self, ...args)}; self.super$name(...) is the parent's own.
game.extend = (type, methods) => call('extend', type, methods);
const maybe = (f) => { try { return f(); } catch { return null; } };
const has = (name) => maybe(() => game(name));
// Asked for at their first use: a program that never touches the game costs it nothing.
const once = (f) => { let v; return () => v === undefined ? v = f() : v; };
const MC = once(() => game('net.minecraft.client.Minecraft').getInstance());
const neo = once(() => has('net.neoforged.neoforge.common.NeoForge'));

// ---- events: game.on('net.neoforged...ClientTickEvent$Post', e => ...) or, on Fabric, game.on(ClientTickEvents.END_CLIENT_TICK, mc => ...) ----
game.on = (event, fn) => {
  if (typeof event === 'string') event = game(event);
  if (neo()) {
    const bus = neo().EVENT_BUS, listener = game.as(game('java.util.function.Consumer'), fn);
    bus.addListener(game('net.neoforged.bus.api.EventPriority').NORMAL, false, event, listener);
    game.atEnd(bus, 'unregister', listener);
  } else {
    event.register(game.as(event.handlers, fn)); // a listener whose program has ended does nothing
  } };

// ---- settings: the game's by their names in options.txt, a NeoForge mod's as 'modid/file/path.to.value' ----
// They change in memory only: the player's file keeps the player's own values, and those come back when the program ends.
const plain = (v) => typeof v === 'function' ? String(v) : v;
const JSON_OPS = () => game('com.mojang.serialization.JsonOps').INSTANCE;
const vanilla = once(() => new Map(call('options')));
const option = (v) => ({
  get: () => JSON.parse(String(game.raw(game.raw(v.codec(), 'encodeStart', JSON_OPS(), game.raw(v, 'get')), 'getOrThrow'))),
  set: (to) => v.set(game.raw(game.raw(v.codec(), 'parse', JSON_OPS(), game('com.google.gson.JsonParser').parseString(JSON.stringify(to))), 'getOrThrow')),
});
const inConfig = (v) => ({
  get: () => plain(v.get()),
  set: (to) => {
    // NeoForge keeps the old value till then, and a program's does not last so long.
    if (String(maybe(() => v.getSpec().restartType()) ?? 'NONE') !== 'NONE') throw new Error('this setting takes effect at a restart only: the player changes it in the mod\'s own settings');
    to = game.like(game.raw(v, 'get'), to); call('keep', v, 'get', 'set', null); v.set(to);
  },
});
const configs = once(() => has('net.neoforged.fml.config.ModConfigs'));
const fileOf = (c) => c.getFileName().replace(/.*\//, '').replace('.toml', '');
// Only the one asked for is looked up: a pack has thousands.
const find = (name) => {
  const v = vanilla().get(name);
  if (v) return option(v);
  const [mod, file, path] = name.split('/');
  if (path && configs()) for (const c of configs().getModConfigs(mod)) {
    const spec = fileOf(c) === file ? c.getSpec() : null, value = spec && maybe(() => spec.isLoaded()) ? maybe(() => spec.getValues().get(path)) : null;
    if (value && maybe(() => value.getPath())) return inConfig(value);
  }
  throw new Error('no setting ' + name + '; game.settings("part of a name") lists the game\'s, game.settings("modid/") a mod\'s');
};
game.settings = (part = '') => {
  const names = [...vanilla().keys()], mod = part.split('/')[0];
  const walk = (values, at) => { for (const [key, path, inside] of game.table(values.valueMap().entrySet(), 'getKey()', 'getValue().getPath()', 'getValue().valueMap()')) {
    if (path) names.push(at + key);
    else if (inside) walk(maybe(() => values.valueMap().get(key)), at + key + '.');
  } };
  if (part.includes('/') && configs()) for (const c of configs().getModConfigs(mod)) {
    const spec = c.getSpec();
    if (maybe(() => spec.isLoaded())) walk(spec.getValues(), mod + '/' + fileOf(c) + '/');
  }
  return names.filter((n) => n.includes(part));
};
game.setting = (name, ...to) => {
  const s = find(name);
  if (to.length) s.set(to[0]);
  return s.get();
};

// ---- the client's own commands, those of mods; a server's are the player's to say ----
game.command = text => {
  const H1 = has('net.neoforged.neoforge.client.ClientCommandHandler');
  if (H1) return H1.runCommand(text);
  const F = game('net.fabricmc.fabric.impl.command.client.ClientCommandInternals');
  // From 26.3 on it is told who asks: the client itself.
  return game.look(F).some((l) => l.includes('executeCommand(String)')) ? F.executeCommand(text) : F.executeCommand(text, MC().player.connection.suggestionsProvider, null); };

// ---- any screen: what is on it, and a hand for it ----
const screen = () => maybe(() => MC().gui.screen()) || maybe(() => MC().screen);
const E = n => has('net.minecraft.client.input.' + n);
game.show = (s) => { const gui = maybe(() => MC().gui.setScreen) ? MC().gui : MC(); gui.setScreen(s); };
const mouse = (x, y, button) => {
  button = game('com.mojang.blaze3d.platform.InputConstants')['MOUSE_BUTTON_' + button.toUpperCase()];
  const M = E('MouseButtonEvent'); return M ? [new M(x, y, new (E('MouseButtonInfo'))(button, 0))] : [x, y, button]; };
const open = () => { const s = screen(); if (!s) throw new Error('no screen is open'); return s; };
game.widgets = () => {                                      // [{text, value, x, y, width, height, active, widget}]
  const out = [], walk = (parent) => {
    for (const [widget, visible, text, value, x, y, width, height, active, inside] of game.table(parent.children(), '', 'visible', 'getMessage().getString()', 'getValue()',
      'getRectangle().left()', 'getRectangle().top()', 'getRectangle().width()', 'getRectangle().height()', 'active', 'children()')) {
      if (visible === false) continue;
      if (text !== null) out.push({ text, ...(value === null ? {} : { value }), x, y, width, height, active: active !== false, widget });
      if (inside) walk(widget);
    }
  };
  walk(open());
  return out;
};
game.click = (what, y, button = 'left') => {                     // by a widget's text, or at a place on the screen
  const s = open();
  let x = what;
  if (typeof what === 'string') {
    const w = game.widgets().find(w => w.text === what) || game.widgets().find(w => w.text.toLowerCase().includes(what.toLowerCase()));
    if (!w) throw new Error('nothing says "' + what + '"; there are ' + game.widgets().map(w => w.text).filter(t => t).join(', '));
    [x, y] = [w.x + w.width / 2, w.y + w.height / 2]; }
  const e = mouse(x, y, button), hit = E('MouseButtonEvent') ? s.mouseClicked(...e, false) : s.mouseClicked(...e);
  s.mouseReleased(...e);
  return hit; };
game.type = text => { const s = open(), Ch = E('CharacterEvent'); for (const c of text) Ch ? s.charTyped(new Ch(c.codePointAt(0))) : s.charTyped(c, 0); };
game.press = (key, down) => {                               // 'key.inventory' in the world; in a screen a key by its name: 'enter', 'tab', 'a'
  const mapping = game('net.minecraft.client.KeyMapping').ALL.get(key);
  if (mapping) {
    if (down === undefined) { mapping.clickCount = mapping.clickCount + 1; return true; }
    if (down) game.atEnd(mapping, 'setDown', false);
    mapping.setDown(down);
    return true; }
  const code = game('com.mojang.blaze3d.platform.InputConstants').getKey('key.keyboard.' + key).getValue(), K = E('KeyEvent');
  const letter = call('keycode', code), e = K ? [maybe(() => new K(code, letter, 0)) || new K(code, letter, 0, false)] : [code, 0, 0], s = open(), hit = s.keyPressed(...e);
  s.keyReleased(...e);
  return hit; };
// The text a screen draws, for mods that draw their own: a promise of [{text, x, y, width}], taken from the next frame.
game.words = () => new Promise((yes, no) => {
  call('words', true);
  let tries = 0;
  const look = () => { const w = call('words', false); if (w) yes(w.map(([text, x, y, width]) => ({ text, x, y, width }))); else if (!screen()) yes([]); else if (++tries > 100) no(new Error('the screen draws nothing')); else setTimeout(look, 50); };
  setTimeout(look, 50); });

Object.defineProperties(game, { mc: { get: MC }, screen: { get: screen } });
return Object.freeze(game);
