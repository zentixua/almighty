// The host against a fake bridge and a fake Claude Code: every promise of README.md "How it works" and of the host
// protocol that code can check (delivery order and ack, the stop sequence, restart redelivery and resume, parking at
// max_live, the hourly budget, the provider's limit, crash recovery, options of a mind's session).
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { Bridge } from '../src/bridge.js';
import { defaults, type Config } from '../src/config.js';
import { Host, type Boxes } from '../src/host.js';
import { timing } from '../src/mind.js';
import { boxProcesses, RUNNER, type BoxStart, type Egress } from '../src/box.js';
import type { Delivery, MindInfo, Stop } from '../src/protocol.js';
import { Relay } from '../src/relay.js';
import { Store } from '../src/state.js';
import { FakeBridge, FakeClaude, lostSessions, waitFor, tempDir } from './fakes.js';

const T = Date.UTC(2026, 11, 5, 10, 2, 15);
const info = (name: string, extra: Partial<MindInfo> = {}): MindInfo =>
  ({ name, token: `tok-${name}`, brief: `You are ${name}.`, model: 'opus', effort: 'low', ...extra });
const line = (mind: string, delivery: string, text: string, extra: Partial<Delivery> = {}): Delivery =>
  ({ kind: 'line', mind, delivery, source: { kind: 'player', name: 'Alex' }, via: 'chat', time: T, text, ...extra });
const note = (mind: string, delivery: string, text: string, source = { kind: 'rule', name: 'dusk' }): Delivery =>
  ({ kind: 'note', mind, delivery, source, time: T, text });
const stop = (mind: string, id: string): Stop =>
  ({ kind: 'stop', mind, stop: id, by: 'Alex', time: T, text: 'Turned off: rule waves, 1 job.' });

/** The acks by delivery id: one turn's acks are calls of their own, sent at once, so they may arrive in any order. */
const acks = (b: FakeBridge) => b.of('host.ack').sort((x, y) => x.delivery.localeCompare(y.delivery));

const running: (() => Promise<void>)[] = [];
after(async () => { for (const f of running) await f(); });

async function setup(o: { cfg?: Partial<Config>; minds?: MindInfo[]; dir?: string; bridge?: FakeBridge; claude?: FakeClaude; boxes?: Boxes; now?: () => number } = {}) {
  const bridge = o.bridge ?? await new FakeBridge().start();
  if (o.minds) bridge.minds = o.minds;
  else if (!o.bridge) bridge.minds = [info('alex')];
  const dir = o.dir ?? tempDir('gm-host-');
  const cfg: Config = { ...defaults(), url: bridge.url, state_dir: dir, poll_wait_s: 1, time_zone: 'UTC', plugin_dir: '/opt/plugin', ...o.cfg };
  const claude = o.claude ?? new FakeClaude();
  const store = new Store(dir);
  const host = new Host(cfg, new Bridge(bridge.url, 'host-token'), claude.fn, store, o.now ?? Date.now, o.boxes);
  const loop = host.run();
  let done = false;
  const halt = async () => {
    if (done) return;
    done = true;
    await host.shutdown();
    bridge.wake();
    await loop.catch(() => {});
    await store.close();
  };
  const stopAll = async () => { await halt(); await bridge.close().catch(() => {}); };
  running.push(stopAll);
  return { bridge, claude, host, store, dir, halt, stopAll };
}

test('a host that stops sends the ack that is on its way, and ends after it', async () => {
  const { bridge, store, halt, stopAll } = await setup();
  bridge.refuse.add('host.ack');
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'the ack the bridge was too busy for');
  await new Promise(r => setTimeout(r, 100));   // the host has read the refusal
  bridge.refuse.delete('host.ack');
  let over = false;
  store.ev = () => assert.ok(!over, 'nothing is left to say afterwards');
  await halt();
  over = true;
  assert.equal(bridge.of('host.ack').length, 2, 'sent again before the end');
  await stopAll();
});

test('a host that stops before a mind has rested says nothing of its rest once its log is closed', async () => {
  const { bridge, store, halt, stopAll } = await setup();
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  await pause(50);
  await halt();
  const said: string[] = [];
  store.ev = kind => { said.push(kind); };
  await pause(timing.restMs + 100);
  assert.deepEqual(said, []);
  await stopAll();
});

test('lines reach the mind in order, enveloped; each is acked only after the turn that read it', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'hello'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'first line');
  const q = claude.last('alex');
  assert.equal(q.seen[0].text, '[player Alex · via chat · 10:02:15 · delivery d1] hello');
  assert.equal(q.seen[0].priority, 'next');
  assert.deepEqual(q.seen[0].origin, { kind: 'human' });
  await new Promise(r => setTimeout(r, 50));
  assert.deepEqual(bridge.of('host.ack'), [], 'no ack before the turn ended');
  bridge.push(line('alex', 'd2', 'and build a tower'), note('alex', 'd3', 'Dusk fell.'));
  await waitFor(() => q.seen.length === 3, 'three messages');
  assert.deepEqual(q.seen.map(s => s.text.match(/delivery (d\d)/)![1]), ['d1', 'd2', 'd3']);
  assert.equal(q.seen[2].text, '[rule dusk · 10:02:15 · delivery d3] Dusk fell.');
  assert.equal(q.seen[2].priority, 'next', 'a note is heard in the running turn too');
  assert.deepEqual(q.seen[2].origin, { kind: 'task-notification', subkind: 'scheduled-trigger', fireReason: 'rule' });
  q.finish();
  await waitFor(() => bridge.of('host.ack').length === 3, 'acks');
  assert.deepEqual(acks(bridge).map(a => a.delivery), ['d1', 'd2', 'd3']);
  // A turn that read two people's lines names no addressee, and a note is nobody's line: no reply rides on their acks.
  assert.deepEqual(bridge.of('host.ack').map(a => a.reply), [undefined, undefined, undefined]);
  assert.deepEqual(bridge.of('host.session'), [{ mind: 'alex', session_id: q.sessionId }]);
  await stopAll();
});

test('one person\'s lines handed over in one poll reach the mind as one turn, each unchanged, acked together with one reply', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  const long = 'x'.repeat(256);
  bridge.push(line('alex', 'd1', long), line('alex', 'd2', 'and the rest'), line('alex', 'd3', 'hi', { source: { kind: 'player', name: 'Bea' } }));
  await waitFor(() => claude.last('alex')?.seen.length === 2, 'Alex\'s lines as one message, then Bea\'s');
  const q = claude.last('alex');
  assert.equal(q.seen[0].text, `[player Alex · via chat · 10:02:15 · delivery d1] ${long}\n[player Alex · via chat · 10:02:15 · delivery d2] and the rest`);
  assert.deepEqual(q.seen[0].origin, { kind: 'human' });
  assert.match(q.seen[1].text, /^\[player Bea · via chat · 10:02:15 · delivery d3\] hi$/, 'another person: a message of their own');
  q.finish();
  await waitFor(() => bridge.of('host.ack').length === 2, 'acks');
  assert.deepEqual(acks(bridge)[0], { mind: 'alex', delivery: 'd1', also: ['d2'] }, 'two people read: no reply');
  bridge.push(line('alex', 'd4', 'one'), line('alex', 'd5', 'two'));
  await waitFor(() => q.seen.length === 3, 'the next pair as one message');
  q.finish();
  await waitFor(() => bridge.of('host.ack').length === 3, 'ack of the pair');
  assert.deepEqual(bridge.of('host.ack')[2], { mind: 'alex', delivery: 'd4', reply: 'ok', also: ['d5'] }, 'one person read: one reply for both');
  await stopAll();
});

test('a turn that read one person\'s line acks it with its last text: the mod says it when the turn said nothing', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'can you op me?'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'the line');
  claude.last('alex').finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack');
  assert.deepEqual(bridge.of('host.ack'), [{ mind: 'alex', delivery: 'd1', reply: 'ok' }]);
  // An interrupted turn has no last text: the ack carries none, and the mod tells the person instead.
  bridge.push(line('alex', 'd2', 'and now?'));
  await waitFor(() => claude.last('alex')?.seen.length === 2, 'the second line');
  claude.last('alex').finish('error_during_execution', false);
  await waitFor(() => bridge.of('host.ack').length === 2, 'second ack');
  assert.deepEqual(bridge.of('host.ack')[1], { mind: 'alex', delivery: 'd2' });
  await stopAll();
});

test('the mind is started with the protocol\'s token, the base appended, the plugin and the permissions', async () => {
  process.env.ALMIGHTY_TOKEN = 'secret-host-token';
  process.env.CLAUDE_CODE_EFFORT_LEVEL = 'max';
  const { bridge, claude, stopAll } = await setup({ minds: [info('judge', { model: 'sonnet', effort: 'medium' })] });
  bridge.push(note('judge', 'd1', 'Judge round 1.', { kind: 'mind', name: 'companion-alex' }));
  await waitFor(() => claude.last('judge')?.seen.length === 1, 'note');
  delete process.env.ALMIGHTY_TOKEN;
  delete process.env.CLAUDE_CODE_EFFORT_LEVEL;
  const o = claude.last('judge').options;
  assert.equal(o.model, 'sonnet', 'the mod\'s name as it is: Claude Code resolves it');
  assert.equal(o.effort, 'medium');
  const append = (o.systemPrompt as { append: string }).append;
  assert.ok(append.startsWith('BASE INSTRUCTION\n\nYou are judge.\n\nYour tools: Almighty\'s bridge'), append);
  assert.match(append, /No shell, files or page fetching here: boxes are off/, 'a mind is told why it has no box');
  assert.deepEqual(o.mcpServers, { almighty: { type: 'http', url: `${bridge.url}/mcp`, headers: { authorization: 'Bearer tok-judge' }, alwaysLoad: true, timeout: 120_000 } },
    'its tools are never looked up again after a compaction');
  assert.deepEqual(o.plugins, [{ type: 'local', path: '/opt/plugin', skipMcpDiscovery: true }]);
  // No box here: the bridge's toolset only (fail closed for everyone).
  assert.equal(o.permissionMode, 'dontAsk');
  assert.deepEqual(o.settingSources, []);
  assert.equal(o.strictMcpConfig, true, 'no server but the bridge, the user\'s claude.ai connectors included');
  assert.deepEqual(o.tools, ['Agent', 'TaskStop', 'SendMessage', 'Skill']);
  for (const t of ['Bash', 'Write', 'Edit', 'Read', 'Glob', 'Grep', 'WebFetch', 'WebSearch', 'ScheduleWakeup',
    'RemoteTrigger', 'PushNotification', 'Monitor', 'Artifact', 'SendUserFile', 'AskUserQuestion', 'ListAgents', 'Skill(schedule)'])
    assert.ok(o.disallowedTools!.includes(t), `${t} denied`);
  assert.ok(o.allowedTools!.includes('mcp__almighty__*'));
  assert.equal(o.spawnClaudeCodeProcess, undefined, 'no box: Claude Code runs as the host starts it');
  assert.equal(o.env!.CLAUDE_CODE_HOST_SCHEDULED_RUN, '1');
  assert.equal(o.env!.CLAUDE_CODE_DISABLE_AUTO_MEMORY, '1');
  assert.equal(o.env!.CLAUDE_CODE_DISABLE_CRON, '1');
  assert.equal(o.title, 'judge');
  assert.deepEqual(o.settings, { fallbackModel: ['sonnet', 'opus'], autoCompactWindow: 200_000, crossSessionInbound: 'refuse' });
  assert.equal(o.env!.ALMIGHTY_TOKEN, undefined, 'the host\'s own token never reaches a mind');
  assert.equal(o.env!.CLAUDE_CODE_EFFORT_LEVEL, undefined, 'the shell cannot override the mind\'s effort');
  assert.ok(claude.last('judge').seen[0].text.startsWith('[mind companion-alex · 10:02:15 · delivery d1]'));
  await stopAll();
});

test('a mind with no model gets no model option: Claude Code\'s default applies', async () => {
  const { bridge, claude, stopAll } = await setup({ minds: [info('alex', { model: undefined })] });
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  assert.ok(!('model' in claude.last('alex').options), 'no model key at all');
  await stopAll();
});

test('a model Claude Code refuses is told to the mod at once (not at the third failure), with what to change', async () => {
  const { bridge, claude, stopAll } = await setup({ minds: [info('alex', { model: 'opus-9' })] });
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  claude.last('alex').modelNotFound();
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'failed' && l.mind === 'alex'), 'refusal told', 2000);
  const told = bridge.of('host.limit').find(l => l.reason === 'failed')!;
  assert.match(String(told.detail), /refused the model "opus-9"/);
  assert.deepEqual(bridge.of('host.ack'), [], 'nobody was answered');
  await stopAll();
});

test('stop: interrupt, stopTask for every live task, the stop line after earlier lines, stopped after its turn', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'raid the village'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  const q = claude.last('alex');
  q.setTasks([{ task_id: 't1', description: 'wave spawner' }, { task_id: 't2', description: 'watcher' }]);
  await waitFor(() => bridge.of('host.report').some(r => r.tasks.length === 2), 'task report');
  bridge.push(stop('alex', 's1'), line('alex', 'd2', 'what is running?'));
  await waitFor(() => q.seen.length === 3, 'stop line and the next line');
  assert.equal(q.interrupts, 1);
  assert.deepEqual(q.stopped.sort(), ['t1', 't2']);
  assert.equal(q.seen[1].text,
    '[player Alex · via /gm stop · 10:02:15 · stop s1] Turned off: rule waves, 1 job. Background tasks stopped: wave spawner; watcher.');
  assert.deepEqual(q.seen[1].origin, { kind: 'human' });
  assert.match(q.seen[2].text, /delivery d2/);
  // The interrupted turn read d1: acked. The stop line's turn has not ended: the fence holds.
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack of d1');
  assert.deepEqual(bridge.of('host.stopped'), []);
  q.finish();
  await waitFor(() => bridge.of('host.stopped').length === 1, 'stopped');
  assert.deepEqual(bridge.of('host.stopped'), [{ mind: 'alex', stop: 's1' }]);
  assert.ok(bridge.calls.findIndex(c => c.method === 'host.ack' && c.params.delivery === 'd1')
    < bridge.calls.findIndex(c => c.method === 'host.stopped'));
  await stopAll();
});

test('stop of a mind that never ran is confirmed at once, with no process started', async () => {
  const { bridge, claude, stopAll } = await setup();
  bridge.push(stop('alex', 's9'));
  await waitFor(() => bridge.of('host.stopped').length === 1, 'stopped');
  assert.equal(claude.queries.length, 0);
  await stopAll();
});

test('restart: unacked deliveries come back from the mod, the session resumes by id and hears which tasks ended', async () => {
  const first = await setup();
  first.claude.manual = true;
  first.bridge.push(line('alex', 'd1', 'build a tower'));
  await waitFor(() => first.claude.last('alex')?.seen.length === 1, 'line');
  const q1 = first.claude.last('alex');
  q1.setTasks([{ task_id: 't1', description: 'tower builder' }]);
  await waitFor(() => first.store.s.minds.alex?.tasks.length === 1, 'task saved');
  await first.halt();   // the host dies: no ack for d1
  assert.deepEqual(first.bridge.of('host.ack'), []);

  const bridge = first.bridge;
  bridge.minds = [info('alex', { session_id: q1.sessionId })];
  bridge.redeliver = [line('alex', 'd1', 'build a tower', { redelivered: true, effects: [{ summary: 'build: 12 of 30 layers' }, { summary: 'script: waves, still running as job 4' }] })];
  const callsBefore = bridge.calls.length;
  const second = await setup({ bridge, dir: first.dir });
  second.claude.manual = true;
  await waitFor(() => second.claude.last('alex')?.seen.length === 1, 'redelivery');
  const q2 = second.claude.last('alex');
  await pause(50);
  assert.equal(q2.seen.length, 1, 'the note waits until the line is answered');
  q2.finish();
  await waitFor(() => q2.seen.length === 2, 'the note');
  assert.equal(q2.options.resume, q1.sessionId);
  assert.match(q2.seen[1].text, /^\[host · \d\d:\d\d:\d\d\] The process your conversation runs in ended at about \d\d:\d\d:\d\d \(\d+ s ago\) and has been started again\. Stopped with it, unfinished: tower builder;/);
  assert.deepEqual(q2.seen[1].origin, { kind: 'task-notification', subkind: 'scheduled-trigger', fireReason: 'restart' });
  assert.equal(q2.seen[0].text,
    '[player Alex · via chat · 10:02:15 · delivery d1 · redelivered after a restart; calls made for it before: build: 12 of 30 layers; script: waves, still running as job 4] build a tower');
  // The restarted host reads on from its saved cursor and reports the task set as empty.
  const polls = bridge.calls.slice(callsBefore).filter(c => c.method === 'host.poll');
  assert.equal(polls[0].params.after, 1);
  assert.ok(bridge.calls.slice(callsBefore).some(c => c.method === 'host.report' && c.params.tasks.length === 0));
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack after the resumed turn');
  q2.finish();
  await waitFor(() => second.store.s.minds.alex.lost.length === 0, 'the note was read');
  await second.stopAll();
});

test('restart: a mind cut off in its work is told, also when it had read nothing and had no task; one at rest is not', async () => {
  const first = await setup({ minds: [info('alex'), info('bo')] });
  first.bridge.push(line('bo', 'd1', 'hi'));
  await waitFor(() => first.bridge.of('host.ack').length === 1, 'bo answered');
  await waitFor(() => first.store.s.minds.bo.working === false, 'bo at rest', 3000);
  first.claude.manual = true;
  first.bridge.push(line('alex', 'd2', 'build a tower'));
  await waitFor(() => first.store.s.minds.alex?.working === true, 'alex at work');
  await first.halt();

  const second = await setup({ bridge: first.bridge, dir: first.dir });   // the mod has nothing to hand over again
  await waitFor(() => second.claude.last('alex')?.seen.length === 1, 'told');
  assert.match(second.claude.last('alex').seen[0].text, /started again\. That changed none of your files.* on the Minecraft server itself .* went on, .* a command of your own, bots too, stopped with it\./);
  await waitFor(() => second.store.s.minds.alex.working === false, 'its work is over', 3000);
  assert.equal(second.claude.of('bo').length, 0);
  await second.halt();

  const third = await setup({ bridge: first.bridge, dir: first.dir });
  await pause(150);
  assert.equal(third.claude.queries.length, 0, 'told once');
  await third.stopAll();
});

/** A host whose mind alex answered one line and then runs a background task; halted with it unless told otherwise. */
async function atTask(o: Parameters<typeof setup>[0] = {}) {
  const h = await setup(o);
  h.bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => h.bridge.of('host.ack').length === 1, 'answered');
  h.claude.manual = true;
  const q = h.claude.last('alex');
  q.setTasks([{ task_id: 't1', description: 'tower builder' }]);
  await waitFor(() => h.store.s.minds.alex.tasks.length === 1, 'task saved');
  return { ...h, q };
}
const saidTo = (claude: FakeClaude) => claude.queries.flatMap(q => q.seen).map(x => x.text);

for (const known of [true, false])
  test(`restart: a stop ${known ? 'the host held' : 'that came while it was away'} names what ended, and no note sends the mind on`, async () => {
    const first = await atTask();
    await first.halt();
    if (known) {
      const file = path.join(first.dir, 'host-state.json');
      const s = JSON.parse(fs.readFileSync(file, 'utf8'));
      s.stops['alex/s1'] = { stop: stop('alex', 's1') };
      fs.writeFileSync(file, JSON.stringify(s));
    } else first.bridge.redeliver = [stop('alex', 's1')];
    const second = await setup({ bridge: first.bridge, dir: first.dir });
    await waitFor(() => first.bridge.of('host.stopped').length === 1, 'stopped');
    await pause(100);
    assert.equal(saidTo(second.claude).length, 1);
    assert.match(saidTo(second.claude)[0], /stop s1.*Background tasks stopped: tower builder\./);
    assert.deepEqual(second.store.s.minds.alex.lost, []);
    await second.stopAll();
  });

test('a stop takes back the note that would send the mind on, not one an unanswered line waits for', async () => {
  for (const withLine of [false, true]) {
    const { bridge, claude, q, stopAll } = await atTask();
    if (withLine) { q.setTasks([]); bridge.push(line('alex', 'd2', 'a moat')); await waitFor(() => q.seen.length === 2, 'line'); }
    else q.wakes();
    await pause(20);
    q.apiError();
    await waitFor(() => claude.queries.length && bridge.of('host.report').length, 'refused');
    await pause(50);
    bridge.push(stop('alex', 's1'));
    await waitFor(() => saidTo(claude).some(t => /stop s1/.test(t)), 'stop line', 5000);
    assert.equal(saidTo(claude).filter(t => /Your last turn failed/.test(t)).length, withLine ? 1 : 0);
    q.finish();
    q.finish();
    await waitFor(() => bridge.of('host.stopped').length === 1, 'stopped');
    await stopAll();
  }
});

test('a stop while the process still starts takes the note back: the stop line is all the mind reads', async () => {
  const first = await atTask();
  await first.halt();
  let go = () => {};
  first.bridge.baseWaits = new Promise(r => { go = r; });
  const second = await setup({ bridge: first.bridge, dir: first.dir });
  second.claude.manual = true;
  const m = () => second.host.minds.get('alex')!;
  await waitFor(() => m()?.outstanding.size, 'handed over');
  assert.equal(m().state, 'starting');
  first.bridge.push(stop('alex', 's1'));
  await waitFor(() => [...m().outstanding.values()].some(p => p.kind === 'stop'), 'the stop handed over');
  go();
  await waitFor(() => saidTo(second.claude).length, 'read');
  second.claude.last('alex').finish();
  await waitFor(() => first.bridge.of('host.stopped').length === 1, 'stopped');
  await pause(100);
  assert.equal(second.claude.queries.length, 1, 'no process had to end for it');
  assert.equal(saidTo(second.claude).length, 1);
  assert.match(saidTo(second.claude)[0], /stop s1.*Background tasks stopped: tower builder\./);
  assert.equal(m().hasDue, false);
  await second.stopAll();
});

test('a turn the provider refuses while a stop is on its way is not taken up again', async () => {
  const { bridge, claude, q, host, stopAll } = await atTask();
  q.setTasks([{ task_id: 't1', description: 'a' }, { task_id: 't2', description: 'b' }]);
  const real = q.stopTask.bind(q);
  q.stopTask = async (id: string) => { await pause(2500); return real(id); };
  bridge.push(stop('alex', 's1'));
  await waitFor(() => q.interrupts === 1, 'interrupt');
  await pause(50);
  q.wakes();
  await pause(20);
  q.apiError();
  await waitFor(() => saidTo(claude).some(t => /stop s1/.test(t)), 'stop line', 9000);
  assert.equal(q.seen.length, 2, 'the line of the beginning and the stop');
  q.finish();
  await waitFor(() => bridge.of('host.stopped').length === 1, 'stopped');
  await pause(1300);
  assert.equal(q.seen.length, 2);
  assert.equal(host.minds.get('alex')!.hasDue, false);
  await stopAll();
});

test('refused work waits behind a line of another person and goes on after it, also over a restart', async () => {
  const first = await atTask({ cfg: { model_limit_pause_s: 3600 } });
  first.q.wakes();
  first.q.rateLimited();
  await pause(20);
  first.q.apiError();
  first.bridge.push(line('alex', 'd2', 'how is it going?', { source: { kind: 'player', name: 'Bo' } }));
  await waitFor(() => first.host.minds.get('alex')!.backlog.length === 1 && first.host.minds.get('alex')!.due, 'both wait');
  await first.halt();
  first.bridge.redeliver = [line('alex', 'd2', 'how is it going?', { redelivered: true })];
  const second = await setup({ bridge: first.bridge, dir: first.dir });
  await waitFor(() => saidTo(second.claude).length === 2, 'both');
  assert.match(saidTo(second.claude)[0], /delivery d2/);
  assert.match(saidTo(second.claude)[1], /has been started again/);
  await second.stopAll();
});

test('max_live: a mind whose note waits for its time leaves its place to another', async () => {
  const { bridge, claude, host, q, stopAll } = await atTask({ minds: [info('alex'), info('bo')], cfg: { max_live: 1 } });
  q.wakes();
  host.minds.get('alex')!.failures = 5;   // the next pause: half a minute
  await pause(20);
  q.apiError();
  await waitFor(() => host.minds.get('alex')!.due, 'refused');
  await waitFor(() => !host.minds.get('alex')!.busy, 'rest');
  claude.manual = false;
  bridge.push(line('bo', 'b1', 'hi'));
  await waitFor(() => bridge.of('host.ack').some(a => a.delivery === 'b1'), 'bo answered');
  assert.ok(host.minds.get('alex')!.due, 'and the note still waits');
  await stopAll();
});

test('work the hourly budget stopped is not started again, neither when the budget frees nor by a restart', async () => {
  const clock = handClock();
  const cfg = { budget_usd_per_hour: 0.015 };
  const first = await atTask({ cfg, now: clock.now });
  first.bridge.push(line('alex', 'd2', 'two'));
  await waitFor(() => first.q.seen.length === 2, 'line');
  first.q.finish();   // over the budget: the task is stopped, and its end wakes a turn the relay refuses
  await waitFor(() => first.q.stopped.includes('t1'), 'task stopped');
  first.q.wakes();
  await pause(20);
  first.q.apiError();
  await waitFor(() => first.store.s.minds.alex.working === false, 'at rest', 3000);
  clock.pass(3_700_000);
  await pause(1300);
  assert.equal(first.q.seen.length, 2, 'the budget is free, nothing goes on');
  await first.halt();
  const second = await setup({ bridge: first.bridge, dir: first.dir, cfg, now: clock.now });
  await pause(150);
  assert.equal(second.claude.queries.length, 0);
  await second.stopAll();
});

test('restart: a line the mod hands over again goes first, the note after it, each once', async () => {
  const first = await setup();
  first.claude.manual = true;
  first.bridge.push(line('alex', 'd1', 'a moat'));
  await waitFor(() => first.store.s.minds.alex?.working === true, 'at work');
  await first.halt();
  first.bridge.redeliver = [line('alex', 'd1', 'a moat', { redelivered: true })];
  const second = await setup({ bridge: first.bridge, dir: first.dir });
  await waitFor(() => first.bridge.of('host.ack').length === 1, 'answered');
  await pause(50);
  assert.equal(saidTo(second.claude).length, 2);
  assert.match(saidTo(second.claude)[0], /delivery d1 · redelivered/);
  assert.match(saidTo(second.claude)[1], /has been started again/);
  await second.stopAll();
});

test('a server that restarts as the host does hands its lines over a poll later: they still go before the note', async () => {
  const first = await atTask();
  await first.halt();
  const { bridge } = first;
  bridge.refuse.add('host.poll');
  const [lists, polls] = [bridge.of('host.minds').length, bridge.of('host.poll').length];
  const second = await setup({ bridge, dir: first.dir });
  await waitFor(() => second.host.minds.size && bridge.of('host.minds').length > lists && bridge.of('host.poll').length > polls, 'the poll refused');
  bridge.redeliver = [line('alex', 'd2', 'a moat', { redelivered: true })];
  bridge.refuse.delete('host.poll');
  await waitFor(() => saidTo(second.claude).length === 2, 'both', 6000);
  assert.match(saidTo(second.claude)[0], /delivery d2/);
  await second.stopAll();
});

test('a crash in a turn that a finished task woke: the mind is told and goes on, and a later restart leaves it at rest', async () => {
  const first = await atTask();
  first.q.wakes();
  await pause(20);
  first.claude.manual = false;
  first.q.crash();
  await waitFor(() => first.claude.last('alex').seen.some(x => /ended unexpectedly/.test(x.text)), 'told', 4000);
  await waitFor(() => first.store.s.minds.alex.working === false, 'at rest', 3000);
  await first.halt();
  const second = await setup({ bridge: first.bridge, dir: first.dir });
  await pause(150);
  assert.equal(second.claude.queries.length, 0);
  await second.stopAll();
});

test('a conversation that begins afresh is not told to go on with work it knows nothing of', async () => {
  const first = await atTask();
  await first.halt();
  lostSessions.add(first.q.sessionId);
  const second = await setup({ bridge: first.bridge, dir: first.dir });
  await waitFor(() => second.claude.queries.length === 1 && second.host.minds.get('alex')!.state === 'down', 'not resumed');
  await pause(1300);
  assert.equal(second.claude.queries.length, 1);
  assert.equal(first.bridge.of('host.report').at(-1)!.busy, false, 'nor does the mod wait for it');
  assert.equal(second.store.s.minds.alex.working, false);
  second.bridge.push(line('alex', 'd2', 'hello?'));
  await waitFor(() => first.bridge.of('host.ack').some(a => a.delivery === 'd2'), 'answered', 4000);
  assert.equal(second.claude.last('alex').seen.length, 1);
  await second.stopAll();
});

/** What the mod keeps for a mind (Host.java `limit`, `report`): the limit without an end that its people read, and whether
 * its work stays for whom it was. */
function kept(b: FakeBridge, mind: string) {
  let limit: string | undefined, work = false;
  for (const c of b.calls) {
    if (c.params?.mind !== mind) continue;
    if (c.method === 'host.limit') limit = c.params.reason;
    if (c.method !== 'host.report') continue;
    if (c.params.busy) limit = undefined;
    work = c.params.busy || c.params.tasks.length > 0;
  }
  return { limit, work };
}

test('refused work that waits to go on stays for whom it was, and the mod is not told that the mind runs', async () => {
  const { bridge, q, store, stopAll } = await atTask({ cfg: { model_limit_pause_s: 3600 } });
  const reports = bridge.of('host.report').length;
  q.wakes();
  await waitFor(() => bridge.of('host.report').length > reports, 'its turn reported');
  q.rateLimited();
  await pause(20);
  q.apiError();
  await waitFor(() => bridge.of('host.report').at(-1)!.busy === false, 'the turn is over');
  assert.deepEqual(bridge.of('host.report').at(-1)!.tasks, [{ id: 'waits-to-go-on' }]);
  assert.deepEqual(kept(bridge, 'alex'), { limit: 'model_limit', work: true });
  assert.equal(store.s.minds.alex.working, true);
  await stopAll();
});

test('a limit told before the report of waiting work still holds: no place after a restart, a process that keeps failing', async () => {
  const minds = [info('alex'), info('bo')];
  const first = await setup({ minds });
  first.bridge.push(line('alex', 'd1', 'hi'), line('bo', 'd2', 'hi'));
  await waitFor(() => first.bridge.of('host.ack').length === 2, 'answered');
  for (const n of ['alex', 'bo']) first.claude.last(n).setTasks([{ task_id: n, description: n }]);
  await waitFor(() => first.store.s.minds.alex.tasks.length && first.store.s.minds.bo.tasks.length, 'at work');
  await first.halt();
  const second = await setup({ bridge: first.bridge, dir: first.dir, cfg: { max_live: 1 } });
  second.claude.manual = true;
  first.bridge.push(line('bo', 'd3', 'are you there?'));
  await waitFor(() => second.host.minds.get('bo')?.backlog.length, 'held');
  await pause(timing.restMs + 200);
  assert.equal(second.claude.of('bo').length, 0);
  assert.deepEqual(kept(first.bridge, 'bo'), { limit: 'limit', work: true });
  await second.stopAll();

  const failing = await atTask();
  for (let i = 1; i <= 3; i++) {
    failing.claude.last('alex').crash();
    if (i < 3) await waitFor(() => failing.claude.of('alex').length > i, 'again', 6000);
  }
  await waitFor(() => failing.bridge.of('host.limit').some(l => l.reason === 'failed'), 'failed');
  await pause(timing.restMs + 200);
  assert.deepEqual(kept(failing.bridge, 'alex'), { limit: 'failed', work: true });
  await failing.stopAll();
});

for (const how of ['restart', 'crash'])
  test(`a ${how} right after a stop was read sends nobody on`, async () => {
    const first = await atTask();
    first.bridge.push(stop('alex', 's1'));
    await waitFor(() => first.q.seen.length === 2, 'stop line');
    first.q.finish();
    await waitFor(() => first.bridge.of('host.stopped').length === 1, 'stopped');
    if (how === 'crash') first.q.crash();
    else await first.halt();
    const second = how === 'crash' ? first : await setup({ bridge: first.bridge, dir: first.dir });
    await pause(1500);
    assert.equal(second.claude.queries.length, how === 'crash' ? 1 : 0);
    await second.stopAll();
  });

test('work begun right after a stop was read, before the mind rested, is not forgotten by a restart', async () => {
  const first = await atTask();
  first.bridge.push(stop('alex', 's1'));
  await waitFor(() => first.q.seen.length === 2, 'stop line');
  first.q.finish();
  await waitFor(() => first.bridge.of('host.stopped').length === 1, 'stopped');
  first.bridge.push(line('alex', 'd2', 'a moat then'));
  await waitFor(() => first.q.seen.length === 3, 'the line');
  first.q.setTasks([{ task_id: 't2', description: 'moat digger' }]);
  first.q.finish();
  await waitFor(() => first.bridge.of('host.ack').some(a => a.delivery === 'd2'), 'answered');
  first.q.wakes();
  await waitFor(() => first.store.s.minds.alex.tasks.length === 0, 'the helper is over, its turn runs');
  await first.halt();
  assert.ok(!first.store.s.minds.alex.lost.length);
  const second = await setup({ bridge: first.bridge, dir: first.dir });
  await waitFor(() => saidTo(second.claude).length === 1, 'told');
  assert.match(saidTo(second.claude)[0], /has been started again/);
  await second.stopAll();
});

test('a stop while the retry of a turn that had read the note runs ends that turn, not the process', async () => {
  const { bridge, claude, q, stopAll } = await atTask();
  q.wakes();
  await pause(20);
  q.apiError();
  await waitFor(() => q.seen.length === 2, 'the note', 5000);
  bridge.push(line('alex', 'd2', 'and?'));
  await waitFor(() => q.seen.length === 3, 'the line in its turn');
  await pause(20);
  q.apiError();
  await waitFor(() => q.seen.length === 4, 'the retry', 6000);
  await pause(20);
  bridge.push(stop('alex', 's1'));
  await waitFor(() => saidTo(claude).some(t => /stop s1/.test(t)), 'stop line', 5000);
  assert.equal(claude.queries.length, 1);
  await stopAll();
});

test('the time a mind is told is when a host was last there for it, whatever a host that never reached the server saved', async () => {
  const clock = handClock();
  const first = await atTask({ now: clock.now });
  await first.halt();
  const alive = clock.now();
  clock.pass(600_000);
  first.bridge.refuse.add('host.minds');
  const between = await setup({ bridge: first.bridge, dir: first.dir, now: clock.now });
  await waitFor(() => first.bridge.of('host.minds').length === 2, 'refused');
  await between.halt();
  assert.equal(between.store.s.alive, alive);
  first.bridge.refuse.delete('host.minds');
  clock.pass(600_000);
  const last = await setup({ bridge: first.bridge, dir: first.dir, now: clock.now });
  await waitFor(() => saidTo(last.claude).length === 1, 'told');
  assert.match(saidTo(last.claude)[0], /\(20 min ago\)/);
  await last.stopAll();
});

test('another world: a mind opened under the name of an earlier one does not go on with its conversation', async () => {
  const first = await setup({ minds: [info('alex', { opened: 1 })] });
  first.bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => first.bridge.of('host.session').length === 1, 'session');
  await first.halt();

  // The same world: the session goes on, also when the mod did not hear of it before the end.
  const again = await setup({ bridge: first.bridge, dir: first.dir });
  first.bridge.push(line('alex', 'd2', 'still there?'));
  await waitFor(() => again.claude.last('alex')?.seen.length >= 1, 'line');
  assert.equal(again.claude.last('alex').options.resume, first.claude.last('alex').sessionId);
  await again.halt();

  first.bridge.minds = [info('alex', { opened: 2 })];
  const other = await setup({ bridge: first.bridge, dir: first.dir });
  first.bridge.push(line('alex', 'd3', 'a new map'));
  await waitFor(() => other.claude.last('alex')?.seen.length >= 1, 'line in the new world');
  assert.equal(other.claude.last('alex').options.resume, undefined);
  await other.stopAll();
});

test('another world while the host runs: a line there is read though it carries the id of one read before', async () => {
  const { bridge, claude, stopAll } = await setup({ minds: [info('alex', { opened: 1 })] });
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'read');
  bridge.push({ kind: 'close', mind: 'alex' }, { kind: 'open', ...info('alex', { opened: 2 }) }, line('alex', 'd1', 'a new map'));
  await waitFor(() => claude.last('alex')?.seen.some(s => s.text.includes('a new map')), 'read in the new world too');
  await stopAll();
});

test('back in an earlier world: a mind resumes its session, and what that had cost is not spent again', async () => {
  const first = await setup({ minds: [info('alex', { opened: 1 })] });
  first.bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => first.store.s.minds.alex?.cost_total !== undefined && first.store.s.minds.alex.cost_total > 0, 'a turn paid');
  const session = first.claude.last('alex').sessionId;
  await first.halt();

  first.bridge.minds = [];   // another world: nobody has spoken there yet
  const away = await setup({ bridge: first.bridge, dir: first.dir });
  await waitFor(() => away.store.s.minds.alex === undefined, 'closed there');
  await away.halt();

  first.bridge.minds = [info('alex', { opened: 1, session_id: session })];
  const back = await setup({ bridge: first.bridge, dir: first.dir });
  first.bridge.push(line('alex', 'd2', 'back again'));
  await waitFor(() => first.bridge.of('host.ack').some(x => x.delivery === 'd2'), 'answered');
  assert.equal(back.claude.last('alex').options.resume, session);
  await back.stopAll();
  const spent = first.bridge.of('host.report').reduce((s, r) => s + r.spend_usd, 0);
  assert.ok(Math.abs(spent - 0.02) < 1e-9, `2 turns at 0.01, reported ${spent}`);
});

test('a delivery the mind already holds is not handed over twice; one acked here is acked again', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  bridge.push(line('alex', 'd1', 'hi', { redelivered: true }));
  await new Promise(r => setTimeout(r, 80));
  assert.equal(claude.last('alex').seen.length, 1);
  claude.last('alex').finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack');
  bridge.push(line('alex', 'd1', 'hi', { redelivered: true }));
  await waitFor(() => bridge.of('host.ack').length === 2, 'second ack');
  assert.equal(claude.last('alex').seen.length, 1);
  await stopAll();
});

test('max_live: the least recently used idle mind is parked and resumes by id; with none idle the new one waits', async () => {
  const { bridge, claude, stopAll } = await setup({ cfg: { max_live: 1 }, minds: [info('a'), info('b')] });
  bridge.push(line('a', 'd1', 'one'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'a answered');
  const a1 = claude.last('a');
  bridge.push(line('b', 'd2', 'two'));
  await waitFor(() => bridge.of('host.ack').length === 2, 'b answered');
  assert.ok(a1.closed, 'a parked');
  assert.equal(claude.live().length, 1);
  bridge.push(line('a', 'd3', 'three'));
  await waitFor(() => bridge.of('host.ack').length === 3, 'a again');
  assert.equal(claude.last('a').options.resume, a1.sessionId);
  assert.ok(claude.last('b').closed, 'b parked');

  // A busy mind is never parked: the next one waits for room and the mod hears `limit`.
  claude.manual = true;
  bridge.push(line('a', 'd4', 'long'));
  await waitFor(() => claude.last('a').seen.length === 2, 'a busy');
  bridge.push(line('b', 'd5', 'waiting'));
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'limit' && l.mind === 'b'), 'limit told');
  assert.equal(claude.of('b').length, 1, 'b not started');
  claude.last('a').finish();
  await waitFor(() => claude.of('b').length === 2 && claude.last('b').seen.length === 1, 'b started after a idled');
  assert.equal(claude.live().length, 1);
  await stopAll();
});

test('hourly budget: reached, no new turn starts, background tasks stop, the mod hears budget; a restart keeps the window', async () => {
  const first = await setup({ cfg: { budget_usd_per_hour: 0.015 } });
  const { bridge, claude } = first;
  bridge.push(line('alex', 'd1', 'one'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'first');
  claude.last('alex').setTasks([{ task_id: 't1', description: 'builder' }]);
  await waitFor(() => first.store.s.minds.alex.tasks.length === 1, 'task');
  bridge.push(line('alex', 'd2', 'two'));
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'budget' && !l.mind), 'budget told');
  await waitFor(() => claude.last('alex').stopped.includes('t1'), 'task stopped');
  bridge.push(line('alex', 'd3', 'three'));
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'budget' && l.mind === 'alex'), 'held line told');
  await new Promise(r => setTimeout(r, 50));
  assert.equal(claude.last('alex').seen.length, 2, 'the third line is held');
  const spent = bridge.of('host.report').reduce((s, r) => s + r.spend_usd, 0);
  assert.ok(Math.abs(spent - 0.02) < 1e-9, `spend reported ${spent}`);
  await first.halt();

  const second = await setup({ bridge, dir: first.dir, cfg: { budget_usd_per_hour: 0.015 } });
  bridge.push(line('alex', 'd4', 'four'));
  await new Promise(r => setTimeout(r, 100));
  assert.equal(second.claude.queries.length, 0, 'still over budget after a restart');
  await second.stopAll();
});

/** A clock that stands until the test moves it: a machine that stands still ends no pause by itself. */
function handClock() {
  let at = Date.now();
  return { now: () => at, pass: (ms: number) => { at += ms; } };
}

/** The host has dealt with all that was pushed: it asks for what comes after it. */
const taken = (b: FakeBridge) => waitFor(() => b.of('host.poll').some(p => p.after === b.log.at(-1)!.seq), 'the host took what was pushed');

test('the provider\'s rate limit holds new turns for a while and tells the mod', async () => {
  const clock = handClock();
  const { bridge, claude, stopAll } = await setup({ cfg: { model_limit_pause_s: 0.3 }, now: clock.now });
  bridge.push(line('alex', 'd1', 'one'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'first');
  claude.last('alex').rateLimited();
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'model_limit'), 'model_limit told');
  clock.pass(299);
  bridge.push(line('alex', 'd2', 'two'));
  await taken(bridge);
  assert.equal(claude.last('alex').seen.length, 1, 'held');
  clock.pass(1);
  await waitFor(() => bridge.of('host.ack').length === 2, 'released after the pause', 2000);
  await stopAll();
});

test('an overload is told at Claude Code\'s first retry; the answer it brings ends the pause', async () => {
  const { bridge, claude, stopAll } = await setup({ cfg: { model_limit_pause_s: 60 } });
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'one'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  const q = claude.last('alex');
  for (let attempt = 1; attempt <= 3; attempt++)
    q.says({ type: 'system', subtype: 'api_retry', attempt, max_retries: 10, retry_delay_ms: 500, error_status: 529, error: 'overloaded' });
  const told = () => bridge.of('host.limit').filter(l => l.reason !== 'workspace');
  await waitFor(() => told().length, 'told');
  bridge.push(line('alex', 'd2', 'two'));
  await new Promise(r => setTimeout(r, 50));
  assert.deepEqual(told().map(l => [l.reason, l.mind, l.until]), [['model_limit', 'alex', undefined]], 'once');
  assert.equal(q.seen.length, 1, 'the next line waits');
  q.finish();
  await waitFor(() => q.seen.length === 2, 'it goes in with the answer, not after the minute');
  await stopAll();
});

test('a refused account is told at the first refusal, in words the owner can act on', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'one'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  claude.last('alex').says({ type: 'system', subtype: 'api_retry', attempt: 1, max_retries: 10, retry_delay_ms: 500, error_status: 401, error: 'authentication_failed' });
  const told = () => bridge.of('host.limit').find(l => l.reason === 'failed');
  await waitFor(told, 'told');
  assert.match(told().detail, /refused the account.*sign-in or key/);
  await stopAll();
});

test('a provider limit with a known reset is told with it and holds every turn until then', async () => {
  const clock = handClock();
  const { bridge, claude, stopAll } = await setup({ cfg: { model_limit_pause_s: 0.1 }, now: clock.now });
  bridge.push(line('alex', 'd1', 'one'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'first');
  const until = clock.now() + 600;
  claude.last('alex').rateLimited(until);
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'model_limit'), 'model_limit told');
  assert.equal(bridge.of('host.limit').find(l => l.reason === 'model_limit')!.until, until, 'the mod hears when it lifts');
  clock.pass(599);
  bridge.push(line('alex', 'd2', 'two'));
  await taken(bridge);
  assert.equal(claude.last('alex').seen.length, 1, 'held past the default pause: the reset is the provider\'s word');
  clock.pass(1);
  await waitFor(() => bridge.of('host.ack').length === 2, 'released at the reset', 2000);
  await stopAll();
});

test('every mind a provider limit holds is told its end, not only the one refused', async () => {
  const clock = handClock();
  const { bridge, claude, stopAll } = await setup({ cfg: { model_limit_pause_s: 0.1 }, minds: [info('alex'), info('bea')], now: clock.now });
  bridge.push(line('alex', 'd1', 'one'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'first');
  const until = clock.now() + 600;
  claude.last('alex').rateLimited(until);
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'model_limit'), 'model_limit told');
  bridge.push(line('bea', 'd2', 'two'));
  await waitFor(() => bridge.of('host.limit').some(l => l.mind === 'bea'), 'bea held');
  assert.equal(bridge.of('host.limit').find(l => l.mind === 'bea')!.until, until, 'her people hear the same end');
  await stopAll();
});

test('busy: a turn, a live task, and a task just ended keep the mind busy; it is idle only after all have passed', async () => {
  const settle = timing.restMs;
  timing.restMs = 150;
  try {
    const { bridge, claude, stopAll } = await setup();
    claude.manual = true;
    const busy = () => bridge.of('host.report').filter(r => r.mind === 'alex').at(-1)?.busy;
    bridge.push(line('alex', 'd1', 'build a tower'));
    await waitFor(() => busy() === true, 'the turn is busy');
    const q = claude.last('alex');
    q.setTasks([{ task_id: 't1', description: 'tower builder' }]);
    q.finish();
    await waitFor(() => bridge.of('host.ack').length === 1, 'ack');
    await new Promise(r => setTimeout(r, 300));
    assert.equal(busy(), true, 'the turn ended, its task still runs: busy');
    q.setTasks([]);
    await new Promise(r => setTimeout(r, 50));
    assert.equal(busy(), true, 'a task just ended: its result may still wake a turn');
    await waitFor(() => busy() === false, 'idle once the settle time passed', 2000);
    await stopAll();
  } finally {
    timing.restMs = settle;
  }
});

test('a process that dies is resumed: unanswered lines go again and the mind hears which tasks ended', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'build'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  const q1 = claude.last('alex');
  q1.setTasks([{ task_id: 't1', description: 'castle builder' }]);
  await waitFor(() => bridge.of('host.report').some(r => r.tasks.length === 1), 'task');
  q1.crash();
  await waitFor(() => claude.of('alex').length === 2 && claude.last('alex').seen.length === 1, 'resumed', 4000);
  const q2 = claude.last('alex');
  assert.equal(q2.options.resume, q1.sessionId);
  assert.match(q2.seen[0].text, /delivery d1 · handed over again: the process ended while you were on it; what you did for it stands above\] build$/);
  q2.finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack');
  await waitFor(() => q2.seen.length === 2, 'the note');
  assert.match(q2.seen[1].text, /ended unexpectedly.*castle builder/);
  await stopAll();
});

test('what the mind has not read when its process ends is told to it once: what it read, what works again and what it stopped is not', async () => {
  const { bridge, claude, store, stopAll } = await setup();
  claude.manual = true;
  const q = () => claude.last('alex');
  const unread = () => store.mind('alex').unread?.map(t => t.id) ?? [];
  const task = (id: string) => ({ task_id: id, description: `the ${id}` });
  bridge.push(line('alex', 'd1', 'build'));
  await waitFor(() => q()?.seen.length === 1, 'line');
  q().setTasks([task('wall'), task('moat'), task('gate')]);
  q().setTasks([task('moat'), task('gate')]);
  await waitFor(() => unread().join() === 'wall', 'the wall finished');
  // The turn that ran may have read it or not; one that begins after it has it in front of it, though the mind never rests.
  q().finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'the turn\'s end');
  assert.deepEqual(unread(), ['wall']);
  bridge.push(line('alex', 'd2', 'and?'));
  await waitFor(() => q().seen.length === 2, 'line 2');
  q().finish();
  await waitFor(() => unread().length === 0, 'the wall read');
  // Finished and at work again, then finished for good; the gate is stopped.
  q().setTasks([task('gate')]);
  await waitFor(() => unread().join() === 'moat', 'the moat finished');
  q().setTasks([task('gate'), task('moat')]);
  await waitFor(() => unread().length === 0, 'the moat works again');
  q().setTasks([task('moat')], 'stopped');
  q().setTasks([]);
  await waitFor(() => unread().join() === 'moat', 'only the moat');
  bridge.push(line('alex', 'd3', 'so?'));
  await waitFor(() => q().seen.length === 3, 'line 3');
  q().setTasks([task('tower')]);
  const first = q();
  first.crash();
  await waitFor(() => q() !== first && q().seen.length === 1, 'resumed', 4000);
  // The next process ends too before the note is read: the note is made anew with what it took.
  q().setTasks([task('roof')]);
  await waitFor(() => store.mind('alex').tasks.length === 1, 'the roof');
  const second = q();
  second.crash();
  await waitFor(() => q() !== second && q().seen.length === 1, 'resumed again', 6000);
  q().finish();
  await waitFor(() => q().seen.length === 2, 'the note');
  const note = q().seen[1].text;
  assert.match(note, /Finished before that, though you may not have read its result: the moat \(moat\);.* Stopped with it, unfinished: the tower; the roof;/);
  assert.doesNotMatch(note, /wall|gate|DONE-REPORT|d99/);
  // Stopped in the note's own turn, and the process ends before that turn does: no note names it again.
  q().setTasks([task('tower')]);
  q().setTasks([], 'stopped');
  await waitFor(() => store.mind('alex').lost.every(t => t.id !== 'tower'), 'the tower given up');
  const third = q();
  third.crash();
  await waitFor(() => q() !== third && q().seen.length === 1, 'resumed a third time', 9000);
  assert.match(q().seen[0].text, /the roof/);
  assert.doesNotMatch(q().seen[0].text, /tower/);
  q().finish();
  await waitFor(() => store.mind('alex').lost.length === 0, 'told');
  await stopAll();
});

test('a session Claude Code cannot resume starts fresh', async () => {
  lostSessions.add('gone-1');
  const { bridge, claude, stopAll } = await setup({ minds: [info('alex', { session_id: 'gone-1' })] });
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered', 4000);
  assert.equal(claude.of('alex')[0].options.resume, 'gone-1');
  assert.equal(claude.last('alex').options.resume, undefined);
  assert.ok(bridge.of('host.session').some(s => s.session_id === claude.last('alex').sessionId));
  await stopAll();
});

test('set changes the brief: the idle process restarts with the new one; close ends the mind', async () => {
  const { bridge, claude, store, stopAll } = await setup();
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  const q1 = claude.last('alex');
  bridge.push({ kind: 'set', mind: 'alex', brief: 'You are a bard.' });
  await waitFor(() => q1.closed, 'restarted when idle');
  bridge.push(line('alex', 'd2', 'sing'));
  await waitFor(() => bridge.of('host.ack').length === 2, 'answered again');
  const q2 = claude.last('alex');
  assert.ok((q2.options.systemPrompt as { append: string }).append.startsWith('BASE INSTRUCTION\n\nYou are a bard.\n\nYour tools:'));
  assert.equal(q2.options.resume, q1.sessionId);
  bridge.push({ kind: 'close', mind: 'alex' });
  await waitFor(() => q2.closed && !store.s.minds.alex, 'closed');
  await stopAll();
});

test('spend is reported as differences of the session total, across a park and resume', async () => {
  const { bridge, stopAll } = await setup({ cfg: { max_live: 1 }, minds: [info('a'), info('b')] });
  for (const [m, d] of [['a', 'd1'], ['b', 'd2'], ['a', 'd3'], ['a', 'd4']]) {
    bridge.push(line(m, d, 'x'));
    await waitFor(() => bridge.of('host.ack').some(x => x.delivery === d), d);
  }
  const spent = () => bridge.of('host.report').reduce((s, r) => s + r.spend_usd, 0);
  await waitFor(() => Math.abs(spent() - 0.04) < 1e-9, '4 turns at 0.01');
  await stopAll();
});

test('a zeroed result (a failed start) acks nothing; the line goes again when the process is back', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  claude.last('alex').zeroed();
  await waitFor(() => claude.of('alex').length === 2 && claude.last('alex').seen.length === 1, 'restarted', 4000);
  assert.deepEqual(bridge.of('host.ack'), [], 'nothing acked by the zeroed result');
  assert.equal(bridge.of('host.report').reduce((s, r) => s + r.spend_usd, 0), 0, 'no spend from it');
  claude.last('alex').finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack');
  await stopAll();
});

test('an empty result with no turn (Claude Code after a resume) acks nothing; the real turn acks the line', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  claude.last('alex').emptyResult();
  await new Promise(r => setTimeout(r, 50));
  assert.deepEqual(bridge.of('host.ack'), [], 'nothing acked before a model turn ran (live check 5)');
  claude.last('alex').finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'acked by the real turn');
  await stopAll();
});

test('a Claude Code that does not say what becomes of messages: the list in each result says it, and the host\'s log why', async () => {
  const { bridge, claude, dir, stopAll } = await setup();
  claude.frames = false;
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'the line');
  const q = claude.last('alex');
  q.apiError();
  await waitFor(() => q.seen.length === 2, 'the retry note', 4000);
  assert.deepEqual(bridge.of('host.ack'), [], 'a refused turn answered nobody');
  q.finish();
  await waitFor(() => bridge.of('host.ack').some(a => a.delivery === 'd1'), 'the retried line');
  bridge.push(line('alex', 'd2', 'raid'));
  await waitFor(() => q.seen.length === 3, 'the next line');
  bridge.push(stop('alex', 's1'));
  await waitFor(() => q.seen.length === 4, 'the stop line');
  bridge.push({ kind: 'set', mind: 'alex', brief: 'You are a bard.' });
  q.finish();
  await waitFor(() => bridge.of('host.stopped').length === 1, 'the stop is confirmed');
  await waitFor(() => q.closed, 'the new brief applies');
  await stopAll();
  assert.match(fs.readFileSync(path.join(dir, 'host.jsonl'), 'utf8'), /"kind":"no_message_frames","mind":"alex"/);
});

test('a mind parked by the end of its turn rests, for the mod too', async () => {
  const { bridge, claude, host, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.report').some(r => r.busy), 'at work');
  bridge.push({ kind: 'set', mind: 'alex', brief: 'You are a bard.' });
  await waitFor(() => host.minds.get('alex')!.needsRestart, 'the new brief');
  claude.last('alex').finish();
  await waitFor(() => claude.last('alex').closed, 'parked');
  await waitFor(() => bridge.of('host.report').at(-1)!.busy === false, 'the mod hears of the rest');
  await stopAll();
});

test('a restart waits for the turn that a finished background task wakes', async () => {
  const { bridge, claude, host, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'start a worker'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  const q = claude.last('alex');
  q.setTasks([{ task_id: 't1', description: 'worker' }]);
  q.finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'the first turn');
  bridge.push({ kind: 'set', mind: 'alex', brief: 'You are a bard.' });
  await waitFor(() => host.minds.get('alex')!.needsRestart, 'the new brief');
  q.wakes();
  await new Promise(r => setTimeout(r, 100));
  assert.ok(!q.closed, 'the woken turn tells of the finished work');
  q.finish();
  await waitFor(() => q.closed, 'then it restarts');
  await stopAll();
});

test('what Claude Code says about a refused call or a failed hook goes to the host\'s log', async () => {
  const { bridge, claude, dir, stopAll } = await setup();
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack');
  claude.last('alex').says({ type: 'system', subtype: 'permission_denied', tool_name: 'Read', message: 'denied here' });
  claude.last('alex').says({ type: 'system', subtype: 'hook_response', hook_name: 'h', outcome: 'success', output: 'fine', stderr: '' });
  // Of a newer Claude Code, which may shape them otherwise: a log line never ends the mind.
  for (const m of [{ subtype: 'notification' }, { subtype: 'informational' }, { subtype: 'hook_response', outcome: 'error' }]) claude.last('alex').says({ type: 'system', ...m });
  bridge.push(line('alex', 'd2', 'still there?'));
  await waitFor(() => bridge.of('host.ack').length === 2, 'the mind lives');
  assert.equal(claude.of('alex').length, 1);
  await new Promise(res => setTimeout(res, 30));
  await stopAll();
  const said = fs.readFileSync(path.join(dir, 'host.jsonl'), 'utf8').split('\n').filter(l => l.includes('"kind":"claude_code"')).map(l => JSON.parse(l));
  assert.deepEqual(said.slice(0, 1).map(({ t: _, kind: _k, ...x }) => x), [{ mind: 'alex', what: 'permission_denied', tool: 'Read', text: 'denied here' }]);
});

test('after a restart the host says of every mind whether it works, also of one that lost nothing', async () => {
  const first = await setup({ minds: [info('alex'), info('sam')] });
  await waitFor(() => first.bridge.of('host.report').length === 2, 'the first start');
  await first.halt();
  first.bridge.calls.length = 0;
  const { bridge, stopAll } = await setup({ bridge: first.bridge, dir: first.dir });
  await waitFor(() => bridge.of('host.report').length === 2, 'a report for each mind');
  assert.deepEqual(bridge.of('host.report').map(c => [c.mind, c.busy, c.tasks]).sort(), [['alex', false, []], ['sam', false, []]]);
  await stopAll();
});

test('a turn that fails at the provider acks nothing; after a pause a bare retry starts the turn, the line is not sent again', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  const q = claude.last('alex');
  // Claude Code keeps a refused turn's message in the session; each retry that re-sent it added a copy.
  for (let i = 1; i <= 3; i++) {
    q.apiError();
    await waitFor(() => q.seen.length === 1 + i, `retry ${i}`, 8000);
  }
  assert.deepEqual(bridge.of('host.ack'), []);
  assert.equal(q.seen.filter(s => s.text === q.seen[0].text).length, 1, 'the person\'s line reached the session once');
  assert.ok(q.seen.slice(1).every(s => s.text.includes('failed at the model provider')), 'each retry is the host\'s bare note');
  q.finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'ack after the answered turn');
  assert.deepEqual(bridge.of('host.ack').map(a => [a.delivery, a.reply]), [['d1', 'ok']],
    'the answered turn acks the line it held, with its text: the retry note is no second reader');
  await stopAll();
});

test('stop is confirmed only once everything handed over before it was read too', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  claude.lateInterrupt = true;   // the interrupted turn goes on; a note waits in Claude Code's queue (still_queued)
  bridge.push(line('alex', 'd1', 'raid'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  const q = claude.last('alex');
  q.lastStep = true;
  bridge.push(note('alex', 'd2', 'Wave 2 is due.'));
  await waitFor(() => q.seen.length === 2, 'note handed over');
  q.lastStep = false;
  bridge.push(stop('alex', 's1'));
  await waitFor(() => q.seen.length === 3, 'stop line');
  q.finish();   // reads d1 and the stop line; the note is still queued
  await waitFor(() => bridge.of('host.ack').length === 1, 'd1 acked');
  await new Promise(r => setTimeout(r, 80));
  assert.deepEqual(bridge.of('host.stopped'), [], 'not confirmed while d2 is unread');
  q.finish();   // the note's turn
  await waitFor(() => bridge.of('host.stopped').length === 1, 'stopped after d2 was read');
  assert.deepEqual(acks(bridge).map(a => a.delivery), ['d1', 'd2']);
  await stopAll();
});

test('a stop survives a host restart, and host.stopped is retried until the mod accepts it', async () => {
  const first = await setup();
  first.claude.manual = true;
  first.bridge.push(line('alex', 'd1', 'raid'));
  await waitFor(() => first.claude.last('alex')?.seen.length === 1, 'line');
  first.bridge.push(stop('alex', 's1'));
  await waitFor(() => first.claude.last('alex').seen.length === 2, 'stop line');
  await first.halt();   // the stop line's turn never ended
  const saved = JSON.parse(fs.readFileSync(path.join(first.dir, 'host-state.json'), 'utf8'));
  assert.ok(saved.stops['alex/s1'], 'the stop is in the state file');

  const bridge = first.bridge;
  bridge.minds = [info('alex', { session_id: first.claude.last('alex').sessionId })];
  bridge.refuse.add('host.stopped');
  const second = await setup({ bridge, dir: first.dir });
  second.claude.manual = true;
  await waitFor(() => second.claude.last('alex')?.seen.some(s => /stop s1/.test(s.text)), 'stop line handed over again');
  second.claude.last('alex').finish();
  await waitFor(() => bridge.of('host.stopped').length >= 2, 'refused, retried', 4000);
  bridge.refuse.delete('host.stopped');
  await waitFor(() => !second.store.s.stops['alex/s1'], 'accepted and forgotten', 5000);
  await second.stopAll();
});

test('a stop Claude Code does not answer ends the process; the resumed session reads the stop line', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'raid'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  const q1 = claude.last('alex');
  q1.setTasks([{ task_id: 't1', description: 'waves' }, { task_id: 't0', description: 'the arena' }]);
  q1.setTasks([{ task_id: 't1', description: 'waves' }]);
  await waitFor(() => bridge.of('host.report').some(r => r.tasks.length === 1), 'task');
  claude.hangControl = true;
  bridge.push(stop('alex', 's1'));
  await waitFor(() => q1.closed, 'process ended', 8000);
  claude.hangControl = false;
  await waitFor(() => claude.of('alex').length === 2 && claude.last('alex').seen.length === 2, 'resumed', 4000);
  const q2 = claude.last('alex');
  assert.equal(q2.options.resume, q1.sessionId);
  assert.match(q2.seen[0].text, /delivery d1/);
  assert.match(q2.seen[1].text, /stop s1.*Background tasks stopped: waves\. Finished before that, though you may not have read its result: the arena\.$/);
  assert.doesNotMatch(q2.seen[1].text, /DONE-REPORT|d99/);
  q2.finish();
  await waitFor(() => bridge.of('host.stopped').length === 1, 'stopped');
  await stopAll();
});

test('after the bridge was unreachable a session gets a new connection and goes on; another base instruction restarts it', async () => {
  const { bridge, claude, stopAll } = await setup();
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  const q = claude.last('alex');
  await bridge.gap();
  await waitFor(() => q.live.length === 1, 'reconnected');
  assert.deepEqual(q.live, [['reconnect', 'almighty']]);
  assert.ok(!q.closed);
  bridge.base = 'ANOTHER BASE';
  await bridge.gap();
  await waitFor(() => q.closed, 'restarted');
  assert.equal(q.live.length, 1);
  await stopAll();
});

test('a new connection to the bridge waits for the mind\'s background work: it would cut the calls that run', async () => {
  const { bridge, claude, stopAll } = await setup();
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  const q = claude.last('alex');
  q.setTasks([{ task_id: 'a1', description: 'a build' }]);
  await bridge.gap();
  await new Promise(r => setTimeout(r, 100));
  assert.deepEqual(q.live, []);
  q.setTasks([]);
  await waitFor(() => q.live.length === 1, 'reconnected at rest');
  await stopAll();
});

test('a new model, effort or token reaches the running session, also while a task runs; what it refuses, a restart does', async () => {
  const { bridge, claude, stopAll } = await setup();
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  const q = claude.last('alex');
  q.setTasks([{ task_id: 't1', description: 'tower' }]);
  bridge.push({ kind: 'set', mind: 'alex', model: 'sonnet', effort: 'high', token: 'tok-2' });
  await waitFor(() => q.live.length === 3, 'applied');
  assert.deepEqual(q.live.slice(0, 2), [['model', 'sonnet'], ['settings', { effortLevel: 'high' }]]);
  assert.equal((q.live[2][1] as any).almighty.headers.authorization, 'Bearer tok-2');
  assert.ok(!q.closed, 'the task goes on');
  claude.refuseLive = true;
  bridge.push({ kind: 'set', mind: 'alex', model: 'haiku' });
  await new Promise(r => setTimeout(r, 50));
  assert.ok(!q.closed, 'a restart waits for the task');
  q.setTasks([]);
  await waitFor(() => q.closed, 'restarted once idle');
  await stopAll();
});

test('a failed connection to the bridge with a new token is not taken for a good one', async () => {
  const { bridge, claude, stopAll } = await setup();
  claude.mcpErrors = { almighty: '401' };
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  bridge.push({ kind: 'set', mind: 'alex', token: 'tok-2' });
  await waitFor(() => claude.last('alex').closed, 'a new process connects');
  await stopAll();
});

test('another base instruction reaches a mind that was started with the old one, also when a newer mind read it first', async () => {
  const { bridge, claude, stopAll } = await setup({ minds: [info('alex'), info('sam')] });
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  bridge.base = 'ANOTHER BASE';
  bridge.push(line('sam', 'd2', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 2, 'the other mind');
  await bridge.gap();
  await waitFor(() => claude.last('alex').closed, 'restarted');
  assert.ok(!claude.last('sam').closed, 'it has the new one');
  await stopAll();
});

test('a new mind under a closed one\'s name is told of its missing model too', async () => {
  const { bridge, claude, stopAll } = await setup();
  const refused = () => bridge.of('host.limit').filter(l => l.reason === 'failed').length;
  claude.manual = true;
  for (const n of [1, 2]) {
    bridge.push(line('alex', `d${n}`, 'hi'));
    await waitFor(() => claude.of('alex').length === n && claude.last('alex').seen.length, 'line');
    claude.last('alex').modelNotFound();
    await waitFor(() => refused() === n, `told ${n}`);
    if (n === 1) bridge.push({ kind: 'close', mind: 'alex' } as never, { kind: 'open', ...info('alex') } as never);
  }
  await stopAll();
});

test('a stopped turn is no answer of the provider: the pause goes on', async () => {
  const { bridge, claude, stopAll } = await setup({ cfg: { model_limit_pause_s: 60 }, minds: [info('alex'), info('sam')] });
  claude.manual = true;
  bridge.push(line('alex', 'd1', 'one'));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  claude.last('alex').says({ type: 'system', subtype: 'api_retry', attempt: 1, max_retries: 10, retry_delay_ms: 500, error_status: 529, error: 'overloaded' });
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'model_limit'), 'told');
  bridge.push(line('sam', 'd2', 'two'), stop('alex', 's1'));
  await waitFor(() => claude.last('alex').interrupts === 1, 'interrupted');
  await new Promise(r => setTimeout(r, 100));
  assert.equal(claude.of('sam').length, 0, 'held');
  await stopAll();
});

/** A mind in a turn on its first line, driven by hand. */
async function working() {
  const t = await setup();
  t.claude.manual = true;
  t.bridge.push(line('alex', 'd1', 'build a tower'));
  await waitFor(() => t.claude.last('alex')?.seen.length === 1, 'first line');
  return { ...t, q: t.claude.last('alex') };
}
const pause = (ms = 30) => new Promise(r => setTimeout(r, ms));

test('one line, one answer: a line the running turn does not read cuts nothing and waits for the next turn', async () => {
  const { bridge, claude, q, stopAll } = await working();
  q.lastStep = true;
  bridge.push(line('alex', 'd2', 'what time is it?'));
  await waitFor(() => q.seen.length === 2, 'handed to Claude Code\'s own queue');
  assert.equal(q.seen[1].priority, 'next');
  bridge.push(line('alex', 'd2', 'what time is it?', { redelivered: true }));
  await pause(100);
  assert.ok(q.turn && !q.interrupts, 'the work goes on');
  assert.deepEqual(bridge.of('host.ack'), []);
  q.finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'the work');
  q.finish();
  await waitFor(() => bridge.of('host.ack').length === 2, 'the line');
  await pause(100);
  assert.deepEqual(acks(bridge).map(a => a.delivery), ['d1', 'd2']);
  assert.equal(q.seen.length, 2, 'the line went in once');
  assert.equal(claude.queries.length, 1, 'to one conversation');
  await stopAll();
});

test('background work that ends with a stopped box is told to the conversation, once', async () => {
  const { bridge, claude, host, q, stopAll } = await working();
  q.setTasks([{ task_id: 't1', description: 'digging the moat' }]);
  q.finish();
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  host.minds.get('alex')!.kill();
  bridge.push(line('alex', 'd2', 'how is my moat?'));
  const told = () => claude.queries.flatMap(x => x.seen).filter(s => /The host ended the process .* unfinished: digging the moat;/.test(s.text)).length;
  await waitFor(() => claude.queries.length === 2 && claude.last('alex').seen.length === 1, 'the line');
  claude.last('alex').finish();
  await waitFor(told, 'told');
  await pause(100);
  assert.equal(told(), 1);
  await stopAll();
});

test('more messages in one turn than its result can name are all acked, and the mind is idle again', async () => {
  const { bridge, host, q, stopAll } = await working();
  const id = q.tool('Bash');
  bridge.push(...Array.from({ length: 80 }, (_, i) => note('alex', `n${i}`, 'tick')));
  await waitFor(() => q.seen.length === 81, 'all handed over');
  q.toolEnds(id);
  await pause();
  q.lastStep = true;
  bridge.push(note('alex', 'late', 'tick'));
  await waitFor(() => q.seen.length === 82, 'one after the last boundary');
  q.finish();
  await waitFor(() => bridge.of('host.ack').length === 81, 'all that was read');
  await pause(50);
  assert.ok(!acks(bridge).some(a => a.delivery === 'late'), 'not the one still queued');
  q.finish();
  await waitFor(() => host.minds.get('alex')!.idle, 'nothing left behind');
  await stopAll();
});

// ---- boxes ----------------------------------------------------------------------------------------------------------

/** A box that is not one: records what the host asked of it (the real one is covered in box.test.ts). */
function fakeBoxes() {
  const starts: BoxStart[] = [];
  const boxes: Boxes = {
    ok: true,
    auth: { upstream: 'http://127.0.0.1:9', own: {}, headers: { 'x-api-key': 'k' }, mode: 'ANTHROPIC_API_KEY' },
    spawner: b => { starts.push(b); return () => { throw new Error('not started in tests'); }; },
  };
  return { boxes, starts };
}

test('powers taken away while the relay starts are taken away', async () => {
  const { boxes } = fakeBoxes();
  const start = Relay.prototype.start;
  Relay.prototype.start = async function () { await new Promise(r => setTimeout(r, 200)); return start.call(this); };
  try {
    const { bridge, claude, host, stopAll } = await setup({ boxes, minds: [info('alex', { powers: ['workspace', 'web'] })] });
    bridge.push(line('alex', 'd1', 'hi'));
    await waitFor(() => host.minds.get('alex')?.state === 'starting', 'the start');
    bridge.push({ kind: 'set', mind: 'alex', powers: [] });
    await waitFor(() => claude.last('alex'), 'started');
    assert.deepEqual(claude.last('alex').options.tools, ['Agent', 'TaskStop', 'SendMessage', 'Skill']);
    await stopAll();
  } finally {
    Relay.prototype.start = start;
  }
});

test('with a box: workspace gives the full toolset inside it, the relay as its door; web adds the web tools', async () => {
  const { boxes, starts } = fakeBoxes();
  const { bridge, claude, stopAll } = await setup({ boxes, minds: [info('full', { powers: ['workspace', 'web'] }), info('quiet', { powers: ['workspace'] }), info('guest', { powers: ['web'] })] });
  bridge.push(line('full', 'd1', 'hi'), line('quiet', 'd2', 'hi'), line('guest', 'd3', 'hi'));
  await waitFor(() => claude.last('full') && claude.last('quiet') && claude.last('guest'), 'three starts');
  const full = claude.last('full').options;
  assert.deepEqual(full.tools, { type: 'preset', preset: 'claude_code' });
  assert.equal(full.permissionMode, 'bypassPermissions');
  assert.equal(full.allowDangerouslySkipPermissions, true);
  assert.ok(!full.disallowedTools!.includes('WebFetch') && !full.disallowedTools!.includes('Bash'));
  assert.equal(full.env!.CLAUDE_CODE_DISABLE_CRON, '1');
  for (const t of ['ScheduleWakeup', 'RemoteTrigger', 'PushNotification', 'Artifact', 'SendUserFile', 'AskUserQuestion'])
    assert.ok(full.disallowedTools!.includes(t), `${t} denied`);
  assert.equal(typeof full.spawnClaudeCodeProcess, 'function', 'Claude Code starts inside the box');
  const s = starts.find(b => path.basename(b.dirs.root).startsWith('full.'))!;
  assert.deepEqual(s.web, { open: true, domains: [] });
  assert.deepEqual(full.mcpServers, { almighty: { type: 'http', url: `http://127.0.0.1:${s.relayPort}/mcp`, headers: { authorization: `Bearer ${s.relayKey}` }, alwaysLoad: true, timeout: 120_000 } },
    'the box holds only its relay\'s key, never the mind\'s token');
  assert.notEqual(s.relayKey, 'tok-full');
  assert.equal(full.env!.ALMIGHTY_TOKEN, undefined);
  assert.equal(full.env!.ANTHROPIC_API_KEY, undefined, 'the host passes no credential; the box gets a dummy');
  assert.match((full.systemPrompt as { append: string }).append, /full toolset in a box of your own/);
  assert.match((full.systemPrompt as { append: string }).append, /`gm <tool> '<json>'` calls the same tools/, 'the shell speaks the tools\' own names and arguments, never raw /rpc methods');
  assert.equal(full.cwd, s.dirs.work);
  const quiet = claude.last('quiet').options;
  assert.deepEqual(quiet.tools, { type: 'preset', preset: 'claude_code' });
  assert.ok(quiet.disallowedTools!.includes('WebFetch') && quiet.disallowedTools!.includes('WebSearch'), 'no web without web');
  assert.deepEqual(starts.find(b => path.basename(b.dirs.root).startsWith('quiet.'))!.web, { open: false, domains: [] });
  // web without workspace: boxed, but the bridge's toolset and web search only.
  const guest = claude.last('guest').options;
  assert.deepEqual(guest.tools, ['Agent', 'TaskStop', 'SendMessage', 'Skill', 'WebSearch']);
  assert.ok(guest.disallowedTools!.includes('Bash') && guest.disallowedTools!.includes('WebFetch'));
  assert.equal(typeof guest.spawnClaudeCodeProcess, 'function', 'every mind runs boxed where boxes work');
  assert.ok(starts.every(b => b.relayPort > 0) && new Set(starts.map(b => b.relayPort)).size === 3, 'one relay per mind');
  await stopAll();
});

test('over the disk cap the box stops once and the mind is told once; only growth stops it again', async () => {
  const { boxes } = fakeBoxes();
  const { bridge, claude, host, store, stopAll } = await setup({ boxes, cfg: { workspace: { ...defaults().workspace, disk_mb: 1 } },
    minds: [info('full', { powers: ['workspace'] })] });
  const watch = () => (host as unknown as { watchDisk(): void }).watchDisk();
  const notices = () => claude.of('full').flatMap(q => q.seen).filter(s => s.text.includes('over its cap')).length;
  const stops = () => bridge.of('host.limit').filter(l => l.reason === 'workspace' && l.detail).length;
  bridge.push(line('full', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'first turn');
  const big = path.join(store.dirs('full').work, 'big');
  fs.writeFileSync(big, Buffer.alloc(2 << 20, 1));
  watch();
  await waitFor(() => notices() === 1 && stops() === 1, 'stopped and told');
  await waitFor(() => claude.last('full') && !claude.last('full').turn, 'the notice turn ended');
  // Claude Code's own transcript grows with every turn: that is not the mind filling its folder.
  fs.mkdirSync(store.dirs('full').claude, { recursive: true });
  fs.writeFileSync(path.join(store.dirs('full').claude, 'transcript.jsonl'), Buffer.alloc(200 << 10, 1));
  watch();
  await new Promise(r => setTimeout(r, 100));
  assert.equal(notices(), 1, 'stopping again frees nothing: no second notice, no paid turn per minute');
  assert.equal(stops(), 1);
  fs.writeFileSync(big, Buffer.alloc(4 << 20, 1));
  watch();
  await waitFor(() => notices() === 2 && stops() === 2, 'it grew: stopped and told again');
  await waitFor(() => claude.last('full') && !claude.last('full').turn, 'the second notice turn ended');
  fs.rmSync(big);
  watch();
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'workspace' && l.mind === 'full' && !l.detail), 'back under the cap: the limit clears');
  await stopAll();
});

test('no box: fail closed for everyone, told once; isolation none gives the full toolset only to engine', async () => {
  const { bridge, claude, stopAll } = await setup({ boxes: { ok: false, reason: 'bubblewrap (bwrap) not found: install it' },
    minds: [info('owner', { powers: ['workspace', 'web', 'engine'] })] });
  bridge.push(line('owner', 'd1', 'hi'));
  await waitFor(() => claude.last('owner'), 'start');
  const o = claude.last('owner').options;
  assert.deepEqual(o.tools, ['Agent', 'TaskStop', 'SendMessage', 'Skill', 'WebSearch'], 'even the owner\'s mind');
  await waitFor(() => bridge.of('host.limit').some(l => l.reason === 'workspace'), 'limit');
  assert.deepEqual(bridge.of('host.limit').filter(l => l.reason === 'workspace'), [{ reason: 'workspace', detail: 'bubblewrap (bwrap) not found: install it' }]);
  await stopAll();
  const open = await setup({ cfg: { isolation: 'none' }, boxes: { ok: false, reason: 'isolation = "none"' },
    minds: [info('engine', { powers: ['workspace', 'engine'] }), info('member', { powers: ['workspace', 'web'] })] });
  open.bridge.push(line('engine', 'd1', 'hi'), line('member', 'd2', 'hi'));
  await waitFor(() => open.claude.last('engine') && open.claude.last('member'), 'starts');
  assert.deepEqual(open.claude.last('engine').options.tools, { type: 'preset', preset: 'claude_code' });
  assert.equal(open.claude.last('engine').options.spawnClaudeCodeProcess, undefined);
  assert.deepEqual(open.claude.last('member').options.tools, ['Agent', 'TaskStop', 'SendMessage', 'Skill', 'WebSearch']);
  assert.ok(!open.bridge.of('host.limit').some(l => l.reason === 'workspace'), 'the owner chose no boxes: nothing to tell');
  await open.stopAll();
});

test('new powers restart the mind once idle in its new shape; egress is reported; closing removes the workspace', async () => {
  const { boxes, starts } = fakeBoxes();
  const { bridge, claude, dir, store, stopAll } = await setup({ boxes, minds: [info('alex', { powers: ['workspace', 'web'] })] });
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'first turn');
  const eg = (host: string, allowed: boolean): Egress => ({ host, port: 443, allowed });
  starts[0].onEgress(eg('pypi.org', true));
  starts[0].onEgress(eg('pypi.org', true));
  starts[0].onEgress(eg('10.0.0.5', false));
  bridge.push({ kind: 'set', mind: 'alex', powers: ['workspace'] }, line('alex', 'd2', 'again'));
  await waitFor(() => claude.of('alex').length === 2, 'restart');
  assert.ok(claude.last('alex').options.disallowedTools!.includes('WebFetch'), 'the web went with the power');
  await waitFor(() => bridge.of('host.report').some(r => r.egress), 'egress report');
  assert.deepEqual(bridge.of('host.report').find(r => r.egress).egress,
    [{ host: 'pypi.org', allowed: 2, denied: 0 }, { host: '10.0.0.5', allowed: 0, denied: 1 }]);
  const { root } = store.dirs('alex');
  fs.writeFileSync(path.join(root, 'work', 'x.txt'), 'x');
  fs.mkdirSync(path.join(root, 'claude', 'projects', 'w'), { recursive: true });
  fs.writeFileSync(path.join(root, 'claude', 'projects', 'w', 's1.jsonl'), 'said');
  // The box may leave folders nobody can write into: neither the move nor the removal stops at them.
  fs.mkdirSync(path.join(root, 'work', 'shut', 'in'), { recursive: true });
  fs.chmodSync(path.join(root, 'work', 'shut'), 0o500);
  fs.chmodSync(path.join(root, 'claude', 'projects'), 0o500);
  bridge.push({ kind: 'close', mind: 'alex' });
  await waitFor(() => fs.readdirSync(path.join(dir, 'minds')).length === 0, 'workspace removed', 6000);
  // What the mind thought outlives it after a change of the world too.
  const kept = fs.readdirSync(path.join(dir, 'transcripts'));
  assert.equal(kept.length, 1);
  assert.match(kept[0], /^alex\.\w{8}-20/);
  assert.equal(fs.readFileSync(path.join(dir, 'transcripts', kept[0], 'w', 's1.jsonl'), 'utf8'), 'said');
  await stopAll();
});

test('a mind opened under the name of a closed one gets a folder of its own, however the earlier one closed', async () => {
  const spoke = async (s: Awaited<ReturnType<typeof setup>>, id: string) => {
    s.bridge.push(line('alex', id, 'hi'));
    await waitFor(() => s.bridge.of('host.ack').some(x => x.delivery === id), id);
  };
  const leave = (s: Awaited<ReturnType<typeof setup>>, whose: string) => {
    const { work, claude } = s.store.dirs('alex');
    fs.writeFileSync(path.join(work, whose), whose);
    const said = path.join(claude, 'projects', 'w');
    fs.mkdirSync(said, { recursive: true });
    fs.writeFileSync(path.join(said, whose), whose);
  };
  const { boxes } = fakeBoxes();
  const powers = ['workspace'];
  // A still clock: folders that go in the same instant keep their transcripts apart.
  const at = Date.now(), now = () => at;
  const first = await setup({ boxes, now, minds: [info('alex', { opened: 1, powers })] });
  const { bridge, dir } = first;
  await spoke(first, 'd1');
  leave(first, 'one');
  const box = first.store.dirs('alex').root;   // what a box that is still starting looks for (#898)

  // Closed and opened again at once.
  bridge.push({ kind: 'close', mind: 'alex' }, { kind: 'open', ...info('alex', { opened: 2, powers }) });
  await spoke(first, 'd2');
  assert.deepEqual(fs.readdirSync(first.store.dirs('alex').work), []);
  leave(first, 'two');
  assert.notEqual(first.store.dirs('alex').root, box);

  // Another world while the host runs: it hears of the new mind from the list, never of a close.
  bridge.minds = [info('alex', { opened: 3, powers })];
  await bridge.gap();
  await spoke(first, 'd3');
  assert.deepEqual(fs.readdirSync(first.store.dirs('alex').work), []);
  leave(first, 'three');

  // Another world while the host is away.
  bridge.minds = [info('alex', { opened: 4, powers })];
  await first.halt();
  const second = await setup({ boxes, now, bridge, dir });
  await spoke(second, 'd4');
  assert.deepEqual(fs.readdirSync(second.store.dirs('alex').work), []);
  leave(second, 'four');

  // The same mind keeps its folder over a restart.
  await second.halt();
  const third = await setup({ boxes, now, bridge, dir });
  await spoke(third, 'd5');
  assert.deepEqual(fs.readdirSync(third.store.dirs('alex').work), ['four']);

  // The closed minds' folders go, those a host left behind too, and each mind's transcripts are kept on their own.
  await waitFor(() => fs.readdirSync(path.join(dir, 'minds')).length === 1, 'removed', 6000);
  const kept = fs.readdirSync(path.join(dir, 'transcripts')).map(t => fs.readdirSync(path.join(dir, 'transcripts', t, 'w')).join());
  assert.deepEqual(kept.sort(), ['one', 'three', 'two']);
  await third.stopAll();
});

test('a closed mind\'s folder waits for its box to end, also when the minds are read again meanwhile', { skip: !fs.existsSync('/proc/self') }, async () => {
  const { boxes } = fakeBoxes();
  const { bridge, dir, store, stopAll } = await setup({ boxes, minds: [info('alex', { opened: 1, powers: ['workspace'] })] });
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'first turn');
  const minds = path.join(dir, 'minds');
  const root = fs.realpathSync(store.dirs('alex').root);
  // Told as a box's runner is: by its script and its spec file.
  const runner = spawn(process.execPath, ['-e', 'setTimeout(() => {}, 60000)', RUNNER, path.join(root, 'box.json')]);
  try {
    await waitFor(() => boxProcesses(root).length > 0, 'the box runs');
    bridge.minds = [];
    await bridge.gap();   // another world: closed there
    await bridge.gap();   // and the list read once more
    await new Promise(r => setTimeout(r, 1500));
    assert.equal(fs.readdirSync(minds).length, 1, 'its box still runs');
  } finally {
    runner.kill('SIGKILL');
  }
  await waitFor(() => fs.readdirSync(minds).length === 0, 'removed once it ended', 6000);
  await stopAll();
});

test('a line costs one report when the mind starts and one when it rests, with the spend; a report the bridge was too busy for goes once more, one the mod refused does not', async () => {
  const { bridge, stopAll } = await setup();
  await waitFor(() => bridge.of('host.report').length === 1, 'the start');
  const reports = () => bridge.of('host.report').slice(1);
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => reports().at(-1)?.busy === false, 'rest');
  assert.deepEqual(reports().map(r => [r.busy, r.spend_usd > 0]), [[true, false], [false, true]]);
  for (const [status, sent] of [[503, 1], [404, 0]] as const) {
    bridge.refuse.add('host.report');
    bridge.refusal = status;
    bridge.push(line('alex', `d${status}`, 'hi'));
    const before = reports().length;
    await waitFor(() => reports().length === before + 1 + (sent ? 0 : 1), 'refused');
    await new Promise(r => setTimeout(r, 1000));   // the rest has come and gone
    const refused = reports().length;
    bridge.refuse.delete('host.report');
    if (sent) await waitFor(() => reports().length > refused, 'sent again', 10_000);
    await new Promise(r => setTimeout(r, 1500));
    assert.equal(reports().length - refused, sent, String(status));
    if (sent) assert.equal(reports().at(-1)!.busy, false, 'as it is when it goes');
  }
  await stopAll();
});

test('a host that stops right after a turn still reports what it cost', async () => {
  const { bridge, halt, stopAll } = await setup();
  bridge.push(line('alex', 'd1', 'hi'));
  await waitFor(() => bridge.of('host.ack').length === 1, 'answered');
  await halt();
  assert.equal(bridge.of('host.report').reduce((s, r) => s + r.spend_usd, 0), 0.01);
  await stopAll();
});

test('folders left behind by two minds of one name go at the same moment, each with its transcripts kept', async () => {
  const dir = tempDir('gmhost-');
  for (const f of ['alex.1', 'alex.2']) {
    fs.mkdirSync(path.join(dir, 'minds', f, 'claude', 'projects', 'w'), { recursive: true });
    fs.writeFileSync(path.join(dir, 'minds', f, 'claude', 'projects', 'w', f), f);
  }
  const { stopAll } = await setup({ dir, now: () => Date.UTC(2026, 11, 30) });
  await waitFor(() => fs.readdirSync(path.join(dir, 'minds')).length === 0, 'both removed', 1500);
  assert.deepEqual(fs.readdirSync(path.join(dir, 'transcripts')).map(t => t.slice(0, 6)).sort(), ['alex.1', 'alex.2']);
  await stopAll();
});

test('a closed mind\'s transcripts go after 30 days', async () => {
  const dir = tempDir('gmhost-');
  const at = (name: string, days: number) => {
    const d = path.join(dir, 'transcripts', name);
    fs.mkdirSync(d, { recursive: true });
    fs.utimesSync(d, new Date(Date.now() - days * 86_400_000), new Date(Date.now() - days * 86_400_000));
    return d;
  };
  const shut = at('a-shut', 31), old = at('old', 31), young = at('young', 29);
  fs.mkdirSync(path.join(shut, 'x', 'y'), { recursive: true });
  fs.chmodSync(path.join(shut, 'x'), 0o000);
  fs.utimesSync(shut, new Date(0), new Date(0));
  const { stopAll } = await setup({ dir });
  await waitFor(() => !fs.existsSync(old) && !fs.existsSync(shut), 'the old ones removed, whatever permissions a box left');
  assert.ok(fs.existsSync(young));
  await stopAll();
  const again = await setup({ dir, cfg: { claude_code: { cleanupPeriodDays: 7 } } });
  await waitFor(() => !fs.existsSync(young), 'after the owner\'s own time (Claude Code\'s `cleanupPeriodDays`)');
  await again.stopAll();
});

test('a line says which of the mind\'s powers its speaker lacks, and who can allow them', async () => {
  const { bridge, claude, stopAll } = await setup();
  bridge.push(line('alex', 'd1', 'run this', { lacks: ['workspace', 'web'] }));
  await waitFor(() => claude.last('alex')?.seen.length === 1, 'line');
  assert.equal(claude.last('alex').seen[0].text, '[player Alex · via chat · 10:02:15 · delivery d1 · speaker lacks: workspace, web] run this');
  // Principle 4: a refusal says who can allow it; one sentence each, repeated sentences once.
  bridge.push(line('alex', 'd2', 'and this', { lacks: ['workspace', 'web'], allow: { workspace: 'Ann can allow it.', web: 'Ann can allow it.' } }));
  await waitFor(() => claude.last('alex')?.seen.length === 2, 'second line');
  assert.equal(claude.last('alex').seen[1].text,
    '[player Alex · via chat · 10:02:15 · delivery d2 · speaker lacks: workspace, web (Ann can allow it.)] and this');
  bridge.push(line('alex', 'd3', 'or this', { lacks: ['workspace', 'web'], allow: { workspace: 'Ann can allow it.', web: 'Ann or Bob can allow it.' } }));
  await waitFor(() => claude.last('alex')?.seen.length === 3, 'third line');
  assert.equal(claude.last('alex').seen[2].text, '[player Alex · via chat · 10:02:15 · delivery d3 · speaker lacks: workspace, web ' +
    '(workspace: Ann can allow it. web: Ann or Bob can allow it.)] or this', 'different sentences say which power each is for');
  await stopAll();
});

test('a mind without a power is told who can give it (the mod\'s allow), so its refusal names them', async () => {
  const { boxes } = fakeBoxes();
  const { bridge, claude, stopAll } = await setup({ boxes,
    minds: [info('guest', { powers: [], allow: { workspace: 'Ann or Bob can allow it.', web: 'Ann can allow it.', engine: 'Ann can allow it.' } })] });
  bridge.push(line('guest', 'd1', 'build from this file'));
  await waitFor(() => claude.last('guest'), 'start');
  const prompt = JSON.stringify(claude.last('guest').options.systemPrompt);
  assert.ok(prompt.includes('gives you no `workspace`. Ann or Bob can allow it.'), prompt.slice(-600));
  assert.ok(prompt.includes('gives you no `web`. Ann can allow it.'), prompt.slice(-600));
  await stopAll();
});

test('each subagent\'s bridge calls act in a scope of its own; stopping the subagent stops that scope', async () => {
  // The SDK's hooks are driven by hand: the fake Claude Code cannot prove that Claude Code applies updatedInput to an
  // MCP tool call (that needs a real CLI and a model; not run in CI).
  const { bridge, claude, stopAll } = await setup({ minds: [info('judge')] });
  bridge.current.set('judge', 'mind:judge/game');
  bridge.push(note('judge', 'd1', 'Build the arena.'));
  await waitFor(() => claude.last('judge')?.seen.length === 1, 'note');
  const hooks = claude.last('judge').options.hooks!;
  const base = { session_id: 's', transcript_path: '/t', cwd: '/w' };
  const run = async (event: 'SubagentStart' | 'PreToolUse' | 'PostToolUse', input: Record<string, unknown>) =>
    (await hooks[event]![input.tool_name === 'SendMessage' ? 1 : input.tool_name === 'Bash' ? 3 : 0].hooks[0]({ ...base, hook_event_name: event, ...input } as never, undefined, { signal: new AbortController().signal })) as any;
  await run('SubagentStart', { agent_id: 'ac857e89ef75192c7', agent_type: 'almighty:worker' });
  await run('SubagentStart', { agent_id: 'af70f3e7087a95750', agent_type: 'almighty:worker' });
  const first = await run('PreToolUse', { agent_id: 'ac857e89ef75192c7', agent_type: 'almighty:worker',
    tool_name: 'mcp__almighty__build', tool_input: { kind: 'blocks', scope: 'mind:judge/elsewhere' }, tool_use_id: 'u1' });
  assert.deepEqual(first.hookSpecificOutput, { hookEventName: 'PreToolUse', permissionDecision: 'allow',
    updatedInput: { kind: 'blocks', scope: 'mind:judge/game/worker-ac857e89' } }, 'a model-given scope is replaced');
  const second = await run('PreToolUse', { agent_id: 'af70f3e7087a95750', agent_type: 'almighty:worker',
    tool_name: 'mcp__almighty__command', tool_input: { commands: ['time set day'] }, tool_use_id: 'u2' });
  assert.equal(second.hookSpecificOutput.updatedInput.scope, 'mind:judge/game/worker-af70f3e7', 'another worker, another scope');
  assert.deepEqual(await run('PreToolUse', { tool_name: 'mcp__almighty__build', tool_input: { kind: 'blocks' }, tool_use_id: 'u3' }), {},
    'the main thread\'s calls are untouched');
  assert.deepEqual(await run('PreToolUse', { agent_id: 'ac857e89ef75192c7', tool_name: 'Read', tool_input: {}, tool_use_id: 'u4' }), {},
    'only the bridge\'s tools');
  const spoken = await run('PreToolUse', { agent_id: 'ac857e89ef75192c7', agent_type: 'almighty:worker', tool_name: 'mcp__almighty__say', tool_input: {}, tool_use_id: 'u4b' });
  assert.equal(spoken.hookSpecificOutput.permissionDecision, 'deny', 'only the mind speaks');
  assert.match(spoken.hookSpecificOutput.permissionDecisionReason, /in your report.*`main` with SendMessage/, 'and the way is named');
  assert.deepEqual(await run('PreToolUse', { tool_name: 'mcp__almighty__say', tool_input: {}, tool_use_id: 'u4c' }), {}, 'the mind does');
  const shell = { command: 'gm status', run_in_background: true };
  assert.deepEqual((await run('PreToolUse', { agent_id: 'ac857e89ef75192c7', agent_type: 'almighty:worker', tool_name: 'Bash', tool_input: shell, tool_use_id: 'u5' }))
    .hookSpecificOutput.updatedInput, { command: "export ALMIGHTY_SCOPE=mind:judge/game/worker-ac857e89\ngm status", run_in_background: true }, 'its shell knows the scope');
  assert.deepEqual(await run('PreToolUse', { tool_name: 'Bash', tool_input: shell, tool_use_id: 'u5b' }), {}, 'the mind\'s own shell is untouched');
  assert.ok(bridge.calls.filter(c => c.method === 'scopes').every(c => c.token === 'tok-judge'), 'the scope is read as the mind');
  // The first worker is stopped: exactly its scope stops, with the mind's token; the second's is left alone.
  const q = claude.last('judge');
  const worker = (task_id: string) => ({ task_id, description: 'worker' });
  q.setTasks([worker('ac857e89ef75192c7'), worker('af70f3e7087a95750'), worker('bash-1')]);
  await q.stopTask('ac857e89ef75192c7');
  await waitFor(() => bridge.calls.some(c => c.method === 'scope.stop'), 'its scope stops');
  const stops = bridge.calls.filter(c => c.method === 'scope.stop');
  assert.deepEqual(stops.map(c => [c.params, c.token]), [[{ name: 'mind:judge/game/worker-ac857e89' }, 'tok-judge']]);
  // A call of the stopped worker still in flight meets its stopped scope, never a fresh one.
  const late = await run('PreToolUse', { agent_id: 'ac857e89ef75192c7', agent_type: 'almighty:worker',
    tool_name: 'mcp__almighty__build', tool_input: {}, tool_use_id: 'u6' });
  assert.equal(late.hookSpecificOutput.updatedInput.scope, 'mind:judge/game/worker-ac857e89');
  // Started again: a fresh scope.
  await run('SubagentStart', { agent_id: 'ac857e89ef75192c7', agent_type: 'almighty:worker' });
  const again = await run('PreToolUse', { agent_id: 'ac857e89ef75192c7', agent_type: 'almighty:worker',
    tool_name: 'mcp__almighty__build', tool_input: {}, tool_use_id: 'u6b' });
  assert.equal(again.hookSpecificOutput.updatedInput.scope, 'mind:judge/game/worker-ac857e89-2');
  // A shell command stops no scope, and a subagent that finishes by itself keeps what it left running.
  await q.stopTask('bash-1');
  q.setTasks([]);
  await new Promise(res => setTimeout(res, 50));
  assert.equal(bridge.calls.filter(c => c.method === 'scope.stop').length, 1);
  // A message to a subagent goes by its id, a name included; to anyone else it does not go.
  await run('PostToolUse', { tool_name: 'Agent', tool_input: { name: 'screen', prompt: 'p', description: 'd' },
    tool_response: { agentId: 'af70f3e7087a95750' }, tool_use_id: 'u8' });
  const to = async (x: string) => (await run('PreToolUse', { tool_name: 'SendMessage', tool_input: { to: x, message: 'm' }, tool_use_id: 'u9' })).hookSpecificOutput;
  assert.deepEqual((await to('screen')).updatedInput, { to: 'af70f3e7087a95750', message: 'm' });
  assert.equal((await to('af70f3e7087a95750')).permissionDecision, 'allow');
  assert.equal((await to('main')).permissionDecision, 'allow');
  assert.equal((await to('someone')).permissionDecision, 'deny');
  await stopAll();
});
