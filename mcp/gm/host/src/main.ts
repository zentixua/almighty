#!/usr/bin/env node
// almighty-gm-host [--config host.toml] [--check]
import fs from 'node:fs';
import path from 'node:path';
import { parseArgs } from 'node:util';
import { query } from '@anthropic-ai/claude-agent-sdk';
import { mindSettings, readable, unreadableNote, type Unreadable } from './claude-code.js';
import os from 'node:os';
import { boxDenyRead, probe } from './box.js';
import { Bridge } from './bridge.js';
import { authMode, defaults, loadConfig, readToken } from './config.js';
import { Host, type Boxes } from './host.js';
import { modelAuth } from './relay.js';
import { endLeftovers } from './processes.js';
import { stubClaude } from './stub.js';
import { Store } from './state.js';

async function main() {
  // When memory runs out, the system ends the host and its minds before the Minecraft server; their conversations go on after it.
  if (process.platform === 'linux') try { fs.writeFileSync('/proc/self/oom_score_adj', '1000'); } catch { /* not allowed here */ }
  const { values } = parseArgs({
    options: { config: { type: 'string' }, check: { type: 'boolean', default: false }, help: { type: 'boolean' } },
  });
  if (values.help) {
    console.log('almighty-gm-host [--config <host.toml>] [--check]\nWithout --config the settings come from the environment.');
    return;
  }
  const configFile = values.config ?? process.env.ALMIGHTY_HOST_CONFIG;
  const unused: string[] = [];
  const cfg = loadConfig(configFile, process.env, unused);
  // At once: a mistyped name may be why the next step fails.
  for (const n of unused) console.log(`almighty-gm-host: ${n}`);
  const bridge = new Bridge(cfg.url, readToken(cfg));
  const auth = authMode();
  const { ignored } = mindSettings(cfg.claude_code);
  let unreadable: Unreadable[] = [];
  /** Why Claude Code could not be asked about the owner's settings. */
  let unasked: string | undefined;
  if (cfg.stub_claude <= 0) try {
    ({ owner: cfg.claude_code, unreadable } = await readable(query, cfg.claude_code, defaults().claude_code));
  } catch (e) {
    unasked = `Claude Code could not be asked about [claude_code], so the host's defaults apply: ${(e as Error).message}`;
    cfg.claude_code = defaults().claude_code;
  }
  const notes = [...(unasked ? [unasked] : []), ...ignored.map(({ key, why }) => `[claude_code] ${key} is not used: ${why}`),
    ...unreadable.map(unreadableNote)];
  // Files a box must never read: the canary tries each (box.ts, probe).
  const secrets = [cfg.token_file, configFile, configFile && path.join(path.dirname(configFile), 'host.env'), path.join(cfg.state_dir, 'host-state.json'),
    path.join(process.env.CLAUDE_CONFIG_DIR ?? path.join(os.homedir(), '.claude'), '.credentials.json')].filter((f): f is string => !!f && fs.existsSync(f));
  /** Whether minds get boxes : the probe passes and the relay has a credential to add. */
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
    say(!unasked && !unreadable.length, unasked ?? (unreadable.length ? 'Claude Code does not take all of [claude_code]' : 'Claude Code takes [claude_code]'));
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
  // Minds' processes a killed host left running would act beside the sessions this host resumes (processes.ts).
  const left = await endLeftovers(store.s.processes ?? []);
  store.s.processes = [];
  store.started(process.pid, undefined, performance.timeOrigin);
  if (left.length) store.ev('leftovers_ended', { pids: left });
  // stub_claude: the release load gate's minds, no model (stub.ts); never a default.
  // The stub runs no Claude Code, so it needs no box.
  const box: Boxes = cfg.stub_claude > 0 ? { ok: false, reason: 'stub minds' } : await boxes();
  const host = new Host(cfg, bridge, cfg.stub_claude > 0 ? stubClaude(cfg.stub_claude).fn : query, store, Date.now, box);
  store.ev('host_start', { pid: process.pid, url: cfg.url, max_live: cfg.max_live, budget: cfg.budget_usd_per_hour, auth,
    stub_claude: cfg.stub_claude, isolation: cfg.isolation, boxes: box.ok, no_box: box.reason ?? null,
    claude_code: Object.keys(mindSettings(cfg.claude_code).settings), settings_notes: [...unused, ...notes] });
  for (const n of notes) console.log(`almighty-gm-host: ${n}`);
  const paid = cfg.stub_claude > 0 ? `STUB minds (no model, ${cfg.stub_claude} ms a turn)` : `models paid with ${auth}`;
  console.log(`almighty-gm-host: bridge ${cfg.url}, state ${cfg.state_dir}, max_live ${cfg.max_live}, ${paid}`);
  if (cfg.stub_claude <= 0) console.log(box.ok ? 'almighty-gm-host: each mind runs in a box of its own'
    : `almighty-gm-host: NO BOXES, minds keep the bridge only: ${box.reason}`);
  // Started by the mod (launch.ts), what it says is in the server's console, where its owner looks. A service's log stays as it was.
  if (process.env.ALMIGHTY_SERVER) host.say = line => console.log(`almighty-gm-host: ${line}`);
  let bye = false;
  const stop = async () => {
    if (bye) return;
    bye = true;
    store.ev('host_stop', {});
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
