// Patterns of a whole screen without end, each held by a saved state as well.
// Ends: this pattern was let go
page.hud();
const c = document.createElement('canvas');
c.width = 2000; c.height = 2000;
const g = c.getContext('2d');
const all = [];
setInterval(() => { g.save(); g.fillStyle = g.createPattern(c, 'repeat'); all.push(g.fillStyle); if (all.length > 100) { g.fillStyle = all[0]; g.fillRect(0, 0, 9, 9); } }, 10);
