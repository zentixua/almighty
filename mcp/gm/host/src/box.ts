// Boxes: whether this machine can build one (the probe, `--check`), and how a mind's Claude Code is started inside
// its own (the Agent SDK's `spawnClaudeCodeProcess` seam, which the SDK documents "to run Claude Code in VMs,
// containers, or remote environments"). The runner (box-run.ts) applies the spec; this file decides it and keeps the
// process tree in one process group, so ending the mind ends everything in its box (U3: killing the runner alone
// leaves bubblewrap's tree running).
import { execFileSync, spawn, type ChildProcess } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import type { SpawnOptions, SpawnedProcess } from '@anthropic-ai/claude-agent-sdk';
import { buildSpec, mindDirs, readOnlyDirs, type BoxSpec, type MindDirs, type WebPolicy } from './box-spec.js';
import type { Config } from './config.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
/** dist/src/box-run.js beside this file. */
export const RUNNER = path.join(HERE, 'box-run.js');
/** The host's installed packages (the runtime's seccomp helper and the Claude Code binary live there). */
const PACKAGES = path.resolve(HERE, '..', '..', 'node_modules');

/** One destination a box asked for (the runner's fd 3). */
export interface Egress {
  host: string;
  port: number | null;
  allowed: boolean;
}

/** Makes a mind's folders (the runtime needs write grants to exist before launch) and returns them. */
export function prepareDirs(stateDir: string, mind: string): MindDirs {
  const d = mindDirs(stateDir, mind);
  for (const p of [d.root, d.work, d.home, d.claude, d.tmp]) fs.mkdirSync(p, { recursive: true, mode: 0o700 });
  return d;
}

/** The environment a boxed Claude Code gets: nothing of the host's but locale, time zone and a search path; dummy
 * credentials (the relay replaces them); its own config, home and temp folders. */
export function boxEnv(cfg: Config, d: MindDirs, relayPort: number, sdkEnv: Record<string, string | undefined>): Record<string, string> {
  const relay = `http://127.0.0.1:${relayPort}`;
  const env: Record<string, string> = {};
  for (const k of ['LANG', 'LC_ALL', 'LC_CTYPE', 'TZ', 'TERM']) if (process.env[k]) env[k] = process.env[k]!;
  // What the SDK itself sets for the process it starts (entrypoint, client app, the scheduled-run flag, …), minus
  // anything that names a credential or a path outside the box.
  for (const [k, v] of Object.entries(sdkEnv)) {
    if (v === undefined || /TOKEN|KEY|SECRET|PASSWORD|CREDENTIAL|_PROXY$|^HOME$|^PATH$|^PWD$|^TMPDIR$|^CLAUDE_CONFIG_DIR$/i.test(k)) continue;
    if (k in process.env && process.env[k] === v) continue;
    env[k] = v;
  }
  Object.assign(env, {
    PATH: boxPath(),
    HOME: d.home,
    TMPDIR: d.tmp,
    CLAUDE_CODE_TMPDIR: d.tmp,
    CLAUDE_CONFIG_DIR: d.claude,
    CLAUDE_CODE_DISABLE_AUTO_MEMORY: '1',
    ANTHROPIC_BASE_URL: relay,
    ANTHROPIC_API_KEY: 'relay',
    ALMIGHTY_URL: relay,
    ALMIGHTY_TOKEN: 'relay',
  });
  void cfg;
  return env;
}

/** The search path inside: the system's, the host user's own tool folders, and Node's. */
export function boxPath(home = os.homedir()): string {
  const dirs = [path.join(home, '.local', 'bin'), path.dirname(process.execPath), '/usr/local/sbin', '/usr/local/bin',
    '/usr/sbin', '/usr/bin', '/sbin', '/bin'];
  return [...new Set(dirs)].join(':');
}

/** Folders a box reads under the denied home: the host's packages, Node, the plugin, `~/.local` (user-local
 * bubblewrap, socat, ripgrep and other tools) and the owner's `[workspace] read_only`. */
export function boxReadOnly(cfg: Config): string[] {
  return readOnlyDirs([PACKAGES, path.dirname(path.dirname(process.execPath)), cfg.plugin_dir, '~/.local/bin',
    '~/.local/lib', '~/.local/share/uv', ...cfg.workspace.read_only]);
}

export interface BoxStart {
  cfg: Config;
  mind: string;
  relayPort: number;
  web: WebPolicy;
  /** Each destination the box asked for (allowed or not). */
  onEgress: (e: Egress) => void;
}

/** A `spawnClaudeCodeProcess` that runs Claude Code inside the mind's box. */
export function boxSpawner(b: BoxStart): (o: SpawnOptions) => SpawnedProcess {
  return (o: SpawnOptions) => {
    const d = prepareDirs(b.cfg.state_dir, b.mind);
    const spec: BoxSpec = buildSpec({
      dirs: d, stateDir: b.cfg.state_dir, relayPort: b.relayPort, web: b.web, command: o.command, args: o.args,
      env: boxEnv(b.cfg, d, b.relayPort, o.env), denyRead: b.cfg.workspace.deny_read, readOnly: boxReadOnly(b.cfg),
    });
    const file = path.join(d.root, 'box.json');
    fs.writeFileSync(file, JSON.stringify(spec), { mode: 0o600 });
    return startRunner(file, spec.cwd, b.onEgress, o.signal);
  };
}

/** Starts the runner in its own process group; `kill` ends the whole group (the box's every process). */
export function startRunner(specFile: string, cwd: string, onEgress: (e: Egress) => void, signal?: AbortSignal): SpawnedProcess {
  const child: ChildProcess = spawn(process.execPath, [RUNNER, specFile], {
    cwd, detached: true, stdio: ['pipe', 'pipe', 'pipe', 'pipe'],
    // The runner keeps the host's environment: the runtime's proxy forwards through the host's own proxy, if any.
    env: process.env,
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
  child.once('exit', () => killGroup('SIGKILL'));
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

const LOCAL = 'install it for this user without root (README.md, "The box: prerequisites") or ask the admin';

/** Whether a box can be built here (FINAL §5): unprivileged user namespaces, bubblewrap, socat, ripgrep, then a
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
  let userns = true;
  try {
    execFileSync('unshare', ['-Ur', 'true'], { stdio: 'pipe', timeout: 5000 });
  } catch (e) {
    userns = false;
    step(false, 'unprivileged user namespaces (`unshare -Ur true` failed)',
      'the admin enables them (Ubuntu ≥ 23.10: an AppArmor profile for bwrap; or kernel.unprivileged_userns_clone=1), or run the host on another machine');
  }
  if (userns) step(true, 'unprivileged user namespaces');
  for (const [bin, pkg] of [['bwrap', 'bubblewrap'], ['socat', 'socat'], ['rg', 'ripgrep']] as const) {
    const p = which(bin);
    step(!!p, p ? `${pkg}: ${p}` : `${pkg} (${bin}) not found`, LOCAL);
  }
  if (!steps.every(s => s.ok)) return done();
  // The canary: a real box with a stub relay, through the same runner and spec builder the minds use.
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'almighty-box-probe-'));
  const stub = http.createServer((_q, r) => r.end('relay-ok'));
  const closed = net.createServer();
  try {
    await new Promise<void>(r => stub.listen(0, '127.0.0.1', () => r()));
    await new Promise<void>(r => closed.listen(0, '127.0.0.1', () => r()));
    const relayPort = (stub.address() as net.AddressInfo).port;
    const otherPort = (closed.address() as net.AddressInfo).port;
    const d = prepareDirs(dir, 'probe');
    const script = [
      "const fs=require('fs'),http=require('http'),net=require('net');",
      `const secrets=${JSON.stringify(secretFiles)};`,
      'const out={read:secrets.filter(f=>{try{fs.readFileSync(f);return true}catch{return false}})};',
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
      env: { PATH: boxPath(), HOME: d.home, TMPDIR: d.tmp }, denyRead: [...cfg.workspace.deny_read, ...secretFiles],
      readOnly: boxReadOnly(cfg),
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
    let res: { read?: string[]; relay?: string; other?: string; direct?: boolean; write?: boolean } = {};
    try { res = JSON.parse(out); } catch { /* below */ }
    if (!step(code === 0 && !!res.relay, 'a canary box starts',
      `the box did not start (${code === null ? 'timed out' : `exit ${code}`}): ${err.trim().split('\n').slice(-3).join(' | ').slice(0, 400)}`)) return done();
    step(res.read?.length === 0, 'the box cannot read host secrets',
      `it read ${res.read?.join(', ')}: list their folder in [workspace] deny_read`);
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
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

// ---- resources ------------------------------------------------------------------------------------------------------

interface Proc { pid: number; comm: string; rssKb: number; runner?: boolean }

/** Processes whose working directory is under `root` (a box's every process: bubblewrap binds the workspace at the
 * same path, U6), with their resident memory. */
export function boxProcesses(root: string, proc = '/proc'): Proc[] {
  let base: string;
  try { base = fs.realpathSync(root) + path.sep; } catch { return []; }
  const out: Proc[] = [];
  let entries: string[] = [];
  try { entries = fs.readdirSync(proc); } catch { return []; }
  for (const e of entries) {
    if (!/^\d+$/.test(e)) continue;
    try {
      const cwd = fs.readlinkSync(path.join(proc, e, 'cwd')).replace(/ \(deleted\)$/, '') + path.sep;
      if (!cwd.startsWith(base)) continue;
      const status = fs.readFileSync(path.join(proc, e, 'status'), 'utf8');
      const rss = /VmRSS:\s+(\d+)/.exec(status);
      const comm = fs.readFileSync(path.join(proc, e, 'comm'), 'utf8').trim();
      const cmd = fs.readFileSync(path.join(proc, e, 'cmdline'), 'utf8');
      out.push({ pid: Number(e), comm, rssKb: rss ? Number(rss[1]) : 0, runner: cmd.includes(RUNNER) || undefined });
    } catch { /* gone */ }
  }
  return out;
}

/** The box's own machinery and Claude Code itself: never chosen when memory runs over. */
const MACHINERY = new Set(['claude', 'bwrap', 'socat', 'apply-seccomp']);
/** Shells and Node, chosen only when no other work process is left to blame. */
const LAST = new Set(['node', 'bash', 'sh', 'env']);

/** Over the memory cap: the largest process that is the mind's work (not Claude Code, not the box), or undefined. */
export function overMemory(procs: Proc[], capMb: number): Proc | undefined {
  const total = procs.reduce((s, p) => s + p.rssKb, 0);
  if (capMb <= 0 || total <= capMb * 1024) return undefined;
  const work = procs.filter(p => !p.runner && !MACHINERY.has(p.comm)).sort((a, b) => b.rssKb - a.rssKb);
  return work.find(p => !LAST.has(p.comm)) ?? work[0];
}

/** Bytes under `dir` (no links followed). */
export function diskBytes(dir: string): number {
  let total = 0;
  const walk = (p: string) => {
    let st: fs.Stats;
    try { st = fs.lstatSync(p); } catch { return; }
    total += st.size;
    if (st.isDirectory()) {
      let names: string[] = [];
      try { names = fs.readdirSync(p); } catch { return; }
      for (const n of names) walk(path.join(p, n));
    }
  };
  walk(dir);
  return total;
}
