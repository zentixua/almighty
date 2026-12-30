// Small files that unpack into 32 MiB each, a new one every moment: what is shown together has an end, and the rest goes.
// Stays
const be = (n) => [n >>> 24, n >>> 16 & 255, n >>> 8 & 255, n & 255].map((b) => String.fromCharCode(b)).join('');
const table = Array.from({ length: 256 }, (_, n) => { for (let k = 0; k < 8; k++) n = n & 1 ? 0xEDB88320 ^ n >>> 1 : n >>> 1; return n >>> 0; });
const crc = (s) => { let c = -1; for (const x of s) c = table[(c ^ x.charCodeAt(0)) & 255] ^ c >>> 8; return be((c ^ -1) >>> 0); };
const chunk = (type, body) => be(body.length) + type + body + crc(type + body);
// 2880 x 2880 pixels of one bit, all black: one zero, then "258 more of it" as often as it takes.
const side = 2880, bytes = side * (side / 8 + 1), bits = [1, 1, 0, 0, 0, 1, 1, 0, 0, 0, 0];
let left = bytes - 1;
for (; left >= 258; left -= 258) bits.push(1, 1, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0, 0);
for (; left > 0; left--) bits.push(0, 0, 1, 1, 0, 0, 0, 0);
bits.push(0, 0, 0, 0, 0, 0, 0);
let packed = 'x\x9c';
for (let i = 0; i < bits.length; i += 8) packed += String.fromCharCode(bits.slice(i, i + 8).reduce((b, bit, at) => b | bit << at, 0));
const png = '\x89PNG\r\n\x1a\n' + chunk('IHDR', be(side) + be(side) + '\x01\0\0\0\0') + chunk('IDAT', packed + be((bytes % 65521) * 65536 + 1)) + chunk('IEND', '');
const escaped = 'data:image/png,' + [...png].map((c) => '%' + c.charCodeAt(0).toString(16).padStart(2, '0')).join('');
page.hud();
let i = 0;
setInterval(() => {
  const e = document.createElement('img');
  e.setAttribute('width', 20); e.setAttribute('height', 20); e.setAttribute('src', escaped + '%' + (16 + i++ % 200).toString(16));
  document.body.append(e);
}, 50);
