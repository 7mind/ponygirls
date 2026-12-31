/**
 * The HTTP clients of the contract: generated DTOs through the generated UEBA codecs (`operations.ts`). A session
 * client sends its bearer token; a person client sends the browser's cookie, `Origin`, and the actor of its tab
 * (design, sections 4.4 and 4.5). Neither follows redirects. A failure response becomes a `BlabberFailure` with the
 * server's code, status and `Retry-After`. A body that is not exactly the route's result, or a refusal's `Failure`,
 * is `invalid-response`.
 */
import { decodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { BlabberFailure, CLIENT_CODE, FAILURE_STATUS, isFailureCode, type PersonClient, PROTOCOL_VERSION, type SessionClient, type TokenSearchClient } from "./client.ts";
import { encodeRequest, type Operation, OPERATIONS, type RequestOf, type ResultOf } from "./operations.ts";

export const VERSION_HEADER = "X-Blabber-Version";
export const ACTOR_HEADER = "X-Account-Actor";
/** The session cookie on an origin listed as plain HTTP (design, section 4.4). */
export const PLAIN_HTTP_COOKIE = "blabber-dev";
const MS_PER_SECOND = 1000;
const RETRY_AFTER_SECONDS = /^\d{1,9}$/;

/** Bound the fixture's HTTP replies, including those without a Content-Length, before decoding. */
export const MAX_RESPONSE_BYTES = 16 * 1024 * 1024;

function invalidResponse(status: number): BlabberFailure {
  return new BlabberFailure(CLIENT_CODE.invalidResponse, `status ${status} without a valid UEBA response`, status, null, null);
}

export async function responseBytes(response: Response): Promise<Uint8Array> {
  if (response.headers.get("Content-Type")?.toLowerCase() !== UEBA_MEDIA_TYPE || response.body === null
    || Number(response.headers.get("Content-Length")) > MAX_RESPONSE_BYTES) {
    await response.body?.cancel();
    throw invalidResponse(response.status);
  }
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) return Buffer.concat(chunks, length);
    length += value.byteLength;
    if (length > MAX_RESPONSE_BYTES) {
      await reader.cancel();
      throw invalidResponse(response.status);
    }
    chunks.push(value);
  }
}

/** Failure.code is a string in the model, with the allowed codes and statuses specified by the contract. */
export function readFailure(status: number, bytes: Uint8Array): Failure {
  const failure = decodeUeba(Failure.binCodec(), bytes);
  if (!isFailureCode(failure.code) || FAILURE_STATUS[failure.code] !== status) throw invalidResponse(status);
  return failure;
}

class Transport {
  private readonly origin: string;
  private readonly fetch: typeof fetch;

  constructor(origin: string, fetcher: typeof fetch) {
    this.origin = origin;
    this.fetch = fetcher;
  }

  async call<K extends Operation>(operation: K, credentials: Record<string, string>, request: RequestOf<K>, signal: AbortSignal): Promise<ResultOf<K>> {
    const route = OPERATIONS[operation];
    if (signal.aborted) throw new BlabberFailure(CLIENT_CODE.aborted, "the request was cancelled", null, null, null);
    const headers: Record<string, string> = { Accept: UEBA_MEDIA_TYPE, [VERSION_HEADER]: PROTOCOL_VERSION, ...credentials };
    let body: Uint8Array<ArrayBuffer> | undefined;
    if (route.request !== null) {
      headers["Content-Type"] = UEBA_MEDIA_TYPE;
      body = encodeRequest(route.request, request);
    }
    let response: Response;
    let bytes: Uint8Array;
    try {
      response = await this.fetch(`${this.origin}${route.path}`, { method: route.method, headers, body, redirect: "manual", signal });
      bytes = await responseBytes(response);
    } catch (error) {
      if (signal.aborted) throw new BlabberFailure(CLIENT_CODE.aborted, "the request was cancelled", null, null, null);
      if (error instanceof BlabberFailure) throw error;
      throw new BlabberFailure(CLIENT_CODE.network, "the request did not complete", null, null, null);
    }
    let failure: Failure;
    try {
      if (response.status === 200) {
        const result = decodeUeba(route.result, bytes);
        if (result instanceof SearchResult && result.hits.some((hit) => !Number.isFinite(hit.score))) throw invalidResponse(response.status);
        return result;
      }
      failure = readFailure(response.status, bytes);
    } catch {
      throw invalidResponse(response.status);
    }
    const retryAfter = response.headers.get("Retry-After");
    const retryAfterMs = retryAfter !== null && RETRY_AFTER_SECONDS.test(retryAfter) ? Number(retryAfter) * MS_PER_SECOND : null;
    throw new BlabberFailure(failure.code, failure.message, response.status, retryAfterMs, failure.reason ?? null);
  }
}

export interface HttpSessionClientInit {
  /** Scheme, host and port, without a trailing slash. */
  origin: string;
  token: string;
  fetch: typeof fetch;
}

export function httpSessionClient(init: HttpSessionClientInit): SessionClient {
  const transport = new Transport(init.origin, init.fetch);
  const bearer = { Authorization: `Bearer ${init.token}` };
  return {
    versions: (signal) => transport.call("versions", {}, undefined, signal),
    whoami: (signal) => transport.call("whoami", bearer, undefined, signal),
    rooms: (signal) => transport.call("rooms", bearer, undefined, signal),
    attach: (request, signal) => transport.call("attach", bearer, request, signal),
    detach: (request, signal) => transport.call("detach", bearer, request, signal),
    post: (request, signal) => transport.call("post", bearer, request, signal),
    pull: (request, signal) => transport.call("pull", bearer, request, signal),
    history: (request, signal) => transport.call("history", bearer, request, signal),
    roster: (request, signal) => transport.call("roster", bearer, request, signal),
  };
}

/** Search with a bearer token (Q208). */
export function httpTokenSearchClient(init: HttpSessionClientInit): TokenSearchClient {
  const transport = new Transport(init.origin, init.fetch);
  const bearer = { Authorization: `Bearer ${init.token}` };
  return {
    search: (request, signal) => transport.call("search", bearer, request, signal),
    capabilities: (signal) => transport.call("capabilities", bearer, undefined, signal),
  };
}

export interface HttpPersonClientInit {
  /** Scheme, host and port, without a trailing slash; also sent as `Origin`. */
  origin: string;
  /** The value of the `Cookie` header that the browser sends now; it changes when another account signs in. */
  cookie(): string;
  /** `Identity.actor` as the tab read it from `whoami`. */
  actor: string;
  fetch: typeof fetch;
}

export function httpPersonClient(init: HttpPersonClientInit): PersonClient {
  const transport = new Transport(init.origin, init.fetch);
  const session = (): Record<string, string> => ({ Cookie: init.cookie(), Origin: init.origin });
  const acting = (): Record<string, string> => ({ ...session(), [ACTOR_HEADER]: init.actor });
  return {
    versions: (signal) => transport.call("versions", {}, undefined, signal),
    whoami: (signal) => transport.call("whoami", session(), undefined, signal),
    rooms: (signal) => transport.call("rooms", acting(), undefined, signal),
    join: (request, signal) => transport.call("join", acting(), request, signal),
    leave: (request, signal) => transport.call("leave", acting(), request, signal),
    say: (request, signal) => transport.call("say", acting(), request, signal),
    readMark: (request, signal) => transport.call("readMark", acting(), request, signal),
    history: (request, signal) => transport.call("history", acting(), request, signal),
    roster: (request, signal) => transport.call("roster", acting(), request, signal),
    detach: (request, signal) => transport.call("detach", acting(), request, signal),
    archive: (request, signal) => transport.call("archive", acting(), request, signal),
    search: (request, signal) => transport.call("search", acting(), request, signal),
    capabilities: (signal) => transport.call("capabilities", acting(), undefined, signal),
  };
}
