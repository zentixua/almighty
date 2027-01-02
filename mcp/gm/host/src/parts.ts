// What an installed host is made of (contributing/architecture/harness.md, "The installed host and the mod that starts it"): a
// folder `almighty-host` with one `host-<version>` a version, each whole in itself: its own Node.js, the host with its packages
// and Claude Code. The release's archive brings all but Claude Code, which comes from Anthropic's own npm package, so that
// nobody but Anthropic distributes it. Used by the installer, and by the launcher when the mod is of another version.
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { Readable, type Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { createGunzip } from 'node:zlib';
import tar from 'tar-stream';

/** The app's own folder (the checkout's `mcp/gm/host`, or `host-<version>/app`). */
export const APP = path.resolve(import.meta.dirname, '..', '..');
export const VERSION: string = JSON.parse(fs.readFileSync(path.join(APP, 'package.json'), 'utf8')).version;
export const PLATFORMS = ['linux-x64', 'linux-arm64', 'darwin-x64', 'darwin-arm64', 'win32-x64'];
/** On Windows for ARM the x64 programs run as well. */
export const platform = (): string => process.platform === 'win32' ? 'win32-x64' : `${process.platform}-${process.arch}`;

/** The folder in a server's, and in the user's home. */
export const inServer = (server: string) => path.join(server, 'almighty-host');
export const inHome = () => path.join(os.homedir(), '.almighty-host');

/** Where a release's files are. `ALMIGHTY_DOWNLOADS`: a folder of releases elsewhere (tests). */
const downloads = () => process.env.ALMIGHTY_DOWNLOADS ?? 'https://github.com/zentixua/almighty/releases/download';
export const releaseUrl = (version: string, file: string) => `${downloads()}/v${version}/${file}`;
export const archiveName = (version: string, plat: string) => `almighty-host-${version}-${plat}.tar.gz`;
export const claudeProgram = (app: string, plat = platform()) =>
  path.join(app, 'node_modules', '@anthropic-ai', `claude-agent-sdk-${plat}`, plat.startsWith('win32') ? 'claude.exe' : 'claude');

export class DownloadError extends Error {
  constructor(url: string, why: string, readonly status?: number) { super(`${url}: ${why}`); }
}

async function open(url: string): Promise<Response> {
  const r = await fetch(url).catch((e: Error & { cause?: Error }) => { throw new DownloadError(url, e.cause?.message || e.message); });
  if (!r.ok || !r.body) throw new DownloadError(url, `HTTP ${r.status}`, r.status);
  return r;
}

export async function getText(url: string): Promise<string> {
  return (await open(url)).text();
}

/** A file's bytes, checked: `sum` is `sha256-<base64>` or `sha512-<base64>`, as npm writes them. `on`: told how much of it is here. */
async function download(url: string, sum: string, take: (body: Readable) => Promise<void>, on?: (share: number) => void) {
  const r = await open(url);
  const [algorithm, want] = [sum.slice(0, sum.indexOf('-')), sum.slice(sum.indexOf('-') + 1)];
  const hash = createHash(algorithm), total = Number(r.headers.get('content-length'));
  let bytes = 0;
  const body = Readable.from((async function* () {
    for await (const c of r.body!) { hash.update(c); bytes += c.length; if (total) on?.(bytes / total); yield c; }
  })(), { objectMode: false });
  await take(body);
  // Whoever takes an archive stops at its end: what follows it is hashed too.
  for await (const _ of body) { /* the rest */ }
  if (hash.digest('base64') !== want) throw new DownloadError(url, `wrong ${algorithm}`);
}

/** Saves a checked file whole or not at all. */
export async function downloadTo(file: string, url: string, sum: string, on?: (share: number) => void) {
  const part = `${file}.part-${process.pid}`;
  try {
    await download(url, sum, b => pipeline(b, fs.createWriteStream(part)), on);
    fs.renameSync(part, file);
  } finally {
    fs.rmSync(part, { force: true });
  }
}

/** Writes the archive's files and folders under `dir`, without the first folder of their paths. Other kinds of entries do not
 * occur in ours and are passed over. */
export async function unpack(body: Readable, dir: string) {
  const files = tar.extract();
  const reading = pipeline(body, createGunzip() as Transform, files);
  reading.catch(() => { /* told below */ });
  for await (const e of files) {
    const name = e.header.name.split('/').slice(1).filter(Boolean).join('/');
    const to = path.join(dir, name);
    if (!name || name.split('/').includes('..') || e.header.type !== 'file') { e.resume(); continue; }
    fs.mkdirSync(path.dirname(to), { recursive: true });
    await pipeline(e, fs.createWriteStream(to, { mode: (e.header.mode ?? 0o644) & 0o111 ? 0o755 : 0o644 }));
  }
  await reading;
}

/** The release's checksums: file name to `sha256-<base64>`. */
export async function sums(version: string): Promise<Map<string, string>> {
  const out = new Map<string, string>();
  for (const line of (await getText(releaseUrl(version, 'SHA256SUMS'))).split('\n')) {
    const m = /^([0-9a-f]{64}) [ *](.+)$/.exec(line.trim());
    if (m) out.set(m[2], `sha256-${Buffer.from(m[1], 'hex').toString('base64')}`);
  }
  return out;
}

/** Renames; Windows refuses for a moment while an antivirus reads what was just written. */
async function settle(from: string, to: string) {
  for (let left = 20; ; left--) try {
    fs.renameSync(from, to);
    return;
  } catch (e) {
    if (fs.existsSync(to) || !left || !['EPERM', 'EACCES', 'EBUSY'].includes((e as NodeJS.ErrnoException).code ?? '')) throw e;
    await new Promise(r => setTimeout(r, 250));
  }
}

const dropped = { recursive: true, force: true, maxRetries: 10 } as const;
const versions = (root: string) => fs.readdirSync(root).filter(d => d.startsWith('host-'));

/** Puts a version in place under `root`, complete or not at all; two at once do not disturb each other. `from`: the folder it
 * was unpacked into already (the install script's), else the release's archive. */
export async function installVersion(root: string, version: string, on?: (what: string, share?: number) => void, from?: string) {
  const dir = path.join(root, `host-${version}`);
  if (fs.existsSync(dir)) return;
  fs.mkdirSync(root, { recursive: true });
  const part = fs.mkdtempSync(path.join(root, 'part.'));
  try {
    const whole = path.join(part, path.basename(dir));
    if (from) fs.cpSync(from, whole, { recursive: true });
    else {
      const file = archiveName(version, platform()), sum = (await sums(version)).get(file);
      if (!sum) throw new DownloadError(releaseUrl(version, file), `release ${version} has none for ${platform()}`, 404);
      await download(releaseUrl(version, file), sum, b => unpack(b, part), s => on?.(`Almighty's host ${version}`, s));
    }
    await completeClaude(path.join(whole, 'app'), root, on);
    await settle(whole, dir).catch(e => { if (!fs.existsSync(dir)) throw e; });   // another one was faster
  } finally {
    fs.rmSync(part, dropped);
  }
}

/** Claude Code for `app`, when it is not there: from another version under `root` that has the same one, else from Anthropic's npm package. */
export async function completeClaude(app: string, root?: string, on?: (what: string, share?: number) => void) {
  const program = claudeProgram(app), dir = path.dirname(program);
  if (fs.existsSync(program)) return;
  const want: { version: string; url: string; integrity: string } | undefined =
    JSON.parse(fs.readFileSync(path.join(app, 'claude.json'), 'utf8'))[platform()];
  if (!want) throw new Error(`There is no Claude Code for ${platform()}`);
  fs.mkdirSync(path.dirname(dir), { recursive: true });
  const part = fs.mkdtempSync(`${dir}.part.`);
  try {
    const same = root && versions(root).map(v => path.dirname(claudeProgram(path.join(root, v, 'app')))).find(d => {
      try { return JSON.parse(fs.readFileSync(path.join(d, 'package.json'), 'utf8')).version === want.version; } catch { return false; }
    });
    if (same) fs.cpSync(same, part, { recursive: true });
    else await download(want.url, want.integrity, b => unpack(b, part), s => on?.('Claude Code, from Anthropic', s));
    fs.chmodSync(path.join(part, path.basename(program)), 0o755);
    await settle(part, dir).catch(e => { if (!fs.existsSync(program)) throw e; });
  } finally {
    fs.rmSync(part, dropped);
  }
}

/** The Node.js of a version, and what it runs: entries of `host.json`, relative to the folder. */
export const runOf = (version: string, plat = platform()) => [`host-${version}/node/${plat.startsWith('win32') ? 'node.exe' : 'bin/node'}`,
  `host-${version}/app/dist/src/launch.js`];

/** Names the version the mod starts. */
export function point(root: string, version: string) {
  const file = path.join(root, 'host.json'), part = `${file}.${process.pid}`;
  fs.writeFileSync(part, JSON.stringify({ run: runOf(version) }) + '\n');
  fs.renameSync(part, file);
}

/** Removes the versions that no server still there uses, and what a killed download left an hour ago. */
export function tidy(root: string): string[] {
  const used = new Set([`host-${VERSION}`]);
  const state = path.join(root, 'state');
  for (const d of fs.existsSync(state) ? fs.readdirSync(state) : []) try {
    const s = JSON.parse(fs.readFileSync(path.join(state, d, 'server.json'), 'utf8'));
    if (fs.existsSync(s.server)) used.add(`host-${s.version}`);
  } catch { /* none */ }
  const gone = versions(root).filter(d => !used.has(d));
  const old = fs.readdirSync(root).filter(d => d.startsWith('part.') && Date.now() - fs.statSync(path.join(root, d)).mtimeMs > 3_600_000);
  return [...gone, ...old].filter(d => {
    try {
      // Away as a whole first: Windows refuses that for one in use, which then stays whole.
      const away = path.join(root, `part.${d}`);
      fs.renameSync(path.join(root, d), away);
      fs.rmSync(away, dropped);
      return true;
    } catch { return false; }
  });
}
