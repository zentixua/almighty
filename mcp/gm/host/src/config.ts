// Settings: defaults, then an optional host.toml (or .json), then environment variables. A key the host does not know is
// named and passed over: an update that drops a setting must not keep the host from starting. A wrong value is an error.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { parse as parseToml } from 'smol-toml';

export interface Config {
  /** The bridge, without a path (`/rpc` and `/mcp` are added). */
  url: string;
  /** The host agent's token file; `ALMIGHTY_TOKEN` in the environment wins. */
  token_file: string;
  /** Local state (cursor, task sets, spend window) and each mind's working directory. */
  state_dir: string;
  /** Live Claude Code processes at once (0: no cap); past it the least recently used idle mind is parked. */
  max_live: number;
  /** US dollars per sliding hour over every mind (0: none). Reached: no new turn starts, background tasks stop. */
  budget_usd_per_hour: number;
  /** A mind whose effort the mod leaves empty gets this one (measured: low for conversations). */
  effort: string;
  /** The Almighty plugin (skills, the `worker` subagent), loaded by path. */
  plugin_dir: string;
  /** Time zone of the envelope clock (IANA name); empty: the host's own. */
  time_zone: string;
  /** Seconds one `host.poll` may wait for news. */
  poll_wait_s: number;
  /** Seconds no new turn starts after the provider's rate limit or overload, when the provider names no reset time. */
  model_limit_pause_s: number;
  /** Test runs only (the release load gate, tools/live/gate.py): > 0 runs every mind on the stub (stub.ts), no model,
   * each turn saying one line to each person it read after this many milliseconds. 0 (the default): Claude Code. */
  stub_claude: number;
  /** `box` (the default): each mind's whole Claude Code runs in a box of its own (box.ts); where none can be built,
   * minds keep the bridge only. `none`: the owner's explicit choice on their own machine: minds holding `engine` get
   * the full toolset without a box (host access as this user); the rest keep the bridge only. */
  isolation: 'box' | 'none';
  workspace: Workspace;
  /** `[claude_code]`: Claude Code's own settings for every mind (claude-code.ts), over the defaults key by key. */
  claude_code: Record<string, unknown>;
}

/** `[workspace]`: what a box may use. */
export interface Workspace {
  /** Resident memory of everything in one box, MiB (0: no cap). Over it, the largest work process is ended. */
  mem_mb: number;
  /** A mind's folder on disk, MiB (0: no cap). Over it, the box is stopped and the mind told to free space. */
  disk_mb: number;
  /** With `web`: the hosts a box may reach (`example.com`, `*.example.com`); empty: any public host. */
  domains: string[];
  /** Paths no box may read, beside this user's home and the host's state (server folders outside home, other secrets). */
  deny_read: string[];
  /** Folders under a denied path a box may read (tools installed there). */
  read_only: string[];
}

const HERE = path.dirname(fileURLToPath(import.meta.url));

/** The plugin: inside the installed package (pack.mjs puts it there), else the checkout's plugin/almighty. */
function pluginDir(): string {
  const root = path.resolve(HERE, '..', '..');   // dist/src/config.js → the package
  const own = path.join(root, 'plugin', 'almighty');
  return fs.existsSync(own) ? own : path.resolve(root, '..', '..', '..', 'plugin', 'almighty');
}

export function defaults(): Config {
  return {
    url: 'http://127.0.0.1:25650',
    token_file: '',
    state_dir: path.join(os.homedir(), '.local', 'state', 'almighty-gm-host'),
    max_live: 8,
    budget_usd_per_hour: 0,
    effort: 'low',
    plugin_dir: pluginDir(),
    time_zone: '',
    poll_wait_s: 25,
    model_limit_pause_s: 30,
    stub_claude: 0,
    isolation: 'box',
    workspace: { mem_mb: 1024, disk_mb: 2048, domains: [], deny_read: [], read_only: [] },
    // A stand-in acts with the mind's rights, so the default is no weak model. Claude Code passes over the mind's own
    // model, so two families leave one for a mind on either.
    // Every request reads the whole conversation again. Left alone, a boxed Claude Code lets it grow to about 967,000 tokens
    // (a box fetches no feature flags, and the smaller window for models of a million is one).
    claude_code: { fallbackModel: ['sonnet', 'opus'], autoCompactWindow: 200_000 },
  };
}

const ENV: Record<string, keyof Config> = {
  ALMIGHTY_URL: 'url',
  ALMIGHTY_TOKEN_FILE: 'token_file',
  ALMIGHTY_HOST_STATE_DIR: 'state_dir',
  ALMIGHTY_HOST_MAX_LIVE: 'max_live',
  ALMIGHTY_HOST_BUDGET_USD_PER_HOUR: 'budget_usd_per_hour',
  ALMIGHTY_HOST_PLUGIN_DIR: 'plugin_dir',
};

export class ConfigError extends Error {}

/** Settings of earlier versions, and what holds in their place. */
const GONE: Record<string, string> = {
  worker: 'it is gone, the host always calls itself `host`',
  default_model: 'Claude Code\'s own default holds, or the model named in ANTHROPIC_MODEL in the host\'s environment',
  models: 'Claude Code knows the names itself; ANTHROPIC_DEFAULT_OPUS_MODEL and its like in the host\'s environment pin one',
  compact_at_tokens: 'Claude Code shortens a long conversation itself: autoCompactWindow in [claude_code]',
  control_socket: 'it is gone, Claude Code shortens a long conversation itself',
};

/** Variables of earlier versions, by the setting they stood for. */
const GONE_ENV: Record<string, string> = { ALMIGHTY_HOST_CONTROL_SOCKET: 'control_socket' };

/** `file:line` of a TOML key at the top of the file or in `table`: for the owner's eye alone. The parser tells no lines, so
 * where the plain `key = value` stands not exactly once, it is the file alone. */
function lineOf(file: string, text: string): (key: string, table?: string) => string {
  const lines = file.endsWith('.json') ? [] : text.split(/\r?\n/);
  return (key, table) => {
    const found: number[] = [];
    let current: string | undefined;
    for (const [i, line] of lines.entries()) {
      const header = /^\s*\[+\s*"?([\w-]+)"?\s*\]+\s*(#.*)?$/.exec(line)?.[1];
      if (header !== undefined) current = header;
      if (header === key && !table || current === table && /^\s*"?([\w-]+)"?\s*=/.exec(line)?.[1] === key) found.push(i + 1);
    }
    return found.length === 1 ? `${file}:${found[0]}` : file;
  };
}

function apply(cfg: Config, src: Record<string, unknown>, at: (key: string, table?: string) => string, notes: string[]) {
  const base = defaults();
  const unknown = (k: string, where: string) => notes.push(`${where}: ${k} is not used: ${Object.hasOwn(GONE, k) ? GONE[k] : 'the host knows no such setting (docs: GM host settings)'}`);
  for (const [k, v] of Object.entries(src)) {
    const where = at(k);
    if (!Object.hasOwn(base, k)) { unknown(k, where); continue; }
    const key = k as keyof Config;
    const want = typeof base[key];
    if (key === 'workspace' || key === 'claude_code') {
      if (typeof v !== 'object' || v === null || Array.isArray(v)) throw new ConfigError(`${where}: ${key} must be a table`);
    }
    if (key === 'claude_code') {
      Object.assign(cfg.claude_code, v);
    } else if (key === 'workspace') {
      for (const [f, x] of Object.entries(v as object)) {
        const w = cfg.workspace as unknown as Record<string, unknown>;
        const where = at(f, 'workspace');
        if (!Object.hasOwn(base.workspace, f)) { unknown(`workspace.${f}`, where); continue; }
        if (Array.isArray(w[f])) {
          if (!Array.isArray(x) || x.some(e => typeof e !== 'string' || !e)) throw new ConfigError(`${where}: workspace.${f} must be a list of strings`);
          w[f] = [...x];
        } else {
          const n = typeof x === 'string' ? Number(x) : x;
          if (typeof n !== 'number' || !Number.isFinite(n) || n < 0) throw new ConfigError(`${where}: workspace.${f} must be a number ≥ 0`);
          w[f] = n;
        }
      }
    } else if (key === 'isolation') {
      if (v !== 'box' && v !== 'none') throw new ConfigError(`${where}: isolation must be "box" or "none"`);
      cfg.isolation = v;
    } else if (want === 'number') {
      const n = typeof v === 'string' ? Number(v) : v;
      if (typeof n !== 'number' || !Number.isFinite(n) || n < 0) throw new ConfigError(`${where}: ${k} must be a number ≥ 0`);
      (cfg as any)[key] = n;
    } else {
      if (typeof v !== 'string') throw new ConfigError(`${where}: ${k} must be a string`);
      (cfg as any)[key] = v;
    }
  }
}

/** Reads the settings: `file` (TOML, or JSON by its extension) when given, then the environment. `notes` gets a line for
 * each key that is not used. */
export function loadConfig(file: string | undefined, env: NodeJS.ProcessEnv = process.env, notes: string[] = []): Config {
  const cfg = defaults();
  let at: (key: string, table?: string) => string = () => 'environment';
  if (file) {
    const text = fs.readFileSync(file, 'utf8');
    let data: Record<string, unknown>;
    try {
      data = file.endsWith('.json') ? JSON.parse(text) : (parseToml(text) as Record<string, unknown>);
    } catch (e) {
      throw new ConfigError(`${file}: ${(e as Error).message}`);
    }
    at = lineOf(file, text);
    apply(cfg, data, at, notes);
  }
  const fromEnv: Record<string, unknown> = {};
  for (const [name, key] of Object.entries(ENV)) if (env[name]) fromEnv[key] = env[name];
  apply(cfg, fromEnv, () => 'environment', notes);
  for (const [name, key] of Object.entries(GONE_ENV)) if (env[name]) notes.push(`environment: ${name} is not used: ${GONE[key]}`);
  cfg.url = cfg.url.replace(/\/+$/, '');
  if (cfg.time_zone) {
    try {
      new Intl.DateTimeFormat('en', { timeZone: cfg.time_zone });
    } catch {
      throw new ConfigError(`${at('time_zone')}: time_zone: unknown zone "${cfg.time_zone}"`);
    }
  }
  return cfg;
}

/** The host agent's token: `ALMIGHTY_TOKEN`, else the token file. */
export function readToken(cfg: Config, env: NodeJS.ProcessEnv = process.env): string {
  if (env.ALMIGHTY_TOKEN) return env.ALMIGHTY_TOKEN.trim();
  if (!cfg.token_file) throw new ConfigError('no token: set token_file (or ALMIGHTY_TOKEN_FILE, ALMIGHTY_TOKEN)');
  return fs.readFileSync(cfg.token_file, 'utf8').trim();
}

/** The model option a mind is started with: the mod's name as it is (Claude Code resolves an alias and refuses an
 * unknown name), or none, so Claude Code's own default applies (an owner pins it with Claude Code's
 * `ANTHROPIC_MODEL` and `ANTHROPIC_DEFAULT_*_MODEL`). */
export function modelOption(model: string | undefined): { model?: string } {
  const m = model?.trim();
  return m ? { model: m } : {};
}

/** The model credential the environment holds, as Claude Code's own order decides (never the secret). */
export function envCredential(env: NodeJS.ProcessEnv = process.env): string | undefined {
  if (env.CLAUDE_CODE_USE_BEDROCK || env.CLAUDE_CODE_USE_VERTEX || env.CLAUDE_CODE_USE_FOUNDRY) return 'a cloud provider';
  if (env.ANTHROPIC_AUTH_TOKEN) return 'a gateway token (ANTHROPIC_AUTH_TOKEN)';
  if (env.ANTHROPIC_API_KEY) return 'API credits (ANTHROPIC_API_KEY)';
  if (env.CLAUDE_CODE_OAUTH_TOKEN) return 'a subscription token (CLAUDE_CODE_OAUTH_TOKEN, claude setup-token)';
  return undefined;
}

/** Which credential Claude Code will use. */
export function authMode(env: NodeJS.ProcessEnv = process.env): string {
  return envCredential(env) ?? 'the login of this user (claude auth login), if there is one';
}
