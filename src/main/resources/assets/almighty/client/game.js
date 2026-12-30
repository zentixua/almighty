// The `game` part of a program: an object of the running game looks like an object of JavaScript. o.field, o.field = v,
// o.method(...), new Class(...), for (const x of list), array[i]. Below the door itself stand the helpers for settings,
// commands, screens and keys: each is a few lines through the same door, and shows how to go past it.
(raw, functions) => {
  const H = Symbol('handle'), C = Symbol('class'), Q = Symbol('question');

  // ---- handles: the objects stay in Java, the program holds a number for each ----
  // What the program was given while it started stays. Of what comes later (an event's objects, frame after frame) the
  // ones used longest ago are let go, never within the turn they came in; hold(object) keeps one for good.
  const LATER = 4096, seen = new Map(), later = new Map();
  let starting = true, turn = 0, turnMarked = false, dead = [];
  const endOfTurn = () => { turnMarked = false; starting = false; turn++;
    if (later.size > LATER) for (const [h, t] of later) { if (later.size <= LATER || t >= turn - 1) break; later.delete(h); seen.delete(h); dead.push(h); } };
  const use = h => { if (later.has(h)) { later.delete(h); later.set(h, turn); } };
  const ask = (op, ...args) => {
    if (!turnMarked) { turnMarked = true; Promise.resolve().then(endOfTurn); }
    if (dead.length > 500) { const d = dead; dead = []; raw('free', d); }
    return raw(op, ...args); };

  // ---- values both ways ----
  const enc = v => {
    if (v === undefined || v === null) return null;
    if (v[H] !== undefined) { use(v[H]); return { h: v[H] }; }
    switch (typeof v) {
      case 'function': return { f: functions.number(v) };
      case 'bigint': return { l: String(v) };
      case 'number': return Number.isFinite(v) ? v : { d: String(v) };
      case 'object': {
        if (Array.isArray(v)) return v.map(enc);
        if (v[Q]) return v[Q];
        const keys = Object.keys(v), out = {};
        const named = keys.length > 0 && keys.every(k => typeof v[k] === 'function' && v[k][H] === undefined);
        for (const k of keys) out[k] = named ? functions.number(v[k]) : enc(v[k]);
        return named ? { i: out } : { o: out }; }
      default: return v; } };
  const dec = v => {
    if (v === null || v === undefined || typeof v !== 'object') return v === undefined ? null : v;
    if (Array.isArray(v)) return v.map(dec);
    if (v.l !== undefined) return BigInt(v.l);
    if (v.d !== undefined) return Number(v.d);
    return object(v.h, v.c); };
  functions.values(dec, enc); // what the game gives a program's function, and what it gives back

  const isMethod = new Set();
  const object = (h, c) => {
    const known = seen.get(h);
    if (known) { use(h); return known; }
    const methods = {}, call = n => (...a) => dec(ask('call', h, n, a.map(enc)));
    const p = new Proxy(function () {}, {
      get: (t, n) => {
        if (n === H) return h;
        if (n === C) return c;
        if (n === Symbol.iterator) return () => dec(ask('list', h))[Symbol.iterator]();
        if (n === Symbol.toPrimitive) return () => dec(ask('call', h, 'toString', []));
        if (n === 'toJSON') return () => '<' + c + '>';
        if (typeof n === 'symbol' || n === 'then') return undefined;
        use(h);
        if (methods[n]) return methods[n];
        if (isMethod.has(c + '.' + n)) return methods[n] = call(n);
        const r = ask('get', h, n);
        if (r && r.m) { isMethod.add(c + '.' + n); return methods[n] = call(n); }
        return dec(r); },
      set: (t, n, v) => { ask('set', h, n, enc(v)); return true; },
      construct: (t, a) => dec(ask('new', h, a.map(enc))),
      has: () => true });
    seen.set(h, p);
    if (!starting) later.set(h, turn);
    return p; };

  // ---- the door ----
  const game = name => dec(ask('class', name));               // a class of the game, a mod or the JDK's plain data
  game.look = o => ask('look', o[H]);                         // what an object or a class has
  game.hold = o => { later.delete(o[H]); return o; };         // never let go of it by itself
  game.raw = (o, n, ...a) => dec(ask('raw', o[H], n, a.map(enc))); // a call whose answer stays Java's own, even a number
  game.as = (type, fn) => dec(ask('as', type[H], enc(fn)));   // a function as an object of that interface, or of what that array holds
  game.atEnd = (o, n, ...a) => { ask('atEnd', o[H], n, a.map(enc)); }; // a call to make when the program ends
  const maybe = f => { try { return f(); } catch (e) { return null; } };
  const has = name => maybe(() => game(name));

  const MC = game('net.minecraft.client.Minecraft').getInstance();
  Object.defineProperty(game, 'mc', { value: MC });
  const neo = has('net.neoforged.neoforge.common.NeoForge');

  // ---- events: game.on('net.neoforged...ClientTickEvent$Post', e => ...) or, on Fabric, game.on(ClientTickEvents.END_CLIENT_TICK, mc => ...) ----
  game.on = (event, fn) => {
    if (typeof event === 'string') event = game(event);
    if (neo) {
      const bus = neo.EVENT_BUS, listener = game.as(game('java.util.function.Consumer'), fn);
      bus.addListener(game('net.neoforged.bus.api.EventPriority').NORMAL, false, event, listener);
      game.atEnd(bus, 'unregister', listener);
    } else {
      event.register(game.as(event.handlers, fn)); // a listener whose program has ended does nothing
    } };

  // ---- settings: the game's by their names in options.txt, a NeoForge mod's as 'modid/file.toml/path.to.value' ----
  // They change in memory only: the player's file keeps the player's own values, and those come back when the program ends.
  const same = (own, v) => {                                  // v as the Java type of the value that is there
    const c = own[C];
    if (c === 'java.lang.Double') return { [Q]: { d: String(v) } };
    if (c === 'java.lang.Long') return BigInt(v);
    if (typeof v === 'string' && c !== 'java.lang.String') return maybe(() => game('java.lang.Enum').valueOf(own.getDeclaringClass(), v)) ?? v;
    return v; };
  const plain = v => v !== null && typeof v === 'function' && v[H] !== undefined ? String(v) : v;
  const JSON_OPS = () => game('com.mojang.serialization.JsonOps').INSTANCE;
  let known = null;
  const all = () => {
    if (known) return known;
    known = new Map();
    const take = (name, option) => { if (option && option[C] === 'net.minecraft.client.OptionInstance') known.set(name, {
      get: () => JSON.parse(String(game.raw(game.raw(option.codec(), 'encodeStart', JSON_OPS(), game.raw(option, 'get')), 'getOrThrow'))),
      set: v => { const to = game.raw(game.raw(option.codec(), 'parse', JSON_OPS(), game('com.google.gson.JsonParser').parseString(JSON.stringify(v))), 'getOrThrow');
        ask('keep', option[H], 'get', 'set', 'value'); option.set(to); } });
      return option; };
    MC.options.processOptions({ process: (name, v) => take(name, v) });
    const configs = has('net.neoforged.fml.config.ModConfigs'), type = has('net.neoforged.fml.config.ModConfig$Type');
    if (configs) for (const t of type.values()) for (const c of configs.getConfigSet(t)) {
      const spec = c.getSpec();
      if (!spec || !spec.isLoaded || !spec.isLoaded()) continue;
      const walk = (values, path) => { for (const [k, v] of values.valueMap()) {
        if (v[C].endsWith('Value')) known.set(c.getModId() + '/' + c.getFileName() + '/' + [...path, k].join('.'), {
          get: () => plain(v.get()),
          set: x => { ask('keep', v[H], 'get', 'set', null); v.set(same(game.raw(v, 'get'), x)); } });
        else walk(v, [...path, k]); } };
      walk(spec.getValues(), []); }
    for (const [, s] of known) Object.freeze(s);
    return known; };
  game.settings = part => [...all().keys()].filter(n => !part || n.includes(part));
  game.setting = (...a) => {
    const s = all().get(a[0]);
    if (!s) throw new Error('no setting ' + a[0] + '; game.settings("part of a name") lists them');
    if (a.length > 1) s.set(a[1]);
    return s.get(); };

  // ---- the client's own commands, those of mods; a server's are the player's to say ----
  game.command = text => {
    const H1 = has('net.neoforged.neoforge.client.ClientCommandHandler');
    if (H1) return H1.runCommand(text);
    const F = has('net.fabricmc.fabric.impl.command.v2.client.ClientCommandInternals') || has('net.fabricmc.fabric.impl.client.command.v2.ClientCommandInternals');
    return F.executeCommand(text); };

  // ---- any screen: what is on it, and a hand for it ----
  const screen = () => maybe(() => MC.gui.screen()) || maybe(() => MC.screen);
  Object.defineProperty(game, 'screen', { get: screen });
  const E = n => has('net.minecraft.client.input.' + n);
  const mouse = (x, y, button) => { const M = E('MouseButtonEvent'); return M ? [new M(x, y, new (E('MouseButtonInfo'))(button, 0))] : [x, y, button]; };
  const open = () => { const s = screen(); if (!s) throw new Error('no screen is open'); return s; };
  game.widgets = () => {                                      // [{text, value, x, y, width, height, active, widget}]
    const out = [], walk = parent => { for (const w of parent.children()) {
      if (maybe(() => w.visible) === false) continue;
      const at = maybe(() => w.getRectangle()), text = maybe(() => w.getMessage().getString());
      if (text !== null) out.push({ text, value: maybe(() => w.getValue()) ?? undefined, x: at.left(), y: at.top(), width: at.width(), height: at.height(), active: maybe(() => w.active) !== false, widget: w });
      if (maybe(() => w.children())) walk(w); } };
    walk(open());
    return out; };
  game.click = (what, y, button = 0) => {                     // by a widget's text, or at a place on the screen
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
    const e = K ? [maybe(() => new K(code, 0, 0)) || new K(code, 0, 0, false)] : [code, 0, 0], s = open(), hit = s.keyPressed(...e);
    s.keyReleased(...e);
    return hit; };
  // The text a screen draws, for mods that draw their own: a promise of [{text, x, y, width}], taken from the next frame.
  game.words = () => new Promise((yes, no) => {
    ask('words', true);
    let tries = 0;
    const look = () => { const w = ask('words', false); if (w) yes(w.map(([text, x, y, width]) => ({ text, x, y, width }))); else if (!screen()) yes([]); else if (++tries > 100) no(new Error('the screen draws nothing')); else setTimeout(look, 50); };
    setTimeout(look, 50); });

  return Object.freeze(game);
}
