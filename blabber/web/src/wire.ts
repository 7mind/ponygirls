/**
 * The routes of contract 0.2.0 that a browser session uses (blabber/README.md, "API"), with the generated DTOs and their
 * codecs. A request body is the exact encoding of its DTO: the generated codec writes every member (an absent optional
 * as null), which `JSON.stringify` of a DTO object would not.
 */
import { BaboonCodecContext } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { type Ack, Ack_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { type ArchiveRequest, ArchiveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { type ArchiveResult, ArchiveResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/ArchiveResult.js";
import { type DetachRequest, DetachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Failure_JsonCodec, type Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { type HistoryRequest, HistoryRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { type HistoryResult, HistoryResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { type Identity, Identity_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { type JoinRequest, JoinRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { type JoinResult, JoinResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/JoinResult.js";
import { type LeaveRequest, LeaveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { type MarkReadRequest, MarkReadRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { type MarkReadResult, MarkReadResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/MarkReadResult.js";
import { type PostResult, PostResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { type RoomsResult, RoomsResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import { type RosterRequest, RosterRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { type RosterResult, RosterResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { type SayRequest, SayRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { type SearchCapabilities, SearchCapabilities_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { type SearchRequest, SearchRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { type SearchResult, SearchResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { type VersionInfo, VersionInfo_JsonCodec } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";

export type { Failure };
export const CODEC_CONTEXT = BaboonCodecContext.Default;
/** The contract version this page speaks; sent as `X-Blabber-Version` and looked for in `VersionInfo.supported`. */
export const PROTOCOL_VERSION = "0.2.0";
export const FAILURE_CODEC = Failure_JsonCodec.instance;

export interface Codec<T> {
  encode(ctx: BaboonCodecContext, value: T): unknown;
  decode(ctx: BaboonCodecContext, json: unknown): T;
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
  request: Codec<RequestOf<K>> | null;
  result: Codec<ResultOf<K>>;
  /** Whether a browser session's request names its account (`X-Account-Actor`): every route but versions and whoami. */
  actor: boolean;
}

export const ROUTES: { readonly [K in RouteName]: Route<K> } = {
  versions: { method: "GET", path: "/api/versions", request: null, result: VersionInfo_JsonCodec.instance, actor: false },
  whoami: { method: "GET", path: "/api/v1/whoami", request: null, result: Identity_JsonCodec.instance, actor: false },
  rooms: { method: "GET", path: "/api/v1/rooms", request: null, result: RoomsResult_JsonCodec.instance, actor: true },
  history: { method: "POST", path: "/api/v1/history", request: HistoryRequest_JsonCodec.instance, result: HistoryResult_JsonCodec.instance, actor: true },
  roster: { method: "POST", path: "/api/v1/roster", request: RosterRequest_JsonCodec.instance, result: RosterResult_JsonCodec.instance, actor: true },
  join: { method: "POST", path: "/api/v1/join", request: JoinRequest_JsonCodec.instance, result: JoinResult_JsonCodec.instance, actor: true },
  leave: { method: "POST", path: "/api/v1/leave", request: LeaveRequest_JsonCodec.instance, result: Ack_JsonCodec.instance, actor: true },
  say: { method: "POST", path: "/api/v1/say", request: SayRequest_JsonCodec.instance, result: PostResult_JsonCodec.instance, actor: true },
  readMark: { method: "POST", path: "/api/v1/read-mark", request: MarkReadRequest_JsonCodec.instance, result: MarkReadResult_JsonCodec.instance, actor: true },
  detach: { method: "POST", path: "/api/v1/detach", request: DetachRequest_JsonCodec.instance, result: Ack_JsonCodec.instance, actor: true },
  archive: { method: "POST", path: "/api/v1/archive", request: ArchiveRequest_JsonCodec.instance, result: ArchiveResult_JsonCodec.instance, actor: true },
  search: { method: "POST", path: "/api/v1/search", request: SearchRequest_JsonCodec.instance, result: SearchResult_JsonCodec.instance, actor: true },
  capabilities: { method: "GET", path: "/api/v1/capabilities", request: null, result: SearchCapabilities_JsonCodec.instance, actor: true },
};

export const LIVE_PATH = "/api/v1/live";
