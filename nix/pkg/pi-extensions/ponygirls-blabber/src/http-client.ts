/**
 * The HTTP implementation of the client contract: generated DTOs through the
 * generated JSON codecs, a bearer token, no redirects.
 *
 * The token is read for each request and held by no field, so a rotated file
 * is picked up and a failure keeps nothing. A response that repeats the token
 * is discarded whole: nothing of it reaches an error, a notice or the transcript.
 */
import { BaboonCodecContext } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Ack, Ack_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { AttachRequest, AttachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { AttachResult, AttachResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { DetachRequest, DetachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Failure_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryRequest, HistoryRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult, HistoryResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { PostRequest, PostRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PostResult, PostResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { PullRequest, PullRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { PullResult, PullResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { RosterRequest, RosterRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { RosterResult, RosterResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { VersionInfo, VersionInfo_JsonCodec } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, CLIENT_CODE, PROTOCOL_VERSION, clientFailure, type BlabberClient } from "./client.ts";
import { sanitizeLine } from "./framing.ts";
import { SettingsError } from "./settings.ts";
import type { Scheduler, Timing } from "./timing.ts";
import { isAck, isAttachResult, isFailure, isHistoryResult, isPostResult, isPullResult, isRosterResult, isVersionInfo, type Check } from "./wire.ts";

export const VERSION_HEADER = "X-Blabber-Version";
/** A pull of 50 bodies of 8 KiB is under half of this. */
const MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
const MAX_FAILURE_DETAIL_CHARS = 500;
/** The form of a failure code. */
const SERVER_CODE = /^[a-z][a-z0-9-]{0,63}$/;
/** Codes that only this client may produce: the poller and the tool act on them. */
const LOCAL_CODES: ReadonlySet<string> = new Set([CLIENT_CODE.network, CLIENT_CODE.aborted, CLIENT_CODE.redirectRefused, CLIENT_CODE.invalidCredential, CLIENT_CODE.invalidResponse]);
const MS_PER_SECOND = 1000;

export const ROUTES = {
  versions: "/api/versions",
  attach: "/api/v1/attach",
  detach: "/api/v1/detach",
  post: "/api/v1/post",
  pull: "/api/v1/pull",
  history: "/api/v1/history",
  roster: "/api/v1/roster",
} as const;

interface Codec<T> {
  encode(ctx: BaboonCodecContext, value: T): unknown;
  decode(ctx: BaboonCodecContext, json: unknown): T;
}

export interface HttpClientInit {
  /** Base URL without a trailing slash. */
  endpoint: string;
  /** Reads the token now. Throws `SettingsError` when it is unavailable. */
  readToken(): string;
  fetch: typeof fetch;
  timing: Timing;
  scheduler: Scheduler;
}

/** `Retry-After` in whole seconds; the date form is not interpreted. */
export function retryAfterMs(header: string | null): number | null {
  if (header === null || !/^\d{1,9}$/.test(header.trim())) return null;
  return Number(header.trim()) * MS_PER_SECOND;
}

/** The code of a failure response whose body is not a `Failure`. */
function codeOfStatus(status: number): string {
  if (status === 401) return "unauthorized";
  if (status === 403) return "forbidden";
  if (status === 429) return "rate-limited";
  if (status >= 500) return "unavailable";
  return CLIENT_CODE.invalidResponse;
}

export class HttpBlabberClient implements BlabberClient {
  private readonly init: HttpClientInit;

  constructor(init: HttpClientInit) {
    this.init = init;
  }

  versions(signal: AbortSignal): Promise<VersionInfo> {
    return this.request("GET", ROUTES.versions, undefined, false, this.init.timing.requestDeadlineMs, signal, isVersionInfo, VersionInfo_JsonCodec.instance);
  }

  attach(request: AttachRequest, signal: AbortSignal): Promise<AttachResult> {
    return this.call(ROUTES.attach, AttachRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isAttachResult, AttachResult_JsonCodec.instance);
  }

  detach(request: DetachRequest, signal: AbortSignal): Promise<Ack> {
    return this.call(ROUTES.detach, DetachRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isAck, Ack_JsonCodec.instance);
  }

  post(request: PostRequest, signal: AbortSignal): Promise<PostResult> {
    return this.call(ROUTES.post, PostRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isPostResult, PostResult_JsonCodec.instance);
  }

  pull(request: PullRequest, signal: AbortSignal): Promise<PullResult> {
    const deadline = request.waitMs + this.init.timing.pollDeadlineSlackMs;
    return this.call(ROUTES.pull, PullRequest_JsonCodec.instance, request, deadline, signal, isPullResult, PullResult_JsonCodec.instance);
  }

  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult> {
    return this.call(ROUTES.history, HistoryRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isHistoryResult, HistoryResult_JsonCodec.instance);
  }

  roster(request: RosterRequest, signal: AbortSignal): Promise<RosterResult> {
    return this.call(ROUTES.roster, RosterRequest_JsonCodec.instance, request, this.init.timing.requestDeadlineMs, signal, isRosterResult, RosterResult_JsonCodec.instance);
  }

  private call<Q, R>(path: string, requestCodec: Codec<Q>, request: Q, deadlineMs: number, signal: AbortSignal, check: Check, responseCodec: Codec<R>): Promise<R> {
    return this.request("POST", path, requestCodec.encode(BaboonCodecContext.Default, request), true, deadlineMs, signal, check, responseCodec);
  }

  private async request<R>(method: "GET" | "POST", path: string, body: unknown, authenticated: boolean, deadlineMs: number,
    signal: AbortSignal, check: Check, codec: Codec<R>): Promise<R> {
    if (signal.aborted) throw clientFailure(CLIENT_CODE.aborted, "the request was cancelled");
    // The token lives for this one exchange: it is read now and held by no field.
    let token: string | null = null;
    if (authenticated) {
      try {
        token = this.init.readToken();
      } catch (error) {
        if (error instanceof SettingsError) throw clientFailure(CLIENT_CODE.invalidCredential, error.detail);
        throw error;
      }
    }
    const headers: Record<string, string> = { Accept: "application/json", [VERSION_HEADER]: PROTOCOL_VERSION };
    if (method === "POST") headers["Content-Type"] = "application/json";
    if (token !== null) headers.Authorization = `Bearer ${token}`;
    const deadline = new AbortController();
    const timer = this.init.scheduler.setTimeout(() => deadline.abort(), deadlineMs);
    const interrupted = (): BlabberFailure => signal.aborted
      ? clientFailure(CLIENT_CODE.aborted, "the request was cancelled")
      : clientFailure(CLIENT_CODE.network, deadline.signal.aborted ? "no response before the deadline" : "the request failed");
    try {
      let response: Response;
      try {
        response = await this.init.fetch(`${this.init.endpoint}${path}`, {
          method, headers, redirect: "manual", signal: AbortSignal.any([signal, deadline.signal]),
          ...(method === "POST" ? { body: JSON.stringify(body) } : {}),
        });
      } catch {
        throw interrupted();
      }
      const status = response.status;
      if (status >= 300 && status < 400) {
        await response.body?.cancel();
        throw new BlabberFailure(CLIENT_CODE.redirectRefused, "the server answered with a redirect", status, null);
      }
      const content = await readContent(response);
      if (signal.aborted) throw interrupted();
      // Nothing of a response that repeats the credential is shown, stored or decoded.
      const reflected = token !== null && content.kind === "json" && repeats(content.value, token);
      if (!response.ok) throw failureOf(status, retryAfterMs(response.headers.get("retry-after")), content, reflected);
      if (content.kind === "interrupted") throw interrupted();
      if (content.kind === "oversized") throw new BlabberFailure(CLIENT_CODE.invalidResponse, "the response exceeds the size limit", status, null);
      if (reflected) throw new BlabberFailure(CLIENT_CODE.invalidResponse, "the response repeated the credential and was discarded", status, null);
      if (content.kind !== "json" || !check(content.value)) throw new BlabberFailure(CLIENT_CODE.invalidResponse, "the response does not match contract 0.1.0", status, null);
      return codec.decode(BaboonCodecContext.Default, content.value);
    } finally {
      this.init.scheduler.clearTimeout(timer);
    }
  }
}

type Content =
  | { kind: "json"; value: unknown }
  /** A body that is not JSON; nothing of it is used. */
  | { kind: "other" }
  | { kind: "oversized" }
  | { kind: "interrupted" };

async function readContent(response: Response): Promise<Content> {
  const declared = response.headers.get("content-length");
  try {
    if (declared !== null && /^\d+$/.test(declared) && Number(declared) > MAX_RESPONSE_BYTES) {
      await response.body?.cancel();
      return { kind: "oversized" };
    }
    if (response.body === null) return { kind: "other" };
    const reader = response.body.getReader();
    const chunks: Uint8Array[] = [];
    let size = 0;
    for (;;) {
      const part = await reader.read();
      if (part.done) break;
      size += part.value.length;
      if (size > MAX_RESPONSE_BYTES) {
        await reader.cancel();
        return { kind: "oversized" };
      }
      chunks.push(part.value);
    }
    const text = new TextDecoder("utf-8").decode(Buffer.concat(chunks));
    try {
      return { kind: "json", value: JSON.parse(text) };
    } catch {
      return { kind: "other" };
    }
  } catch {
    return { kind: "interrupted" };
  }
}

/** Whether the token occurs in any string or key of the response, with the JSON escapes resolved. */
function repeats(value: unknown, token: string): boolean {
  if (typeof value === "string") return value.includes(token);
  if (Array.isArray(value)) return value.some((item) => repeats(item, token));
  if (typeof value === "object" && value !== null) return Object.entries(value).some(([key, item]) => key.includes(token) || repeats(item, token));
  return false;
}

/**
 * The failure of a response that is not a success. Authentication is decided
 * by the status alone: 401 and 403 are `unauthorized` and `forbidden` whatever
 * the body says, and whether or not it can be read. The server's code and
 * message are used only when they are a well-formed `Failure` that does not
 * repeat the credential; the code must not pass for one this client produces.
 */
function failureOf(status: number, retryAfter: number | null, content: Content, reflected: boolean): BlabberFailure {
  const stated = content.kind === "json" && !reflected && isFailure(content.value)
    ? Failure_JsonCodec.instance.decode(BaboonCodecContext.Default, content.value)
    : null;
  const message = stated === null ? null : sanitizeLine(stated.message, MAX_FAILURE_DETAIL_CHARS);
  const code = stated !== null && SERVER_CODE.test(stated.code) && !LOCAL_CODES.has(stated.code) ? stated.code : null;
  if (status === 401) return new BlabberFailure("unauthorized", "the server rejected the token (HTTP 401)", status, retryAfter);
  if (status === 403) {
    const detail = message === null || message === "" ? "the server refused the request (HTTP 403)" : code === null || code === "forbidden" ? message : `${code}: ${message}`;
    return new BlabberFailure("forbidden", detail, status, retryAfter);
  }
  if (reflected) return new BlabberFailure(codeOfStatus(status), `HTTP ${status}; the failure response repeated the credential and was discarded`, status, retryAfter);
  if (code === null || message === null) return new BlabberFailure(codeOfStatus(status), `HTTP ${status} without a usable failure body`, status, retryAfter);
  return new BlabberFailure(code, message, status, retryAfter);
}
