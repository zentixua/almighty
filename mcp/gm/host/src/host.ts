// The GM host: the mod's host protocol (C5) on one side, one Claude Code session per mind on the other. The mod owns
// routing, scopes, files, the fence and every inbox; the host only keeps processes: it starts, parks and resumes
// them, hands each delivery to its mind's session, says when the turn that read it ended (ack), what runs in the
// background and what it cost (report), and carries out a stop (interrupt, stopTask, the stop line, stopped).
import { randomUUID } from 'node:crypto';
import type { SDKResultMessage } from '@anthropic-ai/claude-agent-sdk';
import { Budget } from './budget.js';
import type { Config } from './config.js';
import { clock, compactMessage, deliveryMessage, hostText, humanMessage, noteMessage, stopText, type Clock } from './envelope.js';
import { Mind, type MindEvents, type Pending, type QueryFn } from './mind.js';
import type { Delivery, HostApi, Item, LimitReason, MindInfo, Stop, Task } from './protocol.js';
import type { Store } from './state.js';

const sleep = (ms: number) => new Promise<void>(r => setTimeout(r, ms));
/** Delivery ids acked in this process, kept to answer a duplicate with the ack again (bounded). */
const RECENT = 5000;
/** A mind whose process failed this many times in a row is reported (`host.limit failed`). */
const FAILURES_TOLD = 3;

export class Host implements MindEvents {
  readonly minds = new Map<string, Mind>();
  /** Minds with something to read and no room under max_live, first come first served. */
  readonly waiting: string[] = [];
  private budget: Budget;
  private modelLimitUntil = 0;
  private told = new Set<string>();
  private recent = new Set<string>();
  private baseText?: string;
  private stopping = false;
  private gap = false;
  private timers = new Set<NodeJS.Timeout>();
  private reports = new Map<string, Promise<void>>();
  /** Stops whose line was read, per mind, waiting for everything handed over before them to be read too. */
  private readStops = new Map<string, Pending[]>();
  /** Stops being confirmed (`host.stopped` until the mod accepts it). */
  private confirming = new Set<string>();
  private at: Clock;

  constructor(private cfg: Config, private api: HostApi, private queryFn: QueryFn, private store: Store,
              private now: () => number = Date.now) {
    this.budget = new Budget(cfg.budget_usd_per_hour, store.s.spend);
    this.at = clock(cfg.time_zone);
  }

  // ---- lifecycle -------------------------------------------------------------------------------------------------

  async run() {
    await this.recover();
    while (!this.stopping) await this.pollOnce();
  }

  /** Start or restart: the mod's live minds, and each mind told which background tasks the restart ended. Unacked
   * deliveries come back from the mod by themselves (it redelivers after `host.minds`). */
  async recover() {
    for (;;) {
      try {
        this.reconcile(await this.api.minds());
        break;
      } catch (e) {
        if (this.stopping) return;
        this.store.ev('minds_error', { err: String(e).slice(0, 300) });
        await sleep(2000);
      }
    }
    for (const m of this.minds.values()) {
      const st = this.store.mind(m.name);
      if (!m.info.session_id && st.session_id) this.call('session', () => this.api.session(m.name, st.session_id!));
      const lost = [...st.lost, ...st.tasks.filter(t => !st.lost.some(l => l.id === t.id))];
      if (!lost.length) continue;
      st.lost = lost;
      st.tasks = [];
      this.store.save();
      this.report(m);
      this.notice(m, 'restart', 'The host restarted and resumed this session.');
    }
    // Stops not yet confirmed before the restart: confirm those already read, hand the others over again.
    for (const rec of Object.values(this.store.s.stops)) {
      if (rec.read || !this.minds.has(rec.stop.mind)) this.confirmStop(rec.stop.mind, rec.stop.stop);
      else await this.stop(rec.stop, true);
    }
    if (this.hold() === 'budget') this.release(this.budget.freeAt(this.now()));
  }

  async shutdown() {
    this.stopping = true;
    for (const t of this.timers) clearTimeout(t);
    for (const m of this.minds.values()) m.close();
    await Promise.allSettled(this.reports.values());
    this.store.save();
  }

  async pollOnce() {
    let r;
    try {
      r = await this.api.poll(this.store.s.cursor, this.cfg.poll_wait_s);
    } catch (e) {
      if (this.stopping) return;
      this.store.ev('poll_error', { err: String(e).slice(0, 300) });
      this.gap = true;
      await sleep(2000);
      return;
    }
    if (this.gap) {
      try {
        await this.afterGap();
        this.gap = false;
      } catch (e) {
        this.store.ev('minds_error', { err: String(e).slice(0, 300) });
        return;
      }
    }
    for (const item of r.items) {
      try {
        await this.handle(item);
      } catch (e) {
        this.store.ev('item_error', { item: item.kind, mind: (item as { mind?: string }).mind, err: String(e).slice(0, 300) });
      }
    }
    this.store.s.cursor = r.next;
    this.store.save();
  }

  /** The bridge was unreachable (often a server restart): read the minds again and give every live process a fresh
   * start once it is idle, so its MCP connection is new. */
  private async afterGap() {
    this.reconcile(await this.api.minds());
    for (const m of this.minds.values()) {
      if (m.state === 'down') continue;
      m.needsRestart = true;
      this.afterIdle(m);
    }
  }

  // ---- items -----------------------------------------------------------------------------------------------------

  async handle(item: Item) {
    switch (item.kind) {
      case 'open':
        this.register(item);
        break;
      case 'set': {
        const m = await this.mindFor(item.mind);
        if (m) this.update(m, item);
        break;
      }
      case 'close':
        this.closeMind(item.mind, item.reason);
        break;
      case 'line':
      case 'note':
        await this.deliver(item);
        break;
      case 'stop':
        await this.stop(item);
        break;
      default:
        this.store.ev('unknown_item', { item: (item as { kind?: string }).kind });
    }
  }

  private reconcile(infos: MindInfo[]) {
    const live = new Set(infos.map(i => i.name));
    for (const name of [...this.minds.keys()]) if (!live.has(name)) this.closeMind(name, 'not live in the mod');
    for (const name of Object.keys(this.store.s.minds)) if (!live.has(name)) this.store.forget(name);
    for (const info of infos) this.register(info);
  }

  private register(info: MindInfo) {
    const m = this.minds.get(info.name);
    if (m) return this.update(m, info);
    this.minds.set(info.name, new Mind({ ...info }, this.cfg, this.store, this.queryFn, this));
    this.store.ev('mind_open', { mind: info.name, model: info.model ?? null, scope: info.scope ?? null });
  }

  private update(m: Mind, fields: Partial<MindInfo>) {
    let restart = false;
    for (const k of ['brief', 'model', 'effort', 'token'] as const) {
      if (fields[k] !== undefined && fields[k] !== m.info[k]) {
        (m.info as unknown as Record<string, unknown>)[k] = fields[k];
        restart = true;
      }
    }
    for (const k of ['drop', 'delivery', 'batch_s', 'scope'] as const)
      if (fields[k] !== undefined) (m.info as unknown as Record<string, unknown>)[k] = fields[k];
    if (fields.session_id && !m.info.session_id) m.info.session_id = fields.session_id;
    if (restart && m.state !== 'down') {
      m.needsRestart = true;
      this.afterIdle(m);
    }
  }

  private closeMind(name: string, reason?: string) {
    const m = this.minds.get(name);
    m?.close();
    this.minds.delete(name);
    this.store.forget(name);
    this.readStops.delete(name);
    // A closed mind has nothing left to fence.
    for (const rec of Object.values(this.store.s.stops)) if (rec.stop.mind === name) this.confirmStop(name, rec.stop.stop);
    this.dropWaiting(name);
    this.store.ev('mind_close', { mind: name, reason: reason ?? null });
    this.drain();
  }

  /** A mind the host has not heard of yet (an item raced its `open`): ask the mod once. */
  private async mindFor(name: string): Promise<Mind | undefined> {
    if (!this.minds.has(name)) {
      try {
        for (const info of await this.api.minds()) if (info.name === name) this.register(info);
      } catch (e) {
        this.store.ev('minds_error', { err: String(e).slice(0, 300) });
      }
    }
    const m = this.minds.get(name);
    if (!m) this.store.ev('unknown_mind', { mind: name });
    return m;
  }

  private async deliver(d: Delivery) {
    const key = `${d.mind}/${d.delivery}`;
    if (this.recent.has(key)) {
      // Already read and acked here; the ack did not reach the mod (it redelivered): say it again.
      this.ack(d.mind, d.delivery);
      return;
    }
    const m = await this.mindFor(d.mind);
    if (!m) return;
    const held = (p: Pending) => p.kind === 'delivery' && p.id === d.delivery;
    if (m.backlog.some(held) || [...m.outstanding.values()].some(held)) return;
    this.store.ev('deliver', { mind: m.name, delivery: d.delivery, item: d.kind, source: d.source, redelivered: !!d.redelivered });
    this.enqueue(m, { kind: 'delivery', id: d.delivery, msg: deliveryMessage(d, this.at) });
  }

  /** `/gm stop` reaching this mind (C5 `stop`; round 3 §5): the mod has fenced it and turned its work off. Interrupt
   * the turn, stop every background task, hand over the stop line after everything delivered before it, and say
   * `host.stopped` when the turn that read the stop line ends (the fence lifts). */
  private async stop(s: Stop, again = false) {
    const key = `${s.mind}/${s.stop}`;
    if (this.store.s.stops[key]?.read || this.confirming.has(key) || this.recent.has(`stop:${key}`)) {
      return this.confirmStop(s.mind, s.stop);
    }
    const m = await this.mindFor(s.mind);
    if (!m) return this.confirmStop(s.mind, s.stop);
    const mine = (p: Pending) => p.kind === 'stop' && p.id === s.stop;
    if (m.backlog.some(mine) || [...m.outstanding.values()].some(mine) || (this.readStops.get(m.name) ?? []).some(mine)) return;
    if (this.store.s.stops[key] && !again) return;   // the mod re-sent a stop this host still holds
    // Kept until the mod accepts host.stopped: a host restart hands the stop over again (recover).
    this.store.s.stops[key] = { stop: s };
    this.store.save();
    const t0 = this.now();
    let tasks: Task[];
    if (m.state === 'down') {
      tasks = this.store.mind(m.name).lost;
    } else {
      const interrupted = await m.interrupt();
      const stopped = interrupted ? await m.stopTasks() : { tasks: [...m.tasks], ok: false };
      tasks = stopped.tasks;
      // Claude Code did not answer in time: end the process (its tasks end with it); the stop line resumes it.
      if (!interrupted || !stopped.ok) m.kill();
    }
    this.store.ev('stop', { mind: m.name, stop: s.stop, by: s.by ?? null, tasks, ms: this.now() - t0 });
    if (m.state === 'down' && !m.sessionId && !m.backlog.length) {
      // Never ran and nothing to read: nothing to interrupt, nobody to tell.
      return this.confirmStop(m.name, s.stop);
    }
    // Everything handed over before the stop (the interrupt's still_queued included) is read before it is confirmed.
    const before = new Set<Pending>([...m.outstanding.values(), ...m.backlog]);
    this.enqueue(m, {
      kind: 'stop', id: s.stop, before, msg: humanMessage(stopText(s, tasks.map(t => t.description), this.at)),
    }, true);
  }

  /** Stops whose line was read: confirmed once nothing handed over before them is still unread. */
  private checkStops(m: Mind) {
    const read = this.readStops.get(m.name);
    if (!read?.length) return;
    const pending = new Set<Pending>([...m.outstanding.values(), ...m.backlog]);
    const left = read.filter(p => [...(p.before ?? [])].some(b => pending.has(b)));
    for (const p of read) if (!left.includes(p)) this.confirmStop(m.name, p.id);
    this.readStops.set(m.name, left);
  }

  /** `host.stopped`, retried until the mod accepts it (the fence holds until then). */
  private confirmStop(mind: string, stop: string) {
    const key = `${mind}/${stop}`;
    const rec = this.store.s.stops[key];
    if (rec && !rec.read) { rec.read = true; this.store.save(); }
    if (this.confirming.has(key)) return;
    this.confirming.add(key);
    void (async () => {
      for (let i = 0; !this.stopping; i++) {
        try {
          await this.api.stopped(mind, stop);
          delete this.store.s.stops[key];
          this.store.save();
          this.remember(`stop:${key}`);
          this.store.ev('stopped', { mind, stop });
          break;
        } catch (e) {
          this.store.ev('stopped_error', { mind, stop, err: String(e).slice(0, 300) });
          await sleep(Math.min(60_000, 500 * 2 ** i));
        }
      }
      this.confirming.delete(key);
    })();
  }

  private notice(m: Mind, reason: string, text: string) {
    const lost = this.store.mind(m.name).lost;
    const body = `${text} ${lost.length
      ? `Background tasks that were running are gone, not finished: ${lost.map(t => t.description).join('; ')}. ` +
        'Tell the people they concern what stopped, and continue only what was asked and not cancelled.'
      : 'No background task was running.'}`;
    m.backlog.push({ kind: 'notice', id: reason, msg: noteMessage(hostText(body, this.now(), this.at), reason) });
    this.pump(m);
  }

  /** Claude Code's `/compact` for a mind (the local control socket, `control.ts`): handed over like a note, after
   * what the mind already holds; a parked mind is resumed for it. False for a mind the host does not know. */
  compact(name: string): boolean {
    const m = this.minds.get(name);
    if (!m || m.closed) return false;
    this.store.ev('compact_request', { mind: name });
    this.enqueue(m, { kind: 'control', id: 'compact', msg: compactMessage() });
    return true;
  }

  // ---- handing over ----------------------------------------------------------------------------------------------

  private enqueue(m: Mind, p: Pending, force = false) {
    m.backlog.push(p);
    this.pump(m, force);
  }

  /** Hand a mind's backlog to its session: start the process when there is room (parking an idle one past
   * max_live), unless the hourly budget or the provider's limit holds new turns. `force` (a stop) passes every hold. */
  private pump(m: Mind, force = false) {
    if (m.closed || this.stopping || !m.backlog.length) return;
    if (m.retryAt > this.now()) return;   // after a failure: the retry timer hands it over
    // A stop line waiting (after a crash, say) passes every hold: until it is read the mind stays fenced.
    force ||= m.backlog.some(p => p.kind === 'stop');
    if (!force) {
      const hold = this.hold();
      if (hold) return this.tell(hold, m);
    }
    if (m.state === 'down') {
      if (!force && !this.room(m)) {
        if (!this.waiting.includes(m.name)) this.waiting.push(m.name);
        return this.tell('limit', m);
      }
      this.dropWaiting(m.name);
      this.told.delete(`limit:${m.name}`);
      m.state = 'starting';
      void this.startMind(m);
    }
    m.push(m.backlog.splice(0));
  }

  private async startMind(m: Mind) {
    let base: string;
    try {
      base = this.baseText = await this.api.base();
    } catch (e) {
      if (!this.baseText) {
        this.store.ev('base_error', { err: String(e).slice(0, 300) });
        m.abort(`the base instruction is unreadable: ${String(e).slice(0, 200)}`);
        return;
      }
      base = this.baseText;
    }
    if (m.state !== 'starting' || m.closed) return;
    m.start(base);
  }

  /** Room for one more live process: under max_live, or after parking the least recently used idle mind. */
  private room(m: Mind): boolean {
    if (this.cfg.max_live <= 0) return true;
    const live = [...this.minds.values()].filter(x => x !== m && x.state !== 'down');
    if (live.length < this.cfg.max_live) return true;
    const idle = live.filter(x => x.state === 'live' && x.idle && !x.tasks.length && !x.backlog.length)
      .sort((a, b) => a.lastUsed - b.lastUsed);
    if (!idle.length) return false;
    idle[0].park();
    return true;
  }

  private drain() {
    for (const name of [...this.waiting]) {
      const m = this.minds.get(name);
      if (!m || m.closed || m.state !== 'down' || !m.backlog.length) {
        this.dropWaiting(name);
        continue;
      }
      this.pump(m);
      if (m.state === 'down') break;
    }
  }

  private dropWaiting(name: string) {
    const i = this.waiting.indexOf(name);
    if (i >= 0) this.waiting.splice(i, 1);
  }

  /** A mind with no turn and no task: restart it if its options changed, hand over what waits, make room. */
  private afterIdle(m: Mind) {
    if (m.state === 'live' && m.idle && !m.tasks.length && m.needsRestart) m.park();
    this.pump(m);
    this.drain();
  }

  // ---- holds: the hourly budget and the provider's limit --------------------------------------------------------

  private hold(): LimitReason | undefined {
    const now = this.now();
    if (this.budget.exceeded(now)) return 'budget';
    if (this.modelLimitUntil > now) return 'model_limit';
    return undefined;
  }

  /** `host.limit` once per mind and hold (the mod tells the waiting person which limit and their place). */
  private tell(reason: LimitReason, m?: Mind, detail?: string) {
    const key = `${reason}:${m?.name ?? ''}`;
    if (this.told.has(key)) return;
    this.told.add(key);
    this.store.ev('limit', { reason, mind: m?.name ?? null, detail: detail ?? null });
    this.call('limit', () => this.api.limit(reason, m?.name, detail));
  }

  private release(at: number) {
    const t = setTimeout(() => {
      this.timers.delete(t);
      const hold = this.hold();
      if (hold) return this.release(hold === 'budget' ? this.budget.freeAt(this.now()) : this.modelLimitUntil);
      for (const k of [...this.told]) if (!k.startsWith('limit:')) this.told.delete(k);
      for (const m of this.minds.values()) this.pump(m);
      this.drain();
    }, Math.max(0, at - this.now()) + 50);
    this.timers.add(t);
  }

  private overBudget() {
    this.tell('budget');
    // Reached: no new turn starts, and what runs in the background is stopped (round 3 §2.3.6).
    for (const m of this.minds.values()) void m.stopTasks();
    this.release(this.budget.freeAt(this.now()));
  }

  // ---- what the sessions say (MindEvents) ------------------------------------------------------------------------

  session(m: Mind, sessionId: string) {
    this.store.ev('session', { mind: m.name, session: sessionId });
    this.call('session', () => this.api.session(m.name, sessionId));
  }

  tasks(m: Mind, tasks: Task[]) {
    this.store.ev('tasks', { mind: m.name, tasks });
    this.report(m);
    if (!tasks.length) this.afterIdle(m);
  }

  result(m: Mind, consumed: Pending[], spendUsd: number, r: SDKResultMessage) {
    const st = this.store.mind(m.name);
    this.told.delete(`failed:${m.name}`);
    for (const p of consumed) {
      if (p.kind === 'delivery') this.ack(m.name, p.id);
      else if (p.kind === 'stop') this.readStops.set(m.name, [...(this.readStops.get(m.name) ?? []), p]);
      else if (p.kind === 'notice') st.lost = [];
    }
    this.checkStops(m);
    this.spent(m, spendUsd, consumed, r);
    this.afterIdle(m);
  }

  failedTurn(m: Mind, consumed: Pending[], spendUsd: number, r: SDKResultMessage) {
    // Nothing is acked or confirmed: what the turn read goes in again (with a new uuid: Claude Code has seen the old
    // one) after a pause; the mod would redeliver it at a restart anyway.
    for (const p of consumed) {
      p.msg = { ...p.msg, uuid: randomUUID() };
      p.sent = false;
      p.echoed = false;
    }
    m.backlog.unshift(...consumed);
    this.spent(m, spendUsd, consumed, r);
    this.retryLater(m, 'result' in r ? r.result.slice(0, 300) : r.subtype);
  }

  private spent(m: Mind, spendUsd: number, consumed: Pending[], r: SDKResultMessage) {
    const st = this.store.mind(m.name);
    const wasOver = this.budget.exceeded(this.now());
    if (spendUsd > 0) {
      st.unreported_usd += spendUsd;
      this.budget.add(this.now(), spendUsd);
    }
    this.store.save();
    this.store.ev('result', {
      mind: m.name, subtype: r.subtype, is_error: r.is_error, read: consumed.map(p => `${p.kind}:${p.id}`),
      spend_usd: spendUsd, cost_total: r.total_cost_usd, turns: r.num_turns, ms: r.duration_ms,
    });
    this.report(m);
    if (!wasOver && this.budget.exceeded(this.now())) this.overBudget();
  }

  /** After a failure: the mod hears at the third in a row; the backlog goes in again after 1 s, doubling to 5 min. */
  private retryLater(m: Mind, error: string | undefined) {
    if (m.failures >= FAILURES_TOLD) this.tell('failed', m, error);
    const wait = Math.min(300_000, 1000 * 2 ** Math.min(Math.max(m.failures, 1) - 1, 9));
    m.retryAt = this.now() + wait;
    if (!this.stopping) {
      const t = setTimeout(() => { this.timers.delete(t); m.retryAt = 0; this.pump(m); this.drain(); }, wait);
      this.timers.add(t);
    }
  }

  modelLimit(m: Mind, until: number | undefined) {
    const t = until && until > this.now() ? until : this.now() + this.cfg.model_limit_pause_s * 1000;
    if (t > this.modelLimitUntil) {
      this.modelLimitUntil = t;
      this.release(t);
    }
    this.tell('model_limit', m);
  }

  ended(m: Mind, error: string | undefined) {
    const st = this.store.mind(m.name);
    m.failures++;
    this.store.ev('mind_end', { mind: m.name, error: error ?? null, failures: m.failures, lost: st.tasks });
    if (st.tasks.length) {
      st.lost.push(...st.tasks);
      st.tasks = [];
      this.store.save();
      this.report(m);
      m.backlog.push({
        kind: 'notice', id: 'crash',
        msg: noteMessage(hostText(`This session's process ended unexpectedly and was resumed. Background tasks that ` +
          `were running are gone, not finished: ${st.lost.map(t => t.description).join('; ')}. Tell the people ` +
          'they concern what stopped, and continue only what was asked and not cancelled.', this.now(), this.at), 'restart'),
      });
    }
    this.retryLater(m, error);
    this.drain();
  }

  // ---- calls to the mod ------------------------------------------------------------------------------------------

  private ack(mind: string, delivery: string) {
    this.remember(`${mind}/${delivery}`);
    this.call('ack', () => this.api.ack(mind, delivery));
  }

  private remember(key: string) {
    this.recent.add(key);
    if (this.recent.size > RECENT) this.recent.delete(this.recent.values().next().value!);
  }

  /** Live tasks and spend not yet reported, one report at a time per mind (spend is reported as differences). */
  private report(m: Mind) {
    const name = m.name;
    const next = (this.reports.get(name) ?? Promise.resolve()).then(async () => {
      if (!this.minds.has(name)) return;
      const st = this.store.mind(name);
      const usd = st.unreported_usd;
      try {
        await this.api.report(name, st.tasks, Math.round(usd * 1e6) / 1e6);
        st.unreported_usd = Math.max(0, st.unreported_usd - usd);
        this.store.save();
      } catch (e) {
        this.store.ev('report_error', { mind: name, err: String(e).slice(0, 300) });
      }
    });
    this.reports.set(name, next);
  }

  /** A protocol call that must reach the mod: retried a few times, logged when it never does. */
  private call(what: string, f: () => Promise<unknown>) {
    void (async () => {
      for (let i = 0; i < 4; i++) {
        try {
          await f();
          return;
        } catch (e) {
          if (i === 3 || this.stopping) {
            this.store.ev(`${what}_error`, { err: String(e).slice(0, 300) });
            return;
          }
          await sleep(500 * 4 ** i);
        }
      }
    })();
  }
}
