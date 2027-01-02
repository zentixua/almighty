// A stand-in for the model behind the real bundled Claude Code (engine.test.ts): the Messages API on a local port, each
// answer decided by the test from the request. Nothing leaves the machine and nothing is paid.
import http from 'node:http';
import type { AddressInfo } from 'node:net';

export interface ModelRequest {
  model: string;
  system?: { text: string; cache_control?: { ttl?: string } }[];
  output_config?: { effort?: string };
  messages: { role: string; content: string | Record<string, any>[] }[];
  tools?: { name: string; description?: string }[];
}
export interface Answer {
  text?: string;
  tools?: { name: string; input: Record<string, unknown> }[];
  /** What the answer used, beside a few tokens. */
  usage?: Record<string, unknown>;
  /** Milliseconds before the answer goes on after its first event. */
  delay?: number;
  /** The answer goes on only once this holds: for an order of events that no delay promises on a slow machine. */
  after?: () => boolean;
  /** An HTTP error instead of an answer, with these headers. */
  status?: number;
  headers?: Record<string, string>;
}

export class FakeModel {
  url = '';
  readonly requests: ModelRequest[] = [];
  /** The headers of each request. */
  readonly headers: http.IncomingHttpHeaders[] = [];
  private server = http.createServer((q, r) => this.serve(q, r));

  constructor(private answer: (r: ModelRequest) => Answer | undefined = () => undefined) {}

  async start() {
    await new Promise<void>(r => this.server.listen(0, '127.0.0.1', r));
    this.url = `http://127.0.0.1:${(this.server.address() as AddressInfo).port}`;
    return this;
  }

  async close() {
    this.server.closeAllConnections();
    await new Promise<void>(r => this.server.close(() => r()));
  }

  /** Requests whose conversation holds `text`. */
  holding(text: string) { return this.requests.filter(r => said(r).includes(text)); }

  private async serve(q: http.IncomingMessage, r: http.ServerResponse) {
    let body = '';
    for await (const c of q) body += c;
    if (q.method !== 'POST' || new URL(q.url!, this.url).pathname !== '/v1/messages') { r.writeHead(404).end('{}'); return; }
    const req = JSON.parse(body) as ModelRequest;
    this.requests.push(req);
    this.headers.push(q.headers);
    const a = this.answer(req) ?? { text: 'ok' };
    const n = this.requests.length;
    const blocks = [...(a.text ? [{ type: 'text', text: a.text }] : []),
      ...(a.tools ?? []).map((t, i) => ({ type: 'tool_use', id: `toolu_${n}_${i}`, name: t.name, input: t.input }))];
    const ev = (o: { type: string } & Record<string, unknown>) => r.write(`event: ${o.type}\ndata: ${JSON.stringify(o)}\n\n`);
    if (a.status) {
      const type = { 401: 'authentication_error', 404: 'not_found_error', 429: 'rate_limit_error', 503: 'api_error', 529: 'overloaded_error' }[a.status] ?? 'invalid_request_error';
      r.writeHead(a.status, { 'content-type': 'application/json', ...a.headers }).end(JSON.stringify({ type: 'error', error: { type, message: 'refused' } }));
      return;
    }
    r.writeHead(200, { 'content-type': 'text/event-stream' });
    ev({ type: 'message_start', message: { id: `msg_${n}`, type: 'message', role: 'assistant', model: req.model, content: [],
      stop_reason: null, stop_sequence: null, usage: { input_tokens: 10, output_tokens: 1, ...a.usage } } });
    if (a.delay) await new Promise(res => setTimeout(res, a.delay));
    while (a.after && !a.after() && !r.destroyed) await new Promise(res => setTimeout(res, 5));
    blocks.forEach((b, index) => {
      ev({ type: 'content_block_start', index, content_block: b.type === 'text' ? { type: 'text', text: '' } : { ...b, input: {} } });
      ev({ type: 'content_block_delta', index, delta: 'text' in b ? { type: 'text_delta', text: b.text }
        : { type: 'input_json_delta', partial_json: JSON.stringify((b as { input: unknown }).input) } });
      ev({ type: 'content_block_stop', index });
    });
    ev({ type: 'message_delta', delta: { stop_reason: a.tools?.length ? 'tool_use' : 'end_turn', stop_sequence: null }, usage: { output_tokens: 5, ...a.usage } });
    ev({ type: 'message_stop' });
    r.end();
  }
}

/** The conversation of a request as one text. */
export const said = (r: ModelRequest) => JSON.stringify(r.messages);
/** The tool results in it, as texts, in order. */
export const results = (r: ModelRequest) => r.messages.flatMap(m => (Array.isArray(m.content) ? m.content : []))
  .filter(c => c.type === 'tool_result').map(c => JSON.stringify(c.content));
