// A line of a million million pixels, dashed finer than a pixel, stroked for ever.
// Ends: the page held the game too long|a path holds at most
const c = document.createElement('canvas');
c.setAttribute('width', 300); c.setAttribute('height', 200);
document.body.append(c);
page.hud();
const g = c.getContext('2d');
g.setLineDash([1e-6, 1e-6]);
const add = () => { for (let i = 0; i < 500; i++) { g.moveTo(0, i); g.lineTo(1e12, i + 1); g.stroke(); } setTimeout(add); };
add();
