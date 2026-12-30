// The relay's meter: what a box's model calls cost (FINAL §3.5: the relay is the one place model spend is metered).
// Every call from a box goes through its relay, Claude Code's own and any script's, so a boxed mind's spend is read
// there, not from Claude Code's result alone (which never sees a script's calls).
//
// Prices are not kept here: each model's rate is learned from Claude Code's own result (`modelUsage[model].costUSD`
// over that model's token counts), so the host never carries a price table that goes stale. Tokens are weighted by
// the ratios the current Claude families share (output 5x input, cache writes 1.25x, for an hour 2x, cache reads 0.05x), and a
// web search costs its fee beside them (https://platform.claude.com/docs/en/about-claude/pricing). An older model, whose cache
// reads cost 0.1x, is counted low, by half at most, in an answer that reads more cache than its session on average, and
// high in one that reads less. A model no result has priced yet is charged at the highest rate seen, and with no rate at
// all the count waits for the first.
import type { ModelUsage } from '@anthropic-ai/claude-agent-sdk';
import type { Usage } from './relay.js';

export function weight(u: Usage): number {
  return u.input + 5 * u.output + 1.25 * u.cacheWrite + 0.75 * (u.cacheWrite1h ?? 0) + 0.05 * u.cacheRead;
}

/** USD of one web search at the provider. */
const SEARCH_USD = 0.01;

export class Meter {
  private rates = new Map<string, number>();
  /** Weight that waits for a rate, per mind (charged to the mind whose call it was). */
  private waiting = new Map<string, number>();

  /** Learns each model's USD per weighted token from a result's `modelUsage`. */
  learn(usage: Record<string, ModelUsage> | undefined) {
    for (const [model, m] of Object.entries(usage ?? {})) {
      const w = weight({ input: m.inputTokens, output: m.outputTokens, cacheWrite: m.cacheCreationInputTokens,
        cacheWrite1h: m.cacheCreationEphemeral1hInputTokens, cacheRead: m.cacheReadInputTokens });
      const usd = m.costUSD - SEARCH_USD * m.webSearchRequests;
      if (w > 0 && usd > 0) this.rates.set(model, usd / w);
    }
  }

  private rate(model: string): number | undefined {
    return this.rates.get(model) ?? (this.rates.size ? Math.max(...this.rates.values()) : undefined);
  }

  /** The USD of one response of `mind`'s box, plus what of its own waited for a rate; only its searches while no rate is known. */
  cost(mind: string, model: string, u: Usage): number {
    const r = this.rate(model);
    const fee = SEARCH_USD * (u.searches ?? 0);
    const w = this.waiting.get(mind) ?? 0;
    if (r === undefined) { this.waiting.set(mind, w + weight(u)); return fee; }
    this.waiting.delete(mind);
    return (weight(u) + w) * r + fee;
  }

  /** What of `mind`'s waited, once a rate is known (after `learn`). */
  flush(mind: string): number {
    const r = this.rate('');
    const w = this.waiting.get(mind);
    if (r === undefined || !w) return 0;
    this.waiting.delete(mind);
    return w * r;
  }
}
