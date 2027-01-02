// What boxes need of a Linux machine (box.ts, the probe) and only its admin can give: three programs, and where AppArmor keeps
// user namespaces from ordinary programs (Ubuntu 23.10 and later) a profile that lets bubblewrap make them. The
// installer asks for it once; CI prepares its machines with the same lines: `node dist/src/box-setup.js`.
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';

const PROGRAMS = [['bwrap', 'bubblewrap'], ['socat', 'socat'], ['rg', 'ripgrep']];
const MANAGERS = [['apt-get', 'apt-get update -qq && apt-get install -y -qq --no-install-recommends'], ['dnf', 'dnf install -y -q'],
  ['pacman', 'pacman -S --noconfirm --needed'], ['zypper', 'zypper -n install']];
const has = (program: string) => spawnSync('sh', ['-c', `command -v ${program}`]).status === 0;

/** What is missing. Nothing: null. `uid`, `gid`: the user the host will run as. */
export function boxesNeed(uid?: number, gid?: number): { programs: string[]; script?: string } | null {
  const programs = PROGRAMS.filter(([p]) => !has(p)).map(([, name]) => name);
  if (!programs.length && spawnSync('bwrap', ['--unshare-user', '--ro-bind', '/', '/', 'true'], { uid, gid }).status === 0) return null;
  const manager = MANAGERS.find(([p]) => has(p))?.[1];
  if (programs.length && !manager) return { programs };
  const restricted = (() => { try { return fs.readFileSync('/proc/sys/kernel/apparmor_restrict_unprivileged_userns', 'utf8').trim() === '1'; } catch { return false; } })();
  // Something else forbids it (a container, the kernel's settings): root's password would buy nothing.
  if (!programs.length && !restricted) return { programs };
  return { programs, script: [
    'set -e',
    programs.length ? `${manager} ${programs.join(' ')}` : '',
    // The profile Claude Code's docs give (https://code.claude.com/docs/en/sandbox-troubleshooting). A newer Ubuntu's own profile
    // of the same name would take its place, and no box starts under that one.
    ...restricted ? [`cat > /etc/apparmor.d/bwrap <<'EOF'
abi <abi/4.0>,
include <tunables/global>

profile bwrap /usr/bin/bwrap flags=(unconfined) {
  userns,
  include if exists <local/bwrap>
}
EOF
if [ -f /etc/apparmor.d/bwrap-userns-restrict ]; then
  ln -sf /etc/apparmor.d/bwrap-userns-restrict /etc/apparmor.d/disable/
  apparmor_parser -R /etc/apparmor.d/bwrap-userns-restrict 2>/dev/null || true
fi
apparmor_parser -r /etc/apparmor.d/bwrap`] : [],
  ].filter(Boolean).join('\n') };
}

/** Runs the script as root: with sudo, which asks for the password by itself. */
export function asRoot(script: string): boolean {
  const [cmd, ...args] = process.getuid?.() === 0 ? ['sh', '-c', script] : ['sudo', ...process.stdin.isTTY ? [] : ['-n'], 'sh', '-c', script];
  return spawnSync(cmd, args, { stdio: 'inherit' }).status === 0;
}

if (process.argv[1] && fs.realpathSync(process.argv[1]) === import.meta.filename) {
  const need = boxesNeed();
  if (need?.script) asRoot(need.script);
  const left = boxesNeed();
  console.log(left ? `Boxes: not ready, ${left.programs.join(', ') || 'bubblewrap may not make a user namespace'}` : 'Boxes: ready');
  process.exitCode = left ? 1 : 0;
}
