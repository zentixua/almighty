// The owner's Claude Code settings: `[claude_code]` in host.toml, under Claude Code's own key names, reaches every mind
// through the Agent SDK's `settings`, boxed or not. A key Claude Code adds later works without a change here; the keys
// below are the host's, each for its reason, and one the owner sets all the same is said at start.
import type { Options, Query, Settings } from '@anthropic-ai/claude-agent-sdk';
import type { QueryFn } from './mind.js';

/** Keys the owner's table cannot set, and what holds in their place. */
const HOST_KEYS: { keys: RegExp; why: string }[] = [
  { keys: /^env$|Helper$|^(aws|gcp)[A-Z]/,
    why: 'credentials stay with the host: set variables in its environment (a box gets those for models and limits, none that can hold a secret)' },
  { keys: /^(permissions|sandbox)$/, why: 'the server\'s rights table says what a mind may do, and its box holds the whole process' },
  { keys: /^(hooks|disableAllHooks)$/, why: 'the host\'s own hooks keep each subagent in its scope, and a command hook would run beside minds that have no shell' },
  { keys: /^(crossSessionInbound|remoteControlAtStartup)$/, why: 'people and minds reach a mind through the server, where rights, audit and undo apply' },
  { keys: /^autoUploadSessions$/, why: 'what players say to a mind stays on this machine and at the model provider' },
  { keys: /^(allowed|denied|managed)McpServers$/, why: 'the bridge is a mind\'s only MCP server' },
  { keys: /^(enabledPlugins|pluginConfigs|extraKnownMarketplaces|additionalMarketplaces)$/, why: 'the Almighty plugin is a mind\'s only one (plugin_dir)' },
  { keys: /^agent$/, why: 'a mind\'s instruction is the server\'s' },
  { keys: /^autoMemoryEnabled$/, why: 'what a mind keeps is in the server\'s notes, where the owner sees it and undo reaches it' },
  { keys: /^effortLevel$/, why: 'the server names a mind\'s effort, else `effort` in host.toml' },
];

/** The settings every mind runs with, and the owner's keys that are not used. */
export function mindSettings(owner: Record<string, unknown>): { settings: Settings; ignored: { key: string; why: string }[] } {
  const settings: Record<string, unknown> = {};
  const ignored: { key: string; why: string }[] = [];
  for (const [key, value] of Object.entries(owner)) {
    const why = HOST_KEYS.find(h => h.keys.test(key))?.why;
    if (why) ignored.push({ key, why });
    else settings[key] = value;
  }
  return { settings: { ...settings, crossSessionInbound: 'refuse' }, ignored };
}

/** Variables of this process that no Claude Code it starts may get: the host's own bridge credential; `CLAUDE_CODE_EFFORT_LEVEL`,
 * which would override every mind's and subagent's effort (it comes from the mod and the host's setting, not from the
 * operator's shell); and what marks a child of a Claude Code shell, as a mind is a session of its own, whose notes Claude
 * Code frames as scheduled runs only without them. */
const PRIVATE_ENV = ['ALMIGHTY_TOKEN', 'ALMIGHTY_TOKEN_FILE', 'ALMIGHTY_HOST_CONFIG', 'CLAUDE_CODE_EFFORT_LEVEL',
  'CLAUDECODE', 'CLAUDE_CODE_CHILD_SESSION'];

/** The environment of a Claude Code that runs without a box. */
export function ownEnv(): Record<string, string | undefined> {
  const env: Record<string, string | undefined> = { ...process.env };
  for (const k of PRIVATE_ENV) delete env[k];
  return env;
}

/** How long Claude Code may take to start and answer a question about itself. */
const ANSWER_MS = 30_000;

/** Asks Claude Code something about itself: a session that is sent no message, so no model runs. */
export async function askClaudeCode<T>(query: QueryFn, ask: (q: Query) => Promise<T>, options: Options = {}): Promise<T> {
  const idle = async function* () { await new Promise<never>(() => {}); };
  const q = query({ prompt: idle(), options: { settingSources: [], strictMcpConfig: true, env: ownEnv(), ...options } });
  try {
    return await Promise.race([ask(q),
      new Promise<never>((_, no) => setTimeout(() => no(new Error('Claude Code did not answer')), ANSWER_MS).unref())]);
  } finally {
    q.close();
  }
}

/** A key of the owner's that Claude Code does not take, and what applies in its place (undefined: Claude Code's own
 * default). */
export interface Unreadable {
  key: string;
  value: unknown;
  instead?: unknown;
}

/** The settings in effect in a session. The SDK has it without a type; were it to go, only refused keys are known
 * (`engine.test.ts` fails then). */
async function effective(q: Query): Promise<Record<string, unknown> | undefined> {
  const ask = (q as Query & { getSettings?(): Promise<{ effective: Record<string, unknown> }> }).getSettings;
  return ask && (await ask.call(q)).effective;
}

/** The owner's table without what Claude Code does not take, each such key back at the host's default. Started with one it
 * refuses, Claude Code drops every setting given with it, the host's own too, and says so only once a session has got a
 * message. Others it passes over without a word: a size under its least, a key it reads from an organization's managed
 * settings only. Those are missing from what is in effect.
 * A value may become unreadable by an update of Claude Code, so it never stops the host. Fails when Claude Code cannot be
 * asked. */
export async function readable(query: QueryFn, owner: Record<string, unknown>, defaults: Record<string, unknown>,
  options?: Options): Promise<{ owner: Record<string, unknown>; unreadable: Unreadable[] }> {
  const { ignored } = mindSettings(owner);
  return askClaudeCode(query, async q => {
    await q.initializationResult();
    const asked = Object.entries(owner).filter(([key]) => !ignored.some(i => i.key === key));
    const refused = new Set<string>();
    for (const [key, value] of asked) {
      try {
        await q.applyFlagSettings({ [key]: value });
      } catch {
        // Refused, or is Claude Code gone? Then this fails too, and nothing is known of any key.
        await q.applyFlagSettings({});
        refused.add(key);
      }
    }
    const taken = await effective(q);
    const kept = { ...owner };
    const unreadable: Unreadable[] = [];
    for (const [key, value] of asked) {
      if (!refused.has(key) && (!taken || key in taken)) continue;
      delete kept[key];
      if (key in defaults) kept[key] = defaults[key];
      unreadable.push({ key, value, instead: defaults[key] });
    }
    return { owner: kept, unreadable };
  }, options);
}

/** What the host says of an unreadable key. The value only where it is a number, a boolean or a short plain text: a table
 * or list in the wrong place may hold what no log should. */
export function unreadableNote({ key, value, instead }: Unreadable): string {
  const plain = typeof value === 'number' || typeof value === 'boolean' || (typeof value === 'string' && /^[\w .:-]{0,40}$/.test(value));
  return `[claude_code] ${key}${plain ? ` = ${JSON.stringify(value)}` : ''} is not used: Claude Code does not take it here; `
    + (instead === undefined ? 'Claude Code\'s own default applies' : `${JSON.stringify(instead)} applies`);
}
