// Half transparent elements one inside another: each is a layer as large as the screen. Fewer than a page may nest at all.
// Ends: nest at most 6 deep
page.window();
let at = document.body;
for (let i = 0; i < 30; i++) {
  const e = document.createElement('div');
  e.setAttribute('style', 'opacity:0.99;padding:1px;background:red');
  at.append(e);
  at = e;
}
at.textContent = 'x';
