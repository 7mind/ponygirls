import { constants, renameSync } from "node:fs";
import { open, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { digestOf, DIGEST_TIMEOUT_MS, HostExecutor, type Directories } from "../../task-digest/index.ts";
import type { Timers } from "./delivery.ts";
import { MAX_NOTICE_BATCH, type TaskRecord } from "./protocol.ts";
import { displayValue, sanitizeTerminalText, shorten } from "./terminal-text.ts";

const TAIL_BYTES = 4 * 1024;
const TAIL_LINES = 40;
const DIGESTER_CHARS = 160;
const BATCH_BYTES = 16 * 1024;
const NOTICE_MODE = 0o600;
const OUTPUT_MARGIN_MS = 1000;
const SAVE_RESERVE_MS = 500;
export const OUTPUT_DEADLINE_MS = DIGEST_TIMEOUT_MS + OUTPUT_MARGIN_MS;
const UNAVAILABLE = "unavailable";
const OMITTED = "omitted (batch limit)";

export interface NoticeOutput {
  /** null means this caller owns the exclusive claim, not that a lookup failed. */
  claim(logPath: string): Promise<string | null>;
  produce(task: TaskRecord, logPath: string, signal: AbortSignal): Promise<string>;
  keep(logPath: string, text: string, signal: AbortSignal): Promise<void>;
}

// A supervisor lost during launch may have recorded admission but no start.
function taskStart(task: TaskRecord): number {
  return Date.parse(task.startedAt ?? task.createdAt);
}

function noticeFile(logPath: string): string {
  return join(dirname(logPath), "notice");
}

export class FileNoticeOutput implements NoticeOutput {
  private readonly directories: Directories;

  constructor(directories: Directories) { this.directories = directories; }

  async claim(logPath: string): Promise<string | null> {
    const path = noticeFile(logPath);
    try {
      const claim = await open(path, "wx", NOTICE_MODE);
      await claim.close();
      return null;
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code !== "EEXIST") throw error;
    }
    const file = await open(path, constants.O_RDONLY | constants.O_NONBLOCK | constants.O_NOFOLLOW);
    try {
      const info = await file.stat();
      // An interrupted claim must not cause another execution, even after reload.
      if (!info.isFile() || info.nlink !== 1 || !info.size || info.size > BATCH_BYTES) return UNAVAILABLE;
      const bytes = Buffer.alloc(info.size);
      const { bytesRead } = await file.read(bytes);
      return bytesRead === info.size ? sanitizeTerminalText(bytes.toString()) : UNAVAILABLE;
    } finally { await file.close(); }
  }

  async produce(task: TaskRecord, logPath: string, signal: AbortSignal): Promise<string> {
    const result = await digestOf({
      digester: task.digest ?? null, logPath, tailBytes: TAIL_BYTES, tailLines: TAIL_LINES, sanitize: sanitizeTerminalText,
      cwd: task.cwd, label: task.label, startedAt: taskStart(task), endedAt: Date.parse(task.endedAt!),
      exitCode: task.exit?.kind === "code" ? task.exit.code : null,
      signal: task.exit?.kind === "signal" ? task.exit.signal : null, timedOut: false,
      directories: this.directories, allowPath: () => true, node: process.execPath, env: process.env as Record<string, string>,
    }, new HostExecutor(signal));
    const heading = result.source === "digester" ? `digest: ${shorten(displayValue(result.digester!), DIGESTER_CHARS)}`
      : result.note ? `tail (${displayValue(result.note)})` : "tail";
    return `${heading}\n${result.text}`;
  }

  async keep(logPath: string, text: string, signal: AbortSignal): Promise<void> {
    const path = noticeFile(logPath);
    const temp = `${path}.tmp`;
    await writeFile(temp, text, { flag: "wx", mode: NOTICE_MODE, signal, flush: true });
    // Do not allow a cancelled writer to publish after an unavailable notice went out.
    signal.throwIfAborted();
    renameSync(temp, path);
  }
}

interface Preparation {
  task: TaskRecord;
  logPath: string;
  heading: string;
  controller: AbortController;
  block?: string;
}

interface Choice { body: string; fresh: boolean }
interface ReadyBlock { task: TaskRecord; text: string }

async function bounded<T>(work: () => Promise<T>, controller: AbortController, timers: Timers, ms: number): Promise<T> {
  const { signal } = controller;
  signal.throwIfAborted();
  const timer = timers.setTimeout(() => controller.abort(), ms);
  const aborted = Promise.withResolvers<never>();
  const rejectAbort = () => aborted.reject(signal.reason);
  signal.addEventListener("abort", rejectAbort, { once: true });
  try { return await Promise.race([work(), aborted.promise]); }
  finally {
    timers.clearTimeout(timer);
    signal.removeEventListener("abort", rejectAbort);
  }
}

async function choose(output: NoticeOutput, entry: Preparation, timers: Timers): Promise<Choice> {
  const { controller, task, logPath } = entry;
  try {
    return await bounded(async () => {
      const saved = await output.claim(logPath);
      if (saved !== null) return { body: saved, fresh: false };
      controller.signal.throwIfAborted();
      const body = await output.produce(task, logPath, controller.signal);
      return { body, fresh: true };
    }, controller, timers, OUTPUT_DEADLINE_MS - SAVE_RESERVE_MS);
  } catch { return { body: UNAVAILABLE, fresh: false }; }
}

/** An earlier submission fixes its block permanently. Fit new blocks in order, never clipping an old one. */
async function prepare(output: NoticeOutput, entries: Preparation[], timers: Timers): Promise<void> {
  const deadline = timers.now() + OUTPUT_DEADLINE_MS;
  const choices = await Promise.all(entries.map(entry => choose(output, entry, timers)));
  let bytes = 0;
  let omit = false;
  for (const [i, choice] of choices.entries()) {
    const { heading } = entries[i];
    if (Buffer.byteLength(heading + choice.body) > BATCH_BYTES) choice.body = UNAVAILABLE;
    const minimum = Buffer.byteLength(heading + (choice.fresh ? OMITTED : choice.body));
    if (bytes + minimum > BATCH_BYTES) {
      // A replayed block forced a new batch. Fresh output can use its remaining space.
      bytes = 0;
      omit = false;
    }
    if (choice.fresh) {
      const reserve = entries.slice(i + 1).reduce((sum, next) => sum + Buffer.byteLength(next.heading + OMITTED), 0);
      if (omit || bytes + Buffer.byteLength(heading + choice.body) + reserve > BATCH_BYTES) {
        choice.body = OMITTED;
        omit = true;
      }
    }
    bytes += Buffer.byteLength(heading + choice.body);
  }
  await Promise.all(entries.map(async ({ logPath, controller }, i) => {
    const choice = choices[i];
    if (!choice.fresh) return;
    try {
      await bounded(() => output.keep(logPath, choice.body, controller.signal), controller, timers, Math.max(0, deadline - timers.now()));
    } catch { choice.body = UNAVAILABLE; }
  }));
  for (const [i, entry] of entries.entries()) entry.block = entry.heading + choices[i].body;
}

/** A preparation never occupies the dispatcher's submission slot. Recheck eligibility on completion. */
export class NoticeOutputs {
  private readonly pending = new Map<string, Preparation>();
  private readonly output: NoticeOutput;
  private readonly timers: Timers;

  constructor(output: NoticeOutput, timers: Timers) {
    this.output = output;
    this.timers = timers;
  }

  forget(id: string): void {
    const entry = this.pending.get(id);
    if (entry && entry.block === undefined) entry.controller.abort();
    this.pending.delete(id);
  }

  retain(ids: Set<string>): void {
    for (const id of this.pending.keys()) if (!ids.has(id)) this.forget(id);
  }

  blocks(tasks: TaskRecord[], reference: (task: TaskRecord) => string, logPath: (task: TaskRecord) => string, ready: () => void): ReadyBlock[] {
    // Limit new preparation as before, but an older cohort may now sit beyond that window.
    const added = tasks.slice(0, MAX_NOTICE_BATCH).filter(task => !this.pending.has(task.event!.id)).map(task => ({
      task, logPath: logPath(task), heading: `\n\n--- Task ${reference(task)} output · `, controller: new AbortController(),
    }));
    if (added.length) {
      for (const entry of added) this.pending.set(entry.task.event!.id, entry);
      void prepare(this.output, added, this.timers).then(ready);
    }
    const blocks: ReadyBlock[] = [];
    let bytes = 0;
    for (const task of tasks) {
      const block = this.pending.get(task.event!.id)?.block;
      if (block === undefined) continue;
      if (blocks.length === MAX_NOTICE_BATCH || bytes + Buffer.byteLength(block) > BATCH_BYTES) break;
      bytes += Buffer.byteLength(block);
      blocks.push({ task, text: block });
    }
    return blocks;
  }
}
