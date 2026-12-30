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
import { allowedBy, type WebPolicy } from './box-spec.js';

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
/** The largest model call taken in, in bytes: the Messages API's own limit is 32 MB. */
const MAX_CALL = 64 << 20;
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
  /** The web the mind has, read on every call. */
  web: () => WebPolicy;
  /** A tool of this type was left out of a call (`fitCall`): told once per type. */
  leftOut?: (type: string) => void;
  /** Each model response's usage, for the host's meter (every call from the box, Claude Code's or a script's). */
  meter?: (model: string, u: Usage) => void;
  /** False while the owner's hourly budget is spent: model calls get 429 until it frees. */
  allowModel?: () => boolean;
}

/** The beta that lets a model call name MCP servers for the provider to call. */
const PROVIDER_MCP = /^mcp-client-/;
/** How many types of left-out tools a relay reports. */
const TOLD = 50;

/**
 * Fits a model call to `web` where that is limited (no `web`, or a `domains` list), because the provider can reach the web
 * for a caller by itself. The call keeps the tools whoever sent it runs (`custom`) and, with `web`, the provider's web
 * search (Claude Code's WebSearch, which no list limits); a tool of another type is left out, so that one Claude Code is
 * new to never stops a mind. An address for the provider to open passes when the box itself may reach its host.
 * Changes `call`; `refused` names what cannot be left out.
 */
export function fitCall(call: unknown, web: WebPolicy): { refused?: string; left: string[] } {
  const left: string[] = [];
  if (!isObject(call)) return { refused: 'a call that is not a JSON object', left };
  if (call.tools != null) {
    const had = (Array.isArray(call.tools) ? call.tools : [call.tools]) as unknown[];
    const kept = had.filter(t => {
      const type = isObject(t) ? t.type ?? 'custom' : typeof t;
      if (type === 'custom' || (web.open && typeof type === 'string' && type.startsWith('web_search_'))) return true;
      left.push(name(type));
      return false;
    });
    if (left.length) {
      call.tools = kept;
      // A choice needs a tool to choose, and the one it names.
      const choice = call.tool_choice;
      if (!kept.length || (isObject(choice) && choice.type === 'tool' && !kept.some(t => isObject(t) && t.name === choice.name))) delete call.tool_choice;
    }
  }
  if (Array.isArray(call.mcp_servers) ? call.mcp_servers.length : call.mcp_servers != null) return { refused: 'MCP servers of the provider', left };
  // Content blocks lie in the system prompt, the messages, and the results and documents inside them.
  const content = (c: unknown): string | undefined => {
    for (const b of Array.isArray(c) ? c : [c]) {
      if (!isObject(b)) continue;
      const s = b.source;
      if (isObject(s) && !['base64', 'text', 'content'].includes(s.type as string)) {
        if (s.type !== 'url') return `a source of type ${name(s.type)}`;
        const host = typeof s.url === 'string' && URL.canParse(s.url) ? new URL(s.url).hostname : '';
        if (!host || !allowedBy(web, host)) return `the web address ${name(s.url)}`;
      }
      const inner = content(b.content) ?? (isObject(s) ? content(s.content) : undefined);
      if (inner) return inner;
    }
    return undefined;
  };
  return { refused: content(call.system) ?? content(call.messages), left };
}

const isObject = (x: unknown): x is Record<string, unknown> => typeof x === 'object' && x !== null && !Array.isArray(x);
const name = (x: unknown) => String(x).slice(0, 60);

export class Relay {
  port = 0;
  /** The box's only key: Claude Code and anything else in the box send it, the relay checks and replaces it. Without
   * it another process on the host machine could use the relay's credentials through its loopback port. */
  readonly key = randomBytes(24).toString('base64url');
  private server: http.Server;
  private readonly told = new Set<string>();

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
    // Any public host is the mind's to reach: nothing to look at, so the call streams through.
    const web = this.o.web();
    if (!bridge && method === 'POST' && !(web.open && !web.domains.length)) return this.takeCall(req, res, call => this.send(req, res, call));
    this.send(req, res);
  }

  /** Sends a request on, with its secret added: its body as it comes, or `call`. */
  private send(req: http.IncomingMessage, res: http.ServerResponse, call?: Buffer) {
    const { url = '', method = 'GET' } = req;
    const pathname = url.split('?', 1)[0];
    const bridge = Object.hasOwn(BRIDGE_PATHS, pathname);
    const base = new URL(bridge ? this.o.bridgeUrl : this.o.auth.upstream);
    const target = new URL(base.href.replace(/\/+$/, '') + url);
    if (target.origin !== base.origin) return this.refuse(res, 400, 'target outside the upstream');
    const headers: http.OutgoingHttpHeaders = bridge ? {} : { ...this.o.auth.own };
    const sent = { ...req.headers };
    // The provider's MCP servers need a beta, which only the owner's own headers may ask for.
    if (!bridge && typeof sent['anthropic-beta'] === 'string')
      sent['anthropic-beta'] = sent['anthropic-beta'].split(',').map(b => b.trim()).filter(b => b && !PROVIDER_MCP.test(b)).join(',') || undefined;
    for (const [k, v] of Object.entries(sent)) if (!DROP.has(k) && v !== undefined) headers[k] = v;
    if (bridge) headers.authorization = `Bearer ${this.o.token()}`;
    else Object.assign(headers, this.o.auth.headers);
    if (call) headers['content-length'] = call.length;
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
    if (call === undefined) req.pipe(up); else up.end(call);
  }

  /** Takes in a model call, fits it to the mind's web (`fitCall`), passes it on and keeps nothing of it. What goes on is
   * the call as it was read (Claude Code's own comes out byte for byte the same), so the provider reads what was looked at. */
  private takeCall(req: http.IncomingMessage, res: http.ServerResponse, pass: (call: Buffer) => void) {
    if ((req.headers['content-encoding'] ?? 'identity') !== 'identity') return this.refuse(res, 415, 'a model call is plain JSON');
    let parts: Buffer[] = [];
    let size = 0;
    req.on('data', (c: Buffer) => {
      size += c.length;
      if (size <= MAX_CALL) { parts.push(c); return; }
      if (parts.length) this.refuse(res, 413, `a model call is at most ${MAX_CALL >> 20} MiB`, { connection: 'close' });
      parts = [];
    });
    req.on('end', () => {
      if (size > MAX_CALL) return;
      // The box is not trusted: a call too deep to walk or write again is refused like one that is no JSON.
      let body: Buffer, fit: ReturnType<typeof fitCall>;
      try {
        const call: unknown = JSON.parse(Buffer.concat(parts).toString('utf8'));
        parts = [];
        fit = fitCall(call, this.o.web());
        body = Buffer.from(JSON.stringify(call));
      } catch { return this.refuse(res, 400, 'a model call is JSON'); }
      if (fit.refused) return this.refuse(res, 400, `this mind may not use ${fit.refused} (${this.o.web().open ? "outside the owner's `domains`" : 'its rights give it no `web`'})`);
      for (const type of fit.left) if (this.told.size < TOLD && !this.told.has(type)) { this.told.add(type); this.o.leftOut?.(type); }
      pass(body);
    });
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
