// The install command as an owner runs it, from the release's own files: `npm run archives && npm run test:installed`; not part of
// `npm test` (it downloads Claude Code). ALMIGHTY_ARCHIVES names another folder with them. Node.js is not in the path the command
// gets. ALMIGHTY_PANEL_IMAGE: the container image the panel's archive runs in. GitHub and Anthropic's check of a credential are played by a local server, the mod by the fake bridge; minds are stubs, no model.
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn, spawnSync, type ChildProcess } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import fs from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { pipeline } from 'node:stream/promises';
import { stripVTControlCharacters } from 'node:util';
import { createGunzip, createGzip } from 'node:zlib';
import { spawn as spawnTerminal } from 'node-pty';
import tar from 'tar-stream';
import { archiveName, platform } from '../src/parts.js';
import { FakeBridge, waitFor } from './fakes.js';

const WINDOWS = process.platform === 'win32';
if (process.platform === 'darwin') {   // node-pty 1.1.0 publishes its macOS helper without the executable bit
  fs.chmodSync(path.join(import.meta.dirname, '..', '..', 'node_modules', 'node-pty', 'prebuilds', `darwin-${process.arch}`, 'spawn-helper'), 0o755);
}
const built = path.resolve(process.env.ALMIGHTY_ARCHIVES ?? path.join(import.meta.dirname, '..', '..', 'archives'));
const VERSION = fs.readdirSync(built).map(f => /^almighty-host-(.+)-linux-x64\.tar\.gz$/.exec(f)?.[1]).find(Boolean)!;
const NEXT = '99.0.0';
const tmp = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'almighty-installed-')));
const releases = path.join(tmp, 'releases'), home = path.join(tmp, 'home');
const bridge = new FakeBridge();
const live: ChildProcess[] = [];
const GOOD = 'sk-ant-api-good', TOKEN = 'sk-ant-oat-good';
let site = '';

/** GitHub's release downloads, the two scripts, and Anthropic's list of models. */
const web = http.createServer((q, r) => {
  const url = new URL(q.url!, 'http://x');
  if (url.pathname === '/v1/models') return r.writeHead([GOOD, TOKEN].includes(String(q.headers['x-api-key'] ?? q.headers.authorization?.slice(7))) ? 200 : 401).end('{}');
  const file = path.join(releases, decodeURIComponent(url.pathname));
  if (!fs.existsSync(file)) return r.writeHead(404).end();
  r.writeHead(200, { 'content-length': fs.statSync(file).size });
  fs.createReadStream(file).pipe(r);
});

const jar = (version: string, game: string, loader: string) => `almighty-${version}+${game}-${loader}.jar`;
function sumUp(version: string) {
  const dir = path.join(releases, `v${version}`);
  fs.writeFileSync(path.join(dir, 'SHA256SUMS'), fs.readdirSync(dir).filter(f => f !== 'SHA256SUMS')
    .map(f => `${createHash('sha256').update(fs.readFileSync(path.join(dir, f))).digest('hex')}  ${f}\n`).join(''));
}

/** This release's archive as another version's: what a later release will be. */
async function asNext(from: string, to: string) {
  const pack = tar.pack(), extract = tar.extract();
  const copy = (async () => {
    for await (const e of extract) {
      const name = e.header.name.replace(`host-${VERSION}`, `host-${NEXT}`);
      if (name === `almighty-host/host-${NEXT}/app/package.json`) {
        const bytes: Buffer[] = [];
        for await (const b of e) bytes.push(b as Buffer);
        pack.entry({ name, mode: 0o644 }, Buffer.concat(bytes).toString().replace(`"version": "${VERSION}"`, `"version": "${NEXT}"`));
      } else await pipeline(e, pack.entry({ ...e.header, name }));
    }
    pack.finalize();
  })();
  await Promise.all([pipeline(fs.createReadStream(from), createGunzip(), extract), copy, pipeline(pack as unknown as NodeJS.ReadableStream, createGzip({ level: 1 }), fs.createWriteStream(to))]);
}

before(async () => {
  for (const v of [VERSION, NEXT]) {
    fs.mkdirSync(path.join(releases, `v${v}`), { recursive: true });
    for (const [game, loader] of [['1.21.1', 'neoforge'], ['26.4.1', 'fabric']]) fs.writeFileSync(path.join(releases, `v${v}`, jar(v, game, loader)), `the jar ${v}`);
  }
  for (const f of fs.readdirSync(built)) fs.copyFileSync(path.join(built, f), path.join(releases, f.startsWith('install.') ? '' : `v${VERSION}`, f));
  await asNext(path.join(built, archiveName(VERSION, platform())), path.join(releases, `v${NEXT}`, archiveName(NEXT, platform())));
  sumUp(VERSION);
  sumUp(NEXT);
  fs.mkdirSync(home);
  await new Promise<void>(r => web.listen(0, '127.0.0.1', r));
  site = `http://127.0.0.1:${(web.address() as AddressInfo).port}`;
  bridge.version = `${VERSION}+1.21.1`;
  await bridge.start();
});

after(async () => {
  for (const c of live) if (c.exitCode === null && c.signalCode === null) { c.stdin?.end(); await once(c, 'exit'); }
  await bridge.close();
  web.closeAllConnections();
  web.close();
  fs.rmSync(tmp, { recursive: true, force: true, maxRetries: 20, retryDelay: 200 });
});

/** A person's environment: no Node.js in the path, nobody's credential. */
const env = (): Record<string, string> => ({
  ...Object.fromEntries(Object.entries(process.env).filter(([k, v]) => v !== undefined && !/^(ALMIGHTY|ANTHROPIC|CLAUDE|NODE(?!_EXTRA_CA_CERTS)|npm_)|_PROXY$/i.test(k))) as Record<string, string>,
  HOME: home, USERPROFILE: home, ALMIGHTY_DOWNLOADS: site, ANTHROPIC_BASE_URL: site,
  PATH: WINDOWS ? `${process.env.SystemRoot}\\System32;${process.env.SystemRoot};${process.env.SystemRoot}\\System32\\WindowsPowerShell\\v1.0` : '/usr/bin:/bin:/usr/sbin:/sbin',
});

/** The line a person types, in the shell they type it into. */
function line(args: string[]): [string, string[]] {
  if (!WINDOWS) return ['bash', ['-c', `curl -fsSL ${site}/install.sh | bash${args.length ? ` -s -- ${args.map(a => `'${a}'`).join(' ')}` : ''}`]];
  const script = args.length ? `& ([scriptblock]::Create((irm ${site}/install.ps1))) ${args.map(a => `'${a}'`).join(' ')}` : `irm ${site}/install.ps1 | iex`;
  return ['powershell.exe', ['-ExecutionPolicy', 'ByPass', '-c', script]];
}

/** Runs the command where there is no terminal: a session of its own has none. */
async function run(cwd: string, ...args: string[]) { return runAs([], cwd, ...args); }
async function runAs(prefix: string[], cwd: string, ...args: string[]) {
  const [cmd, ...a] = [...prefix, ...line(args).flat()];
  const c = spawn(cmd, a, { cwd, env: env(), stdio: ['ignore', 'pipe', 'pipe'], detached: !WINDOWS, windowsHide: true });
  let said = '';
  for (const s of [c.stdout, c.stderr]) s.on('data', d => { said += d; });
  const [code] = await once(c, 'close');
  return { code: code as number, said };
}

function server(name: string, files: Record<string, string> = {}): string {
  const dir = path.join(tmp, name);
  for (const [f, text] of Object.entries({ 'run.sh': 'java @libraries/net/neoforged/neoforge/21.1.268/unix_args.txt', 'server.properties': 'online-mode=true\n', ...files })) {
    fs.mkdirSync(path.dirname(path.join(dir, f)), { recursive: true });
    fs.writeFileSync(path.join(dir, f), text);
  }
  return dir;
}
const read = (...p: string[]) => fs.readFileSync(path.join(...p), 'utf8');
/** Every file under `dir` but the programs, with its text. */
const all = (dir: string) => fs.readdirSync(dir, { recursive: true, withFileTypes: true }).filter(e => e.isFile() && !e.parentPath.includes('host-'))
  .map(e => `${path.join(e.parentPath, e.name)}: ${fs.readFileSync(path.join(e.parentPath, e.name), 'utf8')}`).sort();

/** What the mod does: runs `host.json` with its stdin held open. `image`: in a panel's container, with the limits Wings sets. */
function asTheMod(root: string, dir: string, image?: string) {
  const token = path.join(dir, 'config', 'almighty', 'token');
  fs.mkdirSync(path.dirname(token), { recursive: true });
  fs.writeFileSync(token, 'host-token\n');
  const [node, main] = (JSON.parse(read(root, 'host.json')).run as string[]).map(p => path.join(root, p));
  const given = { ALMIGHTY_URL: bridge.url, ALMIGHTY_TOKEN_FILE: token, ALMIGHTY_SERVER: dir,
    // Somebody's own, in the environment the server was started with: never what pays.
    ANTHROPIC_API_KEY: 'somebody-elses', CLAUDE_CODE_USE_BEDROCK: '1' };
  const inside = (p: string) => p.replace(dir, '/home/container');
  const c = image
    ? spawn('docker', ['run', '--rm', '-i', '--network', 'host', '--read-only', '--tmpfs', '/tmp:size=100m', '--security-opt', 'no-new-privileges', '--cap-drop', 'ALL',
      '--pids-limit', '512', '--memory', '4g', '--user', `${process.getuid!()}:${process.getgid!()}`, '-v', `${dir}:/home/container`, '-w', inside(root),
      ...Object.entries({ ...given, HOME: '/home/container' }).flatMap(([k, v]) => ['-e', `${k}=${inside(v)}`]), '--entrypoint', inside(node), image, inside(main)], { stdio: ['pipe', 'pipe', 'pipe'] })
    : spawn(node, [main], { cwd: root, env: { ...env(), ...given }, stdio: ['pipe', 'pipe', 'pipe'] });
  live.push(c);
  let said = '';
  for (const s of [c.stdout, c.stderr]) s.on('data', d => { said += d; });
  const until = (what: string, ms = 120_000) => waitFor(() => said.includes(what) || c.exitCode !== null, what, ms)
    .then(() => assert.ok(said.includes(what), said), e => { throw new Error(`${e.message}: ${said}`); });
  return { c, until, said: () => said, async stop() { const at = Date.now(); c.stdin.end(); const [code] = c.exitCode === null ? await once(c, 'exit') : [c.exitCode]; return { code, ms: Date.now() - at }; } };
}

const main = () => server('main', { 'ops.json': JSON.stringify([{ uuid: '069a79f4-44e9-4726-a5be-fca90e38aaf5', name: 'Ann', level: 4 }]), 'server.properties': 'white-list=true\n' });

test('in a server\'s folder one command installs all of it; what the files say is not asked', async t => {
  const dir = main();
  const r = await run(dir, '--pay', 'key', '--key', GOOD);
  t.diagnostic(r.said);
  assert.equal(r.code, 0, r.said);
  assert.match(r.said, /Ann/);
  assert.match(r.said, /Anthropic accepts it/);
  assert.match(r.said, /up to 120/);
  assert.match(r.said, /\/gm hello/);
  assert.doesNotMatch(r.said, new RegExp(GOOD));
  assert.equal(read(dir, 'mods', jar(VERSION, '1.21.1', 'neoforge')), `the jar ${VERSION}`);
  assert.deepEqual(JSON.parse(read(dir, 'config', 'almighty', 'install.json')), { players: 'friends', owner: '069a79f4-44e9-4726-a5be-fca90e38aaf5' });
  assert.match(read(dir, 'almighty-host', 'host.toml'), /^budget_usd_per_hour = 5$/m);
  if (!WINDOWS) assert.equal(fs.statSync(path.join(dir, 'almighty-host', 'host.env')).mode & 0o777, 0o600);
  assert.deepEqual(fs.readdirSync(path.join(dir, 'almighty-host')).filter(f => f.startsWith('part')), []);
  assert.deepEqual(fs.readdirSync(home).filter(f => !/^(Library|AppData)$/.test(f)), [], 'nothing in the home folder');
});

test('the mod starts it: connected, answers a line, and ends when the mod lets go of it', async t => {
  const dir = path.join(tmp, 'main'), root = path.join(dir, 'almighty-host');
  fs.appendFileSync(path.join(root, 'host.toml'), 'stub_claude = 20\n');
  bridge.minds = [{ name: 'alex', token: 'tok-alex', brief: 'You are alex.' }];
  const h = asTheMod(root, dir);
  await h.until('connected to the server');
  bridge.push({ kind: 'line', mind: 'alex', delivery: 'd1', source: { kind: 'player', name: 'Alex' }, via: 'chat', time: Date.now(), text: 'hello' });
  await waitFor(() => bridge.of('host.ack').some(a => a.delivery === 'd1'), 'the answer', 20_000);
  const { code, ms } = await h.stop();
  t.diagnostic(`${h.said()}\nended in ${ms} ms`);
  assert.equal(code, 0);
  assert.ok(ms < 10_000);
  assert.deepEqual(fs.readdirSync(path.join(root, 'state')), ['server']);
});

test('the same command again asks nothing and changes nothing of the owner\'s; with --pay it changes who pays', async () => {
  const dir = path.join(tmp, 'main');
  fs.writeFileSync(path.join(dir, 'config', 'almighty', 'policy.toml'), 'owners = []\n');
  fs.rmSync(path.join(dir, 'config', 'almighty', 'install.json'));
  const before = all(dir);
  const r = await run(dir);
  assert.equal(r.code, 0, r.said);
  assert.match(r.said, /paid for, as before/);
  assert.deepEqual(all(dir), before);
  const wrong = await run(dir, '--pay', 'key', '--key', 'sk-ant-api-bad');
  assert.equal(wrong.code, 1);
  assert.match(wrong.said, /does not accept/);
  assert.deepEqual(all(dir), before);
});

test('a mod of another version: the host brings itself to it, and the old one goes', async t => {
  const dir = path.join(tmp, 'main'), root = path.join(dir, 'almighty-host');
  bridge.version = `${NEXT}+1.21.1`;
  const first = asTheMod(root, dir);
  await first.until('connected to the server');
  t.diagnostic(first.said());
  assert.match(first.said(), new RegExp(`host-${VERSION} removed|bringing it to ${NEXT}`));
  assert.equal((await first.stop()).code, 0);
  assert.ok(JSON.parse(read(root, 'host.json')).run.every((p: string) => p.startsWith(`host-${NEXT}/`)));
  const second = asTheMod(root, dir);
  await second.until('connected to the server');
  assert.equal((await second.stop()).code, 0);
  assert.deepEqual(fs.readdirSync(root).filter(f => f.startsWith('host-')), [`host-${NEXT}`]);
  assert.match(read(root, 'host.toml'), /stub_claude = 20/);
  // A release that is not there: the host that is runs on.
  bridge.version = '98.0.0';
  const third = asTheMod(root, dir);
  await third.until('connected to the server');
  assert.match(third.said(), /98\.0\.0 could not be fetched, so 99\.0\.0 runs on/);
  await third.stop();
  bridge.version = `${VERSION}+1.21.1`;
});

test('where Almighty cannot run, it says what is needed and installs nothing', async () => {
  for (const [name, files, what] of [
    ['paper', { 'run.sh': '', 'paper-1.21.1-1.jar': '' }, /is Paper.*needs a NeoForge or Fabric server/],
    ['old', { 'run.sh': 'neoforged/neoforge/20.4.1/' }, /Minecraft 1\.20\.4 on NeoForge.*1\.21\.1 on NeoForge, 26\.4\.1 on Fabric/],
  ] as [string, Record<string, string>, RegExp][]) {
    const dir = server(name, files), before = all(dir);
    const r = await run(dir, '--pay', 'key', '--key', GOOD, '--players', 'anyone', '--owner', 'Ann');
    assert.equal(r.code, 1);
    assert.match(r.said, what);
    assert.match(r.said, /Nothing was installed/);
    assert.deepEqual(all(dir), before);
  }
  const nowhere = path.join(tmp, 'nowhere');
  fs.mkdirSync(nowhere);
  const r = await run(nowhere);
  assert.equal(r.code, 1);
  assert.match(r.said, /--player, --server <folder> or --panel/, 'an agent reads which argument answers');
});

test('a server without account checks gets no owner, and its owner hears how to act', async () => {
  const dir = server('offline', { 'server.properties': 'online-mode=false\n' });
  const r = await run(dir, '--pay', 'key', '--key', GOOD, '--players', 'friends', '--owner', 'Ann');
  assert.equal(r.code, 0, r.said);
  assert.match(r.said, /console[^]*MixAuth/);
  assert.deepEqual(JSON.parse(read(dir, 'config', 'almighty', 'install.json')), { players: 'friends' });
});

test('with sudo all of it is the folder\'s owner\'s, and root follows no link of theirs', { skip: WINDOWS && 'no sudo there' }, async () => {
  const dir = server('owned'), root = path.join(dir, 'almighty-host'), me = process.getuid!();
  const sudo = me === 0 ? [] : ['sudo', '-n', 'env', ...Object.entries(env()).filter(([k]) => /^(HOME|ALMIGHTY_DOWNLOADS|ANTHROPIC_BASE_URL|NODE_EXTRA_CA_CERTS)$/.test(k)).map(([k, v]) => `${k}=${v}`)];
  const uid = me || 1500;
  const own = (f: string) => { if (!me) fs.lchownSync(f, uid, uid); };
  for (const f of ['', 'run.sh', 'server.properties']) own(path.join(dir, f));
  if (!me) fs.chmodSync(tmp, 0o755);
  const pay = ['--pay', 'key', '--key', GOOD, '--players', 'anyone', '--owner', 'jeb_'];
  const r = await runAs(sudo, dir, ...pay);
  assert.equal(r.code, 0, r.said);
  const files = fs.readdirSync(dir, { recursive: true, withFileTypes: true }).map(e => path.join(e.parentPath, e.name));
  assert.deepEqual(files.filter(f => fs.lstatSync(f).uid !== uid), []);
  // A file only root may read, put in place of the settings by the server's user.
  const secret = path.join(tmp, 'roots');
  fs.writeFileSync(secret, '# only root reads this\n', { mode: 0o600 });
  if (me) assert.equal(spawnSync('sudo', ['-n', 'chown', '0', secret]).status, 0);
  fs.unlinkSync(path.join(root, 'host.toml'));
  fs.symlinkSync(secret, path.join(root, 'host.toml'));
  own(path.join(root, 'host.toml'));
  const again = await runAs(sudo, dir, ...pay);
  assert.equal(again.code, 1, again.said);
  assert.ok(fs.lstatSync(path.join(root, 'host.toml')).isSymbolicLink());
  if (me) spawnSync('sudo', ['-n', 'chown', String(me), secret]);
});

test('a modpack\'s jar and a newer one are left alone; a mistyped owner ends the command', async () => {
  const mine = jar('0.9.0', '1.21.1', 'neoforge'), newer = jar(NEXT, '1.21.1', 'neoforge');
  for (const [name, files, kept] of [['pack', { 'packwiz.json': '{}', [`mods/${mine}`]: 'mine' }, mine], ['newer', { [`mods/${newer}`]: 'mine' }, newer], ['older', { [`mods/${mine}`]: 'mine' }, jar(VERSION, '1.21.1', 'neoforge')]] as [string, Record<string, string>, string][]) {
    const dir = server(name, { ...files, 'config/almighty/policy.toml': '' });
    const r = await run(dir, '--pay', 'key', '--key', GOOD);
    assert.equal(r.code, 0, r.said);
    assert.deepEqual(fs.readdirSync(path.join(dir, 'mods')), [kept]);
  }
  const typo = await run(server('typo', { 'mods/mixauth-1.jar': '' }), '--pay', 'key', '--key', GOOD, '--players', 'friends', '--owner', 'no such name!');
  assert.equal(typo.code, 1);
  assert.match(typo.said, /no Minecraft account/);
});

test('two installs at once into one home both end well', async () => {
  const play = path.join(tmp, 'play');
  fs.mkdirSync(play);
  const both = await Promise.all([1, 2].map(() => run(play, '--player', '--pay', 'key', '--key', GOOD)));
  for (const r of both) assert.equal(r.code, 0, r.said);
  const root = path.join(home, '.almighty-host');
  assert.deepEqual(fs.readdirSync(root).sort(), ['host-' + VERSION, 'host.env', 'host.json', 'host.toml']);
  const h = asTheMod(root, play);
  await h.until('connected to the server');
  assert.equal((await h.stop()).code, 0);
  assert.match(fs.readdirSync(path.join(root, 'state'))[0], /^play-[0-9a-f]{8}$/);
});

test('the archive for a panel: small enough to upload, the sign-in inside, and the host fetches the rest', { skip: process.platform !== 'linux' && 'it runs on Linux; made here it is looked into' }, async t => {
  const made = path.join(tmp, 'made'), dir = path.join(tmp, 'panel');
  fs.mkdirSync(made);
  fs.mkdirSync(dir);
  const r = await run(made, '--panel', '--token', TOKEN, '--players', 'anyone', '--owner', 'jeb_', '--arch', process.arch);
  t.diagnostic(r.said);
  assert.equal(r.code, 0, r.said);
  const file = path.join(made, 'almighty-panel.tar.gz');
  assert.ok(fs.statSync(file).size < 100e6);
  assert.equal(spawnSync('tar', ['-xzf', file, '-C', dir]).status, 0);
  const root = path.join(dir, 'almighty-host');
  assert.match(read(root, 'host.env'), new RegExp(`CLAUDE_CODE_OAUTH_TOKEN=${TOKEN}`));
  assert.match(read(root, 'host.toml'), /= 0$[^]*model = "opus"/m);
  assert.equal(JSON.parse(read(dir, 'config', 'almighty', 'install.json')).players, 'anyone');
  const h = asTheMod(root, dir, process.env.ALMIGHTY_PANEL_IMAGE);
  await h.until('connected to the server');
  t.diagnostic(h.said());
  assert.match(h.said(), /fetching Claude Code from Anthropic/);
  assert.match(h.said(), /models paid with a subscription token/, 'what the owner chose, not a key of the server\'s environment');
  assert.equal((await h.stop()).code, 0);
});

/** The command in a real terminal. */
function inTerminal(cwd: string) {
  const [cmd, args] = line([]);
  const p = spawnTerminal(cmd, args, { cwd, env: env(), cols: 200, rows: 60 });
  let raw = '', code: number | undefined;
  p.onData(d => { raw += d; });
  p.onExit(e => { code = e.exitCode; });
  const text = () => stripVTControlCharacters(raw);
  const until = (done: () => boolean, what: string) => waitFor(done, what, 120_000).catch(e => { p.kill(); throw new Error(`${e.message}; the terminal: ${text()}`); });
  return {
    type: (keys: string) => p.write(keys), text,
    sees: (what: string, n = 1) => until(() => text().split(what).length > n, what),
    over: async () => { await until(() => code !== undefined, 'the end'); return code; },
  };
}

test('in a terminal it asks: who pays, who plays; a pasted key is not shown', async t => {
  const dir = server('asked', { 'ops.json': JSON.stringify([{ uuid: '069a79f4-44e9-4726-a5be-fca90e38aaf5', name: 'Ann', level: 4 }]) });
  const { sees, type, text, over } = inTerminal(dir);
  await sees('Your choice');
  type('2\r');
  await sees('it stays hidden');
  type('sk-ant-api-wrong\r');
  await sees('does not accept');
  await sees('it stays hidden', 2);
  type(`${GOOD}\r`);
  await sees('Who plays on this server?');
  await sees('Your choice', 2);
  type('\r');
  assert.equal(await over(), 0, text());
  t.diagnostic(text());
  assert.match(text(), /Done\. Start the server/);
  assert.doesNotMatch(text(), /sk-ant-api-(good|wrong)/);
  assert.match(read(dir, 'almighty-host', 'host.env'), new RegExp(GOOD));
});

test('with a subscription Claude Code itself signs in: its token where boxes can work, its own sign-in elsewhere', { skip: WINDOWS && 'its stand-in is a shell script' }, async t => {
  const dir = server('plan', { 'server.properties': 'white-list=true\nonline-mode=false\n' }), root = path.join(dir, 'almighty-host');
  // A stand-in for Claude Code, taken over from "another version" beside it, as a real one is.
  const main = path.join(tmp, 'asked', 'almighty-host', `host-${VERSION}`, 'app');
  const wanted = JSON.parse(read(main, 'claude.json'))[platform()].version;
  const stand = path.join(root, 'host-0.0.0', 'app', 'node_modules', '@anthropic-ai', `claude-agent-sdk-${platform()}`);
  fs.mkdirSync(stand, { recursive: true });
  fs.writeFileSync(path.join(stand, 'package.json'), JSON.stringify({ version: wanted }));
  fs.writeFileSync(path.join(stand, 'claude'), `#!/bin/sh
mark="\${CLAUDE_CONFIG_DIR:-$HOME/.claude}/signed-in"
case "$1 $2" in
  "setup-token ") echo "Your token: ${TOKEN}" ;;
  "auth login") printf 'Paste code here > '; read code; [ "$code" = right ] && : > "$mark" ;;
  "auth status") [ -e "$mark" ] && echo '{"loggedIn": true}' || echo '{"loggedIn": false}' ;;
esac
`, { mode: 0o755 });
  const { sees, type, text, over } = inTerminal(dir);
  await sees('Your choice');
  type('\r');
  const token = process.platform === 'linux' && process.getuid!() !== 0;
  if (token) {
    await sees('Your token:');
    await sees('Paste the token');
    type(`${TOKEN.slice(0, 8)}\r${TOKEN.slice(8)}\r`);   // copied from a narrow window, with a line end in it
  } else {
    await sees('Paste code here');
    type('right\r');
  }
  assert.equal(await over(), 0, text());
  t.diagnostic(text());
  const settings = read(root, 'host.toml');
  assert.match(settings, /^budget_usd_per_hour = 0$/m);
  assert.equal(/^model = "opus"$/m.test(settings), token);
  assert.equal(fs.existsSync(path.join(root, 'host.env')), token);
  if (token) return;
  assert.ok(fs.existsSync(path.join(root, 'claude', 'signed-in')), 'kept in the server\'s folder');
  fs.rmSync(path.join(root, 'claude', 'signed-in'));
  const h = asTheMod(root, dir);
  await h.until('Claude is not signed in');
  assert.match(h.said(), /--pay/);
  assert.equal((await h.stop()).code, 1);
});

test('--remove takes away what was installed and leaves the rest', async () => {
  const dir = path.join(tmp, 'main');
  fs.mkdirSync(path.join(dir, 'world'));
  const r = await run(dir, '--remove');
  assert.equal(r.code, 0, r.said);
  assert.ok(!fs.existsSync(path.join(dir, 'almighty-host')));
  assert.deepEqual(fs.readdirSync(path.join(dir, 'mods')), []);
  assert.ok(fs.existsSync(path.join(dir, 'world')) && fs.existsSync(path.join(dir, 'config', 'almighty', 'policy.toml')));
  assert.equal((await run(path.join(tmp, 'play'), '--remove')).code, 0);
  assert.ok(!fs.existsSync(path.join(home, '.almighty-host')));
});
