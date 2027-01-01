// A page with a rounded corner that clips needs a stencil: one of its own. ClientTests looks at the depth of the game's own picture before and after: other mods copy it by its format.
const wait = (ms) => new Promise((ok) => setTimeout(ok, ms));
// Corners clip where there is a stencil: not on Fabric before 26.4, and on 26.4 (it has SectionBufferBuilder) the game's OpenGL never switches the test on.
// How many of the picture's points one of the page's is, by something as wide as the page.
const seen = async () => { const shot = await game.shot(), s = shot.getWidth() / document.querySelector('.ruler').offsetWidth, at = (x, y) => [...game.bytes(shot, Math.round(x * s), Math.round(y * s), 1, 1)].slice(0, 3); const r = [at(50, 50), at(3, 3), at(97, 97), at(110, 50)]; game.close(shot); return r; };
const red = ([r, g, b]) => r > 200 && g < 60 && b < 60, clips = NEO && attempt(() => game('com.mojang.blaze3d.vertex.SectionBufferBuilder')) === null;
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
page.hide();
await wait(100);
const p = mc.player, eye = p.getEyePosition(), look = p.getLookAngle(), board = page.create();
board.world({ at: [eye.x + look.x * 2, eye.y + look.y * 2 - 0.5, eye.z + look.z * 2], width: 100, height: 100 });
board.style('.round { width: 100px; height: 100px; overflow: hidden; border-radius: 50px } .all { width: 200px; height: 200px; background: #f00 }');
render(html`<div class="round"><div class="all"></div></div>`, board.body);
await wait(600);
board.hide();
