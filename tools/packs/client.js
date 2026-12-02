// E6.6 check: a real protocol client gets the pack push, downloads it (SHA-1), and sees pops. Args: host port name stayMs
const mineflayer = require(process.env.MINEFLAYER || '../loadtest/node_modules/mineflayer');
const crypto = require('crypto');
const [host, port, name, stay] = [process.argv[2], +process.argv[3], process.argv[4], +process.argv[5]];
const log = (o) => console.log(JSON.stringify({who: name, t: Date.now(), ...o}));
const bot = mineflayer.createBot({host, port, username: name, version: '1.21.1', auth: 'offline'});
bot._client.on('packet', async (data, meta) => {
  if (!/resource_pack/.test(meta.name)) return;
  log({packet: meta.name, url: data.url, hash: data.hash, uuid: data.uuid});
  if (meta.name !== 'add_resource_pack') return;
  try {
    const r = await fetch(data.url);
    const buf = Buffer.from(await r.arrayBuffer());
    log({download: r.status, bytes: buf.length, matches: crypto.createHash('sha1').update(buf).digest('hex') === data.hash});
  } catch (e) { log({downloadError: String(e)}); }
  for (const result of [3, 4, 0]) bot._client.write('resource_pack_receive', {uuid: data.uuid, result});
});
bot.on('spawn', () => log({spawned: true}));
bot.on('kicked', (r) => log({kicked: r}));
bot.on('error', (e) => log({error: String(e)}));
bot.on('end', () => process.exit(0));
setTimeout(() => bot.quit(), stay);
