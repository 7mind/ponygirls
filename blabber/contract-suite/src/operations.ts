/**
 * Every route of contract 0.2.0 (design, section 7.1) as one table: its method and path, the DTOs of its request and
 * result, and their codecs. The HTTP clients, the in-memory service and the bridge all read it.
 */
import { BaboonCodecContext } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { type Ack, Ack_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { type ArchiveRequest, ArchiveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { type ArchiveResult, ArchiveResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/ArchiveResult.js";
import { type AttachRequest, AttachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { type AttachResult, AttachResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { type DetachRequest, DetachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { type HistoryRequest, HistoryRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { type HistoryResult, HistoryResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { type Identity, Identity_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { type JoinRequest, JoinRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { type JoinResult, JoinResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/JoinResult.js";
import { type LeaveRequest, LeaveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { type MarkReadRequest, MarkReadRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { type MarkReadResult, MarkReadResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/MarkReadResult.js";
import { type PostRequest, PostRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { type PostResult, PostResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { type PullRequest, PullRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { type PullResult, PullResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { type RoomsResult, RoomsResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import { type RosterRequest, RosterRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { type RosterResult, RosterResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { type SayRequest, SayRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { type SearchCapabilities, SearchCapabilities_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { type SearchRequest, SearchRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { type SearchResult, SearchResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { type VersionInfo, VersionInfo_JsonCodec } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";

import { type Shape, SHAPES } from "../../api-shapes/shapes.ts";

export const CODEC_CONTEXT = BaboonCodecContext.Default;

export interface Codec<T> {
  encode(ctx: BaboonCodecContext, value: T): unknown;
  decode(ctx: BaboonCodecContext, json: unknown): T;
}

/** Request and result of each operation; `undefined` is the request of a `GET`. */
export interface OperationTypes {
  versions: [undefined, VersionInfo];
  health: [undefined, Ack];
  whoami: [undefined, Identity];
  rooms: [undefined, RoomsResult];
  capabilities: [undefined, SearchCapabilities];
  attach: [AttachRequest, AttachResult];
  detach: [DetachRequest, Ack];
  post: [PostRequest, PostResult];
  pull: [PullRequest, PullResult];
  join: [JoinRequest, JoinResult];
  leave: [LeaveRequest, Ack];
  say: [SayRequest, PostResult];
  readMark: [MarkReadRequest, MarkReadResult];
  history: [HistoryRequest, HistoryResult];
  roster: [RosterRequest, RosterResult];
  archive: [ArchiveRequest, ArchiveResult];
  search: [SearchRequest, SearchResult];
}
export type Operation = keyof OperationTypes;
export type RequestOf<K extends Operation> = OperationTypes[K][0];
export type ResultOf<K extends Operation> = OperationTypes[K][1];

export interface Route<K extends Operation> {
  method: "GET" | "POST";
  path: string;
  /** `null` for a `GET`, which has no body. */
  request: Codec<RequestOf<K>> | null;
  result: Codec<ResultOf<K>>;
}

export const OPERATIONS: { readonly [K in Operation]: Route<K> } = {
  versions: { method: "GET", path: "/api/versions", request: null, result: VersionInfo_JsonCodec.instance },
  health: { method: "GET", path: "/api/v1/health", request: null, result: Ack_JsonCodec.instance },
  whoami: { method: "GET", path: "/api/v1/whoami", request: null, result: Identity_JsonCodec.instance },
  rooms: { method: "GET", path: "/api/v1/rooms", request: null, result: RoomsResult_JsonCodec.instance },
  capabilities: { method: "GET", path: "/api/v1/capabilities", request: null, result: SearchCapabilities_JsonCodec.instance },
  attach: { method: "POST", path: "/api/v1/attach", request: AttachRequest_JsonCodec.instance, result: AttachResult_JsonCodec.instance },
  detach: { method: "POST", path: "/api/v1/detach", request: DetachRequest_JsonCodec.instance, result: Ack_JsonCodec.instance },
  post: { method: "POST", path: "/api/v1/post", request: PostRequest_JsonCodec.instance, result: PostResult_JsonCodec.instance },
  pull: { method: "POST", path: "/api/v1/pull", request: PullRequest_JsonCodec.instance, result: PullResult_JsonCodec.instance },
  join: { method: "POST", path: "/api/v1/join", request: JoinRequest_JsonCodec.instance, result: JoinResult_JsonCodec.instance },
  leave: { method: "POST", path: "/api/v1/leave", request: LeaveRequest_JsonCodec.instance, result: Ack_JsonCodec.instance },
  say: { method: "POST", path: "/api/v1/say", request: SayRequest_JsonCodec.instance, result: PostResult_JsonCodec.instance },
  readMark: { method: "POST", path: "/api/v1/read-mark", request: MarkReadRequest_JsonCodec.instance, result: MarkReadResult_JsonCodec.instance },
  history: { method: "POST", path: "/api/v1/history", request: HistoryRequest_JsonCodec.instance, result: HistoryResult_JsonCodec.instance },
  roster: { method: "POST", path: "/api/v1/roster", request: RosterRequest_JsonCodec.instance, result: RosterResult_JsonCodec.instance },
  archive: { method: "POST", path: "/api/v1/archive", request: ArchiveRequest_JsonCodec.instance, result: ArchiveResult_JsonCodec.instance },
  search: { method: "POST", path: "/api/v1/search", request: SearchRequest_JsonCodec.instance, result: SearchResult_JsonCodec.instance },
};

export const OPERATION_NAMES = Object.keys(OPERATIONS) as Operation[];

/** The exact shape of the result of every operation (`blabber/api-shapes`), read before the generated decoder. */
export const RESULT_SHAPES: Readonly<Record<Operation, Shape>> = {
  versions: SHAPES.VersionInfo, health: SHAPES.Ack, whoami: SHAPES.Identity, rooms: SHAPES.RoomsResult, capabilities: SHAPES.SearchCapabilities,
  attach: SHAPES.AttachResult, detach: SHAPES.Ack, post: SHAPES.PostResult, pull: SHAPES.PullResult, join: SHAPES.JoinResult, leave: SHAPES.Ack,
  say: SHAPES.PostResult, readMark: SHAPES.MarkReadResult, history: SHAPES.HistoryResult, roster: SHAPES.RosterResult, archive: SHAPES.ArchiveResult,
  search: SHAPES.SearchResult,
};

/** A value that shares nothing with `value`: its wire encoding decoded again. */
export function detached<T>(codec: Codec<T>, value: T): T {
  return codec.decode(CODEC_CONTEXT, JSON.parse(JSON.stringify(codec.encode(CODEC_CONTEXT, value))));
}
