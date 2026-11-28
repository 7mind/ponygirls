/** Every interval of the extension. Production code receives one `Timing`; tests supply short ones and a manual scheduler. */

export interface Timing {
  /** `waitMs` of the long poll (the server's maximum is 25 s). */
  readonly pollWaitMs: number;
  /** How long past `pollWaitMs` the client waits for the long poll's response before treating it as lost. */
  readonly pollDeadlineSlackMs: number;
  /** Deadline of every other request. */
  readonly requestDeadlineMs: number;
  /** First delay after a failed poll; doubles per consecutive failure. */
  readonly backoffInitialMs: number;
  /** Upper bound of the back-off. */
  readonly backoffMaxMs: number;
  /** Upper bound of a server-supplied `Retry-After`, against a runaway value. */
  readonly retryAfterMaxMs: number;
  /** A change of the reported activity reissues the running poll after this long. */
  readonly activityDebounceMs: number;
  /** An empty pull result that arrives sooner than this is followed by a pause up to it. */
  readonly emptyPollFloorMs: number;
  /** A change of the session's model or thinking level is reported this long after the last one. */
  readonly identityDebounceMs: number;
  /** While the status pane is open, it reads the roster and the recent messages again this long after its last read. */
  readonly paneRefreshMs: number;
  /** While the status pane counts down to the next poll of an outage, it is redrawn this often. */
  readonly paneClockMs: number;
  /** A search that a `Retry-After` holds back waits within its tool call up to this long; a longer wait is told to the agent. */
  readonly searchWaitMaxMs: number;
  /** The wait after an answer that asks for one without a usable `Retry-After` (missing, zero or unparseable). */
  readonly retryAfterMinMs: number;
  /** The search capabilities a membership read are read again once they are older than this. */
  readonly capabilitiesMaxAgeMs: number;
}

export const PRODUCTION_TIMING: Timing = Object.freeze({
  pollWaitMs: 25_000,
  pollDeadlineSlackMs: 10_000,
  requestDeadlineMs: 15_000,
  backoffInitialMs: 1_000,
  backoffMaxMs: 300_000,
  retryAfterMaxMs: 3_600_000,
  activityDebounceMs: 250,
  emptyPollFloorMs: 1_000,
  identityDebounceMs: 1_000,
  paneRefreshMs: 20_000,
  paneClockMs: 1_000,
  searchWaitMaxMs: 10_000,
  retryAfterMinMs: 1_000,
  capabilitiesMaxAgeMs: 300_000,
});

export interface Scheduler {
  /** Epoch milliseconds. */
  now(): number;
  setTimeout(fn: () => void, ms: number): unknown;
  clearTimeout(handle: unknown): void;
}

export const systemScheduler: Scheduler = {
  now: () => Date.now(),
  setTimeout: (fn, ms) => {
    const timer = setTimeout(fn, ms);
    timer.unref();
    return timer;
  },
  clearTimeout: (handle) => clearTimeout(handle as NodeJS.Timeout),
};

/** Delay before the attempt that follows `failures` consecutive failures (1-based). */
export function backoffDelayMs(timing: Timing, failures: number): number {
  if (!Number.isInteger(failures) || failures < 1) throw new Error(`back-off needs a positive failure count, got ${failures}`);
  // 2^31 exceeds every sane bound; the cap also keeps the shift out of floating-point overflow.
  const doublings = Math.min(failures - 1, 31);
  return Math.min(timing.backoffMaxMs, timing.backoffInitialMs * 2 ** doublings);
}
