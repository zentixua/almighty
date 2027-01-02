// Spike. What the mod starts: node launch.mjs (stdin held open by the mod). Brings the host to the mod's version
// (ALMIGHTY_VERSION), removes the versions no server needs any more, and becomes the host. Settings of this user:
// ../host.toml and ../host.env beside `runtime`; state and sessions: servers/<id>/state, one a server.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const root = import.meta.dirname;
const say = s => console.log(`almighty-host: ${s}`);
const main = v => path.join(root, `host-${v}`, 'node_modules', 'almighty-gm-host', 'dist', 'src', 'main.js');
const json = f => { try { return JSON.parse(fs.readFileSync(f, 'utf8')); } catch { return undefined; } };

/** Installs the host of version `v` beside the others; complete or not at all. */
export function install(v) {
  if (fs.existsSync(main(v))) return;
  const t = Date.now(), part = fs.mkdtempSync(path.join(root, 'part.')), cache = path.join(part, 'npm-cache'), app = path.join(part, 'app');
  try {
    fs.mkdirSync(app);
    const npm = process.platform === 'win32' ? path.join(path.dirname(process.execPath), 'node_modules') : path.join(path.dirname(process.execPath), '..', 'lib', 'node_modules');
    execFileSync(process.execPath, [path.join(npm, 'npm', 'bin', 'npm-cli.js'), 'install', '--prefix', app, '--ignore-scripts', '--omit=dev', '--no-audit',
      '--no-fund', '--no-update-notifier', '--allow-remote=root', '--cache', cache,
      `https://github.com/zentixua/almighty/releases/download/v${v}/almighty-gm-host-${v}.tgz`], { cwd: app, stdio: ['ignore', 'pipe', 'pipe'] });
    const mb = d => Math.round(fs.readdirSync(d, { recursive: true, withFileTypes: true }).filter(e => e.isFile())
      .reduce((n, e) => n + fs.statSync(path.join(e.parentPath, e.name)).size, 0) / 1e6);
    say(`host ${v} installed in ${((Date.now() - t) / 1000).toFixed(1)} s, ${mb(path.join(cache, '_cacache', 'content-v2'))} MB downloaded, ${mb(app)} MB on disk`);
    try { fs.renameSync(app, path.join(root, `host-${v}`)); } catch (e) { if (!fs.existsSync(main(v))) throw e; }   // another server was faster
  } finally {
    fs.rmSync(part, { recursive: true, force: true, maxRetries: 10 });
  }
}

async function launch() {
  const want = process.env.ALMIGHTY_VERSION, server = process.env.ALMIGHTY_SERVER;
  const id = `${path.basename(server).replace(/[^\w-]/g, '')}-${createHash('sha256').update(server).digest('hex').slice(0, 8)}`;
  const mine = path.join(root, 'servers', id), note = path.join(mine, 'server.json');
  fs.mkdirSync(path.join(mine, 'state'), { recursive: true });
  let use = want;
  try { install(want); } catch (e) {
    use = json(note)?.version ?? fs.readdirSync(root).find(d => d.startsWith('host-'))?.slice(5);
    if (!use || !fs.existsSync(main(use))) throw e;
    say(`host ${want} could not be fetched, so ${use} runs on: ${String(e.stderr ?? e.message).trim().split('\n')[0]}`);
  }
  fs.writeFileSync(note, JSON.stringify({ version: use, server }));
  // A version goes when no server that is still there names it.
  const named = new Set(fs.readdirSync(path.join(root, 'servers')).map(d => json(path.join(root, 'servers', d, 'server.json')))
    .filter(s => s && fs.existsSync(s.server)).map(s => `host-${s.version}`));
  for (const d of fs.readdirSync(root)) if (d.startsWith('host-') && !named.has(d)) {
    try { fs.rmSync(path.join(root, d), { recursive: true, force: true, maxRetries: 10 }); say(`${d} removed`); } catch (e) { say(`${d} stays for now: ${e.code}`); }
  }
  const home = path.dirname(root), toml = path.join(home, 'host.toml'), secrets = path.join(home, 'host.env');
  if (!fs.existsSync(toml)) fs.writeFileSync(toml, '# Yours to edit, kept by updates.\nbudget_usd_per_hour = 5\n', { mode: 0o600 });
  if (fs.existsSync(secrets)) process.loadEnvFile(secrets);   // what is set already stays
  process.env.ALMIGHTY_HOST_STATE_DIR = path.join(mine, 'state');
  // The mod holds the other end of stdin: the system closes it however the server ends, kill -9 included.
  const over = () => { if (!process.emit('SIGTERM')) process.exit(0); setTimeout(() => process.exit(1), 8000); };
  process.stdin.resume().once('end', over).once('error', over);
  process.argv = [process.execPath, main(use), '--config', toml, ...process.argv.slice(2)];
  await import(pathToFileURL(main(use)).href);
}
if (process.argv[1] === import.meta.filename) await launch();
