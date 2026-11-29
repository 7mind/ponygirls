/**
 * The live socket of the in-memory service (the comment of `LiveFrame`; rulings R30 to R33; `blabber/README.md`, "The
 * live socket"). A socket owes its client data, never rendered frames: a close when one is due, the control frames
 * (pongs and the heartbeat's pings), whether `rooms` is due, and the rooms pending for it. Its writer runs one event-loop
 * turn after something became owed and takes one frame at a time: a close (which discards everything else), else a
 * control frame, else `rooms` when it is due, else one pending room with the room's head now. So commits that come
 * before the writer runs are coalesced per room. Before anything but a close the session is checked; for `rooms` or a
 * room the hub reads every room the account may read now: a pending room outside it is dropped and makes `rooms` due,
 * as does a change of that set or of the administrator role since the socket's last read (its first read, when the
 * socket opens, sends nothing).
 *
 * A socket's ping names the room a visible tab shows, or none: the socket's report (ruling R31). The hub tells the
 * service when a report starts (`shows`, at every ping that names the room) and when the account's last report of a
 * room ends (`withdrawn`): the next ping names another room or none, or the socket ends for any reason.
 *
 * Time is the injected scheduler's: the heartbeat checks the session every `heartbeatMs` and sends a control ping; a
 * socket that did not answer the previous one by then is closed with 1001. Control frames beyond `queuedFrames` or
 * `queuedBytes` close the socket with 1013. A change of an account (`accountChanged`) wakes its sockets: the session is
 * checked (4401 when it ended) and `rooms` is sent. A test may hold hints back on the clock (`delayHints`), as a slow
 * writer would; they are coalesced while held.
 */
import { randomBytes } from "node:crypto";
import { LiveFrame, LiveFrame_JsonCodec } from "@ponygirls/blabber-api/blabber/api/LiveFrame.js";
import { LIVE_CLOSE, LIVE_KIND, LiveConnection, type LiveWire, type ServerCloseCode } from "../live.ts";
import type { LiveLimits } from "../limits.ts";
import { CODEC_CONTEXT } from "../operations.ts";
import type { Scheduler } from "./clock.ts";

/** The browser session a socket was opened with. */
export interface LiveCaller {
  account: string;
  credentialId: string;
  administrator: boolean;
}

/** What the hub asks of the service. */
export interface LiveState {
  /** Whether the session still authenticates, and whether its account is an administrator now; null when it does not. */
  standing(caller: LiveCaller): { administrator: boolean } | null;
  /** Every room the account may read now, with its head. */
  readable(account: string, administrator: boolean): Map<string, number>;
  /** The accounts with a participant in the room, active or left. */
  members(room: string): Set<string>;
  /** A visible tab of the account's person shows the room. */
  shows(account: string, room: string): void;
  /** No socket of the account reports the room any more. */
  withdrawn(account: string, room: string): void;
}

/** What the hub writes to a socket's client. */
export interface LivePeer {
  text(text: string): void;
  ping(payload: Buffer): void;
  /** A close frame: the socket's last. */
  close(code: ServerCloseCode): void;
  /** Ends the connection without a close frame. */
  drop(): void;
}

/** What a socket's transport reports from its client. */
export interface LiveEndpoint {
  /** A text frame; `final` false: a fragment. */
  text(text: string, final: boolean): void;
  /** A frame whose declared length exceeds `frameBytes`, before its payload is read. */
  oversized(): void;
  binary(): void;
  continuation(): void;
  pong(payload: Buffer): void;
  close(): void;
  /** The connection ended, however. */
  ended(): void;
}

/** A client's nonce: 1 to this many characters (code points), without control characters. */
const MAX_NONCE_CHARS = 64;
const HEARTBEAT_NONCE_BYTES = 8;
const ROOM_ID = /^[a-z0-9][a-z0-9._-]{0,62}$/;
const CONTROL = /\p{Cc}/u;
const PING_MEMBERS = ["clientTs", "head", "kind", "nonce", "room", "serverTs"];

type Control = { kind: "text"; text: string } | { kind: "ping"; payload: Buffer };

interface Socket {
  caller: LiveCaller | null;
  peer: LivePeer;
  closing: ServerCloseCode | null;
  closed: boolean;
  control: Control[];
  pending: Set<string>;
  /** Hints held back by `delayHints`, and the timer that releases them. */
  held: Set<string>;
  release: unknown;
  roomsDue: boolean;
  /** The account changed: the writer checks the session and sends `rooms`. */
  changed: boolean;
  known: Set<string> | undefined;
  administrator: boolean;
  awaiting: Buffer | null;
  timer: unknown;
  scheduled: boolean;
}

interface Ping {
  nonce: string;
  clientTs: number;
  room: string | undefined;
}

/** A JSON scalar of a flat object: a string, a number, null, true or false. */
type Scalar = string | number | boolean | null;
const NUMBER = /^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?/;
const LITERALS: ReadonlyArray<[string, Scalar]> = [["null", null], ["true", true], ["false", false]];

/**
 * The members of a JSON object whose values are scalars, in order and with repetitions; null for anything else (an
 * array or object as a value, a syntax error, text after the object). It reads each member before anything is collapsed,
 * is bounded by the text, and never throws.
 */
export function flatMembers(text: string): Array<[string, Scalar]> | null {
  let at = 0;
  const blank = (): void => { while (at < text.length && /[ \t\n\r]/.test(text[at]!)) at += 1; };
  const string = (): string | null => {
    if (text[at] !== "\"") return null;
    const start = at;
    at += 1;
    while (at < text.length && text[at] !== "\"") at += text[at] === "\\" ? 2 : 1;
    if (at >= text.length) return null;
    at += 1;
    try {
      return JSON.parse(text.slice(start, at)) as string;
    } catch {
      return null;
    }
  };
  const scalar = (): { value: Scalar } | null => {
    if (text[at] === "\"") {
      const value = string();
      return value === null ? null : { value };
    }
    const number = NUMBER.exec(text.slice(at));
    if (number !== null) {
      at += number[0].length;
      return { value: Number(number[0]) };
    }
    for (const [word, value] of LITERALS) {
      if (text.startsWith(word, at)) {
        at += word.length;
        return { value };
      }
    }
    return null;
  };
  const members: Array<[string, Scalar]> = [];
  blank();
  if (text[at] !== "{") return null;
  at += 1;
  blank();
  if (text[at] === "}") at += 1;
  else {
    for (;;) {
      blank();
      const name = string();
      if (name === null) return null;
      blank();
      if (text[at] !== ":") return null;
      at += 1;
      blank();
      const value = scalar();
      if (value === null) return null;
      members.push([name, value.value]);
      blank();
      if (text[at] === ",") { at += 1; continue; }
      if (text[at] === "}") { at += 1; break; }
      return null;
    }
  }
  blank();
  return at === text.length ? members : null;
}

/**
 * A ping, judged as the server judges it: exactly the six members of `LiveFrame`, each once, every value a scalar;
 * `kind` "ping"; `nonce` 1 to 64 characters without control characters; `clientTs` a number finite as a 64-bit float;
 * `serverTs` and `head` null; `room` null or a room id. Anything else is null (closed with 1007).
 */
export function parsePing(text: string): Ping | null {
  const members = flatMembers(text);
  if (members === null) return null;
  if (JSON.stringify(members.map(([name]) => name).sort()) !== JSON.stringify(PING_MEMBERS)) return null;
  const value = new Map(members);
  const kind = value.get("kind");
  const nonce = value.get("nonce");
  const clientTs = value.get("clientTs");
  const room = value.get("room");
  if (kind !== LIVE_KIND.ping || typeof nonce !== "string" || nonce === "" || [...nonce].length > MAX_NONCE_CHARS || CONTROL.test(nonce)) return null;
  if (typeof clientTs !== "number" || !Number.isFinite(clientTs) || value.get("serverTs") !== null || value.get("head") !== null) return null;
  if (room !== null && (typeof room !== "string" || !ROOM_ID.test(room))) return null;
  return { nonce, clientTs, room: room === null ? undefined : room };
}

function frameText(frame: LiveFrame): string {
  return JSON.stringify(LiveFrame_JsonCodec.instance.encode(CODEC_CONTEXT, frame));
}

function sameSet(a: Set<string>, b: Set<string>): boolean {
  return a.size === b.size && [...a].every((item) => b.has(item));
}

export class MemoryLive {
  private readonly scheduler: Scheduler;
  private readonly limits: LiveLimits;
  private readonly state: LiveState;
  private readonly sockets = new Set<Socket>();
  /** The room each socket reports as shown by a visible tab. */
  private readonly reports = new Map<Socket, string>();
  /** Sockets whose writer is due to run. */
  private readonly due = new Set<Socket>();
  /** How long hints are held back before the writer may send them; 0: not held. */
  private hintDelayMs = 0;

  constructor(scheduler: Scheduler, limits: LiveLimits, state: LiveState) {
    this.scheduler = scheduler;
    this.limits = limits;
    this.state = state;
  }

  /**
   * A socket switched protocols. `caller` null: no valid credential, closed with 4401 at once. A socket beyond the
   * account's or the session's limit is closed with 1013 at once.
   */
  open(caller: LiveCaller | null, peer: LivePeer): LiveEndpoint {
    const socket: Socket = {
      caller, peer, closing: null, closed: false, control: [], pending: new Set(), held: new Set(), release: null, roomsDue: false, changed: false, known: undefined,
      administrator: caller === null ? false : caller.administrator, awaiting: null, timer: null, scheduled: false,
    };
    if (caller === null) {
      this.shut(socket, LIVE_CLOSE.signedOut);
    } else {
      const account = [...this.sockets].filter((open) => open.caller?.account === caller.account);
      if (account.length >= this.limits.socketsPerAccount || account.filter((open) => open.caller?.credentialId === caller.credentialId).length >= this.limits.socketsPerSession) {
        this.shut(socket, LIVE_CLOSE.tryLater);
      } else {
        this.sockets.add(socket);
        this.arm(socket);
        this.wake(socket);
      }
    }
    return {
      text: (text, final) => this.receive(socket, () => {
        if (!final) return this.shut(socket, LIVE_CLOSE.fragmented);
        if (Buffer.byteLength(text, "utf8") > this.limits.frameBytes) return this.drop(socket);
        const ping = parsePing(text);
        if (ping === null) return this.shut(socket, LIVE_CLOSE.invalid);
        this.report(socket, ping.room);
        this.enqueue(socket, { kind: "text", text: frameText(new LiveFrame(LIVE_KIND.pong, ping.nonce, ping.clientTs, this.scheduler.now(), undefined, undefined)) });
      }),
      oversized: () => { if (!socket.closed) this.drop(socket); },
      binary: () => this.receive(socket, () => this.shut(socket, LIVE_CLOSE.unsupported)),
      continuation: () => this.receive(socket, () => this.shut(socket, LIVE_CLOSE.fragmented)),
      pong: (payload) => this.receive(socket, () => { if (socket.awaiting !== null && socket.awaiting.equals(payload)) socket.awaiting = null; }),
      close: () => this.receive(socket, () => this.shut(socket, LIVE_CLOSE.peerClosed)),
      ended: () => this.finish(socket),
    };
  }

  /** Something was committed in `room`: it becomes pending for the sockets that may be concerned with it. */
  committed(room: string): void {
    const members = this.state.members(room);
    for (const socket of this.sockets) {
      if (socket.closing !== null || socket.caller === null) continue;
      if (!(members.has(socket.caller.account) || socket.administrator || socket.known?.has(room) === true)) continue;
      if (this.hintDelayMs === 0) {
        socket.pending.add(room);
        this.wake(socket);
      } else {
        socket.held.add(room);
        if (socket.release === null) {
          socket.release = this.scheduler.setTimeout(() => {
            socket.release = null;
            for (const held of socket.held) socket.pending.add(held);
            socket.held.clear();
            this.wake(socket);
          }, this.hintDelayMs);
        }
      }
    }
  }

  /** The session ended (a logout, a login that replaced it): its sockets close with 4401 now. */
  endSession(credentialId: string): void {
    for (const socket of this.sockets) if (socket.caller?.credentialId === credentialId) this.shut(socket, LIVE_CLOSE.signedOut);
  }

  /** Something about the account changed (its role, its being enabled): its sockets check the session and send `rooms` now. */
  accountChanged(account: string): void {
    for (const socket of this.sockets) {
      if (socket.caller?.account !== account || socket.closing !== null) continue;
      socket.changed = true;
      this.wake(socket);
    }
  }

  /** Test fixture: room hints are held back for `ms` on the clock before the writer may send them (0: not held). */
  delayHints(ms: number): void {
    this.hintDelayMs = ms;
  }

  /** The service ends: every socket ends without a close frame, and its report with it. */
  shutdown(): void {
    for (const socket of [...this.sockets]) this.drop(socket);
  }

  /** Test fixture: the account's open sockets close with `code`, as if its cause had happened. */
  closeSockets(account: string, code: ServerCloseCode): void {
    for (const socket of this.sockets) if (socket.caller?.account === account) this.shut(socket, code);
  }

  /** Test fixture: an outage of the store or the account system while checking; every open socket closes with 1013. */
  outage(): void {
    for (const socket of this.sockets) this.shut(socket, LIVE_CLOSE.tryLater);
  }

  /** Open sockets. */
  count(): number {
    return this.sockets.size;
  }

  /** No socket's writer is due. */
  idle(): boolean {
    return this.due.size === 0;
  }

  private receive(socket: Socket, work: () => void): void {
    if (socket.closing !== null || socket.closed || socket.caller === null) return;
    if (this.state.standing(socket.caller) === null) return this.shut(socket, LIVE_CLOSE.signedOut);
    work();
  }

  /** The first close wins and discards everything else the socket owes. */
  private shut(socket: Socket, code: ServerCloseCode): void {
    if (socket.closing !== null || socket.closed) return;
    socket.closing = code;
    socket.control = [];
    socket.pending.clear();
    socket.held.clear();
    this.scheduler.clearTimeout(socket.release);
    socket.release = null;
    socket.roomsDue = false;
    socket.changed = false;
    this.wake(socket);
  }

  private drop(socket: Socket): void {
    this.finish(socket);
    socket.peer.drop();
  }

  /** A control frame for the writer; beyond `queuedFrames` or `queuedBytes` the socket closes with 1013 instead. */
  private enqueue(socket: Socket, frame: Control): void {
    const queued = [...socket.control, frame];
    const bytes = queued.reduce((sum, control) => sum + (control.kind === "text" ? Buffer.byteLength(control.text, "utf8") : control.payload.length), 0);
    if (queued.length > this.limits.queuedFrames || bytes > this.limits.queuedBytes) return this.shut(socket, LIVE_CLOSE.tryLater);
    socket.control.push(frame);
    this.wake(socket);
  }

  private arm(socket: Socket): void {
    socket.timer = this.scheduler.setTimeout(() => {
      if (socket.closing !== null || socket.closed || socket.caller === null) return;
      if (this.state.standing(socket.caller) === null) this.shut(socket, LIVE_CLOSE.signedOut);
      else if (socket.awaiting !== null) this.shut(socket, LIVE_CLOSE.heartbeatMissed);
      else {
        socket.awaiting = randomBytes(HEARTBEAT_NONCE_BYTES);
        this.enqueue(socket, { kind: "ping", payload: socket.awaiting });
        this.arm(socket);
      }
    }, this.limits.heartbeatMs);
  }

  private wake(socket: Socket): void {
    if (socket.scheduled || socket.closed) return;
    socket.scheduled = true;
    this.due.add(socket);
    setImmediate(() => {
      socket.scheduled = false;
      this.due.delete(socket);
      this.write(socket);
    });
  }

  /** The writer: every frame the socket owes now, one at a time. */
  private write(socket: Socket): void {
    for (;;) {
      if (socket.closed) return;
      if (socket.closing !== null) {
        const code = socket.closing;
        // As the server: the close frame is written, then the socket is released and its report ends.
        socket.peer.close(code);
        this.finish(socket);
        return;
      }
      const caller = socket.caller;
      if (caller === null) throw new Error("a socket without a caller is closed at once");
      if (socket.control.length === 0 && socket.pending.size === 0 && !socket.roomsDue && !socket.changed && socket.known !== undefined) return;
      const standing = this.state.standing(caller);
      if (standing === null) {
        this.shut(socket, LIVE_CLOSE.signedOut);
        continue;
      }
      const control = socket.control.shift();
      if (control !== undefined) {
        if (control.kind === "text") socket.peer.text(control.text);
        else socket.peer.ping(control.payload);
        continue;
      }
      const readable = this.state.readable(caller.account, standing.administrator);
      const rooms = new Set(readable.keys());
      const rejected = [...socket.pending].filter((room) => !rooms.has(room));
      const listChanged = socket.known !== undefined && (!sameSet(socket.known, rooms) || socket.administrator !== standing.administrator);
      socket.known = rooms;
      socket.administrator = standing.administrator;
      for (const room of rejected) socket.pending.delete(room);
      if (socket.changed || socket.roomsDue || rejected.length > 0 || listChanged) {
        socket.changed = false;
        socket.roomsDue = false;
        socket.peer.text(frameText(new LiveFrame(LIVE_KIND.rooms, undefined, undefined, undefined, undefined, undefined)));
        continue;
      }
      const room = [...socket.pending].sort()[0];
      if (room === undefined) return;
      socket.pending.delete(room);
      socket.peer.text(frameText(new LiveFrame(LIVE_KIND.room, undefined, undefined, undefined, room, readable.get(room))));
    }
  }

  /** The socket is done: it is forgotten, its heartbeat stops and its report ends. */
  private finish(socket: Socket): void {
    if (socket.closed) return;
    socket.closed = true;
    this.scheduler.clearTimeout(socket.timer);
    this.scheduler.clearTimeout(socket.release);
    if (this.sockets.delete(socket)) this.report(socket, undefined);
  }

  /** The room `socket` reports now (none: it reports none). A room it stops reporting is withdrawn unless another
   * socket of the account reports it. */
  private report(socket: Socket, room: string | undefined): void {
    const caller = socket.caller;
    if (caller === null) return;
    const previous = this.reports.get(socket);
    if (room === undefined) this.reports.delete(socket);
    else this.reports.set(socket, room);
    if (previous !== undefined && previous !== room
      && ![...this.reports].some(([other, shown]) => other.caller?.account === caller.account && shown === previous)) {
      this.state.withdrawn(caller.account, previous);
    }
    if (room !== undefined) this.state.shows(caller.account, room);
  }
}

/**
 * A socket of the in-memory service without a network: `open` is the service's upgrade with the transport given; every
 * frame is delivered one event-loop turn after it is sent, either way. Its `quiet` holds when nothing is in flight and
 * the service's writers are idle.
 */
export function directLive(open: (peer: LivePeer) => LiveEndpoint, idle: () => boolean): LiveConnection {
  const inFlight: Array<() => void> = [];
  let ended = false;
  let endpoint: LiveEndpoint | null = null;
  const deliver = (work: () => void): void => {
    inFlight.push(work);
    setImmediate(() => {
      inFlight.splice(inFlight.indexOf(work), 1);
      work();
    });
  };
  const toServer = (work: (to: LiveEndpoint) => void): void => {
    if (ended) return;
    deliver(() => { if (endpoint !== null && !ended) work(endpoint); });
  };
  const wire: LiveWire = {
    text: (text, final) => toServer((to) => to.text(text, final)),
    burst: (texts) => toServer((to) => { for (const text of texts) to.text(text, true); }),
    binary: () => toServer((to) => to.binary()),
    continuation: () => toServer((to) => to.continuation()),
    pong: (payload) => toServer((to) => to.pong(Buffer.from(payload))),
    close: () => toServer((to) => to.close()),
    end: () => {
      if (ended) return;
      ended = true;
      deliver(() => endpoint?.ended());
      connection.closed(LIVE_CLOSE.abnormal);
    },
  };
  const connection = new LiveConnection(wire, () => inFlight.length === 0 && idle());
  const end = (code: number): void => {
    ended = true;
    endpoint?.ended();
    connection.closed(code);
  };
  endpoint = open({
    text: (text) => deliver(() => connection.text(text)),
    ping: (payload) => deliver(() => connection.pinged(payload)),
    close: (code) => deliver(() => end(code)),
    drop: () => deliver(() => end(LIVE_CLOSE.abnormal)),
  });
  return connection;
}
