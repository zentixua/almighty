// The box's own words. What is not defined here, by a part or by JavaScript itself does not exist for a program.
// Java answers one question at a time (Box.java): ask({...}) -> {v} | {err} | {ev}, or first {cb} to call a function.
(() => {
  // What a program may replace is taken here first: this file goes on with the engine's own.
  const invoke = java_invoke, { parse, stringify } = JSON, { entries, fromEntries, assign } = Object, list = Array.from, Text = String;
  const Bytes = Uint8Array, unpack = Bytes.fromBase64.bind(Bytes), pack = Function.prototype.call.bind(Bytes.prototype.toBase64);
  for (const n of ['java_invoke', 'quickjs4j_engine', 'Javy', 'plugin', 'console']) delete globalThis[n];

  // Functions Java holds, and Java's objects the program holds. Java says when either is let go.
  const functions = new Map(), objects = new Map(), ids = new WeakMap();
  let nextId = 1, busy = 0;
  // An object of Java's as a part's own JavaScript gets it.
  class Handle {
    #h;
    constructor(h) { this.#h = h; }
    static id(v) { return #h in v ? v.#h : ids.get(v); }
  }

  const enc = (v, part, deep = 0) => {
    if (v === undefined || v === null || typeof v === 'symbol') return null;
    if (typeof v === 'string' || typeof v === 'boolean') return v;
    if (typeof v === 'number') return Number.isFinite(v) ? v : { n: Text(v) };
    if (typeof v === 'bigint') return { i: Text(v) };
    const h = Handle.id(v);
    if (h) return { h };
    if (typeof v === 'function') {
      let id = part.functions.get(v);
      if (!id) { part.functions.set(v, id = nextId++); functions.set(id, { fn: v, part }); }
      return { f: id };
    }
    // Bytes in one piece, whatever kind of numbers they are seen as: the engine's own base64 is the fast way through JSON.
    if (ArrayBuffer.isView(v)) return { b: pack(new Bytes(v.buffer, v.byteOffset, v.byteLength)) };
    if (v instanceof ArrayBuffer) return { b: pack(new Bytes(v)) };
    if (deep > 60) throw new TypeError('nested too deep');
    if (Array.isArray(v)) return list(v, (x) => enc(x, part, deep + 1));
    if (typeof v.toJSON === 'function') return enc(v.toJSON(), part, deep + 1);
    return { o: fromEntries(entries(v).map(([k, x]) => [k, enc(x, part, deep + 1)])) };
  };
  const dec = (v, part) => {
    if (v === null || typeof v !== 'object') return v;
    if (Array.isArray(v)) return v.map((x) => dec(x, part));
    if (v.o) return fromEntries(entries(v.o).map(([k, x]) => [k, dec(x, part)]));
    if (v.n) return Number(v.n);
    if (v.i) return BigInt(v.i);
    if (v.b !== undefined) return unpack(v.b);
    if (v.f) return functions.get(v.f)?.fn;
    if (v.p) return new Promise((ok, no) => promises.set(v.p, { ok, no, part }));
    let o = objects.get(v.h);
    if (!o) {
      o = new part.call.Handle(v.h);
      if (part.call.wrap) o = part.call.wrap(o);
      ids.set(o, v.h);
      objects.set(v.h, o);
    }
    return o;
  };
  // An error for whoever wrote the program: its text and its own lines, without this file's (one engine, one file name).
  const ours = /^\s*at (ask|raw|enc|dec|plain|emit|log|on|timer|setTimeout|setInterval|event|due|run|part|call|native)\b|\(native\)|\(function\.mjs:1:48\)$/;
  const text = (e) => e instanceof Error ? [`${e.name}: ${e.message}`,
    ...String(e.stack ?? '').split('\n').filter((l) => l.trim() && !ours.test(l)).slice(0, 8)].join('\n').replaceAll('function.mjs:', 'line ') : Text(e);
  // A value on its way to the server: JSON, an object of the game as its text.
  const plain = (v) => stringify(v, (k, x) => {
    if (x !== null && (typeof x === 'object' || typeof x === 'function') && ids.has(x)) { try { return Text(x); } catch { return '[object]'; } }
    if (typeof x === 'bigint') return Number(x);
    if (x instanceof Error) return text(x);
    return x instanceof Map ? fromEntries(x) : x instanceof Set ? [...x] : x;
  }) ?? 'null';

  let gone;
  const raw = (m) => {
    gone?.forEach((id) => objects.delete(id));
    const r = parse(invoke('box', 'ask', stringify(m)));
    r.free?.forEach((id) => { const f = functions.get(id); if (f) { functions.delete(id); f.part.functions.delete(f.fn); } });
    // Those let go with this answer may stand in it: they go before the next question.
    gone = r.drop;
    return r;
  };
  const ask = (m) => {
    let r = raw(m);
    while (r.cb) {
      let answer;
      try {
        const { fn, part } = functions.get(r.cb);
        const v = fn(...r.a.map((x) => dec(x, part)));
        answer = { ret: enc(watch(v) ? null : v, part) };
      } catch (e) { answer = { err: text(e) }; }
      r = raw(answer);
    }
    if (r.err !== undefined) throw new Error(r.err);
    return r;
  };
  const end = (e) => ask({ end: text(e) });
  // An async function's run: its error ends the program like any other's.
  const watch = (v) => { if (!(v instanceof Promise)) return false; busy++; v.then(() => busy--, end); return true; };

  const handlers = new Map(), promises = new Map(), timers = new Map();
  const merge = (t, p) => {
    if (p === null || typeof p !== 'object' || Array.isArray(p)) return p;
    if (t === null || typeof t !== 'object' || Array.isArray(t)) t = {};
    for (const [k, v] of entries(p)) if (v === null) delete t[k]; else t[k] = merge(t[k], v);
    return t;
  };
  const on = (event, fn) => {
    if (typeof fn !== 'function') throw new TypeError('on(event, fn): fn is not a function');
    event = Text(event);
    if (!handlers.has(event)) { ask({ on: event }); handlers.set(event, []); }
    handlers.get(event).push(fn);
  };
  const emit = (v) => ask({ emit: plain(v) }).v;
  const log = (...a) => { ask({ log: a.map((x) => typeof x === 'string' ? x : plain(x)).join(' ') }); };
  const console = { log, info: log, warn: log, error: log, debug: log };
  const begun = Date.now(), performance = { now: () => Date.now() - begun };
  const timer = (fn, ms, args, every) => {
    ms = Math.max(0, Number(ms) || 0);
    timers.set(nextId, { fn, args, at: Date.now() + ms, every: every ? Math.max(1, ms) : 0 });
    return nextId++;
  };
  const setTimeout = (fn, ms, ...args) => timer(fn, ms, args, false);
  const setInterval = (fn, ms, ...args) => timer(fn, ms, args, true);
  const clearTimeout = (id) => { timers.delete(id); }, clearInterval = clearTimeout;
  assign(globalThis, { on, emit, console, performance, setTimeout, setInterval, clearTimeout, clearInterval });

  const event = ([name, ...args]) => {
    if (name === 'promise') {
      const [id, v, err] = args, p = promises.get(id);
      promises.delete(id);
      if (err === null) p.ok(dec(v, p.part)); else p.no(new Error(err));
    } else if (name === 'call') {
      const f = functions.get(args[0]);
      if (f) watch(f.fn(...args[1].map((x) => dec(x, f.part))));
    } else {
      if (name === 'data') args = [globalThis.data = merge(globalThis.data, parse(args[0]))];
      else args = args.map((x) => dec(x, host));
      for (const fn of handlers.get(name) ?? []) watch(fn(...args));
    }
  };
  const due = () => {
    const now = Date.now();
    for (const [id, t] of [...timers]) if (t.at <= now && timers.has(id)) {
      if (t.every) t.at = now + t.every; else timers.delete(id);
      watch(t.fn(...t.args));
    }
  };

  const part = (name) => {
    const p = { functions: new Map() };
    const call = (op, ...args) => dec(ask({ part: name, op: Text(op), a: args.map((x) => enc(x, p)) }).v, p);
    p.call = assign(call, { Handle });
    return p;
  };
  const host = part('');
  const start = {
    part(name, js) {
      const p = part(name), made = js(p.call);
      globalThis[name] = made !== undefined ? made
        : new Proxy({}, { get: (t, op) => typeof op === 'string' && op !== 'then' ? (...a) => p.call(op, ...a) : undefined });
    },
    // One run for the program's whole life, which asks for its turns: a run of its own for each turn leaves about 1.8 KB
    // behind in the box's memory, and 16 MiB fill within minutes.
    async run(data, main) {
      globalThis.data = data;
      let rounds = 0;
      busy++;
      main().then((v) => { busy--; ask({ done: plain(v) }); }).catch(end);
      for (;;) {
        // Promises of the program run between its turns; how many wait cannot be asked. An async function that waits for
        // nothing we know of is probably under way: it gets more steps, and the next turn soon; after some rounds, rarely.
        const under = () => busy > 0 && !timers.size && !promises.size;
        for (let i = 0; i < 32 || i < 1000 && under(); i++) await null;
        let wake = under() ? (++rounds < 50 ? 0 : 1000) : -1;
        if (timers.size) wake = Math.max(0, Math.min(...[...timers.values()].map((t) => t.at)) - Date.now());
        const { ev } = ask({ next: wake });
        if (ev.length) rounds = 0;
        try { ev.forEach(event); due(); } catch (e) { end(e); }
      }
    },
  };
  globalThis.__box = start;
})();
