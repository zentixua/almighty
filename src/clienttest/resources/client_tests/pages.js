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
page.hide(); two.hide(); three.hide(); page.hud();
check('at most eight', attempt(() => { for (let i = 0; i < 8; i++) page.create(); return 'more'; }) === null);
page.hide();
