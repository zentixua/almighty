// Sound: files of every kind played by the game's engine, their clock and events, and tones the program computed.
const wait = (ms) => new Promise((ok) => setTimeout(ok, ms)), near = (name, v, to, by) => check(name, Math.abs(v - to) <= by, v + ' is not ' + to);
const wav = (rate, seconds, sample) => {
  const n = Math.round(rate * seconds), v = new DataView(new ArrayBuffer(44 + n * 2)), word = (at, s) => { for (let i = 0; i < 4; i++) v.setUint8(at + i, s.charCodeAt(i)); };
  word(0, 'RIFF'); v.setUint32(4, 36 + n * 2, true); word(8, 'WAVE'); word(12, 'fmt '); v.setUint32(16, 16, true); v.setUint16(20, 1, true); v.setUint16(22, 1, true);
  v.setUint32(24, rate, true); v.setUint32(28, rate * 2, true); v.setUint16(32, 2, true); v.setUint16(34, 16, true); word(36, 'data'); v.setUint32(40, n * 2, true);
  for (let i = 0; i < n; i++) v.setInt16(44 + i * 2, sample(i / rate) * 20000, true);
  return new Blob([v.buffer], { type: 'audio/wav' });
};
const sine = (f) => (t) => Math.sin(2 * Math.PI * f * t);
const MP3 = 'data:audio/mpeg;base64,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+PiAAAGozHo9Ho9HouAAN5KOks0+3+pYYBBDUq/xanL56r/gZuqB88IxxE8DgkwMENA1KsmUn4HNPgHSQNKxA2JEgJSJ4x8CUQDDlwM2FAKaARBmRemRe+AMXACSCMQbFgBFBYXUbJKS/EEwBgggwi4WGBth5KklUl/DEAYkHAI4DLApQbgasFKaWlq/6RME4fLhcNzA0N6WJumxVUxBTUX/+1LE1APGiCsUDv9IAMKFYoHf6QA0LjBVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVUxBTUU0LjBVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVf/7UsT/gBRwlxdV/QACayIwdzVEQ1VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV//tSxKGDwAABpBwAACAAADSAAAAEVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVU=';
const LOW = 'data:audio/mpeg;base64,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';
const loaded = (a) => new Promise((ok, no) => { a.addEventListener('canplaythrough', () => ok(a.duration)); a.addEventListener('error', () => no(new Error(a.error.message))); });
near('a WAV has its length', await loaded(new Audio(URL.createObjectURL(wav(22050, 0.4, sine(440))))), 0.4, 0.001);
near('an MP3 as well', await loaded(new Audio(MP3)), 0.55, 0.08);
near('one of a low rate too', await loaded(new Audio(LOW)), 0.55, 0.1);
check('a sound of the game', await loaded(new Audio('minecraft:sounds/note/harp.ogg')) > 0.1);
const why = (src) => new Audio(src).play().then(() => 'it played', (e) => e.message);
check('what is none says so', (await why('data:audio/wav;base64,AAAA')).includes('Ogg Vorbis, MP3 or WAV'), await why('data:audio/wav;base64,AAAA'));
check('nor a web address', (await why('https://example.invalid/a.mp3')).includes('web address'));
// Its clock and its events.
const a = new Audio(URL.createObjectURL(wav(22050, 0.6, sine(330)))), heard = [];
for (const type of ['play', 'playing', 'pause', 'ended']) a.addEventListener(type, () => heard.push(type));
a.volume = 0.5;
await a.play();
const played = performance.now();
same('it plays', [a.paused, a.ended, a.volume], [false, false, 0.5]);
await wait(250);
a.pause();
near('and stands where it was', a.currentTime, Math.min(0.6, (performance.now() - played) / 1000), 0.05);
await a.play();
await wait(700);
same('to its end', [heard, a.ended, a.paused], [['play', 'playing', 'pause', 'play', 'playing', 'pause', 'ended'], true, true]);
a.loop = true; a.currentTime = 0.2; await a.play(); await wait(800);
check('again and again', !a.paused && a.currentTime < 0.6, a.currentTime);
a.pause();
// In the page: what its attributes say.
document.body.innerHTML = '<audio id="own" src="' + MP3 + '" autoplay loop></audio><audio id="with" src="' + MP3 + '" controls></audio>';
await wait(600);
const own = document.querySelector('#own');
same('one in the page begins by itself', [own.paused, own.loop], [false, true]);
check('buttons for one with controls', document.querySelectorAll('#with button').length === 1);
own.remove(); await wait(100);
same('and ends as it leaves', own.paused, true);
// Tones, and samples of the program's own.
const c = new AudioContext(), gain = c.createGain(), o = c.createOscillator(), ended = new Promise((ok) => { o.onended = () => ok('ended'); });
o.type = 'square'; o.frequency.setValueAtTime(440, c.currentTime); o.frequency.exponentialRampToValueAtTime(880, c.currentTime + 0.3);
gain.gain.setValueAtTime(0.2, c.currentTime); gain.gain.linearRampToValueAtTime(0, c.currentTime + 0.4);
o.connect(gain).connect(c.destination); o.start(); o.stop(c.currentTime + 0.4);
same('a tone ends', await Promise.race([ended, wait(2000).then(() => 'never')]), 'ended');
const lasting = c.createOscillator(), loud = c.createGain(); lasting.connect(loud).connect(c.destination); lasting.start(); await wait(100);
loud.gain.value = 0.1; lasting.frequency.value = 660; await wait(100); lasting.stop(); await wait(100);
const b = c.createBuffer(1, 11025, 22050), d = b.getChannelData(0); for (let i = 0; i < d.length; i++) d[i] = Math.sin(i / 10) / 2;
const s = c.createBufferSource(); s.buffer = b; s.playbackRate.value = 1.5; s.connect(c.destination); s.start(c.currentTime + 0.05);
const back = await c.decodeAudioData(await new Blob([Uint8Array.from([1])]).arrayBuffer()).then(() => 'it came', (e) => e.message);
check('samples of no sound say so', back.includes('not a sound'), back);
const got = await c.decodeAudioData(await wav(8000, 0.1, () => 0.5).arrayBuffer());
same('a file as samples', [got.length, got.sampleRate, got.numberOfChannels, Math.round(got.getChannelData(0)[5] * 100)], [800, 8000, 1, 31]);
// A slip in the program is its own error, not the game's.
const slip = c.createOscillator(); slip.connect(c.destination); slip.start(c.currentTime + 1);
check('a time that is no number', attempt(() => slip.stop(NaN) ?? 'taken') === null); slip.stop();
// More files than are kept, and the first of them again.
const base64 = (bytes) => { const L = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'; let s = ''; for (let i = 0; i + 2 < bytes.length; i += 3) { const n = bytes[i] << 16 | bytes[i + 1] << 8 | bytes[i + 2]; s += L[n >> 18] + L[n >> 12 & 63] + L[n >> 6 & 63] + L[n & 63]; } return s; };
const short = base64(await wav(8000, 0.05, sine(300)).bytes()), clips = [], ready = [];
await turn();
const asked = performance.now();
for (let i = 0; i < 300; i++) {
  clips.push(new Audio('data:audio/wav;n=' + i + ';base64,' + short)); ready.push(loaded(clips[i]));
  if (i % 50 === 49) await turn(); // each a small piece of work, all of them a turn too long for a slow machine
}
await Promise.all(ready);
check('three hundred are read in a few frames', performance.now() - asked < 3000, performance.now() - asked);
same('the first of many plays again', await clips[0].play().then(() => 'it plays', (e) => e.message), 'it plays');
// A burst of noise for each shot: what the game holds of them has an end, and the last one is there.
let shot;
await turn();
for (let i = 0; i < 100; i++) { const n = c.createBuffer(1, 2000, 44100); n.getChannelData(0)[0] = 1; shot = c.createBufferSource(); shot.buffer = n; shot.connect(c.destination); shot.start(); if (i % 20 === 19 && i < 99) await turn(); }
same('the last shot ends', await new Promise((ok) => { shot.onended = () => ok('ended'); setTimeout(() => ok('never'), 2000); }), 'ended');
await wait(400);
await c.close();
refused('the reader of MP3 itself, which can write files', () => game('javazoom.jl.converter.Converter'));
const many = new AudioContext(), before = performance.now();
for (let i = 0; i < 60; i++) { const n = many.createOscillator(); n.connect(many.destination); n.start(many.currentTime + 1); n.stop(many.currentTime + 1.05); }
await wait(0);
check('a melody of sixty notes is told in time', performance.now() - before < 900, performance.now() - before);
await many.close();
// A context of its own for each effect, beside an older one; and a volume set at every frame over many notes.
const late = new AudioContext(), beep = late.createOscillator(), over = new AudioContext(), master = over.createGain();
master.connect(over.destination); beep.connect(late.destination);
for (let i = 0; i < 40; i++) { const n = over.createOscillator(); n.connect(master); n.start(over.currentTime + 2); n.stop(over.currentTime + 2.1); }
for (let i = 0; i < 40; i++) { for (let k = 0; k < 30; k++) master.gain.value = k / 100; await wait(10); }
beep.start(); beep.stop(late.currentTime + 0.1);
same('a beep beside them ends', await new Promise((ok) => { beep.onended = () => ok('ended'); setTimeout(() => ok('never'), 2000); }), 'ended');
await over.close(); await late.close();
