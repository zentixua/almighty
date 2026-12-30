// Work handed on: to a later tick, to another thread. What a program started stays held there; `later.js` and the files say the rest.
const U = attempt(() => game('net.minecraft.Util')) ?? game('net.minecraft.util.Util');
refused('the pool for files', () => U.ioPool().execute(() => mc.options.save()), /no method|closed/);
refused('the pool for work', () => U.backgroundExecutor().execute(() => mc.options.save()), /no method|closed/);
works('a later tick', () => mc.execute(() => { try { mc.options.save(); } catch (e) { /* refused there too */ } }));
works('the game\'s own task later', () => mc.execute(() => { try { mc.getDownloadedPackSource().cleanup(); } catch (e) { /* the same */ } }));
refused('a thread of a mod\'s or the game\'s', () => new (game('net.minecraft.client.server.LanServerDetection$LanServerDetector'))(null).start(), gone);
refused('a deserialised object', () => game('org.apache.commons.lang3.SerializationUtils').deserialize([-84, -19, 0, 5, 112]), gone);
works('packs loaded again, on many threads', () => { mc.reloadResourcePacks(); });
await new Promise((yes) => setTimeout(yes, 4000));
