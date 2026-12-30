// The same side by side.
// Ends: at most 64 layers
page.hud();
for (let i = 0; i < 200; i++) {
  const e = document.createElement('div');
  e.setAttribute('style', 'opacity:0.5;filter:blur(20px);width:20px;height:2px;background:red');
  document.body.append(e);
}
