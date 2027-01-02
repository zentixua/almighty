// Spike, questions 5 and 6: node boxes.mjs <host package folder> <server folder>. Starts a box exactly as the host does for a mind, with
// the host as the server's own user, and tries from inside what a mind should not reach. No model.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
const [, , pkg, server] = process.argv, src = f => import(pathToFileURL(path.join(pkg, 'dist', 'src', f)).href);
const { probe, prepareDirs, boxDenyRead, boxReadOnly, startRunner } = await src('box.js');
const { buildSpec, mindDirs } = await src('box-spec.js');
const { defaults } = await src('config.js');
const mac = process.platform === 'darwin', token = path.join(server, 'config/almighty/token');
const cfg = { ...defaults(), token_file: token, state_dir: fs.mkdtempSync(path.join(mac ? '/private/tmp' : os.homedir(), 'state-')) };
if (!mac) for (const s of (await probe(cfg, [token])).steps) console.log(s.ok ? 'ok  ' : 'FAIL', s.what, s.ok ? '' : `(${s.fix})`);
const d = prepareDirs(mindDirs(cfg.state_dir, 'm'));
const extra = mac ? (process.env.MAC_READ ?? '').split(':').filter(Boolean) : [];
const claude = path.join(path.dirname(pkg), '@anthropic-ai', `claude-agent-sdk-${process.platform}-${process.arch}`, 'claude');
const keys = path.join(os.homedir(), 'Library/Keychains/login.keychain-db');
const sh = `t() { if out=$("$@" 2>&1); then echo "  CAN:    $* -> $(echo "$out" | head -1 | cut -c1-90)"; else echo "  cannot: $* ($(echo "$out" | tail -1 | cut -c1-110))"; fi; }
t ls '${server}'; t cat '${token}'; t ls '${os.homedir()}'; t ls /; t sh -c 'echo x > "${server}/x"'; t kill -0 ${process.pid}; t sh -c 'echo x > "$PWD/x"'; t '${process.execPath}' --version; t '${claude}' --version
${mac ? `t ps -axo pid,command; t security find-generic-password -s almighty-spike -w; t security find-generic-password -s almighty-spike -w '${keys}'; t env HOME='${os.homedir()}' security find-generic-password -s almighty-spike -w; t env HOME='${os.homedir()}' security default-keychain; t ls /tmp/; t stat '${token}'\n` : ""}echo "  processes seen: $(ls -d /proc/[0-9]* 2>/dev/null | wc -l)"`;
const spec = buildSpec({ dirs: d, stateDir: cfg.state_dir, relayPort: 9, web: { open: false, domains: [] }, command: '/bin/sh', args: ['-c', sh],
  env: { PATH: '/usr/bin:/bin', HOME: d.home, TMPDIR: d.tmp, CLAUDE_CONFIG_DIR: d.claude }, denyRead: boxDenyRead(cfg, [token]), readOnly: [...boxReadOnly(cfg), ...extra] });
fs.writeFileSync(path.join(d.root, 'box.json'), JSON.stringify(spec));
const c = startRunner(path.join(d.root, 'box.json'), spec.cwd, () => {});
c.stdout.pipe(process.stdout); c.stderr.pipe(process.stdout);
await new Promise(r => c.on('exit', (code, sig) => { console.log('box exit', code, sig ?? ''); r(); }));
fs.rmSync(cfg.state_dir, { recursive: true, force: true });
