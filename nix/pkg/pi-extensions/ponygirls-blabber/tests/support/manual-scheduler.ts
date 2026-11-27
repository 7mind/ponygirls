/** A scheduler whose time moves only when a test says so. */
import type { Scheduler } from "../../src/timing.ts";

interface Timer {
  id: number;
  at: number;
  fn: () => void;
}

/** One event-loop turn: every promise continuation that is ready now has run when this resolves. */
export function settle(): Promise<void> {
  return new Promise((resolve) => setImmediate(resolve));
}

export class ManualScheduler implements Scheduler {
  private time: number;
  private created = 0;
  private timers: Timer[] = [];

  constructor(startEpochMs: number) {
    this.time = startEpochMs;
  }

  now(): number {
    return this.time;
  }

  setTimeout(fn: () => void, ms: number): unknown {
    const timer: Timer = { id: ++this.created, at: this.time + ms, fn };
    this.timers.push(timer);
    return timer;
  }

  clearTimeout(handle: unknown): void {
    this.timers = this.timers.filter((timer) => timer !== handle);
  }

  /** Delays of the armed timers from now, ascending. */
  pending(): number[] {
    return this.timers.map((timer) => timer.at - this.time).sort((a, b) => a - b);
  }

  /** Moves time forward by `ms`, firing the timers that fall due in order and letting their consequences run. */
  async advance(ms: number): Promise<void> {
    const end = this.time + ms;
    await settle();
    for (;;) {
      const due = this.timers.filter((timer) => timer.at <= end).sort((a, b) => a.at - b.at || a.id - b.id)[0];
      if (due === undefined) break;
      this.timers = this.timers.filter((timer) => timer !== due);
      this.time = due.at;
      due.fn();
      await settle();
    }
    this.time = end;
  }
}

/** 2026-11-26T14:00:00Z. */
export const TEST_EPOCH_MS = Date.UTC(2026, 10, 26, 14, 0, 0);
