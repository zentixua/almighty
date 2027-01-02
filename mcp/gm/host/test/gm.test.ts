// `gm` (src/gm.ts), as a mind's start puts it on its path: the whole of an answer or an exit code that says it is not.
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import path from 'node:path';
import { prepareDirs } from '../src/box.js';
import { mindDirs } from '../src/box-spec.js';
import { tempDir } from './fakes.js';

const UNIX = { skip: process.platform === 'win32' && 'a box\'s shell is a POSIX shell' };
const TOKEN = 'secret-token';
/** Answers a tool call: the result, or an MCP error. */
let answer: (name: string, args: any) => unknown;
let calls: { name: string; args: any; auth?: string; url?: string }[] = [];
const server = http.createServer(async (req, res) => {
  let body = '';
  for await (const c of req) body += c;
  const { params } = JSON.parse(body);
  calls.push({ name: params.name, args: params.arguments, auth: req.headers.authorization, url: req.url });
  res.end(JSON.stringify({ jsonrpc: '2.0', id: 1, ...answer(params.name, params.arguments) as object }));
});
let url = '';
const state = tempDir('gm-cmd-');
const dirs = mindDirs(state, 'alex');
before(async () => {
  prepareDirs(dirs);
  await new Promise<void>(r => server.listen(0, '127.0.0.1', r));
  url = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
});
after(() => server.close());

const text = (...texts: string[]) => ({ content: texts.map(t => ({ type: 'text', text: t })), isError: false });

async function gm(args: string[], input = '', env: Record<string, string> = {}) {
  calls = [];
  const child = spawn('gm', args, { cwd: dirs.work, env: { PATH: `${dirs.bin}:/usr/bin:/bin`, TMPDIR: dirs.tmp,
    ALMIGHTY_URL: url, ALMIGHTY_TOKEN: TOKEN, ...env } });
  let out = '', err = '';
  child.stdout.on('data', c => (out += c));
  child.stderr.on('data', c => (err += c));
  child.stdin.on('error', () => {});
  child.stdin.end(input);
  const code = await new Promise<number | null>(r => child.on('close', r));
  assert.ok(!(out + err).includes(TOKEN), 'the token is never printed');
  return { code, out, err };
}

test('the JSON alone goes to stdout, the rest beside it; arguments come as text, a file or stdin', UNIX, async () => {
  answer = () => ({ result: text('2 players.', '{"online":2}') });
  const r = await gm(['status', '{"player": "Ann"}']);
  assert.deepEqual([r.code, r.out, r.err], [0, '{"online":2}\n', '2 players.\n']);
  assert.deepEqual(calls, [{ name: 'status', args: { player: 'Ann' }, auth: `Bearer ${TOKEN}`, url: '/mcp' }]);
  fs.writeFileSync(path.join(dirs.work, 'a.json'), '{"wait": 5}');
  fs.writeFileSync(path.join(dirs.work, 'fight.groovy'), 'say "hi"\n');
  await gm(['script', '@a.json', 'code=@fight.groovy']);
  assert.deepEqual(calls[0].args, { wait: 5, code: 'say "hi"\n' });
  await gm(['script', '-'], '{"code": "x"}');
  assert.deepEqual(calls[0].args, { code: 'x' });
  await gm(['status']);
  assert.deepEqual(calls[0].args, {});
});

test('a call acts in the scope the shell was given, whatever its arguments say', UNIX, async () => {
  answer = () => ({ result: text('{}') });
  await gm(['build', '{"scope": "mind:alex"}'], '', { ALMIGHTY_SCOPE: 'mind:alex/worker-1' });
  assert.equal(calls[0].args.scope, 'mind:alex/worker-1');
});

test('a helper\'s shell has no `say`, as the helper itself has none; the mind\'s own has', UNIX, async () => {
  answer = () => ({ result: text('{}') });
  const refused = await gm(['say', '{"deliveries": []}'], '', { ALMIGHTY_SCOPE: 'mind:alex/worker-1' });
  assert.equal(refused.code, 1);
  assert.match(refused.err, /only the conversation you work for speaks/);
  assert.equal(calls.length, 0);
  await gm(['say', '{"deliveries": []}']);
  assert.equal(calls[0].name, 'say');
});

test('through a box\'s proxy, with its password', UNIX, async () => {
  answer = () => ({ result: text('{}') });
  const seen: (string | undefined)[] = [];
  const proxy = http.createServer((req, res) => {
    seen.push(req.url, req.headers['proxy-authorization'] as string);
    req.pipe(http.request(req.url!, { method: req.method, headers: req.headers }, r => r.pipe(res)));
  });
  await new Promise<void>(r => proxy.listen(0, '127.0.0.1', r));
  try {
    const r = await gm(['status'], '', { HTTP_PROXY: `http://u:p%40@127.0.0.1:${(proxy.address() as AddressInfo).port}` });
    assert.equal(r.code, 0, r.err);
    assert.deepEqual(seen, [`${url}/mcp`, `Basic ${Buffer.from('u:p@').toString('base64')}`]);
  } finally {
    proxy.closeAllConnections();
    proxy.close();
  }
});

test('refused, not called and waiting for a yes each have an exit code', UNIX, async () => {
  answer = () => ({ result: { ...text('policy: no'), isError: true } });
  assert.deepEqual(await gm(['command', '{}']), { code: 1, out: '', err: 'policy: no\n' });
  answer = () => ({ error: { code: -32602, message: 'Unknown tool' } });
  assert.deepEqual(await gm(['nope']), { code: 1, out: '', err: 'gm: Unknown tool\n' });
  answer = () => ({ result: { ...text('Ann was asked.', '{"node":"x","state":"pending"}'), _meta: { 'almighty/pending': {} } } });
  assert.equal((await gm(['command', '{}'])).code, 4);
  assert.equal((await gm(['status'], '', { ALMIGHTY_URL: 'http://127.0.0.1:1' })).code, 1);
  for (const bad of [[], ['status', '{'], ['status', '[1]'], ['status', '@none.json']]) {
    assert.equal((await gm(bad)).code, 2, bad.join(' '));
    assert.equal(calls.length, 0);
  }
  assert.equal((await gm(['status'], '', { ALMIGHTY_TOKEN: '' })).code, 2);
});

test('work that failed, in whole or in part, or still runs is no success', UNIX, async () => {
  for (const [json, code] of [['{"ok":false,"error":"Script failed to compile"}', 1], ['[{"command":"a","ok":true},{"command":"b","ok":false}]', 1],
    ['{"id":3,"kind":"build","state":"failed"}', 1], ['{"id":3,"kind":"build","state":"running"}', 5], ['{"id":3,"kind":"build","state":"done","ok":true}', 0],
    ['[{"id":2,"kind":"script","state":"done","ok":false}]', 0], ['{"id":4,"kind":"script","state":"done","ok":true,"value":[{"ok":false}]}', 0],
    ['{"id":3,"kind":"build","state":"cancelled"}', 1], ['{"state":"live"}', 0], ['null', 0], ['"x"', 0]] as const) {
    answer = () => ({ result: text(json) });
    const r = await gm(['script']);
    assert.deepEqual([r.code, r.out], [code, json + '\n'], json);
  }
  answer = () => ({ result: text('{"id":3,"kind":"build","state":"cancelled"}') });
  assert.equal((await gm(['job', '{"id": 3, "cancel": true}'])).code, 0, 'cancelled as asked');
});

test('its folder is the host\'s own: nothing a mind puts into its home leads the installation elsewhere', UNIX, () => {
  const owners = path.join(state, 'owner');
  fs.mkdirSync(owners);
  fs.writeFileSync(path.join(owners, 'gm'), 'GraphicsMagick');
  fs.rmSync(path.join(dirs.home, '.local'), { recursive: true, force: true });
  fs.mkdirSync(path.join(dirs.home, '.local'));
  fs.symlinkSync(owners, path.join(dirs.home, '.local', 'bin'));
  prepareDirs(dirs);
  assert.equal(fs.readFileSync(path.join(owners, 'gm'), 'utf8'), 'GraphicsMagick');
  assert.ok(![dirs.work, dirs.home, dirs.claude, dirs.tmp].some(d => dirs.bin.startsWith(d)), 'a box writes only those');
});

/** The file tool over `files`: a text in parts of 1000 from `offset`. */
function read(files: Record<string, string>, args: any) {
  const whole = files[args.path];
  if (whole === undefined) return { ...text('not_found: gone'), isError: true };
  const at = args.offset ?? 0, end = Math.min(whole.length, at + 1000);
  return text(JSON.stringify({ path: args.path, text: whole.slice(at, end), chars: whole.length, ...(end < whole.length ? { next_offset: end } : {}) }));
}

test('an answer the bridge cut is read whole; one that cannot be is said to be a part, never with exit code 0', UNIX, async () => {
  const whole = JSON.stringify({ found: 'x'.repeat(5000) });
  const files: Record<string, string> = { 'answers/cut-0a1b2c3d.json': whole };
  const cut = (kept?: string) => ({ ...text('9 found.', '{"found":"xx…"}', 'Truncated to 9 of 5000'), _meta: { 'almighty/cut': kept ? { whole: kept } : {} } });
  answer = (name, args) => ({ result: name === 'file' ? read(files, args) : cut('answers/cut-0a1b2c3d.json') });
  assert.deepEqual(await gm(['entities', '{"for": "Ann"}']), { code: 0, out: whole + '\n', err: '' });
  assert.equal(calls.length, 7);
  assert.ok(calls.every(c => c.args.for === 'Ann'), 'for the same person');
  for (const kept of [undefined, 'answers/cut-ffffffff.json']) {
    answer = (name, args) => ({ result: name === 'file' ? read(files, args) : cut(kept) });
    const r = await gm(['entities']);
    assert.deepEqual([r.code, r.out], [3, '{"found":"xx…"}\n']);
    assert.match(r.err, /Truncated to 9 of 5000\ngm: ONLY A PART/);
  }
});

test('a long file is read to its end, and one that changed meanwhile is not patched together', UNIX, async () => {
  const files = { 'notes/long.md': 'я'.repeat(4500) };
  const first = (args: any) => ({ ...text(read(files, args).content[0].text, 'Characters 0 to 1000; read on'), _meta: { 'almighty/cut': {} } });
  answer = (_, args) => ({ result: args.offset === undefined ? first(args) : read(files, args) });
  const r = await gm(['file', '{"action": "read", "path": "notes/long.md"}']);
  assert.deepEqual([r.code, JSON.parse(r.out)], [0, { path: 'notes/long.md', text: files['notes/long.md'], chars: 4500 }]);
  answer = (_, args) => {
    if (args.offset === undefined) return { result: first(args) };
    files['notes/long.md'] += '!';
    return { result: read(files, args) };
  };
  assert.equal((await gm(['file', '{"action": "read", "path": "notes/long.md"}'])).code, 3);
});

test('a picture is written to a file and named', UNIX, async () => {
  answer = () => ({ result: { content: [{ type: 'image', data: Buffer.from('PNG').toString('base64'), mimeType: 'image/png' }, { type: 'text', text: '{}' }], isError: false } });
  const r = await gm(['view']);
  assert.equal(fs.readFileSync(/^picture: (.+\.png)$/m.exec(r.err)![1], 'utf8'), 'PNG');
  assert.equal(r.out, '{}\n');
});
