/**
 * The live socket of contract 0.2.0 (`GET /api/v1/live`, the comment of `LiveFrame`; rulings R30 to R33) as a client
 * sees it, whatever carries it: the close codes, the kinds of frames, the encoding of a ping and the strict reading of
 * a server's frame, and `LiveConnection`, the client end of one socket over a `LiveWire` (the in-memory service's direct
 * transport or a WebSocket over TCP, `websocket.ts`). Frames are hints: none carries a fact that the ordinary routes do
 * not give, so a client that misses one catches up with `history` and `rooms`.
 */
import { decodeUeba, encodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { LiveFrame } from "@ponygirls/blabber-api/blabber/api/LiveFrame.js";
import { BlabberFailure, CLIENT_CODE } from "./client.ts";

export const LIVE_PATH = "/api/v1/live";

/** The close codes of ruling R30, which the server sends; `abnormal` is the client's own: no close frame was received. */
export const LIVE_CLOSE = {
  /** Not signed in, or the session ended. */
  signedOut: 4401,
  /** The peer closed. */
  peerClosed: 1000,
  /** The server's heartbeat was not answered. */
  heartbeatMissed: 1001,
  /** An unsupported frame, including a legacy text frame. */
  unsupported: 1003,
  /** A binary frame that is not a valid ping. */
  invalid: 1007,
  /** A fragmented message. */
  fragmented: 1009,
  /** Too many sockets, too many frames waiting, or an outage: retry later. */
  tryLater: 1013,
  /** RFC 6455: the connection ended without a close frame. Never sent by a server. */
  abnormal: 1006,
} as const;
export type LiveCloseCode = (typeof LIVE_CLOSE)[keyof typeof LIVE_CLOSE];
/** The codes a server sends. */
export type ServerCloseCode = Exclude<LiveCloseCode, typeof LIVE_CLOSE.abnormal>;

export const LIVE_KIND = { ping: "ping", pong: "pong", room: "room", rooms: "rooms" } as const;

/** What a socket's client learns, in order: a binary frame of the server, or the end of the socket with its close code. */
export type LiveEvent = { kind: "frame"; frame: LiveFrame } | { kind: "closed"; code: number };

/** The encoding of a client's ping (`room`: the room a visible tab shows, or none). */
export function pingBytes(nonce: string, clientTs: number, room: string | undefined): Uint8Array {
  return encodeUeba(LiveFrame.binCodec(), new LiveFrame(LIVE_KIND.ping, nonce, clientTs, undefined, room, undefined));
}

/** One complete `LiveFrame`; timestamps, when given, must be finite. */
export function readServerFrame(bytes: Uint8Array): LiveFrame {
  const frame = decodeUeba(LiveFrame.binCodec(), bytes);
  if ([frame.clientTs, frame.serverTs].some((ts) => ts !== undefined && !Number.isFinite(ts))) throw new Error("a nonfinite timestamp");
  return frame;
}

/** The client end of one socket as the contract suite drives it; a browser sends only pings and answers the heartbeat. */
export interface LiveClient {
  /** Sends a ping; `room` names the room a visible tab shows (the socket's presence report, ruling R31). */
  ping(nonce: string, clientTs: number, room: string | undefined): void;
  /** Sends one binary frame as given; `final` false sends a fragment. */
  sendBinary(bytes: Uint8Array, final: boolean): void;
  /** Sends these whole binary frames in one write of the transport, so that they arrive together. */
  sendBurst(frames: readonly Uint8Array[]): void;
  /** A legacy frame, for refusal cases only. */
  sendText(text: string): void;
  /** Sends a continuation frame without a fragment before it. */
  sendContinuation(): void;
  /** Whether the server's control pings are answered (a browser always answers them). Initially they are. */
  answerHeartbeats(answer: boolean): void;
  /** The control pings of the server received so far. */
  readonly heartbeats: number;
  /**
   * The next event. In a world that observes the service, fails when none has come and the service owes none; elsewhere
   * it waits for one. After the closing event it fails.
   */
  next(): Promise<LiveEvent>;
  /** Every event that has come and was not taken by `next`, in order; they are taken. */
  drain(): LiveEvent[];
  /**
   * Resolves once everything sent either way has arrived and the service owes this socket nothing; only a world that
   * observes the service can tell (`observesPulls`).
   */
  settled(): Promise<void>;
  /** Sends a close frame (1000) and stops answering; the server's close follows as an event. */
  close(): void;
  /** Ends the transport without a close frame, as a tab that goes away does; the closing event has no code (1006). */
  abort(): void;
}

/** The client's outbound side of one socket, as its transport carries it. */
export interface LiveWire {
  binary(bytes: Uint8Array, final: boolean): void;
  burst(frames: readonly Uint8Array[]): void;
  text(text: string): void;
  continuation(): void;
  pong(payload: Uint8Array): void;
  close(code: number): void;
  /** Ends the transport without a close frame. */
  end(): void;
}

/** Event-loop turns `next` and `settled` let pass, in a world that observes the service, before they fail. */
const QUIET_TURNS = 10_000;

function turn(): Promise<void> {
  return new Promise((resolve) => setImmediate(resolve));
}

/**
 * The client end of a socket over a `LiveWire`. The transport reports what arrives (`binary`, `pinged`, `closed`); `quiet`,
 * given by a world that observes the service, tells whether nothing is in flight for this socket and nothing owed.
 */
export class LiveConnection implements LiveClient {
  private readonly wire: LiveWire;
  private readonly quiet: (() => boolean) | null;
  private readonly events: LiveEvent[] = [];
  private answering = true;
  private ended = false;
  private failure: BlabberFailure | undefined;
  private delivered = false;
  private arrived: (() => void) | null = null;
  heartbeats = 0;

  constructor(wire: LiveWire, quiet: (() => boolean) | null) {
    this.wire = wire;
    this.quiet = quiet;
  }

  /** A binary frame of the server arrived. */
  binary(bytes: Uint8Array): void {
    if (this.ended) throw new Error("a frame after the socket ended");
    try {
      this.push({ kind: "frame", frame: readServerFrame(bytes) });
    } catch {
      this.invalidFrame(LIVE_CLOSE.invalid);
    }
  }

  /** A bad server frame is not a close received from the server. Fail the reader, even if it is already waiting. */
  invalidFrame(code: number): void {
    if (this.ended) return;
    this.failure = new BlabberFailure(CLIENT_CODE.invalidResponse, `expected a complete binary UEBA live frame (${code})`, null, null, null);
    this.wire.close(code);
    this.closed(code);
    this.wire.end();
  }

  /** A control ping of the server arrived. */
  pinged(payload: Uint8Array): void {
    this.heartbeats += 1;
    if (this.answering && !this.ended) this.wire.pong(payload);
  }

  /** The socket ended: by a close frame with its code, or without one (`LIVE_CLOSE.abnormal`). Later reports are ignored. */
  closed(code: number): void {
    if (this.ended) return;
    this.ended = true;
    this.push({ kind: "closed", code });
  }

  get isClosed(): boolean {
    return this.ended;
  }

  private push(event: LiveEvent): void {
    this.events.push(event);
    const wake = this.arrived;
    this.arrived = null;
    if (wake !== null) wake();
  }

  ping(nonce: string, clientTs: number, room: string | undefined): void {
    this.wire.binary(pingBytes(nonce, clientTs, room), true);
  }

  sendBinary(bytes: Uint8Array, final: boolean): void {
    this.wire.binary(bytes, final);
  }

  sendBurst(frames: readonly Uint8Array[]): void {
    this.wire.burst(frames);
  }

  sendText(text: string): void {
    this.wire.text(text);
  }

  sendContinuation(): void {
    this.wire.continuation();
  }

  answerHeartbeats(answer: boolean): void {
    this.answering = answer;
  }

  async next(): Promise<LiveEvent> {
    for (let turns = 0; ; turns += 1) {
      if (this.failure !== undefined) throw this.failure;
      const event = this.events.shift();
      if (event !== undefined) {
        if (event.kind === "closed") this.delivered = true;
        return event;
      }
      if (this.delivered) throw new BlabberFailure(CLIENT_CODE.network, "the socket has closed", null, null, null);
      if (this.quiet === null) {
        await new Promise<void>((resolve) => { this.arrived = resolve; });
        continue;
      }
      if (this.quiet() || turns >= QUIET_TURNS) throw new BlabberFailure(CLIENT_CODE.network, "no live frame came and the service owes none", null, null, null);
      await turn();
    }
  }

  drain(): LiveEvent[] {
    if (this.failure !== undefined) throw this.failure;
    const taken = this.events.splice(0);
    if (taken.some((event) => event.kind === "closed")) this.delivered = true;
    return taken;
  }

  async settled(): Promise<void> {
    const quiet = this.quiet;
    if (quiet === null) throw new Error("this world cannot tell when a socket has settled");
    for (let turns = 0; !quiet(); turns += 1) {
      if (this.failure !== undefined) throw this.failure;
      if (turns >= QUIET_TURNS) throw new Error("the socket did not settle");
      await turn();
    }
    if (this.failure !== undefined) throw this.failure;
  }

  close(): void {
    this.answering = false;
    if (!this.ended) this.wire.close(LIVE_CLOSE.peerClosed);
  }

  abort(): void {
    this.answering = false;
    if (!this.ended) this.wire.end();
  }
}
