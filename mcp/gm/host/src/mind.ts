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
  /** `control`: a command the owner asked for on the local control socket (`/compact`), not a delivery. */
  kind: 'delivery' | 'stop' | 'notice' | 'control';
  /** The delivery id, the stop id, the notice's own name, or the control command. */
  id: string;
  msg: Msg;
  /** Handed to Claude Code (yielded on the input stream). */
  sent?: boolean;
  /** Order in which it was yielded to this process. */
  yieldIdx?: number;
  /** Echoed by an empty (no-turn) result: Claude Code has it; the next real turn takes it by position. */
  echoed?: boolean;
  /** A stop: what was handed over before it and must be read before the stop is confirmed. */
  before?: Set<Pending>;
}

/** A note (scheduled run) rather than a person's words: Claude Code may not echo its uuid on the result. */
const isNote = (p: Pending) => p.msg.origin?.kind !== 'human';
/** How long `interrupt()` and `stopTask()` may take before the host ends the process instead. */
export const CONTROL_TIMEOUT_MS = 5000;

function within<T>(p: Promise<T>, ms: number): Promise<{ ok: true; value: T } | { ok: false }> {
  return new Promise(res => {
    const t = setTimeout(() => res({ ok: false }), ms);
    p.then(value => { clearTimeout(t); res({ ok: true, value }); }, () => { clearTimeout(t); res({ ok: true, value: undefined as T }); });
  });
}

export interface MindEvents {
  session(mind: Mind, sessionId: string): void;
  tasks(mind: Mind, tasks: Task[]): void;
  result(mind: Mind, consumed: Pending[], spendUsd: number, r: SDKResultMessage): void;
  /** A turn that ended on an API error (rate limit, overload, …): what it read was not answered; nothing is acked. */
  failedTurn(mind: Mind, consumed: Pending[], spendUsd: number, r: SDKResultMessage): void;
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
// CLAUDE_CODE_EFFORT_LEVEL would override every mind's and subagent's effort (the mod's per-mind choice and the host's
// effort setting included): effort comes from those, not from the operator's shell.
const PRIVATE_ENV = ['ALMIGHTY_TOKEN', 'ALMIGHTY_TOKEN_FILE', 'ALMIGHTY_HOST_CONFIG', 'CLAUDE_CODE_EFFORT_LEVEL'];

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
  /** No new hand-over before this time (epoch ms) after a failure. */
  retryAt = 0;

  private query?: Query;
  private input: Pending[] = [];
  private wake?: () => void;
  private gen = 0;
  /** Messages yielded to the current process, and how many had been yielded when the running turn began. */
  private yielded = 0;
  private inTurn = false;
  private turnMark = 0;
  private interrupted = false;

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
    this.yielded = 0;
    this.inTurn = false;
    this.interrupted = false;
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
          p.yieldIdx = self.yielded++;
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
    for (const p of unanswered) { p.sent = false; p.echoed = false; }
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
        } else if (m.subtype === 'compact_boundary') {
          const c = m.compact_metadata;
          this.store.ev('compact_boundary', { mind: this.name, trigger: c?.trigger ?? null, pre_tokens: c?.pre_tokens ?? null, post_tokens: c?.post_tokens ?? null });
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
      case 'stream_event':
        this.turnBegins();
        break;
      case 'assistant':
        this.turnBegins();
        if (m.error === 'rate_limit' || m.error === 'overloaded') this.events.modelLimit(this, undefined);
        break;
      default:
        break;
    }
  }

  private turnBegins() {
    if (this.inTurn) return;
    this.inTurn = true;
    this.turnMark = this.yielded;
  }

  private onResult(r: SDKResultMessage) {
    const uuids = r.user_message_uuids ?? (r.user_message_uuid ? [r.user_message_uuid] : undefined);
    // A success with no model turn (Claude Code's empty result right after a resume, live check 5) answered nobody and
    // is not the end of the running turn: the turn state, a pending interrupt and the lines stay. What it echoes is
    // marked as read by Claude Code, so the next real turn takes it by position (it need not echo the uuid again);
    // only a control command (`/compact`, which runs no turn) is done by it.
    if (r.subtype === 'success' && !r.is_error && r.num_turns === 0) {
      const done: Pending[] = [];
      for (const u of uuids ?? []) {
        const p = this.outstanding.get(u);
        if (!p) continue;
        if (p.kind === 'control') { done.push(p); this.outstanding.delete(u); } else p.echoed = true;
      }
      // `/compact` need not echo its uuid: outside a turn, with nothing else handed over still outstanding (it would
      // be held behind it), a control command handed over is done by position.
      if (!this.inTurn && ![...this.outstanding.values()].some(p => p.sent && p.kind !== 'control'))
        for (const p of [...this.outstanding.values()])
          if (p.kind === 'control' && p.sent && (p.yieldIdx ?? Infinity) < this.yielded) { done.push(p); this.outstanding.delete(p.msg.uuid); }
      this.store.ev('result_empty', { mind: this.name, echoed: uuids?.length ?? 0 });
      if (done.length) this.events.result(this, done, 0, r);
      return;
    }
    const mark = this.inTurn ? this.turnMark : this.yielded;
    this.inTurn = false;
    const interrupted = this.interrupted && r.subtype === 'error_during_execution';
    this.interrupted = false;
    // A zeroed result (a failed start, a crashed worker) read nothing: what was handed over stays outstanding, and
    // comes back first when the process does.
    const failure = r.subtype === 'success' ? undefined : r.startup_failure_reason;
    const zeroed = !!failure || (r.is_error && r.num_turns === 0 && !interrupted)
      || (!uuids && r.queued_turn_count === undefined);
    if (zeroed) {
      this.store.ev('result_zeroed', { mind: this.name, subtype: r.subtype, reason: failure ?? null });
      return;
    }
    const consumed: Pending[] = [];
    const take = (p: Pending) => { consumed.push(p); this.outstanding.delete(p.msg.uuid); };
    for (const u of uuids ?? []) {
      const p = this.outstanding.get(u);
      if (p) take(p);
    }
    // A note is a scheduled run, which Claude Code need not echo: it belongs to the turn that began after it was
    // handed over. A person's line is matched by its uuid, or by position once an empty result echoed it.
    for (const p of [...this.outstanding.values()])
      if (p.sent && (isNote(p) || !uuids || p.echoed) && (p.yieldIdx ?? Infinity) < mark) take(p);
    const st = this.store.mind(this.name);
    const total = Number(r.total_cost_usd) || 0;
    // total_cost_usd is the session's running total (a resumed session continues from its transcript's).
    const spend = total >= st.cost_total ? total - st.cost_total : total;
    st.cost_total = total;
    this.store.save();
    if (r.subtype === 'success' && r.is_error) {
      // The provider refused or failed (rate limit, overload, server error): nobody was answered.
      this.failures++;
      this.events.failedTurn(this, consumed, spend, r);
      return;
    }
    this.failures = 0;
    this.events.result(this, consumed, spend, r);
  }

  /** Interrupt the running turn. False when Claude Code did not answer within CONTROL_TIMEOUT_MS. The receipt's
   * `still_queued` messages are still outstanding here and will be read before anything handed over later. */
  async interrupt(): Promise<boolean> {
    if (this.state !== 'live' || !this.query) return true;
    this.interrupted = true;
    const r = await within(this.query.interrupt().catch(e => {
      this.store.ev('interrupt_error', { mind: this.name, err: String(e).slice(0, 300) });
      return undefined;
    }), CONTROL_TIMEOUT_MS);
    if (r.ok) this.store.ev('interrupt', { mind: this.name, still_queued: r.value?.still_queued ?? null });
    return r.ok;
  }

  /** `stopTask` for every live background task: a task stopped this way does not resume and refuses messages.
   * `ok` false when Claude Code did not answer within CONTROL_TIMEOUT_MS. */
  async stopTasks(): Promise<{ tasks: Task[]; ok: boolean }> {
    const tasks = [...this.tasks];
    if (this.state !== 'live' || !this.query) return { tasks, ok: true };
    const q = this.query;
    const r = await within(Promise.all(tasks.map(t => q.stopTask(t.id).catch(e =>
      this.store.ev('stop_task_error', { mind: this.name, task: t.id, err: String(e).slice(0, 300) })))), CONTROL_TIMEOUT_MS);
    return { tasks, ok: r.ok };
  }

  /** End the process now (a stop Claude Code did not answer): its background tasks end with it; what it was handed
   * and did not answer goes first when it is resumed. */
  kill() {
    if (this.state === 'down') return;
    this.store.ev('mind_kill', { mind: this.name });
    const unanswered = [...this.outstanding.values()];
    this.outstanding.clear();
    this.input = [];
    for (const p of unanswered) { p.sent = false; p.echoed = false; }
    this.backlog.unshift(...unanswered);
    this.store.mind(this.name).tasks = [];
    this.store.save();
    this.stopProcess();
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
