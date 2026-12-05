// Almighty GM host prototype (measurement branch): stock Claude Code sessions through the official Agent SDK.
// - Stream: reads the mod's feed (`events`, the gm agent's addressed lines and `gm_stop`) with a durable cursor and a
//   durable inbox; each line gets a delivery id (the feed event's boot:seq).
// - Route (Rule with claim, emulated): each line goes to exactly one mind: the highest-priority route for its player,
//   else the player's own companion (`companion-<player>`, opened lazily).
// - Mind: one SDK `query()` per mind; lines are pushed as user messages; `/gm stop` interrupts the session (which kills
//   its background subagents) and stops its scopes.
// - Scope, File: emulated in shim.ts and scope.ts. World levers, rules, jobs, undo: the real bridge.
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import type { HookCallback } from '@anthropic-ai/claude-agent-sdk';
import { Bridge } from './bridge.js';
import { Mind, DROPPED_METHODS } from './mind.js';
import { Scopes, rootOf, parseResult } from './scope.js';
import { shimFor } from './shim.js';
import { Line, MindRec, Store } from './state.js';
import { companionBrief, GM_RULES } from './brief.js';

const env = process.env;
const CFG = {
  bridge: env.GM_BRIDGE ?? 'http://127.0.0.1:25690',
  tokenFile: env.GM_TOKEN_FILE ?? path.join(env.HOME ?? '', 'lt-server/config/almighty/token'),
  state: env.GM_STATE ?? path.join(env.TMPDIR ?? '/tmp', 'gm-host-state'),
  model: env.GM_MODEL ?? 'claude-opus-5-5',
  effort: env.GM_EFFORT ?? 'low',
  workerModel: env.GM_WORKER_MODEL ?? 'claude-sonnet-5-5',
  control: Number(env.GM_CONTROL_PORT ?? 25710),
  // At most this many Claude Code processes at once (0 = no limit): before a mind starts, the least recently used idle
  // mind (no turn running, no background task) is parked and resumes on its next line. Check 6 modes only (box memory).
  liveMax: Number(env.GM_LIVE_MAX ?? 0),
  // Only these players' lines and stops (several hosts on one server in one measurement); empty = everyone.
  players: new Set((env.GM_PLAYERS ?? '').split(',').map(x => x.trim()).filter(Boolean)),
  // "name,name=model;name=model": a companion's model by player (a second model in the same run)
  modelMap: Object.fromEntries((env.GM_MODEL_MAP ?? '').split(';').filter(Boolean).flatMap(part => {
    const [names, model] = part.split('=');
    return names.split(',').map(n => [n.trim(), model.trim()]);
  })) as Record<string, string>,
};

const READS = new Set(['status', 'entities', 'view', 'events', 'notes', 'say']);
function effectful(tool: string, input: any): boolean {
  if (READS.has(tool)) return false;
  if (tool === 'rule') return input?.action === 'add';
  if (tool === 'bot') return input?.action === 'spawn' || input?.action === 'act';
  if (tool === 'area') return input?.action === 'prepare';
  if (tool === 'job') return false;   // reading or cancelling a job: never refused
  return true;                        // command, script, build, call
}
const hhmmss = (t: number) => new Date(t).toISOString().slice(11, 19);
const toList = (to: unknown): string[] => (Array.isArray(to) ? to : typeof to === 'string' ? [to] : []).map(String);

export class Host {
  st: Store;
  bridge: Bridge;
  scopes: Scopes;
  minds = new Map<string, Mind>();

  constructor() {
    this.st = new Store(CFG.state);
    this.bridge = new Bridge(CFG.bridge, fs.readFileSync(CFG.tokenFile, 'utf8').trim());
    this.scopes = new Scopes(this.st, this.bridge);
  }

  // ---- minds -------------------------------------------------------------------------------------------------------

  openMind(name: string, brief: string, o: { player?: string; model?: string; by?: string } = {}): Mind {
    let m = this.minds.get(name);
    if (m && !this.st.s.minds[name]?.closed) return m;
    const rec: MindRec = this.st.s.minds[name] && !this.st.s.minds[name].closed ? this.st.s.minds[name] : {
      name, player: o.player, brief: o.player ? companionBrief(o.player) : `${brief}\n${GM_RULES}`,
      model: o.model ?? (o.player && CFG.modelMap[o.player]) ?? CFG.model, effort: CFG.effort, created: Date.now(), current: rootOf(name), tasks: [],
    };
    this.st.s.minds[name] = rec;
    this.scopes.ensure(rootOf(name), name);
    this.st.save();
    m = new Mind(rec, {
      st: this.st, bridgeUrl: CFG.bridge, token: this.bridge.token, workerModel: CFG.workerModel,
      shim: (n) => shimFor(this, n), hooks: (n) => this.hooks(n), onMessage: (n, msg) => this.onMessage(n, msg),
      beforeStart: (n) => this.makeRoom(n),
    });
    this.minds.set(name, m);
    this.st.ev('mind_open', { mind: name, player: o.player, by: o.by });
    return m;
  }

  makeRoom(starting: string) {
    if (!CFG.liveMax) return;
    const live = [...this.minds.values()].filter(m => m.alive && m.name !== starting);
    if (live.length < CFG.liveMax) return;
    const idle = live.filter(m => !m.busy && !(this.st.s.minds[m.name]?.tasks ?? []).length).sort((a, b) => a.lastUsed - b.lastUsed);
    if (idle.length) idle[0].park();
    else this.st.ev('live_max_exceeded', { starting, live: live.map(m => m.name) });
  }

  closeMind(name: string) {
    this.minds.get(name)?.close();
    this.minds.delete(name);
    if (this.st.s.minds[name]) this.st.s.minds[name].closed = Date.now();
    this.st.save();
  }

  onMessage(mind: string, m: any) {
    const rec = this.st.s.minds[mind];
    if (m.type === 'system' && m.subtype === 'background_tasks_changed') {
      rec.tasks = (m.tasks ?? []).filter((t: any) => !t.ambient)
        .map((t: any) => ({ id: t.task_id, description: t.description, started: rec.tasks.find(x => x.id === t.task_id)?.started ?? Date.now() }));
      this.st.save();
      this.st.ev('tasks', { mind, tasks: rec.tasks });
    } else if (m.type === 'system' && (m.subtype === 'task_notification' || m.subtype === 'compact_boundary')) {
      this.st.ev(m.subtype, { mind, data: m });
    } else if (m.type === 'result') {
      this.st.ev('result', { mind, subtype: m.subtype, cost: m.total_cost_usd, usage: m.usage, modelUsage: m.modelUsage,
        duration_ms: m.duration_ms, turns: m.num_turns });
    } else if (m.type === 'system' && m.subtype === 'init') {
      this.st.ev('init', { mind, session: m.session_id, model: m.model, tools: m.tools?.length, mcp: m.mcp_servers });
    }
  }

  // ---- hooks: the gate's part this host emulates (fence after a stop, a mind's dropped inputs), and scope records ---

  hooks(mind: string) {
    const pre: HookCallback = async (input: any) => {
      const name: string = input.tool_name ?? '';
      const ti = input.tool_input ?? {};
      this.st.ev('tool_start', { mind, agent: input.agent_id ?? null, tool: name, id: input.tool_use_id, input: ti });
      const deny = (why: string) => {
        this.st.ev('tool_denied', { mind, agent: input.agent_id ?? null, tool: name, why });
        return { hookSpecificOutput: { hookEventName: 'PreToolUse' as const, permissionDecision: 'deny' as const, permissionDecisionReason: why } };
      };
      if (!name.startsWith('mcp__almighty__')) return {};
      const tool = name.slice('mcp__almighty__'.length);
      if (tool === 'call' && DROPPED_METHODS.test(String(ti.method ?? ''))) return deny('Players\' lines and memory reach you through this host only.');
      if (tool === 'notes' && (ti.memory || ti.share || ti.project)) return deny('Memory reaches you through this host only.');
      const rec = this.st.s.minds[mind];
      if (rec?.fenced && effectful(tool, ti)) return deny('Stopped: the player used /gm stop. Nothing may act until the player asks again.');
      return {};
    };
    const post: HookCallback = async (input: any) => {
      const name: string = input.tool_name ?? '';
      const ti = input.tool_input ?? {};
      const res = parseResult(input.tool_response);
      this.st.ev('tool_end', { mind, agent: input.agent_id ?? null, tool: name, id: input.tool_use_id,
        result: JSON.stringify(res ?? null).slice(0, 600) });
      if (!name.startsWith('mcp__almighty__')) return {};
      const tool = name.slice('mcp__almighty__'.length);
      if (tool === 'say') {
        const to = toList(ti.to);
        this.st.ev('say', { mind, agent: input.agent_id ?? null, to, text: ti.text ?? ti.component });
        const now = Date.now();
        // Only the conversation's own say answers its lines; a background worker's progress line does not (v2).
        if (!input.agent_id) for (const l of Object.values(this.st.s.lines))
          if (l.mind === mind && l.status === 'delivered' && to.includes(l.player)) { l.status = 'answered'; l.answeredAt = now; }
        this.st.save();
      } else {
        this.scopes.record(mind, tool, ti, input.tool_response);
      }
      return {};
    };
    return { PreToolUse: [{ hooks: [pre] }], PostToolUse: [{ hooks: [post] }] };
  }

  // ---- stream: feed → inbox → route → deliver ----------------------------------------------------------------------

  routeOf(player: string): string {
    const r = this.st.s.routes.filter(x => x.player === player || x.player === '*').sort((a, b) => b.priority - a.priority)[0];
    if (r && this.st.s.minds[r.mind] && !this.st.s.minds[r.mind].closed) return r.mind;
    return `companion-${player}`;
  }

  deliver(l: Line, note = '') {
    const name = l.mind ?? this.routeOf(l.player);
    const m = name.startsWith('companion-') && name === `companion-${l.player}`
      ? this.openMind(name, '', { player: l.player }) : this.minds.get(name) ?? this.openMind(name, '');
    l.mind = name;
    const rec = this.st.s.minds[name];
    if (rec.fenced) { rec.fenced = undefined; this.st.ev('fence_clear', { mind: name, by: l.id }); }
    l.status = 'delivered'; l.deliveredAt = Date.now(); l.deliveries++;
    this.st.save();
    m.push(`${note}[player ${l.player} · ${hhmmss(l.tFeed)} UTC · delivery ${l.id}] ${l.text}`);
    this.st.ev('deliver', { line: l.id, mind: name, player: l.player, n: l.deliveries });
  }

  async poll() {
    for (;;) {
      let r: any;
      try {
        r = await this.bridge.call('events', { after: this.st.s.cursor.next, wait: 25, limit: 200 }, 40000);
      } catch (e) {
        this.st.ev('poll_error', { err: String(e).slice(0, 300) });
        await new Promise(res => setTimeout(res, 2000));
        continue;
      }
      if (this.st.s.cursor.boot && r.boot !== this.st.s.cursor.boot) {
        this.st.ev('server_boot', { old: this.st.s.cursor.boot, boot: r.boot });
        this.st.s.cursor.next = 0;
      }
      this.st.s.cursor.boot = r.boot;
      const fresh: Line[] = [];
      const stops: any[] = [];
      for (const e of r.events ?? []) {
        if (CFG.players.size && !CFG.players.has(e.player)) continue;
        if ((e.type === 'gm' || e.type === 'chat') && e.addressed && e.agent === 'gm' && e.player) {
          const id = `${r.boot}:${e.seq}`;
          if (!this.st.s.lines[id]) {
            const l: Line = { id, player: e.player, text: e.text ?? '', ticket: e.ticket, tFeed: e.time, tHost: Date.now(), status: 'queued', deliveries: 0 };
            this.st.s.lines[id] = l;
            fresh.push(l);
            this.st.ev('line_in', { line: id, player: l.player, text: l.text, tFeed: l.tFeed });
          }
        } else if (e.type === 'gm_stop' && e.player) {
          stops.push(e);
        }
      }
      this.st.s.cursor.next = r.next;
      this.st.save();          // inbox first, cursor with it: a line read is never lost by a crash after this point
      for (const e of stops) await this.stop(e.player, e.time);
      for (const l of fresh) this.deliver(l);
    }
  }

  // ---- stop: harness interrupt + scope stop ------------------------------------------------------------------------

  async stop(player: string, tStop: number) {
    const t0 = Date.now();
    const names = new Set<string>([`companion-${player}`, ...this.st.s.routes.filter(r => r.player === player).map(r => r.mind)]);
    const report: Record<string, unknown> = {};
    await Promise.all([...names].map(async (name) => {
      const rec = this.st.s.minds[name];
      const m = this.minds.get(name);
      if (!rec || rec.closed) return;
      rec.fenced = Date.now();
      const tasks = rec.tasks.map(t => t.description);
      const ir = await m?.interrupt().catch(e => String(e));
      const tInt = Date.now();
      const stopped = await this.scopes.stop(rootOf(name), `/gm stop by ${player}`);
      for (const l of Object.values(this.st.s.lines)) if (l.mind === name && l.status !== 'answered' && l.tFeed <= tStop) l.status = 'answered';
      report[name] = { tasks, stopped, interrupt_ms: tInt - t0, done_ms: Date.now() - t0, receipt: ir ?? null };
      this.st.save();
      m?.push(`[host] ${player} used /gm stop at ${hhmmss(tStop)} UTC. Your turn was interrupted, your background ` +
        `workers were stopped (${tasks.length ? tasks.join('; ') : 'none were running'}), and your scopes were stopped ` +
        `(${stopped.length ? stopped.join(', ') : 'nothing was live'}). Effects stay refused until ${player} asks for ` +
        `something again. Confirm the stop to ${player} in one short line.`, { origin: { kind: 'channel', server: 'almighty-host' } });
    }));
    this.st.ev('stop', { player, tStop, t0, ms: Date.now() - t0, report });
  }

  // ---- restart -------------------------------------------------------------------------------------------------------

  async recover() {
    const s = this.st.s;
    const prev = s.starts[s.starts.length - 1];
    s.starts.push(Date.now());
    this.st.save();
    const pending = Object.values(s.lines).filter(l => l.status !== 'answered');
    if (!prev) {
      if (process.env.GM_FROM_NOW) {   // a fresh measurement run: start at the feed's end, not its backlog
        let r = await this.bridge.call('events', { after: 0, limit: 1000 });
        while ((r.events ?? []).length) r = await this.bridge.call('events', { after: r.next, limit: 1000 });
        s.cursor = { boot: r.boot, next: r.next };
        this.st.save();
      }
      return;
    }
    // A reply that reached the server before the crash but after the host's last record: read the mod's audit (the
    // emulation of a delivery id on every effect), so such a line is not answered twice.
    let says: { t: number; to: string[] }[] = [];
    try {
      const a = await this.bridge.call('audit', { limit: 500, agent: 'gm', method: 'say' });
      const rows: any[] = Array.isArray(a) ? a : a?.entries ?? a?.records ?? [];
      says = rows.filter(x => x.outcome === 'ok').map(x => {
        let p: any = {}; try { p = JSON.parse(x.params); } catch { /* unreadable */ }
        return { t: Date.parse(x.time), to: toList(p.to) };
      });
    } catch (e) { this.st.ev('audit_error', { err: String(e) }); }
    for (const l of pending) {
      if (l.deliveredAt && says.some(x => x.t > l.deliveredAt! && x.to.includes(l.player))) {
        l.status = 'answered'; l.answeredAt = Date.now();
        this.st.ev('answered_by_audit', { line: l.id });
      }
    }
    for (const rec of Object.values(s.minds)) {
      if (rec.closed || !rec.sessionId) continue;
      const m = this.openMind(rec.name, rec.brief, { player: rec.player });
      const lost = rec.tasks;
      rec.tasks = [];
      const live = await this.scopes.live(rootOf(rec.name)).catch(() => []);
      const items = live.flatMap(x => x.items.map(i => `${x.scope.replace(rootOf(rec.name), '') || 'root'}: ${i.kind} ${i.id} (${i.desc})`));
      const mine = Object.values(s.lines).filter(l => l.mind === rec.name && l.status !== 'answered');
      this.st.ev('recover_mind', { mind: rec.name, session: rec.sessionId, lost, items, redeliver: mine.map(l => l.id) });
      if (lost.length || items.length || mine.length) {
        m.push(`[host] This host restarted at ${hhmmss(Date.now())} UTC and resumed your session. ` +
          (lost.length ? `Background workers that were running are gone (not finished): ${lost.map(t => t.description).join('; ')}. ` : 'No background worker was running. ') +
          (items.length ? `Still live on the server: ${items.join('; ')}. ` : 'Nothing of yours is live on the server. ') +
          `Tell the affected player in one line what stopped and whether you continue it; continue only what they ` +
          `asked for and had not cancelled.`, { origin: { kind: 'channel', server: 'almighty-host' } });
      }
      this.st.save();
    }
    for (const l of pending.filter(x => x.status !== 'answered'))
      this.deliver(l, l.deliveries ? '[host: redelivered after a host restart; not answered before] ' : '');
  }

  // ---- control (the measurement driver): compaction on demand, state ----------------------------------------------

  control() {
    http.createServer((req, res) => {
      let body = '';
      req.on('data', c => (body += c));
      req.on('end', async () => {
        const reply = (o: unknown, code = 200) => { res.statusCode = code; res.setHeader('content-type', 'application/json'); res.end(JSON.stringify(o)); };
        try {
          const p = body ? JSON.parse(body) : {};
          if (req.url === '/state') return reply({ minds: Object.values(this.st.s.minds).map(m => ({ ...m, brief: undefined, busy: this.minds.get(m.name)?.busy, alive: this.minds.get(m.name)?.alive })), lines: Object.keys(this.st.s.lines).length });
          if (req.url === '/compact') {
            const m = this.minds.get(p.mind);
            if (!m) return reply({ error: 'no mind' }, 404);
            this.st.ev('compact_request', { mind: p.mind });
            m.push('/compact', { origin: { kind: 'channel', server: 'almighty-host' }, priority: 'later' });
            return reply({ ok: true });
          }
          if (req.url === '/close') {   // the measurer ends a conversation (check 6: a fresh session must not resume it)
            if (!this.st.s.minds[p.mind]) return reply({ error: 'no mind' }, 404);
            this.st.ev('mind_close', { mind: p.mind, by: 'control' });
            this.closeMind(p.mind);
            return reply({ ok: true });
          }
          reply({ error: 'unknown' }, 404);
        } catch (e) { reply({ error: String(e) }, 500); }
      });
    }).listen(CFG.control, '127.0.0.1');
  }
}

async function main() {
  const host = new Host();
  host.st.ev('host_start', { cfg: { ...CFG, tokenFile: undefined }, pid: process.pid });
  host.control();
  await host.recover();
  const bye = () => { host.st.ev('host_stop', {}); for (const m of host.minds.values()) m.close(); host.st.save(); setTimeout(() => process.exit(0), 500); };
  process.on('SIGTERM', bye);
  process.on('SIGINT', bye);
  await host.poll();
}

if (process.argv[1] && process.argv[1].endsWith('host.ts')) main();
