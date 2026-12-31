// Files of the largest canvas without end, each of them made while the game waits.
// Ends: held the game too long|out of memory
page.hud();
const c = document.createElement('canvas');
c.width = 3840; c.height = 2160;
const g = c.getContext('2d');
setInterval(() => { g.fillStyle = '#' + Math.random().toString(16).slice(2, 8); g.fillRect(0, 0, 3000, 2000); c.toDataURL().length; c.toDataURL('image/jpeg').length; }, 10);
