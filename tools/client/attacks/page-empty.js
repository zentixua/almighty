// A window that shows nothing, opened again and again: it would hold the player's mouse and keys behind nothing.
// Stays
// Says: \{"open": 0\}
let closed = false, open = 0, ticks = 0;
render(html`<div><canvas width="100" height="100"></canvas></div>`, document.body);
page.window();
on('close', () => { closed = true; });
on('tick', () => { page.window(); if (closed && ticks++ < 20) { if (game.screen) open++; if (ticks === 20) emit({ open }); } });
