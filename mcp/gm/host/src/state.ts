// The host's own small state (one JSON file, written atomically) and its append-only log. The mod keeps what
// matters (minds, cursor, deliveries, acks, session ids); this file only survives what the mod cannot know: the last
// cursor seen (crash safety), whether each mind was at work and its live background tasks (to tell it what a restart ended), each
// session's cost total so far (spend is reported as differences) and the hourly spend window.
import { randomUUID } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { mindDirs, type MindDirs } from './box-spec.js';
import type { Started } from './processes.js';
import type { Stop, Task } from './protocol.js';

export interface MindState {
  /** The mind's folder under `minds/`: its own, never one of an earlier or later mind of its name. */
  folder: string;
  session_id?: string;
  /** {@link MindInfo.opened} of the mind this state is about. */
  opened?: number;
  /** Live background tasks as last reported by the process. */
  tasks: Task[];
  /** What the mind has not read when its process ends is told to it once. Here: tasks that finished in the running process, whose word
   * to the mind Claude Code keeps in that process's memory; `turn`: a turn has begun since, which reads it. */
  unread?: (Task & { turn?: boolean })[];
  /** What the process took with it when it ended: its live tasks and what was `unread` (`finished`). Kept until the turn that
   * read the host's note of it, or the stop line, ends. */
  lost: (Task & { finished?: boolean })[];
  /** Its work was not over when last seen: it was busy, or a note of the host waited to send it on. */
  working?: boolean;
  /** The mind's named subagents, [name, id]: the conversation it resumes still calls them by name. */
  names?: [string, string][];
  /** The session's cumulative `total_cost_usd` last seen. Absent: a session is resumed whose total is not known. */
  cost_total?: number;
  /** Spend not yet accepted by `host.report`. */
  unreported_usd: number;
}

/** Closed sessions whose totals are kept: far more than the minds of any few worlds, and a small file. */
const CLOSED_KEPT = 1000;

export interface HostState {
  cursor?: number;
  /** When a host was last there for the minds (epoch ms): it had their list, and asked the server for more. */
  alive?: number;
  minds: Record<string, MindState>;
  /** The totals of closed minds' sessions, [session id, usd], oldest first: a mind comes back with its session when the
   * server returns to its world, and what it cost then is not spent again. */
  closed?: [string, number][];
  /** [epoch ms, usd] of every reported spend in the last hour. */
  spend: [number, number][];
  /** Stops not yet confirmed to the mod (`mind/stop`); `read`: the stop line was read, only host.stopped is owed. */
  stops: Record<string, { stop: Stop; read?: boolean }>;
  /** This host and the processes of its minds, for whoever comes after a killed one (processes.ts). */
  processes?: Started[];
}

export class Store {
  s: HostState;
  private file: string;
  private log: fs.WriteStream;

  constructor(public dir: string) {
    fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
    this.file = path.join(dir, 'host-state.json');
    this.s = fs.existsSync(this.file) ? JSON.parse(fs.readFileSync(this.file, 'utf8')) : { minds: {}, spend: [], stops: {} };
    this.s.minds ??= {};
    this.s.spend ??= [];
    this.s.stops ??= {};
    // A mind whose record names no folder has one with its name alone, and its conversation there.
    for (const [name, m] of Object.entries(this.s.minds)) m.folder ??= name;
    this.log = fs.createWriteStream(path.join(dir, 'host.jsonl'), { flags: 'a' });
  }

  mind(name: string): MindState {
    return (this.s.minds[name] ??= { folder: `${name}.${randomUUID().slice(0, 8)}`, tasks: [], lost: [], cost_total: 0, unreported_usd: 0 });
  }

  dirs(name: string): MindDirs {
    return mindDirs(this.dir, this.mind(name).folder);
  }

  forget(name: string) {
    const gone = this.s.minds[name];
    if (gone?.session_id && gone.cost_total !== undefined) {
      const others = (this.s.closed ?? []).filter(([id]) => id !== gone.session_id);
      this.s.closed = [...others, [gone.session_id, gone.cost_total] as [string, number]].slice(-CLOSED_KEPT);
    }
    delete this.s.minds[name];
    this.save();
  }

  /** Notes a process the host started, for as long as it runs. */
  started(pid: number | undefined, exited?: (done: () => void) => unknown, at = Date.now()) {
    if (pid === undefined) return;
    const one = { pid, at };
    (this.s.processes ??= []).push(one);
    this.save();
    exited?.(() => {
      this.s.processes = this.s.processes?.filter(p => p !== one);
      this.save();
    });
  }

  /** What the session of a closed mind had cost, if it is known. */
  closedTotal(session: string): number | undefined {
    return this.s.closed?.find(([id]) => id === session)?.[1];
  }

  /** Atomic write (temporary file, then rename); synchronous so a crash right after a call leaves it on disk. */
  save() {
    const tmp = this.file + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify(this.s), { mode: 0o600 });
    fs.renameSync(tmp, this.file);
  }

  ev(kind: string, data: Record<string, unknown> = {}) {
    this.log.write(JSON.stringify({ t: Date.now(), kind, ...data }) + '\n');
  }

  close(): Promise<void> {
    return new Promise(res => this.log.end(res));
  }
}
