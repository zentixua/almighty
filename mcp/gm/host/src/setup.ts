// The first run without --config: finds the server (its folder, --server, or an address and token typed in), asks
// what pays for the model (an API key or Claude Code's own sign-in) and the hourly budget, saves the answers for this
// user only and hands main.ts the settings file. Later runs ask nothing. What the environment already gives (the token, the address, a model credential, the budget) is used
// and not asked for; its secrets are not saved, and the owner is told so. An explicit --config or ALMIGHTY_HOST_CONFIG never comes here.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline/promises';
import { Writable } from 'node:stream';
import { parseEnv } from 'node:util';
import { parse as parseToml, stringify as tomlText } from 'smol-toml';
import { Bridge, why } from './bridge.js';
import { ConfigError, envCredential, loadConfig } from './config.js';

const TOKEN = path.join('config', 'almighty', 'token');
const LEGAL = 'https://code.claude.com/docs/en/legal-and-compliance';
const KEYS = 'https://platform.claude.com/settings/keys';
const DOLLARS = 5;

/** This user's settings folder: `host.toml`, `host.env` (the API key) and `token` (one typed in). */
export function settingsDir(): string {
  return path.join(os.homedir(), '.almighty-gm-host');
}

export interface Terminal {
  /** Prints `question` and returns the line typed; `hidden`: nothing typed is shown. */
  ask(question: string, hidden?: boolean): Promise<string>;
  close(): void;
}

export interface Setup {
  /** `--server`: the server's folder; without it, the current one if it is a server's. */
  server?: string;
  cwd?: string;
  env?: NodeJS.ProcessEnv;
  dir?: string;
  /** Null: there is no terminal, so nothing can be asked. */
  terminal: (() => Terminal) | null;
  say?: (line: string) => void;
  /** Linux as root: minds get no boxes. */
  root?: boolean;
  /** Whether this system can build boxes at all (box.ts: Linux, not root). */
  boxes?: boolean;
  /** The sign-in Claude Code finds by itself, or undefined. */
  signIn: () => Promise<string | undefined>;
  /** Fails when the bridge refuses the token or does not answer. */
  tryBridge?: (url: string, token: string) => Promise<unknown>;
}

/** A server an owner may mean: its folder or address, and where its token is. */
interface Server {
  /** What to call it: the folder, else the address. */
  name: string;
  url: string;
  token_file?: string;
  /** The token itself, when no file on this machine holds it. */
  token?: string;
}

/** The settings file to start with; undefined: none, the environment alone (as before there was a setup). */
export async function firstRun(o: Setup): Promise<string | undefined> {
  const { cwd = process.cwd(), env = process.env, dir = settingsDir(), say = console.log, signIn,
    root = process.platform === 'linux' && process.getuid?.() === 0, boxes = process.platform === 'linux' && !root,
    tryBridge = (u, t) => new Bridge(u, t).minds() } = o;
  const file = path.join(dir, 'host.toml');
  const envFile = path.join(dir, 'host.env');
  const named = !!(env.ALMIGHTY_TOKEN || env.ALMIGHTY_TOKEN_FILE);
  if (o.server !== undefined && named) throw new ConfigError('--server and a token in the environment name a server each: give one');
  const here = serverIn(path.resolve(cwd, o.server ?? '.'), env, o.server !== undefined);
  const given = named ? fromEnv(env) : undefined;

  if (fs.existsSync(file)) {
    const unused: string[] = [];
    const saved = loadConfig(file, {}, unused);
    for (const s of [given, here]) if (s && !same(s, saved, dir, env)) throw new ConfigError([otherServer(s, saved, dir, file), ...unused].join('\n'));
    // Said, not followed: an owner may have written another address into the file on purpose (a tunnel, a proxy).
    if (here && here.url !== saved.url) say(`${here.name} has its bridge at ${here.url}, but ${file} says ${saved.url}. If it moved, change url there.`);
    loadKey(envFile, env);
    return file;
  }

  const credential = envCredential(env);
  // Read as the settings are, so a wrong one is refused before anything is asked.
  const budget = env.ALMIGHTY_HOST_BUDGET_USD_PER_HOUR
    ? loadConfig(undefined, { ALMIGHTY_HOST_BUDGET_USD_PER_HOUR: env.ALMIGHTY_HOST_BUDGET_USD_PER_HOUR }).budget_usd_per_hour : undefined;
  if (!o.terminal) {
    // A service that has always run on the environment alone goes on doing so.
    if (given) return undefined;
    const missing = [here ? '' : `the server (run it in the server's folder, or give --server <folder>, or ALMIGHTY_URL and ALMIGHTY_TOKEN_FILE)`,
      credential ? '' : 'what pays for the model (ANTHROPIC_API_KEY or CLAUDE_CODE_OAUTH_TOKEN)', budget !== undefined ? '' : 'the most dollars an hour (ALMIGHTY_HOST_BUDGET_USD_PER_HOUR)'].filter(Boolean);
    if (missing.length) {
      throw new ConfigError(`not set up yet, and there is no terminal to ask in. Missing: ${missing.join('; ')}. `
        + 'Run it once in a terminal, or give --config <host.toml>');
    }
  }

  const terminal = o.terminal?.();
  try {
    const ask = (q: string, hidden?: boolean) => terminal!.ask(q, hidden).then(a => a.trim());
    let server = given ?? here;
    if (server) say(`Server: ${server.name} (bridge ${server.url})`);
    else server = await askServer(ask, say, tryBridge, env.ALMIGHTY_URL);

    if (root) {
      say('You are root. Minds get their own shell and files only in boxes, and boxes need an ordinary user: as root,');
      say('minds keep only the game. To have boxes, stop here (Ctrl+C) and run this as a user who can read the server\'s token.');
    }
    let key = '';
    if (credential) say(`Models are paid with ${credential}, found in the environment.`);
    if (!credential) {
      say('What pays for the model: a Claude API key, or what Claude Code is signed in with on this machine, such as a subscription.');
    }
    while (!credential && !key) {
      key = await ask(`Claude API key (create one at ${KEYS}; it stays hidden), or Enter for Claude Code's sign-in: `, true);
      if (key.startsWith('sk-ant-oat')) {
        // Saved as an API key it would only fail at the first line a player writes.
        say('That is a subscription token, not an API key. Set it as CLAUDE_CODE_OAUTH_TOKEN and run this again, or press Enter.');
        key = '';
      } else if (key && !/^[\w.-]+$/.test(key)) {
        say('That is not an API key: a key is one word of letters, digits, "-" and "_".');
        key = '';
      } else if (!key) {
        const found = await signIn().catch(() => undefined);   // it could not look: the key is asked for again
        if (found) {
          say(`Claude Code found ${found}, and the minds will use it.`);
          // Said only where another credential would change it: elsewhere there are no boxes whoever pays.
          if (boxes) {
            say('With it they get no boxes, so no shell or files of their own: those need an API key, or a token from');
            say('`claude setup-token` in CLAUDE_CODE_OAUTH_TOKEN.');
          }
          say(`Whom a Claude plan may serve: ${LEGAL}`);
          break;
        }
        say('Claude Code is not signed in for this user, and the game master cannot answer without a sign-in or a key. To sign in: claude auth login');
      }
    }
    const dollars = budget ?? await askDollars(ask, say);

    // The settings file last: without it the next run asks again.
    fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
    fs.chmodSync(dir, 0o700);
    if (server.token && !env.ALMIGHTY_TOKEN) {
      server.token_file = path.join(dir, 'token');
      savePrivate(server.token_file, server.token + '\n');
    }
    fs.rmSync(envFile, { force: true });
    if (key) savePrivate(envFile, `# Read by almighty-gm-host at its start.\nANTHROPIC_API_KEY=${key}\n`);
    savePrivate(file, '# Written by almighty-gm-host at its first run. Every setting: docs/reference/gm-host.md\n' + tomlText({
      url: server.url,
      ...(server.token_file ? { token_file: server.token_file } : {}),
      budget_usd_per_hour: dollars,
    }) + '\n');
    say(`Saved in ${dir}, for this user only. The same command starts it again without questions.`);
    const unsaved = [env.ALMIGHTY_TOKEN ? 'the token (ALMIGHTY_TOKEN)' : '', credential ? `the model credential (${credential})` : ''].filter(Boolean);
    if (unsaved.length) say(`Not saved, because it came from the environment: ${unsaved.join(' and ')}. Set it there for every start.`);
  } finally {
    terminal?.close();
  }
  loadKey(envFile, env);
  return file;
}

/** The server whose folder this is: its token file, and its bridge's address from the mod's own settings. */
export function serverIn(folder: string, env: NodeJS.ProcessEnv = {}, must = false): Server | undefined {
  const token_file = path.join(folder, TOKEN);
  if (!fs.existsSync(token_file)) {
    if (must) throw new ConfigError(`no ${TOKEN} in ${folder}, or this user may not read it: start the server once with Almighty`);
    return undefined;
  }
  try {
    fs.accessSync(token_file, fs.constants.R_OK);
  } catch {
    throw new ConfigError(`this user may not read ${token_file}: run this as the server's own user, or let this one read it`);
  }
  if (env.ALMIGHTY_URL) return { name: folder, url: env.ALMIGHTY_URL.replace(/\/+$/, ''), token_file };
  const settings = path.join(folder, 'config', 'almighty-common.toml');
  let b: Record<string, unknown> = {};
  if (fs.existsSync(settings)) {
    try {
      b = (parseToml(fs.readFileSync(settings, 'utf8')).bridge ?? {}) as Record<string, unknown>;
    } catch (e) {
      throw new ConfigError(`${settings}: ${(e as Error).message}`);
    }
  }
  if (b.enabled === false) throw new ConfigError(`the bridge is off: set enabled = true under [bridge] in ${settings} and restart the server`);
  const port = Number(b.port ?? 25650);
  // A certificate is made for a name, not for this machine's loopback address.
  if (b.tls_cert) {
    if (!b.public_url) throw new ConfigError(`the bridge in ${folder} speaks HTTPS: give the address its certificate is for in ALMIGHTY_URL`);
    return { name: folder, url: String(b.public_url).replace(/\/+$/, ''), token_file };
  }
  const host = String(b.host || '127.0.0.1');
  const at = host === '0.0.0.0' || host === '::' ? '127.0.0.1' : host.includes(':') ? `[${host.replace(/^\[|\]$/g, '')}]` : host;
  return { name: folder, url: `http://${at}:${port}`, token_file };
}

function fromEnv(env: NodeJS.ProcessEnv): Server {
  const cfg = loadConfig(undefined, env);
  return { name: cfg.url, url: cfg.url, ...(env.ALMIGHTY_TOKEN ? { token: env.ALMIGHTY_TOKEN.trim() } : { token_file: path.resolve(cfg.token_file) }) };
}

const real = (f: string) => { try { return fs.realpathSync(f); } catch { return path.resolve(f); } };
const text = (f: string) => { try { return fs.readFileSync(f, 'utf8').trim(); } catch { return undefined; } };

/** Whether `s` is the server the saved settings are for. By the token's file; by the token itself only where one of the
 * two was typed in, because a copied server folder keeps its token. */
function same(s: Server, saved: { url: string; token_file: string }, dir: string, env: NodeJS.ProcessEnv): boolean {
  if (env.ALMIGHTY_URL && s.url !== saved.url) return false;
  if (!saved.token_file) return s.url === saved.url;
  if (s.token_file && real(s.token_file) === real(saved.token_file)) return true;
  if (s.token_file && real(saved.token_file) !== real(path.join(dir, 'token'))) return false;
  const token = s.token ?? (s.token_file && text(s.token_file));
  return !!token && token === text(saved.token_file);
}

function otherServer(s: Server, saved: { url: string; token_file: string }, dir: string, file: string): string {
  const typed = !saved.token_file || real(saved.token_file) === real(path.join(dir, 'token'));
  const savedFor = typed ? saved.url : saved.token_file.endsWith(TOKEN) ? saved.token_file.slice(0, -TOKEN.length - 1) : saved.token_file;
  const [ours, theirs] = savedFor === s.name ? [`${savedFor} at ${saved.url}`, `${s.name} at ${s.url}`] : [savedFor, s.name];
  return `the settings in ${file} are for the server ${ours}, not for ${theirs}. Nothing was started. Each server needs `
    + `a host of its own: for ${s.name}, give --config <another host.toml> with its own url, token_file and state_dir`;
}

/** The saved key, unless the environment brings a credential of its own. */
function loadKey(file: string, env: NodeJS.ProcessEnv) {
  if (envCredential(env) || !fs.existsSync(file)) return;
  for (const [k, v] of Object.entries(parseEnv(fs.readFileSync(file, 'utf8')))) if (!env[k]) env[k] = v;   // an empty variable is none, as in envCredential
}

function savePrivate(file: string, content: string) {
  fs.rmSync(file, { force: true });   // `mode` counts only for a new file
  fs.writeFileSync(file, content, { mode: 0o600 });
}

type Ask = (q: string, hidden?: boolean) => Promise<string>;

async function askServer(ask: Ask, say: (l: string) => void, tryBridge: NonNullable<Setup['tryBridge']>, known?: string): Promise<Server> {
  say('This folder is not a Minecraft server that has run Almighty (it has no config/almighty/token). If the server is on');
  say('this machine, stop here (Ctrl+C) and run this in its folder. For a server elsewhere, open a tunnel to its bridge first.');
  for (;;) {
    let url = known ?? (await ask('Address of the bridge [http://127.0.0.1:25650]: ') || 'http://127.0.0.1:25650');
    if (!/^https?:\/\//i.test(url)) url = `http://${url}`;
    if (!URL.canParse(url)) { say(`${url} is not an address.`); known = undefined; continue; }
    url = url.replace(/\/+$/, '').replace(/\/(mcp|rpc)$/, '');
    if (/^http:/i.test(url) && !/^(localhost|127\.[\d.]+|\[::1\])$/.test(new URL(url).hostname))
      say('Careful: over plain http:// everyone on the way can read the token. Use a tunnel or HTTPS.');
    const token = await ask('Token (the server\'s config/almighty/token; it stays hidden): ', true);
    if (!/^[\x21-\x7e]+$/.test(token)) { say('A token is one word.'); continue; }
    try {
      await tryBridge(url, token);
      return { name: url, url, token };
    } catch (e) {
      say(`${url}: ${why(e)}. Try again, or stop with Ctrl+C.`);
      known = undefined;
    }
  }
}

async function askDollars(ask: Ask, say: (l: string) => void): Promise<number> {
  for (;;) {
    const a = await ask(`Most dollars the game master may spend in an hour (0: no limit) [${DOLLARS}]: `);
    const n = a ? Number(a.replace(/^\$|\$$/g, '').trim().replace(',', '.') || NaN) : DOLLARS;
    if (Number.isFinite(n) && n >= 0) return n;
    say('A number, such as 5 or 2.50.');
  }
}

/** Questions on this terminal. Node has no hidden prompt: readline edits the line as always, and its output is dropped.
 * Shown only while a visible question is open: a key pasted too early, while the bridge is tried, stays hidden too. */
export function terminal(): Terminal {
  let hidden = true;
  const out = new Writable({ write(c, _e, done) { if (!hidden) process.stdout.write(c); done(); } });
  Object.defineProperty(out, 'columns', { get: () => process.stdout.columns });
  // No history: the up arrow in a later question would bring the key back in plain sight.
  const rl = readline.createInterface({ input: process.stdin, output: out, terminal: true, historySize: 0 });
  const stop = new AbortController();
  rl.on('close', () => stop.abort());
  return {
    async ask(question, secret = false) {
      if (secret) process.stdout.write(question);
      hidden = secret;
      try {
        return await rl.question(secret ? '' : question, { signal: stop.signal });
      } catch {
        throw new ConfigError('stopped before every question was answered: nothing was saved or started');
      } finally {
        hidden = true;
        if (secret || stop.signal.aborted) process.stdout.write('\n');
      }
    },
    close: () => rl.close(),
  };
}
