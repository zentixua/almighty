// Test doubles: a fake bridge (a real HTTP server speaking the host protocol, so the real Bridge client is exercised)
// and the fake Claude Code (the host's stub, src/stub.ts: a Query that answers turns, reports background tasks and
// honours interrupt and stopTask).
import fs from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import os from 'node:os';
import path from 'node:path';
import type { Item, MindInfo } from '../src/protocol.js';

const temps: string[] = [];
process.on('exit', () => {
  for (const dir of temps) try {
    fs.rmSync(dir, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 });
  } catch (e) {
    console.error(`left behind: ${dir}: ${e}`);   // a folder still in use is no fault of what was tested
  }
});

/** A new temp folder, removed when the test process ends. */
export function tempDir(prefix: string): string {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), prefix));
  temps.push(dir);
  return dir;
}

/** `token`: the bearer the call came with (`host-token`, or a mind's own). */
export interface Call { method: string; params: any; token?: string }

export class FakeBridge {
  url = '';
  calls: Call[] = [];
  minds: MindInfo[] = [];
  base = 'BASE INSTRUCTION';
  /** The base instruction is answered after this: until then a mind's process is starting. */
  baseWaits?: Promise<void>;
  /** Every item ever queued, with its seq; host.poll returns those after `after`. */
  log: { seq: number; item: Item }[] = [];
  /** Items the mod hands out again after `host.minds` (unacked deliveries, unconfirmed stops). */
  redeliver: Item[] = [];
  down = false;
  /** Methods answered with an error (recorded all the same). */
  refuse = new Set<string>();
  /** The status they are answered with. */
  refusal = 503;
  /** A mind's current scope as `scopes` answers its own token (absent: its root, `mind:<name>`). */
  current = new Map<string, string>();
  private seq = 0;
  private waiters: (() => void)[] = [];
  private server = http.createServer((req, res) => this.serve(req, res));

  async start() {
    await new Promise<void>(r => this.server.listen(0, '127.0.0.1', r));
    this.url = `http://127.0.0.1:${(this.server.address() as AddressInfo).port}`;
    return this;
  }

  async close() {
    this.wake();
    this.server.closeAllConnections();
    await new Promise<void>(r => this.server.close(() => r()));
  }

  /** Answers the waiting poll now, with nothing: a host that is stopping need not sit it out. */
  wake() { for (const w of this.waiters.splice(0)) w(); }

  push(...items: Item[]) {
    for (const item of items) this.log.push({ seq: ++this.seq, item });
    this.wake();
  }

  /** The bridge goes away under the host's poll and comes back, as when the server restarts. */
  async gap(meanwhile = () => {}) {
    const before = this.of('host.minds').length;
    this.down = true;
    this.wake();
    this.server.closeAllConnections();
    await new Promise(r => setTimeout(r, 300));
    meanwhile();
    this.down = false;
    await waitFor(() => this.of('host.minds').length > before, 'minds read again', 5000);
  }

  of(method: string) { return this.calls.filter(c => c.method === method).map(c => c.params); }

  private async serve(req: http.IncomingMessage, res: http.ServerResponse) {
    let body = '';
    for await (const c of req) body += c;
    if (this.down) { res.destroy(); return; }
    if (req.method !== 'POST') return this.reply(res, 405, {});   // Claude Code asks for a notification stream
    const { id, method, params } = JSON.parse(body);
    const token = (req.headers.authorization ?? '').replace(/^Bearer /, '');
    const mind = this.minds.find(m => m.token === token);
    if (token !== 'host-token' && !mind) return this.reply(res, 401, { ok: false, error: { code: 'auth', message: 'no' } });
    this.calls.push({ method, params, token });
    if (this.refuse.has(method)) return this.reply(res, this.refusal, { ok: false, error: { code: 'busy', message: 'refused' } });
    if (req.url === '/mcp') return this.mcp(res, id, method, params);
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
        if (again.length) this.push(...again);
        return ok(this.minds);
      }
      case 'scopes':
        return ok({ current: mind ? this.current.get(mind.name) ?? `mind:${mind.name}` : 'agent:host', scopes: [] });
      case 'file':
        await this.baseWaits;
        return ok({ text: this.base, version: 'v1' });
      default:
        return ok({});
    }
  }

  /** The bridge's MCP endpoint, for the real Claude Code (engine.test.ts): its tools take `callMs`. */
  callMs = 0;
  /** The mod's version, as it stands in its jar. */
  version = '1';
  tools = ['say', 'build'];
  private async mcp(res: http.ServerResponse, id: unknown, method: string, params: any) {
    if (id === undefined) { res.writeHead(202).end(); return; }
    if (method === 'tools/call' && this.callMs) await new Promise(r => setTimeout(r, this.callMs));
    const result = method === 'initialize'
      ? { protocolVersion: params.protocolVersion, capabilities: { tools: {} }, serverInfo: { name: 'almighty', version: this.version }, instructions: 'SERVER INSTRUCTIONS' }
      : method === 'tools/list' ? { tools: this.tools.map(name => ({ name, description: 'Say.', inputSchema: { type: 'object', properties: { text: { type: 'string' } } } })) }
        : method === 'tools/call' ? { content: [{ type: 'text', text: 'said' }] } : {};
    this.reply(res, 200, { jsonrpc: '2.0', id, result });
  }

  private reply(res: http.ServerResponse, status: number, body: unknown) {
    res.writeHead(status, { 'content-type': 'application/json' });
    res.end(JSON.stringify(body));
  }
}

/** The fake Claude Code is the host's own stub (src/stub.ts), driven by hand (`manual`, `finish()`, `crash()` …). */
export { StubClaude as FakeClaude, StubQuery as FakeQuery, lostSessions, savedTotals, type Seen } from '../src/stub.js';

/** Waits for `cond`, up to `ms` of this process's own running time: the limit counts naps, not the clock. A machine that
 * stands still (a CI runner did, for seconds) stops the host as well, and by the clock the wait would be over before the
 * host had a turn to answer. */
export async function waitFor(cond: () => unknown, what = 'condition', ms = 3000) {
  const nap = 5;
  for (let left = ms; !cond(); left -= nap) {
    if (left <= 0) throw new Error(`timed out waiting for ${what}`);
    await new Promise(r => setTimeout(r, nap));
  }
}
