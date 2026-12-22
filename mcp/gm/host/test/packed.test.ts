// The host as an owner gets it: the packed npm package (pack.mjs) installed into an empty folder outside the checkout,
// then run against the fake bridge. `npm run pack && npm run test:packed`; not part of `npm test` (it downloads the
// Agent SDK). ALMIGHTY_PACKED names another folder with the .tgz. No model: `--check`, minds on the stub, and a first
// run in a real terminal (node-pty) that is given no line to answer. The script ends with --test-force-exit: on Windows
// node-pty holds its handles after the program in it has ended.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { execFile, execFileSync, spawn, type ChildProcess } from 'node:child_process';
import { once } from 'node:events';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { promisify, stripVTControlCharacters } from 'node:util';
import { spawn as spawnTerminal } from 'node-pty';
import type { Delivery } from '../src/protocol.js';
import { FakeBridge, waitFor } from './fakes.js';

// node-pty 1.1.0 publishes its macOS helper without the executable bit, and its install script sets it only on a copy
// built on the machine: without this every terminal there fails with "posix_spawnp failed".
if (process.platform === 'darwin') {
  fs.chmodSync(path.join(import.meta.dirname, '..', '..', 'node_modules', 'node-pty', 'prebuilds', `darwin-${process.arch}`, 'spawn-helper'), 0o755);
}

const NPM = process.env.npm_execpath ?? '';
const packs = path.resolve(process.env.ALMIGHTY_PACKED ?? path.join(import.meta.dirname, '..', '..', 'pack'));
const tmp = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'almighty-packed-')));
const folder = path.join(tmp, 'host');
const installed = path.join(folder, 'node_modules', 'almighty-gm-host');
const token = path.join(tmp, 'server', 'config', 'almighty', 'token');
const bridge = new FakeBridge();
const live: ChildProcess[] = [];

after(async () => {
  for (const c of live) if (c.exitCode === null && c.signalCode === null) { c.kill(); await once(c, 'exit'); }
  await bridge.close();
  fs.rmSync(tmp, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 });
});

/** This machine's environment without any setting or credential of its own: a made-up key, never used (no model). */
const env: NodeJS.ProcessEnv = { ...Object.fromEntries(Object.entries(process.env)
  .filter(([k]) => !/^(ALMIGHTY|ANTHROPIC|CLAUDE|npm_config_local_prefix)/i.test(k))), ANTHROPIC_API_KEY: 'not-a-key' };

const npm = (...args: string[]) => promisify(execFile)(process.execPath, [NPM, ...args], { cwd: folder, env })
  .then(r => ({ code: 0, out: r.stdout + r.stderr }), e => ({ code: e.code as number, out: `${e.stdout}${e.stderr}` }));

test('the packed file installs into an empty folder without running any package\'s install script', async t => {
  assert.ok(NPM, 'run it as `npm run test:packed`');
  const [tgz, ...more] = fs.readdirSync(packs).filter(f => f.endsWith('.tgz'));
  assert.ok(tgz && !more.length, `one .tgz in ${packs}: run \`npm run pack\` first`);
  fs.mkdirSync(folder);
  fs.copyFileSync(path.join(packs, tgz), path.join(folder, tgz));
  const version = (await npm('--version')).out.trim();
  // npm 12 skips dependencies' install scripts by itself: there its defaults are what is tested.
  const flags = Number(version.split('.')[0]) >= 12 ? [] : ['--ignore-scripts'];
  const r = await npm('install', ...flags, '--no-audit', '--no-fund', `./${tgz}`);
  assert.equal(r.code, 0, r.out);
  t.diagnostic(`npm ${version} install ${flags.join(' ')} ./${tgz}: ${r.out.trim()}`);
  // The Claude Code of this platform came with it and starts (no session, no model).
  const sdks = path.join(folder, 'node_modules', '@anthropic-ai');
  const claude = fs.readdirSync(sdks).filter(d => d.startsWith('claude-agent-sdk-'))
    .map(d => path.join(sdks, d, process.platform === 'win32' ? 'claude.exe' : 'claude')).filter(f => fs.existsSync(f));
  assert.ok(claude.length, `no Claude Code binary in ${fs.readdirSync(sdks)}`);
  t.diagnostic(`bundled Claude Code: ${execFileSync(claude[0], ['--version'], { encoding: 'utf8', env }).trim()}`);
});

test('--check passes from the installed package, every box check included where boxes exist', async t => {
  await bridge.start();
  fs.mkdirSync(path.dirname(token), { recursive: true });
  fs.writeFileSync(token, 'host-token\n');
  fs.writeFileSync(path.join(folder, 'host.toml'), [`url = "${bridge.url}"`, `token_file = ${JSON.stringify(token)}`,
    `state_dir = ${JSON.stringify(path.join(tmp, 'state'))}`, 'poll_wait_s = 1', ''].join('\n'));
  const r = await npm('exec', '--no', '--', 'almighty-gm-host', '--config', 'host.toml', '--check');
  for (const l of r.out.trim().split('\n')) t.diagnostic(l);
  assert.equal(r.code, 0, r.out);
  assert.doesNotMatch(r.out, /^FAIL/m);
  assert.ok(r.out.includes(`ok   plugin ${path.join(installed, 'plugin', 'almighty')}`), 'the package\'s own plugin');
  if (process.platform === 'linux') {
    for (const step of ['a canary box starts', 'the box cannot read host secrets', 'the box cannot reach other local ports',
      'the box reaches its relay', 'the box writes its workspace', 'the relays add the model credential'])
      assert.ok(r.out.includes(`ok   box: ${step}`), step);
    assert.match(r.out, /ok {3}box: the box (cannot see into|reads only what it is given)/);
  } else {
    assert.match(r.out, /no boxes: boxes need Linux .*minds keep the bridge only/);
  }
});

test('the installed host answers a line, and started again resumes that mind\'s session', async () => {
  fs.appendFileSync(path.join(folder, 'host.toml'), 'stub_claude = 20\n');
  const start = () => {
    const c = spawn(process.execPath, [path.join(installed, 'dist', 'src', 'main.js'), '--config', 'host.toml'],
      { cwd: folder, env, stdio: 'inherit' });
    live.push(c);
    return c;
  };
  const line = (delivery: string): Delivery => ({ kind: 'line', mind: 'alex', delivery, source: { kind: 'player', name: 'Alex' },
    via: 'chat', time: Date.now(), text: 'hello' });
  const acked = (d: string) => waitFor(() => bridge.of('host.ack').some(a => a.delivery === d), `ack of ${d}`, 20_000);
  bridge.minds = [{ name: 'alex', token: 'tok-alex', brief: 'You are alex.' }];

  const first = start();
  bridge.push(line('d1'));
  await acked('d1');
  const session = bridge.of('host.session')[0].session_id as string;
  first.kill();   // SIGTERM; Windows has no signals and ends the process at once, as a crash would
  await once(first, 'exit');

  bridge.minds = [{ ...bridge.minds[0], session_id: session }];
  start();
  bridge.push(line('d2'));
  await acked('d2');
  const log = fs.readFileSync(path.join(tmp, 'state', 'host.jsonl'), 'utf8').trim().split('\n').map(l => JSON.parse(l));
  assert.deepEqual(log.filter(e => e.kind === 'mind_start').map(e => e.resume), [null, session]);
  assert.equal(bridge.calls.filter(c => c.method === 'tools/call' && c.token === 'tok-alex').length, 2, 'one answer to each line');
});

/** The installed host in a real terminal, for a new user (`home`), in `cwd`. */
function inTerminal(cwd: string, home: string, ...args: string[]) {
  const mine = Object.fromEntries(Object.entries({ ...env, HOME: home, USERPROFILE: home, ANTHROPIC_API_KEY: undefined })
    .filter(([, v]) => v !== undefined)) as Record<string, string>;
  const t = spawnTerminal(process.execPath, [path.join(installed, 'dist', 'src', 'main.js'), ...args], { cwd, env: mine, cols: 250, rows: 60 });
  let raw = '';
  t.onData(d => { raw += d; });
  let code: number | undefined;
  t.onExit(e => { code = e.exitCode; });
  const text = () => stripVTControlCharacters(raw);
  const until = (done: () => boolean, what: string) => waitFor(done, what, 30_000)
    .catch(e => { t.kill(); throw new Error(`${e.message}; the terminal: ${text()}`); });
  return {
    type: (keys: string) => t.write(keys), text,
    sees: (what: string) => until(() => text().includes(what), what),
    over: async () => { await until(() => code !== undefined, 'its end'); return code; },
  };
}

test('one command in the server\'s folder: two questions, then connected; again: no question; elsewhere: it stops', async t => {
  const home = path.join(tmp, 'home');
  fs.mkdirSync(home);
  const server = path.join(tmp, 'server');
  fs.writeFileSync(path.join(server, 'config', 'almighty-common.toml'), `[bridge]\nport = ${new URL(bridge.url).port}\n`);
  bridge.minds = [];
  const connects = () => bridge.of('host.minds').length;

  const first = inTerminal(server, home);
  await first.sees('Claude API key');
  first.type('sk-ant-made-up\r');
  await first.sees('Most dollars');
  first.type('\r');
  await first.sees('connected to the server');
  first.type('\x03');
  await first.over();
  t.diagnostic(first.text());
  assert.doesNotMatch(first.text(), /made-up|host-token/, 'nothing secret on the screen');
  const saved = path.join(home, '.almighty-gm-host');
  assert.deepEqual(fs.readdirSync(saved).sort(), ['host.env', 'host.toml']);

  const second = inTerminal(server, home);
  await second.sees('connected to the server');
  assert.doesNotMatch(second.text(), /Claude API key|Most dollars/);
  assert.match(second.text(), /ANTHROPIC_API_KEY/, 'with the saved key');
  second.type('\x03');
  await second.over();

  const other = path.join(tmp, 'other');
  fs.cpSync(server, other, { recursive: true });
  const before = connects();
  const third = inTerminal(other, home);
  assert.equal(await third.over(), 1);
  const said = third.text().replace(/\s+/g, '');
  for (const s of [server, other, 'Nothing was started', '--config']) assert.ok(said.includes(s.replace(/\s+/g, '')), `${s}: ${third.text()}`);
  assert.equal(connects(), before, 'and nothing was started');
});

test('without a terminal the first run asks nothing and names what is missing', async () => {
  const r = await promisify(execFile)(process.execPath, [path.join(installed, 'dist', 'src', 'main.js')],
    { cwd: folder, env: { ...env, HOME: folder, USERPROFILE: folder, ANTHROPIC_API_KEY: '' } }).then(() => ({ code: 0, stderr: '' }), e => e);
  assert.equal(r.code, 1);
  assert.match(r.stderr, /Missing: the server .*ANTHROPIC_API_KEY .*dollars/);
});
