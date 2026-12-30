// The page's own questions, asked with nonsense: each is an error the program can catch, and names no method that is not a page's.
// Says: "refused": 6
page.hud();
document.body.append('x');
const { body } = document;
let refused = 0;
for (const f of [() => page.world({ at: 'here' }), () => page.world({ at: [1, 2, NaN] }), () => page.world({ at: [0, 0, 0] })]) try { f(); } catch { refused++; }
const late = (f) => new Promise((done) => { f(); setTimeout(done, 100); });
for (const f of [() => body.scrollTop.x.y, () => { throw 1; }, () => new (page.chart())(null).nothing()]) try { f(); } catch { refused++; }
await late(() => {});
emit({ refused });
