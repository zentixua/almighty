#!/usr/bin/env node
// almighty-gm-host [--config host.toml] [--check]
import fs from 'node:fs';
import path from 'node:path';
import { parseArgs } from 'node:util';
import { query } from '@anthropic-ai/claude-agent-sdk';
import { Bridge } from './bridge.js';
import { authMode, loadConfig, NO_CREDENTIAL, readToken } from './config.js';
import { serveControl } from './control.js';
import { Host } from './host.js';
import { endLeftovers } from './leftovers.js';
import { stubClaude } from './stub.js';
import { Store } from './state.js';

async function main() {
  const { values } = parseArgs({
    options: { config: { type: 'string' }, check: { type: 'boolean', default: false }, help: { type: 'boolean' } },
  });
  if (values.help) {
    console.log('almighty-gm-host [--config host.toml] [--check]   (README.md: settings and environment)');
    return;
  }
  const cfg = loadConfig(values.config ?? process.env.ALMIGHTY_HOST_CONFIG);
  const bridge = new Bridge(cfg.url, readToken(cfg), cfg.worker);
  const auth = authMode();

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
    if (cfg.stub_claude > 0) console.log(`     STUB minds: no model, no credential needed`);
    else say(auth !== undefined, auth ? `models are paid with ${auth}` : NO_CREDENTIAL);
    process.exitCode = ok ? 0 : 1;
    return;
  }

  // Fail closed: real minds only on a credential given to this host (config.ts, NO_CREDENTIAL).
  if (cfg.stub_claude === 0 && auth === undefined) throw new Error(NO_CREDENTIAL);
  const store = new Store(cfg.state_dir);
  // Minds' processes a killed host left running would act beside the sessions this host resumes (leftovers.ts).
  const left = cfg.stub_claude > 0 ? [] : await endLeftovers(path.join(store.dir, 'minds'));
  if (left.length) store.ev('leftovers_ended', { pids: left });
  // stub_claude: the release load gate's minds, no model (stub.ts); never a default.
  const host = new Host(cfg, bridge, cfg.stub_claude > 0 ? stubClaude(cfg.stub_claude).fn : query, store);
  store.ev('host_start', { pid: process.pid, url: cfg.url, max_live: cfg.max_live, budget: cfg.budget_usd_per_hour, auth,
    stub_claude: cfg.stub_claude });
  const paid = cfg.stub_claude > 0 ? `STUB minds (no model, ${cfg.stub_claude} ms a turn)` : `models paid with ${auth}`;
  console.log(`almighty-gm-host: bridge ${cfg.url}, state ${cfg.state_dir}, max_live ${cfg.max_live}, ${paid}`);
  const control = cfg.control_socket ? await serveControl(cfg.control_socket, host) : undefined;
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
