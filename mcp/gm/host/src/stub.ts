// A stand-in for Claude Code with no model: the Agent SDK's `Query` as far as the host uses it (streaming input, the
// init message, a turn per batch of messages, what became of each message, whether the session works, background task
// sets, interrupt, stopTask, crashes). The host's tests drive it by hand (test/host.test.ts); the release load gate
// (`stub_claude`, tools/live/gate.py) runs every mind on it, each turn answering the people it read with one `say`.
//
// Our own code, not a library: the Agent SDK ships no test double for `query()`, and the gate needs the host's real
// loop, parking, acks and restart path in front of a session that costs nothing and answers on a fixed clock.
import path from 'node:path';
import { randomUUID } from 'node:crypto';
import type { Options, SDKUserMessage } from '@anthropic-ai/claude-agent-sdk';
import { readHead } from './envelope.js';

/** A user message as the stub saw it. */
export interface Seen { text: string; uuid: string; priority?: string; origin?: any }

/** What a stub turn does before it ends: `read` is what the turn read and has not been given to `turn` yet. */
export type TurnFn = (q: StubQuery, read: Seen[]) => Promise<void>;

class Channel<T> {
  private items: T[] = [];
  private wake?: () => void;
  done = false;
  put(x: T) { this.items.push(x); this.wake?.(); }
  end() { this.done = true; this.wake?.(); }
  async *[Symbol.asyncIterator]() {
    for (;;) {
      if (this.items.length) { yield this.items.shift()!; continue; }
      if (this.done) return;
      await new Promise<void>(r => (this.wake = r));
      this.wake = undefined;
    }
  }
}

/** Saved cost totals per session (Claude Code's transcript keeps the running total across resumes). */
export const savedTotals = new Map<string, number>();
/** Sessions whose transcript is gone (resume fails). */
export const lostSessions = new Set<string>();

export class StubQuery {
  out = new Channel<any>();
  seen: Seen[] = [];
  /** Waiting for a new turn (notes, and anything that arrived after an interrupt). */
  unread: Seen[] = [];
  /** Read by the running turn (what started it, and people's lines folded in at a tool boundary). */
  turnRead: Seen[] = [];
  tasks: { task_id: string; description: string }[] = [];
  interrupts = 0;
  turnsEnded = 0;
  stopped: string[] = [];
  /** Calls `backgroundTasks` moved to the background. */
  moved: string[] = [];
  closed = false;
  sessionId = '';
  total = 0;
  turn = false;
  /** Tool calls of the running turn without a result yet (`tool`, `toolEnds`). */
  readonly running = new Map<string, string>();
  /** The running turn writes its last step: no tool boundary follows, so what comes now waits for the next turn. */
  lastStep = false;
  private compacting = false;
  private turnNo = 0;
  private timer?: NodeJS.Timeout;

  constructor(public options: Options, prompt: AsyncIterable<SDKUserMessage>, public ctl: StubClaude) {
    if (options.resume && lostSessions.has(options.resume)) {
      this.sessionId = options.resume;
      queueMicrotask(() => this.zeroed('resume_target_not_found'));
      return;
    }
    this.sessionId = options.resume ?? randomUUID();
    this.total = savedTotals.get(this.sessionId) ?? 0;
    void (async () => {
      for await (const m of prompt) {
        const content = m.message.content;
        const s: Seen = { text: typeof content === 'string' ? content : JSON.stringify(content), uuid: m.uuid!, priority: m.priority, origin: m.origin };
        if (!this.seen.length) this.emit({ type: 'system', subtype: 'init', session_id: this.sessionId, model: options.model, tools: [], mcp_servers: [], plugins: [],
          capabilities: this.ctl.frames ? ['msg_lifecycle_v1'] : [] });
        this.seen.push(s);
        this.became(s, 'queued');
        if (!this.turn) { this.unread.push(s); this.startTurn(); }
        else if (s.priority === 'now' && this.compacting) {             // the `/compact` is cancelled
          this.unread.push(s);
          this.compactingNow(false);
          this.emptyResult();
          for (const r of this.turnRead.splice(0)) this.became(r, 'cancelled');
          this.turn = false;
          this.startTurn();
        } else if (s.priority === 'now' && !this.movedForNow()) {        // the turn is cut off
          this.unread.push(s);
          this.finish('success', false, 'aborted_tools');
          this.lastStep = true;                                         // the line's own turn: a short answer in text
        } else if (s.priority === 'later' || this.lastStep) this.unread.push(s);   // waits for a new turn
        else { this.turnRead.push(s); this.became(s, 'started'); }       // read at a tool boundary
      }
    })();
  }

  private emit(m: any) { if (!this.closed) this.out.put(m); }
  /** What became of a message (Claude Code's `command_lifecycle`). */
  private became(s: Seen, state: 'queued' | 'started' | 'completed' | 'cancelled') {
    if (this.ctl.frames) this.emit({ type: 'command_lifecycle', command_uuid: s.uuid, state, session_id: this.sessionId, uuid: randomUUID() });
  }
  private works(on: boolean) {
    this.emit({ type: 'system', subtype: 'session_state_changed', state: on ? 'running' : 'idle', session_id: this.sessionId, uuid: randomUUID() });
  }
  /** Any other message of Claude Code. */
  says(m: Record<string, unknown>) { this.emit({ session_id: this.sessionId, uuid: randomUUID(), ...m }); }
  private fail(msg: string) { this.out.put({ __error: msg }); this.out.end(); }

  private startTurn() {
    if (this.turn || !this.unread.length) return;
    this.turn = true;
    const no = ++this.turnNo;
    // A `now` message goes before everything that waits.
    const now = this.unread.filter(s => s.priority === 'now');
    this.turnRead = now.length ? now : this.unread;
    this.unread = now.length ? this.unread.filter(s => s.priority !== 'now') : [];
    this.works(true);
    for (const s of this.turnRead) this.became(s, 'started');
    if (!this.ctl.silent) this.emit({ type: 'assistant', session_id: this.sessionId, message: { content: [] }, parent_tool_use_id: null });
    if (this.ctl.manual) return;
    if (this.ctl.turn) { void this.play(no, this.ctl.turn); return; }
    clearTimeout(this.timer);
    this.timer = setTimeout(() => this.finish(), 5);
  }

  /** The turn function on everything the turn reads, lines folded in while it worked included; then the turn ends
   * in the same tick as the last check, so no line is echoed as read without having been given to `turn`. */
  private async play(no: number, turn: TurnFn) {
    const given = new Set<string>();
    for (;;) {
      if (this.closed || no !== this.turnNo || !this.turn) return;   // interrupted or closed meanwhile
      const fresh = this.turnRead.filter(s => !given.has(s.uuid));
      if (!fresh.length) break;
      for (const s of fresh) given.add(s.uuid);
      try {
        await turn(this, fresh);
      } catch (e) {
        this.options.stderr?.(`stub turn failed: ${(e as Error).message ?? e}`);
      }
    }
    this.finish();
  }

  /** End the running turn: its result, then what became of everything it read. */
  finish(subtype: 'success' | 'error_during_execution' = 'success', isError = subtype !== 'success', reason = 'completed') {
    if (!this.turn) return;
    const read = this.turnRead.splice(0);
    this.turnsEnded++;
    this.turn = false;
    this.lastStep = false;
    this.running.clear();
    this.total += this.ctl.costPerTurn;
    savedTotals.set(this.sessionId, this.total);
    this.emit({
      type: 'result', subtype, session_id: this.sessionId, total_cost_usd: this.total, num_turns: 1, duration_ms: 1,
      is_error: isError, terminal_reason: reason, queued_turn_count: this.unread.length, result: isError ? 'API Error: 529 overloaded' : 'ok',
      user_message_uuids: read.map(s => s.uuid),
    });
    for (const s of read) this.became(s, isError || reason.startsWith('aborted') ? 'cancelled' : 'completed');
    this.startTurn();
    if (!this.turn && !this.tasks.length) this.works(false);
  }

  /** A model request of the running turn with this much context (input, cache reads and writes), as Claude Code reports it. */
  request(contextTokens: number, parentToolUseId: string | null = null) {
    this.emit({ type: 'assistant', session_id: this.sessionId, parent_tool_use_id: parentToolUseId, uuid: randomUUID(),
      message: { role: 'assistant', content: [], usage: { input_tokens: 10, cache_read_input_tokens: contextTokens - 10, output_tokens: 5 } } });
  }

  /** A `now` line moves running bridge calls to the background and is read in the same turn, but only when nothing is
   * queued before it; anything else it cuts off (PR #781's live checks). */
  private movedForNow() {
    const names = [...this.running.values()];
    if (!names.length || !names.every(n => n.startsWith('mcp__')) || this.turnRead.length > 1 || this.unread.length) return false;
    for (const id of [...this.running.keys()]) this.toolEnds(id);
    return true;
  }

  /** The running turn calls a tool, which runs until `toolEnds`, `backgroundTasks` or a `now` line moves it. */
  tool(name: string, parentToolUseId: string | null = null) {
    const id = randomUUID();
    if (!parentToolUseId) this.running.set(id, name);
    this.emit({ type: 'assistant', session_id: this.sessionId, parent_tool_use_id: parentToolUseId, uuid: randomUUID(),
      message: { role: 'assistant', content: [{ type: 'tool_use', id, name, input: {} }] } });
    return id;
  }

  /** Claude Code announces a call as a task the turn waits on: `backgroundTasks` can move it from now on. */
  announce(id: string) {
    this.emit({ type: 'system', subtype: 'task_started', session_id: this.sessionId, uuid: randomUUID(), task_id: id,
      tool_use_id: id, description: '', is_backgrounded: false });
  }

  toolEnds(id: string) {
    this.running.delete(id);
    this.emit({ type: 'user', session_id: this.sessionId, parent_tool_use_id: null, uuid: randomUUID(),
      message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: id, content: 'ok' }] } });
  }

  /** Claude Code says whether it is compacting (its `status` message). */
  compactingNow(on: boolean) {
    this.compacting = on;
    this.emit({ type: 'system', subtype: 'status', session_id: this.sessionId, uuid: randomUUID(), status: on ? 'compacting' : null });
  }

  /** Claude Code compacted the conversation (its `compact_boundary`). */
  compacted(pre: number, post: number) {
    this.emit({ type: 'system', subtype: 'compact_boundary', session_id: this.sessionId, uuid: randomUUID(),
      compact_metadata: { trigger: 'manual', pre_tokens: pre, post_tokens: post } });
  }

  /** The turn fails at the provider (rate limit, overload): a result with is_error, nobody answered. */
  apiError() { this.finish('success', true); }

  /** Claude Code refused the model (`model_not_found`): its error message, then the failed turn. */
  modelNotFound() {
    this.emit({ type: 'assistant', session_id: this.sessionId, parent_tool_use_id: null, uuid: randomUUID(), error: 'model_not_found',
      message: { role: 'assistant', content: [{ type: 'text', text: 'API Error: 404 model not found' }] } });
    this.finish('success', true);
  }

  /** A success with no model turn: after a cancelled `/compact`, or right after a resume. */
  emptyResult() {
    this.emit({ type: 'result', subtype: 'success', session_id: this.sessionId, total_cost_usd: this.total, num_turns: 0,
      duration_ms: 28, is_error: false, queued_turn_count: 0, result: '' });
  }

  /** A zeroed result (a failed start), then the process exits. */
  zeroed(reason = 'config_file_invalid') {
    this.emit({ type: 'result', subtype: 'error_during_execution', session_id: this.sessionId, total_cost_usd: 0,
      num_turns: 0, duration_ms: 0, is_error: true, startup_failure_reason: reason, errors: ['bad'] });
    this.fail('startup failure');
  }

  setTasks(tasks: { task_id: string; description: string }[], how: 'completed' | 'stopped' = 'completed') {
    const gone = this.tasks.filter(t => !tasks.some(n => n.task_id === t.task_id));
    this.tasks = tasks;
    for (const t of gone) this.emit({ type: 'system', subtype: 'task_notification', session_id: this.sessionId, uuid: randomUUID(),
      task_id: t.task_id, status: how, summary: t.description, output_file: '' });
    this.emit({ type: 'system', subtype: 'background_tasks_changed', session_id: this.sessionId, tasks });
    if (gone.length && !tasks.length && !this.turn) this.works(false);
  }

  /** The last background task ends and wakes a turn, which no message starts; the session never rests between. */
  wakes() {
    this.turn = true;
    this.turnNo++;
    this.setTasks([]);
    this.emit({ type: 'assistant', session_id: this.sessionId, message: { content: [] }, parent_tool_use_id: null });
  }

  rateLimited(resetsAt?: number) {
    this.emit({ type: 'rate_limit_event', session_id: this.sessionId, rate_limit_info: { status: 'rejected', resetsAt } });
  }

  crash() { this.fail('process exited with code 1'); }

  // Query surface the host uses
  async interrupt() {
    this.interrupts++;
    if (this.ctl.hangControl) return new Promise<never>(() => {});
    if (this.ctl.lateInterrupt) return { still_queued: this.unread.map(s => s.uuid) };   // the turn ends later
    const still = this.unread.map(s => s.uuid);
    if (this.turn) this.finish('error_during_execution');
    return { still_queued: still };
  }
  async backgroundTasks(id: string) {
    const moved = this.running.has(id);
    if (moved) { this.moved.push(id); this.toolEnds(id); }
    return moved;
  }
  async stopTask(id: string) {
    if (this.ctl.hangControl) return new Promise<never>(() => {});
    this.stopped.push(id);
    this.setTasks(this.tasks.filter(t => t.task_id !== id), 'stopped');
  }
  /** What the host changed in the running session (`setModel`, `applyFlagSettings`, `setMcpServers`, `reconnectMcpServer`). */
  readonly live: [string, unknown][] = [];
  private async change(what: string, value: unknown) {
    if (this.ctl.refuseLive) throw new Error('refused');
    this.live.push([what, value]);
  }
  setModel(model?: string) { return this.change('model', model); }
  applyFlagSettings(settings: unknown) { return this.change('settings', settings); }
  async setMcpServers(servers: unknown) { await this.change('servers', servers); return { added: [], removed: [], errors: this.ctl.mcpErrors }; }
  reconnectMcpServer(name: string) { return this.change('reconnect', name); }
  close() { this.closed = true; this.out.end(); }

  async *[Symbol.asyncIterator]() {
    for await (const m of this.out) {
      if (m.__error) throw new Error(m.__error);
      yield m;
    }
  }
}

export class StubClaude {
  queries: StubQuery[] = [];
  /** Turns end only when the test says so (`finish()`). */
  manual = false;
  /** Claude Code says what becomes of each message. */
  frames = true;
  /** A turn shows nothing until its first tool call or result: the model thinks first. */
  silent = false;
  /** interrupt() and stopTask() never answer. */
  hangControl = false;
  /** interrupt() answers at once but the turn goes on (it ends at the next finish()). */
  lateInterrupt = false;
  /** Claude Code refuses every change to a running session. */
  refuseLive = false;
  /** What `setMcpServers` answers as `errors`: a failed connection is no exception. */
  mcpErrors: Record<string, string> = {};
  costPerTurn = 0.01;
  /** What a turn does before it ends (none: it ends after 5 ms, having done nothing). */
  turn?: TurnFn;

  fn = (p: { prompt: AsyncIterable<SDKUserMessage>; options: Options }) => {
    const q = new StubQuery(p.options, p.prompt, this);
    this.queries.push(q);
    return q as any;
  };

  /** The queries started for a mind (by its working directory). */
  of(mind: string) { return this.queries.filter(q => q.options.cwd?.endsWith(path.join('minds', mind, 'work'))); }
  last(mind: string) { const qs = this.of(mind); return qs[qs.length - 1]; }
  live() { return this.queries.filter(q => !q.closed && !q.out.done); }
}

/** What a stub turn says: the deliveries it read, those handed over again after a restart apart. The load gate's
 * scorer reads this back (tools/live/gate.py) to count a delivery answered twice. */
export function stubReply(read: { delivery: string; redelivered: boolean }[]): string {
  return 'stub ' + JSON.stringify({ read: read.map(r => r.delivery), redelivered: read.filter(r => r.redelivered).map(r => r.delivery) });
}

/** POST one MCP request, as Claude Code's HTTP client does (no session: the mod's endpoint is stateless). */
export type McpPost = (url: string, headers: Record<string, string>, body: unknown) => Promise<{ status: number; json: any }>;

const fetchPost: McpPost = async (url, headers, body) => {
  const r = await fetch(url, {
    method: 'POST', body: JSON.stringify(body), signal: AbortSignal.timeout(30_000),
    headers: { ...headers, 'content-type': 'application/json', accept: 'application/json, text/event-stream' },
  });
  return { status: r.status, json: await r.json().catch(() => null) };
};

/**
 * The load gate's turn: after `delayMs` (the model's think time, fixed so the gate measures everything but the
 * model), one `say` through the mind's own MCP server (`almighty`, the mind's token) with one line to each person
 * whose line the turn read. Notes and stop lines get no answer. A call is sent again only when it certainly did not
 * run (the bridge was busy: 503 or 429 before any work, or the connection was refused): a second `say` of one
 * delivery would read as a double answer. Any other failure is told on the process's stderr (the host's log) and
 * the turn ends: that line counts as lost.
 */
export function sayTurn(delayMs: number, post: McpPost = fetchPost): TurnFn {
  let id = 0;
  return async (q, read) => {
    await new Promise(r => setTimeout(r, delayMs));
    const by = new Map<string, { delivery: string; redelivered: boolean }[]>();
    for (const s of read) {
      if (s.origin?.kind !== 'human') continue;
      // One person's lines handed over together (the quiet window) are one message, one envelope per line.
      for (const text of s.text.split(/\n(?=\[player )/)) {
        const h = readHead(text);
        if (!h || h.kind !== 'player' || !h.name) continue;
        by.set(h.name, [...(by.get(h.name) ?? []), { delivery: h.delivery, redelivered: h.redelivered }]);
      }
    }
    if (!by.size) return;
    const server = q.options.mcpServers?.almighty as { url: string; headers?: Record<string, string> } | undefined;
    if (!server?.url) throw new Error('no almighty MCP server in the session options');
    const deliveries = [...by].map(([name, rs]) => ({ to: `to/${name}`, text: stubReply(rs) }));
    let last = '';
    for (let attempt = 0; attempt < 3; attempt++) {
      if (attempt) await new Promise(r => setTimeout(r, 500 * attempt));
      try {
        const r = await post(server.url, server.headers ?? {}, {
          jsonrpc: '2.0', id: ++id, method: 'tools/call', params: { name: 'say', arguments: { deliveries } },
        });
        if (r.status === 200 && r.json?.result && !r.json.result.isError) return;
        last = `HTTP ${r.status}: ${JSON.stringify(r.json?.error ?? r.json?.result ?? null).slice(0, 300)}`;
        if (r.status !== 503 && r.status !== 429) break;   // it may have run, or it was refused: never twice
      } catch (e) {
        last = String((e as Error).message ?? e);
        const code = ((e as { cause?: { code?: string } }).cause?.code) ?? (e as { code?: string }).code;
        if (code !== 'ECONNREFUSED') break;   // a timeout or a cut connection may have run the call
      }
    }
    throw new Error(`say failed: ${last}`);
  };
}

/** The stub every mind runs on with `stub_claude` set: no cost, `sayTurn` after that many milliseconds. */
export function stubClaude(delayMs: number): StubClaude {
  const c = new StubClaude();
  c.costPerTurn = 0;
  c.turn = sayTurn(delayMs);
  return c;
}
