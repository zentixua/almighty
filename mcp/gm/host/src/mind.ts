// A mind: one stock Claude Code session (Agent SDK `query()` with streaming input) per mind the mod opened. The mind
// knows nothing of routing: the host hands it SDK user messages in the order the mod delivered them, and it reports
// back what Claude Code says (session id, live background tasks, each turn's result and the messages it consumed).
import fs from 'node:fs';
import path from 'node:path';
import type {
  Options, Query, SDKMessage, SDKResultMessage, SDKUserMessage,
} from '@anthropic-ai/claude-agent-sdk';
import { modelId, type Config } from './config.js';
import type { Msg } from './envelope.js';
import type { MindInfo, Task } from './protocol.js';
import type { Store } from './state.js';

export type QueryFn = (params: { prompt: AsyncIterable<SDKUserMessage>; options: Options }) => Query;

/** A message the host gave this mind, until the result of the turn that read it. */
export interface Pending {
  kind: 'delivery' | 'stop' | 'notice';
  /** The delivery id, the stop id, or the notice's own name. */
  id: string;
  msg: Msg;
  /** Handed to Claude Code (yielded on the input stream). */
  sent?: boolean;
}

export interface MindEvents {
  session(mind: Mind, sessionId: string): void;
  tasks(mind: Mind, tasks: Task[]): void;
  result(mind: Mind, consumed: Pending[], spendUsd: number, r: SDKResultMessage): void;
  /** The provider refused for its rate limit or overload; `until` is epoch ms when it says, else undefined. */
  modelLimit(mind: Mind, until: number | undefined): void;
  /** The process ended without the host asking (a crash, a failed start, a lost credential). */
  ended(mind: Mind, error: string | undefined): void;
}

/** Built-in tools a mind has: subagents and their control, skills. Every other built-in is absent and denied. */
export const BUILTINS = ['Agent', 'TaskStop', 'TaskOutput', 'SendMessage', 'Skill'];
/** Denied in the session and in every subagent: a GM acts through the bridge (rights, journal), and durable timers
 * belong to the world (mod rules), not to a process that dies on restart. */
export const DENIED = [
  'Bash', 'Write', 'Edit', 'NotebookEdit', 'WebFetch', 'WebSearch', 'CronCreate', 'CronDelete', 'CronList',
  'ScheduleWakeup', 'RemoteTrigger', 'PushNotification', 'Monitor',
];
/** Environment variables a mind's process never gets (the host's own bridge credential). */
const PRIVATE_ENV = ['ALMIGHTY_TOKEN', 'ALMIGHTY_TOKEN_FILE', 'ALMIGHTY_HOST_CONFIG'];

/** The plugin's own skills (`<plugin>:<folder>`): the only ones a mind sees, not Claude Code's bundled coding skills. */
export function pluginSkills(pluginDir: string): string[] {
  try {
    const name = JSON.parse(fs.readFileSync(path.join(pluginDir, '.claude-plugin', 'plugin.json'), 'utf8')).name;
    return fs.readdirSync(path.join(pluginDir, 'skills'), { withFileTypes: true })
      .filter(d => d.isDirectory()).map(d => `${name}:${d.name}`).sort();
  } catch {
    return [];
  }
}

export type MindState = 'down' | 'starting' | 'live';

export class Mind {
  state: MindState = 'down';
  closed = false;
  /** Options changed (brief, model, effort, token, or the bridge came back): restart the process once idle. */
  needsRestart = false;
  lastUsed = Date.now();
  /** Given to the mind, not yet handed to Claude Code (held for room, budget or the provider's limit). */
  backlog: Pending[] = [];
  /** Handed to Claude Code, no result yet (in order). */
  readonly outstanding = new Map<string, Pending>();
  failures = 0;

  private query?: Query;
  private input: Pending[] = [];
  private wake?: () => void;
  private gen = 0;

  constructor(public info: MindInfo, private cfg: Config, private store: Store, private queryFn: QueryFn,
              private events: MindEvents) {}

  get name() { return this.info.name; }
  get tasks(): Task[] { return this.store.mind(this.name).tasks; }
  get sessionId(): string | undefined { return this.info.session_id || this.store.mind(this.name).session_id || undefined; }
  /** No message waits for a result and none is held. */
  get idle() { return this.outstanding.size === 0 && this.input.length === 0; }

  /** Hand messages to Claude Code (the process must be starting or live). */
  push(items: Pending[]) {
    this.lastUsed = Date.now();
    for (const p of items) {
      this.outstanding.set(p.msg.uuid, p);
      this.input.push(p);
    }
    this.wake?.();
  }

  start(base: string) {
    const gen = ++this.gen;
    const cwd = path.join(this.store.dir, 'minds', this.name);
    fs.mkdirSync(cwd, { recursive: true, mode: 0o700 });
    const resume = this.sessionId;
    const st = this.store.mind(this.name);
    if (!resume) st.cost_total = 0;
    const self = this;
    async function* stream(): AsyncGenerator<SDKUserMessage> {
      while (self.gen === gen && !self.closed) {
        const p = self.input.shift();
        if (p) {
          p.sent = true;
          yield p.msg;
          continue;
        }
        await new Promise<void>(r => (self.wake = r));
      }
    }
    const env: Record<string, string | undefined> = { ...process.env };
    for (const k of PRIVATE_ENV) delete env[k];
    const options: Options = {
      model: modelId(this.cfg, this.info.model),
      effort: (this.info.effort || this.cfg.effort) as Options['effort'],
      cwd,
      resume,
      settingSources: [],
      systemPrompt: {
        type: 'preset', preset: 'claude_code', snapshot: false,
        append: this.info.brief ? `${base}\n\n${this.info.brief}` : base,
      },
      tools: BUILTINS,
      allowedTools: [...BUILTINS, 'mcp__almighty__*'],
      disallowedTools: DENIED,
      permissionMode: 'dontAsk',
      permissionPrompts: 'none',
      skills: pluginSkills(this.cfg.plugin_dir),
      plugins: [{ type: 'local', path: this.cfg.plugin_dir, skipMcpDiscovery: true }],
      mcpServers: {
        almighty: { type: 'http', url: `${this.cfg.url}/mcp`, headers: { authorization: `Bearer ${this.info.token}` } },
      },
      env: { ...env, CLAUDE_CODE_HOST_SCHEDULED_RUN: '1', CLAUDE_AGENT_SDK_CLIENT_APP: 'almighty-gm-host/1.0.0' },
      stderr: (d: string) => this.store.ev('stderr', { mind: this.name, d: d.slice(0, 500) }),
    };
    this.state = 'live';
    this.store.ev('mind_start', { mind: this.name, resume: resume ?? null, model: options.model, effort: options.effort });
    let q: Query;
    try {
      q = this.queryFn({ prompt: stream(), options });
    } catch (e) {
      this.ended(gen, String(e));
      return;
    }
    this.query = q;
    void this.read(q, gen, resume);
  }

  private async read(q: Query, gen: number, resumed: string | undefined) {
    let error: string | undefined;
    let heard = false;
    try {
      for await (const m of q) {
        if (gen !== this.gen) break;
        heard = true;
        this.handle(m);
      }
    } catch (e) {
      error = String(e).slice(0, 1000);
    }
    if (gen !== this.gen) return;
    if (!heard && resumed) {
      // A session Claude Code cannot resume (its transcript is gone): the next start is a fresh one.
      this.store.ev('resume_failed', { mind: this.name, session: resumed, error });
      this.info.session_id = null;
      this.store.mind(this.name).session_id = undefined;
      this.store.save();
    }
    this.ended(gen, error ?? 'the process ended');
  }

  /** A start that could not happen (the host had no base instruction to give it). */
  abort(error: string) {
    this.ended(this.gen, error);
  }

  private ended(gen: number, error: string | undefined) {
    if (gen !== this.gen) return;
    this.gen++;
    this.state = 'down';
    this.query = undefined;
    this.wake?.();
    // What Claude Code was given but never answered goes first when the process is back.
    const unanswered = [...this.outstanding.values()];
    this.outstanding.clear();
    this.input = [];
    for (const p of unanswered) p.sent = false;
    this.backlog.unshift(...unanswered);
    if (!this.closed) this.events.ended(this, error);
  }

  private handle(m: SDKMessage) {
    const sid = (m as { session_id?: string }).session_id;
    if (sid && sid !== this.sessionId) {
      this.info.session_id = sid;
      this.store.mind(this.name).session_id = sid;
      this.store.save();
      this.events.session(this, sid);
    }
    switch (m.type) {
      case 'system':
        if (m.subtype === 'init') {
          this.store.ev('init', {
            mind: this.name, session: m.session_id, model: m.model, tools: m.tools.length,
            mcp: m.mcp_servers, plugins: m.plugins.map(p => p.name), plugin_errors: m.plugin_errors ?? [],
          });
        } else if (m.subtype === 'background_tasks_changed') {
          const tasks = m.tasks.filter(t => !t.ambient).map(t => ({ id: t.task_id, description: t.description }));
          this.store.mind(this.name).tasks = tasks;
          this.store.save();
          this.events.tasks(this, tasks);
        }
        break;
      case 'result':
        this.onResult(m);
        break;
      case 'rate_limit_event':
        if (m.rate_limit_info.status === 'rejected') {
          const r = m.rate_limit_info.resetsAt;
          this.events.modelLimit(this, r ? (r < 1e12 ? r * 1000 : r) : undefined);
        }
        break;
      case 'assistant':
        if (m.error === 'rate_limit' || m.error === 'overloaded') this.events.modelLimit(this, undefined);
        break;
      default:
        break;
    }
  }

  private onResult(r: SDKResultMessage) {
    this.failures = 0;
    const uuids = r.user_message_uuids ?? (r.user_message_uuid ? [r.user_message_uuid] : undefined);
    const consumed: Pending[] = [];
    if (uuids) {
      for (const u of uuids) {
        const p = this.outstanding.get(u);
        if (p) { consumed.push(p); this.outstanding.delete(p.msg.uuid); }
      }
    } else if (!r.queued_turn_count) {
      // An older Claude Code echoes no uuid: a result with nothing queued behind it read everything handed over.
      for (const p of [...this.outstanding.values()]) if (p.sent) { consumed.push(p); this.outstanding.delete(p.msg.uuid); }
    }
    const st = this.store.mind(this.name);
    const total = Number(r.total_cost_usd) || 0;
    // total_cost_usd is the session's running total (a resumed session continues from its transcript's).
    const spend = total >= st.cost_total ? total - st.cost_total : total;
    st.cost_total = total;
    this.store.save();
    this.events.result(this, consumed, spend, r);
  }

  async interrupt() {
    if (this.state !== 'live' || !this.query) return undefined;
    try {
      return await this.query.interrupt();
    } catch (e) {
      this.store.ev('interrupt_error', { mind: this.name, err: String(e).slice(0, 300) });
      return undefined;
    }
  }

  /** `stopTask` for every live background task: a task stopped this way does not resume and refuses messages. */
  async stopTasks(): Promise<Task[]> {
    const tasks = [...this.tasks];
    if (this.state !== 'live' || !this.query) return tasks;
    await Promise.all(tasks.map(t => this.query!.stopTask(t.id).catch(e =>
      this.store.ev('stop_task_error', { mind: this.name, task: t.id, err: String(e).slice(0, 300) }))));
    return tasks;
  }

  /** End the process; the next message resumes the same session. Only for a mind with no turn and no task. */
  park() {
    if (this.state === 'down') return;
    this.store.ev('mind_park', { mind: this.name, session: this.sessionId ?? null });
    this.stopProcess();
  }

  close() {
    this.closed = true;
    this.stopProcess();
  }

  private stopProcess() {
    this.gen++;
    this.state = 'down';
    this.needsRestart = false;
    const q = this.query;
    this.query = undefined;
    this.wake?.();
    try { q?.close(); } catch { /* already gone */ }
  }
}
