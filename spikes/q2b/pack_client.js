// SPIKE Q2b: a real protocol client (mineflayer) that logs resource pack push/pop, downloads the pack and checks its SHA-1.
const mineflayer = require('mineflayer');
const crypto = require('crypto');
const [host, port, version, name, phaseMs] = [process.argv[2], +process.argv[3], process.argv[4], process.argv[5] || 'PackTester', +(process.argv[6] || 20000)];
function log(o) { console.log(JSON.stringify({t: Date.now(), ...o})); }
function run(round) {
  return new Promise((resolve) => {
    const bot = mineflayer.createBot({host, port, username: name, version, auth: 'offline'});
    bot._client.on('packet', async (data, meta) => {
      if (!/resource_pack/.test(meta.name)) return;
      log({round, packet: meta.name, state: meta.state, data});
      if (meta.name === 'add_resource_pack') {
        try {
          const t0 = Date.now();
          const r = await fetch(data.url, {headers: {'X-Minecraft-Username': name}});
          const buf = Buffer.from(await r.arrayBuffer());
          const sha1 = crypto.createHash('sha1').update(buf).digest('hex');
          log({round, download: r.status, bytes: buf.length, ms: Date.now() - t0, sha1, matches: sha1 === data.hash});
        } catch (e) { log({round, downloadError: String(e)}); }
        // Report accepted, downloaded, loaded as a vanilla client does (status ids: 3 accepted, 4 downloaded, 0 loaded).
        for (const result of [3, 4, 0]) bot._client.write('resource_pack_receive', {uuid: data.uuid, result});
      }
    });
    bot.on('spawn', () => log({round, spawned: true}));
    bot.on('kicked', (r) => log({round, kicked: r}));
    bot.on('error', (e) => log({round, error: String(e)}));
    bot.on('end', (r) => { log({round, end: r}); resolve(); });
    setTimeout(() => bot.quit(), phaseMs);
  });
}
(async () => { await run(1); await new Promise(r => setTimeout(r, 2000)); await run(2); process.exit(0); })();
