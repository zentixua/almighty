// A mind's relay: the box's only door (FINAL §3.1, §6.2). One HTTP listener per mind on 127.0.0.1, so the port is the
// mind's identity (a shared listener could not tell boxes apart: V7). `/mcp` and `/rpc` go to the bridge with the
// mind's own token added; everything else goes to the model API with the host's credential added. Neither secret
// enters the box: whatever runs there (Claude Code, its shell, a script) holds only dummy values, and the relay
// replaces them. This is the credential proxy the Agent SDK documents for hosted agents ("run a proxy outside the
// agent's security boundary that injects credentials", secure-deployment § The proxy pattern); no library offers it
// for these two upstreams, so it is ours (about 100 lines, Node's own http).
import http from 'node:http';
import https from 'node:https';
import type { AddressInfo } from 'node:net';

/** The credential the relay adds to model calls, read from the host's own environment (Claude Code's order). */
export interface ModelAuth {
  /** Where model calls go: the host's ANTHROPIC_BASE_URL, else the API. */
  upstream: string;
  /** Headers set on every model call (replacing what the box sent under the same names). */
  headers: Record<string, string>;
  /** `anthropic-beta` flags appended (a subscription token needs the OAuth flag). */
  beta?: string;
  /** How the owner pays, for --check and the log (never the secret). */
  mode: string;
}

/** The credential the host can inject, or undefined when it has none (a cloud provider, or only `claude login`). */
export function modelAuth(env: NodeJS.ProcessEnv = process.env): ModelAuth | undefined {
  const upstream = (env.ANTHROPIC_BASE_URL || 'https://api.anthropic.com').replace(/\/+$/, '');
  if (env.CLAUDE_CODE_USE_BEDROCK || env.CLAUDE_CODE_USE_VERTEX || env.CLAUDE_CODE_USE_FOUNDRY) return undefined;
  if (env.ANTHROPIC_AUTH_TOKEN) return { upstream, headers: { authorization: `Bearer ${env.ANTHROPIC_AUTH_TOKEN}` }, mode: 'ANTHROPIC_AUTH_TOKEN' };
  if (env.ANTHROPIC_API_KEY) return { upstream, headers: { 'x-api-key': env.ANTHROPIC_API_KEY }, mode: 'ANTHROPIC_API_KEY' };
  if (env.CLAUDE_CODE_OAUTH_TOKEN)
    return { upstream, headers: { authorization: `Bearer ${env.CLAUDE_CODE_OAUTH_TOKEN}` }, beta: 'oauth-2025-04-20', mode: 'CLAUDE_CODE_OAUTH_TOKEN' };
  return undefined;
}

/** Request headers never forwarded: hop-by-hop, and every credential the box could have set. */
const DROP = new Set(['host', 'connection', 'keep-alive', 'proxy-authorization', 'proxy-connection', 'te', 'trailer',
  'transfer-encoding', 'upgrade', 'authorization', 'x-api-key']);

export class Relay {
  port = 0;
  private server: http.Server;

  /** `token` is read on every request, so a new token from the mod (`set`) applies at once. */
  constructor(private bridgeUrl: string, private token: () => string, private auth: ModelAuth) {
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

  private forward(req: http.IncomingMessage, res: http.ServerResponse) {
    const url = req.url ?? '/';
    const bridge = url === '/mcp' || url.startsWith('/mcp?') || url === '/rpc' || url.startsWith('/rpc?');
    const base = new URL(bridge ? this.bridgeUrl : this.auth.upstream);
    const target = new URL(base.pathname.replace(/\/$/, '') + url, base);
    const headers: http.OutgoingHttpHeaders = {};
    for (const [k, v] of Object.entries(req.headers)) if (!DROP.has(k) && v !== undefined) headers[k] = v;
    if (bridge) headers.authorization = `Bearer ${this.token()}`;
    else {
      Object.assign(headers, this.auth.headers);
      if (this.auth.beta) {
        const had = String(headers['anthropic-beta'] ?? '').split(',').map(s => s.trim()).filter(Boolean);
        if (!had.includes(this.auth.beta)) had.push(this.auth.beta);
        headers['anthropic-beta'] = had.join(',');
      }
    }
    const lib = target.protocol === 'https:' ? https : http;
    const up = lib.request(target, { method: req.method, headers }, r => {
      res.writeHead(r.statusCode ?? 502, r.headers);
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
