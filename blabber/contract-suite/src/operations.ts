/**
 * Every route of contract 0.2.0 (design, section 7.1) as one table: its method and path, the DTOs of its request and
 * result, and their compact UEBA codecs. The HTTP clients, the in-memory service and the bridge all read it.
 */
import { type BaboonBinCodec, decodeUeba, encodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { ArchiveResult } from "@ponygirls/blabber-api/blabber/api/ArchiveResult.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { JoinResult } from "@ponygirls/blabber-api/blabber/api/JoinResult.js";
import { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { MarkReadResult } from "@ponygirls/blabber-api/blabber/api/MarkReadResult.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { RoomsResult } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, FAILURE_CODE } from "./client.ts";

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
  request: BaboonBinCodec<RequestOf<K>> | null;
  result: BaboonBinCodec<ResultOf<K>>;
}

export const OPERATIONS: { readonly [K in Operation]: Route<K> } = {
  versions: { method: "GET", path: "/api/versions", request: null, result: VersionInfo.binCodec() },
  health: { method: "GET", path: "/api/v1/health", request: null, result: Ack.binCodec() },
  whoami: { method: "GET", path: "/api/v1/whoami", request: null, result: Identity.binCodec() },
  rooms: { method: "GET", path: "/api/v1/rooms", request: null, result: RoomsResult.binCodec() },
  capabilities: { method: "GET", path: "/api/v1/capabilities", request: null, result: SearchCapabilities.binCodec() },
  attach: { method: "POST", path: "/api/v1/attach", request: AttachRequest.binCodec(), result: AttachResult.binCodec() },
  detach: { method: "POST", path: "/api/v1/detach", request: DetachRequest.binCodec(), result: Ack.binCodec() },
  post: { method: "POST", path: "/api/v1/post", request: PostRequest.binCodec(), result: PostResult.binCodec() },
  pull: { method: "POST", path: "/api/v1/pull", request: PullRequest.binCodec(), result: PullResult.binCodec() },
  join: { method: "POST", path: "/api/v1/join", request: JoinRequest.binCodec(), result: JoinResult.binCodec() },
  leave: { method: "POST", path: "/api/v1/leave", request: LeaveRequest.binCodec(), result: Ack.binCodec() },
  say: { method: "POST", path: "/api/v1/say", request: SayRequest.binCodec(), result: PostResult.binCodec() },
  readMark: { method: "POST", path: "/api/v1/read-mark", request: MarkReadRequest.binCodec(), result: MarkReadResult.binCodec() },
  history: { method: "POST", path: "/api/v1/history", request: HistoryRequest.binCodec(), result: HistoryResult.binCodec() },
  roster: { method: "POST", path: "/api/v1/roster", request: RosterRequest.binCodec(), result: RosterResult.binCodec() },
  archive: { method: "POST", path: "/api/v1/archive", request: ArchiveRequest.binCodec(), result: ArchiveResult.binCodec() },
  search: { method: "POST", path: "/api/v1/search", request: SearchRequest.binCodec(), result: SearchResult.binCodec() },
};

export const OPERATION_NAMES = Object.keys(OPERATIONS) as Operation[];

/** Invalid local values (such as a fractional i32) cannot be sent, even on the direct in-memory leg. */
export function encodeRequest<T>(codec: BaboonBinCodec<T>, value: T): Uint8Array<ArrayBuffer> {
  try {
    return encodeUeba(codec, value);
  } catch {
    throw new BlabberFailure(FAILURE_CODE.invalid, "invalid request value", null, null, null);
  }
}

/** A value that shares nothing with `value`: its wire encoding decoded again. */
export function detached<T>(codec: BaboonBinCodec<T>, value: T): T {
  return decodeUeba(codec, encodeUeba(codec, value));
}
