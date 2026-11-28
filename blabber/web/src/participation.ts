/**
 * The person's part in rooms (design 5.1, 5.4, 9.6): drafts, the messages the person sends, join, leave and the read
 * mark, under the authority epoch of the workspace that owns it.
 *
 * One act of sending. When the person presses Send, the draft is frozen into a `FrozenSend`: its `requestId` (made then,
 * once), room, recipients, text and reply link. That object is the only source of every request of that act: the first
 * one and every Retry. Nothing re-renders, re-reads or re-derives its recipients; no second `requestId` is made for it,
 * so the server's replay rule (R15) makes it one message, also after an archive or a removal (section 5.5).
 *
 * Outcomes of a send: confirmed (the outlook line); refused by the server, which is definite (the message was not stored,
 * the contract's order looks the id up first), and the frozen message comes back to the composer when the composer is
 * empty, or stays in the timeline as refused with its text; uncertain (no answer, an answer that is not the contract's,
 * or `unavailable`, which the contract does not give `say`): "Not confirmed", whose Retry sends the same frozen request.
 *
 * The authority epoch. Every mutation belongs to the epoch it was started under (`MutationEpoch`): its abort signal goes
 * with the request and its answer is applied only while that epoch is current. `reduce` (a confirmed reduction of
 * authority inside the workspace) aborts every mutation under way and drops the messages that are sending or not
 * confirmed, which are never sent again under the new authority; drafts of the same account stay. `dispose` (the
 * credential ended or another account's identity) drops everything synchronously. Nothing here is written to browser
 * storage.
 */
import type { Limits } from "@ponygirls/blabber-api/blabber/api/Limits.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { Aborted, ApiFailure, FAILURE_CODE, FAILURE_REASON, InvalidResponse, NetworkFailure } from "./api.ts";
import type { RequestOf, ResultOf } from "./wire.ts";
import { bodyBytes, ownerOf, personHandle } from "./words.ts";

/** The routes of the person's mutations. */
export type MutationRoute = "join" | "leave" | "say" | "readMark";

/** The syntax of a room id (R28), checked before a join is sent. */
export const ROOM_ID = /^[a-z0-9][a-z0-9._-]{0,62}$/;
const CONTROL = /\p{Cc}/u;
const REQUEST_ID_BYTES = 16;

/** About and topic (R28): at most `max` code points, no control characters. */
export function plainText(text: string, max: number): boolean { return [...text].length <= max && !CONTROL.test(text); }

/** A request id of the page: 128 random bits as hex (the contract allows 1 to 128 printable ASCII characters). */
export function mintRequestId(): string {
  return [...crypto.getRandomValues(new Uint8Array(REQUEST_ID_BYTES))].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}

/** The message a draft replies to. `parties`: for a direct target, the accounts that took part (R14), sender first. */
export interface ReplyLink { readonly seq: number; readonly sender: string; readonly firstLine: string; readonly parties: readonly string[] | null }

/** What the composer says about its recipients: who of a direct message's participants had left when the reply was
 * started (`nobody`: none was left to preset), or that the reply link was removed. */
export type DraftNote =
  | { readonly kind: "left"; readonly left: readonly string[]; readonly nobody: boolean; readonly parties: readonly string[] }
  | { readonly kind: "unlinked"; readonly seq: number }
  /** Messages sending or not confirmed were dropped by a reduction of authority (never sent again). */
  | { readonly kind: "dropped" };

export interface Draft { readonly text: string; readonly to: readonly string[]; readonly reply: ReplyLink | null; readonly note: DraftNote | null }
export const EMPTY_DRAFT: Draft = Object.freeze({ text: "", to: Object.freeze([]) as readonly string[], reply: null, note: null });

/** One act of sending, as the person pressed Send. */
export interface FrozenSend {
  readonly requestId: string;
  readonly room: string;
  readonly to: readonly string[];
  readonly body: string;
  readonly reply: ReplyLink | null;
}

/** A refusal, told apart by `Failure.code` first and `Failure.reason` where the contract defines one (R27); anything
 * else, a reason the page does not know included, is its code's generic refusal: the server's message. */
export type Refusal =
  | { readonly kind: "rate-limited"; readonly retryAt: number }
  | { readonly kind: "too-large" }
  | { readonly kind: "duplicate-body" }
  | { readonly kind: "recipient-not-active"; readonly message: string }
  | { readonly kind: "reply-audience"; readonly message: string }
  | { readonly kind: "room-archived"; readonly message: string }
  | { readonly kind: "room-full"; readonly message: string }
  | { readonly kind: "generic"; readonly code: string; readonly message: string };

export function classify(error: ApiFailure, now: number): Refusal {
  switch (error.code) {
    case FAILURE_CODE.rateLimited:
      return error.retryAfterMs === null ? { kind: "generic", code: error.code, message: error.message } : { kind: "rate-limited", retryAt: now + error.retryAfterMs };
    case FAILURE_CODE.tooLarge: return { kind: "too-large" };
    case FAILURE_CODE.conflict:
      if (error.reason === FAILURE_REASON.duplicateBody) return { kind: "duplicate-body" };
      if (error.reason === FAILURE_REASON.roomArchived) return { kind: "room-archived", message: error.message };
      if (error.reason === FAILURE_REASON.roomFull) return { kind: "room-full", message: error.message };
      break;
    case FAILURE_CODE.invalid:
      if (error.reason === FAILURE_REASON.recipientNotActive) return { kind: "recipient-not-active", message: error.message };
      if (error.reason === FAILURE_REASON.replyAudience) return { kind: "reply-audience", message: error.message };
      break;
  }
  return { kind: "generic", code: error.code, message: error.message };
}

/** Why an uncertain send is not confirmed: no answer, or an answer that did not tell (not the contract's, `unavailable`). */
export type Uncertainty = "no-answer" | "unclear-answer";

export type OutgoingState =
  | { readonly kind: "sending" }
  | { readonly kind: "uncertain"; readonly why: Uncertainty }
  | { readonly kind: "sent"; readonly result: PostResult }
  | { readonly kind: "refused"; readonly refusal: Refusal };

export interface Outgoing { readonly send: FrozenSend; readonly state: OutgoingState; readonly epoch: number }

/** The person's part in one room. `refusal`: the refusal of the last send that came back to the composer, with the
 * body it was about (its words name sizes and recipients). */
export interface RoomParticipation {
  readonly draft: Draft;
  readonly outgoing: readonly Outgoing[];
  readonly refusal: { readonly refusal: Refusal; readonly send: FrozenSend } | null;
}
export const EMPTY_ROOM: RoomParticipation = Object.freeze({ draft: EMPTY_DRAFT, outgoing: Object.freeze([]) as readonly Outgoing[], refusal: null });

export interface ParticipationSnapshot {
  /** Changes at every new mutation epoch: dialogs and forms of mutations belong to one. */
  readonly epoch: number;
  readonly rooms: ReadonlyMap<string, RoomParticipation>;
}

/** The outcome of a join or a leave, for the dialog or form that asked: `aborted` when its epoch ended first (nothing of
 * its answer applies); `failed`: no answer, or one that is not the contract's. */
export type MutationOutcome =
  | { readonly kind: "done" }
  | { readonly kind: "refused"; readonly refusal: Refusal }
  | { readonly kind: "failed"; readonly invalid: boolean }
  | { readonly kind: "aborted" };

/** Why Send cannot send this draft now, or `null`. */
export type Unsendable =
  | { readonly kind: "empty" }
  | { readonly kind: "too-large"; readonly bytes: number }
  | { readonly kind: "too-many"; readonly count: number }
  | { readonly kind: "choose-recipient" }
  | { readonly kind: "paced"; readonly until: number };

export function unsendable(draft: Draft, limits: Limits, pacedUntil: number | null, now: number): Unsendable | null {
  if (pacedUntil !== null && now < pacedUntil) return { kind: "paced", until: pacedUntil };
  const bytes = bodyBytes(draft.text);
  if (bytes > limits.bodyBytes) return { kind: "too-large", bytes };
  if (draft.to.length > limits.recipients) return { kind: "too-many", count: draft.to.length };
  if (draft.reply !== null && draft.reply.parties !== null && draft.to.length === 0) return { kind: "choose-recipient" };
  if (draft.text.trim() === "") return { kind: "empty" };
  return null;
}

/** Whether `handle` may be a recipient of a reply limited to `parties` (R14); always without a limit. */
export function allowedRecipient(handle: string, reply: ReplyLink | null): boolean {
  return reply === null || reply.parties === null || reply.parties.includes(ownerOf(handle));
}

/**
 * The draft of a reply to `message` (5.4, choice 8): a room message, to the room; a direct message, to everybody who
 * took part, without the person, those not active (`active`; `null` when the roster is not known) taken out and named.
 */
export function replyDraft(message: Message, account: string, active: ReadonlySet<string> | null, text: string): Draft {
  const sender = message.sender ?? message.actor;
  const firstLine = message.body.split("\n")[0] ?? "";
  if (message.to.length === 0) return { text, to: [], reply: { seq: message.seq, sender, firstLine, parties: null }, note: null };
  const takers = [...new Set([sender, ...message.to])].filter((handle) => handle !== personHandle(account));
  const parties = [...new Set([sender, ...message.to].map(ownerOf))];
  const to = active === null ? takers : takers.filter((handle) => active.has(handle));
  const left = takers.filter((handle) => !to.includes(handle));
  return { text, to, reply: { seq: message.seq, sender, firstLine, parties }, note: left.length === 0 ? null : { kind: "left", left, nobody: to.length === 0, parties } };
}

export interface ParticipationDeps {
  /** One mutation with `signal`: the account's actor, the server's pacing, the outcomes that end the workspace (after
   * which it is `Aborted`); an answer that comes after `signal` was aborted is `Aborted` too. */
  mutate<K extends MutationRoute>(name: K, request: RequestOf<K>, signal: AbortSignal): Promise<ResultOf<K>>;
  /** The server's `Retry-After` deadline of `name`, or `null`. */
  pacedUntil(name: MutationRoute): number | null;
  now(): number;
  limits(): Limits;
  account(): string;
  changed(): void;
  /** A message of `room` was stored, the person joined or left it, the read mark moved: what changed is read again. */
  sent(room: string): void;
  joined(room: string): void;
  left(room: string): void;
  marked(room: string): void;
}

class MutationEpoch {
  readonly aborts = new AbortController();
  readonly serial: number;
  constructor(serial: number) { this.serial = serial; }
}

/** The read mark of a room as this page knows it: the highest mark it sent and had confirmed, the highest it wants. */
interface Mark { confirmed: number; wanted: number; running: boolean }

export class Participation {
  private readonly deps: ParticipationDeps;
  private epoch = new MutationEpoch(1);
  private rooms = new Map<string, RoomParticipation>();
  private readonly marks = new Map<string, Mark>();
  private cached: ParticipationSnapshot | null = null;
  private ended = false;

  constructor(deps: ParticipationDeps) { this.deps = deps; }

  snapshot(): ParticipationSnapshot {
    if (this.cached === null) this.cached = { epoch: this.epoch.serial, rooms: new Map(this.rooms) };
    return this.cached;
  }

  room(room: string): RoomParticipation { return this.rooms.get(room) ?? EMPTY_ROOM; }

  /** Whether a message is sending or not confirmed in any room (closing the tab asks). */
  unconfirmed(): boolean {
    return [...this.rooms.values()].some((room) => room.outgoing.some((entry) => entry.state.kind === "sending" || entry.state.kind === "uncertain"));
  }

  // ── The draft ──────────────────────────────────────────────────────────────────────────────────────────────

  setText(room: string, text: string): void { this.edit(room, (draft) => ({ ...draft, text, note: draft.note?.kind === "dropped" ? null : draft.note })); }

  addRecipient(room: string, handle: string): void {
    this.edit(room, (draft) => {
      if (draft.to.includes(handle) || handle === personHandle(this.deps.account()) || !allowedRecipient(handle, draft.reply)) return draft;
      if (draft.to.length >= this.deps.limits().recipients) return draft;
      return { ...draft, to: [...draft.to, handle] };
    });
  }

  removeRecipient(room: string, handle: string): void { this.edit(room, (draft) => ({ ...draft, to: draft.to.filter((entry) => entry !== handle) })); }

  /** Starts a reply to `message` (its draft text is kept). */
  reply(room: string, message: Message, active: ReadonlySet<string> | null): void {
    this.edit(room, (draft) => replyDraft(message, this.deps.account(), active, draft.text));
  }

  /** "Send without the reply link": the reference goes, the recipients stay and are free again (R14). */
  unlink(room: string): void {
    this.edit(room, (draft) => draft.reply === null ? draft : { ...draft, reply: null, note: { kind: "unlinked", seq: draft.reply.seq } });
  }

  /** Escape or the reply bar's close: the reference goes, nothing else. */
  cancelReply(room: string): void { this.edit(room, (draft) => draft.reply === null ? draft : { ...draft, reply: null, note: null }); }

  private edit(room: string, change: (draft: Draft) => Draft): void {
    if (this.ended) return;
    const current = this.room(room);
    const draft = change(current.draft);
    if (draft === current.draft) return;
    this.put(room, { ...current, draft, refusal: null });
  }

  // ── Sending ────────────────────────────────────────────────────────────────────────────────────────────────

  /** Freezes the draft of `room` into one act of sending and sends it; `false` when the draft cannot be sent now. */
  send(room: string): boolean {
    if (this.ended) return false;
    const current = this.room(room);
    const draft = current.draft;
    if (unsendable(draft, this.deps.limits(), this.deps.pacedUntil("say"), this.deps.now()) !== null) return false;
    const send: FrozenSend = Object.freeze({ requestId: mintRequestId(), room, to: Object.freeze([...draft.to]), body: draft.text, reply: draft.reply });
    const entry: Outgoing = { send, state: { kind: "sending" }, epoch: this.epoch.serial };
    this.put(room, { draft: { text: "", to: draft.to, reply: null, note: null }, outgoing: [...current.outgoing, entry], refusal: null });
    this.dispatch(send);
    return true;
  }

  /** Retry of a message that is not confirmed: the same frozen request again. Nothing while the server's `Retry-After`
   * runs (the view shows the wait); never a message of another epoch (those are gone). */
  retry(room: string, requestId: string): void {
    if (this.ended) return;
    const entry = this.room(room).outgoing.find((candidate) => candidate.send.requestId === requestId);
    if (entry === undefined || entry.state.kind !== "uncertain" || entry.epoch !== this.epoch.serial) return;
    const paced = this.deps.pacedUntil("say");
    if (paced !== null && this.deps.now() < paced) return;
    this.settle(entry.send, { kind: "sending" });
    this.dispatch(entry.send);
  }

  /** A refused message that stayed in the timeline is put away. */
  dismiss(room: string, requestId: string): void {
    const current = this.room(room);
    if (!current.outgoing.some((entry) => entry.send.requestId === requestId && entry.state.kind === "refused")) return;
    this.put(room, { ...current, outgoing: current.outgoing.filter((entry) => entry.send.requestId !== requestId) });
  }

  private dispatch(send: FrozenSend): void {
    const epoch = this.epoch;
    const request = new SayRequest(send.room, [...send.to], send.body, send.reply === null ? undefined : send.reply.seq, send.requestId);
    void this.deps.mutate("say", request, epoch.aborts.signal).then(
      (result) => { if (this.holds(epoch)) { this.settle(send, { kind: "sent", result }); this.deps.sent(send.room); } },
      (error: unknown) => { if (this.holds(epoch)) this.failedSend(send, error); },
    );
  }

  private failedSend(send: FrozenSend, error: unknown): void {
    if (error instanceof Aborted) return;
    if (error instanceof ApiFailure && error.code !== FAILURE_CODE.unavailable) {
      const refusal = classify(error, this.deps.now());
      const current = this.room(send.room);
      if (current.draft.text === "") {
        // Back to the composer as it was sent; the person changes it and sends it as a new message.
        this.put(send.room, {
          draft: { text: send.body, to: send.to, reply: send.reply, note: null },
          outgoing: current.outgoing.filter((entry) => entry.send !== send),
          refusal: { refusal, send },
        });
      } else this.settle(send, { kind: "refused", refusal });
      // What the refusal is about (an archive, a recipient that left) shows on the next read.
      this.deps.sent(send.room);
      return;
    }
    if (error instanceof ApiFailure || error instanceof NetworkFailure) {
      this.settle(send, { kind: "uncertain", why: error instanceof ApiFailure || error instanceof InvalidResponse ? "unclear-answer" : "no-answer" });
      return;
    }
    throw error;
  }

  private settle(send: FrozenSend, state: OutgoingState): void {
    const current = this.room(send.room);
    this.put(send.room, { ...current, outgoing: current.outgoing.map((entry) => entry.send === send ? { ...entry, state } : entry) });
  }

  // ── Join and leave ─────────────────────────────────────────────────────────────────────────────────────────

  join(room: string, about: string, topic: string | null): Promise<MutationOutcome> {
    return this.once("join", new JoinRequest(room, about, topic ?? undefined), () => this.deps.joined(room));
  }

  leave(room: string): Promise<MutationOutcome> {
    return this.once("leave", new LeaveRequest(room), () => { this.marks.delete(room); this.deps.left(room); });
  }

  private async once<K extends "join" | "leave">(name: K, request: RequestOf<K>, done: () => void): Promise<MutationOutcome> {
    if (this.ended) return { kind: "aborted" };
    const epoch = this.epoch;
    try {
      await this.deps.mutate(name, request, epoch.aborts.signal);
      if (!this.holds(epoch)) return { kind: "aborted" };
      done();
      return { kind: "done" };
    } catch (error) {
      if (error instanceof Aborted || !this.holds(epoch)) return { kind: "aborted" };
      if (error instanceof ApiFailure) return { kind: "refused", refusal: classify(error, this.deps.now()) };
      if (error instanceof NetworkFailure) return { kind: "failed", invalid: error instanceof InvalidResponse };
      throw error;
    }
  }

  // ── The read mark ──────────────────────────────────────────────────────────────────────────────────────────

  /** A message up to `seq` was displayed at the bottom of a visible tab of a joined room whose mark is `known` (the
   * room list's): the mark moves forward to it, one request of the room at a time. */
  displayed(room: string, seq: number, known: number): void {
    if (this.ended) return;
    const mark = this.marks.get(room) ?? { confirmed: known, wanted: known, running: false };
    mark.confirmed = Math.max(mark.confirmed, known);
    if (seq <= Math.max(mark.confirmed, mark.wanted)) { this.marks.set(room, mark); return; }
    mark.wanted = seq;
    this.marks.set(room, mark);
    if (!mark.running) void this.mark(room, mark);
  }

  private async mark(room: string, mark: Mark): Promise<void> {
    const epoch = this.epoch;
    mark.running = true;
    try {
      while (this.holds(epoch) && this.marks.get(room) === mark && mark.wanted > mark.confirmed) {
        const paced = this.deps.pacedUntil("readMark");
        if (paced !== null && this.deps.now() < paced) return;
        const wanted = mark.wanted;
        const result = await this.deps.mutate("readMark", new MarkReadRequest(room, wanted), epoch.aborts.signal);
        if (!this.holds(epoch) || this.marks.get(room) !== mark) return;
        mark.confirmed = Math.max(mark.confirmed, result.readSeq, wanted);
        this.deps.marked(room);
      }
    } catch (error) {
      if (!(error instanceof Aborted || error instanceof ApiFailure || error instanceof NetworkFailure)) throw error;
      // Not moved: a later display asks again (a refusal: the person is no longer active there, the list says so).
      if (this.holds(epoch) && this.marks.get(room) === mark) { mark.wanted = mark.confirmed; if (error instanceof ApiFailure) this.deps.marked(room); }
    } finally { mark.running = false; }
  }

  // ── The epoch ──────────────────────────────────────────────────────────────────────────────────────────────

  /**
   * A confirmed reduction of authority inside the workspace: every mutation under way is aborted and its answer never
   * applies; messages sending or not confirmed are dropped, never sent again under the new authority (the composer says
   * so); confirmed outlooks and drafts stay. Announces nothing: the workspace does, after its own reduction.
   */
  reduce(): void {
    if (this.ended) return;
    this.epoch.aborts.abort();
    this.epoch = new MutationEpoch(this.epoch.serial + 1);
    this.marks.clear();
    for (const [room, current] of [...this.rooms.entries()]) {
      const kept = current.outgoing.filter((entry) => entry.state.kind === "sent");
      if (kept.length === current.outgoing.length) continue;
      this.rooms.set(room, { ...current, outgoing: kept, draft: { ...current.draft, note: { kind: "dropped" } } });
    }
    // The workspace announces the change once its own reduction is complete (nothing in between may render).
    this.cached = null;
  }

  /** The workspace ended: everything is dropped at once and every mutation under way aborted. */
  dispose(): void {
    if (this.ended) return;
    this.ended = true;
    this.epoch.aborts.abort();
    this.rooms = new Map();
    this.marks.clear();
    this.cached = null;
  }

  private holds(epoch: MutationEpoch): boolean { return !this.ended && epoch === this.epoch; }

  private put(room: string, next: RoomParticipation): void {
    this.rooms.set(room, next);
    this.cached = null;
    this.deps.changed();
  }
}
