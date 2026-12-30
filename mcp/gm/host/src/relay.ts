// A mind's relay: the box's only door (FINAL §3.1, §6.2). One HTTP listener per mind on 127.0.0.1, so the port is the
// mind's identity (a shared listener could not tell boxes apart: V7). `/mcp` and `/rpc` go to the bridge with the
// mind's own token added; the model API's paths go there with the host's credential added; nothing else passes. Neither secret
// enters the box: whatever runs there (Claude Code, its shell, a script) holds only dummy values, and the relay
// replaces them. This is the credential proxy the Agent SDK documents for hosted agents ("run a proxy outside the
// agent's security boundary that injects credentials", secure-deployment § The proxy pattern); no library offers it
// for these two upstreams, so it is ours (about 100 lines, Node's own http).
import { randomBytes, timingSafeEqual } from 'node:crypto';
import http from 'node:http';
import https from 'node:https';
import type { AddressInfo } from 'node:net';
import zlib from 'node:zlib';

/** The credential the relay adds to model calls, read from the host's own environment (Claude Code's order). */
export interface ModelAuth {
  /** Where model calls go: the host's ANTHROPIC_BASE_URL, else the API. */
  upstream: string;
  /** The credential, set on every model call over whatever the box sent. */
  headers: Record<string, string>;
  /** The owner's `ANTHROPIC_CUSTOM_HEADERS`, which may hold a secret of their gateway: added to every model call, under
   * the request's own headers (Claude Code's `anthropic-beta` stays whole). */
  own: Record<string, string>;
  /** The variable the owner's credential came in. The box gets the relay's key under the same name, so that Claude Code
   * knows how the owner pays (a subscription: the one-hour prompt cache, the limits and their reset). Never the secret. */
  mode: 'ANTHROPIC_AUTH_TOKEN' | 'ANTHROPIC_API_KEY' | 'CLAUDE_CODE_OAUTH_TOKEN';
}

/** Headers that belong to one connection and its body, never the owner's to set. */
const HOP = ['host', 'connection', 'keep-alive', 'proxy-authorization', 'proxy-connection', 'te', 'trailer', 'transfer-encoding',
  'upgrade'];

/** `Name: Value` lines, as Claude Code reads `ANTHROPIC_CUSTOM_HEADERS`; a line that is no header is skipped. */
function customHeaders(text = ''): Record<string, string> {
  const out: Record<string, string> = {};
  for (const l of text.split('\n')) {
    const colon = l.indexOf(':');
    if (colon < 0) continue;
    const name = l.slice(0, colon).trim().toLowerCase(), value = l.slice(colon + 1).trim();
    if (HOP.includes(name) || name === 'content-length') continue;
    try {
      http.validateHeaderName(name);
      http.validateHeaderValue(name, value);
      out[name] = value;
    } catch { /* not a header */ }
  }
  return out;
}

/** The credential the host can inject, or undefined when it has none (a cloud provider, or only `claude auth login`). */
export function modelAuth(env: NodeJS.ProcessEnv = process.env): ModelAuth | undefined {
  const upstream = (env.ANTHROPIC_BASE_URL || 'https://api.anthropic.com').replace(/\/+$/, '');
  if (env.CLAUDE_CODE_USE_BEDROCK || env.CLAUDE_CODE_USE_VERTEX || env.CLAUDE_CODE_USE_FOUNDRY) return undefined;
  const own = customHeaders(env.ANTHROPIC_CUSTOM_HEADERS);
  if (env.ANTHROPIC_AUTH_TOKEN) return { upstream, own, headers: { authorization: `Bearer ${env.ANTHROPIC_AUTH_TOKEN}` }, mode: 'ANTHROPIC_AUTH_TOKEN' };
  if (env.ANTHROPIC_API_KEY) return { upstream, own, headers: { 'x-api-key': env.ANTHROPIC_API_KEY }, mode: 'ANTHROPIC_API_KEY' };
  if (env.CLAUDE_CODE_OAUTH_TOKEN)
    return { upstream, own, headers: { authorization: `Bearer ${env.CLAUDE_CODE_OAUTH_TOKEN}` }, mode: 'CLAUDE_CODE_OAUTH_TOKEN' };
  return undefined;
}

/** Request headers never forwarded: hop-by-hop, and every credential the box could have set. */
const DROP = new Set([...HOP, 'authorization', 'x-api-key']);

/** The paths a box may call and each one's methods: the model API's that Claude Code uses (nothing else of the
 * owner's account is reachable) and the bridge's MCP endpoint and `/rpc`. */
const MODEL_PATHS: Record<string, string[]> = { '/v1/messages': ['POST'], '/v1/messages/count_tokens': ['POST'], '/v1/models': ['GET'] };
const BRIDGE_PATHS: Record<string, string[]> = { '/mcp': ['GET', 'POST', 'DELETE'], '/rpc': ['POST'] };
/** Methods that carry no body: one that arrives with a body is refused, so no bytes follow a request upstream. */
const BODYLESS = new Set(['GET', 'HEAD', 'DELETE', 'OPTIONS']);
/** No connection reuse upstream: each box request gets a connection of its own, so nothing it sends can be read
 * as the start of another request. */
const httpAgent = new http.Agent({ keepAlive: false });
const httpsAgent = new https.Agent({ keepAlive: false });

/** Token counts of one model response, as the Messages API reports them. */
export interface Usage {
  input: number;
  output: number;
  /** All cache writes, and those among them that live an hour (dearer). */
  cacheWrite: number;
  cacheWrite1h?: number;
  cacheRead: number;
}

export interface RelayOptions {
  bridgeUrl: string;
  /** Read on every request, so a new token from the mod (`set`) applies at once. */
  token: () => string;
  auth: ModelAuth;
  /** Each model response's usage, for the host's meter (every call from the box, Claude Code's or a script's). */
  meter?: (model: string, u: Usage) => void;
  /** False while the owner's hourly budget is spent: model calls get 429 until it frees. */
  allowModel?: () => boolean;
}

export class Relay {
  port = 0;
  /** The box's only key: Claude Code and anything else in the box send it, the relay checks and replaces it. Without
   * it another process on the host machine could use the relay's credentials through its loopback port. */
  readonly key = randomBytes(24).toString('base64url');
  private server: http.Server;

  constructor(private o: RelayOptions) {
    this.server = http.createServer((req, res) => this.forward(req, res));
  }

  async start(): Promise<this> {
    await new Promise<void>((res, rej) => {
      this.server.once('error', rej);
      this.server.listen(0, '127.0.0.1', () => res());
    });
    this.port = (this.server.address() as AddressInfo).port;
    return this;
  }

  async close() {
    this.server.closeAllConnections();
    await new Promise<void>(r => this.server.close(() => r()));
  }

  private refuse(res: http.ServerResponse, code: number, why: string, headers: http.OutgoingHttpHeaders = {}) {
    res.writeHead(code, { 'content-type': 'text/plain', ...headers });
    res.end(`relay: ${why}`);
  }

  private keyed(req: http.IncomingMessage): boolean {
    const a = req.headers.authorization;
    const sent = req.headers['x-api-key'] ?? (typeof a === 'string' && a.startsWith('Bearer ') ? a.slice(7) : undefined);
    if (typeof sent !== 'string') return false;
    const x = Buffer.from(sent), y = Buffer.from(this.key);
    return x.length === y.length && timingSafeEqual(x, y);
  }

  private forward(req: http.IncomingMessage, res: http.ServerResponse) {
    const url = req.url ?? '';
    // Origin-form only: an absolute URL or `//host` would make the relay send its credentials elsewhere.
    if (!url.startsWith('/') || url.startsWith('//')) return this.refuse(res, 400, 'origin-form request targets only');
    const q = url.indexOf('?');
    const pathname = q < 0 ? url : url.slice(0, q);
    const bridge = Object.hasOwn(BRIDGE_PATHS, pathname);
    if (!bridge && !Object.hasOwn(MODEL_PATHS, pathname)) return this.refuse(res, 404, `no such path: ${pathname.slice(0, 100)}`);
    const methods = bridge ? BRIDGE_PATHS[pathname] : MODEL_PATHS[pathname];
    if (!this.keyed(req)) return this.refuse(res, 401, 'the box key is missing');
    const method = req.method ?? 'GET';
    if (!methods.includes(method)) return this.refuse(res, 405, `${method} is not allowed on ${pathname}`);
    const body = req.headers['transfer-encoding'] !== undefined || Number(req.headers['content-length'] ?? 0) > 0;
    if (BODYLESS.has(method) && body) return this.refuse(res, 400, `${method} with a body`);
    if (!bridge && this.o.allowModel && !this.o.allowModel()) 
      return this.refuse(res, 429, "the owner's hourly budget is spent", { 'x-should-retry': 'false' });
    const base = new URL(bridge ? this.o.bridgeUrl : this.o.auth.upstream);
    const target = new URL(base.href.replace(/\/+$/, '') + url);
    if (target.origin !== base.origin) return this.refuse(res, 400, 'target outside the upstream');
    const headers: http.OutgoingHttpHeaders = bridge ? {} : { ...this.o.auth.own };
    for (const [k, v] of Object.entries(req.headers)) if (!DROP.has(k) && v !== undefined) headers[k] = v;
    if (bridge) headers.authorization = `Bearer ${this.o.token()}`;
    else Object.assign(headers, this.o.auth.headers);
    const metered = pathname === '/v1/messages' && method === 'POST' && this.o.meter;
    // Only encodings the meter can read.
    if (metered) headers['accept-encoding'] = 'gzip, deflate, br';
    const lib = target.protocol === 'https:' ? https : http;
    const up = lib.request(target, { method, headers, agent: lib === https ? httpsAgent : httpAgent }, r => {
      res.writeHead(r.statusCode ?? 502, r.headers);
      if (metered) tapUsage(r, String(r.headers['content-type'] ?? ''), String(r.headers['content-encoding'] ?? ''), this.o.meter!);
      r.pipe(res);
    });
    up.on('error', e => {
      if (!res.headersSent) res.writeHead(502, { 'content-type': 'text/plain' });
      res.end(`relay: ${e.message}`);
    });
    res.on('close', () => up.destroy());
    req.pipe(up);
  }
}

/** Reads `usage` from a Messages response as it passes: a JSON body, or the SSE stream's `message_start` and
 * `message_delta` events (the API's own fields; no tokenizer of ours). A compressed body is decompressed for reading. */
export function tapUsage(r: NodeJS.ReadableStream, type: string, encoding: string, meter: (model: string, u: Usage) => void) {
  let src: NodeJS.ReadableStream = r;
  if (encoding === 'gzip') src = r.pipe(zlib.createGunzip());
  else if (encoding === 'br') src = r.pipe(zlib.createBrotliDecompress());
  else if (encoding === 'deflate') src = r.pipe(zlib.createInflate());
  else if (encoding && encoding !== 'identity') return;
  const u: Usage = { input: 0, output: 0, cacheWrite: 0, cacheRead: 0 };
  let model = '';
  const take = (x: Record<string, unknown> | undefined) => {
    if (!x) return;
    const n = (k: string) => (typeof x[k] === 'number' ? (x[k] as number) : undefined);
    u.input = n('input_tokens') ?? u.input;
    u.output = n('output_tokens') ?? u.output;
    u.cacheWrite = n('cache_creation_input_tokens') ?? u.cacheWrite;
    u.cacheRead = n('cache_read_input_tokens') ?? u.cacheRead;
    const hour = (x.cache_creation as { ephemeral_1h_input_tokens?: number } | undefined)?.ephemeral_1h_input_tokens;
    if (hour) u.cacheWrite1h = hour;
  };
  const sse = type.includes('text/event-stream');
  let buf = '';
  const line = (l: string) => {
    if (!l.startsWith('data:')) return;
    try {
      const ev = JSON.parse(l.slice(5));
      if (ev.type === 'message_start') { model = ev.message?.model ?? model; take(ev.message?.usage); }
      else if (ev.type === 'message_delta') take(ev.usage);
    } catch { /* not JSON: skip */ }
  };
  src.on('data', (c: Buffer) => {
    buf += c.toString('utf8');
    if (!sse) { if (buf.length > 64 << 20) buf = ''; return; }
    let i;
    while ((i = buf.indexOf('\n')) >= 0) { line(buf.slice(0, i).trimEnd()); buf = buf.slice(i + 1); }
  });
  // Metered once, at the end or when the stream is cut (a stop, or a box that hangs up): what the API reported so far
  // was billed all the same.
  let done = false;
  const finish = (whole: boolean) => {
    if (done) return;
    done = true;
    if (sse) { if (whole) line(buf.trimEnd()); }
    else if (whole) try { const b = JSON.parse(buf); model = b.model ?? ''; take(b.usage); } catch { /* no usage */ }
    if (u.input + u.output + u.cacheWrite + u.cacheRead > 0) meter(model, u);
  };
  src.on('end', () => finish(true));
  src.on('error', () => finish(false));
  // A response cut before it was whole (the box hung up, a stop): count what was seen.
  r.on('close', () => { if (!(r as { complete?: boolean }).complete) finish(false); });
}
