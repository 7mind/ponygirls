/**
 * Just enough of RFC 6455 for the live socket: the frame codec, the handshake's accept value, and a raw client over
 * TCP that sends exactly the request and the frames a case asks for (a fragment, a legacy text frame, a heartbeat left
 * unanswered), which a browser's WebSocket cannot. The loopback bridge serves the in-memory service's socket with the
 * same codec (`memory/bridge.ts`).
 */
import { createHash, randomBytes } from "node:crypto";
import { connect, type Socket } from "node:net";
import { UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import type { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { readFailure } from "./http.ts";
import { LIVE_CLOSE, LiveConnection, type LiveWire } from "./live.ts";

export const OPCODE = { continuation: 0x0, text: 0x1, binary: 0x2, close: 0x8, ping: 0x9, pong: 0xa } as const;
const GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
const KEY_BYTES = 16;
const MASK_BYTES = 4;
const SHORT_LENGTH = 125;
const LENGTH_16 = 126;
const LENGTH_64 = 127;
const CLOSE_CODE_BYTES = 2;
const MAX_HANDSHAKE_BYTES = 64 * 1024;
const MAX_FRAME_BYTES = 64 * 1024; // Config.MaxLiveFrameBytes

export interface WireFrame {
  final: boolean;
  opcode: number;
  payload: Buffer;
}

/** A fresh `Sec-WebSocket-Key`: 16 random bytes in base64. */
export function websocketKey(): string {
  return randomBytes(KEY_BYTES).toString("base64");
}

export function acceptValue(key: string): string {
  return createHash("sha1").update(key + GUID).digest("base64");
}

/** Whether `key` is one valid `Sec-WebSocket-Key`: the canonical base64 of 16 bytes. */
export function validKey(key: string): boolean {
  const decoded = Buffer.from(key, "base64");
  return decoded.length === KEY_BYTES && decoded.toString("base64") === key;
}

/** One frame; a client masks its frames, a server does not. */
export function encodeFrame(frame: WireFrame, masked: boolean): Buffer {
  const length = frame.payload.length;
  const extended = length <= SHORT_LENGTH ? 0 : length <= 0xffff ? 2 : 8;
  const header = Buffer.alloc(2 + extended + (masked ? MASK_BYTES : 0));
  header[0] = (frame.final ? 0x80 : 0) | frame.opcode;
  header[1] = (masked ? 0x80 : 0) | (extended === 0 ? length : extended === 2 ? LENGTH_16 : LENGTH_64);
  if (extended === 2) header.writeUInt16BE(length, 2);
  if (extended === 8) header.writeBigUInt64BE(BigInt(length), 2);
  if (!masked) return Buffer.concat([header, frame.payload]);
  const mask = randomBytes(MASK_BYTES);
  mask.copy(header, 2 + extended);
  const payload = Buffer.from(frame.payload);
  for (let i = 0; i < payload.length; i += 1) payload[i]! ^= mask[i % MASK_BYTES]!;
  return Buffer.concat([header, payload]);
}

export function closePayload(code: number, reason: string): Buffer {
  const payload = Buffer.alloc(CLOSE_CODE_BYTES + Buffer.byteLength(reason));
  payload.writeUInt16BE(code, 0);
  payload.write(reason, CLOSE_CODE_BYTES);
  return payload;
}

/** The code of a close frame's payload; 1005 (none given) for an empty one. */
export function closeCode(payload: Buffer): number {
  const NO_STATUS = 1005;
  return payload.length >= CLOSE_CODE_BYTES ? payload.readUInt16BE(0) : NO_STATUS;
}

/** What the reader found: a whole frame, or a header that declares more than the reader accepts (its payload unread). */
export type ReadFrame = { kind: "frame"; frame: WireFrame } | { kind: "oversized"; opcode: number };

/** Frames from a byte stream; `maxPayload` bounds a frame's declared length (beyond it, `oversized` and nothing more). */
export class FrameReader {
  private buffer = Buffer.alloc(0);
  private readonly maxPayload: number;
  private stopped = false;

  constructor(maxPayload: number) {
    this.maxPayload = maxPayload;
  }

  push(chunk: Buffer): ReadFrame[] {
    if (this.stopped) return [];
    this.buffer = Buffer.concat([this.buffer, chunk]);
    const found: ReadFrame[] = [];
    for (;;) {
      if (this.buffer.length < 2) return found;
      const final = (this.buffer[0]! & 0x80) !== 0;
      const opcode = this.buffer[0]! & 0x0f;
      const masked = (this.buffer[1]! & 0x80) !== 0;
      const short = this.buffer[1]! & 0x7f;
      const extended = short === LENGTH_16 ? 2 : short === LENGTH_64 ? 8 : 0;
      if (this.buffer.length < 2 + extended) return found;
      const length = extended === 0 ? short : extended === 2 ? this.buffer.readUInt16BE(2) : Number(this.buffer.readBigUInt64BE(2));
      if (length > this.maxPayload) {
        this.stopped = true;
        found.push({ kind: "oversized", opcode });
        return found;
      }
      const start = 2 + extended + (masked ? MASK_BYTES : 0);
      if (this.buffer.length < start + length) return found;
      const payload = Buffer.from(this.buffer.subarray(start, start + length));
      if (masked) {
        const mask = this.buffer.subarray(2 + extended, start);
        for (let i = 0; i < payload.length; i += 1) payload[i]! ^= mask[i % MASK_BYTES]!;
      }
      this.buffer = this.buffer.subarray(start + length);
      found.push({ kind: "frame", frame: { final, opcode, payload } });
    }
  }
}

/** The four headers of a valid upgrade request with `key`. */
export function upgradeHeaders(key: string): Array<[string, string]> {
  return [["Upgrade", "websocket"], ["Connection", "Upgrade"], ["Sec-WebSocket-Key", key], ["Sec-WebSocket-Version", "13"]];
}

/** The answer to a request of the live route: a socket (status 101), or a refusal with its status and body. */
export type LiveAnswer =
  | { kind: "switched"; socket: RawLiveSocket }
  | { kind: "refused"; status: number; failure: Failure | null; cacheControl: string | undefined };

/** A client socket over TCP: masks its frames and counts the frames it sent and received. */
export class RawLiveSocket implements LiveWire {
  readonly connection: LiveConnection;
  readonly localPort: number;
  /** Frames written and frames read, control frames included. */
  sent = 0;
  received = 0;
  private readonly tcp: Socket;
  private ended = false;
  private ending = false;
  /** Resolves when the TCP connection has closed, from both sides. */
  readonly finished: Promise<void>;

  constructor(tcp: Socket, rest: Buffer, quiet: ((socket: RawLiveSocket) => () => boolean) | null) {
    this.tcp = tcp;
    this.localPort = tcp.localPort ?? 0;
    this.connection = new LiveConnection(this, quiet === null ? null : quiet(this));
    const reader = new FrameReader(MAX_FRAME_BYTES);
    const take = (chunk: Buffer): void => {
      for (const read of reader.push(chunk)) {
        if (this.connection.isClosed) return;
        if (read.kind === "oversized") return this.connection.invalidFrame(LIVE_CLOSE.fragmented);
        this.received += 1;
        const frame = read.frame;
        if (!frame.final || frame.opcode === OPCODE.continuation) return this.connection.invalidFrame(LIVE_CLOSE.fragmented);
        if (frame.opcode === OPCODE.binary) this.connection.binary(frame.payload);
        else if (frame.opcode === OPCODE.ping) this.connection.pinged(frame.payload);
        else if (frame.opcode === OPCODE.close) {
          this.connection.closed(closeCode(frame.payload));
          this.end();
        } else return this.connection.invalidFrame(LIVE_CLOSE.unsupported);
      }
    };
    tcp.on("data", take);
    let finish: () => void = () => undefined;
    this.finished = new Promise<void>((resolve) => { finish = resolve; });
    tcp.on("close", () => {
      this.ended = true;
      this.connection.closed(LIVE_CLOSE.abnormal);
      finish();
    });
    tcp.on("error", () => undefined);
    if (rest.length > 0) take(rest);
  }

  /** Whether the TCP connection has ended. */
  get gone(): boolean {
    return this.ended;
  }

  private write(frame: WireFrame): void {
    if (this.tcp.destroyed || this.tcp.writableEnded) return;
    this.sent += 1;
    this.tcp.write(encodeFrame(frame, true));
  }

  binary(bytes: Uint8Array, final: boolean): void {
    this.write({ final, opcode: OPCODE.binary, payload: Buffer.from(bytes) });
  }

  burst(frames: readonly Uint8Array[]): void {
    if (this.tcp.destroyed || this.tcp.writableEnded) return;
    this.sent += frames.length;
    this.tcp.write(Buffer.concat(frames.map((bytes) => encodeFrame({ final: true, opcode: OPCODE.binary, payload: Buffer.from(bytes) }, true))));
  }

  text(text: string): void {
    this.write({ final: true, opcode: OPCODE.text, payload: Buffer.from(text, "utf8") });
  }

  continuation(): void {
    this.write({ final: true, opcode: OPCODE.continuation, payload: Buffer.from([0]) });
  }

  pong(payload: Uint8Array): void {
    this.write({ final: true, opcode: OPCODE.pong, payload: Buffer.from(payload) });
  }

  close(code: number): void {
    this.write({ final: true, opcode: OPCODE.close, payload: closePayload(code, "") });
  }

  /** Ends the TCP connection from this side. */
  end(): void {
    this.ending = true;
    this.tcp.end();
  }

  /** Whether this side has ended the connection (or answered the server's close by ending it). */
  get endedHere(): boolean {
    return this.ending;
  }
}

interface Head {
  status: number;
  headers: Map<string, string[]>;
  rest: Buffer;
}

function parseHead(raw: Buffer, end: number): Head {
  const lines = raw.subarray(0, end).toString("latin1").split("\r\n");
  const status = /^HTTP\/1\.1 (\d{3})/.exec(lines[0] ?? "");
  if (status === null) throw new Error("not an HTTP/1.1 response");
  const headers = new Map<string, string[]>();
  for (const line of lines.slice(1)) {
    const colon = line.indexOf(":");
    const name = line.slice(0, colon).trim().toLowerCase();
    headers.set(name, [...(headers.get(name) ?? []), line.slice(colon + 1).trim()]);
  }
  return { status: Number(status[1]), headers, rest: raw.subarray(end + 4) };
}

/** Null until the terminating chunk. Never search for a delimiter inside the binary payload. */
function dechunk(body: Buffer): Buffer | null {
  const parts: Buffer[] = [];
  let at = 0;
  for (;;) {
    const lineEnd = body.indexOf("\r\n", at);
    if (lineEnd < 0) return null;
    const size = parseInt(body.subarray(at, lineEnd).toString("latin1"), 16);
    if (!Number.isSafeInteger(size) || size < 0) return null;
    at = lineEnd + 2 + size;
    if (at + 2 > body.length || body[at] !== 13 || body[at + 1] !== 10) return null;
    if (size === 0) return Buffer.concat(parts);
    parts.push(body.subarray(lineEnd + 2, at));
    at += 2;
  }
}

/**
 * One request of the live route on `origin` (`http://host:port`) with exactly the headers given (and `Host`). A 101
 * answer gives the socket, whose `quiet` (from a world that observes the service) is made from it; any other the body.
 */
export function requestLive(origin: string, method: "GET" | "POST", path: string, headers: ReadonlyArray<readonly [string, string]>,
  quiet: ((socket: RawLiveSocket) => () => boolean) | null): Promise<LiveAnswer> {
  const url = new URL(origin);
  return new Promise((resolve, reject) => {
    // Without Nagle's delay: a small frame after another waits for nothing, as a browser's does not.
    const tcp = connect({ host: url.hostname, port: Number(url.port), noDelay: true });
    let raw = Buffer.alloc(0);
    let head: Head | null = null;
    const finish = (): void => {
      if (head === null) {
        reject(new Error(`the connection ended before a complete response header (${raw.length} bytes received)`));
        return;
      }
      const body = head.headers.get("transfer-encoding")?.[0]?.toLowerCase() === "chunked" ? dechunk(head.rest) : head.rest;
      const types = head.headers.get("content-type");
      let failure: Failure | null = null;
      if (body !== null && types?.length === 1 && types[0]!.toLowerCase() === UEBA_MEDIA_TYPE) {
        try { failure = readFailure(head.status, body); } catch { /* not a typed refusal */ }
      }
      resolve({ kind: "refused", status: head.status, failure, cacheControl: head.headers.get("cache-control")?.join(", ") });
    };
    const onData = (chunk: Buffer): void => {
      if ((head?.rest.length ?? raw.length) + chunk.length > MAX_HANDSHAKE_BYTES) {
        tcp.destroy();
        return reject(new Error("oversized live handshake"));
      }
      if (head === null) {
        raw = Buffer.concat([raw, chunk]);
        const end = raw.indexOf("\r\n\r\n");
        if (end < 0) return;
        try { head = parseHead(raw, end); } catch (error) { tcp.destroy(); return reject(error); }
        if (head.status === 101) {
          tcp.off("data", onData);
          tcp.off("end", finish);
          const key = headers.find(([name]) => name.toLowerCase() === "sec-websocket-key")?.[1];
          if (key === undefined || head.headers.get("sec-websocket-accept")?.[0] !== acceptValue(key)) {
            tcp.destroy();
            reject(new Error("a 101 answer without the accept value of the key"));
            return;
          }
          resolve({ kind: "switched", socket: new RawLiveSocket(tcp, head.rest, quiet) });
          return;
        }
      } else {
        head.rest = Buffer.concat([head.rest, chunk]);
      }
      const length = head.headers.get("content-length")?.[0];
      const chunked = head.headers.get("transfer-encoding")?.[0]?.toLowerCase() === "chunked";
      if ((length !== undefined && head.rest.length >= Number(length)) || (chunked && dechunk(head.rest) !== null)) {
        tcp.destroy();
        finish();
      }
    };
    tcp.on("data", onData);
    tcp.on("end", finish);
    tcp.on("close", () => { if (head === null) finish(); });
    tcp.on("error", reject);
    tcp.on("connect", () => {
      const lines = [`${method} ${path} HTTP/1.1`, `Host: ${url.host}`, ...headers.map(([name, value]) => `${name}: ${value}`)];
      if (method === "POST") lines.push("Content-Length: 0");
      tcp.write(`${lines.join("\r\n")}\r\n\r\n`);
    });
  });
}
