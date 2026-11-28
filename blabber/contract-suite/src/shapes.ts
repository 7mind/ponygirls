/**
 * Exact shapes of the contract's JSON (`blabber/models/current.baboon`): every member present (an absent optional value
 * is `null`), no other member, numbers of their kind (`i32` a 32-bit integer, `f64` a finite number, `i64` a decimal
 * string, as the server encodes it), enum values their names. The generated TypeScript decoders check none of this
 * (they cast; only an enum value and an `i64` are checked), so the bridge reads requests and the clients read responses
 * through these shapes before decoding.
 */
import { Accept_values } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity_values } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { MessageKind_values } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Outlook_values } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { ParticipantKind_values } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence_values } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { SearchMode_values } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SystemEvent_values } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { FAILURE_CODE } from "./client.ts";
import type { Operation } from "./operations.ts";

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

export const AGENT_INFO = obj({ username: str, hostname: str, harness: str, sessionId: str, model: str, effort: str });

/** `Failure`, the error body of /api/v1: a code of the contract, a message, a reason or null (R27: a word the client may
  * not know). */
export const FAILURE_SHAPE = obj({ code: enumOf(Object.values(FAILURE_CODE)), message: str, reason: opt(str) });

const VERSION_INFO = obj({ current: str, minimum: str, supported: lst(str) });
const ACK = obj({ ok: bit });
const LIMITS = obj({ bodyBytes: i32, recipients: i32, postsPerMinute: i32, duplicateWindowMs: i32, participantsPerRoom: i32, aboutChars: i32,
  topicChars: i32, pullLimit: i32, pullWaitMs: i32, historyLimit: i32 });
const PARTICIPANT = obj({ handle: str, owner: str, nick: str, kind: enumOf(ParticipantKind_values), displayName: str, agent: opt(AGENT_INFO), about: str,
  presence: enumOf(Presence_values), activity: enumOf(Activity_values), accept: enumOf(Accept_values), lastSeenAt: opt(str), ackedSeq: opt(i32) });
const ROOM_INFO = obj({ id: str, topic: str, retentionDays: i32, lastSeq: i32, createdBy: str, createdAt: str, archivedAt: opt(str), archivedBy: opt(str) });
const ROOM_ENTRY = obj({ room: ROOM_INFO, member: bit, joined: bit, people: i32, agents: i32, peopleOnline: i32, agentsOnline: i32, lastVisibleAt: opt(str),
  readSeq: opt(i32), unread: opt(i32), unreadDirect: opt(i32) });
const MESSAGE = obj({ room: str, seq: i32, kind: enumOf(MessageKind_values), actor: str, sender: opt(str), senderKind: opt(enumOf(ParticipantKind_values)),
  agent: opt(AGENT_INFO), event: opt(enumOf(SystemEvent_values)), to: lst(str), body: str, replyTo: opt(i32), createdAt: str });
const POST_RESULT = obj({ seq: i32, createdAt: str, recipients: lst(obj({ handle: str, outlook: enumOf(Outlook_values) })), replayed: bit });

/** The shape of the result of every operation. */
export const RESULT_SHAPES: Readonly<Record<Operation, Shape>> = {
  versions: VERSION_INFO,
  health: ACK,
  whoami: obj({ userId: str, userType: str, displayName: str, tokenId: str, browser: bit, actor: str, admin: bit, versions: VERSION_INFO, limits: LIMITS }),
  rooms: obj({ rooms: lst(ROOM_ENTRY) }),
  capabilities: obj({ modes: lst(enumOf(SearchMode_values)), directModes: lst(enumOf(SearchMode_values)) }),
  attach: obj({ room: ROOM_INFO, participant: PARTICIPANT, cursor: i32, roster: lst(PARTICIPANT) }),
  detach: ACK,
  post: POST_RESULT,
  pull: obj({ messages: lst(MESSAGE), omitted: i32, next: i32 }),
  join: obj({ room: ROOM_INFO, participant: PARTICIPANT, readSeq: i32, roster: lst(PARTICIPANT) }),
  leave: ACK,
  say: POST_RESULT,
  readMark: obj({ room: str, readSeq: i32 }),
  history: obj({ messages: lst(MESSAGE), head: i32, next: i32 }),
  roster: obj({ room: ROOM_INFO, participants: lst(PARTICIPANT) }),
  archive: obj({ room: ROOM_INFO }),
  search: obj({ hits: lst(obj({ message: MESSAGE, chunkStart: i32, chunkEnd: i32, score: f64 })), mode: enumOf(SearchMode_values), countScope: str,
    total: i64, rankingLimit: opt(i32), pending: i64 }),
};
