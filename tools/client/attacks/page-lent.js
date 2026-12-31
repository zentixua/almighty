// Pixels asked for and never taken: the game must not keep them.
// Stays: held to its share
// Says: "asked"
page.hud();
const c = document.createElement('canvas');
c.width = 2000; c.height = 1500;
const g = c.getContext('2d'), Real = Uint8Array;
g.fillRect(0, 0, 9, 9);
let n = 0;
setInterval(() => { globalThis.Uint8Array = function () { throw new Error('no'); }; try { g.getImageData(0, 0, 2000, 1500); } catch (e) {} globalThis.Uint8Array = Real; if (++n === 60) emit('asked'); }, 30);
