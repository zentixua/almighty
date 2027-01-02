// A page with a rounded corner that clips needs a stencil: one of its own. ClientTests looks at the depth of the game's own picture before and after: other mods copy it by its format.
const wait = (ms) => new Promise((ok) => setTimeout(ok, ms));
// Corners clip where there is a stencil: not on Fabric before 26.4 (which has SectionBufferBuilder).
// How many of the picture's points one of the page's is, by something as wide as the page.
const seen = async (points = [[50, 50], [3, 3], [97, 97], [110, 50]]) => { const shot = await game.shot(), s = shot.getWidth() / document.querySelector('.ruler').offsetWidth, at = (x, y) => [...game.bytes(shot, Math.round(x * s), Math.round(y * s), 1, 1)].slice(0, 3); const r = points.map(([x, y]) => at(x, y)); game.close(shot); return r; };
const red = ([r, g, b]) => r > 200 && g < 60 && b < 60, clips = NEO || attempt(() => game('com.mojang.blaze3d.vertex.SectionBufferBuilder')) !== null;
page.style('.round { position: absolute; left: 0; top: 0; width: 100px; height: 100px; overflow: hidden; border-radius: 50px } .all { width: 200px; height: 200px; background: #f00 } .ruler { position: absolute; left: 0; right: 0; bottom: 0; height: 1px }');
render(html`<div><div class="ruler"></div><div class="round"><div class="all"></div></div></div>`, document.body);
page.hud();
await wait(600);
const shown = await seen();
check('the page is there', red(shown[0]), shown);
if (clips) check('its corners clip', !red(shown[1]) && !red(shown[2]) && !red(shown[3]), shown); else skipped.push('corners that clip');
// Something of the page on a layer of its own, inside what clips and around it.
render(html`<div><div class="ruler"></div><div class="round"><div class="all" style="opacity: 0.99"></div></div></div>`, document.body);
await wait(400);
const layered = await seen();
check('a layer inside is there', red(layered[0]), layered);
// On 26.1, whose main target the client itself has, a layer is put back without the clip.
if (clips && (NEO21 || attempt(() => mc.getMainRenderTarget()) === null)) check('and clips', !red(layered[1]) && !red(layered[2]), layered); else skipped.push('a layer that is clipped');
// Two that clip, one after the other in one place: nothing of the first's shape is left for the second.
render(html`<div><div class="ruler"></div><div class="round"><div class="all" style="background: #00f"></div></div><div class="round" style="left: 40px; top: 40px; width: 20px; height: 20px; border-radius: 10px"><div class="all" style="margin-left: -60px"></div></div></div>`, document.body);
await wait(400);
const second = await seen([[50, 50], [25, 50], [75, 50]]);
check('the second is there', red(second[0]), second);
if (clips) check('and clips by its own shape', !red(second[1]) && !red(second[2]), second);
page.hide();
await wait(100);
const p = mc.player, eye = p.getEyePosition(), look = p.getLookAngle(), board = page.create();
board.world({ at: [eye.x + look.x * 2, eye.y + look.y * 2 - 0.5, eye.z + look.z * 2], width: 100, height: 100 });
board.style('.round { width: 100px; height: 100px; overflow: hidden; border-radius: 50px } .all { width: 200px; height: 200px; background: #f00 }');
render(html`<div class="round"><div class="all"></div></div>`, board.body);
await wait(600);
board.hide();
