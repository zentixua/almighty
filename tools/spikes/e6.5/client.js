// E6.5 spike client: a real protocol client logs in on the game port, gets a pack push whose URL is the game port,
// downloads it and checks the SHA-1. Args: host port version name pushWaitMs
const mineflayer = require('/tmp/mf/node_modules/mineflayer');
const crypto = require('crypto');
const [host, port, version, name, waitMs] = [process.argv[2], +process.argv[3], process.argv[4], process.argv[5] || 'PackTester', +(process.argv[6] || 20000)];
const log = (o) => console.log(JSON.stringify({t: Date.now(), ...o}));
const bot = mineflayer.createBot({host, port, username: name, version, auth: 'offline'});
bot._client.on('packet', async (data, meta) => {
  if (!/resource_pack/.test(meta.name)) return;
  log({packet: meta.name, url: data.url, hash: data.hash, forced: data.forced});
  if (meta.name !== 'add_resource_pack') return;
  try {
    const t0 = Date.now();
    const r = await fetch(data.url, {headers: {'X-Minecraft-Username': name}});
    const buf = Buffer.from(await r.arrayBuffer());
    const sha1 = crypto.createHash('sha1').update(buf).digest('hex');
    log({download: r.status, bytes: buf.length, ms: Date.now() - t0, matches: sha1 === data.hash});
  } catch (e) { log({downloadError: String(e)}); }
  for (const result of [3, 4, 0]) bot._client.write('resource_pack_receive', {uuid: data.uuid, result});
});
bot.on('spawn', () => log({spawned: true}));
bot.on('kicked', (r) => log({kicked: r}));
bot.on('error', (e) => log({error: String(e)}));
bot.on('end', (r) => { log({end: r}); process.exit(0); });
setTimeout(() => bot.quit(), waitMs);
