// Processes a previous host left running: Claude Code sessions whose host died without ending them.
//
// A host that is killed (SIGKILL, the OOM killer, a crash) cannot end its minds' processes, and Claude Code finishes
// the turn and background tasks it holds after its input closes: it would go on acting for a mind whose session the
// next host resumes, so the same lines would be answered twice and the world changed by work nobody watches. Under
// the systemd unit the service's control group ends them with the host; a host started by hand has no such group.
// Node.js has no parent-death signal (prctl PR_SET_PDEATHSIG) to give its children, so the next host ends them
// itself before it resumes anything: every process whose working directory is one of its minds' (the host makes one
// per mind under state_dir/minds/ and nothing else runs there). Linux only (/proc); elsewhere nothing is found.
import fs from 'node:fs';
import path from 'node:path';

/** PIDs of processes (not this one) whose working directory is under `mindsDir`. */
export function leftoverPids(mindsDir: string, proc = '/proc'): number[] {
  let root: string;
  try {
    root = fs.realpathSync(mindsDir) + path.sep;
  } catch {
    return [];
  }
  let entries: string[];
  try {
    entries = fs.readdirSync(proc);
  } catch {
    return [];
  }
  const out: number[] = [];
  for (const e of entries) {
    if (!/^\d+$/.test(e) || Number(e) === process.pid) continue;
    let cwd: string;
    try {
      cwd = fs.readlinkSync(path.join(proc, e, 'cwd'));
    } catch {
      continue;
    }
    if (inside(cwd, root)) out.push(Number(e));
  }
  return out;
}

/** A process's working directory link is under `root` (a directory removed and made again under a running process
 * reads "<path> (deleted)": still a mind's). */
function inside(cwd: string, root: string): boolean {
  return (cwd.replace(/ \(deleted\)$/, '') + path.sep).startsWith(root);
}

/** Whether `pid` still works under `mindsDir` (a PID that ended may have been reused by another process). */
function stillThere(pid: number, mindsDir: string, proc: string): boolean {
  try {
    return inside(fs.readlinkSync(path.join(proc, String(pid), 'cwd')), fs.realpathSync(mindsDir) + path.sep);
  } catch {
    return false;
  }
}

/** End what a previous host left in `mindsDir`: SIGTERM, then SIGKILL after `graceMs`. Returns the PIDs found. */
export async function endLeftovers(mindsDir: string, graceMs = 3000, proc = '/proc'): Promise<number[]> {
  const pids = leftoverPids(mindsDir, proc);
  const signal = (pid: number, sig: NodeJS.Signals) => {
    try {
      process.kill(pid, sig);
      return true;
    } catch {
      return false;
    }
  };
  const alive = pids.filter(p => signal(p, 'SIGTERM'));
  const deadline = Date.now() + graceMs;
  while (alive.some(p => stillThere(p, mindsDir, proc)) && Date.now() < deadline) {
    await new Promise(r => setTimeout(r, 100));
  }
  for (const p of alive) if (stillThere(p, mindsDir, proc)) signal(p, 'SIGKILL');
  return pids;
}
