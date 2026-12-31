// The host with the real Claude Code bundled in the Agent SDK, and a local stand-in for the model (fake-model.ts): what
// only the engine itself can show about a mind's options and messages. An SDK that changes any of it fails here.
import { after, beforeEach, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { query, type Options, type SpawnedProcess } from '@anthropic-ai/claude-agent-sdk';
import { Bridge } from '../src/bridge.js';
import { askClaudeCode, mindSettings, readable } from '../src/claude-code.js';
import { defaults, type Config } from '../src/config.js';
import { boxEnv, boxes as boxesOf, boxProcesses, probe } from '../src/box.js';
import { Host, type Boxes } from '../src/host.js';
import type { QueryFn } from '../src/mind.js';
import type { Delivery } from '../src/protocol.js';
import { modelAuth } from '../src/relay.js';
import { Store } from '../src/state.js';
import { FakeModel, results, said, type Answer, type ModelRequest } from './fake-model.js';
import { FakeBridge, waitFor, tempDir } from './fakes.js';

/** Claude Code starts in well under a second; a loaded CI machine gets much longer. */
const SLOW = 30_000;
const PLUGIN = path.resolve(import.meta.dirname, '..', '..', '..', '..', '..', 'plugin', 'almighty');
const line = (delivery: string, text: string): Delivery =>
  ({ kind: 'line', mind: 'alex', delivery, source: { kind: 'player', name: 'Alex' }, via: 'chat', time: 0, text });
const note = (delivery: string, text: string): Delivery =>
  ({ kind: 'note', mind: 'alex', delivery, source: { kind: 'rule', name: 'dusk' }, time: 0, text });

const cleanup: (() => Promise<unknown> | void)[] = [];
after(async () => { for (const f of cleanup.reverse()) await f(); });

// Nothing of this machine's Claude Code: no credential, provider, setting or session of the person running the tests.
beforeEach(() => { for (const k of Object.keys(process.env)) if (/^(ANTHROPIC|CLAUDE|AWS)/.test(k)) delete process.env[k]; });

/** A host whose one mind, `alex`, runs without a box on the bridge's toolset, with `answer` as its model. */
async function setup(answer?: (r: ModelRequest) => Answer | undefined, env: Record<string, string> = {},
  cfg: Partial<Config> = {}, powers: string[] = [], { claude = query, boxes }: { claude?: QueryFn; boxes?: (model: FakeModel) => Boxes } = {}) {
  const model = await new FakeModel(answer).start();
  const dir = tempDir('gm-engine-');
  const home = path.join(dir, 'home');
  fs.mkdirSync(home);
  Object.assign(process.env, { ANTHROPIC_BASE_URL: model.url, ANTHROPIC_API_KEY: 'fake', CLAUDE_CONFIG_DIR: path.join(home, '.claude'),
    CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: '1', ...env });
  const bridge = await new FakeBridge().start();
  bridge.minds = [{ name: 'alex', token: 'tok-alex', brief: 'You are alex.', model: 'opus', effort: 'low', powers }];
  const store = new Store(path.join(dir, 'state'));
  const start = (store: Store) => {
    const host = new Host({ ...defaults(), url: bridge.url, state_dir: store.dir, poll_wait_s: 1, plugin_dir: PLUGIN, ...cfg }, new Bridge(bridge.url, 'host-token'), claude, store,
      Date.now, boxes?.(model));
    const loop = host.run();
    return { host, stop: async () => { await host.shutdown(); bridge.wake(); await loop.catch(() => {}); await store.close(); } };
  };
  let running = start(store);
  cleanup.push(async () => {
    await running.stop();
    await bridge.close();
    await model.close();
  });
  const acked = (d: string) => waitFor(() => bridge.of('host.ack').some(a => a.delivery === d), `ack of ${d}`, SLOW);
  /** The host stops and another starts on the same state, as after an update. */
  const restart = async () => {
    await running.stop();
    return (running = start(new Store(store.dir))).host;
  };
  return { model, bridge, host: running.host, dir, acked, restart };
}

test('a mind is offered the plugin\'s skills and its subagents, on the first line and after a compaction', async () => {
  const { model, bridge, host, acked } = await setup();
  const offered = (r: ModelRequest) => ['available for use with the Skill tool', 'almighty:building', 'almighty:worker'].filter(t => !said(r).includes(t));
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  assert.deepEqual(offered(model.requests.at(-1)!), []);
  assert.ok(host.compact('alex'));
  await waitFor(() => host.minds.get('alex')!.compactFloor > 0, 'Claude Code\'s /compact', SLOW);
  bridge.push(line('d2', 'and now?'));
  await acked('d2');
  const last = model.requests.at(-1)!;
  assert.deepEqual(offered(last), []);
  assert.ok(!said(last).includes('delivery d1'), 'the conversation was compacted');
});

test('what a person writes reaches the model as they wrote it, and nothing else with it', async () => {
  const { model, bridge, dir, acked } = await setup();
  fs.writeFileSync(path.join(dir, 'notes.txt'), 'x\n');
  bridge.push(line('d0', 'hello'));
  await acked('d0');
  for (const [i, text] of [`@${path.join(dir, 'notes.txt')}`, 'ultracode a castle', '/compact'].entries()) {
    const before = model.requests.at(-1)!.messages.length;
    bridge.push(line(`d${i + 1}`, text));
    await acked(`d${i + 1}`);
    const r = model.requests.at(-1)!;
    assert.ok(said(r).includes(JSON.stringify(text).slice(1, -1)), `${text}: word for word`);
    assert.equal(r.messages.length, before + 2, `${text}: the answer before it and the line, no more`);
  }
});

const log = (dir: string) => fs.readFileSync(path.join(dir, 'state', 'host.jsonl'), 'utf8').trim().split('\n').map(l => JSON.parse(l));

// The host acks by what Claude Code says of each message (`command_lifecycle`, not in the SDK's types yet) and knows a
// mind at rest by `session_state_changed`. An SDK that no longer sends them fails the next three tests.
test('every message of a turn is acked with it, those read at a tool boundary too, however many', async () => {
  const { bridge, host, acked } = await setup(r => (results(r).length ? { text: 'ok' } : { tools: [{ name: 'mcp__almighty__say', input: { text: 'x' } }] }));
  bridge.callMs = 1500;
  bridge.push(line('d1', 'work'));
  await waitFor(() => bridge.of('tools/call').length === 1, 'the call', SLOW);
  bridge.push(...Array.from({ length: 70 }, (_, i) => note(`n${i}`, `note ${i}`)));
  await acked('d1');
  const mind = host.minds.get('alex')!;
  await waitFor(() => mind.idle && !mind.busy, 'rest', SLOW);
  assert.deepEqual(new Set(bridge.of('host.ack').map(a => a.delivery)), new Set(['d1', ...Array.from({ length: 70 }, (_, i) => `n${i}`)]));
  assert.equal(bridge.of('host.ack').length, 71, 'each once');
  await waitFor(() => bridge.of('host.report').at(-1)!.busy === false, 'the mod hears of the rest', SLOW);
});

test('a turn the provider refused acks nothing; the retry\'s turn acks what it had read', async () => {
  let refuse = true;
  const { model, bridge, acked } = await setup(() => (refuse ? { status: 400 } : { text: 'here I am' }));
  bridge.push(line('d1', 'hello'));
  await waitFor(() => bridge.of('host.report').some(r => r.busy), 'the turn', SLOW);
  await waitFor(() => bridge.of('host.report').at(-1)!.busy === false, 'its end', SLOW);
  assert.deepEqual(bridge.of('host.ack'), []);
  refuse = false;
  await acked('d1');
  assert.equal(bridge.of('host.ack')[0].reply, 'here I am');
  assert.equal(said(model.requests.at(-1)!).split('delivery d1').length, 2, 'the line is in the session once');
});

/** What keeps a conversation busy past `timing.unreadMs`: how the model answers the first line, and how long a call takes. */
const say = { name: 'mcp__almighty__say', input: { text: 'work' } };
const occupations: Record<string, { callMs: number; first: Answer }> = {
  'the model writes': { callMs: 0, first: { text: 'a long story', delay: 9000 } },
  'a call runs': { callMs: 9000, first: { tools: [say] } },
  'calls run one after another, begun after the line came': { callMs: 4500, first: { tools: [say, say], delay: 1500 } },
};
for (const [what, { callMs, first }] of Object.entries(occupations)) {
  test(`a line that comes while ${what} is answered by a copy that can act; the work is finished, each line answered once`, async () => {
    const { model, bridge, host, dir, acked } = await setup(r => {
      const copy = said(r).includes('You are a copy of this conversation');
      if (copy) return said(r).includes('"copy says"') ? { text: 'evening' } : { tools: [{ name: 'mcp__almighty__say', input: { text: 'copy says' } }] };
      return results(r).length || !said(r).includes('delivery d1') ? { text: 'the work is done' } : first;
    });
    bridge.callMs = callMs;
    bridge.push(line('d1', 'work'));
    await waitFor(() => model.requests.length === 1, 'the turn', SLOW);
    if (callMs && !first.delay) await waitFor(() => bridge.of('tools/call').length === 1, 'the call', SLOW);
    bridge.push(line('d2', 'what time is it?'));
    // What the copy calls is quick; the calls that already run keep their time.
    const asked = () => model.requests.some(r => said(r).includes('You are a copy of this conversation'));
    await waitFor(asked, 'the copy', 8000);
    bridge.callMs = 0;
    await acked('d2');
    assert.ok(!bridge.of('host.ack').some(a => a.delivery === 'd1'), 'before the work was done');
    await acked('d1');
    await waitFor(() => !host.minds.get('alex')!.busy, 'rest', SLOW);
    assert.deepEqual(bridge.of('host.ack').map(a => [a.delivery, a.reply]), [['d2', 'evening'], ['d1', first.text ?? 'the work is done']]);
    const copies = model.requests.filter(r => said(r).includes('You are a copy of this conversation'));
    const own = model.requests.filter(r => !copies.includes(r));
    // The conversation reads of the copy at its next step; only a turn that had none is followed by one of its own.
    assert.equal(own.length, 2, 'nothing is written twice');
    assert.ok(own.every(r => results(r).every(t => !/interrupted/.test(t))), 'no call of the work was cut');
    // One prefix: the copy reads the conversation from the model's cache.
    assert.deepEqual([copies[0].tools, copies[0].model], [own[0].tools, own[0].model]);
    assert.deepEqual(copies[0].system!.map(b => b.text), own[0].system!.map(b => b.text));
    assert.deepEqual(text(copies[0].messages[0]), text(own[0].messages[0]));
    bridge.push(line('d3', 'and what did you tell me?'));
    await acked('d3');
    const last = said(model.requests.at(-1)!);
    assert.match(last, /a copy of you answers this line[^]*what time is it[^]*said and did[^]*copy says[^]*evening/, 'the conversation knows it');
    assert.equal(log(dir).filter(e => e.kind === 'mind_start').length, 1);
    const kept = fs.readdirSync(path.join(process.env.CLAUDE_CONFIG_DIR!, 'projects'), { recursive: true, encoding: 'utf8' });
    assert.equal(kept.filter(f => path.dirname(f) !== '.' && f.endsWith('.jsonl')).length, 1, `a copy leaves no transcript: ${kept.join(', ')}`);
  });
}
/** A message's text without the cache marks. */
const text = (m: ModelRequest['messages'][0]) => (typeof m.content === 'string' ? m.content : m.content.map(c => c.text).join('\n'));

test('a line that comes while the conversation is compacted is answered by a copy at once, and the compaction ends', async () => {
  const { bridge, host, dir, acked } = await setup(r => (/summary/i.test(JSON.stringify(r.messages.at(-1))) ? { text: 'a summary', delay: 6000 } : { text: 'ok' }));
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  host.compact('alex');
  await new Promise(r => setTimeout(r, 1000));
  bridge.push(line('d2', 'are you there?'));
  await acked('d2');
  const mind = host.minds.get('alex')!;
  assert.equal(mind.compactFloor, 0, 'the line did not wait for the summary');
  await waitFor(() => mind.compactFloor > 0 && mind.idle && !mind.busy, 'the compaction', SLOW);
  assert.equal(log(dir).filter(e => e.kind === 'pass_on').length, 1);
  assert.equal(bridge.of('host.ack').length, 2);
});

test('in real boxes, where this machine can build them, a copy runs in one of its own beside its conversation\'s', async t => {
  const p = await probe({ ...defaults(), state_dir: tempDir('gm-engine-') }, []);
  if (!p.ok) return t.skip(`no box on this machine: ${p.reason}`);
  const { model, bridge, host, dir, acked } = await setup(r => (said(r).includes('You are a copy of this conversation') ? { text: 'evening' }
    : results(r).length ? { text: 'done' } : { tools: [say] }), {}, {}, ['workspace'],
  { boxes: m => ({ ok: true, auth: modelAuth({ ANTHROPIC_API_KEY: 'k-1', ANTHROPIC_BASE_URL: m.url }), denyRead: [] }) });
  bridge.callMs = 9000;
  bridge.push(line('d1', 'work'));
  await waitFor(() => bridge.of('tools/call').length === 1, 'the call', SLOW);
  bridge.push(line('d2', 'what time is it?'));
  const root = path.join(dir, 'state', 'minds', fs.readdirSync(path.join(dir, 'state', 'minds'))[0]);
  // Each with processes of its own, under its own memory cap.
  await waitFor(() => boxesOf(boxProcesses(root)).filter(b => b[0].runner && b.length > 1).length === 2, 'two boxes, both known by the mind\'s folder', 8000);
  await acked('d2');
  assert.deepEqual(bridge.of('host.ack').map(a => [a.delivery, a.reply]), [['d2', 'evening']]);
  await acked('d1');
  await waitFor(() => !host.minds.get('alex')!.busy, 'rest', SLOW);
  await waitFor(() => boxProcesses(root).filter(x => x.runner).length === 1, 'the copy\'s box ended', SLOW);
  assert.ok(model.headers.every(h => h['x-api-key'] === 'k-1'));
  assert.deepEqual(fs.readdirSync(root).filter(f => f.endsWith('.json')), [], 'no spec is left behind');
});

test('a copy made after a restart of the host costs what it used, not the session\'s past', async () => {
  let long = false;
  const { model, bridge, dir, acked, restart } = await setup(r => (said(r).includes('You are a copy of this conversation') ? { text: 'evening' }
    : long ? { text: 'a long story', delay: 8000 } : { text: 'ok', usage: { input_tokens: 500_000 } }));
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  await restart();
  long = true;
  bridge.push(line('d2', 'tell a story'));
  await waitFor(() => model.holding('delivery d2').length, 'the turn', SLOW);
  bridge.push(line('d3', 'what time is it?'));
  await acked('d3');
  const cost = (d: string) => log(dir).find(e => e.kind === 'result' && e.read.includes(`delivery:${d}`)).spend_usd;
  await waitFor(() => log(dir).some(e => e.kind === 'result' && e.read.includes('delivery:d3')), 'its cost', SLOW);
  assert.ok(cost('d3') > 0 && cost('d3') < cost('d1') / 100, `${cost('d3')} of ${cost('d1')}`);
});

test('a copy may hand its work to a fork: it lives until that has ended, and its spend is counted', async () => {
  const { model, bridge, host, dir, acked } = await setup(r => {
    const t = said(r);
    if (t.includes('Your directive: Dig it.')) return { text: 'dug', delay: 2500 };
    if (t.includes('You are a copy of this conversation')) return results(r).length ? { text: 'on it' } : { tools: [{ name: 'Agent', input: { description: 'a moat', prompt: 'Dig it.', subagent_type: 'fork' } }] };
    return { text: 'a long story', delay: 9000 };
  });
  bridge.push(line('d1', 'tell a story'));
  await waitFor(() => model.requests.length === 1, 'the turn', SLOW);
  bridge.push(line('d2', 'dig a moat'));
  await acked('d2');
  const mind = host.minds.get('alex')!;
  assert.deepEqual(mind.tasks.map(t => t.description), ['a moat']);
  await waitFor(() => log(dir).some(e => e.kind === 'aside_end'), 'the copy ends', SLOW);
  assert.ok(model.holding('Your directive: Dig it.').length, 'the fork ran');
  assert.deepEqual(mind.tasks, []);
  await acked('d1');
  await waitFor(() => !mind.busy, 'rest', SLOW);
  const spent = log(dir).filter(e => e.kind === 'result' && e.read.includes('delivery:d2'));
  assert.ok(spent[0].spend_usd > 0);
});

test('an overloaded model: people hear at once, and Sonnet answers', async () => {
  const { model, bridge, dir, acked } = await setup(r => (r.model.includes('sonnet') ? undefined : { status: 529 }));
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  assert.ok(bridge.of('host.limit').some(l => l.reason === 'model_limit'));
  assert.match(model.requests.at(-1)!.model, /sonnet/);
  assert.ok(log(dir).some(e => e.kind === 'model_fallback' && /sonnet/.test(e.to) && e.why === 'overloaded'));
});

test('without a setting a subscription token\'s minds run on Sonnet and Opus stands in; the owner\'s model = "opus" keeps Opus, and Sonnet stands in', async () => {
  for (const [claude_code, own, other] of [[{}, 'sonnet', 'opus'], [{ model: 'opus' }, 'opus', 'sonnet']] as const) {
    let overloaded = false;
    const { model, bridge, acked } = await setup(r => (overloaded && r.model.includes(own) ? { status: 529 } : undefined), {},
      { claude_code: { ...defaults().claude_code, ...claude_code } }, [], { boxes: unwalled({ CLAUDE_CODE_OAUTH_TOKEN: 'owner-secret' }) });
    bridge.minds[0].model = undefined;
    bridge.push(line('d1', 'hello'));
    await acked('d1');
    assert.match(model.requests.at(-1)!.model, new RegExp(own));
    overloaded = true;
    bridge.push(line('d2', 'and now?'));
    await acked('d2');
    assert.match(model.requests.at(-1)!.model, new RegExp(other));
  }
});

test('a full relay (503) holds one turn up, with a stand-in or without: it is answered, and nobody hears of a limit', async () => {
  for (const fallbackModel of [['sonnet'], []]) {
    let full = 2;
    const { bridge, acked } = await setup(() => (full-- > 0 ? { status: 503, headers: { 'retry-after': '1' } } : { text: 'here I am' }), {}, { claude_code: { fallbackModel } });
    const name = fallbackModel.join() || 'none';
    bridge.push(line('d1', 'hello'));
    await acked('d1');
    assert.equal(bridge.of('host.ack')[0].reply, 'here I am', name);
    assert.deepEqual(bridge.of('host.limit').filter(l => l.reason !== 'workspace'), [], name);
  }
});

test('a model the provider has not: Sonnet answers and the mod hears once', async () => {
  const { bridge, acked } = await setup(r => (r.model.includes('sonnet') ? undefined : { status: 404 }));
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  bridge.push(line('d2', 'and again'));
  await acked('d2');
  const told = bridge.of('host.limit').filter(l => l.reason === 'failed');
  assert.equal(told.length, 1);
  assert.match(told[0].detail, /refused the model "opus".*until then .*sonnet.* answers/);
});

test('while Sonnet stands in, the overload is told once, not with every line', async () => {
  const { bridge, acked } = await setup(r => (r.model.includes('sonnet') ? undefined : { status: 529 }));
  for (const d of ['d1', 'd2', 'd3']) {
    bridge.push(line(d, 'hello'));
    await acked(d);
  }
  assert.equal(bridge.of('host.limit').filter(l => l.reason === 'model_limit').length, 1);
});

test('a mind moved from Sonnet to an overloaded model gets Sonnet as its stand-in, in the same process', async () => {
  const { bridge, dir, acked } = await setup(r => (r.model.includes('sonnet') ? undefined : { status: 529 }));
  bridge.minds[0].model = 'sonnet';
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  bridge.push({ kind: 'set', mind: 'alex', model: 'opus' }, line('d2', 'and now?'));
  await acked('d2');
  assert.ok(log(dir).some(e => e.kind === 'model_fallback' && /sonnet/.test(e.to)));
  assert.equal(log(dir).filter(e => e.kind === 'mind_start').length, 1);
});

// Claude Code calls a server that came back by itself, but keeps the list of tools it read when it connected. When it
// reads the list anew by itself, `Mind.reconnect` can go (#849).
test('after a restart of the server a session has the tools it now offers, in the same process', async () => {
  const { model, bridge, dir, acked } = await setup(r => (said(r).includes('delivery d2') && !results(r).length ? { tools: [{ name: 'mcp__almighty__fresh', input: {} }] } : undefined));
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  await bridge.gap(() => bridge.tools.push('fresh'));
  bridge.push(line('d2', 'use the new one'));
  await acked('d2');
  assert.deepEqual(model.requests.at(-1)!.tools!.map(t => t.name).filter(n => n.startsWith('mcp__')).sort(), ['mcp__almighty__fresh', 'mcp__almighty__say']);
  assert.equal(bridge.of('tools/call')[0].name, 'fresh');
  assert.equal(log(dir).filter(e => e.kind === 'mind_start').length, 1);
});

test('big work handed to a fork: it knows the conversation, acts in a scope of its own, and the next line is answered while it thinks', async () => {
  const { model, bridge, host, acked } = await setup(r => {
    const fork = said(r).includes('Your directive: Build it.');
    if (fork) return results(r).length > 1 ? { text: 'built' } : { tools: [{ name: 'mcp__almighty__say', input: { text: 'plan' } }], delay: 4000 };
    if (said(r).includes('delivery d2')) return { text: 'evening' };
    return results(r).length ? { text: 'on it' } : { tools: [{ name: 'Agent', input: { description: 'a tower', prompt: 'Build it.', subagent_type: 'fork' } }] };
  });
  bridge.push(line('d1', 'a tower of birch'));
  await acked('d1');
  assert.match(JSON.stringify(model.requests[0].system), /subagent_type: \\"fork\\"/, 'the mind is told of it');
  assert.ok(host.minds.get('alex')!.tasks.length, 'the fork works');
  bridge.push(line('d2', 'what time is it?'));
  await acked('d2');
  assert.equal(bridge.of('host.ack')[1].reply, 'evening');
  assert.equal(bridge.of('tools/call').length, 0, 'answered while the fork still thought');
  await waitFor(() => bridge.of('tools/call').length === 1, 'the fork\'s call', SLOW);
  assert.match(bridge.of('tools/call')[0].arguments.scope, /^mind:alex\/fork-/);
  assert.ok(said(model.holding('Your directive: Build it.')[0]).includes('a tower of birch'), 'the person\'s own words, with no brief');
  await waitFor(() => !host.minds.get('alex')!.busy, 'rest', SLOW);
});

test('a new model, effort and token reach the running session', async () => {
  const { model, bridge, dir, acked } = await setup(r => (said(r).includes('delivery d2') && !results(r).length ? { tools: [{ name: 'mcp__almighty__say', input: {} }] } : undefined));
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  bridge.minds[0].token = 'tok-2';
  bridge.push({ kind: 'set', mind: 'alex', model: 'haiku', effort: 'high', token: 'tok-2' }, line('d2', 'use it'));
  await acked('d2');
  const r = model.requests.at(-1)!;
  assert.match(r.model, /haiku/);
  assert.equal(r.output_config?.effort, 'high');
  assert.equal(bridge.calls.find(c => c.method === 'tools/call')?.token, 'tok-2');
  assert.equal(log(dir).filter(e => e.kind === 'mind_start').length, 1, 'one process all along');
});

/** Boxes without walls (box.test.ts covers those): the box's environment and its relay, with this credential. */
const unwalled = (env: NodeJS.ProcessEnv) => (model: FakeModel): Boxes => ({
  ok: true, auth: modelAuth({ ...env, ANTHROPIC_BASE_URL: model.url }),
  spawner: b => o => spawn(o.command, o.args, { cwd: o.cwd, signal: o.signal, stdio: ['pipe', 'pipe', 'pipe'],
    env: boxEnv(b.dirs, b.relayPort, b.relayKey, b.credential, o.env) }) as unknown as SpawnedProcess,
});

test('the owner\'s chain of stand-ins is the one used, in its order, boxed or not; the mind\'s own model in it is passed over', async () => {
  for (const boxes of [undefined, unwalled({ ANTHROPIC_API_KEY: 'k-1' })]) {
    const { model, bridge, dir, acked } = await setup(r => (r.model.includes('haiku') ? undefined : { status: 529 }), {},
      { claude_code: { fallbackModel: ['opus', 'claude-opus-5-5', 'haiku'] } }, [], { boxes });
    bridge.push(line('d1', 'hello'));
    await acked('d1');
    const asked = model.requests.map(r => r.model).filter((m, i, all) => m !== all[i - 1]);
    assert.equal(asked.length, 3, asked.join(', '));
    assert.equal(asked[1], 'claude-opus-5-5');
    assert.match(asked[2], /haiku/);
    assert.equal(log(dir).find(e => e.kind === 'mind_start').boxed, !!boxes);
  }
});

test('nothing set names no model; a family in the owner\'s settings is what a mind runs on, boxed or not', async () => {
  const runsOn = async (claude_code: Record<string, unknown>, boxes?: (m: FakeModel) => Boxes) => {
    const { model, bridge, dir, acked } = await setup(undefined, {}, { claude_code }, [], { boxes });
    bridge.minds[0].model = undefined;
    bridge.push(line('d1', 'hello'));
    await acked('d1');
    assert.equal(log(dir).find(e => e.kind === 'mind_start').model, null, 'the host names none');
    return model.requests.at(-1)!.model;
  };
  const box = unwalled({ ANTHROPIC_API_KEY: 'k-1' });
  assert.doesNotMatch(await runsOn({}), /haiku/, 'Claude Code\'s own default');
  for (const boxes of [undefined, box]) assert.match(await runsOn({ model: 'haiku' }, boxes), /haiku/);
});

test('with the stand-in turned off no other model answers', async () => {
  const { model, bridge, dir } = await setup(() => ({ status: 529 }), {}, { claude_code: { fallbackModel: [] } });
  bridge.push(line('d1', 'hello'));
  // A stand-in comes at the third refusal; without one Claude Code tries again or gives the turn up, as it sees fit.
  await waitFor(() => model.requests.length > 3 || (model.requests.length === 3 && log(dir).some(e => e.kind === 'result' && e.is_error)), 'what follows the third refusal', SLOW);
  assert.ok(model.requests.every(r => r.model.includes('opus')), model.requests.map(r => r.model).join(', '));
  assert.deepEqual(bridge.of('host.ack'), []);
});

test('one unreadable key of the owner\'s is left out alone: the others and the host\'s own still hold', async () => {
  const dir = tempDir('gm-engine-');
  const env = { PATH: process.env.PATH, HOME: dir, CLAUDE_CONFIG_DIR: dir, CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: '1', ANTHROPIC_API_KEY: 'fake' };
  const owner = { cleanupPeriodDays: 0, model: 'haiku', fallbackModel: 'opus', keyOfNextYear: 1, permissions: 5 };
  const read = await readable(query, owner, defaults().claude_code, { env });
  assert.deepEqual(read.unreadable, [{ key: 'cleanupPeriodDays', value: 0, instead: undefined }, { key: 'fallbackModel', value: 'opus', instead: ['sonnet', 'opus'] }]);
  assert.deepEqual(mindSettings(read.owner).settings, { model: 'haiku', fallbackModel: ['sonnet', 'opus'], keyOfNextYear: 1, crossSessionInbound: 'refuse' });
  assert.ok(!('cleanupPeriodDays' in read.owner), 'the host keeps transcripts for its own time');
  // Claude Code itself, started with what is left, has the owner's key and the host's.
  const { model, bridge, acked } = await setup(undefined, {}, { claude_code: read.owner });
  bridge.minds[0].model = undefined;
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  assert.match(model.requests.at(-1)!.model, /haiku/);
  const flags = await askClaudeCode(query, async q => {
    await q.initializationResult();
    return (q as unknown as { getSettings(): Promise<{ effective: Record<string, unknown> }> }).getSettings();
  }, { env, settings: mindSettings(read.owner).settings, settingsDelivery: 'initialize' });
  assert.equal(flags.effective.crossSessionInbound, 'refuse');
  assert.equal(flags.effective.model, 'haiku');
});

test('what the host asks Claude Code runs without the server\'s token and without the owner\'s connectors', async () => {
  process.env.ALMIGHTY_TOKEN = 'server-token';
  let given: Options | undefined;
  try {
    await askClaudeCode((p => { given = p.options; return query(p); }) as QueryFn, q => q.initializationResult());
  } finally {
    delete process.env.ALMIGHTY_TOKEN;
  }
  assert.equal(given!.env!.ALMIGHTY_TOKEN, undefined);
  assert.equal(given!.strictMcpConfig, true);
  assert.deepEqual(given!.settingSources, []);
});

test('the owner\'s variables for subagents decide the worker\'s model, boxed or not', async () => {
  for (const boxes of [undefined, unwalled({ ANTHROPIC_API_KEY: 'k-1' })]) {
    const { model, bridge, acked } = await setup(r => (said(r).includes('delivery d1') && !results(r).length
      ? { tools: [{ name: 'Agent', input: { description: 'h', prompt: 'dig a moat', subagent_type: 'almighty:worker' } }] } : undefined),
    { CLAUDE_CODE_SUBAGENT_MODEL: 'haiku', CLAUDE_CODE_SUBAGENT_MODEL_FORCE: '1' }, {}, [], { boxes });
    bridge.push(line('d1', 'a moat'));
    await acked('d1');
    const worker = () => model.requests.find(r => !said(r).includes('delivery d1') && said(r).includes('dig a moat'));
    await waitFor(() => !!worker(), 'the worker', SLOW);
    assert.match(worker()!.model, /haiku/);
  }
});

test('a boxed mind\'s spend: each result\'s line says it, together they are the session\'s cost, and the hourly budget holds at it', async () => {
  const { bridge, host, dir, acked } = await setup(undefined, {}, {}, [], { boxes: unwalled({ ANTHROPIC_API_KEY: 'k-1' }) });
  for (const d of ['d1', 'd2', 'd3']) {
    bridge.push(line(d, 'hello'));
    await acked(d);
  }
  await waitFor(() => log(dir).filter(e => e.kind === 'result').length === 3, 'three results', SLOW);
  const lines = log(dir).filter(e => e.kind === 'result');
  const near = (a: number, b: number) => assert.ok(Math.abs(a - b) < 1e-9, `${a} ${b}`);
  let before = 0;
  for (const l of lines) {
    assert.ok(l.spend_usd > 0);
    near(l.spend_usd, l.cost_total - before);
    before = l.cost_total;
  }
  const window = JSON.parse(fs.readFileSync(path.join(dir, 'state', 'host-state.json'), 'utf8')).spend as [number, number][];
  near(window.reduce((s, [, usd]) => s + usd, 0), before);
  await waitFor(() => Math.abs(bridge.of('host.report').reduce((s, r) => s + r.spend_usd, 0) - before) < 1e-5, 'the mod counts the same', SLOW);
  assert.ok(host.minds.get('alex')!.idle);

  const capped = await setup(undefined, {}, { budget_usd_per_hour: before * 0.6 }, [], { boxes: unwalled({ ANTHROPIC_API_KEY: 'k-1' }) });
  for (const d of ['d1', 'd2', 'd3']) {
    capped.bridge.push(line(d, 'hello'));
    if (d !== 'd3') await capped.acked(d);
  }
  await waitFor(() => capped.bridge.of('host.limit').some(l => l.reason === 'budget'), 'the budget', SLOW);
  assert.equal(capped.model.requests.length, 2, 'the third turn does not start');
});

test('a boxed mind\'s spend follows the session\'s cost when an answer mostly reads the cache or searches the web', async () => {
  const uses = [
    { cache_creation_input_tokens: 9000, cache_creation: { ephemeral_5m_input_tokens: 9000, ephemeral_1h_input_tokens: 0 } },
    { cache_read_input_tokens: 9000, output_tokens: 20 },
    { cache_read_input_tokens: 9000, input_tokens: 4000, output_tokens: 300, server_tool_use: { web_search_requests: 2 } },
  ];
  for (const name of ['opus', 'sonnet']) {
    let n = 0;
    const { bridge, dir, acked } = await setup(() => ({ text: 'ok', usage: uses[n++] }), {}, {}, [], { boxes: unwalled({ ANTHROPIC_API_KEY: 'k-1' }) });
    bridge.minds[0].model = name;
    const lines = () => log(dir).filter(e => e.kind === 'result');
    let before = 0;
    for (const i of uses.keys()) {
      bridge.push(line(`d${i}`, 'hello'));
      await acked(`d${i}`);
      await waitFor(() => lines().length === i + 1, 'the result', SLOW);
      const { spend_usd, cost_total } = lines()[i];
      assert.ok(Math.abs(spend_usd / (cost_total - before) - 1) < 0.03, `${name}, answer ${i + 1}: counted ${spend_usd}, cost ${cost_total - before}`);
      before = cost_total;
    }
  }
});

test('a host that stops in the middle of an answer counts what that had used', async () => {
  const { model, bridge, host, dir, acked } = await setup(r => (said(r).includes('delivery d2') ? { text: 'ok', delay: 20_000, usage: { input_tokens: 100_000 } } : undefined),
    {}, {}, [], { boxes: unwalled({ ANTHROPIC_API_KEY: 'k-1' }) });
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  bridge.push(line('d2', 'and now?'));
  await waitFor(() => model.holding('delivery d2').length, 'the call', SLOW);
  await new Promise(r => setTimeout(r, 200));   // its first event is on the way
  await host.shutdown();
  const { spend } = JSON.parse(fs.readFileSync(path.join(dir, 'state', 'host-state.json'), 'utf8')) as { spend: [number, number][] };
  assert.ok(spend.at(-1)![1] > 100 * spend[0][1], JSON.stringify(spend));
});

test('a boxed mind on a subscription: the one-hour cache, and a reached limit is known at once with its reset', async () => {
  let reached = false;
  const reset = Math.floor(Date.now() / 1000) + 3600;
  const { model, bridge, acked } = await setup(() => (reached ? { status: 429, headers: { 'anthropic-ratelimit-unified-status': 'rejected',
    'anthropic-ratelimit-unified-reset': String(reset), 'anthropic-ratelimit-unified-representative-claim': 'five_hour' } } : undefined), {}, {}, [],
  { boxes: unwalled({ CLAUDE_CODE_OAUTH_TOKEN: 'owner-secret' }) });
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  assert.equal(model.requests.at(-1)!.system!.at(-1)!.cache_control?.ttl, '1h');
  assert.equal(model.headers.at(-1)!.authorization, 'Bearer owner-secret', 'the relay adds the owner\'s credential');
  assert.match(String(model.headers.at(-1)!['anthropic-beta']), /oauth-/, 'Claude Code sends the subscription\'s beta itself');
  reached = true;
  const before = model.requests.length;
  bridge.push(line('d2', 'still there?'));
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'model_limit'), 'the limit', SLOW);
  assert.equal(bridge.of('host.limit').find(l => l.reason === 'model_limit')!.until, reset * 1000);
  assert.equal(model.requests.length, before + 1, 'no retries against a limit');
});

test('a boxed mind on an API key or a gateway token: the relay adds it, under the kind it is', async () => {
  for (const [env, header, value] of [[{ ANTHROPIC_API_KEY: 'k-1' }, 'x-api-key', 'k-1'], [{ ANTHROPIC_AUTH_TOKEN: 't-1' }, 'authorization', 'Bearer t-1']] as const) {
    const { model, bridge, acked } = await setup(undefined, {}, {}, [], { boxes: unwalled(env) });
    bridge.push(line('d1', 'hello'));
    await acked('d1');
    assert.equal(model.headers.at(-1)![header], value);
    assert.equal(model.requests.at(-1)!.system!.at(-1)!.cache_control?.ttl, undefined, 'five minutes, the default for a paid key');
  }
});

test('gm in the shell calls the bridge as the mind, and from a subagent\'s shell in its scope, boxed as well', async t => {
  if (process.getuid?.() === 0) return t.skip('Claude Code refuses the full toolset to root');
  const auth = { ANTHROPIC_API_KEY: 'k-1' };
  const real = await probe({ ...defaults(), state_dir: tempDir('gm-engine-') }, []);
  const kinds: ((m: FakeModel) => Boxes)[] = [unwalled(auth)];
  if (real.ok) kinds.push(m => ({ ok: true, auth: modelAuth({ ...auth, ANTHROPIC_BASE_URL: m.url }), denyRead: [] }));
  for (const boxes of kinds) {
    const gm = (text: string) => ({ tools: [{ name: 'Bash', input: { command: `gm say '{"text": "${text}"}'`, description: 'say' } }] });
    const { model, bridge, acked } = await setup(r => {
      const done = results(r).length;
      if (!said(r).includes('delivery d1')) return done ? { text: 'helped' } : gm('helper');
      return [gm('mind'), { tools: [{ name: 'Agent', input: { description: 'h', prompt: 'help', subagent_type: 'general-purpose', run_in_background: false } }] }][done] ?? { text: 'ok' };
    }, {}, {}, ['workspace'], { boxes });
    bridge.push(line('d1', 'say it both ways'));
    await acked('d1');
    const calls = bridge.of('tools/call').map(c => c.arguments);
    assert.deepEqual(calls.map(c => c.text), ['mind', 'helper'], JSON.stringify(model.requests.map(results)));
    assert.equal(calls[0].scope, undefined);
    assert.match(calls[1].scope, /^mind:alex\/general-purpose-[0-9a-f]{8}$/);
    assert.ok(model.requests.some(r => results(r).some(x => x.includes('said'))), 'and the model reads the answer');
  }
});

test('no timer of its own: a mind with the full toolset has no cron tool and no /loop', async t => {
  if (process.getuid?.() === 0) return t.skip('Claude Code refuses the full toolset to root');
  const { model, bridge, acked } = await setup(undefined, {}, { isolation: 'none' }, ['engine', 'web']);
  bridge.push(line('d1', 'hello'));
  await acked('d1');
  const r = model.requests.at(-1)!;
  const tools = [...r.tools!.map(x => x.name), said(r)].join(' ');
  assert.match(tools, /\bBash\b/);
  assert.doesNotMatch(tools, /CronCreate|ScheduleWakeup|ListAgents|- loop:/);
});

test('a task list only when the owner turns Claude Code\'s on, for a mind with or without the full toolset, boxed or not', async () => {
  const listed = async (env: Record<string, string>, powers: string[], boxes?: (m: FakeModel) => Boxes, cfg: Partial<Config> = {}) => {
    const { model, bridge, acked } = await setup(undefined, env, cfg, powers, { boxes });
    bridge.push(line('d1', 'hello'));
    await acked('d1');
    // With the full toolset Claude Code only names some tools, in the conversation, until they are looked up.
    const r = model.requests.at(-1)!;
    return [...new Set([...r.tools!.map(x => x.name), said(r)].join(' ').match(/(Task(Create|Get|Update|List)|TodoWrite)\b/g))].sort();
  };
  const all = ['TaskCreate', 'TaskGet', 'TaskList', 'TaskUpdate'];
  const box = unwalled({ ANTHROPIC_API_KEY: 'k-1' });
  for (const on of [false, true]) {
    const env: Record<string, string> = on ? { CLAUDE_CODE_ENABLE_TODO_TOOLS: '1' } : {};
    if (!on) delete process.env.CLAUDE_CODE_ENABLE_TODO_TOOLS;
    assert.deepEqual(await listed(env, []), on ? all : [], `${on} no box`);
    assert.deepEqual(await listed(env, [], box), on ? all : [], `${on} box`);
    if (process.getuid?.() !== 0) assert.deepEqual(await listed(env, ['workspace'], box), on ? all : [], `${on} box, full toolset`);
  }
});

test('a note is read as a scheduled run, also when the host was started from a Claude Code shell', async () => {
  const { model, bridge, acked } = await setup(undefined, { CLAUDECODE: '1', CLAUDE_CODE_CHILD_SESSION: '1' });
  bridge.push(note('d1', 'Dusk fell.'));
  await acked('d1');
  assert.match(said(model.requests.at(-1)!), /not typed live by the user.*Dusk fell\./s);
});

test('SendMessage reaches a mind\'s own subagents, by name or id, and no other Claude Code session; none reaches the mind', async () => {
  let id = '';
  const { model, bridge, dir, host, acked } = await setup(r => {
    if (!said(r).includes('delivery d1')) return { text: 'helped' };   // the subagent
    const done = results(r);
    id ||= /agentId: (\w+)/.exec(done[0] ?? '')?.[1] ?? '';
    const send = (to: string, message: string) => ({ tools: [{ name: 'SendMessage', input: { to, summary: 's', message } }] });
    const step = said(r).includes('delivery d2') ? [send('helper', 'BY-NAME'), send(id, 'BY-ID'), send('owner-session', 'TO-OWNER')][done.length - 1] : undefined;
    return done.length ? step : { tools: [{ name: 'Agent', input: { name: 'helper', description: 'h', prompt: 'help', subagent_type: 'general-purpose', run_in_background: true } }] };
  });
  // A second session on the same machine.
  let peers = '';
  const owner = await new FakeModel(r => {
    const done = results(r);
    peers = done[0] ?? '';
    const mind = /\balex\b/.exec(peers)?.[0];
    if (!said(r).includes('go on')) return undefined;
    if (!done.length) return { tools: [{ name: 'ListAgents', input: {} }] };
    return done.length === 1 && mind ? { tools: [{ name: 'SendMessage', input: { to: mind, summary: 's', message: 'TO-MIND' } }] } : undefined;
  }).start();
  let next = () => {};
  let turns = 0;
  const q = query({
    prompt: (async function* () {
      for (const text of ['hi', 'go on']) {
        yield { type: 'user' as const, message: { role: 'user' as const, content: text }, parent_tool_use_id: null };
        await new Promise<void>(r => (next = r));
      }
    })(),
    options: { cwd: dir, title: 'owner-session', settingSources: [], permissionMode: 'dontAsk', allowedTools: ['ListAgents', 'SendMessage'],
      env: { ...process.env, ANTHROPIC_BASE_URL: owner.url } },
  });
  cleanup.push(async () => { q.close(); await owner.close(); });
  void (async () => { for await (const m of q) if (m.type === 'result') turns++; })().catch(() => {});
  await waitFor(() => turns === 1, 'the other session', SLOW);

  bridge.push(line('d1', 'start a helper'));
  await acked('d1');
  await waitFor(() => host.minds.get('alex')!.idle && !host.minds.get('alex')!.busy, 'the helper\'s end', SLOW);
  bridge.push(line('d2', 'write to all'));
  await acked('d2');
  await waitFor(() => model.requests.some(r => results(r).length === 4), 'three messages sent', SLOW);
  const sent = results(model.requests.find(r => results(r).length === 4)!);
  assert.match(sent[3], /only your own subagents/);
  const helper = (text: string) => () => model.requests.some(r => !said(r).includes('delivery d1') && said(r).includes(text));
  await waitFor(helper('BY-NAME'), 'the helper by name', SLOW);
  await waitFor(helper('BY-ID'), 'the helper by id', SLOW);

  next();
  await waitFor(() => turns >= 2, 'the other session\'s turn', SLOW);
  assert.match(peers, /\balex\b/, 'the mind\'s session is there to be written to');
  await new Promise(r => setTimeout(r, 1000));
  assert.deepEqual(owner.holding('TO-OWNER'), []);
  assert.deepEqual(model.holding('TO-MIND'), []);
});

test('what a mind writes to its subagent is read at once, not when the shell command it waits on ends', async t => {
  if (process.getuid?.() === 0) return t.skip('Claude Code refuses the full toolset to root');
  let id = '', waited = 0, heard = 0;
  const { bridge, acked } = await setup(r => {
    if (said(r).includes('Your directive: Dig.')) {   // the fork
      if (said(r).includes('BY-HAND')) { heard ||= Date.now(); return { text: 'by hand, then' }; }
      if (results(r).length > 1) return { text: 'dug' };
      waited = Date.now();
      return { tools: [{ name: 'Bash', input: { command: 'sleep 20', description: 'wait' } }] };
    }
    const done = results(r);
    id ||= /agentId: (\w+)/.exec(done[0] ?? '')?.[1] ?? '';
    if (!done.length) return { tools: [{ name: 'Agent', input: { description: 'dig', prompt: 'Dig.', subagent_type: 'fork' } }] };
    return said(r).includes('delivery d2') && done.length === 1
      ? { tools: [{ name: 'SendMessage', input: { to: id, summary: 's', message: 'BY-HAND' } }] } : { text: 'ok' };
  }, {}, { isolation: 'none' }, ['engine', 'web']);
  bridge.push(line('d1', 'dig a hole'));
  await acked('d1');
  await waitFor(() => waited > 0, 'the fork\'s command', SLOW);
  await new Promise(r => setTimeout(r, 4000));   // Claude Code announces a command as a task after about 3 s
  bridge.push(line('d2', 'by hand!'));
  await acked('d2');
  await waitFor(() => heard > 0, 'the fork reads it', SLOW);
  assert.ok(heard - waited < 15_000, `read ${heard - waited} ms after the command began, which takes 20 s`);
});

test('a message that wakes a subagent at rest moves none of its next work', async t => {
  if (process.getuid?.() === 0) return t.skip('Claude Code refuses the full toolset to root');
  let id = '', woken: string | undefined;
  const { bridge, host, acked } = await setup(r => {
    if (said(r).includes('Your directive: Dig.')) {   // the fork
      if (!said(r).includes('MORE')) return { text: 'dug' };
      const last = results(r).at(-1) ?? '';
      if (!/FULL|background/.test(last)) return { tools: [{ name: 'Bash', input: { command: 'sleep 6; echo FULL', description: 'wait' } }] };
      woken ??= last;
      return { text: 'done' };
    }
    const done = results(r);
    id ||= /agentId: (\w+)/.exec(done[0] ?? '')?.[1] ?? '';
    if (!done.length) return { tools: [{ name: 'Agent', input: { description: 'dig', prompt: 'Dig.', subagent_type: 'fork' } }] };
    return said(r).includes('delivery d2') && done.length === 1
      ? { tools: [{ name: 'SendMessage', input: { to: id, summary: 's', message: 'MORE' } }] } : { text: 'ok' };
  }, {}, { isolation: 'none' }, ['engine', 'web']);
  bridge.push(line('d1', 'dig a hole'));
  await acked('d1');
  await waitFor(() => !host.minds.get('alex')!.busy, 'the fork\'s end', SLOW);
  bridge.push(line('d2', 'and another'));
  await acked('d2');
  await waitFor(() => woken !== undefined, 'the fork\'s second work', SLOW);
  assert.match(woken!, /FULL/, 'its command ran to its end');
});

test('a message sent while a subagent runs two commands at once moves the longer one too', async t => {
  if (process.getuid?.() === 0) return t.skip('Claude Code refuses the full toolset to root');
  let id = '', began = 0, heard = 0;
  const { bridge, acked } = await setup(r => {
    if (said(r).includes('Your directive: Dig.')) {   // the fork
      if (said(r).includes('BY-HAND')) { heard ||= Date.now(); return { text: 'by hand, then' }; }
      if (results(r).length > 1) return { text: 'dug' };
      began = Date.now();
      return { delay: 2000, tools: [{ name: 'Bash', input: { command: 'echo quick', description: 'quick' } },
        { name: 'Bash', input: { command: 'sleep 20', description: 'wait' } }] };
    }
    const done = results(r);
    id ||= /agentId: (\w+)/.exec(done[0] ?? '')?.[1] ?? '';
    if (!done.length) return { tools: [{ name: 'Agent', input: { description: 'dig', prompt: 'Dig.', subagent_type: 'fork' } }] };
    return said(r).includes('delivery d2') && done.length === 1
      ? { tools: [{ name: 'SendMessage', input: { to: id, summary: 's', message: 'BY-HAND' } }] } : { text: 'ok' };
  }, {}, { isolation: 'none' }, ['engine', 'web']);
  bridge.push(line('d1', 'dig a hole'));
  await acked('d1');
  await waitFor(() => began > 0, 'the fork thinks', SLOW);
  bridge.push(line('d2', 'by hand!'));
  await acked('d2');
  await waitFor(() => heard > 0, 'the fork reads it', SLOW);
  assert.ok(heard - began < 15_000, `read ${heard - began} ms after it began to think`);
});

test('a subagent is reached by its name after a restart of the host', async () => {
  const { model, bridge, host, acked, restart } = await setup(r => {
    if (!said(r).includes('delivery d1')) return { text: 'helped' };   // the subagent
    const done = results(r).length;
    if (!done) return { tools: [{ name: 'Agent', input: { name: 'helper', description: 'h', prompt: 'help', subagent_type: 'general-purpose', run_in_background: true } }] };
    return done === 1 && said(r).includes('delivery d2') ? { tools: [{ name: 'SendMessage', input: { to: 'helper', summary: 's', message: 'AFTER-RESTART' } }] } : undefined;
  });
  bridge.push(line('d1', 'start a helper'));
  await acked('d1');
  await waitFor(() => host.minds.get('alex')!.idle && !host.minds.get('alex')!.busy, 'the helper\'s end', SLOW);
  await restart();
  bridge.push(line('d2', 'write to the helper'));
  await acked('d2');
  await waitFor(() => model.requests.some(r => !said(r).includes('delivery d1') && said(r).includes('AFTER-RESTART')), 'the helper by name', SLOW);
});

test('a line and a note read in the middle of a turn say who wrote them, word for word', async () => {
  const { model, bridge, acked } = await setup(r => (results(r).length ? { text: 'ok' } : { tools: [{ name: 'mcp__almighty__say', input: { text: 'x' } }] }));
  bridge.callMs = 1500;
  bridge.push(line('d1', 'work'));
  await waitFor(() => bridge.of('tools/call').length === 1, 'the call', SLOW);
  bridge.push(note('n1', 'Dusk fell.'), line('d2', '/compact ultracode a castle'));
  await acked('d1');
  await acked('d2');
  await acked('n1');
  const read = model.requests.find(r => said(r).includes('Dusk fell.'))!;
  assert.ok(results(read).length, 'inside the turn');
  assert.match(said(read), /not typed live by the user.*Dusk fell\./s);
  const last = said(model.requests.at(-1)!);
  assert.ok(last.includes('/compact ultracode a castle'));
  assert.ok(last.includes('delivery d1'), 'nothing was compacted');
});

test('a mind\'s subagents run here, in a worktree when it asks for one, never in a cloud session', async () => {
  const start = (isolation: string) => ({ tools: [{ name: 'Agent', input: { description: 'h', prompt: 'help', subagent_type: 'general-purpose', run_in_background: false, isolation } }] });
  const { model, bridge, acked } = await setup(r => said(r).includes('delivery d1') ? [start('remote'), start('worktree')][results(r).length] : { text: 'helped' });
  bridge.push(line('d1', 'go'));
  await acked('d1');
  const [remote, worktree] = results(model.requests.find(r => results(r).length === 2)!);
  assert.match(remote, /Subagents run here/);
  assert.doesNotMatch(worktree, /Subagents run here/);
});

/** The same Claude Code without the frames the SDK's types do not promise. */
const withoutFrames = ((p: Parameters<typeof query>[0]) => {
  const q = query(p);
  const read = async function* () {
    for await (const m of q) {
      if ((m as { type: string }).type === 'command_lifecycle') continue;
      yield m.type === 'system' && m.subtype === 'init' ? { ...m, capabilities: [] } : m;
    }
  };
  return new Proxy(q, { get: (t, k) => (k === Symbol.asyncIterator ? read : typeof t[k as keyof typeof t] === 'function' ? (t[k as keyof typeof t] as Function).bind(t) : t[k as keyof typeof t]) });
}) as QueryFn;

test('without message frames: a refused turn, a stop and a compaction still end, each line acked once', async () => {
  let refuse = true;
  let hold = 0;
  const { bridge, host, acked } = await setup(() => (refuse ? { status: 400 } : { text: 'ok', delay: hold }), {}, {}, [], { claude: withoutFrames });
  bridge.push(line('d1', 'hello'));
  await waitFor(() => bridge.of('host.report').some(r => r.busy), 'the turn', SLOW);
  await waitFor(() => bridge.of('host.report').at(-1)!.busy === false, 'its end', SLOW);
  assert.deepEqual(bridge.of('host.ack'), []);
  refuse = false;
  await acked('d1');
  const mind = host.minds.get('alex')!;
  assert.ok(host.compact('alex'));
  await waitFor(() => mind.compactFloor > 0 && mind.idle, 'the compaction', SLOW);
  hold = 3000;
  bridge.push(line('d2', 'a long story'));
  await waitFor(() => bridge.of('host.report').at(-1)!.busy, 'the long turn', SLOW);
  hold = 0;
  bridge.push({ kind: 'stop', mind: 'alex', stop: 's1', by: 'Alex', time: 0, text: 'Turned off.' });
  await waitFor(() => bridge.of('host.stopped').length === 1, 'the stop is confirmed', SLOW);
  await waitFor(() => mind.idle, 'nothing left over', SLOW);
  assert.deepEqual(bridge.of('host.ack').map(a => a.delivery), ['d1', 'd2']);
});
