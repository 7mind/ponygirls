// What the calls of `recall` came to, a source: counts and times only, in memory.
import type { SourceResult, SourceStatus } from './call.ts';

export interface LastCall {
  readonly status: SourceStatus;
  /** When the call ended, in milliseconds since the epoch. */
  readonly at: number;
  /** How long the source took; null where it was not asked. */
  readonly durationMs: number | null;
}
export interface SourceStatistics {
  readonly id: string;
  /** How many calls of `recall` came to each status for this source. */
  readonly calls: Readonly<Record<SourceStatus, number>>;
  /** How many hits the source returned in all. */
  readonly hits: number;
  readonly last: LastCall | null;
}

/** The counts of a source that no call has asked for. */
export const NO_CALLS: Readonly<Record<SourceStatus, number>> = { 'answered': 0, 'empty': 0, 'failed': 0, 'timed-out': 0, 'unavailable': 0, 'not-installed': 0, 'not-applicable': 0 };

/** Holds no query, no reason and no hit. */
export class RecallStatistics {
  readonly #sources = new Map<string, SourceStatistics>();
  constructor(ids: readonly string[]) {
    for (const id of ids) this.#sources.set(id, { id, calls: NO_CALLS, hits: 0, last: null });
  }
  /** Counts the results of one call that ended at `at`. */
  record(results: readonly SourceResult[], at: number): void {
    for (const result of results) {
      const before = this.#sources.get(result.id);
      if (before === undefined) throw new Error(`Recall invariant violated: a result of the unknown source ${result.id}`);
      this.#sources.set(result.id, {
        id: result.id,
        calls: { ...before.calls, [result.status]: before.calls[result.status] + 1 },
        hits: before.hits + (result.status === 'answered' ? result.hits.length : 0),
        last: { status: result.status, at, durationMs: 'durationMs' in result ? result.durationMs : null },
      });
    }
  }
  /** Every source in the order given at construction. */
  snapshot(): readonly SourceStatistics[] {
    return [...this.#sources.values()];
  }
}
