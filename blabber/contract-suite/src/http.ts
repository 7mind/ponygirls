/**
 * The HTTP clients of the contract: generated DTOs through the generated JSON codecs (`operations.ts`). A session
 * client sends its bearer token; a person client sends the browser's cookie, `Origin`, and the actor of its tab
 * (design, sections 4.4 and 4.5). Neither follows redirects. A failure response becomes a `BlabberFailure` with the
 * server's code, status and `Retry-After`. A body that is not exactly the route's result, or a refusal's `Failure`,
 * is `invalid-response`.
 */
import { Failure_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { BlabberFailure, CLIENT_CODE, type PersonClient, PROTOCOL_VERSION, type SessionClient, type TokenSearchClient } from "./client.ts";
import { conforms, SHAPES } from "../../api-shapes/shapes.ts";
import { CODEC_CONTEXT, type Operation, OPERATIONS, RESULT_SHAPES, type RequestOf, type ResultOf } from "./operations.ts";

export const VERSION_HEADER = "X-Blabber-Version";
export const ACTOR_HEADER = "X-Account-Actor";
/** The session cookie on an origin listed as plain HTTP (design, section 4.4). */
export const PLAIN_HTTP_COOKIE = "blabber-dev";
const MS_PER_SECOND = 1000;
const RETRY_AFTER_SECONDS = /^\d{1,9}$/;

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
    const headers: Record<string, string> = { Accept: "application/json", [VERSION_HEADER]: PROTOCOL_VERSION, ...credentials };
    let body: string | undefined;
    if (route.request !== null) {
      headers["Content-Type"] = "application/json";
      body = JSON.stringify(route.request.encode(CODEC_CONTEXT, request));
    }
    let response: Response;
    let text: string;
    try {
      response = await this.fetch(`${this.origin}${route.path}`, { method: route.method, headers, body, redirect: "manual", signal });
      text = await response.text();
    } catch (error) {
      if (signal.aborted) throw new BlabberFailure(CLIENT_CODE.aborted, "the request was cancelled", null, null, null);
      throw new BlabberFailure(CLIENT_CODE.network, error instanceof Error ? error.message : String(error), null, null, null);
    }
    // The generated decoders cast and do not validate: a body is read through its exact shape first (`blabber/api-shapes`).
    let json: unknown;
    try {
      json = JSON.parse(text);
    } catch {
      throw new BlabberFailure(CLIENT_CODE.invalidResponse, `status ${response.status} without a JSON body`, response.status, null, null);
    }
    if (response.status === 200) {
      if (!conforms(RESULT_SHAPES[operation], json)) {
        throw new BlabberFailure(CLIENT_CODE.invalidResponse, `the response of ${route.path} is not its DTO`, response.status, null, null);
      }
      return route.result.decode(CODEC_CONTEXT, json);
    }
    if (!conforms(SHAPES.Failure, json)) {
      throw new BlabberFailure(CLIENT_CODE.invalidResponse, `status ${response.status} without a Failure body`, response.status, null, null);
    }
    const failure = Failure_JsonCodec.instance.decode(CODEC_CONTEXT, json);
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
