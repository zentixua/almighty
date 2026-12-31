// Several pages of one program: each with its own elements, styles and place, all of them on one account.
const wait = (ms) => new Promise((ok) => setTimeout(ok, ms));
const two = page.create(), three = page.create();
page.style('.a { width: 100px; height: 20px }'); two.style('.a { width: 200px; height: 30px }');
render(html`<div class="a">first</div>`, document.body);
render(html`<div class="a">second</div>`, two.body);
page.hud(); two.hud(); three.world({ at: [0, 100, 0], width: 64, height: 64 });
render(html`<div class="a" onClick=${() => {}}>third</div>`, three.body);
await wait(200);
const width = (p) => p.body.querySelector('.a').offsetWidth;
same('each has its own rules', [width(page), width(two)], [100, 200]);
two.body.append(document.body.firstChild);
await wait(50);
same('an element goes from one to another', [document.body.children.length, two.body.children.length, two.body.lastChild.offsetWidth], [0, 2, 200]);
const c = document.createElement('canvas'); c.width = c.height = 10; two.body.append(c);
c.getContext('2d').fillRect(0, 0, 10, 10); same('a canvas of the second', c.getContext('2d').getImageData(5, 5, 1, 1).data[3], 255);
// What one page draws may be kept beside the first, and what was drawn beside a page comes with it.
const from = document.createElement('canvas'); from.width = from.height = 10; const fg = from.getContext('2d'); fg.fillStyle = '#f00'; fg.fillRect(0, 0, 10, 10);
c.getContext('2d').drawImage(from, 0, 0); same('a canvas beside the first, on the second', [...c.getContext('2d').getImageData(5, 5, 1, 1).data], [255, 0, 0, 255]);
await wait(50);
const part = document.createElement('div'); part.append(from); two.body.append(part); await wait(50);
same('and it comes to the second with its drawing', [...fg.getImageData(5, 5, 1, 1).data], [255, 0, 0, 255]);
fg.fillRect(0, 0, 1, 1); same('and its colour', [...fg.getImageData(0, 0, 1, 1).data], [255, 0, 0, 255]);
const mover = two.body.querySelector('.a'); mover.animate([{ width: '200px' }, { width: '50px' }], { duration: 200, fill: 'forwards' });
await wait(500); same('a motion on the second', [mover.offsetWidth, two.head?.querySelectorAll('style').length ?? 0, document.head.querySelectorAll('style').length], [50, 0, 1]);
page.hide(); two.hide(); three.hide(); page.hud();
check('at most eight', attempt(() => { for (let i = 0; i < 8; i++) page.create(); return 'more'; }) === null);
page.hide();
