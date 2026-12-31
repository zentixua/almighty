// A canvas gives back what was drawn on it, as in a browser, in the page and beside it; filters, patterns, paths, pictures.
const fresh = (w, h, css) => { const c = document.createElement('canvas'); c.width = w; c.height = h; if (css) { c.setAttribute('style', css); document.body.append(c); } return c; };
const at = (g, x, y) => [...g.getImageData(x, y, 1, 1).data];
const near = (name, v, to, by = 3) => check(name, v.length === to.length && v.every((x, i) => Math.abs(x - to[i]) <= by), v + ' is not ' + to);
page.hud();
// Beside the page, in it, and in it at another size than its own: always its own pixels.
for (const [where, css] of [['beside', null], ['in the page', 'width:40px;height:30px'], ['larger on the page', 'width:200px;height:150px'], ['a little larger', 'width:53px;height:40px']]) {
  const c = fresh(40, 30, css), g = c.getContext('2d');
  await new Promise((ok) => setTimeout(ok, 150)); // laid out and drawn once
  g.fillStyle = '#ff8000'; g.fillRect(10, 10, 20, 10);
  near(where + ': what was drawn', at(g, 15, 15), [255, 128, 0, 255]);
  same(where + ': and nothing beside it', at(g, 5, 5), [0, 0, 0, 0]);
  same(where + ': nor beyond its edge', [...g.getImageData(-1, -1, 2, 2).data].length, 16);
  const all = g.getImageData(0, 0, 40, 30);
  same(where + ': as many as it has', [all.width, all.height, all.data.length], [40, 30, 4800]);
  for (let i = 0; i < 4800; i++) all.data[i] = i % 4 === 3 ? 255 : i % 251;
  g.putImageData(all, 0, 0);
  await new Promise((ok) => setTimeout(ok, 100));
  const back = g.getImageData(0, 0, 40, 30).data;
  same(where + ': what is put in comes back', back.findIndex((v, i) => v !== all.data[i]), -1);
}
const c = fresh(64, 48), g = c.getContext('2d');
g.fillStyle = 'rgb(0, 0, 255)'; g.fillRect(0, 0, 64, 48);
const url = c.toDataURL();
check('as an address', url.startsWith('data:image/png;base64,'), url.slice(0, 40));
const blob = await new Promise((ok) => c.toBlob(ok)), jpeg = await new Promise((ok) => c.toBlob(ok, 'image/jpeg', 0.8));
same('as a file', [blob.type, (await blob.bytes())[1], jpeg.type, (await jpeg.bytes())[0]], ['image/png', 80, 'image/jpeg', 255]);
// Its own file is a picture again, by an address of the program's.
for (const [name, src] of [['a file', URL.createObjectURL(blob)], ['a JPEG', URL.createObjectURL(jpeg)], ['an address', url]]) {
  const img = new Image();
  const came = new Promise((ok) => { img.onload = () => ok('load'); img.onerror = () => ok('error'); setTimeout(() => ok('nothing'), 8000); });
  img.src = src;
  same(name + ' is a picture', await came, 'load');
  same(name + ' has its size', [img.naturalWidth, img.width, img.naturalHeight, img.complete], [64, 64, 48, true]);
  const d = fresh(64, 48).getContext('2d');
  d.drawImage(img, 0, 0);
  near(name + ' drawn', at(d, 30, 20), [0, 0, 255, 255]);
}
same('a bitmap', [(await createImageBitmap(blob)).width], [64]);
const none = new Image(); none.src = 'media/none.png';
check('one that is not there says so', await none.decode().then(() => false, () => true));
// Filters.
const f = fresh(40, 40).getContext('2d');
f.filter = 'invert(1)'; f.fillStyle = '#ff0000'; f.fillRect(0, 0, 40, 40);
near('a filter', at(f, 20, 20), [0, 255, 255, 255]);
f.filter = 'none'; f.clearRect(0, 0, 40, 40);
f.filter = 'blur(4px)'; f.fillRect(10, 10, 20, 20);
check('a blur', at(f, 8, 20)[3] > 20 && at(f, 8, 20)[3] < 200, at(f, 8, 20));
f.filter = 'none'; f.clearRect(0, 0, 40, 40);
f.filter = 'drop-shadow(10px 0 0 rgba(0, 255, 0, 1))'; f.fillStyle = '#000'; f.fillRect(5, 5, 10, 10);
near('a shadow with a colour', at(f, 20, 10), [0, 255, 0, 255]);
// Patterns.
const tile = fresh(2, 2); const t = tile.getContext('2d');
t.fillStyle = '#ff0000'; t.fillRect(0, 0, 1, 2); t.fillStyle = '#0000ff'; t.fillRect(1, 0, 1, 2);
const p = fresh(20, 20).getContext('2d'); p.imageSmoothingEnabled = false;
p.fillStyle = p.createPattern(tile, 'repeat'); p.fillRect(0, 0, 20, 20);
same('a pattern', [at(p, 10, 10), at(p, 11, 11)], [[255, 0, 0, 255], [0, 0, 255, 255]]);
p.clearRect(0, 0, 20, 20); p.fillStyle = p.createPattern(tile, 'repeat-x'); p.fillRect(0, 0, 20, 20);
same('along one side', [at(p, 10, 1), at(p, 10, 10)[3]], [[255, 0, 0, 255], 0]);
p.clearRect(0, 0, 20, 20); const big = p.createPattern(tile, 'repeat'); big.setTransform(new DOMMatrix().scale(5)); p.fillStyle = big; p.fillRect(0, 0, 20, 20);
same('a larger one', [at(p, 12, 2), at(p, 17, 2)], [[255, 0, 0, 255], [0, 0, 255, 255]]);
// Paths and matrices.
const q = fresh(30, 30).getContext('2d'), path = new Path2D('M0 0 L20 0 L20 20 L0 20 Z');
const hole = new Path2D(); hole.rect(5, 5, 10, 10); path.addPath(hole);
q.fillStyle = '#ffffff'; q.fill(path, 'evenodd');
same('a path kept', [at(q, 2, 2)[3], at(q, 10, 10)[3]], [255, 0]);
same('is a point in it', [q.isPointInPath(path, 2, 2), q.isPointInPath(path, 25, 25), q.isPointInPath(path, 10, 10, 'evenodd')], [true, false, false]);
q.translate(5, 6); q.scale(2, 3);
const m = q.getTransform(); same('its matrix', [m.a, m.d, m.e, m.f], [2, 3, 5, 6]);
q.setTransform(new DOMMatrix([1, 0, 0, 1, 25, 25])); q.fillRect(0, 0, 2, 2); same('and one set', at(q, 26, 26)[3], 255);
const s = fresh(20, 20).getContext('2d'); s.scale(10, 10); s.drawImage(c, 0.5, 0.5, 1, 1);
same('a picture between the pixels', [at(s, 2, 2)[3], at(s, 10, 10)[3], at(s, 18, 18)[3]], [0, 255, 0]);
// One that left the page keeps what it has.
const left = fresh(10, 10, 'width:10px'), z = left.getContext('2d'); z.fillStyle = '#0f0'; z.fillRect(0, 0, 10, 10);
await new Promise((ok) => setTimeout(ok, 60)); left.remove(); await new Promise((ok) => setTimeout(ok, 60));
near('out of the page', at(z, 5, 5), [0, 255, 0, 255]); document.body.append(left); await new Promise((ok) => setTimeout(ok, 60));
near('and in again', at(z, 5, 5), [0, 255, 0, 255]);
page.hide();
