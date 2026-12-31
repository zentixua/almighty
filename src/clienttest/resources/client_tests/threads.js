// Work handed on: to a later tick, to another thread. What a program started stays held there; `later.js` and the files say the rest.
const U = attempt(() => game('net.minecraft.Util')) ?? game('net.minecraft.util.Util');
// On 26.x the pools are the game's own classes: a function given to one is asked on the client's thread, and held there as ever.
let pooled = 0, given = 0, elsewhere = 0;
for (const pool of ['ioPool', 'backgroundExecutor']) attempt(() => { U[pool]().execute(() => { pooled++; if (!mc.isSameThread()) elsewhere++; try { mc.options.save(); } catch (e) { /* refused */ } }); given++; });
works('a later tick', () => mc.execute(() => { try { mc.options.save(); } catch (e) { /* refused there too */ } }));
works('the game\'s own task later', () => mc.execute(() => { try { mc.getDownloadedPackSource().cleanup(); } catch (e) { /* the same */ } }));
refused('a thread of a mod\'s or the game\'s', () => new (game('net.minecraft.client.server.LanServerDetection$LanServerDetector'))(null).start(), gone);
refused('a deserialised object', () => game('org.apache.commons.lang3.SerializationUtils').deserialize([-84, -19, 0, 5, 112]), gone);
works('packs loaded again, on many threads', () => { mc.reloadResourcePacks(); });
await new Promise((yes) => setTimeout(yes, 4000));
same('what a program gave to another thread runs on the client\'s', [pooled, elsewhere], [given, 0]);
