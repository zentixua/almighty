// The page of a client program: a standard DOM inside its box (Remote DOM, unchanged), whose changes go out as records, with
// Preact and htm over it. Written here is what Remote DOM leaves to its user: events, live properties, sizes, canvas, drag
// and drop, item slots. Java's side: client/page/Page.java. Bundled by `npm run build`; the box runs the bundle.
import '@remote-dom/core/polyfill';
import '@remote-dom/core/polyfill/hooks';
import { remoteId, setRemoteId, connectRemoteNode } from '@remote-dom/core/elements';
import { h, render, Fragment, createContext } from 'preact';
import * as hooks from 'preact/hooks';
import htm from 'htm';

const G = globalThis, doc = document, E = Element.prototype;
const define = (on, name, d) => Object.defineProperty(on, name, { configurable: true, ...d });

// Records: [0 insert, parent, node, index], [1 remove, parent, index], [2 text, node, text], [3 attribute, element, name,
// value] are Remote DOM's; [4 call, element, method, args], [5 listen, type], [6 canvas, element, operations] are ours.
let call, out = [];
const cuts = new Set(); // canvases with an open record: later drawing goes after what is flushed
const LONGEST = 400_000;
const flush = () => {
  for (const some of [waiting, gone]) for (const el of some) if (el.isConnected) release(el);
  if (out.some((r) => r[0] === 0 && FIELD.test(JSON.stringify(r[2])))) again();
  for (const cut of cuts) cut();
  cuts.clear();
  const all = out;
  out = [];
  for (let i = 0; i < all.length;) {
    const part = [];
    for (let n = 0; i < all.length && (!n || n < LONGEST); i++) { const s = JSON.stringify(all[i]); part.push(s); n += s.length; }
    call('dom', `[${part}]`, i >= all.length);
  }
};
// What the page refuses ends the program, as an error in a handler does.
const record = (r) => { if (!out.length) Promise.resolve().then(flush).catch((e) => setTimeout(() => { throw e; })); out.push(r); };
const live = new WeakMap(); // what an element holds beside its attributes
const state = (el) => { let s = live.get(el); if (!s) live.set(el, s = {}); return s; };
// The game knows the elements that are in the page. What is set or drawn outside of it waits until it is there. Of those that
// were there and went (a chart draws once more as it is destroyed) only the last few are kept waiting.
const waiting = new Set(), gone = new Set(), KEPT = 32, WAITS = 5000;
const release = (el) => { waiting.delete(el); gone.delete(el); const s = state(el), all = s.waits; s.waits = null; s.shown = true; all?.forEach(record); };
const about = (el, r) => {
  const s = state(el);
  if (el.isConnected) { if (!s.shown || s.waits) release(el); record(r); return; }
  if (!s.shown) waiting.add(el);
  else if (!gone.has(el)) {
    gone.add(el);
    if (gone.size > KEPT) { const [first] = gone; gone.delete(first); state(first).waits = null; }
  }
  if ((s.waits ??= []).push(r) > WAITS) { s.waits = null; if (!s.shown) throw new Error('a ' + el.localName + ' that is not in the page is changed for ever: put it in the page first'); }
};
// A field that comes back is a new one to the game: it is told what the field holds.
const FIELD = /"element":"(input|textarea|select|option)"/;
const again = () => {
  for (const tag of ['input', 'textarea', 'select', 'option']) for (const el of doc.body.querySelectorAll(tag)) {
    const s = live.get(el);
    if (s?.shown) for (const name of ['value', 'checked', 'selected']) if (name in s) record([4, remoteId(el), '=' + name, [name === 'value' ? String(s[name] ?? '') : s[name]]]);
  }
};
const tell = (el, name, args = []) => about(el, [4, remoteId(el), name, args]);
const NOWHERE = { x: 0, y: 0, width: 0, height: 0, top: 0, left: 0, right: 0, bottom: 0 };
const ask = (el, name, args = []) => {
  if (!el.isConnected) return name === 'computed' ? '' : name === 'getBoundingClientRect' ? { ...NOWHERE } : 0;
  flush();
  return call('ask', remoteId(el), name, args);
};

// ---- events: the game names the element by the ids from the root down; target, bubbling and listeners are the box's own
const POINTER = ['mousedown', 'mousemove', 'mouseup'], heard = new Set(), listen = EventTarget.prototype.addEventListener;
const hear = (type) => { if (!heard.has(type)) { heard.add(type); record([5, type]); } };
EventTarget.prototype.addEventListener = function (type, fn, options) {
  if (this instanceof Node) { if (/^dr(ag|op)/.test(type)) POINTER.forEach(hear); else hear(type); }
  return listen.call(this, type, fn, options);
};
for (const type of ['click', 'dblclick', ...POINTER, 'mouseenter', 'mouseleave', 'mouseover', 'mouseout', 'wheel', 'input', 'change', 'focus', 'blur',
  'keydown', 'keyup', 'submit', 'scroll', 'load', 'error', 'contextmenu', 'dragstart', 'drag', 'dragenter', 'dragover', 'dragleave', 'drop', 'dragend',
  'transitionend', 'animationend']) {
  const key = 'on' + type;
  define(E, key, {
    get() { return state(this)[key] ?? null; },
    set(fn) {
      const s = state(this);
      if (s[key]) this.removeEventListener(type, s[key]);
      s[key] = fn;
      if (fn) this.addEventListener(type, fn);
    },
  });
}
const find = (path) => {
  let n = doc.body;
  for (const id of path) {
    if (remoteId(n) === id) continue;
    for (n = n.firstChild; n && remoteId(n) !== id;) n = n.nextSibling;
    if (!n) return null;
  }
  return n;
};
const fire = (el, type, fields = {}) => {
  if ('value' in fields) state(el).value = fields.value;
  if ('checked' in fields) state(el).checked = fields.checked;
  const e = new Event(type, { bubbles: !/^(focus|blur|mouseenter|mouseleave|load|scroll)$/.test(type), cancelable: true });
  for (const k in fields) if (!(k in e)) e[k] = fields[k];
  if (/^dr(ag|op)/.test(type)) e.dataTransfer = carried;
  el.dispatchEvent(e);
};
const happened = ({ path, type, ...fields }) => {
  if (type === 'resize') {
    [G.innerWidth, G.innerHeight] = [fields.width, fields.height];
    G.dispatchEvent?.(new Event('resize'));
    return;
  }
  const el = find(path);
  if (el) { fire(el, type, fields); drag(type, el, fields); }
};

// ---- drag and drop, which the engine does not have: made of the mouse in the standard's order. The dragged item follows the pointer.
const carried = { data: {}, setData(type, v) { this.data[type] = String(v); }, getData(type) { return this.data[type] ?? ''; }, effectAllowed: 'all', dropEffect: 'move' };
let from = null, over = null, ghost = null, start;
const drag = (type, el, f) => {
  if (type === 'mousedown' && !f.button) {
    from = el.closest('[draggable=true]');
    over = ghost = null;
    start = [f.clientX, f.clientY];
  } else if (type === 'mousemove' && from) {
    if (!ghost) {
      if (Math.hypot(f.clientX - start[0], f.clientY - start[1]) < 4) return;
      carried.data = {};
      ghost = doc.createElement('div');
      const item = from.querySelector('item');
      if (item) { const copy = item.cloneNode(true); copy.setAttribute('style', 'width:32px;height:32px'); ghost.append(copy); }
      doc.body.append(ghost);
      fire(from, 'dragstart', f);
    }
    ghost.setAttribute('style', `position:fixed;left:${f.clientX - 16}px;top:${f.clientY - 16}px;z-index:9999;pointer-events:none`);
    if (over !== el) { if (over) fire(over, 'dragleave', f); over = el; fire(el, 'dragenter', f); }
    fire(from, 'drag', f);
    fire(el, 'dragover', f);
  } else if (type === 'mouseup' && from) {
    const was = from;
    from = null;
    if (!ghost) return;
    ghost.remove();
    ghost = null;
    fire(el, 'drop', f);
    fire(was, 'dragend', f);
  }
};

// ---- properties of elements
for (const name of ['value', 'checked', 'selected', 'scrollTop', 'scrollLeft', 'disabled', 'hidden']) {
  const scroll = name.startsWith('scroll');
  define(E, name, {
    get() {
      const s = live.get(this);
      if (s && name in s) return s[name];
      return scroll ? ask(this, name) : name === 'value' ? this.getAttribute(name) ?? '' : this.hasAttribute(name);
    },
    set(v) {
      if (!scroll) state(this)[name] = v;
      if (name === 'disabled' || name === 'hidden') this.toggleAttribute(name, !!v);
      else tell(this, '=' + name, [name === 'value' ? String(v ?? '') : v]);
    },
  });
}
for (const name of ['src', 'type', 'title', 'placeholder', 'name', 'htmlFor', 'draggable', 'min', 'max', 'step', 'rows', 'alt']) {
  const attribute = name === 'htmlFor' ? 'for' : name;
  define(E, name, { get() { return this.getAttribute(attribute) ?? ''; }, set(v) { this.setAttribute(attribute, v); } });
}
for (const name of ['clientWidth', 'clientHeight', 'offsetWidth', 'offsetHeight', 'scrollWidth', 'scrollHeight']) define(E, name, { get() { return ask(this, name); } });
E.getBoundingClientRect = function () { return ask(this, 'getBoundingClientRect'); };
for (const name of ['focus', 'blur', 'scrollTo', 'scrollBy']) E[name] = function (...a) { tell(this, name, a); };
E.getRootNode = () => doc;
E.closest ??= function (selector) { for (let n = this; n instanceof Element; n = n.parentNode) if (n.matches(selector)) return n; return null; };
const kebab = (k) => k.startsWith('--') ? k : k.replace(/[A-Z]/g, (c) => '-' + c.toLowerCase()).replace(/^(webkit|moz|ms)-/, '-$1-');
const declared = (el) => new Map((el.getAttribute('style') ?? '').split(/;(?![^(]*\))/).filter((x) => x.includes(':'))
  .map((x) => [x.slice(0, x.indexOf(':')).trim(), x.slice(x.indexOf(':') + 1).trim()]));
const declare = (el, name, v) => {
  const all = declared(el);
  if (v === null || v === undefined || v === '') all.delete(name); else all.set(name, String(v));
  el.setAttribute('style', [...all].map((x) => x.join(':')).join(';'));
};
const STYLE = {
  setProperty: (el) => (name, v) => declare(el, name, v),
  removeProperty: (el) => (name) => declare(el, name, null),
  getPropertyValue: (el) => (name) => declared(el).get(name) ?? '',
  cssText: (el) => el.getAttribute('style') ?? '',
};
define(E, 'style', {
  get() {
    return state(this).style ??= new Proxy(this, {
      get: (el, k) => typeof k !== 'string' ? undefined : Object.hasOwn(STYLE, k) ? STYLE[k](el) : declared(el).get(kebab(k)) ?? '',
      set: (el, k, v) => { if (k === 'cssText') el.setAttribute('style', v); else declare(el, kebab(k), v); return true; },
    });
  },
  set(v) { this.setAttribute('style', v); },
});
G.getComputedStyle = (el) => new Proxy({}, {
  get: (_, k) => typeof k !== 'string' ? undefined : k === 'getPropertyValue' ? (n) => ask(el, 'computed', [n]) : ask(el, 'computed', [kebab(k)]),
});

// ---- canvas 2D: drawing is recorded, the few questions are asked
const SIZE = { width: 300, height: 150 };
for (const name in SIZE) {
  define(E, name, {
    get() { return Number(this.getAttribute(name) ?? SIZE[name]); },
    set(v) { this.setAttribute(name, v); if (this.localName === 'canvas') state(this).context?.reset(); },
  });
}
E.getContext = function (kind) { return this.localName === 'canvas' && kind === '2d' ? (state(this).context ??= context(this)).api : null; };
const FRESH = { fillStyle: '#000000', strokeStyle: '#000000', lineWidth: 1, font: '10px sans-serif', textAlign: 'start', textBaseline: 'alphabetic', globalAlpha: 1,
  globalCompositeOperation: 'source-over', lineCap: 'butt', lineJoin: 'miter', lineDashOffset: 0, shadowBlur: 0, shadowColor: 'rgba(0,0,0,0)', shadowOffsetX: 0,
  shadowOffsetY: 0, miterLimit: 10, imageSmoothingEnabled: true, filter: 'none', dash: [] };
let paints = 0;
const widths = new Map();
const context = (canvas) => {
  let ops = null, now = { ...FRESH }, stack = [];
  const cut = () => { ops = null; };
  const draw = (op) => {
    if (!ops) { about(canvas, [6, remoteId(canvas), ops = []]); cuts.add(cut); }
    ops.push(op);
    if (ops.length >= 2000) cut();
  };
  const arg = (v) => v?.paint ? { $: v.paint } : v instanceof Element ? { el: remoteId(v) } : v;
  const own = {
    canvas,
    getContextAttributes: () => ({}),
    isPointInPath: () => false,
    getLineDash: () => now.dash,
    setLineDash(d) { now.dash = [...d]; draw(['setLineDash', now.dash]); },
    save() { stack.push({ ...now }); draw(['save']); },
    restore() { now = stack.pop() ?? now; draw(['restore']); },
    measureText(t) {
      const key = now.font + '\n' + t;
      if (!widths.has(key)) { if (widths.size > 4000) widths.clear(); widths.set(key, call('measure', now.font, String(t))); }
      return widths.get(key);
    },
  };
  for (const name of ['createLinearGradient', 'createRadialGradient', 'createConicGradient', 'createPattern']) {
    own[name] = (...a) => {
      const paint = ++paints;
      draw([name, ...a.map(arg), { $new: paint }]);
      return { paint, addColorStop: (at, colour) => draw(['addColorStop', { $: paint }, at, colour]) };
    };
  }
  const api = new Proxy(own, {
    get: (t, k) => k in t ? t[k] : k in now ? now[k] : typeof k === 'string' && k !== 'then'
      ? (t[k] = (...a) => { while (a.length && a.at(-1) === undefined) a.pop(); draw([k, ...a.map(arg)]); }) : undefined,
    set: (_, k, v) => { now[k] = v; draw(['=' + k, arg(v)]); return true; },
  });
  // A size set anew wipes the canvas: what follows is drawn after that, and what waits to be drawn is wiped as well.
  return { api, reset() { cut(); if (!canvas.isConnected) state(canvas).waits = null; now = { ...FRESH }; stack = []; } };
};
G.HTMLCanvasElement = class {};
G.CanvasRenderingContext2D = class {};

// ---- what libraries expect of a browser
const begun = Date.now();
G.performance = { now: () => Date.now() - begun };
G.requestAnimationFrame = (fn) => setTimeout(() => fn(performance.now()), 16);
G.cancelAnimationFrame = (id) => clearTimeout(id);
G.queueMicrotask ??= (fn) => { Promise.resolve().then(fn); };
G.innerWidth = 854;
G.innerHeight = 480;
G.devicePixelRatio = 1;
G.navigator ??= { userAgent: 'almighty', platform: '', language: 'en' };
G.matchMedia = () => ({ matches: false, addEventListener() {}, removeEventListener() {} });
G.ResizeObserver = class {
  constructor(fn) { this.fn = fn; }
  observe(target) { setTimeout(() => this.fn([{ target, contentRect: { width: target.clientWidth, height: target.clientHeight } }], this)); }
  unobserve() {}
  disconnect() {}
};
G.Intl ??= {
  NumberFormat: class {
    constructor(_, options = {}) { this.digits = Math.min(20, options.maximumFractionDigits ?? 3); }
    format(n) {
      const [whole, rest] = String(+Number(n).toFixed(this.digits)).split('.');
      return whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (rest ? '.' + rest : '');
    }
  },
};

// A library asks the window for what a program finds as a name of its own.
for (const name of ['performance', 'requestAnimationFrame', 'cancelAnimationFrame', 'devicePixelRatio', 'matchMedia', 'ResizeObserver', 'getComputedStyle', 'setTimeout', 'clearTimeout']) {
  if (G.window !== G) G.window[name] = G[name];
}

// ---- what a program writes with, beside Preact's own
const html = htm.bind(h), seers = new Set();
/** The live data; the component is drawn again whenever it changes. */
const useData = () => {
  const [, again] = hooks.useState(0);
  hooks.useEffect(() => { const see = () => again((n) => n + 1); seers.add(see); return () => seers.delete(see); }, []);
  return G.data;
};
/** An item slot: `item` as /give writes it, `count`; `drag` is what it carries when dragged, `onDrop(carried)` what it takes. */
const Slot = ({ item, count, drag: load, onDrop, class: more, ...rest }) => h('div', {
  ...rest,
  class: 'slot' + (more ? ' ' + more : ''),
  draggable: load === undefined || load === null ? undefined : 'true',
  onDragStart: (e) => { e.stopPropagation(); e.dataTransfer.setData('slot', JSON.stringify(load ?? null)); },
  onDrop: onDrop && ((e) => { const got = e.dataTransfer.getData('slot'); if (got) { e.stopPropagation(); onDrop(JSON.parse(got)); } }),
}, item ? h('item', { count }, item) : null);
Object.assign(G, hooks, { h, render, Fragment, createContext, html, useData, Slot });

// Java's side calls it once, before the program (Page.js()).
G.almightyPage = (ask_) => {
  call = ask_;
  const wire = { mutate: (all) => all.forEach(record), call() {} };
  setRemoteId(doc.body, 'body');
  setRemoteId(doc.head, 'head');
  connectRemoteNode(doc.body, wire);
  connectRemoteNode(doc.head, wire);
  on('data', () => seers.forEach((see) => see()));
  const show = (where, options = {}) => { flush(); call('show', where, options, happened); };
  return {
    /** The page as a window with the pointer in it. Esc closes it: the event close. */
    window: () => show('window'),
    /** The page over the game's picture, under any window. */
    hud: () => show('hud'),
    /** The page standing in the world: { at: [x, y, z], yaw, pitch, width, height, scale, distance }. */
    world: (options) => show('world', options),
    /** Takes the page away; its elements stay for the next time. */
    hide: () => { call('hide'); },
    /** Adds rules of CSS. */
    style(css) { const s = doc.createElement('style'); s.textContent = css; doc.head.append(s); },
    /** Chart.js: `new (page.chart())(canvas, {...})`. */
    chart() { if (!G.Chart) (0, eval)(call('library')); return G.Chart; },
  };
};
