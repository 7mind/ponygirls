/**
 * The in-memory service behind a loopback HTTP listener that speaks the wire
 * form of contract 0.1.0 through the generated codecs, so that the HTTP
 * client is exercised end to end by the contract suite. Bearer tokens map to
 * accounts.
 */
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { BaboonCodecContext } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Ack_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { AttachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { AttachResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { DetachRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Failure, Failure_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { HistoryResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { PostRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PostResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { PullRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { PullResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { RosterRequest_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { RosterResult_JsonCodec } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { VersionInfo_JsonCodec } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, type BlabberClient } from "../../src/client.ts";
import { ROUTES } from "../../src/http-client.ts";
import type { MemoryBlabber } from "./memory-blabber.ts";

const STATUS: Readonly<Record<string, number>> = {
  unauthorized: 401, forbidden: 403, "not-found": 404, conflict: 409, "too-large": 413, "rate-limited": 429, unavailable: 503,
};
const DEFAULT = BaboonCodecContext.Default;

export interface RecordedRequest {
  method: string;
  path: string;
  headers: Record<string, string | string[] | undefined>;
  body: string;
}

export interface HttpBridge {
  /** `http://127.0.0.1:<port>`. */
  origin: string;
  /** Every request the listener received. */
  requests: RecordedRequest[];
  close(): Promise<void>;
}

function send(response: ServerResponse, status: number, body: unknown, headers: Record<string, string>): void {
  response.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store", ...headers });
  response.end(JSON.stringify(body));
}

function refuse(response: ServerResponse, error: BlabberFailure): void {
  const status = STATUS[error.code];
  const headers: Record<string, string> = error.retryAfterMs === null ? {} : { "Retry-After": String(error.retryAfterMs / 1000) };
  send(response, status === undefined ? 400 : status, Failure_JsonCodec.instance.encode(DEFAULT, new Failure(error.code, error.detail)), headers);
}

async function read(request: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of request) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks).toString("utf8");
}

/** `accounts`: bearer token to account name. `port`: 0 lets the system choose. */
export async function openHttpBridge(service: MemoryBlabber, accounts: ReadonlyMap<string, string>, port: number): Promise<HttpBridge> {
  const requests: RecordedRequest[] = [];
  const handle = async (request: IncomingMessage, response: ServerResponse): Promise<void> => {
    const path = request.url === undefined ? "" : request.url;
    const body = await read(request);
    requests.push({ method: String(request.method), path, headers: request.headers, body });
    // A client that goes away withdraws its long poll.
    const gone = new AbortController();
    response.on("close", () => { if (!response.writableEnded) gone.abort(); });
    try {
      if (path === ROUTES.versions && request.method === "GET") {
        send(response, 200, VersionInfo_JsonCodec.instance.encode(DEFAULT, await service.client("anonymous").versions(gone.signal)), {});
        return;
      }
      const authorization = request.headers.authorization;
      const owner = authorization !== undefined && authorization.startsWith("Bearer ") ? accounts.get(authorization.slice("Bearer ".length)) : undefined;
      if (owner === undefined) throw new BlabberFailure("unauthorized", "unauthorized", null, null);
      if (request.method !== "POST") throw new BlabberFailure("not-found", "no such route", null, null);
      const client: BlabberClient = service.client(owner);
      const json: unknown = JSON.parse(body);
      switch (path) {
        case ROUTES.attach:
          send(response, 200, AttachResult_JsonCodec.instance.encode(DEFAULT, await client.attach(AttachRequest_JsonCodec.instance.decode(DEFAULT, json), gone.signal)), {});
          return;
        case ROUTES.detach:
          send(response, 200, Ack_JsonCodec.instance.encode(DEFAULT, await client.detach(DetachRequest_JsonCodec.instance.decode(DEFAULT, json), gone.signal)), {});
          return;
        case ROUTES.post:
          send(response, 200, PostResult_JsonCodec.instance.encode(DEFAULT, await client.post(PostRequest_JsonCodec.instance.decode(DEFAULT, json), gone.signal)), {});
          return;
        case ROUTES.pull:
          send(response, 200, PullResult_JsonCodec.instance.encode(DEFAULT, await client.pull(PullRequest_JsonCodec.instance.decode(DEFAULT, json), gone.signal)), {});
          return;
        case ROUTES.history:
          send(response, 200, HistoryResult_JsonCodec.instance.encode(DEFAULT, await client.history(HistoryRequest_JsonCodec.instance.decode(DEFAULT, json), gone.signal)), {});
          return;
        case ROUTES.roster:
          send(response, 200, RosterResult_JsonCodec.instance.encode(DEFAULT, await client.roster(RosterRequest_JsonCodec.instance.decode(DEFAULT, json), gone.signal)), {});
          return;
        default:
          throw new BlabberFailure("not-found", "no such route", null, null);
      }
    } catch (error) {
      if (response.destroyed) return;
      if (error instanceof BlabberFailure) refuse(response, error);
      else send(response, 500, Failure_JsonCodec.instance.encode(DEFAULT, new Failure("unavailable", "unavailable")), {});
    }
  };
  const server: Server = createServer((request, response) => { void handle(request, response); });
  await new Promise<void>((resolve) => server.listen(port, "127.0.0.1", resolve));
  return {
    origin: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
    requests,
    close: () => new Promise<void>((resolve, reject) => {
      server.closeAllConnections();
      server.close((error) => (error === undefined ? resolve() : reject(error)));
    }),
  };
}
