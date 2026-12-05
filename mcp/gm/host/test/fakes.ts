// Test doubles: a fake bridge (a real HTTP server speaking the host protocol, so the real Bridge client is exercised)
// and a fake Claude Code (a Query that answers turns, reports background tasks and honours interrupt and stopTask).
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import type { Options, SDKUserMessage } from '@anthropic-ai/claude-agent-sdk';
import type { Item, MindInfo } from '../src/protocol.js';

export interface Call { method: string; params: any }

export class FakeBridge {
  url = '';
  calls: Call[] = [];
  minds: MindInfo[] = [];
  base = 'BASE INSTRUCTION';
  /** Every item ever queued, with its seq; host.poll returns those after `after`. */
  log: { seq: number; item: Item }[] = [];
  /** Items the mod hands out again after `host.minds` (unacked deliveries, unconfirmed stops). */
  redeliver: Item[] = [];
  down = false;
  /** Methods answered with an error (recorded all the same). */
  refuse = new Set<string>();
  private seq = 0;
  private waiters: (() => void)[] = [];
  private server = http.createServer((req, res) => this.serve(req, res));

  async start() {
    await new Promise<void>(r => this.server.listen(0, '127.0.0.1', r));
    this.url = `http://127.0.0.1:${(this.server.address() as AddressInfo).port}`;
    return this;
  }

  async close() {
    for (const w of this.waiters.splice(0)) w();
    this.server.closeAllConnections();
    await new Promise<void>(r => this.server.close(() => r()));
  }

  push(...items: Item[]) {
    for (const item of items) this.log.push({ seq: ++this.seq, item });
    for (const w of this.waiters.splice(0)) w();
  }

  of(method: string) { return this.calls.filter(c => c.method === method).map(c => c.params); }

  private async serve(req: http.IncomingMessage, res: http.ServerResponse) {
    let body = '';
    for await (const c of req) body += c;
    if (this.down) { res.destroy(); return; }
    const { method, params } = JSON.parse(body);
    if (req.headers.authorization !== 'Bearer host-token') return this.reply(res, 401, { ok: false, error: { code: 'auth', message: 'no' } });
    this.calls.push({ method, params });
    if (this.refuse.has(method)) return this.reply(res, 503, { ok: false, error: { code: 'busy', message: 'refused' } });
    const ok = (result: unknown) => this.reply(res, 200, { ok: true, result });
    switch (method) {
      case 'host.poll': {
        const after = params.after ?? 0;
        const ready = () => this.log.some(e => e.seq > after);
        if (!ready()) {
          await new Promise<void>(r => {
            const t = setTimeout(r, (params.wait ?? 0) * 1000);
            this.waiters.push(() => { clearTimeout(t); r(); });
          });
        }
        const items = this.log.filter(e => e.seq > after);
        return ok({ next: items.length ? items[items.length - 1].seq : after, items: items.map(e => e.item) });
      }
      case 'host.minds': {
        const again = this.redeliver.splice(0);
        if (again.length) setTimeout(() => this.push(...again), 10);
        return ok(this.minds);
      }
      case 'file':
        return ok({ text: this.base, version: 'v1' });
      default:
        return ok({});
    }
  }

  private reply(res: http.ServerResponse, status: number, body: unknown) {
    res.writeHead(status, { 'content-type': 'application/json' });
    res.end(JSON.stringify(body));
  }
}

/** A user message as the fake Claude Code saw it. */
export interface Seen { text: string; uuid: string; priority?: string; origin?: any }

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

let sessions = 0;
/** Saved cost totals per session (Claude Code's transcript keeps the running total across resumes). */
export const savedTotals = new Map<string, number>();
/** Sessions whose transcript is gone (resume fails). */
export const lostSessions = new Set<string>();

export class FakeQuery {
  out = new Channel<any>();
  seen: Seen[] = [];
  /** Waiting for a new turn (notes, and anything that arrived after an interrupt). */
  unread: Seen[] = [];
  /** Read by the running turn (what started it, and people's lines folded in at a tool boundary). */
  turnRead: Seen[] = [];
  tasks: { task_id: string; description: string }[] = [];
  interrupts = 0;
  stopped: string[] = [];
  closed = false;
  sessionId = '';
  total = 0;
  turn = false;
  private timer?: NodeJS.Timeout;

  constructor(public options: Options, prompt: AsyncIterable<SDKUserMessage>, public ctl: FakeClaude) {
    if (options.resume && lostSessions.has(options.resume)) {
      queueMicrotask(() => this.fail('No conversation found with session ID'));
      return;
    }
    this.sessionId = options.resume ?? `sess-${++sessions}`;
    this.total = savedTotals.get(this.sessionId) ?? 0;
    void (async () => {
      for await (const m of prompt) {
        const content = m.message.content;
        const s: Seen = { text: typeof content === 'string' ? content : JSON.stringify(content), uuid: m.uuid!, priority: m.priority, origin: m.origin };
        if (!this.seen.length) this.emit({ type: 'system', subtype: 'init', session_id: this.sessionId, model: options.model, tools: [], mcp_servers: [], plugins: [] });
        this.seen.push(s);
        if (!this.turn) { this.unread.push(s); this.startTurn(); }
        else if (s.origin?.kind === 'human') this.turnRead.push(s);   // `next`: folded in at a tool boundary
        else this.unread.push(s);                                       // `later`: waits for a new turn
      }
    })();
  }

  private emit(m: any) { if (!this.closed) this.out.put(m); }
  private fail(msg: string) { this.out.put({ __error: msg }); this.out.end(); }

  private startTurn() {
    if (this.turn || !this.unread.length) return;
    this.turn = true;
    this.turnRead = this.unread.splice(0);
    this.emit({ type: 'assistant', session_id: this.sessionId, message: { content: [] }, parent_tool_use_id: null });
    if (!this.ctl.manual) {
      clearTimeout(this.timer);
      this.timer = setTimeout(() => this.finish(), 5);
    }
  }

  /** End the running turn. Claude Code echoes the uuids of people's lines; a note (scheduled run) is not echoed. */
  finish(subtype: 'success' | 'error_during_execution' = 'success', isError = subtype !== 'success') {
    if (!this.turn) return;
    const read = this.turnRead.splice(0);
    this.turn = false;
    this.total += this.ctl.costPerTurn;
    savedTotals.set(this.sessionId, this.total);
    const echoed = read.filter(s => s.origin?.kind === 'human').map(s => s.uuid);
    this.emit({
      type: 'result', subtype, session_id: this.sessionId, total_cost_usd: this.total, num_turns: 1, duration_ms: 1,
      is_error: isError, queued_turn_count: this.unread.length, result: isError ? 'API Error: 529 overloaded' : 'ok',
      ...(echoed.length ? { user_message_uuids: echoed, user_message_uuid: echoed[echoed.length - 1] } : {}),
    });
    this.startTurn();
  }

  /** The turn fails at the provider (rate limit, overload): a result with is_error, nobody answered. */
  apiError() { this.finish('success', true); }

  /** A zeroed result (a failed start), then the process exits. */
  zeroed() {
    this.emit({ type: 'result', subtype: 'error_during_execution', session_id: this.sessionId, total_cost_usd: 0,
      num_turns: 0, duration_ms: 0, is_error: true, startup_failure_reason: 'config_file_invalid', errors: ['bad'] });
    this.fail('startup failure');
  }

  setTasks(tasks: { task_id: string; description: string }[]) {
    this.tasks = tasks;
    this.emit({ type: 'system', subtype: 'background_tasks_changed', session_id: this.sessionId, tasks });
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
  async stopTask(id: string) {
    if (this.ctl.hangControl) return new Promise<never>(() => {});
    this.stopped.push(id);
    this.setTasks(this.tasks.filter(t => t.task_id !== id));
  }
  close() { this.closed = true; this.out.end(); }

  async *[Symbol.asyncIterator]() {
    for await (const m of this.out) {
      if (m.__error) throw new Error(m.__error);
      yield m;
    }
  }
}

export class FakeClaude {
  queries: FakeQuery[] = [];
  /** Turns end only when the test says so (`finish()`). */
  manual = false;
  /** interrupt() and stopTask() never answer. */
  hangControl = false;
  /** interrupt() answers at once but the turn goes on (it ends at the next finish()). */
  lateInterrupt = false;
  costPerTurn = 0.01;

  fn = (p: { prompt: AsyncIterable<SDKUserMessage>; options: Options }) => {
    const q = new FakeQuery(p.options, p.prompt, this);
    this.queries.push(q);
    return q as any;
  };

  /** The queries started for a mind (by its working directory). */
  of(mind: string) { return this.queries.filter(q => q.options.cwd?.endsWith(`/minds/${mind}`)); }
  last(mind: string) { const qs = this.of(mind); return qs[qs.length - 1]; }
  live() { return this.queries.filter(q => !q.closed && !q.out.done); }
}

export async function waitFor(cond: () => unknown, what = 'condition', ms = 3000) {
  const t0 = Date.now();
  for (;;) {
    if (cond()) return;
    if (Date.now() - t0 > ms) throw new Error(`timed out waiting for ${what}`);
    await new Promise(r => setTimeout(r, 5));
  }
}
