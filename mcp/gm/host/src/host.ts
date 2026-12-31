// The GM host: the mod's host protocol on one side, one Claude Code session per mind on the other. The mod owns
// routing, scopes, files, the fence and every inbox; the host only keeps processes: it starts, parks and resumes
// them, hands each delivery to its mind's session, says when the turn that read it ended (ack), what runs in the
// background and what it cost (report), and carries out a stop (interrupt, stopTask, the stop line, stopped).
import type { SDKResultMessage } from '@anthropic-ai/claude-agent-sdk';
import { refused, why } from './bridge.js';
import { Budget } from './budget.js';
import { Meter } from './meter.js';
import type { Usage } from './relay.js';
import { Folders } from './folders.js';
import type { Config } from './config.js';
import { clock, compactMessage, deliveryMessage, deliveryText, hostText, humanMessage, noteMessage, onlyChanges, stopText, type Clock } from './envelope.js';
import { boxes, boxMemoryFiles, boxProcesses, boxSpawner, diskBytes, overMemory, type BoxStart, type Egress, type Proc } from './box.js';
import { isNote, Mind, shapeOf, type MindEvents, type Pending, type QueryFn } from './mind.js';
import type { Delivery, EgressCount, HostApi, Item, LimitReason, MindInfo, Stop, Task } from './protocol.js';
import { Relay, type ModelAuth } from './relay.js';
import type { Store } from './state.js';

const sleep = (ms: number) => new Promise<void>(r => setTimeout(r, ms));
/** Delivery ids acked in this process, kept to answer a duplicate with the ack again (bounded). */
const RECENT = 5000;
/** A report the mod did not take is sent again after this long (its busy word must arrive). */
const REPORT_RETRY_MS = 2_000;
/** How long a stop waits for calls on their way, the longest pause before one is sent again (8 s) included; twice at most. */
const LAST_CALLS_MS = 10_000;
/** The host note that starts the turn again after the provider failed one (the lines stay in the session). */
const RETRY = 'retry';
/** The host's words about a copy of the conversation (`Mind.passOn`). */
const COPY = 'copy';
/** A provider's later end is told again only when it moves by more than this. */
const RETELL_MS = 60_000;
/** A mind whose process failed this many times in a row is reported (`host.limit failed`). */
const FAILURES_TOLD = 3;
/** How often memory (ms) and disk (ms) of live boxes are measured, and how often egress is reported. */
const MEM_EVERY_MS = 5000;
const DISK_EVERY_MS = 60_000;
const EGRESS_EVERY_MS = 60_000;
/** How long a closed mind's transcripts are kept unless the owner sets Claude Code's own `cleanupPeriodDays` (this is its
 * default), and how often older ones are looked for. */
const TRANSCRIPT_DAYS = 30;
const TRANSCRIPT_EVERY_MS = 3_600_000;
/** Distinct destinations kept per mind between reports (the rest are counted under "other"). */
const EGRESS_HOSTS = 64;

/** Whether this machine builds boxes (the probe, box.ts) and what a box needs from the host. */
export interface Boxes {
  ok: boolean;
  /** Why not, with the fix (the probe's first failed step). */
  reason?: string;
  /** The credential the relays add to model calls. */
  auth?: ModelAuth;
  /** What no box may read (`boxDenyRead`), the list the probe checked. */
  denyRead?: string[];
  /** Starts Claude Code in a box (tests replace it). */
  spawner?: (b: BoxStart) => NonNullable<import('@anthropic-ai/claude-agent-sdk').Options['spawnClaudeCodeProcess']>;
}

export class Host implements MindEvents {
  readonly minds = new Map<string, Mind>();
  /** Minds with something to read and no room under max_live, first come first served. */
  readonly waiting: string[] = [];
  private budget: Budget;
  private modelLimitUntil = 0;
  /** The provider named when its limit lifts (else modelLimitUntil is only the host's own pause). */
  private modelLimitKnown = false;
  private told = new Set<string>();
  /** Minds whose model the provider has not, until they get another: told once, though each turn meets it again. */
  private refusedModels = new Set<string>();
  /** Minds whose box was stopped over the disk cap: the bytes their folder held then, until it is back under the cap. */
  private diskHeld = new Map<string, number>();
  /** The first disk check of this process ran (it clears a limit an earlier process left, `diskHeld` being lost). */
  private diskSwept = false;
  private recent = new Set<string>();
  private folders: Folders;
  private baseText?: string;
  private stopping = false;
  private gap = false;
  private timers = new Set<NodeJS.Timeout>();
  private reports = new Map<string, Promise<void>>();
  /** Protocol calls on their way (`call`): the host ends after them. */
  private calls = new Set<Promise<void>>();
  /** Minds whose next report waits for the one on its way, or for its time to be sent again: it says it all. */
  private toReport = new Set<string>();
  /** Stops whose line was read, per mind, waiting for everything handed over before them to be read too. */
  private readStops = new Map<string, Pending[]>();
  /** Stops being confirmed (`host.stopped` until the mod accepts it). */
  private confirming = new Set<string>();
  private at: Clock;
  /** Each boxed mind's relay (its box's only door), for as long as the mind lives. */
  private relays = new Map<string, Relay>();
  /** Model spend of the boxes, read at their relays (meter.ts). */
  private meter = new Meter();
  /** What each boxed mind's model calls cost since its last result, for the log. */
  private charged = new Map<string, number>();
  /** Destinations each box asked for since the last report. */
  private egress = new Map<string, Map<string, EgressCount>>();
  private intervals: NodeJS.Timeout[] = [];

  constructor(private cfg: Config, private api: HostApi, private queryFn: QueryFn, private store: Store,
              private now: () => number = Date.now, readonly boxes: Boxes = { ok: false, reason: 'boxes are off' }) {
    this.budget = new Budget(cfg.budget_usd_per_hour, store.s.spend);
    this.at = clock(cfg.time_zone);
    this.folders = new Folders(store, now, Number(cfg.claude_code.cleanupPeriodDays ?? TRANSCRIPT_DAYS));
  }

  // ---- lifecycle -------------------------------------------------------------------------------------------------

  /** Where a person watches the host: connected, or why not yet (main.ts). */
  say?: (line: string) => void;

  async run() {
    await this.recover();
    if (this.stopping) return;
    this.tellNoBoxes();
    if (this.boxes.ok) {
      this.intervals.push(setInterval(() => this.watchMemory(), MEM_EVERY_MS));
      this.intervals.push(setInterval(() => this.watchDisk(), DISK_EVERY_MS));
    }
    this.intervals.push(setInterval(() => { for (const n of this.egress.keys()) { const m = this.minds.get(n); if (m) this.report(m); } }, EGRESS_EVERY_MS));
    this.folders.dropOldTranscripts();
    this.intervals.push(setInterval(() => this.folders.dropOldTranscripts(), TRANSCRIPT_EVERY_MS));
    for (const i of this.intervals) i.unref();
    while (!this.stopping) await this.pollOnce();
    await Promise.allSettled(this.calls);
  }

  /** Start or restart: the mod's live minds, and each mind told which background tasks the restart ended. Unacked
   * deliveries come back from the mod by themselves (it redelivers after `host.minds`). */
  async recover() {
    let told = '';
    for (;;) {
      try {
        this.reconcile(await this.api.minds());
        this.say?.('connected to the server');
        break;
      } catch (e) {
        if (this.stopping) return;
        const reason = why(e);
        if (reason !== told) this.say?.(`not connected to the server yet: ${reason}; trying again`);
        told = reason;
        this.store.ev('minds_error', { err: String(e).slice(0, 300) });
        await sleep(2000);
      }
    }
    for (const m of this.minds.values()) {
      const st = this.store.mind(m.name);
      if (!m.info.session_id && st.session_id) this.call('session', () => this.api.session(m.name, st.session_id!));
      const lost = [...st.lost, ...st.tasks.filter(t => !st.lost.some(l => l.id === t.id))];
      st.lost = lost;
      st.tasks = [];
      this.store.save();
      // For every mind, so the mod does not wait for the end of work the old host carried.
      this.report(m);
      if (!lost.length) continue;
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
    for (const i of this.intervals) clearInterval(i);
    this.folders.close();
    for (const m of this.minds.values()) {
      m.close();
      if (this.egress.has(m.name) || this.store.mind(m.name).unreported_usd > 0) this.report(m);
    }
    // What follows waits for the server, which may hang: systemd ends a slow stop after 30 s.
    this.store.save();
    await atMost(LAST_CALLS_MS, Promise.allSettled(this.reports.values()));
    await Promise.allSettled([...this.relays.values()].map(r => r.close()));
    this.relays.clear();
    await atMost(LAST_CALLS_MS, Promise.allSettled([...this.reports.values(), ...this.calls]));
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
    for (const group of gathered(r.items)) {
      const item = group[0];
      try {
        if (group.length > 1) await this.deliver(group as Delivery[]);
        else await this.handle(item);
      } catch (e) {
        this.store.ev('item_error', { item: item.kind, mind: (item as { mind?: string }).mind, err: String(e).slice(0, 300) });
      }
    }
    this.store.s.cursor = r.next;
    this.store.save();
  }

  /** "No boxes" stays on the mod's side only while the mod is up: told at start and again after every gap (the
   * server may have restarted). */
  private tellNoBoxes() {
    if (this.cfg.isolation !== 'box' || this.boxes.ok) return;
    this.told.delete('workspace:');
    this.tell('workspace', undefined, this.boxes.reason);
  }

  /** The bridge was unreachable (often a server restart): read the minds again and give every live session a new
   * connection to it once it is idle; a server with another base instruction gets new sessions, each once it is idle. */
  private async afterGap() {
    this.reconcile(await this.api.minds());
    this.tellNoBoxes();
    if (this.baseText !== undefined) this.baseText = await this.api.base();
    for (const m of this.minds.values()) {
      if (m.state !== 'live') continue;
      if (m.base !== this.baseText) this.restartOnceIdle(m);
      else { m.needsReconnect = true; this.afterIdle(m); }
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
        await this.deliver([item]);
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
    // Workspaces of minds that closed while the host was away go with them.
    this.folders.keepOnly(infos.map(i => this.store.mind(i.name).folder));
  }

  private register(info: MindInfo) {
    // A mind is that one mind until it closes: another one opened under its name while the host was cut off (the server
    // started another world) begins a conversation of its own.
    const known = this.store.s.minds[info.name]?.opened;
    if (known !== undefined && info.opened !== undefined && known !== info.opened) this.closeMind(info.name, 'another mind was opened under its name');
    if (info.opened !== undefined) this.store.mind(info.name).opened = info.opened;
    const m = this.minds.get(info.name);
    if (m) return this.update(m, info);
    this.minds.set(info.name, new Mind({ ...info }, this.cfg, this.store, this.queryFn, this));
    this.store.ev('mind_open', { mind: info.name, model: info.model ?? null, scope: info.scope ?? null });
  }

  private update(m: Mind, fields: Partial<MindInfo>) {
    const changed = new Set<keyof MindInfo>();
    for (const k of ['brief', 'model', 'effort', 'token'] as const) {
      if (fields[k] !== undefined && fields[k] !== m.info[k]) {
        (m.info as unknown as Record<string, unknown>)[k] = fields[k];
        changed.add(k);
      }
    }
    // New powers change the process's shape (box, toolset, web).
    if (fields.powers !== undefined && JSON.stringify([...fields.powers].sort()) !== JSON.stringify([...(m.info.powers ?? [])].sort())) {
      m.info.powers = [...fields.powers];
      changed.add('powers');
    }
    if (fields.allow !== undefined) m.info.allow = { ...fields.allow };
    for (const k of ['drop', 'delivery', 'batch_s', 'scope'] as const)
      if (fields[k] !== undefined) (m.info as unknown as Record<string, unknown>)[k] = fields[k];
    if (fields.session_id && !m.info.session_id) m.info.session_id = fields.session_id;
    if (changed.has('model')) this.refusedModels.delete(m.name);
    if (changed.size && m.state !== 'down') void m.apply(changed).then(ok => ok || this.restartOnceIdle(m));
  }

  /** What only a new process takes on waits until the mind has no turn and no task. */
  private restartOnceIdle(m: Mind) {
    if (m.closed || m.state === 'down') return;
    m.needsRestart = true;
    this.afterIdle(m);
  }

  private closeMind(name: string, reason?: string) {
    const m = this.minds.get(name);
    m?.close();
    this.minds.delete(name);
    this.folders.remove(this.store.mind(name).folder);
    this.store.forget(name);
    this.readStops.delete(name);
    this.diskHeld.delete(name);
    this.refusedModels.delete(name);
    this.charged.delete(name);
    // Delivery ids are counted per world: a line in the next one may carry the id of a line read here.
    for (const k of [...this.recent]) if (k.startsWith(`${name}/`)) this.recent.delete(k);
    for (const k of [...this.told]) if (k.endsWith(`:${name}`)) this.told.delete(k);
    const relay = this.relays.get(name);
    this.relays.delete(name);
    if (m && this.egress.has(name)) this.flushEgressOnClose(name);
    void relay?.close();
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

  /** Deliveries for one mind as one message: one item, or one person's lines the mod gathered (`gathered`), each
   * enveloped as it came, its text unchanged, so the turn reads the whole thought before it answers. */
  private async deliver(group: Delivery[]) {
    const fresh: Delivery[] = [];
    for (const d of group) {
      // Already read and acked here; the ack did not reach the mod (it redelivered): say it again.
      if (this.recent.has(`${d.mind}/${d.delivery}`)) this.ack(d.mind, [d.delivery]);
      else fresh.push(d);
    }
    if (!fresh.length) return;
    const m = await this.mindFor(fresh[0].mind);
    if (!m) return;
    // A delivery the mind already holds (the mod sent it again) is not handed over twice; the rest of the group goes.
    const holding = new Set<string>();
    for (const p of m.held)
      if (p.kind === 'delivery') for (const id of [p.id, ...(p.also ?? [])]) holding.add(id);
    const ds = fresh.filter(d => !holding.has(d.delivery));
    if (!ds.length) return;
    for (const d of ds)
      this.store.ev('deliver', { mind: m.name, delivery: d.delivery, item: d.kind, source: d.source, redelivered: !!d.redelivered });
    // Each envelope with its person's in: and speaker lacks only when they changed.
    const told = ds.map(d => onlyChanges(d, m.said));
    const [first, ...rest] = told;
    const msg = rest.length ? humanMessage(told.map(d => deliveryText(d, this.at)).join('\n')) : deliveryMessage(first, this.at);
    this.enqueue(m, { kind: 'delivery', id: first.delivery, also: rest.length ? rest.map(d => d.delivery) : undefined, msg });
  }

  /** `/gm stop` reaching this mind: the mod has fenced it and turned its work off. Interrupt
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
      m.stopping = true;
      const interrupted = await m.interrupt();
      const stopped = interrupted ? await m.stopTasks() : { tasks: [...m.tasks], ok: false };
      tasks = stopped.tasks;
      // Claude Code did not answer in time: end the process (its tasks end with it); the stop line resumes it.
      if (!interrupted || !stopped.ok) m.kill();
      m.stopping = false;
    }
    this.store.ev('stop', { mind: m.name, stop: s.stop, by: s.by ?? null, tasks, ms: this.now() - t0 });
    if (m.state === 'down' && !m.sessionId && !m.backlog.length) {
      // Never ran and nothing to read: nothing to interrupt, nobody to tell.
      return this.confirmStop(m.name, s.stop);
    }
    // Everything handed over before the stop (the interrupt's still_queued included) is read before it is confirmed.
    const before = new Set<Pending>(m.held);
    this.enqueue(m, {
      kind: 'stop', id: s.stop, before, msg: humanMessage(stopText(s, tasks.map(t => t.description), this.at)),
    }, true);
  }

  /** Stops whose line was read: confirmed once nothing handed over before them is still unread. */
  private checkStops(m: Mind) {
    const read = this.readStops.get(m.name);
    if (!read?.length) return;
    const pending = new Set<Pending>(m.held);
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
    this.enqueue(m, this.note(reason, body));
  }

  lost(m: Mind, tasks: Task[]): Pending[] {
    if (!tasks.length) return [];
    this.store.mind(m.name).lost.push(...tasks);
    this.store.save();
    return [this.lostNote(m, 'A process of yours was ended.')];
  }

  /** Background tasks ended with the process that ran them (`MindState.lost`). */
  private lostNote(m: Mind, what: string): Pending {
    return this.note('crash', `${what} Background tasks that were running are gone, not finished: ` +
      `${this.store.mind(m.name).lost.map(t => t.description).join('; ')}. Tell the people they concern what stopped, and ` +
      'continue only what was asked and not cancelled.', 'restart');
  }

  /** The host's own words to a mind. */
  private note(id: string, text: string, reason = id): Pending {
    return { kind: 'notice', id, msg: noteMessage(hostText(text, this.now(), this.at), reason) };
  }

  /** The host's words that start no turn: read with whatever the mind reads next. */
  private context(id: string, text: string): Pending {
    const p = this.note(id, text);
    return { ...p, kind: 'context', msg: { ...p.msg, shouldQuery: false } };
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
    // Context alone starts no process, and nobody is told that it is held.
    const context = m.backlog.every(p => p.kind === 'context');
    if (context && (m.state === 'down' || this.hold())) return;
    if (m.retryAt > this.now()) return;   // after a failure: the retry timer hands it over
    // A stop line waiting (after a crash, say) passes every hold: until it is read the mind stays fenced.
    force ||= m.backlog.some(p => p.kind === 'stop');
    if (!force) {
      const hold = this.hold();
      if (hold) return this.tell(hold, m, undefined, this.holdEnd(hold));
    }
    if (m.state === 'down') {
      if (!force && !this.room(m)) {
        if (!this.waiting.includes(m.name)) this.waiting.push(m.name);
        return this.tell('limit', m);
      }
      this.dropWaiting(m.name);
      this.told.delete(`limit:${m.name}`);
      m.state = 'starting';
      // One mind that cannot be started (a full disk, say) is tried again; it takes no other with it.
      this.startMind(m).catch(e => m.abort(String(e).slice(0, 300)));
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
    // As the powers are when the process starts: they may change while its relay does.
    const shape = () => shapeOf(this.cfg, m.info.powers, this.boxes, m.info.allow);
    if (!shape().boxed) return m.start(base, shape());
    let relay = this.relays.get(m.name);
    if (!relay) {
      try {
        relay = await new Relay({
          bridgeUrl: this.cfg.url, token: () => m.info.token, auth: this.boxes.auth!, web: () => ({ open: !!m.shape?.web, domains: this.cfg.workspace.domains }),
          leftOut: type => this.store.ev('tool_left_out', { mind: m.name, type }),
          meter: (model, u) => this.metered(m, model, u),
          allowModel: () => !this.budget.exceeded(this.now()),
        }).start();
      } catch (e) {
        m.abort(`the relay did not start: ${String(e).slice(0, 200)}`);
        return;
      }
      if (m.closed || this.minds.get(m.name) !== m) { void relay.close(); return; }
      this.relays.set(m.name, relay);
    }
    if (m.state !== 'starting' || m.closed) return;
    const spawner = this.boxes.spawner ?? boxSpawner;
    const now = shape();
    if (!now.boxed) return m.start(base, now);
    m.start(base, now, {
      relayPort: relay.port,
      relayKey: relay.key,
      spawn: spawner({
        cfg: this.cfg, dirs: this.store.dirs(m.name), relayPort: relay.port, relayKey: relay.key, credential: this.boxes.auth!.mode, denyRead: this.boxes.denyRead ?? this.cfg.workspace.deny_read,
        web: { open: now.web, domains: this.cfg.workspace.domains },
        onEgress: e => this.countEgress(m.name, e),
      }),
    });
  }

  // ---- boxes: egress, memory, disk ------------------------------------------------------------------------------

  private countEgress(mind: string, e: Egress) {
    // A box still dying after its mind closed counts nothing (a later mind of that name would inherit it).
    if (!this.minds.has(mind)) return;
    // The destination is whatever the box asked for: anything but a plain host name or address is counted as `other`.
    const host = /^[A-Za-z0-9._:[\]-]{1,255}$/.test(e.host) ? e.host : 'other';
    this.mergeEgress(mind, [{ host, allowed: e.allowed ? 1 : 0, denied: e.allowed ? 0 : 1 }]);
  }

  private mergeEgress(mind: string, counts: EgressCount[]) {
    let per = this.egress.get(mind);
    if (!per) this.egress.set(mind, per = new Map());
    for (const n of counts) {
      const key = per.has(n.host) || per.size < EGRESS_HOSTS - 1 ? n.host : 'other';
      const c = per.get(key) ?? { host: key, allowed: 0, denied: 0 };
      c.allowed += n.allowed;
      c.denied += n.denied;
      per.set(key, c);
    }
  }

  /** A closed mind's last counts (under a minute's worth): the mod has dropped the mind, so they go to the host's log. */
  private flushEgressOnClose(name: string) {
    const counts = [...(this.egress.get(name)?.values() ?? [])];
    this.egress.delete(name);
    if (counts.length) this.store.ev('egress', { mind: name, counts, closed: true });
  }

  private watchMemory() {
    const cap = this.cfg.workspace.mem_mb;
    if (cap <= 0) return;
    for (const m of this.minds.values()) {
      if (m.state === 'down' || !m.shape?.boxed) continue;
      for (const procs of boxes(boxProcesses(this.store.dirs(m.name).root))) if (this.overMemory(m, procs, cap)) break;
    }
  }

  /** One box of a mind (its conversation's or a copy's) against its cap. True when the mind's boxes were stopped. */
  private overMemory(m: Mind, procs: Proc[], cap: number): boolean {
    // Files in the box's memory folders (/tmp, /dev/shm, …) are memory no process holds. Over the cap, ending a process
    // frees none of it, so the box stops (and the mind resumes with the notice).
    const inBox = procs.find(p => p.inside);
    const shmMb = inBox ? Math.round(boxMemoryFiles(inBox.pid) / 1024 / 1024) : 0;
    if (shmMb > cap) {
      this.store.ev('box_memory', { mind: m.name, shm_mb: shmMb, cap_mb: cap });
      m.kill();
      this.enqueue(m, this.note('memory', `Your box was stopped: files in memory folders held ${shmMb} MiB, over your memory cap (${cap} MiB). Keep files in your workspace.`));
      return true;
    }
    const victim = overMemory(procs, cap);
    if (!victim) return false;
    const total = procs.reduce((s, p) => s + p.rssKb, 0);
    try { process.kill(victim.pid, 'SIGKILL'); } catch { return false; }
    this.store.ev('box_memory', { mind: m.name, pid: victim.pid, comm: victim.comm, rss_kb: victim.rssKb, total_kb: total, cap_mb: cap });
    this.enqueue(m, this.note('memory', `Your box went over its memory cap (${cap} MiB): ${victim.comm} (pid ${victim.pid}, ` +
      `${Math.round(victim.rssKb / 1024)} MiB) was ended. Work in smaller pieces.`));
    return false;
  }

  private watchDisk() {
    const cap = this.cfg.workspace.disk_mb;
    if (cap <= 0) return;
    const first = !this.diskSwept;
    this.diskSwept = true;
    // The owner's `/almighty minds` stops showing the limit (an empty `host.limit workspace`).
    const clear = (name: string) => { this.diskHeld.delete(name); this.call('limit', () => this.api.limit('workspace', name)); };
    // Claude Code writes its transcript in the folder every turn: only growth past this margin is the mind's doing.
    const margin = Math.max(1, cap / 10) * 1024 * 1024;
    for (const m of this.minds.values()) {
      const held = this.diskHeld.get(m.name);
      if (!m.shape?.boxed) { if (held !== undefined) clear(m.name); continue; }
      if (m.state === 'down' && held === undefined && !first) continue;
      const used = diskBytes(this.store.dirs(m.name).root);
      if (used <= cap * 1024 * 1024) {
        if (held !== undefined || first) clear(m.name);
        continue;
      }
      // Stopping the box again frees no byte: a folder still over the cap stops it again only once it grew by the
      // margin since. Otherwise every minute would restart the box for one more paid turn on the same notice (#618).
      if (m.state === 'down' || (held !== undefined && used <= held + margin)) continue;
      const mb = Math.round(used / 1024 / 1024);
      this.store.ev('box_disk', { mind: m.name, used_mb: mb, cap_mb: cap });
      // The box stops; the mind resumes with the notice and frees space first.
      m.kill();
      this.tell('workspace', m, `the workspace holds ${mb} MiB, over its cap of ${cap} MiB; the box was stopped`);
      this.told.delete(`workspace:${m.name}`);
      this.diskHeld.set(m.name, used);
      this.enqueue(m, this.note('disk', `Your box was stopped: your folder holds ${mb} MiB, over its cap of ${cap} MiB. Delete what ` +
        'you no longer need from your workspace before anything else.'));
    }
  }

  private later(f: () => void, ms: number) {
    const t = setTimeout(() => { this.timers.delete(t); f(); }, ms);
    this.timers.add(t);
  }

  /** Room for one more live process of `m`: under max_live, or after parking the least recently used idle mind. */
  private room(m: Mind): boolean {
    if (this.cfg.max_live <= 0) return true;
    const minds = [...this.minds.values()];
    if (minds.reduce((n, x) => n + x.processes, 0) < this.cfg.max_live) return true;
    const idle = minds.filter(x => x !== m && x.state === 'live' && x.idle && !x.working && !x.backlog.length)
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

  /** A mind with no turn and no task: restart it if its options changed or give it a new connection to a bridge that was
   * away, hand over what waits, make room. */
  private afterIdle(m: Mind) {
    if (m.state === 'live' && m.idle && !m.working) {
      if (m.needsRestart) m.park();
      else if (m.needsReconnect) void m.reconnect().then(ok => ok || this.restartOnceIdle(m));
    }
    this.pump(m);
    this.drain();
  }

  // ---- holds: the hourly budget and the provider's limit --------------------------------------------------------

  /** When a hold lifts, if known: every mind it holds is told the same end. */
  private holdEnd(hold: LimitReason): number | undefined {
    if (hold === 'budget') return this.budget.freeAt(this.now());
    return hold === 'model_limit' && this.modelLimitKnown ? this.modelLimitUntil : undefined;
  }

  private hold(): LimitReason | undefined {
    const now = this.now();
    if (this.budget.exceeded(now)) return 'budget';
    if (this.modelLimitUntil > now) return 'model_limit';
    return undefined;
  }

  /** `host.limit` once per mind and hold (the mod tells the waiting person which limit, their place and, with
   * `until`, when it lifts). */
  private tell(reason: LimitReason, m?: Mind, detail?: string, until?: number) {
    const key = `${reason}:${m?.name ?? ''}`;
    if (this.told.has(key)) return;
    this.told.add(key);
    this.store.ev('limit', { reason, mind: m?.name ?? null, detail: detail ?? null, until: until ?? null });
    this.call('limit', () => this.api.limit(reason, m?.name, detail, until));
  }

  private release(at: number) {
    const t = setTimeout(() => {
      this.timers.delete(t);
      const hold = this.hold();
      if (hold) return this.release(hold === 'budget' ? this.budget.freeAt(this.now()) : this.modelLimitUntil);
      this.modelLimitKnown = false;
      this.resume();
    }, Math.max(0, at - this.now()) + 50);
    this.timers.add(t);
  }

  /** No hold is left: what waited goes in. */
  private resume(overloaded = false) {
    for (const k of [...this.told]) if (!k.startsWith('limit:') && !(overloaded && k.startsWith('model_limit:'))) this.told.delete(k);
    for (const m of this.minds.values()) this.pump(m);
    this.drain();
  }

  private overBudget() {
    this.tell('budget', undefined, undefined, this.budget.freeAt(this.now()));
    // Reached: no new turn starts, and what runs in the background is stopped.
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
  }

  busy(m: Mind, busy: boolean) {
    this.store.ev('busy', { mind: m.name, busy });
    this.report(m);
    // Not when its last task ends: that wakes a turn a few milliseconds later, which has no message of its own.
    if (!busy) this.afterIdle(m);
  }

  result(m: Mind, consumed: Pending[], spendUsd: number, r: SDKResultMessage) {
    this.take(m, consumed, r);
    this.checkStops(m);
    this.spent(m, spendUsd, consumed, r);
    // Nothing read: a finished background task woke the turn.
    if (!consumed.length || consumed.some(p => p.kind !== 'control' && p.kind !== 'context')) this.compactIfLarge(m);
    this.afterIdle(m);
  }

  // ---- copies of a conversation (Mind.passOn) ----------------------------------------------------------------------

  mayPassOn(m: Mind): boolean {
    // Until a stop line is read the mind is fenced: a copy could do nothing either.
    if (this.stopping || m.stopping || this.hold() || m.retryAt > this.now() || m.held.some(p => p.kind === 'stop')) return false;
    return this.room(m);
  }

  passedOn(m: Mind, line: Pending) {
    // A note and not context: when the turn ends without another step, what only the conversation can do (a word to its
    // subagents) must not wait for the next line.
    const unread = m.unread(COPY).map(p => p.msg.message.content);
    const note = this.note(COPY, 'You were busy, so a copy of you answers this line, which you have not read:\n' +
      `${line.msg.message.content}\nLeave the answer and what the line asks for to the copy, unless the line comes to you ` +
      'again. Only where it changes or stops what you or your subagents are doing now, follow it or pass it on to them: the ' +
      'copy cannot reach them. Else go on, or end your turn with nothing said.');
    m.tellAsides(note.msg);
    this.enqueue(m, note);
    return this.context(COPY, 'You are a copy of this conversation, made to answer the line below at once: the conversation ' +
      'itself is still busy with what stands last above. A call shown there as interrupted, and work without an answer, go ' +
      'on in it, not in you, and so do the background tasks started above. Do what the line asks, with your tools, and ' +
      'nothing of that other work: the conversation gets the line too, and follows it where it changes that work or its subagents\'. What takes ' +
      'long you hand over as always. The conversation is told what you said and did.' +
      (unread.length ? `\nWhat other copies took and did, which the conversation has not read yet:\n${unread.join('\n')}` : '')).msg;
  }

  givenBack(line: Pending | undefined, did: string): Pending[] {
    if (!line) return did ? [this.context(COPY, `A copy of you was ended after it had said and done this:\n${did}`)] : [];
    return did ? [this.context(COPY, 'The copy of you that took the line below ended before it was done with it. It had already ' +
      `said and done this, so do only what is left:\n${did}`), line] : [line];
  }

  asideTurn(m: Mind, line: Pending | undefined, did: string, spendUsd: number, r: SDKResultMessage) {
    if (line) this.take(m, [line], r);
    this.spent(m, spendUsd, line ? [line] : [], r);
    if (did) this.enqueue(m, this.context(COPY, `The copy of you that took a line said and did, in this order:\n${did}`));
  }

  asideEnded(m: Mind, back: Pending | undefined, did: string, lost: Task[], spendUsd: number, error: string | undefined) {
    this.charge(m, spendUsd);
    if (back) {
      this.store.ev('given_back', { mind: m.name, line: back.id, error: error ?? null });
      m.backlog.push(...this.givenBack(back, did));
    } else if (error) {
      m.backlog.push(this.note(COPY, `A copy of you that had answered a line ended on an error (${error.slice(0, 200)}), and ` +
        `what it was still about to do is not done.${did ? ` It had said and done since: ${did}` : ''}`));
    }
    m.backlog.push(...this.lost(m, lost));
    this.afterIdle(m);
  }

  /** What a turn read is done with: the people answered, the stops read. */
  private take(m: Mind, consumed: Pending[], r: SDKResultMessage) {
    const st = this.store.mind(m.name);
    this.told.delete(`failed:${m.name}`);
    if (r.subtype === 'success' && r.num_turns > 0 && !r.terminal_reason?.startsWith('aborted')) this.providerAnswers(m.standsIn);
    // The turn's last text goes with the ack of a person's line when that line was all the turn read: the mod says it
    // to the person when the turn said and did nothing for them (a reply written as text, not `say`), so a line never
    // ends in silence. A turn that also read another line or a note names no sure addressee, and an interrupted one
    // has no text: no reply (the mod tells the person instead).
    // The host's own words that only start a turn again or tell of a copy are not something the turn read for anyone.
    consumed = consumed.filter(p => !(p.kind === 'context' || (p.kind === 'notice' && (p.id === RETRY || p.id === COPY))));
    const only = consumed.length === 1 && consumed[0].kind === 'delivery' && !isNote(consumed[0]) ? consumed[0] : undefined;
    const reply = only && r.subtype === 'success' && r.result.trim() ? r.result : undefined;
    for (const p of consumed) {
      if (p.kind === 'delivery') this.ack(m.name, [p.id, ...(p.also ?? [])], p === only ? reply : undefined);
      else if (p.kind === 'stop') this.readStops.set(m.name, [...(this.readStops.get(m.name) ?? []), p]);
      else if (p.kind === 'notice') st.lost = [];
    }
  }

  /**
   * A mind past `compact_at_tokens` is compacted after the turn that took it there, as the control socket's `/compact`
   * (handed over after what it already holds). Every model request re-reads the whole context, so a long conversation
   * grows slower and dearer per line (31 k → 292 k tokens, 7 s → 15 s to a reply, no compaction).
   * The base is the session's system prompt, which compaction keeps. Ours rather than Claude Code's own at a smaller
   * window (`autoCompactWindow`): that one runs inside a turn, whose people wait for all of it, while this one runs
   * between turns, and a copy answers a line that comes meanwhile (`Mind.passOn`). Never after a control's own result, never with a
   * `/compact` already waiting; asked again only after another quarter of the threshold of growth, over what the last
   * compaction left (a session whose summary and tools alone pass the threshold is not compacted every turn) or over
   * the last ask (one that failed).
   */
  private compactIfLarge(m: Mind) {
    const at = this.cfg.compact_at_tokens;
    if (!at || m.context < at) return;
    if (m.context < m.compactFloor + at / 4) return;
    if (m.compactAskedAt && m.context < m.compactAskedAt + at / 4) return;
    if ([...m.backlog, ...m.outstanding.values()].some(p => p.kind === 'control')) return;
    m.compactAskedAt = m.context;
    this.store.ev('compact_auto', { mind: m.name, context: m.context });
    this.compact(m.name);
  }

  failedTurn(m: Mind, read: Pending[], spendUsd: number, r: SDKResultMessage): Pending | undefined {
    // Nothing is acked or confirmed. Claude Code keeps a refused turn's messages in its session, so handing them over
    // again added a copy at every retry (two lines were in the session 16 times after eight minutes). One
    // short host note starts the turn again, and that turn takes what this one read (`Pending.resumedBy`).
    let retry: Pending | undefined;
    if (read.some(p => p.kind !== 'control')) {
      retry = this.note(RETRY, 'Your last turn failed at the model provider, so nobody was answered. Answer what above is ' +
        'still unanswered now.');
      m.backlog.unshift(retry);
    }
    this.spent(m, spendUsd, read, r);
    this.told.delete(`model_limit:${m.name}`);
    this.retryLater(m, 'result' in r ? r.result.slice(0, 300) : r.subtype);
    return retry;
  }

  /** Spend of an unboxed mind (a boxed one's is counted at its relay), or what a box's meter had left over. */
  private charge(m: Mind, usd: number, boxed = false) {
    if (usd <= 0 || (m.shape?.boxed && !boxed)) return;
    const wasOver = this.budget.exceeded(this.now());
    this.store.mind(m.name).unreported_usd += usd;
    this.budget.add(this.now(), usd);
    this.store.save();
    if (!wasOver && this.budget.exceeded(this.now())) this.overBudget();
  }

  private spent(m: Mind, spendUsd: number, consumed: Pending[], r: SDKResultMessage) {
    // A boxed mind's spend is counted at its relay (every call from the box); its result only teaches the meter
    // the models' rates, and pays for what waited for one.
    this.meter.learn(r.modelUsage);
    if (m.shape?.boxed) spendUsd = this.meter.flush(m.name);
    this.charge(m, spendUsd, m.shape?.boxed);
    // Of a boxed mind: with what its relay has charged, call by call, since the result before.
    const sinceLast = spendUsd + (this.charged.get(m.name) ?? 0);
    this.charged.delete(m.name);
    this.store.ev('result', {
      mind: m.name, subtype: r.subtype, is_error: r.is_error, read: consumed.map(p => `${p.kind}:${p.id}`),
      spend_usd: sinceLast, cost_total: r.total_cost_usd, turns: r.num_turns, ms: r.duration_ms,
    });
    // A mind about to rest says so in a moment (`busy`), and that report carries the spend.
    if (!m.idle || m.tasks.length) this.report(m);
  }

  /** One model response through a box's relay: charged to the mind's spend and the owner's hourly budget. */
  private metered(m: Mind, model: string, u: Usage) {
    const usd = this.meter.cost(m.name, model, u);
    if (usd <= 0) return;
    const wasOver = this.budget.exceeded(this.now());
    // A response that ends after its mind closed still counts toward the hourly budget, not toward a mind record.
    if (this.minds.get(m.name) === m) {
      this.store.mind(m.name).unreported_usd += usd;
      this.charged.set(m.name, (this.charged.get(m.name) ?? 0) + usd);
    }
    this.budget.add(this.now(), usd);
    this.store.save();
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

  /** An answered turn ends a pause whose end the provider did not name. While another model stands in, the overload goes
   * on: it was told, and is not told again with each line. */
  private providerAnswers(standsIn: boolean) {
    if (this.modelLimitKnown || this.modelLimitUntil <= this.now()) return;
    this.modelLimitUntil = 0;
    this.resume(standsIn);
  }

  /** The provider refused: every mind waits until `until` (its own word), else for `model_limit_pause_s`. A later end than the one told is told again, so the people waiting read the real one. */
  modelLimit(m: Mind, until: number | undefined) {
    if (this.budget.exceeded(this.now())) return;   // the relay's own refusal: the budget holds the minds, and is told
    const known = !!until && until > this.now();
    const t = known ? until! : this.now() + this.cfg.model_limit_pause_s * 1000;
    if (t > this.modelLimitUntil) {
      // Told again only when the end moves by more than a minute: each quick retry's 429 names an end a moment later.
      if (known && (!this.modelLimitKnown || t > this.modelLimitUntil + RETELL_MS)) {
        for (const k of [...this.told]) if (k.startsWith('model_limit:')) this.told.delete(k);
      }
      this.modelLimitUntil = t;
      this.release(t);
    }
    if (known) this.modelLimitKnown = true;
    this.tell('model_limit', m, undefined, this.holdEnd('model_limit'));
    // Every other mind already held hears the end too (its people wait as long).
    for (const o of this.minds.values()) if (o !== m && o.backlog.length) this.pump(o);
  }

  /** The owner's account is refused: the mod hears at the first refusal, not after Claude Code's minutes of retries. */
  accountRefused(m: Mind, error: string, said?: string) {
    this.store.ev('account_refused', { mind: m.name, error, said: said ?? null });
    this.tell('failed', m, `the model provider refused the account the host pays with (${error})${said ? `: ${said}` : ''}. `
      + 'The owner checks its sign-in or key and its billing');
  }

  /** The provider has not the mind's model. Its turns fail the same way, or another model answers them (`instead`), so
   * the mod hears at once, with what to change, rather than at the third failure. */
  modelRefused(m: Mind, model: string | undefined, instead?: string) {
    if (this.refusedModels.has(m.name)) return;
    this.refusedModels.add(m.name);
    this.store.ev('model_refused', { mind: m.name, model: model ?? null, instead: instead ?? null });
    this.tell('failed', m, (model
      ? `Claude Code refused the model "${model}" (unknown, or not available to this account): set the mind's model `
        + 'to one Claude Code knows (an alias such as opus, sonnet or haiku, or a full model id), or open it without one '
        + 'for Claude Code\'s default'
      : 'Claude Code refused its default model: the host\'s ANTHROPIC_MODEL or ANTHROPIC_DEFAULT_*_MODEL, or `model` in '
        + 'its [claude_code], names a model this account cannot use') + (instead ? `; until then ${instead} answers` : ''));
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
      m.backlog.push(this.lostNote(m, 'This session\'s process ended unexpectedly and was resumed.'));
    }
    this.retryLater(m, error);
    this.drain();
  }

  // ---- calls to the mod ------------------------------------------------------------------------------------------

  private ack(mind: string, deliveries: string[], reply?: string) {
    for (const d of deliveries) this.remember(`${mind}/${d}`);
    const [delivery, ...also] = deliveries;
    this.call('ack', () => this.api.ack(mind, delivery, reply, also.length ? also : undefined));
  }

  private remember(key: string) {
    this.recent.add(key);
    if (this.recent.size > RECENT) this.recent.delete(this.recent.values().next().value!);
  }

  /** Live tasks and spend not yet reported, one report at a time per mind (spend is reported as differences). */
  private report(m: Mind) {
    const name = m.name;
    if (this.toReport.has(name) && !this.stopping) return;
    this.toReport.add(name);
    const next = (this.reports.get(name) ?? Promise.resolve()).then(async () => {
      this.toReport.delete(name);
      if (!this.minds.has(name)) return;
      const st = this.store.mind(name);
      const usd = st.unreported_usd;
      const egress = this.egress.get(name);
      this.egress.delete(name);
      try {
        // Busy as it is when the report goes: the mod reads only the latest word.
        const busy = this.minds.get(name)?.busy ?? false;
        await this.api.report(name, st.tasks, Math.round(usd * 1e6) / 1e6, busy, egress ? [...egress.values()] : undefined);
        if (egress) this.store.ev('egress', { mind: name, counts: [...egress.values()] });
        st.unreported_usd = Math.max(0, st.unreported_usd - usd);
        this.store.save();
      } catch (e) {
        // Not accepted: the counts wait for the next report.
        if (egress) this.mergeEgress(name, [...egress.values()]);
        this.store.ev('report_error', { mind: name, err: String(e).slice(0, 300) });
        // A lost busy word would let the mod reset whom the work acts for while a task still runs: try again.
        if (this.stopping || refused(e) || this.toReport.has(name)) return;
        this.toReport.add(name);
        this.later(() => { this.toReport.delete(name); const m = this.minds.get(name); if (m) this.report(m); }, REPORT_RETRY_MS);
      }
    });
    this.reports.set(name, next);
  }

  /** A protocol call that must reach the mod: retried a few times, logged when it never does. */
  private call(what: string, f: () => Promise<unknown>) {
    const sent = (async () => {
      for (let i = 0; i < 4; i++) {
        try {
          await f();
          return;
        } catch (e) {
          if (i === 3 || this.stopping || refused(e)) {
            this.store.ev(`${what}_error`, { err: String(e).slice(0, 300) });
            return;
          }
          await sleep(500 * 4 ** i);
        }
      }
    })();
    this.calls.add(sent);
    void sent.finally(() => this.calls.delete(sent));
  }
}

/** Waits for `p`, but no longer than `ms`. */
async function atMost(ms: number, p: Promise<unknown>) {
  let t: NodeJS.Timeout | undefined;
  await Promise.race([p, new Promise(r => { t = setTimeout(r, ms); })]);
  clearTimeout(t);
}

/**
 * A poll's items, one person's lines to one mind next to each other joined into a group (the mod's quiet window,
 * `[minds] quiet_s`, hands lines sent in quick succession over in one poll): the host gives each group to the mind as
 * one message, one turn. Anything else is a group of its own, in order.
 */
export function gathered(items: Item[]): Item[][] {
  const out: Item[][] = [];
  for (const item of items) {
    const last = out[out.length - 1]?.[0];
    if (item.kind === 'line' && last?.kind === 'line' && last.mind === item.mind && !!last.redelivered === !!item.redelivered
        && last.source?.kind === item.source?.kind && last.source?.name === item.source?.name) out[out.length - 1].push(item);
    else out.push([item]);
  }
  return out;
}
