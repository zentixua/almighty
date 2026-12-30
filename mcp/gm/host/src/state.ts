// The host's own small state (one JSON file, written atomically) and its append-only log. The mod keeps what
// matters (minds, cursor, deliveries, acks, session ids); this file only survives what the mod cannot know: the last
// cursor seen (crash safety), each mind's live background tasks (to tell it which ones a restart ended), each
// session's cost total so far (spend is reported as differences) and the hourly spend window.
import fs from 'node:fs';
import path from 'node:path';
import type { Stop, Task } from './protocol.js';

export interface MindState {
  session_id?: string;
  /** {@link MindInfo.opened} of the mind this state is about. */
  opened?: number;
  /** Live background tasks as last reported by the process. */
  tasks: Task[];
  /** Tasks a host restart ended; kept until the mind's turn that read the notice ends. */
  lost: Task[];
  /** The mind's named subagents, [name, id]: the conversation it resumes still calls them by name. */
  names?: [string, string][];
  /** The session's cumulative `total_cost_usd` last seen. */
  cost_total: number;
  /** Spend not yet accepted by `host.report`. */
  unreported_usd: number;
}

export interface HostState {
  cursor?: number;
  minds: Record<string, MindState>;
  /** [epoch ms, usd] of every reported spend in the last hour. */
  spend: [number, number][];
  /** Stops not yet confirmed to the mod (`mind/stop`); `read`: the stop line was read, only host.stopped is owed. */
  stops: Record<string, { stop: Stop; read?: boolean }>;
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
    this.log = fs.createWriteStream(path.join(dir, 'host.jsonl'), { flags: 'a' });
  }

  mind(name: string): MindState {
    return (this.s.minds[name] ??= { tasks: [], lost: [], cost_total: 0, unreported_usd: 0 });
  }

  forget(name: string) {
    delete this.s.minds[name];
    this.save();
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
