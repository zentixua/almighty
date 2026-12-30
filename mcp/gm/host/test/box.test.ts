// The box and its door: the boundary a spec draws (FINAL §3.2), the relay adding each secret outside the box
// (§6.2), the memory choice (§3.5), and, where this machine can build one, a real box (the probe's canary: no host
// secret readable, no other local port reachable, the relay reachable, the workspace writable; and that ending a
// mind ends every process in its box, U3).
import { test, type TestContext } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, type ChildProcess } from 'node:child_process';
import { once } from 'node:events';
import fs from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { boxDenyRead, boxEnv, boxMemoryFiles, boxPath, boxReadOnly, boxProcesses, diskBytes, overMemory, prepareDirs, probe, startRunner } from '../src/box.js';
import { allowedBy, buildSpec, CLOSED_ROOT, closedCanary, hostTmp, mindDirs, programRoots, PROGRAM_ROOTS, quote, RUNTIME_SHARED_TMP, socketDir, type WebPolicy } from '../src/box-spec.js';
import { defaults } from '../src/config.js';
import { waitFor } from './fakes.js';
import { fitCall, modelAuth, Relay, structure, type Usage } from '../src/relay.js';

/** The box is Linux's; elsewhere the host never builds one (box.ts, probe), so what draws its boundary has no meaning. */
const BOX = { skip: process.platform === 'win32' && 'no boxes on Windows: their paths are POSIX paths' };
/** The same for what a box needs of Linux itself: its temp folder and the length of a socket's path. */
const LINUX = { skip: process.platform !== 'linux' && 'boxes need Linux' };

test('a spec hides the host user\'s home, the host\'s state and every other mind; only the mind\'s folders are writable', BOX, () => {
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
  assert.equal(allowedBy(narrow, 'modrinth.com'), true, '*.modrinth.com covers modrinth.com itself');
  assert.equal(allowedBy(narrow, 'evilmodrinth.com'), false);
  for (const h of ['127.0.0.1', '[::ffff:127.0.0.1]', '::1', '169.254.169.254', '10.0.0.5', 'localhost', 'a.localhost', 'LOCALHOST.'])
    assert.equal(allowedBy({ open: true, domains: [] }, h), false, `${h}: an address or localhost, never`);
  assert.equal(allowedBy(narrow, 'modrinth.com.evil.net'), false);
  assert.equal(allowedBy(narrow, 'api.anthropic.com'), true, 'the WebFetch preflight host stays');
  assert.equal(allowedBy(narrow, 'example.com'), false);
  assert.equal(quote("it's"), `'it'\\''s'`);
});

test('a box\'s environment holds no host secret: the relay\'s key, the relay, its own folders', () => {
  process.env.ALMIGHTY_TOKEN = 'host-secret';
  process.env.ANTHROPIC_API_KEY = 'real-key';
  const d = mindDirs('/state', 'alex');
  const env = boxEnv(d, 4100, 'box-key', 'ANTHROPIC_API_KEY', { CLAUDE_CODE_ENTRYPOINT: 'sdk-ts', ANTHROPIC_API_KEY: 'real-key', GH_TOKEN: 'x', HOME: '/home/mc' });
  delete process.env.ALMIGHTY_TOKEN;
  delete process.env.ANTHROPIC_API_KEY;
  assert.equal(env.ANTHROPIC_API_KEY, 'box-key');
  assert.equal(env.ALMIGHTY_TOKEN, 'box-key');
  assert.equal(env.ANTHROPIC_BASE_URL, 'http://127.0.0.1:4100');
  assert.equal(env.ALMIGHTY_URL, 'http://127.0.0.1:4100');
  assert.equal(env.GH_TOKEN, undefined);
  assert.equal(env.CLAUDE_CODE_ENTRYPOINT, 'sdk-ts');
  assert.equal(env.HOME, d.home);
  assert.equal(env.CLAUDE_CONFIG_DIR, d.claude);
  assert.equal(env.TMPDIR, d.tmp);
  assert.equal(env.CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC, '1', 'no telemetry or update traffic out of a box');
  assert.ok(!Object.values(env).includes('host-secret') && !Object.values(env).includes('real-key'));
});

test('a box gets the owner\'s settings for models, and nothing that may hold a secret; nothing else of the host\'s', () => {
  const set = { ANTHROPIC_MODEL: 'opus', ANTHROPIC_DEFAULT_OPUS_MODEL: 'claude-opus-5-5', ANTHROPIC_DEFAULT_HAIKU_MODEL: 'claude-haiku-5-5',
    CLAUDE_CODE_SUBAGENT_MODEL: 'sonnet', CLAUDE_CODE_PROMPT_CACHE_TTL: '1h', ANTHROPIC_MODEL_KEY: 'not-a-pin', ANTHROPIC_CUSTOM_HEADERS: 'X-Key: s',
    CLAUDE_CODE_EXTRA_BODY: '{}', CLAUDE_CODE_MAX_CONCURRENT_SUBAGENTS: '4', DISABLE_PROMPT_CACHING_OPUS: '1' };
  Object.assign(process.env, set);
  const env = boxEnv(mindDirs('/state', 'alex'), 4100, 'box-key', 'CLAUDE_CODE_OAUTH_TOKEN', {});
  for (const k of Object.keys(set)) delete process.env[k];
  assert.equal(env.ANTHROPIC_MODEL, 'opus');
  assert.equal(env.ANTHROPIC_DEFAULT_OPUS_MODEL, 'claude-opus-5-5');
  assert.equal(env.ANTHROPIC_DEFAULT_HAIKU_MODEL, 'claude-haiku-5-5');
  assert.equal(env.CLAUDE_CODE_SUBAGENT_MODEL, 'sonnet');
  assert.equal(env.CLAUDE_CODE_PROMPT_CACHE_TTL, '1h');
  assert.equal(env.CLAUDE_CODE_MAX_CONCURRENT_SUBAGENTS, '4');
  assert.equal(env.DISABLE_PROMPT_CACHING_OPUS, '1');
  for (const k of ['ANTHROPIC_MODEL_KEY', 'ANTHROPIC_CUSTOM_HEADERS', 'CLAUDE_CODE_EXTRA_BODY']) assert.equal(env[k], undefined, k);
  assert.equal(env.CLAUDE_CODE_OAUTH_TOKEN, 'box-key', 'the relay\'s key, under the name of the owner\'s credential');
  assert.equal(env.ANTHROPIC_API_KEY, undefined);
});

test('a box reads only what it is given: / is closed, the program roots re-opened (VISION, Limits); the probe looks into a closed folder', () => {
  const cfg = defaults();
  assert.ok(boxDenyRead(cfg, []).includes(CLOSED_ROOT), '/ is denied: the runtime expands it into the root\'s children at each start');
  const open = boxReadOnly(cfg);
  for (const p of programRoots()) assert.ok(open.includes(p), `${p} re-opened`);
  for (const p of ['/srv', '/opt', '/mnt', '/var', '/run', '/home', '/root', '/media', '/tmp']) assert.ok(!PROGRAM_ROOTS.includes(p), `${p} stays closed`);
  assert.deepEqual(programRoots(p => ['/usr', '/etc', '/lib64'].includes(p)), ['/usr', '/lib64', '/etc'], 'only the roots that exist');
  // The spec: the mind's folders and the program roots under the closed /.
  const d = mindDirs('/home/mc/state', 'alex');
  const s = buildSpec({ dirs: d, stateDir: '/home/mc/state', relayPort: 1, web: { open: false, domains: [] }, command: 'claude', args: [],
    env: {}, denyRead: boxDenyRead(cfg, []), readOnly: open, home: '/home/mc' });
  assert.ok(s.deny_read.includes('/'));
  for (const p of [d.work, d.home, d.claude, d.tmp, '/usr', '/etc']) assert.ok(s.allow_read.includes(p) || !fs.existsSync(p), p);
  // The canary: a closed top-level folder holding something, under no re-opened folder; inside a box it is an empty
  // tmpfs, so its entry must be gone.
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'almighty-root-'));
  try {
    for (const p of ['usr/bin', 'etc/x', 'home/mc/state/minds/alex/work', 'srv/drop/upload']) fs.mkdirSync(path.join(root, p), { recursive: true });
    fs.mkdirSync(path.join(root, 'mnt'));
    const c = closedCanary([path.join(root, 'home/mc/state/minds/alex/work')], root);
    assert.deepEqual(c, { dir: path.join(root, 'srv'), entry: 'drop' }, 'not a program root, not a parent of a re-opened folder, not an empty one');
    assert.equal(closedCanary([path.join(root, 'home/mc/state/minds/alex/work'), path.join(root, 'srv')], root), undefined);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test('no box reads the host\'s secrets or the server it serves, wherever they live; the probe checks this same list', BOX, () => {
  const cfg = { ...defaults(), token_file: '/srv/minecraft/config/almighty/token', workspace: { ...defaults().workspace, deny_read: ['/opt/keys'] } };
  const deny = boxDenyRead(cfg, ['/run/credentials/h/token', '/etc/almighty/host.toml']);
  for (const p of ['/srv/minecraft', '/run/credentials/h/token', '/etc/almighty/host.toml', '/opt/keys']) assert.ok(deny.includes(p), p);
  const odd = boxDenyRead({ ...defaults(), token_file: '/run/credentials/h/token' }, []);
  assert.ok(odd.includes('/run/credentials/h/token'), 'a token file outside a server: the file itself');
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
  const relay = await new Relay({ bridgeUrl: upUrl, token: () => token, web: () => ({ open: false, domains: [] }), auth: modelAuth({ CLAUDE_CODE_OAUTH_TOKEN: 'oauth-secret', ANTHROPIC_BASE_URL: `${upUrl}/`,
    ANTHROPIC_CUSTOM_HEADERS: 'X-Tenant: craft\nno colon here\nnocolon\nbad name: x\nHost: elsewhere\nanthropic-beta: mine-1\nX-Gate: a:b' })! }).start();
  const call = async (p: string, headers: Record<string, string>) => {
    const r = await fetch(`http://127.0.0.1:${relay.port}${p}`, { method: 'POST', headers, body: '{"x":1}' });
    return r.text();
  };
  const key = relay.key;
  assert.equal(await call('/mcp', { authorization: `Bearer ${key}`, 'content-type': 'application/json' }), 'up');
  token = 'tok-2';
  assert.equal(await call('/rpc', { authorization: `Bearer ${key}` }), 'up');
  assert.equal(await call('/v1/messages?beta=true', { 'x-api-key': key, 'anthropic-beta': 'a-1' }), 'up');
  assert.equal(seen[0].url, '/mcp');
  assert.equal(seen[0].headers.authorization, 'Bearer tok-1', 'the box\'s key is replaced');
  assert.equal(seen[0].body, '{"x":1}');
  assert.equal(seen[1].headers.authorization, 'Bearer tok-2', 'a new token from the mod applies at once');
  assert.equal(seen[2].url, '/v1/messages?beta=true');
  assert.equal(seen[2].headers.authorization, 'Bearer oauth-secret');
  assert.equal(seen[2].headers['x-api-key'], undefined, 'the box\'s key is dropped');
  assert.equal(seen[2].headers['anthropic-beta'], 'a-1', 'as Claude Code sent it');
  assert.deepEqual([seen[2].headers['x-tenant'], seen[2].headers['x-gate']], ['craft', 'a:b'], 'the owner\'s own headers are added outside the box');
  assert.equal(seen[2].headers.host, new URL(upUrl).host);
  assert.deepEqual(Object.keys(modelAuth({ ANTHROPIC_API_KEY: 'k', ANTHROPIC_CUSTOM_HEADERS: 'no colon here\nnocolon\nbad name: x\nX-A: b' })!.own), ['x-a'], 'a line that is no header is skipped');
  assert.equal(seen[0].headers['x-tenant'], undefined, 'to the model only');
  await relay.close();
  up.close();
  assert.equal(modelAuth({ CLAUDE_CODE_USE_BEDROCK: '1', ANTHROPIC_API_KEY: 'k' }), undefined, 'a cloud provider cannot be relayed');
  assert.equal(modelAuth({}), undefined, 'only a login: nothing to inject');
  assert.deepEqual(modelAuth({ ANTHROPIC_API_KEY: 'k' })!.headers, { 'x-api-key': 'k' });
});

/** One raw request through the relay: the request line as given (absolute-form included). */
function raw(port: number, target: string, headers: Record<string, string>): Promise<number> {
  return new Promise((res, rej) => {
    const q = http.request({ host: '127.0.0.1', port, method: 'GET', path: target, headers }, r => { r.resume(); res(r.statusCode ?? 0); });
    q.on('error', rej);
    q.end();
  });
}

test('the relay sends nothing elsewhere: absolute or // targets, other paths, no key, or a spent budget are refused', async () => {
  let hits = 0;
  const up = http.createServer((_q, r) => { hits++; r.end('up'); });
  await new Promise<void>(r => up.listen(0, '127.0.0.1', () => r()));
  const upUrl = `http://127.0.0.1:${(up.address() as AddressInfo).port}`;
  let allow = true;
  const relay = await new Relay({ bridgeUrl: upUrl, token: () => 't', web: () => ({ open: false, domains: [] }), auth: modelAuth({ ANTHROPIC_API_KEY: 'k', ANTHROPIC_BASE_URL: upUrl })!, allowModel: () => allow }).start();
  const key = { 'x-api-key': relay.key };
  assert.equal(await raw(relay.port, `//127.0.0.1:${(up.address() as AddressInfo).port}/v1/messages`, key), 400);
  assert.equal(await raw(relay.port, `${upUrl}/v1/messages`, key), 400);
  assert.equal(await raw(relay.port, '/v1/organizations/me', key), 404, 'only the model paths Claude Code uses');
  assert.equal(await raw(relay.port, '/mcp/../v1/x', key), 404);
  assert.equal(await raw(relay.port, '/v1/messages', {}), 401, 'another local process without the key');
  assert.equal(await raw(relay.port, '/mcp', { authorization: 'Bearer wrong' }), 401);
  assert.equal(hits, 0);
  assert.equal(await raw(relay.port, '/v1/messages', key), 405, 'each path takes only its own methods');
  assert.equal(await raw(relay.port, '/constructor', key), 404);
  // A bodyless method with a body (how a smuggled second request would ride along) is refused.
  assert.equal(await raw(relay.port, '/v1/models', { ...key, 'transfer-encoding': 'chunked' }), 400);
  assert.equal(hits, 0);
  // Each request upstream gets a connection of its own: nothing the box sends can start another request.
  let conns = 0;
  up.on('connection', () => conns++);
  assert.equal(await raw(relay.port, '/v1/models', key), 200);
  assert.equal(await raw(relay.port, '/v1/models', key), 200);
  assert.equal(conns, 2);
  allow = false;
  assert.equal(await raw(relay.port, '/v1/models', key), 429, 'the hourly budget is spent');
  const spent = await fetch(`http://127.0.0.1:${relay.port}/v1/messages`, { method: 'POST', headers: key, body: '{}' });
  assert.equal(spent.headers.get('x-should-retry'), 'false', 'Claude Code does not try again for minutes');
  assert.equal(await raw(relay.port, '/mcp', key), 200, 'the bridge stays reachable');
  await relay.close();
  up.close();
});

test('the relay meters every model response from the box (JSON and stream) with every field of its usage, and what a cut stream had written', async () => {
  const up = http.createServer(async (q, r) => {
    for await (const _ of q) { /* drain */ }
    if (q.headers.accept === 'cut json') {
      r.writeHead(200, { 'content-type': 'application/json' });
      r.write('{"model":"m-4","content":"xxx",');
      setTimeout(() => r.end('"usage":{"input_tokens":3,"output_tokens":9}}'), 200);
    } else if (q.headers.accept === 'cut') {
      r.writeHead(200, { 'content-type': 'text/event-stream' });
      r.write('data: {"type":"message_start","message":{"model":"m-3","usage":{"input_tokens":7,"output_tokens":1}}}\n\n');
      r.write(`data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"${'s'.repeat(400)}"}}\n\n`);
      r.write(`data: {"type":"content_block_start","index":1,"content_block":{"type":"web_search_tool_result","content":[{"text":"${'r'.repeat(387)}"}]}}\n\n`);
      r.write(`data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"${'x'.repeat(400)}"}}\n\n`);
    } else if (q.headers.accept === 'text/event-stream') {
      r.writeHead(200, { 'content-type': 'text/event-stream' });
      r.write('event: message_start\ndata: {"type":"message_start","message":{"model":"m-1","usage":{"input_tokens":100,"cache_read_input_tokens":1000,"output_tokens":1}}}\n\n');
      r.end('event: message_delta\ndata: {"type":"message_delta","usage":{"output_tokens":20}}\n\n');
    } else {
      r.writeHead(200, { 'content-type': 'application/json' });
      r.end('{"model":"m-2","usage":{"input_tokens":10,"output_tokens":2,"cache_creation_input_tokens":8,"cache_creation":{"ephemeral_1h_input_tokens":4}}}');
    }
  });
  await new Promise<void>(r => up.listen(0, '127.0.0.1', () => r()));
  const upUrl = `http://127.0.0.1:${(up.address() as AddressInfo).port}`;
  const got: [string, Usage][] = [];
  const relay = await new Relay({ bridgeUrl: upUrl, token: () => 't', web: () => ({ open: false, domains: [] }), auth: modelAuth({ ANTHROPIC_API_KEY: 'k', ANTHROPIC_BASE_URL: upUrl })!, meter: (m, u) => got.push([m, u]) }).start();
  for (const accept of ['text/event-stream', 'application/json'])
    await (await fetch(`http://127.0.0.1:${relay.port}/v1/messages`, { method: 'POST', headers: { 'x-api-key': relay.key, accept }, body: '{}' })).text();
  // The box takes the answer and hangs up before the provider says what it used.
  for (const [i, accept] of ['cut', 'cut json'].entries()) {
    const cut = await fetch(`http://127.0.0.1:${relay.port}/v1/messages`, { method: 'POST', headers: { 'x-api-key': relay.key, accept }, body: '{}' });
    const reader = cut.body!.getReader();
    for (let read = ''; !read.includes('xxx');) read += Buffer.from((await reader.read()).value!).toString();
    await reader.cancel();
    await waitFor(() => got.length === 3 + i, 'the cut answer');
  }
  assert.deepEqual(got, [
    ['m-1', { input_tokens: 100, cache_read_input_tokens: 1000, output_tokens: 20 }],
    ['m-2', { input_tokens: 10, output_tokens: 2, cache_creation_input_tokens: 8, cache_creation: { ephemeral_1h_input_tokens: 4 } }],
    ['m-3', { input_tokens: 107, output_tokens: 200, server_tool_use: { web_search_requests: 1 } }],
    ['m-4', { input_tokens: 3, output_tokens: 9 }],
  ]);
  await relay.close();
  up.close();
});

test('over the memory cap the largest work process is chosen, never Claude Code or the box itself', () => {
  const procs = [
    { pid: 1, comm: 'claude', rssKb: 300_000, machinery: true }, { pid: 2, comm: 'bwrap', rssKb: 2_000, machinery: true },
    { pid: 3, comm: 'node', rssKb: 50_000, runner: true }, { pid: 4, comm: 'python3', rssKb: 900_000 }, { pid: 5, comm: 'node', rssKb: 950_000 },
  ];
  assert.equal(overMemory(procs, 4096), undefined);
  assert.equal(overMemory(procs, 1024)?.pid, 4, 'a work process before a shell or node');
  assert.equal(overMemory(procs.filter(p => p.pid !== 4), 1024)?.pid, 5, 'then node, never the runner');
  assert.equal(overMemory(procs.slice(0, 3), 100), undefined, 'nothing of the mind\'s own to end');
  assert.equal(overMemory([...procs.slice(0, 3), { pid: 6, comm: 'claude', rssKb: 5_000_000 }], 1024)?.pid, 6,
    'a process that only names itself claude is the mind\'s work');
});

test('a mind\'s folder counts what it holds on disk (the disk cap)',
  { skip: process.platform === 'win32' && 'a box\'s cap, no boxes on Windows; a truncated file there is not sparse' }, () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'gm-disk-'));
  fs.mkdirSync(path.join(dir, 'a'));
  fs.writeFileSync(path.join(dir, 'a', 'f'), Buffer.alloc(10_000, 1));
  assert.ok(diskBytes(dir) >= 10_000);
  fs.truncateSync(path.join(dir, 'a', 'f'), 0);
  fs.writeFileSync(path.join(dir, 'sparse'), '');
  fs.truncateSync(path.join(dir, 'sparse'), 1 << 30);
  assert.ok(diskBytes(dir) < 1 << 20, 'a sparse file counts what it holds, not its length');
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
      args: ['-c', 'sleep 300 & sleep 300'], env: { PATH: boxPath(), TMPDIR: d.tmp }, denyRead: [], readOnly: boxReadOnly(cfg) });
    const file = path.join(d.root, 'box.json');
    fs.writeFileSync(file, JSON.stringify(spec));
    const child = startRunner(file, spec.cwd, () => {});
    let err = '';
    (child as unknown as { stderr?: NodeJS.ReadableStream }).stderr?.on('data', (c: Buffer) => { err += c.toString(); });
    const until = Date.now() + 15_000;
    while (!boxProcesses(d.root).some(x => x.comm === 'sleep') && Date.now() < until) await new Promise(r => setTimeout(r, 100));
    const procs = boxProcesses(d.root);
    const ps = (() => { try { return execFileSync('ps', ['-eo', 'pid,ppid,comm,args'], { encoding: 'utf8' }); } catch { return ''; } })();
    assert.ok(procs.some(x => x.comm === 'sleep'), `the box runs: ${JSON.stringify(procs)} | stderr: ${err.slice(-800)} | ps: ${ps.split('\n').filter(l => /sleep|bwrap|box-run|sh -c/.test(l)).join(' / ').slice(0, 1500)}`);
    assert.ok(procs.some(x => x.runner) && procs.some(x => x.machinery), 'the runner and bubblewrap are known as such');
    assert.ok(procs.some(x => x.comm === 'sleep' && x.inside) && !procs.some(x => x.runner && x.inside),
      'what runs in the box is told from the runner and the bridges outside it (its /dev/shm is read through it)');
    child.kill('SIGKILL');
    const gone = Date.now() + 5000;
    while (boxProcesses(d.root).length && Date.now() < gone) await new Promise(r => setTimeout(r, 100));
    assert.deepEqual(boxProcesses(d.root), [], 'nothing survives the mind\'s end');
  } finally {
    fs.rmSync(secret, { force: true });
    fs.rmSync(cfg.state_dir, { recursive: true, force: true });
  }
});

/** Runs `f` with the host's TMPDIR set to `tmp`. */
async function withTmp<T>(tmp: string, f: () => T | Promise<T>): Promise<T> {
  const before = process.env.TMPDIR;
  process.env.TMPDIR = tmp;
  try { return await f(); } finally {
    if (before === undefined) delete process.env.TMPDIR; else process.env.TMPDIR = before;
  }
}

test('what a box must reach is made in the host\'s temp folder, or in /tmp when that one is closed or too long', LINUX, async () => {
  assert.equal(hostTmp('/var/tmp'), '/var/tmp');
  assert.equal(hostTmp(`/var/tmp/${'x'.repeat(80)}`), '/tmp', 'no room for a socket\'s name');
  assert.equal(hostTmp(RUNTIME_SHARED_TMP), '/tmp', 'closed to every box');
  assert.equal(hostTmp(`${RUNTIME_SHARED_TMP}/x`), '/tmp');
  assert.equal(hostTmp('/tmp/claude-1000'), '/tmp/claude-1000');
  const base = fs.mkdtempSync('/tmp/gm-sock-');   // short, whatever this machine's own temp folder is
  try {
    const [a, b] = await withTmp(base, () => [socketDir(), socketDir()]);
    assert.equal(path.dirname(a), base);
    assert.notEqual(a, b, 'one per box');
    assert.equal(fs.statSync(a).mode & 0o777, 0o700);
  } finally {
    fs.rmSync(base, { recursive: true, force: true });
  }
});

/** Runs `script` with sh in a real box of `state_dir`'s mind `m`, or skips the test where no box can be built. `ready`
 * looks at the box from outside once the script has said `ready`; the script then ends when its input does. */
async function inBox(t: TestContext, stateDir: string, script: string, read_only: string[] = [], ready?: (pid: number) => void): Promise<string | undefined> {
  const cfg = { ...defaults(), state_dir: stateDir, workspace: { ...defaults().workspace, read_only } };
  const p = await probe(cfg, []);
  if (!p.ok && p.steps.some(s => !s.ok && /user namespaces|bubblewrap|socat|ripgrep|root|Linux/.test(s.what))) {
    t.skip(`no box on this machine: ${p.reason}`);
    return undefined;
  }
  assert.ok(p.ok, JSON.stringify(p.steps));
  const d = prepareDirs(stateDir, 'm');
  const spec = buildSpec({ dirs: d, stateDir, relayPort: 9, web: { open: false, domains: [] }, command: 'sh', args: ['-c', script],
    env: { PATH: boxPath(), TMPDIR: d.tmp }, denyRead: boxDenyRead(cfg, []), readOnly: boxReadOnly(cfg) });
  const file = path.join(d.root, 'box.json');
  fs.writeFileSync(file, JSON.stringify(spec));
  const child = startRunner(file, spec.cwd, () => {}) as unknown as ChildProcess;
  let out = '';
  child.stdout!.on('data', c => (out += c));
  child.stderr!.on('data', c => (out += c));
  const closed = once(child, 'close');
  try {
    if (ready) {
      await waitFor(() => out.includes('ready'), 'the box', 15_000);
      ready(boxProcesses(d.root).find(p => p.inside)!.pid);
    }
  } finally {
    child.stdin!.end();
  }
  await closed;
  return out;
}

test('a real box has a temp folder of its own and sees nothing of the machine\'s', LINUX, async t => {
  const state = fs.mkdtempSync(path.join(os.homedir(), '.gm-box-'));
  const planted = fs.mkdtempSync('/tmp/gm-planted-');
  fs.writeFileSync(path.join(planted, 'f'), 'PLANTED');
  const shared = !fs.existsSync(RUNTIME_SHARED_TMP);
  if (shared) fs.mkdirSync(RUNTIME_SHARED_TMP);
  const file = path.join(RUNTIME_SHARED_TMP, `gm-${process.pid}`);
  fs.writeFileSync(file, 'PLANTED');
  try {
    const out = await inBox(t, state, `cat ${planted}/f ${file}; echo x > ${file}; echo "tmp $TMPDIR"; mktemp; ls /tmp`);
    if (out === undefined) return;
    assert.ok(!out.includes('PLANTED'), out);
    assert.equal(fs.readFileSync(file, 'utf8'), 'PLANTED', 'nothing written there either');
    const own = fs.realpathSync(mindDirs(state, 'm').tmp);
    assert.ok(out.includes(`tmp ${own}\n${own}/tmp.`), out);
    assert.match(out, /\ngm-box-\w{6}\n$/, 'its sockets\' folder and nothing else');
    const sockets = /gm-box-\w{6}(?=\n$)/.exec(out)![0];
    assert.ok(!fs.existsSync(path.join('/tmp', sockets)), 'removed with the box');
  } finally {
    if (shared) fs.rmSync(RUNTIME_SHARED_TMP, { recursive: true, force: true }); else fs.rmSync(file, { force: true });
    fs.rmSync(planted, { recursive: true, force: true });
    fs.rmSync(state, { recursive: true, force: true });
  }
});

test('a real box works with a long state_dir and a long TMPDIR in the host user\'s home', LINUX, async t => {
  const home = fs.mkdtempSync(path.join(os.homedir(), '.gm-long-'));
  const state = path.join(home, 's'.repeat(100));
  const tmp = path.join(home, 't'.repeat(100));
  fs.mkdirSync(state);
  fs.mkdirSync(tmp);
  try {
    // The probe in it asks the relay through the runtime's sockets.
    const out = await withTmp(tmp, () => inBox(t, state, 'echo here'));
    if (out !== undefined) assert.equal(out, 'here\n');
  } finally {
    fs.rmSync(home, { recursive: true, force: true });
  }
});

test('a real box works with the host\'s TMPDIR in the sandbox runtime\'s folder', LINUX, async t => {
  const state = fs.mkdtempSync(path.join(os.homedir(), '.gm-box-'));
  const made = !fs.existsSync(RUNTIME_SHARED_TMP);
  fs.mkdirSync(RUNTIME_SHARED_TMP, { recursive: true });
  const tmp = fs.mkdtempSync(path.join(RUNTIME_SHARED_TMP, 'gm-'));
  try {
    const out = await withTmp(tmp, () => inBox(t, state, 'echo here'));
    if (out !== undefined) assert.equal(out, 'here\n');
  } finally {
    fs.rmSync(made ? RUNTIME_SHARED_TMP : tmp, { recursive: true, force: true });
    fs.rmSync(state, { recursive: true, force: true });
  }
});

test('a real box starts whatever the host\'s own PATH is: its tools are looked for where the probe finds them', LINUX, async t => {
  const state = fs.mkdtempSync(path.join(os.homedir(), '.gm-box-'));
  const before = process.env.PATH;
  process.env.PATH = '/nowhere';
  try {
    const out = await inBox(t, state, 'echo here');
    if (out !== undefined) assert.equal(out, 'here\n');
  } finally {
    process.env.PATH = before;
    fs.rmSync(state, { recursive: true, force: true });
  }
});

test('files in a box\'s own memory folders count as its memory; the machine\'s /tmp, opened by read_only, does not', LINUX, async t => {
  const state = fs.mkdtempSync(path.join(os.homedir(), '.gm-box-'));
  const planted = fs.mkdtempSync('/tmp/gm-planted-');
  const MB = 1024 * 1024;
  fs.writeFileSync(path.join(planted, 'f'), Buffer.alloc(8 * MB, 1));
  try {
    const own = await inBox(t, state, 'for d in /tmp /dev/shm /srv; do head -c 4194304 /dev/zero > $d/own || echo "no $d"; done; echo ready; cat', [], pid => {
      const held = boxMemoryFiles(pid);
      assert.ok(held >= 12 * MB && held < 13 * MB, `${held}`);
    });
    if (own === undefined) return;
    const out = await inBox(t, state, `head -c 7 ${planted}/f | wc -c; echo ready; cat`, ['/tmp'], pid => assert.ok(boxMemoryFiles(pid) < MB));
    assert.equal(out, '7\nready\n', 'the owner opened it');
    const steps = (await probe({ ...defaults(), workspace: { ...defaults().workspace, read_only: ['/tmp'] } }, [])).steps.map(x => x.what);
    assert.ok(steps.some(x => /read_only opens it/.test(x)) && !steps.some(x => /cannot see into the machine's \/tmp/.test(x)), steps.join('\n'));
  } finally {
    fs.rmSync(planted, { recursive: true, force: true });
    fs.rmSync(state, { recursive: true, force: true });
  }
});

test('a memory folder shared with the machine is not a box\'s memory', LINUX, () => {
  const dir = fs.mkdtempSync('/dev/shm/gm-');
  try {
    fs.writeFileSync(path.join(dir, 'f'), Buffer.alloc(1024 * 1024, 1));
    assert.equal(boxMemoryFiles(process.pid), 0, 'a process outside every box: all it sees is the machine\'s');
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('the probe needs no more than the host\'s own temp folder, and says so when it has none', LINUX, async t => {
  const tmp = fs.mkdtempSync('/var/tmp/gm-tmp-');   // short, and not in /tmp
  const make = fs.mkdtempSync;
  let refused = '/tmp/';
  t.mock.method(fs, 'mkdtempSync', (p: string) => {
    if (p.startsWith(refused)) throw new Error(`EACCES: ${p}`);
    return make(p);
  });
  try {
    const p = await withTmp(tmp, () => probe(defaults(), []));
    if (!p.ok && p.steps.some(s => !s.ok && /user namespaces|bubblewrap|socat|ripgrep|root|Linux/.test(s.what))) return t.skip(`no box on this machine: ${p.reason}`);
    assert.ok(p.ok, JSON.stringify(p.steps));
    refused = '/';
    const none = await withTmp(tmp, () => probe(defaults(), []));
    assert.match(none.reason ?? '', /EACCES/);
  } finally {
    t.mock.restoreAll();
    fs.rmSync(tmp, { recursive: true, force: true });
  }
});

test('where web is limited, a model call keeps the tools a mind has and leaves out the rest', () => {
  const call = (o: object) => ({ model: 'm', messages: [{ role: 'user', content: 'hi' }], ...o }) as Record<string, unknown>;
  const none = { open: false, domains: [] }, list = { open: true, domains: ['*.example.com'] };
  const own = [{ name: 'Bash', input_schema: {} }, { type: 'custom', name: 'x', input_schema: {} }];
  const search = { type: 'web_search_20250305', name: 'web_search' };
  const say = (content: unknown) => call({ messages: [{ role: 'user', content }] });
  const image = (source: object) => ({ type: 'image', source });
  const url = (u: string) => image({ type: 'url', url: u });
  for (const web of [none, list]) {
    // Nothing to change: the call stays as it is.
    for (const c of [call({}), call({ tools: own, tool_choice: { type: 'tool', name: 'x' }, mcp_servers: [] }),
      say([image({ type: 'base64', data: '' }), { type: 'document', source: { type: 'content', content: 'x' } }]),
      // What a tool is given is the tool's own matter.
      say([{ type: 'tool_use', input: { source: { type: 'url', url: 'https://other.net' } } }])]) {
      const before = JSON.stringify(c);
      assert.deepEqual(fitCall(c, web), { refused: undefined, left: [] });
      assert.equal(JSON.stringify(c), before);
    }
    const c = call({ tools: [...own, { type: 'made_up_20300101', name: 'new' }, 7, { type: 'web_fetch_1', name: 'f' }], tool_choice: { type: 'tool', name: 'new' } });
    assert.deepEqual(fitCall(c, web), { refused: undefined, left: ['made_up_20300101', 'number', 'web_fetch_1'] });
    assert.deepEqual(c.tools, own);
    assert.ok(!('tool_choice' in c), 'the tool it named is gone');
    const any = call({ tools: [...own, { type: 'made_up' }], tool_choice: { type: 'any' } });
    fitCall(any, web);
    assert.deepEqual(any.tool_choice, { type: 'any' }, 'there is still one to choose');
    const empty = call({ tools: [{ type: 'made_up' }], tool_choice: { type: 'any' } });
    fitCall(empty, web);
    assert.ok(!('tool_choice' in empty) && (empty.tools as []).length === 0);
    assert.match(fitCall(call({ mcp_servers: [{ type: 'url', url: 'https://a.example.com' }] }), web).refused!, /MCP servers/);
    assert.match(fitCall(say([image({ type: 'file', file_id: 'f' })]), web).refused!, /source of type file/);
    for (const u of ['https://other.net/a', 'no address', 'http://127.0.0.1/']) assert.match(fitCall(say([url(u)]), web).refused!, /web address/);
    assert.ok(fitCall([], web).refused);
    assert.deepEqual(fitCall(call({ tools: [search] }), web).left, web.open ? [] : [search.type], 'the provider\'s web search is the `web` right\'s');
    for (const b of [[url('https://a.example.com/x.png')], [{ type: 'tool_result', content: [url('https://a.example.com')] }],
      [{ type: 'document', source: { type: 'content', content: [url('https://a.example.com')] } }]])
      assert.equal(fitCall(say(b), web).refused === undefined, web.open, 'an address the provider opens is under the owner\'s list');
  }
});

test('where web is limited, a tool defined in a message is under the same rule, with what names it', () => {
  const none = { open: false, domains: [] }, list = { open: true, domains: ['example.com'] };
  const made = { type: 'made_up_20300101', name: 'new' }, mine = { name: 'mine', input_schema: {} };
  const add = (definition: object) => ({ type: 'tool_addition', tool: { type: 'tool_definition', definition } });
  const ref = (type: string, name: string) => ({ type, tool: { type: 'tool_reference', name } });
  const text = { type: 'text', text: 'hi' };
  const fit = (content: unknown[], o = {}, web: WebPolicy = none) => {
    const c = { messages: [{ role: 'user', content }], ...o } as Record<string, any>;
    return { ...fitCall(c, web), call: c, content: c.messages[0]?.content };
  };
  for (const web of [none, list]) {
    // Claude Code's own: definitions of its tools, and references.
    const fine = [text, add(mine), ref('tool_removal', 'mine'), { type: 'compaction', content: 'x', tool_changes: [add(mine), ref('tool_addition', 'mine')] },
      { type: 'tool_result', content: [{ type: 'tool_reference', tool_name: 'mine' }] }, { type: 'made_up_block', x: 1 }];
    const same = fit(structuredClone(fine), {}, web);
    assert.deepEqual([same.left, same.refused, same.content], [[], undefined, fine], 'a block of a new type passes');

    assert.deepEqual(fit([text, add(made)], {}, web).content, [text]);
    assert.deepEqual(fit([text, { type: 'compaction', tool_changes: [add(made), add(mine)] }], {}, web).content, [text, { type: 'compaction', tool_changes: [add(mine)] }]);
    for (const block of [{ type: 'made_up_block', tool: { definition: made } }, { type: 'tool_definition', definition: made }]) {
      const out = fit([text, block], {}, web);
      assert.deepEqual([out.left, out.content], [[made.type], [text]], 'in a block of a new type too');
    }
    assert.deepEqual(fit([{ type: 'made_up_block', tools: [made, mine] }], {}, web).content, [{ type: 'made_up_block', tools: [mine] }]);
    // What names it goes with it, wherever it was defined.
    assert.deepEqual(fit([ref('tool_addition', 'new'), text, ref('tool_removal', 'new'), { type: 'tool_result', content: [{ type: 'tool_reference', tool_name: 'new' }, text] }],
      { tools: [made, mine] }, web).content, [text, { type: 'tool_result', content: [text] }]);
    assert.deepEqual(fit([text, ref('tool_removal', 'new'), add(made), { type: 'tool_addition', tool: { type: 'mcp_toolset_reference', server_name: 's' } }], {}, web).content, [text]);
    assert.deepEqual(fit([text, add(made), ref('tool_addition', 'new')], { tools: [{ name: 'new' }] }, web).content, [text, ref('tool_addition', 'new')], 'a tool of its own by that name is there');
    assert.equal(fit([add(made)], {}, web).call.messages.length, 0, 'no empty message');
    assert.ok('tool_choice' in fit([text, add(mine), add(made)], { tool_choice: { type: 'tool', name: 'mine' } }, web).call);
    assert.ok(!('tool_choice' in fit([text, add(made)], { tool_choice: { type: 'tool', name: 'new' } }, web).call));
    // Data is not looked at.
    const data = [{ type: 'tool_use', input: { tool: { definition: made }, tools: [made] } }, { type: 'tool_result', content: JSON.stringify(add(made)) }];
    assert.deepEqual([fit(structuredClone(data), {}, web).left, fit(structuredClone(data), {}, web).content], [[], data]);
    assert.match(fit([{ type: 'container_upload', file_id: 'f' }], {}, web).refused!, /file of the provider/);
  }
  const image = (url: string) => ({ type: 'image', source: { type: 'url', url } });
  assert.equal(fit([image('https://example.com\\@other.net/')], {}, list).content[0].source.url, 'https://example.com/@other.net/', 'the address goes on as it was read');
  assert.match(fit([image('ftp://example.com/x')], {}, list).refused!, /web address/);
});

/** A relay to a stand-in provider that answers a stream in two parts (the second on `more`) and keeps what it got. */
async function relayed(web: () => WebPolicy, limits?: { held: number; ms: number }) {
  const seen: { url: string; body: string; beta?: string; length?: string }[] = [];
  const left: string[] = [];
  const got = { more: () => {}, first: '' };
  const up = http.createServer(async (q, r) => {
    let body = '';
    got.first = '';
    for await (const c of q) { body += c; got.first ||= body.slice(0, 20); }
    seen.push({ url: q.url!, body, beta: q.headers['anthropic-beta'] as string | undefined, length: q.headers['content-length'] });
    r.writeHead(200, { 'content-type': 'text/event-stream' });
    r.write('data: first\n\n');
    got.more = () => r.end('data: last\n\n');
    if (!body.includes('"stream":true')) got.more();
  });
  await new Promise<void>(r => up.listen(0, '127.0.0.1', () => r()));
  // An owner's gateway may live under a path of its own.
  const relay = await new Relay({ bridgeUrl: 'http://127.0.0.1:9', token: () => 't', web, leftOut: t => left.push(t),
    auth: modelAuth({ ANTHROPIC_API_KEY: 'k', ANTHROPIC_BASE_URL: `http://127.0.0.1:${(up.address() as AddressInfo).port}/gate` })! }, limits).start();
  const post = (body: BodyInit, headers: Record<string, string> = {}, p = '/v1/messages?beta=true') => fetch(`http://127.0.0.1:${relay.port}${p}`,
    { method: 'POST', headers: { 'x-api-key': relay.key, ...headers }, body, duplex: 'half' } as RequestInit);
  return { relay, post, seen, left, got, close: async () => { await relay.close(); up.closeAllConnections(); up.close(); } };
}

test('with web and no domains list a model call streams through the relay, whatever is in it', async () => {
  const { relay, post, seen, left, got, close } = await relayed(() => ({ open: true, domains: [] }));
  try {
    const status = new Promise<number | undefined>(r => {
      const q = http.request({ port: relay.port, method: 'POST', path: '/v1/messages', headers: { 'x-api-key': relay.key } }, a => { a.resume(); r(a.statusCode); });
      q.write('{"tools":[{"type":"made_up_20300101"}],');
      // The rest goes only once the provider has the beginning.
      void waitFor(() => got.first !== '', 'the first part at the provider').then(() => q.end(' "x": 1}'));
    });
    assert.equal(await status, 200);
    assert.equal(seen.pop()!.body, '{"tools":[{"type":"made_up_20300101"}], "x": 1}', 'a new type of tool passes');
    assert.deepEqual(left, []);
    await (await post('{}', { 'anthropic-beta': 'one-1, mcp-client-2025-11-20,two-2' })).text();
    assert.equal(seen.pop()!.beta, 'one-1,two-2', 'the provider\'s MCP servers stay out');
    await (await post('{}', { 'anthropic-beta': 'mcp-client-2025-11-20' })).text();
    assert.equal(seen.pop()!.beta, undefined);
  } finally {
    await close();
  }
});

test('where web is limited, the relay takes in a model call whole, passes on what it read, and streams the answer', async () => {
  let web: WebPolicy = { open: false, domains: [] };
  const { relay, post, seen, left, got, close } = await relayed(() => web);
  try {
    const call = JSON.stringify({ model: 'm', stream: true, messages: [{ role: 'user', content: 'é \u2028 "x" 1.5' }] });
    const answer = (await post(call)).body!.getReader();
    assert.match(Buffer.from((await answer.read()).value!).toString(), /first/, 'the answer comes as it is written');
    got.more();
    assert.match(Buffer.from((await answer.read()).value!).toString(), /last/);
    assert.deepEqual(seen.pop(), { url: '/gate/v1/messages?beta=true', body: call, beta: undefined, length: String(Buffer.byteLength(call)) }, 'byte for byte');

    const big = JSON.stringify({ messages: 'x'.repeat(30 << 20) });
    assert.equal((await post(new Blob([big]).stream())).status, 200, 'a large body, in chunks');
    assert.equal(seen.pop()!.body.length, big.length);

    // Of a name given twice the last is read, and only that one goes on.
    await (await post('{"tools":[{"type":"web_fetch_1"}], "tools":[]}')).text();
    assert.equal(seen.pop()!.body, '{"tools":[]}');

    const made = '{"tools":[{"name":"a"},{"type":"made_up_20300101"}]}';
    for (const p of ['/v1/messages', '/v1/messages', '/v1/messages/count_tokens']) {
      assert.equal((await post(made, {}, p)).status, 200, 'a new type of tool stops nobody');
      assert.equal(seen.pop()!.body, '{"tools":[{"name":"a"}]}');
    }
    assert.deepEqual(left, ['made_up_20300101'], 'told once');
    const search = '{"tools":[{"type":"web_search_20250305"}]}';
    await (await post(search)).text();
    assert.equal(seen.pop()!.body, '{"tools":[]}');
    web = { open: true, domains: ['example.com'] };
    await (await post(search)).text();
    assert.equal(seen.pop()!.body, search, 'a right given later counts at once');
    const address = (u: string) => JSON.stringify({ messages: [{ content: [{ source: { type: 'url', url: u } }] }] });
    assert.equal((await post(address('https://example.com/a'))).status, 200);
    seen.pop();
    const refused = await post(address('https://other.net/a'));
    assert.equal(refused.status, 400);
    assert.match(await refused.text(), /may not use the web address https:\/\/other.net\/a \(outside the owner's `domains`\)/);

    assert.equal((await post('not json')).status, 400);
    assert.equal((await post(`{"messages":${'['.repeat(1e6)}${']'.repeat(1e6)}}`)).status, 400, 'too deep to walk');
    const values = (n: number) => `{"messages":[${Array(n / 2).fill('{}').join()}]}`;
    assert.equal((await post(values(1_900_000))).status, 200);
    seen.pop();
    assert.equal((await post(values(2_100_000))).status, 413, 'few bytes that hold too many values');
    assert.equal(structure(Buffer.from('{"a,[{":["\\\\",",\\",[",1]}')), 4, 'text is no structure');
    assert.equal((await post('{}', { 'content-encoding': 'gzip' })).status, 415);
    assert.equal(await new Promise(r => {
      const q = http.request({ port: relay.port, method: 'POST', path: '/v1/messages', headers: { 'x-api-key': relay.key } }, a => r(a.statusCode));
      q.on('error', () => {});
      for (let i = 0; i < 65; i++) q.write(Buffer.alloc(1 << 20, 32));
      q.end();
    }), 413);
    assert.equal(seen.length, 0, 'a refused call goes nowhere');
    assert.equal((await post('{}')).status, 200, 'the relay goes on');
  } finally {
    await close();
  }
});

test('where web is limited, the relay holds only so much of unfinished model calls, and not for long', async () => {
  const { relay, post, seen, close } = await relayed(() => ({ open: false, domains: [] }), { held: 3 << 20, ms: 1500 });
  const open = (bytes: number) => {
    const q = http.request({ port: relay.port, method: 'POST', path: '/v1/messages', headers: { 'x-api-key': relay.key } });
    const answer = new Promise<http.IncomingMessage>(r => q.on('response', a => { a.resume(); r(a); }));
    q.on('error', () => {});
    q.write(Buffer.alloc(bytes, 32));
    return { q, answer };
  };
  try {
    const first = open(2 << 20);
    await new Promise(r => setTimeout(r, 200));
    const over = await open(2 << 20).answer;
    assert.deepEqual([over.statusCode, over.headers['retry-after']], [503, '5'], 'Claude Code tries again by itself');
    assert.equal((await post('{}')).status, 200, 'what is over gives its room back');
    assert.equal((await first.answer).statusCode, 408, 'a call that does not end');
    const gone = open(2 << 20);
    await new Promise(r => setTimeout(r, 200));
    gone.q.destroy();
    await new Promise(r => setTimeout(r, 200));
    for (let i = 0; i < 4; i++) assert.equal((await post(JSON.stringify({ messages: 'x'.repeat(2 << 20) }))).status, 200, 'room again, call after call');
    assert.equal(seen.length, 5);
  } finally {
    await close();
  }
});
