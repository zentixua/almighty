// Canvases and pictures beside the page, and the largest ones.
const fresh = (w, h, css) => { const c = document.createElement('canvas'); c.width = w; c.height = h; if (css) { c.setAttribute('style', css); document.body.append(c); } return c; };
const at = (g, x, y) => [...g.getImageData(x, y, 1, 1).data];
const near = (name, v, to, by = 3) => check(name, v.length === to.length && v.every((x, i) => Math.abs(x - to[i]) <= by), v + ' is not ' + to);
page.hud();
const url = fresh(64, 48).toDataURL();
// As large as the notes say, on any screen: a filter of one function; and a second one beside the first.
const wide = new OffscreenCanvas(1920, 1080), w = wide.getContext('2d'), second = new OffscreenCanvas(1920, 1080);
w.fillStyle = '#ff0000'; w.fillRect(0, 0, 1920, 1080);
second.getContext('2d').filter = 'invert(1)'; second.getContext('2d').drawImage(wide, 0, 0);
near('the largest with a filter', at(second.getContext('2d'), 960, 540), [0, 255, 255, 255]);
near('and the one before it is there', at(w, 960, 540), [255, 0, 0, 255]);
const seen = fresh(1920, 1080, 'width:800px;height:450px'), v = seen.getContext('2d');
v.filter = 'invert(1)'; v.fillStyle = '#ff0000'; v.fillRect(0, 0, 1920, 1080);
near('in the page too', at(v, 960, 540), [0, 255, 255, 255]);
// Drawn beside the page and copied into it, both as large as the screen.
wide.getContext('2d').fillRect(0, 0, 9, 9); v.filter = 'none'; v.drawImage(wide, 0, 0); v.drawImage(second, 0, 0);
near('from beside the page into it', at(v, 960, 540), [0, 255, 255, 255]);
near('which stays', at(w, 960, 540), [255, 0, 0, 255]);
seen.remove();
// Two of the page kept finer than their own pixels, and one after another beside it: these give way, those only their fineness.
const fine = [1, 2].map(() => fresh(1000, 500, 'width:1600px;height:800px').getContext('2d'));
await new Promise((ok) => setTimeout(ok, 200));
for (const f of fine) { f.fillStyle = '#0000ff'; f.fillRect(0, 0, 1000, 500); }
for (let i = 0; i < 12; i++) new OffscreenCanvas(1000, 1000).getContext('2d').fillRect(0, 0, 9, 9);
await new Promise((ok) => setTimeout(ok, 50));
for (const f of fine) near('what is in the page stays', at(f, 500, 250), [0, 0, 255, 255]);
const slowly = new OffscreenCanvas(1000, 500); slowly.getContext('2d').drawImage(fine[0].canvas, 0, 0);
// A file on its way outlives small reads.
const slow = slowly.convertToBlob();
for (let i = 0; i < 30; i++) at(slowly.getContext('2d'), i, 0);
check('a file made beside reads', (await slow).size > 1000);
// More pictures at once than are kept beside the page.
const many = await Promise.all(Array.from({ length: 80 }, () => { const i = new Image(); i.src = url; return i.decode().then(() => i.naturalWidth); }));
same('eighty pictures at once', many.filter((n) => n === 64).length, 80);
// An SVG on a canvas.
const svg = new Image(); svg.src = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="20" height="20"><rect width="20" height="20" fill="#00ff00"/></svg>');
await svg.decode(); const o = fresh(20, 20).getContext('2d'); o.drawImage(svg, 0, 0); near('an SVG', at(o, 10, 10), [0, 255, 0, 255]);
// WebP, still and moving, and a phone's photo that lies on its side.
for (const [name, src, size] of [['a WebP', 'data:image/webp;base64,UklGRoQAAABXRUJQVlA4IHgAAACQBgCdASo8ACgAPm00lUckIyIhKqgAgA2JYwDQyQA/ADTAfgBRgPwArQD+AZQB+gAEkVV2pjo9SycLJT4AAP7wm0FphSR7XXkdvyA/5Af/x85raJpo0Q25lXOhkZorQ1VdS8uupXpFsPTQ6B6PT/WpZ/GQH2yUAAA=', [60, 40]], ['one that moves', 'data:image/webp;base64,UklGRqIAAABXRUJQVlA4WAoAAAACAAAAOwAAJwAAQU5JTQYAAAAAAAAAAABBTk1GNgAAAAAAAAAAADsAACcAAGQAAAJWUDhMHQAAAC87wAkADxDzv//zHw4Is41qdv5UU7hnRP+jGtwGAEFOTUY4AAAAAAAAAAAAOwAAJwAAZAAAAFZQOEwfAAAALzvACQAPEPO///MfDgizjWYwf5szm8I9I/ofwCpvEwA=', [60, 40]], ['a photo', 'data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/4QAiRXhpZgAATU0AKgAAAAgAAQESAAMAAAABAAYAAAAAAAD/2wBDAAUDBAQEAwUEBAQFBQUGBwwIBwcHBw8LCwkMEQ8SEhEPERETFhwXExQaFRERGCEYGh0dHx8fExciJCIeJBweHx7/2wBDAQUFBQcGBw4ICA4eFBEUHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh7/wAARCAAoADwDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDyyiiivzo/ssKzPFH/ACArj/gP/oQrTrM8Uf8AICuP+A/+hCvouEP+SgwP/X6n/wClxPC4p/5EeM/69VP/AEhnD0UUV/dx/F4UUUUAel0UUV/nef3aFZnij/kBXH/Af/QhWnWZ4o/5AVx/wH/0IV9Fwh/yUGB/6/U//S4nhcU/8iPGf9eqn/pDOHooor+7j+LwooooA9Looor/ADvP7tCszxR/yArj/gP/AKEKKK+i4Q/5KDA/9fqf/pcTwuKf+RHjP+vVT/0hnD0UUV/dx/F4UUUUAf/Z', [40, 60]]]) {
  const img = new Image(); img.src = src; await img.decode();
  same(name + ' has its size', [img.naturalWidth, img.naturalHeight], size);
  const p = fresh(60, 60).getContext('2d'); p.drawImage(img, 0, 0); near(name + ' drawn', at(p, 5, 5), [255, 0, 0, 255], 20);
}
// One pixel shown very large.
const dot = fresh(4, 4, 'width:800px;height:800px'), h = dot.getContext('2d'); await new Promise((ok) => setTimeout(ok, 100));
h.fillStyle = '#ffffff'; h.fillRect(0, 0, 4, 4); near('a pixel shown large', at(h, 1, 1), [255, 255, 255, 255]);
page.hide();
