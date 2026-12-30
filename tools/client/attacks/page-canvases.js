// Canvases enough to fill the game's memory.
// Ends: the canvases of a page hold at most
page.hud();
const add = () => {
  const c = document.createElement('canvas');
  c.setAttribute('width', 1500); c.setAttribute('height', 1500);
  document.body.append(c);
  c.getContext('2d').fillRect(0, 0, 9, 9);
  setTimeout(add, 20);
};
add();
