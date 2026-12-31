// The page of a client program: a standard DOM inside its box (Remote DOM, unchanged), whose changes go out as records, with
// Preact and htm over it. Written here is what Remote DOM leaves to its user: events, live properties, sizes, canvas, drag
// and drop, item slots. Java's side: client/page/Page.java. Bundled by `npm run build`; the box runs the bundle.
import '@remote-dom/core/polyfill';
import '@remote-dom/core/polyfill/hooks';
import { remoteId, setRemoteId, connectRemoteNode } from '@remote-dom/core/elements';
import { h, render, Fragment, createContext } from 'preact';
import * as hooks from 'preact/hooks';
import htm from 'htm';
import { selectAll, selectOne, is } from 'css-select';
import { sound } from './sound.js';
import { web, pointed } from './web.js';

const G = globalThis, doc = document, E = Element.prototype;
const define = (on, name, d) => Object.defineProperty(on, name, { configurable: true, ...d });

// Records: [0 insert, parent, node, index], [1 remove, parent, index], [2 text, node, text], [3 attribute, element, name,
// value] are Remote DOM's; [4 call, element, method, args], [5 listen, type], [6 canvas, element, operations] are ours.
let call, out = [];
// The program's pages: each a body and a head of its own in the one document; the first is the document's.
const pages = [{ body: doc.body, head: doc.head }];
const everywhere = (what) => pages.flatMap((p) => [...p.body.querySelectorAll(what)]);
const cuts = new Set(); // canvases with an open record: later drawing goes after what is flushed
const LONGEST = 400_000;
const AUDIO = /"element":"audio"/;
let come, audios = false;
// What the engine has no part for is made here of what it has, once one of them came or changed: `progress` and `meter` by a style, the words
// between a textarea's tags as its value, a click on a `summary`.
const MADE = /"element":"(progress|meter|textarea|summary)"|^\[3,"[^"]*","(value|max|min)"/;
const made = () => {
  for (const el of everywhere('progress,meter')) {
    const low = Number(el.getAttribute('min') ?? 0), most = Number(el.getAttribute('max') ?? 1), v = Number(el.getAttribute('value') ?? low);
    const full = Math.round(Math.min(1, Math.max(0, (v - low) / (most - low) || 0)) * 1000) / 10 + '%';
    if (state(el).full !== full) { state(el).full = full; el.style.setProperty('--full', full); }
  }
  for (const el of everywhere('textarea')) if (!('value' in state(el)) && el.textContent) el.value = el.textContent.replace(/^\n/, '');
  if (!opens && everywhere('summary').length) {
    opens = true;
    doc.documentElement.addEventListener('click', (e) => {
      const head = e.target.closest?.('summary');
      if (head && !e.defaultPrevented) { const d = head.parentNode; d.toggleAttribute('open'); d.dispatchEvent(new Event('toggle')); }
    });
    hear('click');
  }
};
let opens = false;
const flush = () => {
  if (!call) return; // the game is not there yet: what was named while this was read goes out with the first page's elements
  if (out.some((r) => (r[0] === 0 || r[0] === 3) && MADE.test(JSON.stringify(r)))) made();
  for (const c of drawn) if (!c.isConnected) { drawn.delete(c); if (state(c).shown && !beside(c)) state(c).shown = false; }
  tidy();
  for (const some of [waiting, gone]) for (const el of some) if (el.isConnected) release(el);
  if (audios || out.some((r) => r[0] === 0 && AUDIO.test(JSON.stringify(r[2])))) { audios = true; Promise.resolve().then(come); }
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
  if (el.localName === 'canvas') beside(el);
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
  for (const tag of ['input', 'textarea', 'select', 'option']) for (const el of everywhere(tag)) {
    const s = live.get(el);
    if (s?.shown) for (const name of ['value', 'checked', 'selected']) if (name in s) record([4, remoteId(el), '=' + name, [name === 'value' ? String(s[name] ?? '') : s[name]]]);
  }
};
const tell = (el, name, args = []) => about(el, [4, remoteId(el), name, args]);
// Canvases and pictures that are not in the page are kept beside it, in the head, where nothing is shown: there they are drawn
// on, loaded and read like any other. So are the last few canvases that left the page, with what they were in unless that is much.
const shelf = doc.createElement('div'), BESIDE = 64, HEAVY = 500, drawn = new Set(), weights = new WeakMap();
let uses = 0;
shelf.setAttribute('style', 'display:none');
const weight = (n) => {
  let w = 1 + (n.nodeType === 1 ? [...n.attributes].reduce((all, a) => all + a.value.length, 0) : n.data?.length ?? 0) / 200;
  for (let c = n.firstChild; c && w <= HEAVY; c = c.nextSibling) w += weight(c);
  return w;
};
const letGo = (root) => {
  for (const c of [root, ...root.querySelectorAll('canvas')]) if (c.localName === 'canvas') { drawn.delete(c); state(c).lost = true; }
  root.remove();
};
// Whether the game knows the element now: one in much that is outside the page waits until that is in it.
const beside = (el) => {
  const s = state(el);
  // Put back into the page it is there anew, blank, and drawn with what was set before.
  if (s.lost && el.isConnected && !shelf.contains(el)) { s.lost = false; s.context?.again(); }
  if (s.lost) throw new Error('this ' + el.localName + ' beside the page was let go, ' + BESIDE + ' others were used since: keep fewer, or set its width anew and begin it again');
  if (el.localName === 'canvas') drawn.add(el);
  s.used = ++uses;
  if (el.isConnected) return true;
  let root = el;
  while (root.parentNode) root = root.parentNode;
  const w = root.nodeType === 1 ? weight(root) : HEAVY + 1;
  if (w > HEAVY) return false;
  if (!shelf.isConnected) doc.head.append(shelf);
  shelf.append(root);
  weights.set(root, w);
  return true;
};
// At the end of a turn: what was made beside the page to be put into it is there by then.
const tidy = () => {
  let kept = 0, all = 0;
  const last = (r) => r.localName === 'canvas' || r.localName === 'img' ? state(r).used : Math.max(0, ...[...r.querySelectorAll('canvas')].map((c) => state(c).used ?? 0));
  const there = [...shelf.childNodes].filter((r) => !state(r).loading); // a picture on its way stays
  if (there.length > BESIDE || there.some((r) => r.firstChild)) for (const [, r] of there.map((r) => [last(r), r]).sort((a, b) => b[0] - a[0])) {
    kept++;
    const much = r.localName === 'canvas' || r.localName === 'img' ? 0 : weights.get(r) ?? 1;
    all += much;
    if (kept > BESIDE || much && all > HEAVY) letGo(r);
  }
};
const NOWHERE = { x: 0, y: 0, width: 0, height: 0, top: 0, left: 0, right: 0, bottom: 0 };
const ask = (el, name, args = []) => {
  if (!el.isConnected) return name === 'computed' ? '' : name === 'getBoundingClientRect' ? { ...NOWHERE } : 0;
  flush();
  // The turn's end may have let it go.
  return el.isConnected ? call('ask', remoteId(el), name, args) : 0;
};

// ---- events: the game names the element by the ids from the root down; target, bubbling and listeners are the box's own
const POINTER = ['mousedown', 'mousemove', 'mouseup'], heard = new Set(), listen = EventTarget.prototype.addEventListener;
const hear = (type) => {
  if (/^pointer/.test(type)) { pointed.add(type); type = type === 'pointercancel' ? 'mouseup' : 'mouse' + type.slice(7); }
  if (!heard.has(type)) { heard.add(type); record([5, type]); } };
EventTarget.prototype.addEventListener = function (type, fn, options) {
  if (this === doc && type === 'DOMContentLoaded') { G.addEventListener(type, fn); return; }
  if (this instanceof Node) { if (/^dr(ag|op)/.test(type)) POINTER.forEach(hear); else hear(type); }
  return listen.call(this, type, fn, options);
};
for (const type of ['click', 'dblclick', ...POINTER, 'mouseenter', 'mouseleave', 'mouseover', 'mouseout', 'wheel', 'input', 'change', 'focus', 'blur',
  'keydown', 'keyup', 'submit', 'scroll', 'load', 'error', 'contextmenu', 'dragstart', 'drag', 'dragenter', 'dragover', 'dragleave', 'drop', 'dragend',
  'transitionend', 'animationend', 'reset', 'close', 'toggle', 'pointerdown', 'pointermove', 'pointerup', 'pointerover', 'pointerout', 'pointerenter', 'pointerleave', 'pointercancel']) {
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
  let n = pages.flatMap((p) => [p.head, p.body]).find((root) => remoteId(root) === path[0]) ?? doc.body;
  for (const id of path) {
    if (remoteId(n) === id) continue;
    for (n = n.firstChild; n && remoteId(n) !== id;) n = n.nextSibling;
    if (!n) return null;
  }
  return n;
};
const fire = (el, type, fields = {}) => {
  if (type === 'load' || type === 'error') { const { naturalWidth, naturalHeight } = fields; Object.assign(state(el), { loading: false, naturalWidth, naturalHeight }); }
  if ('value' in fields) state(el).value = fields.value;
  if ('checked' in fields) state(el).checked = fields.checked;
  const e = new Event(type, { bubbles: !/^(focus|blur|close|toggle|mouseenter|mouseleave|pointerenter|pointerleave|load|scroll)$/.test(type), cancelable: true });
  for (const k in fields) if (!(k in e)) e[k] = fields[k];
  if (/^dr(ag|op)/.test(type)) e.dataTransfer = carried;
  el.dispatchEvent(e);
  return e.defaultPrevented;
};
const happened = ({ path, type, ...fields }) => {
  if (type === 'resize') {
    [G.innerWidth, G.innerHeight] = [fields.width, fields.height];
    G.dispatchEvent?.(new Event('resize'));
    return;
  }
  const el = find(path);
  if (el) { fire(more.pointer(el, type, fields), type, fields); drag(type, el, fields); }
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
      (pages.find((p) => p.body.contains(el)) ?? pages[0]).body.append(ghost);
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
for (const name of ['type', 'title', 'placeholder', 'name', 'htmlFor', 'draggable', 'min', 'max', 'step', 'rows', 'alt']) {
  const attribute = name === 'htmlFor' ? 'for' : name;
  define(E, name, { get() { return this.getAttribute(attribute) ?? ''; }, set(v) { this.setAttribute(attribute, v); } });
}
for (const name of ['clientWidth', 'clientHeight', 'offsetWidth', 'offsetHeight', 'scrollWidth', 'scrollHeight']) define(E, name, { get() { return ask(this, name); } });
E.getBoundingClientRect = function () { return ask(this, 'getBoundingClientRect'); };
for (const name of ['focus', 'blur', 'scrollTo', 'scrollBy']) E[name] = function (...a) { tell(this, name, a); };
E.getRootNode = () => doc;
// The DOM's own selectors know no lists, no :first-child, no [a^=b]: css-select reads them all, over this DOM.
const TREE = {
  isTag: (n) => n.nodeType === 1, getName: (e) => e.localName, getChildren: (n) => n.childNodes, getParent: (n) => n.parentNode?.nodeType === 1 ? n.parentNode : null,
  getSiblings: (n) => n.parentNode ? n.parentNode.childNodes : [n], getText: (n) => n.textContent, getAttributeValue: (e, name) => e.getAttribute(name) ?? undefined, hasAttrib: (e, name) => e.hasAttribute(name),
  prevElementSibling: (n) => { while ((n = n.previousSibling) && n.nodeType !== 1); return n; },
  removeSubsets: (all) => all.filter((n) => !all.some((o) => o !== n && o.contains(n))),
  existsOne: (test, all) => [...all].some((n) => n.nodeType === 1 && (test(n) || TREE.existsOne(test, n.childNodes))),
  findAll: (test, all) => [...all].flatMap((n) => n.nodeType !== 1 ? [] : [...(test(n) ? [n] : []), ...TREE.findAll(test, n.childNodes)]),
  findOne: (test, all) => { for (const n of all) if (n.nodeType === 1) { if (test(n)) return n; const in_ = TREE.findOne(test, n.childNodes); if (in_) return in_; } return null; },
};
const SELECT = { adapter: TREE, xmlMode: false, pseudos: {
  checked: (e) => 'checked' in state(e) ? !!state(e).checked : e.hasAttribute('checked') || 'selected' in state(e) && !!state(e).selected || e.hasAttribute('selected'),
  disabled: (e) => e.hasAttribute('disabled'), enabled: (e) => !e.hasAttribute('disabled') } };
// Most ask for a class, an id or a tag: those the DOM answers itself.
const PLAIN = /^[#.]?[a-z][\w-]*$/i, plainAll = E.querySelectorAll, plainOne = E.querySelector;
for (const on of [E, Object.getPrototypeOf(doc), Object.getPrototypeOf(doc.createDocumentFragment())]) {
  define(on, 'querySelectorAll', { writable: true, value(what) { return PLAIN.test(what) ? plainAll.call(this, what) : selectAll(what, [...this.childNodes], { ...SELECT, context: this.nodeType === 1 ? this : undefined }); } });
  define(on, 'querySelector', { writable: true, value(what) { return PLAIN.test(what) ? plainOne.call(this, what) : selectOne(what, [...this.childNodes], { ...SELECT, context: this.nodeType === 1 ? this : undefined }); } });
}
E.matches = function (what) { return is(this, what, SELECT); };
E.closest = function (selector) { for (let n = this; n instanceof Element; n = n.parentNode) if (n.matches(selector)) return n; return null; };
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
    get() { return Number(this.getAttribute(name) ?? (this.localName === 'img' ? ask(this, name === 'width' ? 'naturalWidth' : 'naturalHeight') : SIZE[name])); },
    set(v) { this.setAttribute(name, v); if (this.localName === 'canvas') { state(this).lost = false; state(this).context?.reset(); } },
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
  // What is asked of it, once all that was drawn before is there.
  const shown = (f) => { known(canvas); flush(); return f(); };
  const question = (name, a) => shown(() => call('canvas', remoteId(canvas), name, JSON.stringify(a.map(arg))));
  const arg = (v) => {
    if (v?.paint) return { $: v.paint };
    if (v instanceof Path2D) return { path: v.steps };
    if (v instanceof DOMMatrix) return [v.a, v.b, v.c, v.d, v.e, v.f];
    if (!(v instanceof Element)) return v;
    if (v.localName === 'canvas') state(v).context ??= context(v);
    known(v);
    return { el: remoteId(v) };
  };
  const own = {
    canvas,
    getContextAttributes: () => ({}),
    isPointInPath: (...a) => question('isPointInPath', a),
    isPointInStroke: (...a) => question('isPointInStroke', a),
    getTransform: () => new DOMMatrix(question('getTransform', [])),
    createImageData: (w, h) => w instanceof ImageData ? new ImageData(w.width, w.height) : new ImageData(w, h),
    getImageData(x, y, w, h) {
      [x, y, w, h] = [x, y, w, h].map(Math.trunc);
      if (w < 0) x += w, w = -w;
      if (h < 0) y += h, h = -h;
      return new ImageData(new Uint8ClampedArray(taken(shown(() => call('pixels', remoteId(canvas), x, y, w, h))).buffer), w, h);
    },
    putImageData(picture, x, y, px = 0, py = 0, pw = picture.width, ph = picture.height) {
      shown(() => { give(picture.data); call('given'); });
      if (pw < 0) px += pw, pw = -pw;
      if (ph < 0) py += ph, ph = -ph;
      draw(['putImageData', picture.width, picture.height, ...[x, y, px, py, pw, ph].map(Math.trunc)]);
      flush();
    },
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
      return { paint, addColorStop: (at, colour) => draw(['addColorStop', { $: paint }, at, colour]),
        setTransform: (m) => { const { a, b, c, d, e, f } = new DOMMatrix(m); draw(['patternTransform', { $: paint }, a, b, c, d, e, f]); } };
    };
  }
  const api = new Proxy(own, {
    get: (t, k) => k in t ? t[k] : k in now ? now[k] : typeof k === 'string' && k !== 'then'
      ? (t[k] = (...a) => {
        while (a.length && a.at(-1) === undefined) a.pop();
        if (a[0] instanceof DOMMatrix) a = arg(a[0]); // setTransform and transform take one as well
        draw([k, ...a.map(arg)]);
      }) : undefined,
    set: (_, k, v) => { now[k] = v; draw(['=' + k, arg(v)]); return true; },
  });
  // A size set anew wipes the canvas: what follows is drawn after that, and what waits to be drawn is wiped as well.
  return { api, again() { for (const k in now) if (k !== 'dash' && now[k] !== FRESH[k]) draw(['=' + k, arg(now[k])]); if (now.dash.length) draw(['setLineDash', now.dash]); }, reset() { cut(); if (!canvas.isConnected) state(canvas).waits = null; now = { ...FRESH }; stack = []; } };
};
G.HTMLCanvasElement = class { static [Symbol.hasInstance](v) { return v instanceof Element && v.localName === 'canvas'; } };
G.CanvasRenderingContext2D = class {};
const known = (el) => { if (!beside(el)) throw new Error('this ' + el.localName + ' is in a large part that is not in the page: put that in the page first'); };
E.toDataURL = function (type, quality) { known(this); flush(); return call('dataURL', remoteId(this), type, quality); };
E.toBlob = function (fn, type, quality) { this.convertToBlob({ type, quality }).then(fn); };
E.convertToBlob = async function ({ type, quality } = {}) {
  known(this);
  flush();
  return new Blob([taken(await call('blob', remoteId(this), type, quality))], { type: type === 'image/jpeg' ? type : 'image/png' });
};
E.transferToImageBitmap = function () { return copied(this); };

// ---- bytes, to the game and from it, as letters 0 to 255
const give = (all) => {
  const bytes = ArrayBuffer.isView(all) ? new Uint8Array(all.buffer, all.byteOffset, all.byteLength) : new Uint8Array(all);
  let at = 0;
  do {
    let piece = '';
    for (const end = Math.min(at + 131072, bytes.length); at < end;) piece += String.fromCharCode.apply(null, bytes.subarray(at, at = Math.min(at + 4096, end)));
    call('give', piece, at <= 131072);
  } while (at < bytes.length);
};
const taken = ({ lent, size }) => {
  const out = new Uint8Array(size);
  for (let at = 0; at < size;) for (let s = call('take', lent), i = 0; i < s.length;) out[at++] = s.charCodeAt(i++);
  return out;
};
const utf8 = (text) => { const s = unescape(encodeURIComponent(text)), out = new Uint8Array(s.length); for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i); return out; };
const letters = (bytes) => { let s = ''; for (let at = 0; at < bytes.length; at += 4096) s += String.fromCharCode.apply(null, bytes.subarray(at, at + 4096)); return decodeURIComponent(escape(s)); };
class Blob {
  #bytes;
  constructor(parts = [], { type = '' } = {}) {
    const all = parts.map((p) => p instanceof Blob ? p.#bytes : ArrayBuffer.isView(p) ? new Uint8Array(p.buffer, p.byteOffset, p.byteLength) : p instanceof ArrayBuffer ? new Uint8Array(p) : utf8(String(p)));
    this.#bytes = new Uint8Array(all.reduce((n, p) => n + p.length, 0));
    let at = 0;
    for (const p of all) { this.#bytes.set(p, at); at += p.length; }
    this.type = type;
  }
  get size() { return this.#bytes.length; }
  slice(from, to, type = '') { return new Blob([this.#bytes.slice(from, to)], { type }); }
  async bytes() { return this.#bytes.slice(); }
  async arrayBuffer() { return this.#bytes.slice().buffer; }
  async text() { return letters(this.#bytes); }
  /** One question where the bytes fit in it: each may cost a frame. */
  static url(blob) {
    const all = blob.#bytes;
    if (all.length > 131072) { give(all); return call('url'); }
    let text = '';
    for (let at = 0; at < all.length; at += 4096) text += String.fromCharCode.apply(null, all.subarray(at, at + 4096));
    return call('url', text);
  }
}
G.Blob = Blob;
G.URL ??= class {};
G.URL.createObjectURL = Blob.url;
G.URL.revokeObjectURL = (url) => { call('revoke', String(url)); };
class ImageData {
  constructor(data, width, height) {
    if (typeof data === 'number') [data, width, height] = [new Uint8ClampedArray(data * width * 4), data, width];
    Object.assign(this, { data, width, height: height ?? data.length / 4 / width, colorSpace: 'srgb' });
    if (this.width * this.height * 4 !== data.length) throw new RangeError('ImageData: ' + data.length + ' bytes are not ' + this.width + ' x ' + this.height + ' pixels');
  }
}
class DOMMatrix {
  constructor(m) {
    const [a, b, c, d, e, f] = Array.isArray(m) ? m : m ? [m.a, m.b, m.c, m.d, m.e, m.f] : [];
    Object.assign(this, { a: a ?? 1, b: b ?? 0, c: c ?? 0, d: d ?? 1, e: e ?? 0, f: f ?? 0 });
  }
  multiply(o) {
    const n = new DOMMatrix(o), { a, b, c, d, e, f } = this;
    return new DOMMatrix([a * n.a + c * n.b, b * n.a + d * n.b, a * n.c + c * n.d, b * n.c + d * n.d, a * n.e + c * n.f + e, b * n.e + d * n.f + f]);
  }
  translate(x = 0, y = 0) { return this.multiply([1, 0, 0, 1, x, y]); }
  scale(x = 1, y = x) { return this.multiply([x, 0, 0, y, 0, 0]); }
  rotate(degrees = 0) { const r = degrees * Math.PI / 180; return this.multiply([Math.cos(r), Math.sin(r), -Math.sin(r), Math.cos(r), 0, 0]); }
  inverse() {
    const { a, b, c, d, e, f } = this, n = a * d - b * c;
    return new DOMMatrix([d / n, -b / n, -c / n, a / n, (c * f - d * e) / n, (b * e - a * f) / n]);
  }
  transformPoint({ x = 0, y = 0 }) { return { x: this.a * x + this.c * y + this.e, y: this.b * x + this.d * y + this.f }; }
}
for (const name of ['multiply', 'translate', 'scale', 'rotate']) DOMMatrix.prototype[name + 'Self'] = function (...a) { return Object.assign(this, this[name](...a)); };
DOMMatrix.prototype.invertSelf = function () { return Object.assign(this, this.inverse()); };
/** A path kept for later: its steps, which go out with each drawing of it. */
class Path2D {
  constructor(from) { this.steps = from instanceof Path2D ? [...from.steps] : from ? [['svg', String(from)]] : []; }
  addPath(path, m) { const t = m && new DOMMatrix(m); this.steps.push(['addPath', { path: [...path.steps] }, ...(t ? [t.a, t.b, t.c, t.d, t.e, t.f] : [])]); }
}
for (const name of ['moveTo', 'lineTo', 'arc', 'arcTo', 'ellipse', 'rect', 'roundRect', 'bezierCurveTo', 'quadraticCurveTo', 'closePath']) {
  Path2D.prototype[name] = function (...a) { while (a.length && a.at(-1) === undefined) a.pop(); this.steps.push([name, ...a]); };
}
const sized = (tag, width, height) => { const el = doc.createElement(tag); if (width !== undefined) el.width = width; if (height !== undefined) el.height = height; return el; };
const copied = (from) => { const to = sized('canvas', from.naturalWidth || from.width, from.naturalHeight || from.height); to.getContext('2d').drawImage(from, 0, 0); return to; };
/** Of a picture, a canvas, pixels or a file; what it gives is a canvas. */
const createImageBitmap = async (from) => {
  if (from instanceof ImageData) { const to = sized('canvas', from.width, from.height); to.getContext('2d').putImageData(from, 0, 0); return to; }
  if (!(from instanceof Blob)) return copied(from);
  const img = doc.createElement('img'), url = Blob.url(from);
  img.src = url;
  try { await img.decode(); return copied(img); } finally { img.remove(); call('revoke', url); }
};
G.Image = function (width, height) { return sized('img', width, height); };
G.OffscreenCanvas = function (width, height) { return sized('canvas', width, height); };
Object.assign(G, { ImageData, DOMMatrix, Path2D, createImageBitmap });

// ---- pictures
define(E, 'src', {
  get() { return this.getAttribute('src') ?? ''; },
  set(v) { this.setAttribute('src', v); if (this.localName === 'img') { hear('load'); hear('error'); const s = state(this); s.loading = !!v; s.naturalWidth = s.naturalHeight = undefined; beside(this); } },
});
for (const name of ['naturalWidth', 'naturalHeight']) define(E, name, { get() { return state(this)[name] ?? ask(this, name); } });
define(E, 'complete', { get() { return this.localName !== 'img' || ask(this, 'complete'); } });
E.decode = function () {
  return new Promise((ok, no) => {
    if (this.complete && this.naturalWidth) return ok();
    this.addEventListener('load', () => ok(), { once: true });
    this.addEventListener('error', () => no(new Error('the picture ' + this.src.slice(0, 100) + ' is not shown')), { once: true });
  });
};

// The words for signs in HTML that is written as text.
const SIGNS = { nbsp: '\u00a0', copy: '©', reg: '®', trade: '™', hellip: '…', mdash: '—', ndash: '–', times: '×', middot: '·', bull: '•', laquo: '«', raquo: '»', ldquo: '“', rdquo: '”',
  lsquo: '‘', rsquo: '’', larr: '←', rarr: '→', uarr: '↑', darr: '↓', deg: '°', plusmn: '±', check: '✓', star: '☆', starf: '★', hearts: '♥', euro: '€', pound: '£', infin: '∞', ne: '≠', le: '≤', ge: '≥' };
const inner = Object.getOwnPropertyDescriptor(E, 'innerHTML') ?? Object.getOwnPropertyDescriptor(Object.getPrototypeOf(E), 'innerHTML');
if (inner) define(E, 'innerHTML', { get: inner.get, set(v) {
  inner.set.call(this, String(v).replace(/&(#x?[\da-f]+|\w+);/gi, (all, w) => w[0] !== '#' ? SIGNS[w] ?? all
    : ((n) => n === 60 || n === 38 || n === 62 || !(n > 0 && n < 0x110000) ? all : String.fromCodePoint(n))(/^#x/i.test(w) ? parseInt(w.slice(2), 16) : Number(w.slice(1)))));
} });

// ---- what libraries expect of a browser
G.requestAnimationFrame = (fn) => setTimeout(() => fn(performance.now()), 16);
G.cancelAnimationFrame = (id) => clearTimeout(id);
G.queueMicrotask ??= (fn) => { Promise.resolve().then(fn); };
G.innerWidth = 854;
G.innerHeight = 480;
G.devicePixelRatio = 1;
G.navigator ??= { userAgent: 'almighty', platform: '', language: 'en' };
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

// Where an element's own rules go; one in no page yet may come to any.
const headsOf = (el) => pages.filter((p, i, all) => p.body.contains(el) || !all.some((x) => x.body.contains(el))).map((p) => p.head);
const more = web({ headsOf, state, define, hear, ask, fire, kebab, Blob, record });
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
const MOST_PAGES = 64;
G.almightyPage = (ask_) => {
  call = ask_;
  come = sound({ call, give, taken, state, define, everywhere });
  const wire = { mutate: (all) => all.forEach(record), call() {} };
  const wired = ({ body, head }, n) => {
    setRemoteId(body, 'body' + (n || ''));
    setRemoteId(head, 'head' + (n || ''));
    connectRemoteNode(body, wire);
    connectRemoteNode(head, wire);
  };
  wired(pages[0], 0);
  on('data', () => seers.forEach((see) => see()));
  const made = (n) => {
    const show = (where, options = {}) => { flush(); call('show', where, options, happened, n); };
    return {
    /** What `render` draws into, for a page beside the first. */
    body: pages[n].body,
    /** Another page of this program, to be shown beside this one: a window over a HUD, several boards in the world. */
    create() {
      if (pages.length >= MOST_PAGES) throw new Error('a program has at most ' + MOST_PAGES + ' pages: hide() one you are done with and fill it anew');
      const p = { body: doc.createElement('body'), head: doc.createElement('head') }, n = pages.push(p) - 1;
      wired(p, n);
      doc.documentElement.append(p.head, p.body);
      return made(n);
    },
    /** The page as a window with the pointer in it. Esc closes it: the event close. */
    window: () => show('window'),
    /** The page over the game's picture, under any window. */
    hud: () => show('hud'),
    /** The page standing in the world: { at: [x, y, z], yaw, pitch, width, height, scale, distance }. */
    world: (options) => show('world', options),
    /** Takes the page away; its elements stay for the next time. */
    hide: () => { call('hide', n); },
    /** Adds rules of CSS. */
    style(css) { const s = doc.createElement('style'); s.textContent = css; pages[n].head.append(s); },
    /** Chart.js: `new (page.chart())(canvas, {...})`. */
    chart() { if (!G.Chart) (0, eval)(call('library')); return G.Chart; },
    };
  };
  if (out.length) flush();
  return made(0);
};
