// Simulated players for tools/live (mineflayer, offline mode): the scripted cast of the live measurement.
//
//   node bots.js            (env: MC_HOST 127.0.0.1, MC_PORT 25565, BOTS_PORT 25700, GM_NAME Almighty, BOT_LOCALE en_us,
//                            MC_VERSION 1.21.1: the server's game version as minecraft-data names it)
//
// Control API on 127.0.0.1:BOTS_PORT:
//   POST /spawn {names}        log these players in (400 ms apart)
//   POST /chat {player, text}  the player types a line ("/gm ..." is a command)  -> {ok, t}
//   GET  /log?since=<ms>       what the players saw since then
//   GET  /online               {name: logged in and spawned}
//   POST /walk {names}         walk about from now on, a new heading every 1-3 s (seeded by the name), until /quit
//   POST /quit {names}         log out (no reconnect)
// The log keeps only what a measurement needs: lines that name the game master (its replies, public or private),
// the action bar (its status line: "heard you · thinking…", "used its budget"), when it changes for that player
// and every 10 s while it stays, and connection events (BOT_LOG_ALL=1: every chat line). Other players' public chat is left out (with many players it is most of the traffic).
const mineflayer = require('mineflayer');
const http = require('http');
const MC_HOST = process.env.MC_HOST || '127.0.0.1';
const MC_PORT = Number(process.env.MC_PORT || 25565);
const BOTS_PORT = Number(process.env.BOTS_PORT || 25700);
const GM = process.env.GM_NAME || 'Almighty';
const LOCALE = process.env.BOT_LOCALE || 'en_us';
const MC_VERSION = process.env.MC_VERSION || '1.21.1';
const LOG_ALL = !!process.env.BOT_LOG_ALL;   // also other players' public chat (small casts: whether a muted line reached anyone)
const log = [];
const bots = {};
const names = new Set();
const quit = new Set();
const lastBar = {};

// The buttons in a line (run_command click events, e.g. the mod's "/almighty act <id>"), with their label, so a driver
// can click one by typing its command (what a client does on a click).
function acts(json) {
  const out = [];
  const text = c => typeof c === 'string' ? c : !c || typeof c !== 'object' ? '' :
    (c.text || '') + (Array.isArray(c.extra) ? c.extra.map(text).join('') : '');
  const walk = c => {
    if (!c || typeof c !== 'object') return;
    const ce = c.clickEvent || c.click_event;
    if (ce && ce.action === 'run_command') out.push({ cmd: ce.value || ce.command, label: text(c).slice(0, 80) });
    for (const k of ['extra', 'with']) if (Array.isArray(c[k])) c[k].forEach(walk);
  };
  walk(json);
  return out;
}

function push(e) { log.push(e); if (log.length > 200000) log.splice(0, 50000); }

function connect(name) {
  const b = mineflayer.createBot({ host: MC_HOST, port: MC_PORT, username: name, version: MC_VERSION, auth: 'offline',
    viewDistance: 'tiny' });
  bots[name] = b;
  b.once('login', () => b.setSettings({ locale: LOCALE, viewDistance: 'tiny' }));
  b.on('spawn', () => push({ t: Date.now(), player: name, kind: 'spawn' }));
  b.on('message', (msg, position) => {
    const text = msg.toString();
    if (position === 'game_info') {
      // The server repeats its status line every 2 s: kept when it changes, and again every 10 s while it stays.
      const now = Date.now(), last = lastBar[name];
      if (last && last.text === text && now - last.t < 10000) return;
      lastBar[name] = { text, t: now };
      if (!text.includes(GM)) return;
      return push({ t: now, player: name, position, text });
    }
    if (!text.includes(GM) && !LOG_ALL) return;
    const a = acts(msg.json);
    push(a.length ? { t: Date.now(), player: name, position, text, acts: a } : { t: Date.now(), player: name, position, text });
  });
  b.on('kicked', r => push({ t: Date.now(), player: name, kind: 'kicked', reason: JSON.stringify(r).slice(0, 300) }));
  b.on('error', e => push({ t: Date.now(), player: name, kind: 'error', reason: String(e.message).slice(0, 300) }));
  b.on('end', () => {
    push({ t: Date.now(), player: name, kind: 'end' });
    // only the name's current client reconnects: a replaced one (a second /spawn of the name) would otherwise log in
    // again and kick the new one, every 5 s, forever (duplicate_login)
    if (!quit.has(name) && bots[name] === b) setTimeout(() => connect(name), 5000);
  });
}

// Walks about: the same headings for the same name, so that two measured runs ask the same of the server.
function walk(name) {
  let seed = [...name].reduce((h, c) => (h * 31 + c.charCodeAt(0)) >>> 0, 7);
  const next = () => (seed = (seed * 1664525 + 1013904223) >>> 0) / 2 ** 32;
  const step = () => {
    const b = bots[name];
    if (!names.has(name)) return;
    setTimeout(step, 1000 + next() * 2000);
    if (!b || !b.entity) return;   // between a kick and the next login
    b.look(next() * 2 * Math.PI, 0, true);
    b.setControlState('forward', true);
    b.setControlState('sprint', next() < 0.5);
    b.setControlState('jump', next() < 0.2);
  };
  step();
}

process.on('uncaughtException', e => push({ t: Date.now(), kind: 'uncaught', reason: String(e.message).slice(0, 200) }));

http.createServer((req, res) => {
  let body = '';
  req.on('data', c => body += c);
  req.on('end', () => {
    const url = new URL(req.url, 'http://x');
    const reply = o => { res.setHeader('content-type', 'application/json'); res.end(JSON.stringify(o)); };
    try {
      if (req.method === 'POST' && url.pathname === '/chat') {
        const { player, text } = JSON.parse(body);
        const b = bots[player];
        if (!b || !b.entity) return reply({ ok: false, error: 'not online' });
        const t = Date.now();
        b.chat(text);
        push({ t, player, kind: 'sent', text });
        return reply({ ok: true, t });
      }
      if (url.pathname === '/log') {
        const s = Number(url.searchParams.get('since') || 0);
        return reply(log.filter(e => e.t >= s));
      }
      if (req.method === 'POST' && url.pathname === '/spawn') {
        JSON.parse(body).names.forEach((n, i) => {
          names.add(n); quit.delete(n);
          if (!bots[n]) setTimeout(() => connect(n), i * 400);   // already connected (or reconnecting): kept
        });
        return reply({ ok: true });
      }
      if (req.method === 'POST' && url.pathname === '/walk') {
        JSON.parse(body).names.forEach(walk);
        return reply({ ok: true });
      }
      if (req.method === 'POST' && url.pathname === '/quit') {
        JSON.parse(body).names.forEach(n => {
          quit.add(n); names.delete(n);
          try { bots[n] && bots[n].quit(); } catch (e) { /* already gone */ }
          delete bots[n];
        });
        return reply({ ok: true });
      }
      if (url.pathname === '/online') return reply(Object.fromEntries([...names].map(n => [n, !!(bots[n] && bots[n].entity)])));
      res.statusCode = 404;
      reply({ ok: false });
    } catch (e) {
      res.statusCode = 400;
      reply({ ok: false, error: String(e) });
    }
  });
}).listen(BOTS_PORT, '127.0.0.1');
