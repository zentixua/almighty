// Parts of a page with a canvas in them, as they come and go.
const fresh = (w, h, css) => { const c = document.createElement('canvas'); c.width = w; c.height = h; if (css) { c.setAttribute('style', css); document.body.append(c); } return c; };
const at = (g, x, y) => [...g.getImageData(x, y, 1, 1).data];
const near = (name, v, to, by = 3) => check(name, v.length === to.length && v.every((x, i) => Math.abs(x - to[i]) <= by), v + ' is not ' + to);
page.hud();
// A part of the page with a canvas in it, taken out and made anew many times, is not kept in the game.
for (let i = 0; i < 30; i++) {
  const part = document.createElement('div');
  part.innerHTML = '<i>x</i>'.repeat(150);
  const chart = document.createElement('canvas');
  part.append(chart);
  document.body.append(part);
  chart.getContext('2d').fillRect(0, 0, 9, 9);
  await new Promise((ok) => setTimeout(ok, 5));
  part.remove();
}
passed++;
// Parts of a page that take turns: each comes back, whatever was let go meanwhile, and is drawn on again.
const turns = Array.from({ length: 8 }, () => {
  const part = document.createElement('div'), chart = document.createElement('canvas');
  part.innerHTML = '<i>x</i>'.repeat(60);
  part.append(chart);
  return { part, chart };
});
for (let i = 0; i < 24; i++) {
  const { part, chart } = turns[i % 8], c = chart.getContext('2d');
  if (i < 8) c.fillStyle = '#00ff00';
  document.body.append(part);
  c.fillRect(0, 0, 9, 9);
  if (i > 15) near('a part that comes back ' + i, at(c, 4, 4), [0, 255, 0, 255]);
  await new Promise((ok) => setTimeout(ok, 5));
  part.remove();
  await new Promise((ok) => setTimeout(ok, 5));
}
page.hide();
