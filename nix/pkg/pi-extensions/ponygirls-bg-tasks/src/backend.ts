/**
 * The task-service boundary used by the tool, the viewer, and the completion
 * sender, and its production adapter: a reconnectable client of the Python
 * supervisor (one client per activation).
 */
import { spawn, type ChildProcessByStdio } from "node:child_process";
import { createHash, randomUUID } from "node:crypto";
import { lstatSync } from "node:fs";
import { createConnection, Socket } from "node:net";
import { tmpdir } from "node:os";
import { dirname, resolve } from "node:path";
import type { Readable, Writable } from "node:stream";
import type { TSchema, Static } from "typebox";
import {
  BgTaskError, ChangedSchema, ClearReplySchema, FatalSchema, NoticePageSchema, PROTOCOL_VERSION, ReadReplySchema,
  ReadySchema, ReceiptsReplySchema, ReplySchema, ShutdownReplySchema, SignalReplySchema, SUPERVISOR_SHUTDOWN_WAIT_MS, DetachReplySchema,
  TaskPageSchema, TaskReplySchema, expect, type ClearResult, type ErrorCode, type NoticePage, type ReadWindow,
  type SignalName, type SignalResult, type SpawnRequest, type TaskId, type TaskPage, type TaskRecord,
} from "./protocol.ts";

export type ShutdownReason = "quit" | "reload" | "new" | "resume" | "fork";

export interface TaskBackend {
  spawn(request: Omit<SpawnRequest, "action">): Promise<TaskRecord>;
  list(upper: number | null, after: number | null, limit: number): Promise<TaskPage>;
  get(id: TaskId): Promise<TaskRecord>;
  read(id: TaskId, offset: number | "tail", limit: number): Promise<ReadWindow>;
  signal(id: TaskId, signal: SignalName): Promise<SignalResult>;
  terminate(id: TaskId): Promise<TaskRecord>;
  setNotify(id: TaskId, enabled: boolean): Promise<TaskRecord>;
  clear(id: TaskId): Promise<ClearResult>;
  notices(status: "eligible" | "received", after: number | null, limit: number): Promise<NoticePage>;
  setReceipts(eventIds: readonly string[], received: boolean): Promise<string[]>;
  /** Absolute path of a task's terminal log. */
  logPath(task: TaskRecord): string;
  /** Subscribe to coalesced change hints; `terminal` marks a newly committed outcome. */
  onChanged(listener: (terminal: boolean) => void): () => void;
  shutdown(reason: ShutdownReason): Promise<void>;
}

export interface SupervisorLaunch {
  python: string;
  script: string;
  shell: string;
  sidecar: string;
  sessionId: string;
  handoffWaitMs: number;
}

type Pending = { resolve: (value: unknown) => void; reject: (error: Error) => void };

interface SupervisorTransport {
  input: Writable;
  output: Readable;
  closed: AbortSignal;
  onError: (listener: (error: Error) => void) => () => void;
  ref: () => void;
  stderrTail: string[];
  unref: () => void;
}
// Pi retains the session manager when it replaces extension modules on reload.
const pipeHandoff = Symbol.for("ponygirls-bg-tasks.pipe-handoff.v1");
export interface PipeSession {
  getSessionId(): string;
  [pipeHandoff]?: { sessionId: string; sidecar: string; activation: string; transport: SupervisorTransport; buffer: string; nextId: number };
}

const STDERR_LINES_KEPT = 20;

const ERROR_CODES: ReadonlySet<string> = new Set<ErrorCode>([
  "INVALID_REQUEST", "NOT_FOUND", "TASK_UNFINISHED", "TASK_CLOSING", "TASK_FINALIZED", "SESSION_BUSY",
  "SESSION_CLOSING_GROUP", "STORAGE_FAILED", "STORE_CORRUPT", "UNSUPPORTED_SCHEMA", "UNSUPPORTED_PROTOCOL",
  "LAUNCH_FAILED", "TERMINATION_UNCONFIRMED", "ARTIFACT_MISSING", "ARTIFACT_UNREADABLE", "OFFSET_OUT_OF_RANGE",
  "CLEAR_FAILED", "SHUTTING_DOWN", "PLATFORM_UNSUPPORTED", "CONFIG_MISSING", "SUPERVISOR_FAULT",
]);

function toError(code: string, message: string, task: TaskRecord | null): BgTaskError {
  if (!ERROR_CODES.has(code)) return new BgTaskError("PROTOCOL_ERROR", `unknown supervisor error ${code}: ${message}`);
  return new BgTaskError(code as ErrorCode, message, task);
}

export function supervisorSocketAddress(sidecar: string): string {
  const identity = `${process.pid}\0${sidecar}`;
  if (process.platform !== "darwin") return `@pi-bg-${createHash("sha256").update(identity).digest("hex")}`;
  const digest = createHash("sha256").update(`${process.geteuid!()}\0${identity}`).digest("hex").slice(0, 16);
  const base = resolve(tmpdir());
  const address = resolve(base, `b${digest}`, "s");
  if (Buffer.byteLength(address) > 103) {
    throw new BgTaskError("CONFIG_MISSING", `TMPDIR ${base} is too long for a Darwin control socket; set TMPDIR to a shorter writable directory`);
  }
  return address;
}

export class SupervisorBackend implements TaskBackend {
  private readonly transport: SupervisorTransport;
  private readonly launch: SupervisorLaunch;
  private readonly pipeSession?: PipeSession;
  private readonly pending = new Map<number, Pending>();
  private readonly listeners = new Set<(terminal: boolean) => void>();
  private readonly lossListeners = new Set<(error: BgTaskError) => void>();
  private readonly receive = (text: string) => this.onData(text);
  private releaseClient!: () => void;
  private relinquished = false;
  private nextId = 1;
  private buffer = "";
  private lost: BgTaskError | null = null;
  private greeting: { resolve: (line: string) => void; reject: (error: Error) => void } | null = null;
  private readonly exited: Promise<void>;
  private activationIdValue: string;
  private recoveredIds: readonly string[] = [];

  private constructor(launch: SupervisorLaunch, activationId: string, transport: SupervisorTransport, pipeSession?: PipeSession) {
    this.launch = launch;
    this.pipeSession = pipeSession;
    this.activationIdValue = activationId;
    this.transport = transport;
    if (transport.output.readableEncoding !== "utf8") transport.output.setEncoding("utf8");
    transport.output.on("data", this.receive);
    this.exited = new Promise<void>((resolve) => {
      const closed = () => {
        this.markLost(new BgTaskError("SUPERVISOR_LOST", `the task supervisor connection closed${this.diagnostics ? `: ${this.diagnostics}` : ""}`));
        resolve();
      };
      this.releaseClient = () => {
        transport.output.pause();
        transport.output.off("data", this.receive);
        transport.closed.removeEventListener("abort", closed);
        this.relinquished = true;
        this.markLost(new BgTaskError("ACTIVATION_DISPOSED", "the supervisor client handed off its pipes"));
        resolve();
      };
      if (transport.closed.aborted) closed();
      else transport.closed.addEventListener("abort", closed, { once: true });
    });
  }

  private static launchProcess(launch: SupervisorLaunch, extraArgs: string[], pipeSession?: PipeSession): SupervisorBackend {
    const activationId = randomUUID();
    const child: ChildProcessByStdio<Writable, Readable, Readable> = spawn(launch.python,
      [launch.script, "--sidecar", launch.sidecar, "--session-id", launch.sessionId,
        "--activation", activationId, "--shell", launch.shell, "--handoff-wait-ms", String(launch.handoffWaitMs), ...extraArgs],
      { detached: true, stdio: ["pipe", "pipe", "pipe"] });
    const closed = new AbortController();
    child.once("exit", () => closed.abort());
    child.stdin.on("error", () => {}); // Process closure reports pipe loss to the active client.
    const stderrTail: string[] = [];
    child.stderr.setEncoding("utf8");
    child.stderr.on("data", (text: string) => {
      stderrTail.push(...text.split("\n").filter(Boolean));
      if (stderrTail.length > STDERR_LINES_KEPT) stderrTail.splice(0, stderrTail.length - STDERR_LINES_KEPT);
    });
    const reference = (method: "ref" | "unref") => {
      child[method]();
      for (const pipe of [child.stdin, child.stdout, child.stderr]) {
        if (!(pipe instanceof Socket)) throw new BgTaskError("PLATFORM_UNSUPPORTED", "supervisor stdio must support ref/unref");
        pipe[method]();
      }
    };
    return new SupervisorBackend(launch, activationId, {
      input: child.stdin, output: child.stdout, closed: closed.signal, stderrTail,
      onError: (listener) => { child.once("error", listener); return () => { child.off("error", listener); }; },
      unref: () => reference("unref"), ref: () => reference("ref"),
    }, pipeSession);
  }

  static async start(launch: SupervisorLaunch): Promise<SupervisorBackend> {
    return SupervisorBackend.greet(SupervisorBackend.launchProcess(launch, []));
  }

  /** Reload replaces clients, not task ownership. The socket is scoped to this Pi process and session. */
  static async attachOrStart(launch: SupervisorLaunch, pipeSession?: PipeSession): Promise<SupervisorBackend> {
    if (pipeSession) {
      if (pipeSession.getSessionId() !== launch.sessionId) throw new BgTaskError("ACTIVATION_DISPOSED", "the session manager changed sessions");
      const saved = pipeSession[pipeHandoff];
      delete pipeSession[pipeHandoff];
      if (saved && !saved.transport.closed.aborted) {
        if (saved.sessionId !== launch.sessionId || saved.sidecar !== launch.sidecar) {
          saved.transport.input.end();
        } else {
          saved.transport.ref();
          const backend = new SupervisorBackend(launch, saved.activation, saved.transport, pipeSession);
          backend.buffer = saved.buffer;
          backend.nextId = saved.nextId;
          saved.transport.output.resume();
          try {
            await backend.request("reattach", {}, DetachReplySchema);
            return backend;
          } catch (error) {
            saved.transport.input.end();
            await backend.exited;
            if (!(error instanceof BgTaskError && (error.code === "SUPERVISOR_LOST" || error.code === "SHUTTING_DOWN"))) throw error;
          }
        }
      }
      return SupervisorBackend.greet(SupervisorBackend.launchProcess(launch, [], pipeSession));
    }
    const address = supervisorSocketAddress(launch.sidecar);
    let socket: Socket;
    try {
      socket = await SupervisorBackend.connect(address);
    } catch (error) {
      const code = (error as NodeJS.ErrnoException).code;
      if (code !== "ECONNREFUSED" && code !== "ENOENT") throw error;
      const startup = await SupervisorBackend.greet(SupervisorBackend.launchProcess(launch,
        ["--control-socket", address, "--owner-pid", String(process.pid)]));
      // In socket mode stdout is only a startup acknowledgement, not the owner-liveness channel.
      startup.transport.input.end();
      startup.transport.unref();
      socket = await SupervisorBackend.connect(address);
    }
    const closed = new AbortController();
    socket.once("close", () => closed.abort());
    socket.on("error", () => {}); // Socket closure reports loss after the greeting.
    return SupervisorBackend.greet(new SupervisorBackend(launch, randomUUID(), {
      input: socket, output: socket, closed: closed.signal, stderrTail: [],
      onError: (listener) => { socket.once("error", listener); return () => { socket.off("error", listener); }; },
      unref: () => { socket.unref(); }, ref: () => { socket.ref(); },
    }));
  }

  private static connect(address: string): Promise<Socket> {
    return new Promise((resolve, reject) => {
      if (!address.startsWith("@")) {
        const uid = process.geteuid!();
        const directory = lstatSync(dirname(address));
        if (!directory.isDirectory() || directory.uid !== uid || (directory.mode & 0o7777) !== 0o700) {
          throw new BgTaskError("CONFIG_MISSING", "supervisor control-socket directory must be private and owned by the current user");
        }
        const entry = lstatSync(address);
        if (!entry.isSocket() || entry.uid !== uid) {
          throw new BgTaskError("CONFIG_MISSING", "supervisor control-socket path is not an owned socket");
        }
      }
      const socket = createConnection({ path: address.startsWith("@") ? `\0${address.slice(1)}` : address });
      socket.once("error", reject);
      socket.once("connect", () => {
        socket.off("error", reject);
        resolve(socket);
      });
    });
  }

  private static async greet(backend: SupervisorBackend): Promise<SupervisorBackend> {
    try {
      return await SupervisorBackend.readGreeting(backend);
    } catch (error) {
      backend.transport.input.destroy();
      backend.transport.output.destroy();
      backend.transport.unref();
      throw error;
    }
  }

  private static async readGreeting(backend: SupervisorBackend): Promise<SupervisorBackend> {
    let offError: (() => void) | undefined;
    const line = await new Promise<string>((resolve, reject) => {
      backend.greeting = { resolve, reject };
      offError = backend.transport.onError((e) => reject(new BgTaskError("CONFIG_MISSING", `cannot connect to supervisor: ${e.message}`)));
      if (backend.lost) reject(backend.lost);
    }).finally(() => offError?.());
    let message: unknown;
    try {
      message = JSON.parse(line);
    } catch {
      throw new BgTaskError("PROTOCOL_ERROR", `unparsable supervisor greeting: ${line.slice(0, 200)}`);
    }
    if ((message as { type?: unknown }).type === "fatal") {
      const fatal = expect(FatalSchema, message, "supervisor fatal message");
      await backend.exited;
      throw toError(fatal.error.code, fatal.error.message, null);
    }
    const ready = expect(ReadySchema, message, "supervisor greeting");
    backend.activationIdValue = ready.activation;
    backend.recoveredIds = ready.recovered;
    return backend;
  }

  get activationId(): string {
    return this.activationIdValue;
  }

  get recovered(): readonly string[] {
    return this.recoveredIds;
  }

  get diagnostics(): string {
    return this.transport.stderrTail.join("\n");
  }

  get isLost(): boolean {
    return this.lost !== null;
  }

  private remember(line: string): void {
    this.transport.stderrTail.push(line);
    if (this.transport.stderrTail.length > STDERR_LINES_KEPT) this.transport.stderrTail.shift();
  }

  private markLost(error: BgTaskError): void {
    if (this.lost) return;
    this.lost = error;
    this.greeting?.reject(error);
    this.greeting = null;
    for (const p of this.pending.values()) p.reject(error);
    this.pending.clear();
    for (const listener of this.lossListeners) listener(error);
  }

  /** Called once when the supervisor process is gone (immediately, asynchronously, if it already is). */
  onLost(listener: (error: BgTaskError) => void): void {
    const lost = this.lost;
    if (lost) queueMicrotask(() => listener(lost));
    else this.lossListeners.add(listener);
  }

  private onData(text: string): void {
    this.buffer += text;
    for (;;) {
      const nl = this.buffer.indexOf("\n");
      if (nl < 0) return;
      const line = this.buffer.slice(0, nl);
      this.buffer = this.buffer.slice(nl + 1);
      if (!line.trim()) continue;
      if (this.greeting) {
        const greeting = this.greeting;
        this.greeting = null;
        greeting.resolve(line);
        continue;
      }
      try {
        this.onLine(line);
      } catch (error) {
        // A protocol violation is an invariant failure: stop trusting this supervisor.
        this.remember(`protocol violation: ${error instanceof Error ? error.message : String(error)}`);
        this.markLost(error instanceof BgTaskError ? error : new BgTaskError("PROTOCOL_ERROR", String(error)));
        this.transport.input.end();
      }
    }
  }

  private onLine(line: string): void {
    let message: unknown;
    try {
      message = JSON.parse(line);
    } catch {
      throw new BgTaskError("PROTOCOL_ERROR", `unparsable protocol line: ${line.slice(0, 200)}`);
    }
    const type = (message as { type?: unknown }).type;
    if (type === "changed") {
      const changed = expect(ChangedSchema, message, "change hint");
      for (const listener of this.listeners) listener(changed.terminal);
      return;
    }
    const reply = expect(ReplySchema, message, "supervisor reply");
    const pending = this.pending.get(reply.id);
    if (!pending) return;
    this.pending.delete(reply.id);
    if (reply.ok) pending.resolve(reply.result);
    else pending.reject(toError(reply.error.code, reply.error.message, (reply.error.task as TaskRecord | undefined) ?? null));
  }

  private request<T extends TSchema>(op: string, args: Record<string, unknown>, schema: T): Promise<Static<T>> {
    if (this.lost) return Promise.reject(this.lost);
    const id = this.nextId++;
    return new Promise<unknown>((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.transport.input.write(`${JSON.stringify({ v: PROTOCOL_VERSION, id, op, args })}\n`);
    }).then((result) => expect(schema, result, `${op} result`));
  }

  async spawn(request: Omit<SpawnRequest, "action">): Promise<TaskRecord> {
    const r = await this.request("spawn", { label: request.label, command: request.command, cwd: request.cwd, notify: request.notify, digest: request.digest }, TaskReplySchema);
    return r.task as TaskRecord;
  }

  async list(upper: number | null, after: number | null, limit: number): Promise<TaskPage> {
    return (await this.request("list", { upper, after, limit }, TaskPageSchema)) as TaskPage;
  }

  async get(id: TaskId): Promise<TaskRecord> {
    return (await this.request("get", { id }, TaskReplySchema)).task as TaskRecord;
  }

  async read(id: TaskId, offset: number | "tail", limit: number): Promise<ReadWindow> {
    const r = await this.request("read", { id, offset, limit }, ReadReplySchema);
    return { task: r.task as TaskRecord, offset: r.offset, bytes: new Uint8Array(Buffer.from(r.data, "base64")), size: r.size };
  }

  async signal(id: TaskId, signal: SignalName): Promise<SignalResult> {
    const r = await this.request("signal", { id, signal }, SignalReplySchema);
    return { task: r.task as TaskRecord, signal: r.signal, delivered: r.delivered };
  }

  async terminate(id: TaskId): Promise<TaskRecord> {
    return (await this.request("terminate", { id }, TaskReplySchema)).task as TaskRecord;
  }

  async setNotify(id: TaskId, enabled: boolean): Promise<TaskRecord> {
    return (await this.request("notify", { id, enabled }, TaskReplySchema)).task as TaskRecord;
  }

  async clear(id: TaskId): Promise<ClearResult> {
    const r = await this.request("clear", { id }, ClearReplySchema);
    return { id: r.id as TaskId, removedBytes: r.removedBytes };
  }

  async notices(status: "eligible" | "received", after: number | null, limit: number): Promise<NoticePage> {
    return (await this.request("notices", { status, after, limit }, NoticePageSchema)) as NoticePage;
  }

  async setReceipts(eventIds: readonly string[], received: boolean): Promise<string[]> {
    return (await this.request("receipts", { eventIds: [...eventIds], received }, ReceiptsReplySchema)).changed;
  }

  logPath(task: TaskRecord): string {
    return `${this.launch.sidecar}/${task.logPath}`;
  }

  onChanged(listener: (terminal: boolean) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /** Explicit reload handoff; an unannounced connection loss still stops owned tasks. */
  async detach(): Promise<void> {
    if (this.relinquished) throw this.lost;
    this.listeners.clear();
    this.lossListeners.clear();
    try {
      await this.request("detach", {}, DetachReplySchema);
      if (this.pipeSession) {
        this.releaseClient();
        this.transport.unref();
        const handoff = { sessionId: this.launch.sessionId, sidecar: this.launch.sidecar, activation: this.activationId,
          transport: this.transport, buffer: this.buffer, nextId: this.nextId };
        Object.defineProperty(this.pipeSession, pipeHandoff, { value: handoff, configurable: true });
      }
    } finally {
      if (!this.relinquished) {
        this.transport.input.end();
        await this.exited;
      }
    }
  }

  /** Graceful teardown: the supervisor stops owned tasks, commits outcomes, releases its lock, exits. */
  async shutdown(reason: ShutdownReason): Promise<void> {
    if (this.relinquished) return;
    if (!this.lost) {
      try {
        await this.request("shutdown", { reason }, ShutdownReplySchema);
      } catch (error) {
        if (!(error instanceof BgTaskError && error.code === "SUPERVISOR_LOST")) throw error;
      }
    }
    this.transport.input.end();
    let timer: NodeJS.Timeout | undefined;
    const timedOut = await Promise.race([
      this.exited.then(() => false),
      new Promise<boolean>((resolve) => { timer = setTimeout(() => resolve(true), SUPERVISOR_SHUTDOWN_WAIT_MS); }),
    ]);
    clearTimeout(timer);
    if (timedOut) throw new BgTaskError("SUPERVISOR_LOST", `supervisor did not exit within ${SUPERVISOR_SHUTDOWN_WAIT_MS} ms; its stdin is closed so it will finish owner-loss cleanup`);
  }
}
