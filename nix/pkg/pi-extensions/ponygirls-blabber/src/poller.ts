/**
 * The polling loop of one enabled session: at most one long poll at a time,
 * reissued when the reported activity changes, with back-off on failures.
 * The cursor advances only after the whole result of a pull was handed over.
 */
import type { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { BlabberFailure, CLIENT_CODE, clientFailure, requireCoherentPull, requireSupportedVersion, type BlabberClient } from "./client.ts";
import { sanitizeLine } from "./framing.ts";
import { PULL_LIMIT } from "./policy.ts";
import { SettingsError } from "./settings.ts";
import { backoffDelayMs, type Scheduler, type Timing } from "./timing.ts";

/** Failures that retrying cannot repair: polling stops until the user enables again or the session reloads. */
const TERMINAL_CODES: ReadonlySet<string> = new Set([
  "unauthorized", "forbidden", CLIENT_CODE.versionMismatch, CLIENT_CODE.invalidCredential, "ambiguous-credentials",
]);
const RATE_LIMITED = "rate-limited";
/** `waitMs` of the first pull after a failure. */
export const RECOVERY_PROBE_WAIT_MS = 0;

export type FailureClass = "stop" | "rate-limited" | "retry";

export interface PollFailure {
  code: string;
  detail: string;
  retryAfterMs: number | null;
}

const DETAIL_SHOWN_CHARS = 500;

/** What a failure is called in notices and in the status: one line, whatever its origin wrote. */
export function describeFailure(error: unknown): PollFailure {
  const line = (text: string): string => sanitizeLine(text, DETAIL_SHOWN_CHARS);
  if (error instanceof BlabberFailure) return { code: line(error.code), detail: line(error.detail), retryAfterMs: error.retryAfterMs };
  if (error instanceof SettingsError) return { code: error.code, detail: line(error.detail), retryAfterMs: null };
  return { code: "error", detail: line(error instanceof Error ? error.message : String(error)), retryAfterMs: null };
}

/** Network errors, `unavailable`, 5xx and every code not named here are retried with back-off. */
export function classifyFailure(failure: PollFailure): FailureClass {
  if (TERMINAL_CODES.has(failure.code)) return "stop";
  return failure.code === RATE_LIMITED ? RATE_LIMITED : "retry";
}

export type ConnectionState =
  | { kind: "connecting" }
  | { kind: "connected" }
  /** `since`: epoch milliseconds of the first failure of the streak. */
  | { kind: "retrying"; since: number; failure: PollFailure }
  | { kind: "stopped"; failure: PollFailure };

/** What interrupted the loop: the server (or the way to it), or handing a result to Pi. */
export type StreakKind = "outage" | "delivery";

export interface PollerReporter {
  /** A streak of failures began. Called once per streak. */
  failing(kind: StreakKind, failure: PollFailure): void;
  /** The streak ended. Called once per streak. */
  recovered(kind: StreakKind): void;
  /** Polling stopped for good. Called once. */
  stopped(failure: PollFailure): void;
}

export interface PollerInit {
  client: BlabberClient;
  timing: Timing;
  scheduler: Scheduler;
  room: string;
  sessionKey: string;
  cursor: number;
  /**
   * A resumed session attaches before its first pull; a session enabled just
   * now already has (null). The owner performs the attach, in line with its
   * other membership changes; a rejection is retried with back-off. It
   * resolves to the cursor to pull from when the confirmed membership is not
   * the one `cursor` belongs to (another account), otherwise to null.
   */
  attach: ((signal: AbortSignal) => Promise<number | null>) | null;
  /** The activity to report with the next pull. */
  activity(): Activity;
  /** Hand a pull result to Pi. A throw means nothing of it counts as delivered. */
  deliver(result: PullResult): void;
  /**
   * A pull met another token than the membership's last attach used, and
   * nothing was sent. The poller has ended without a report; the owner
   * confirms the membership under the new token before anything is pulled.
   */
  credentialChanged(): void;
  reporter: PollerReporter;
}

/** How an attempt of the attach before the first pull ended. */
export type AttachOutcome = { ok: true } | { ok: false; error: unknown };

interface Inflight {
  controller: AbortController;
  activity: Activity;
  reissue: boolean;
}

export class Poller {
  private readonly init: PollerInit;
  private cursorValue: number;
  private attach: ((signal: AbortSignal) => Promise<number | null>) | null;
  private state: ConnectionState;
  private running = false;
  private ended = false;
  private inflight: Inflight | null = null;
  private attaching: AbortController | null = null;
  /** Why the last attempt of the attach failed, while the loop waits for the next one. */
  private attachFailure: unknown = null;
  private attachWaiters: Array<(outcome: AttachOutcome) => void> = [];
  private failures = 0;
  private streak: { kind: StreakKind; since: number } | null = null;
  private sleepTimer: unknown = null;
  private wakeSleeper: (() => void) | null = null;
  private debounceTimer: unknown = null;

  constructor(init: PollerInit) {
    this.init = init;
    this.cursorValue = init.cursor;
    this.attach = init.attach;
    this.state = init.attach === null ? { kind: "connected" } : { kind: "connecting" };
  }

  get cursor(): number {
    return this.cursorValue;
  }

  get connection(): ConnectionState {
    return this.state;
  }

  /** Nothing is pulled until an attach has confirmed the membership. */
  get confirming(): boolean {
    return this.attach !== null && !this.ended;
  }

  /**
   * How the attach before the first pull ends: at once when none is pending,
   * or with the failure of the last attempt while the loop backs off from it;
   * otherwise when the attempt under way ends. `aborted` when the poller or
   * the caller's signal ends first.
   */
  attachOutcome(signal: AbortSignal): Promise<AttachOutcome> {
    const aborted: AttachOutcome = { ok: false, error: clientFailure(CLIENT_CODE.aborted, "the request was cancelled") };
    if (this.ended || signal.aborted) return Promise.resolve(aborted);
    if (this.attach === null) return Promise.resolve({ ok: true });
    if (this.attaching === null && this.attachFailure !== null) return Promise.resolve({ ok: false, error: this.attachFailure });
    return new Promise((resolve) => {
      const waiter = (outcome: AttachOutcome): void => {
        signal.removeEventListener("abort", withdraw);
        resolve(outcome);
      };
      const withdraw = (): void => {
        this.attachWaiters = this.attachWaiters.filter((candidate) => candidate !== waiter);
        resolve(aborted);
      };
      this.attachWaiters.push(waiter);
      signal.addEventListener("abort", withdraw, { once: true });
    });
  }

  private settleAttach(outcome: AttachOutcome): void {
    const waiters = this.attachWaiters;
    this.attachWaiters = [];
    for (const waiter of waiters) waiter(outcome);
  }

  start(): void {
    if (this.running || this.ended) throw new Error("a poller starts once");
    this.running = true;
    this.run().catch((error: unknown) => {
      // Only a throwing callback of the host reaches this point; the loop has ended either way.
      if (this.ended) return;
      this.ended = true;
      this.state = { kind: "stopped", failure: describeFailure(error) };
    });
  }

  /** Ends the loop; a running request is aborted and no further callback is made. */
  stop(): void {
    if (this.ended) return;
    this.ended = true;
    this.clearTimers();
    this.inflight?.controller.abort();
    this.attaching?.abort();
    this.settleAttach({ ok: false, error: clientFailure(CLIENT_CODE.aborted, "polling ended") });
  }

  private clearTimers(): void {
    const { scheduler } = this.init;
    if (this.debounceTimer !== null) scheduler.clearTimeout(this.debounceTimer);
    this.debounceTimer = null;
    if (this.sleepTimer !== null) scheduler.clearTimeout(this.sleepTimer);
    this.sleepTimer = null;
    this.wakeSleeper?.();
    this.wakeSleeper = null;
  }

  /**
   * The session's activity may have changed. After the debounce interval the
   * running poll is reissued if it reports another activity than the current one.
   */
  activityChanged(): void {
    if (this.ended || this.debounceTimer !== null) return;
    this.debounceTimer = this.init.scheduler.setTimeout(() => {
      this.debounceTimer = null;
      const flight = this.inflight;
      if (this.ended || flight === null || flight.activity === this.init.activity()) return;
      flight.reissue = true;
      flight.controller.abort();
    }, this.init.timing.activityDebounceMs);
  }

  private sleep(ms: number): Promise<void> {
    return new Promise((resolve) => {
      this.wakeSleeper = resolve;
      this.sleepTimer = this.init.scheduler.setTimeout(() => {
        this.sleepTimer = null;
        this.wakeSleeper = null;
        resolve();
      }, ms);
    });
  }

  private endStreak(kind: StreakKind): void {
    if (this.streak === null || this.streak.kind !== kind) return;
    this.streak = null;
    this.init.reporter.recovered(kind);
  }

  /** Returns the delay before the next attempt, or null when polling must stop. */
  private failed(kind: StreakKind, error: unknown): number | null {
    const failure = describeFailure(error);
    const category = kind === "delivery" ? "retry" : classifyFailure(failure);
    if (category === "stop") {
      this.state = { kind: "stopped", failure };
      this.ended = true;
      this.clearTimers();
      this.init.reporter.stopped(failure);
      return null;
    }
    const since = this.state.kind === "retrying" ? this.state.since : this.init.scheduler.now();
    this.state = { kind: "retrying", since, failure };
    this.failures++;
    const backoff = backoffDelayMs(this.init.timing, this.failures);
    // The server's hint is honoured when it asks for more than the local back-off; a short or zero hint cannot speed the loop up.
    if (category === RATE_LIMITED) return failure.retryAfterMs === null ? backoff : Math.max(backoff, Math.min(failure.retryAfterMs, this.init.timing.retryAfterMaxMs));
    if (this.streak === null || this.streak.kind !== kind) {
      this.streak = { kind, since };
      this.init.reporter.failing(kind, failure);
    }
    return backoff;
  }

  private async attachFirst(attach: (signal: AbortSignal) => Promise<number | null>): Promise<void> {
    const controller = new AbortController();
    this.attaching = controller;
    this.attachFailure = null;
    try {
      await requireSupportedVersion(this.init.client, controller.signal);
      const cursor = await attach(controller.signal);
      if (this.ended) return;
      if (cursor !== null) this.cursorValue = cursor;
      this.attach = null;
      if (this.state.kind === "connecting") this.state = { kind: "connected" };
      this.settleAttach({ ok: true });
    } catch (error) {
      this.attachFailure = error;
      this.settleAttach({ ok: false, error });
      throw error;
    } finally {
      this.attaching = null;
    }
  }

  /** Null: the poll was withdrawn to report another activity. A result that does not answer its request is a failure. */
  private async pullOnce(waitMs: number): Promise<PullResult | null> {
    const { room, sessionKey } = this.init;
    const flight: Inflight = { controller: new AbortController(), activity: this.init.activity(), reissue: false };
    this.inflight = flight;
    try {
      const request = new PullRequest(room, sessionKey, this.cursorValue, PULL_LIMIT, waitMs, flight.activity);
      const result = await this.init.client.pull(request, flight.controller.signal);
      requireCoherentPull(request, result);
      return result;
    } catch (error) {
      // Only the withdrawal itself is swallowed; an answer that arrived meanwhile (a 401, a 403) still counts.
      if (flight.reissue && !this.ended && error instanceof BlabberFailure && error.code === CLIENT_CODE.aborted) return null;
      throw error;
    } finally {
      this.inflight = null;
    }
  }

  private async run(): Promise<void> {
    const { timing, scheduler } = this.init;
    while (!this.ended) {
      let delay: number | null;
      try {
        if (this.attach !== null) await this.attachFirst(this.attach);
        if (this.ended) return;
        // After a failure the first pull does not wait, so that recovery is seen and reported at once.
        const waitMs = this.state.kind === "retrying" ? RECOVERY_PROBE_WAIT_MS : timing.pollWaitMs;
        const issuedAt = scheduler.now();
        const result = await this.pullOnce(waitMs);
        if (this.ended) return;
        if (result === null) continue;
        this.endStreak("outage");
        try {
          this.init.deliver(result);
        } catch (error) {
          if (this.ended) return;
          delay = this.failed("delivery", error);
          if (delay !== null) await this.sleep(delay);
          continue;
        }
        if (this.ended) return;
        const progressed = result.messages.length > 0 || result.next > this.cursorValue;
        this.cursorValue = Math.max(this.cursorValue, result.next);
        this.endStreak("delivery");
        this.failures = 0;
        this.state = { kind: "connected" };
        // An empty answer that did not take its time must not turn the loop into a spin.
        const early = timing.emptyPollFloorMs - (scheduler.now() - issuedAt);
        if (!progressed && early > 0) await this.sleep(early);
        continue;
      } catch (error) {
        if (this.ended) return;
        if (error instanceof BlabberFailure && error.code === CLIENT_CODE.credentialChanged) {
          // Nothing went out; the cursor and owner belong to the old token's membership and are not used again here.
          this.stop();
          this.init.credentialChanged();
          return;
        }
        delay = this.failed("outage", error);
      }
      if (delay === null) return;
      await this.sleep(delay);
    }
  }
}
