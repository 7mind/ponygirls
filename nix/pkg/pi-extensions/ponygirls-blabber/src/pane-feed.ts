/**
 * What the open status pane reads: the roster and the newest messages of the
 * session's room, through the membership's client, with the calls the tool
 * makes. A read moves no cursor and acknowledges nothing (`roster` and
 * `history` do neither). The feed reads when the pane opens, when the owner
 * asks (after a delivered batch, after a key of the pane ran its command) and
 * one interval after its last read; it redraws on a shorter clock only while
 * the pane counts down to the next poll of an outage. Without a room to read
 * it makes no request and holds no timer; `stop` abandons a read in flight.
 */
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { CLIENT_CODE, clientFailure, requireCoherentHistory, type BlabberClient } from "./client.ts";
import { RECENT_MESSAGES, type PaneData } from "./pane.ts";
import type { Scheduler, Timing } from "./timing.ts";

/** The room the feed reads and the client it reads it with. */
export interface PaneSource {
  client: BlabberClient;
  room: string;
}

export interface PaneFeedInit {
  scheduler: Scheduler;
  timing: Pick<Timing, "paneRefreshMs" | "paneClockMs">;
  /** The room to read now; null while the session is in no room. */
  source(): PaneSource | null;
  /** The pane shows a countdown that needs the clock. */
  countdown(): boolean;
  /** Something the pane shows may have changed. */
  changed(): void;
}

export class PaneFeed {
  private readonly init: PaneFeedInit;
  private snapshot: PaneData | null = null;
  private failed = false;
  private inflight: AbortController | null = null;
  private again = false;
  private timer: unknown = null;
  private nextReadAt = 0;
  private stopped = false;

  constructor(init: PaneFeedInit) {
    this.init = init;
  }

  /** The last successful read; null before the first. */
  get data(): PaneData | null {
    return this.snapshot;
  }

  /** The last read failed: `data` is older than the last attempt. */
  get stale(): boolean {
    return this.failed;
  }

  start(): void {
    this.refresh();
  }

  /** Reads now; a read under way is followed by one more. */
  refresh(): void {
    if (this.stopped) return;
    const source = this.init.source();
    if (source === null) {
      this.abandon();
      this.clearTimer();
      return;
    }
    if (this.inflight !== null) {
      this.again = true;
      return;
    }
    this.read(source);
  }

  /** The countdown may have begun or ended: the timer is armed again for it. */
  reschedule(): void {
    if (this.stopped || this.inflight !== null) return;
    this.schedule();
  }

  /** Ends the feed: a read in flight is abandoned and no timer stays armed. */
  stop(): void {
    this.stopped = true;
    this.abandon();
    this.clearTimer();
  }

  private abandon(): void {
    this.again = false;
    const flight = this.inflight;
    this.inflight = null;
    flight?.abort();
  }

  private clearTimer(): void {
    if (this.timer !== null) this.init.scheduler.clearTimeout(this.timer);
    this.timer = null;
  }

  private read(source: PaneSource): void {
    const { scheduler, timing } = this.init;
    this.clearTimer();
    const flight = new AbortController();
    this.inflight = flight;
    this.nextReadAt = scheduler.now() + timing.paneRefreshMs;
    const { client, room } = source;
    // Never others' direct messages: only an administrator's browser session may ask for them.
    const request = new HistoryRequest(room, undefined, undefined, RECENT_MESSAGES, false);
    Promise.all([client.roster(new RosterRequest(room), flight.signal), client.history(request, flight.signal)]).then(([roster, history]) => {
      if (roster.room.id !== room) throw clientFailure(CLIENT_CODE.invalidResponse, "the roster result is for another room");
      requireCoherentHistory(request, history);
      return { room, roster, history, readAt: scheduler.now() };
    }).then((data) => {
      if (this.inflight !== flight) return;
      this.snapshot = data;
      this.failed = false;
    }, () => {
      if (this.inflight !== flight) return;
      this.failed = true;
    }).finally(() => {
      if (this.inflight !== flight) return;
      this.inflight = null;
      if (this.again) {
        this.again = false;
        this.refresh();
      } else {
        this.schedule();
      }
      this.init.changed();
    });
  }

  private schedule(): void {
    this.clearTimer();
    if (this.init.source() === null) return;
    const { scheduler, timing } = this.init;
    const untilRead = Math.max(0, this.nextReadAt - scheduler.now());
    const delay = this.init.countdown() ? Math.min(timing.paneClockMs, untilRead) : untilRead;
    this.timer = scheduler.setTimeout(() => {
      this.timer = null;
      if (this.stopped) return;
      if (scheduler.now() >= this.nextReadAt) {
        this.refresh();
        return;
      }
      this.init.changed();
      this.schedule();
    }, delay);
  }
}
