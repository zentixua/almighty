// Durable host state (one JSON file, written atomically) and the append-only host log.
// Emulation note: in the six-mechanism design the stream cursors, routes, scopes and files live in the mod and survive
// a host restart there; here they live in this file beside the host. A real version writes them on the server thread.
import fs from 'node:fs';
import path from 'node:path';

export type LineStatus = 'queued' | 'delivered' | 'answered';

export interface Line {
  id: string;            // delivery id: "<boot>:<seq>" of the feed event
  player: string;
  text: string;
  ticket?: string;
  tFeed: number;         // the mod's event time (ms)
  tHost: number;         // when the host read it
  status: LineStatus;
  mind?: string;
  deliveredAt?: number;
  answeredAt?: number;
  deliveries: number;    // how many times pushed into a session (redelivery after restart counts)
}

export interface ScopeItem { kind: 'rule' | 'job' | 'bot' | 'area'; id: string; desc: string; t: number; gone?: number }
export interface Scope { path: string; mind: string; opened: number; stopped?: number; items: ScopeItem[] }
export interface Task { id: string; description: string; started: number }
export interface MindRec {
  name: string; player?: string; brief: string; model: string; effort: string;
  sessionId?: string; created: number; closed?: number; current: string; tasks: Task[];
  fenced?: number;       // set by a stop: effect calls are refused until the next human line
}
export interface Route { id: string; player: string; mind: string; priority: number; by: string; created: number }
export interface FileRec { text: string; owner: string; readers: string[]; version: number; written: number }

export interface HostState {
  cursor: { boot?: string; next: number };
  lines: Record<string, Line>;
  minds: Record<string, MindRec>;
  scopes: Record<string, Scope>;
  routes: Route[];
  files: Record<string, FileRec>;
  starts: number[];
}

export class Store {
  s: HostState;
  private file: string;
  private log: fs.WriteStream;
  constructor(public dir: string) {
    fs.mkdirSync(dir, { recursive: true });
    fs.mkdirSync(path.join(dir, 'transcripts'), { recursive: true });
    this.file = path.join(dir, 'state.json');
    this.s = fs.existsSync(this.file) ? JSON.parse(fs.readFileSync(this.file, 'utf8'))
      : { cursor: { next: 0 }, lines: {}, minds: {}, scopes: {}, routes: [], files: {}, starts: [] };
    this.log = fs.createWriteStream(path.join(dir, 'host.jsonl'), { flags: 'a' });
  }
  save() {
    const tmp = this.file + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify(this.s));
    fs.renameSync(tmp, this.file);
  }
  ev(kind: string, data: Record<string, unknown> = {}) {
    this.log.write(JSON.stringify({ t: Date.now(), kind, ...data }) + '\n');
  }
  transcript(mind: string, msg: unknown) {
    fs.appendFileSync(path.join(this.dir, 'transcripts', `${mind}.jsonl`), JSON.stringify({ t: Date.now(), msg }) + '\n');
  }
}
