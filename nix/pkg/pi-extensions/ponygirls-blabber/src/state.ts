/**
 * Session state and cursor, reconstructed from the session journal. State
 * changes are `blabber-state` custom entries stamped with the session id;
 * delivered batches are `blabber-message` custom messages whose `details`
 * carry the sequence range. A fork, clone or new session has another id, so
 * it finds no state of its own and starts disabled.
 */
import { ROOM_PATTERN } from "./framing.ts";
import { DEFAULT_WAKE, WAKE_BUDGET, WAKE_MODES, type WakeMode } from "./policy.ts";
import { ACCEPT_MODES, DEFAULT_ACCEPT, MODEL_WAKE_LIMITS, decodeRoomOverrides, type SessionPreferences, type AcceptMode } from "./preference-values.ts";

export { ACCEPT_MODES, DEFAULT_ACCEPT, type AcceptMode };
export const STATE_TYPE = "blabber-state";
/** What is left of the wake budget and whether the abort hold is set, stamped with the session id. */
export const WAKE_TYPE = "blabber-wake";
export const MESSAGE_TYPE = "blabber-message";
/** A transcript line for the user about the connection or the wake budget; never part of a provider request. */
export const NOTICE_TYPE = "blabber-notice";
export const STATE_VERSION = 1;

export interface BlabberState {
  v: typeof STATE_VERSION;
  sessionId: string;
  enabled: boolean;
  /** The service instance of the last enable (the normalized endpoint); null in a session that never enabled. */
  endpoint: string | null;
  /** The account `attach` confirmed for the membership (the owner part of its handle); null when none was confirmed. */
  owner: string | null;
  /** The room of the last enable; null in a session that never enabled. */
  room: string | null;
  nick: string | null;
  about: string;
  wake: WakeMode;
  accept: AcceptMode;
  /** Explicit human settings; a legacy record owns both wake and acceptance. */
  preferences?: SessionPreferences;
  /** The cursor of `room` on `endpoint` that the journal alone establishes at the time of the entry. */
  cursor: number;
}

/**
 * What a cursor belongs to: one session's membership of one room of one
 * service instance under one authenticated account. Another token can be
 * another account, whose membership has a cursor of its own on the server.
 */
export interface CheckpointKey {
  sessionId: string;
  endpoint: string;
  /** The owner part of the handle `attach` confirmed; null only for records written before owners were recorded. */
  owner: string | null;
  room: string;
}

export interface BatchDetails {
  v: typeof STATE_VERSION;
  sessionId: string;
  /** The service instance the batch was pulled from; null on an entry that does not say. */
  endpoint: string | null;
  /** The account the batch was pulled for; null on an entry that does not say. */
  owner: string | null;
  room: string;
  firstSeq: number;
  lastSeq: number;
  count: number;
  /** Older messages the server left out of the pull this batch opens. */
  omitted: number;
  /** Direct messages in the batch. */
  direct: number;
  /** Whether the delivery asked Pi to start or continue a run. */
  triggered: boolean;
}

/** The parts of a session entry this module reads. */
export interface JournalEntry {
  type: string;
  customType?: string;
  data?: unknown;
  details?: unknown;
}

function row(value: unknown): Record<string, unknown> | null {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value as Record<string, unknown> : null;
}

function sequence(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0;
}

export function disabledState(sessionId: string): BlabberState {
  return { v: STATE_VERSION, sessionId, enabled: false, endpoint: null, owner: null, room: null, nick: null, about: "", wake: DEFAULT_WAKE, accept: DEFAULT_ACCEPT, cursor: 0 };
}

export function parseState(data: unknown): BlabberState | null {
  const value = row(data);
  if (value === null || value.v !== STATE_VERSION || typeof value.sessionId !== "string" || typeof value.enabled !== "boolean") return null;
  if (value.room !== null && (typeof value.room !== "string" || !ROOM_PATTERN.test(value.room))) return null;
  if (value.nick !== null && typeof value.nick !== "string") return null;
  if (value.endpoint !== null && typeof value.endpoint !== "string") return null;
  // An entry written before owners were recorded has none: its checkpoint matches no confirmed account.
  if (value.owner !== undefined && value.owner !== null && typeof value.owner !== "string") return null;
  const owner = typeof value.owner === "string" ? value.owner : null;
  if (typeof value.about !== "string" || !sequence(value.cursor)) return null;
  const wake = WAKE_MODES.find((mode) => mode === value.wake);
  const accept = ACCEPT_MODES.find((mode) => mode === value.accept);
  if (wake === undefined || accept === undefined) return null;
  if (value.enabled && (value.room === null || value.nick === null || value.endpoint === null)) return null;
  let preferences: SessionPreferences | undefined;
  if (value.preferences !== undefined) {
    const stored = row(value.preferences);
    if (stored === null) return null;
    const { modelLimit, ...room } = stored;
    try { preferences = decodeRoomOverrides(room); } catch { return null; }
    if (modelLimit !== undefined) {
      const limit = MODEL_WAKE_LIMITS.find((entry) => entry === modelLimit);
      if (limit === undefined) return null;
      preferences.modelLimit = limit;
    }
  }
  return { v: STATE_VERSION, sessionId: value.sessionId, enabled: value.enabled, endpoint: value.endpoint, owner, room: value.room, nick: value.nick, about: value.about, wake, accept, cursor: value.cursor,
    ...(preferences === undefined ? {} : { preferences }) };
}

export function parseBatchDetails(details: unknown): BatchDetails | null {
  const value = row(details);
  if (value === null || value.v !== STATE_VERSION || typeof value.sessionId !== "string" || typeof value.room !== "string") return null;
  if (value.endpoint !== undefined && value.endpoint !== null && typeof value.endpoint !== "string") return null;
  if (value.owner !== undefined && value.owner !== null && typeof value.owner !== "string") return null;
  if (!sequence(value.firstSeq) || !sequence(value.lastSeq) || !sequence(value.count) || !sequence(value.omitted) || !sequence(value.direct) || typeof value.triggered !== "boolean") return null;
  return { v: STATE_VERSION, sessionId: value.sessionId, endpoint: typeof value.endpoint === "string" ? value.endpoint : null,
    owner: typeof value.owner === "string" ? value.owner : null, room: value.room,
    firstSeq: value.firstSeq, lastSeq: value.lastSeq, count: value.count, omitted: value.omitted, direct: value.direct, triggered: value.triggered };
}

function sessionIdOf(data: unknown): string | null {
  const value = row(data);
  return value !== null && typeof value.sessionId === "string" ? value.sessionId : null;
}

/**
 * The newest `blabber-state` entry stamped with this session id. An entry of
 * this session that cannot be read (a later format, damage) counts as
 * disabled: falling back to an older entry could re-enable a session the user
 * disabled.
 */
export function reconstructState(entries: readonly JournalEntry[], sessionId: string): BlabberState {
  for (let index = entries.length - 1; index >= 0; index--) {
    const entry = entries[index]!;
    if (entry.type !== "custom" || entry.customType !== STATE_TYPE || sessionIdOf(entry.data) !== sessionId) continue;
    const state = parseState(entry.data);
    return state === null ? disabledState(sessionId) : state;
  }
  return disabledState(sessionId);
}

function batchesOf(entries: readonly JournalEntry[], sessionId: string): BatchDetails[] {
  const batches: BatchDetails[] = [];
  for (const entry of entries) {
    if (entry.type !== "custom_message" || entry.customType !== MESSAGE_TYPE) continue;
    const details = parseBatchDetails(entry.details);
    if (details !== null && details.sessionId === sessionId) batches.push(details);
  }
  return batches;
}

function isOfMembership(state: BlabberState, key: CheckpointKey): boolean {
  return state.sessionId === key.sessionId && state.room === key.room && state.endpoint === key.endpoint && state.owner === key.owner;
}

/** The index of the newest state entry of this membership; -1 without one. */
function newestStateIndex(entries: readonly JournalEntry[], key: CheckpointKey): number {
  for (let index = entries.length - 1; index >= 0; index--) {
    const entry = entries[index]!;
    if (entry.type !== "custom" || entry.customType !== STATE_TYPE) continue;
    const state = parseState(entry.data);
    if (state !== null && isOfMembership(state, key)) return index;
  }
  return -1;
}

/**
 * The largest `lastSeq` among the delivered batches of this membership that
 * the journal holds after its newest state entry; null without one. A state
 * entry's cursor already covers every batch before it, so a state entry that
 * discards a position (`positionAfterAttach`) leaves nothing older to count.
 */
export function journalCursor(entries: readonly JournalEntry[], key: CheckpointKey): number | null {
  const from = newestStateIndex(entries, key) + 1;
  let cursor: number | null = null;
  for (const batch of batchesOf(entries.slice(from), key.sessionId)) {
    if (batch.room === key.room && batch.endpoint === key.endpoint && batch.owner === key.owner && (cursor === null || batch.lastSeq > cursor)) cursor = batch.lastSeq;
  }
  return cursor;
}

/** The cursor of the newest state entry of this membership; null without one. */
export function stateCursor(entries: readonly JournalEntry[], key: CheckpointKey): number | null {
  const index = newestStateIndex(entries, key);
  return index < 0 ? null : parseState(entries[index]!.data)!.cursor;
}

/** The cursor to resume a membership from: the larger of its delivered batches and its recorded state. */
export function resumeCursor(entries: readonly JournalEntry[], key: CheckpointKey): number {
  return Math.max(journalCursor(entries, key) ?? 0, stateCursor(entries, key) ?? 0);
}

/** The cursor a session pulls from after an attach, and whether the position it had was discarded. */
export interface CursorChoice {
  cursor: number;
  /** The position lay beyond the room's head: the cursor is the attach's, and the position must not count again. */
  discarded: boolean;
}

/**
 * The saved position of a membership: the larger of its delivered batches and
 * its recorded state; null without either. The server's cursor is what the
 * session acknowledged, and a batch Pi accepted during a run is acknowledged
 * before the journal holds it: after a restart in that window the server is
 * ahead of what the session really has, so a saved position decides over it.
 * A position of a room with the same name on another service instance, or of
 * the same room under another account, is not one of this membership.
 */
export function savedPosition(entries: readonly JournalEntry[], key: CheckpointKey): number | null {
  const known = journalCursor(entries, key) !== null || stateCursor(entries, key) !== null;
  return known ? resumeCursor(entries, key) : null;
}

/**
 * The one decision of every attach: where to pull from. `saved` is the
 * membership's saved position, `carried` the live position of a poller of the
 * same membership; the further of the two decides, and without either the
 * attach's cursor. A position beyond the head the attach reports is not of
 * this room as it is now: it is discarded and the attach's cursor is used.
 * That skips nothing, since every sequence of the room lies at or below its head.
 */
export function positionAfterAttach(saved: number | null, carried: number | null, attachCursor: number, head: number): CursorChoice {
  const known = [saved, carried].filter((value): value is number => value !== null);
  if (known.length === 0) return { cursor: attachCursor, discarded: false };
  const position = Math.max(...known);
  return position > head ? { cursor: attachCursor, discarded: true } : { cursor: position, discarded: false };
}

export interface WakeState {
  /** Deliveries that may still start or continue a run before the user's next input. */
  budget: number;
  /** Nothing starts or continues a run before the user's next input. */
  abortHold: boolean;
}

/** The own user's message a grant was made for (Q213): one grant per message, never again for it or an older one. */
export interface WakeGrant {
  endpoint: string;
  owner: string;
  room: string;
  seq: number;
}

export interface WakeEntry extends WakeState {
  v: typeof STATE_VERSION;
  sessionId: string;
  /** Written at an orderly end of the runtime: the state then, with nothing left open. */
  sealed: boolean;
  /** Present on the entry that records a grant, written before the grant is applied. */
  grant?: WakeGrant;
}

export function parseWake(data: unknown): WakeEntry | null {
  const value = row(data);
  if (value === null || value.v !== STATE_VERSION || typeof value.sessionId !== "string" || typeof value.abortHold !== "boolean" || typeof value.sealed !== "boolean") return null;
  if (typeof value.budget !== "number" || !Number.isInteger(value.budget) || value.budget < 0 || value.budget > WAKE_BUDGET) return null;
  const entry: WakeEntry = { v: STATE_VERSION, sessionId: value.sessionId, budget: value.budget, abortHold: value.abortHold, sealed: value.sealed };
  if (value.grant === undefined) return entry;
  const grant = row(value.grant);
  if (grant === null || typeof grant.endpoint !== "string" || typeof grant.owner !== "string" || typeof grant.room !== "string" || !sequence(grant.seq)) return null;
  return { ...entry, grant: { endpoint: grant.endpoint, owner: grant.owner, room: grant.room, seq: grant.seq } };
}

/** The sequence of the newest own-user message this membership was granted for; null without a grant. */
export function lastGrantedSeq(entries: readonly JournalEntry[], key: CheckpointKey): number | null {
  let last: number | null = null;
  for (const entry of entries) {
    if (entry.type !== "custom" || entry.customType !== WAKE_TYPE) continue;
    const wake = parseWake(entry.data);
    if (wake === null || wake.sessionId !== key.sessionId || wake.grant === undefined) continue;
    const { endpoint, owner, room, seq } = wake.grant;
    if (endpoint === key.endpoint && owner === key.owner && room === key.room && (last === null || seq > last)) last = seq;
  }
  return last;
}

/** An entry that a run, a prompt or an injected message leaves behind. */
function isActivity(entry: JournalEntry): boolean {
  return entry.type === "message" || entry.type === "custom_message";
}

function ownWakeIndex(entries: readonly JournalEntry[], sessionId: string): number {
  for (let index = entries.length - 1; index >= 0; index--) {
    const entry = entries[index]!;
    if (entry.type === "custom" && entry.customType === WAKE_TYPE && sessionIdOf(entry.data) === sessionId) return index;
  }
  return -1;
}

/** Whether this session has any Blabber record of its own: only then does the extension write to its journal. */
export function hasBlabberRecord(entries: readonly JournalEntry[], sessionId: string): boolean {
  return entries.some((entry) => entry.type === "custom" && (entry.customType === STATE_TYPE || entry.customType === WAKE_TYPE) && sessionIdOf(entry.data) === sessionId);
}

/**
 * What a runtime starts with. `continued`: the session existed before (a
 * reload, a resume, a start on an existing file); otherwise it is new (a new
 * session, a fork, a clone) and starts with the full budget.
 *
 * A continued session carries wake authority over only through proof that
 * nothing was left open: its newest `blabber-wake` entry is a seal written at
 * an orderly end, and no run, prompt or injected message follows it in the
 * journal. Everything else fails closed, and the user's next input grants
 * anew: an unsealed entry (the runtime did not end in order, or the seal
 * could not be written), activity after the seal (a run whose abort could not
 * be recorded leaves its messages), no entry at all in a session that has a
 * history, and an entry that cannot be read.
 */
export function reconstructWake(entries: readonly JournalEntry[], sessionId: string, continued: boolean): WakeState {
  const full: WakeState = { budget: WAKE_BUDGET, abortHold: false };
  const newest = ownWakeIndex(entries, sessionId);
  if (newest < 0) return continued && (entries.some(isActivity) || hasBlabberRecord(entries, sessionId)) ? { budget: WAKE_BUDGET, abortHold: true } : full;
  const wake = parseWake(entries[newest]!.data);
  if (wake === null) return { budget: 0, abortHold: true };
  if (wake.sealed && !entries.slice(newest + 1).some(isActivity)) return { budget: wake.budget, abortHold: wake.abortHold };
  return { budget: wake.budget, abortHold: true };
}

/**
 * Why a continued session that starts held is held: an abort its newest wake
 * record states, or otherwise the missing proof of a clean stop (a restart).
 */
export function holdCauseAtStart(entries: readonly JournalEntry[], sessionId: string): HoldCause {
  const newest = ownWakeIndex(entries, sessionId);
  const wake = newest < 0 ? null : parseWake(entries[newest]!.data);
  return wake !== null && wake.abortHold ? "abort" : "restart";
}

export type HoldCause = "abort" | "restart";

/** Messages delivered into this session, all rooms. */
export function deliveredCount(entries: readonly JournalEntry[], sessionId: string): number {
  return batchesOf(entries, sessionId).reduce((sum, batch) => sum + batch.count, 0);
}
