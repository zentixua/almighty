// Sound of a page: <audio>, new Audio() and the part of Web Audio a tone or a sound held in memory needs. The game's sound engine
// plays it (client/page/Sounds.java); here is the clock, which goes on whether the player hears anything or not.
const doc = document, E = Element.prototype, now = () => performance.now() / 1000;
let ids = 0;

export const sound = ({ call, give, taken, state, define }) => {
  const ask = (op, ...a) => call('sound', op, ...a);

  // ---- a file that plays
  // The files named in one turn are one question, for each question may cost a frame; what is there is told at once, the rest as it comes.
  let named = null, length = 0;
  const file = (src) => new Promise((ok, no) => {
    // Files written out in their address are long, and a question has a length.
    if (named && named.length < 256 && (length += src.length) < 262144) { named.push([src, ok, no]); return; }
    const all = named = [[src, ok, no]];
    length = src.length;
    Promise.resolve().then(async () => {
      if (named === all) named = null;
      let left = all.length;
      try {
        for (let got = await ask('load', all.map((x) => x[0])); ; got = await ask('loaded', got.id)) {
          for (const [i, seconds, why] of got.files) { left--; if (why === undefined) all[i][1](seconds); else all[i][2](new Error(why)); }
          if (left <= 0) return;
        }
      } catch (e) { for (const x of all) x[2](e); }
    });
  });
  const NEW = () => ({ id: ++ids, from: 0, since: null, volume: 1, muted: false, loop: false, playbackRate: 1, duration: NaN, readyState: 0 });
  const of = (el) => (state(el).audio ??= NEW());
  const is = (el) => el.localName === 'audio';
  const tell = (el, type) => { el.dispatchEvent(new Event(type, { bubbles: false })); };
  const at = (a) => {
    const t = a.since === null ? a.from : a.from + (now() - a.since) * a.playbackRate;
    return a.loop && a.duration ? t % a.duration : Math.min(t, a.duration || t);
  };
  const over = (el, a) => { clearTimeout(a.ends); if (!a.loop) a.ends = setTimeout(() => { halt(a); a.from = a.duration; a.over = true; tell(el, 'timeupdate'); tell(el, 'pause'); tell(el, 'ended'); }, (a.duration - at(a)) / a.playbackRate * 1000); };
  const change = (a) => { if (a.since !== null) ask('set', a.id, a.muted ? 0 : a.volume, a.playbackRate); };
  const halt = (a) => { a.from = at(a); a.since = null; clearTimeout(a.ends); clearInterval(a.ticks); };
  const sounding = (el, a) => {
    ask('play', a.id, el.src, a.from, a.muted ? 0 : a.volume, a.playbackRate, a.loop);
    a.since = now();
    clearTimeout(a.ends);
    clearInterval(a.ticks);
    a.ticks = setInterval(() => tell(el, 'timeupdate'), 250);
    over(el, a);
  };
  const load = (el) => {
    const a = of(el), src = el.src;
    if (a.src === src && a.loaded) return a.loaded;
    if (a.since !== null) { ask('stop', a.id); halt(a); }
    Object.assign(a, { src, from: 0, over: false, duration: NaN, readyState: 0, error: null });
    a.loaded = file(src).then((seconds) => {
      if (a.src !== src) return;
      a.duration = seconds;
      a.readyState = 4;
      for (const type of ['durationchange', 'loadedmetadata', 'loadeddata', 'canplay', 'canplaythrough']) tell(el, type);
    });
    a.loaded.catch((e) => { if (a.src !== src) return; a.error = { code: 4, message: e.message }; a.loaded = null; console.warn('sound ' + src.slice(0, 100) + ': ' + e.message); tell(el, 'error'); });
    return a.loaded;
  };
  E.play = async function () {
    const a = of(this);
    a.wanted = true;
    await load(this);
    if (!a.wanted || a.since !== null) return;
    if (a.over) { a.from = 0; a.over = false; }
    sounding(this, a);
    tell(this, 'play');
    tell(this, 'playing');
  };
  E.pause = function () {
    const a = of(this);
    a.wanted = false;
    if (a.since === null) return;
    ask('stop', a.id);
    halt(a);
    tell(this, 'pause');
  };
  E.load = function () { const a = of(this); if (this.localName !== 'audio') return; a.loaded = null; load(this).catch(() => {}); };
  const plays = (name, get, set) => define(E, name, { get() { return is(this) ? get(of(this), this) : undefined; }, set(v) { if (is(this)) set?.(of(this), v, this); else Object.defineProperty(this, name, { value: v, writable: true, configurable: true }); } });
  const again = (a, el) => { if (a.since !== null) sounding(el, a); };
  plays('volume', (a) => a.volume, (a, v, el) => { a.volume = Math.min(1, Math.max(0, Number(v) || 0)); change(a); tell(el, 'volumechange'); });
  plays('muted', (a) => a.muted, (a, v, el) => { a.muted = !!v; change(a); tell(el, 'volumechange'); });
  plays('loop', (a) => a.loop, (a, v, el) => { if (a.loop === !!v) return; a.from = at(a); a.loop = !!v; again(a, el); });
  // The game's engine plays from half to twice as fast.
  plays('playbackRate', (a) => a.playbackRate, (a, v, el) => { a.from = at(a); a.playbackRate = Math.min(2, Math.max(0.5, Number(v) || 1)); if (a.since !== null) { a.since = now(); change(a); over(el, a); } });
  plays('currentTime', at, (a, v, el) => { a.from = Math.min(a.duration || Infinity, Math.max(0, Number(v) || 0)); a.over = false; again(a, el); });
  for (const name of ['duration', 'readyState', 'error']) plays(name, (a) => a[name]);
  plays('paused', (a) => a.since === null);
  plays('ended', (a) => !!a.over);
  for (const name of ['autoplay', 'controls']) define(E, name, { get() { return this.hasAttribute(name); }, set(v) { this.toggleAttribute(name, !!v); } });
  G.Audio = function (src) { const el = doc.createElement('audio'); if (src !== undefined) { el.src = src; load(el).catch(() => {}); } return el; };

  // Those written into the page: what their attributes ask for, and buttons for one with `controls`. Once a turn in which one came.
  const min = (t) => Math.floor((t || 0) / 60) + ':' + String(Math.floor((t || 0) % 60)).padStart(2, '0');
  const known = new Set();
  const come = () => {
    for (const el of doc.body.querySelectorAll('audio')) {
      if (known.has(el)) continue;
      known.add(el);
      const a = of(el), src = el.src || el.querySelector('source')?.src;
      if (el.hasAttribute('loop')) a.loop = true;
      if (el.hasAttribute('muted')) a.muted = true;
      if (src && !el.src) el.src = src;
      if (el.controls) controls(el, a);
      if (el.src) (el.autoplay ? el.play() : load(el)).catch(() => {});
    }
    // One that left the page is silent, as in a browser.
    for (const el of known) if (!el.isConnected) { known.delete(el); el.pause(); }
  };
  const controls = (el, a) => {
    const button = doc.createElement('button'), bar = doc.createElement('input'), time = doc.createElement('span');
    button.textContent = '▶';
    bar.type = 'range'; bar.min = 0; bar.max = 1000; bar.value = 0;
    el.setAttribute('style', 'display:inline-flex;align-items:center;gap:8px;' + (el.getAttribute('style') ?? ''));
    el.append(button, bar, time);
    const show = () => { button.textContent = el.paused ? '▶' : '❚❚'; time.textContent = min(at(a)) + ' / ' + min(a.duration); if (a.duration) bar.value = Math.round(at(a) / a.duration * 1000); };
    button.addEventListener('click', () => { if (el.paused) el.play().catch(() => {}); else el.pause(); });
    bar.addEventListener('input', () => { if (a.duration) el.currentTime = bar.value / 1000 * a.duration; });
    for (const type of ['play', 'pause', 'timeupdate', 'loadedmetadata', 'ended']) el.addEventListener(type, show);
    show();
  };

  // ---- Web Audio: waves and samples, through gains, to the player's ears
  class Param {
    constructor(value, node) { this.first = this.last = value; this.events = []; this.node = node; }
    get value() { return this.last; }
    set value(v) { this.setValueAtTime(v, this.node.context.currentTime); }
    add(how, v, t, tau) {
      if (!Number.isFinite(+v) || !Number.isFinite(+t)) throw new TypeError('an AudioParam wants numbers, got ' + v + ' at ' + t);
      if (this.events.length >= 1000) this.first = this.events.shift()[2];
      // One that leads somewhere leads from here, if nothing was set before it.
      if (!this.events.length && (how === 'linear' || how === 'exponential')) this.events.push(['set', this.node.context.currentTime, this.last]);
      let i = this.events.length;
      while (i && this.events[i - 1][1] > t) i--;
      this.events.splice(i, 0, tau === undefined ? [how, +t, +v] : [how, +t, +v, +tau]);
      this.last = +v;
      touched(this.node);
      return this;
    }
    setValueAtTime(v, t) { return this.add('set', v, t); }
    linearRampToValueAtTime(v, t) { return this.add('linear', v, t); }
    exponentialRampToValueAtTime(v, t) { return this.add('exponential', v, t); }
    setTargetAtTime(v, t, tau) { return this.add('target', v, t, tau); }
    setValueCurveAtTime(all, t, length) { this.setValueAtTime(all[0], t); for (let i = 1; i < all.length; i++) this.linearRampToValueAtTime(all[i], t + length * i / (all.length - 1)); return this; }
    cancelScheduledValues(t) { this.events = this.events.filter((e) => e[1] < t); this.last = this.events.at(-1)?.[2] ?? this.first; touched(this.node); return this; }
    /** What is over leaves only its last value. */
    past() {
      const t = this.node.context.currentTime;
      let i = this.events.length - 1;
      while (i > 0 && (this.events[i][1] > t || this.events[i][0] === 'target')) i--;
      if (i > 0) this.events.splice(0, i);
    }
    toJSON() { this.past(); return { value: this.first, events: this.events }; }
  }
  // What sounds is told once a turn, when all that was set in it is known; and told anew when something of it changed.
  const dirty = new Set();
  const touched = (node) => { for (const s of node.context.sources) if (s.begun !== undefined && s.through(node)) { if (!dirty.size) Promise.resolve().then(send); dirty.add(s); } };
  // All of a turn at once: each question by itself would cost a frame of the game.
  const send = () => {
    const all = [...dirty].flatMap(voices);
    dirty.clear();
    const lacks = tellAll(all);
    // Samples the game let go for others are handed over again.
    if (!lacks.length) return;
    const brought = new Map();
    for (const v of all) if (lacks.includes(v.what.samples) && !brought.has(v.buffer)) {
      try { brought.set(v.buffer, v.buffer.held(true)); } catch (e) { console.warn('sound: ' + e.message); brought.set(v.buffer, null); }
    }
    tellAll(all.filter((v) => brought.get(v.buffer)).map((v) => ({ ...v, what: { ...v.what, samples: brought.get(v.buffer) } })));
  };
  const tellAll = (all) => {
    const lacks = [];
    // Each with the time of its own context, and no question longer than one may be.
    const words = all.map((v) => JSON.stringify([v.id, v.what, v.context.currentTime]));
    for (let i = 0; i < words.length;) {
      const some = [];
      for (let n = 0; i < words.length && (!n || n + words[i].length < 400000); i++) { some.push(words[i]); n += words[i].length; }
      try {
        const said = ask('voices', '[' + some + ']');
        lacks.push(...said.lacks);
        for (const e of said.errors) console.warn('sound: ' + e);
      } catch (e) { console.warn('sound: ' + e.message); }
    }
    return lacks;
  };
  const voices = (s) => {
    try {
      return s.ways().map((gains, i) => {
        const what = { wave: s.type ?? 'sine', high: s.high, detune: s.detune, loud: gains.map((g) => g.gain), start: s.begun, offset: s.offset, loop: !!s.loop };
        if (s.done !== undefined) what.stop = s.done;
        if (s.buffer) what.samples = s.buffer.held();
        return { id: s.voices[i] ??= ++ids, what, buffer: s.buffer, context: s.context };
      });
    } catch (e) { console.warn('sound: ' + e.message); return []; }
  };
  const moment = (t) => { if (typeof t !== 'number' || !Number.isFinite(t)) throw new TypeError('a sound starts and stops at a number of seconds, got ' + t); };
  class Node {
    constructor(context) { this.context = context; this.to = new Set(); }
    connect(to) {
      if (!(to instanceof Node)) throw new Error('here a sound goes through gains to the destination alone, not into a ' + (to?.constructor?.name ?? to));
      this.to.add(to);
      touched(this);
      return to;
    }
    disconnect(to) {
      const were = [...this.context.sources].filter((s) => s.through(this));
      if (to) this.to.delete(to); else this.to.clear();
      for (const s of were) if (!s.ways().length) s.hush(); else touched(s);
    }
  }
  class Gain extends Node { constructor(c, o = {}) { super(c); this.gain = new Param(o.gain ?? 1, this); } }
  class Source extends Node {
    voices = []; offset = 0;
    ways(n = this, by = [], deep = 0) {
      if (n === this.context.destination) return [by];
      if (deep > 16) return [];
      return [...n.to].flatMap((x) => this.ways(x, x instanceof Gain ? [...by, x] : by, deep + 1));
    }
    through(node, n = this, deep = 0) { return n === node || deep < 16 && [...n.to].some((x) => this.through(node, x, deep + 1)); }
    start(when = 0, offset = 0, length) {
      if (this.begun !== undefined) throw new Error('a source starts once: make another');
      for (const x of [when, offset, length ?? 0]) moment(x);
      this.begun = Math.max(when, this.context.currentTime);
      this.offset = offset;
      this.context.sources.add(this);
      const natural = this.buffer && !this.loop ? (this.buffer.duration - offset) / Math.max(0.01, this.high.last) : Infinity;
      if (Math.min(natural, length ?? Infinity) < Infinity) this.ending(this.begun + Math.min(natural, length ?? Infinity));
      touched(this);
    }
    stop(when = 0) { if (this.begun === undefined) throw new Error('a source that never started'); moment(when); this.ending(Math.max(when, this.context.currentTime)); touched(this); }
    ending(t) {
      this.done = t;
      clearTimeout(this.timer);
      this.timer = setTimeout(() => { this.context.sources.delete(this); this.onended?.(new Event('ended')); }, (t - this.context.currentTime) * 1000);
    }
    addEventListener(type, fn) { if (type === 'ended') this.onended = fn; }
    hush() { this.voices.forEach((id) => ask('stop', id)); this.voices = []; }
  }
  class Oscillator extends Source {
    constructor(c, o = {}) { super(c); this.type = o.type ?? 'sine'; this.high = this.frequency = new Param(o.frequency ?? 440, this); this.detune = new Param(o.detune ?? 0, this); }
  }
  class BufferSource extends Source {
    constructor(c, o = {}) { super(c); this.buffer = o.buffer ?? null; this.loop = !!o.loop; this.high = this.playbackRate = new Param(o.playbackRate ?? 1, this); this.detune = new Param(0, this); }
  }
  class AudioBuffer {
    #id; #channels;
    constructor({ length, sampleRate, numberOfChannels = 1, id }) {
      if (numberOfChannels < 1 || numberOfChannels > 2) throw new RangeError('a sound has 1 or 2 channels here');
      Object.assign(this, { length, sampleRate, numberOfChannels, duration: length / sampleRate });
      this.#id = id;
    }
    getChannelData(n) {
      if (!this.#channels) {
        this.#channels = Array.from({ length: this.numberOfChannels }, () => new Float32Array(this.length));
        if (this.#id) {
          const all = new Int16Array(taken(ask('pcm', this.#id)).buffer), k = this.numberOfChannels;
          for (let i = 0; i < all.length; i++) this.#channels[i % k][i / k | 0] = all[i] / 32768;
        }
      }
      return this.#channels[n];
    }
    copyToChannel(from, n, at = 0) { this.getChannelData(n).set(from, at); }
    copyFromChannel(to, n, at = 0) { to.set(this.getChannelData(n).subarray(at, at + to.length)); }
    /** As the game holds it: made at its first sound, and again when the game let it go for others. */
    held(again = false) {
      if (this.#id && !again) return this.#id;
      if (this.#id && !this.#channels) throw new Error('a sound that was unpacked is gone');
      const k = this.numberOfChannels, all = new Int16Array(this.length * k), of = Array.from({ length: k }, (_, n) => this.getChannelData(n));
      for (let i = 0; i < all.length; i++) all[i] = Math.max(-1, Math.min(1, of[i % k][i / k | 0])) * 32767;
      give(all);
      return this.#id = ask('samples', k, this.sampleRate);
    }
  }
  class AudioContext {
    sampleRate = 44100; state = 'running'; sources = new Set(); began = now();
    constructor() { this.destination = new Node(this); }
    get currentTime() { return now() - this.began; }
    createOscillator() { return new Oscillator(this); }
    createGain() { return new Gain(this); }
    createBufferSource() { return new BufferSource(this); }
    createBuffer(numberOfChannels, length, sampleRate) { return new AudioBuffer({ length, sampleRate, numberOfChannels }); }
    async decodeAudioData(bytes, ok) {
      give(bytes);
      const { id, channels, rate, length } = await ask('decode'), b = new AudioBuffer({ length, sampleRate: rate, numberOfChannels: channels, id });
      ok?.(b);
      return b;
    }
    async resume() {}
    async suspend() {}
    async close() { for (const s of this.sources) { s.hush(); clearTimeout(s.timer); } this.sources.clear(); this.state = 'closed'; }
  }
  Object.assign(G, { AudioContext, webkitAudioContext: AudioContext, AudioBuffer, OscillatorNode: Oscillator, GainNode: Gain, AudioBufferSourceNode: BufferSource });
  return come;
};
const G = globalThis;
