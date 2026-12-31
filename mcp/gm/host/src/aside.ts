// A copy of a mind's conversation that answers a person's line which the conversation itself is too busy to read
// (`Mind.passOn`): Claude Code's own fork of a session (`resume` with `forkSession`), a process of its own with the same
// instruction, tools and history, so the model reads the history from its cache. Whatever the conversation is busy with
// (a long answer, a call, a command, a compaction) goes on untouched. The copy lives until the line is answered and what it
// started in the background has ended; nothing of it is kept on disk.
import { randomUUID } from 'node:crypto';
import type { Options, Query, SDKMessage, SDKResultMessage, SDKUserMessage } from '@anthropic-ai/claude-agent-sdk';
import type { Msg } from './envelope.js';
import type { Pending, QueryFn } from './mind.js';
import type { Task } from './protocol.js';

/** What the conversation is told of a call the copy made, and of all it did in a turn, at most (characters). */
const CALL_CHARS = 300;
const DID_CHARS = 3000;

export interface AsideEvents {
  /** Every message of the copy's Claude Code. */
  heard(a: Aside, m: SDKMessage): void;
  /** A turn ended well: `line` when it is the one that read the line, what the copy said and did in it, what it cost. */
  turn(a: Aside, line: Pending | undefined, did: string, spendUsd: number, r: SDKResultMessage): void;
  /** The copy is gone, and what it still ran (`tasks`) with it. Without `answered` the line is nobody's yet. `did`: what it
   * said and did since its last good turn. */
  ended(a: Aside, did: string, spendUsd: number, error: string | undefined): void;
}

export class Aside {
  /** Its live background tasks. */
  tasks: Task[] = [];
  answered = false;
  private query?: Query;
  private over = false;
  private input: Msg[] = [];
  private wake = () => {};
  private did: string[] = [];
  private total = 0;
  /** What the turn that failed cost. A turn that gives no result (the process died or was ended) names no cost. */
  private unpaid = 0;
  private works = true;
  private resting?: ReturnType<typeof setTimeout>;

  constructor(readonly line: Pending, private on: AsideEvents, private restMs: number) {}

  /** `options` are the mind's own, resuming its session; `preface` tells the copy what it is. */
  start(queryFn: QueryFn, options: Options, preface: Msg) {
    this.input.push(preface, { ...this.line.msg, uuid: randomUUID() });
    const self = this;
    async function* prompt(): AsyncGenerator<SDKUserMessage> {
      while (!self.over) {
        const m = self.input.shift();
        if (m) yield m;
        else await new Promise<void>(r => (self.wake = r));
      }
    }
    void this.read(() => queryFn({ prompt: prompt(), options: { ...options, forkSession: true, persistSession: false } }));
  }

  /** A note for the copy, read at its next step. */
  tell(m: Msg) {
    this.input.push(m);
    this.wake();
  }

  /** What the copy said and did that nobody was told yet. */
  untold() { return cut(this.did.splice(0).join('\n'), DID_CHARS); }

  /** Ends the process, and what it runs with it. Nothing more is said of it. */
  close() {
    this.over = true;
    clearTimeout(this.resting);
    this.wake();
    try { this.query?.close(); } catch { /* already gone */ }
  }

  private async read(start: () => Query) {
    let error: string | undefined;
    let rested = false;
    try {
      this.query = start();
      for await (const m of this.query) {
        if (this.over) return;
        error = this.handle(m, () => { rested = true; try { this.query?.close(); } catch { /* already gone */ } });
        if (error) break;
      }
    } catch (e) {
      error = String(e).slice(0, 1000);
    }
    if (this.over) return;
    this.close();
    this.on.ended(this, this.untold(), this.unpaid, rested ? undefined : error ?? 'the process ended');
  }

  /** Why the copy is of no more use, when this message says so. `rest`: all is done. */
  private handle(m: SDKMessage, rest: () => void): string | undefined {
    if (m.type === 'assistant' && m.parent_tool_use_id == null) {
      for (const c of m.message?.content ?? []) {
        if (c.type === 'text' && c.text.trim()) this.did.push(c.text.trim());
        if (c.type === 'tool_use') this.did.push(`${c.name.replace(/^mcp__almighty__/, '')} ${cut(JSON.stringify(c.input), CALL_CHARS)}`);
      }
    } else if (m.type === 'system' && m.subtype === 'background_tasks_changed') {
      this.tasks = m.tasks.filter(t => !t.ambient).map(t => ({ id: t.task_id, description: t.description }));
    } else if (m.type === 'system' && m.subtype === 'session_state_changed') {
      this.works = m.state !== 'idle';
    }
    this.on.heard(this, m);
    if (m.type === 'result') {
      const total = Number(m.total_cost_usd) || 0;
      const spend = Math.max(0, total - this.total);
      this.total = total;
      const good = m.subtype === 'success' && !m.is_error && !m.terminal_reason?.startsWith('aborted');
      if (!good) {
        const why = (m.subtype === 'success' && m.result.slice(0, 300)) || m.subtype;
        if (!this.answered || !this.tasks.length) {
          this.unpaid = spend;
          return why;
        }
        // Its background work goes on.
        this.did.push(`(this turn ended on an error, unfinished: ${why})`);
      }
      // No model turn: the preface alone went into the conversation.
      if (m.num_turns === 0) return undefined;
      const line = this.answered ? undefined : this.line;
      this.answered = true;
      this.on.turn(this, line, this.untold(), spend, m);
    }
    // Claude Code wakes a turn on a finished background task a few milliseconds after it ended.
    clearTimeout(this.resting);
    if (this.answered && !this.works && !this.tasks.length) this.resting = setTimeout(rest, this.restMs);
    return undefined;
  }
}

const cut = (s: string, n: number) => (s.length > n ? `${s.slice(0, n)} …` : s);
