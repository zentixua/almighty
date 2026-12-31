// A drawing of forty thousand shapes on a canvas: the game's thread must never reckon it.
// Stays: held to its share
// Says: "drawn"
page.hud();
const img = new Image();
img.src = URL.createObjectURL(new Blob(['<svg xmlns="http://www.w3.org/2000/svg" width="4096" height="2000">' + '<circle cx="2048" cy="1000" r="1000" fill="red" fill-opacity=".4"/>'.repeat(20000) + '</svg>']));
const c = document.createElement('canvas');
let n = 0;
setInterval(() => { c.getContext('2d').drawImage(img, 0, 0); if (++n === 20) emit('drawn'); }, 50);
