// A mind's relay: the box's only door. One HTTP listener per mind on 127.0.0.1, so the port is the
// mind's identity (a shared listener could not tell boxes apart). `/mcp` and `/rpc` go to the bridge with the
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
/** The largest model call taken in, in bytes: far above a full context, below what the host can read at once with
 * little memory (the Messages API itself takes 128 MB). */
const MAX_CALL = 64 << 20;
/** The most values in one (`structure`): what bytes turn into when read. A full context of a million tokens holds half a
 * million at the very most, a real one far fewer; two million take a quarter of a second. */
const MAX_VALUES = 2_000_000;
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
  /** Web searches the provider made, which cost a fee each. */
  searches?: number;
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
/** The most bytes of model calls a relay holds at once (the box is not trusted, and this memory is the host's), and how
 * long one may take to come in. */
const MAX_HELD = 128 << 20;
const CALL_MS = 60_000;
/** How long the rest of a refused call is still read, and thrown away: closed under it, the connection takes the refusal along. */
const REST_MS = 5000;
/** How many types of left-out tools a relay reports. */
const TOLD = 50;

/**
 * Fits a model call to `web` where that is limited (no `web`, or a `domains` list), because the provider can reach the web
 * for a caller by itself. One rule for a tool wherever it is defined (`tools`, or a block of a message): the call keeps
 * the tools whoever sent it runs (`custom`) and, with `web`, the provider's web search (Claude Code's WebSearch, which no
 * list limits). A tool of another type is left out with what names it, so that one Claude Code is new to never stops a
 * mind; a block of an unknown type passes for the same reason. An address for the provider to open passes when the box
 * itself may reach its host. Changes `call`; `refused` names what cannot be left out.
 */
export function fitCall(call: unknown, web: WebPolicy): { refused?: string; left: string[] } {
  const left: string[] = [];
  if (!isObject(call)) return { refused: 'a call that is not a JSON object', left };
  if (Array.isArray(call.mcp_servers) ? call.mcp_servers.length : call.mcp_servers != null) return { refused: 'MCP servers of the provider', left };
  const kept = new Set<unknown>(), gone = new Set<unknown>();
  const has = (tool: unknown) => {
    const type = isObject(tool) ? tool.type ?? 'custom' : typeof tool;
    const ok = type === 'custom' || (web.open && typeof type === 'string' && type.startsWith('web_search_'));
    if (!ok) left.push(name(type));
    if (isObject(tool)) (ok ? kept : gone).add(tool.name);
    return ok;
  };
  if (call.tools != null) call.tools = only(Array.isArray(call.tools) ? call.tools : [call.tools], has);
  // Content blocks lie in the system prompt, the messages, and the results and documents inside them. Text and what a
  // tool was given (`input`) are data.
  let refused: string | undefined;
  const defined = (b: unknown): boolean => {
    if (!isObject(b)) return true;
    if (b.type === 'container_upload') refused ??= 'a file of the provider';
    const s = b.source;
    if (isObject(s)) {
      if (s.type === 'url') {
        const u = typeof s.url === 'string' && URL.canParse(s.url) ? new URL(s.url) : undefined;
        if (!u || !/^https?:$/.test(u.protocol) || !allowedBy(web, u.hostname)) refused ??= `the web address ${name(s.url)}`;
        // The address as it was read, so that the provider reads the same host.
        else s.url = u.href;
      } else if (!['base64', 'text', 'content'].includes(s.type as string)) refused ??= `a source of type ${name(s.type)}`;
      inside(s, 'content', defined);
    }
    for (const t of [b, b.tool]) if (isObject(t) && 'definition' in t && !has(t.definition)) return false;
    if (Array.isArray(b.tools)) b.tools = only(b.tools, has);
    inside(b, 'content', defined);
    inside(b, 'tool_changes', defined);
    return true;
  };
  // Then what names a tool that was left out goes too (every MCP toolset of the provider is).
  const named = (b: unknown): boolean => {
    if (!isObject(b)) return true;
    for (const t of [b, b.tool]) {
      if (!isObject(t)) continue;
      if (t.type === 'mcp_tool_reference' || t.type === 'mcp_toolset_reference') return false;
      const tool = t.tool_name ?? t.name;
      if (t.type === 'tool_reference' && gone.has(tool) && !kept.has(tool)) return false;
    }
    if (isObject(b.source)) inside(b.source, 'content', named);
    inside(b, 'content', named);
    inside(b, 'tool_changes', named);
    return true;
  };
  const walk = (keep: (b: unknown) => boolean) => {
    inside(call, 'system', keep);
    // A message all of whose blocks were left out goes with them: the API takes no empty one.
    if (Array.isArray(call.messages)) call.messages = only(call.messages, m => {
      if (!isObject(m)) return true;
      const had = Array.isArray(m.content) && m.content.length;
      inside(m, 'content', keep);
      return !had || (m.content as unknown[]).length > 0;
    });
  };
  walk(defined);
  if (left.length) walk(named);
  const choice = call.tool_choice;
  // A choice needs a tool to choose, and the one it names.
  if (left.length && (!kept.size || (isObject(choice) && choice.type === 'tool' && !kept.has(choice.name)))) delete call.tool_choice;
  return { refused, left };
}

/** How many values a JSON text holds at most: its opening brackets and commas outside strings, in one pass. */
export function structure(json: Buffer): number {
  let n = 0;
  let text = false;
  for (let i = 0; i < json.length; i++) {
    const c = json[i];
    if (text) {
      if (c === 0x5c) i++;                       // a backslash and what it escapes
      else if (c === 0x22) text = false;
    } else if (c === 0x22) text = true;
    else if (c === 0x7b || c === 0x5b || c === 0x2c) n++;
  }
  return n;
}

/** `list` without what `keep` turns down; the list itself when that is nothing. */
function only(list: unknown[], keep: (x: unknown) => boolean): unknown[] {
  const kept = list.filter(keep);
  return kept.length === list.length ? list : kept;
}

/** The blocks in `o[key]`, one or a list, through `keep`. */
function inside(o: Record<string, unknown>, key: string, keep: (x: unknown) => boolean) {
  const v = o[key];
  if (Array.isArray(v)) o[key] = only(v, keep);
  else if (isObject(v) && !keep(v)) delete o[key];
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
  private held = 0;
  /** Metered answers under way. */
  private readonly answers = new Set<Promise<void>>();

  constructor(private o: RelayOptions, private limits = { held: MAX_HELD, ms: CALL_MS }) {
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

  /** Ends every call; the meter has been told by then what each had used. */
  async close() {
    this.server.closeAllConnections();
    await new Promise<void>(r => this.server.close(() => r()));
    await Promise.all(this.answers);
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
  private send(req: http.IncomingMessage, res: http.ServerResponse, call?: Buffer): http.ClientRequest | undefined {
    const { url = '', method = 'GET' } = req;
    const pathname = url.split('?', 1)[0];
    const bridge = Object.hasOwn(BRIDGE_PATHS, pathname);
    const base = new URL(bridge ? this.o.bridgeUrl : this.o.auth.upstream);
    const target = new URL(base.href.replace(/\/+$/, '') + url);
    if (target.origin !== base.origin) { this.refuse(res, 400, 'target outside the upstream'); return undefined; }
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
      if (metered) {
        tapUsage(r, String(r.headers['content-type'] ?? ''), String(r.headers['content-encoding'] ?? ''), this.o.meter!);
        const over = new Promise<void>(done => r.once('close', done)).then(() => { this.answers.delete(over); });
        this.answers.add(over);
      }
      r.pipe(res);
    });
    up.on('error', e => {
      if (!res.headersSent) res.writeHead(502, { 'content-type': 'text/plain' });
      res.end(`relay: ${e.message}`);
    });
    res.on('close', () => up.destroy());
    if (call === undefined) req.pipe(up); else up.end(call);
    return up;
  }

  /** Takes in a model call, fits it to the mind's web (`fitCall`), passes it on and keeps nothing of it. What goes on is
   * the call as it was read (Claude Code's own comes out byte for byte the same), so the provider reads what was looked at. */
  private takeCall(req: http.IncomingMessage, res: http.ServerResponse, pass: (call: Buffer) => http.ClientRequest | undefined) {
    if ((req.headers['content-encoding'] ?? 'identity') !== 'identity') return this.refuse(res, 415, 'a model call is plain JSON');
    let parts: Buffer[] | undefined = [];
    let size = 0;
    const drop = () => { if (parts) { parts = undefined; this.held -= size; } };
    const stop = (code: number, why: string, headers = {}) => {
      drop();
      clearTimeout(late);
      this.refuse(res, code, why, headers);
      if (req.complete) return;
      const rest = setTimeout(() => req.destroy(), REST_MS);
      req.once('close', () => clearTimeout(rest)).once('end', () => clearTimeout(rest));
    };
    const late = setTimeout(() => stop(408, 'the model call did not come in whole'), this.limits.ms);
    res.on('close', () => { clearTimeout(late); drop(); });
    req.on('data', (c: Buffer) => {
      if (!parts) return;
      size += c.length;
      this.held += c.length;
      parts.push(c);
      if (size > MAX_CALL) stop(413, `a model call is at most ${MAX_CALL >> 20} MiB`);
      // Claude Code tries again by itself. Not a 529: that is the provider's overload, which every mind waits out.
      else if (this.held > this.limits.held) stop(503, 'too many model calls of this box at once', { 'retry-after': '5' });
    });
    req.on('end', () => {
      clearTimeout(late);
      if (!parts) return;
      // The box is not trusted: a call too deep to walk or write again is refused like one that is no JSON.
      let body: Buffer, fit: ReturnType<typeof fitCall>;
      try {
        const whole = Buffer.concat(parts);
        if (structure(whole) > MAX_VALUES) return stop(413, `a model call holds at most ${MAX_VALUES} values`);
        const call: unknown = JSON.parse(whole.toString('utf8'));
        drop();
        fit = fitCall(call, this.o.web());
        body = Buffer.from(JSON.stringify(call));
      } catch {
        drop();
        return this.refuse(res, 400, 'a model call is JSON');
      }
      if (fit.refused) return this.refuse(res, 400, `this mind may not use ${fit.refused} (${this.o.web().open ? "outside the owner's `domains`" : 'its rights give it no `web`'})`);
      for (const type of fit.left) if (this.told.size < TOLD && !this.told.has(type)) { this.told.add(type); this.o.leftOut?.(type); }
      // Held until the provider has it.
      this.held += body.length;
      let sent = false;
      const done = () => { if (!sent) { sent = true; this.held -= body.length; } };
      const up = pass(body);
      if (up) up.once('finish', done).once('close', done);
      else done();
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
    const searches = (x.server_tool_use as { web_search_requests?: number } | undefined)?.web_search_requests;
    if (searches) u.searches = searches;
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
