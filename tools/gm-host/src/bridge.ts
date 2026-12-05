// The Almighty bridge: POST /rpc with the gm agent's bearer token (the mod's own transport; Dispatch.invoke inside).
export class Bridge {
  constructor(public url: string, public token: string) {}
  async call(method: string, params: Record<string, unknown> = {}, timeoutMs = 70000): Promise<any> {
    const r = await fetch(this.url + '/rpc', {
      method: 'POST',
      headers: { authorization: `Bearer ${this.token}`, 'content-type': 'application/json', 'x-almighty-worker': 'host' },
      body: JSON.stringify({ method, params }),
      signal: AbortSignal.timeout(timeoutMs),
    });
    const j: any = await r.json();
    if (!j.ok) throw new Error(`${method}: ${j.error?.code} ${j.error?.message}`);
    return j.result;
  }
}
