/**
 * The page's one live socket (design 7.2, 9.5; the comment of `LiveFrame`). Frames are hints: a `room` frame says that
 * something was committed in a room the account may read, `rooms` says to read `whoami` and `rooms` again; nothing is
 * taken from a frame but which of the two to read. After every open the listener reads everything again (`opened`),
 * because nothing is sent on connecting and nothing missed is sent again.
 *
 * The page's heartbeat is its own `ping` every `pingMs`, naming the room a visible tab shows (the person's presence,
 * R31); each ping has its own deadline: a pong that does not come within `pongMs` of its ping ends the socket. A pong
 * answers its ping and every earlier one still awaited (the socket worked after they were sent); a ping sent early (a
 * change of the room shown) does not invalidate the one before it. A socket that ends is opened again after a back-off
 * that doubles from `firstRetryMs`; after `attempts` failures in a row the page gives up and is offline until the person
 * reconnects (or the browser reports that the network is back). 4401 ends the socket for good: the listener decides
 * whether the session ended or another account signed in. Only binary messages are accepted; a binary hint the page
 * cannot understand is taken as a `rooms` hint.
 */
import { BaboonCodecContext, decodeUeba, encodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { LiveFrame } from "@ponygirls/blabber-api/blabber/api/LiveFrame.js";
import { conforms, SHAPES } from "../../api-shapes/shapes.ts";

export const CLOSE_SIGNED_OUT = 4401;
const CLOSE_NORMAL = 1000;
// Browser WebSocket.close only admits 1000 and the application range 3000–4999.
const CLOSE_UNSUPPORTED = 4003;
const MAX_FRAME_BYTES = 65_536; // Config.MaxLiveFrameBytes
const SOCKET_OPEN = 1;

/** What the connection is doing; `nextAttemptAt` is when a reconnect starts (`null` while one is opening). */
export type LiveState =
  | { kind: "connecting" }
  | { kind: "live"; since: number }
  | { kind: "reconnecting"; failures: number; nextAttemptAt: number | null }
  | { kind: "offline" }
  | { kind: "signed-out" }
  | { kind: "stopped" };

export interface LiveTiming {
  pingMs: number;
  pongMs: number;
  /** How long an opening socket may take. */
  openMs: number;
  firstRetryMs: number;
  maxRetryMs: number;
  /** Failed attempts in a row before the page is offline. */
  attempts: number;
}
/** Design 9.5 and the contract suite's "For the dashboard": a ping every 10 s, its pong within 5 s. */
export const LIVE_TIMING: LiveTiming = Object.freeze({ pingMs: 10_000, pongMs: 5_000, openMs: 10_000, firstRetryMs: 1_000, maxRetryMs: 16_000, attempts: 6 });

/** The part of a browser `WebSocket` the connection uses. */
export interface SocketLike {
  readonly readyState: number;
  send(bytes: Uint8Array<ArrayBuffer>): void;
  close(code: number, reason?: string): void;
  onopen: (() => void) | null;
  onmessage: ((event: { data: unknown }) => void) | null;
  onclose: ((event: { code: number }) => void) | null;
}

export interface LiveRuntime {
  now(): number;
  /** In [0, 1): spreads the reconnects of many tabs. */
  random(): number;
  nonce(): string;
  open(): SocketLike;
  setTimeout(fn: () => void, ms: number): number;
  clearTimeout(id: number): void;
}

export interface LiveListener {
  state(state: LiveState): void;
  /** Something was committed in `room`. */
  room(room: string): void;
  /** Read `whoami` and `rooms` again. */
  rooms(): void;
  /** A socket opened: read everything again. */
  opened(): void;
  /** The socket was closed with 4401. */
  signedOut(): void;
  /** A pong answered: the time of the last heartbeat. */
  heartbeat(at: number): void;
}

/** A single compact `LiveFrame` with finite timestamps, or `null` for a malformed hint. */
export function readFrame(bytes: Uint8Array): LiveFrame | null {
  if (bytes.byteLength > MAX_FRAME_BYTES) return null;
  try {
    const frame = decodeUeba(LiveFrame.binCodec(), bytes);
    return conforms(SHAPES.LiveFrame, LiveFrame.jsonCodec().encode(BaboonCodecContext.Default, frame)) ? frame : null;
  } catch { return null; }
}

export function pingBytes(nonce: string, clientTs: number, room: string | null): Uint8Array<ArrayBuffer> {
  return encodeUeba(LiveFrame.binCodec(), new LiveFrame("ping", nonce, clientTs, undefined, room ?? undefined, undefined));
}

export class LiveConnection {
  private readonly listener: LiveListener;
  private readonly runtime: LiveRuntime;
  private readonly timing: LiveTiming;
  private socket: SocketLike | null = null;
  private current: LiveState = { kind: "connecting" };
  private failures = 0;
  private shown: string | null = null;
  /** The pings awaiting their pong, oldest first, each with its deadline's timer. */
  private awaited: Array<{ nonce: string; sent: number; deadline: number }> = [];
  private pingTimer: number | null = null;
  private openTimer: number | null = null;
  private retryTimer: number | null = null;

  constructor(listener: LiveListener, runtime: LiveRuntime, timing: LiveTiming) {
    this.listener = listener;
    this.runtime = runtime;
    this.timing = timing;
    this.connect();
  }

  get state(): LiveState { return this.current; }

  /** The room a visible tab shows, or `null` (hidden, or no room open); a change is reported at once. */
  show(room: string | null): void {
    if (room === this.shown) return;
    this.shown = room;
    if (this.socket !== null && this.socket.readyState === SOCKET_OPEN) this.ping();
  }

  /** The person asked to reconnect, or the browser says the network is back. */
  reconnect(): void {
    if (this.current.kind === "signed-out" || this.current.kind === "stopped" || this.current.kind === "live" || this.current.kind === "connecting") return;
    if (this.current.kind === "reconnecting" && this.current.nextAttemptAt === null) return;
    this.failures = 0;
    this.clear("retry");
    this.connect();
  }

  stop(): void {
    this.end({ kind: "stopped" });
  }

  private set(state: LiveState): void {
    this.current = state;
    this.listener.state(state);
  }

  private clear(timer: "ping" | "open" | "retry"): void {
    const id = timer === "ping" ? this.pingTimer : timer === "open" ? this.openTimer : this.retryTimer;
    if (id !== null) this.runtime.clearTimeout(id);
    if (timer === "ping") this.pingTimer = null; else if (timer === "open") this.openTimer = null; else this.retryTimer = null;
  }

  private connect(): void {
    if (this.current.kind === "reconnecting") this.set({ kind: "reconnecting", failures: this.failures, nextAttemptAt: null });
    else if (this.current.kind !== "connecting") this.set({ kind: "connecting" });
    const socket = this.runtime.open();
    this.socket = socket;
    this.openTimer = this.runtime.setTimeout(() => { this.openTimer = null; this.lost(socket); }, this.timing.openMs);
    socket.onopen = () => {
      if (this.socket !== socket) return;
      this.clear("open");
      this.ping();
      if (this.socket === socket) this.listener.opened();
    };
    socket.onmessage = (event) => {
      if (this.socket !== socket) return;
      if (!(event.data instanceof ArrayBuffer)) { this.lost(socket, CLOSE_UNSUPPORTED); return; }
      const frame = readFrame(new Uint8Array(event.data));
      // A frame the page cannot understand: the contract's comment on LiveFrame says nothing of one. Frames are hints, so
      // it is taken as the widest hint, read whoami and rooms again; the socket stays.
      if (frame === null || !this.frame(frame)) this.listener.rooms();
    };
    socket.onclose = (event) => {
      if (this.socket !== socket) return;
      if (event.code === CLOSE_SIGNED_OUT) {
        this.end({ kind: "signed-out" });
        this.listener.signedOut();
      } else this.lost(socket);
    };
  }

  /** A frame of a kind the page knows, with the members its kind needs; `false` for any other. */
  private frame(frame: LiveFrame): boolean {
    if (frame.kind === "pong" && frame.nonce !== undefined && frame.clientTs !== undefined) {
      const index = this.awaited.findIndex((ping) => ping.nonce === frame.nonce && ping.sent === frame.clientTs);
      if (index < 0) return true;
      for (const answered of this.awaited.splice(0, index + 1)) this.runtime.clearTimeout(answered.deadline);
      const now = this.runtime.now();
      this.failures = 0;
      if (this.current.kind !== "live") this.set({ kind: "live", since: now });
      this.listener.heartbeat(now);
      return true;
    }
    if (frame.kind === "room" && frame.room !== undefined) { this.listener.room(frame.room); return true; }
    if (frame.kind === "rooms") { this.listener.rooms(); return true; }
    return false;
  }

  /** Sends a ping now and schedules the next; a pong must answer it within `pongMs`. The deadline is armed first: a
   * ping that cannot be made or sent ends the socket like a pong that does not come, never leaves it without one. */
  private ping(): void {
    const socket = this.socket;
    if (socket === null) return;
    this.clear("ping");
    const deadline = this.runtime.setTimeout(() => this.lost(socket), this.timing.pongMs);
    try {
      const sent = this.runtime.now();
      const nonce = this.runtime.nonce();
      this.awaited.push({ nonce, sent, deadline });
      socket.send(pingBytes(nonce, sent, this.shown));
    } catch {
      this.runtime.clearTimeout(deadline);
      this.lost(socket);
      return;
    }
    this.pingTimer = this.runtime.setTimeout(() => { this.pingTimer = null; this.ping(); }, this.timing.pingMs);
  }

  /** The socket ended or failed: close it and try again after the back-off, or give up. */
  private lost(socket: SocketLike, closeCode = CLOSE_NORMAL): void {
    if (this.socket !== socket) return;
    this.drop(closeCode);
    this.failures++;
    if (this.failures >= this.timing.attempts) { this.set({ kind: "offline" }); return; }
    const base = Math.min(this.timing.maxRetryMs, this.timing.firstRetryMs * 2 ** (this.failures - 1));
    const delay = Math.round(base * (0.5 + this.runtime.random() / 2));
    this.set({ kind: "reconnecting", failures: this.failures, nextAttemptAt: this.runtime.now() + delay });
    this.retryTimer = this.runtime.setTimeout(() => { this.retryTimer = null; this.connect(); }, delay);
  }

  private drop(closeCode = CLOSE_NORMAL): void {
    const socket = this.socket;
    this.socket = null;
    for (const ping of this.awaited.splice(0)) this.runtime.clearTimeout(ping.deadline);
    this.clear("ping"); this.clear("open"); this.clear("retry");
    if (socket !== null) {
      socket.onopen = null; socket.onmessage = null; socket.onclose = null;
      try { socket.close(closeCode, closeCode === CLOSE_UNSUPPORTED ? "binary UEBA required" : undefined); } catch { /* a socket that never opened may refuse; it is dropped either way */ }
    }
  }

  private end(state: LiveState): void {
    this.drop();
    this.set(state);
  }
}
