/**
 * The data layer of one signed-in account (design 9.5): the room list, the rooms the page has opened (timeline and
 * roster), and the live socket's hints, as one snapshot the views render. A workspace belongs to one credential of one
 * account: when the credential ends, another account signs in in this browser or the server refuses the page, it ends
 * (`WorkspaceEnd`) with everything it held, and the shell decides what comes next; nothing of it is carried over.
 *
 * Rules it keeps:
 * - Frames are hints. On a `room` hint it reads the room list again and, for an opened room, reads forward from its
 *   cursor until `next` equals `head` and reads the roster; on `rooms` it reads whoami and the list. After every open of
 *   the socket, on the return of a hidden tab and on its own timer it reads all of it, because nothing is sent on
 *   connecting and nothing missed is sent again; the roster is also read on a timer, because presence ages without
 *   commits. It never waits for a hint with a particular head and assumes neither one hint per commit nor an order.
 * - A read answers into the state it was started for: an answer of a workspace that ended, of a room whose data was
 *   dropped since, of a timeline that is no longer the one shown, or of a request made with the administrator's switch
 *   whose generation changed, is not applied.
 * - Loss of access: a room whose reads answer `not-found`, or that leaves the list, loses what was cached for it, its
 *   entry in the list included. A `forbidden` to an ordinary read is no matter of the room (the contract refuses rooms
 *   with `not-found`): it concerns the page's origin or session, and the workspace ends (`refused`).
 * - What is read with `othersDirect` is a timeline of its own (its pages, cursor, start and target), never shared with
 *   the ordinary one and never written to browser storage (nothing of a workspace is); it is discarded as a whole when
 *   the switch goes off, when the account is no administrator any more (whoami, a `forbidden` answer to such a read) and
 *   with the workspace, and the ordinary history is read again.
 */
import type { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import type { RoomInfo } from "@ponygirls/blabber-api/blabber/api/RoomInfo.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { Aborted, ApiFailure, FAILURE_CODE, FAILURE_REASON, NetworkFailure, type Api } from "./api.ts";
import { LIVE_TIMING, LiveConnection, type LiveRuntime, type LiveState } from "./live.ts";
import { PROTOCOL_VERSION, type RequestOf, type ResultOf, type RouteName } from "./wire.ts";

/** The page's own timers (design 9.5): the roster of an open room every 20 s, everything every 60 s. */
export interface WorkspaceTiming { rosterMs: number; catchUpMs: number; pageSize: number }
export const WORKSPACE_TIMING: WorkspaceTiming = Object.freeze({ rosterMs: 20_000, catchUpMs: 60_000, pageSize: 50 });

/** The largest sequence (i32): a page up to a target at it is the newest page, never a `before` beyond the bound. */
const I32_MAX = 2_147_483_647;

export interface Clock {
  now(): number;
  setTimeout(fn: () => void, ms: number): number;
  clearTimeout(id: number): void;
}

/**
 * Why a workspace ended. `signed-out`: a request answered 401. `credential-ended`: the socket was closed with 4401 (the
 * session ended or was replaced); whoever is signed in now is for the shell to find out. `account-changed`: another
 * account is signed in in this browser. `refused`: the server refused the page (`forbidden` to an ordinary read: its
 * origin or host is not, or no longer, the service's).
 */
export type WorkspaceEnd =
  | { kind: "signed-out" }
  | { kind: "credential-ended" }
  | { kind: "account-changed"; identity: Identity }
  | { kind: "refused"; message: string };

/** A read that failed: a refusal of the server, or no answer. */
export interface ReadError { network: boolean; message: string }

export interface Readable<T> {
  value: T | null;
  loading: boolean;
  error: ReadError | null;
  /** When the value was read. */
  readAt: number | null;
}

export interface TimelineView {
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
  /** Reading the older page failed; Retry reads it again. */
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
  /** `GET /api/versions` no longer lists this page's version. */
  updateRequired: boolean;
  rooms: Readable<readonly RoomEntry[]>;
  room: RoomView | null;
  othersDirect: boolean;
}

export interface WorkspaceDeps {
  api: Api;
  clock: Clock;
  /** Opens the live socket; `null` in tests that drive hints themselves. */
  live: LiveRuntime | null;
  timing: WorkspaceTiming;
  ended(end: WorkspaceEnd): void;
  /** A socket opened again after the first: the account module re-reads its authority (`account:invalidate`). */
  reconnected(): void;
}

/** One timeline of a room: the ordinary one, or the one read with the administrator's switch (`privileged`). */
interface TimelineData {
  privileged: boolean;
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
  /** Changes whenever the room's data is dropped: answers started before are not applied. */
  epoch: number;
  access: "readable" | "not-found";
  ordinary: TimelineData;
  /** While the switch is on: the timeline read with it. */
  privileged: TimelineData | null;
  roster: Readable<{ room: RoomInfo; participants: readonly Participant[] }>;
}

/** One read at a time per key; a request while one runs makes it run once more afterwards. */
class Flights {
  private readonly running = new Map<string, boolean>();
  run(key: string, work: () => Promise<void>): void {
    if (this.running.has(key)) { this.running.set(key, true); return; }
    this.running.set(key, false);
    void (async () => {
      for (;;) {
        // A defect (anything but the outcomes a read handles) fails loudly, outside the read.
        try { await work(); } catch (error) { queueMicrotask(() => { throw error; }); }
        if (this.running.get(key) !== true) break;
        this.running.set(key, false);
      }
      this.running.delete(key);
    })();
  }
}

const empty = <T>(): Readable<T> => ({ value: null, loading: false, error: null, readAt: null });
const freshTimeline = (privileged: boolean): TimelineData => ({
  privileged, messages: new Map(), cursor: null, oldest: null, head: null, loading: false, startReached: false, olderLoading: false, error: null, olderError: null, target: null,
});

/** A direct message between other accounts: neither its sender's account nor any recipient's is `account`. */
export function othersDirect(message: Message, account: string): boolean {
  return message.to.length > 0 && message.actor !== account && message.to.every((handle) => handle.split("/")[0] !== account);
}

export class Workspace {
  private readonly deps: WorkspaceDeps;
  private identity: Identity;
  private live: LiveConnection | null = null;
  private liveState: LiveState = { kind: "connecting" };
  private opens = 0;
  private heartbeat: number | null = null;
  private lastUpdate: number | null = null;
  private updateRequired = false;
  private rooms: Readable<readonly RoomEntry[]> = { ...empty(), loading: true };
  private readonly data = new Map<string, RoomData>();
  private current: string | null = null;
  private visible = true;
  private switchOn = false;
  /** Generation of the administrator's switch: an answer of a request made under another one is not applied. */
  private switchGeneration = 0;
  private epochs = 0;
  private ended = false;
  private readonly flights = new Flights();
  private readonly aborts = new AbortController();
  private rosterTimer: number | null = null;
  private catchUpTimer: number | null = null;
  private listeners = new Set<() => void>();
  private cached: WorkspaceSnapshot | null = null;

  constructor(identity: Identity, deps: WorkspaceDeps) {
    this.identity = identity;
    this.deps = deps;
    this.updateRequired = !identity.versions.supported.includes(PROTOCOL_VERSION);
    this.readRooms();
    this.scheduleCatchUp();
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

  // ── What the views use ───────────────────────────────────────────────────────────────────────────────────────

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  snapshot = (): WorkspaceSnapshot => {
    if (this.cached === null) {
      const room = this.current === null ? undefined : this.data.get(this.current);
      this.cached = {
        identity: this.identity, live: this.liveState, lastHeartbeat: this.heartbeat, lastUpdate: this.lastUpdate, updateRequired: this.updateRequired,
        rooms: this.rooms, room: room === undefined ? null : this.view(room), othersDirect: this.switchOn,
      };
    }
    return this.cached;
  };

  /** The page shows `room` (opened at `target`, a sequence, or at its newest messages). */
  openRoom(room: string, target: number | null): void {
    if (this.ended) return;
    const known = this.data.get(room);
    this.current = room;
    this.live?.show(this.visible ? room : null);
    if (known === undefined || target !== null || known.access === "not-found") {
      this.reset(room);
      this.loadRoom(room, target);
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
    this.live?.show(null);
    this.clearRoster();
    this.changed();
  }

  loadOlder(room: string): void {
    const data = this.data.get(room);
    if (data === undefined || data.access !== "readable") return;
    const timeline = this.shown(data);
    if (timeline.startReached || timeline.olderLoading || timeline.loading) return;
    timeline.olderLoading = true;
    timeline.olderError = null;
    this.changed();
    this.flights.run(`older:${room}`, () => this.older(room));
  }

  retryRooms(): void { this.readRooms(); }
  /** Reads again what failed: the older page when that failed, otherwise forward from the cursor. */
  retryTimeline(room: string): void {
    const data = this.data.get(room);
    if (data === undefined) return;
    if (this.shown(data).olderError !== null) this.loadOlder(room);
    else this.syncTimeline(room);
  }
  retryRoster(room: string): void { this.readRoster(room); }
  dismissTarget(room: string): void {
    const data = this.data.get(room);
    if (data === undefined) return;
    const timeline = this.shown(data);
    if (timeline.target !== null) { timeline.target = null; this.changed(); }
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
   * The administrator's switch for direct messages between other accounts (U17 builds its control). On: the opened
   * room is read anew with it, in a timeline of its own. Off: that timeline is discarded at once in every room, no
   * answer of a request made while it was on is applied afterwards, and the ordinary history is read again.
   */
  setOthersDirect(on: boolean): void {
    if (on && !this.identity.admin) throw new Error("the switch for others' direct messages needs an administrator");
    if (on === this.switchOn || this.ended) return;
    if (on) {
      this.switchOn = true;
      this.switchGeneration++;
      for (const data of this.data.values()) data.privileged = freshTimeline(true);
      if (this.current !== null) this.loadRoom(this.current, null);
    } else this.revokeSwitch();
    this.changed();
  }

  /** Ends the workspace: no read applies afterwards, the socket closes, timers stop, nothing it read is kept. */
  dispose(): void {
    if (this.ended) return;
    this.ended = true;
    this.aborts.abort();
    this.live?.stop();
    this.clearRoster();
    if (this.catchUpTimer !== null) this.deps.clock.clearTimeout(this.catchUpTimer);
    this.data.clear();
    this.rooms = empty();
    this.switchOn = false;
    this.switchGeneration++;
    this.current = null;
    this.cached = null;
    this.listeners.clear();
  }

  // ── Internals ────────────────────────────────────────────────────────────────────────────────────────────────

  private changed(): void {
    if (this.ended) return;
    this.cached = null;
    for (const listener of [...this.listeners]) listener();
  }

  /** The timeline the page shows for a room: the one read with the switch while it is on, the ordinary one otherwise. */
  private shown(data: RoomData): TimelineData {
    if (!this.switchOn) return data.ordinary;
    if (data.privileged === null) data.privileged = freshTimeline(true);
    return data.privileged;
  }

  private view(data: RoomData): RoomView {
    const t = this.shown(data);
    const messages = [...t.messages.values()].sort((a, b) => a.seq - b.seq);
    const others = t.privileged ? new Set(messages.filter((message) => othersDirect(message, this.identity.userId)).map((message) => message.seq)) : new Set<number>();
    return {
      id: data.id, access: data.access, roster: data.roster,
      timeline: { messages, others, loading: t.loading, startReached: t.startReached, olderLoading: t.olderLoading, error: t.error, olderError: t.olderError, head: t.head, target: t.target },
    };
  }

  private reset(room: string): void {
    this.data.set(room, { id: room, epoch: ++this.epochs, access: "readable", ordinary: freshTimeline(false), privileged: this.switchOn ? freshTimeline(true) : null, roster: { ...empty(), loading: true } });
  }

  /** The switch is off: every timeline read with it goes, and the ordinary history of the opened room is read again. */
  private revokeSwitch(): void {
    this.switchOn = false;
    this.switchGeneration++;
    for (const data of this.data.values()) { data.privileged = null; data.ordinary = freshTimeline(false); }
    if (this.current !== null && this.data.get(this.current)?.access === "readable") this.loadRoom(this.current, null);
  }

  /** One request for this workspace: the account's actor, the workspace's abort signal, the outcomes that end it. */
  private async call<K extends RouteName>(name: K, request: RequestOf<K>): Promise<ResultOf<K>> {
    if (this.ended) throw new Aborted();
    const actor = name === "whoami" || name === "versions" ? null : this.identity.actor;
    try {
      const result = await this.deps.api.call(name, actor, request, this.aborts.signal);
      if (this.ended) throw new Aborted();
      this.lastUpdate = this.deps.clock.now();
      return result;
    } catch (error) {
      if (this.ended) throw new Aborted();
      if (error instanceof ApiFailure && error.code === FAILURE_CODE.unauthorized) this.end({ kind: "signed-out" });
      else if (error instanceof ApiFailure && error.is(FAILURE_CODE.conflict, FAILURE_REASON.actorMismatch)) this.identify();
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

  /** Who is signed in now: the same account goes on (its role read again), another one ends this workspace. */
  private identify(): void {
    this.flights.run("whoami", async () => {
      let identity: Identity;
      try { identity = await this.call("whoami", undefined); }
      catch (error) {
        if (error instanceof Aborted || this.refusedPage(error)) return;
        // A refusal that ends the workspace was handled by `call`; any other failure leaves the identity as it was read.
        if (error instanceof ApiFailure || error instanceof NetworkFailure) return;
        throw error;
      }
      if (identity.userId !== this.identity.userId) { this.end({ kind: "account-changed", identity }); return; }
      const demoted = this.identity.admin && !identity.admin;
      this.identity = identity;
      if (demoted && this.switchOn) this.revokeSwitch();
      this.changed();
    });
  }

  private failed(error: unknown): ReadError {
    if (error instanceof ApiFailure) return { network: false, message: error.message };
    if (error instanceof NetworkFailure) return { network: true, message: error.message };
    throw error;
  }

  private readRooms(): void {
    this.rooms = { ...this.rooms, loading: true };
    this.flights.run("rooms", async () => {
      try {
        const result = await this.call("rooms", undefined);
        this.rooms = { value: result.rooms, loading: false, error: null, readAt: this.deps.clock.now() };
        const listed = new Set(result.rooms.map((entry) => entry.room.id));
        for (const data of [...this.data.values()]) {
          // Loss of access (9.5): a room that left the list loses what was cached for it; an opened one is read again,
          // which tells whether it is still readable.
          if (data.access === "readable" && !listed.has(data.id)) {
            this.reset(data.id);
            if (data.id === this.current) this.loadRoom(data.id, null); else this.data.delete(data.id);
          }
        }
      } catch (error) {
        if (error instanceof Aborted || this.refusedPage(error)) return;
        this.rooms = { ...this.rooms, loading: false, error: this.failed(error) };
      }
      this.changed();
    });
    this.changed();
  }

  private readVersions(): void {
    this.flights.run("versions", async () => {
      try {
        const versions = await this.call("versions", undefined);
        this.updateRequired = !versions.supported.includes(PROTOCOL_VERSION);
        this.changed();
      } catch (error) { if (!(error instanceof Aborted || error instanceof ApiFailure || error instanceof NetworkFailure)) throw error; }
    });
  }

  /** The timeline `t` of `room` is still the one shown, in the room's data as it was: an answer for it may be applied. */
  private stillShown(room: string, data: RoomData, t: TimelineData): boolean {
    return !this.ended && this.data.get(room) === data && this.shown(data) === t;
  }

  /** A history read for the timeline `t` of `room`; `null` when its answer may not be applied any more. */
  private async history(room: string, data: RoomData, t: TimelineData, before: number | undefined, after: number | undefined, limit: number): Promise<HistoryResult | null> {
    const generation = this.switchGeneration;
    const applies = () => this.stillShown(room, data, t) && generation === this.switchGeneration;
    try {
      const result = await this.call("history", new HistoryRequest(room, before, after, limit, t.privileged));
      return applies() ? result : null;
    } catch (error) {
      if (error instanceof Aborted || !applies()) return null;
      if (error instanceof ApiFailure && error.code === FAILURE_CODE.notFound) { this.lose(room); return null; }
      if (error instanceof ApiFailure && error.code === FAILURE_CODE.forbidden && t.privileged) {
        // The switch is no longer granted (a demotion, the service's setting): everything read with it goes.
        this.revokeSwitch();
        this.identify();
        this.changed();
        return null;
      }
      if (this.refusedPage(error)) return null;
      throw error;
    }
  }

  /** The account may not read `room`: everything cached for it goes, its entry in the list as well, at once. */
  private lose(room: string): void {
    if (!this.data.has(room)) return;
    this.data.set(room, { id: room, epoch: ++this.epochs, access: "not-found", ordinary: freshTimeline(false), privileged: null, roster: empty() });
    if (this.rooms.value !== null) this.rooms = { ...this.rooms, value: this.rooms.value.filter((entry) => entry.room.id !== room) };
    this.changed();
  }

  private absorb(t: TimelineData, messages: readonly Message[]): void {
    for (const message of messages) t.messages.set(message.seq, message);
    const first = messages[0];
    if (first !== undefined && (t.oldest === null || first.seq < t.oldest)) t.oldest = first.seq;
  }

  private pageSize(): number { return Math.min(this.deps.timing.pageSize, this.identity.limits.historyLimit); }

  /** Opens the room's shown timeline at `target` (or its newest messages) when it has none yet, then reads forward. */
  private loadRoom(room: string, target: number | null): void {
    const data = this.data.get(room);
    if (data === undefined) return;
    const t = this.shown(data);
    t.loading = t.cursor === null;
    t.error = null;
    if (t.cursor === null) t.target = target === null ? null : { seq: target, found: false };
    this.syncTimeline(room);
    this.readRoster(room);
  }

  /** Reads forward from the cursor of an opened room; one without a timeline yet is loaded. */
  private readForward(room: string): void {
    const data = this.data.get(room);
    if (data === undefined || data.access !== "readable") return;
    this.syncTimeline(room);
  }

  /** The one read of a room's shown timeline at a time: the first page if it has none, then forward until caught up. */
  private syncTimeline(room: string): void {
    this.flights.run(`timeline:${room}`, async () => {
      const data = this.data.get(room);
      if (data === undefined || data.access !== "readable" || this.ended) return;
      const t = this.shown(data);
      try {
        if (t.cursor === null && !(await this.first(room, data, t))) return;
        await this.forward(room, data, t);
        t.error = null;
      } catch (error) {
        if (error instanceof Aborted) return;
        t.error = this.failed(error);
      } finally {
        t.loading = false;
        this.changed();
      }
    });
    this.changed();
  }

  /** The first page: the newest messages, or those up to the target. `false` when the answer was not applied. */
  private async first(room: string, data: RoomData, t: TimelineData): Promise<boolean> {
    const limit = this.pageSize();
    const target = t.target === null ? null : t.target.seq;
    t.loading = true;
    // A target at the largest sequence can only be in the newest page; `before` may not pass the bound.
    const before = target === null || target >= I32_MAX ? undefined : target + 1;
    const page = await this.history(room, data, t, before, undefined, limit);
    if (page === null) return false;
    if (target !== null && !page.messages.some((message) => message.seq === target)) {
      // "This message is no longer available": the room opens at its newest messages instead.
      t.target = { seq: target, found: false };
      const newest = before === undefined ? page : await this.history(room, data, t, undefined, undefined, limit);
      if (newest === null) return false;
      this.page(data, t, newest, limit, newest.next);
      return true;
    }
    if (target !== null) t.target = { seq: target, found: true };
    const last = page.messages.at(-1);
    this.page(data, t, page, limit, target === null || last === undefined || before === undefined ? page.next : last.seq);
    return true;
  }

  private page(data: RoomData, t: TimelineData, page: HistoryResult, limit: number, cursor: number): void {
    this.absorb(t, page.messages);
    t.head = page.head;
    t.cursor = cursor;
    t.startReached = page.messages.length < limit;
    if (t.oldest === null) t.oldest = page.head + 1;
    data.access = "readable";
  }

  /** Reads forward from the cursor until caught up (`next` equals `head`). */
  private async forward(room: string, data: RoomData, t: TimelineData): Promise<void> {
    for (;;) {
      const cursor = t.cursor;
      if (cursor === null) return;
      const page = await this.history(room, data, t, undefined, cursor, this.identity.limits.historyLimit);
      if (page === null) return;
      this.absorb(t, page.messages);
      t.head = page.head;
      t.cursor = Math.max(cursor, page.next);
      this.changed();
      if (page.next >= page.head) return;
    }
  }

  private async older(room: string): Promise<void> {
    const data = this.data.get(room);
    if (data === undefined) return;
    const t = this.shown(data);
    try {
      const oldest = t.oldest;
      if (oldest === null || oldest <= 1) { t.startReached = true; return; }
      const limit = this.pageSize();
      const page = await this.history(room, data, t, oldest, undefined, limit);
      if (page === null) return;
      this.absorb(t, page.messages);
      if (page.messages.length < limit) t.startReached = true;
      t.olderError = null;
    } catch (error) {
      if (error instanceof Aborted) return;
      t.olderError = this.failed(error);
    } finally {
      t.olderLoading = false;
      this.changed();
    }
  }

  private readRoster(room: string): void {
    const data = this.data.get(room);
    if (data === undefined || data.access !== "readable") return;
    data.roster = { ...data.roster, loading: true };
    this.flights.run(`roster:${room}`, async () => {
      const current = this.data.get(room);
      if (current === undefined || current.access !== "readable") return;
      const epoch = current.epoch;
      try {
        const result = await this.call("roster", new RosterRequest(room));
        const now = this.data.get(room);
        if (now === undefined || now.epoch !== epoch) return;
        now.roster = { value: { room: result.room, participants: result.participants }, loading: false, error: null, readAt: this.deps.clock.now() };
      } catch (error) {
        const now = this.data.get(room);
        if (error instanceof Aborted || now === undefined || now.epoch !== epoch) return;
        if (error instanceof ApiFailure && error.code === FAILURE_CODE.notFound) { this.lose(room); return; }
        if (this.refusedPage(error)) return;
        now.roster = { ...now.roster, loading: false, error: this.failed(error) };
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

  private roomsHint(): void {
    this.identify();
    this.readRooms();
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
    this.identify();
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
