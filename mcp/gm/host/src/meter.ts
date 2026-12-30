// The relay's meter: what a box's model calls cost. Every call from a box goes through its relay, Claude Code's own and any
// script's, and the provider's answer says there what was used. What that costs is asked of Claude Code: a session of
// the host's own, outside every box, gets the same usage from a local stand-in for the provider and says its price. So
// a boxed mind's spend is Claude Code's own number for each call, right when the call ends, whatever the provider
// charges for (cache, searches, long prompts, speed), and no price or ratio stands in the host to go stale.
//
// Why not the box's own Claude Code, which says its cost with every result: it never sees a script's calls, it speaks
// only after a turn, and whatever runs in the box can write in its name. Why not a price list: there is no published
// one to read, and Claude Code, which carries its own, has no call that only prices.
import fs from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import type { Query, SDKResultMessage, SDKUserMessage } from '@anthropic-ai/claude-agent-sdk';
import type { QueryFn } from './mind.js';
import type { Usage } from './relay.js';

/** How long Claude Code may take to price one call, its start included (a fraction of a second as a rule). */
const PRICE_MS = 10_000;
/** The pricing session ends after this long without a call: it holds some 150 MB. */
const IDLE_MS = 60_000;

/** A call that got no price is asked for again with the next calls, and given up after this many rounds: one that Claude
 * Code can never price must not hold the minds for good. */
const ROUNDS = 5;

interface Call { model: string; usage: Usage; rounds: number; priced: (usd: number) => void }

export class Meter {
  private calls: Call[] = [];
  private work: Promise<void> = Promise.resolve();
  private session?: PriceSession;
  private idle?: NodeJS.Timeout;
  private closed = false;

  /** `dir`: a folder of the pricing session's own. `failed`: a call got no price in this round (`lost`: it never will). */
  constructor(private query: QueryFn, private dir: string,
              private failed: (model: string, usage: Usage, error: string, lost: boolean) => void) {}

  /** Asks what one model call cost, after those before it; `priced` is told the USD, once. */
  add(model: string, usage: Usage, priced: (usd: number) => void) {
    this.calls.push({ model, usage, rounds: 0, priced });
    void this.settled();
  }

  /** Once the calls added so far, and no later one, were asked for: whether none is left without a price. */
  async settled(): Promise<boolean> {
    const last = this.calls.at(-1);
    await (this.work = this.work.then(() => this.round(last)));
    return !this.calls.some(c => c.rounds);
  }

  close() {
    this.closed = true;
    this.drop();
  }

  private async round(last: Call | undefined) {
    clearTimeout(this.idle);
    while (last && this.calls.includes(last) && !this.closed) {
      const c = this.calls[0];
      let usd: number;
      try {
        // Its process may have died since the last call: a new one is asked before the call counts as failed.
        usd = await this.price(c).catch(() => this.price(c));
      } catch (e) {
        this.calls.shift();
        const lost = ++c.rounds >= ROUNDS;
        if (!lost) this.calls.push(c);
        this.failed(c.model, c.usage, String(e), lost);
        return;
      }
      this.calls.shift();
      c.priced(usd);
    }
    if (this.session) this.idle = setTimeout(() => this.drop(), IDLE_MS).unref();
  }

  private async price(c: Call): Promise<number> {
    let late: NodeJS.Timeout | undefined;
    try {
      this.session ??= new PriceSession(this.query, this.dir);
      return await Promise.race([this.session.price(c.model, c.usage),
        new Promise<never>((_, no) => { late = setTimeout(() => no(new Error('Claude Code did not answer')), PRICE_MS); })]);
    } catch (e) {
      this.drop();
      throw e;
    } finally {
      clearTimeout(late);
    }
  }

  private drop() {
    clearTimeout(this.idle);
    this.session?.close();
    this.session = undefined;
  }
}

/** A Claude Code with no tools, settings or credential, whose provider is a local port that answers with a given usage. */
class PriceSession {
  private usage?: Usage;
  private say!: (text: string) => void;
  private started?: Promise<Query>;
  private results?: AsyncIterator<unknown>;
  private closed = false;
  private used = false;
  private readonly provider = http.createServer((req, res) => void this.answer(req, res).catch(() => res.destroy()));

  constructor(private query: QueryFn, private dir: string) {}

  async price(model: string, usage: Usage): Promise<number> {
    const q = await (this.started ??= this.start());
    // Claude Code sends nothing more in a conversation whose last usage filled its context.
    const before = this.used ? await this.turn('/clear') : 0;
    this.used = true;
    // A model the owner's managed settings keep from Claude Code is priced as one it does not know: at its default's rate.
    await q.setModel(model || undefined).catch(() => q.setModel());
    this.usage = usage;
    const cost = await this.turn('price') - before;
    if (this.usage || !(cost >= 0)) throw new Error('Claude Code gave no price');
    return cost;
  }

  close() {
    this.closed = true;
    void this.started?.then(q => q.close(), () => {});
    this.provider.close();
    this.provider.closeAllConnections();
  }

  private async start(): Promise<Query> {
    await new Promise<void>((yes, no) => this.provider.once('error', no).listen(0, '127.0.0.1', yes));
    if (this.closed) throw new Error('closed');
    fs.mkdirSync(this.dir, { recursive: true, mode: 0o700 });
    const input: string[] = [];
    let wake: (() => void) | undefined;
    this.say = text => { input.push(text); wake?.(); };
    async function* said(): AsyncGenerator<SDKUserMessage> {
      for (;;) {
        for (let text; (text = input.shift());) yield { type: 'user', message: { role: 'user', content: text }, parent_tool_use_id: null };
        await new Promise<void>(r => (wake = r));
      }
    }
    const q = this.query({ prompt: said(), options: {
      cwd: this.dir, tools: [], settingSources: [], strictMcpConfig: true, persistSession: false, systemPrompt: 'price', title: 'price',
      env: { PATH: process.env.PATH, HOME: this.dir, CLAUDE_CONFIG_DIR: this.dir, CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: '1',
        ANTHROPIC_BASE_URL: `http://127.0.0.1:${(this.provider.address() as AddressInfo).port}`, ANTHROPIC_API_KEY: 'none' },
    } });
    this.results = q[Symbol.asyncIterator]();
    return q;
  }

  /** Says `text`; the session's cost once it is answered. */
  private async turn(text: string): Promise<number> {
    this.say(text);
    for (;;) {
      const { value, done } = await this.results!.next();
      if (done) throw new Error('Claude Code ended');
      const m = value as SDKResultMessage;
      if (m.type !== 'result') continue;
      if (m.is_error) throw new Error(`Claude Code failed: ${'result' in m ? m.result : m.errors.join('; ')}`);
      return m.total_cost_usd;
    }
  }

  /** The provider's side: the turn's request gets the usage, once; any other (a new model is tried with a short one)
   * costs nothing. */
  private async answer(req: http.IncomingMessage, res: http.ServerResponse) {
    let body = '';
    for await (const c of req) body += c;
    if (req.method !== 'POST' || req.url?.split('?', 1)[0] !== '/v1/messages') { res.writeHead(404).end(); return; }
    const call = JSON.parse(body) as { model: string; stream?: boolean };
    const usage = this.usage ?? { input_tokens: 0, output_tokens: 0 };
    if (call.stream) this.usage = undefined;
    const message = { id: 'msg_price', type: 'message', role: 'assistant', model: call.model, stop_sequence: null };
    const text = { type: 'text', text: 'ok' };
    if (!call.stream) {
      res.writeHead(200, { 'content-type': 'application/json' })
        .end(JSON.stringify({ ...message, content: [text], stop_reason: 'end_turn', usage: { input_tokens: 0, output_tokens: 0 } }));
      return;
    }
    const ev = (e: { type: string } & Record<string, unknown>) => res.write(`event: ${e.type}\ndata: ${JSON.stringify(e)}\n\n`);
    res.writeHead(200, { 'content-type': 'text/event-stream' });
    ev({ type: 'message_start', message: { ...message, content: [], stop_reason: null, usage } });
    ev({ type: 'content_block_start', index: 0, content_block: { ...text, text: '' } });
    ev({ type: 'content_block_delta', index: 0, delta: { ...text, type: 'text_delta' } });
    ev({ type: 'content_block_stop', index: 0 });
    ev({ type: 'message_delta', delta: { stop_reason: 'end_turn', stop_sequence: null }, usage });
    ev({ type: 'message_stop' });
    res.end();
  }
}
