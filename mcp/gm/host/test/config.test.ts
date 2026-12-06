// Settings (README "Settings") and the envelope the base instruction describes.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { authMode, ConfigError, loadConfig, modelId } from '../src/config.js';
import { clock, deliveryText, noteMessage } from '../src/envelope.js';
import { Budget } from '../src/budget.js';

const tmp = (name: string, text: string) => {
  const f = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'gm-host-cfg-')), name);
  fs.writeFileSync(f, text);
  return f;
};

test('host.toml is read, the environment wins, an unknown key is an error', () => {
  const f = tmp('host.toml', 'url = "http://mc:25650/"\nmax_live = 3\n[models]\nopus = "claude-opus-6"\n');
  const cfg = loadConfig(f, { ALMIGHTY_HOST_MAX_LIVE: '5' });
  assert.equal(cfg.url, 'http://mc:25650');
  assert.equal(cfg.max_live, 5);
  assert.equal(modelId(cfg, 'opus'), 'claude-opus-6');
  assert.equal(modelId(cfg, 'haiku'), 'claude-haiku-5-5');
  assert.equal(modelId(cfg, ''), 'claude-opus-6', 'empty: the default family');
  assert.equal(modelId(cfg, 'claude-sonnet-4-5'), 'claude-sonnet-4-5', 'a full id as it is');
  assert.throws(() => loadConfig(tmp('host.toml', 'max_lives = 3\n'), {}), ConfigError);
  assert.throws(() => loadConfig(tmp('host.toml', 'max_live = "many"\n'), {}), ConfigError);
  assert.throws(() => loadConfig(tmp('host.toml', 'time_zone = "Mars/Base"\n'), {}), ConfigError);
  assert.equal(loadConfig(tmp('host.json', '{"budget_usd_per_hour": 2}'), {}).budget_usd_per_hour, 2);
});

test('the shipped example file is valid', () => {
  const example = path.resolve(path.dirname(new URL(import.meta.url).pathname), '..', '..', 'host.example.toml');
  assert.doesNotThrow(() => loadConfig(example, {}));
});

test('credentials are Claude Code\'s: the API key wins over a subscription token; a login is never one', () => {
  assert.match(authMode({ ANTHROPIC_API_KEY: 'k', CLAUDE_CODE_OAUTH_TOKEN: 't' })!, /API credits/);
  assert.match(authMode({ CLAUDE_CODE_OAUTH_TOKEN: 't' })!, /subscription/);
  // No explicit credential: the host refuses to start real minds (main.ts), never spending a machine's `claude login`.
  assert.equal(authMode({}), undefined);
  assert.equal(authMode({ ANTHROPIC_BASE_URL: 'https://example.invalid' }), undefined);
});

test('envelopes: player, rule, mind, other sources as events; redelivery names what was already done', () => {
  const at = clock('UTC');
  const t = Date.UTC(2026, 0, 1, 23, 5, 9);
  const base = { mind: 'm', delivery: 'd7', time: t, text: 'hi' };
  assert.equal(deliveryText({ ...base, kind: 'line', source: { kind: 'player', name: 'Alex' }, via: 'voice' }, at),
    '[player Alex · via voice · 23:05:09 · delivery d7] hi');
  // gm-sessions WP4: what touches the person is one short part of the head, omitted when nothing does.
  assert.equal(deliveryText({ ...base, kind: 'line', source: { kind: 'player', name: 'Alex' }, via: 'chat', touching: [
    { kind: 'scope', path: 'mind:raid-host/raid', mind: 'raid-host', state: 'paused' },
    { kind: 'claim', rule: 'raid-join', mind: 'raid-host', priority: 50 }, { more: 2 }] }, at).split('] ')[0].split(' · ').pop(),
  'in: scope mind:raid-host/raid (paused), claim raid-join→raid-host, 2 more');
  assert.ok(!deliveryText({ ...base, kind: 'line', source: { kind: 'player', name: 'Alex' }, touching: [] }, at).includes('in:'));
  assert.equal(deliveryText({ ...base, kind: 'note', source: { kind: 'server', name: 'restart' } }, at),
    '[event server restart · 23:05:09 · delivery d7] hi');
  assert.equal(deliveryText({ ...base, kind: 'note', source: { kind: 'mind', name: 'judge' }, redelivered: true }, at),
    '[mind judge · 23:05:09 · delivery d7 · redelivered after a restart; nothing was done for it yet] hi');
  assert.deepEqual(noteMessage('x', 'Clock-9').origin, { kind: 'task-notification', subkind: 'scheduled-trigger', fireReason: 'clock__' });
});

test('budget window: an hour of spend, freed as it ages out', () => {
  const w: [number, number][] = [];
  const b = new Budget(1, w);
  b.add(0, 0.6);
  b.add(1000, 0.6);
  assert.ok(b.exceeded(2000));
  assert.equal(b.freeAt(2000), 3_600_000);
  assert.ok(!b.exceeded(3_600_001));
  assert.ok(!new Budget(0, [[0, 100]]).exceeded(1), 'no cap');
});

test('the base note is read without its front matter', async () => {
  const { stripFrontMatter } = await import('../src/bridge.js');
  assert.equal(stripFrontMatter('---\nname: base\ndescription: x\n---\n\nAlmighty is…\n'), 'Almighty is…\n');
  assert.equal(stripFrontMatter('Almighty is…'), 'Almighty is…');
});

test('the host refuses to start real minds without an explicit credential (fail closed, INSTALL.md)', async () => {
  // A separate process: main.ts refuses before any mind exists, so no Claude Code starts and no model is called.
  const { spawnSync } = await import('node:child_process');
  const main = path.resolve(path.dirname(new URL(import.meta.url).pathname), '..', 'src', 'main.js');
  const env: NodeJS.ProcessEnv = {};
  for (const [k, v] of Object.entries(process.env))
    if (!/^(ANTHROPIC_|CLAUDE_CODE_)/.test(k)) env[k] = v;
  const r = spawnSync(process.execPath, [main], {
    env: { ...env, ALMIGHTY_TOKEN: 't', ALMIGHTY_URL: 'http://127.0.0.1:9', ALMIGHTY_HOST_STATE_DIR: fs.mkdtempSync(path.join(os.tmpdir(), 'alm-')) },
    encoding: 'utf8', timeout: 20000,
  });
  assert.equal(r.status, 1);
  assert.match(r.stderr, /no model credential/);
});
