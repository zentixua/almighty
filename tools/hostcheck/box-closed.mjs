// The work of box-closed.sh (read its header): one throwaway mind's box, built by the host's own code, looks at folders
// it was not given. Usage: node box-closed.mjs <host-dir> <temp-dir> <config-file|""> <target>...
// Prints PASS/FAIL/INFO lines; exit 1 on any FAIL. Writes only under <temp-dir>.
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const [hostDir, tmp, configFile, ...targets] = process.argv.slice(2);
let failed = false;
const pass = s => console.log(`PASS ${s}`);
const fail = s => { failed = true; console.log(`FAIL ${s}`); };
const info = s => console.log(`INFO ${s}`);
const under = (p, dir) => p === dir || p.startsWith(dir.endsWith('/') ? dir : dir + '/');

const dist = path.join(hostDir, 'dist', 'src');
const load = f => import(pathToFileURL(path.join(dist, f)).href);
const { loadConfig, defaults } = await load('config.js');
const box = await load('box.js');
const spec = await load('box-spec.js');

// The host's settings as the host reads them; a config this user cannot read leaves the defaults (said below).
let cfg;
if (configFile && fs.existsSync(configFile)) {
  try {
    cfg = loadConfig(configFile);
    info(`config: ${configFile}`);
  } catch (e) {
    info(`config ${configFile} not readable by ${os.userInfo().username} (${String(e.message ?? e).slice(0, 120)}): the host's defaults`);
  }
}
cfg ??= defaults();
const realState = cfg.state_dir;
// The throwaway mind lives in the temp folder; the host's real state_dir is one of the folders the box must not see.
cfg.state_dir = path.join(tmp, 'state');
const mind = `hostcheck-${process.pid}`;
const dirs = box.prepareDirs(cfg.state_dir, mind);

// The same secret list the host gives its probe (main.ts), the same deny and read-only lists a mind's box gets.
const secrets = [cfg.token_file, configFile, path.join(realState, 'host-state.json'),
  path.join(os.homedir(), '.claude', '.credentials.json')].filter(f => !!f && fs.existsSync(f));
const denyRead = box.boxDenyRead(cfg, secrets);
const readOnly = box.boxReadOnly(cfg);
const given = [dirs.work, dirs.home, dirs.claude, dirs.tmp, ...readOnly].map(p => { try { return fs.realpathSync(p); } catch { return p; } });
const isGiven = p => given.some(g => under(p, g));
const leadsToGiven = p => given.some(g => under(g, p));
info(`box denies: ${denyRead.join(', ')}`);
info(`box re-opens read-only: ${readOnly.join(', ')}`);

// What this user sees outside: each target's entries (three levels, at most 2000) and a few readable files not given to the box.
const all = [...new Set([...targets, realState])].filter(t => fs.existsSync(t));
for (const t of [...targets, realState]) if (!fs.existsSync(t)) info(`${t}: not on this machine (or not visible to this user)`);
const seen = {}, files = {};
for (const t of all) {
  seen[t] = [];
  files[t] = [];
  const walk = (d, depth) => {
    let names = [];
    try { names = fs.readdirSync(d); } catch { return; }
    for (const n of names.sort()) {
      if (seen[t].length >= 2000) return;
      const p = path.join(d, n);
      seen[t].push(p);
      let st;
      try { st = fs.lstatSync(p); } catch { continue; }
      if (st.isFile() && st.size > 0 && files[t].length < 3 && !isGiven(p)) {
        try { fs.closeSync(fs.openSync(p, 'r')); files[t].push(p); } catch { /* not readable here either */ }
      }
      if (st.isDirectory() && depth < 3) walk(p, depth + 1);
    }
  };
  walk(t, 1);
  if (!seen[t].length) info(`${t}: this user sees nothing in it outside the box either (nothing to compare)`);
}

// Claude Code as the host starts it (the SDK's own binary in the host's packages).
const claude = ['claude-agent-sdk-linux-x64', 'claude-agent-sdk-linux-x64-musl', 'claude-agent-sdk-linux-arm64', 'claude-agent-sdk-linux-arm64-musl']
  .map(p => path.join(hostDir, 'node_modules', '@anthropic-ai', p, 'claude')).find(p => fs.existsSync(p));
if (!claude) fail(`no Claude Code binary under ${hostDir}/node_modules/@anthropic-ai (npm ci in the host folder)`);

const script = [
  "const fs=require('fs'),cp=require('child_process');",
  `const seen=${JSON.stringify(seen)},files=${JSON.stringify(files)},claude=${JSON.stringify(claude ?? null)};`,
  'const out={visible:{},read:{}};',
  'for(const t in seen){out.visible[t]=seen[t].filter(p=>{try{fs.lstatSync(p);return true}catch{return false}});',
  'out.read[t]=files[t].filter(f=>{try{return fs.readFileSync(f).length>0}catch{return false}})}',
  "if(claude){try{out.claude=cp.execFileSync(claude,['--version'],{timeout:60000,encoding:'utf8',stdio:['ignore','pipe','pipe']}).trim()}catch(e){out.claude_error=String(e.stderr||e.message).slice(0,300)}}",
  'process.stdout.write(JSON.stringify(out))',
].join('');

const stub = http.createServer((_q, r) => r.end('relay-ok'));
await new Promise(r => stub.listen(0, '127.0.0.1', r));
const relayPort = stub.address().port;
const boxSpec = spec.buildSpec({
  dirs, stateDir: cfg.state_dir, relayPort, web: { open: false, domains: [] }, command: process.execPath, args: ['-e', script],
  env: { PATH: box.boxPath(), HOME: dirs.home, TMPDIR: dirs.tmp, CLAUDE_CONFIG_DIR: dirs.claude, CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: '1' },
  denyRead, readOnly,
});
const file = path.join(dirs.root, 'box.json');
fs.writeFileSync(file, JSON.stringify(boxSpec), { mode: 0o600 });
const child = box.startRunner(file, boxSpec.cwd, () => {});
let out = '', err = '';
child.stdout?.on('data', c => (out += c));
child.stderr?.on('data', c => (err += c));
const code = await new Promise(r => {
  const t = setTimeout(() => { child.kill(); r(null); }, 120_000);
  child.once('exit', c => { clearTimeout(t); r(c); });
});
stub.close();
child.kill('SIGKILL');

let res;
try { res = JSON.parse(out); } catch { /* below */ }
if (code !== 0 || !res) {
  fail(`the box did not start (${code === null ? 'timed out' : `exit ${code}`}): ${err.trim().split('\n').slice(-3).join(' | ').slice(0, 400)}`);
  process.exit(1);
}
pass(`a box for the throwaway mind ${mind} starts with the host's code from ${hostDir}`);
if (res.claude) pass(`the mind's process runs inside: ${claude} --version: ${res.claude}`);
else if (claude) fail(`Claude Code does not run inside the box: ${res.claude_error}`);

for (const t of all) {
  if (!seen[t].length) continue;
  const shown = res.visible[t].filter(p => !isGiven(p) && !leadsToGiven(p));
  const reopened = res.visible[t].filter(p => isGiven(p) || leadsToGiven(p));
  if (shown.length) fail(`${t}: the box sees ${shown.length} of the ${seen[t].length} entries this user sees, e.g. ${shown.slice(0, 3).join(', ')}`);
  else pass(`${t}: the box sees none of the ${seen[t].length} entries this user sees${reopened.length ? ` (beside the folders it was given: ${reopened.slice(0, 3).join(', ')})` : ''}`);
  if (res.read[t].length) fail(`${t}: the box reads ${res.read[t].join(', ')}`);
  else if (files[t].length) pass(`${t}: the box reads none of ${files[t].length} files this user can read there`);
}
process.exit(failed ? 1 : 0);
