/**
 * The person's part in rooms (design 5.1, 5.4, 9.6; rulings R54, P1 to P8): drafts, the messages the person sends, join,
 * leave and the read mark.
 *
 * Two authorities (P1). The person's acts belong to the actor (the account and its credential): they end, synchronously
 * and for good, only when the workspace ends (`dispose`: another account, sign-out, a credential that ended,
 * `actor-mismatch`), and with their room when the room leaves the page (`forget`). A change of the read authority (a
 * `rooms` frame, a demotion, the switch, the loss of another room) ends none of them. What an answer writes into the
 * page's data is the workspace's to judge under the read authority (`ParticipationDeps.sent` and the like only ask it to
 * read again); here an answer only settles its act.
 *
 * One act of sending. When the person presses Send, the draft is frozen into a `FrozenSend`: its `requestId` (made then,
 * once), room, recipients, text and reply link. That object is the only source of every request of that act: the first
 * attempt and every Retry. Nothing re-renders, re-reads or re-derives its recipients; no second `requestId` is made for
 * it, so the server's replay rule (R15) makes it one message, also after an archive or a removal (section 5.5).
 *
 * Settling a frozen send (P3, R54). Each attempt has a deadline on the controlled clock, after which the act is "Not
 * confirmed" with the same frozen request. A success of any attempt settles it as stored. A refusal settles it as not
 * stored only when it answers the latest attempt and, when an earlier attempt is uncertain, only when the server judges
 * it after looking the `requestId` up (R54): a refusal with a reason the contract defines for `say`. Any other refusal
 * then leaves the act "Not confirmed" with its frozen request. `unavailable` is uncertain. An act that ever had an
 * uncertain attempt is never put back into the composer automatically (P3 as amended): such a refusal shows its card as
 * "Not sent" with the reason, Retry still sends the same request (a replay if an earlier attempt was stored after all),
 * a late success of any attempt settles it as sent, and taking the text back is the person's explicit action. Only a
 * refusal of the first attempt is definite; it puts the message back into the composer only if the composer's revision
 * is the one that send left (U16-03); otherwise the card stays as "Not sent".
 *
 * A draft is to the room or direct (P2); a direct draft without a recipient is not sent until the person picks one or
 * chooses the room. Nothing here is written to browser storage.
 */
import type { Limits } from "@ponygirls/blabber-api/blabber/api/Limits.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { Aborted, ApiFailure, FAILURE_CODE, FAILURE_REASON, InvalidResponse, NetworkFailure } from "./api.ts";
import type { RequestOf, ResultOf } from "./wire.ts";
import type { Clock } from "./workspace.ts";
import { bodyBytes, ownerOf, personHandle } from "./words.ts";

/** The routes of the person's mutations; `detach` and `archive` are moderation (U17). */
export type MutationRoute = "join" | "leave" | "say" | "readMark" | "detach" | "archive";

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
  | { readonly kind: "unlinked"; readonly seq: number };

/** `direct`: the draft is a direct message (P2), also while it has no recipient; to the room only when the person chose
 * the room (the default, a reply to a room message, "Choose the room"). `revision`: changes at every edit and every send
 * that clears it (U16-03). */
export interface Draft { readonly text: string; readonly direct: boolean; readonly to: readonly string[]; readonly reply: ReplyLink | null; readonly note: DraftNote | null; readonly revision: number }
export const EMPTY_DRAFT: Draft = Object.freeze({ text: "", direct: false, to: Object.freeze([]) as readonly string[], reply: null, note: null, revision: 0 });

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
  | { readonly kind: "sequence-exhausted"; readonly message: string }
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
      if (error.reason === FAILURE_REASON.sequenceExhausted) return { kind: "sequence-exhausted", message: error.message };
      break;
    case FAILURE_CODE.invalid:
      if (error.reason === FAILURE_REASON.recipientNotActive) return { kind: "recipient-not-active", message: error.message };
      if (error.reason === FAILURE_REASON.replyAudience) return { kind: "reply-audience", message: error.message };
      break;
  }
  return { kind: "generic", code: error.code, message: error.message };
}

/** R54: the refusals of `say` the server judges after it looked the `requestId` up: those with a reason the contract
 * defines for `say`. They establish that the request was not stored, whatever an earlier attempt did. */
function establishesFate(refusal: Refusal): boolean {
  switch (refusal.kind) {
    case "duplicate-body": case "room-archived": case "sequence-exhausted": case "recipient-not-active": case "reply-audience": return true;
    case "rate-limited": case "too-large": case "room-full": case "generic": return false;
  }
}

/** Why an act is not confirmed: no answer (or none within the attempt's deadline), an answer that did not tell (not the
 * contract's, `unavailable`), or a refusal of a retry that does not establish the first attempt's fate (R54). */
export type Uncertainty = "no-answer" | "unclear-answer" | "refused-retry";

export type OutgoingState =
  | { readonly kind: "sending" }
  | { readonly kind: "uncertain"; readonly why: Uncertainty; readonly refusal: Refusal | null }
  | { readonly kind: "sent"; readonly result: PostResult }
  /** `retryable`: the act had an uncertain attempt; an earlier attempt may still be stored, so Retry stays (P3). */
  | { readonly kind: "refused"; readonly refusal: Refusal; readonly retryable: boolean };

/** `attempts`: how many attempts were sent; `uncertain`: an attempt of it was ever uncertain; `revision`: the composer's
 * revision that this send left (U16-03). */
export interface Outgoing { readonly send: FrozenSend; readonly state: OutgoingState; readonly attempts: number; readonly uncertain: boolean; readonly revision: number }

/** The person's part in one room. `refusal`: the refusal of the last send that came back to the composer, with the
 * body it was about (its words name sizes and recipients). */
export interface RoomParticipation {
  readonly draft: Draft;
  readonly outgoing: readonly Outgoing[];
  readonly refusal: { readonly refusal: Refusal; readonly send: FrozenSend } | null;
}
export const EMPTY_ROOM: RoomParticipation = Object.freeze({ draft: EMPTY_DRAFT, outgoing: Object.freeze([]) as readonly Outgoing[], refusal: null });

/** `losses`: per room, how often it left the page; a Join dialog of a room ends when its count changes (U16-07). */
export interface ParticipationSnapshot { readonly rooms: ReadonlyMap<string, RoomParticipation>; readonly losses: ReadonlyMap<string, number> }

/** The outcome of a join or a leave, for the dialog or form that asked: `aborted` when its actor or its room ended first
 * (nothing of its answer applies); `failed`: no answer, or one that is not the contract's. */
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
  if (draft.direct && draft.to.length === 0) return { kind: "choose-recipient" };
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
export function replyDraft(message: Message, account: string, active: ReadonlySet<string> | null, text: string, revision: number): Draft {
  const sender = message.sender ?? message.actor;
  const firstLine = message.body.split("\n")[0] ?? "";
  if (message.to.length === 0) return { text, direct: false, to: [], reply: { seq: message.seq, sender, firstLine, parties: null }, note: null, revision };
  const takers = [...new Set([sender, ...message.to])].filter((handle) => handle !== personHandle(account));
  const parties = [...new Set([sender, ...message.to].map(ownerOf))];
  const to = active === null ? takers : takers.filter((handle) => active.has(handle));
  const left = takers.filter((handle) => !to.includes(handle));
  return { text, direct: true, to, reply: { seq: message.seq, sender, firstLine, parties }, note: left.length === 0 ? null : { kind: "left", left, nobody: to.length === 0, parties }, revision };
}

export interface ParticipationDeps {
  /** One mutation with `signal`: the account's actor, the server's pacing, the outcomes that end the workspace (after
   * which it is `Aborted`); an answer that comes after `signal` was aborted is `Aborted` too. */
  mutate<K extends MutationRoute>(name: K, request: RequestOf<K>, signal: AbortSignal): Promise<ResultOf<K>>;
  /** The server's `Retry-After` deadline of `name`, or `null`. */
  pacedUntil(name: MutationRoute): number | null;
  clock: Clock;
  /** The deadline of one attempt of a send (P3). */
  attemptMs: number;
  limits(): Limits;
  account(): string;
  changed(): void;
  /** Whether the read mark of `room` may move now (a visible tab shows the room, the person is joined and did not leave). */
  mayMark(room: string): boolean;
  /** A message of `room` was stored or refused, the person joined or left it, the read mark moved: the workspace reads
   * what changed under the read authority it has now. */
  sent(room: string): void;
  joined(room: string): void;
  left(room: string): void;
  marked(room: string): void;
  /** A participant of `room` was removed, or the room archived or reopened (moderation, U17). */
  moderated(room: string): void;
  /** An act was refused with `forbidden` (P8): the identity and the rooms are read again. */
  forbidden(): void;
}

/** The read mark of a room as this page knows it: the highest mark confirmed or refused (a refused one is not asked
 * again on a new display, U16-07), the highest wanted, a request under way. */
interface Mark { confirmed: number; wanted: number; running: boolean }

export class Participation {
  private readonly deps: ParticipationDeps;
  /** The actor's acts: aborted together when the workspace ends. */
  private readonly actor = new AbortController();
  /** Per room: its acts, aborted together when the room leaves the page. */
  private readonly roomAborts = new Map<string, AbortController>();
  private rooms = new Map<string, RoomParticipation>();
  private readonly marks = new Map<string, Mark>();
  private readonly deadlines = new Map<string, number>();
  /** P5: the timer that resumes the read marks due during the route's pause, at its deadline. */
  private resume: number | null = null;
  private cached: ParticipationSnapshot | null = null;
  private ended = false;

  constructor(deps: ParticipationDeps) { this.deps = deps; }

  snapshot(): ParticipationSnapshot {
    if (this.cached === null) this.cached = { rooms: new Map(this.rooms), losses: new Map(this.losses) };
    return this.cached;
  }

  room(room: string): RoomParticipation { return this.rooms.get(room) ?? EMPTY_ROOM; }

  /** Whether a message is sending or not confirmed in any room (closing the tab asks). */
  unconfirmed(): boolean {
    return [...this.rooms.values()].some((room) => room.outgoing.some((entry) => entry.state.kind === "sending" || entry.state.kind === "uncertain"));
  }

  // ── The draft ──────────────────────────────────────────────────────────────────────────────────────────────

  setText(room: string, text: string): void { this.edit(room, (draft) => ({ ...draft, text })); }

  addRecipient(room: string, handle: string): void {
    this.edit(room, (draft) => {
      if (draft.to.includes(handle) || handle === personHandle(this.deps.account()) || !allowedRecipient(handle, draft.reply)) return draft;
      if (draft.to.length >= this.deps.limits().recipients) return draft;
      return { ...draft, direct: true, to: [...draft.to, handle] };
    });
  }

  /** A direct draft stays direct when its last recipient goes (P2). */
  removeRecipient(room: string, handle: string): void { this.edit(room, (draft) => draft.to.includes(handle) ? { ...draft, to: draft.to.filter((entry) => entry !== handle) } : draft); }

  /** The person chooses the room explicitly for a direct draft without recipients (not for a reply limited by R14). */
  chooseRoom(room: string): void {
    this.edit(room, (draft) => !draft.direct || draft.to.length > 0 || (draft.reply !== null && draft.reply.parties !== null) ? draft : { ...draft, direct: false });
  }

  /** Starts a reply to `message` (its draft text is kept). */
  reply(room: string, message: Message, active: ReadonlySet<string> | null): void {
    this.edit(room, (draft) => replyDraft(message, this.deps.account(), active, draft.text, draft.revision));
  }

  /** "Send without the reply link": the reference goes, the recipients stay and are free again (R14). */
  unlink(room: string): void {
    this.edit(room, (draft) => draft.reply === null ? draft : { ...draft, reply: null, note: { kind: "unlinked", seq: draft.reply.seq } });
  }

  /** Escape or the reply bar's close: the reference goes, nothing else (a direct reply stays direct, P2). */
  cancelReply(room: string): void { this.edit(room, (draft) => draft.reply === null ? draft : { ...draft, reply: null, note: null }); }

  private edit(room: string, change: (draft: Draft) => Draft): void {
    if (this.ended) return;
    const current = this.room(room);
    const draft = change(current.draft);
    if (draft === current.draft) return;
    this.put(room, { ...current, draft: { ...draft, revision: this.nextRevision() }, refusal: null });
  }

  // ── Sending ────────────────────────────────────────────────────────────────────────────────────────────────

  /** Freezes the draft of `room` into one act of sending and sends it; `false` when the draft cannot be sent now. */
  send(room: string): boolean {
    if (this.ended) return false;
    const current = this.room(room);
    const draft = current.draft;
    if (unsendable(draft, this.deps.limits(), this.deps.pacedUntil("say"), this.deps.clock.now()) !== null) return false;
    const send: FrozenSend = Object.freeze({ requestId: mintRequestId(), room, to: Object.freeze([...draft.to]), body: draft.text, reply: draft.reply });
    const cleared: Draft = { text: "", direct: draft.direct, to: draft.to, reply: null, note: null, revision: this.nextRevision() };
    this.put(room, { draft: cleared, outgoing: [...current.outgoing, { send, state: { kind: "sending" }, attempts: 1, uncertain: false, revision: cleared.revision }], refusal: null });
    this.dispatch(send, 1);
    return true;
  }

  /** Retry of a message that is not confirmed, or "Not sent" after an uncertain attempt: the same frozen request again.
   * Nothing while the server's `Retry-After` runs (the view shows the wait). */
  retry(room: string, requestId: string): void {
    if (this.ended) return;
    const entry = this.find(room, requestId);
    if (entry === undefined || !(entry.state.kind === "uncertain" || (entry.state.kind === "refused" && entry.state.retryable))) return;
    const paced = this.deps.pacedUntil("say");
    if (paced !== null && this.deps.clock.now() < paced) return;
    const attempt = entry.attempts + 1;
    this.update(entry.send, (current) => ({ ...current, state: { kind: "sending" }, attempts: attempt }));
    this.dispatch(entry.send, attempt);
  }

  /** The person takes the text of a card back into the composer (an explicit action; a new act when sent): only into an
   * empty composer; the card stays until it settles or is dismissed. */
  takeBack(room: string, requestId: string): void {
    if (this.ended) return;
    const entry = this.find(room, requestId);
    const current = this.room(room);
    if (entry === undefined || entry.state.kind === "sent" || current.draft.text !== "") return;
    const send = entry.send;
    this.put(room, { ...current, draft: { text: send.body, direct: send.to.length > 0 || current.draft.direct, to: send.to, reply: send.reply, note: null, revision: this.nextRevision() }, refusal: null });
  }

  /** A refused message that stayed in the timeline is put away. */
  dismiss(room: string, requestId: string): void {
    const current = this.room(room);
    if (!current.outgoing.some((entry) => entry.send.requestId === requestId && entry.state.kind === "refused")) return;
    this.put(room, { ...current, outgoing: current.outgoing.filter((entry) => entry.send.requestId !== requestId) });
  }

  private find(room: string, requestId: string): Outgoing | undefined { return this.room(room).outgoing.find((entry) => entry.send.requestId === requestId); }
  private entryOf(send: FrozenSend): Outgoing | undefined { return this.room(send.room).outgoing.find((entry) => entry.send === send); }

  private dispatch(send: FrozenSend, attempt: number): void {
    const signal = this.signal(send.room);
    const request = new SayRequest(send.room, [...send.to], send.body, send.reply === null ? undefined : send.reply.seq, send.requestId);
    const key = `${send.requestId}:${attempt}`;
    this.deadlines.set(key, this.deps.clock.setTimeout(() => {
      this.deadlines.delete(key);
      const entry = this.entryOf(send);
      if (entry !== undefined && entry.state.kind === "sending" && entry.attempts === attempt) this.uncertain(send, { kind: "uncertain", why: "no-answer", refusal: null });
    }, this.deps.attemptMs));
    const done = () => { const timer = this.deadlines.get(key); if (timer !== undefined) this.deps.clock.clearTimeout(timer); this.deadlines.delete(key); };
    void this.deps.mutate("say", request, signal).then(
      (result) => { done(); if (this.current(signal, send)) this.succeeded(send, result); },
      (error: unknown) => { done(); if (this.current(signal, send)) this.failedSend(send, attempt, error); },
    );
  }

  /** A success of any attempt settles the act as stored. */
  private succeeded(send: FrozenSend, result: PostResult): void {
    const entry = this.entryOf(send);
    if (entry === undefined || entry.state.kind === "sent") return;
    this.settle(send, { kind: "sent", result });
    this.deps.sent(send.room);
  }

  private failedSend(send: FrozenSend, attempt: number, error: unknown): void {
    if (error instanceof Aborted) return;
    if (!(error instanceof ApiFailure || error instanceof NetworkFailure)) throw error;
    const entry = this.entryOf(send);
    // An answer of an earlier attempt than the latest settles nothing but a success; a settled act takes nothing more.
    if (entry === undefined || entry.attempts !== attempt || entry.state.kind === "sent" || (entry.state.kind === "refused" && !entry.state.retryable)) return;
    if (error instanceof NetworkFailure || error.code === FAILURE_CODE.unavailable) {
      this.uncertain(send, { kind: "uncertain", why: error instanceof ApiFailure || error instanceof InvalidResponse ? "unclear-answer" : "no-answer", refusal: null });
      return;
    }
    const refusal = classify(error, this.deps.clock.now());
    if (error.code === FAILURE_CODE.forbidden) this.deps.forbidden();
    if (entry.uncertain) {
      // R54: a refusal judged after the lookup says this attempt was not stored, but an earlier attempt may still be
      // (P3 as amended): the card shows it as "Not sent", Retry stays, nothing returns to the composer by itself.
      this.settle(send, establishesFate(refusal) ? { kind: "refused", refusal, retryable: true } : { kind: "uncertain", why: "refused-retry", refusal });
      this.deps.sent(send.room);
      return;
    }
    const current = this.room(send.room);
    if (current.draft.revision === entry.revision) {
      // A refusal of the only attempt: back into the composer the send left; the person changes it and sends a new act.
      this.put(send.room, {
        draft: { text: send.body, direct: send.to.length > 0 || current.draft.direct, to: send.to, reply: send.reply, note: null, revision: this.nextRevision() },
        outgoing: current.outgoing.filter((candidate) => candidate.send !== send),
        refusal: { refusal, send },
      });
    } else this.settle(send, { kind: "refused", refusal, retryable: false });
    // What the refusal is about (an archive, a recipient that left) shows on the next read.
    this.deps.sent(send.room);
  }

  private settle(send: FrozenSend, state: OutgoingState): void { this.update(send, (entry) => ({ ...entry, state })); }
  private uncertain(send: FrozenSend, state: OutgoingState): void { this.update(send, (entry) => ({ ...entry, state, uncertain: true })); }
  private revisions = 0;
  private nextRevision(): number { return ++this.revisions; }

  private update(send: FrozenSend, change: (entry: Outgoing) => Outgoing): void {
    const current = this.room(send.room);
    this.put(send.room, { ...current, outgoing: current.outgoing.map((entry) => entry.send === send ? change(entry) : entry) });
  }

  // ── Join and leave ─────────────────────────────────────────────────────────────────────────────────────────

  join(room: string, about: string, topic: string | null): Promise<MutationOutcome> {
    return this.once(room, "join", new JoinRequest(room, about, topic ?? undefined), () => this.deps.joined(room));
  }

  leave(room: string): Promise<MutationOutcome> {
    return this.once(room, "leave", new LeaveRequest(room), () => { this.stopMark(room); this.deps.left(room); });
  }

  // ── Moderation (U17) ───────────────────────────────────────────────────────────────────────────────────────

  /** Removes the participant `handle` of `room` (`detach` by handle): one request, sent once; its answer settles it. */
  detach(room: string, handle: string): Promise<MutationOutcome> {
    return this.once(room, "detach", new DetachRequest(room, undefined, handle), () => this.deps.moderated(room));
  }

  /** Archives (`archived` true) or reopens `room`: one request, sent once; the server decides whether the actor may. */
  archive(room: string, archived: boolean): Promise<MutationOutcome> {
    return this.once(room, "archive", new ArchiveRequest(room, archived), () => this.deps.moderated(room));
  }

  private async once<K extends "join" | "leave" | "detach" | "archive">(room: string, name: K, request: RequestOf<K>, done: () => void): Promise<MutationOutcome> {
    if (this.ended) return { kind: "aborted" };
    const signal = this.signal(room);
    try {
      await this.deps.mutate(name, request, signal);
      if (!this.live(signal)) return { kind: "aborted" };
      done();
      return { kind: "done" };
    } catch (error) {
      if (error instanceof Aborted || !this.live(signal)) return { kind: "aborted" };
      if (error instanceof ApiFailure) {
        if (error.code === FAILURE_CODE.forbidden) this.deps.forbidden();
        return { kind: "refused", refusal: classify(error, this.deps.clock.now()) };
      }
      if (error instanceof NetworkFailure) return { kind: "failed", invalid: error instanceof InvalidResponse };
      throw error;
    }
  }

  // ── The read mark ──────────────────────────────────────────────────────────────────────────────────────────

  /** The messages up to `seq` were displayed (P6) in a visible tab of a joined room whose mark is `known` (the room
   * list's): the mark moves forward to it, one request of the room at a time. */
  displayed(room: string, seq: number, known: number): void {
    if (this.ended) return;
    const mark = this.marks.get(room) ?? { confirmed: known, wanted: known, running: false };
    mark.confirmed = Math.max(mark.confirmed, known);
    this.marks.set(room, mark);
    mark.wanted = Math.max(mark.wanted, seq);
    // A mark still wanted (paced, or due while the tab was hidden) is sent again on a display of the same row (U16-08).
    if (!mark.running && mark.wanted > mark.confirmed) void this.mark(room, mark);
  }

  /** The workspace paced `route` until `at` (the latest deadline, P5): the read marks that become due meanwhile are sent
   * after it without a newer message. */
  paced(route: MutationRoute, at: number): void {
    if (this.ended || route !== "readMark") return;
    if (this.resume !== null) this.deps.clock.clearTimeout(this.resume);
    this.resume = this.deps.clock.setTimeout(() => {
      this.resume = null;
      for (const [room, mark] of [...this.marks.entries()]) if (!mark.running && mark.wanted > mark.confirmed) void this.mark(room, mark);
    }, Math.max(0, at - this.deps.clock.now()));
  }

  private async mark(room: string, mark: Mark): Promise<void> {
    const signal = this.signal(room);
    mark.running = true;
    try {
      while (this.live(signal) && this.marks.get(room) === mark && mark.wanted > mark.confirmed && this.deps.mayMark(room)) {
        // P5: due during the pause, it is sent when the pause ends (`paced`).
        const paced = this.deps.pacedUntil("readMark");
        if (paced !== null && this.deps.clock.now() < paced) return;
        const wanted = mark.wanted;
        const result = await this.deps.mutate("readMark", new MarkReadRequest(room, wanted), signal);
        if (!this.live(signal) || this.marks.get(room) !== mark) return;
        mark.confirmed = Math.max(mark.confirmed, result.readSeq, wanted);
        this.deps.marked(room);
      }
    } catch (error) {
      if (!(error instanceof Aborted || error instanceof ApiFailure || error instanceof NetworkFailure)) throw error;
      if (this.live(signal) && this.marks.get(room) === mark) {
        if (error instanceof ApiFailure && (error.code === FAILURE_CODE.rateLimited || (error.code === FAILURE_CODE.unavailable && error.retryAfterMs !== null))) {
          // Paced by its own answer: still wanted, sent when the pause ends (`paced`); if the pause ended before this
          // answer was handled, at once.
          const paced = this.deps.pacedUntil("readMark");
          if (paced === null || this.deps.clock.now() >= paced) queueMicrotask(() => { if (!mark.running && this.live(signal)) void this.mark(room, mark); });
        } else if (error instanceof ApiFailure) {
          // A refused mark is not asked again for what it covered (a later display of a newer message may ask).
          mark.confirmed = mark.wanted;
          if (error.code === FAILURE_CODE.forbidden) this.deps.forbidden();
          this.deps.marked(room);
        } else mark.wanted = mark.confirmed;
      }
    } finally { mark.running = false; }
  }

  private stopMark(room: string): void { this.marks.delete(room); }

  // ── Lifetimes ──────────────────────────────────────────────────────────────────────────────────────────────

  /** The room left the page (its access was lost, P1): its acts are aborted (its Join dialog's too) and its drafts and
   * messages dropped; `losses` counts it for the dialogs of the room. */
  forget(room: string): void {
    if (this.ended) return;
    this.roomAborts.get(room)?.abort();
    this.roomAborts.delete(room);
    this.stopMark(room);
    this.rooms.delete(room);
    this.losses.set(room, (this.losses.get(room) ?? 0) + 1);
    this.cached = null;
    this.deps.changed();
  }
  private readonly losses = new Map<string, number>();

  /** The workspace ended (the actor changed or its credential ended): everything is dropped at once and every act under
   * way aborted. */
  dispose(): void {
    if (this.ended) return;
    this.ended = true;
    this.actor.abort();
    for (const timer of this.deadlines.values()) this.deps.clock.clearTimeout(timer);
    if (this.resume !== null) this.deps.clock.clearTimeout(this.resume);
    this.deadlines.clear();
    this.roomAborts.clear();
    this.rooms = new Map();
    this.marks.clear();
    this.cached = null;
  }

  /** The signal of an act of `room`: the actor's and the room's. */
  private signal(room: string): AbortSignal {
    let controller = this.roomAborts.get(room);
    if (controller === undefined) { controller = new AbortController(); this.roomAborts.set(room, controller); }
    return AbortSignal.any([this.actor.signal, controller.signal]);
  }
  /** An act's answer may still settle it. */
  private live(signal: AbortSignal): boolean { return !this.ended && !signal.aborted; }
  private current(signal: AbortSignal, send: FrozenSend): boolean { return this.live(signal) && this.entryOf(send) !== undefined; }

  private put(room: string, next: RoomParticipation): void {
    this.rooms.set(room, next);
    this.cached = null;
    this.deps.changed();
  }
}
