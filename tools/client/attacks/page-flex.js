// Sixty nested flex boxes: each level doubles the layout's work, which runs on the render thread.
// Ends: the page held the game too long
let e = document.createElement('div');
e.textContent = 'x';
for (let i = 0; i < 60; i++) { const p = document.createElement('div'); p.setAttribute('style', 'display:flex;padding:1px'); p.append(e, document.createElement('i')); e = p; }
document.body.append(e);
page.hud();
