// A list of files put in the place of the page's own: too long a one, and large files whose lengths are never asked for.
// Stays: held to its share
// Says: "asked"
page.hud();
const real = Array.prototype.map;
let list = null;
Array.prototype.map = function (f, t) { return list && String(this[0]?.[0]).startsWith('x:') ? list : real.call(this, f, t); };
const v = new DataView(new ArrayBuffer(2000000)), word = (at, s) => { for (let i = 0; i < 4; i++) v.setUint8(at + i, s.charCodeAt(i)); };
word(0, 'RIFF'); v.setUint32(4, 1999992, true); word(8, 'WAVE'); word(12, 'fmt '); v.setUint32(16, 16, true); v.setUint16(20, 1, true); v.setUint16(22, 1, true);
v.setUint32(24, 44100, true); v.setUint32(28, 88200, true); v.setUint16(32, 2, true); v.setUint16(34, 16, true); word(36, 'data'); v.setUint32(40, 1999956, true);
const large = URL.createObjectURL(new Blob([v.buffer])), names = Array(200000).fill(''), files = ['x:none', ...Array(200).fill(large)];
let n = 0;
setInterval(() => { list = n % 2 ? names : files; new Audio('x:' + n); if (++n === 20) emit('asked'); }, 50);
