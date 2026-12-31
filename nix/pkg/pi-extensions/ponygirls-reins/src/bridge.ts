import { ClientFrame_Finish, ClientFrame_Publish, ClientFrame_Transcript } from "@ponygirls/reins-api/reins/api/ClientFrame.js";
import { Command_Prompt, Command_Rename, type Command } from "@ponygirls/reins-api/reins/api/Command.js";
import { Failure } from "@ponygirls/reins-api/reins/api/Failure.js";
import { Presence } from "@ponygirls/reins-api/reins/api/Presence.js";
import { type Result, Result_Refused, Result_Renamed, Result_Submitted } from "@ponygirls/reins-api/reins/api/Result.js";
import { completed, type RemoteAction } from "./activity.ts";
import type { ProjectInbox } from "./inbox.ts";
import { abbreviated, dispatch, encode, ending, MAX_NAME } from "./protocol.ts";
import type { Access } from "./settings.ts";
import { LIMITS, oneLine, plainLine, type Spoken, type Step, type Tail } from "./transcript.ts";

export const TIMING = Object.freeze({ pollMs: 1_000, handshakeMs: 15_000, pingTimeoutMs: 60_000, retryMs: 1_000, maxRetryMs: 60_000 });
/** The transcript waits while the socket holds more than this: it is the one thing sent in bulk, and a later poll
 * sends what is newest then. */
export const DRAINED_BYTES = 64 * 1024;
const frame = (step: Step): Uint8Array => encode(new ClientFrame_Transcript(step.reset, [...step.entries]));
const LABEL_LENGTH = 256;
const HOST_LENGTH = 255;
const PATH_LENGTH = 1024;
/** What a list shows of a session is one line of bounded length: the server takes nothing else. A name keeps the
 * spaces inside it. */
const label = (text: string, limit = LABEL_LENGTH): string => abbreviated(plainLine(text).trim(), limit);

export interface Clock {
  now(): number;
  timestamp(): string;
  every(ms: number, fn: () => void): () => void;
}

export interface Session {
  readonly sessionId: string;
  current(): boolean;
  access(): Access;
  name(): string;
  /** The beginning of the session's first prompt on one line, or empty before it. */
  firstMessage(): string;
  /** When the session was created, if its journal says. */
  startedAt(): string | undefined;
  /** The last prompt or reply written in it; `null` where nobody has spoken. */
  spoken(): Spoken | null;
  isIdle(): boolean;
  offer(text: string): void;
  /** Gives the session a name, or with an empty one takes its name away. Returns the name it then has. */
  rename(name: string): string;
  record(action: RemoteAction): void;
  /** A reader of the session's recent conversation that has sent nothing yet. */
  tail(): Tail;
}

/** `user` and `cwd`: who runs this Pi and in which directory, as a person would write them (the home as `~`). */
export interface LocalProject {
  readonly host: string;
  readonly user: string;
  readonly cwd: string;
  readonly project: string;
  readonly projectKey: string;
  openInbox(): Pick<ProjectInbox, "inboxVersion" | "execute" | "close">;
}

export interface Credentials { readonly url: string; readonly token: string }
export interface Events {
  opened(): void;
  ping(): void;
  received(data: Uint8Array): void;
  disconnected(reason?: "protocol-error"): void;
}
export interface Connection {
  isOpen(): boolean;
  /** Bytes accepted by send and not yet written to the network. */
  buffered(): number;
  send(data: Uint8Array): void;
  close(): void;
}
/** The first event follows return from connect, including on handshake failure. */
export interface Transport { connect(credentials: Credentials, events: Events): Connection }
export interface Ports {
  readonly credentials: (() => Credentials) | null;
  readonly clock: Clock;
  readonly transport: Transport;
  project(): LocalProject;
}

interface Link {
  socket: Connection;
  expires: number;
  ticket: string;
  published: Uint8Array | null;
  presence: Presence | null;
  openedAt: number | null;
  /** The reader of what this connection's server was sent; null before the first reading and after a failed one. */
  tail: Tail | null;
  /** Whether the last reading of the journal failed. */
  unread: boolean;
}

export type BridgeState = "stopped" | "unconfigured" | "disabled" | "settings-error" | "configuration-error" |
  "project-error" | "inbox-error" | "transcript-error" | "connecting" | "online" | "disconnected" | "protocol-error";

/** What a state says of the bridge: it is off, attempting a connection, working, or has failed at something. */
export type Phase = "off" | "attempt" | "working" | "failed";

export function phaseOf(state: BridgeState): Phase {
  switch (state) {
    case "stopped": case "unconfigured": case "disabled": return "off";
    case "connecting": return "attempt";
    case "online": return "working";
    case "settings-error": case "configuration-error": case "project-error": case "inbox-error":
    case "transcript-error": case "protocol-error": case "disconnected": return "failed";
  }
}

export interface ConnectionStatus {
  readonly state: BridgeState;
  readonly presence: Presence | null;
  readonly connectedMs: number | null;
  readonly retryMs: number | null;
  /** A failure occurred and nothing has worked since: an attempt to connect leaves it standing. */
  readonly unrecovered: boolean;
}

/** A connection owns its ticket watermark. Neither messages nor replies outlive it. */
export class Bridge {
  private readonly ports: Ports;
  private readonly session: Session;
  private cancel: (() => void) | null = null;
  private project: LocalProject | null = null;
  private inbox: ReturnType<LocalProject["openInbox"]> | null = null;
  private link: Link | null = null;
  private retryAt = 0;
  private delay: number = TIMING.retryMs;
  private busySince: string | undefined;
  /** When the session came to rest; before its first run under this bridge, what its journal says. */
  private idleSince: (() => string | undefined) | null = null;
  private state: BridgeState = "stopped";
  private unrecovered = false;

  constructor(session: Session, ports: Ports) {
    this.session = session;
    this.ports = ports;
  }

  get status(): BridgeState { return this.state; }

  connection(): ConnectionStatus {
    const now = this.ports.clock.now();
    const open = this.link !== null && this.link.socket.isOpen() && this.link.expires > now ? this.link : null;
    return {
      state: this.state, presence: open?.presence ?? null,
      connectedMs: open && open.openedAt !== null ? now - open.openedAt : null,
      retryMs: this.retryAt > 0 ? Math.max(0, this.retryAt - now) : null,
      unrecovered: this.unrecovered,
    };
  }

  /** Every change of state passes here, so that a failure is remembered through the attempts that follow it. */
  private become(state: BridgeState): void {
    this.state = state;
    const phase = phaseOf(state);
    if (phase !== "attempt") this.unrecovered = phase === "failed";
  }

  start(): void {
    if (this.cancel !== null) throw new Error("Reins is already running");
    if (this.ports.credentials === null) { this.become("unconfigured"); return; }
    this.cancel = this.ports.clock.every(TIMING.pollMs, () => this.refresh());
    this.refresh();
  }

  startedRun(): void {
    this.busySince ??= this.ports.clock.timestamp();
    this.refresh();
  }

  settled(): void {
    this.busySince = undefined;
    const at = this.ports.clock.timestamp();
    this.idleSince = () => at;
    this.refresh();
  }

  stop(): void {
    if (this.cancel !== null) this.cancel();
    this.cancel = null;
    this.retire("stopped");
  }

  private closeInbox(): void {
    const inbox = this.inbox;
    this.inbox = null;
    if (inbox !== null) inbox.close();
  }

  private retire(state: BridgeState): void {
    const old = this.link;
    this.link = null;
    this.become(state);
    this.retryAt = 0;
    if (old !== null) old.socket.close();
    try { this.closeInbox(); } catch { this.become("inbox-error"); }
  }

  private retry(state: BridgeState): void {
    this.retire(state);
    this.retryAt = this.ports.clock.now() + this.delay;
    this.delay = Math.min(this.delay * 2, TIMING.maxRetryMs);
  }

  private access(): Access | null {
    try {
      if (!this.session.current()) { this.stop(); return null; }
      const flags = this.session.access();
      if (flags.inbox || flags.prompts) return flags;
      this.retire("disabled");
      this.delay = TIMING.retryMs;
    } catch { this.retire("settings-error"); }
    return null;
  }

  refresh(): void {
    if (this.cancel === null) return;
    const access = this.access();
    if (access === null) return;
    const now = this.ports.clock.now();
    if (now < this.retryAt) return;
    if (this.link === null) { this.connect(); return; }
    if (now >= this.link.expires) { this.retry("disconnected"); return; }
    if (!this.link.socket.isOpen()) return;
    this.publish(this.link, access);
  }

  private connect(): void {
    if (this.ports.credentials === null) throw new Error("Missing credential source");
    let credentials: Credentials;
    try { credentials = this.ports.credentials(); } catch { this.retry("configuration-error"); return; }
    try {
      this.project ??= this.ports.project();
      if (!label(this.project.host, HOST_LENGTH) || this.project.host.length > HOST_LENGTH ||
          !this.session.sessionId.trim() || this.session.sessionId.length > LABEL_LENGTH) throw new Error("Invalid Reins identity");
    } catch { this.retry("project-error"); return; }
    try {
      const clock = this.ports.clock;
      const socket = this.ports.transport.connect(credentials, {
        opened: () => {
          if (this.link !== link) return;
          link.openedAt = clock.now();
          link.expires = link.openedAt + TIMING.pingTimeoutMs;
          this.refresh();
        },
        ping: () => {
          if (this.link !== link) return;
          link.expires = clock.now() + TIMING.pingTimeoutMs;
          this.delay = TIMING.retryMs;
        },
        received: data => { if (this.link === link) this.receive(link, data); },
        disconnected: reason => { if (this.link === link) this.retry(reason ?? "disconnected"); },
      });
      const link: Link = { socket, expires: clock.now() + TIMING.handshakeMs, ticket: "", published: null, presence: null, openedAt: null, tail: null, unread: false };
      this.retryAt = 0;
      this.link = link;
      this.become("connecting");
    } catch { this.retry("disconnected"); }
  }

  private publish(link: Link, access: Access): void {
    const project = this.project;
    if (project === null) throw new Error("Unbound Reins socket");
    let version = "";
    try {
      if (access.inbox) {
        this.inbox ??= project.openInbox();
        version = this.inbox.inboxVersion();
      } else this.closeInbox();
    } catch {
      if (!access.prompts) { this.retry("inbox-error"); return; }
      try { this.closeInbox(); } catch { this.retry("inbox-error"); return; }
    }
    try {
      // A route may acquire an inbox after starting with prompts only. Do
      // not accept a dispatch for the previous store on a new binding.
      if (link.presence !== null && link.presence.projectKey !== project.projectKey) {
        this.retire("connecting");
        this.connect();
        return;
      }
      const busy = !this.session.isIdle();
      // Before the first run under this bridge the session rests since someone last spoke in it, which its journal
      // may not date; only one in which nobody has spoken rests since it began.
      this.idleSince ??= () => { const spoken = this.session.spoken(); return spoken === null ? this.session.startedAt() : spoken.at; };
      const presence = new Presence(label(project.host, HOST_LENGTH), label(project.user), ending(plainLine(project.cwd), PATH_LENGTH), project.projectKey, label(project.project),
        this.session.sessionId, label(this.session.name()), abbreviated(oneLine(this.session.firstMessage()), LIMITS.title), this.session.startedAt(),
        busy, busy ? this.busySince : this.idleSince(), this.inbox !== null, access.prompts, version);
      const frame = encode(new ClientFrame_Publish(presence));
      if (link.published === null || Buffer.compare(link.published, frame) !== 0) link.socket.send(frame);
      link.published = frame;
      link.presence = presence;
      const tail = this.read(link);
      this.become(access.inbox && !presence.inbox ? "inbox-error" : tail.failed ? "transcript-error" : "online");
      for (const data of tail.frames) link.socket.send(data);
    } catch { this.retry("disconnected"); }
  }

  /** What to send of the session's recent messages now. The server keeps them for this connection only, so each
   * connection starts with a reader that has sent nothing: the tail is transferred again. A journal that cannot
   * be read is read again on the next poll with a new reader, which starts over. Until then the server is told
   * to hold nothing of this session: what it has may be of a branch the session has left. The inbox and the
   * prompts of the session do not depend on any of it. */
  private read(link: Link): { readonly frames: Uint8Array[]; readonly failed: boolean } {
    // Nothing is read while the socket has not drained: what was known of the journal stands.
    if (link.socket.buffered() > DRAINED_BYTES) return { frames: [], failed: link.unread };
    const reading = link.tail !== null;
    try {
      link.tail ??= this.session.tail();
      const step = link.tail.poll();
      link.unread = false;
      return { frames: step === null ? [] : [frame(step)], failed: false };
    } catch {
      link.tail = null;
      link.unread = true;
      return { frames: reading ? [frame({ reset: true, entries: [] })] : [], failed: true };
    }
  }

  private perform(command: Command | null, advertised: Access, current: Access): Result {
    if (command === null) return new Result_Refused(Failure.Invalid);
    // A name is not a prompt and touches no inbox: a session that is listed takes one, whatever it shares.
    if (command instanceof Command_Rename) {
      try { return new Result_Renamed(label(this.session.rename(command.name), MAX_NAME)); } catch { return new Result_Refused(Failure.Uncertain); }
    }
    if (command instanceof Command_Prompt) {
      if (!advertised.prompts || !current.prompts) return new Result_Refused(Failure.Offline);
      const busy = !this.session.isIdle();
      try { this.session.offer(command.text); } catch { return new Result_Refused(Failure.Uncertain); }
      return new Result_Submitted(busy);
    }
    if (!advertised.inbox || !current.inbox || this.inbox === null) return new Result_Refused(Failure.Offline);
    return this.inbox.execute(command);
  }

  private receive(link: Link, data: Uint8Array): void {
    if (!link.socket.isOpen() || link.presence === null || this.ports.clock.now() >= link.expires) { this.retry("disconnected"); return; }
    let request;
    try { request = dispatch(data, link.ticket); } catch { this.retry("protocol-error"); return; }
    link.ticket = request.ticket;
    const current = this.access();
    if (current === null || this.link !== link) return;
    try {
      const result = this.perform(request.command, link.presence, current);
      // A committed local change is still real when its acknowledgement is lost.
      const action = completed(request.command, result, this.ports.clock.timestamp());
      if (action !== null && this.session.current()) this.session.record(action);
      if (this.link !== link || !link.socket.isOpen()) return;
      const sending = this.access();
      if (sending === null || this.link !== link) return;
      const allowed = request.command === null || request.command instanceof Command_Rename ||
        (request.command instanceof Command_Prompt ? sending.prompts : sending.inbox);
      // A new name is announced before the word that it was set: no list a browser gets after that word has the old one.
      if (result instanceof Result_Renamed) {
        this.publish(link, sending);
        if (this.link !== link || !link.socket.isOpen()) return;
      }
      link.socket.send(encode(new ClientFrame_Finish(request.ticket, allowed ? result : new Result_Refused(Failure.Offline))));
      this.publish(link, sending);
    } catch { this.retry("disconnected"); }
  }
}
