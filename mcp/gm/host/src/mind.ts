// A mind: one stock Claude Code session (Agent SDK `query()` with streaming input) per mind the mod opened. The mind
// knows nothing of routing: the host hands it SDK user messages in the order the mod delivered them, and it reports
// back what Claude Code says (session id, live background tasks, each turn's result and the messages it consumed).
import { randomUUID } from 'node:crypto';
import type {
  McpHttpServerConfig, Options, Query, SDKAssistantMessageError, SDKMessage, SDKResultMessage, SDKUserMessage,
} from '@anthropic-ai/claude-agent-sdk';
import { Aside } from './aside.js';
import { prepareDirs } from './box.js';
import { mindSettings, ownEnv } from './claude-code.js';
import { modelOption, type Config } from './config.js';
import type { Msg } from './envelope.js';
import type { MindInfo, Task } from './protocol.js';
import type { Store } from './state.js';
import { Bridge } from './bridge.js';
import { Subscopes } from './subscopes.js';

export type QueryFn = (params: { prompt: AsyncIterable<SDKUserMessage>; options: Options }) => Query;

/** A message the host gave this mind, until the result of the turn that read it. */
export interface Pending {
  /** `control`: a command the owner asked for on the local control socket (`/compact`), not a delivery. `context`: the
   * host's words that start no turn, read with whatever comes next. */
  kind: 'delivery' | 'stop' | 'notice' | 'control' | 'context';
  /** The delivery id, the stop id, the name of the notice or context, or the control command. */
  id: string;
  /** A delivery: the ids of the person's further lines handed over in the same message (one turn), acked with it. */
  also?: string[];
  msg: Msg;
  /** Read by a turn that failed at the provider, so nobody was answered: the uuid of the host's note that starts the next
   * one, whose turn takes it. */
  resumedBy?: string;
  /** A copy of the conversation took this line (`Mind.passOn`); given back, it is the conversation's own. */
  passed?: boolean;
  /** A stop: what was handed over before it and must be read before the stop is confirmed. */
  before?: Set<Pending>;
}

/** A note (scheduled run) rather than a person's words. */
export const isNote = (p: Pending) => p.msg.origin?.kind !== 'human';
/** How long `interrupt()` and `stopTask()` may take before the host ends the process instead. */
export const CONTROL_TIMEOUT_MS = 5000;
/** A mind's rest is told only once it has lasted this long: Claude Code wakes a turn on a finished background task a few
 * milliseconds after saying that the task ended. `unreadMs`: how long a person's line may lie unread in a busy
 * conversation before a copy takes it (`Mind.passOn`): most steps end sooner, and a copy costs a process and one more
 * reading of the conversation. Tests change both. */
export const timing = { restMs: 500, unreadMs: 3000 };
/** Claude Code says what becomes of each message (`command_lifecycle`) when its `init` lists this capability. */
const MESSAGE_FRAMES = 'msg_lifecycle_v1';

/** What Claude Code says that explains a complaint later, for the host's log: a refused call, a notice, a model or hook
 * that failed. */
function told(m: SDKMessage): Record<string, unknown> | undefined {
  if (m.type === 'auth_status') return m.error ? { what: m.type, text: m.error.slice(0, 500) } : undefined;
  if (m.type !== 'system') return undefined;
  switch (m.subtype) {
    case 'permission_denied': return { what: m.subtype, tool: m.tool_name, text: m.message?.slice(0, 500) };
    case 'informational': return { what: m.subtype, level: m.level, text: m.content?.slice(0, 500) };
    case 'notification': return { what: m.subtype, key: m.key, text: m.text?.slice(0, 500) };
    case 'model_refusal_fallback': return { what: m.subtype, from: m.original_model, to: m.fallback_model };
    case 'model_refusal_no_fallback': return { what: m.subtype, from: m.original_model };
    case 'hook_response': return m.outcome === 'error' ? { what: m.subtype, hook: m.hook_name, text: (m.stderr || m.output)?.slice(0, 500) } : undefined;
    case 'session_writes_lost': return { what: m.subtype, error: m.error_code, lost: m.lost };
    default: return undefined;
  }
}

/** The owner's account cannot be used: every retry fails the same way. */
const ACCOUNT_ERRORS = new Set<string>(['authentication_failed', 'oauth_org_not_allowed', 'account_on_hold', 'verification_required',
  'billing_error', 'cloud_credential_error'] satisfies SDKAssistantMessageError[]);
/** A retry this far off is a limit with a known end, not a moment's crowding. */
const LONG_RETRY_MS = 30_000;
/** A bridge call may take this long; the bridge's own waits end within 50 s, Claude Code's default within 60 s. */
const BRIDGE_CALL_MS = 120_000;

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
  /** A turn that ended on an API error (rate limit, overload, …): what it read was not answered; nothing is acked. The
   * host's note that starts the turn again, when it read anything but a control command. */
  failedTurn(mind: Mind, read: Pending[], spendUsd: number, r: SDKResultMessage): Pending | undefined;
  /** The provider refused for its rate limit or overload; `until` is epoch ms when it says, else undefined. */
  modelLimit(mind: Mind, until: number | undefined): void;
  /** The provider has not the mind's model (`model_not_found`): `model` is the mod's name for it, undefined for
   * Claude Code's own default; `instead`: the model that answers in its place. */
  modelRefused(mind: Mind, model: string | undefined, instead?: string): void;
  /** The provider refused the owner's account (`ACCOUNT_ERRORS`): no turn is answered until the owner acts. */
  accountRefused(mind: Mind, error: string, said?: string): void;
  /** The process ended without the host asking (a crash, a failed start, a lost credential). */
  ended(mind: Mind, error: string | undefined): void;
  /** Whether a copy of this mind's conversation may start now (no hold, room for a process). */
  mayPassOn(mind: Mind): boolean;
  /** A copy takes this line: the conversation and the other copies are to hear of it. What the copy is told first. */
  passedOn(mind: Mind, line: Pending): Msg;
  /** What goes to the conversation of a copy that was ended: its line, when it had not answered it, after what it had done. */
  givenBack(line: Pending | undefined, did: string): Pending[];
  /** Background tasks are gone, and nobody else tells the conversation: the note that does. */
  lost(mind: Mind, tasks: Task[]): Pending[];
  /** A turn of a copy ended: with the line it answered, else with the work it started. `did`: what it said and did. */
  asideTurn(mind: Mind, line: Pending | undefined, did: string, spendUsd: number, r: SDKResultMessage): void;
  /** A copy is gone, with the background work it still had (`lost`). `error`: it did not end by itself; its line, when it
   * had not answered it, is `back`. */
  asideEnded(mind: Mind, back: Pending | undefined, did: string, lost: Task[], spendUsd: number, error: string | undefined): void;
  /** `busy` changed (a turn runs or a background task lives): the mod keeps whom the work acts for. */
  busy(mind: Mind, busy: boolean): void;
}

/** Denied in every shape, each for its reason: a wakeup dies with the process, durable timers belong to the world (mod
 * rules; ScheduleWakeup, and `CLAUDE_CODE_DISABLE_CRON` for the rest); these act on a claude.ai account or a desktop the
 * server does not own (RemoteTrigger, PushNotification, Artifact, SendUserFile); nobody answers a question asked this
 * way, people are reached with `say` (AskUserQuestion); minds reach each other through the mod, where rights, audit and
 * undo apply (ListAgents; `Subscopes.address` keeps SendMessage to the mind's own subagents); a skill for scheduled tasks on a
 * claude.ai account (`Skill(schedule)`, Claude Code's permission rule for one skill). */
export const ALWAYS_DENIED = [
  'ScheduleWakeup', 'RemoteTrigger', 'PushNotification', 'Artifact', 'SendUserFile', 'AskUserQuestion', 'ListAgents',
  'Skill(schedule)',
];
/** A mind without the full toolset: subagents and their control, skills; with `web`, WebSearch (it runs on the model
 * provider's side, so it reaches no host). */
export const BRIDGE_TOOLS = ['Agent', 'TaskStop', 'SendMessage', 'Skill'];
/** Claude Code's written task list. Newer models work without one, so Claude Code offers it there only when asked: by the
 * owner's `CLAUDE_CODE_ENABLE_TODO_TOOLS`, or by naming the tools, which a list of tools must do. */
const TODO_TOOLS = ['TaskCreate', 'TaskGet', 'TaskUpdate', 'TaskList', 'TodoWrite'];
/** What a mind without the full toolset must not get, in the session or a subagent. */
const HOST_TOOLS = ['Bash', 'Write', 'Edit', 'NotebookEdit', 'Read', 'Glob', 'Grep', 'Monitor', 'PowerShell', 'WebFetch'];
const WEB_TOOLS = ['WebFetch', 'WebSearch'];
/** How a mind runs : in its box or not, with Claude Code's full toolset or the bridge's, with the web or not. */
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

/** Why a mind hands work over before it thinks it out. A line that comes while it is busy is answered by a copy of the
 * conversation (`Mind.passOn`), which costs a process and knows only the finished steps: so what takes long is better
 * out of the conversation. A fork is Claude Code's own subagent with the whole conversation: starting it is one sentence,
 * where the `worker` needs a brief. */
const HAND_OVER = 'Keep yourself free to talk: hand over work that needs planning or more than a few calls (a build, a ' +
  'script, a game, a search) before you plan it, right after the ' +
  'short answer: `Agent` with `subagent_type: "fork"` and a sentence or two (what to do, for whom, whom to tell when it is ' +
  'done). A fork is you with this whole conversation, working in the background, so it needs no brief; the short answer ' +
  'was given, so its own first words to the person are news. ' +
  '`almighty:worker` knows only what you write to it: take it when the work wants another model or effort than yours. ' +
  'A line that comes while you are busy for more than a few seconds is answered by a copy of you, and the host tells you ' +
  'what it said and did: that is your own doing.';

/** What stands under a line that called nobody (`deliveryText`). */
const CHAT_BEFORE = 'Lines `chat before it` under a person\'s line are what others had said in the open chat just before. The person ' +
  'called nobody, so theirs may be an answer to one of those: then pass it, by its delivery id (`say` with `pass`).';

/** What the host tells a mind about its own tools and what reaches it (appended to its instruction). */
export function shapeText(s: Shape, work: string): string {
  return `${toolsText(s, work)}\n\n${HAND_OVER}\n\n${CHAT_BEFORE}`;
}

function toolsText(s: Shape, work: string): string {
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
      'tool shows you; the token in your box is a stand-in that the door swaps for your own). What is too long to write out, a ' +
      'picture of yours as `base64` say, goes that way: write the body to a file and send it with `-d @body.json`. ' + `${web} ${lacks}`;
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
  const todo = /^(1|true|yes|on)$/i.test(process.env.CLAUDE_CODE_ENABLE_TODO_TOOLS ?? '');
  const tools = [...BRIDGE_TOOLS, ...(todo ? TODO_TOOLS : []), ...(s.web ? ['WebSearch'] : [])];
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
  /** Something only a new process takes on (`apply`, another base instruction): restart once idle. */
  needsRestart = false;
  /** The bridge was away: a new connection once idle. */
  needsReconnect = false;
  /** A stop is being carried out: until its line is handed over no copy starts. */
  stopping = false;
  lastUsed = Date.now();
  /** The base instruction the running (or last) process was started with. */
  base?: string;
  /** Another model answers in this turn for the mind's own (`fallbackModel`). */
  standsIn = false;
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
  /** The session's model, as Claude Code resolved it. */
  private modelId?: string;
  /** What this session was last told of each person's envelope tail (`envelope.onlyChanges`); cleared by a new
   * process or a compaction, when the session may no longer hold it. */
  readonly said = new Map<string, string>();

  private query?: Query;
  private input: Pending[] = [];
  private wake?: () => void;
  private gen = 0;
  /** Claude Code says the session works (`session_state_changed`): a turn runs or a background subagent lives. */
  private atWork = false;
  /** A turn runs: from its first sign (`init`, a message `started`, the main thread's output) to its result. */
  private inTurn = false;
  /** This Claude Code says what becomes of each message; without it a result's own list says what its turn read. The frames
   * are not in the SDK's types, and an installed host updates the SDK every day without our tests: were they to go, no line
   * would be acked. */
  private frames = true;
  /** What the running turn took from its queue: still being read, and done with (`command_lifecycle`). */
  private reading = new Set<Pending>();
  private done: Pending[] = [];
  /** The running turn's result, until everything it read is done with. */
  private turnResult?: SDKResultMessage;
  /** The running process has spoken: it is up. */
  private up = false;
  /** The live background tasks of the conversation's own process. */
  private own: Task[] = [];
  /** Copies of the conversation that answer lines it was too busy to read. */
  private readonly asides = new Set<Aside>();
  /** Lines being taken back out of the queue for a copy: each has its room already. */
  private passing = 0;
  /** The box of the running process, for its copies too. */
  private box?: BoxRun;
  /** The tool calls of the mind's subagents without a result yet, by id: whose each is. `movable`: Claude Code
   * announced it as a task (a shell command after about 3 s), which `backgroundTasks` moves. A message to a working subagent is read only when all of its calls have ended. */
  private readonly theirs = new Map<string, { agent: string; movable?: boolean }>();
  /** The working subagents with a message in their queue (no tool boundary of theirs has passed since). */
  private readonly written = new Set<string>();
  /** Claude Code is compacting the conversation. */
  private compacting = false;
  /** The mind rests; told once that has lasted `timing.restMs`. */
  private resting?: ReturnType<typeof setTimeout>;
  private wasBusy = false;

  /** Each subagent's bridge calls in a scope of its own, stopped with it. */
  private readonly subscopes: Subscopes;

  constructor(public info: MindInfo, private cfg: Config, private store: Store, private queryFn: QueryFn,
              private events: MindEvents) {
    // As the mind (its own token, read at each call: a new token takes effect at once), never as the host agent: a
    // stop by the host would read as reaching another mind's tree.
    this.subscopes = new Subscopes((method, params) => new Bridge(this.cfg.url, this.info.token).call(method, params),
      (ev, data) => this.store.ev(ev, { mind: this.name, ...data }), this.store.mind(this.name).names,
      names => { this.store.mind(this.name).names = names; this.store.save(); },
      id => this.wrote(id));
  }

  get name() { return this.info.name; }
  get tasks(): Task[] { return this.store.mind(this.name).tasks; }
  /** The processes this mind runs: its conversation and the copies of it. */
  get processes() { return (this.state === 'down' ? 0 : 1) + this.asides.size + this.passing; }
  /** Every message this mind has and no turn has ended with yet, its copies' lines too. */
  get held(): Pending[] {
    return [...this.backlog, ...this.outstanding.values(), ...[...this.asides].filter(a => !a.answered).map(a => a.line)];
  }
  get sessionId(): string | undefined { return this.info.session_id || this.store.mind(this.name).session_id || undefined; }
  /** Whether the mind's work goes on (the mod keeps acting for whom the work carries until the host says it is not):
   * a turn runs or a background task lives, or the rest after them has not lasted yet. */
  get busy() { return this.working || this.resting !== undefined; }
  /** A turn runs, a background task or a copy lives, or the session says it works. */
  get working() { return this.atWork || this.inTurn || this.tasks.length > 0 || this.asides.size > 0; }

  private busyChanged() {
    clearTimeout(this.resting);
    this.resting = undefined;
    if (this.working === this.wasBusy) return;
    const tell = () => {
      this.resting = undefined;
      this.wasBusy = this.working;
      this.events.busy(this, this.wasBusy);
    };
    if (this.working) return tell();
    this.resting = setTimeout(tell, timing.restMs);
    this.resting.unref();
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

  private get effort() { return (this.info.effort || this.cfg.effort) as NonNullable<Options['effort']>; }

  /** The bridge as the mind's MCP server. alwaysLoad: a mind uses these tools on every line; deferred, it looked them up
   * again after each compaction. */
  private bridgeServer(url: string, token: string): { almighty: McpHttpServerConfig } {
    return { almighty: { type: 'http', url: `${url}/mcp`, headers: { authorization: `Bearer ${token}` }, alwaysLoad: true, timeout: BRIDGE_CALL_MS } };
  }

  /** Brings the running session to `info`, where `changed` says it differs, without ending it or its background work.
   * False when only a new process can. A box needs nothing for a new token: its relay adds it. */
  async apply(changed: ReadonlySet<keyof MindInfo>): Promise<boolean> {
    const q = this.query;
    if (!q) return true;   // the next start reads `info`
    if (changed.has('brief') || changed.has('powers') || (changed.has('model') && !this.info.model)) return false;
    // Asked for together, so that all are on their way before the next message.
    return this.live('apply', () => Promise.all([
      changed.has('model') && q.setModel(this.info.model),
      changed.has('effort') && q.applyFlagSettings({ effortLevel: this.effort }),
      changed.has('token') && !this.shape?.boxed && q.setMcpServers(this.bridgeServer(this.cfg.url, this.info.token))
        .then(r => { if (r?.errors?.almighty) throw new Error(r.errors.almighty); }),
    ]));
  }

  /** A new connection to the bridge, for the running session: Claude Code calls a restarted server by itself, but reads
   * its list of tools only when it connects. It cuts the calls that run, so only for a mind with no turn and no task. */
  async reconnect(): Promise<boolean> {
    const q = this.query;
    this.needsReconnect = false;
    // Failed because its process ended meanwhile: the next one connects by itself.
    return !q || await this.live('reconnect', () => q.reconnectMcpServer('almighty')) || this.query !== q;
  }

  private async live(what: string, change: () => Promise<unknown>): Promise<boolean> {
    try {
      await change();
      return true;
    } catch (e) {
      this.store.ev(`${what}_error`, { mind: this.name, err: String(e).slice(0, 300) });
      return false;
    }
  }

  /** Starts Claude Code: in `box` when given (the host built it for this start), else on the host itself. */
  start(base: string, shape: Shape, box?: BoxRun) {
    const gen = ++this.gen;
    this.needsRestart = false;
    this.needsReconnect = false;
    this.said.clear();
    this.forgetTurn();
    this.theirs.clear();
    this.written.clear();
    this.compacting = false;
    this.up = false;
    this.shape = shape;
    this.base = base;
    this.box = box;
    prepareDirs(this.store.dirs(this.name));
    const resume = this.sessionId;
    const st = this.store.mind(this.name);
    if (!resume) st.cost_total = 0;
    else if (st.session_id !== resume) {   // the mod names it: another host's, or a mind back with its world
      st.cost_total = this.store.closedTotal(resume);
      st.session_id = resume;
    }
    const self = this;
    async function* stream(): AsyncGenerator<SDKUserMessage> {
      while (self.gen === gen && !self.closed) {
        const p = self.input.shift();
        if (p) {
          if (!isNote(p) && p.kind === 'delivery') self.watch(p);
          yield p.msg;
          continue;
        }
        await new Promise<void>(r => (self.wake = r));
      }
    }
    const options = this.options(resume);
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

  /** The options of a process of this mind as it is now: its conversation's, or a copy's of it. */
  private options(resume: string | undefined): Options {
    const shape = this.shape!;
    const dirs = this.store.dirs(this.name);
    const sdkEnv = { CLAUDE_CODE_HOST_SCHEDULED_RUN: '1', CLAUDE_AGENT_SDK_CLIENT_APP: 'almighty-gm-host/1.0.0',
      CLAUDE_CODE_DISABLE_AUTO_MEMORY: '1', CLAUDE_CODE_DISABLE_CRON: '1', CLAUDE_CODE_EMIT_SESSION_STATE_EVENTS: '1',
      CLAUDE_CODE_STARTUP_FAILURE_RESULTS: '1' };
    const env: Record<string, string | undefined> = this.box ? sdkEnv : { ...ownEnv(), ...sdkEnv };
    const append = [this.base, this.info.brief, shapeText(shape, dirs.work)].filter(Boolean).join('\n\n');
    const options: Options = {
      ...modelOption(this.info.model),
      effort: this.effort,
      cwd: dirs.work,
      title: this.name,
      resume,
      settingSources: [],
      settings: mindSettings(this.cfg.claude_code).settings,
      settingsDelivery: 'initialize',
      // A mind's only MCP server is the bridge.
      strictMcpConfig: true,
      systemPrompt: { type: 'preset', preset: 'claude_code', snapshot: false, append },
      ...toolOptions(shape),
      permissionPrompts: 'none',
      plugins: [{ type: 'local', path: this.cfg.plugin_dir, skipMcpDiscovery: true }],
      mcpServers: this.box ? this.bridgeServer(`http://127.0.0.1:${this.box.relayPort}`, this.box.relayKey) : this.bridgeServer(this.cfg.url, this.info.token),
      env,
      hooks: this.subscopes.hooks(),
      stderr: (d: string) => this.store.ev('stderr', { mind: this.name, d: d.slice(0, 500) }),
    };
    if (this.box) {
      options.spawnClaudeCodeProcess = this.box.spawn;
      // The box has its own config folder (CLAUDE_CONFIG_DIR, box.ts), so its transcripts are its own.
    }
    return options;
  }

  /**
   * A person's line does not wait for what the conversation is busy with, whatever that is: a long answer, a call, a
   * command, a compaction. Claude Code reads a line at the next step of the running turn; one still unread after
   * `timing.unreadMs` (at once while the conversation is compacted, which takes a minute) is taken back out of its queue
   * and answered by a copy of the conversation (`Aside`). Nothing running is cut: `priority: 'now'` drops the answer being
   * written and the result of a call (engine.test.ts). Claude Code says whether it still had the line, so a line has one
   * reader.
   */
  private watch(p: Pending, ms = this.compacting ? 0 : timing.unreadMs) {
    if (!p.passed) setTimeout(() => void this.passOn(p), ms).unref();
  }

  private async passOn(p: Pending) {
    const uuid = p.msg.uuid;
    const waits = () => !this.closed && this.outstanding.get(uuid) === p && !p.resumedBy && !this.reading.has(p) && !this.done.includes(p);
    if (!waits()) return;
    const q = this.query as (Query & { cancelAsyncMessage?(uuid: string): Promise<boolean> }) | undefined;
    // In the SDK, but not in its types yet. Without it a line waits for the next step, as before.
    if (!q?.cancelAsyncMessage || !this.up || !this.sessionId || !this.events.mayPassOn(this)) return this.watch(p, timing.unreadMs);
    this.passing++;
    const taken = await q.cancelAsyncMessage(uuid).catch(() => false);
    this.passing--;
    if (!waits()) return;   // being read, or the process ended and the next one gets it
    if (!taken) return this.watch(p, timing.unreadMs);
    this.outstanding.delete(uuid);
    // Claude Code reads a message once by its uuid: given back, the line is a new one.
    p.msg = { ...p.msg, uuid: randomUUID() };
    if (this.stopping) { this.backlog.push(p); return; }   // it goes in with the stop line
    p.passed = true;
    this.store.ev('pass_on', { mind: this.name, line: p.id, compacting: this.compacting });
    const a = new Aside(p, {
      heard: (_, m) => this.heardAside(m),
      turn: (_, line, did, spend, r) => this.events.asideTurn(this, line, did, spend, r),
      ended: (a, did, spend, error) => {
        this.asides.delete(a);
        const lost = a.tasks;
        this.tellTasks();
        this.store.ev('aside_end', { mind: this.name, line: p.id, answered: a.answered, error: error ?? null });
        this.events.asideEnded(this, a.answered ? undefined : p, did, lost, spend, error);
      },
    }, timing.restMs);
    const preface = this.events.passedOn(this, p);
    this.asides.add(a);
    this.busyChanged();
    a.start(this.queryFn, this.options(this.sessionId), preface);
  }

  /** What was handed over under this id and no turn has read yet. */
  unread(id: string): Pending[] {
    return [...this.outstanding.values(), ...this.backlog].filter(p => p.id === id && !this.reading.has(p) && !this.done.includes(p));
  }

  /** A note for every copy, read at its next step. */
  tellAsides(msg: Msg) {
    for (const a of this.asides) a.tell({ ...msg, uuid: randomUUID() });
  }

  /** What a copy's Claude Code says that concerns the whole mind. */
  private heardAside(m: SDKMessage) {
    this.provider(m);
    if (m.type === 'system' && m.subtype === 'background_tasks_changed') this.tellTasks();
    if (m.type === 'system' && m.subtype === 'task_notification' && m.status === 'stopped' && !m.reason) void this.subscopes.stopped(m.task_id);
    const said = told(m);
    if (said) this.store.ev('claude_code', { mind: this.name, aside: true, ...said });
  }

  /** Ends the copies, with what they run. What goes back to the conversation: the lines they had not answered, and what
   * they had done and nobody was told yet. */
  private endAsides(): Pending[] {
    const back = [...this.asides].flatMap(a => this.events.givenBack(a.answered ? undefined : a.line, a.untold()));
    for (const a of this.asides) a.close();
    this.asides.clear();
    return back;
  }

  /** The live background tasks changed, the conversation's own or a copy's. */
  private tellTasks() {
    const tasks = [...this.own, ...[...this.asides].flatMap(a => a.tasks)];
    if (JSON.stringify(tasks) !== JSON.stringify(this.tasks)) {
      this.store.mind(this.name).tasks = tasks;
      this.store.save();
      this.events.tasks(this, tasks);
    }
    this.busyChanged();
  }

  /** A message waits in the queue of a working subagent: what that one waits on steps aside for it. */
  private wrote(agent: string) {
    this.written.add(agent);
    this.theyStepAside(agent);
  }

  private theyStepAside(agent: string) {
    if (!this.written.has(agent)) return;
    for (const [id, t] of this.theirs) if (t.agent === agent && t.movable) { t.movable = false; this.toBackground(id); }
  }

  private toBackground(id: string) {
    this.query?.backgroundTasks(id).catch(e =>
      this.store.ev('background_error', { mind: this.name, err: String(e).slice(0, 300) }));
  }

  private async read(q: Query, gen: number, resumed: string | undefined) {
    let error: string | undefined;
    let heard = false;
    try {
      for await (const m of q) {
        if (gen !== this.gen) break;
        heard = this.up = true;
        this.handle(m);
      }
    } catch (e) {
      error = String(e).slice(0, 1000);
    }
    if (gen !== this.gen) return;
    if (!heard && resumed) {
      // A session Claude Code cannot resume (its transcript is gone): the next start is a fresh one.
      this.forgetSession(error);
    }
    this.ended(gen, error ?? 'the process ended');
  }

  private forgetSession(error: string | undefined) {
    this.store.ev('resume_failed', { mind: this.name, session: this.sessionId ?? null, error });
    this.info.session_id = null;
    this.store.mind(this.name).session_id = undefined;
    this.store.save();
  }

  /** A start that could not happen (the host had no base instruction to give it). */
  abort(error: string) {
    this.ended(this.gen, error);
  }

  /** What Claude Code was given but never answered goes first when the process is back. */
  private takeBack() {
    const unanswered = [...this.outstanding.values()];
    this.outstanding.clear();
    this.input = [];
    for (const p of unanswered) p.resumedBy = undefined;
    this.backlog.unshift(...unanswered, ...this.endAsides());
    this.own = [];
  }

  private ended(gen: number, error: string | undefined) {
    if (gen !== this.gen) return;
    this.gen++;
    this.state = 'down';
    this.query = undefined;
    this.wake?.();
    this.takeBack();
    this.forgetTurn();
    if (!this.closed) this.events.ended(this, error);
    // Its tasks ended with it (the host moved them to the lost list).
    this.busyChanged();
  }

  private handle(m: SDKMessage) {
    const sid = (m as { session_id?: string }).session_id;
    if (sid && sid !== this.sessionId) {
      this.info.session_id = sid;
      this.store.mind(this.name).session_id = sid;
      this.store.save();
      this.events.session(this, sid);
    }
    // These two are sent, and announced in the SDK's changelog, but not in its types yet.
    const frame = m as { type: string; subtype?: string; command_uuid?: string; state?: string; trigger?: string; original_model?: string; fallback_model?: string };
    if (frame.type === 'command_lifecycle') return this.became(frame.command_uuid, frame.state);
    if (frame.subtype === 'model_fallback') {
      this.standsIn = true;
      this.store.ev('model_fallback', { mind: this.name, from: frame.original_model, to: frame.fallback_model, why: frame.trigger });
      if (frame.original_model === this.modelId && (frame.trigger === 'model_not_found' || frame.trigger === 'permission_denied'))
        this.events.modelRefused(this, this.info.model, frame.fallback_model);
      return;
    }
    switch (m.type) {
      case 'system':
        if (m.subtype === 'init') {
          this.modelId = m.model;
          this.inTurn = true;
          this.standsIn = false;
          this.store.ev('init', {
            mind: this.name, session: m.session_id, model: m.model, tools: m.tools.length,
            mcp: m.mcp_servers, plugins: m.plugins.map(p => p.name), plugin_errors: m.plugin_errors ?? [],
          });
          this.frames = m.capabilities?.includes(MESSAGE_FRAMES) ?? false;
          if (!this.frames) this.store.ev('no_message_frames', { mind: this.name, claude_code: m.claude_code_version,
            why: 'this Claude Code does not say what becomes of a message: deliveries are acked by the list in each result' });
        } else if (m.subtype === 'session_state_changed') {
          this.atWork = m.state !== 'idle';
          if (!this.atWork) this.inTurn = false;
          this.busyChanged();
        } else if (m.subtype === 'task_notification') {
          // Whoever stopped it: the mind, the host (the budget) or an interrupt. One a restart ended is not stopped.
          if (m.status === 'stopped' && !m.reason) void this.subscopes.stopped(m.task_id);
          this.written.delete(m.task_id);
          for (const [id, t] of this.theirs) if (t.agent === m.task_id) this.theirs.delete(id);
        } else if (m.subtype === 'status') {
          this.compacting = m.status === 'compacting';
        } else if (m.subtype === 'task_started') {
          const their = m.tool_use_id && !m.is_backgrounded ? this.theirs.get(m.tool_use_id) : undefined;
          if (their) { their.movable = true; this.theyStepAside(their.agent); }
        } else if (m.subtype === 'compact_boundary') {
          const c = m.compact_metadata;
          this.store.ev('compact_boundary', { mind: this.name, trigger: c?.trigger ?? null, pre_tokens: c?.pre_tokens ?? null, post_tokens: c?.post_tokens ?? null });
          this.context = Number(c?.post_tokens) || 0;
          this.compactFloor = this.context;
          this.said.clear();
          this.compactAskedAt = 0;
        } else if (m.subtype === 'background_tasks_changed') {
          this.own = m.tasks.filter(t => !t.ambient).map(t => ({ id: t.task_id, description: t.description }));
          this.tellTasks();
        }
        break;
      case 'result':
        this.onResult(m);
        break;
      case 'assistant': {
        // A subagent's request has its own context; only the session's own requests measure what the next turn re-reads.
        const u = m.parent_tool_use_id == null ? m.message?.usage : undefined;
        if (m.parent_tool_use_id == null) this.inTurn = true;
        if ('agent_id' in m && m.agent_id)
          for (const c of m.message?.content ?? []) if (c.type === 'tool_use') this.theirs.set(c.id, { agent: m.agent_id });
        if (u) this.context = (u.input_tokens || 0) + (u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0);
        break;
      }
      case 'user':
        if ('agent_id' in m && m.agent_id && Array.isArray(m.message.content)) {
          const agent = m.agent_id;
          for (const c of m.message.content) if (c.type === 'tool_result' && this.theirs.delete(c.tool_use_id)
            && ![...this.theirs.values()].some(t => t.agent === agent)) this.written.delete(agent);
        }
        break;
      default:
        break;
    }
    this.provider(m);
    const said = told(m);
    if (said) this.store.ev('claude_code', { mind: this.name, ...said });
  }

  /** What Claude Code says of the provider: a limit, a refused account, a model it has not. */
  private provider(m: SDKMessage) {
    if (m.type === 'system' && m.subtype === 'api_retry') {
      // Claude Code tries again by itself, for minutes: people hear why at once.
      const until = m.usage_limit ? m.usage_limit.resets_at * 1000 : m.retry_delay_ms >= LONG_RETRY_MS ? Date.now() + m.retry_delay_ms : undefined;
      if (m.error === 'rate_limit' || m.error === 'overloaded') this.events.modelLimit(this, until);
      else if (ACCOUNT_ERRORS.has(m.error)) this.events.accountRefused(this, m.error);
    } else if (m.type === 'rate_limit_event' && m.rate_limit_info.status === 'rejected') {
      const r = m.rate_limit_info.resetsAt;
      this.events.modelLimit(this, r ? (r < 1e12 ? r * 1000 : r) : undefined);
    } else if (m.type === 'assistant') {
      if (m.error === 'rate_limit') this.events.modelLimit(this, undefined);
      if (m.error && ACCOUNT_ERRORS.has(m.error)) {
        const c = m.message.content[0];
        this.events.accountRefused(this, m.error, c?.type === 'text' ? c.text.slice(0, 300) : undefined);
      }
      // Claude Code refused the model the mod named (no such model, or not on this account): every retry would fail
      // the same way, so the mod hears it at once; it clears when the mind's model is set again.
      if (m.error === 'model_not_found') this.events.modelRefused(this, this.info.model);
    }
  }

  /** What became of a message: `started` (a turn took it, at its start or at a tool boundary), then `completed`, or
   * `cancelled` with the turn. */
  private became(uuid: string | undefined, state: string | undefined) {
    const p = uuid ? this.outstanding.get(uuid) : undefined;
    if (!p) return;
    if (state === 'started') { this.inTurn = true; this.reading.add(p); return; }
    if (state === 'queued' || !this.reading.delete(p)) return;
    this.done.push(p);
    this.endTurn();
  }

  private onResult(r: SDKResultMessage) {
    this.compacting = false;
    this.inTurn = false;
    const failure = r.subtype === 'success' ? undefined : r.startup_failure_reason;
    if (failure) {
      // Nothing was read: what was handed over stays outstanding, and goes first when the process is back.
      this.store.ev('result_zeroed', { mind: this.name, subtype: r.subtype, reason: failure,
        why: 'errors' in r ? r.errors.join('; ').slice(0, 500) : null });
      if (failure === 'resume_target_not_found') this.forgetSession('the transcript is gone');
      return;
    }
    // The list holds at most 64; what is past it stays outstanding.
    if (!this.frames) this.done = [...new Set([...this.done, ...(r.user_message_uuids ?? []).flatMap(u => this.outstanding.get(u) ?? [])])];
    // A success with no model turn (Claude Code's empty result right after a resume) answered nobody: what it read waits
    // for the turn that follows. Only a control command (`/compact`, which runs no turn) or context is done by it.
    if (r.subtype === 'success' && !r.is_error && r.num_turns === 0 && ![...this.reading, ...this.done].some(p => p.kind === 'control' || p.kind === 'context')) {
      this.store.ev('result_empty', { mind: this.name });
      return;
    }
    if (this.turnResult) this.store.ev('result_unfinished', { mind: this.name, reading: [...this.reading].map(p => `${p.kind}:${p.id}`) });
    this.turnResult = r;
    this.endTurn();
  }

  /** The turn is over once its result is here and everything it read is done with. */
  private endTurn() {
    const r = this.turnResult;
    if (!r || this.reading.size) return;
    this.turnResult = undefined;
    const read = this.done.splice(0);
    // A note that sent the mind back to unanswered messages brings those messages, and has done its part.
    for (const p of [...read]) {
      const back = [...this.outstanding.values()].filter(o => o.resumedBy === p.msg.uuid);
      if (!back.length) continue;
      read.splice(read.indexOf(p), 1, ...back);
      this.outstanding.delete(p.msg.uuid);
    }
    const st = this.store.mind(this.name);
    const total = Number(r.total_cost_usd) || 0;
    // total_cost_usd is the session's running total (a resumed session continues from its transcript's).
    // With no total to compare, this turn goes uncounted rather than the whole past counted as spent now.
    const spend = st.cost_total === undefined ? 0 : total >= st.cost_total ? total - st.cost_total : total;
    st.cost_total = total;
    this.store.save();
    if (r.subtype === 'success' && r.is_error) {
      // The provider refused or failed (rate limit, overload, server error): nobody was answered. The session holds what
      // the turn read; a control command is not tried again.
      this.failures++;
      const by = this.events.failedTurn(this, read, spend, r)?.msg.uuid;
      for (const p of read) if (by && p.kind !== 'control') p.resumedBy = by; else this.outstanding.delete(p.msg.uuid);
      return;
    }
    this.failures = 0;
    for (const p of read) this.outstanding.delete(p.msg.uuid);
    this.events.result(this, read, spend, r);
  }

  /** The process is gone, and the turn it ran with it. */
  private forgetTurn() {
    this.atWork = false;
    this.inTurn = false;
    this.reading.clear();
    this.done = [];
    this.turnResult = undefined;
  }

  /** Interrupt the running turn. False when Claude Code did not answer within CONTROL_TIMEOUT_MS. The receipt's
   * `still_queued` messages are still outstanding here and will be read before anything handed over later. */
  async interrupt(): Promise<boolean> {
    if (this.state !== 'live' || !this.query) return true;
    const r = await within(this.query.interrupt().catch(e => {
      this.store.ev('interrupt_error', { mind: this.name, err: String(e).slice(0, 300) });
      return undefined;
    }), CONTROL_TIMEOUT_MS);
    if (r.ok) this.store.ev('interrupt', { mind: this.name, still_queued: r.value?.still_queued ?? null });
    return r.ok;
  }

  /** `stopTask` for every live background task: a task stopped this way does not resume and refuses messages. The copies
   * end, and the lines they had not answered go back to the conversation. `ok` false when Claude Code did not answer within CONTROL_TIMEOUT_MS. */
  async stopTasks(): Promise<{ tasks: Task[]; ok: boolean }> {
    const tasks = [...this.tasks];
    const own = [...this.own];
    const theirs = [...this.asides].flatMap(a => a.tasks);
    for (const t of theirs) void this.subscopes.stopped(t.id);
    // The stop line names what a stop ended; Claude Code tells the conversation of its own tasks only.
    this.backlog.push(...this.endAsides(), ...(this.stopping ? [] : this.events.lost(this, theirs)));
    this.tellTasks();
    if (this.state !== 'live' || !this.query) return { tasks, ok: true };
    const q = this.query;
    const r = await within(Promise.all(own.map(t => q.stopTask(t.id).catch(e =>
      this.store.ev('stop_task_error', { mind: this.name, task: t.id, err: String(e).slice(0, 300) })))), CONTROL_TIMEOUT_MS);
    return { tasks, ok: r.ok };
  }

  /** End the process now (a stop Claude Code did not answer): its background tasks end with it; what it was handed
   * and did not answer goes first when it is resumed. */
  kill() {
    if (this.state === 'down') return;
    this.store.ev('mind_kill', { mind: this.name });
    const tasks = [...this.tasks];
    this.takeBack();
    if (!this.stopping) this.backlog.push(...this.events.lost(this, tasks));
    this.store.mind(this.name).tasks = [];
    this.store.save();
    this.stopProcess();
    this.forgetTurn();
    this.busyChanged();
  }

  /** End the process; the next message resumes the same session. Only for a mind with no turn and no task. */
  park() {
    if (this.state === 'down') return;
    this.store.ev('mind_park', { mind: this.name, session: this.sessionId ?? null });
    this.stopProcess();
    // Parked by its last turn's result, before Claude Code says the session is idle.
    this.forgetTurn();
    this.busyChanged();
  }

  close() {
    this.closed = true;
    this.endAsides();
    this.stopProcess();
  }

  private stopProcess() {
    this.gen++;
    this.state = 'down';
    const q = this.query;
    this.query = undefined;
    this.wake?.();
    try { q?.close(); } catch { /* already gone */ }
  }
}
