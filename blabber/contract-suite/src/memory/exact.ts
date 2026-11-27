/**
 * Exact request validation of the bridge, as the server does it (`blabber/README.md`, "API"; the pilot's
 * `http/Wire.scala`): a request must be the exact encoding of its DTO. Every member is present, an absent optional
 * value is `null`, numbers are 32-bit integers, enum values are their names, and no other member is accepted. The
 * generated TypeScript decoder checks none of this, so each request type has a shape here.
 */
import { Accept_values } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity_values } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { SearchMode_values } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { Operation } from "../operations.ts";

type Shape =
  | { kind: "str" }
  | { kind: "i32" }
  | { kind: "bit" }
  | { kind: "enum"; values: readonly string[] }
  | { kind: "opt"; of: Shape }
  | { kind: "lst"; of: Shape }
  | { kind: "obj"; members: Readonly<Record<string, Shape>> };

const str: Shape = { kind: "str" };
const i32: Shape = { kind: "i32" };
const bit: Shape = { kind: "bit" };
const enumOf = (values: readonly string[]): Shape => ({ kind: "enum", values });
const opt = (of: Shape): Shape => ({ kind: "opt", of });
const lst = (of: Shape): Shape => ({ kind: "lst", of });
const obj = (members: Record<string, Shape>): Shape => ({ kind: "obj", members });

const I32_MIN = -(2 ** 31);
const I32_MAX = 2 ** 31 - 1;

const AGENT_INFO = obj({ username: str, hostname: str, harness: str, sessionId: str, model: str, effort: str });

/** The shape of the body of every `POST` route. */
export const REQUEST_SHAPES: Partial<Readonly<Record<Operation, Shape>>> = {
  attach: obj({ room: str, sessionKey: str, agent: AGENT_INFO, nick: str, about: str, accept: enumOf(Accept_values), topic: opt(str) }),
  detach: obj({ room: str, sessionKey: opt(str), handle: opt(str) }),
  post: obj({ room: str, sessionKey: str, to: lst(str), body: str, replyTo: opt(i32), requestId: str }),
  pull: obj({ room: str, sessionKey: str, after: i32, limit: i32, waitMs: i32, activity: enumOf(Activity_values) }),
  join: obj({ room: str, about: str, topic: opt(str) }),
  leave: obj({ room: str }),
  say: obj({ room: str, to: lst(str), body: str, replyTo: opt(i32), requestId: str }),
  readMark: obj({ room: str, seq: i32 }),
  history: obj({ room: str, before: opt(i32), after: opt(i32), limit: i32, othersDirect: bit }),
  roster: obj({ room: str }),
  archive: obj({ room: str, archived: bit }),
  search: obj({ query: str, mode: enumOf(SearchMode_values), room: opt(str), direct: opt(bit), sender: opt(str), includeArchived: bit, othersDirect: bit, offset: i32, limit: i32 }),
};

/** Whether `value` is exactly of `shape`. */
export function conforms(shape: Shape, value: unknown): boolean {
  switch (shape.kind) {
    case "str":
      return typeof value === "string";
    case "i32":
      return typeof value === "number" && Number.isInteger(value) && value >= I32_MIN && value <= I32_MAX;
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
