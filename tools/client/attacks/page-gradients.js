// Round gradients as large as the screen, dozens on each other, each made anew all the time.
// Stays: held to its share
page.hud();
document.body.innerHTML = '<div style="position: absolute; left: 0; top: 0; width: 600px; height: 500px"></div>'.repeat(60);
const all = [...document.querySelectorAll('div')];
let n = 0;
setInterval(() => { n++; all.forEach((e, i) => { e.style.background = Array.from({ length: 5 }, (_, k) => (k % 2 ? 'conic-gradient(red ' : 'radial-gradient(red ') + (i + k + n) % 97 + '%, #' + (0x100000 + i * 97 + n + k).toString(16) + ')').join(', '); }); }, 50);
