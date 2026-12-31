/** The routes of contract 0.2.0 that a browser session uses (blabber/README.md, "API"). */
import type { BaboonBinCodec, BaboonJsonCodec } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { ArchiveResult } from "@ponygirls/blabber-api/blabber/api/ArchiveResult.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { JoinResult } from "@ponygirls/blabber-api/blabber/api/JoinResult.js";
import { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { MarkReadResult } from "@ponygirls/blabber-api/blabber/api/MarkReadResult.js";
import { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { RoomsResult } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";

/** The contract version this page speaks; sent as `X-Blabber-Version` and looked for in `VersionInfo.supported`. */
export const PROTOCOL_VERSION = "0.2.0";

/** The generated type supplies the wire codec and a local projection for the shared domain checks. */
export interface Answer<T> {
  binCodec(): BaboonBinCodec<T>;
  jsonCodec(): BaboonJsonCodec<T>;
}

/** Request and result of each route; `undefined` is the request of a `GET`. */
export interface Routes {
  versions: [undefined, VersionInfo];
  whoami: [undefined, Identity];
  rooms: [undefined, RoomsResult];
  history: [HistoryRequest, HistoryResult];
  roster: [RosterRequest, RosterResult];
  join: [JoinRequest, JoinResult];
  leave: [LeaveRequest, Ack];
  say: [SayRequest, PostResult];
  readMark: [MarkReadRequest, MarkReadResult];
  detach: [DetachRequest, Ack];
  archive: [ArchiveRequest, ArchiveResult];
  search: [SearchRequest, SearchResult];
  capabilities: [undefined, SearchCapabilities];
}
export type RouteName = keyof Routes;
export type RequestOf<K extends RouteName> = Routes[K][0];
export type ResultOf<K extends RouteName> = Routes[K][1];

export interface Route<K extends RouteName> {
  method: "GET" | "POST";
  path: string;
  /** `null` for a `GET`. */
  request: BaboonBinCodec<RequestOf<K>> | null;
  result: Answer<ResultOf<K>>;
  /** Whether a browser session's request names its account (`X-Account-Actor`): every route but versions and whoami. */
  actor: boolean;
}

export const ROUTES: { readonly [K in RouteName]: Route<K> } = {
  versions: { method: "GET", path: "/api/versions", request: null, result: VersionInfo, actor: false },
  whoami: { method: "GET", path: "/api/v1/whoami", request: null, result: Identity, actor: false },
  rooms: { method: "GET", path: "/api/v1/rooms", request: null, result: RoomsResult, actor: true },
  history: { method: "POST", path: "/api/v1/history", request: HistoryRequest.binCodec(), result: HistoryResult, actor: true },
  roster: { method: "POST", path: "/api/v1/roster", request: RosterRequest.binCodec(), result: RosterResult, actor: true },
  join: { method: "POST", path: "/api/v1/join", request: JoinRequest.binCodec(), result: JoinResult, actor: true },
  leave: { method: "POST", path: "/api/v1/leave", request: LeaveRequest.binCodec(), result: Ack, actor: true },
  say: { method: "POST", path: "/api/v1/say", request: SayRequest.binCodec(), result: PostResult, actor: true },
  readMark: { method: "POST", path: "/api/v1/read-mark", request: MarkReadRequest.binCodec(), result: MarkReadResult, actor: true },
  detach: { method: "POST", path: "/api/v1/detach", request: DetachRequest.binCodec(), result: Ack, actor: true },
  archive: { method: "POST", path: "/api/v1/archive", request: ArchiveRequest.binCodec(), result: ArchiveResult, actor: true },
  search: { method: "POST", path: "/api/v1/search", request: SearchRequest.binCodec(), result: SearchResult, actor: true },
  capabilities: { method: "GET", path: "/api/v1/capabilities", request: null, result: SearchCapabilities, actor: true },
};

export const LIVE_PATH = "/api/v1/live";
