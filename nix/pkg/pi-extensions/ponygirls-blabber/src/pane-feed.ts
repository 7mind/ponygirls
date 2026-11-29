/**
 * What the open status pane reads: the roster and the newest messages of the
 * session's room, through the client of one confirmed membership, with the
 * calls the tool makes (and `whoami` once, for the server's history limit).
 * A read moves no cursor and acknowledges nothing.
 *
 * The feed is bound to one confirmed membership: its identity and the account
 * and handle the attach confirmed, not the room's name. When the binding ends
 * (disable, another membership, another account) the read in flight is
 * aborted and the timer, the snapshot and every pending read cleared at once;
 * a later answer of the old binding is never taken. A new binding is read as
 * soon as its membership is confirmed.
 *
 * One flight holds both requests until both have settled, so neither outlives
 * a refresh or a close. Reads happen when the binding starts, on `refresh`
 * (each delivered batch, each key of the pane), and one interval after the
 * last read; a `rate-limited` answer's `Retry-After` holds every one of them
 * back. During an outage a separate clock redraws the countdown, whatever the
 * reads do.
 */
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import type { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { BlabberFailure, CLIENT_CODE, clientFailure, requireCoherentHistory, type BlabberClient } from "./client.ts";
import { describeFailure } from "./poller.ts";
import type { Scheduler, Timing } from "./timing.ts";

/** The newest messages the pane shows, at most; a server with a smaller history page gets its own limit. */
export const RECENT_MESSAGES = 5;
const RATE_LIMITED = "rate-limited";

/** One confirmed membership: the object that stands for it, the account and handle its attach confirmed, and its client. */
export interface PaneSource {
  key: object;
  owner: string;
  handle: string;
  client: BlabberClient;
  room: string;
}

/** What the feed read for its binding. */
export interface PaneSnapshot {
  /** Changes with every binding: a selection made under another one does not carry over. */
  generation: number;
  room: string;
  /** The last roster that was read, with the time of the read; null before the first. */
  roster: { result: RosterResult; readAt: number } | null;
  /** The code of the last roster read's failure; null when it succeeded. */
  rosterFailure: string | null;
  history: { result: HistoryResult; readAt: number } | null;
  /** The code of the last history read's failure; null when it succeeded. */
  historyFailure: string | null;
}

export interface PaneFeedInit {
  scheduler: Scheduler;
  timing: Pick<Timing, "paneRefreshMs" | "paneClockMs" | "retryAfterMaxMs">;
  /** The confirmed membership now; null while there is none. */
  source(): PaneSource | null;
  /** The pane shows a countdown that needs the clock. */
  countdown(): boolean;
  /** Something the pane shows may have changed. */
  changed(): void;
}

function sameSource(a: PaneSource | null, b: PaneSource | null): boolean {
  if (a === null || b === null) return a === b;
  return a.key === b.key && a.owner === b.owner && a.handle === b.handle && a.room === b.room;
}

export class PaneFeed {
  private readonly init: PaneFeedInit;
  private bound: PaneSource | null = null;
  private snapshot: PaneSnapshot | null = null;
  private generation = 0;
  private historyLimit: number | null = null;
  private inflight: AbortController | null = null;
  private again = false;
  private readTimer: unknown = null;
  private clockTimer: unknown = null;
  private nextReadAt = 0;
  private notBefore = 0;
  private stopped = false;

  constructor(init: PaneFeedInit) {
    this.init = init;
  }

  /** The snapshot of `source`'s binding; null for any other membership, or before its first read settled. */
  dataFor(source: PaneSource | null): PaneSnapshot | null {
    return sameSource(source, this.bound) ? this.snapshot : null;
  }

  start(): void {
    this.update();
  }

  /** Reads now, or once a read under way or a server's `Retry-After` allows it. */
  refresh(): void {
    if (this.stopped) return;
    if (this.rebind()) return;
    if (this.bound !== null) this.request();
    this.syncClock();
  }

  /** The membership or the countdown may have changed. */
  update(): void {
    if (this.stopped) return;
    this.rebind();
    this.syncClock();
  }

  /** Ends the feed: the read in flight is abandoned and no timer stays armed. */
  stop(): void {
    this.stopped = true;
    this.reset();
    this.clearClock();
  }

  /** Follows the confirmed membership; says whether the binding changed (a new one is being read already). */
  private rebind(): boolean {
    const source = this.init.source();
    if (sameSource(source, this.bound)) return false;
    this.reset();
    this.bound = source;
    if (source !== null) this.request();
    return true;
  }

  private reset(): void {
    this.again = false;
    const flight = this.inflight;
    this.inflight = null;
    flight?.abort();
    this.clearRead();
    this.bound = null;
    this.snapshot = null;
    this.historyLimit = null;
    this.nextReadAt = 0;
    this.notBefore = 0;
    this.generation++;
  }

  private request(): void {
    if (this.inflight !== null) {
      this.again = true;
      return;
    }
    const now = this.init.scheduler.now();
    if (now < this.notBefore) {
      this.armRead(this.notBefore);
      return;
    }
    this.read(this.bound!);
  }

  private read(source: PaneSource): void {
    const { scheduler, timing } = this.init;
    this.clearRead();
    const flight = new AbortController();
    this.inflight = flight;
    this.nextReadAt = scheduler.now() + timing.paneRefreshMs;
    const { client, room } = source;
    const roster = client.roster(new RosterRequest(room), flight.signal).then((result) => {
      if (result.room.id !== room) throw clientFailure(CLIENT_CODE.invalidResponse, "the roster result is for another room");
      return result;
    });
    const history = this.readHistory(client, room, flight);
    Promise.allSettled([roster, history]).then(([rosterOutcome, historyOutcome]) => {
      if (this.inflight !== flight) return;
      this.inflight = null;
      const now = scheduler.now();
      const previous = this.snapshot;
      const next: PaneSnapshot = {
        generation: this.generation, room,
        roster: previous === null ? null : previous.roster, rosterFailure: null,
        history: previous === null ? null : previous.history, historyFailure: null,
      };
      if (rosterOutcome.status === "fulfilled") next.roster = { result: rosterOutcome.value, readAt: now };
      else next.rosterFailure = describeFailure(rosterOutcome.reason).code;
      if (historyOutcome.status === "fulfilled") next.history = { result: historyOutcome.value, readAt: now };
      else next.historyFailure = describeFailure(historyOutcome.reason).code;
      for (const outcome of [rosterOutcome, historyOutcome]) {
        if (outcome.status === "rejected") this.holdBack(outcome.reason, now);
      }
      this.snapshot = next;
      if (this.again) {
        this.again = false;
        this.request();
      } else {
        this.armRead(Math.max(this.nextReadAt, this.notBefore));
      }
      this.init.changed();
    });
  }

  /** The newest messages, at most the smaller of five and the server's largest history page (asked once per binding). */
  private async readHistory(client: BlabberClient, room: string, flight: AbortController): Promise<HistoryResult> {
    let limit = this.historyLimit;
    if (limit === null) {
      limit = (await client.whoami(flight.signal)).limits.historyLimit;
      if (!Number.isSafeInteger(limit) || limit < 1) throw clientFailure(CLIENT_CODE.invalidResponse, "the server's history limit is not a positive number");
      // Only for the binding that asked.
      if (this.inflight === flight) this.historyLimit = limit;
    }
    // Never others' direct messages: only an administrator's browser session may ask for them.
    const request = new HistoryRequest(room, undefined, undefined, Math.min(RECENT_MESSAGES, limit), false);
    const result = await client.history(request, flight.signal);
    requireCoherentHistory(request, result);
    return result;
  }

  /** A `rate-limited` answer with `Retry-After` holds every read back until then (bounded like the poller's). */
  private holdBack(error: unknown, now: number): void {
    if (!(error instanceof BlabberFailure) || error.code !== RATE_LIMITED || error.retryAfterMs === null) return;
    this.notBefore = Math.max(this.notBefore, now + Math.min(error.retryAfterMs, this.init.timing.retryAfterMaxMs));
  }

  private armRead(at: number): void {
    this.clearRead();
    if (this.bound === null) return;
    const { scheduler } = this.init;
    this.readTimer = scheduler.setTimeout(() => {
      this.readTimer = null;
      if (!this.stopped && this.bound !== null) this.request();
    }, Math.max(0, at - scheduler.now()));
  }

  private clearRead(): void {
    if (this.readTimer !== null) this.init.scheduler.clearTimeout(this.readTimer);
    this.readTimer = null;
  }

  private syncClock(): void {
    if (this.stopped || !this.init.countdown()) {
      this.clearClock();
      return;
    }
    if (this.clockTimer !== null) return;
    this.clockTimer = this.init.scheduler.setTimeout(() => {
      this.clockTimer = null;
      if (this.stopped) return;
      this.init.changed();
      this.syncClock();
    }, this.init.timing.paneClockMs);
  }

  private clearClock(): void {
    if (this.clockTimer !== null) this.init.scheduler.clearTimeout(this.clockTimer);
    this.clockTimer = null;
  }
}
