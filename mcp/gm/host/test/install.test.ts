// The installer's judgements (install.ts and what it is made of), without a network or an installed host: that is installed.test.ts.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import path from 'node:path';
import { createGunzip, gzipSync } from 'node:zlib';
import tar from 'tar-stream';
import { secretsOf, settingsFor } from '../src/install.js';
import { addTo } from '../src/panel.js';
import { downloadTo, unpack } from '../src/parts.js';
import { compareVersions, neoforgeGame, serverFolder } from '../src/server-folder.js';
import { tempDir } from './fakes.js';

/** A folder with these files: name to text. */
function folder(files: Record<string, string>): string {
  const dir = tempDir('server-');
  for (const [f, text] of Object.entries(files)) {
    fs.mkdirSync(path.dirname(path.join(dir, f)), { recursive: true });
    fs.writeFileSync(path.join(dir, f), text);
  }
  return dir;
}
const kind = (files: Record<string, string>) => { const s = serverFolder(folder(files)); return s && [s.loader ?? s.other, s.game].filter(Boolean).join(' '); };

test('a server is known by its own files, and so is one Almighty cannot run on', () => {
  const script = (v: string) => `java @user_jvm_args.txt @libraries/net/neoforged/neoforge/${v}/unix_args.txt "$@"`;
  assert.equal(kind({ 'run.sh': script('21.1.268') }), 'neoforge 1.21.1');
  assert.equal(kind({ 'libraries/net/neoforged/neoforge/26.3.0.118/x.jar': '' }), 'neoforge 26.3', 'without the script');
  assert.equal(kind({ 'run.sh': script('26.1.2.130'), 'libraries/net/neoforged/neoforge/21.1.1/x.jar': '', 'spigot.yml': '' }), 'neoforge 26.1.2', 'not what it once was');
  assert.equal(kind({ 'fabric-server-mc.26.4.1-loader.0.20.1-launcher.1.1.0.jar': '' }), 'fabric 26.4.1');
  assert.equal(kind({ 'fabric-server-launch.jar': '', 'versions/26.1.2/server-26.1.2.jar': '' }), 'fabric 26.1.2');
  assert.equal(kind({ 'paper-1.21.1-133.jar': '' }), 'Paper');
  assert.equal(kind({ 'spigot.yml': '', 'server.properties': '' }), 'Spigot');
  assert.equal(kind({ 'libraries/net/minecraftforge/forge/1.20.1-47/x.jar': '' }), 'Forge');
  assert.match(kind({ 'server.properties': '' })!, /without a mod loader/);
  assert.equal(kind({ 'notes.txt': '' }), undefined);
  assert.deepEqual(['20.4.237', '21.0.167', '21.11.3-beta', '26.4.1.5-beta', '26.3.0.118'].map(neoforgeGame), ['1.20.4', '1.21', '1.21.11', '26.4.1', '26.3']);
});

test('what the server\'s files say about its people is not asked', () => {
  const ann = { uuid: '069a79f4-44e9-4726-a5be-fca90e38aaf5', name: 'Ann', level: 4 };
  const s = (files: Record<string, string>) => serverFolder(folder({ 'run.sh': 'neoforged/neoforge/21.1.268/', ...files }), '/nowhere')!;
  const all = s({ 'server.properties': 'online-mode=false\r\nwhite-list=true\r\n', 'ops.json': JSON.stringify([ann, { ...ann, name: 'Bo', level: 2 }]),
    'mods/mixauth-neoforge-1.3.jar': '', 'mods/almighty-1.0.0-alpha.7+1.21.1-neoforge.jar': '', 'config/almighty/policy.toml': '', 'packwiz.json': '{}' });
  assert.deepEqual([all.online, all.whitelist, all.loginMod, all.settled, all.packwiz, all.operator?.name, all.jars.length], [false, true, true, true, true, 'Ann', 1]);
  const none = s({});
  assert.deepEqual([none.online, none.whitelist, none.loginMod, none.settled, none.packwiz, none.operator], [true, false, false, false, false, undefined]);
  assert.equal(s({ 'ops.json': JSON.stringify([ann, { ...ann, name: 'Cy' }]) }).operator, undefined, 'two of them: asked');
});

test('a server whose host runs as a service is told from others', () => {
  const dir = folder({ 'run.sh': 'neoforged/neoforge/21.1.268/' });
  const units = folder({ 'almighty-gm-host.service': `ExecStart=/usr/bin/node /srv/almighty-gm-host/x\nLoadCredential=token:${path.join(dir, 'config', 'almighty', 'token')}\n`, 'other.service': 'almighty-gm-host' });
  assert.equal(serverFolder(dir, units)!.service, 'almighty-gm-host.service');
  assert.equal(serverFolder(folder({ 'run.sh': 'neoforged/neoforge/21.1.268/' }), units)!.service, undefined);
  // Its token named in a drop-in, by another path to the same server.
  fs.mkdirSync(path.join(dir, 'config', 'almighty'), { recursive: true });
  fs.writeFileSync(path.join(dir, 'config', 'almighty', 'token'), 't');
  const link = path.join(tempDir('link-'), 'srv');
  fs.symlinkSync(dir, link, 'junction');
  const dropped = folder({ 'gm.service': 'ExecStart=almighty-gm-host', 'gm.service.d/own.conf': `LoadCredential=token:${link}/config/almighty/token\n` });
  if (process.platform !== 'win32') assert.equal(serverFolder(dir, dropped)!.service, 'gm.service');
});

test('versions are compared as SemVer does', () => {
  const sorted = ['1.0.0-alpha.7', '1.0.0-alpha.10', '1.0.0-beta.1', '1.0.0', '1.0.1-alpha.1', '1.0.1', '1.10.0'];
  for (let i = 1; i < sorted.length; i++) assert.ok(compareVersions(sorted[i], sorted[i - 1]) > 0 && compareVersions(sorted[i - 1], sorted[i]) < 0, sorted[i]);
  assert.equal(compareVersions('1.0.0-alpha.7+1.21.1', '1.0.0-alpha.7'), 0);
});

test('a key gets a cap in dollars, a subscription none; another payer changes that alone in the owner\'s settings', () => {
  const key = { kind: 'key', secret: 'k' } as const, token = { kind: 'token', secret: 't' } as const, login = { kind: 'login' } as const;
  assert.match(settingsFor(key), /^budget_usd_per_hour = 5$/m);
  assert.doesNotMatch(settingsFor(key), /opus/);
  assert.match(settingsFor(token), /^budget_usd_per_hour = 0$[^]*^\[claude_code\]\nmodel = "opus"$/m);
  assert.match(settingsFor(login), /^budget_usd_per_hour = 0$/m);
  const mine = '# mine\nbudget_usd_per_hour = 12\nmax_live = 3\n\n[claude_code]\nmodel = "haiku"\n';
  assert.equal(settingsFor(token, mine), mine.replace('12', '0'));
  assert.equal(settingsFor(key, mine), mine, 'a new key leaves the owner\'s own cap');
  assert.equal(settingsFor(key, '  budget_usd_per_hour = 0\n'), 'budget_usd_per_hour = 5\n');
  assert.match(secretsOf(token)!, /^CLAUDE_CODE_OAUTH_TOKEN=t$/m);
  assert.equal(secretsOf(login), undefined, 'Claude Code keeps its own sign-in');
});

const packed = async (entries: [string, string, number?][]) => {
  const p = tar.pack(), bytes: Buffer[] = [];
  for (const [name, text, mode = 0o644] of entries) p.entry({ name, mode }, text);
  p.finalize();
  for await (const b of p) bytes.push(b as Buffer);
  return gzipSync(Buffer.concat(bytes));
};

test('the panel\'s archive is the release\'s with the owner\'s files added; programs stay programs', async () => {
  const dir = tempDir('panel-'), from = path.join(dir, 'a.tar.gz'), to = path.join(dir, 'b.tar.gz');
  fs.writeFileSync(from, await packed([['almighty-host/host-1/node/bin/node', 'x'.repeat(100_000), 0o755], ['almighty-host/host-1/app/a.js', 'a']]));
  await addTo(from, [['almighty-host/host.env', 'K=1\n'], ['config/almighty/install.json', '{}']], to);
  const e = tar.extract(), seen: string[] = [];
  fs.createReadStream(to).pipe(createGunzip()).pipe(e);
  for await (const one of e) { seen.push(`${one.header.name} ${one.header.mode!.toString(8)} ${one.header.size}`); one.resume(); }
  assert.deepEqual(seen, ['almighty-host/host-1/node/bin/node 755 100000', 'almighty-host/host-1/app/a.js 644 1', 'almighty-host/host.env 600 4', 'config/almighty/install.json 644 2']);
});

test('a download is taken only whole and with the right checksum; an archive writes nothing outside its folder', async () => {
  const good = await packed([['x/in.txt', 'in'], ['x/../../out.txt', 'out']]);
  const server = http.createServer((q, r) => q.url === '/good' ? r.end(good) : r.writeHead(404).end());
  await new Promise<void>(r => server.listen(0, '127.0.0.1', r));
  const url = `http://127.0.0.1:${(server.address() as AddressInfo).port}`, dir = tempDir('down-'), file = path.join(dir, 'f');
  const sum = `sha256-${createHash('sha256').update(good).digest('base64')}`;
  await assert.rejects(downloadTo(file, `${url}/good`, `sha256-${Buffer.alloc(32).toString('base64')}`), /wrong sha256/);
  await assert.rejects(downloadTo(file, `${url}/none`, sum), /HTTP 404/);
  assert.deepEqual(fs.readdirSync(dir), []);
  await downloadTo(file, `${url}/good`, sum);
  await unpack(fs.createReadStream(file), path.join(dir, 'deep', 'er'));
  assert.equal(fs.readFileSync(path.join(dir, 'deep', 'er', 'in.txt'), 'utf8'), 'in');
  assert.deepEqual(fs.readdirSync(dir).sort(), ['deep', 'f']);
  await assert.rejects(unpack(fs.createReadStream(file, { end: 60 }), dir), 'a cut one is no archive');
  server.close();
});
