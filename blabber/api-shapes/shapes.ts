/**
 * Exact shapes of the JSON of blabber.api 0.2.0 (`blabber/models/current.baboon`), written by hand: every member present
 * (an absent optional value is `null`), no other member, numbers of their kind (`i32` a 32-bit integer, `f64` a finite
 * number, `i64` a decimal string, as the server encodes it), enum values their names. The generated TypeScript decoders
 * check none of this (they cast; only an enum value and an `i64` are checked), so a client reads every response through
 * its shape before decoding it: the dashboard (`blabber/web`) and the contract suite (`blabber/contract-suite`), which
 * also reads the bridge's requests through the same constructors.
 *
 * Imported by its path from both; it imports nothing, so that every build that lists it can run it as it is. The enum
 * values below are the model's; the contract suite's `tests/http-bridge.test.ts` holds them equal to the generated
 * `*_values`, and the failure codes to the suite's and the dashboard's lists.
 */

export type Shape =
  | { kind: "str" }
  | { kind: "i32" }
  | { kind: "i64" }
  | { kind: "f64" }
  | { kind: "bit" }
  | { kind: "enum"; values: readonly string[] }
  | { kind: "opt"; of: Shape }
  | { kind: "lst"; of: Shape }
  | { kind: "obj"; members: Readonly<Record<string, Shape>> };

export const str: Shape = { kind: "str" };
export const i32: Shape = { kind: "i32" };
export const i64: Shape = { kind: "i64" };
export const f64: Shape = { kind: "f64" };
export const bit: Shape = { kind: "bit" };
export const enumOf = (values: readonly string[]): Shape => ({ kind: "enum", values });
export const opt = (of: Shape): Shape => ({ kind: "opt", of });
export const lst = (of: Shape): Shape => ({ kind: "lst", of });
export const obj = (members: Record<string, Shape>): Shape => ({ kind: "obj", members });

const I32_MIN = -(2 ** 31);
const I32_MAX = 2 ** 31 - 1;
const I64_MIN = -(2n ** 63n);
const I64_MAX = 2n ** 63n - 1n;
const DECIMAL = /^-?(0|[1-9][0-9]*)$/;

/** Whether `value` is exactly of `shape`. */
export function conforms(shape: Shape, value: unknown): boolean {
  switch (shape.kind) {
    case "str":
      return typeof value === "string";
    case "i32":
      return typeof value === "number" && Number.isInteger(value) && value >= I32_MIN && value <= I32_MAX;
    case "i64":
      return typeof value === "string" && DECIMAL.test(value) && BigInt(value) >= I64_MIN && BigInt(value) <= I64_MAX;
    case "f64":
      return typeof value === "number" && Number.isFinite(value);
    case "bit":
      return typeof value === "boolean";
    case "enum":
      return typeof value === "string" && shape.values.includes(value);
    case "opt":
      return value === null || conforms(shape.of, value);
    case "lst":
      return Array.isArray(value) && value.every((element) => conforms(shape.of, element));
    case "obj": {
      if (typeof value !== "object" || value === null || Array.isArray(value)) return false;
      const record = value as Record<string, unknown>;
      const names = Object.keys(shape.members);
      return Object.keys(record).length === names.length && names.every((name) => Object.hasOwn(record, name) && conforms(shape.members[name]!, record[name]));
    }
  }
}

/** The model's enums, by their names. */
export const ENUM_VALUES = {
  ParticipantKind: ["Agent", "Human"],
  Presence: ["Online", "Away", "Left"],
  Activity: ["Unknown", "Busy", "Idle", "IdleNoWake", "IdleBudgetSpent", "IdleHeld", "BlockedOnUser"],
  Accept: ["Room", "Own"],
  MessageKind: ["Chat", "System"],
  SystemEvent: ["Topic", "Archived", "Unarchived"],
  Outlook: ["Busy", "Idle", "IdleNoWake", "BudgetSpent", "BudgetRestored", "Held", "BlockedOnUser", "Away", "NotAccepting", "Present", "Unknown"],
  SearchMode: ["Lexical", "Semantic", "Hybrid"],
} as const satisfies Readonly<Record<string, readonly string[]>>;

/** `Failure.code`: the codes of the model's comment on `Failure`. */
export const FAILURE_CODES = ["unauthorized", "forbidden", "not-found", "invalid", "conflict", "rate-limited", "too-large", "unavailable", "version-mismatch"] as const;

const PARTICIPANT_KIND = enumOf(ENUM_VALUES.ParticipantKind);
const SEARCH_MODE = enumOf(ENUM_VALUES.SearchMode);
const AGENT_INFO = obj({ username: str, hostname: str, harness: str, sessionId: str, model: str, effort: str });
const VERSION_INFO = obj({ current: str, minimum: str, supported: lst(str) });
const ACK = obj({ ok: bit });
const LIMITS = obj({ bodyBytes: i32, recipients: i32, postsPerMinute: i32, duplicateWindowMs: i32, participantsPerRoom: i32, aboutChars: i32,
  topicChars: i32, pullLimit: i32, pullWaitMs: i32, historyLimit: i32 });
const PARTICIPANT = obj({ handle: str, owner: str, nick: str, kind: PARTICIPANT_KIND, displayName: str, agent: opt(AGENT_INFO), about: str,
  presence: enumOf(ENUM_VALUES.Presence), activity: enumOf(ENUM_VALUES.Activity), accept: enumOf(ENUM_VALUES.Accept), lastSeenAt: opt(str), ackedSeq: opt(i32) });
const ROOM_INFO = obj({ id: str, topic: str, retentionDays: i32, lastSeq: i32, createdBy: str, createdAt: str, archivedAt: opt(str), archivedBy: opt(str) });
const ROOM_ENTRY = obj({ room: ROOM_INFO, member: bit, joined: bit, people: i32, agents: i32, peopleOnline: i32, agentsOnline: i32, lastVisibleAt: opt(str),
  readSeq: opt(i32), unread: opt(i32), unreadDirect: opt(i32) });
const MESSAGE = obj({ room: str, seq: i32, kind: enumOf(ENUM_VALUES.MessageKind), actor: str, sender: opt(str), senderKind: opt(PARTICIPANT_KIND),
  agent: opt(AGENT_INFO), event: opt(enumOf(ENUM_VALUES.SystemEvent)), to: lst(str), body: str, replyTo: opt(i32), createdAt: str });

/** The shapes of the DTOs a client reads, by their names in the model. */
export const SHAPES = {
  AgentInfo: AGENT_INFO,
  /** The error body of /api/v1: a code of the contract, a message, a reason or null (R27: a word the client may not know). */
  Failure: obj({ code: enumOf(FAILURE_CODES), message: str, reason: opt(str) }),
  VersionInfo: VERSION_INFO,
  Ack: ACK,
  Identity: obj({ userId: str, userType: str, displayName: str, tokenId: str, browser: bit, actor: str, admin: bit, versions: VERSION_INFO, limits: LIMITS }),
  RoomsResult: obj({ rooms: lst(ROOM_ENTRY) }),
  SearchCapabilities: obj({ modes: lst(SEARCH_MODE), directModes: lst(SEARCH_MODE) }),
  AttachResult: obj({ room: ROOM_INFO, participant: PARTICIPANT, cursor: i32, roster: lst(PARTICIPANT) }),
  PostResult: obj({ seq: i32, createdAt: str, recipients: lst(obj({ handle: str, outlook: enumOf(ENUM_VALUES.Outlook) })), replayed: bit }),
  PullResult: obj({ messages: lst(MESSAGE), omitted: i32, next: i32 }),
  JoinResult: obj({ room: ROOM_INFO, participant: PARTICIPANT, readSeq: i32, roster: lst(PARTICIPANT) }),
  MarkReadResult: obj({ room: str, readSeq: i32 }),
  HistoryResult: obj({ messages: lst(MESSAGE), head: i32, next: i32 }),
  RosterResult: obj({ room: ROOM_INFO, participants: lst(PARTICIPANT) }),
  ArchiveResult: obj({ room: ROOM_INFO }),
  SearchResult: obj({ hits: lst(obj({ message: MESSAGE, chunkStart: i32, chunkEnd: i32, score: f64 })), mode: SEARCH_MODE, countScope: str,
    total: i64, rankingLimit: opt(i32), pending: i64 }),
  /** A frame of the live socket: its six members; what each kind needs of them is the client's to check. */
  LiveFrame: obj({ kind: str, nonce: opt(str), clientTs: opt(f64), serverTs: opt(f64), room: opt(str), head: opt(i32) }),
} as const satisfies Readonly<Record<string, Shape>>;
