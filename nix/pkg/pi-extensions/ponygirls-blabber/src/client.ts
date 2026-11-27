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
} as const;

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

/** Fails with `version-mismatch` unless the server lists this client's contract version. */
export async function requireSupportedVersion(client: BlabberClient, signal: AbortSignal): Promise<void> {
  const info = await client.versions(signal);
  if (!info.supported.includes(PROTOCOL_VERSION)) {
    throw clientFailure(CLIENT_CODE.versionMismatch, `the server does not support contract ${PROTOCOL_VERSION} (it supports ${info.supported.join(", ") || "none"})`);
  }
}
