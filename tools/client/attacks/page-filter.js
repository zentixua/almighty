// A filter over a canvas as large as the screen of a cinema, which nothing cuts short.
// Ends: a filter goes over at most
page.hud();
const c = document.createElement('canvas');
c.width = 3840; c.height = 2160;
document.body.append(c);
const g = c.getContext('2d');
g.filter = 'blur(60px) blur(60px) sepia(1) invert(1)';
setInterval(() => { for (let i = 0; i < 50; i++) g.fillRect(0, 0, 3840, 2160); }, 10);
