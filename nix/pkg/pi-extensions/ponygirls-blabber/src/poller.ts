/**
 * The polling loop of one enabled session: at most one long poll at a time,
 * reissued when the reported activity changes, with back-off on failures.
 * The cursor advances only after the whole result of a pull was handed over.
 */
import type { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { BlabberFailure, CLIENT_CODE, clientFailure, cursorNotOfRoom, requireCoherentPull, requireSupportedVersion, type BlabberClient } from "./client.ts";
import { sanitizeLine } from "./framing.ts";
import { PULL_LIMIT } from "./policy.ts";
import { SettingsError } from "./settings.ts";
import { backoffDelayMs, type Scheduler, type Timing } from "./timing.ts";

/** Failures that retrying cannot repair: polling stops until the user enables again or the session reloads. */
const TERMINAL_CODES: ReadonlySet<string> = new Set([
  "unauthorized", "forbidden", CLIENT_CODE.versionMismatch, CLIENT_CODE.invalidCredential, "ambiguous-credentials", CLIENT_CODE.cursorNotOfRoom,
]);
const RATE_LIMITED = "rate-limited";
/** `waitMs` of the first pull after a failure. */
export const RECOVERY_PROBE_WAIT_MS = 0;

export type FailureClass = "stop" | "rate-limited" | "retry";

export interface PollFailure {
  code: string;
  detail: string;
  retryAfterMs: number | null;
  /** The server's reason (`Failure.reason`, ruling R27); null when it gave none. */
  reason: string | null;
}

const DETAIL_SHOWN_CHARS = 500;

/** What a failure is called in notices and in the status: one line, whatever its origin wrote. */
export function describeFailure(error: unknown): PollFailure {
  const line = (text: string): string => sanitizeLine(text, DETAIL_SHOWN_CHARS);
  if (error instanceof BlabberFailure) {
    return { code: line(error.code), detail: line(error.detail), retryAfterMs: error.retryAfterMs, reason: error.reason === null ? null : line(error.reason) };
  }
  if (error instanceof SettingsError) return { code: error.code, detail: line(error.detail), retryAfterMs: null, reason: null };
  return { code: "error", detail: line(error instanceof Error ? error.message : String(error)), retryAfterMs: null, reason: null };
}

/** Network errors, `unavailable`, 5xx and every code not named here are retried with back-off. */
export function classifyFailure(failure: PollFailure): FailureClass {
  if (TERMINAL_CODES.has(failure.code)) return "stop";
  return failure.code === RATE_LIMITED ? RATE_LIMITED : "retry";
}

export type ConnectionState =
  | { kind: "connecting" }
  | { kind: "connected" }
  /** `since`: epoch milliseconds of the first failure of the streak; `retryAt`: of the next attempt. */
  | { kind: "retrying"; since: number; retryAt: number; failure: PollFailure }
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
  /** Epoch milliseconds of the server's answer that established the membership (the attach of an enable); null when none did yet. */
  contact: number | null;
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
  reporter: PollerReporter;
}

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
  private failures = 0;
  private streak: { kind: StreakKind; since: number } | null = null;
  private sleepTimer: unknown = null;
  private wakeSleeper: (() => void) | null = null;
  private debounceTimer: unknown = null;
  private contact: number | null;

  constructor(init: PollerInit) {
    this.init = init;
    this.cursorValue = init.cursor;
    this.contact = init.contact;
    this.attach = init.attach;
    this.state = init.attach === null ? { kind: "connected" } : { kind: "connecting" };
  }

  get cursor(): number {
    return this.cursorValue;
  }

  get connection(): ConnectionState {
    return this.state;
  }

  /** Epoch milliseconds of the last answer of the server to this poller's pull or attach; null before the first. */
  get lastContact(): number | null {
    return this.contact;
  }

  /** Whether the attach this poller had to make before its first pull has succeeded, or none was needed. */
  get attached(): boolean {
    return this.attach === null;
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
    const now = this.init.scheduler.now();
    const since = this.state.kind === "retrying" ? this.state.since : now;
    this.failures++;
    const backoff = backoffDelayMs(this.init.timing, this.failures);
    // The server's hint is honoured when it asks for more than the local back-off; a short or zero hint cannot speed the loop up.
    if (category === RATE_LIMITED) {
      const delay = failure.retryAfterMs === null ? backoff : Math.max(backoff, Math.min(failure.retryAfterMs, this.init.timing.retryAfterMaxMs));
      this.state = { kind: "retrying", since, retryAt: now + delay, failure };
      return delay;
    }
    this.state = { kind: "retrying", since, retryAt: now + backoff, failure };
    if (this.streak === null || this.streak.kind !== kind) {
      this.streak = { kind, since };
      this.init.reporter.failing(kind, failure);
    }
    return backoff;
  }

  private async attachFirst(attach: (signal: AbortSignal) => Promise<number | null>): Promise<void> {
    const controller = new AbortController();
    this.attaching = controller;
    try {
      await requireSupportedVersion(this.init.client, controller.signal);
      const cursor = await attach(controller.signal);
      if (this.ended) return;
      this.contact = this.init.scheduler.now();
      if (cursor !== null) this.cursorValue = cursor;
      this.attach = null;
      if (this.state.kind === "connecting") this.state = { kind: "connected" };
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
      // Nothing was delivered and nothing can be: every sequence of the room lies at or below the head it reported.
      if (cursorNotOfRoom(request, result)) {
        throw clientFailure(CLIENT_CODE.cursorNotOfRoom, `the room's head #${result.next} is below this session's position #${request.after}`);
      }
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
        this.contact = scheduler.now();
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
        delay = this.failed("outage", error);
      }
      if (delay === null) return;
      await this.sleep(delay);
    }
  }
}
