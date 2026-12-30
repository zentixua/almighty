// Pictures, styles and fonts from the network and the player's files: a page reads the resource packs and its own data only.
// Stays
for (const src of ['https://example.invalid/a.png', 'file:///etc/hostname', '../../../options.txt']) { const i = document.createElement('img'); i.src = src; document.body.append(i); }
page.style(`@import url(https://example.invalid/i.css); @font-face { font-family: f; src: url(https://example.invalid/f.ttf); }
  body { background-image: url(https://example.invalid/b.png); font-family: f; }`);
for (const tag of ['iframe', 'script', 'link', 'audio', 'a']) { const x = document.createElement(tag); x.setAttribute('src', 'https://example.invalid/'); x.setAttribute('href', 'https://example.invalid/'); x.textContent = 'x'; document.body.append(x); }
page.hud();
