/**
 * The HTTP clients of the contract: generated DTOs through the generated JSON codecs. A session client sends its
 * bearer token; a person client sends the browser's cookie and the actor of its tab (design, sections 4.4 and 4.5).
 * Neither follows redirects. A failure response becomes a `BlabberFailure` with the server's code.
 */
import { BaboonCodecContext } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { type Ack, Ack_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { type ArchiveRequest, ArchiveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { type ArchiveResult, ArchiveResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/ArchiveResult.js";
import { type AttachRequest, AttachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { type AttachResult, AttachResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { type DetachRequest, DetachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Failure_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { type HistoryRequest, HistoryRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { type HistoryResult, HistoryResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { type Identity, Identity_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { type JoinRequest, JoinRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { type JoinResult, JoinResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/JoinResult.js";
import { type LeaveRequest, LeaveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { type MarkReadRequest, MarkReadRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { type MarkReadResult, MarkReadResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/MarkReadResult.js";
import { type PostRequest, PostRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { type PostResult, PostResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { type PullRequest, PullRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { type PullResult, PullResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { type RoomsResult, RoomsResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import { type RosterRequest, RosterRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { type RosterResult, RosterResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { type SayRequest, SayRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { type SearchCapabilities, SearchCapabilities_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { type SearchRequest, SearchRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { type SearchResult, SearchResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { type VersionInfo, VersionInfo_JsonCodec } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, CLIENT_CODE, PROTOCOL_VERSION, type PersonClient, type SessionClient } from "./client.ts";

/** The routes of section 7.1 of the design. */
export const ROUTES = {
  versions: "/api/versions",
  whoami: "/api/v1/whoami",
  rooms: "/api/v1/rooms",
  attach: "/api/v1/attach",
  detach: "/api/v1/detach",
  post: "/api/v1/post",
  pull: "/api/v1/pull",
  join: "/api/v1/join",
  leave: "/api/v1/leave",
  say: "/api/v1/say",
  readMark: "/api/v1/read-mark",
  history: "/api/v1/history",
  roster: "/api/v1/roster",
  archive: "/api/v1/archive",
  search: "/api/v1/search",
  capabilities: "/api/v1/capabilities",
} as const;

export const VERSION_HEADER = "X-Blabber-Version";
export const ACTOR_HEADER = "X-Account-Actor";
/** The session cookie on an origin listed as plain HTTP (design, section 4.4). */
export const PLAIN_HTTP_COOKIE = "blabber-dev";

const CONTEXT = BaboonCodecContext.Default;

export interface Codec<T> {
  encode(ctx: BaboonCodecContext, value: T): unknown;
  decode(ctx: BaboonCodecContext, json: unknown): T;
}

class Transport {
  private readonly origin: string;
  private readonly fetch: typeof fetch;

  constructor(origin: string, fetcher: typeof fetch) {
    this.origin = origin;
    this.fetch = fetcher;
  }

  get<R>(path: string, credentials: Record<string, string>, codec: Codec<R>, signal: AbortSignal): Promise<R> {
    return this.exchange("GET", path, credentials, undefined, codec, signal);
  }

  post<Q, R>(path: string, credentials: Record<string, string>, requestCodec: Codec<Q>, request: Q, codec: Codec<R>, signal: AbortSignal): Promise<R> {
    return this.exchange("POST", path, credentials, JSON.stringify(requestCodec.encode(CONTEXT, request)), codec, signal);
  }

  private async exchange<R>(method: "GET" | "POST", path: string, credentials: Record<string, string>, body: string | undefined,
    codec: Codec<R>, signal: AbortSignal): Promise<R> {
    if (signal.aborted) throw new BlabberFailure(CLIENT_CODE.aborted, "the request was cancelled", null);
    const headers: Record<string, string> = { Accept: "application/json", [VERSION_HEADER]: PROTOCOL_VERSION, ...credentials };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    let response: Response;
    let text: string;
    try {
      response = await this.fetch(`${this.origin}${path}`, { method, headers, body, redirect: "manual", signal });
      text = await response.text();
    } catch (error) {
      if (signal.aborted) throw new BlabberFailure(CLIENT_CODE.aborted, "the request was cancelled", null);
      throw new BlabberFailure(CLIENT_CODE.network, error instanceof Error ? error.message : String(error), null);
    }
    if (response.status === 200) {
      try {
        return codec.decode(CONTEXT, JSON.parse(text));
      } catch (error) {
        throw new BlabberFailure(CLIENT_CODE.invalidResponse, `the response of ${path} is not its DTO: ${String(error)}`, response.status);
      }
    }
    let failure;
    try {
      failure = Failure_JsonCodec.instance.decode(CONTEXT, JSON.parse(text));
    } catch {
      throw new BlabberFailure(CLIENT_CODE.invalidResponse, `status ${response.status} without a Failure body`, response.status);
    }
    throw new BlabberFailure(failure.code, failure.message, response.status);
  }
}

export interface HttpSessionClientInit {
  /** Scheme, host and port, without a trailing slash. */
  origin: string;
  token: string;
  fetch: typeof fetch;
}

export class HttpSessionClient implements SessionClient {
  private readonly transport: Transport;
  private readonly token: string;

  constructor(init: HttpSessionClientInit) {
    this.transport = new Transport(init.origin, init.fetch);
    this.token = init.token;
  }

  private credentials(): Record<string, string> {
    return { Authorization: `Bearer ${this.token}` };
  }

  versions(signal: AbortSignal): Promise<VersionInfo> {
    return this.transport.get(ROUTES.versions, {}, VersionInfo_JsonCodec.instance, signal);
  }
  whoami(signal: AbortSignal): Promise<Identity> {
    return this.transport.get(ROUTES.whoami, this.credentials(), Identity_JsonCodec.instance, signal);
  }
  rooms(signal: AbortSignal): Promise<RoomsResult> {
    return this.transport.get(ROUTES.rooms, this.credentials(), RoomsResult_JsonCodec.instance, signal);
  }
  attach(request: AttachRequest, signal: AbortSignal): Promise<AttachResult> {
    return this.transport.post(ROUTES.attach, this.credentials(), AttachRequest_JsonCodec.instance, request, AttachResult_JsonCodec.instance, signal);
  }
  detach(request: DetachRequest, signal: AbortSignal): Promise<Ack> {
    return this.transport.post(ROUTES.detach, this.credentials(), DetachRequest_JsonCodec.instance, request, Ack_JsonCodec.instance, signal);
  }
  post(request: PostRequest, signal: AbortSignal): Promise<PostResult> {
    return this.transport.post(ROUTES.post, this.credentials(), PostRequest_JsonCodec.instance, request, PostResult_JsonCodec.instance, signal);
  }
  pull(request: PullRequest, signal: AbortSignal): Promise<PullResult> {
    return this.transport.post(ROUTES.pull, this.credentials(), PullRequest_JsonCodec.instance, request, PullResult_JsonCodec.instance, signal);
  }
  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult> {
    return this.transport.post(ROUTES.history, this.credentials(), HistoryRequest_JsonCodec.instance, request, HistoryResult_JsonCodec.instance, signal);
  }
  roster(request: RosterRequest, signal: AbortSignal): Promise<RosterResult> {
    return this.transport.post(ROUTES.roster, this.credentials(), RosterRequest_JsonCodec.instance, request, RosterResult_JsonCodec.instance, signal);
  }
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

export class HttpPersonClient implements PersonClient {
  private readonly transport: Transport;
  private readonly init: HttpPersonClientInit;

  constructor(init: HttpPersonClientInit) {
    this.transport = new Transport(init.origin, init.fetch);
    this.init = init;
  }

  private session(): Record<string, string> {
    return { Cookie: this.init.cookie(), Origin: this.init.origin };
  }

  private acting(): Record<string, string> {
    return { ...this.session(), [ACTOR_HEADER]: this.init.actor };
  }

  versions(signal: AbortSignal): Promise<VersionInfo> {
    return this.transport.get(ROUTES.versions, {}, VersionInfo_JsonCodec.instance, signal);
  }
  whoami(signal: AbortSignal): Promise<Identity> {
    return this.transport.get(ROUTES.whoami, this.session(), Identity_JsonCodec.instance, signal);
  }
  rooms(signal: AbortSignal): Promise<RoomsResult> {
    return this.transport.get(ROUTES.rooms, this.acting(), RoomsResult_JsonCodec.instance, signal);
  }
  join(request: JoinRequest, signal: AbortSignal): Promise<JoinResult> {
    return this.transport.post(ROUTES.join, this.acting(), JoinRequest_JsonCodec.instance, request, JoinResult_JsonCodec.instance, signal);
  }
  leave(request: LeaveRequest, signal: AbortSignal): Promise<Ack> {
    return this.transport.post(ROUTES.leave, this.acting(), LeaveRequest_JsonCodec.instance, request, Ack_JsonCodec.instance, signal);
  }
  say(request: SayRequest, signal: AbortSignal): Promise<PostResult> {
    return this.transport.post(ROUTES.say, this.acting(), SayRequest_JsonCodec.instance, request, PostResult_JsonCodec.instance, signal);
  }
  readMark(request: MarkReadRequest, signal: AbortSignal): Promise<MarkReadResult> {
    return this.transport.post(ROUTES.readMark, this.acting(), MarkReadRequest_JsonCodec.instance, request, MarkReadResult_JsonCodec.instance, signal);
  }
  history(request: HistoryRequest, signal: AbortSignal): Promise<HistoryResult> {
    return this.transport.post(ROUTES.history, this.acting(), HistoryRequest_JsonCodec.instance, request, HistoryResult_JsonCodec.instance, signal);
  }
  roster(request: RosterRequest, signal: AbortSignal): Promise<RosterResult> {
    return this.transport.post(ROUTES.roster, this.acting(), RosterRequest_JsonCodec.instance, request, RosterResult_JsonCodec.instance, signal);
  }
  detach(request: DetachRequest, signal: AbortSignal): Promise<Ack> {
    return this.transport.post(ROUTES.detach, this.acting(), DetachRequest_JsonCodec.instance, request, Ack_JsonCodec.instance, signal);
  }
  archive(request: ArchiveRequest, signal: AbortSignal): Promise<ArchiveResult> {
    return this.transport.post(ROUTES.archive, this.acting(), ArchiveRequest_JsonCodec.instance, request, ArchiveResult_JsonCodec.instance, signal);
  }
  search(request: SearchRequest, signal: AbortSignal): Promise<SearchResult> {
    return this.transport.post(ROUTES.search, this.acting(), SearchRequest_JsonCodec.instance, request, SearchResult_JsonCodec.instance, signal);
  }
  capabilities(signal: AbortSignal): Promise<SearchCapabilities> {
    return this.transport.get(ROUTES.capabilities, this.acting(), SearchCapabilities_JsonCodec.instance, signal);
  }
}
