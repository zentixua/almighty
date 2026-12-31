// Canvases beside the page without end: whether a program still holds one cannot be known, so the oldest are let go.
// Stays: held to its share
// Says: "made": 300
page.hud();
let made = 0;
const more = () => {
  const c = document.createElement('canvas');
  c.width = 1000; c.height = 1000;
  c.getContext('2d').fillRect(0, 0, 9, 9);
  if (++made === 300) emit({ made });
  setTimeout(more, 5);
};
more();
