#!/usr/bin/env node
// One mind's box: `node box-run.js <spec.json> <socket folder>` runs the command the spec names inside Anthropic's
// sandbox runtime (`@anthropic-ai/sandbox-runtime`, bubblewrap on Linux: own mount, PID and network namespace, same uid, no root),
// with this process's stdin, stdout and stderr. The host starts one per mind (box.ts, through the Agent SDK's
// `spawnClaudeCodeProcess`), so the runtime's proxy is the mind's own and every connection it decides belongs to that
// mind (a shared proxy cannot tell minds apart). Why the library and not the `srt` CLI: the CLI cannot allow
// the open web (its allow list refuses `*`), and only the library's ask callback sees each destination, which is how
// the host's egress audit learns them without parsing debug logs.
//
// Each destination the box asks for is written as one JSON line on fd 3 when the host opened it:
// {"host": "example.com", "port": 443, "allowed": true}.
import fs from 'node:fs';
import os from 'node:os';
import { spawn } from 'node:child_process';
import { SandboxManager, type SandboxRuntimeConfig } from '@anthropic-ai/sandbox-runtime';
import { allowedBy, quote, RUNTIME_SHARED_TMP, type BoxSpec } from './box-spec.js';

async function main() {
  const [, , file, sockets] = process.argv;
  if (!file || !sockets) throw new Error('usage: box-run <spec.json> <socket folder>');
  const spec = JSON.parse(fs.readFileSync(file, 'utf8')) as BoxSpec;
  fs.rmSync(file, { force: true });
  // The Minecraft server always wins the CPU: the box and everything it starts run at the lowest priority.
  try { os.setPriority(0, 19); } catch { /* not permitted: keep the inherited priority */ }
  let egress: fs.WriteStream | undefined;
  try {
    fs.fstatSync(3);
    egress = fs.createWriteStream('', { fd: 3 });
    egress.on('error', () => { egress = undefined; });
  } catch { /* fd 3 not open: no audit lines */ }
  // The runtime keeps its sockets in this process's temp folder: one of this box alone, which the box may read. The
  // command's TMPDIR is the runtime's to set, from its own variable: the mind's temp folder.
  process.env.TMPDIR = sockets;
  process.env.CLAUDE_CODE_TMPDIR = spec.env.TMPDIR;
  const config: SandboxRuntimeConfig = {
    network: {
      // The relay is the only listed destination: the box's door to the bridge and the model.
      allowedDomains: [`127.0.0.1:${spec.relay_port}`],
      deniedDomains: [],
      deniedResolvedAddresses: spec.denied_addresses,
    },
    filesystem: {
      denyRead: spec.deny_read,
      allowRead: [...spec.allow_read, sockets],
      allowWrite: spec.allow_write,
      denyWrite: [],
    },
    // The runtime's default temp folder is closed as a credential path: a box has its mind's own.
    credentials: { files: [{ path: RUNTIME_SHARED_TMP, mode: 'deny' }] },
  } as SandboxRuntimeConfig;
  await SandboxManager.initialize(config, async ({ host, port }) => {
    const allowed = allowedBy(spec.web, host);
    egress?.write(JSON.stringify({ host, port: port ?? null, allowed }) + '\n');
    return allowed;
  });
  // Inside, srt lists 127.0.0.1 in NO_PROXY, but the box's loopback is its own: the relay is reached through the
  // proxy, so the inner command starts with NO_PROXY emptied.
  const command = ['env', 'NO_PROXY=', 'no_proxy=', spec.command, ...spec.args].map(quote).join(' ');
  // On Linux the runtime passes its proxy settings with bubblewrap's --setenv; the command gets the spec's environment
  // and nothing of this process's (which keeps the host's own proxy, for the runtime's upstream).
  const { argv } = await SandboxManager.wrapWithSandboxArgv(command, undefined, undefined, undefined, spec.cwd);
  const child = spawn(argv[0], argv.slice(1), { cwd: spec.cwd, env: spec.env, stdio: 'inherit' });
  const end = async (code: number) => {
    await SandboxManager.reset().catch(() => {});
    fs.rmSync(sockets, { recursive: true, force: true });
    process.exit(code);
  };
  for (const sig of ['SIGTERM', 'SIGINT', 'SIGHUP'] as const) process.on(sig, () => { try { child.kill(sig); } catch { /* gone */ } });
  child.on('error', e => { process.stderr.write(`box-run: ${e.message}\n`); void end(1); });
  child.on('exit', (code, signal) => void end(code ?? (signal ? 128 + (os.constants.signals[signal] ?? 0) : 1)));
}

main().catch(e => {
  process.stderr.write(`box-run: ${(e as Error).message ?? e}\n`);
  process.exit(1);
});
