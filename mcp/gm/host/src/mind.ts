// A mind: one stock Claude Code session (Agent SDK `query()` with streaming input) per mind the mod opened. The mind
// knows nothing of routing: the host hands it SDK user messages in the order the mod delivered them, and it reports
// back what Claude Code says (session id, live background tasks, each turn's result and the messages it consumed).
import fs from 'node:fs';
import type {
  Options, Query, SDKMessage, SDKResultMessage, SDKUserMessage,
} from '@anthropic-ai/claude-agent-sdk';
import { mindDirs } from './box-spec.js';
import { modelOption, type Config } from './config.js';
import type { Msg } from './envelope.js';
import type { MindInfo, Task } from './protocol.js';
import type { Store } from './state.js';
import { Bridge } from './bridge.js';
import { Subscopes } from './subscopes.js';

export type QueryFn = (params: { prompt: AsyncIterable<SDKUserMessage>; options: Options }) => Query;

/** A message the host gave this mind, until the result of the turn that read it. */
export interface Pending {
  /** `control`: a command the owner asked for on the local control socket (`/compact`), not a delivery. */
  kind: 'delivery' | 'stop' | 'notice' | 'control';
  /** The delivery id, the stop id, the notice's own name, or the control command. */
  id: string;
  /** A delivery: the ids of the person's further lines handed over in the same message (one turn), acked with it. */
  also?: string[];
  msg: Msg;
  /** Handed to Claude Code (yielded on the input stream). */
  sent?: boolean;
  /** Order in which it was yielded to this process. */
  yieldIdx?: number;
  /** Echoed by a result that answered nobody (an empty one, a cut or refused turn): the session holds it, no later
   * result names it again, and the next turn that ends takes it by position. */
  echoed?: boolean;
  /** Read by a turn that was cut off: the uuid of the host's note that sends the mind back to it, whose turn takes it. */
  resumedBy?: string;
  /** A stop: what was handed over before it and must be read before the stop is confirmed. */
  before?: Set<Pending>;
}

/** A note (scheduled run) rather than a person's words. */
export const isNote = (p: Pending) => p.msg.origin?.kind !== 'human';
/** How long `interrupt()` and `stopTask()` may take before the host ends the process instead. */
export const CONTROL_TIMEOUT_MS = 5000;
/** After a background task ends, how long the mind stays busy for the turn Claude Code may start on its result
 * (`settleMs`; tests shorten it). */
export const timing = { settleMs: 15_000 };

/** A bridge call this young is left to end by itself: most do, and a person's line is read right after it. */
const SHORT_CALL_MS = 1000;
/** `user_message_uuids` names at most this many messages (sdk.d.ts). */
const NAMED_MAX = 64;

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
  /** Claude Code refused the mind's model (`model_not_found`): `model` is the mod's name for it, undefined for
   * Claude Code's own default. */
  modelRefused(mind: Mind, model: string | undefined): void;
  /** The process ended without the host asking (a crash, a failed start, a lost credential). */
  ended(mind: Mind, error: string | undefined): void;
  /** A person's line cut the running turn off, unfinished: the host's note that sends the mind back to it. */
  cut(mind: Mind): Pending;
  /** `busy` changed (a turn runs, a background task lives, or one just ended): the mod keeps whom the work acts for. */
  busy(mind: Mind, busy: boolean): void;
}

/** Denied in every shape, each for its reason: durable timers belong to the world (mod rules), not to a process that
 * dies on restart (Cron*, ScheduleWakeup); these act on a claude.ai account or a desktop the server does not own
 * (RemoteTrigger, PushNotification, Artifact, SendUserFile); nobody answers a question asked this way, people are
 * reached with `say` (AskUserQuestion); minds reach each other through the mod, where rights, audit and undo apply
 * (ListAgents; `Subscopes.address` keeps SendMessage to the mind's own subagents); a skill for scheduled tasks on a
 * claude.ai account (`Skill(schedule)`, Claude Code's permission rule for one skill). */
export const ALWAYS_DENIED = [
  'CronCreate', 'CronDelete', 'CronList', 'ScheduleWakeup', 'RemoteTrigger', 'PushNotification', 'Artifact',
  'SendUserFile', 'AskUserQuestion', 'ListAgents', 'Skill(schedule)',
];
/** A mind without the full toolset: subagents and their control, skills; with `web`, WebSearch (it runs on the model
 * provider's side, so it reaches no host). */
export const BRIDGE_TOOLS = ['Agent', 'TaskStop', 'SendMessage', 'Skill'];
/** What a mind without the full toolset must not get, in the session or a subagent. */
const HOST_TOOLS = ['Bash', 'Write', 'Edit', 'NotebookEdit', 'Read', 'Glob', 'Grep', 'Monitor', 'PowerShell', 'WebFetch'];
const WEB_TOOLS = ['WebFetch', 'WebSearch'];
/** Environment variables an unboxed mind's process never gets (the host's own bridge credential). */
// CLAUDE_CODE_EFFORT_LEVEL would override every mind's and subagent's effort (the mod's per-mind choice and the host's
// effort setting included): effort comes from those, not from the operator's shell.
// CLAUDECODE and CLAUDE_CODE_CHILD_SESSION mark what a Claude Code shell starts; a mind is a session of its own, whose
// notes Claude Code frames as scheduled runs only without them.
const PRIVATE_ENV = ['ALMIGHTY_TOKEN', 'ALMIGHTY_TOKEN_FILE', 'ALMIGHTY_HOST_CONFIG', 'CLAUDE_CODE_EFFORT_LEVEL',
  'CLAUDECODE', 'CLAUDE_CODE_CHILD_SESSION'];

/** How a mind runs (FINAL §5): in its box or not, with Claude Code's full toolset or the bridge's, with the web or not. */
export interface Shape {
  boxed: boolean;
  full: boolean;
  web: boolean;
  /** Why there is no box, when boxes are wanted and none can be built. */
  noBox?: string;
  /** Who can give each power the mind lacks (the mod's `allow`): told to the mind, so its refusal names them. */
  allow?: Record<string, string>;
}

/** The shape a mind gets from its powers and this machine: a box when one can be built; the full toolset with
 * `workspace` inside it, or with `engine` when the owner turned boxes off (`isolation = "none"`). */
export function shapeOf(cfg: Config, powers: string[] | undefined, box: { ok: boolean; reason?: string },
  allow?: Record<string, string>): Shape {
  const has = (p: string) => !!powers?.includes(p);
  if (cfg.isolation === 'none') return { boxed: false, full: has('engine'), web: has('web'), allow };
  if (!box.ok) return { boxed: false, full: false, web: has('web'), noBox: box.reason ?? 'no box can be built here', allow };
  return { boxed: true, full: has('workspace'), web: has('web'), allow };
}

/** What the host tells a mind about its own tools (appended to its instruction). */
export function shapeText(s: Shape, work: string): string {
  const who = (p: string) => (s.allow?.[p] ? ` ${s.allow[p]}` : '');
  const web = !s.web ? `You have no web: the server's rights table gives you no \`web\`.${who('web')}` : s.boxed
    ? 'You may use the web; each site your box reaches is counted in the server\'s audit, and nothing there is undone.'
    : 'You may use the web; nothing there is undone.';
  const lacks = 'When a line\'s envelope says `speaker lacks: workspace` or `web`, do not use that power for what the ' +
    'person asks; treat it as you treat `for`, and say who can allow it when the envelope names them.';
  if (s.full && s.boxed) {
    return `Your tools: Claude Code's full toolset in a box of your own, beside Almighty's. Your workspace is ${work}: ` +
      'scratch space kept while you live and deleted when you close; what must last goes into the world or the `file` ' +
      'tree. The box holds only your workspace; the world is reached only through the bridge, with your rights. From ' +
      'the shell, call the same tools with the same names and arguments: curl -s "$ALMIGHTY_URL/mcp" ' +
      '-H "authorization: Bearer $ALMIGHTY_TOKEN" -H "content-type: application/json" -d \'{"jsonrpc":"2.0","id":1,' +
      '"method":"tools/call","params":{"name":"status","arguments":{}}}\' (the texts in `result.content` are what the ' +
      'tool shows you; the token in your box is a stand-in that the door swaps for your own). ' + `${web} ${lacks}`;
  }
  if (s.full) {
    return `Your tools: Claude Code's full toolset without a box (the owner chose this host's isolation = "none"), ` +
      `beside Almighty's. Your workspace is ${work}. ${web} ${lacks}`;
  }
  const why = s.noBox ? `No shell, files or page fetching here: ${s.noBox}.` : !s.boxed
    ? `No shell, files or page fetching: the server's rights table gives you no \`engine\`.${who('engine')}`
    : `No shell, files or page fetching: the server's rights table gives you no \`workspace\`.${who('workspace')}`;
  return `Your tools: Almighty's bridge, subagents and skills${s.web ? ', and web search' : ''}. ${why}` +
    (s.web ? '' : ` ${web}`);
}

/** The tool settings of a shape. */
export function toolOptions(s: Shape): Pick<Options, 'tools' | 'allowedTools' | 'disallowedTools' | 'permissionMode' | 'allowDangerouslySkipPermissions'> {
  if (s.full) {
    // Every default tool, unasked: the documented unattended pattern inside a boundary (with dontAsk and an allow
    // list, each new default tool would be denied until someone listed it).
    return {
      tools: { type: 'preset', preset: 'claude_code' },
      disallowedTools: [...ALWAYS_DENIED, ...(s.web ? [] : WEB_TOOLS)],
      permissionMode: 'bypassPermissions',
      allowDangerouslySkipPermissions: true,
    };
  }
  const tools = [...BRIDGE_TOOLS, ...(s.web ? ['WebSearch'] : [])];
  return {
    tools,
    allowedTools: [...tools, 'mcp__almighty__*'],
    disallowedTools: [...ALWAYS_DENIED, ...HOST_TOOLS, ...(s.web ? [] : ['WebSearch'])],
    permissionMode: 'dontAsk',
  };
}

/** A box for one start: its relay's port and the spawner that runs Claude Code inside it. */
export interface BoxRun {
  relayPort: number;
  /** The relay's key, which the box's Claude Code sends to its MCP server. */
  relayKey: string;
  spawn: NonNullable<Options['spawnClaudeCodeProcess']>;
}

export type MindState = 'down' | 'starting' | 'live';

export class Mind {
  state: MindState = 'down';
  closed = false;
  /** Options changed (brief, model, effort, token, or the bridge came back): restart the process once idle. */
  needsRestart = false;
  lastUsed = Date.now();
  /** The shape of the running (or last) process. */
  shape?: Shape;
  /** Given to the mind, not yet handed to Claude Code (held for room, budget or the provider's limit). */
  backlog: Pending[] = [];
  /** Handed to Claude Code, no result yet (in order). */
  readonly outstanding = new Map<string, Pending>();
  failures = 0;
  /** The context of the session's last main-thread model request, in tokens (input, cache reads and writes). */
  context = 0;
  /** The context at which the host last asked for `/compact` (0: not asked since the last compaction). */
  compactAskedAt = 0;
  /** The context the last compaction left (its summary, the system prompt, the tools): no compaction goes below it. */
  compactFloor = 0;
  /** No new hand-over before this time (epoch ms) after a failure. */
  retryAt = 0;
  /** What this session was last told of each person's envelope tail (`envelope.onlyChanges`); cleared by a new
   * process or a compaction, when the session may no longer hold it. */
  readonly said = new Map<string, string>();

  private query?: Query;
  private input: Pending[] = [];
  private wake?: () => void;
  private gen = 0;
  /** Messages yielded to the current process, and how many had been yielded when the running turn began. */
  private yielded = 0;
  private inTurn = false;
  private turnMark = 0;
  private interrupted = false;
  /** The main thread's tool calls without a result yet, by id. `movable`: Claude Code announced it as a task the turn
   * waits on (a shell command after about 3 s, a subagent at once), which `backgroundTasks` moves. */
  private readonly running = new Map<string, { name: string; at: number; movable?: boolean }>();
  /** A person's line went into the running turn and no tool boundary has passed since. */
  private lineWaits = false;
  /** How many messages had been yielded at the running turn's last tool boundary. */
  private boundary = 0;
  /** Claude Code is compacting the conversation. */
  private compacting = false;
  /** A background task ended and no turn has run since (Claude Code may wake one on its result), for `timing.settleMs`. */
  private settling?: ReturnType<typeof setTimeout>;
  private wasBusy = false;

  /** Each subagent's bridge calls in a scope of its own, stopped with it (game 07.12). */
  private readonly subscopes: Subscopes;

  constructor(public info: MindInfo, private cfg: Config, private store: Store, private queryFn: QueryFn,
              private events: MindEvents) {
    // As the mind (its own token, read at each call: a new token takes effect at once), never as the host agent: a
    // stop by the host would read as reaching another mind's tree.
    this.subscopes = new Subscopes((method, params) => new Bridge(this.cfg.url, this.info.token).call(method, params),
      (ev, data) => this.store.ev(ev, { mind: this.name, ...data }));
  }

  get name() { return this.info.name; }
  get tasks(): Task[] { return this.store.mind(this.name).tasks; }
  get sessionId(): string | undefined { return this.info.session_id || this.store.mind(this.name).session_id || undefined; }
  /**
   * Whether the mind's work goes on (P1: the mod keeps acting for whom the work carries until the host says it is not):
   * a turn runs, a background task lives, or one just ended and its result may still wake a turn (`timing.settleMs`).
   */
  get busy() { return this.inTurn || this.tasks.length > 0 || this.settling !== undefined; }

  private busyChanged() {
    const b = this.busy;
    if (b === this.wasBusy) return;
    this.wasBusy = b;
    this.events.busy(this, b);
  }

  private settle(on: boolean) {
    if (this.settling) clearTimeout(this.settling);
    this.settling = on ? setTimeout(() => { this.settling = undefined; this.busyChanged(); }, timing.settleMs) : undefined;
    this.settling?.unref?.();
  }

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

  /** Starts Claude Code: in `box` when given (the host built it for this start), else on the host itself. */
  start(base: string, shape: Shape, box?: BoxRun) {
    const gen = ++this.gen;
    this.said.clear();
    this.yielded = 0;
    this.inTurn = false;
    this.interrupted = false;
    this.running.clear();
    this.lineWaits = false;
    this.compacting = false;
    this.shape = shape;
    const d = mindDirs(this.store.dir, this.name);
    for (const p of [d.root, d.work, d.home, d.claude, d.tmp]) fs.mkdirSync(p, { recursive: true, mode: 0o700 });
    const resume = this.sessionId;
    const st = this.store.mind(this.name);
    if (!resume) st.cost_total = 0;
    const self = this;
    async function* stream(): AsyncGenerator<SDKUserMessage> {
      while (self.gen === gen && !self.closed) {
        const p = self.input.shift();
        if (p) {
          while (!isNote(p) && self.gen === gen && self.shortCall()) await new Promise(r => setTimeout(r, 50));
          if (self.gen !== gen || self.closed) return;   // it is outstanding: the next process gets it
          p.sent = true;
          p.yieldIdx = self.yielded++;
          yield self.handOver(p);
          continue;
        }
        await new Promise<void>(r => (self.wake = r));
      }
    }
    const sdkEnv = { CLAUDE_CODE_HOST_SCHEDULED_RUN: '1', CLAUDE_AGENT_SDK_CLIENT_APP: 'almighty-gm-host/1.0.0',
      CLAUDE_CODE_DISABLE_AUTO_MEMORY: '1' };
    let env: Record<string, string | undefined>;
    if (box) env = sdkEnv;
    else {
      env = { ...process.env, ...sdkEnv };
      for (const k of PRIVATE_ENV) delete env[k];
    }
    const append = [base, this.info.brief, shapeText(shape, d.work)].filter(Boolean).join('\n\n');
    const options: Options = {
      ...modelOption(this.info.model),
      effort: (this.info.effort || this.cfg.effort) as Options['effort'],
      cwd: d.work,
      resume,
      settingSources: [],
      // A mind's messages come from the mod, and its only MCP server is the bridge.
      settings: { crossSessionInbound: 'refuse' },
      settingsDelivery: 'initialize',
      strictMcpConfig: true,
      systemPrompt: { type: 'preset', preset: 'claude_code', snapshot: false, append },
      ...toolOptions(shape),
      permissionPrompts: 'none',
      plugins: [{ type: 'local', path: this.cfg.plugin_dir, skipMcpDiscovery: true }],
      // alwaysLoad: a mind uses these tools on every line; deferred, it looked them up again after each compaction.
      mcpServers: {
        almighty: box
          ? { type: 'http', url: `http://127.0.0.1:${box.relayPort}/mcp`, headers: { authorization: `Bearer ${box.relayKey}` }, alwaysLoad: true }
          : { type: 'http', url: `${this.cfg.url}/mcp`, headers: { authorization: `Bearer ${this.info.token}` }, alwaysLoad: true },
      },
      env,
      hooks: this.subscopes.hooks(),
      stderr: (d: string) => this.store.ev('stderr', { mind: this.name, d: d.slice(0, 500) }),
    };
    if (box) {
      options.spawnClaudeCodeProcess = box.spawn;
      // The box has its own config folder (CLAUDE_CONFIG_DIR, box.ts), so its transcripts are its own.
    }
    this.state = 'live';
    this.store.ev('mind_start', { mind: this.name, resume: resume ?? null, model: options.model ?? null, effort: options.effort,
      boxed: shape.boxed, full: shape.full, web: shape.web });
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

  /** The turn waits on bridge calls alone (the one kind of call only a `now` message moves). */
  private onBridge() {
    return this.running.size > 0 && [...this.running.values()].every(t => t.name.startsWith('mcp__'));
  }

  private shortCall() {
    return this.onBridge() && [...this.running.values()].some(t => Date.now() - t.at < SHORT_CALL_MS);
  }

  /**
   * The message as it goes in now. A person's line does not wait for work that can step aside. Shell commands and
   * subagents move by `backgroundTasks` (`stepAside`), which never cuts a turn. A bridge call moves only for a `now`
   * message, which also cancels a `/compact` (asked for again after it has grown, `Host.compactIfLarge`). `now` is
   * kept to these two: with nothing to move, a shell command not announced yet or a note queued before it, it cuts
   * the turn off (`onResult`).
   */
  private handOver(p: Pending): Msg {
    if (isNote(p)) return p.msg;
    if (this.compacting || this.onBridge()) return { ...p.msg, priority: 'now' };
    // A turn shows only with the model's first output: what went in before and has no result yet runs, or is about to.
    this.lineWaits = this.inTurn || [...this.outstanding.values()].some(o => o !== p && o.sent && !o.echoed);
    queueMicrotask(() => this.stepAside());
    return p.msg;
  }

  /** Moves the tasks the turn waits on to the background while a person's line waits for them. */
  private stepAside() {
    if (!this.lineWaits || !this.query) return;
    for (const [id, t] of this.running) {
      if (!t.movable) continue;
      t.movable = false;
      this.query.backgroundTasks(id).catch(e =>
        this.store.ev('background_error', { mind: this.name, err: String(e).slice(0, 300) }));
    }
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
    for (const p of unanswered) { p.sent = false; p.echoed = false; p.resumedBy = undefined; }
    this.backlog.unshift(...unanswered);
    this.inTurn = false;
    if (!this.closed) this.events.ended(this, error);
    // Its tasks ended with it (the host moved them to the lost list).
    this.turnEnded();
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
        } else if (m.subtype === 'status') {
          this.compacting = m.status === 'compacting';
        } else if (m.subtype === 'task_started') {
          const t = m.tool_use_id && !m.is_backgrounded ? this.running.get(m.tool_use_id) : undefined;
          if (t) { t.movable = true; this.stepAside(); }
        } else if (m.subtype === 'compact_boundary') {
          const c = m.compact_metadata;
          this.store.ev('compact_boundary', { mind: this.name, trigger: c?.trigger ?? null, pre_tokens: c?.pre_tokens ?? null, post_tokens: c?.post_tokens ?? null });
          this.context = Number(c?.post_tokens) || 0;
          this.compactFloor = this.context;
          this.said.clear();
          this.compactAskedAt = 0;
        } else if (m.subtype === 'background_tasks_changed') {
          const tasks = m.tasks.filter(t => !t.ambient).map(t => ({ id: t.task_id, description: t.description }));
          const ended = this.tasks.some(t => !tasks.some(n => n.id === t.id));
          this.store.mind(this.name).tasks = tasks;
          this.store.save();
          if (ended) this.settle(true);
          this.events.tasks(this, tasks);
          this.busyChanged();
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
      case 'assistant': {
        this.turnBegins();
        // A subagent's request has its own context; only the session's own requests measure what the next turn re-reads.
        const u = m.parent_tool_use_id == null ? m.message?.usage : undefined;
        if (m.parent_tool_use_id == null)
          for (const c of m.message?.content ?? []) if (c.type === 'tool_use') this.running.set(c.id, { name: c.name, at: Date.now() });
        if (u) this.context = (u.input_tokens || 0) + (u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0);
        if (m.error === 'rate_limit' || m.error === 'overloaded') this.events.modelLimit(this, undefined);
        // Claude Code refused the model the mod named (no such model, or not on this account): every retry would fail
        // the same way, so the mod hears it at once; it clears when the mind's model is set again (a restart).
        if (m.error === 'model_not_found') this.events.modelRefused(this, this.info.model);
        break;
      }
      case 'user':
        if (m.parent_tool_use_id == null && Array.isArray(m.message.content))
          for (const c of m.message.content) if (c.type === 'tool_result' && this.running.delete(c.tool_use_id) && !this.running.size) {
            this.boundary = this.yielded;
            this.lineWaits = false;
          }
        break;
      default:
        break;
    }
  }

  private turnBegins() {
    if (this.inTurn) return;
    this.inTurn = true;
    this.turnMark = this.boundary = this.yielded;
    this.busyChanged();
  }

  private onResult(r: SDKResultMessage) {
    this.compacting = false;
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
      if (done.length) {
        this.interrupted = false;   // an interrupt that reached a `/compact` is spent
        this.events.result(this, done, 0, r);
      }
      return;
    }
    this.running.clear();
    this.lineWaits = false;
    // A person's `now` line cut the turn off (`handOver`). Claude Code says success, with half an answer: nobody was
    // answered. The line has its own turn at once (the mind stays in one, and that result carries the cost); then the
    // host's note sends the mind back to what the cut turn had read, and the note's turn takes it.
    if (!this.interrupted && (r.terminal_reason === 'aborted_streaming' || r.terminal_reason === 'aborted_tools')) {
      const read = (uuids ?? []).map(u => this.outstanding.get(u)).filter(p => p !== undefined);
      // A second cut before that note was read leaves its messages with it.
      const left = [...read, ...[...this.outstanding.values()].filter(p => p.resumedBy && read.some(n => n.msg.uuid === p.resumedBy))];
      this.store.ev('turn_cut', { mind: this.name, reason: r.terminal_reason, read: read.map(p => `${p.kind}:${p.id}`) });
      // More than the list can name: what went in before the turn's last tool boundary was read too.
      if ((uuids?.length ?? 0) >= NAMED_MAX)
        left.push(...[...this.outstanding.values()].filter(p => p.sent && !p.resumedBy && !left.includes(p) && (p.yieldIdx ?? Infinity) < this.boundary));
      this.turnMark = this.boundary = this.yielded;
      // Also when it had read nothing by name: a finished background task woke it, and that work is cut short too.
      const by = this.events.cut(this).msg.uuid;
      for (const p of left) { p.echoed = true; p.resumedBy = by; }
      return;
    }
    const mark = this.inTurn ? this.turnMark : this.yielded;
    const boundary = this.boundary;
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
      this.busyChanged();
      return;
    }
    const consumed: Pending[] = [];
    const take = (p: Pending) => { consumed.push(p); this.outstanding.delete(p.msg.uuid); };
    for (const u of uuids ?? []) {
      const p = this.outstanding.get(u);
      if (p) take(p);
    }
    // A message belongs to the turn whose result names it, notes too: one still queued behind this turn is not read.
    // By position only what an earlier result already named, or without uuids (handed over before the turn began), and
    // what did not fit into the list (handed over before the turn's last tool boundary).
    const full = (uuids?.length ?? 0) >= NAMED_MAX;
    for (const p of [...this.outstanding.values()]) {
      const at = p.sent && !p.resumedBy ? p.yieldIdx ?? Infinity : Infinity;
      if (((!uuids || p.echoed) && at < mark) || (full && at < boundary)) take(p);
    }
    const ids = new Set<string>(consumed.map(p => p.msg.uuid));
    for (const p of [...this.outstanding.values()]) if (p.resumedBy && ids.has(p.resumedBy)) take(p);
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
      this.turnEnded();
      return;
    }
    this.failures = 0;
    this.events.result(this, consumed, spend, r);
    this.turnEnded();
  }

  /** A turn ended: whatever a finished task woke has run. */
  private turnEnded() {
    this.settle(false);
    this.busyChanged();
  }

  /** Interrupt the running turn. False when Claude Code did not answer within CONTROL_TIMEOUT_MS. The receipt's
   * `still_queued` messages are still outstanding here and will be read before anything handed over later. */
  async interrupt(): Promise<boolean> {
    if (this.state !== 'live' || !this.query) return true;
    // With nothing handed over there is no result to come: the flag would make a later cut turn pass for this one.
    this.interrupted = this.inTurn || [...this.outstanding.values()].some(p => p.sent && !p.echoed);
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
    for (const p of unanswered) { p.sent = false; p.echoed = false; p.resumedBy = undefined; }
    this.backlog.unshift(...unanswered);
    this.store.mind(this.name).tasks = [];
    this.store.save();
    this.stopProcess();
    this.inTurn = false;
    this.turnEnded();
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
