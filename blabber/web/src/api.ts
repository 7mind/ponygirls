/**
 * The HTTP client of the dashboard: the session cookie (sent by the browser), the contract version, and the actor of
 * the signed-in account on every request but `versions` and `whoami` (design 4.5). A refusal is an `ApiFailure` with
 * the server's `Failure.code` and `Failure.reason` (R27); the page tells refusals apart by those two, never by the
 * message, which is only what the person is shown. A request that did not get an answer is a `NetworkFailure`; one whose
 * answer is not exactly the route's UEBA result or a `Failure` (including the checks in `blabber/api-shapes`)
 * is an `InvalidResponse`, a `NetworkFailure` of its own code, never a refusal of the contract.
 */
import { conforms, type Shape, SHAPES } from "../../api-shapes/shapes.ts";
import { BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { PROTOCOL_VERSION, ROUTES, type Answer, type RequestOf, type ResultOf, type RouteName } from "./wire.ts";

export const VERSION_HEADER = "X-Blabber-Version";
export const ACTOR_HEADER = "X-Account-Actor";
const RETRY_AFTER_SECONDS = /^\d{1,9}$/;
const MS_PER_SECOND = 1000;
const STATUS_OK = 200;
/** The status of `rate-limited`; the page refuses a paced request itself with it (the route's `Retry-After` not passed). */
export const STATUS_TOO_MANY_REQUESTS = 429;

/** `Failure.code` (the model's comment of `Failure`). */
export const FAILURE_CODE = {
  unauthorized: "unauthorized", forbidden: "forbidden", notFound: "not-found", invalid: "invalid", versionMismatch: "version-mismatch",
  conflict: "conflict", rateLimited: "rate-limited", tooLarge: "too-large", unavailable: "unavailable",
} as const;
/** `Failure.reason` (R27). A reason the page does not know is ignored. */
export const FAILURE_REASON = {
  duplicateBody: "duplicate-body", roomArchived: "room-archived", roomFull: "room-full", nickTaken: "nick-taken",
  sequenceExhausted: "sequence-exhausted", actorMismatch: "actor-mismatch", replyAudience: "reply-audience", recipientNotActive: "recipient-not-active",
} as const;

/** The server refused the request: its status, `Failure.code`, `Failure.reason` and `Retry-After`. */
export class ApiFailure extends Error {
  readonly status: number;
  readonly code: string;
  readonly reason: string | null;
  readonly retryAfterMs: number | null;
  constructor(status: number, code: string, message: string, reason: string | null, retryAfterMs: number | null) {
    super(message);
    this.name = "ApiFailure";
    this.status = status; this.code = code; this.reason = reason; this.retryAfterMs = retryAfterMs;
  }
  is(code: string, reason: string | null = null): boolean { return this.code === code && (reason === null || this.reason === reason); }
}

/** No answer: the network failed, or the answer was not the route's DTO (an answer the page cannot trust is no answer). */
export class NetworkFailure extends Error {
  constructor(message: string) { super(message); this.name = "NetworkFailure"; }
}

/** The code of an `InvalidResponse`. */
export const INVALID_RESPONSE = "invalid-response";

/** A client-side failure: the server answered, but not with the contract's UEBA value (the route's result, or a `Failure`).
 * Its code is the client's own, never one of `Failure.code`; the page treats it as it treats no answer. */
export class InvalidResponse extends NetworkFailure {
  readonly code = INVALID_RESPONSE;
  readonly status: number;
  constructor(status: number, message: string) { super(message); this.name = "InvalidResponse"; this.status = status; }
}

/** Domain checks on the generated projection (including finite scores and known failure codes). */
const RESULT_SHAPES: { readonly [K in RouteName]: Shape } = {
  versions: SHAPES.VersionInfo, whoami: SHAPES.Identity, rooms: SHAPES.RoomsResult, history: SHAPES.HistoryResult, roster: SHAPES.RosterResult,
  join: SHAPES.JoinResult, leave: SHAPES.Ack, say: SHAPES.PostResult, readMark: SHAPES.MarkReadResult, detach: SHAPES.Ack, archive: SHAPES.ArchiveResult,
  search: SHAPES.SearchResult, capabilities: SHAPES.SearchCapabilities,
};

/** The request was aborted by the page (a newer read replaced it, the view went away). */
export class Aborted extends Error {
  constructor() { super("the request was aborted"); this.name = "Aborted"; }
}

export function isFailure(error: unknown, code: string, reason: string | null = null): error is ApiFailure {
  return error instanceof ApiFailure && error.is(code, reason);
}

/** Even at the server's maximum body size (1 MiB) a normal history or search page fits in 128 MiB. A catch-up
 * read may ask for up to 1,000 messages. Allow room for recipients and metadata too, without changing its paging. */
function responseLimit(request: RequestOf<RouteName>): number {
  const messages = request instanceof HistoryRequest ? Math.min(1_000, request.limit) : 0;
  return Math.max(128, messages * 1.125) * 1024 * 1024;
}

/** Bound the actual stream, not just Content-Length (possibly absent, or for a compressed response). */
async function readBody(response: Response, limit: number): Promise<Uint8Array> {
  const invalid = () => new InvalidResponse(response.status, "expected a bounded UEBA response");
  if (response.body === null) throw invalid();
  const reader = response.body.getReader();
  const declared = response.headers.get("Content-Length");
  if (response.headers.get("Content-Type")?.toLowerCase() !== UEBA_MEDIA_TYPE || (declared !== null && Number(declared) > limit)) {
    await reader.cancel().catch(() => undefined);
    throw invalid();
  }
  const parts: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    const part = await reader.read();
    if (part.done) break;
    length += part.value.byteLength;
    if (length > limit) {
      await reader.cancel().catch(() => undefined);
      throw invalid();
    }
    parts.push(part.value);
  }
  if (parts.length === 1) return parts[0]!;
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const part of parts) { bytes.set(part, offset); offset += part.byteLength; }
  return bytes;
}

function answer<T>(type: Answer<T>, shape: Shape, bytes: Uint8Array, status: number, path: string): T {
  try {
    const value = decodeUeba(type.binCodec(), bytes);
    if (conforms(shape, type.jsonCodec().encode(BaboonCodecContext.Default, value))) return value;
  } catch { /* Do not surface anything from an untrusted body. */ }
  throw new InvalidResponse(status, `invalid UEBA response from ${path}`);
}

/** One call: its route, the actor it is sent under (`null` for versions and whoami) and its request. */
export class Api {
  private readonly fetcher: typeof fetch;
  private readonly origin: string;

  /** `origin`: empty in the page (same origin); a test gives the bridge's. */
  constructor(fetcher: typeof fetch, origin: string) {
    this.fetcher = fetcher;
    this.origin = origin;
  }

  async call<K extends RouteName>(name: K, actor: string | null, request: RequestOf<K>, signal: AbortSignal): Promise<ResultOf<K>> {
    const route = ROUTES[name];
    if (route.actor !== (actor !== null)) throw new Error(`route ${name} ${route.actor ? "needs" : "takes no"} actor`);
    const headers: Record<string, string> = { Accept: UEBA_MEDIA_TYPE, [VERSION_HEADER]: PROTOCOL_VERSION };
    if (actor !== null) headers[ACTOR_HEADER] = actor;
    let body: Uint8Array<ArrayBuffer> | undefined;
    if (route.request !== null) {
      headers["Content-Type"] = UEBA_MEDIA_TYPE;
      try { body = encodeUeba(route.request, request); }
      catch { throw new ApiFailure(400, FAILURE_CODE.invalid, "The request cannot be encoded.", null, null); }
    }
    let response: Response;
    let bytes: Uint8Array;
    try {
      response = await this.fetcher(`${this.origin}${route.path}`, { method: route.method, headers, body, credentials: "same-origin", cache: "no-store", redirect: "error", signal });
      bytes = await readBody(response, responseLimit(request));
    } catch (error) {
      if (signal.aborted) throw new Aborted();
      if (error instanceof InvalidResponse) throw error;
      throw new NetworkFailure(error instanceof Error ? error.message : String(error));
    }
    if (response.status === STATUS_OK) return answer(route.result, RESULT_SHAPES[name], bytes, response.status, route.path);
    const failure = answer(Failure, SHAPES.Failure, bytes, response.status, route.path);
    const retryAfter = response.headers.get("Retry-After");
    const retryAfterMs = retryAfter !== null && RETRY_AFTER_SECONDS.test(retryAfter) ? Number(retryAfter) * MS_PER_SECOND : null;
    throw new ApiFailure(response.status, failure.code, failure.message, failure.reason ?? null, retryAfterMs);
  }
}
