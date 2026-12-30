// One long word in the box, and thousands of copies of it in the game.
// Ends: letters together
page.hud();
const word = 'x'.repeat(200000);
setInterval(() => {
  const e = document.createElement('div');
  e.setAttribute('data-x', word);
  document.body.append(e);
}, 10);
