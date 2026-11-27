/**
 * The Blabber client contract: one method per route of wire contract 0.1.0
 * (`blabber/models/current.baboon`), in the generated DTO classes. The HTTP
 * implementation and the in-memory test implementation both satisfy
 * `tests/client-contract.ts`.
 */
import type { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import type { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import type { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import type { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import type { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import type { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import type { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import type { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import type { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import type { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";

/** The contract version this client speaks. */
export const PROTOCOL_VERSION = "0.1.0";
/** `harness` of every participant this extension attaches, and the prefix of its session keys. */
export const HARNESS = "pi";

export function sessionKeyFor(sessionId: string): string {
  return `${HARNESS}:${sessionId}`;
}

/** Codes this client produces itself; every other code is the server's (`Failure.code`). */
export const CLIENT_CODE = {
  /** The request did not complete: connection failure, interrupted body, or the client deadline. */
  network: "network",
  /** The caller's signal ended the request. */
  aborted: "aborted",
  /** A response that is not the contract's JSON. */
  invalidResponse: "invalid-response",
  /** A redirect; credentials and bodies are never forwarded. */
  redirectRefused: "redirect-refused",
  /** The configured token (file) is unreadable or malformed. */
  invalidCredential: "invalid-credential",
  /** `GET /api/versions` does not list this client's version. */
  versionMismatch: "version-mismatch",
  /** The token read for a request of the membership is not the one its last attach used; nothing was sent. */
  credentialChanged: "credential-changed",
} as const;

/** The routes that carry the token; the version check carries none. */
export type AuthenticatedOperation = "attach" | "detach" | "post" | "pull" | "history" | "roster";

/** What a token is read for: one request of one operation. */
export interface TokenUse {
  operation: AuthenticatedOperation;
  request: object;
}

export class BlabberFailure extends Error {
  readonly code: string;
  /** The server's (or client's) message without the code. */
  readonly detail: string;
  /** HTTP status when a response was received. */
  readonly status: number | null;
  /** `Retry-After` of the response in milliseconds, when it was given in seconds. */
  readonly retryAfterMs: number | null;

  constructor(code: string, detail: string, status: number | null, retryAfterMs: number | null) {
    super(`${code}: ${detail}`);
    this.name = "BlabberFailure";
    this.code = code;
    this.detail = detail;
    this.status = status;
    this.retryAfterMs = retryAfterMs;
  }
}

export function clientFailure(code: string, detail: string): BlabberFailure {
  return new BlabberFailure(code, detail, null, null);
}

export interface BlabberClient {
  /** `GET /api/versions`; needs no credentials. */
  versions(signal: AbortSignal): Promise<VersionInfo>;
  attach(request: AttachRequest, signal: AbortSignal): Promise<AttachResult>;
  detach(request: DetachRequest, signal: AbortSignal): Promise<Ack>;
  post(request: PostRequest, signal: AbortSignal): Promise<PostResult>;
  /** Long poll: settles when a message arrives, `waitMs` passes, or `signal` aborts (`aborted`). */
  pull(request: PullRequest, signal: AbortSignal): Promise<PullResult>;
  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult>;
  roster(request: RosterRequest, signal: AbortSignal): Promise<RosterResult>;
}

/**
 * An attach result must answer its request before its cursor becomes a
 * checkpoint and before anything is pulled under it: the requested room, the
 * requested nick under a handle of its owner, the requested acceptance
 * policy, and a cursor that is not beyond that room's head.
 */
export function requireCoherentAttach(request: AttachRequest, result: AttachResult): void {
  const refuse = (detail: string): never => {
    throw clientFailure(CLIENT_CODE.invalidResponse, `the attach result ${detail}`);
  };
  const participant = result.participant;
  if (result.room.id !== request.room) refuse("is for another room");
  if (participant.nick !== request.nick) refuse("is for another participant");
  // The owner part of the handle is the account the server authenticated; a checkpoint belongs to it.
  if (participant.owner === "" || participant.handle !== `${participant.owner}/${participant.nick}`) refuse("has a handle that is not its owner's");
  if (participant.accept !== request.accept) refuse("does not confirm the requested acceptance policy");
  if (result.cursor > result.room.lastSeq) refuse("has a cursor beyond the head of its room");
}

/**
 * A pull result must answer its request: messages of the requested room, in
 * strictly ascending order above `after`, none beyond `next`, at most `limit`
 * of them, and a count of left-out messages only on a full result. `next` may
 * pass messages that were left out or are not visible.
 */
export function requireCoherentPull(request: PullRequest, result: PullResult): void {
  const refuse = (detail: string): never => {
    throw clientFailure(CLIENT_CODE.invalidResponse, `the pull result ${detail}`);
  };
  if (result.next < request.after) refuse("moves the cursor backwards");
  if (result.messages.length > request.limit) refuse("holds more messages than were asked for");
  // A truncated result is the newest `limit` messages; the ones left out lie between `after` and the first of them.
  if (result.omitted > 0) {
    const first = result.messages[0];
    if (first === undefined || result.messages.length !== request.limit) refuse("counts messages as left out without being full");
    else if (first.seq - request.after - 1 < result.omitted) refuse("counts more messages as left out than fit below its first one");
  }
  let previous = request.after;
  for (const message of result.messages) {
    if (message.room !== request.room) refuse("holds a message of another room");
    if (message.seq <= previous) refuse("holds a message at or below the acknowledged sequence, or out of order");
    if (message.seq > result.next) refuse("holds a message beyond its own cursor");
    previous = message.seq;
  }
}

/** A history result must answer its request: the requested room, ascending, below `before`, at most `limit`. */
export function requireCoherentHistory(request: HistoryRequest, result: HistoryResult): void {
  const refuse = (detail: string): never => {
    throw clientFailure(CLIENT_CODE.invalidResponse, `the history result ${detail}`);
  };
  if (result.messages.length > request.limit) refuse("holds more messages than were asked for");
  let previous = -1;
  for (const message of result.messages) {
    if (message.room !== request.room) refuse("holds a message of another room");
    if (message.seq <= previous) refuse("is not in ascending order");
    if (request.before !== undefined && message.seq >= request.before) refuse("holds a message at or above the requested bound");
    previous = message.seq;
  }
}

const VERSION_PATTERN = /^[0-9A-Za-z.+-]{1,32}$/;

/** Fails with `version-mismatch` unless the server lists this client's contract version. */
export async function requireSupportedVersion(client: BlabberClient, signal: AbortSignal): Promise<void> {
  const info = await client.versions(signal);
  if (!info.supported.includes(PROTOCOL_VERSION)) {
    const listed = info.supported.map((version) => (VERSION_PATTERN.test(version) ? version : "?")).join(", ");
    throw clientFailure(CLIENT_CODE.versionMismatch, `the server does not support contract ${PROTOCOL_VERSION} (it supports ${listed || "none"})`);
  }
}
