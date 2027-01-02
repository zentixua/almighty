// A scope per subagent: a mind's subagents call the bridge with the mind's one token, so for the server
// they are one principal with one current scope. Workers that each `scope open` moved it for all of them, and
// stopping one worker (`TaskStop`) left its server work running. The host knows each subagent (the SDK's hooks carry
// `agent_id`), so it stamps each subagent's bridge call with a scope of its own, a child of the mind's current scope,
// and stops that scope when the mind stops the subagent. The server resolves `scope` per call (Dispatch, Scopes.callScope).
//
// Its shell gets the same scope as `ALMIGHTY_SCOPE`, which `gm` (gm.ts) sends with each call. Known limit: a raw `curl` to
// the bridge carries none unless it passes `scope` itself; it acts in the mind's current scope.
import type { HookCallbackMatcher, HookEvent, HookInput, HookJSONOutput } from '@anthropic-ai/claude-agent-sdk';
import { quote } from './box-spec.js';

/** A bridge call made with the mind's own token (as the mind: its own scopes, no other mind's). */
export type MindCall = (method: string, params: Record<string, unknown>) => Promise<any>;

/** How deep a scope tree goes below its root (the mod's `ScopePaths.MAX_DEPTH`). */
export const MAX_DEPTH = 6;
/** A subagent's id as Claude Code makes it. */
const AGENT_ID = /^a[0-9a-f]{16}$/;
/** The prefix of the bridge's tools as Claude Code names them. */
const TOOL_PREFIX = 'mcp__almighty__';
/** The mind's voice: what brings its words to people and to other minds. */
const VOICE = `${TOOL_PREFIX}say`;
/** What a helper that speaks is told: where its words go instead. */
const ONE_VOICE = 'Only the conversation you work for speaks, to people and to other minds: put this in your report, or send it to ' +
  '`main` with SendMessage while you go on, and it tells them. A game\'s own announcements belong in its rule or script.';
/** The tools that run a shell command (`command`). */
const SHELLS = ['Bash', 'Monitor'];

/**
 * The subagent's scope below `current`: `<slug>-<first 8 of its id>`, slug the agent type after its last `:`
 * (`almighty:worker` -> `worker`), plain letters only, at most 20; a further start of one stopped before gets `-<n>`.
 * Undefined when `current` is already at the depth limit: the subagent then shares it.
 */
export function subagentPath(current: string, agentType: string | undefined, agentId: string, restart = 0): string | undefined {
  if ((current.match(/\//g) ?? []).length >= MAX_DEPTH) return undefined;
  // A segment is at most 32: 20 + "-" + 8, and a restart's "-<n>" takes from the slug.
  const tail = restart > 0 ? `-${restart + 1}` : '';
  const slug = (agentType ?? '').split(':').pop()!.replace(/[^A-Za-z0-9_-]/g, '').slice(0, 20 - Math.max(0, tail.length - 3)) || 'agent';
  const id = agentId.replace(/[^A-Za-z0-9]/g, '').slice(0, 8) || 'x';
  return `${current}/${slug}-${id}${tail}`;
}

/** How many subagents the host remembers per mind (oldest forgotten first; a forgotten one gets a fresh scope). */
export const MAX_REMEMBERED = 500;

export class Subscopes {
  /** Subagent id -> its scope (undefined: it shares the mind's current scope). Kept after a stop, so its later calls
   * meet the stopped scope (409) until a new start. */
  private readonly paths = new Map<string, Promise<string | undefined>>();
  /** Subagent id -> how many times the mind stopped it (started again, it gets a fresh scope). */
  private readonly stops = new Map<string, number>();
  /** A subagent's name (`Agent {name}`) -> its id: `SendMessage` takes either. */
  private readonly names: Map<string, string>;

  /** `names` are those a host before this one kept with `keepNames`, which gets them all when one is added. */
  constructor(private call: MindCall, private log: (ev: string, data: Record<string, unknown>) => void,
    names: [string, string][] = [], private keepNames: (names: [string, string][]) => void = () => {}) {
    this.names = new Map(names);
  }

  /** The hooks for `query()`'s options. */
  hooks(): Partial<Record<HookEvent, HookCallbackMatcher[]>> {
    return {
      SubagentStart: [{ hooks: [async input => { this.start(input); return {}; }] }],
      PreToolUse: [
        { matcher: `${TOOL_PREFIX}.*`, hooks: [async input => this.stamp(input)] },
        { matcher: 'SendMessage', hooks: [async input => this.address(input)], onFailure: 'block' },
        { matcher: 'Agent', hooks: [async input => this.here(input)], onFailure: 'block' },
        { matcher: SHELLS.join('|'), hooks: [async input => this.shell(input)] },
      ],
      PostToolUse: [
        { matcher: 'Agent', hooks: [async input => { this.named(input); return {}; }] },
      ],
    };
  }

  /** A subagent started: its scope is fixed now, below the mind's current scope at its start. */
  start(input: HookInput) {
    if (input.hook_event_name !== 'SubagentStart') return;
    // Started again after the mind stopped it: a fresh scope (the stopped one refuses its work).
    if (this.stops.has(input.agent_id)) this.paths.delete(input.agent_id);
    this.pathOf(input.agent_id, input.agent_type);
  }

  /** The mind started a named subagent: `SendMessage` may name it instead of its id. */
  named(input: HookInput) {
    if (input.hook_event_name !== 'PostToolUse' || input.tool_name !== 'Agent') return;
    const name = (input.tool_input as { name?: unknown } | undefined)?.name;
    const id = (input.tool_response as { agentId?: unknown } | undefined)?.agentId;
    if (typeof name !== 'string' || typeof id !== 'string') return;
    this.remember(this.names, name, id);
    this.keepNames([...this.names]);
  }

  /**
   * One voice: people hear the mind, and a subagent of any kind, or one of its own, gives its result to whoever started it, as in
   * any Claude Code. A fork has the person's line in its conversation and would answer it a second time; Claude Code gives no
   * setting that takes a tool from a fork, so its call is refused here. Every other bridge call of a subagent acts in its
   * scope, always (a value the model gave is replaced: a subagent never acts
   * outside its own). Allowed with it, so the changed input is what runs. The main thread's calls are untouched.
   */
  async stamp(input: HookInput): Promise<HookJSONOutput> {
    if (input.hook_event_name !== 'PreToolUse' || !input.agent_id || !input.tool_name.startsWith(TOOL_PREFIX)) return {};
    if (input.tool_name === VOICE) {
      return { hookSpecificOutput: { hookEventName: 'PreToolUse', permissionDecision: 'deny', permissionDecisionReason: ONE_VOICE } };
    }
    const path = await this.pathOf(input.agent_id, input.agent_type);
    if (!path) return {};
    const given = input.tool_input && typeof input.tool_input === 'object' ? input.tool_input as Record<string, unknown> : {};
    return {
      hookSpecificOutput: { hookEventName: 'PreToolUse', permissionDecision: 'allow', updatedInput: { ...given, scope: path } },
    };
  }

  /** A subagent's shell knows its scope, so that what its command calls (`gm`) acts there. The main thread's is untouched. */
  async shell(input: HookInput): Promise<HookJSONOutput> {
    if (input.hook_event_name !== 'PreToolUse' || !input.agent_id || !SHELLS.includes(input.tool_name)) return {};
    const given = input.tool_input as Record<string, unknown> | undefined;
    const path = typeof given?.command === 'string' ? await this.pathOf(input.agent_id, input.agent_type) : undefined;
    if (!path) return {};
    return {
      hookSpecificOutput: { hookEventName: 'PreToolUse', permissionDecision: 'allow',
        updatedInput: { ...given, command: `export ALMIGHTY_SCOPE=${quote(path)}\n${given!.command}` } },
    };
  }

  /**
   * `SendMessage` reaches the mind's own subagents (and `main`, from a subagent) and nothing else. A subagent's name is
   * replaced by its id, which stays the same subagent's whatever else bears that name.
   */
  address(input: HookInput): HookJSONOutput {
    if (input.hook_event_name !== 'PreToolUse' || input.tool_name !== 'SendMessage') return {};
    const given = input.tool_input && typeof input.tool_input === 'object' ? input.tool_input as Record<string, unknown> : {};
    const to = typeof given.to === 'string' ? given.to : '';
    const id = to === 'main' || AGENT_ID.test(to) ? to : this.names.get(to);
    return {
      hookSpecificOutput: id === undefined
        ? { hookEventName: 'PreToolUse', permissionDecision: 'deny', permissionDecisionReason:
          'SendMessage reaches only your own subagents: give the agentId its start returned. Other minds are reached with Almighty\'s `mind` tool.' }
        : { hookEventName: 'PreToolUse', permissionDecision: 'allow', updatedInput: { ...given, to: id } },
    };
  }

  /** A subagent runs in its mind's own process, where its bridge calls get their scope: `isolation: "remote"` asks for a
   * cloud session instead. Claude Code has no setting for this; a worktree stays the mind's to choose. */
  here(input: HookInput): HookJSONOutput {
    if (input.hook_event_name !== 'PreToolUse' || input.tool_name !== 'Agent') return {};
    if ((input.tool_input as { isolation?: unknown } | undefined)?.isolation !== 'remote') return {};
    return {
      hookSpecificOutput: { hookEventName: 'PreToolUse', permissionDecision: 'deny', permissionDecisionReason:
        'Subagents run here, beside you: start it again without `isolation: "remote"`.' },
    };
  }

  /**
   * A subagent was stopped, by the mind, the host or an interrupt (its task id is its own id): its scope stops, as the mind, so its
   * jobs, rules, bots and areas end in one tick and its calls in flight are fenced. A subagent that finishes on its own
   * is left alone: what it left running stays in its scope until the mind stops it by name.
   */
  async stopped(id: string) {
    const pending = this.paths.get(id);
    if (!pending) return;   // a shell command, or a subagent that never reached the bridge's hooks
    // Its path stays: a call of it still in flight meets the stopped scope, never a fresh one.
    this.remember(this.stops, id, (this.stops.get(id) ?? 0) + 1);
    const path = await pending;
    if (!path) return;
    try {
      await this.call('scope.stop', { name: path });
      this.log('subagent_scope_stopped', { agent: id, scope: path });
    } catch (e) {
      // 404: it made nothing on the server (no call, so no scope).
      this.log('subagent_scope_stop_failed', { agent: id, scope: path, error: String(e).slice(0, 300) });
    }
  }

  private pathOf(agentId: string, agentType: string | undefined): Promise<string | undefined> {
    let p = this.paths.get(agentId);
    if (!p) {
      const restart = this.stops.get(agentId) ?? 0;
      p = this.call('scopes', {}).then(r => {
        const current = typeof r?.current === 'string' ? r.current : undefined;
        if (!current) throw new Error('scopes: no current scope');
        const path = subagentPath(current, agentType, agentId, restart);
        if (!path) this.log('subagent_scope_shared', { agent: agentId, scope: current, why: `${MAX_DEPTH} levels deep` });
        return path;
      }).catch(e => {
        // Without its own scope the subagent acts in the mind's current one; said in the log.
        this.log('subagent_scope_unknown', { agent: agentId, error: String(e).slice(0, 300) });
        this.paths.delete(agentId);
        return undefined;
      });
      this.remember(this.paths, agentId, p);
    }
    return p;
  }

  private remember<V>(m: Map<string, V>, k: string, v: V) {
    m.delete(k);
    m.set(k, v);
    while (m.size > MAX_REMEMBERED) m.delete(m.keys().next().value as string);
  }
}
