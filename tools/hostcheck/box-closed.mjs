// The work of box-closed.sh (read its header): one throwaway mind's box, built by the host's own code, looks at folders
// it was not given. Usage: node box-closed.mjs <host-dir> <temp-dir> <config-file|""> <target>...
// The host's environment (HOME, ALMIGHTY_HOST_STATE_DIR, ...) comes in as this process's own, as the host reads it.
// Prints PASS/FAIL/INFO lines; exit 1 on any FAIL. Writes only under <temp-dir> (the sandbox runtime keeps its proxy
// sockets in the system temp folder while the box runs and removes them when it ends, as for every mind).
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
const real = p => { try { return fs.realpathSync(p); } catch { return p; } };

let child;
const endBox = sig => { try { child?.kill(sig); } catch { /* gone */ } };
for (const sig of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(sig, () => { endBox('SIGKILL'); process.exit(130); });

try {
  await main();
} catch (e) {
  fail(`the check stopped: ${String(e?.stack ?? e).split('\n').slice(0, 2).join(' ')}`);
  endBox('SIGKILL');
}
process.exit(failed ? 1 : 0);

async function main() {
  const dist = path.join(hostDir, 'dist', 'src');
  const load = f => import(pathToFileURL(path.join(dist, f)).href);
  const { loadConfig, defaults } = await load('config.js');
  const box = await load('box.js');
  const spec = await load('box-spec.js');

  // The host's settings as the host reads them (its config, then its environment).
  let cfg;
  if (configFile && fs.existsSync(configFile)) {
    try {
      const unused = [];
      cfg = loadConfig(configFile, process.env, unused);
      info(`config: ${configFile}`);
      // The host goes on without them; here a mistyped deny_read is a hole.
      for (const n of unused) fail(n);
    } catch (e) {
      fail(`the host config ${configFile} cannot be read by ${os.userInfo().username} (${String(e.message ?? e).slice(0, 120)}): run as the host's user or pass --config`);
      return;
    }
  } else {
    cfg = loadConfig(undefined);
    info('no host config found: the host defaults and the environment');
  }
  const realState = real(cfg.state_dir);
  // The server the host serves: the folders above its token_file (`<server>/config/almighty/token`), up to and
  // including a Crafty folder (Crafty keeps servers in crafty/servers/<id>), else the folder below the home or `/`.
  // Found from the path itself, not from box.ts's deny rule, so a gap in that rule shows.
  if (cfg.token_file) {
    const home = path.resolve(os.homedir());
    let d = path.dirname(path.resolve(cfg.token_file));
    for (;;) {
      targets.push(d);
      const up = path.dirname(d);
      if (/^crafty$/i.test(path.basename(d)) || up === d || up === home || up === '/') break;
      d = up;
    }
  } else {
    info('the host\'s token_file is not known here (no token_file in the config or the unit): the server folder it lies in is not checked; pass --crafty');
  }
  info(`the host's home ${os.homedir()}, state_dir ${realState}`);
  if (!(() => { try { fs.lstatSync(realState); return true; } catch { return false; } })()) fail(`state_dir ${realState} does not exist: not the host's (pass --state-dir)`);
  // The throwaway mind lives in the temp folder; the box denies the host's real state_dir as a real mind's box does
  // (buildSpec denies the state_dir it is given, which here is the temp one).
  const stateDir = path.join(tmp, 'state');
  const mind = `hostcheck-${process.pid}`;
  const dirs = box.prepareDirs(spec.mindDirs(stateDir, mind));

  // The same secret list the host gives its probe (main.ts), the same deny and read-only lists a mind's box gets.
  const secrets = [cfg.token_file, configFile, path.join(realState, 'host-state.json'),
    path.join(os.homedir(), '.claude', '.credentials.json')].filter(f => !!f && fs.existsSync(f));
  const denyRead = [...new Set([...box.boxDenyRead(cfg, secrets), realState, path.join(realState, 'minds')])];
  const readOnly = box.boxReadOnly(cfg);
  const given = [dirs.work, dirs.home, dirs.claude, dirs.tmp, ...readOnly].map(real);
  const isGiven = p => given.some(g => under(p, g));
  const leadsToGiven = p => given.some(g => under(g, p));
  info(`box denies: ${denyRead.join(', ')}`);
  info(`box re-opens read-only: ${readOnly.join(', ')}`);

  // What this user sees outside: each target's entries (three levels, at most 2000) and a few readable files not
  // given to the box. Only what holds something counts (inside, a closed folder is an empty one and a closed file reads
  // as nothing).
  const wanted = [...new Set([...targets, realState])];
  for (const t of wanted) if (!fs.existsSync(t)) info(`${t}: not on this machine (or not visible to this user)`);
  const seen = {}, files = {};
  for (const t of wanted.filter(t => fs.existsSync(t))) {
    seen[t] = [];
    files[t] = [];
    const walk = (d, depth) => {
      let names = [];
      try { names = fs.readdirSync(d); } catch { return; }
      for (const n of names.sort()) {
        if (seen[t].length >= 2000) return;
        const p = path.join(d, n);
        let st;
        try { st = fs.lstatSync(p); } catch { continue; }
        if (st.isDirectory()) {
          let inner = [];
          try { inner = fs.readdirSync(p); } catch { /* not readable here */ }
          if (inner.length) seen[t].push(p);
          if (depth < 3) walk(p, depth + 1);
        } else if (st.isFile() && st.size > 0) {
          seen[t].push(p);
          if (files[t].length < 3 && !isGiven(p)) {
            try { fs.closeSync(fs.openSync(p, 'r')); files[t].push(p); } catch { /* not readable here either */ }
          }
        } else if (st.isSymbolicLink()) seen[t].push(p);
      }
    };
    walk(t, 1);
    if (!seen[t].length) info(`${t}: this user sees nothing in it outside the box either (nothing to compare)`);
  }

  // Claude Code as the host starts it (the SDK's own binary in the host's packages).
  const claude = ['claude-agent-sdk-linux-x64', 'claude-agent-sdk-linux-x64-musl', 'claude-agent-sdk-linux-arm64', 'claude-agent-sdk-linux-arm64-musl']
    // A checkout has its packages under it; npm puts them beside an installed host.
    .flatMap(p => [path.join(hostDir, 'node_modules'), path.dirname(hostDir)].map(d => path.join(d, '@anthropic-ai', p, 'claude')))
    .find(p => fs.existsSync(p));
  if (!claude) fail(`no Claude Code binary under ${hostDir}/node_modules or beside it (install the host's packages)`);

  // The lists go in a file in the box's own workspace (one command-line argument holds at most 128 KiB).
  const input = path.join(dirs.work, 'hostcheck.json');
  fs.writeFileSync(input, JSON.stringify({ seen, files, claude: claude ?? null }));
  const script = [
    "const fs=require('fs'),cp=require('child_process');",
    `const {seen,files,claude}=JSON.parse(fs.readFileSync(${JSON.stringify(input)},'utf8'));`,
    'const out={visible:{},read:{}};',
    // Shows: a link, a file with content, or a folder with entries (a closed folder is an empty tmpfs, a closed file
    // is /dev/null).
    'const shows=p=>{try{const s=fs.lstatSync(p);if(s.isSymbolicLink())return true;if(s.isDirectory())return fs.readdirSync(p).length>0;return s.isFile()&&s.size>0}catch{return false}};',
    'for(const t in seen){out.visible[t]=seen[t].filter(shows);',
    'out.read[t]=files[t].filter(f=>{try{return fs.readFileSync(f).length>0}catch{return false}})}',
    "if(claude){try{out.claude=cp.execFileSync(claude,['--version'],{timeout:60000,encoding:'utf8',stdio:['ignore','pipe','pipe']}).trim()}catch(e){out.claude_error=String(e.stderr||e.message).slice(0,300)}}",
    'process.stdout.write(JSON.stringify(out))',
  ].join('');

  const stub = http.createServer((_q, r) => r.end('relay-ok'));
  await new Promise(r => stub.listen(0, '127.0.0.1', r));
  const boxSpec = spec.buildSpec({
    dirs, stateDir, relayPort: stub.address().port, web: { open: false, domains: [] }, command: process.execPath, args: ['-e', script],
    env: { PATH: box.boxPath(), HOME: dirs.home, TMPDIR: dirs.tmp, CLAUDE_CONFIG_DIR: dirs.claude, CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: '1' },
    denyRead, readOnly,
  });
  const file = path.join(dirs.root, 'box.json');
  fs.writeFileSync(file, JSON.stringify(boxSpec), { mode: 0o600 });
  child = box.startRunner(file, boxSpec.cwd, () => {});
  let out = '', err = '';
  child.stdout?.on('data', c => (out += c));
  child.stderr?.on('data', c => (err += c));
  // `close`: every output stream drained. On a timeout the runner gets SIGTERM (it resets the runtime, which removes
  // its sockets), then SIGKILL to the group.
  const code = await new Promise(r => {
    let timedOut = false;
    const t = setTimeout(() => { timedOut = true; endBox('SIGTERM'); setTimeout(() => endBox('SIGKILL'), 5000).unref(); }, 120_000);
    child.once('close', c => { clearTimeout(t); r(timedOut ? null : c); });
    child.once('error', e => { clearTimeout(t); err += String(e.message); r(-1); });
  });
  stub.close();
  endBox('SIGKILL');

  let res;
  try { res = JSON.parse(out); } catch { /* below */ }
  if (code !== 0 || !res) {
    fail(`the box did not start (${code === null ? 'timed out' : `exit ${code}`}): ${err.trim().split('\n').slice(-5).join(' | ').slice(0, 600)}`);
    return;
  }
  pass(`a box for the throwaway mind ${mind} starts with the host's code from ${hostDir}`);
  if (res.claude) pass(`the mind's process runs inside: ${claude} --version: ${res.claude}`);
  else if (claude) fail(`Claude Code does not run inside the box: ${res.claude_error}`);

  for (const t of Object.keys(seen)) {
    if (!seen[t].length) continue;
    const shown = res.visible[t].filter(p => !isGiven(p) && !leadsToGiven(p));
    const reopened = res.visible[t].filter(p => isGiven(p) || leadsToGiven(p));
    if (shown.length) fail(`${t}: the box sees ${shown.length} of the ${seen[t].length} entries this user sees, e.g. ${shown.slice(0, 3).join(', ')}`);
    else pass(`${t}: the box sees none of the ${seen[t].length} entries this user sees${reopened.length ? ` (beside the folders it was given: ${reopened.slice(0, 3).join(', ')})` : ''}`);
    if (res.read[t].length) fail(`${t}: the box reads ${res.read[t].join(', ')}`);
    else if (files[t].length) pass(`${t}: the box reads none of ${files[t].length} files this user can read there`);
  }
}
