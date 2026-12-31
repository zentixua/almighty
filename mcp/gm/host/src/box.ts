// Boxes: whether this machine can build one (the probe, `--check`), and how a mind's Claude Code is started inside
// its own (the Agent SDK's `spawnClaudeCodeProcess` seam, which the SDK documents "to run Claude Code in VMs,
// containers, or remote environments"). The runner (box-run.ts) applies the spec; this file decides it and keeps the
// process tree in one process group, so ending the mind ends everything in its box (U3: killing the runner alone
// leaves bubblewrap's tree running).
import { execFileSync, spawn, type ChildProcess } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import type { SpawnOptions, SpawnedProcess } from '@anthropic-ai/claude-agent-sdk';
import {
  buildSpec, CLOSED_ROOT, closedCanary, commandsDir, hostTmp, mindDirs, programRoots, quote, readOnlyDirs, RUNTIME_SHARED_TMP, socketDir,
  under, type BoxSpec, type MindDirs, type WebPolicy,
} from './box-spec.js';
import type { Config } from './config.js';
import type { ModelAuth } from './relay.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
/** dist/src/box-run.js beside this file. */
export const RUNNER = path.join(HERE, 'box-run.js');
/** The `node_modules` folders the host's packages were installed into (the runtime's seccomp helper and the Claude Code
 * binary live there), as Node finds them: under the host in a checkout, beside it where npm installed the host. */
const PACKAGES = [...new Set(['@anthropic-ai/claude-agent-sdk', '@anthropic-ai/sandbox-runtime'].map(name => {
  const entry = fileURLToPath(import.meta.resolve(name));
  const at = path.join('node_modules', ...name.split('/'));
  return entry.slice(0, entry.lastIndexOf(at) + 'node_modules'.length);
}))];

/** One destination a box asked for (the runner's fd 3). */
export interface Egress {
  host: string;
  port: number | null;
  allowed: boolean;
}

/** Makes a mind's folders (the runtime needs write grants to exist before launch) and returns them. */
export function prepareDirs(d: MindDirs): MindDirs {
  for (const p of [d.root, d.work, d.home, d.claude, d.tmp]) fs.mkdirSync(p, { recursive: true, mode: 0o700 });
  installCommands(d.bin);
  return d;
}

/**
 * The commands every box has beside the machine's: `gm`, the bridge's tools in a mind's shell (gm.ts). In a folder of the
 * host's own that boxes read and never write: written into a mind's home, it would go wherever a link the mind made there leads.
 */
function installCommands(dir: string) {
  const put = (name: string, text: string, mode: number) => {
    const file = path.join(dir, name);
    try { if (fs.readFileSync(file, 'utf8') === text) return; } catch { /* not there yet */ }
    // As a whole or not at all: a mind may be running it.
    const half = `${file}.${randomUUID()}`;
    fs.writeFileSync(half, text, { mode });
    fs.renameSync(half, file);
  };
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
  put('gm.mjs', fs.readFileSync(path.join(HERE, 'gm.js'), 'utf8').replace(/^\/\/# sourceMappingURL=.*$/m, ''), 0o600);
  put('gm', `#!/bin/sh\nexec ${quote(process.execPath)} ${quote(path.join(dir, 'gm.mjs'))} "$@"\n`, 0o700);
}

/** Claude Code's own variables for models, requests and limits, which an owner sets in the host's environment: a boxed Claude Code
 * gets them as an unboxed one does. None names a credential (`ANTHROPIC_CUSTOM_HEADERS` can, so the relay adds those;
 * `CLAUDE_CODE_EXTRA_BODY` can too, and stays out). */
const OWNER_ENV = new Set(['ANTHROPIC_MODEL', 'ANTHROPIC_SMALL_FAST_MODEL', 'ANTHROPIC_BETAS', 'API_TIMEOUT_MS',
  'CLAUDE_CODE_SUBAGENT_MODEL', 'CLAUDE_CODE_SUBAGENT_MODEL_FORCE', 'CLAUDE_CODE_SUBAGENT_EFFORT', 'CLAUDE_CODE_WEB_SEARCH_MODEL',
  'CLAUDE_CODE_ALWAYS_ENABLE_EFFORT', 'CLAUDE_CODE_DISABLE_ADAPTIVE_THINKING', 'CLAUDE_CODE_DISABLE_THINKING', 'MAX_THINKING_TOKENS',
  'CLAUDE_CODE_AUTO_COMPACT_WINDOW', 'CLAUDE_CODE_IDLE_COMPACT_MIN_TOKENS', 'CLAUDE_CODE_DISABLE_MODEL_ACCESS_FALLBACK',
  'BASH_DEFAULT_TIMEOUT_MS', 'BASH_MAX_TIMEOUT_MS', 'MAX_MCP_OUTPUT_TOKENS', 'CLAUDE_CODE_DISABLE_1M_CONTEXT', 'CLAUDE_CODE_SIMPLE_SYSTEM_PROMPT',
  'CLAUDE_CODE_PROMPT_CACHE_TTL', 'CLAUDE_CODE_SUBAGENT_PROMPT_CACHE_TTL', 'ENABLE_PROMPT_CACHING_1H', 'FORCE_PROMPT_CACHING_5M',
  'CLAUDE_CODE_DISABLE_EXPERIMENTAL_BETAS', 'CLAUDE_CODE_ATTRIBUTION_HEADER', 'CLAUDE_CODE_GATEWAY_HINT_HEADERS', 'ENABLE_TOOL_SEARCH',
  'CLAUDE_CODE_ENABLE_TODO_TOOLS', 'CLAUDE_CODE_ENABLE_TASKS']);
export const ownerEnv = (name: string) => OWNER_ENV.has(name)
  || /^(ANTHROPIC_DEFAULT_([A-Z0-9]+_)?MODEL|CLAUDE_CODE_MAX_[A-Z_]+|DISABLE_PROMPT_CACHING(_[A-Z]+)?)$/.test(name);

/** The environment a boxed Claude Code gets: nothing of the host's but locale, time zone, the owner's settings for
 * models (`ownerEnv`) and a search path; the relay's key in place of the owner's credential, under its name (the relay
 * checks it and replaces it); its own config, home and temp
 * folders. */
export function boxEnv(d: MindDirs, relayPort: number, key: string, credential: ModelAuth['mode'],
  sdkEnv: Record<string, string | undefined>): Record<string, string> {
  const relay = `http://127.0.0.1:${relayPort}`;
  const env: Record<string, string> = {};
  for (const k of ['LANG', 'LC_ALL', 'LC_CTYPE', 'TZ', 'TERM']) if (process.env[k]) env[k] = process.env[k]!;
  for (const [k, v] of Object.entries(process.env)) if (v && ownerEnv(k)) env[k] = v;
  // What the SDK itself sets for the process it starts (entrypoint, client app, the scheduled-run flag, …), minus
  // anything that names a credential or a path outside the box.
  for (const [k, v] of Object.entries(sdkEnv)) {
    if (v === undefined || /TOKEN|KEY|SECRET|PASSWORD|CREDENTIAL|_PROXY$|^HOME$|^PATH$|^PWD$|^TMPDIR$|^CLAUDE_CONFIG_DIR$/i.test(k)) continue;
    if (k in process.env && process.env[k] === v) continue;
    env[k] = v;
  }
  Object.assign(env, {
    PATH: `${d.bin}:${boxPath()}`,
    HOME: d.home,
    TMPDIR: d.tmp,
    CLAUDE_CODE_TMPDIR: d.tmp,
    CLAUDE_CONFIG_DIR: d.claude,
    CLAUDE_CODE_DISABLE_AUTO_MEMORY: '1',
    // Claude Code's own telemetry, error reports and update checks go straight to their services, not through the
    // relay: a box's only traffic out is the model (the relay) and what its web power reaches (#618 live egress).
    CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: '1',
    ANTHROPIC_BASE_URL: relay,
    [credential]: key,
    ALMIGHTY_URL: relay,
    ALMIGHTY_TOKEN: key,
  });
  return env;
}

/** The search path inside: the system's, the host user's own tool folders, and Node's. */
export function boxPath(home = os.homedir()): string {
  const dirs = [path.join(home, '.local', 'bin'), path.dirname(process.execPath), '/usr/local/sbin', '/usr/local/bin',
    '/usr/sbin', '/usr/bin', '/sbin', '/bin'];
  return [...new Set(dirs)].join(':');
}

/** Folders a box reads although `/` is closed (box-spec.ts `CLOSED_ROOT`): the program roots, the host's packages,
 * Node, the plugin, `~/.local` (user-local bubblewrap, socat, ripgrep and other tools) and the owner's
 * `[workspace] read_only`. */
export function boxReadOnly(cfg: Config): string[] {
  return readOnlyDirs([...programRoots(), ...PACKAGES, path.dirname(path.dirname(process.execPath)), cfg.plugin_dir,
    commandsDir(cfg.state_dir),
    '~/.local/bin', '~/.local/lib', '~/.local/share/uv', ...cfg.workspace.read_only]);
}

/** What no box may read beside the host user's home and `state_dir` (box-spec.ts): `/` (a box reads only what it is
 * given; `boxReadOnly` re-opens the program roots), the files a box must never read (the host agent's token, the host config, `~/.claude/.credentials.json`; the probe's canary tries each), the
 * server the host serves (the folder holding `config/almighty/token`, where the token file normally lives) and the
 * owner's `[workspace] deny_read`. The probe and every mind's box use this same list. */
export function boxDenyRead(cfg: Config, secrets: string[]): string[] {
  const out = [CLOSED_ROOT, ...cfg.workspace.deny_read, ...secrets];
  // systemd's credentials folder (LoadCredential=), where the shipped unit puts the token.
  if (process.env.CREDENTIALS_DIRECTORY) out.push(process.env.CREDENTIALS_DIRECTORY);
  if (cfg.token_file) {
    const t = path.resolve(cfg.token_file);
    const parts = t.split(path.sep);
    const n = parts.length;
    if (n >= 4 && parts[n - 2] === 'almighty' && parts[n - 3] === 'config') out.push(parts.slice(0, n - 3).join(path.sep) || path.sep);
    else out.push(t);
  }
  return [...new Set(out)];
}

export interface BoxStart {
  cfg: Config;
  /** `boxDenyRead`: the same list the probe checked. */
  denyRead: string[];
  /** The mind's folders, made by its start. */
  dirs: MindDirs;
  relayPort: number;
  /** The relay's key (`Relay.key`), and the name the box gets it under. */
  relayKey: string;
  credential: ModelAuth['mode'];
  web: WebPolicy;
  /** Each destination the box asked for (allowed or not). */
  onEgress: (e: Egress) => void;
}

/** A `spawnClaudeCodeProcess` that runs Claude Code inside the mind's box. */
export function boxSpawner(b: BoxStart): (o: SpawnOptions) => SpawnedProcess {
  return (o: SpawnOptions) => {
    const d = b.dirs;
    const spec: BoxSpec = buildSpec({
      dirs: d, stateDir: b.cfg.state_dir, relayPort: b.relayPort, web: b.web, command: o.command, args: o.args,
      env: boxEnv(d, b.relayPort, b.relayKey, b.credential, o.env), denyRead: b.denyRead, readOnly: boxReadOnly(b.cfg),
    });
    // A name of its own: a mind's copies start boxes beside its own. The runner removes the file once it has read it.
    const file = path.join(d.root, `box.${randomUUID()}.json`);
    fs.writeFileSync(file, JSON.stringify(spec), { mode: 0o600 });
    return startRunner(file, spec.cwd, b.onEgress, o.signal);
  };
}

/** Starts the runner in its own process group; `kill` ends the whole group (the box's every process). */
export function startRunner(specFile: string, cwd: string, onEgress: (e: Egress) => void, signal?: AbortSignal): SpawnedProcess {
  const sockets = socketDir();
  const child: ChildProcess = spawn(process.execPath, [RUNNER, specFile, sockets], {
    cwd, detached: true, stdio: ['pipe', 'pipe', 'pipe', 'pipe'],
    // The runner keeps the host's environment: the runtime's proxy forwards through the host's own proxy, if any. Its
    // search path is the one the probe looks in: a service's own lacks the host user's tool folders.
    env: { ...process.env, PATH: boxPath() },
  });
  const killGroup = (sig: NodeJS.Signals = 'SIGTERM') => {
    if (child.pid === undefined) return false;
    try {
      process.kill(-child.pid, sig);
      return true;
    } catch {
      return false;
    }
  };
  (child as unknown as { kill: typeof killGroup }).kill = killGroup;
  signal?.addEventListener('abort', () => {
    killGroup('SIGTERM');
    setTimeout(() => killGroup('SIGKILL'), 3000).unref();
  }, { once: true });
  child.once('exit', () => {
    killGroup('SIGKILL');
    // The runner removes it too, for a host that is gone by then; one ended by SIGKILL cannot.
    fs.rmSync(sockets, { recursive: true, force: true });
  });
  const audit = child.stdio[3] as NodeJS.ReadableStream | null;
  let buf = '';
  audit?.on('data', (c: Buffer) => {
    buf += c.toString('utf8');
    let i;
    while ((i = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, i);
      buf = buf.slice(i + 1);
      try {
        const e = JSON.parse(line);
        if (typeof e.host === 'string') onEgress({ host: e.host.slice(0, 255), port: typeof e.port === 'number' ? e.port : null, allowed: e.allowed === true });
      } catch { /* not a line of ours */ }
    }
  });
  return child as unknown as SpawnedProcess;
}

// ---- the probe ------------------------------------------------------------------------------------------------------

export interface ProbeStep {
  ok: boolean;
  what: string;
  /** How to fix it, on failure. */
  fix?: string;
}

export interface Probe {
  ok: boolean;
  steps: ProbeStep[];
  /** The first failed step and its fix, for `host.limit workspace` and the minds' instruction. */
  reason?: string;
}

function which(cmd: string): string | undefined {
  for (const dir of boxPath().split(':')) {
    const p = path.join(dir, cmd);
    try {
      fs.accessSync(p, fs.constants.X_OK);
      return p;
    } catch { /* next */ }
  }
  return undefined;
}

const INSTALL = 'install it (Debian, Ubuntu: sudo apt install bubblewrap socat ripgrep; without root: "Boxes" on the page Install the GM host)';

/** Whether a box can be built here : unprivileged user namespaces, bubblewrap, socat, ripgrep, then a
 * canary box that must not read `secretFiles`, must not reach an unlisted loopback port, and must reach its relay. */
export async function probe(cfg: Config, secretFiles: string[]): Promise<Probe> {
  const steps: ProbeStep[] = [];
  const step = (ok: boolean, what: string, fix?: string) => { steps.push({ ok, what, fix: ok ? undefined : fix }); return ok; };
  const done = (): Probe => {
    const bad = steps.find(s => !s.ok);
    return { ok: !bad, steps, reason: bad ? `${bad.what}: ${bad.fix}` : undefined };
  };
  if (process.platform !== 'linux') {
    step(false, `boxes need Linux (this is ${process.platform})`, 'run the host on a Linux machine');
    return done();
  }
  if (process.getuid?.() === 0) {
    step(false, 'the host runs as root', 'run the host as an ordinary user (Claude Code refuses bypass mode as root)');
    return done();
  }
  for (const [bin, pkg] of [['bwrap', 'bubblewrap'], ['socat', 'socat'], ['rg', 'ripgrep']] as const) {
    const p = which(bin);
    step(!!p, p ? `${pkg}: ${p}` : `${pkg} (${bin}) not found`, INSTALL);
  }
  if (!steps.every(s => s.ok)) return done();
  // Asked of bubblewrap itself, not `unshare`: Ubuntu's AppArmor allows user namespaces per program, and the profile
  // Claude Code's docs give is bubblewrap's alone.
  try {
    execFileSync('bwrap', ['--unshare-user', '--ro-bind', '/', '/', 'true'], { stdio: 'pipe', timeout: 5000, env: { ...process.env, PATH: boxPath() } });
    step(true, 'unprivileged user namespaces');
  } catch {
    step(false, 'unprivileged user namespaces (bubblewrap may not make one)',
      'the admin allows them (Ubuntu 23.10 and later: an AppArmor profile for bwrap, "Boxes" on the page Install the GM host; elsewhere kernel.unprivileged_userns_clone=1), or run the host on another machine');
    return done();
  }
  // The canary: a real box with a stub relay, through the same runner and spec builder the minds use.
  let dir: string | undefined;
  const stub = http.createServer((_q, r) => r.end('relay-ok'));
  const closed = net.createServer();
  try {
    dir = fs.mkdtempSync(path.join(hostTmp(), 'almighty-box-probe-'));
    await new Promise<void>(r => stub.listen(0, '127.0.0.1', () => r()));
    await new Promise<void>(r => closed.listen(0, '127.0.0.1', () => r()));
    const relayPort = (stub.address() as net.AddressInfo).port;
    const otherPort = (closed.address() as net.AddressInfo).port;
    const d = prepareDirs(mindDirs(dir, 'probe'));
    const denyRead = boxDenyRead(cfg, secretFiles);
    const readOnly = boxReadOnly(cfg);
    // A folder outside what a box is given, and one entry the host sees in it: the canary must not see that entry.
    const closedDir = closedCanary([d.work, d.home, d.claude, d.tmp, ...readOnly]);
    const script = [
      "const fs=require('fs'),http=require('http'),net=require('net');",
      `const secrets=${JSON.stringify(secretFiles)};`,
      // A denied file reads as /dev/null inside (empty): only content counts as read.
      'const out={read:secrets.filter(f=>{try{return fs.readFileSync(f).length>0}catch{return false}})};',
      `const closedDir=${JSON.stringify(closedDir ?? null)};`,
      'out.closed=closedDir!==null&&fs.existsSync(require("path").join(closedDir.dir,closedDir.entry));',
      // The machine's /tmp, told by its device and inode, and the runtime's folder in it.
      'out.tmp=(()=>{try{const s=fs.statSync("/tmp");return [s.dev,s.ino]}catch{return []}})();',
      `out.shared=fs.existsSync(${JSON.stringify(RUNTIME_SHARED_TMP)});`,
      `out.tmpdir=(()=>{try{fs.writeFileSync(require("path").join(process.env.TMPDIR,"t"),"x");return process.env.TMPDIR===${JSON.stringify(d.tmp)}}catch{return false}})();`,
      "const p=new URL(process.env.HTTP_PROXY||process.env.http_proxy);",
      "const auth='Basic '+Buffer.from(decodeURIComponent(p.username)+':'+decodeURIComponent(p.password)).toString('base64');",
      'const get=port=>new Promise(r=>{const q=http.request({host:p.hostname,port:p.port,path:`http://127.0.0.1:${port}/`,headers:{"proxy-authorization":auth}},s=>{let b="";s.on("data",c=>b+=c);s.on("end",()=>r(s.statusCode+" "+b))});q.on("error",e=>r("error "+e.code));q.setTimeout(4000,()=>{q.destroy();r("timeout")});q.end()});',
      `const direct=()=>new Promise(r=>{const s=net.connect(${otherPort},'127.0.0.1');s.on('connect',()=>{s.destroy();r(true)});s.on('error',()=>r(false))});`,
      `(async()=>{out.relay=await get(${relayPort});out.other=await get(${otherPort});out.direct=await direct();`,
      'out.write=(()=>{try{fs.writeFileSync(process.cwd()+"/w","x");return true}catch{return false}})();',
      'process.stdout.write(JSON.stringify(out))})()',
    ].join('');
    const spec = buildSpec({
      dirs: d, stateDir: dir, relayPort, web: { open: false, domains: [] }, command: process.execPath, args: ['-e', script],
      // The very list a mind's box gets: the canary proves the real boundary, not one made for the test.
      env: { PATH: boxPath(), HOME: d.home, TMPDIR: d.tmp }, denyRead, readOnly,
    });
    const file = path.join(d.root, 'box.json');
    fs.writeFileSync(file, JSON.stringify(spec), { mode: 0o600 });
    const child = startRunner(file, spec.cwd, () => {}) as unknown as ChildProcess;
    let out = '', err = '';
    child.stdout?.on('data', c => (out += c));
    child.stderr?.on('data', c => (err += c));
    const code = await new Promise<number | null>(r => {
      const t = setTimeout(() => { (child as unknown as { kill: () => void }).kill(); r(null); }, 30_000);
      child.once('exit', c => { clearTimeout(t); r(c); });
    });
    let res: { read?: string[]; closed?: boolean; tmp?: number[]; shared?: boolean; tmpdir?: boolean; relay?: string; other?: string; direct?: boolean; write?: boolean } = {};
    try { res = JSON.parse(out); } catch { /* below */ }
    const tail = err.trim().split('\n').slice(-3).join(' | ').slice(0, 400);
    // Ubuntu 24.04 and later strip capabilities from unprivileged user namespaces (AppArmor), which bubblewrap and the
    // runtime's seccomp helper need: that is the admin's to lift.
    const apparmor = /setgroups|capability-restricted|Operation not permitted/.test(err)
      ? ' (under systemd: a unit with ProtectKernelTunables, ProtectKernelLogs or ProtectHostname stops boxes; Ubuntu 24.04+: if the bwrap-userns-restrict AppArmor profile is there, the admin turns it off, see "Boxes" on the page Install the GM host; or run the host on another machine)' : '';
    if (!step(code === 0 && !!res.relay, 'a canary box starts',
      `the box did not start (${code === null ? 'timed out' : `exit ${code}`}): ${tail}${apparmor}; a box reads only the program roots of / and`
      + ' its own folders: a folder its programs need elsewhere goes in [workspace] read_only')) return done();
    step(res.read?.length === 0, 'the box cannot read host secrets',
      `it read ${res.read?.join(', ')}: list their folder in [workspace] deny_read`);
    step(res.closed === false, closedDir ? `the box cannot see into ${closedDir.dir}, a folder it was not given` : 'the box reads only what it is given',
      `it saw ${closedDir ? path.join(closedDir.dir, closedDir.entry) : '?'}: the runtime did not close / (update @anthropic-ai/sandbox-runtime)`);
    const host = fs.statSync('/tmp');
    const opened = readOnlyDirs(cfg.workspace.read_only).some(p => under('/tmp', p));
    step(!!res.tmp && (opened || res.tmp[0] !== host.dev || res.tmp[1] !== host.ino),
      opened ? 'the box reads the machine\'s /tmp: [workspace] read_only opens it' : 'the box cannot see into the machine\'s /tmp',
      'it saw the machine\'s /tmp: the runtime did not close it (update @anthropic-ai/sandbox-runtime)');
    step(res.shared === false, `the box cannot see ${RUNTIME_SHARED_TMP}, the sandbox runtime's temp folder`,
      'the runtime did not close it (update @anthropic-ai/sandbox-runtime)');
    step(res.tmpdir === true, 'the box has a temp folder of its own', 'TMPDIR inside the box is not the mind\'s own writable folder');
    step(!res.direct && !String(res.other).startsWith('200'), 'the box cannot reach other local ports',
      `an unlisted loopback port answered (${res.other}): the network namespace is not isolated`);
    step(String(res.relay).startsWith('200 relay-ok'), 'the box reaches its relay', `the relay did not answer (${res.relay})`);
    step(res.write === true, 'the box writes its workspace', 'the workspace is not writable inside the box');
    return done();
  } catch (e) {
    step(false, 'a canary box starts', String((e as Error).message ?? e).slice(0, 300));
    return done();
  } finally {
    stub.close();
    closed.close();
    if (dir) fs.rmSync(dir, { recursive: true, force: true });
  }
}

// ---- resources ------------------------------------------------------------------------------------------------------

export interface Proc {
  pid: number;
  comm: string;
  rssKb: number;
  runner?: boolean;
  /** The box's machinery or Claude Code itself, told by the binary it runs (`/proc/<pid>/exe`, which a process cannot
   * rename the way it can its `comm`) from outside the mind's folder. */
  machinery?: boolean;
  /** Inside the box: a mount namespace other than the host's (the runner and the runtime's bridges run outside). */
  inside?: boolean;
}

/** The processes of a mind (`boxProcesses`) box by box: a mind's copies run in boxes of their own. */
export function boxes(procs: Proc[]): Proc[][] {
  const out: Proc[][] = [];
  for (const p of procs) if (p.runner) out.push([p]); else out.at(-1)?.push(p);
  return out;
}

/** The box's machinery and Claude Code itself: never chosen when memory runs over. */
const MACHINERY = new Set(['claude', 'bwrap', 'socat', 'apply-seccomp']);
/** Shells and Node, chosen only when no other work process is left to blame. */
const LAST = new Set(['node', 'bash', 'sh', 'env']);

/** Every process of the mind whose folder is `root`: its runners (those started with a `root/box….json`) and all its
 * descendants (a box's processes stay below bubblewrap whatever folder they move to), with their resident memory. */
export function boxProcesses(root: string, proc = '/proc'): Proc[] {
  let base: string;
  try { base = fs.realpathSync(root); } catch { return []; }
  let entries: string[] = [];
  try { entries = fs.readdirSync(proc).filter(e => /^\d+$/.test(e)); } catch { return []; }
  const children = new Map<number, number[]>();
  const runners: number[] = [];
  for (const e of entries) {
    try {
      const stat = fs.readFileSync(path.join(proc, e, 'stat'), 'utf8');
      const ppid = Number(stat.slice(stat.lastIndexOf(')') + 2).split(' ')[1]);
      children.set(ppid, [...(children.get(ppid) ?? []), Number(e)]);
      const cmd = fs.readFileSync(path.join(proc, e, 'cmdline'), 'utf8').split('\0');
      if (cmd.includes(RUNNER) && cmd.some(a => path.dirname(a) === base && /^box\..*json$/.test(path.basename(a)))) runners.push(Number(e));
    } catch { /* gone */ }
  }
  const out: Proc[] = [];
  const seen = new Set<number>();
  let hostNs = '';
  try { hostNs = fs.readlinkSync('/proc/self/ns/mnt'); } catch { /* no /proc: nothing is known inside */ }
  const visit = (pid: number, runner: boolean) => {
    if (seen.has(pid)) return;
    seen.add(pid);
    try {
      const status = fs.readFileSync(path.join(proc, String(pid), 'status'), 'utf8');
      const rss = /VmRSS:\s+(\d+)/.exec(status);
      const comm = fs.readFileSync(path.join(proc, String(pid), 'comm'), 'utf8').trim();
      let exe = '';
      try { exe = fs.readlinkSync(path.join(proc, String(pid), 'exe')); } catch { /* a kernel thread or gone */ }
      const machinery = MACHINERY.has(path.basename(exe)) && !exe.startsWith(base + path.sep);
      let ns = '';
      try { ns = fs.readlinkSync(path.join(proc, String(pid), 'ns', 'mnt')); } catch { /* gone */ }
      const inside = !!hostNs && !!ns && ns !== hostNs;
      out.push({ pid, comm, rssKb: rss ? Number(rss[1]) : 0, runner: runner || undefined, machinery: machinery || undefined,
        inside: inside || undefined });
    } catch { return; }
    for (const c of children.get(pid) ?? []) visit(c, false);
  };
  for (const r of runners) visit(r, true);
  return out;
}

/** Over the memory cap: the largest process that is the mind's work (not Claude Code, not the box), or undefined. */
export function overMemory(procs: Proc[], capMb: number): Proc | undefined {
  const total = procs.reduce((s, p) => s + p.rssKb, 0);
  if (capMb <= 0 || total <= capMb * 1024) return undefined;
  const work = procs.filter(p => !p.runner && !p.machinery).sort((a, b) => b.rssKb - a.rssKb);
  return work.find(p => !LAST.has(p.comm)) ?? work[0];
}

/**
 * Bytes a box holds in memory outside its processes: what lies in its own tmpfs mounts (`/tmp`, `/dev/shm`, every closed
 * folder), seen through `pid`, a process inside. A mount the box shares with the machine (the same device at the same
 * path, as with a `[workspace] read_only` folder on a tmpfs) is not the box's memory.
 */
export function boxMemoryFiles(pid: number): number {
  let mounts: string[] = [];
  try {
    // proc_pid_mountinfo(5): the mount point is the fifth field (blanks as octal), the type the first after " - ".
    mounts = fs.readFileSync(`/proc/${pid}/mountinfo`, 'utf8').split('\n').filter(l => l.split(' - ')[1]?.startsWith('tmpfs '))
      .map(l => l.split(' ')[4].replace(/\\([0-7]{3})/g, (_, o: string) => String.fromCharCode(parseInt(o, 8))));
  } catch { /* gone */ }
  const dev = (p: string) => fs.statSync(p, { throwIfNoEntry: false })?.dev;
  const seen = new Set<number>();
  let total = 0;
  // Shortest first: a mount point hidden by a mount above it is a folder of that one, counted with it.
  for (const m of mounts.sort((a, b) => a.length - b.length)) {
    try {
      const inside = path.join(`/proc/${pid}/root`, m);
      const d = dev(inside);
      if (d === undefined || seen.has(d) || d === dev(m)) continue;
      seen.add(d);
      total += diskBytes(inside);
    } catch { /* not readable, or gone */ }
  }
  return total;
}

/** Bytes `dir` takes on its own filesystem (allocated blocks, so a sparse file counts what it holds; no links followed,
 * nothing mounted beneath it counted). */
export function diskBytes(dir: string): number {
  let total = 0;
  let dev: number | undefined;
  const walk = (p: string) => {
    let st: fs.Stats;
    try { st = fs.lstatSync(p); } catch { return; }
    dev ??= st.dev;
    if (st.dev !== dev) return;
    total += st.blocks * 512;
    if (st.isDirectory()) {
      let names: string[] = [];
      try { names = fs.readdirSync(p); } catch { return; }
      for (const n of names) walk(path.join(p, n));
    }
  };
  walk(dir);
  return total;
}
