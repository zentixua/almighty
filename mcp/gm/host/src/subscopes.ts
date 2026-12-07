// A scope per subagent (game 07.12): a mind's subagents call the bridge with the mind's one token, so for the server
// they are one principal with one current scope. Workers that each `scope open` moved it for all of them, and
// stopping one worker (`TaskStop`) left its server work running. The host knows each subagent (the SDK's hooks carry
// `agent_id`), so it stamps each subagent's bridge call with a scope of its own, a child of the mind's current scope,
// and stops that scope when the mind stops the subagent. The server resolves `scope` per call (Dispatch, Scopes.callScope).
//
// Known limit: a subagent's raw `curl` to /rpc is not a tool call, so no hook stamps it; it acts in the mind's
// current scope unless it passes `scope` itself.
import type { HookCallbackMatcher, HookEvent, HookInput, HookJSONOutput } from '@anthropic-ai/claude-agent-sdk';

/** A bridge call made with the mind's own token (as the mind: its own scopes, no other mind's). */
export type MindCall = (method: string, params: Record<string, unknown>) => Promise<any>;

/** How deep a scope tree goes below its root (the mod's `ScopePaths.MAX_DEPTH`). */
export const MAX_DEPTH = 6;
/** The prefix of the bridge's tools as Claude Code names them. */
const TOOL_PREFIX = 'mcp__almighty__';

/**
 * The subagent's scope below `current`: `<slug>-<first 8 of its id>`, slug the agent type after its last `:`
 * (`almighty:worker` -> `worker`), plain letters only, at most 20; a further start of one stopped before gets `-<n>`.
 * Undefined when `current` is already at the depth limit: the subagent then shares it.
 */
export function subagentPath(current: string, agentType: string | undefined, agentId: string, restart = 0): string | undefined {
  if ((current.match(/\//g) ?? []).length >= MAX_DEPTH) return undefined;
  const slug = (agentType ?? '').split(':').pop()!.replace(/[^A-Za-z0-9_-]/g, '').slice(0, 20) || 'agent';
  const id = agentId.replace(/[^A-Za-z0-9]/g, '').slice(0, 8) || 'x';
  return `${current}/${slug}-${id}${restart > 0 ? `-${restart + 1}` : ''}`;
}

export class Subscopes {
  /** Subagent id -> its scope (undefined: it shares the mind's current scope). */
  private readonly paths = new Map<string, Promise<string | undefined>>();
  /** Subagent id -> how many times the mind stopped it (a resumed one gets a fresh scope). */
  private readonly stops = new Map<string, number>();

  constructor(private call: MindCall, private log: (ev: string, data: Record<string, unknown>) => void) {}

  /** The hooks for `query()`'s options. */
  hooks(): Partial<Record<HookEvent, HookCallbackMatcher[]>> {
    return {
      SubagentStart: [{ hooks: [async input => { this.start(input); return {}; }] }],
      PreToolUse: [{ matcher: `${TOOL_PREFIX}.*`, hooks: [async input => this.stamp(input)] }],
      PostToolUse: [{ matcher: 'TaskStop', hooks: [async input => { await this.stopped(input); return {}; }] }],
    };
  }

  /** A subagent started: its scope is fixed now, below the mind's current scope at its start. */
  start(input: HookInput) {
    if (input.hook_event_name !== 'SubagentStart') return;
    this.pathOf(input.agent_id, input.agent_type);
  }

  /**
   * A subagent's bridge call acts in its scope, always (a value the model gave is replaced: a subagent never acts
   * outside its own). Allowed with it, so the changed input is what runs. The main thread's calls are untouched.
   */
  async stamp(input: HookInput): Promise<HookJSONOutput> {
    if (input.hook_event_name !== 'PreToolUse' || !input.agent_id || !input.tool_name.startsWith(TOOL_PREFIX)) return {};
    const path = await this.pathOf(input.agent_id, input.agent_type);
    if (!path) return {};
    const given = input.tool_input && typeof input.tool_input === 'object' ? input.tool_input as Record<string, unknown> : {};
    return {
      hookSpecificOutput: { hookEventName: 'PreToolUse', permissionDecision: 'allow', updatedInput: { ...given, scope: path } },
    };
  }

  /**
   * The mind stopped a subagent (`TaskStop`; its task id is the subagent's id): its scope stops, as the mind, so its
   * jobs, rules, bots and areas end in one tick and its calls in flight are fenced. A subagent that finishes on its own
   * is left alone: what it left running stays in its scope until the mind stops it by name.
   */
  async stopped(input: HookInput) {
    if (input.hook_event_name !== 'PostToolUse' || input.tool_name !== 'TaskStop') return;
    const ti = input.tool_input as { task_id?: unknown; shell_id?: unknown } | undefined;
    const id = typeof ti?.task_id === 'string' ? ti.task_id : typeof ti?.shell_id === 'string' ? ti.shell_id : undefined;
    const pending = id === undefined ? undefined : this.paths.get(id);
    if (id === undefined || !pending) return;
    this.paths.delete(id);
    this.stops.set(id, (this.stops.get(id) ?? 0) + 1);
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
        // Without its own scope the subagent acts in the mind's current one (as before game 07.12); said in the log.
        this.log('subagent_scope_unknown', { agent: agentId, error: String(e).slice(0, 300) });
        this.paths.delete(agentId);
        return undefined;
      });
      this.paths.set(agentId, p);
    }
    return p;
  }
}
