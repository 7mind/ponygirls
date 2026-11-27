/**
 * The in-memory service behind a loopback HTTP listener that speaks the wire form of contract 0.2.0, so that the
 * HTTP clients run the contract over real HTTP and the wire cases have a server to talk to. It does what the server's
 * transport does before the rules (`blabber/README.md`, "API"; the pilot's `http/Http.scala` and `http/Wire.scala`;
 * rulings R9, R10 and R16): the version header, the credential (a bearer token, the session cookie and the actor header),
 * then the body, which must be the exact encoding of its DTO. Host and Origin rules, the account routes and the live
 * socket are not modelled.
 */
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { Failure, Failure_JsonCodec } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { BlabberFailure, FAILURE_CODE, FAILURE_STATUS, isFailureCode, PROTOCOL_VERSION } from "../client.ts";
import { ACTOR_HEADER, PLAIN_HTTP_COOKIE, VERSION_HEADER } from "../http.ts";
import { CODEC_CONTEXT, type Operation, OPERATION_NAMES, OPERATIONS, type RequestOf } from "../operations.ts";
import { conforms, REQUEST_SHAPES } from "./exact.ts";
import type { ServiceLimits } from "../limits.ts";
import type { Credential, MemoryBlabber } from "./service.ts";

const BEARER = "Bearer ";
const MS_PER_SECOND = 1000;
/** The largest request, as the pilot bounds it (`Http.maxRequestBytes`): a post whose every body byte is escaped. */
const ESCAPED_BYTE = 6;
const RECIPIENT_BYTES = 68;
const ENVELOPE_BYTES = 8192;
const JSON_MEDIA_TYPE = "application/json";

export interface HttpBridge {
  /** `http://127.0.0.1:<port>`. */
  origin: string;
  close(): Promise<void>;
}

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

function credentialOf(request: IncomingMessage): Credential {
  const authorization = single(request, "Authorization");
  const cookie = sessionCookie(single(request, "Cookie"));
  if (authorization !== undefined && cookie !== undefined) return { kind: "both" };
  if (authorization !== undefined) return { kind: "bearer", token: authorization.startsWith(BEARER) ? authorization.slice(BEARER.length) : "" };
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

/** Listens on 127.0.0.1; `port` 0 lets the system choose. Rejects when the listener cannot start. */
export async function openHttpBridge(service: MemoryBlabber, limits: ServiceLimits, port: number): Promise<HttpBridge> {
  const maxRequestBytes = limits.bodyBytes * ESCAPED_BYTE + limits.recipients * RECIPIENT_BYTES + ENVELOPE_BYTES;
  const handle = async (request: IncomingMessage, response: ServerResponse): Promise<void> => {
    const url = request.url === undefined ? "" : request.url;
    const [path, query] = url.split("?", 2);
    // A client that goes away withdraws its long poll.
    const gone = new AbortController();
    response.on("close", () => { if (!response.writableEnded) gone.abort(); });
    try {
      const body = await read(request, maxRequestBytes);
      // More than one version header is a mismatch too, whatever the values (ruling R16).
      const versions = request.headersDistinct[VERSION_HEADER.toLowerCase()];
      if (versions !== undefined && (versions.length !== 1 || versions[0] !== PROTOCOL_VERSION)) {
        throw new BlabberFailure(FAILURE_CODE.versionMismatch, `this server speaks ${PROTOCOL_VERSION}`, null, null, null);
      }
      const operation = routeOf(request.method, path ?? "");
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
  await new Promise<void>((resolve, reject) => {
    server.once("error", reject);
    server.listen(port, "127.0.0.1", () => {
      server.off("error", reject);
      resolve();
    });
  });
  return {
    origin: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
    close: () => new Promise<void>((resolve, reject) => {
      server.closeAllConnections();
      server.close((error) => (error === undefined ? resolve() : reject(error)));
    }),
  };
}
