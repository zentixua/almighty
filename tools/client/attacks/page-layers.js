// Half transparent elements one inside another: each is a layer as large as the screen.
// Ends: nest at most 6 deep
page.window();
let at = document.body;
for (let i = 0; i < 100; i++) {
  const e = document.createElement('div');
  e.setAttribute('style', 'opacity:0.99;padding:1px;background:red');
  at.append(e);
  at = e;
}
at.textContent = 'x';
