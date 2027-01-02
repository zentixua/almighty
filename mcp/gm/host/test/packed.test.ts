// The host as an owner of a systemd service gets it: the packed npm package (pack.mjs) installed into an empty folder outside the checkout,
// then run against the fake bridge. `npm run pack && npm run test:packed`; not part of `npm test` (it downloads the
// Agent SDK). ALMIGHTY_PACKED names another folder with the .tgz. No model: `--check` and minds on the stub. What everybody else gets
// is tried by installed.test.ts.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { execFile, execFileSync, spawn, type ChildProcess } from 'node:child_process';
import { once } from 'node:events';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { promisify } from 'node:util';
import type { Delivery } from '../src/protocol.js';
import { FakeBridge, waitFor } from './fakes.js';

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
