/**
 * The HTTP implementation of the client contract: generated DTOs through the
 * generated UEBA codecs, a bearer token, no redirects.
 *
 * The token comes from `readToken` for each request and is held by no field
 * of the client; the caller decides where it comes from (the extension: the
 * token its membership was made with). A response that repeats the token
 * is discarded whole: nothing of it reaches an error, a notice or the transcript.
 */
import { type BaboonBinCodec, BaboonCodecContext, type BaboonJsonCodec, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, CLIENT_CODE, PROTOCOL_VERSION, clientFailure, type BlabberClient } from "./client.ts";
import { sanitizeLine } from "./framing.ts";
import { ENDPOINT_CARRIES_CREDENTIAL, endpointCarriesToken, SettingsError } from "./settings.ts";
import type { Scheduler, Timing } from "./timing.ts";
import { isAck, isAttachResult, isFailure, isHistoryResult, isIdentity, isPostResult, isPullResult, isRosterResult, isSearchCapabilities, isSearchResult, isVersionInfo, type Check } from "./wire.ts";

export const VERSION_HEADER = "X-Blabber-Version";
/** A pull of 50 bodies of 8 KiB is under half of this. */
const MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
const MAX_FAILURE_DETAIL_CHARS = 500;
/** The form of a failure code. */
const SERVER_CODE = /^[a-z][a-z0-9-]{0,63}$/;
/** The form of a failure reason (ruling R27); a reason of another form is dropped. */
const SERVER_REASON = /^[a-z][a-z0-9-]{0,63}$/;
/** Codes that only this client may produce: the poller and the tool act on them. */
const LOCAL_CODES: ReadonlySet<string> = new Set([CLIENT_CODE.network, CLIENT_CODE.aborted, CLIENT_CODE.redirectRefused, CLIENT_CODE.invalidCredential, CLIENT_CODE.invalidResponse, CLIENT_CODE.cursorNotOfRoom]);
const MS_PER_SECOND = 1000;

export const ROUTES = {
  versions: "/api/versions",
  whoami: "/api/v1/whoami",
  attach: "/api/v1/attach",
  detach: "/api/v1/detach",
  post: "/api/v1/post",
  pull: "/api/v1/pull",
  history: "/api/v1/history",
  roster: "/api/v1/roster",
  search: "/api/v1/search",
  capabilities: "/api/v1/capabilities",
} as const;

/** Scan all fields via the generated projection rather than depending on the DTO's private field layout. */
interface Answer<T> {
  binCodec(): BaboonBinCodec<T>;
  jsonCodec(): BaboonJsonCodec<T>;
}

export interface HttpClientInit {
  /** Base URL without a trailing slash. */
  endpoint: string;
  /** The token for the request now. Throws `SettingsError` when it is unavailable. */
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
    return this.request("GET", ROUTES.versions, undefined, false, this.init.timing.requestDeadlineMs, signal, isVersionInfo, VersionInfo);
  }

  whoami(signal: AbortSignal): Promise<Identity> {
    return this.request("GET", ROUTES.whoami, undefined, true, this.init.timing.requestDeadlineMs, signal, isIdentity, Identity);
  }

  attach(request: AttachRequest, signal: AbortSignal): Promise<AttachResult> {
    return this.call(ROUTES.attach, AttachRequest.binCodec(), request, this.init.timing.requestDeadlineMs, signal, isAttachResult, AttachResult);
  }

  detach(request: DetachRequest, signal: AbortSignal): Promise<Ack> {
    return this.call(ROUTES.detach, DetachRequest.binCodec(), request, this.init.timing.requestDeadlineMs, signal, isAck, Ack);
  }

  post(request: PostRequest, signal: AbortSignal): Promise<PostResult> {
    return this.call(ROUTES.post, PostRequest.binCodec(), request, this.init.timing.requestDeadlineMs, signal, isPostResult, PostResult);
  }

  pull(request: PullRequest, signal: AbortSignal): Promise<PullResult> {
    const deadline = request.waitMs + this.init.timing.pollDeadlineSlackMs;
    return this.call(ROUTES.pull, PullRequest.binCodec(), request, deadline, signal, isPullResult, PullResult);
  }

  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult> {
    return this.call(ROUTES.history, HistoryRequest.binCodec(), request, this.init.timing.requestDeadlineMs, signal, isHistoryResult, HistoryResult);
  }

  roster(request: RosterRequest, signal: AbortSignal): Promise<RosterResult> {
    return this.call(ROUTES.roster, RosterRequest.binCodec(), request, this.init.timing.requestDeadlineMs, signal, isRosterResult, RosterResult);
  }

  search(request: SearchRequest, signal: AbortSignal): Promise<SearchResult> {
    return this.call(ROUTES.search, SearchRequest.binCodec(), request, this.init.timing.requestDeadlineMs, signal, isSearchResult, SearchResult);
  }

  capabilities(signal: AbortSignal): Promise<SearchCapabilities> {
    return this.request("GET", ROUTES.capabilities, undefined, true, this.init.timing.requestDeadlineMs, signal, isSearchCapabilities, SearchCapabilities);
  }

  private async call<Q, R>(path: string, requestCodec: BaboonBinCodec<Q>, request: Q, deadlineMs: number, signal: AbortSignal, check: Check, answer: Answer<R>): Promise<R> {
    let body: Uint8Array<ArrayBuffer>;
    try { body = encodeUeba(requestCodec, request); }
    catch { throw clientFailure("invalid", "the request cannot be encoded"); }
    return this.request("POST", path, body, true, deadlineMs, signal, check, answer);
  }

  private async request<R>(method: "GET" | "POST", path: string, body: Uint8Array<ArrayBuffer> | undefined, authenticated: boolean, deadlineMs: number,
    signal: AbortSignal, check: Check, answer: Answer<R>): Promise<R> {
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
      // The token may have changed since the settings were checked: nothing is sent to an address that carries it.
      if (endpointCarriesToken(this.init.endpoint, token)) throw clientFailure(CLIENT_CODE.invalidCredential, ENDPOINT_CARRIES_CREDENTIAL);
    }
    const headers: Record<string, string> = { Accept: UEBA_MEDIA_TYPE, [VERSION_HEADER]: PROTOCOL_VERSION };
    if (method === "POST") headers["Content-Type"] = UEBA_MEDIA_TYPE;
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
          method, headers, body, redirect: "manual", signal: AbortSignal.any([signal, deadline.signal]),
        });
      } catch {
        throw interrupted();
      }
      const status = response.status;
      if (status >= 300 && status < 400) {
        await response.body?.cancel();
        throw new BlabberFailure(CLIENT_CODE.redirectRefused, "the server answered with a redirect", status, null, null);
      }
      const content = await readContent(response);
      // 401 and 403 are answers, whatever happened to the body or the caller meanwhile: they are not withdrawn.
      if (status === 401 || status === 403) throw failureOf(status, retryAfterMs(response.headers.get("retry-after")), content, token);
      if (signal.aborted) throw interrupted();
      if (!response.ok) throw failureOf(status, retryAfterMs(response.headers.get("retry-after")), content, token);
      if (content.kind === "interrupted") throw interrupted();
      if (content.kind === "oversized") throw new BlabberFailure(CLIENT_CODE.invalidResponse, "the response exceeds the size limit", status, null, null);
      const invalid = () => new BlabberFailure(CLIENT_CODE.invalidResponse, `the response does not match contract ${PROTOCOL_VERSION}`, status, null, null);
      if (content.kind !== "ueba") throw invalid();
      let value: R;
      let fields: unknown;
      try {
        value = decodeUeba(answer.binCodec(), content.bytes);
        fields = answer.jsonCodec().encode(BaboonCodecContext.Default, value);
      } catch { throw invalid(); }
      // Nothing of a response that repeats the credential is shown or stored.
      if (token !== null && repeats(fields, token)) throw new BlabberFailure(CLIENT_CODE.invalidResponse, "the response repeated the credential and was discarded", status, null, null);
      if (!check(fields)) throw invalid();
      return value;
    } finally {
      this.init.scheduler.clearTimeout(timer);
    }
  }
}

type Content =
  | { kind: "ueba"; bytes: Uint8Array }
  /** No typed body; nothing of it is used. */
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
    if (response.headers.get("content-type")?.toLowerCase() !== UEBA_MEDIA_TYPE) {
      await response.body.cancel();
      return { kind: "other" };
    }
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
    return { kind: "ueba", bytes: Buffer.concat(chunks, size) };
  } catch {
    return { kind: "interrupted" };
  }
}

/** Everything a token cannot contain. */
const NOT_TOKEN_CHARACTERS = /[^A-Za-z0-9_-]/g;

/**
 * Whether the token can be read out of a string once characters are removed
 * from it. Display removes controls and separators and would join what the
 * server sent apart, so the comparison drops every character a token cannot
 * contain: stricter than any step that shows or stores the text.
 */
function carries(text: string, token: string): boolean {
  return text.replace(NOT_TOKEN_CHARACTERS, "").includes(token);
}

/** Whether any string or key of the projected response carries the token. */
function repeats(value: unknown, token: string): boolean {
  const pending: unknown[] = [value];
  while (pending.length > 0) {
    const item = pending.pop();
    if (typeof item === "string") {
      if (carries(item, token)) return true;
    } else if (Array.isArray(item)) {
      for (const element of item) pending.push(element);
    } else if (typeof item === "object" && item !== null) {
      for (const [key, element] of Object.entries(item)) {
        pending.push(key);
        pending.push(element);
      }
    }
  }
  return false;
}

/**
 * The failure of a response that is not a success.
 *
 * Authentication is decided by the status before the body is looked at: 401
 * is `unauthorized` and 403 is `forbidden` whatever the body says and whatever
 * happens while it is examined. The server's code and message are used on a
 * best-effort basis, and only for a request that sent a credential: without
 * one there is nothing to check the text against, so the version route gets
 * the client's own text. A `Failure` that carries the credential, before or
 * after the display steps, is replaced by local text too.
 */
function failureOf(status: number, retryAfter: number | null, content: Content, token: string | null): BlabberFailure {
  if (status === 401) return new BlabberFailure("unauthorized", "the server rejected the token (HTTP 401)", status, retryAfter, null);
  const statusCode = status === 403 ? "forbidden" : codeOfStatus(status);
  const local = (detail: string): BlabberFailure => new BlabberFailure(statusCode, detail, status, retryAfter, null);
  const plain = status === 403 ? "the server refused the request (HTTP 403)" : `HTTP ${status} without a usable failure body`;
  if (token === null) return local(status === 403 ? plain : `HTTP ${status}`);
  try {
    if (content.kind !== "ueba") return local(plain);
    const stated = decodeUeba(Failure.binCodec(), content.bytes);
    const fields = Failure.jsonCodec().encode(BaboonCodecContext.Default, stated);
    if (repeats(fields, token)) return local(`HTTP ${status}; the failure response repeated the credential and was discarded`);
    if (!isFailure(fields)) return local(plain);
    const message = sanitizeLine(stated.message, MAX_FAILURE_DETAIL_CHARS);
    const code = SERVER_CODE.test(stated.code) && !LOCAL_CODES.has(stated.code) ? stated.code : null;
    const reason = stated.reason !== undefined && SERVER_REASON.test(stated.reason) ? stated.reason : null;
    let failure: BlabberFailure;
    if (status === 403) failure = local(message === "" ? plain : code === null || code === "forbidden" ? message : `${code}: ${message}`);
    else if (code === null) failure = local(plain);
    else failure = new BlabberFailure(code, message, status, retryAfter, reason);
    // What is about to be shown is checked once more, as it will be shown.
    return carries(failure.message, token) ? local(`HTTP ${status}; the failure response repeated the credential and was discarded`) : failure;
  } catch {
    return local(plain);
  }
}
