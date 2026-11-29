/**
 * Exact request validation of the bridge, as the server does it (`blabber/README.md`, "API"; the pilot's
 * `http/Wire.scala`): a request must be the exact encoding of its DTO. Every member is present, an absent optional
 * value is `null`, numbers are 32-bit integers, enum values are their names, and no other member is accepted. The
 * generated TypeScript decoder checks none of this, so each request type has a shape here (`blabber/api-shapes`).
 */
import { Accept_values } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity_values } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { SearchMode_values } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { Operation } from "../operations.ts";
import { bit, enumOf, i32, lst, obj, opt, type Shape, SHAPES, str } from "../../../api-shapes/shapes.ts";

/** The shape of the body of every `POST` route. */
export const REQUEST_SHAPES: Partial<Readonly<Record<Operation, Shape>>> = {
  attach: obj({ room: str, sessionKey: str, agent: SHAPES.AgentInfo, nick: str, about: str, accept: enumOf(Accept_values), topic: opt(str) }),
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
