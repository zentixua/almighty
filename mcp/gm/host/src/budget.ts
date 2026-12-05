// The owner's hourly cap over every mind of this host (a session's `maxBudgetUsd` is a lifetime cap, so the hourly
// one stays here). The window lives in the host's state file: a restart never resets it.
const HOUR = 3_600_000;

export class Budget {
  constructor(private cap: number, private window: [number, number][]) {}

  add(t: number, usd: number) {
    if (usd > 0) this.window.push([t, usd]);
  }

  spent(now: number): number {
    while (this.window.length && this.window[0][0] <= now - HOUR) this.window.shift();
    return this.window.reduce((s, [, usd]) => s + usd, 0);
  }

  exceeded(now: number): boolean {
    return this.cap > 0 && this.spent(now) >= this.cap;
  }

  /** When enough of the window has aged out for the spend to fall below the cap again (epoch ms). */
  freeAt(now: number): number {
    let over = this.spent(now) - this.cap;
    for (const [t, usd] of this.window) {
      over -= usd;
      if (over < 0) return t + HOUR;
    }
    return now;
  }
}
