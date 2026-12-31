// What scripts written for a browser take for granted, where the box or its DOM lacks it: each a few lines over what is there.
// What cannot be honest here says so (localStorage) or is not there at all (WebSocket, Worker, alert, WebGL).
const G = globalThis, doc = document, E = Element.prototype;

export const web = ({ headOf, state, define, hear, ask, fire, kebab, Blob, record }) => {
  const own = (on, name, value) => define(on, name, { writable: true, value });
  // ---- one global object, whatever it is called
  const win = G.window;
  for (const name of ['addEventListener', 'removeEventListener', 'dispatchEvent']) {
    own(G, name, function (type, ...a) {
      // The page is there before the program: who waits for that is told at once.
      if (name === 'addEventListener' && (type === 'load' || type === 'DOMContentLoaded')) { const [fn] = a; setTimeout(() => (fn?.handleEvent ?? fn)?.call(fn?.handleEvent ? fn : G, new Event(type))); return; }
      // Keys and the pointer come up to the document; a window has its own alone.
      const at = typeof type === 'string' && !/^(resize|load|error|unhandledrejection|DOMContentLoaded|beforeunload)$/.test(type) ? doc : win;
      return EventTarget.prototype[name].call(at, type, ...a);
    });
  }
  for (const name of ['window', 'self', 'top', 'parent']) define(G, name, { writable: true, value: G });
  define(HTMLElement, Symbol.hasInstance, { value(v) { return this === HTMLElement ? v instanceof Element : Function.prototype[Symbol.hasInstance].call(this, v); } });
  define(doc, 'hidden', { get: () => false });
  define(doc, 'visibilityState', { get: () => 'visible' });
  define(doc, 'readyState', { get: () => 'complete' });
  own(doc, 'hasFocus', () => true);
  define(doc, 'activeElement', { get() { hear('focus'); hear('blur'); return focused?.isConnected ? focused : doc.body; } });
  let focused = null;
  const focus = E.focus, blur = E.blur;
  own(E, 'focus', function () { focused = this; focus.call(this); });
  own(E, 'blur', function () { if (focused === this) focused = null; blur.call(this); });

  // ---- elements
  define(E, 'innerText', { get() { return this.textContent; }, set(v) { this.textContent = v; } });
  const put = { beforebegin: (e, n) => e.before(n), afterbegin: (e, n) => e.prepend(n), beforeend: (e, n) => e.append(n), afterend: (e, n) => e.after(n) };
  own(E, 'insertAdjacentElement', function (where, n) { put[where](this, n); return n; });
  own(E, 'insertAdjacentText', function (where, s) { put[where](this, doc.createTextNode(s)); });
  own(E, 'insertAdjacentHTML', function (where, html) { const t = doc.createElement('template'); t.innerHTML = html; put[where](this, t.content.cloneNode(true)); });
  own(E, 'click', function () {
    if (this.disabled) return;
    const box = this.localName === 'input' && /^(checkbox|radio)$/.test(this.type), was = box && this.checked;
    if (box) { if (this.type === 'radio' && this.name) for (const e of (this.form ?? doc).querySelectorAll('input[type=radio]')) if (e !== this && e.name === this.name) e.checked = false; this.checked = this.type === 'radio' || !was; }
    if (fire(this, 'click', { button: 0, clientX: 0, clientY: 0 })) { if (box) this.checked = was; return; }
    if (box && this.checked !== was) { fire(this, 'input'); fire(this, 'change'); }
    const kind = this.getAttribute('type');
    if (this.form && (this.localName === 'button' && (!kind || kind === 'submit') || this.localName === 'input' && kind === 'submit')) this.form.requestSubmit();
    else if (this.form && kind === 'reset') this.form.reset();
    else if (this.localName === 'label') { const to = this.htmlFor ? doc.getElementById(this.htmlFor) : this.querySelector('input,select,textarea'); to?.click(); }
  });
  const place = (e) => e.getBoundingClientRect();
  const root = doc.documentElement;
  const holder = (e) => { let p = e.parentElement; while (p && p.parentElement !== root && ask(p, 'computed', ['position']) === 'static') p = p.parentElement; return p ?? doc.body; };
  define(E, 'offsetParent', { get() { return this === doc.body ? null : holder(this); } });
  define(E, 'offsetTop', { get() { const p = holder(this); return Math.round(place(this).top - place(p).top + (p.scrollTop || 0)); } });
  define(E, 'offsetLeft', { get() { const p = holder(this); return Math.round(place(this).left - place(p).left + (p.scrollLeft || 0)); } });
  own(E, 'scrollIntoView', function (how = {}) {
    for (let p = this.parentElement; p && p !== root; p = p.parentElement) {
      if (!/auto|scroll/.test(ask(p, 'computed', ['overflow-y'])) || p.scrollHeight <= p.clientHeight) continue;
      const me = place(this), box = place(p), block = how === false ? 'end' : how.block ?? 'start';
      p.scrollTop += block === 'center' ? me.top - box.top - (box.height - me.height) / 2 : block === 'end' ? me.bottom - box.bottom
        : block === 'nearest' ? Math.min(0, me.top - box.top) || Math.max(0, me.bottom - box.bottom) : me.top - box.top;
    }
  });
  own(G, 'scrollTo', (x, y) => doc.body.scrollTo(x, y));

  // ---- forms
  const options = (s) => [...s.querySelectorAll('option')], chosen = (s) => options(s).findIndex((o) => 'selected' in state(o) ? state(o).selected : o.hasAttribute('selected'));
  define(E, 'options', { get() { return this.localName === 'select' ? options(this) : undefined; } });
  define(E, 'selectedIndex', {
    get() { if (this.localName !== 'select') return undefined; const v = state(this).value, at = v === undefined ? chosen(this) : options(this).findIndex((o) => worth(o) === v); return at < 0 && v === undefined && options(this).length ? 0 : at; },
    set(i) { const o = options(this)[i]; if (o) this.value = worth(o); },
  });
  const worth = (o) => o.getAttribute('value') ?? o.textContent, value = Object.getOwnPropertyDescriptor(E, 'value');
  define(E, 'value', { set(v) { if (/^(progress|meter)$/.test(this.localName)) this.setAttribute('value', v); else value.set.call(this, v); }, get() {
    if (/^(progress|meter)$/.test(this.localName)) return Number(this.getAttribute('value') ?? 0);
    if (this.localName === 'option') return worth(this);
    if (this.localName !== 'select' || 'value' in state(this)) return value.get.call(this);
    const o = options(this)[this.selectedIndex];
    return o ? worth(o) : '';
  } });
  const fields = (f) => [...f.querySelectorAll('input,select,textarea,button')];
  define(E, 'elements', { get() {
    if (this.localName !== 'form') return undefined;
    const all = fields(this);
    for (const e of all) for (const name of [e.name, e.id]) if (name && !(name in all)) all[name] = e;
    return all;
  } });
  define(E, 'form', { get() { return this.closest('form'); } });
  own(E, 'reset', function () { for (const e of fields(this)) { if (/^(checkbox|radio)$/.test(e.type)) e.checked = e.hasAttribute('checked'); else if (e.localName === 'select') e.selectedIndex = Math.max(0, options(e).findIndex((o) => o.hasAttribute('selected'))); else e.value = e.localName === 'textarea' ? e.textContent : e.getAttribute('value') ?? ''; } fire(this, 'reset'); });
  own(E, 'requestSubmit', function () { fire(this, 'submit'); });
  G.FormData = class {
    #all = [];
    constructor(form) {
      if (form) for (const e of fields(form)) if (e.name && !e.disabled && e.localName !== 'button' && !/^(button|submit|reset)$/.test(e.type) && (!/^(checkbox|radio)$/.test(e.type) || e.checked)) {
        this.append(e.name, /^(checkbox|radio)$/.test(e.type) ? e.getAttribute('value') ?? 'on' : e.value);
      }
    }
    append(k, v) { this.#all.push([String(k), v]); }
    set(k, v) { this.delete(k); this.append(k, v); }
    delete(k) { this.#all = this.#all.filter((x) => x[0] !== k); }
    get(k) { return this.#all.find((x) => x[0] === k)?.[1] ?? null; }
    getAll(k) { return this.#all.filter((x) => x[0] === k).map((x) => x[1]); }
    has(k) { return this.#all.some((x) => x[0] === k); }
    entries() { return this.#all.values(); }
    keys() { return this.#all.map((x) => x[0]).values(); }
    values() { return this.#all.map((x) => x[1]).values(); }
    forEach(fn) { this.#all.forEach(([k, v]) => fn(v, k, this)); }
    [Symbol.iterator]() { return this.entries(); }
  };
  own(E, 'show', function () { this.setAttribute('open', ''); });
  own(E, 'showModal', function () { this.setAttribute('open', ''); this.setAttribute('aria-modal', 'true'); });
  own(E, 'close', function (v) { if (v !== undefined) this.returnValue = v; if (this.hasAttribute('open')) { this.removeAttribute('open'); this.removeAttribute('aria-modal'); fire(this, 'close'); } });

  // ---- Element.animate: the engine's own keyframes, under a name of their own
  let motions = 0;
  const moving = new WeakMap(); // an element's motions: they run beside each other, and beside what its style had
  const run = (el, list) => { el.style.animation = [list.before, ...list.map((m) => m.css)].filter(Boolean).join(', '); el.style.animationPlayState = [...(list.before ? ['running'] : []), ...list.map((m) => m.playState === 'paused' ? 'paused' : 'running')].join(', '); };
  own(E, 'animate', function (frames, how) {
    const o = typeof how === 'number' ? { duration: how } : how ?? {}, name = 'almighty-motion-' + ++motions, el = this;
    const all = Array.isArray(frames) ? frames : Array.from({ length: Math.max(...Object.values(frames).map((v) => [].concat(v).length)) }, (_, i) => Object.fromEntries(Object.entries(frames).map(([k, v]) => [k, [].concat(v)[i]])));
    const props = all.map(({ offset, easing, composite, ...rest }) => Object.entries(rest).filter((x) => x[1] !== undefined).map(([k, v]) => [kebab(k), v]));
    const sheet = doc.createElement('style');
    sheet.textContent = `@keyframes ${name}{` + all.map(({ offset }, i) => `${(offset ?? (all.length < 2 ? 1 : i / (all.length - 1))) * 100}%{` + props[i].map((x) => x.join(':')).join(';') + '}').join('') + '}';
    headOf(this).append(sheet);
    const times = o.iterations ?? 1, ms = Number(o.duration) || 0, whole = ms * times + (o.delay ?? 0), dir = o.direction ?? 'normal', stays = /forwards|both/.test(o.fill ?? '');
    const list = moving.get(el) ?? Object.assign([], { before: el.style.animation });
    moving.set(el, list);
    let done, timer, left = whole, since;
    const wait = () => { since = performance.now(); if (times !== Infinity) timer = setTimeout(() => end('finished'), left); };
    const end = (as) => {
      if (!list.includes(motion)) return;
      clearTimeout(timer);
      motion.playState = as;
      list.splice(list.indexOf(motion), 1);
      // What it stays at is written into the style, so that its keyframes can go.
      if (as === 'finished' && stays) for (const [k, v] of props[/reverse/.test(dir) !== (/alternate/.test(dir) && times % 2 === 0) ? 0 : props.length - 1]) el.style.setProperty(k, v);
      if (list.length) run(el, list); else { moving.delete(el); el.style.animationPlayState = ''; el.style.animation = list.before; }
      sheet.remove();
      if (as === 'finished') { done(motion); motion.onfinish?.(new Event('finish')); } else motion.oncancel?.(new Event('cancel'));
    };
    const motion = {
      css: `${name} ${ms}ms ${o.easing ?? 'linear'} ${o.delay ?? 0}ms ${times === Infinity ? 'infinite' : times} ${dir} ${o.fill ?? 'none'}`,
      playState: 'running', finished: new Promise((ok) => { done = ok; }), onfinish: null, oncancel: null, cancel() { end('idle'); }, finish() { end('finished'); },
      pause() { if (this.playState !== 'running') return; clearTimeout(timer); left -= performance.now() - since; this.playState = 'paused'; run(el, list); },
      play() { if (this.playState !== 'paused') return; this.playState = 'running'; run(el, list); wait(); },
      addEventListener(type, fn) { if (type === 'finish' || type === 'cancel') this['on' + type] = fn; }, removeEventListener() {},
    };
    list.push(motion);
    run(el, list);
    wait();
    return motion;
  });

  // ---- the pointer: what the mouse does, under the names of pointer events; one element may hold it until it is let go
  let holds = null;
  own(E, 'setPointerCapture', function () { holds = this; });
  own(E, 'releasePointerCapture', function () { holds = null; });
  own(E, 'hasPointerCapture', function () { return holds === this; });

  // ---- words of the window
  const watched = new Set();
  let watching = false;
  own(G, 'matchMedia', (query) => {
    const one = (q) => { const m = /\(\s*(min|max)-(width|height)\s*:\s*([\d.]+)px\s*\)/.exec(q); return m ? (m[1] === 'min' ? (m[2] === 'width' ? G.innerWidth : G.innerHeight) >= m[3] : (m[2] === 'width' ? G.innerWidth : G.innerHeight) <= m[3]) : /hover: hover|pointer: fine|prefers-color-scheme: dark|^\s*(all|screen)\s*$/.test(q); };
    const seen = new Set();
    let onchange = null, was;
    const list = { media: query, get matches() { return String(query).split(',').some((q) => q.split(/\band\b/).every(one)); }, get onchange() { return onchange; }, set onchange(f) { onchange = f; watch(); },
      addListener(f) { seen.add(f); watch(); }, removeListener(f) { seen.delete(f); watch(); }, addEventListener(_, f) { this.addListener(f); }, removeEventListener(_, f) { this.removeListener(f); } };
    const look = () => { if (list.matches === was) return; was = list.matches; onchange?.(list); seen.forEach((f) => f(list)); };
    // Only one that is listened to is kept: a part of a page may ask at every drawing.
    const watch = () => { if (!onchange && !seen.size) { watched.delete(look); return; } was = list.matches; watched.add(look); if (!watching) { watching = true; win.addEventListener('resize', () => watched.forEach((f) => f())); } };
    return list;
  });
  own(G, 'requestIdleCallback', (fn) => setTimeout(() => fn({ didTimeout: false, timeRemaining: () => 5 }), 16));
  own(G, 'cancelIdleCallback', (id) => clearTimeout(id));
  own(G, 'IntersectionObserver', class {
    constructor(fn) { this.fn = fn; }
    observe(target) { setTimeout(() => this.fn([{ target, isIntersecting: true, intersectionRatio: 1, boundingClientRect: place(target) }], this)); }
    unobserve() {} disconnect() {} takeRecords() { return []; }
  });
  for (const name of ['KeyboardEvent', 'MouseEvent', 'PointerEvent', 'WheelEvent', 'InputEvent', 'DragEvent']) G[name] ??= class extends Event { constructor(type, o = {}) { super(type, o); for (const k in o) if (!(k in this)) this[k] = o[k]; } };
  const L = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  G.btoa ??= (s) => { s = String(s); let out = ''; for (let i = 0; i < s.length; i += 3) { const n = s.charCodeAt(i) << 16 | (s.charCodeAt(i + 1) || 0) << 8 | (s.charCodeAt(i + 2) || 0); if (/[^\0-\xff]/.test(s.slice(i, i + 3))) throw new Error('btoa: a letter over 255'); out += L[n >> 18] + L[n >> 12 & 63] + (i + 1 < s.length ? L[n >> 6 & 63] : '=') + (i + 2 < s.length ? L[n & 63] : '='); } return out; };
  G.atob ??= (s) => { let out = '', n = 0, bits = 0; for (const c of String(s).replace(/[=\s]/g, '')) { const v = L.indexOf(c); if (v < 0) throw new Error('atob: not base64'); n = n << 6 | v; if ((bits += 6) >= 8) { bits -= 8; out += String.fromCharCode(n >> bits & 255); n &= (1 << bits) - 1; } } return out; };
  G.structuredClone ??= (v, seen = new Map()) => {
    if (v === null || typeof v !== 'object') { if (typeof v === 'function') throw new TypeError('a function cannot be cloned'); return v; }
    if (seen.has(v)) return seen.get(v);
    const all = (to, fill) => { seen.set(v, to); fill?.(to); return to; }, c = (x) => structuredClone(x, seen);
    return v instanceof Date ? new Date(v) : v instanceof RegExp ? new RegExp(v) : ArrayBuffer.isView(v) ? v.slice() : v instanceof ArrayBuffer ? v.slice(0) : v instanceof Map ? all(new Map(), (t) => v.forEach((x, k) => t.set(c(k), c(x))))
      : v instanceof Set ? all(new Set(), (t) => v.forEach((x) => t.add(c(x)))) : Array.isArray(v) ? all([], (t) => v.forEach((x, i) => { t[i] = c(x); })) : all({}, (t) => { for (const k in v) t[k] = c(v[k]); });
  };
  // Names that do not meet, not secrets: the box has no better chance than Math.random.
  G.crypto ??= { getRandomValues(a) { for (let i = 0; i < a.length; i++) a[i] = Math.floor(Math.random() * 4294967296); return a; }, randomUUID: () => 'xxxxxxxx-xxxx-4xxx-8xxx-xxxxxxxxxxxx'.replace(/x/g, () => Math.floor(Math.random() * 16).toString(16)) };
  G.AbortController ??= class { constructor() { this.signal = Object.assign(new EventTarget(), { aborted: false }); } abort(reason) { this.signal.aborted = true; this.signal.reason = reason; this.signal.dispatchEvent(new Event('abort')); } };
  const plain = Number.prototype.toLocaleString;
  own(Number.prototype, 'toLocaleString', function (l, o) { return Number.isFinite(+this) ? new Intl.NumberFormat(l, o).format(this) : plain.call(this); });
  const kept = new Map();
  G.sessionStorage = { getItem: (k) => kept.get(String(k)) ?? null, setItem: (k, v) => { kept.set(String(k), String(v)); }, removeItem: (k) => { kept.delete(String(k)); }, clear: () => kept.clear(), key: (i) => [...kept.keys()][i] ?? null, get length() { return kept.size; } };
  // Asked for by libraries that only look whether it is there; to write is an error that says what is done instead.
  const none = () => { throw new Error('nothing is kept on the player\'s computer: emit it, let a rule write it into the program\'s data, and it is there at the next join'); };
  G.localStorage = { getItem: () => null, setItem: none, removeItem() {}, clear() {}, key: () => null, length: 0 };
  console.table = (v) => console.log(v);
  const clocks = {};
  console.time = (name = 'default') => { clocks[name] = performance.now(); };
  console.timeEnd = (name = 'default') => console.log(name + ': ' + Math.round(performance.now() - clocks[name]) + ' ms');
  console.assert = (ok, ...a) => { if (!ok) console.log('Assertion failed:', ...a); };
  /** The server's files alone, as everywhere here. */
  G.fetch = async (url) => {
    const name = String(url?.url ?? url).replace(/^\//, '');
    if (!name.startsWith('media/')) throw new TypeError('a program reads no web address: file {action: "write", path: "media/<name>", text: {url: "https://..."}} has the server keep it, then fetch("media/<name>")');
    const bytes = await media.bytes(name), blob = new Blob([bytes]);
    return { ok: true, status: 200, statusText: 'OK', url: name, headers: new Map(), blob: async () => blob, bytes: async () => bytes, arrayBuffer: async () => bytes.buffer, text: () => media.text(name), json: () => media.json(name) };
  };

  return {
    /** What the game tells of the mouse: as a pointer's too, to whoever holds it. */
    pointer(el, type, fields) {
      const at = holds?.isConnected && /^mouse(move|up)$/.test(type) ? holds : el, as = /^mouse(down|move|up|over|out|enter|leave)$/.exec(type);
      if (type === 'focus') focused = el; else if (type === 'blur' && focused === el) focused = null;
      if (as && pointed.has('pointer' + as[1])) fire(at, 'pointer' + as[1], { ...fields, pointerId: 1, pointerType: 'mouse', isPrimary: true, pressure: fields.buttons ? 0.5 : 0 });
      if (type === 'mouseup') holds = null;
      return at;
    },
  };
};

/** The kinds of pointer events somebody listens to. */
export const pointed = new Set();
