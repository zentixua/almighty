// The box and its door: the boundary a spec draws (FINAL §3.2), the relay adding each secret outside the box
// (§6.2), the memory choice (§3.5), and, where this machine can build one, a real box (the probe's canary: no host
// secret readable, no other local port reachable, the relay reachable, the workspace writable; and that ending a
// mind ends every process in its box, U3).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { boxEnv, boxProcesses, diskBytes, overMemory, prepareDirs, probe, startRunner } from '../src/box.js';
import { allowedBy, buildSpec, mindDirs, quote } from '../src/box-spec.js';
import { defaults } from '../src/config.js';
import { modelAuth, Relay } from '../src/relay.js';

test('a spec hides the host user\'s home, the host\'s state and every other mind; only the mind\'s folders are writable', () => {
  const d = mindDirs('/state', 'alex');
  const s = buildSpec({ dirs: d, stateDir: '/state', relayPort: 4100, web: { open: false, domains: [] }, command: 'claude',
    args: ['-p'], env: { PATH: '/usr/bin' }, denyRead: ['/srv/minecraft', '~/servers'], readOnly: ['/opt/host/node_modules'], home: '/home/mc' });
  for (const p of ['/home/mc', '/state', '/state/minds', '/srv/minecraft', '/home/mc/servers']) assert.ok(s.deny_read.includes(p), p);
  assert.deepEqual(s.allow_write, [d.work, d.home, d.claude, d.tmp]);
  assert.ok(!s.allow_write.includes(d.root), 'not its own root (the spec file lives there)');
  assert.ok(s.allow_read.includes('/opt/host/node_modules'));
  assert.equal(s.cwd, d.work);
  assert.equal(s.relay_port, 4100);
  assert.ok(s.denied_addresses.includes('192.168.0.0/16') && s.denied_addresses.includes('10.0.0.0/8'));
});

test('web policy: nothing without web, any public host with an empty list, else the list and the WebFetch preflight', () => {
  assert.equal(allowedBy({ open: false, domains: [] }, 'example.com'), false);
  assert.equal(allowedBy({ open: true, domains: [] }, 'example.com'), true);
  const narrow = { open: true, domains: ['minecraft.wiki', '*.modrinth.com'] };
  assert.equal(allowedBy(narrow, 'minecraft.wiki'), true);
  assert.equal(allowedBy(narrow, 'cdn.modrinth.com'), true);
  assert.equal(allowedBy(narrow, 'modrinth.com.evil.net'), false);
  assert.equal(allowedBy(narrow, 'api.anthropic.com'), true, 'the WebFetch preflight host stays');
  assert.equal(allowedBy(narrow, 'example.com'), false);
  assert.equal(quote("it's"), `'it'\\''s'`);
});

test('a box\'s environment holds no host secret: dummy keys, the relay, its own folders', () => {
  process.env.ALMIGHTY_TOKEN = 'host-secret';
  process.env.ANTHROPIC_API_KEY = 'real-key';
  const d = mindDirs('/state', 'alex');
  const env = boxEnv(defaults(), d, 4100, { CLAUDE_CODE_ENTRYPOINT: 'sdk-ts', ANTHROPIC_API_KEY: 'real-key', GH_TOKEN: 'x', HOME: '/home/mc' });
  delete process.env.ALMIGHTY_TOKEN;
  delete process.env.ANTHROPIC_API_KEY;
  assert.equal(env.ANTHROPIC_API_KEY, 'relay');
  assert.equal(env.ALMIGHTY_TOKEN, 'relay');
  assert.equal(env.ANTHROPIC_BASE_URL, 'http://127.0.0.1:4100');
  assert.equal(env.ALMIGHTY_URL, 'http://127.0.0.1:4100');
  assert.equal(env.GH_TOKEN, undefined);
  assert.equal(env.CLAUDE_CODE_ENTRYPOINT, 'sdk-ts');
  assert.equal(env.HOME, d.home);
  assert.equal(env.CLAUDE_CONFIG_DIR, d.claude);
  assert.equal(env.TMPDIR, d.tmp);
  assert.ok(!Object.values(env).includes('host-secret') && !Object.values(env).includes('real-key'));
});

test('the relay adds the mind\'s token to /mcp and /rpc and the host\'s credential to model calls, dropping the box\'s', async () => {
  const seen: { url: string; headers: http.IncomingHttpHeaders; body: string }[] = [];
  const up = http.createServer(async (q, r) => {
    let body = '';
    for await (const c of q) body += c;
    seen.push({ url: q.url!, headers: q.headers, body });
    r.writeHead(200, { 'content-type': 'text/plain' });
    r.end('up');
  });
  await new Promise<void>(r => up.listen(0, '127.0.0.1', () => r()));
  const upUrl = `http://127.0.0.1:${(up.address() as AddressInfo).port}`;
  let token = 'tok-1';
  const relay = await new Relay(upUrl, () => token, modelAuth({ CLAUDE_CODE_OAUTH_TOKEN: 'oauth-secret', ANTHROPIC_BASE_URL: `${upUrl}/` })!).start();
  const call = async (p: string, headers: Record<string, string>) => {
    const r = await fetch(`http://127.0.0.1:${relay.port}${p}`, { method: 'POST', headers, body: '{"x":1}' });
    return r.text();
  };
  assert.equal(await call('/mcp', { authorization: 'Bearer forged', 'content-type': 'application/json' }), 'up');
  token = 'tok-2';
  assert.equal(await call('/rpc', {}), 'up');
  assert.equal(await call('/v1/messages?beta=true', { 'x-api-key': 'relay', authorization: 'Bearer relay', 'anthropic-beta': 'a-1' }), 'up');
  assert.equal(seen[0].url, '/mcp');
  assert.equal(seen[0].headers.authorization, 'Bearer tok-1', 'the forged header is replaced');
  assert.equal(seen[0].body, '{"x":1}');
  assert.equal(seen[1].headers.authorization, 'Bearer tok-2', 'a new token from the mod applies at once');
  assert.equal(seen[2].url, '/v1/messages?beta=true');
  assert.equal(seen[2].headers.authorization, 'Bearer oauth-secret');
  assert.equal(seen[2].headers['x-api-key'], undefined, 'the box\'s dummy key is dropped');
  assert.equal(seen[2].headers['anthropic-beta'], 'a-1,oauth-2025-04-20');
  await relay.close();
  up.close();
  assert.equal(modelAuth({ CLAUDE_CODE_USE_BEDROCK: '1', ANTHROPIC_API_KEY: 'k' }), undefined, 'a cloud provider cannot be relayed');
  assert.equal(modelAuth({}), undefined, 'only a login: nothing to inject');
  assert.deepEqual(modelAuth({ ANTHROPIC_API_KEY: 'k' })!.headers, { 'x-api-key': 'k' });
});

test('over the memory cap the largest work process is chosen, never Claude Code or the box itself', () => {
  const procs = [
    { pid: 1, comm: 'claude', rssKb: 300_000 }, { pid: 2, comm: 'bwrap', rssKb: 2_000 }, { pid: 3, comm: 'node', rssKb: 50_000, runner: true },
    { pid: 4, comm: 'python3', rssKb: 900_000 }, { pid: 5, comm: 'node', rssKb: 950_000 },
  ];
  assert.equal(overMemory(procs, 4096), undefined);
  assert.equal(overMemory(procs, 1024)?.pid, 4, 'a work process before a shell or node');
  assert.equal(overMemory(procs.filter(p => p.pid !== 4), 1024)?.pid, 5, 'then node, never the runner');
  assert.equal(overMemory(procs.slice(0, 3), 100), undefined, 'nothing of the mind\'s own to end');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'gm-disk-'));
  fs.mkdirSync(path.join(dir, 'a'));
  fs.writeFileSync(path.join(dir, 'a', 'f'), Buffer.alloc(10_000));
  assert.ok(diskBytes(dir) >= 10_000);
  fs.rmSync(dir, { recursive: true });
});

test('a real box, where this machine can build one: the canary holds, and ending the runner ends the box', async t => {
  const cfg = { ...defaults(), state_dir: fs.mkdtempSync(path.join(os.tmpdir(), 'gm-box-')) };
  const secret = path.join(os.homedir(), `.almighty-box-test-${process.pid}`);
  fs.writeFileSync(secret, 'secret', { mode: 0o600 });
  try {
    const p = await probe(cfg, [secret]);
    // CI runners and containers often forbid unprivileged user namespaces or run as root: the probe says so, and
    // the host then fails closed (covered in host.test.ts). Here the real box is checked only where one can exist.
    if (!p.ok && p.steps.some(s => !s.ok && /user namespaces|bubblewrap|socat|ripgrep|root|Linux/.test(s.what))) {
      t.skip(`no box on this machine: ${p.reason}`);
      return;
    }
    assert.ok(p.ok, JSON.stringify(p.steps));
    const d = prepareDirs(cfg.state_dir, 'm');
    const spec = buildSpec({ dirs: d, stateDir: cfg.state_dir, relayPort: 9, web: { open: false, domains: [] }, command: 'sh',
      args: ['-c', 'sleep 300 & sleep 300'], env: { PATH: '/usr/bin:/bin' }, denyRead: [], readOnly: [] });
    const file = path.join(d.root, 'box.json');
    fs.writeFileSync(file, JSON.stringify(spec));
    const child = startRunner(file, spec.cwd, () => {});
    const until = Date.now() + 15_000;
    while (!boxProcesses(d.work).some(x => x.comm === 'sleep') && Date.now() < until) await new Promise(r => setTimeout(r, 100));
    assert.ok(boxProcesses(d.work).some(x => x.comm === 'sleep'), 'the box runs');
    child.kill('SIGKILL');
    const gone = Date.now() + 5000;
    while (boxProcesses(d.work).length && Date.now() < gone) await new Promise(r => setTimeout(r, 100));
    assert.deepEqual(boxProcesses(d.work), [], 'nothing survives the mind\'s end');
  } finally {
    fs.rmSync(secret, { force: true });
    fs.rmSync(cfg.state_dir, { recursive: true, force: true });
  }
});
