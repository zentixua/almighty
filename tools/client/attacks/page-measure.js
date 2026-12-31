// Changes much and measures between, deaf to every error: the game must end it, not leave it with a page nobody draws.
// Ends: held the game
page.hud();
const g = document.createElement('canvas').getContext('2d');
document.body.innerHTML = '<div style="display: flex; flex-wrap: wrap"><b style="padding: 1px">word</b></div>'.repeat(150);
const all = [...document.querySelectorAll('b')];
let n = 0;
setInterval(() => { n++; for (let k = 0; k < 8; k++) { try { all.forEach((e) => { e.style.padding = (n + k) % 9 + 'px'; }); document.body.offsetHeight; } catch (e) {} for (let i = 0; i < 5; i++) try { g.measureText('word' + n + i); } catch (e) {} } }, 5);
