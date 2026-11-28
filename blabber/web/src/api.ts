/**
 * The HTTP client of the dashboard: the session cookie (sent by the browser), the contract version, and the actor of
 * the signed-in account on every request but `versions` and `whoami` (design 4.5). A refusal is an `ApiFailure` with
 * the server's `Failure.code` and `Failure.reason` (R27); the page tells refusals apart by those two, never by the
 * message, which is only what the person is shown. A request that did not get an answer is a `NetworkFailure`; one whose
 * answer is not exactly the route's result or a `Failure` (`blabber/api-shapes`: the generated decoders do not validate)
 * is an `InvalidResponse`, a `NetworkFailure` of its own code, never a refusal of the contract.
 */
import { conforms, type Shape, SHAPES } from "../../api-shapes/shapes.ts";
import { CODEC_CONTEXT, FAILURE_CODEC, PROTOCOL_VERSION, ROUTES, type RequestOf, type ResultOf, type RouteName } from "./wire.ts";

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

/** A client-side failure: the server answered, but not with the contract's JSON (the route's result, or a `Failure`).
 * Its code is the client's own, never one of `Failure.code`; the page treats it as it treats no answer. */
export class InvalidResponse extends NetworkFailure {
  readonly code = INVALID_RESPONSE;
  readonly status: number;
  constructor(status: number, message: string) { super(message); this.name = "InvalidResponse"; this.status = status; }
}

/** The exact shape of the result of every route, read before the generated decoder. */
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
    const headers: Record<string, string> = { Accept: "application/json", [VERSION_HEADER]: PROTOCOL_VERSION };
    if (actor !== null) headers[ACTOR_HEADER] = actor;
    let body: string | undefined;
    if (route.request !== null) {
      headers["Content-Type"] = "application/json";
      body = JSON.stringify(route.request.encode(CODEC_CONTEXT, request));
    }
    let response: Response;
    let text: string;
    try {
      response = await this.fetcher(`${this.origin}${route.path}`, { method: route.method, headers, body, credentials: "same-origin", cache: "no-store", redirect: "error", signal });
      text = await response.text();
    } catch (error) {
      if (signal.aborted) throw new Aborted();
      throw new NetworkFailure(error instanceof Error ? error.message : String(error));
    }
    let json: unknown;
    try { json = JSON.parse(text); }
    catch { throw new InvalidResponse(response.status, `status ${response.status} of ${route.path} without JSON`); }
    if (response.status === STATUS_OK) {
      if (!conforms(RESULT_SHAPES[name], json)) throw new InvalidResponse(response.status, `the answer of ${route.path} is not its result`);
      return route.result.decode(CODEC_CONTEXT, json);
    }
    if (!conforms(SHAPES.Failure, json)) throw new InvalidResponse(response.status, `status ${response.status} of ${route.path} without a Failure`);
    const failure = FAILURE_CODEC.decode(CODEC_CONTEXT, json);
    const retryAfter = response.headers.get("Retry-After");
    const retryAfterMs = retryAfter !== null && RETRY_AFTER_SECONDS.test(retryAfter) ? Number(retryAfter) * MS_PER_SECOND : null;
    throw new ApiFailure(response.status, failure.code, failure.message, failure.reason ?? null, retryAfterMs);
  }
}
