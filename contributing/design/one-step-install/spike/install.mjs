// Spike. The rest of the install command, one code for every system: the host; in a server's folder the Almighty jar for its game
// and loader (on Fabric also Fabric API); on Linux what boxes need.
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { install } from './launch.mjs';

const get = async (u, as = 'json') => { const r = await fetch(u, { headers: { 'user-agent': 'almighty-install' } }); if (!r.ok) throw new Error(`${u}: ${r.status}`); return as === 'json' ? r.json() : Buffer.from(await r.arrayBuffer()); };
const ls = d => { try { return fs.readdirSync(d); } catch { return []; } };

/** The server in `dir`: its loader and game version, as its own files name them. */
export function server(dir) {
  // The script that starts it names the one in use; an updated server keeps older ones beside it.
  const starts = ['run.sh', 'run.bat'].map(f => { try { return fs.readFileSync(path.join(dir, f), 'utf8'); } catch { return ''; } }).join('\n');
  const neo = /neoforged\/neoforge\/([\w.-]+)\//.exec(starts)?.[1] ?? ls(path.join(dir, 'libraries/net/neoforged/neoforge')).sort().at(-1);
  if (neo) {   // 21.1.268 is 1.21.1; 26.1.2.30 is 26.1.2
    const [a, b, c] = neo.split('.');
    return { loader: 'neoforge', game: Number(a) < 26 ? `1.${a}${b === '0' ? '' : '.' + b}` : `${a}.${b}${c === '0' ? '' : '.' + c}` };
  }
  if (ls(path.join(dir, 'libraries/net/fabricmc/fabric-loader')).length) {
    const game = ls(path.join(dir, 'versions')).filter(v => /^[\d.]+$/.test(v)).at(-1)
      ?? ls(path.join(dir, '.fabric/server')).map(f => /^([\d.]+)-server\.jar$/.exec(f)?.[1]).find(Boolean);
    return { loader: 'fabric', game };
  }
}

const dir = process.cwd(), s = server(dir);
// The release that carries this script writes its own version here, so nothing asks GitHub's API (60 an hour for an address).
const version = process.env.ALMIGHTY_VERSION || '1.0.0-alpha.7';
if (s) {
  const name = `almighty-${version}+${s.game}-${s.loader}.jar`, mods = path.join(dir, 'mods');
  const data = await get(`https://github.com/zentixua/almighty/releases/download/v${version}/${name}`, 'buffer').catch(e => { if (/: 404$/.test(e.message)) return undefined; throw e; });
  if (!data) console.log(`This server is ${s.game} on ${s.loader}: Almighty ${version} has no jar for it.`);
  else {
    fs.mkdirSync(mods, { recursive: true });
    for (const f of ls(mods)) if (/^almighty-\d.*\.jar$/.test(f) && f !== name) fs.rmSync(path.join(mods, f));
    fs.writeFileSync(path.join(mods, name), data);
    console.log(`mods/${name} (${s.game}, ${s.loader})`);
    if (s.loader === 'fabric' && !ls(mods).some(f => /^fabric-api-/.test(f))) {
      const [v] = await get(`https://api.modrinth.com/v2/project/fabric-api/version?loaders=["fabric"]&game_versions=["${s.game}"]`);
      const f = v.files.find(x => x.primary) ?? v.files[0], api = await get(f.url, 'buffer');
      if (createHash('sha512').update(api).digest('hex') !== f.hashes.sha512) throw new Error('Fabric API: wrong sha512');
      fs.writeFileSync(path.join(mods, f.filename), api);
      console.log(`mods/${f.filename}`);
    }
  }
} else console.log('No Minecraft server in this folder: only the host is installed.');
install(version);
if (process.platform === 'linux' && !process.env.ALMIGHTY_NO_BOXES) boxes();
console.log('Done. Start the server: the game master starts with it.');

function boxes() {
  const has = b => spawnSync('sh', ['-c', `command -v ${b}`]).status === 0;
  const works = () => spawnSync('bwrap', ['--unshare-user', '--ro-bind', '/', '/', 'true']).status === 0;
  const missing = [['bwrap', 'bubblewrap'], ['socat', 'socat'], ['rg', 'ripgrep']].filter(([b]) => !has(b)).map(([, p]) => p);
  if (!missing.length && works()) return console.log('Boxes: everything is there.');
  const pm = [['apt-get', 'apt-get update -qq; apt-get install -y -qq'], ['dnf', 'dnf install -y -q'], ['pacman', 'pacman -S --noconfirm --needed'], ['zypper', 'zypper -n install'], ['apk', 'apk add']].find(([b]) => has(b))?.[1];
  const script = [missing.length && pm ? `${pm} ${missing.join(' ')}` : '', `if [ -d /etc/apparmor.d ] && [ "$(cat /proc/sys/kernel/apparmor_restrict_unprivileged_userns 2>/dev/null)" = 1 ]; then
printf 'abi <abi/4.0>,\\ninclude <tunables/global>\\nprofile bwrap /usr/bin/bwrap flags=(unconfined) {\\n  userns,\\n  include if exists <local/bwrap>\\n}\\n' > /etc/apparmor.d/bwrap
if [ -f /etc/apparmor.d/bwrap-userns-restrict ]; then ln -sf /etc/apparmor.d/bwrap-userns-restrict /etc/apparmor.d/disable/; apparmor_parser -R /etc/apparmor.d/bwrap-userns-restrict 2>/dev/null || true; fi
apparmor_parser -r /etc/apparmor.d/bwrap
fi`].filter(Boolean).join('\n');
  const root = process.getuid() === 0;
  if (!root && !has('sudo')) return console.log(`Boxes need ${missing.join(', ') || 'user namespaces'}, and there is no sudo here: the game master works without them.`);
  console.log(`Boxes (the game master's own shell and files): ${root ? '' : 'sudo '}installs ${missing.join(', ') || 'nothing'} and lets bubblewrap make user namespaces`);
  let tty; try { tty = fs.openSync('/dev/tty', 'r'); } catch { tty = 'ignore'; }   // curl | bash holds stdin
  const r = spawnSync(root ? 'sh' : 'sudo', root ? ['-c', script] : [...(tty === 'ignore' ? ['-n'] : []), 'sh', '-c', script], { stdio: [tty, 'inherit', 'inherit'] });
  console.log(r.status === 0 && works() ? 'Boxes: ready.' : 'Boxes: not ready. The game master works without them; run this command again to try once more.');
}
