// The stub the release load gate runs every mind on (`stub_claude`, src/stub.ts), in front of the real host loop:
// each turn says one line to each person it read through the mind's own MCP server, names the deliveries it read
// (and which were handed over again), answers no note, never lets a line be acked unanswered, and costs nothing.
// The gate's scorer (tools/live/gate.py) counts lost lines and double answers from exactly these lines.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { Bridge } from '../src/bridge.js';
import { defaults, loadConfig, type Config } from '../src/config.js';
import { clock, deliveryText, readHead } from '../src/envelope.js';
import { Host } from '../src/host.js';
import type { Delivery, MindInfo } from '../src/protocol.js';
import { Store } from '../src/state.js';
import { sayTurn, stubClaude, StubClaude, type McpPost } from '../src/stub.js';
import { FakeBridge, waitFor } from './fakes.js';

const T = Date.UTC(2026, 11, 5, 10, 2, 15);
const info = (name: string): MindInfo => ({ name, token: `tok-${name}`, brief: '', model: 'opus', effort: 'low' });
const line = (mind: string, delivery: string, who: string, extra: Partial<Delivery> = {}): Delivery =>
  ({ kind: 'line', mind, delivery, source: { kind: 'player', name: who }, via: 'chat', time: T, text: 'hi', ...extra });

const running: (() => Promise<void>)[] = [];
after(async () => { for (const f of running) await f(); });

interface Posted { url: string; headers: Record<string, string>; body: any }

async function setup(o: { delay?: number; post?: McpPost } = {}) {
  const bridge = await new FakeBridge().start();
  bridge.minds = [info('companion-alex')];
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'gm-host-stub-'));
  const cfg: Config = { ...defaults(), url: bridge.url, state_dir: dir, poll_wait_s: 1, time_zone: 'UTC', plugin_dir: '/opt/plugin' };
  const posted: Posted[] = [];
  const claude = stubClaude(1);
  claude.turn = sayTurn(o.delay ?? 1, o.post ?? (async (url, headers, body) => {
    posted.push({ url, headers, body });
    return { status: 200, json: { jsonrpc: '2.0', id: (body as any).id, result: { content: [], isError: false } } };
  }));
  const store = new Store(dir);
  const host = new Host(cfg, new Bridge(bridge.url, 'host-token'), claude.fn, store);
  const loop = host.run();
  const stopAll = async () => { await host.shutdown(); await loop.catch(() => {}); await store.close(); await bridge.close().catch(() => {}); };
  running.push(stopAll);
  const says = () => posted.map(p => p.body.params.arguments.deliveries).flat();
  const read = (text: string) => JSON.parse(text.slice('stub '.length));
  return { bridge, claude, dir, posted, says, read, stopAll };
}

test('the stub answers a line with one say to its person through the mind\'s MCP server, then the line is acked', async () => {
  const { bridge, posted, says, read, stopAll } = await setup();
  bridge.push(line('companion-alex', 'd1', 'Alex'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack');
  assert.equal(posted.length, 1);
  assert.equal(posted[0].url, `${bridge.url}/mcp`);
  assert.equal(posted[0].headers.authorization, 'Bearer tok-companion-alex', 'the mind\'s own token');
  assert.equal(posted[0].body.method, 'tools/call');
  assert.equal(posted[0].body.params.name, 'say');
  assert.equal(says()[0].to, 'to/Alex');
  assert.deepEqual(read(says()[0].text), { read: ['d1'], redelivered: [] });
  assert.deepEqual(bridge.of('host.report').map(r => r.spend_usd).filter(x => x), [], 'the stub costs nothing');
  await stopAll();
});

test('a line folded into a running stub turn gets its own say before that turn ends (no line acked unanswered)', async () => {
  let release!: () => void;
  const gate = new Promise<void>(r => (release = r));
  const posted: any[] = [];
  const { bridge, read, stopAll } = await setup({
    post: async (_url, _headers, body) => {
      posted.push(body);
      if (posted.length === 1) await gate;   // the first say is in flight while the second line arrives
      return { status: 200, json: { result: { content: [], isError: false } } };
    },
  });
  bridge.push(line('companion-alex', 'd1', 'Alex'));
  await waitFor(() => posted.length === 1, 'first say in flight');
  bridge.push(line('companion-alex', 'd2', 'Alex'));
  await new Promise(r => setTimeout(r, 100));
  release();
  await waitFor(() => bridge.of('host.ack').length === 2, 'both acked');
  const texts = posted.map(b => read(b.params.arguments.deliveries[0].text).read);
  assert.deepEqual(texts, [['d1'], ['d2']]);
  await stopAll();
});

test('a line handed over again after a restart is named as redelivered; a note gets no say', async () => {
  const { bridge, says, read, stopAll } = await setup();
  bridge.push(line('companion-alex', 'd3', 'Alex', { redelivered: true, effects: [] }));
  bridge.push({ kind: 'note', mind: 'companion-alex', delivery: 'd4', source: { kind: 'rule', name: 'dusk' }, time: T, text: 'Dusk.' });
  await waitFor(() => bridge.of('host.ack').length === 2, 'acks');
  assert.equal(says().length, 1, 'the note is not answered');
  assert.deepEqual(read(says()[0].text), { read: ['d3'], redelivered: ['d3'] });
  await stopAll();
});

test('a say the mod keeps refusing is told on stderr (the host log); the turn still ends', async () => {
  let calls = 0;
  const { bridge, dir, stopAll } = await setup({
    post: async () => { calls++; return { status: 403, json: { error: { message: 'no' } } }; },
  });
  bridge.push(line('companion-alex', 'd1', 'Alex'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack');
  assert.equal(calls, 1, 'a refusal is not retried');
  await waitFor(() => fs.readFileSync(path.join(dir, 'host.jsonl'), 'utf8').includes('say failed: HTTP 403'), 'stderr event');
  await stopAll();
});

test('a say is sent again only when it certainly did not run (503 busy), never after one that may have (500)', async () => {
  const statuses = [503, 200, 500];
  let calls = 0;
  const { bridge, stopAll } = await setup({
    post: async () => { const status = statuses[calls++]; return { status, json: status === 200 ? { result: { isError: false } } : {} }; },
  });
  bridge.push(line('companion-alex', 'd1', 'Alex'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'first ack');
  assert.equal(calls, 2, 'the busy refusal was retried once');
  bridge.push(line('companion-alex', 'd2', 'Alex'));
  await waitFor(() => bridge.of('host.ack').length === 2, 'second ack');
  assert.equal(calls, 3, 'a 500 is not sent again: a second say of one delivery reads as a double answer');
  await stopAll();
});

test('the envelope head reads back: kind, name, delivery, redelivered; a stop line is not a delivery', () => {
  const at = clock('UTC');
  assert.deepEqual(readHead(deliveryText(line('m', 'd7', 'Alex'), at)), { kind: 'player', name: 'Alex', delivery: 'd7', redelivered: false });
  assert.deepEqual(readHead(deliveryText(line('m', 'd8', 'Bo', { redelivered: true, effects: [{ summary: 'built [a] wall' }] }), at)),
    { kind: 'player', name: 'Bo', delivery: 'd8', redelivered: true });
  assert.deepEqual(readHead(deliveryText({ kind: 'note', mind: 'm', delivery: 'd9', source: { kind: 'rule', name: 'dusk' }, time: T, text: 'x · y' }, at)),
    { kind: 'rule', name: 'dusk', delivery: 'd9', redelivered: false });
  assert.equal(readHead('[player Alex · via /gm stop · 10:02:15 · stop s4] Turned off.'), null);
  assert.equal(readHead('hello'), null);
  // A line with what touches its person still reads back (the in: part sits after the delivery id).
  assert.deepEqual(readHead(deliveryText(line('m', 'd10', 'Alex', { redelivered: true, touching: [{ kind: 'claim', rule: 'r', mind: 'j', priority: 5 }] }), at)),
    { kind: 'player', name: 'Alex', delivery: 'd10', redelivered: true });
});

test('stub_claude is off unless set: the host runs Claude Code by default', () => {
  assert.equal(defaults().stub_claude, 0);
  const f = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'gm-host-cfg-')), 'host.json');
  fs.writeFileSync(f, '{"stub_claude": 1500}');
  assert.equal(loadConfig(f, {}).stub_claude, 1500);
  assert.ok(new StubClaude().turn === undefined);
});
