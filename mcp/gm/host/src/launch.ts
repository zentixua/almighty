// What the mod starts (`host.json`, contributing/architecture/harness.md): node launch.js, with the bridge's address, the token's file and the
// server's folder in the environment and its stdin held open. It brings the host to the mod's version and becomes the host.
import { spawn, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { why } from './bridge.js';
import { envCredential } from './config.js';
import { APP, claudeProgram, completeClaude, DownloadError, installVersion, point, runOf, tidy, VERSION } from './parts.js';

const say = (line: string) => console.log(`almighty-gm-host: ${line}`);
const root = path.resolve(APP, '..', '..');

/** The version of the mod at `url`, as its MCP endpoint names it: every release does. */
export async function modVersion(url: string, token: string): Promise<string> {
  const r = await fetch(`${url}/mcp`, {
    method: 'POST',
    headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json', accept: 'application/json, text/event-stream' },
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'initialize',
      params: { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'almighty-gm-host', version: VERSION } } }),
  });
  if (!r.ok) throw Object.assign(new Error(`HTTP ${r.status}`), { status: r.status });
  return String((await r.json() as { result: { serverInfo: { version: string } } }).result.serverInfo.version).replace(/\+.*/, '');
}

async function askVersion(url: string, tokenFile: string): Promise<string> {
  for (let told = ''; ;) try {
    return await modVersion(url, fs.readFileSync(tokenFile, 'utf8').trim());
  } catch (e) {
    const reason = why(e);
    if (reason !== told) say(`not connected to the server yet: ${reason}; trying again`);
    told = reason;
    await new Promise(r => setTimeout(r, 2000));
  }
}

/** Whether Claude Code says that it is not signed in; when it cannot be asked, the host finds out by itself. */
function signedOut(): boolean {
  const r = spawnSync(claudeProgram(APP), ['auth', 'status'], { encoding: 'utf8', windowsHide: true, timeout: 30_000 });
  try { return JSON.parse(r.stdout).loggedIn === false; } catch { return false; }
}

async function launch() {
  const { ALMIGHTY_URL: url, ALMIGHTY_TOKEN_FILE: token, ALMIGHTY_SERVER: server } = process.env;
  if (!url || !token || !server) throw new Error('the mod starts this: put Almighty on your server, and start the server');

  // The mod holds the other end of stdin; the system closes it however the server ends, kill -9 included.
  const over = () => {
    if (!process.emit('SIGTERM')) process.exit(0);
    setTimeout(() => process.exit(1), 9000).unref();
  };
  process.stdin.once('end', over).once('error', over).resume();

  const version = await askVersion(url, token);
  if (version !== VERSION) try {
    if (!fs.existsSync(path.join(root, `host-${version}`))) say(`the mod is ${version}, this host ${VERSION}: bringing it to ${version}`);
    await installVersion(root, version);
    // The other version runs on its own Node.js, so it is a process of its own; its end is this one's.
    const [node, main] = runOf(version).map(p => path.join(root, p));
    const child = spawn(node, [main], { stdio: ['pipe', 'inherit', 'inherit'], windowsHide: true });
    process.once('SIGTERM', () => child.stdin.end());
    child.stdin.on('error', () => { /* it ended first */ });
    child.once('error', e => { say(`host ${version} did not start: ${e.message}`); process.exit(1); });
    child.once('exit', code => process.exit(code ?? 1));
    return;
  } catch (e) {
    say(`host ${version} could not be fetched, so ${VERSION} runs on${e instanceof DownloadError && e.status === 404 ? ' (that release has none)' : `: ${(e as Error).message}`}`);
  }

  if (!fs.existsSync(claudeProgram(APP))) {
    say('fetching Claude Code from Anthropic (about 210 MB, once)');
    await completeClaude(APP, root);
  }
  // In a server's folder everything is in it. The user's own folder serves each server and game of theirs.
  const own = path.dirname(root) === path.resolve(server);
  const id = own ? 'server' : `${path.basename(server).replace(/[^\w-]/g, '')}-${createHash('sha256').update(path.resolve(server)).digest('hex').slice(0, 8)}`;
  const state = path.join(root, 'state', id);
  fs.mkdirSync(state, { recursive: true, mode: 0o700 });
  fs.writeFileSync(path.join(state, 'server.json'), JSON.stringify({ server: path.resolve(server), version: VERSION }));
  point(root, VERSION);
  for (const d of tidy(root)) if (d.startsWith('host-')) say(`${d} removed: nothing uses it any more`);

  // Who pays is what the owner chose at the installation, and so is every variable of Claude Code's: what the server or the game
  // was started with is somebody's own work, and a key there would be billed without the cap that goes with a key.
  for (const k of Object.keys(process.env)) if (/^(ANTHROPIC|CLAUDE)/i.test(k)) delete process.env[k];
  const secrets = path.join(root, 'host.env');
  if (fs.existsSync(secrets)) process.loadEnvFile(secrets);
  if (own) process.env.CLAUDE_CONFIG_DIR = path.join(root, 'claude');
  if (!envCredential() && signedOut()) {
    throw new Error('Claude is not signed in, so the game master cannot answer. Run the install command again with --pay');
  }
  process.env.ALMIGHTY_HOST_STATE_DIR = state;
  const settings = path.join(root, 'host.toml');
  process.argv = [process.execPath, 'main.js', ...(fs.existsSync(settings) ? ['--config', settings] : [])];
  await import('./main.js');
}

if (process.argv[1] && fs.realpathSync(process.argv[1]) === import.meta.filename) launch().catch(e => {
  say((e as Error).message);
  process.exit(1);
});
