// Hundreds of round gradients, each made anew all the time.
// Stays: held to its share
page.hud();
document.body.innerHTML = '<i style="display: inline-block; width: 40px; height: 40px"></i>'.repeat(300);
const all = [...document.querySelectorAll('i')];
let n = 0;
setInterval(() => { n++; all.forEach((e, i) => { e.style.background = (i % 2 ? 'conic-gradient(red ' : 'radial-gradient(red ') + (i + n) % 97 + '%, #' + (0x100000 + i * 97 + n).toString(16) + ')'; }); }, 50);
