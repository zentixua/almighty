// The first run (setup.ts) with a scripted terminal: what it asks, what it saves, and when it refuses to start. The
// same in a real terminal, from the packed file: packed.test.ts.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { loadConfig, readToken } from '../src/config.js';
import { firstRun, serverIn, type Setup } from '../src/setup.js';

const tmp = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'almighty-setup-')));
after(() => fs.rmSync(tmp, { recursive: true, force: true }));
let n = 0;

function serverFolder(token = 'tok', settings?: string): string {
  const dir = path.join(tmp, `server${++n}`);
  fs.mkdirSync(path.join(dir, 'config', 'almighty'), { recursive: true });
  fs.writeFileSync(path.join(dir, 'config', 'almighty', 'token'), token + '\n');
  if (settings) fs.writeFileSync(path.join(dir, 'config', 'almighty-common.toml'), settings);
  return dir;
}

/** One run: the answers it is given, and everything it said and asked. */
async function run(answers: string[] | null, o: Partial<Setup> = {}) {
  const said: string[] = [], asked: { q: string; hidden: boolean }[] = [];
  const setup: Setup = {
    cwd: tmp, env: {}, dir: path.join(tmp, `home${++n}`), root: false, boxes: true, say: l => said.push(l),
    signIn: async () => undefined, tryBridge: async () => {},
    terminal: answers && (() => ({
      async ask(q, hidden = false) {
        asked.push({ q, hidden });
        assert.ok(answers.length, `asked too much: ${q}`);
        return answers.shift()!;
      },
      close() {},
    })),
    ...o,
  };
  const again = (more: string[] | null, p: Partial<Setup> = {}) => run(more, { ...o, dir: setup.dir, env: {}, ...p });
  try {
    return { file: await firstRun(setup), error: '', said: said.join('\n'), asked, env: setup.env!, dir: setup.dir!, again };
  } catch (e) {
    return { file: undefined, error: (e as Error).message, said: said.join('\n'), asked, env: setup.env!, dir: setup.dir!, again };
  }
}

test('in the server\'s folder: two questions, saved for this user only; the next run asks nothing', async () => {
  const server = serverFolder('tok', '[bridge]\nport = 25777\n');
  const r = await run(['sk-ant-1_x', ''], { cwd: server });
  assert.equal(r.error, '');
  assert.deepEqual(r.asked.map(a => a.hidden), [true, false], 'the key hidden, then the dollars');
  const cfg = loadConfig(r.file, {});
  assert.equal(cfg.url, 'http://127.0.0.1:25777');
  assert.equal(readToken(cfg, {}), 'tok');
  assert.equal(cfg.token_file, path.join(server, 'config', 'almighty', 'token'), 'read where it is, not copied');
  assert.equal(cfg.budget_usd_per_hour, 5, 'the suggested cap');
  assert.equal(r.env.ANTHROPIC_API_KEY, 'sk-ant-1_x');
  assert.doesNotMatch(r.said + r.asked.map(a => a.q).join(), /sk-ant-1_x|\btok\b/, 'no secret printed');
  if (process.platform !== 'win32') {   // Windows has no modes: the user profile's own access list protects the files
    assert.equal(fs.statSync(r.dir).mode & 0o777, 0o700);
    for (const f of ['host.toml', 'host.env']) assert.equal(fs.statSync(path.join(r.dir, f)).mode & 0o777, 0o600, f);
  }

  for (const cwd of [server, tmp]) {
    const again = await r.again([], { cwd });
    assert.equal(again.file, r.file);
    assert.equal(again.env.ANTHROPIC_API_KEY, 'sk-ant-1_x');
  }
  assert.equal((await r.again(null, { cwd: server })).file, r.file, 'nor does it need a terminal');
  const own = await r.again([], { env: { CLAUDE_CODE_OAUTH_TOKEN: 'mine' } });
  assert.equal(own.env.ANTHROPIC_API_KEY, undefined, 'a credential in the environment wins over the saved key');
});

test('run for another server it names both and starts nothing', async () => {
  const a = serverFolder(), b = serverFolder();   // a copied folder has the same token
  const r = await run(['key', '1'], { cwd: a });
  for (const o of [{ cwd: b }, { server: b }, { env: { ALMIGHTY_TOKEN_FILE: path.join(b, 'config', 'almighty', 'token') } },
    { env: { ALMIGHTY_URL: 'http://127.0.0.1:1' }, cwd: a }, { env: { ALMIGHTY_TOKEN: 'other' } }]) {
    const s = await r.again([], o);
    assert.equal(s.file, undefined);
    assert.ok(s.error.includes(a), s.error);
    assert.ok('env' in o || s.error.includes(b), s.error);
    assert.match(s.error, /Nothing was started.*--config/);
  }
  const moved = await r.again([], { env: { ALMIGHTY_URL: 'http://127.0.0.1:1' }, cwd: a });
  assert.match(moved.error, /127\.0\.0\.1:25650, not for .*127\.0\.0\.1:1\. /, 'one folder, two addresses: both named');
  fs.writeFileSync(path.join(a, 'config', 'almighty-common.toml'), '[bridge]\nport = 25999\n');
  const port = await r.again([], { cwd: a });
  assert.equal(port.file, r.file);
  assert.match(port.said, /25999.*25650/, 'the server moved: said');
  assert.equal((await r.again([], { env: { ALMIGHTY_TOKEN_FILE: path.join(a, 'config', 'almighty', 'token') } })).file, r.file);
});

test('anywhere else it asks for the address and the hidden token, and tries them', async () => {
  const tried: string[][] = [];
  const r = await run(['', 'wrong', 'mc.example.org:25650/mcp', 'typed-token', 'key', '2,5'], {
    tryBridge: async (url, token) => { tried.push([url, token]); if (token === 'wrong') throw Object.assign(new Error('x'), { status: 401 }); },
  });
  assert.equal(r.error, '');
  assert.deepEqual(tried, [['http://127.0.0.1:25650', 'wrong'], ['http://mc.example.org:25650', 'typed-token']]);
  assert.deepEqual(r.asked.map(a => a.hidden), [false, true, false, true, true, false]);
  assert.match(r.said, /refused the token/);
  assert.match(r.said, /plain http:\/\//);
  assert.doesNotMatch(r.said, /typed-token/);
  const cfg = loadConfig(r.file, {});
  assert.equal(readToken(cfg, {}), 'typed-token');
  assert.equal(cfg.budget_usd_per_hour, 2.5);
  if (process.platform !== 'win32') assert.equal(fs.statSync(cfg.token_file).mode & 0o777, 0o600);
  // The same server's own folder (a tunnel to this machine) is not another server; another's folder is.
  assert.equal((await r.again([], { cwd: serverFolder('typed-token') })).file, r.file);
  assert.match((await r.again([], { cwd: serverFolder('x') })).error, /mc\.example\.org/);
});

test('what the environment gives is used and not asked for; its budget is saved, its secrets are not', async () => {
  const server = serverFolder();
  const r = await run([], { cwd: server, env: { ANTHROPIC_API_KEY: 'env-key', ALMIGHTY_HOST_BUDGET_USD_PER_HOUR: '3' } });
  assert.equal(r.error, '');
  assert.deepEqual(fs.readdirSync(r.dir), ['host.toml']);
  assert.doesNotMatch(r.said, /env-key/);
  assert.match(r.said, /Not saved.*ANTHROPIC_API_KEY/);
  assert.equal(loadConfig(r.file, {}).budget_usd_per_hour, 3, 'the cap holds without the variable');
  const bad = await run([], { cwd: server, env: { ANTHROPIC_API_KEY: 'k', ALMIGHTY_HOST_BUDGET_USD_PER_HOUR: 'many' } });
  assert.match(bad.error, /budget_usd_per_hour|BUDGET/);
  const empty = await run(['typed', '1'], { cwd: server, env: { ANTHROPIC_API_KEY: '' } });
  assert.equal(empty.env.ANTHROPIC_API_KEY, 'typed', 'an empty variable is none');
  const t = await run(['1'], { env: { ANTHROPIC_API_KEY: 'k', ALMIGHTY_TOKEN: 'env-token' } });
  assert.equal(t.error, '');
  assert.doesNotMatch(fs.readFileSync(t.file!, 'utf8'), /env-token/);
});

test('without a terminal it asks nothing and names what is missing; a service on the environment alone starts as ever', async () => {
  const r = await run(null);
  for (const what of ['the server', 'ANTHROPIC_API_KEY', 'ALMIGHTY_HOST_BUDGET_USD_PER_HOUR', '--config']) assert.ok(r.error.includes(what), r.error);
  assert.ok(!fs.existsSync(r.dir));
  const here = await run(null, { cwd: serverFolder(), env: { ANTHROPIC_API_KEY: 'k' } });
  assert.doesNotMatch(here.error, /the server \(|ANTHROPIC_API_KEY/);
  const env = await run(null, { env: { ALMIGHTY_TOKEN: 't' } });
  assert.deepEqual([env.error, env.file], ['', undefined]);
});

test('an empty key: named what Claude Code found, or asked again when it found nothing', async () => {
  const found = await run(['', '0'], { cwd: serverFolder(), signIn: async () => 'this user\'s sign-in (Claude Max)' });
  assert.equal(found.error, '');
  assert.match(found.said, /this user's sign-in \(Claude Max\)[\s\S]*no boxes[\s\S]*legal-and-compliance/);
  assert.equal(loadConfig(found.file, {}).budget_usd_per_hour, 0);
  const boxless = await run(['', '0'], { cwd: serverFolder(), boxes: false, signIn: async () => 'this user\'s sign-in (Claude Max)' });
  assert.match(boxless.said, /this user's sign-in \(Claude Max\)/);
  assert.doesNotMatch(boxless.said, /need an API key/, 'no credential brings boxes where there are none');
  const broken = await run(['', 'key', '1'], { cwd: serverFolder(), signIn: async () => { throw new Error('no binary'); } });
  assert.equal(broken.error, '', 'a sign-in that cannot be looked up is none');
  const none = await run(['', 'two words', 'key', 'many', '-1', '$4'], { cwd: serverFolder() });
  assert.equal(none.error, '');
  assert.match(none.said, /cannot answer without a sign-in or a key.*claude auth login/);
  assert.equal(loadConfig(none.file, {}).budget_usd_per_hour, 4);
  const token = await run(['sk-ant-oat01-abc', '', '1'], { cwd: serverFolder(), signIn: async () => 'this user\'s sign-in (Claude Max)' });
  assert.equal(token.error, '');
  assert.match(token.said, /subscription token, not an API key[\s\S]*CLAUDE_CODE_OAUTH_TOKEN/);
  assert.equal(token.env.ANTHROPIC_API_KEY, undefined, 'a subscription token is never saved as an API key');
  assert.match(token.asked[0].q, /or Enter for Claude Code's sign-in/, 'both ways to pay are offered');
});

test('root on Linux hears about boxes before the key question', async () => {
  let before = '';
  const said: string[] = [];
  await run(null, { cwd: serverFolder(), root: true, say: l => said.push(l),
    terminal: () => ({ ask: async (_q, hidden) => { if (hidden) before = said.join('\n'); return hidden ? 'key' : ''; }, close() {} }) });
  assert.match(before, /You are root.*boxes/s);
});

test('the bridge\'s address comes from the server\'s own settings', () => {
  const url = (toml?: string) => serverIn(serverFolder('t', toml))!.url;
  assert.equal(url(), 'http://127.0.0.1:25650');
  assert.equal(url('[bridge]\nhost = "0.0.0.0"\nport = 1\n'), 'http://127.0.0.1:1');
  assert.equal(url('[bridge]\nhost = "10.0.0.5"\nport = 2\n'), 'http://10.0.0.5:2');
  assert.equal(url('[bridge]\ntls_cert = "c.pem"\npublic_url = "https://mc.example.org/"\n'), 'https://mc.example.org');
  assert.throws(() => url('[bridge]\ntls_cert = "c.pem"\n'), /ALMIGHTY_URL/);
  assert.throws(() => url('[bridge]\nenabled = false\n'), /the bridge is off/);
  assert.equal(serverIn(tmp), undefined);
  assert.throws(() => serverIn(tmp, {}, true), /start the server once/);
});
