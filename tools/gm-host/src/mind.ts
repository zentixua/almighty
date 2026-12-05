// A mind: one stock Claude Code session (Agent SDK `query()` with streaming input). Human lines are pushed as user
// messages (priority "next": seen at the session's next tool boundary); a stop is the harness interrupt.
import { query, type Query, type SDKUserMessage, type HookCallback } from '@anthropic-ai/claude-agent-sdk';
import fs from 'node:fs';
import path from 'node:path';
import { MindRec, Store } from './state.js';
import { WORKER_PROMPT } from './brief.js';

export interface MindEnv {
  st: Store;
  bridgeUrl: string;
  token: string;
  workerModel: string;
  shim: (mind: string) => any;            // the in-process MCP server for this mind (identity bound by closure)
  hooks: (mind: string) => Record<string, { matcher?: string; hooks: HookCallback[] }[]>;
  onMessage: (mind: string, m: any) => void;
  beforeStart?: (mind: string) => void;   // a mind's process is about to start (the host may park another)
}

// Methods a mind may not reach through `call`: other players' lines and memory are the host's to route (Stream and
// Mind input emulation; in the design a mind reads only its own stream).
export const DROPPED_METHODS = /^(events|requests\.|memory\.)/;

export class Mind {
  private q: SDKUserMessage[] = [];
  private wake?: () => void;
  query?: Query;
  busy = false;
  alive = false;
  private closed = false;
  private gen = 0;          // one per query(): a parked query's generator and loop end without touching the next
  lastUsed = Date.now();

  constructor(public rec: MindRec, private env: MindEnv) {}

  get name() { return this.rec.name; }

  start() {
    const { st } = this.env;
    const cwd = path.join(st.dir, 'minds', this.name);
    fs.mkdirSync(cwd, { recursive: true });
    const self = this;
    const gen = ++this.gen;
    async function* input(): AsyncGenerator<SDKUserMessage> {
      while (!self.closed && self.gen === gen) {
        while (self.q.length) { const m = self.q.shift()!; self.busy = true; yield m; }
        await new Promise<void>(r => (self.wake = r));
      }
    }
    const resume = this.rec.sessionId;
    this.query = query({
      prompt: input(),
      options: {
        model: this.rec.model,
        effort: this.rec.effort as any,
        cwd,
        resume,
        settingSources: [],
        systemPrompt: { type: 'preset', preset: 'claude_code', append: this.rec.brief },
        // Built-ins kept: subagents and their control. No file, shell or web tools: a GM acts through the bridge.
        tools: ['Agent', 'TaskStop', 'TaskOutput'],
        allowedTools: ['Agent', 'TaskStop', 'TaskOutput', 'mcp__almighty__*', 'mcp__gm__*'],
        disallowedTools: ['mcp__almighty__events'],
        permissionMode: 'bypassPermissions',
        mcpServers: {
          almighty: { type: 'http', url: `${this.env.bridgeUrl}/mcp?worker=${encodeURIComponent(this.name)}`,
            headers: { authorization: `Bearer ${this.env.token}` } },
          gm: this.env.shim(this.name),
        },
        agents: {
          worker: {
            description: 'Does world work for the game master in the background: builds, scans, games, watching. Give it the player\'s words verbatim.',
            prompt: WORKER_PROMPT,
            tools: ['mcp__almighty__status', 'mcp__almighty__entities', 'mcp__almighty__command', 'mcp__almighty__say',
              'mcp__almighty__script', 'mcp__almighty__rule', 'mcp__almighty__view', 'mcp__almighty__build',
              'mcp__almighty__area', 'mcp__almighty__job', 'mcp__almighty__bot', 'mcp__almighty__notes', 'mcp__gm__scope'],
            model: this.env.workerModel as any,
          },
        },
        hooks: this.env.hooks(this.name) as any,
        includePartialMessages: false,
        env: { ...process.env, CLAUDE_AGENT_SDK_CLIENT_APP: 'almighty-gm-host/0.1' },
        stderr: (d: string) => st.ev('stderr', { mind: this.name, d: d.slice(0, 500) }),
      },
    });
    this.alive = true;
    st.ev('mind_start', { mind: this.name, resume: resume ?? null, model: this.rec.model, effort: this.rec.effort });
    (async () => {
      try {
        for await (const m of this.query!) {
          st.transcript(this.name, m);
          if ((m as any).session_id && this.rec.sessionId !== (m as any).session_id) {
            this.rec.sessionId = (m as any).session_id; st.save();
          }
          if (m.type === 'result') this.busy = this.q.length > 0;
          this.env.onMessage(this.name, m);
        }
        st.ev('mind_end', { mind: this.name });
      } catch (e) {
        st.ev('mind_error', { mind: this.name, err: String(e).slice(0, 1000) });
      } finally {
        if (this.gen === gen) this.alive = false;
      }
    })();
  }

  push(text: string, opts: { origin?: any; priority?: 'now' | 'next' | 'later' } = {}) {
    this.lastUsed = Date.now();
    if (!this.alive && !this.closed) this.env.beforeStart?.(this.name);
    if (!this.alive && !this.closed) this.start();
    this.q.push({
      type: 'user', message: { role: 'user', content: text }, parent_tool_use_id: null,
      priority: opts.priority ?? 'next', origin: opts.origin ?? { kind: 'human' },
    } as SDKUserMessage);
    this.wake?.();
  }

  async interrupt() {
    if (!this.query || !this.alive) return null;
    return this.query.interrupt();
  }

  /** Park an idle mind: its Claude Code process ends; the next line resumes the same session (`resume`, as after a
   * host restart). Only called when the mind has no turn running and no background task. */
  park() {
    if (!this.alive) return;
    this.gen++;
    this.alive = false;
    this.wake?.();
    try { this.query?.close?.(); } catch { /* already gone */ }
    this.env.st.ev('mind_park', { mind: this.name, session: this.rec.sessionId });
  }

  close() {
    this.closed = true;
    this.wake?.();
    try { this.query?.close?.(); } catch { /* already gone */ }
  }
}
