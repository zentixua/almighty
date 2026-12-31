// The server's files by name: a program reads them, a page shows them, each asked for once (ClientTests.serve counts).
same('text by name', await media.text('media/t.json'), '{"n":[1,2]}');
same('JSON by name', await media.json('media/t.json'), { n: [1, 2] });
const png = await media.bytes('media/dot.png');
same('bytes by name', [png.length, png[0], png[1]], [70, 137, 80]);
const why = (p) => p.then(() => 'it came', (e) => e.message);
check('one that is not there says so', (await why(media.text('media/none.txt'))).includes('there is none'));
check('nothing beside media/', (await why(media.text('options.txt'))).includes('under media/'));
// And up: bytes of several parts, a text, an object; what cannot be says so.
const big = new Uint8Array(3000000); for (let i = 0; i < big.length; i += 1000) big[i] = 255;
same('bytes go up', await media.put('media/big.bin', big), { path: 'media/big.bin', bytes: 3000000, sum: 765000 });
same('a text goes up', (await media.put('media/a.txt', 'é')).bytes, 2);
same('an object goes up', (await media.put('media/a.json', { n: [1] })).bytes, 9);
check('nothing beside media/ goes up', (await why(media.put('options.txt', 'x'))).includes('under media/'));
check('nor more than a file holds', (await why(media.put('media/x.bin', new Uint8Array(8388609)))).includes('at most'));
const shown = (src) => new Promise((ok) => { const img = document.createElement('img'); img.onload = () => ok('load'); img.onerror = () => ok('error');
  setTimeout(() => ok('nothing'), 8000); img.setAttribute('style', 'width:20px;height:20px'); img.setAttribute('src', src); document.body.append(img); });
page.style('.dot { width: 20px; height: 20px; background-image: url(media/dot.png) }');
const dots = document.createElement('div'); dots.innerHTML = '<i class="dot"></i>'.repeat(20); document.body.append(dots);
page.hud();
same('a page shows it', await shown('media/dot.png'), 'load');
same('and not what is not there', await shown('media/none.png'), 'error');
same('nor a web address', await shown('https://example.invalid/a.png'), 'error');
page.hide();
