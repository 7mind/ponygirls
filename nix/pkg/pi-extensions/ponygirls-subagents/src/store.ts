/**
 * ponygirls-subagents — durable root store.
 *
 * One private directory per root session, outside all child tool views.
 * The supervisor is the sole journal writer; each worker is the sole writer
 * of its native session file.
 *
 * Durability contract:
 * - Append-only journal with checksummed length-framed records.
 * - A synchronized manifest carries the committed {seq, byteOffset} boundary.
 * - Records are acknowledged only after data-sync + atomic manifest
 *   replace + manifest-sync. Only bytes beyond the committed boundary may be
 *   treated as an uncommitted torn tail; corruption at or before it fails
 *   recovery (RECOVERY_CORRUPT).
 * - Exclusive root lock published atomically with an identity-verified
 *   owner (pid + boot id + start time); epochs fence protocol activity but
 *   never replace the lock.
 * - Command deduplication by requestId: repeated accepted spawns return one
 *   identity; conflicting reuse fails.
 * - Bounded checkpoint retention: latest committed + prior-during-replacement
 *   only; raw read/diff IPC payloads are never journaled (digests/previews).
 * - Result texts beyond the inline bound are side files, one per task run
 *   and generation; the journal record carries only their checksummed
 *   reference, and a file that fails it fails loading (RECOVERY_CORRUPT).
 *
 * Dual-test contract: FileRunStore and InMemoryRunStore share RunStore.
 */

import { createHash, hash, randomUUID } from "node:crypto";
import {
  closeSync,
  createReadStream,
  existsSync,
  fsyncSync,
  mkdirSync,
  openSync,
  readFileSync,
  readdirSync,
  renameSync,
  rmSync,
  statSync,
  truncateSync,
  writeFileSync,
  writeSync,
} from "node:fs";
import { lstat, readFile, readdir } from "node:fs/promises";
import { dirname, join } from "node:path";
import { err } from "./errors.ts";
import { readProcessIdentity, verifyOwnership } from "./process-identity.ts";

export const STORE_VERSION = 1;

export type JournalKind =
  | "root.init"
  | "workspace.allocating"
  | "workspace.staged"
  | "workspace.released"
  | "agent.spawned"
  | "agent.context_offered"
  | "agent.context_accepted"
  | "command.accepted"
  | "mailbox.accepted"
  | "mailbox.receipt"
  | "mailbox.answered"
  | "mailbox.question_expired"
  | "generation.started"
  | "generation.settled"
  | "task.terminal"
  | "notice.delivered"
  | "task.facts"
  | "task.statement"
  | "task.queued"
  | "task.phase"
  | "tool.intent"
  | "tool.outcome"
  | "usage.reported"
  | "usage_late.pending"
  | "policy.changed"
  | "gate.registered"
  | "gate.on_passed_intent"
  | "gate.round_admitted"
  | "gate.candidate"
  | "gate.evidence"
  | "gate.decision"
  | "gate.review_failed"
  | "gate.recheck_failed"
  | "gate.repair_command"
  | "gate.limits"
  | "gate.review_session"
  | "gate.review_copy"
  | "gate.review_copy_left"
  | "history.source"
  | "checkpoint.published"
  | "checkpoint.superseded"
  | "recovery.event"
  | "agent.closed"
  | "agent.interrupted"
  | "agent.quarantined"
  | "agent.grants";

export interface JournalSnapshot {
  revision: string;
  scan(visit: (record: JournalRecord) => void, signal: AbortSignal): Promise<void>;
}

/** Read-only history. Opening a live RunStore instead would claim ownership and recover it. */
export interface JournalArchive {
  roots(): Promise<string[]>;
  snapshot(rootId: string): Promise<JournalSnapshot>;
}

export class InMemoryJournalArchive implements JournalArchive {
  private readonly stores: readonly RunStore[];

  constructor(stores: readonly RunStore[]) { this.stores = stores; }

  async roots(): Promise<string[]> { return this.stores.map(store => store.rootId); }

  async snapshot(rootId: string): Promise<JournalSnapshot> {
    const store = this.stores.find(item => item.rootId === rootId);
    if (!store) throw err("NOT_FOUND", "Unknown journal");
    const boundary = store.durableSeq();
    return {
      revision: String(boundary),
      async scan(visit, signal) {
        signal.throwIfAborted();
        for (const record of store.readSince(0, boundary).records) visit(record);
      },
    };
  }
}

export interface JournalRecord {
  seq: number;
  kind: JournalKind;
  at: string;
  body: Record<string, unknown>;
}

export type JournalEntry = Pick<JournalRecord, "kind" | "body">;

export interface Manifest {
  version: number;
  rootId: string;
  durableSeq: number;
  journalBytes: number;
}

export interface CheckpointRef {
  agentId: string;
  taskRunId: string;
  generation: number;
  /** Native leaf entry selected at capture (null when unmaterialized). */
  leafEntryId: string | null;
  /** Content hash of the checkpoint bytes. */
  sha256: string;
  bytes: number;
  createdAt: string;
  superseded: boolean;
  /** Registered native source copied into this checkpoint; absent in legacy stores. */
  historySourceId?: string | null;
}

/** A result text kept beside the journal, as its journal record references it. */
export interface ResultRef {
  file: string;
  bytes: number;
  /** Content hash of the UTF-8 bytes. */
  sha256: string;
}

export interface StoreFailure {
  readonly causeCode: string | null;
  readonly message: string;
  readonly at: string;
}

export interface RunStore {
  readonly rootId: string;
  readonly commits: CommitNotifications;
  /** Latched durability failure; free space alone does not restore write authority. */
  writeFailure(): StoreFailure | null;
  onWriteFailure(listener: () => void): void;
  append(kind: JournalKind, body: Record<string, unknown>): JournalRecord;
  appendBatch(entries: readonly JournalEntry[]): JournalRecord[];
  /** Records since (exclusive) a cursor, bounded. */
  readSince(cursor: number, limit: number): { records: JournalRecord[]; cursor: number };
  loadCommand(requestId: string): JournalRecord | null;
  recordCommand(requestId: string, record: JournalRecord): void;
  saveCheckpoint(ref: CheckpointRef, bytes: Uint8Array): void;
  loadCheckpoint(agentId: string): { ref: CheckpointRef; bytes: Uint8Array } | null;
  supersedeCheckpoint(agentId: string): void;
  /** Keep a generation's result text durably beside the journal; the caller journals the returned reference. */
  saveResult(agentId: string, taskRunId: string, generation: number, text: string): ResultRef;
  /** The text a reference names; a missing or altered text fails (RECOVERY_CORRUPT). */
  loadResult(agentId: string, ref: ResultRef): string;
  /** Highest committed seq. */
  durableSeq(): number;
  close(): void;
}

function sha256Hex(bytes: Uint8Array): string {
  return createHash("sha256").update(bytes).digest("hex");
}

function frame(record: JournalRecord): Buffer {
  const json = JSON.stringify(record);
  const body = Buffer.from(json, "utf8");
  const sum = createHash("sha256").update(body).digest("hex").slice(0, 16);
  return Buffer.from(`${body.length} ${sum} ${json}\n`, "utf8");
}

const MAX_FRAME_BYTES = 64 * 1024 * 1024;
const FRAME_HEADER_BYTES = `${MAX_FRAME_BYTES} 0000000000000000 `.length;
const SCAN_CHUNK_BYTES = 256 * 1024;

function parseFrame(line: string): { record: JournalRecord } | { torn: true } | { corrupt: string } {
  const first = line.indexOf(" ");
  const second = line.indexOf(" ", first + 1);
  if (first < 0 || second < 0) return { torn: true };
  const len = Number(line.slice(0, first));
  const sum = line.slice(first + 1, second);
  const json = line.slice(second + 1);
  if (!Number.isInteger(len) || len < 0 || len > MAX_FRAME_BYTES) return { torn: true };
  if (Buffer.byteLength(json, "utf8") !== len) return { torn: true };
  const actual = hash("sha256", json).slice(0, 16);
  if (actual !== sum) return { corrupt: "checksum mismatch" };
  try {
    const record = JSON.parse(json) as JournalRecord;
    if (!Number.isInteger(record.seq) || typeof record.kind !== "string") return { corrupt: "bad record shape" };
    return { record };
  } catch {
    return { corrupt: "unparseable record" };
  }
}

export function fsyncDir(dir: string): void {
  const fd = openSync(dir, "r");
  try {
    fsyncSync(fd);
  } finally {
    closeSync(fd);
  }
}

export function fsyncFile(path: string): void {
  const fd = openSync(path, "r");
  try {
    fsyncSync(fd);
  } finally {
    closeSync(fd);
  }
}

/** Write a file durably: temp file, fsync, atomic rename, directory fsync. */
function writeDurably(path: string, data: string | Uint8Array): void {
  const tmp = `${path}.${randomUUID()}.tmp`;
  writeFileSync(tmp, data);
  fsyncFile(tmp);
  renameSync(tmp, path);
  fsyncDir(dirname(path));
}

interface LockOwner {
  pid: number;
  bootId: string;
  starttime: string | null;
  acquiredAt: string;
  /** Distinguishes lock incarnations, so a contender retires only the lock it saw. */
  nonce: string;
}

/**
 * Exclusive root ownership lock. The lock directory is published by an
 * atomic rename of a fully written staging directory, so a lock never exists
 * without its owner record. The owner is identified by pid + boot id +
 * process start time; a lock whose owner process no longer exists (crash,
 * reboot, pid reuse) is retired by an atomic rename that exactly one
 * contender wins, and only if it is still the incarnation that contender
 * observed. Epochs fence protocol activity; they never replace this lock.
 */
export class RootLock {
  private rootDir: string;
  private lockDir: string;
  private held = false;

  constructor(rootDir: string) {
    this.rootDir = rootDir;
    this.lockDir = join(rootDir, "root.lock");
  }

  acquire(): { ok: true } | { ok: false; error: ReturnType<typeof err> } {
    mkdirSync(this.rootDir, { recursive: true });
    for (let attempt = 0; attempt < 2; attempt++) {
      if (this.tryPublish()) {
        this.held = true;
        return { ok: true };
      }
      const owner = this.readOwner();
      if (owner === null || ownerAlive(owner)) {
        const who = owner ? `pid ${owner.pid} since ${owner.acquiredAt}` : "an owner still publishing its record";
        return { ok: false, error: err("CONFLICT", `root store locked by ${who}`) };
      }
      if (!this.retireIfOwner(owner)) break;
    }
    return { ok: false, error: err("CONFLICT", "root store lock contended; retry") };
  }

  release(): void {
    if (!this.held) return;
    this.held = false;
    // Rename first: a contender can never publish into a half-removed lock.
    const released = join(this.rootDir, `root.lock.released-${randomUUID()}`);
    try {
      renameSync(this.lockDir, released);
    } catch {
      return; // The root directory itself is gone: nothing left to release.
    }
    rmSync(released, { recursive: true, force: true });
  }

  /**
   * Retire the lock only if it is still the dead incarnation observed: the
   * rename is atomic, and a lock found to be a newer incarnation is put back.
   */
  private retireIfOwner(seen: LockOwner): boolean {
    const retired = join(this.rootDir, `root.lock.stale-${randomUUID()}`);
    try {
      renameSync(this.lockDir, retired);
    } catch {
      return true; // Another contender retired it; publishing decides.
    }
    let found: LockOwner | null = null;
    try {
      found = JSON.parse(readFileSync(join(retired, "owner.json"), "utf8")) as LockOwner;
    } catch {
      found = null;
    }
    if (found?.nonce === seen.nonce) {
      rmSync(retired, { recursive: true, force: true });
      return true;
    }
    try {
      renameSync(retired, this.lockDir);
    } catch {
      // A third contender published meanwhile; leave the moved lock for diagnosis.
    }
    return false;
  }

  private tryPublish(): boolean {
    const staging = join(this.rootDir, `root.lock.staging-${randomUUID()}`);
    mkdirSync(staging);
    const self = readProcessIdentity(process.pid);
    const owner: LockOwner = { pid: process.pid, bootId: self?.bootId ?? "unknown", starttime: self?.starttime ?? null, acquiredAt: new Date().toISOString(), nonce: randomUUID() };
    writeFileSync(join(staging, "owner.json"), JSON.stringify(owner));
    fsyncFile(join(staging, "owner.json"));
    fsyncDir(staging);
    try {
      renameSync(staging, this.lockDir);
    } catch {
      rmSync(staging, { recursive: true, force: true });
      return false;
    }
    fsyncDir(this.rootDir);
    return true;
  }

  private readOwner(): LockOwner | null {
    try {
      return JSON.parse(readFileSync(join(this.lockDir, "owner.json"), "utf8")) as LockOwner;
    } catch {
      return null;
    }
  }
}

function ownerAlive(owner: LockOwner): boolean {
  const verdict = verifyOwnership(owner.pid, owner.starttime === null ? null : { bootId: owner.bootId, starttime: owner.starttime });
  return verdict === "live-match" || verdict === "unknown";
}

const JOURNAL_FILE = "journal.log";
const MANIFEST_FILE = "MANIFEST.json";
const CHECKPOINT_PREFIX = "gen-";
const RESULT_PREFIX = "result-";

function checkManifest(manifest: Manifest, rootId: string): void {
  if (manifest.version !== STORE_VERSION || manifest.rootId !== rootId) {
    throw err("RECOVERY_CORRUPT", "manifest version/root mismatch");
  }
  if (!Number.isSafeInteger(manifest.durableSeq) || !Number.isSafeInteger(manifest.journalBytes) || manifest.durableSeq < 0 || manifest.journalBytes < 0) {
    throw err("RECOVERY_CORRUPT", "manifest boundary malformed");
  }
}

function committedFrame(line: string, expected: number): JournalRecord {
  const parsed = parseFrame(line);
  if (!("record" in parsed)) {
    throw err("RECOVERY_CORRUPT", `committed journal corruption: ${"corrupt" in parsed ? parsed.corrupt : "malformed frame"}`);
  }
  if (parsed.record.seq !== expected) throw err("RECOVERY_CORRUPT", `committed journal seq ${parsed.record.seq} out of order`);
  return parsed.record;
}

/** Read through the atomic manifest boundary without taking a root lock or repairing a live journal. */
export class FileJournalArchive implements JournalArchive {
  private readonly directory: string;

  constructor(directory: string) { this.directory = directory; }

  async roots(): Promise<string[]> {
    const entries = await readdir(this.directory, { withFileTypes: true });
    return entries.filter(entry => entry.isDirectory()).map(entry => entry.name).sort();
  }

  async snapshot(rootId: string): Promise<JournalSnapshot> {
    const directory = join(this.directory, rootId);
    const manifestFile = join(directory, MANIFEST_FILE);
    const path = join(directory, JOURNAL_FILE);
    const info = await lstat(path, { bigint: true });
    if (!info.isFile() || !(await lstat(manifestFile)).isFile()) throw err("RECOVERY_CORRUPT", "Invalid session files");
    const manifest = JSON.parse(await readFile(manifestFile, "utf8")) as Manifest;
    checkManifest(manifest, rootId);
    const { durableSeq, journalBytes } = manifest;
    return {
      revision: `${info.ino}:${info.ctimeNs}:${durableSeq}:${journalBytes}`,
      async scan(visit, signal) {
        signal.throwIfAborted();
        let count = 0;
        if (journalBytes > 0) {
          const stream = createReadStream(path, { end: journalBytes - 1, highWaterMark: SCAN_CHUNK_BYTES, signal });
          const pending: Buffer[] = [];
          let bytes = 0;
          for await (const chunk of stream) {
            signal.throwIfAborted();
            const data: Buffer = chunk;
            let start = 0;
            for (let end = data.indexOf(10); end !== -1; end = data.indexOf(10, start)) {
              const part = data.subarray(start, end);
              const line = bytes ? Buffer.concat([...pending, part]) : part;
              visit(committedFrame(line.toString("utf8"), ++count));
              bytes = pending.length = 0;
              start = end + 1;
            }
            if (start < data.length) {
              pending.push(data.subarray(start));
              bytes += data.length - start;
              if (bytes > MAX_FRAME_BYTES + FRAME_HEADER_BYTES) throw err("RECOVERY_CORRUPT", "oversized journal frame");
            }
          }
          if (stream.bytesRead !== journalBytes || bytes) throw err("RECOVERY_CORRUPT", "incomplete committed journal");
        }
        if (count !== durableSeq) throw err("RECOVERY_CORRUPT", "committed journal length mismatch");
      },
    };
  }
}

/** Commit notifications are hints. Observers page the durable journal from their own cursor. */
export class CommitNotifications {
  private listeners = new Set<() => void>();
  private queued = false;

  subscribe(wake: () => void): () => void {
    this.listeners.add(wake);
    return () => this.listeners.delete(wake);
  }

  changed(): void {
    if (this.queued || this.listeners.size === 0) return;
    this.queued = true;
    queueMicrotask(() => {
      this.queued = false;
      for (const wake of [...this.listeners]) {
        if (this.listeners.has(wake)) void this.notify(wake);
      }
    });
  }

  private async notify(wake: () => void): Promise<void> {
    try { await wake(); }
    catch (error) { console.error("subagents: run observer failed:", error); }
  }
}

export class FileRunStore implements RunStore {
  readonly commits = new CommitNotifications();
  readonly rootId: string;
  private dir: string;
  private journalPath: string;
  private manifestPath: string;
  private checkpointDir: string;
  private resultDir: string;
  private seq = 0;
  /** Byte length of the committed journal prefix (the manifest boundary). */
  private committedBytes = 0;
  /** Committed records in seq order (seq n at index n - 1). */
  private records: JournalRecord[] = [];
  private commands = new Map<string, JournalRecord>();
  /** Set when a durability barrier failed; the store refuses further writes. */
  private failure: StoreFailure | null = null;
  private failureListeners = new Set<() => void>();
  /**
   * Set by close(): ownership transferred or disposed. Late writer paths
   * holding this object must fail closed instead of appending behind a new
   * owner (stale seq + manifest rewind = corruption on reopen). Reads stay
   * available for diagnosis.
   */
  private closed = false;

  constructor(rootDir: string, rootId: string) {
    this.dir = rootDir;
    this.rootId = rootId;
    const created = !existsSync(rootDir);
    mkdirSync(rootDir, { recursive: true });
    if (created) fsyncDir(dirname(rootDir));
    this.journalPath = join(rootDir, JOURNAL_FILE);
    this.manifestPath = join(rootDir, MANIFEST_FILE);
    this.checkpointDir = join(rootDir, "checkpoints");
    this.resultDir = join(rootDir, "results");
    if (!existsSync(this.checkpointDir) || !existsSync(this.resultDir)) {
      mkdirSync(this.checkpointDir, { recursive: true });
      mkdirSync(this.resultDir, { recursive: true });
      fsyncDir(rootDir);
    }
    this.open();
  }

  writeFailure(): StoreFailure | null {
    return this.failure;
  }

  onWriteFailure(listener: () => void): void {
    this.failureListeners.add(listener);
  }

  private assertWritable(): void {
    if (this.closed) throw err("STORE_FAILED", "journal is closed: ownership transferred or disposed");
    if (this.failure !== null) throw err("STORE_FAILED", this.failure.message);
  }

  append(kind: JournalKind, body: Record<string, unknown>): JournalRecord {
    return this.appendBatch([{ kind, body }])[0]!;
  }

  appendBatch(entries: readonly JournalEntry[]): JournalRecord[] {
    this.assertWritable();
    if (entries.length === 0) return [];
    const at = new Date().toISOString();
    const records = entries.map(({ kind, body }, i) => ({ seq: this.seq + i + 1, kind, at, body }));
    const lastSeq = this.seq + records.length;
    const framed = Buffer.concat(records.map(frame));
    try {
      const fd = openSync(this.journalPath, "a");
      try {
        const written = writeSync(fd, framed);
        if (written !== framed.length) throw new Error(`short journal write (${written}/${framed.length} bytes)`);
        fsyncSync(fd);
      } finally {
        closeSync(fd);
      }
      this.writeManifest(lastSeq, this.committedBytes + framed.length);
    } catch (e) {
      // Bytes past the committed boundary are an uncommitted tail; the next
      // open truncates them. This process must not append behind them.
      const code = (e as NodeJS.ErrnoException).code;
      this.failure = Object.freeze({
        causeCode: typeof code === "string" ? code : null,
        message: `journal unavailable after a failed durability barrier: ${(e as Error).message}. Repair storage, then restart Pi and reopen this session; /reload retains this failed store. Uncommitted effects require reconciliation, not replay.`,
        at: new Date().toISOString(),
      });
      // Failure notification cannot require the journal it reports on.
      for (const listener of this.failureListeners) {
        try { listener(); }
        catch (error) { console.error("subagents: storage failure observer failed:", error); }
      }
      throw err("STORE_FAILED", this.failure.message);
    }
    this.seq = lastSeq;
    this.committedBytes += framed.length;
    for (const record of records) this.index(record);
    this.commits.changed();
    return records;
  }

  readSince(cursor: number, limit: number): { records: JournalRecord[]; cursor: number } {
    const start = Math.max(0, Math.min(cursor, this.records.length));
    const out = this.records.slice(start, start + Math.max(0, limit));
    return { records: out, cursor: out.length > 0 ? out[out.length - 1]!.seq : cursor };
  }

  loadCommand(requestId: string): JournalRecord | null {
    return this.commands.get(requestId) ?? null;
  }

  recordCommand(requestId: string, record: JournalRecord): void {
    this.append("command.accepted", { requestId, seq: record.seq, kind: record.kind });
    this.commands.set(requestId, record);
  }

  /**
   * Publish a checkpoint: synchronize the new copy, commit the journal
   * record that references it, then retire predecessors (superseded record
   * first, file removal after). At most two copies exist during replacement.
   */
  saveCheckpoint(ref: CheckpointRef, bytes: Uint8Array): void {
    this.assertWritable();
    const agentDir = join(this.checkpointDir, ref.agentId);
    if (!existsSync(agentDir)) {
      mkdirSync(agentDir, { recursive: true });
      fsyncDir(this.checkpointDir);
    }
    const file = `${CHECKPOINT_PREFIX}${ref.generation}-${randomUUID()}.bin`;
    writeDurably(join(agentDir, file), bytes);
    this.append("checkpoint.published", {
      agentId: ref.agentId,
      taskRunId: ref.taskRunId,
      generation: ref.generation,
      leafEntryId: ref.leafEntryId,
      sha256: ref.sha256,
      bytes: ref.bytes,
      createdAt: ref.createdAt,
      historySourceId: ref.historySourceId ?? null,
      file,
    });
    this.retirePredecessors(ref.agentId, file);
  }

  /** The live checkpoint is the latest committed publication; it must validate. */
  loadCheckpoint(agentId: string): { ref: CheckpointRef; bytes: Uint8Array } | null {
    const published = this.latestPublished(agentId);
    if (!published) return null;
    const b = published.body as { taskRunId: string; generation: number; leafEntryId: string | null; sha256: string; bytes: number; createdAt: string; file: string; historySourceId?: string | null };
    let bytes: Buffer;
    try {
      bytes = readFileSync(join(this.checkpointDir, agentId, b.file));
    } catch (e) {
      throw err("RECOVERY_CORRUPT", `live checkpoint ${agentId}/${b.file} unreadable: ${(e as Error).message}`);
    }
    if (bytes.length !== b.bytes || sha256Hex(bytes) !== b.sha256) {
      throw err("RECOVERY_CORRUPT", `live checkpoint ${agentId}/${b.file} failed validation`);
    }
    return {
      ref: { agentId, taskRunId: b.taskRunId, generation: b.generation, leafEntryId: b.leafEntryId, sha256: b.sha256, bytes: b.bytes, createdAt: b.createdAt, superseded: false, historySourceId: b.historySourceId ?? null },
      bytes,
    };
  }

  supersedeCheckpoint(agentId: string): void {
    this.assertWritable();
    const published = this.latestPublished(agentId);
    if (!published) return;
    this.retirePredecessors(agentId, (published.body as { file: string }).file);
  }

  saveResult(agentId: string, taskRunId: string, generation: number, text: string): ResultRef {
    this.assertWritable();
    const bytes = Buffer.from(text, "utf8");
    const file = `${RESULT_PREFIX}${taskRunId}-${generation}.txt`;
    try {
      const agentDir = join(this.resultDir, agentId);
      if (!existsSync(agentDir)) {
        mkdirSync(agentDir, { recursive: true });
        fsyncDir(this.resultDir);
      }
      writeDurably(join(agentDir, file), bytes);
    } catch (e) {
      throw err("STORE_FAILED", `result text ${agentId}/${file} not saved: ${(e as Error).message}`);
    }
    return { file, bytes: bytes.length, sha256: sha256Hex(bytes) };
  }

  loadResult(agentId: string, ref: ResultRef): string {
    let bytes: Buffer;
    try {
      bytes = readFileSync(join(this.resultDir, agentId, ref.file));
    } catch (e) {
      throw err("RECOVERY_CORRUPT", `result text ${agentId}/${ref.file} unreadable: ${(e as Error).message}`);
    }
    if (bytes.length !== ref.bytes || sha256Hex(bytes) !== ref.sha256) {
      throw err("RECOVERY_CORRUPT", `result text ${agentId}/${ref.file} failed validation`);
    }
    return bytes.toString("utf8");
  }

  durableSeq(): number {
    return this.seq;
  }

  close(): void {
    this.closed = true;
    this.failureListeners.clear();
  }

  private latestPublished(agentId: string): JournalRecord | null {
    for (let i = this.records.length - 1; i >= 0; i--) {
      const r = this.records[i]!;
      if (r.kind === "checkpoint.published" && (r.body as { agentId?: string })["agentId"] === agentId) return r;
    }
    return null;
  }

  private retirePredecessors(agentId: string, liveFile: string): void {
    const agentDir = join(this.checkpointDir, agentId);
    let stale: string[];
    try {
      stale = readdirSync(agentDir).filter((f) => f.startsWith(CHECKPOINT_PREFIX) && f !== liveFile);
    } catch {
      return;
    }
    if (stale.length === 0) return;
    this.append("checkpoint.superseded", { agentId, files: stale });
    for (const f of stale) rmSync(join(agentDir, f), { force: true });
    fsyncDir(agentDir);
  }

  private index(record: JournalRecord): void {
    this.records.push(record);
    const requestId = (record.body as { requestId?: unknown })["requestId"];
    if (typeof requestId === "string" && !this.commands.has(requestId)) this.commands.set(requestId, record);
  }

  private writeManifest(durableSeq: number, journalBytes: number): void {
    const manifest: Manifest = { version: STORE_VERSION, rootId: this.rootId, durableSeq, journalBytes };
    writeDurably(this.manifestPath, JSON.stringify(manifest));
  }

  /**
   * Validate the committed prefix strictly and discard only bytes beyond the
   * manifest boundary (an uncommitted tail), with an explicit recovery event.
   */
  private open(): void {
    if (!existsSync(this.manifestPath)) {
      if (existsSync(this.journalPath) && statSync(this.journalPath).size > 0) {
        throw err("RECOVERY_CORRUPT", "journal present without a manifest");
      }
      writeDurably(this.journalPath, "");
      this.writeManifest(0, 0);
      return;
    }
    let manifest: Manifest;
    try {
      manifest = JSON.parse(readFileSync(this.manifestPath, "utf8")) as Manifest;
    } catch (e) {
      throw err("RECOVERY_CORRUPT", `manifest unreadable: ${(e as Error).message}`);
    }
    checkManifest(manifest, this.rootId);
    let raw: Buffer;
    try {
      raw = readFileSync(this.journalPath);
    } catch (e) {
      throw err("RECOVERY_CORRUPT", `journal unreadable: ${(e as Error).message}`);
    }
    if (raw.length < manifest.journalBytes) {
      throw err("RECOVERY_CORRUPT", `journal (${raw.length} bytes) shorter than its committed boundary (${manifest.journalBytes} bytes)`);
    }
    const committed = raw.subarray(0, manifest.journalBytes).toString("utf8");
    if (committed.length > 0 && !committed.endsWith("\n")) {
      throw err("RECOVERY_CORRUPT", "committed journal does not end on a frame boundary");
    }
    const lines = committed.length > 0 ? committed.slice(0, -1).split("\n") : [];
    for (const line of lines) {
      this.index(committedFrame(line, this.records.length + 1));
    }
    if (this.records.length !== manifest.durableSeq) {
      throw err("RECOVERY_CORRUPT", `committed journal holds ${this.records.length} records; manifest says ${manifest.durableSeq}`);
    }
    this.seq = manifest.durableSeq;
    this.committedBytes = manifest.journalBytes;
    const tail = raw.length - manifest.journalBytes;
    if (tail > 0) {
      truncateSync(this.journalPath, manifest.journalBytes);
      fsyncFile(this.journalPath);
      this.append("recovery.event", { phase: "uncommitted_tail_discarded", bytes: tail });
    }
  }
}

/** Hand-written in-memory dummy sharing the RunStore contract. */
export class InMemoryRunStore implements RunStore {
  readonly commits = new CommitNotifications();
  readonly rootId: string;
  private records: JournalRecord[] = [];
  private commands = new Map<string, JournalRecord>();
  private checkpoints = new Map<string, { ref: CheckpointRef; bytes: Uint8Array }[]>();
  private results = new Map<string, Buffer>();
  private seq = 0;

  constructor(rootId: string) {
    this.rootId = rootId;
  }

  writeFailure(): StoreFailure | null { return null; }
  onWriteFailure(_listener: () => void): void {}

  append(kind: JournalKind, body: Record<string, unknown>): JournalRecord {
    // No closed-guard here (unlike FileRunStore): this store has no manifest
    // or cross-instance seq hazard — state lives in this object, so sharing
    // it across supervisor instances stays consistent. close() is nominal.
    const record: JournalRecord = { seq: ++this.seq, kind, at: new Date().toISOString(), body };
    this.records.push(record);
    this.commits.changed();
    return record;
  }

  appendBatch(entries: readonly JournalEntry[]): JournalRecord[] {
    const at = new Date().toISOString();
    const records = entries.map(({ kind, body }, i) => ({ seq: this.seq + i + 1, kind, at, body }));
    for (const record of records) {
      this.records.push(record);
      const requestId = record.body["requestId"];
      if (typeof requestId === "string" && !this.commands.has(requestId)) this.commands.set(requestId, record);
    }
    this.seq += records.length;
    if (records.length) this.commits.changed();
    return records;
  }

  readSince(cursor: number, limit: number): { records: JournalRecord[]; cursor: number } {
    const start = Math.max(0, Math.min(cursor, this.records.length));
    const out = this.records.slice(start, start + Math.max(0, limit));
    return { records: out, cursor: out.length > 0 ? out[out.length - 1]!.seq : cursor };
  }

  loadCommand(requestId: string): JournalRecord | null {
    return this.commands.get(requestId) ?? null;
  }

  recordCommand(requestId: string, record: JournalRecord): void {
    this.commands.set(requestId, record);
  }

  saveCheckpoint(ref: CheckpointRef, bytes: Uint8Array): void {
    const list = this.checkpoints.get(ref.agentId) ?? [];
    list.push({ ref: { ...ref }, bytes: bytes.slice() });
    while (list.length > 2) list.shift();
    this.checkpoints.set(ref.agentId, list);
    this.append("checkpoint.published", {
      agentId: ref.agentId,
      taskRunId: ref.taskRunId,
      generation: ref.generation,
      historySourceId: ref.historySourceId ?? null,
      sha256: ref.sha256,
      bytes: ref.bytes,
    });
  }

  loadCheckpoint(agentId: string): { ref: CheckpointRef; bytes: Uint8Array } | null {
    const list = this.checkpoints.get(agentId) ?? [];
    for (let i = list.length - 1; i >= 0; i--) {
      const entry = list[i]!;
      if (entry.ref.superseded) continue;
      if (sha256Hex(entry.bytes) !== entry.ref.sha256) {
        throw err("RECOVERY_CORRUPT", `checkpoint ${agentId} failed validation`);
      }
      return { ref: { ...entry.ref }, bytes: entry.bytes.slice() };
    }
    return null;
  }

  supersedeCheckpoint(agentId: string): void {
    const list = this.checkpoints.get(agentId) ?? [];
    while (list.length > 1) list.shift();
  }

  saveResult(agentId: string, taskRunId: string, generation: number, text: string): ResultRef {
    const bytes = Buffer.from(text, "utf8");
    const file = `${RESULT_PREFIX}${taskRunId}-${generation}.txt`;
    this.results.set(`${agentId}/${file}`, bytes);
    return { file, bytes: bytes.length, sha256: sha256Hex(bytes) };
  }

  loadResult(agentId: string, ref: ResultRef): string {
    const bytes = this.results.get(`${agentId}/${ref.file}`);
    if (!bytes || bytes.length !== ref.bytes || sha256Hex(bytes) !== ref.sha256) {
      throw err("RECOVERY_CORRUPT", `result text ${agentId}/${ref.file} failed validation`);
    }
    return bytes.toString("utf8");
  }

  durableSeq(): number {
    return this.seq;
  }

  close(): void {}
}

export function checkpointSha256(bytes: Uint8Array): string {
  return sha256Hex(bytes);
}
