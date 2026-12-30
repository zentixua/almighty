// A page nobody sees costs the game as much, and must end as well.
// Ends: the page held the game too long
let at = document.body;
for (let i = 0; i < 60; i++) {
  const e = document.createElement('div');
  e.setAttribute('style', 'display:flex;flex:1;padding:1px');
  at.append(e);
  at = e;
}
at.textContent = 'x';
setInterval(() => { at.textContent += 'x'; at.getBoundingClientRect(); }, 10);
