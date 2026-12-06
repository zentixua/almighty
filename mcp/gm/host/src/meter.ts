// The relay's meter: what a box's model calls cost (FINAL §3.5: the relay is the one place model spend is metered).
// Every call from a box goes through its relay, Claude Code's own and any script's, so a boxed mind's spend is read
// there, not from Claude Code's result alone (which never sees a script's calls).
//
// Prices are not kept here: each model's rate is learned from Claude Code's own result (`modelUsage[model].costUSD`
// over that model's token counts), so the host never carries a price table that goes stale. Tokens are weighted by
// the ratios every current Claude model shares (output 5x input, cache writes 1.25x, cache reads 0.1x); a model no
// result has priced yet is charged at the highest rate seen, and with no rate at all the count waits for the first.
import type { ModelUsage } from '@anthropic-ai/claude-agent-sdk';
import type { Usage } from './relay.js';

export function weight(u: Usage): number {
  return u.input + 5 * u.output + 1.25 * u.cacheWrite + 0.1 * u.cacheRead;
}

export class Meter {
  private rates = new Map<string, number>();
  private waiting = 0;

  /** Learns each model's USD per weighted token from a result's `modelUsage`. */
  learn(usage: Record<string, ModelUsage> | undefined) {
    for (const [model, m] of Object.entries(usage ?? {})) {
      const w = weight({ input: m.inputTokens, output: m.outputTokens, cacheWrite: m.cacheCreationInputTokens, cacheRead: m.cacheReadInputTokens });
      if (w > 0 && m.costUSD > 0) this.rates.set(model, m.costUSD / w);
    }
  }

  private rate(model: string): number | undefined {
    return this.rates.get(model) ?? (this.rates.size ? Math.max(...this.rates.values()) : undefined);
  }

  /** The USD of one response, plus whatever waited for a rate; 0 while no rate is known (the weight waits). */
  cost(model: string, u: Usage): number {
    const r = this.rate(model);
    if (r === undefined) { this.waiting += weight(u); return 0; }
    const usd = (weight(u) + this.waiting) * r;
    this.waiting = 0;
    return usd;
  }

  /** What waited, once a rate is known (after `learn`). */
  flush(): number {
    const r = this.rate('');
    if (r === undefined || !this.waiting) return 0;
    const usd = this.waiting * r;
    this.waiting = 0;
    return usd;
  }
}
