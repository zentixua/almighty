// The same as page-words, by what a field holds in place of an attribute.
// Ends: letters together|the page held the game too long
page.hud();
const word = 'x'.repeat(200000);
setInterval(() => {
  const e = document.createElement('input');
  document.body.append(e);
  e.value = word;
}, 10);
