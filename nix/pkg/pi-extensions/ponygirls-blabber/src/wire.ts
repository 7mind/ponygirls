/**
 * Domain checks on the generated local projection of each decoded UEBA response:
 * in particular, sequence numbers and counters are non-negative, and scores finite.
 */
import { Accept_values } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity_values } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { MessageKind_values } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Outlook_values } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { ParticipantKind_values } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence_values } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { SearchMode_values } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SystemEvent_values } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";

export type Check = (value: unknown) => boolean;

/** Sequence numbers and counters are `i32` in the contract and never negative. */
const I32_MAX = 2 ** 31 - 1;

const text: Check = (value) => typeof value === "string";
const flag: Check = (value) => typeof value === "boolean";
const count: Check = (value) => typeof value === "number" && Number.isInteger(value) && value >= 0 && value <= I32_MAX;
/** An `i64` counter, never negative: a decimal string (the generated encoding) or a safe integer. */
const count64: Check = (value) => (typeof value === "string" && /^\d{1,19}$/.test(value) && BigInt(value) <= 2n ** 63n - 1n)
  || (typeof value === "number" && Number.isSafeInteger(value) && value >= 0);
const optional = (check: Check): Check => (value) => value === undefined || value === null || check(value);
const list = (check: Check): Check => (value) => Array.isArray(value) && value.every(check);
const oneOf = (values: readonly string[]): Check => (value) => typeof value === "string" && values.includes(value);
const record = (fields: Readonly<Record<string, Check>>): Check => (value) => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) return false;
  const row = value as Record<string, unknown>;
  return Object.entries(fields).every(([name, check]) => check(row[name]));
};

const agent = record({ username: text, hostname: text, harness: text, sessionId: text, model: text, effort: text });
const participant = record({
  handle: text, owner: text, nick: text, kind: oneOf(ParticipantKind_values), displayName: text, agent: optional(agent), about: text,
  presence: oneOf(Presence_values), activity: oneOf(Activity_values), accept: oneOf(Accept_values),
  lastSeenAt: optional(text), ackedSeq: optional(count),
});
const room = record({
  id: text, topic: text, retentionDays: count, lastSeq: count, createdBy: text, createdAt: text, archivedAt: optional(text), archivedBy: optional(text),
});
const message = record({
  room: text, seq: count, kind: oneOf(MessageKind_values), actor: text, sender: optional(text), senderKind: optional(oneOf(ParticipantKind_values)),
  agent: optional(agent), event: optional(oneOf(SystemEvent_values)), to: list(text), body: text, replyTo: optional(count), createdAt: text,
});

export const isFailure = record({ code: text, message: text, reason: optional(text) });
export const isVersionInfo = record({ current: text, minimum: text, supported: list(text) });
const limits = record({
  bodyBytes: count, recipients: count, postsPerMinute: count, duplicateWindowMs: count, participantsPerRoom: count, aboutChars: count, topicChars: count,
  pullLimit: count, pullWaitMs: count, historyLimit: count,
});
export const isIdentity = record({
  userId: text, userType: text, displayName: text, tokenId: text, browser: flag, actor: text, admin: flag, versions: isVersionInfo, limits,
});
export const isAck = record({ ok: flag });
export const isAttachResult = record({ room, participant, cursor: count, roster: list(participant) });
export const isPostResult = record({
  seq: count, createdAt: text, recipients: list(record({ handle: text, outlook: oneOf(Outlook_values) })), replayed: flag,
});
export const isPullResult = record({ messages: list(message), omitted: count, next: count });
export const isHistoryResult = record({ messages: list(message), head: count, next: count });
export const isRosterResult = record({ room, participants: list(participant) });
const searchMode = oneOf(SearchMode_values);
export const isSearchResult = record({
  hits: list(record({ message, chunkStart: count, chunkEnd: count, score: (value) => typeof value === "number" && Number.isFinite(value) })),
  mode: searchMode, countScope: text, total: count64, rankingLimit: optional(count), pending: count64,
});
export const isSearchCapabilities = record({ modes: list(searchMode), directModes: list(searchMode) });
