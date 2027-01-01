// `gm <tool> [json | @file | -] [key=@file ...]`: one of the bridge's tools from a mind's shell, with the same name and
// arguments, as the mind and in the scope of whoever's shell it is (`ALMIGHTY_SCOPE`, put there by subscopes.ts).
//
// Its standard output is the tool's whole JSON and nothing else, so it can be piped: an answer the bridge cut for a model
// is read on to its end. What is said beside it (the summary, a refusal, where a picture went) goes to standard error.
// The exit code tells what became of the call, so that a script never takes a part for the whole: see `EXIT`.
//
// It stands alone (Node's own modules only): `installCommands` (box.ts) puts a copy where every box reads it.
import fs from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import path from 'node:path';

const EXIT = { failed: 1, usage: 2, cut: 3, waits: 4, runs: 5 };
const USAGE = `gm <tool> [json | @file | -] [key=@file | key=- ...]
  gm view '{"kind": "blocks", "from": [0, 64, 0], "to": [9, 70, 9]}' | jq .palette
  gm script '{"args": {"round": 3}}' code=@fight.groovy     a file's text as an argument
Prints the tool's whole JSON. Exit code: 1 refused or failed, 2 not called (the arguments), 3 only a part of the answer,
4 it waits for somebody's yes, 5 its job still runs (gm job '{"id": …}' follows it); 0 done.
`;

interface Item { type: string; text?: string; data?: string; mimeType?: string }
interface Result { content: Item[]; isError?: boolean; _meta?: Record<string, { whole?: string } | undefined> }
/** The bridge's own mark of a cut answer (`McpProtocol.CUT`): `whole`, where all of it is read, when it is kept. */
const CUT = 'almighty/cut';
/** Its mark of a call that is not done yet: somebody was asked for a yes. */
const PENDING = 'almighty/pending';

class Unusable extends Error {}

function argument(s: string): string {
  return s === '-' ? fs.readFileSync(0, 'utf8') : s.startsWith('@') ? fs.readFileSync(s.slice(1), 'utf8') : s;
}

function argumentsOf(given: string[]): Record<string, unknown> {
  let out: Record<string, unknown> = {};
  for (const g of given) {
    const named = /^(\w+)=(@.+|-)$/s.exec(g);
    if (named) {
      out[named[1]] = argument(named[2]);
      continue;
    }
    const json: unknown = JSON.parse(argument(g));
    if (json === null || typeof json !== 'object' || Array.isArray(json)) throw new Error('the arguments are one JSON object');
    out = { ...out, ...json };
  }
  return out;
}

/** POSTs to the bridge; through the box's proxy, which is its only way out (Node's `fetch` takes none before Node 24). */
function post(url: URL, token: string, body: string): Promise<{ status: number; text: string }> {
  const proxy = url.protocol === 'http:' ? process.env.HTTP_PROXY || process.env.http_proxy : undefined;
  const headers: Record<string, string | number> = { authorization: `Bearer ${token}`, 'content-type': 'application/json',
    accept: 'application/json', 'content-length': Buffer.byteLength(body) };
  let options: http.RequestOptions = { method: 'POST', headers };
  if (proxy) {
    const p = new URL(proxy);
    headers.host = url.host;
    if (p.username) headers['proxy-authorization'] = 'Basic ' + Buffer.from(`${decodeURIComponent(p.username)}:${decodeURIComponent(p.password)}`).toString('base64');
    options = { ...options, host: p.hostname, port: p.port || 80, path: url.href };
  } else {
    options = { ...options, host: url.hostname.replace(/^\[|\]$/g, ''), port: url.port, path: url.pathname };
  }
  return new Promise((resolve, reject) => {
    const q = (url.protocol === 'https:' ? https : http).request(options, r => {
      const parts: Buffer[] = [];
      r.on('data', c => parts.push(c));
      r.on('error', reject);
      r.on('end', () => resolve({ status: r.statusCode ?? 0, text: Buffer.concat(parts).toString('utf8') }));
    });
    q.on('error', reject);
    q.end(body);
  });
}

async function call(tool: string, args: Record<string, unknown>): Promise<Result> {
  const url = process.env.ALMIGHTY_URL, token = process.env.ALMIGHTY_TOKEN;
  if (!url || !token) throw new Unusable('no ALMIGHTY_URL and ALMIGHTY_TOKEN here: gm works in a game master\'s own shell');
  const scope = process.env.ALMIGHTY_SCOPE;
  // One voice (subscopes.ts): a helper's shell has no `say`, as the helper itself has none.
  if (scope && tool === 'say') throw new Error('only the conversation you work for speaks: put this in your report, or send it to `main` with SendMessage');
  const { status, text } = await post(new URL(`${url.replace(/\/+$/, '')}/mcp`), token, JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/call',
    params: { name: tool, arguments: scope ? { ...args, scope } : args } }));
  let answer: { result?: Result; error?: { message?: string } } | undefined;
  try { answer = JSON.parse(text); } catch { /* below */ }
  if (answer?.error) throw new Error(answer.error.message ?? text.slice(0, 500));
  if (!Array.isArray(answer?.result?.content)) throw new Error(`the bridge answered ${status}: ${text.slice(0, 500)}`);
  return answer.result;
}

const texts = (r: Result) => r.content.filter(c => c.type === 'text').map(c => c.text ?? '');
const cutOf = (r: Result) => r._meta?.[CUT];

/** The answer of a call: its JSON, and the lines said beside it. A cut one's note is the last text, its JSON the one before. */
function split(r: Result): { json: string; said: string[] } {
  const all = texts(r);
  const note = cutOf(r) ? all.splice(-1) : [];
  const json = all.pop() ?? '';
  return { json, said: [...all, ...note] };
}

/** A text of the file tree from `offset` to its end, part by part; null when it cannot be had whole (it changed meanwhile, or is gone). */
async function readOn(file: string, offset: number, person: unknown): Promise<{ text: string; chars: number } | null> {
  let text = '', chars = -1;
  for (;;) {
    const r = await call('file', { action: 'read', path: file, offset, ...(person === undefined ? {} : { for: person }) });
    if (r.isError) return null;
    const part = JSON.parse(split(r).json);
    if (typeof part.text !== 'string' || (chars >= 0 && part.chars !== chars)) return null;
    chars = part.chars;
    text += part.text;
    if (typeof part.next_offset !== 'number') return { text, chars };
    if (part.next_offset <= offset) return null;
    offset = part.next_offset;
  }
}

/** The whole of a cut answer, or null. */
async function whole(tool: string, args: Record<string, unknown>, r: Result, json: string): Promise<string | null> {
  const kept = cutOf(r)?.whole;
  if (kept) return (await readOn(kept, 0, args.for))?.text ?? null;
  if (tool !== 'file') return null;
  // A long file comes as its first part, with where the next one starts.
  const first = JSON.parse(json);
  if (typeof first.next_offset !== 'number' || typeof first.text !== 'string') return null;
  const rest = await readOn(first.path, first.next_offset, args.for);
  if (!rest || rest.chars !== first.chars) return null;
  delete first.next_offset;
  return JSON.stringify({ ...first, text: first.text + rest.text });
}

/** A job as the bridge describes one. */
const isJob = (a: any) => typeof a?.id === 'number' && typeof a.kind === 'string' && typeof a.state === 'string';

/** Whether the work itself failed, or a command of several: the bridge says so in the answer (`ok`, a job's `state`), not as
 * a refusal. A list of jobs tells of other calls, and what a script returns is data. */
function outcome(json: string, args: Record<string, unknown>): number {
  const a = JSON.parse(json);
  if (Array.isArray(a)) return a.some(p => p?.ok === false && !isJob(p)) ? EXIT.failed : 0;
  if (a?.ok === false) return EXIT.failed;
  if (!isJob(a) || a.state === 'done') return 0;
  if (a.state === 'cancelled' && args.cancel === true) return 0;
  return a.state === 'failed' || a.state === 'cancelled' ? EXIT.failed : EXIT.runs;
}

/** Writes the pictures of an answer beside the work and says where. */
function pictures(r: Result) {
  for (const c of r.content) {
    if (c.type !== 'image' || !c.data) continue;
    const dir = fs.mkdtempSync(path.join(process.env.TMPDIR || '/tmp', 'gm-'));
    const file = path.join(dir, `picture.${(c.mimeType ?? 'image/png').split('/')[1].replace(/\W.*$/, '')}`);
    fs.writeFileSync(file, Buffer.from(c.data, 'base64'));
    process.stderr.write(`picture: ${file}\n`);
  }
}

/** What became of the call, as far as it is known. */
let code = 0;

async function main(): Promise<number> {
  const [tool, ...given] = process.argv.slice(2);
  if (!tool || /^(-h|--?help)$/.test(tool)) {
    process.stderr.write(USAGE);
    return tool ? 0 : EXIT.usage;
  }
  let args: Record<string, unknown>;
  try {
    args = argumentsOf(given);
  } catch (e) {
    throw new Unusable((e as Error).message);
  }
  const r = await call(tool, args);
  if (r.isError) {
    process.stderr.write(texts(r).join('\n') + '\n');
    return EXIT.failed;
  }
  pictures(r);
  let { json, said } = split(r);
  if (cutOf(r)) {
    const all = await whole(tool, args, r, json).catch(() => null);
    if (all === null) {
      code = EXIT.cut;
      said.push('gm: ONLY A PART of the answer is above; the rest could not be read (exit code 3).');
    } else {
      json = all;
      said = [];   // the summary was of the part
    }
  }
  if (r._meta?.[PENDING]) code = EXIT.waits;
  // A part of an answer is no JSON one can be sure of.
  else if (code === 0) code = outcome(json, args);
  process.stdout.write(json + '\n');
  if (said.length) process.stderr.write(said.join('\n') + '\n');
  return code;
}

// The exit code is set, not forced: a long answer into a pipe is written to its end first. A reader that has enough (`| head`) is no failure.
process.stdout.on('error', e => process.exit((e as NodeJS.ErrnoException).code === 'EPIPE' ? code : EXIT.failed));
main().then(c => { process.exitCode = c; }, e => {
  process.stderr.write(`gm: ${(e as Error).message}\n${e instanceof Unusable ? USAGE : ''}`);
  process.exitCode = e instanceof Unusable ? EXIT.usage : EXIT.failed;
});
