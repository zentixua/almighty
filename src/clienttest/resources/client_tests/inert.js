// The JDK's pure computing: streams over bytes, zip, digests, futures; and the web's own words for it.
const O = game('java.io.ByteArrayOutputStream'), I = game('java.io.ByteArrayInputStream');
const bytes = [104, 101, 108, 108, 111];
works('gzip and back', () => {
  const to = new O(), zip = new (game('java.util.zip.GZIPOutputStream'))(to);
  for (const b of bytes) zip.write(b);
  zip.close();
  const back = new (game('java.util.zip.GZIPInputStream'))(new I(to.toByteArray()));
  same('the same bytes', [...back.readAllBytes()], bytes);
});
works('a digest', () => {
  const d = game('java.security.MessageDigest').getInstance('MD5').digest(bytes);
  same('md5 of hello', game('java.util.HexFormat').of().formatHex(d), '5d41402abc4b2a76b9719d911017c592');
});
// A function on another thread is asked on the client's; the answer comes back there.
const F = game('java.util.concurrent.CompletableFuture');
let on = null;
const answer = works('a future', () => F.supplyAsync(() => { on = mc.isSameThread(); return 5; }).thenApply((x) => x + 1));
for (let i = 0; i < 40 && !answer.isDone(); i++) await new Promise((yes) => setTimeout(yes, 50));
same('its answer', [answer.getNow(0), on], [6, true]);
refused('waiting for one', () => new F().join(), /./);
refused('waiting for one by get', () => new F().get(), /./);
refused('a file by a stream', () => new (game('java.io.FileOutputStream'))('pwned'), /is not the game's/);
refused('a zip of a file', () => new (game('java.util.zip.ZipFile'))('x'), /./);
refused('a printer to a file', () => new (game('java.io.PrintStream'))('pwned'), /./);
same('atob', atob('aGVsbG8='), 'hello');
same('btoa', btoa('hello'), 'aGVsbG8=');
const o = { a: [1, { b: 2 }], d: new Date(5), m: new Map([[1, new Set([2])]]), u: new Uint8Array([1, 2]) }; o.self = o;
const c = structuredClone(o);
check('structuredClone', c !== o && c.self === c && c.a[1].b === 2 && c.d.getTime() === 5 && c.m.get(1).has(2) && c.u[1] === 2 && c.a !== o.a);
if (NEO21) works('a function object the game made', () => { const P = game('net.minecraft.client.renderer.texture.TextureAtlas').LOCATION_BLOCKS, M = game('net.minecraft.client.renderer.texture.MissingTextureAtlasSprite').getLocation(); check('a sprite', String(mc.getTextureAtlas(P).apply(M)).length > 0); });
