/**
 * The data layer of one credential of one account (design 9.5): the room list, the rooms the page has opened (timeline
 * and roster), and the live socket's hints, as one snapshot the views render. When the credential ends or may have been
 * replaced, or the server refuses the page, the workspace ends (`WorkspaceEnd`) with everything it held, and the shell
 * decides what comes next; nothing of it is carried over. Identity is read by the shell alone (`deps.identify`); the
 * shell hands fresh authority of the same credential to `authorize`.
 *
 * The authority epoch. Everything a workspace reads belongs to its current `Epoch`: every request carries the epoch's
 * abort signal, runs in the epoch's own flights, and its answer is applied only while that epoch is current and, for the
 * data of a room, while that room's data is the one the request was made for (`RoomData.generation`; access to a room
 * that is lost replaces it). The epoch changes when the role changes (a fresh identity, the socket's `rooms` frame, a
 * `forbidden` answer to a read with the administrator's switch) and when the switch changes. A change that can reduce
 * what the page may show (a demotion, the switch going off, a refusal of the switch) discards everything read under the
 * old epoch at once (room list, timelines, rosters, cursors, the switch's pages) before anything is read again; one that
 * cannot (a promotion, the switch going on, which reads every timeline anew) keeps what is shown. In both cases every
 * request of the old epoch is aborted and the page reads again.
 *
 * Privileged is what the page shows only by the administrator's role: what was read with the switch, and any room of
 * which the account is no member. A `rooms` frame may announce a demotion: a workspace that holds anything privileged
 * purges it at once (a new epoch), reads nothing privileged until the identity read confirmed the role (`authorize`),
 * and shows nothing privileged while that read fails or waits; one that holds nothing privileged keeps its data and
 * reads the list and the identity again. A room that had data or a list entry under the current epoch and is lost
 * (`not-found`, or no longer listed) reduces the whole epoch: everything is discarded and the identity read again.
 *
 * Rules it keeps besides:
 * - Frames are hints. On a `room` hint it reads the room list again and, for an opened room, reads forward from its
 *   cursor until `next` equals `head` and reads the roster; on `rooms` the shell reads the identity and the workspace the
 *   list. After every open of the socket, on the return of a hidden tab and on its own timer it reads all of it, because
 *   nothing is sent on connecting and nothing missed is sent again; the roster is also read on a timer, because presence
 *   ages without commits. It never waits for a hint with a particular head.
 * - Loss of access to a room the page never read under the epoch: it loses what was cached for it, its entry in the
 *   list included, and a room-list answer of a request started before that loss does not bring it back. A
 *   `forbidden` to an ordinary read is no matter of the room (the contract refuses rooms with `not-found`): it concerns
 *   the page's origin or session, and the workspace ends (`refused`).
 * - `rate-limited` with `Retry-After`: no request of that route is sent before the server's deadline, whatever asks for
 *   it (a hint, a timer, Retry); the read's error carries the deadline.
 * - Search (U18, `search.ts`): one search at a time, under the current epoch like every read, paced like every route;
 *   an administrator's search in a room of others is privileged and goes with the epoch (purged on a `rooms` frame,
 *   read again after a reduction, gone with the workspace), before any read of the new epoch starts and before any
 *   subscriber is told. A search's `not-found` of a named room is a loss of the room (`lose`); its accepted answer is a
 *   read of the room under its epoch.
 * - An authority transition (a purge, a reduction, a loss, a replaced credential, a confirmed role) is told to the
 *   subscribers once, when its synchronous part is complete (`transition`): never a state between.
 * - Nothing of a workspace is written to browser storage.
 * - Two authorities (P1). The person's acts (join, leave, say, the read mark, drafts: `Participation`) belong to the
 *   actor and end only with the workspace, or with their room when the room leaves the page (its access lost); no change
 *   of the read authority ends them. What an act's answer causes in the page's data is a read under the read authority
 *   of that moment, and only for the room the page shows (`refresh`). After Leave succeeded the person sends nothing and
 *   moves no read mark there until a room list read after the leave says otherwise (P7). An answer that is not the
 *   contract's (`invalid-response`) is shown as an answer with an error, not as a lost connection.
 */
import type { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import type { RoomInfo } from "@ponygirls/blabber-api/blabber/api/RoomInfo.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { Aborted, ApiFailure, FAILURE_CODE, FAILURE_REASON, InvalidResponse, NetworkFailure, STATUS_TOO_MANY_REQUESTS, type Api } from "./api.ts";
import { LIVE_TIMING, LiveConnection, type LiveRuntime, type LiveState } from "./live.ts";
import { Participation, type MutationOutcome, type MutationRoute, type ParticipationSnapshot } from "./participation.ts";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { Search, type SearchSnapshot } from "./search.ts";
import { PROTOCOL_VERSION, type RequestOf, type ResultOf, type RouteName } from "./wire.ts";

/** The page's own timers (design 9.5): the roster of an open room every 20 s, everything every 60 s; `attemptMs`: the
 * deadline of one attempt of a send (P3), the client's request deadline (the shell's identity read has the same 15 s). */
export interface WorkspaceTiming { rosterMs: number; catchUpMs: number; pageSize: number; attemptMs: number }
export const WORKSPACE_TIMING: WorkspaceTiming = Object.freeze({ rosterMs: 20_000, catchUpMs: 60_000, pageSize: 50, attemptMs: 15_000 });

/** The person's mutations (moderation included). */
const MUTATIONS: ReadonlySet<RouteName> = new Set<RouteName>(["join", "leave", "say", "readMark", "detach", "archive"]);
const isMutation = (name: RouteName): name is MutationRoute => MUTATIONS.has(name);

/** The largest sequence (i32): a page up to a target at it is the newest page, never a `before` beyond the bound. */
const I32_MAX = 2_147_483_647;

export interface Clock {
  now(): number;
  setTimeout(fn: () => void, ms: number): number;
  clearTimeout(id: number): void;
}

/**
 * Why a workspace ended. `signed-out`: a request answered 401. `credential-ended`: the socket was closed with 4401 (the
 * session ended or was replaced). `credential-replaced`: a request answered `actor-mismatch` (another account's
 * credential is the browser's now). `refused`: the server refused the page (`forbidden` to an ordinary read: its origin
 * or host is not, or no longer, the service's).
 */
export type WorkspaceEnd =
  | { kind: "signed-out" }
  | { kind: "credential-ended" }
  | { kind: "credential-replaced" }
  | { kind: "refused"; message: string };

/** A read that failed: a refusal of the server, or no answer. `retryAt`: the server's `Retry-After` deadline of a
 * `rate-limited` or `unavailable` refusal, before which the route is not asked again (P5). */
export interface ReadError { network: boolean; message: string; retryAt: number | null }

export interface Readable<T> {
  value: T | null;
  loading: boolean;
  error: ReadError | null;
  /** When the value was read. */
  readAt: number | null;
}

export interface TimelineView {
  /** Changes whenever the room's data is replaced (a new epoch that discarded it, a loss of access, a new opening): the
   * views' own state for the timeline (position, the count of new messages) belongs to one generation. */
  generation: number;
  /** Oldest first. */
  messages: readonly Message[];
  /** The sequences of `messages` that only the administrator's switch shows (direct messages between others). */
  others: ReadonlySet<number>;
  loading: boolean;
  /** Nothing older is visible: the start of what retention keeps (or of the room). */
  startReached: boolean;
  olderLoading: boolean;
  /** Reading forward failed. */
  error: ReadError | null;
  /** Reading the older page failed; its own Retry reads it again. */
  olderError: ReadError | null;
  head: number | null;
  /** Opened at a message: whether the page around it holds it. */
  target: { seq: number; found: boolean } | null;
}

export interface RoomView {
  id: string;
  /** `not-found`: the account may not read the room (or it does not exist); nothing about it is shown. */
  access: "readable" | "not-found";
  timeline: TimelineView;
  roster: Readable<{ room: RoomInfo; participants: readonly Participant[] }>;
}

export interface WorkspaceSnapshot {
  identity: Identity;
  live: LiveState;
  lastHeartbeat: number | null;
  /** When the server last answered a read. */
  lastUpdate: number | null;
  /** `GET /api/versions` or the identity no longer lists this page's version (until the page is reloaded). */
  updateRequired: boolean;
  rooms: Readable<readonly RoomEntry[]>;
  room: RoomView | null;
  othersDirect: boolean;
  /** P10: a read with the switch was refused while the identity still says administrator: this server does not allow
   * reading direct messages between other accounts (until the person turns the switch on again or dismisses it). */
  switchRefused: boolean;
  /** Changes at every reduction of authority (whatever was discarded for it): the account pages are mounted anew. */
  authority: number;
  /** The person's drafts and messages per room. */
  participation: ParticipationSnapshot;
  /** Rooms the person left in this page, whose list entry may still say joined (P7): no composer, no read mark. */
  departed: ReadonlySet<string>;
  /** Per route, the server's `Retry-After` deadline before which it is not sent. */
  paced: ReadonlyMap<RouteName, number>;
  /** The page's search (U18): read under this authority, privileged in a room of others (rule 9.13.7). */
  search: SearchSnapshot;
}

export interface WorkspaceDeps {
  api: Api;
  clock: Clock;
  /** Opens the live socket; `null` in tests that drive hints themselves. */
  live: LiveRuntime | null;
  timing: WorkspaceTiming;
  ended(end: WorkspaceEnd): void;
  /** Who is signed in now: the shell's one identity read (a newer request supersedes an older one). */
  identify(): void;
  /** A socket opened again after the first: the account module re-reads its authority (`account:invalidate`). */
  reconnected(): void;
}

/** One timeline of a room, read under one epoch (with the switch as that epoch has it). */
interface TimelineData {
  messages: Map<number, Message>;
  cursor: number | null;
  oldest: number | null;
  head: number | null;
  loading: boolean;
  startReached: boolean;
  olderLoading: boolean;
  error: ReadError | null;
  olderError: ReadError | null;
  target: { seq: number; found: boolean } | null;
}

interface RoomData {
  id: string;
  /** Unique per instance: an answer for a room applies only to the data it was requested for. */
  generation: number;
  access: "readable" | "not-found";
  timeline: TimelineData;
  roster: Readable<{ room: RoomInfo; participants: readonly Participant[] }>;
}

/** One read at a time per key; a request while one runs makes it run once more afterwards. `ready`: `null` when the read
 * may start now, else what it waits for first (its route's pause, P5); a request while it waits is served by that run. */
class Flights {
  private readonly running = new Map<string, boolean>();
  run(key: string, ready: () => Promise<void> | null, work: () => Promise<void>): void {
    if (this.running.has(key)) { this.running.set(key, true); return; }
    this.running.set(key, false);
    void (async () => {
      for (;;) {
        const pause = ready();
        if (pause !== null) { await pause; this.running.set(key, false); }
        // A defect (anything but the outcomes a read handles) fails loudly, outside the read.
        try { await work(); } catch (error) { queueMicrotask(() => { throw error; }); }
        if (this.running.get(key) !== true) break;
        this.running.set(key, false);
      }
      this.running.delete(key);
    })();
  }
  /** A read of `key` runs or waits for its route. */
  busy(key: string): boolean { return this.running.has(key); }
}

/** One authority epoch: the abort signal and the flights of its requests, and whether they read with the switch. A new
 * epoch has flights of its own, so that no read of it waits behind a read of an earlier one. */
class Epoch {
  readonly aborts = new AbortController();
  readonly flights = new Flights();
  readonly othersDirect: boolean;
  /** The rooms that had data or a list entry read under this epoch: losing one of them reduces the epoch. */
  readonly seen = new Set<string>();
  constructor(othersDirect: boolean) { this.othersDirect = othersDirect; }
}

const empty = <T>(): Readable<T> => ({ value: null, loading: false, error: null, readAt: null });
const freshTimeline = (): TimelineData => ({
  messages: new Map(), cursor: null, oldest: null, head: null, loading: false, startReached: false, olderLoading: false, error: null, olderError: null, target: null,
});

/** A direct message between other accounts: neither its sender's account nor any recipient's is `account`. */
export function othersDirect(message: Message, account: string): boolean {
  return message.to.length > 0 && message.actor !== account && message.to.every((handle) => handle.split("/")[0] !== account);
}

export class Workspace {
  private readonly deps: WorkspaceDeps;
  private identity: Identity;
  private epoch: Epoch;
  private live: LiveConnection | null = null;
  private liveState: LiveState = { kind: "connecting" };
  private opens = 0;
  private heartbeat: number | null = null;
  private lastUpdate: number | null = null;
  private updateRequired = false;
  private rooms: Readable<readonly RoomEntry[]> = { ...empty(), loading: true };
  private readonly data = new Map<string, RoomData>();
  private generations = 0;
  /** Losses of access to a room, counted; `lostAt`: the count at a room's last loss in this epoch. */
  private accessChanges = 0;
  private readonly lostAt = new Map<string, number>();
  /** Per route, the server's `Retry-After` deadline of a `rate-limited` or `unavailable` refusal, with its message (P5). */
  private readonly paced = new Map<RouteName, { at: number; message: string }>();
  private current: string | null = null;
  private target: number | null = null;
  private visible = true;
  private switchOn = false;
  /** P10: `awaiting` after a `forbidden` to a read with the switch, until the identity read that follows tells whether the
   * role stays (`refused`: the service does not allow the switch) or went (a demotion: nothing to say). */
  private switchRefusal: "awaiting" | "refused" | null = null;
  /** After a `rooms` frame that purged privileged data: nothing privileged is read until the identity confirms the role. */
  private confirming = false;
  private authority = 0;
  private ended = false;
  private rosterTimer: number | null = null;
  private catchUpTimer: number | null = null;
  private listeners = new Set<() => void>();
  /** The depth of authority transitions under way (`transition`), and whether a change waits to be told at their end. */
  private transitions = 0;
  private untold = false;
  private cached: WorkspaceSnapshot | null = null;
  private readonly participation: Participation;
  /** Rooms the person left in this page, with the count of list reads started before (P7). */
  private readonly departed = new Map<string, number>();
  private listReads = 0;
  /** The rooms this actor had access to (a list entry or data under any read epoch), with the count of list reads
   * started when it became known (U16-01). */
  private readonly known = new Map<string, number>();
  private know(room: string): void { if (!this.known.has(room)) this.known.set(room, this.listReads); }
  private readonly search: Search;

  constructor(identity: Identity, deps: WorkspaceDeps) {
    this.identity = identity;
    this.deps = deps;
    this.epoch = new Epoch(false);
    this.participation = new Participation({
      mutate: (name, request, signal) => this.mutate(name, request, signal),
      pacedUntil: (name) => this.pacedUntil(name),
      clock: this.deps.clock,
      attemptMs: this.deps.timing.attemptMs,
      mayMark: (room) => this.mayMark(room),
      forbidden: () => { this.deps.identify(); this.readRooms(); },
      limits: () => this.identity.limits,
      account: () => this.identity.userId,
      changed: () => this.changed(),
      sent: (room) => this.refresh(room),
      // A Join's answer does not lift the fence of a Leave: only a room list read started after the leave does (U16-06).
      joined: (room) => this.refresh(room),
      left: (room) => { this.departed.set(room, this.listReads); this.refresh(room); },
      marked: () => this.readRooms(),
      // Moderation: what it changed (the roster, a System line, the list's archived mark) is read again (P1).
      moderated: (room) => this.refresh(room),
    });
    this.search = new Search({
      now: () => this.deps.clock.now(),
      authority: () => { const epoch = this.epoch; return { signal: epoch.aborts.signal, current: () => this.holds(epoch), seen: (room) => { epoch.seen.add(room); } }; },
      request: (name, request, signal, current) => this.request(name, request, signal, current),
      pause: (route, signal) => this.pauseOf(route, signal),
      // An administrator's search in a room the list does not show as a member room (or before a list told it).
      privileged: (room) => this.identity.admin && room !== null && !this.member(room),
      confirming: () => this.confirming,
      scopeRooms: (includeArchived) => this.rooms.value === null ? null
        : this.rooms.value.filter((entry) => entry.member && (includeArchived || entry.room.archivedAt === undefined)).length,
      account: () => this.identity.userId,
      refused: (error) => this.refusedPage(error),
      retryAt: (error) => this.retryAt(error),
      lost: (room) => this.lose(room),
      changed: () => this.changed(),
    });
    this.updateRequired = !identity.versions.supported.includes(PROTOCOL_VERSION);
    this.readRooms();
    this.scheduleCatchUp();
    this.startLive();
  }

  /** The live socket of this workspace's credential (a new one when the credential is replaced, P9). */
  private startLive(): void {
    const deps = this.deps;
    if (deps.live !== null) {
      this.live = new LiveConnection({
        state: (state) => { this.liveState = state; this.changed(); },
        room: (room) => this.hint(room),
        rooms: () => this.roomsHint(),
        opened: () => this.opened(),
        // 4401: the credential this workspace belongs to ended; nothing of it may stay on screen, whatever whoami says.
        signedOut: () => this.end({ kind: "credential-ended" }),
        heartbeat: (at) => { this.heartbeat = at; this.changed(); },
      }, deps.live, LIVE_TIMING);
    }
  }

  // ── What the views and the shell use ─────────────────────────────────────────────────────────────────────────

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  snapshot = (): WorkspaceSnapshot => {
    if (this.cached === null) {
      const room = this.current === null ? undefined : this.data.get(this.current);
      this.cached = {
        identity: this.identity, live: this.liveState, lastHeartbeat: this.heartbeat, lastUpdate: this.lastUpdate, updateRequired: this.updateRequired,
        rooms: this.rooms, room: room === undefined ? null : this.view(room), othersDirect: this.switchOn, switchRefused: this.switchRefusal === "refused", authority: this.authority,
        participation: this.participation.snapshot(), departed: new Set(this.departed.keys()), paced: new Map([...this.paced.entries()].map(([name, { at }]) => [name, at])),
        search: this.search.snapshot(),
      };
    }
    return this.cached;
  };

  /**
   * Fresh authority of this workspace's credential (the same account and `tokenId`; the shell ends the workspace for
   * any other). A demotion is a reduction: the switch goes off and everything read is discarded before it is read
   * again. A promotion is a new epoch that keeps what is shown.
   */
  authorize(identity: Identity): void {
    if (this.ended) return;
    if (identity.userId !== this.identity.userId || identity.tokenId !== this.identity.tokenId) throw new Error("authority of another credential");
    this.transition(() => {
      const before = this.identity;
      const confirming = this.confirming;
      this.identity = identity;
      this.confirming = false;
      // P10: the role stayed after a refusal of the switch: this server does not allow it; after a demotion nothing is said.
      if (this.switchRefusal === "awaiting") this.switchRefusal = identity.admin ? "refused" : null;
      if (!identity.admin) this.switchRefusal = null;
      // Once this page's version is no longer served, it stays so until the page is reloaded.
      this.updateRequired = this.updateRequired || !identity.versions.supported.includes(PROTOCOL_VERSION);
      if (before.admin && !identity.admin) { this.switchOn = false; this.revise(true); }
      else if (!before.admin && identity.admin) this.revise(false);
      // The role is confirmed: privileged reads start again (with the switch, every timeline anew).
      else if (confirming) this.revise(this.switchOn);
      this.changed();
    });
  }

  /**
   * A new credential of the same account (P9, P1 as amended): the actor stays, so the person's acts stay; what was read
   * under the old credential is discarded and read again under the new one, with a socket of its own.
   */
  replaceCredential(identity: Identity): void {
    if (this.ended) return;
    if (identity.userId !== this.identity.userId) throw new Error("a credential of another account");
    this.transition(() => {
      this.identity = identity;
      this.switchOn = false;
      this.switchRefusal = null;
      this.updateRequired = this.updateRequired || !identity.versions.supported.includes(PROTOCOL_VERSION);
      this.live?.stop();
      this.live = null;
      this.liveState = { kind: "connecting" };
      this.opens = 0;
      this.revise(true);
      this.startLive();
      this.changed();
    });
  }

  /** The credential may have been replaced by the same account (another tab's notice, P9): what was read goes and is
   * read again after the shell's identity read; the acts stay. */
  reduceReads(): void {
    if (this.ended) return;
    this.transition(() => {
      this.switchOn = false;
      this.switchRefusal = null;
      this.revise(true);
      this.changed();
    });
  }

  /** The page shows `room` (opened at `target`, a sequence, or at its newest messages). */
  openRoom(room: string, target: number | null): void {
    if (this.ended) return;
    const known = this.data.get(room);
    this.current = room;
    this.target = target;
    this.live?.show(this.visible ? room : null);
    // A target, or the newest messages after a view opened at a target, is a new opening of the room.
    if (known === undefined || target !== null || known.access === "not-found" || known.timeline.target !== null) {
      this.reset(room);
      this.loadRoom(room);
    } else {
      this.readForward(room);
      this.readRoster(room);
    }
    this.scheduleRoster();
    this.changed();
  }

  /** The page shows no room. */
  leaveRoom(): void {
    if (this.ended) return;
    this.current = null;
    this.target = null;
    this.live?.show(null);
    this.clearRoster();
    this.changed();
  }

  loadOlder(room: string): void {
    const data = this.data.get(room);
    if (this.ended || data === undefined || data.access !== "readable") return;
    const t = data.timeline;
    if (t.startReached || t.olderLoading || t.loading || !this.mayReadTimeline(room)) return;
    t.olderLoading = true;
    t.olderError = null;
    const epoch = this.epoch;
    // The flight belongs to this generation of the room's data: a new one (a link, a loss) reads its own older page.
    epoch.flights.run(`older:${room}:${data.generation}`, this.ready(epoch, "history"), () => this.older(epoch, data));
    this.changed();
  }

  retryRooms(): void { if (!this.ended) this.readRooms(); }
  /** Reads forward from the cursor again (or the first page, if it failed). */
  retryTimeline(room: string): void { if (!this.ended) this.syncTimeline(room); }
  /** Reads the older page again. */
  retryOlder(room: string): void { this.loadOlder(room); }
  retryRoster(room: string): void { if (!this.ended) this.readRoster(room); }
  dismissTarget(room: string): void {
    const data = this.data.get(room);
    if (data === undefined) return;
    if (room === this.current) this.target = null;
    if (data.timeline.target !== null) { data.timeline.target = null; this.changed(); }
  }

  /** The person asked to reconnect now, or the browser's network came back: the socket, and every read again. */
  reconnect(): void {
    if (this.ended) return;
    this.live?.reconnect();
    this.resync();
  }

  /** The tab became visible or hidden: a hidden tab reports no room, a returning one reads everything again. */
  setVisible(visible: boolean): void {
    if (visible === this.visible || this.ended) return;
    this.visible = visible;
    this.live?.show(visible ? this.current : null);
    if (visible) this.resync();
  }

  /**
   * The administrator's switch for direct messages between other accounts (its controls: the banner of a room of others
   * and the menu of a member room, rule 9.22). Each change is a new epoch that discards everything read: on, every
   * timeline is read anew with the switch; off, nothing read with it stays and no answer of a request made while it was
   * on is applied afterwards. Turning it on again after a refusal (P10) asks the server again.
   */
  setOthersDirect(on: boolean): void {
    if (on && !this.identity.admin) throw new Error("the switch for others' direct messages needs an administrator");
    if (on === this.switchOn || this.ended) return;
    this.transition(() => {
      this.switchOn = on;
      if (on) this.switchRefusal = null;
      this.revise(true);
      this.changed();
    });
  }

  /** The person dismissed the line of P10. */
  dismissSwitchRefusal(): void {
    if (this.ended || this.switchRefusal !== "refused") return;
    this.switchRefusal = null;
    this.changed();
  }

  // ── Search (U18): one search at a time, read under the current authority; never `othersDirect` (N40) ───────────

  /** The person pressed Enter in the search page's field, or a scope button of a submitted search: the first page of
   * the query string. */
  submitSearch(source: string): void { if (!this.ended) this.search.submit(source); }
  /** Another page of the search shown, in the mode it started in. */
  searchPage(offset: number): void { if (!this.ended) this.search.goTo(offset); }
  retrySearch(): void { if (!this.ended) this.search.retry(); }
  /** A search afresh from `origin` (choice 10): from a room's menu its draft is that room's term (`scoped`), else it is
   * empty. */
  beginSearch(origin: string | null, scoped: boolean): void { if (!this.ended) this.search.begin(origin, scoped); }
  /** A search afresh from the masthead's field with its first page, the query string as typed: what an earlier search
   * showed goes only once it passed every check (a refused one changes nothing but the refusal). */
  submitSearchAfresh(origin: string | null, source: string): void { if (!this.ended) this.search.submitAfresh(origin, source); }
  /** The search page is shown: the capabilities, which say the modes a search may ask for, are read when not fresh. */
  wantSearchModes(): void { if (!this.ended) this.search.wantCapabilities(); }
  /** The person opened the hit `seq` of `room` (9g). */
  openHit(room: string, seq: number): void { if (!this.ended) this.search.open(room, seq); }

  // ── Moderation (U17): the person's acts (P1); the server decides whether the actor may ──────────────────────────

  /** Removes the participant `handle` from `room` (`detach` by handle). */
  detach(room: string, handle: string): Promise<MutationOutcome> { return this.participation.detach(room, handle); }
  /** Archives (`archived` true) or reopens `room`. */
  archive(room: string, archived: boolean): Promise<MutationOutcome> { return this.participation.archive(room, archived); }

  // ── The person's part (U16): drafts, sending, join, leave, the read mark ─────────────────────────────────────

  setDraft(room: string, text: string): void { this.participation.setText(room, text); }
  addRecipient(room: string, handle: string): void { this.participation.addRecipient(room, handle); }
  removeRecipient(room: string, handle: string): void { this.participation.removeRecipient(room, handle); }
  unlinkReply(room: string): void { this.participation.unlink(room); }
  chooseRoom(room: string): void { this.participation.chooseRoom(room); }
  takeBack(room: string, requestId: string): void { this.participation.takeBack(room, requestId); }
  cancelReply(room: string): void { this.participation.cancelReply(room); }

  /** Starts a reply to the message `seq` of the opened room: a message read under this epoch and not one that only the
   * administrator's switch shows (the server looks a reply's target up without it). */
  reply(room: string, seq: number): void {
    const data = this.data.get(room);
    if (this.ended || data === undefined || data.access !== "readable") return;
    const message = data.timeline.messages.get(seq);
    if (message === undefined || message.kind !== MessageKind.Chat || (this.epoch.othersDirect && othersDirect(message, this.identity.userId))) return;
    const roster = data.roster.value;
    const active = roster === null ? null : new Set(roster.participants.filter((participant) => participant.presence !== Presence.Left).map((participant) => participant.handle));
    this.participation.reply(room, message, active);
  }

  /** Sends the draft of `room` as one frozen act of sending; `false` when it cannot be sent now. */
  /** Not after Leave succeeded (P7). */
  send(room: string): boolean { return !this.ended && !this.departed.has(room) && this.participation.send(room); }
  retrySend(room: string, requestId: string): void { this.participation.retry(room, requestId); }
  dismissSend(room: string, requestId: string): void { this.participation.dismiss(room, requestId); }
  join(room: string, about: string, topic: string | null): Promise<MutationOutcome> { return this.participation.join(room, about, topic); }
  leave(room: string): Promise<MutationOutcome> { return this.participation.leave(room); }
  /** A message is sending or not confirmed: closing the tab asks first. */
  unconfirmed(): boolean { return this.participation.unconfirmed(); }

  /** The opened room's timeline shows `seq` at its bottom: in a visible tab of a joined room the read mark moves to it. */
  displayed(room: string, seq: number): void {
    if (!this.mayMark(room)) return;
    this.participation.displayed(room, seq, this.entry(room)!.readSeq!);
  }

  private entry(room: string): RoomEntry | undefined { return (this.rooms.value ?? []).find((candidate) => candidate.room.id === room); }
  /** A visible tab shows the room, its person is joined by the list and did not leave in this page since. */
  private mayMark(room: string): boolean {
    if (this.ended || !this.visible || room !== this.current || this.departed.has(room)) return false;
    const entry = this.entry(room);
    return entry !== undefined && entry.joined && entry.readSeq !== undefined;
  }

  /** Ends the workspace: every request is aborted and no answer applies, the socket closes, timers stop, nothing it read
   * is kept. */
  dispose(): void {
    if (this.ended) return;
    this.ended = true;
    this.epoch.aborts.abort();
    this.search.dispose();
    this.participation.dispose();
    this.live?.stop();
    this.clearRoster();
    if (this.catchUpTimer !== null) this.deps.clock.clearTimeout(this.catchUpTimer);
    this.data.clear();
    this.lostAt.clear();
    this.rooms = empty();
    this.switchOn = false;
    this.switchRefusal = null;
    this.current = null;
    this.cached = null;
    this.listeners.clear();
  }

  // ── Internals ────────────────────────────────────────────────────────────────────────────────────────────────

  /** After an act of `room`: the list, and the room if the page shows it (a room that was not readable, opened again: the
   * person may read it now). Reads only: an act's answer writes nothing into the page's data (P1). */
  private refresh(room: string): void {
    if (this.ended) return;
    this.readRooms();
    const data = this.data.get(room);
    // Only the room the page shows is read again; under the read authority of now (its epoch and the room's data).
    if (data === undefined || room !== this.current) return;
    if (data.access === "not-found") {
      if (room === this.current) { this.reset(room); this.loadRoom(room); }
      return;
    }
    this.readForward(room);
    if (room === this.current) this.readRoster(room);
  }

  private changed(): void {
    if (this.ended) return;
    this.cached = null;
    if (this.transitions > 0) { this.untold = true; return; }
    for (const listener of [...this.listeners]) listener();
  }

  /** The synchronous part of an authority transition (a purge, a reduction, a loss, a replaced credential): its
   * subscribers are told once, when it is complete, never of a state between (the old search's answer with the new
   * authority). */
  private transition(body: () => void): void {
    this.transitions++;
    try { body(); } finally { this.transitions--; }
    if (this.transitions === 0 && this.untold) { this.untold = false; this.changed(); }
  }

  /**
   * A new authority epoch: every request of the current one is aborted, and none of its answers applies afterwards.
   * `reduce`: what the page may show can have shrunk, and everything read under the old epoch is discarded first. Then
   * the list and the opened room are read again.
   */
  private revise(reduce: boolean): void { this.transition(() => this.reviseNow(reduce)); }

  private reviseNow(reduce: boolean): void {
    this.epoch.aborts.abort();
    this.epoch = new Epoch(this.switchOn && !this.confirming);
    this.lostAt.clear();
    if (reduce) {
      this.authority++;
      this.data.clear();
      this.rooms = { value: null, loading: true, error: null, readAt: null };
    } else {
      // The aborted reads of the kept data are read again below or when their room is opened again.
      for (const data of this.data.values()) { data.timeline.olderLoading = false; data.roster = { ...data.roster, loading: false }; }
    }
    this.cached = null;
    // The search's old payload goes before any read of the new epoch starts and before anybody is told.
    this.search.revised(reduce);
    this.readRooms();
    if (this.current !== null) {
      if (!this.data.has(this.current)) this.reset(this.current);
      this.loadRoom(this.current);
    }
  }

  /** A room of which the list says the account is a member. */
  private member(room: string): boolean { return (this.rooms.value ?? []).some((entry) => entry.room.id === room && entry.member); }
  /** Whether `room` may be read now: not a room that may be privileged while the role awaits its confirmation. */
  private mayRead(room: string): boolean { return !this.confirming || this.member(room); }
  /** Whether the timeline of `room` may be read now. P11: while the role awaits its confirmation with the switch on, no
   * timeline is read (it shows its loading state); read without the switch it would contradict the switch's banner. */
  private mayReadTimeline(room: string): boolean { return this.mayRead(room) && !(this.confirming && this.switchOn); }
  /** The workspace shows something privileged: read with the switch, or a room that is no member room. */
  private holdsPrivileged(): boolean {
    if (this.epoch.othersDirect) return true;
    if (!this.identity.admin) return false;
    return (this.rooms.value ?? []).some((entry) => !entry.member) || [...this.data.keys()].some((room) => !this.member(room)) || this.search.holdsPrivileged();
  }

  /**
   * A `rooms` frame while something privileged is shown: a new epoch without it. What was read with the switch (every
   * timeline then), the rooms that are no member rooms and their list entries go at once; member rooms keep their list
   * entries and rosters; their timelines read with the switch wait in their loading state until the identity confirms
   * the role (P11), the others stay.
   */
  private purgePrivileged(): void { this.transition(() => this.purgeNow()); }

  private purgeNow(): void {
    const withSwitch = this.epoch.othersDirect;
    this.confirming = true;
    this.epoch.aborts.abort();
    this.epoch = new Epoch(false);
    this.lostAt.clear();
    this.authority++;
    const kept = (this.rooms.value ?? []).filter((entry) => entry.member);
    if (this.rooms.value !== null) this.rooms = { ...this.rooms, value: kept };
    for (const [room, data] of [...this.data.entries()]) {
      if (!this.member(room)) {
        // The opened room of others waits for the confirmation in its loading state (P11).
        if (room === this.current) { this.reset(room); this.data.get(room)!.timeline.loading = true; } else this.data.delete(room);
      } else if (withSwitch) {
        // P11: the timeline waits for the confirmation in its loading state.
        this.data.set(room, { ...data, generation: ++this.generations, timeline: { ...freshTimeline(), loading: this.switchOn }, roster: { ...data.roster, loading: false } });
      } else { data.timeline.olderLoading = false; data.roster = { ...data.roster, loading: false }; }
    }
    this.cached = null;
    // A privileged search's hits, excerpts, counts and `pending` go now, before any read starts and before anybody is
    // told; it is read again once the role is confirmed.
    this.search.purged();
    this.readRooms();
    if (this.current !== null) this.loadRoom(this.current);
  }

  private view(data: RoomData): RoomView {
    const t = data.timeline;
    const messages = [...t.messages.values()].sort((a, b) => a.seq - b.seq);
    const others = this.epoch.othersDirect ? new Set(messages.filter((message) => othersDirect(message, this.identity.userId)).map((message) => message.seq)) : new Set<number>();
    return {
      id: data.id, access: data.access, roster: data.roster,
      timeline: { generation: data.generation, messages, others, loading: t.loading, startReached: t.startReached, olderLoading: t.olderLoading, error: t.error, olderError: t.olderError, head: t.head, target: t.target },
    };
  }

  private reset(room: string): void {
    this.data.set(room, { id: room, generation: ++this.generations, access: "readable", timeline: freshTimeline(), roster: { ...empty(), loading: true } });
  }

  /** The epoch is still the workspace's current one. */
  private holds(epoch: Epoch): boolean { return !this.ended && epoch === this.epoch; }
  /** An answer for `data` read under `epoch` may be applied. */
  private applies(epoch: Epoch, data: RoomData): boolean { return this.holds(epoch) && this.data.get(data.id) === data; }

  /** One request of `epoch`: the account's actor, the epoch's abort signal, the server's pacing, the outcomes that end
   * the workspace. An answer of an epoch that is no longer current is `Aborted`. */
  private call<K extends RouteName>(epoch: Epoch, name: K, request: RequestOf<K>): Promise<ResultOf<K>> {
    return this.request(name, request, epoch.aborts.signal, () => this.holds(epoch));
  }

  /** One mutation of the person (`Participation`): under its own epoch's signal, which a reduction aborts. */
  private mutate<K extends MutationRoute>(name: K, request: RequestOf<K>, signal: AbortSignal): Promise<ResultOf<K>> {
    return this.request(name, request, signal, () => !this.ended && !signal.aborted);
  }

  private pacedUntil(name: RouteName): number | null { return this.paced.get(name)?.at ?? null; }

  /** One request: `current` says whether its answer may still be applied (else `Aborted`, whatever the transport
   * delivered); the server's pacing; a 401 or `actor-mismatch` ends the workspace. */
  private async request<K extends RouteName>(name: K, request: RequestOf<K>, signal: AbortSignal, current: () => boolean): Promise<ResultOf<K>> {
    if (!current()) throw new Aborted();
    const paced = this.paced.get(name);
    const now = this.deps.clock.now();
    if (paced !== undefined && now < paced.at) {
      // P5: an act is refused by the page until the deadline; a read due meanwhile is sent at it.
      if (isMutation(name)) throw new ApiFailure(STATUS_TOO_MANY_REQUESTS, FAILURE_CODE.rateLimited, paced.message, null, paced.at - now);
      await this.pauseOf(name, signal);
      if (!current()) throw new Aborted();
    }
    const actor = name === "versions" ? null : this.identity.actor;
    try {
      const result = await this.deps.api.call(name, actor, request, signal);
      if (!current()) throw new Aborted();
      this.lastUpdate = this.deps.clock.now();
      return result;
    } catch (error) {
      if (!current()) throw new Aborted();
      if (error instanceof ApiFailure && error.code === FAILURE_CODE.unauthorized) { this.end({ kind: "signed-out" }); throw new Aborted(); }
      if (error instanceof ApiFailure && error.is(FAILURE_CODE.conflict, FAILURE_REASON.actorMismatch)) { this.end({ kind: "credential-replaced" }); throw new Aborted(); }
      // P5: one deadline per route, the latest outstanding, for reads and acts alike.
      const at = this.retryAt(error);
      if (at !== null) {
        if (at > (this.paced.get(name)?.at ?? 0)) {
          this.paced.set(name, { at, message: (error as ApiFailure).message });
          if (isMutation(name)) this.participation.paced(name, at);
        }
        this.changed();
      }
      throw error;
    }
  }

  private end(end: WorkspaceEnd): void {
    if (this.ended) return;
    this.dispose();
    this.deps.ended(end);
  }

  /** `forbidden` to an ordinary read: the server refuses the page itself. */
  private refusedPage(error: unknown): boolean {
    if (!(error instanceof ApiFailure) || error.code !== FAILURE_CODE.forbidden) return false;
    this.end({ kind: "refused", message: error.message });
    return true;
  }

  /** P5: the deadline a refusal sets for its route: `rate-limited` or `unavailable` with `Retry-After`. */
  private retryAt(error: unknown): number | null {
    if (!(error instanceof ApiFailure) || error.retryAfterMs === null) return null;
    return error.code === FAILURE_CODE.rateLimited || error.code === FAILURE_CODE.unavailable ? this.deps.clock.now() + error.retryAfterMs : null;
  }

  /** P5: whether `route` is paused now (and the requests of `signal` still wanted). */
  private pausedNow(route: RouteName, signal: AbortSignal): boolean {
    const at = this.pacedUntil(route);
    return at !== null && this.deps.clock.now() < at && !signal.aborted && !this.ended;
  }

  /** Resolves when the pause of `route` has ended (the latest deadline, also one set meanwhile) or `signal` aborted. */
  private async pauseOf(route: RouteName, signal: AbortSignal): Promise<void> {
    while (this.pausedNow(route, signal)) {
      await new Promise<void>((resolve) => {
        const done = () => { this.deps.clock.clearTimeout(timer); signal.removeEventListener("abort", done); resolve(); };
        const timer = this.deps.clock.setTimeout(done, this.pacedUntil(route)! - this.deps.clock.now());
        signal.addEventListener("abort", done);
      });
    }
  }

  /** What a read of `epoch` on `route` waits for before it starts: `null` now, or the route's pause (P5). */
  private ready(epoch: Epoch, route: RouteName): () => Promise<void> | null {
    return () => this.pausedNow(route, epoch.aborts.signal) ? this.pauseOf(route, epoch.aborts.signal) : null;
  }

  private failed(error: unknown): ReadError {
    if (error instanceof ApiFailure) return { network: false, message: error.message, retryAt: this.retryAt(error) };
    // The server answered, but not with the contract's DTO: an answer with an error, not a lost connection.
    if (error instanceof InvalidResponse) return { network: false, message: error.message, retryAt: null };
    if (error instanceof NetworkFailure) return { network: true, message: error.message, retryAt: null };
    throw error;
  }

  private readRooms(): void {
    const epoch = this.epoch;
    this.rooms = { ...this.rooms, loading: true };
    epoch.flights.run("rooms", this.ready(epoch, "rooms"), async () => {
      if (!this.holds(epoch)) return;
      const mark = this.accessChanges;
      const serial = ++this.listReads;
      try {
        const result = await this.call(epoch, "rooms", undefined);
        // A room whose access was lost after this request started is not brought back by its answer.
        const listed = new Set(result.rooms.map((entry) => entry.room.id));
        // A room listed or read under this epoch that is no longer listed: the epoch is reduced.
        const gone = [...epoch.seen].filter((room) => !listed.has(room));
        if (gone.length > 0) { this.reduceForLoss(gone); return; }
        // A list read that started after a Leave tells whether the person is joined there (P7).
        for (const [room, at] of [...this.departed.entries()]) if (at < serial) this.departed.delete(room);
        // While the role awaits its confirmation, only member rooms are shown.
        const entries = result.rooms.filter((entry) => { const lost = this.lostAt.get(entry.room.id); return (lost === undefined || lost <= mark) && (!this.confirming || entry.member); });
        this.rooms = { value: entries, loading: false, error: null, readAt: this.deps.clock.now() };
        for (const entry of entries) { epoch.seen.add(entry.room.id); this.know(entry.room.id); }
        // A room this actor had access to under any read epoch that this fresh list no longer holds: its acts end, so
        // that no old Retry posts into a later room of the same id (U16-01). Not a room first known after this read began.
        for (const [room, since] of [...this.known.entries()]) if (since < serial && !listed.has(room)) { this.known.delete(room); this.participation.forget(room); }
        for (const data of [...this.data.values()]) {
          // Loss of access (9.5) of a room not read under this epoch: it loses what was cached for it; an opened one is
          // read again, which tells whether it is still readable.
          if (data.access === "readable" && !listed.has(data.id)) {
            this.known.delete(data.id);
            this.participation.forget(data.id);
            this.markLost(data.id);
            this.reset(data.id);
            if (data.id === this.current) this.loadRoom(data.id); else this.data.delete(data.id);
          }
        }
        // An opened member room that waited for the list (while the role awaits its confirmation) is read now.
        const opened = this.current === null ? undefined : this.data.get(this.current);
        if (opened !== undefined && opened.access === "readable" && opened.timeline.cursor === null && !epoch.flights.busy(`timeline:${opened.id}`)
          && this.mayReadTimeline(opened.id)) this.loadRoom(opened.id);
      } catch (error) {
        if (error instanceof Aborted || this.refusedPage(error)) return;
        this.rooms = { ...this.rooms, loading: false, error: this.failed(error) };
      }
      this.changed();
    });
    this.changed();
  }

  private readVersions(): void {
    const epoch = this.epoch;
    epoch.flights.run("versions", this.ready(epoch, "versions"), async () => {
      try {
        const versions = await this.call(epoch, "versions", undefined);
        this.updateRequired = this.updateRequired || !versions.supported.includes(PROTOCOL_VERSION);
        this.changed();
      } catch (error) { if (!(error instanceof Aborted || error instanceof ApiFailure || error instanceof NetworkFailure)) throw error; }
    });
  }

  /** A history read of `epoch` for `data`; `null` when its answer may not be applied. */
  private async history(epoch: Epoch, data: RoomData, before: number | undefined, after: number | undefined, limit: number): Promise<HistoryResult | null> {
    try {
      const result = await this.call(epoch, "history", new HistoryRequest(data.id, before, after, limit, epoch.othersDirect));
      if (!this.applies(epoch, data)) return null;
      epoch.seen.add(data.id);
      this.know(data.id);
      return result;
    } catch (error) {
      if (error instanceof Aborted || !this.applies(epoch, data)) return null;
      if (error instanceof ApiFailure && error.code === FAILURE_CODE.notFound) { this.lose(data.id); return null; }
      if (error instanceof ApiFailure && error.code === FAILURE_CODE.forbidden && epoch.othersDirect) {
        // The switch is no longer granted (a demotion, the service's setting): everything read with it goes; the identity
        // read that follows tells which (P10).
        this.transition(() => {
          this.switchOn = false;
          this.switchRefusal = "awaiting";
          this.revise(true);
          this.deps.identify();
          this.changed();
        });
        return null;
      }
      if (this.refusedPage(error)) return null;
      throw error;
    }
  }

  private markLost(room: string): void {
    this.accessChanges++;
    this.lostAt.set(room, this.accessChanges);
  }

  /** A room read or listed under this epoch is lost: everything read under the epoch goes (a demotion or retention may
   * have taken more than this room), its requests are aborted, the identity is read again, then everything else. */
  private reduceForLoss(lost: readonly string[]): void {
    this.transition(() => {
      // The rooms lost leave the page, and their acts with them (P1); the acts of other rooms stay.
      for (const room of lost) { this.known.delete(room); this.participation.forget(room); }
      this.revise(true);
      this.deps.identify();
      this.changed();
    });
  }

  /** The account may not read `room`: a room read or listed under this epoch reduces the epoch; any other loses what
   * was cached for it, its entry in the list as well, at once. */
  private lose(room: string): void {
    if (this.epoch.seen.has(room)) { this.reduceForLoss([room]); return; }
    this.transition(() => {
      // Only a room this actor had access to leaves the page with its acts; a Join of a room never listed is not one.
      if (this.known.delete(room)) this.participation.forget(room);
      this.markLost(room);
      if (this.data.has(room)) this.data.set(room, { id: room, generation: ++this.generations, access: "not-found", timeline: freshTimeline(), roster: empty() });
      if (this.rooms.value !== null) this.rooms = { ...this.rooms, value: this.rooms.value.filter((entry) => entry.room.id !== room) };
      this.changed();
    });
  }

  private absorb(t: TimelineData, messages: readonly Message[]): void {
    for (const message of messages) t.messages.set(message.seq, message);
    const first = messages[0];
    if (first !== undefined && (t.oldest === null || first.seq < t.oldest)) t.oldest = first.seq;
  }

  private pageSize(): number { return Math.min(this.deps.timing.pageSize, this.identity.limits.historyLimit); }

  /** Reads the opened room's timeline (from the route's target when it has none yet) and its roster. */
  private loadRoom(room: string): void {
    const data = this.data.get(room);
    if (data === undefined) return;
    const t = data.timeline;
    t.loading = t.cursor === null;
    t.error = null;
    if (t.cursor === null) t.target = this.target === null || room !== this.current ? null : { seq: this.target, found: false };
    // A room that may be privileged while the role awaits its confirmation waits in its loading state (P11).
    if (!this.mayRead(room)) return;
    if (this.mayReadTimeline(room)) this.syncTimeline(room);
    this.readRoster(room);
  }

  /** Reads forward from the cursor of an opened room; one without a timeline yet is loaded. */
  private readForward(room: string): void {
    const data = this.data.get(room);
    if (data === undefined || data.access !== "readable") return;
    this.syncTimeline(room);
  }

  /** The one read of a room's timeline at a time: the first page if it has none, then forward until caught up. */
  private syncTimeline(room: string): void {
    const epoch = this.epoch;
    epoch.flights.run(`timeline:${room}`, this.ready(epoch, "history"), async () => {
      const data = this.data.get(room);
      if (data === undefined || data.access !== "readable" || !this.holds(epoch) || !this.mayReadTimeline(room)) return;
      const t = data.timeline;
      try {
        if (t.cursor === null && !(await this.first(epoch, data))) return;
        await this.forward(epoch, data);
        if (this.applies(epoch, data)) t.error = null;
      } catch (error) {
        if (error instanceof Aborted || !this.applies(epoch, data)) return;
        t.error = this.failed(error);
      } finally {
        if (this.applies(epoch, data)) { t.loading = false; this.changed(); }
      }
    });
    this.changed();
  }

  /** The first page: the newest messages, or those up to the target. `false` when the answer was not applied. */
  private async first(epoch: Epoch, data: RoomData): Promise<boolean> {
    const t = data.timeline;
    const limit = this.pageSize();
    const target = t.target === null ? null : t.target.seq;
    t.loading = true;
    // A target at the largest sequence can only be in the newest page; `before` may not pass the bound.
    const before = target === null || target >= I32_MAX ? undefined : target + 1;
    const page = await this.history(epoch, data, before, undefined, limit);
    if (page === null) return false;
    if (target !== null && !page.messages.some((message) => message.seq === target)) {
      // "This message is no longer available": the room opens at its newest messages instead.
      t.target = { seq: target, found: false };
      const newest = before === undefined ? page : await this.history(epoch, data, undefined, undefined, limit);
      if (newest === null) return false;
      this.page(data, newest, limit, newest.next);
      return true;
    }
    if (target !== null) t.target = { seq: target, found: true };
    const last = page.messages.at(-1);
    this.page(data, page, limit, target === null || last === undefined || before === undefined ? page.next : last.seq);
    return true;
  }

  private page(data: RoomData, page: HistoryResult, limit: number, cursor: number): void {
    const t = data.timeline;
    this.absorb(t, page.messages);
    t.head = page.head;
    t.cursor = cursor;
    t.startReached = page.messages.length < limit;
    if (t.oldest === null) t.oldest = page.head + 1;
    data.access = "readable";
  }

  /** Reads forward from the cursor until caught up (`next` equals `head`). */
  private async forward(epoch: Epoch, data: RoomData): Promise<void> {
    const t = data.timeline;
    for (;;) {
      const cursor = t.cursor;
      if (cursor === null) return;
      const page = await this.history(epoch, data, undefined, cursor, this.identity.limits.historyLimit);
      if (page === null) return;
      this.absorb(t, page.messages);
      t.head = page.head;
      t.cursor = Math.max(cursor, page.next);
      this.changed();
      if (page.next >= page.head) return;
    }
  }

  private async older(epoch: Epoch, data: RoomData): Promise<void> {
    if (!this.applies(epoch, data)) return;
    const t = data.timeline;
    try {
      const oldest = t.oldest;
      if (oldest === null || oldest <= 1) { t.startReached = true; return; }
      const limit = this.pageSize();
      const page = await this.history(epoch, data, oldest, undefined, limit);
      if (page === null) return;
      this.absorb(t, page.messages);
      if (page.messages.length < limit) t.startReached = true;
      t.olderError = null;
    } catch (error) {
      if (error instanceof Aborted || !this.applies(epoch, data)) return;
      t.olderError = this.failed(error);
    } finally {
      if (this.applies(epoch, data)) { t.olderLoading = false; this.changed(); }
    }
  }

  private readRoster(room: string): void {
    const data = this.data.get(room);
    if (data === undefined || data.access !== "readable") return;
    data.roster = { ...data.roster, loading: true };
    const epoch = this.epoch;
    epoch.flights.run(`roster:${room}`, this.ready(epoch, "roster"), async () => {
      const current = this.data.get(room);
      if (current === undefined || current.access !== "readable" || !this.holds(epoch) || !this.mayRead(room)) return;
      try {
        const result = await this.call(epoch, "roster", new RosterRequest(room));
        if (!this.applies(epoch, current)) return;
        epoch.seen.add(room);
        this.know(room);
        current.roster = { value: { room: result.room, participants: result.participants }, loading: false, error: null, readAt: this.deps.clock.now() };
      } catch (error) {
        if (error instanceof Aborted || !this.applies(epoch, current)) return;
        if (error instanceof ApiFailure && error.code === FAILURE_CODE.notFound) { this.lose(room); return; }
        if (this.refusedPage(error)) return;
        current.roster = { ...current.roster, loading: false, error: this.failed(error) };
      }
      this.changed();
    });
    this.changed();
  }

  private hint(room: string): void {
    this.readRooms();
    if (this.data.has(room)) {
      this.readForward(room);
      if (room === this.current) this.readRoster(room);
    }
  }

  /** `rooms`: the list, the role or the right to read a room changed. Privileged data is purged until the identity
   * confirms the role; without any, a new epoch keeps what is shown. The shell reads the identity again. */
  private roomsHint(): void {
    this.transition(() => {
      if (this.holdsPrivileged()) this.purgePrivileged(); else this.revise(false);
      this.deps.identify();
      this.changed();
    });
  }

  private opened(): void {
    this.opens++;
    if (this.opens > 1) {
      this.readVersions();
      this.deps.reconnected();
    }
    this.resync();
  }

  /** Everything again: identity, list, the opened room. */
  private resync(): void {
    this.deps.identify();
    this.readRooms();
    if (this.current !== null) {
      this.readForward(this.current);
      this.readRoster(this.current);
    }
  }

  private scheduleRoster(): void {
    this.clearRoster();
    this.rosterTimer = this.deps.clock.setTimeout(() => {
      this.rosterTimer = null;
      if (this.current !== null) { this.readRoster(this.current); this.scheduleRoster(); }
    }, this.deps.timing.rosterMs);
  }

  private clearRoster(): void {
    if (this.rosterTimer !== null) this.deps.clock.clearTimeout(this.rosterTimer);
    this.rosterTimer = null;
  }

  private scheduleCatchUp(): void {
    this.catchUpTimer = this.deps.clock.setTimeout(() => {
      this.catchUpTimer = null;
      this.resync();
      this.scheduleCatchUp();
    }, this.deps.timing.catchUpMs);
  }
}
