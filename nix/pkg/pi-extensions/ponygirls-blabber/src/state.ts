/**
 * Session state and cursor, reconstructed from the session journal. State
 * changes are `blabber-state` custom entries stamped with the session id;
 * delivered batches are `blabber-message` custom messages whose `details`
 * carry the sequence range. A fork, clone or new session has another id, so
 * it finds no state of its own and starts disabled.
 */
import { ROOM_PATTERN } from "./framing.ts";
import { DEFAULT_WAKE, WAKE_BUDGET, WAKE_MODES, type WakeMode } from "./policy.ts";

export const STATE_TYPE = "blabber-state";
/** What is left of the wake budget and whether the abort hold is set, stamped with the session id. */
export const WAKE_TYPE = "blabber-wake";
export const MESSAGE_TYPE = "blabber-message";
/** A transcript line for the user about the connection or the wake budget; never part of a provider request. */
export const NOTICE_TYPE = "blabber-notice";
export const STATE_VERSION = 1;

export type AcceptMode = "room" | "own";
export const ACCEPT_MODES: readonly AcceptMode[] = ["room", "own"];
export const DEFAULT_ACCEPT: AcceptMode = "room";

export interface BlabberState {
  v: typeof STATE_VERSION;
  sessionId: string;
  enabled: boolean;
  /** The room of the last enable; null in a session that never enabled. */
  room: string | null;
  nick: string | null;
  about: string;
  wake: WakeMode;
  accept: AcceptMode;
  /** The cursor of `room` that the journal alone establishes at the time of the entry. */
  cursor: number;
}

export interface BatchDetails {
  v: typeof STATE_VERSION;
  sessionId: string;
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
  return { v: STATE_VERSION, sessionId, enabled: false, room: null, nick: null, about: "", wake: DEFAULT_WAKE, accept: DEFAULT_ACCEPT, cursor: 0 };
}

export function parseState(data: unknown): BlabberState | null {
  const value = row(data);
  if (value === null || value.v !== STATE_VERSION || typeof value.sessionId !== "string" || typeof value.enabled !== "boolean") return null;
  if (value.room !== null && (typeof value.room !== "string" || !ROOM_PATTERN.test(value.room))) return null;
  if (value.nick !== null && typeof value.nick !== "string") return null;
  if (typeof value.about !== "string" || !sequence(value.cursor)) return null;
  const wake = WAKE_MODES.find((mode) => mode === value.wake);
  const accept = ACCEPT_MODES.find((mode) => mode === value.accept);
  if (wake === undefined || accept === undefined) return null;
  if (value.enabled && (value.room === null || value.nick === null)) return null;
  return { v: STATE_VERSION, sessionId: value.sessionId, enabled: value.enabled, room: value.room, nick: value.nick, about: value.about, wake, accept, cursor: value.cursor };
}

export function parseBatchDetails(details: unknown): BatchDetails | null {
  const value = row(details);
  if (value === null || value.v !== STATE_VERSION || typeof value.sessionId !== "string" || typeof value.room !== "string") return null;
  if (!sequence(value.firstSeq) || !sequence(value.lastSeq) || !sequence(value.count) || !sequence(value.omitted) || !sequence(value.direct) || typeof value.triggered !== "boolean") return null;
  return { v: STATE_VERSION, sessionId: value.sessionId, room: value.room, firstSeq: value.firstSeq, lastSeq: value.lastSeq, count: value.count,
    omitted: value.omitted, direct: value.direct, triggered: value.triggered };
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

/** The largest `lastSeq` among this session's delivered batches of `room`, anywhere in the journal; null without one. */
export function journalCursor(entries: readonly JournalEntry[], sessionId: string, room: string): number | null {
  let cursor: number | null = null;
  for (const batch of batchesOf(entries, sessionId)) {
    if (batch.room === room && (cursor === null || batch.lastSeq > cursor)) cursor = batch.lastSeq;
  }
  return cursor;
}

/** The cursor of the newest state entry of this session that names `room`; null without one. */
export function stateCursor(entries: readonly JournalEntry[], sessionId: string, room: string): number | null {
  for (let index = entries.length - 1; index >= 0; index--) {
    const entry = entries[index]!;
    if (entry.type !== "custom" || entry.customType !== STATE_TYPE) continue;
    const state = parseState(entry.data);
    if (state !== null && state.sessionId === sessionId && state.room === room) return state.cursor;
  }
  return null;
}

/** The cursor to resume `room` from: the larger of the delivered batches and the recorded state. */
export function resumeCursor(entries: readonly JournalEntry[], sessionId: string, room: string): number {
  return Math.max(journalCursor(entries, sessionId, room) ?? 0, stateCursor(entries, sessionId, room) ?? 0);
}

/**
 * The cursor after `/blabber enable`. A checkpoint of this session for the
 * room (a delivered batch or a recorded state) decides; only without one is
 * it the cursor `attach` returned. The server's cursor is what the session
 * acknowledged, and a batch Pi accepted during a run is acknowledged before
 * the journal holds it: after a restart in that window the server is ahead
 * of what the session really has.
 */
export function enableCursor(entries: readonly JournalEntry[], sessionId: string, room: string, attachCursor: number): number {
  const known = journalCursor(entries, sessionId, room) !== null || stateCursor(entries, sessionId, room) !== null;
  return known ? resumeCursor(entries, sessionId, room) : attachCursor;
}

export interface WakeState {
  /** Deliveries that may still start or continue a run before the user's next input. */
  budget: number;
  abortHold: boolean;
}

export interface WakeEntry extends WakeState {
  v: typeof STATE_VERSION;
  sessionId: string;
}

export function parseWake(data: unknown): WakeEntry | null {
  const value = row(data);
  if (value === null || value.v !== STATE_VERSION || typeof value.sessionId !== "string" || typeof value.abortHold !== "boolean") return null;
  if (typeof value.budget !== "number" || !Number.isInteger(value.budget) || value.budget < 0 || value.budget > WAKE_BUDGET) return null;
  return { v: STATE_VERSION, sessionId: value.sessionId, budget: value.budget, abortHold: value.abortHold };
}

/**
 * The newest `blabber-wake` entry stamped with this session id; a session
 * without one (a new, forked or cloned session) has the full budget. An entry
 * of this session that cannot be read grants nothing until the user's next input.
 */
export function reconstructWake(entries: readonly JournalEntry[], sessionId: string): WakeState {
  for (let index = entries.length - 1; index >= 0; index--) {
    const entry = entries[index]!;
    if (entry.type !== "custom" || entry.customType !== WAKE_TYPE || sessionIdOf(entry.data) !== sessionId) continue;
    const wake = parseWake(entry.data);
    return wake === null ? { budget: 0, abortHold: true } : { budget: wake.budget, abortHold: wake.abortHold };
  }
  return { budget: WAKE_BUDGET, abortHold: false };
}

/** Messages delivered into this session, all rooms. */
export function deliveredCount(entries: readonly JournalEntry[], sessionId: string): number {
  return batchesOf(entries, sessionId).reduce((sum, batch) => sum + batch.count, 0);
}
