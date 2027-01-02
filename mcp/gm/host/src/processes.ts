// Processes the host starts for its minds, kept in its state file, so that the next host can end what a killed one left.
//
// A host that is killed (SIGKILL, the OOM killer, a crash) cannot end its minds' processes, and Claude Code finishes
// the turn and background tasks it holds after its input closes: it would go on acting for a mind whose session the
// next host resumes, so the same lines would be answered twice and the world changed by work nobody watches. Under
// the systemd unit the service's control group ends them with the host, and the mod ends what it saw of a host it started;
// what is left is both killed in one moment. Node.js has no parent-death signal (prctl PR_SET_PDEATHSIG) to give its
// children, so the next host ends them itself before it resumes anything.
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';

/** One started process: its number, and when it was started (epoch ms), which tells it from a later one of that number. */
export interface Started { pid: number; at: number }

/** How far a process's start, as the system tells it, may lie from the noted one: systems count in seconds or so. */
const NEAR_MS = 5000;

/** When each of `pids` that still runs was started (epoch ms). */
export function startTimes(pids: number[]): Map<number, number> {
  const out = new Map<number, number>();
  if (!pids.length) return out;
  if (process.platform === 'linux') {
    const boot = Number(/^btime (\d+)$/m.exec(fs.readFileSync('/proc/stat', 'utf8'))?.[1]) * 1000;
    for (const pid of pids) try {
      const stat = fs.readFileSync(`/proc/${pid}/stat`, 'utf8');
      const [state, ...rest] = stat.slice(stat.lastIndexOf(')') + 2).split(' ');
      // The start is field 22 of proc_pid_stat(5), in hundredths of a second since the boot; a zombie has ended.
      if (state !== 'Z') out.set(pid, boot + Number(rest[18]) * 10);
    } catch { /* gone */ }
    return out;
  }
  const [cmd, args] = process.platform === 'win32'
    ? ['powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', `Get-Process -Id ${pids.join(',')} -ErrorAction SilentlyContinue | `
      + 'ForEach-Object { "$($_.Id) $(([DateTimeOffset]$_.StartTime).ToUnixTimeMilliseconds())" }']]
    : ['ps', ['-o', 'pid=,lstart=', '-p', pids.join(',')]];
  let text = '';
  try {
    text = execFileSync(cmd, args, { encoding: 'utf8', env: { ...process.env, LC_ALL: 'C' }, stdio: ['ignore', 'pipe', 'ignore'], windowsHide: true });
  } catch (e) { text = String((e as { stdout?: string }).stdout ?? ''); }   // exit 1: some of them are gone
  for (const line of text.split('\n')) {
    const m = /^\s*(\d+)\s+(.+?)\s*$/.exec(line);
    if (m) out.set(Number(m[1]), /^\d+$/.test(m[2]) ? Number(m[2]) : Date.parse(m[2]));
  }
  return out;
}

/** Those of `started` that still run. */
export function running(started: Started[]): Started[] {
  const at = startTimes(started.map(s => s.pid));
  return started.filter(s => s.pid !== process.pid && Math.abs((at.get(s.pid) ?? -Infinity) - s.at) < NEAR_MS);
}

function end(pid: number, signal: NodeJS.Signals) {
  if (process.platform === 'win32') {
    try { execFileSync('taskkill.exe', ['/T', '/F', '/PID', String(pid)], { stdio: 'ignore', windowsHide: true }); } catch { /* gone */ }
    return;
  }
  // A box's runner leads a group of its own, which holds the whole box.
  for (const target of [-pid, pid]) try { process.kill(target, signal); } catch { /* no such group, or gone */ }
}

/** Ends what an earlier host left: SIGTERM, then SIGKILL after `graceMs`. Returns the processes found. */
export async function endLeftovers(started: Started[], graceMs = 3000): Promise<number[]> {
  const found = running(started);
  for (const s of found) end(s.pid, 'SIGTERM');
  const deadline = Date.now() + graceMs;
  let left = found;
  while (left.length && (left = running(left)).length && Date.now() < deadline) await new Promise(r => setTimeout(r, 100));
  for (const s of left) end(s.pid, 'SIGKILL');
  return found.map(s => s.pid);
}
