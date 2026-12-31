// The mod's bridge: `POST /rpc {method, params}` with the host agent's bearer token. Every call goes through the
// mod's `Dispatch.invoke` like any agent's; the host protocol methods answer only the host agent.
import type { EgressCount, HostApi, LimitReason, MindInfo, PollResult, OpenTask } from './protocol.js';

export class BridgeError extends Error {
  constructor(public status: number, public code: string, message: string) {
    super(`${status} ${code}: ${message}`);
  }
}

/** The mod answered that the call itself is wrong (no such mind, say): sent again it gets the same answer. */
export const refused = (e: unknown) => e instanceof BridgeError && (e.status === 400 || e.status === 404);

/** Path of the base instruction in the mod's file tree (the jar's notes, served read-only under notes/almighty/). */
export const BASE_PATH = 'notes/almighty/base.md';

export class Bridge implements HostApi {
  constructor(public url: string, private token: string) {}

  async call(method: string, params: Record<string, unknown> = {}, timeoutMs = 70_000): Promise<any> {
    const r = await fetch(this.url + '/rpc', {
      method: 'POST',
      headers: {
        authorization: `Bearer ${this.token}`,
        'content-type': 'application/json',
      },
      body: JSON.stringify({ method, params }),
      signal: AbortSignal.timeout(timeoutMs),
    });
    let body: any;
    try {
      body = await r.json();
    } catch {
      throw new BridgeError(r.status, 'http', `${method}: the bridge answered without JSON`);
    }
    if (!body?.ok) throw new BridgeError(r.status, body?.error?.code ?? 'error', `${method}: ${body?.error?.message ?? ''}`);
    return body.result;
  }

  async poll(after: number | undefined, waitS: number): Promise<PollResult> {
    const params: Record<string, unknown> = { wait: waitS };
    if (after !== undefined) params.after = after;
    const r = await this.call('host.poll', params, (waitS + 15) * 1000);
    return { next: Number(r?.next ?? after ?? 0), items: Array.isArray(r?.items) ? r.items : [] };
  }

  async minds(): Promise<MindInfo[]> {
    const r = await this.call('host.minds');
    return Array.isArray(r) ? r : Array.isArray(r?.minds) ? r.minds : [];
  }

  async session(mind: string, sessionId: string) { await this.call('host.session', { mind, session_id: sessionId }); }
  async ack(mind: string, delivery: string, reply?: string, also?: string[]) {
    await this.call('host.ack', { mind, delivery, ...(reply === undefined ? {} : { reply }), ...(also ? { also } : {}) });
  }
  async report(mind: string, tasks: OpenTask[], spendUsd: number, busy: boolean, egress?: EgressCount[]) {
    const params: Record<string, unknown> = { mind, tasks, spend_usd: spendUsd, busy };
    if (egress?.length) params.egress = egress;
    await this.call('host.report', params);
  }
  async stopped(mind: string, stop: string) { await this.call('host.stopped', { mind, stop }); }
  async limit(reason: LimitReason, mind?: string, detail?: string, until?: number) {
    const params: Record<string, unknown> = { reason };
    if (mind) params.mind = mind;
    if (detail) params.detail = detail;
    if (until) params.until = Math.round(until);
    await this.call('host.limit', params);
  }

  async base(): Promise<string> {
    // A scope of its own: a client that loops on the same token does not use up its calls.
    const r = await this.call('file', { action: 'read', path: BASE_PATH, scope: 'host' });
    const text = typeof r === 'string' ? r : r?.text;
    if (typeof text !== 'string' || !text.trim()) throw new BridgeError(200, 'empty', `${BASE_PATH} is empty`);
    return stripFrontMatter(text);
  }
}

/** A failed call in words: `fetch failed` hides its reason in `cause`. */
export function why(e: unknown): string {
  const err = e as Error & { cause?: { code?: string; message?: string }; status?: number };
  if (err.status === 401) return 'the server refused the token';
  return err.cause?.code === 'ECONNREFUSED' ? 'nothing answers there' : err.cause?.message || err.cause?.code || err.message;
}

/** The note's text without its YAML front matter (name, description: the manual's index, not the instruction). */
export function stripFrontMatter(text: string): string {
  const m = /^---\r?\n[\s\S]*?\r?\n---\r?\n/.exec(text);
  return (m ? text.slice(m[0].length) : text).replace(/^\s+/, '');
}
