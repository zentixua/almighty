// Spike: a stand-in for the mod's bridge, enough for `--check` and an idle host. No model, no server.
// usage: node fake-bridge.mjs [port] [address]   (token: host-token)
import http from 'node:http';
const seen = new Set();
http.createServer(async (q, r) => {
  let b = '';
  for await (const c of q) b += c;
  const out = (s, o) => { r.writeHead(s, { 'content-type': 'application/json' }); r.end(JSON.stringify(o)); };
  if (q.headers.authorization !== 'Bearer host-token') return out(401, { ok: false, error: { code: 'auth', message: 'wrong token' } });
  const { method, params } = JSON.parse(b);
  if (!seen.has(method)) { seen.add(method); console.log('call', method); }
  if (method === 'host.limit') console.log('limit', JSON.stringify(params));
  if (method === 'host.poll') { await new Promise(x => setTimeout(x, 1000 * (params.wait ?? 0))); return out(200, { ok: true, result: { next: 0, items: [] } }); }
  if (method === 'host.minds') return out(200, { ok: true, result: { minds: [] } });
  if (method === 'file') return out(200, { ok: true, result: { text: 'BASE' } });
  return out(200, { ok: true, result: {} });
}).listen(Number(process.argv[2] ?? 25650), process.argv[3] ?? '127.0.0.1');
