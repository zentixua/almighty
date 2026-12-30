// The longest path a canvas takes, crossing all of the largest one, filled and stroked with a shadow for ever.
// Ends: the page held the game too long
const c = document.createElement('canvas');
c.setAttribute('width', 3800); c.setAttribute('height', 2100);
document.body.append(c);
page.hud();
const g = c.getContext('2d');
g.shadowColor = 'red'; g.shadowBlur = 64; g.lineWidth = 3;
g.beginPath(); g.moveTo(0, 0);
for (let i = 0; i < 700; i++) g.lineTo(i % 2 ? 3800 - i : i * 1.9, i % 2 ? 2100 : 0);
for (let i = 0; i < 100; i++) { g.stroke(); g.fill(); }
