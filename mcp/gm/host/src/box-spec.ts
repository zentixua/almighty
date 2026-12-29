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
export function under(p: string, dir: string): boolean {
  const rel = path.relative(real(dir), real(p));
  return rel === '' || (rel !== '..' && !rel.startsWith('..' + path.sep) && !path.isAbsolute(rel));
}

/** Linux's limit on a socket path (sun_path, 108 bytes with its NUL): Node binds a cut-off path past it. */
export const MAX_SOCKET_PATH = 107;
/** The longest name the sandbox runtime gives a socket in its temp folder (`claude-socks-<16 hex>.sock`), with some room. */
const SOCKET_NAME = 40;
/** The start of a socket folder's name. */
const SOCKETS = 'gm-box-';

/** The sandbox runtime's default temp folder. A box uses its mind's own instead, so this one is closed (box-run.ts). */
export const RUNTIME_SHARED_TMP = '/tmp/claude';

/** Where the host makes what a box must reach: the host's temp folder, or `/tmp` when that one is closed to every box
 * (`RUNTIME_SHARED_TMP`) or too long for the path of a socket in it. */
export function hostTmp(base = os.tmpdir()): string {
  const longest = Buffer.byteLength(path.join(base, `${SOCKETS}XXXXXX`)) + 1 + SOCKET_NAME;
  return longest > MAX_SOCKET_PATH || under(base, RUNTIME_SHARED_TMP) ? '/tmp' : base;
}

/** A new folder for one box's proxy sockets: the sandbox runtime keeps them in the runner's temp folder, and the box
 * must reach them. `startRunner` removes it. */
export function socketDir(): string {
  return fs.mkdtempSync(path.join(hostTmp(), SOCKETS));
}

/** Whether two paths are one folder (a box's `/tmp` is the machine's only when the owner opened it). */
export function sameFolder(a: string, b: string): boolean {
  try {
    const x = fs.statSync(a), y = fs.statSync(b);
    return x.dev === y.dev && x.ino === y.ino;
  } catch { return false; }
}

/** The folders of `/` a program needs: binaries, libraries (merged-usr links land in `/usr`), settings, and the
 * package stores of Nix and Guix, whose programs and libraries live there. The kernel's `/proc`, `/dev` and `/sys` the
 * runtime mounts itself. */
export const PROGRAM_ROOTS = ['/usr', '/bin', '/sbin', '/lib', '/lib32', '/lib64', '/libx32', '/libexec', '/etc', '/nix', '/gnu'];

/**
 * A box reads only what it is given (VISION, Limits; game 07.12b D: workers listed other servers' uploaded backups
 * under `/srv`). The deny list holds `/` itself, and the program roots that exist are re-opened read-only: the sandbox
 * runtime expands a `/` deny into the root's children at each box start, skipping `/proc`, `/dev`, `/sys` and every
 * child an allowed path covers by where it lands (so `/bin -> usr/bin` stays, and a closed name never denies a program
 * root through a link). Every other top-level folder (`/srv`, `/opt`, `/mnt`, `/var`, `/run`, `/home`, `/tmp`, ...) is an
 * empty folder inside; the mind's folders and `[workspace] read_only` are re-opened as before.
 */
export const CLOSED_ROOT = '/';

/** The program roots present on this machine. */
export function programRoots(exists: (p: string) => boolean = fs.existsSync): string[] {
  return PROGRAM_ROOTS.filter(p => exists(p));
}

/** A closed folder the probe's canary looks into, and one entry the host sees there: inside a box a closed folder is an
 * empty one (the runtime mounts a tmpfs over it), so the entry must be gone. A top-level folder outside the program
 * roots and the kernel's, holding something, under none of the re-opened folders. */
export function closedCanary(allow: string[], root = '/'): { dir: string; entry: string } | undefined {
  let names: string[] = [];
  try { names = fs.readdirSync(root).sort(); } catch { return undefined; }
  for (const n of names) {
    const dir = path.join(root, n);
    if (PROGRAM_ROOTS.includes('/' + n) || ['proc', 'dev', 'sys'].includes(n)) continue;
    if (allow.some(a => under(a, dir) || under(dir, a))) continue;
    try {
      if (!fs.statSync(dir).isDirectory()) continue;
      const entry = fs.readdirSync(dir)[0];
      if (entry !== undefined) return { dir, entry };
    } catch { /* not readable here: no canary */ }
  }
  return undefined;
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
