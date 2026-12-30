#!/usr/bin/env node
// almighty-gm-host [--server folder | --config host.toml] [--check]
import fs from 'node:fs';
import path from 'node:path';
import { parseArgs } from 'node:util';
import { query } from '@anthropic-ai/claude-agent-sdk';
import { askClaudeCode, mindSettings, readable, type Unreadable } from './claude-code.js';
import os from 'node:os';
import { boxDenyRead, probe } from './box.js';
import { Bridge } from './bridge.js';
import { authMode, defaults, loadConfig, readToken } from './config.js';
import { serveControl } from './control.js';
import { Host, type Boxes } from './host.js';
import { modelAuth } from './relay.js';
import { endLeftovers } from './leftovers.js';
import { firstRun, settingsDir, terminal } from './setup.js';
import { stubClaude } from './stub.js';
import { Store } from './state.js';

/** What Claude Code itself signs in with here. */
async function claudeSignIn(): Promise<string | undefined> {
  const a = await askClaudeCode(query, q => q.accountInfo());
  if (a.apiProvider && a.apiProvider !== 'firstParty') return `a cloud provider (${a.apiProvider})`;
  if (a.subscriptionType) return `this user's sign-in (${a.subscriptionType})`;
  const source = [a.apiKeySource, a.tokenSource].find(s => s && s !== 'none');
  return source ? `a credential (${source})` : undefined;
}

async function main() {
  const { values } = parseArgs({
    options: { config: { type: 'string' }, server: { type: 'string' }, check: { type: 'boolean', default: false }, help: { type: 'boolean' } },
  });
  if (values.help) {
    console.log('almighty-gm-host [--server <server folder> | --config <host.toml>] [--check]\n'
      + 'Run it in the server\'s folder: the first run asks what it needs and saves it, later runs just start.');
    return;
  }
  const given = values.config ?? process.env.ALMIGHTY_HOST_CONFIG;
  if (given && values.server !== undefined) throw new Error('--server is for the first run, without a settings file: give it or --config, not both');
  const configFile = given ?? await firstRun({ server: values.server, signIn: claudeSignIn,
    terminal: process.stdin.isTTY && process.stdout.isTTY ? terminal : null });
  const cfg = loadConfig(configFile);
  const bridge = new Bridge(cfg.url, readToken(cfg), cfg.worker);
  const auth = authMode();
  const { ignored } = mindSettings(cfg.claude_code);
  let unreadable: Unreadable[] = [];
  /** Why Claude Code could not be asked about the owner's settings. */
  let unasked: string | undefined;
  if (cfg.stub_claude <= 0) try {
    ({ owner: cfg.claude_code, unreadable } = await readable(query, cfg.claude_code, defaults().claude_code));
  } catch (e) {
    unasked = `Claude Code does not start, so [claude_code] is not used: ${(e as Error).message}`;
    cfg.claude_code = defaults().claude_code;
  }
  const notes = [...(unasked ? [unasked] : []), ...ignored.map(({ key, why }) => `[claude_code] ${key} is not used: ${why}`),
    ...unreadable.map(({ key, value, instead }) => `[claude_code] ${key} = ${JSON.stringify(value).slice(0, 200)} is not used: this Claude Code cannot read it; `
      + (instead === undefined ? 'Claude Code\'s own default applies' : `${JSON.stringify(instead)} applies`))];
  // Files a box must never read: the canary tries each (box.ts, probe).
  const secrets = [cfg.token_file, configFile, path.join(settingsDir(), 'host.env'), path.join(cfg.state_dir, 'host-state.json'),
    path.join(os.homedir(), '.claude', '.credentials.json')].filter((f): f is string => !!f && fs.existsSync(f));
  /** Whether minds get boxes (FINAL §5): the probe passes and the relay has a credential to add. */
  const boxes = async (): Promise<Boxes & { steps: { ok: boolean; what: string; fix?: string }[] }> => {
    if (cfg.isolation === 'none') return { ok: false, reason: 'isolation = "none" in the host config', steps: [] };
    const p = await probe(cfg, secrets);
    const relayAuth = modelAuth();
    const steps = [...p.steps, {
      ok: !!relayAuth,
      what: relayAuth ? `the relays add the model credential (${relayAuth.mode})` : 'no model credential the relays can add',
      fix: 'give the host ANTHROPIC_API_KEY, ANTHROPIC_AUTH_TOKEN or CLAUDE_CODE_OAUTH_TOKEN (claude setup-token); a box never holds it',
    }];
    const bad = steps.find(s => !s.ok);
    return { ok: !bad, reason: bad ? `${bad.what}: ${bad.fix}` : undefined, auth: relayAuth, steps, denyRead: boxDenyRead(cfg, secrets) };
  };

  if (values.check) {
    let ok = true;
    const say = (good: boolean, what: string) => { ok &&= good; console.log(`${good ? 'ok  ' : 'FAIL'} ${what}`); };
    try {
      const minds = await bridge.minds();
      say(true, `bridge ${cfg.url}: host protocol answers, ${minds.length} live mind(s)`);
    } catch (e) {
      say(false, `bridge ${cfg.url}: ${(e as Error).message}`);
    }
    try {
      say((await bridge.base()).length > 0, 'base instruction readable');
    } catch (e) {
      say(false, `base instruction: ${(e as Error).message}`);
    }
    say(fs.existsSync(path.join(cfg.plugin_dir, '.claude-plugin', 'plugin.json')), `plugin ${cfg.plugin_dir}`);
    console.log(`     models are paid with ${auth}`);
    say(!unasked && !unreadable.length, unasked ?? (unreadable.length ? 'Claude Code cannot read all of [claude_code]' : 'Claude Code reads [claude_code]'));
    for (const n of notes) if (n !== unasked) console.log(`     note: ${n}`);
    const b = await boxes();
    // Without Linux there is nothing to repair here, and the host works without boxes: said, not failed.
    const boxless = cfg.isolation === 'box' && process.platform !== 'linux';
    if (cfg.isolation === 'none') console.log('     isolation = "none": no boxes; minds holding engine get the full toolset unboxed');
    if (boxless) console.log(`     no boxes: ${b.reason}; minds keep the bridge only`);
    else for (const s of b.steps) say(s.ok, `box: ${s.what}${s.ok ? '' : ` (fix: ${s.fix})`}`);
    if (cfg.isolation === 'box' && !boxless && !/[/\\]config[/\\]almighty[/\\][^/\\]+$/.test(cfg.token_file) && !cfg.workspace.deny_read.length)
      console.log('     note: the server\'s folder is not known (the token is not read from its config/almighty/): name it ' +
        'in [workspace] deny_read so no box can read it');
    process.exitCode = ok ? 0 : 1;
    return;
  }

  const store = new Store(cfg.state_dir);
  // Minds' processes a killed host left running would act beside the sessions this host resumes (leftovers.ts).
  const left = cfg.stub_claude > 0 ? [] : await endLeftovers(path.join(store.dir, 'minds'));
  if (left.length) store.ev('leftovers_ended', { pids: left });
  // stub_claude: the release load gate's minds, no model (stub.ts); never a default.
  // The stub runs no Claude Code, so it needs no box.
  const box: Boxes = cfg.stub_claude > 0 ? { ok: false, reason: 'stub minds' } : await boxes();
  const host = new Host(cfg, bridge, cfg.stub_claude > 0 ? stubClaude(cfg.stub_claude).fn : query, store, Date.now, box);
  store.ev('host_start', { pid: process.pid, url: cfg.url, max_live: cfg.max_live, budget: cfg.budget_usd_per_hour, auth,
    stub_claude: cfg.stub_claude, isolation: cfg.isolation, boxes: box.ok, no_box: box.reason ?? null,
    claude_code: Object.keys(mindSettings(cfg.claude_code).settings), claude_code_notes: notes });
  for (const n of notes) console.log(`almighty-gm-host: ${n}`);
  const paid = cfg.stub_claude > 0 ? `STUB minds (no model, ${cfg.stub_claude} ms a turn)` : `models paid with ${auth}`;
  console.log(`almighty-gm-host: bridge ${cfg.url}, state ${cfg.state_dir}, max_live ${cfg.max_live}, ${paid}`);
  if (cfg.stub_claude <= 0) console.log(box.ok ? 'almighty-gm-host: each mind runs in a box of its own'
    : `almighty-gm-host: NO BOXES, minds keep the bridge only: ${box.reason}`);
  const control = cfg.control_socket ? await serveControl(cfg.control_socket, host) : undefined;
  // Started by hand from its own settings: a person watches, so the connection is said. A service's log stays as it was.
  if (!given && configFile) {
    host.say = line => console.log(`almighty-gm-host: ${line}`);
    host.say('Ctrl+C stops it. In the server console, /almighty minds shows the game master');
  }
  let bye = false;
  const stop = async () => {
    if (bye) return;
    bye = true;
    store.ev('host_stop', {});
    control?.close();
    await host.shutdown();
    await store.close();
    process.exit(0);
  };
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
  await host.run();
}

main().catch(e => {
  console.error(`almighty-gm-host: ${(e as Error).message ?? e}`);
  process.exit(1);
});
