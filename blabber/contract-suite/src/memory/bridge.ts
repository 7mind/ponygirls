/**
 * The in-memory service behind a loopback HTTP listener that speaks the wire form of contract 0.2.0 through the
 * generated codecs, so that the HTTP clients run the contract over real HTTP. A bearer token and the session cookie
 * are passed to the service as they are; it decides what they authenticate. Only the parts of sections 4.4, 4.5 and
 * 7.1 of the design that a client of the domain routes meets are modelled: the credential, the actor header, the
 * version header. Host and Origin rules, the account routes and the live socket are not.
 */
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { BaboonCodecContext } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Ack_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { ArchiveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { ArchiveResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/ArchiveResult.js";
import { AttachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { AttachResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { DetachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Failure, Failure_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { Identity_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { JoinRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { JoinResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/JoinResult.js";
import { LeaveRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { MarkReadRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { MarkReadResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/MarkReadResult.js";
import { PostRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PostResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { PullRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { PullResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { RoomsResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import { RosterRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { RosterResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { SayRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchCapabilities_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { SearchRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { VersionInfo_JsonCodec } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, FAILURE_CODE, PROTOCOL_VERSION, type PersonClient, type SessionClient } from "../client.ts";
import { ACTOR_HEADER, type Codec, PLAIN_HTTP_COOKIE, ROUTES, VERSION_HEADER } from "../http.ts";
import type { MemoryBlabber } from "./service.ts";

const STATUS: Readonly<Record<string, number>> = {
  [FAILURE_CODE.invalid]: 400, [FAILURE_CODE.versionMismatch]: 400, [FAILURE_CODE.unauthorized]: 401, [FAILURE_CODE.forbidden]: 403,
  [FAILURE_CODE.notFound]: 404, [FAILURE_CODE.conflict]: 409, [FAILURE_CODE.tooLarge]: 413, [FAILURE_CODE.rateLimited]: 429,
  [FAILURE_CODE.unavailable]: 503,
};
const CONTEXT = BaboonCodecContext.Default;
const BEARER = "Bearer ";

export interface HttpBridge {
  /** `http://127.0.0.1:<port>`. */
  origin: string;
  close(): Promise<void>;
}

function send(response: ServerResponse, status: number, body: unknown): void {
  response.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store" });
  response.end(JSON.stringify(body));
}

function refuse(response: ServerResponse, error: BlabberFailure): void {
  const status = STATUS[error.code];
  if (status === undefined) throw new Error(`the service produced a code outside the contract: ${error.code}`);
  send(response, status, Failure_JsonCodec.instance.encode(CONTEXT, new Failure(error.code, error.detail)));
}

async function read(request: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of request) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks).toString("utf8");
}

/** The one value of a header that may appear at most once; a repeated one is refused. */
function single(request: IncomingMessage, name: string): string | undefined {
  const values = request.headersDistinct[name.toLowerCase()];
  if (values === undefined) return undefined;
  if (values.length !== 1) throw new BlabberFailure(FAILURE_CODE.invalid, `${name} is repeated`, null);
  return values[0];
}

function sessionCookie(header: string | undefined): string | undefined {
  if (header === undefined) return undefined;
  const values = header.split(";").map((part) => part.trim()).filter((part) => part.startsWith(`${PLAIN_HTTP_COOKIE}=`));
  if (values.length > 1) throw new BlabberFailure(FAILURE_CODE.invalid, "the session cookie is repeated", null);
  return values[0]?.slice(PLAIN_HTTP_COOKIE.length + 1);
}

type Handler = (json: unknown, signal: AbortSignal) => Promise<unknown>;

function route<Q, R>(requestCodec: Codec<Q>, call: (request: Q, signal: AbortSignal) => Promise<R>, resultCodec: Codec<R>): Handler {
  return async (json, signal) => {
    let request: Q;
    try {
      request = requestCodec.decode(CONTEXT, json);
    } catch (error) {
      throw new BlabberFailure(FAILURE_CODE.invalid, `the body is not the request's DTO: ${String(error)}`, null);
    }
    return resultCodec.encode(CONTEXT, await call(request, signal));
  };
}

function query<R>(call: (signal: AbortSignal) => Promise<R>, resultCodec: Codec<R>): Handler {
  return async (_json, signal) => resultCodec.encode(CONTEXT, await call(signal));
}

function bearerRoutes(client: SessionClient): ReadonlyMap<string, Handler> {
  return new Map<string, Handler>([
    [`GET ${ROUTES.whoami}`, query((signal) => client.whoami(signal), Identity_JsonCodec.instance)],
    [`GET ${ROUTES.rooms}`, query((signal) => client.rooms(signal), RoomsResult_JsonCodec.instance)],
    [`POST ${ROUTES.attach}`, route(AttachRequest_JsonCodec.instance, (request, signal) => client.attach(request, signal), AttachResult_JsonCodec.instance)],
    [`POST ${ROUTES.detach}`, route(DetachRequest_JsonCodec.instance, (request, signal) => client.detach(request, signal), Ack_JsonCodec.instance)],
    [`POST ${ROUTES.post}`, route(PostRequest_JsonCodec.instance, (request, signal) => client.post(request, signal), PostResult_JsonCodec.instance)],
    [`POST ${ROUTES.pull}`, route(PullRequest_JsonCodec.instance, (request, signal) => client.pull(request, signal), PullResult_JsonCodec.instance)],
    [`POST ${ROUTES.history}`, route(HistoryRequest_JsonCodec.instance, (request, signal) => client.history(request, signal), HistoryResult_JsonCodec.instance)],
    [`POST ${ROUTES.roster}`, route(RosterRequest_JsonCodec.instance, (request, signal) => client.roster(request, signal), RosterResult_JsonCodec.instance)],
  ]);
}

function cookieRoutes(client: PersonClient): ReadonlyMap<string, Handler> {
  return new Map<string, Handler>([
    [`GET ${ROUTES.whoami}`, query((signal) => client.whoami(signal), Identity_JsonCodec.instance)],
    [`GET ${ROUTES.rooms}`, query((signal) => client.rooms(signal), RoomsResult_JsonCodec.instance)],
    [`GET ${ROUTES.capabilities}`, query((signal) => client.capabilities(signal), SearchCapabilities_JsonCodec.instance)],
    [`POST ${ROUTES.join}`, route(JoinRequest_JsonCodec.instance, (request, signal) => client.join(request, signal), JoinResult_JsonCodec.instance)],
    [`POST ${ROUTES.leave}`, route(LeaveRequest_JsonCodec.instance, (request, signal) => client.leave(request, signal), Ack_JsonCodec.instance)],
    [`POST ${ROUTES.say}`, route(SayRequest_JsonCodec.instance, (request, signal) => client.say(request, signal), PostResult_JsonCodec.instance)],
    [`POST ${ROUTES.readMark}`, route(MarkReadRequest_JsonCodec.instance, (request, signal) => client.readMark(request, signal), MarkReadResult_JsonCodec.instance)],
    [`POST ${ROUTES.history}`, route(HistoryRequest_JsonCodec.instance, (request, signal) => client.history(request, signal), HistoryResult_JsonCodec.instance)],
    [`POST ${ROUTES.roster}`, route(RosterRequest_JsonCodec.instance, (request, signal) => client.roster(request, signal), RosterResult_JsonCodec.instance)],
    [`POST ${ROUTES.detach}`, route(DetachRequest_JsonCodec.instance, (request, signal) => client.detach(request, signal), Ack_JsonCodec.instance)],
    [`POST ${ROUTES.archive}`, route(ArchiveRequest_JsonCodec.instance, (request, signal) => client.archive(request, signal), ArchiveResult_JsonCodec.instance)],
    [`POST ${ROUTES.search}`, route(SearchRequest_JsonCodec.instance, (request, signal) => client.search(request, signal), SearchResult_JsonCodec.instance)],
  ]);
}

/** Listens on 127.0.0.1; `port` 0 lets the system choose. */
export async function openHttpBridge(service: MemoryBlabber, port: number): Promise<HttpBridge> {
  const handle = async (request: IncomingMessage, response: ServerResponse): Promise<void> => {
    const path = request.url === undefined ? "" : request.url;
    const body = await read(request);
    // A client that goes away withdraws its long poll.
    const gone = new AbortController();
    response.on("close", () => { if (!response.writableEnded) gone.abort(); });
    try {
      const version = single(request, VERSION_HEADER);
      if (version !== undefined && version !== PROTOCOL_VERSION) throw new BlabberFailure(FAILURE_CODE.versionMismatch, `this server speaks ${PROTOCOL_VERSION}`, null);
      if (request.method === "GET" && path === ROUTES.versions) {
        send(response, 200, VersionInfo_JsonCodec.instance.encode(CONTEXT, await service.sessionClient("").versions(gone.signal)));
        return;
      }
      const authorization = single(request, "Authorization");
      const cookie = sessionCookie(single(request, "Cookie"));
      if (authorization !== undefined && cookie !== undefined) throw new BlabberFailure(FAILURE_CODE.unauthorized, "a bearer token and a session cookie together", null);
      let routes: ReadonlyMap<string, Handler>;
      if (authorization !== undefined) {
        if (!authorization.startsWith(BEARER)) throw new BlabberFailure(FAILURE_CODE.unauthorized, "unauthorized", null);
        routes = bearerRoutes(service.sessionClient(authorization.slice(BEARER.length)));
      } else if (cookie !== undefined) {
        routes = cookieRoutes(service.personClient(() => cookie, single(request, ACTOR_HEADER)));
      } else {
        throw new BlabberFailure(FAILURE_CODE.unauthorized, "unauthorized", null);
      }
      const handler = routes.get(`${request.method} ${path}`);
      if (handler === undefined) throw new BlabberFailure(FAILURE_CODE.notFound, "no such route for this credential", null);
      let json: unknown;
      try {
        json = request.method === "POST" ? JSON.parse(body) : undefined;
      } catch {
        throw new BlabberFailure(FAILURE_CODE.invalid, "the body is not JSON", null);
      }
      send(response, 200, await handler(json, gone.signal));
    } catch (error) {
      if (response.destroyed) return;
      if (error instanceof BlabberFailure) refuse(response, error);
      else throw error;
    }
  };
  const server: Server = createServer((request, response) => {
    handle(request, response).catch((error: unknown) => {
      // A defect of the bridge or the service: answer 500 and let the test that caused it fail on the status.
      if (!response.headersSent) send(response, 500, { code: "defect", message: String(error) });
      else response.destroy();
    });
  });
  await new Promise<void>((resolve) => server.listen(port, "127.0.0.1", resolve));
  return {
    origin: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
    close: () => new Promise<void>((resolve, reject) => {
      server.closeAllConnections();
      server.close((error) => (error === undefined ? resolve() : reject(error)));
    }),
  };
}
