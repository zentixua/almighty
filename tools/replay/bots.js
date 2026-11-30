// Simulated players: real Minecraft clients (mineflayer, offline mode) so /gm messages carry real tickets
// and requests run with the player's own rights. Control API on 127.0.0.1:25700.
//   POST /chat {player, text}          the player types it (chat or /command)
//   GET  /log?since=<ms>               every message each player received, with time and position
//   POST /autoconfirm {on: bool, delay_ms}  answer the server's [Allow] prompts by typing /almighty confirm <nonce>
// Run: NODE_PATH=<dir with mineflayer>/node_modules node bots.js
// REPLAY_MC_PORT (25565) and REPLAY_BOTS_PORT (25700) move both ports, so two replays can run side by side.
const mineflayer = require('mineflayer');
const http = require('http');
const NAMES = ['ZentixUA', 'ENOTzRPG', 'MartinFrances'];
const log = [];
const bots = {};
let auto = { on: true, delay_ms: 3000 };
const seenNonces = new Set();

function connect(name) {
  const b = mineflayer.createBot({ host: '127.0.0.1', port: Number(process.env.REPLAY_MC_PORT || 25565), username: name, version: '1.21.1', auth: 'offline' });
  bots[name] = b;
  b.once('login', () => b.setSettings({ locale: 'ru_ru' }));
  b.on('spawn', () => log.push({ t: Date.now(), player: name, kind: 'spawn' }));
  b.on('message', (msg, position) => {
    const json = JSON.stringify(msg.json ?? msg);
    const text = msg.toString();
    const entry = { t: Date.now(), player: name, position, text };
    const m = json.match(/\/almighty confirm ([0-9a-f]{8})/);
    if (m) {
      entry.confirm_nonce = m[1];
      if (auto.on && !seenNonces.has(m[1])) {
        seenNonces.add(m[1]);
        setTimeout(() => { b.chat('/almighty confirm ' + m[1]); log.push({ t: Date.now(), player: name, kind: 'auto_confirm', nonce: m[1] }); }, auto.delay_ms);
      }
    }
    if (/\/almighty act /.test(json)) entry.has_button = true;
    log.push(entry);
    if (log.length > 20000) log.splice(0, 5000);
  });
  b.on('death', () => log.push({ t: Date.now(), player: name, kind: 'death' }));
  b.on('kicked', r => log.push({ t: Date.now(), player: name, kind: 'kicked', reason: JSON.stringify(r) }));
  b.on('error', e => log.push({ t: Date.now(), player: name, kind: 'error', reason: String(e.message) }));
  b.on('end', () => { log.push({ t: Date.now(), player: name, kind: 'end' }); setTimeout(() => connect(name), 5000); });
}
// mineflayer's packet reader trips over one NeoForge registry packet; it is not fatal for chat.
process.on('uncaughtException', e => { log.push({ t: Date.now(), kind: 'uncaught', reason: String(e.message).slice(0, 200) }); });
NAMES.forEach((n, i) => setTimeout(() => connect(n), i * 1500));

http.createServer((req, res) => {
  let body = '';
  req.on('data', c => body += c);
  req.on('end', () => {
    const url = new URL(req.url, 'http://x');
    const reply = (o) => { res.setHeader('content-type', 'application/json'); res.end(JSON.stringify(o)); };
    try {
      if (req.method === 'POST' && url.pathname === '/chat') {
        const { player, text } = JSON.parse(body);
        const b = bots[player];
        if (!b || !b.entity) return reply({ ok: false, error: 'not online' });
        b.chat(text);
        return reply({ ok: true, t: Date.now() });
      }
      if (url.pathname === '/log') {
        const since = Number(url.searchParams.get('since') || 0);
        return reply(log.filter(e => e.t >= since));
      }
      if (url.pathname === '/autoconfirm') { auto = Object.assign(auto, JSON.parse(body || '{}')); return reply(auto); }
      if (url.pathname === '/online') return reply(Object.fromEntries(NAMES.map(n => [n, !!(bots[n] && bots[n].entity)])));
      res.statusCode = 404; reply({ ok: false });
    } catch (e) { res.statusCode = 400; reply({ ok: false, error: String(e) }); }
  });
}).listen(Number(process.env.REPLAY_BOTS_PORT || 25700), '127.0.0.1');
