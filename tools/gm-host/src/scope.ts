// Scope emulation: an ownership tree per mind. What a mind (or its workers) creates through the bridge is recorded in
// its current scope from the tool results (a PostToolUse hook); `stop` cancels or removes every live item of a subtree
// through the bridge, one call per item, in parallel.
// How the real version differs: in the mod a scope would tag rules, jobs and bots at creation on the server thread and
// stop them in one tick behind a 409 fence; here creation is recorded after the call returns (a crash between the two
// loses the record), and stopping costs one bridge round trip per item (latency) and is not atomic.
import { Bridge } from './bridge.js';
import { Scope, ScopeItem, Store } from './state.js';

export function rootOf(mind: string) { return `mind:${mind}`; }

export function parseResult(resp: unknown): any {
  // MCP tool results arrive as {content: [{type: 'text', text}]} or an array of blocks; the bridge puts JSON in the text.
  const blocks: any[] = Array.isArray(resp) ? resp : (resp as any)?.content ?? [];
  for (const b of blocks) {
    if (b?.type === 'text') { try { return JSON.parse(b.text); } catch { return b.text; } }
  }
  return resp;
}

export class Scopes {
  constructor(private st: Store, private bridge: Bridge) {}

  ensure(path: string, mind: string): Scope {
    let s = this.st.s.scopes[path];
    if (!s) { s = this.st.s.scopes[path] = { path, mind, opened: Date.now(), items: [] }; }
    return s;
  }

  /** Record what an almighty tool call created, from its input and result. */
  record(mind: string, tool: string, input: any, resp: unknown) {
    const rec = this.st.s.minds[mind];
    if (!rec) return;
    const scope = this.ensure(rec.current, mind);
    const r = parseResult(resp);
    const res = r?.result ?? r;
    const add = (kind: ScopeItem['kind'], id: unknown, desc: string) => {
      if (id === undefined || id === null) return;
      scope.items.push({ kind, id: String(id), desc, t: Date.now() });
      this.st.ev('scope_item', { mind, scope: scope.path, kind, id: String(id), desc });
    };
    const gone = (kind: ScopeItem['kind'], id: unknown) => {
      for (const s of Object.values(this.st.s.scopes)) for (const it of s.items)
        if (it.kind === kind && !it.gone && (it.id === String(id) || it.desc === String(id))) it.gone = Date.now();
    };
    let method = '', p: any = input ?? {};
    switch (tool) {
      case 'rule': method = p.action === 'add' ? 'rule.add' : p.action === 'remove' ? 'rule.remove' : ''; break;
      case 'build': method = 'build'; break;
      case 'bot': method = p.action === 'spawn' ? 'bot.spawn' : p.action === 'remove' ? 'bot.remove' : ''; break;
      case 'area': method = p.action === 'prepare' ? 'area.prepare' : p.action === 'release' ? 'area.release' : ''; break;
      case 'job': method = p.cancel ? 'cancel' : ''; break;
      case 'call': method = p.method ?? ''; p = p.params ?? {}; break;
    }
    // The bridge's MCP tools answer in prose for some methods ("build job 3: done; change 9."): read the ids from it.
    let obj: any = res;
    if (typeof res === 'string') {
      const job = /\bjob (\d+)/.exec(res)?.[1], rule = /\brule (\d+)/.exec(res)?.[1], area = /\barea (\w+)/.exec(res)?.[1];
      obj = { job, rule, id: rule ?? area, name: p.name, event: p.event, text: res };
      if (/^(error|refused)/i.test(res)) return;
    }
    if (typeof obj !== 'object' || obj === null) return;
    const r2 = obj;
    const res2 = r2;
    switch (method) {
      case 'rule.add': add('rule', res2.rule ?? res2.id, `rule ${res2.name ?? ''} on ${res2.event ?? p.event}`); break;
      case 'rule.remove': gone('rule', p.id ?? p.name); break;
      case 'build': if (res2.job ?? res2.id) add('job', res2.job ?? res2.id, `build${/done/.test(res2.text ?? res2.state ?? '') ? ' (done)' : ''}`); break;
      case 'bot.spawn': add('bot', p.name, `bot ${p.name}`); break;
      case 'bot.remove': gone('bot', p.name); break;
      case 'area.prepare': add('area', res2.id ?? res2.area, 'prepared area'); break;
      case 'area.release': gone('area', p.id); break;
      case 'cancel': gone('job', p.id); break;
    }
    this.st.save();
  }

  subtree(path: string) {
    return Object.values(this.st.s.scopes).filter(s => s.path === path || s.path.startsWith(path + '/'));
  }

  /** Live items of a subtree, checked against the mod (rules list, jobs list, bots list). */
  async live(path: string) {
    const [rules, jobs, bots] = await Promise.all([
      this.bridge.call('rules').catch(() => null), this.bridge.call('jobs').catch(() => null), this.bridge.call('bots').catch(() => null)]);
    const ruleIds = new Set((Array.isArray(rules) ? rules : rules?.rules ?? []).map((r: any) => String(r.rule)));
    const jobArr: any[] = Array.isArray(jobs) ? jobs : jobs?.jobs ?? [];
    const liveJobs = new Set(jobArr.filter(j => !['done', 'failed', 'canceled', 'cancelled', 'undone'].includes(String(j.state))).map(j => String(j.id ?? j.job)));
    const botArr: any[] = Array.isArray(bots) ? bots : bots?.bots ?? [];
    const botNames = new Set(botArr.map(b => String(b.name)));
    const out: { scope: string; stopped?: number; items: ScopeItem[] }[] = [];
    for (const s of this.subtree(path)) {
      const items = s.items.filter(it => !it.gone && (
        it.kind === 'rule' ? ruleIds.has(it.id) : it.kind === 'job' ? liveJobs.has(it.id) : it.kind === 'bot' ? botNames.has(it.id) : true));
      out.push({ scope: s.path, stopped: s.stopped, items });
    }
    return out;
  }

  /** Stop a subtree: remove its rules, cancel its jobs, remove its bots, release its areas. */
  async stop(path: string, why: string) {
    const t0 = Date.now();
    const calls: Promise<unknown>[] = [];
    const done: string[] = [];
    for (const s of this.subtree(path)) {
      s.stopped = t0;
      for (const it of s.items) {
        if (it.gone) continue;
        const p = it.kind === 'rule' ? this.bridge.call('rule.remove', { id: Number(it.id) })
          : it.kind === 'job' ? this.bridge.call('cancel', { id: /^\d+$/.test(it.id) ? Number(it.id) : it.id })
          : it.kind === 'bot' ? this.bridge.call('bot.remove', { name: it.id })
          : this.bridge.call('area.release', { id: it.id });
        calls.push(p.then(() => { it.gone = Date.now(); done.push(`${it.kind} ${it.id}`); },
          (e) => { it.gone = Date.now(); this.st.ev('scope_stop_err', { item: it, err: String(e) }); }));
      }
    }
    await Promise.all(calls);
    this.st.save();
    this.st.ev('scope_stop', { path, why, items: done, ms: Date.now() - t0 });
    return done;
  }
}
