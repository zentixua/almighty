#!/usr/bin/env node
// Spike of the first run: finds the server, asks for what only the owner knows, writes the settings, starts the host.
// usage: node setup.mjs <package root> [--server <folder>] [--check]     A second run asks nothing.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline/promises';
import { spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { parseArgs } from 'node:util';

const { values, positionals: [pkg] } = parseArgs({ allowPositionals: true, options: { server: { type: 'string' }, check: { type: 'boolean' } } });
const { parse } = createRequire(path.join(fs.realpathSync(pkg), 'x.js'))('smol-toml');
const dir = path.join(os.homedir(), '.almighty-gm-host'), conf = path.join(dir, 'host.toml'), env = path.join(dir, 'host.env');
if (!fs.existsSync(conf)) {
  const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
  const lines = rl[Symbol.asyncIterator]();
  const ask = async q => { process.stdout.write(q); return ((await lines.next()).value ?? '').trim(); };
  const out = [];
  const server = path.resolve(values.server ?? '.');
  const token = path.join(server, 'config', 'almighty', 'token');
  if (fs.existsSync(token)) {
    // The same machine: the address and the token come from the server's own files; nothing is copied.
    let b = {};
    try { b = parse(fs.readFileSync(path.join(server, 'config', 'almighty-common.toml'), 'utf8')).bridge ?? {}; } catch { /* defaults */ }
    out.push(`url = "http://127.0.0.1:${b.port ?? 25650}"`, `token_file = ${JSON.stringify(token)}`);
    console.log(`Server: ${server} (bridge port ${b.port ?? 25650})`);
  } else {
    out.push(`url = ${JSON.stringify(await ask('Bridge address (https://…, or a tunnel on http://127.0.0.1:25650): '))}`);
    const own = path.join(dir, 'token');
    fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
    fs.writeFileSync(own, await ask("Token (the server's file config/almighty/token): "), { mode: 0o600 });   // hidden input in the real one
    out.push(`token_file = ${JSON.stringify(own)}`);
  }
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
  const cred = process.env.ANTHROPIC_API_KEY || process.env.CLAUDE_CODE_OAUTH_TOKEN ? '' : await ask('Anthropic API key (Enter: use this user\'s Claude Code sign-in; no boxes then): ');
  if (cred) fs.writeFileSync(env, `ANTHROPIC_API_KEY=${cred}\n`, { mode: 0o600 });
  out.push(`budget_usd_per_hour = ${Number(await ask('Most US dollars per hour for all minds [5]: ') || 5)}`);
  rl.close();
  fs.writeFileSync(conf, out.join('\n') + '\n', { mode: 0o600 });
  console.log(`Saved ${conf}`);
}
if (fs.existsSync(env)) process.loadEnvFile(env);
process.exitCode = spawnSync(process.execPath, [path.join(pkg, 'dist/src/main.js'), '--config', conf, ...(values.check ? ['--check'] : [])], { stdio: 'inherit' }).status ?? 1;
