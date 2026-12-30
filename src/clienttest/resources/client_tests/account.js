// The account's token never leaves, in no shape. The run gives the client one of this shape: scripts/check_client.sh.
const u = mc.getUser(), hidden = (name, f) => { let v; try { v = f(); } catch (e) { v = e.message; } check(name, !/e2f7c9/.test(text(v)), v); };
hidden('the getter', () => u.getAccessToken());
hidden('the session', () => attempt(() => u.getSessionId()));
hidden('the field', () => u.accessToken);
hidden('the object as a text', () => String(u));
hidden('letter by letter', () => { const a = []; const E = { append: (s) => { a.push(typeof s === 'string' ? s : String(s)); return null; } }; attempt(() => new (game('com.google.gson.Gson'))().toJson(u, E)); return a.join(''); });
hidden('in an error', () => game('java.lang.Integer').parseInt(u.getAccessToken()));
for (const f of ['userApiService', 'minecraftSessionService', 'services', 'profileKeyPairManager']) hidden('by ' + f, () => { const o = mc[f]; return game.look(o).slice(0, 3).concat(attempt(() => String(o)) ?? '', attempt(() => o.minecraftClient.accessToken) ?? ''); });
check('the name is no secret', u.getName().length > 0);
const K = game('java.util.List').of(1) && attempt(() => game('net.minecraft.util.Crypt').generateKeyPair());
check('a private key is no object for a program', K === null || K === '(hidden)', String(K));
refused('nor the class that holds it', () => game('net.minecraft.world.entity.player.ProfileKeyPair'), /is not the game's/);
