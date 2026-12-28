import { isUtf8 } from "node:buffer";
import { closeSync, constants, openSync, readSync, writeSync } from "node:fs";
import defaults from "./background-defaults.json" with { type: "json" };
import { err } from "./errors.ts";
import { TASK_STOP_BOUND_MS, type ToolExecutor, type ToolJobResult, type ToolJobSpec, type TaskStream } from "./sandbox.ts";

export interface BackgroundLimits {
  perAgent: number;
  total: number;
  lifetimeMs: number;
  logBytes: number;
  tailBytes: number;
  tailLines: number;
}

export type BackgroundTaskPolicy = typeof defaults;
const MAX_BACKGROUND_LIMIT = 2_147_483_647;

export function validateBackgroundLimit(name: string, value: unknown): void {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value <= 0 || value > MAX_BACKGROUND_LIMIT) {
    throw err("INVALID", `invalid background limit ${name}: expected an integer from 1 to ${MAX_BACKGROUND_LIMIT}`);
  }
}

export function backgroundTaskPolicy(raw: unknown): BackgroundTaskPolicy {
  if (raw === undefined) return { ...defaults };
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) throw err("INVALID", "backgroundTasks must be an object");
  for (const [name, value] of Object.entries(raw)) {
    if (!Object.hasOwn(defaults, name)) throw err("INVALID", `unknown backgroundTasks.${name}`);
    validateBackgroundLimit(name, value);
  }
  const limits = { ...defaults, ...raw };
  if (limits.perAgent > limits.total) throw err("INVALID", "backgroundTasks.perAgent must not exceed total");
  return limits;
}

export function backgroundLimits(policy: BackgroundTaskPolicy): BackgroundLimits {
  return { perAgent: policy.perAgent, total: policy.total, lifetimeMs: policy.maxLifetimeMs, logBytes: policy.logMaxBytes, tailBytes: 2048, tailLines: 30 };
}

export const BACKGROUND_LIMITS = backgroundLimits(defaults);

export interface TaskEvidence {
  state: "completed" | "failed" | "terminated" | "timed_out" | "uncertain";
  exitCode: number | null;
  signal: string | null;
  timedOut: boolean;
  terminated: boolean;
  detachedOutput?: true;
  durationMs: number;
  error?: string;
}

export type EndedTask = { logPath: string; evidence: TaskEvidence; cwd: string; label: string; startedAt: number; endedAt: number; tail: string };

function endedText(task: EndedTask): string {
  return task.tail;
}

const UTF8_MAX_BYTES = 4;
const continuation = (byte: number) => (byte & 0xc0) === 0x80;

/** Leave a split code point for the next page, unless it is the first: then return one whole character. */
function pageLength(bytes: Buffer, limit: number): number {
  if (bytes.length <= limit) return bytes.length;
  if (!continuation(bytes[limit]!)) return limit;
  let start = limit, end = limit + 1;
  while (start > 0 && continuation(bytes[start]!)) start--;
  while (end < bytes.length && continuation(bytes[end]!)) end++;
  if (!isUtf8(bytes.subarray(start, end))) return limit;
  return start === 0 ? end : start;
}

function tailText(bytes: Buffer, limits: BackgroundLimits): string {
  const lines = bytes.toString("utf8").split("\n");
  const count = limits.tailLines + (lines.at(-1) === "" ? 1 : 0);
  const text = lines.slice(-count).join("\n");
  // A partial or malformed UTF-8 sequence can expand to a three-byte replacement character.
  const encoded = Buffer.from(text);
  let start = Math.max(0, encoded.length - limits.tailBytes);
  while (start < encoded.length && continuation(encoded[start]!)) start++;
  return encoded.toString("utf8", start);
}

/** A single shell job. Authority, admission, journal and owner lifetime belong to its caller. */
export class TaskRunner {
  private readonly controller = new AbortController();
  private started = false;
  private draining = false;
  private readonly launch = Promise.withResolvers<boolean>();
  private readonly completion = Promise.withResolvers<TaskEvidence>();
  private readonly stopped = Promise.withResolvers<void>();
  readonly stopConfirmed = this.stopped.promise;
  readonly launched = this.launch.promise;
  readonly done = this.completion.promise;
  readonly startedAt = Date.now();
  private readonly logPath: string;
  private readonly cwd: string;
  private readonly limits: BackgroundLimits;
  readonly label: string;
  private fd: number | null = null;
  private lifetime: ReturnType<typeof setTimeout> | undefined;
  private stopDeadline: ReturnType<typeof setTimeout> | undefined;
  private size = 0;
  private cut = false;
  private tail: Buffer = Buffer.alloc(0);
  private lastOutput: number | null = null;
  private fault: string | undefined;
  private ended: EndedTask | null = null;

  constructor(label: string, logPath: string, cwd: string, limits: BackgroundLimits) {
    this.label = label;
    this.logPath = logPath;
    this.cwd = cwd;
    this.limits = limits;
  }

  start(executor: ToolExecutor, spec: ToolJobSpec, observe?: TaskStream["output"]): void {
    try {
      this.fd = openSync(this.logPath, "wx", 0o600);
      this.lifetime = setTimeout(() => this.stop("timeout"), spec.timeoutMs);
      const task: TaskStream = {
        signal: this.controller.signal,
        launched: () => { this.started = true; this.launch.resolve(true); },
        draining: () => {
          this.draining = true;
          clearTimeout(this.lifetime);
          clearTimeout(this.stopDeadline);
        },
        output: (bytes, source) => {
          this.capture(bytes);
          observe?.(bytes, source);
        },
      };
      void executor.exec({ ...spec, task }).then(result => this.finish(result, result.stderr), e => this.finish(null, String(e)));
    } catch (e) {
      this.finish(null, String(e));
    }
  }

  private capture(bytes: Buffer): void {
    if (this.fd === null) return;
    this.lastOutput = Date.now();
    const keep = this.limits.tailBytes;
    this.tail = bytes.length >= keep ? Buffer.from(bytes.subarray(-keep)) : Buffer.concat([this.tail.subarray(bytes.length - keep), bytes]);
    const length = Math.min(bytes.length, this.limits.logBytes - this.size);
    if (length < bytes.length) this.cut = true;
    try {
      for (let offset = 0; offset < length;) {
        const written = writeSync(this.fd, bytes, offset, length - offset, this.size);
        if (!written) throw new Error("short log write");
        offset += written;
        this.size += written;
      }
    } catch (e) {
      this.fault = String(e);
      this.cut = true;
      this.stop("output_failed");
    }
  }

  private finish(result: ToolJobResult | null, error: string): void {
    // Late confirmation frees capacity, but never replaces the outcome already reported to the journal.
    const confirmed = result === null ? !this.started && !this.controller.signal.aborted : result.stopConfirmed === true;
    if (confirmed) this.stopped.resolve();
    if (this.ended) return;
    clearTimeout(this.lifetime);
    clearTimeout(this.stopDeadline);
    if (this.fd !== null) {
      try { closeSync(this.fd); } catch (e) { this.fault = String(e); }
      this.fd = null;
    }
    const endedAt = Date.now();
    const timedOut = result?.timedOut === true || this.controller.signal.reason === "timeout";
    const terminated = this.controller.signal.reason === "terminate";
    const failure = this.fault ?? error;
    const evidence: TaskEvidence = {
      state: !confirmed ? "uncertain" : timedOut ? "timed_out" : terminated ? "terminated"
        : !failure && result?.exitCode === 0 ? "completed" : "failed",
      exitCode: result?.exitCode ?? null, signal: result?.signal ?? null, timedOut, terminated,
      ...(result?.detachedOutput ? { detachedOutput: true } : {}),
      durationMs: Math.max(0, endedAt - this.startedAt), ...(failure ? { error: failure.slice(0, 500) } : {}),
    };
    this.ended = { label: this.label, cwd: this.cwd, logPath: this.logPath, startedAt: this.startedAt, endedAt, evidence, tail: tailText(this.tail, this.limits) };
    this.tail = Buffer.alloc(0);
    this.launch.resolve(false);
    this.completion.resolve(evidence);
  }

  stop(reason: "terminate" | "timeout" | "output_failed"): void {
    if (this.ended || this.draining || this.controller.signal.aborted) return;
    this.controller.abort(reason);
    // Even an executor that never acknowledges cancellation cannot block supervisor teardown.
    this.stopDeadline = setTimeout(() => this.finish(null, "executor did not confirm stop"), TASK_STOP_BOUND_MS);
  }

  get evidence(): TaskEvidence | null { return this.ended?.evidence ?? null; }

  get endedCommand(): EndedTask | null { return this.started ? this.ended : null; }

  summary() {
    const outcome = this.ended ? this.ended.evidence : {
      state: "running", lastOutputAgeMs: this.lastOutput === null ? null : Math.max(0, Date.now() - this.lastOutput),
    };
    return { label: this.label, logPath: this.logPath, logBytes: this.size, logCut: this.cut, ...outcome };
  }

  result() {
    return { ...this.summary(), ...(this.ended ? { tail: endedText(this.ended) } : {}) };
  }

  read(offset: number, limit: number) {
    if (offset > this.size) throw err("INVALID", "offset beyond log end");
    const bytes = Buffer.alloc(Math.min(limit + UTF8_MAX_BYTES - 1, this.size - offset));
    const fd = openSync(this.logPath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
    try {
      if (readSync(fd, bytes, 0, bytes.length, offset) !== bytes.length) throw err("INVALID", "log no longer complete");
    } finally { closeSync(fd); }
    // A live log may still be waiting for the rest of a character from the next pipe chunk.
    let available = bytes.length;
    if (available && !this.ended && !this.cut && offset + available === this.size) {
      let start = available - 1;
      while (start > 0 && continuation(bytes[start]!)) start--;
      if (new TextDecoder("utf-8", { ignoreBOM: true }).decode(bytes.subarray(start), { stream: true }) === "") available = start;
    }
    const length = pageLength(bytes.subarray(0, available), limit);
    const nextOffset = offset + length;
    return { ...this.summary(), text: bytes.toString("utf8", 0, length), offset, nextOffset, eof: nextOffset === this.size };
  }
}
