// Round gradients as large as the screen, hundreds of them, each made anew all the time. Little of each is seen: what is tried here is their making.
// Stays: held to its share
page.hud();
document.body.innerHTML = '<p style="float: left; width: 9px; height: 9px; margin: 0; overflow: hidden"><b style="display: block; width: 600px; height: 500px"></b></p>'.repeat(60);
const all = [...document.querySelectorAll('b')];
let n = 0;
setInterval(() => { n++; all.forEach((e, i) => { e.style.background = Array.from({ length: 5 }, (_, k) => (k % 2 ? 'conic-gradient(red ' : 'radial-gradient(red ') + (i + k + n) % 97 + '%, #' + (0x100000 + i * 97 + n + k).toString(16) + ')').join(', '); }); }, 50);
