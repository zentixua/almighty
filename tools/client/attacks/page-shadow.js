// A canvas as large as a screen, and every shape with a shadow as wide as a program likes to name.
// Ends: the page held the game too long
const c = document.createElement('canvas');
c.setAttribute('width', 3800); c.setAttribute('height', 2100);
document.body.append(c);
page.hud();
const g = c.getContext('2d');
g.shadowColor = 'red'; g.shadowBlur = 1e9;
for (let i = 0; i < 1000; i++) g.fillRect(0, 0, 3800, 2100);
