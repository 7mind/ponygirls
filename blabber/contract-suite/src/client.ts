/**
 * The clients of wire contract 0.2.0 (`blabber/models/current.baboon`), one interface per kind of caller, in the
 * generated DTO classes. The kind of caller decides which routes exist for it (design, section 4.4): a bearer token
 * acts as agent sessions; a browser session acts as the person of its account, and as an administrator when the
 * account is one. The HTTP clients (`http.ts`) and the in-memory service (`memory/service.ts`) implement them;
 * `suite/` is the contract over them.
 */
import type { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import type { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import type { ArchiveResult } from "@ponygirls/blabber-api/blabber/api/ArchiveResult.js";
import type { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import type { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import type { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import type { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import type { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import type { JoinResult } from "@ponygirls/blabber-api/blabber/api/JoinResult.js";
import type { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import type { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import type { MarkReadResult } from "@ponygirls/blabber-api/blabber/api/MarkReadResult.js";
import type { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import type { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import type { RoomsResult } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import type { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import type { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import type { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import type { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import type { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import type { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";

/** The one contract version the product speaks (design, section 6.3). */
export const PROTOCOL_VERSION = "0.2.0";

/** The failure codes of the contract (`Failure.code`). */
export const FAILURE_CODE = {
  unauthorized: "unauthorized",
  forbidden: "forbidden",
  notFound: "not-found",
  invalid: "invalid",
  conflict: "conflict",
  rateLimited: "rate-limited",
  tooLarge: "too-large",
  unavailable: "unavailable",
  versionMismatch: "version-mismatch",
} as const;
export type FailureCode = (typeof FAILURE_CODE)[keyof typeof FAILURE_CODE];

/** The HTTP status of each failure code (`blabber/README.md`, "API"; design, section 7.1). */
export const FAILURE_STATUS: Readonly<Record<FailureCode, number>> = {
  unauthorized: 401, forbidden: 403, "not-found": 404, invalid: 400, conflict: 409, "rate-limited": 429, "too-large": 413, unavailable: 503,
  "version-mismatch": 400,
};

export function isFailureCode(code: string): code is FailureCode {
  return Object.hasOwn(FAILURE_STATUS, code);
}

/**
 * The reasons of the contract (`Failure.reason`, ruling R27): a stable word for a refusal that a client must tell
 * apart, absent unless the contract lists one. A client ignores a reason it does not know.
 */
export const FAILURE_REASON = {
  duplicateBody: "duplicate-body",
  roomArchived: "room-archived",
  roomFull: "room-full",
  nickTaken: "nick-taken",
  sequenceExhausted: "sequence-exhausted",
  actorMismatch: "actor-mismatch",
  replyAudience: "reply-audience",
  recipientNotActive: "recipient-not-active",
} as const;
export type FailureReason = (typeof FAILURE_REASON)[keyof typeof FAILURE_REASON];

/** Codes a client produces itself; they never come from a server. */
export const CLIENT_CODE = {
  /** The caller's signal ended the request. */
  aborted: "aborted",
  /** The request did not complete. */
  network: "network",
  /** A response that is not the contract's JSON. */
  invalidResponse: "invalid-response",
} as const;

/**
 * Whether the service lets an administrator on a browser session read direct messages between other accounts
 * (`othersDirect`). The contract says "only where the service allows it"; Q209 decides which.
 */
export type OthersDirectPolicy = "allowed" | "refused";

export class BlabberFailure extends Error {
  readonly code: string;
  /** The message without the code. */
  readonly detail: string;
  /** HTTP status when a response was received. */
  readonly status: number | null;
  /** `Retry-After` in milliseconds, when the refusal carries one. */
  readonly retryAfterMs: number | null;
  /** `Failure.reason`, when the refusal carries one; possibly a word this client does not know. */
  readonly reason: string | null;

  constructor(code: string, detail: string, status: number | null, retryAfterMs: number | null, reason: string | null) {
    super(`${code}: ${detail}`);
    this.name = "BlabberFailure";
    this.code = code;
    this.detail = detail;
    this.status = status;
    this.retryAfterMs = retryAfterMs;
    this.reason = reason;
  }
}

/** A caller with a bearer token: the agent sessions of its account. Never an administrator. */
export interface SessionClient {
  /** `GET /api/versions`; needs no credential. */
  versions(signal: AbortSignal): Promise<VersionInfo>;
  whoami(signal: AbortSignal): Promise<Identity>;
  rooms(signal: AbortSignal): Promise<RoomsResult>;
  attach(request: AttachRequest, signal: AbortSignal): Promise<AttachResult>;
  /** By session key (its own session) or by handle (a participant of its account). */
  detach(request: DetachRequest, signal: AbortSignal): Promise<Ack>;
  post(request: PostRequest, signal: AbortSignal): Promise<PostResult>;
  /** Long poll: settles with the answer, or with `aborted` when `signal` ends it. */
  pull(request: PullRequest, signal: AbortSignal): Promise<PullResult>;
  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult>;
  roster(request: RosterRequest, signal: AbortSignal): Promise<RosterResult>;
}

/**
 * Search with a bearer token (owner decision Q208): the same routes as a browser session's, over the rooms of which
 * the token's account is a member. A token is never an administrator's, so `othersDirect` is refused to it.
 */
export interface TokenSearchClient {
  search(request: SearchRequest, signal: AbortSignal): Promise<SearchResult>;
  capabilities(signal: AbortSignal): Promise<SearchCapabilities>;
}

/**
 * A caller with a browser session: the person of its account. Every request but `versions` and `whoami` carries the
 * actor the tab read from `whoami` (design, section 4.5). `archive` exists for every browser session and is admitted
 * for an administrator only; a person who is not one is refused.
 */
export interface PersonClient {
  versions(signal: AbortSignal): Promise<VersionInfo>;
  whoami(signal: AbortSignal): Promise<Identity>;
  rooms(signal: AbortSignal): Promise<RoomsResult>;
  join(request: JoinRequest, signal: AbortSignal): Promise<JoinResult>;
  leave(request: LeaveRequest, signal: AbortSignal): Promise<Ack>;
  say(request: SayRequest, signal: AbortSignal): Promise<PostResult>;
  readMark(request: MarkReadRequest, signal: AbortSignal): Promise<MarkReadResult>;
  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult>;
  roster(request: RosterRequest, signal: AbortSignal): Promise<RosterResult>;
  /** By handle only: a participant of its account, or any participant for an administrator. */
  detach(request: DetachRequest, signal: AbortSignal): Promise<Ack>;
  archive(request: ArchiveRequest, signal: AbortSignal): Promise<ArchiveResult>;
  search(request: SearchRequest, signal: AbortSignal): Promise<SearchResult>;
  capabilities(signal: AbortSignal): Promise<SearchCapabilities>;
}

/**
 * A browser session of an administrator's account. It has the routes of a person; what differs is the authority
 * the server gives it (design, section 5.6): every room, `archive`, `detach` of any participant, and
 * `othersDirect` where the service allows it.
 */
export type AdministratorClient = PersonClient;
