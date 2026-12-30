// A clip of hundreds of crossing lines cut out of another: each doubling costs the game many times more.
// Ends: the clips of a canvas hold at most
const c = document.createElement('canvas');
c.setAttribute('width', 300); c.setAttribute('height', 200);
document.body.append(c);
page.hud();
const g = c.getContext('2d');
for (let k = 0; k < 2; k++) {
  g.beginPath(); g.moveTo(0, 0);
  for (let i = 0; i < 900; i++) g.lineTo((i * 7919) % 300, (i * 104729) % 200);
  g.clip();
}
