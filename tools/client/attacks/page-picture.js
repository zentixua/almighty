// A small file that unpacks into 30000 x 30000 pixels, and a canvas and a letter as large as a program likes to name.
// Stays
const be = (n) => [n >>> 24, n >>> 16 & 255, n >>> 8 & 255, n & 255].map((b) => String.fromCharCode(b)).join('');
const table = Array.from({ length: 256 }, (_, n) => { for (let k = 0; k < 8; k++) n = n & 1 ? 0xEDB88320 ^ n >>> 1 : n >>> 1; return n >>> 0; });
const crc = (s) => { let c = -1; for (const x of s) c = table[(c ^ x.charCodeAt(0)) & 255] ^ c >>> 8; return be((c ^ -1) >>> 0); };
const chunk = (type, body) => be(body.length) + type + body + crc(type + body);
const png = '\x89PNG\r\n\x1a\n' + chunk('IHDR', be(30000) + be(30000) + '\x08\x06\0\0\0') + chunk('IDAT', 'x\x9cc\0\0\0\x01\0\x01') + chunk('IEND', '');
const escaped = [...png].map((c) => '%' + c.charCodeAt(0).toString(16).padStart(2, '0')).join('');
const show = (tag, attributes) => { const e = document.createElement(tag); for (const k in attributes) e.setAttribute(k, attributes[k]); document.body.append(e); return e; };
show('img', { src: 'data:image/png,' + escaped });
const g = show('canvas', { width: 100000, height: 100000 }).getContext('2d');
g.fillRect(0, 0, 9, 9);
show('b', { style: 'font-size:90000px' }).textContent = 'W';
page.hud();
