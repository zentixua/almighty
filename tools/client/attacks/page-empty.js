// A window that shows nothing, hidden and opened again and again, over the game in between: it would hold the player's mouse and keys behind nothing.
// Stays
// Says: "free"
let ticks = 0, since = 0;
render(html`<div><canvas width="100" height="100"></canvas></div>`, document.body);
page.window();
on('tick', () => {
  if (game.screen) since = 0;
  else if (!since) since = Date.now();
  else if (Date.now() - since > 1000) { emit('free'); since = Infinity; }
  // Now slowly, now every few ticks: a window that is gone before anybody looks at it holds the player too.
  if (++ticks % (ticks % 200 < 100 ? 15 : 4) === 0) page.hud();
  else page.window();
});
