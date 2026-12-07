// What one mind's box holds (FINAL §3.2), as plain data: the host builds it (box.ts), the runner applies it
// (box-run.ts). Pure functions only, so the boundary can be checked without starting a box.
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';

/** The web a box may reach beside its relay. `open` false: nothing. `domains` empty: any public host. */
export interface WebPolicy {
  open: boolean;
  domains: string[];
}

export interface BoxSpec {
  command: string;
  args: string[];
  cwd: string;
  /** The whole environment of the command inside (nothing of the host's beyond what this lists). */
  env: Record<string, string>;
  relay_port: number;
  web: WebPolicy;
  deny_read: string[];
  allow_read: string[];
  allow_write: string[];
  denied_addresses: string[];
}

/** A mind's directories: only `work`, `home`, `claude` and `tmp` are inside its box. */
export interface MindDirs {
  root: string;
  work: string;
  home: string;
  claude: string;
  tmp: string;
}

export function mindDirs(stateDir: string, mind: string): MindDirs {
  const root = path.join(stateDir, 'minds', mind);
  return { root, work: path.join(root, 'work'), home: path.join(root, 'home'), claude: path.join(root, 'claude'),
    tmp: path.join(root, 'tmp') };
}

/** Private, link-local-adjacent and carrier-grade NAT ranges: an allowed name must not resolve into the owner's
 * network (the runtime already refuses loopback, link-local, metadata and this machine's own addresses). */
export const PRIVATE_RANGES = ['10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16', '100.64.0.0/10', 'fc00::/7'];

/** The WebFetch preflight asks api.anthropic.com about a domain before fetching it: a narrowed list keeps it. */
export const PREFLIGHT_HOST = 'api.anthropic.com';

/** Whether the web policy lets the box reach `host`. The runtime refuses a name that resolves to a local, private or
 * metadata address, but it checks neither an address written as the host nor `localhost` (it resolves to loopback):
 * those are refused here, whatever the policy (the relay, the one local destination, is listed beside this ask). */
export function allowedBy(web: WebPolicy, host: string): boolean {
  if (!web.open) return false;
  const h = host.toLowerCase().replace(/^\[|\]$/g, '').replace(/\.$/, '');
  if (net.isIP(h) || h === 'localhost' || h.endsWith('.localhost')) return false;
  if (!web.domains.length) return true;
  return h === PREFLIGHT_HOST || web.domains.some(d => {
    const p = d.toLowerCase();
    // `*.example.com` covers example.com itself and every subdomain.
    return p.startsWith('*.') ? h === p.slice(2) || h.endsWith(p.slice(1)) : h === p;
  });
}

/** POSIX shell quoting of one word. */
export function quote(w: string): string {
  return /^[A-Za-z0-9_@%+=:,./-]+$/.test(w) ? w : `'${w.replace(/'/g, `'\\''`)}'`;
}

/** `~` and `~/x` against the host user's home. */
export function expandHome(p: string, home = os.homedir()): string {
  return p === '~' ? home : p.startsWith('~/') ? path.join(home, p.slice(2)) : p;
}

/** Folders a box must read although they lie under a denied one: the runtime's own binaries (its seccomp helper runs
 * inside), the Claude Code binary, the plugin, and the owner's `read_only` list. Only those that exist. */
export function readOnlyDirs(extra: string[], home = os.homedir()): string[] {
  return [...new Set(extra.map(p => expandHome(p, home)))].filter(p => fs.existsSync(p));
}

/** A path as the disk resolves it (symlinks followed, as the runtime does), else as written. */
function real(p: string): string {
  try { return fs.realpathSync(p); } catch { return path.resolve(p); }
}

/** Whether `p` is `dir` or lies under it, both as the disk resolves them. */
function under(p: string, dir: string): boolean {
  const rel = path.relative(real(dir), real(p));
  return rel === '' || (rel !== '..' && !rel.startsWith('..' + path.sep) && !path.isAbsolute(rel));
}

/**
 * The folder the sandbox runtime keeps its proxy sockets in (it uses the runner's temp folder). The box must reach
 * them, so a temp folder under a denied path (a TMPDIR in the host user's home: every box would lose its proxy and
 * its relay) is replaced by the system's `/tmp` (which no box denies unless the owner lists it in `deny_read`).
 */
export function runtimeTmp(tmp: string, denyRead: string[], allowRead: string[]): string {
  const denied = denyRead.some(d => under(tmp, d)) && !allowRead.some(a => under(tmp, a));
  return denied ? '/tmp' : tmp;
}

/** The top-level folders a program needs (its binaries, libraries, settings, the kernel's views, the temp folder where
 * the runtime keeps its proxy sockets, `runtimeTmp`); every other entry of `/` is closed to a box. `lib*` covers
 * `lib32`, `lib64`, `libx32` and `libexec`. */
export const PROGRAM_ROOTS = ['usr', 'bin', 'sbin', 'etc', 'proc', 'dev', 'sys', 'tmp'];

/**
 * A box reads only what it is given (VISION, Limits; game 07.12b D: workers listed other servers' uploaded backups
 * under `/srv`). Every entry of `root` but the program roots is denied by its own literal name: a symlink is judged by
 * its name, so a merged-usr `/lib -> usr/lib` is kept and cannot deny `/usr`; a closed name linking into a kept root
 * (`/opt -> usr`) is left alone, as it shows nothing new and denying it would deny its target. `open` re-opens the folder the
 * resolver file points into when it lies under a denied root (`/etc/resolv.conf -> /run/systemd/resolve/...`).
 * The mind's folders and `[workspace] read_only` are re-opened by `allow_read` as before.
 */
export function closedRoots(root = '/', resolvConf = path.join(root, 'etc', 'resolv.conf')): { deny: string[]; open: string[] } {
  let names: string[] = [];
  try { names = fs.readdirSync(root); } catch { /* an unreadable root denies nothing more */ }
  const kept = (n: string) => PROGRAM_ROOTS.includes(n) || n.startsWith('lib');
  const deny = names.filter(n => !kept(n) && !intoKept(root, n, kept)).sort().map(n => path.join(root, n));
  const open: string[] = [];
  try {
    const dns = fs.realpathSync(resolvConf);
    if (deny.some(d => dns === d || dns.startsWith(d + path.sep))) open.push(path.dirname(dns));
  } catch { /* no resolver file: nothing to re-open */ }
  return { deny, open };
}

/** Whether `root/name` is a symlink into a kept root: it shows nothing a box cannot read already, and denying it would
 * deny its target wherever the runtime follows links (`/opt -> usr` must not close `/usr`). */
function intoKept(root: string, name: string, kept: (n: string) => boolean): boolean {
  try {
    if (!fs.lstatSync(path.join(root, name)).isSymbolicLink()) return false;
    const rel = path.relative(real(root), real(path.join(root, name)));
    if (rel === '' || rel.startsWith('..') || path.isAbsolute(rel)) return rel === '';
    return kept(rel.split(path.sep)[0]);
  } catch {
    return false;
  }
}

/** A denied path the probe's canary tries to read: one the host itself can list and no re-opened folder lies under
 * (inside a box such a parent shows the skeleton the runtime mounts for the re-opened folder). */
export function closedCanary(deny: string[], allow: string[]): string | undefined {
  return deny.find(d => {
    if (allow.some(a => under(a, d) || under(d, a))) return false;
    try {
      return fs.statSync(d).isDirectory() && (fs.readdirSync(d), true);
    } catch {
      return false;
    }
  });
}

export interface SpecInput {
  dirs: MindDirs;
  stateDir: string;
  relayPort: number;
  web: WebPolicy;
  command: string;
  args: string[];
  env: Record<string, string>;
  /** Owner's extra denied paths (`[workspace] deny_read`), beside the host user's home and every mind's folder. */
  denyRead: string[];
  /** Folders re-opened read-only under a denied one (`readOnlyDirs`). */
  readOnly: string[];
  home?: string;
}

/** The boundary of FINAL §3.2: the host user's home, every server root the owner lists and every other mind are
 * unreadable; the mind's own folders are the only writable ones; the relay is the only listed destination. */
export function buildSpec(i: SpecInput): BoxSpec {
  const home = i.home ?? os.homedir();
  const own = [i.dirs.work, i.dirs.home, i.dirs.claude, i.dirs.tmp];
  return {
    command: i.command,
    args: i.args,
    cwd: i.dirs.work,
    env: i.env,
    relay_port: i.relayPort,
    web: i.web,
    deny_read: [...new Set([home, path.join(i.stateDir, 'minds'), i.stateDir, ...i.denyRead.map(p => expandHome(p, home))])],
    // allowRead names the writable folders themselves, not their parent: the runtime puts guard files into each
    // writable folder and fails on a read-only parent (U8).
    allow_read: [...new Set([...own, ...i.readOnly])],
    allow_write: own,
    denied_addresses: PRIVATE_RANGES,
  };
}
