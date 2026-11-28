/**
 * The in-memory service behind a loopback HTTP listener that speaks the wire form of contract 0.2.0, so that the
 * HTTP clients run the contract over real HTTP and the wire cases have a server to talk to. It does what the server's
 * transport does before the rules (`blabber/README.md`, "API"; the pilot's `http/Http.scala` and `http/Wire.scala`;
 * rulings R9, R10 and R16): the version header, the credential (a bearer token, the session cookie and the actor header),
 * then the body, which must be the exact encoding of its DTO. The live socket (`GET /api/v1/live`) is a WebSocket over the
 * same listener, in the server's order: the version header, the caller (a bearer token is `forbidden`; no valid
 * credential is upgraded and closed with 4401), exactly one `Origin` that is the service's own (the bridge's, or one of
 * the page origins it was opened with), then the handshake (ruling R33). The Host rule of browser requests, the Origin
 * rule of the other routes and the account routes are not modelled.
 */
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo, Socket } from "node:net";
import type { Duplex } from "node:stream";
import { Failure, Failure_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { BlabberFailure, FAILURE_CODE, FAILURE_STATUS, isFailureCode, PROTOCOL_VERSION } from "../client.ts";
import { ACTOR_HEADER, PLAIN_HTTP_COOKIE, VERSION_HEADER } from "../http.ts";
import { CODEC_CONTEXT, type Operation, OPERATION_NAMES, OPERATIONS, type RequestOf } from "../operations.ts";
import { LIVE_PATH } from "../live.ts";
import { acceptValue, closePayload, encodeFrame, FrameReader, OPCODE, validKey, type WireFrame } from "../websocket.ts";
import { conforms } from "../../../api-shapes/shapes.ts";
import { REQUEST_SHAPES } from "./exact.ts";
import type { LiveCaller } from "./live.ts";
import type { ServiceLimits } from "../limits.ts";
import type { Credential, MemoryBlabber } from "./service.ts";

/** The scheme of a bearer token, matched without regard to case (as the server's `Auth.authenticate`). */
const BEARER = /^bearer /i;
const BEARER_LENGTH = "Bearer ".length;
const MS_PER_SECOND = 1000;
/** The largest request, as the pilot bounds it (`Http.maxRequestBytes`): a post whose every body byte is escaped. */
const ESCAPED_BYTE = 6;
const RECIPIENT_BYTES = 68;
const ENVELOPE_BYTES = 8192;
const JSON_MEDIA_TYPE = "application/json";

export interface HttpBridge {
  /** `http://127.0.0.1:<port>`. */
  origin: string;
  /** The frames of the live socket whose client is at `port` of 127.0.0.1, both ways; undefined before its upgrade. */
  traffic(port: number): LiveTraffic | undefined;
  close(): Promise<void>;
}

/** What the bridge read from and wrote to one live socket, control frames included, and whether its connection ended. */
export interface LiveTraffic {
  received: number;
  sent: number;
  ended: boolean;
}

/** The reason text of each close code, as the server words it (`LiveHub.Reasons`); not part of the contract. */
const CLOSE_REASON: Readonly<Record<number, string>> = {
  4401: "signed out", 1000: "closed", 1001: "heartbeat missed", 1003: "unsupported frame", 1007: "invalid frame", 1009: "frame too large", 1013: "try again later",
};
const STATUS_TEXT: Readonly<Record<number, string>> = { 400: "Bad Request", 403: "Forbidden", 404: "Not Found", 500: "Internal Server Error" };

function send(response: ServerResponse, status: number, body: unknown, headers: Record<string, string>): void {
  response.writeHead(status, { "Content-Type": JSON_MEDIA_TYPE, "Cache-Control": "no-store", ...headers });
  response.end(JSON.stringify(body));
}

function refuse(response: ServerResponse, error: BlabberFailure): void {
  if (!isFailureCode(error.code)) throw new Error(`the service produced a code outside the contract: ${error.code}`);
  const headers: Record<string, string> = error.retryAfterMs === null ? {} : { "Retry-After": String(Math.ceil(error.retryAfterMs / MS_PER_SECOND)) };
  send(response, FAILURE_STATUS[error.code], Failure_JsonCodec.instance.encode(CODEC_CONTEXT, new Failure(error.code, error.detail, error.reason ?? undefined)), headers);
}

function invalid(message: string): BlabberFailure {
  return new BlabberFailure(FAILURE_CODE.invalid, message, null, null, null);
}

async function read(request: IncomingMessage, maxBytes: number): Promise<Buffer | null> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of request) {
    size += (chunk as Buffer).length;
    if (size > maxBytes) return null;
    chunks.push(chunk as Buffer);
  }
  return Buffer.concat(chunks);
}

/** The one value of a header that may appear at most once; a repeated one is refused. */
function single(request: IncomingMessage, name: string): string | undefined {
  const values = request.headersDistinct[name.toLowerCase()];
  if (values === undefined) return undefined;
  if (values.length !== 1) throw invalid(`${name} is repeated`);
  return values[0];
}

function sessionCookie(header: string | undefined): string | undefined {
  if (header === undefined) return undefined;
  const values = header.split(";").map((part) => part.trim()).filter((part) => part.startsWith(`${PLAIN_HTTP_COOKIE}=`));
  if (values.length > 1) throw invalid("the session cookie is repeated");
  return values[0]?.slice(PLAIN_HTTP_COOKIE.length + 1);
}

/** R50: two credentials (a bearer token beside the session cookie, or two `Authorization` headers) are both, and neither
 * is evaluated. */
function credentialOf(request: IncomingMessage): Credential {
  const authorizations = request.headersDistinct.authorization ?? [];
  if (authorizations.length > 1) return { kind: "both" };
  const authorization = authorizations[0];
  const cookie = sessionCookie(single(request, "Cookie"));
  if (authorization !== undefined && cookie !== undefined) return { kind: "both" };
  if (authorization !== undefined) return { kind: "bearer", token: BEARER.test(authorization) ? authorization.slice(BEARER_LENGTH) : "" };
  if (cookie !== undefined) return { kind: "cookie", session: cookie, actor: single(request, ACTOR_HEADER) };
  return { kind: "none" };
}

function routeOf(method: string | undefined, path: string): Operation | undefined {
  return OPERATION_NAMES.find((operation) => OPERATIONS[operation].method === method && OPERATIONS[operation].path === path);
}

/** The body of a `POST`, refused unless it is the exact encoding of the operation's request DTO. */
function decode<K extends Operation>(operation: K, contentType: string | undefined, body: Buffer): RequestOf<K> {
  const codec = OPERATIONS[operation].request;
  const shape = REQUEST_SHAPES[operation];
  if (codec === null || shape === undefined) throw new Error(`${operation} has no request body`);
  if (contentType === undefined || contentType.split(";")[0]!.trim().toLowerCase() !== JSON_MEDIA_TYPE) throw invalid("application/json required");
  let json: unknown;
  try {
    json = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(body));
  } catch {
    throw invalid("malformed JSON");
  }
  if (!conforms(shape, json)) {
    throw invalid("request does not match the contract: every member is required (an absent optional value is null), numbers are 32-bit integers, no other member is accepted");
  }
  return codec.decode(CODEC_CONTEXT, json);
}

function forbidden(message: string): BlabberFailure {
  return new BlabberFailure(FAILURE_CODE.forbidden, message, null, null, null);
}

function versionChecked(request: IncomingMessage): void {
  // More than one version header is a mismatch too, whatever the values (ruling R16).
  const versions = request.headersDistinct[VERSION_HEADER.toLowerCase()];
  if (versions !== undefined && (versions.length !== 1 || versions[0] !== PROTOCOL_VERSION)) {
    throw new BlabberFailure(FAILURE_CODE.versionMismatch, `this server speaks ${PROTOCOL_VERSION}`, null, null, null);
  }
}

/** Every request but versions and health names one of the service's hosts (the bridge's) in exactly one `Host` (R52). */
function hostChecked(request: IncomingMessage, origin: string): void {
  const hosts = request.headersDistinct.host ?? [];
  const name = (hosts[0] ?? "").replace(/:\d+$/, "").toLowerCase();
  if (hosts.length !== 1 || name !== new URL(origin).hostname) throw forbidden("disallowed host");
}

/**
 * The live route up to the switch, in the server's order (`http/Http.scala`, `live`): the version, the caller, one
 * `Origin` among `origins`, an HTTP/1.1 upgrade to websocket (else `invalid`, ruling R33) with one valid key of version
 * 13. Returns the caller (null: none, to be closed with 4401).
 */
function liveAdmission(service: MemoryBlabber, request: IncomingMessage, origins: readonly string[]): LiveCaller | null {
  versionChecked(request);
  hostChecked(request, origins[0]!);
  const caller = service.liveCaller(liveCredential(request));
  const origin = request.headersDistinct.origin;
  if (origin === undefined || origin.length !== 1 || !origins.includes(origin[0]!)) throw forbidden("the live socket needs the service's own origin");
  const connection = (request.headersDistinct.connection ?? []).flatMap((value) => value.split(",")).some((value) => value.trim().toLowerCase() === "upgrade");
  const upgrade = (request.headersDistinct.upgrade ?? []).some((value) => value.trim().toLowerCase() === "websocket");
  if (!connection || !upgrade || request.httpVersion !== "1.1") throw invalid("websocket upgrade required");
  const keys = request.headersDistinct["sec-websocket-key"] ?? [];
  const versions = request.headersDistinct["sec-websocket-version"] ?? [];
  if (keys.length !== 1 || !validKey(keys[0]!) || versions.length !== 1 || versions[0] !== "13") throw invalid("invalid websocket handshake");
  return caller;
}

/**
 * The credential of an upgrade: exactly one `Authorization` header with the bearer scheme in any case (R49); two headers,
 * or one beside a session cookie, are two credentials and no credential at all (R50); anything else malformed is no
 * credential, so the request goes on to the origin and is closed with 4401. A repeated or malformed cookie is no
 * credential either.
 */
function liveCredential(request: IncomingMessage): Credential {
  const authorization = request.headersDistinct.authorization;
  const cookies = request.headersDistinct.cookie;
  if (authorization !== undefined) {
    const beside = cookies !== undefined && cookies.some((header) => header.split(";").some((part) => part.trim().startsWith(`${PLAIN_HTTP_COOKIE}=`)));
    if (authorization.length !== 1 || beside) return { kind: "none" };
    return BEARER.test(authorization[0]!) ? { kind: "bearer", token: authorization[0]!.slice(BEARER_LENGTH) } : { kind: "none" };
  }
  if (cookies === undefined || cookies.length !== 1) return { kind: "none" };
  try {
    const session = sessionCookie(cookies[0]);
    return session === undefined ? { kind: "none" } : { kind: "cookie", session, actor: undefined };
  } catch {
    return { kind: "none" };
  }
}

/** A refusal on a connection that asked to switch protocols: the status and the `Failure`, then the connection ends. */
function refuseUpgrade(socket: Duplex, error: BlabberFailure): void {
  if (!isFailureCode(error.code)) throw new Error(`the service produced a code outside the contract: ${error.code}`);
  const status = FAILURE_STATUS[error.code];
  const body = JSON.stringify(Failure_JsonCodec.instance.encode(CODEC_CONTEXT, new Failure(error.code, error.detail, error.reason ?? undefined)));
  socket.end(`HTTP/1.1 ${status} ${STATUS_TEXT[status]}\r\nContent-Type: ${JSON_MEDIA_TYPE}\r\nCache-Control: no-store\r\n`
    + `Content-Length: ${Buffer.byteLength(body)}\r\nConnection: close\r\n\r\n${body}`);
}

/** The frames of one switched connection, to and from the service's socket. The listener answers a control ping itself. */
function serveSocket(service: MemoryBlabber, socket: Duplex, head: Buffer, caller: LiveCaller | null, frameBytes: number, traffic: LiveTraffic): void {
  const write = (frame: WireFrame): void => {
    if (socket.destroyed || socket.writableEnded) return;
    traffic.sent += 1;
    socket.write(encodeFrame(frame, false));
  };
  const endpoint = service.openLive(caller, {
    text: (text) => write({ final: true, opcode: OPCODE.text, payload: Buffer.from(text, "utf8") }),
    ping: (payload) => write({ final: true, opcode: OPCODE.ping, payload }),
    close: (code) => {
      write({ final: true, opcode: OPCODE.close, payload: closePayload(code, CLOSE_REASON[code] ?? "") });
      socket.end();
    },
    drop: () => socket.destroy(),
  });
  const reader = new FrameReader(frameBytes);
  const take = (chunk: Buffer): void => {
    for (const read of reader.push(chunk)) {
      if (read.kind === "oversized") {
        endpoint.oversized();
        return;
      }
      traffic.received += 1;
      const frame = read.frame;
      switch (frame.opcode) {
        case OPCODE.text: endpoint.text(new TextDecoder("utf-8").decode(frame.payload), frame.final); break;
        case OPCODE.continuation: endpoint.continuation(); break;
        case OPCODE.ping: write({ final: true, opcode: OPCODE.pong, payload: frame.payload }); break;
        case OPCODE.pong: endpoint.pong(frame.payload); break;
        case OPCODE.close: endpoint.close(); break;
        default: endpoint.binary();
      }
    }
  };
  socket.on("data", take);
  socket.on("error", () => undefined);
  // The end of the client's stream without a close frame ends the socket as much as the connection's close does.
  socket.on("end", () => {
    traffic.ended = true;
    endpoint.ended();
    socket.end();
  });
  socket.on("close", () => {
    traffic.ended = true;
    endpoint.ended();
  });
  if (head.length > 0) take(head);
}

/** Runs one operation with the request in `body` and returns the encoding of its result. */
async function serve<K extends Operation>(service: MemoryBlabber, operation: K, credential: Credential, contentType: string | undefined,
  body: Buffer | null, signal: AbortSignal): Promise<unknown> {
  const route = OPERATIONS[operation];
  const supply = (): RequestOf<K> => {
    if (route.request === null) return undefined as RequestOf<K>;
    if (body === null) throw new BlabberFailure(FAILURE_CODE.tooLarge, "request too large", null, null, null);
    return decode(operation, contentType, body);
  };
  return route.result.encode(CODEC_CONTEXT, await service.invoke(operation, credential, supply, signal));
}

/**
 * Listens on 127.0.0.1; `port` 0 lets the system choose. Rejects when the listener cannot start. `pageOrigins`: origins
 * the live socket accepts as the service's own besides the bridge's (a page served from elsewhere).
 */
export async function openHttpBridge(service: MemoryBlabber, limits: ServiceLimits, port: number, pageOrigins: readonly string[]): Promise<HttpBridge> {
  const maxRequestBytes = limits.bodyBytes * ESCAPED_BYTE + limits.recipients * RECIPIENT_BYTES + ENVELOPE_BYTES;
  const traffic = new Map<number, LiveTraffic>();
  let origins: readonly string[] = [];
  /** Switched connections, which the HTTP server no longer closes. */
  const switched = new Set<Duplex>();
  const handle = async (request: IncomingMessage, response: ServerResponse): Promise<void> => {
    const url = request.url === undefined ? "" : request.url;
    const [path, query] = url.split("?", 2);
    // A client that goes away withdraws its long poll.
    const gone = new AbortController();
    response.on("close", () => { if (!response.writableEnded) gone.abort(); });
    try {
      const body = await read(request, maxRequestBytes);
      // A request of the live route that does not switch protocols: refused by the admission, at the latest as no upgrade.
      if (request.method === "GET" && path === LIVE_PATH) {
        liveAdmission(service, request, origins);
        throw invalid("websocket upgrade required");
      }
      const operation = routeOf(request.method, path ?? "");
      // R52: versions and health need no credential and ignore Host, Origin and the version header.
      if (operation !== "versions" && operation !== "health") {
        versionChecked(request);
        if (operation === undefined) throw new BlabberFailure(FAILURE_CODE.notFound, "unknown operation", null, null, null);
        hostChecked(request, origins[0]!);
      }
      if (operation === undefined) throw new BlabberFailure(FAILURE_CODE.notFound, "unknown operation", null, null, null);
      if (query !== undefined) throw invalid("query parameters are not supported");
      send(response, 200, await serve(service, operation, credentialOf(request), single(request, "Content-Type"), body, gone.signal), {});
    } catch (error) {
      if (response.destroyed) return;
      if (error instanceof BlabberFailure) refuse(response, error);
      else throw error;
    }
  };
  const server: Server = createServer((request, response) => {
    handle(request, response).catch((error: unknown) => {
      // A defect of the bridge or the service: a status outside the contract, which fails the case that caused it.
      if (!response.headersSent) send(response, 500, { code: "defect", message: String(error) }, {});
      else response.destroy();
    });
  });
  server.on("upgrade", (request: IncomingMessage, socket: Duplex, head: Buffer) => {
    const path = (request.url ?? "").split("?", 2)[0];
    try {
      if (request.method !== "GET" || path !== LIVE_PATH) throw new BlabberFailure(FAILURE_CODE.notFound, "unknown operation", null, null, null);
      const caller = liveAdmission(service, request, origins);
      const key = request.headersDistinct["sec-websocket-key"]![0]!;
      socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${acceptValue(key)}\r\n`
        + "Cache-Control: no-store\r\n\r\n");
      (socket as Socket).setNoDelay(true);
      const counted: LiveTraffic = { received: 0, sent: 0, ended: false };
      traffic.set((socket as Socket).remotePort ?? 0, counted);
      switched.add(socket);
      socket.on("close", () => switched.delete(socket));
      serveSocket(service, socket, head, caller, limits.live.frameBytes, counted);
    } catch (error) {
      if (error instanceof BlabberFailure) refuseUpgrade(socket, error);
      else socket.destroy(error instanceof Error ? error : new Error(String(error)));
    }
  });
  await new Promise<void>((resolve, reject) => {
    server.once("error", reject);
    server.listen(port, "127.0.0.1", () => {
      server.off("error", reject);
      resolve();
    });
  });
  const origin = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  origins = [origin, ...pageOrigins];
  return {
    origin,
    traffic: (port) => traffic.get(port),
    close: () => new Promise<void>((resolve, reject) => {
      server.closeAllConnections();
      for (const socket of switched) socket.destroy();
      server.close((error) => (error === undefined ? resolve() : reject(error)));
    }),
  };
}
