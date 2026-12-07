import { closeSync, fstatSync, openSync } from 'node:fs';
import type { SearchIndex } from '@ponygirls/pi-search';
import { LeaseLost, noText, type Catalogue, type SessionFile } from './catalogue.ts';
import { sessionFiles, statusOf, type FileStatus, type FoundFile } from './discovery.ts';
import type { Embedding } from './embedding.ts';
import { asHolderOf, nameHolder, namesHolder, putPart, removeSomeOf } from './engine.ts';
import { LINE_FEED, linesOf } from './lines.ts';
import { bodyOf, readEntry, type Part, type PartKind } from './parts.ts';
import { projectOf } from './projects.ts';
import type { Redaction } from './redaction.ts';
import { activityWanted, type Setting } from './setting.ts';
import { Windows } from './windows.ts';

/** A lease that was not renewed for this long is taken over by another worker. */
export const LEASE_EXPIRY_MILLISECONDS = 30_000;
/** The holder renews its lease when this long has passed since it last did: between two batches and while it waits. */
export const LEASE_RENEWAL_MILLISECONDS = 5_000;
/** How long the worker waits between two looks at the session files, and a waiting worker between two tries. */
export const PASS_INTERVAL_MILLISECONDS = 5_000;
export interface Times { readonly leaseExpiry: number; readonly leaseRenewal: number; readonly passInterval: number }
export const TIMES: Times = { leaseExpiry: LEASE_EXPIRY_MILLISECONDS, leaseRenewal: LEASE_RENEWAL_MILLISECONDS, passInterval: PASS_INTERVAL_MILLISECONDS };

/** A batch is what is put between two records of how far a file was read: one write transaction an index. It
 *  ends with the entry that reaches one of these, so a write lock is held for about a third of a second at the
 *  engine's 2.8 MB of text a second. */
export const BATCH_DOCUMENTS = 256;
export const BATCH_TEXT_BYTES = 1 << 20;
/** Most bytes of a file are no part: a batch also ends after this many bytes of the file. */
export const BATCH_FILE_BYTES = 16 << 20;
export interface Limits { readonly batchDocuments: number; readonly batchTextBytes: number; readonly batchFileBytes: number }
export const LIMITS: Limits = { batchDocuments: BATCH_DOCUMENTS, batchTextBytes: BATCH_TEXT_BYTES, batchFileBytes: BATCH_FILE_BYTES };

/** A new host has thousands of files to give a row: a request to stop is heard after this many. */
const REGISTRATIONS_A_BREATH = 256;
/** A file whose header does not end within this many bytes is no session file, as Pi's own scan has it. */
export const HEADER_SCAN_BYTES = 1 << 20;

export interface Clock { now(): number }
/** The lease is compared between processes, so the clock is the host's wall clock. */
export const SYSTEM_CLOCK: Clock = { now: () => Date.now() };

/** What a worker did last; it is told after each, so that a test can end the worker between any two. */
export type Step = 'state' | 'registered' | 'retired' | 'removed' | 'forgotten' | 'activity-claimed' | 'activity-released'
  | 'conversation-put' | 'activity-put' | 'advanced' | 'settled' | 'embedded';

export interface IndexerPorts {
  readonly catalogue: Catalogue;
  readonly conversation: SearchIndex;
  readonly activity: SearchIndex;
  readonly redaction: Redaction;
  /** The conversation's vectors: it embeds for the service that the account's search settings name, or nothing. */
  readonly embedding: Embedding;
  readonly clock: Clock;
  /** `resolveProject` of the inbox. */
  readonly resolveProject: (directory: string) => string;
  readonly observe: (step: Step) => void;
  /** Lets the process hear what happened meanwhile (a request to stop), between two batches. */
  readonly breathe: () => Promise<void>;
}

export interface IndexerOptions {
  /** The directory whose `sessions` and `subagents` trees are indexed. */
  readonly agentDirectory: string;
  /** This worker's name in the lease. */
  readonly holder: string;
  readonly pid: number;
  readonly times: Times;
  readonly limits: Limits;
}

/** What the loop of a worker asks of whoever runs it. */
export interface Control {
  setting(): Setting;
  stopped(): boolean;
  /** Resolves after `milliseconds`, or earlier when the worker is told to stop. */
  sleep(milliseconds: number): Promise<void>;
}

export interface PassResult {
  /** Session files found in the two trees. */
  readonly files: number;
  readonly registered: number;
  readonly retired: number;
  /** Calls of `put`, whether or not the index already held the document. */
  readonly puts: number;
  readonly textBytesPut: number;
  /** False where the pass ended because the worker was told to stop. */
  readonly complete: boolean;
}

/** The worker was told to stop: what it was doing ends here, and the catalogue says where the next worker goes on. */
class Stopped extends Error {}

interface Header { readonly session: string; readonly cwd: string | null; readonly started: string | null; readonly end: number; readonly skippedLines: number; readonly windows: Windows }
interface Document { readonly offset: number; readonly part: Part }
type Counter = { files: number; registered: number; retired: number; puts: number; textBytesPut: number };

const LINE_FEED_BYTES = Buffer.from([LINE_FEED]);
const utf8Bytes = (text: string): number => Buffer.byteLength(text, 'utf8');
const errnoCode = (error: unknown): string | undefined => {
  const code = error instanceof Error ? (error as NodeJS.ErrnoException).code : undefined;
  // Node's own errors and SQLite's carry a code too; only the operating system's are a file's failure.
  return typeof code === 'string' && /^E[A-Z0-9]+$/.test(code) && !code.startsWith('ERR_') ? code : undefined;
};
/** Newest first; times are decimal text of nanoseconds. */
const byModifiedDescending = (a: FoundFile, b: FoundFile): number => {
  const [x, y] = [BigInt(a.status.modified), BigInt(b.status.modified)];
  return x === y ? (a.path < b.path ? -1 : a.path > b.path ? 1 : 0) : x > y ? -1 : 1;
};
const byOriginThenPath = (a: FoundFile, b: FoundFile): number =>
  a.origin !== b.origin ? (a.origin === 'main' ? -1 : 1) : a.path < b.path ? -1 : a.path > b.path ? 1 : 0;

function readHeader(descriptor: number, size: number): Header | null {
  let skippedLines = 0;
  const windows = new Windows(Buffer.alloc(0), Buffer.alloc(0));
  for (const line of linesOf(descriptor, 0, Math.min(size, HEADER_SCAN_BYTES))) {
    windows.extend(line.bytes);
    windows.extend(LINE_FEED_BYTES);
    let parsed: unknown;
    try { parsed = JSON.parse(line.bytes.toString('utf8')); } catch { parsed = undefined; }
    if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) { skippedLines += 1; continue; }
    const header = parsed as Readonly<Record<string, unknown>>;
    // As Pi reads a file: its first entry is the header, or the file is no session.
    if (header.type !== 'session' || typeof header.id !== 'string' || header.id === '') return null;
    return { session: header.id, cwd: typeof header.cwd === 'string' ? header.cwd : null, started: typeof header.timestamp === 'string' ? header.timestamp : null, end: line.end, skippedLines, windows };
  }
  return null;
}

/** Keeps one index root level with the session files of one agent directory, as the holder of the root's lease.
 *  Every step leaves the indices and the catalogue so that the steps after it, by this worker or the next, arrive
 *  where an undisturbed worker arrives: a part is put before the catalogue says its line was read, and documents
 *  are removed only of a file that the catalogue already calls retired, or whose activity it no longer calls held. */
export class Indexer {
  readonly #ports: IndexerPorts;
  readonly #options: IndexerOptions;
  readonly #projects = new Map<string, string | null>();
  #holding = false;
  #renewed = 0;
  #doing = 'starting';
  #projectsRetried = false;
  /** What the catalogue says of the embedding, as far as this worker has read or written it since it took the
   *  lease: what it failed at last, and whether it is complete. */
  #embeddingFailure: string | null | undefined = undefined;
  #embeddingComplete: boolean | undefined = undefined;

  constructor(ports: IndexerPorts, options: IndexerOptions) {
    this.#ports = ports;
    this.#options = options;
  }

  get holding(): boolean { return this.#holding; }

  /** Takes the lease where it is free or its holder silent, and then names itself the writer of both indices:
   *  from then on no earlier holder can write to them. */
  acquire(): boolean {
    const { catalogue, conversation, activity, clock } = this.#ports;
    const now = clock.now();
    this.#holding = catalogue.acquireLease(this.#options.holder, this.#options.pid, now, this.#options.times.leaseExpiry, this.#doing);
    if (!this.#holding) return false;
    this.#renewed = now;
    this.#embeddingFailure = undefined;
    this.#embeddingComplete = undefined;
    // An index that was written and names no writer was emptied (the engine does so to an index of other
    // versions) or put anew: what the catalogue says was read is not in it, and every file is read again.
    if (catalogue.texts() !== null && ![conversation, activity].every(namesHolder)) this.#step('state', () => this.#asHolder(() => catalogue.retireAll()));
    for (const index of [conversation, activity]) nameHolder(index, this.#options.holder);
    return true;
  }

  release(): void {
    if (this.#holding) this.#ports.catalogue.releaseLease(this.#options.holder);
    this.#holding = false;
  }

  /** Renews the lease when it is time to. A worker that lost it stops at once: another one indexes now. */
  #beat(doing: string): void {
    this.#doing = doing;
    const now = this.#ports.clock.now();
    if (now - this.#renewed < this.#options.times.leaseRenewal) return;
    if (!this.#ports.catalogue.renewLease(this.#options.holder, now, doing)) {
      this.#holding = false;
      throw new LeaseLost();
    }
    this.#renewed = now;
  }

  #asHolder<T>(body: () => T): T {
    try {
      return this.#ports.catalogue.holding(this.#options.holder, body);
    } catch (error) {
      if (error instanceof LeaseLost) this.#holding = false;
      throw error;
    }
  }

  #inIndex<T>(index: SearchIndex, body: () => T): T {
    try {
      return asHolderOf(index, this.#options.holder, body);
    } catch (error) {
      if (error instanceof LeaseLost) this.#holding = false;
      throw error;
    }
  }

  /** Lets the process hear what happened meanwhile, and ends the pass where it was told to stop. Every loop of a
   *  pass that can last comes by here: between two batches, two removals, two files. */
  async #rest(control: Pick<Control, 'stopped'>): Promise<void> {
    await this.#ports.breathe();
    if (control.stopped()) throw new Stopped();
  }

  #step<T>(step: Step, body: () => T): T {
    const result = body();
    this.#ports.observe(step);
    return result;
  }

  #failed(error: unknown): void {
    const text = error instanceof Error ? `${error.name}: ${error.message}` : String(error);
    this.#asHolder(() => this.#ports.catalogue.setFailure({ at: this.#ports.clock.now(), text }));
  }

  /** The worker's loop: holds the lease or waits for it, looks at the session files every interval, and gives
   *  the lease back when it is told to stop. A pass that fails is recorded and tried again at the next look. */
  async run(control: Control): Promise<void> {
    const { passInterval, leaseRenewal } = this.#options.times;
    try {
      while (!control.stopped()) {
        try {
          if (!this.#holding) {
            // Vectors are embedded and a graph is kept only by the holder of the lease.
            this.#ports.embedding.close();
            if (!this.acquire()) { await control.sleep(passInterval); continue; }
          }
          await this.pass(control.setting(), control);
          // Until the next look the worker embeds, where there is something to embed, and waits otherwise.
          if (await this.embed(control)) continue;
          for (let waited = 0; waited < passInterval && !control.stopped(); waited += leaseRenewal) {
            await control.sleep(Math.min(leaseRenewal, passInterval - waited));
            this.#beat('waiting');
          }
        } catch (error) {
          if (error instanceof LeaseLost) continue;
          // What failed is recorded and the lease given up, so that a worker that keeps failing does not keep
          // another one, which may not fail, from indexing.
          // A failure that cannot be recorded, because this worker holds no lease or the catalogue fails too,
          // ends the worker with it.
          if (!this.#holding) throw error;
          try { this.#failed(error); } catch (second) { if (!(second instanceof LeaseLost)) throw second; }
          this.release();
          await control.sleep(passInterval);
        }
      }
    } finally {
      try {
        // What was embedded since the last save is saved by a worker that is told to stop and still holds the lease.
        if (this.#holding && control.stopped()) {
          this.#asHolder(() => {});
          this.#ports.embedding.save();
        }
      } catch (error) {
        if (!(error instanceof LeaseLost)) throw error;
      } finally {
        this.#ports.embedding.close();
        this.release();
      }
    }
  }

  /** Embeds the conversation in steps for the time between two looks, for as long as each step embeds something:
   *  before each step the lease is renewed when that is due, and after each the worker hears a stop. What was appended to the session files is put by
   *  the look before, and by the next one, before another step is spent on vectors. While the catalogue says
   *  that the embedding is complete, no step is made. Whether the time between two looks was used up: false
   *  where the steps ended because nothing was left to embed now. */
  async embed(control: Pick<Control, 'stopped'>): Promise<boolean> {
    const { embedding, clock } = this.#ports;
    const began = clock.now();
    const followed = await embedding.follow();
    if (!followed.open) {
      this.#embeddingFailed(followed.failure);
      return false;
    }
    // A writer that was opened now may adopt another model than the one the vectors are of.
    if (followed.opened) this.#conversationChanges();
    if (this.#embeddingIsComplete()) return false;
    while (!control.stopped()) {
      if (clock.now() - began >= this.#options.times.passInterval) return true;
      this.#beat('embedding');
      const stepped = await embedding.step();
      this.#ports.observe('embedded');
      if (stepped.kind === 'cancelled') return false;
      this.#embeddingFailed(stepped.failure);
      if (stepped.failure !== null) return false;
      if (stepped.counted !== null) {
        const unembedded = stepped.counted.chunks - stepped.counted.withVector;
        // Complete: a step found nothing left, and in one state of the index every chunk without a vector is
        // one that cannot be embedded.
        const complete = !stepped.more && unembedded === stepped.counted.unavailable;
        this.#asHolder(() => this.#ports.catalogue.setEmbeddingCount(unembedded, clock.now(), complete, this.#options.holder));
        this.#embeddingComplete = complete;
      }
      // Nothing left, or a step that saw nothing left while a chunk lacks a vector: the next look comes first.
      if (!stepped.more) return false;
      // A step that embedded nothing and says that there is more (it adopted a model, or the graph took in
      // vectors, or it could not move) is not followed by another before the next look: such steps cost the
      // worker a step a look, whatever they are, and never a processor.
      if (stepped.embedded === 0) return false;
      await this.#ports.breathe();
    }
    return false;
  }

  #embeddingIsComplete(): boolean {
    if (this.#embeddingComplete === undefined) this.#embeddingComplete = this.#ports.catalogue.embedding().complete;
    return this.#embeddingComplete;
  }

  /** Text of the conversation is about to be put or removed, or another model may be adopted: from before that,
   *  the catalogue says that the embedding is not complete, until a step has found nothing left to embed. */
  #conversationChanges(): void {
    if (!this.#embeddingIsComplete()) return;
    this.#asHolder(() => this.#ports.catalogue.setEmbeddingIncomplete());
    this.#embeddingComplete = false;
  }

  /** Records what the embedding failed at, and that it no longer fails, where the catalogue says otherwise. */
  #embeddingFailed(failure: string | null): void {
    const { catalogue, clock } = this.#ports;
    if (this.#embeddingFailure === undefined) this.#embeddingFailure = catalogue.embedding().failure?.text ?? null;
    if (failure === this.#embeddingFailure) return;
    this.#asHolder(() => catalogue.setEmbeddingFailure(failure === null ? null : { at: clock.now(), text: failure }));
    this.#embeddingFailure = failure;
  }

  /** One look at the session files: what is new, gone or changed, then what was appended, newest files first. */
  async pass(setting: Setting, control: Pick<Control, 'stopped'>): Promise<PassResult> {
    const counter: Counter = { files: 0, registered: 0, retired: 0, puts: 0, textBytesPut: 0 };
    try {
      await this.#look(setting, control, counter);
      return { ...counter, complete: true };
    } catch (error) {
      if (error instanceof Stopped) return { ...counter, complete: false };
      throw error;
    }
  }

  async #look(setting: Setting, control: Pick<Control, 'stopped'>, counter: Counter): Promise<void> {
    const { catalogue, redaction } = this.#ports;
    this.#beat('listing');
    if (catalogue.texts() !== redaction.identity) {
      // Texts made by other rules are not these texts: every file is read again under a new id.
      this.#step('state', () => this.#asHolder(() => { catalogue.retireAll(); catalogue.setTexts(redaction.identity); }));
    }
    if (catalogue.setting() !== setting) this.#step('state', () => this.#asHolder(() => catalogue.setSetting(setting)));

    const found = sessionFiles(this.#options.agentDirectory);
    counter.files = found.length;
    const paths = new Set(found.map((file) => file.path));
    const known = new Map(catalogue.files().map((file) => [file.path, file]));
    for (const file of known.values()) {
      if (paths.has(file.path)) continue;
      this.#retire(file.id, counter);
      known.delete(file.path);
    }
    for (const [at, file] of found.filter((candidate) => !known.has(candidate.path)).sort(byOriginThenPath).entries()) {
      if (at % REGISTRATIONS_A_BREATH === REGISTRATIONS_A_BREATH - 1) await this.#rest(control);
      this.#beat('listing');
      const registered = this.#guarded(() => this.#registerPath(file, counter));
      if (registered !== null && registered !== undefined) known.set(file.path, registered);
    }
    const grown = found.filter((file) => { const row = known.get(file.path); return row !== undefined && row.size !== file.status.size; });
    if (grown.length > 0) this.#asHolder(() => { for (const file of grown) { const row = known.get(file.path); if (row !== undefined) catalogue.setSize(row.id, file.status.size); } });
    if (!this.#projectsRetried) { await this.#retryProjects(control); this.#projectsRetried = true; }
    await this.#removeRetired(control);

    for (const file of found.sort(byModifiedDescending)) {
      const listed = known.get(file.path);
      if (listed === undefined || !this.#needsWork(listed, file.status, setting)) continue;
      const row = catalogue.file(listed.id);
      if (row === null) continue;
      await this.#guarded(() => this.#index(row, file, setting, control, counter));
      await this.#rest(control);
    }
  }

  /** A file that cannot be opened or read is recorded and passed over: the others are still indexed. */
  #guarded<T>(body: () => T): T | undefined {
    const failed = (error: unknown): undefined => {
      if (errnoCode(error) === undefined) throw error;
      this.#failed(error);
      return undefined;
    };
    try {
      const result = body();
      return result instanceof Promise ? result.catch(failed) as T : result;
    } catch (error) {
      return failed(error);
    }
  }

  #needsWork(row: SessionFile, status: FileStatus, setting: Setting): boolean {
    if (row.seen === null || row.seen.size !== status.size || row.seen.modified !== status.modified || row.seen.changed !== status.changed) return true;
    if (row.device !== status.device || row.inode !== status.inode) return true;
    return activityWanted(setting, row.origin) ? row.activityOffset !== row.offset : row.activityOffset !== null;
  }

  #retire(id: number, counter: Counter): void {
    this.#step('retired', () => this.#asHolder(() => this.#ports.catalogue.retire(id)));
    counter.retired += 1;
  }

  /** The documents of the files that are gone or changed, then their rows. */
  async #removeRetired(control: Pick<Control, 'stopped'>): Promise<void> {
    const { catalogue, conversation, activity } = this.#ports;
    for (const id of catalogue.retired()) {
      this.#conversationChanges();
      for (const index of [conversation, activity]) await this.#removeFrom(index, id, control);
      this.#step('forgotten', () => this.#asHolder(() => catalogue.forget(id)));
    }
  }

  /** Removes a file's documents from one index, a bounded number a call. A worker that is told to stop between
   *  two calls leaves the rest to the next: the catalogue still says that they are to be removed. */
  async #removeFrom(index: SearchIndex, id: number, control: Pick<Control, 'stopped'>): Promise<void> {
    for (let more = true; more;) {
      this.#beat('removing');
      more = this.#step('removed', () => this.#inIndex(index, () => removeSomeOf(index, id)));
      await this.#rest(control);
    }
  }

  #project(cwd: string | null): string | null {
    if (cwd === null) return null;
    const cached = this.#projects.get(cwd);
    if (cached !== undefined) return cached;
    let project: string | null;
    try {
      project = projectOf(cwd, this.#ports.resolveProject);
    } catch (error) {
      // Git could not say: the session has no project until a worker that starts later can tell.
      this.#failed(error);
      project = null;
    }
    this.#projects.set(cwd, project);
    return project;
  }

  async #retryProjects(control: Pick<Control, 'stopped'>): Promise<void> {
    const { catalogue } = this.#ports;
    for (const file of catalogue.files()) {
      if (file.project !== null) continue;
      await this.#rest(control);
      this.#beat('listing');
      const project = (file.governing === null ? null : catalogue.projectOfSession(file.governing)) ?? this.#project(file.cwd);
      if (project !== null) this.#asHolder(() => catalogue.setProject(file.id, project));
    }
  }

  #registerPath(file: FoundFile, counter: Counter): SessionFile | null {
    let descriptor: number;
    try { descriptor = openSync(file.path, 'r'); } catch (error) { if (errnoCode(error) === 'ENOENT') return null; throw error; }
    try {
      return this.#register(file, descriptor, statusOf(fstatSync(descriptor, { bigint: true })), counter);
    } finally {
      closeSync(descriptor);
    }
  }

  /** Reads the file's header and gives the file a row: read up to the header's end. Null for a file that has no
   *  header yet, or is no session file. */
  #register(file: FoundFile, descriptor: number, status: FileStatus, counter: Counter): SessionFile | null {
    const { catalogue } = this.#ports;
    const header = readHeader(descriptor, status.size);
    if (header === null) return null;
    const project = (file.governing === null ? null : catalogue.projectOfSession(file.governing)) ?? this.#project(header.cwd);
    const registered = this.#step('registered', () => this.#asHolder(() => catalogue.register({
      path: file.path, device: status.device, inode: status.inode, origin: file.origin,
      session: header.session, cwd: header.cwd, started: header.started, project, governing: file.governing,
      offset: header.end, size: status.size, skippedLines: header.skippedLines, ...header.windows.digests(),
    })));
    counter.registered += 1;
    return registered;
  }

  /** Brings one file's documents level with the file. */
  async #index(known: SessionFile, file: FoundFile, setting: Setting, control: Pick<Control, 'stopped'>, counter: Counter): Promise<void> {
    const { catalogue, activity } = this.#ports;
    let descriptor: number;
    // Gone since the listing: the next look retires it.
    try { descriptor = openSync(file.path, 'r'); } catch (error) { if (errnoCode(error) === 'ENOENT') return; throw error; }
    try {
      // The status is taken before anything is read: whatever changes the file later changes it against this.
      const status = statusOf(fstatSync(descriptor, { bigint: true }));
      let row = known;
      let windows = Windows.read(descriptor, row.offset);
      const digests = windows.digests();
      if (status.device !== row.device || status.inode !== row.inode || status.size < row.offset || digests.headDigest !== row.headDigest || digests.tailDigest !== row.tailDigest) {
        // Not the bytes that were read: another file at this path, a shorter one, or other bytes at either end.
        this.#retire(row.id, counter);
        const registered = this.#register(file, descriptor, status, counter);
        await this.#removeRetired(control);
        if (registered === null) return;
        row = registered;
        windows = Windows.read(descriptor, row.offset);
      }
      const wanted = activityWanted(setting, row.origin);
      if (!wanted && row.activityOffset !== null) {
        const id = row.id;
        // From here on the catalogue promises no activity document of this file, so that some may be removed.
        if (row.activityOffset !== 0) this.#step('activity-claimed', () => this.#asHolder(() => catalogue.setActivityOffset(id, 0)));
        await this.#removeFrom(activity, id, control);
        this.#step('activity-released', () => this.#asHolder(() => catalogue.setActivityOffset(id, null)));
      }
      let activityOffset = wanted ? row.activityOffset : null;
      if (wanted && activityOffset === null) {
        const id = row.id;
        this.#step('activity-claimed', () => this.#asHolder(() => catalogue.setActivityOffset(id, 0)));
        activityOffset = 0;
      }
      if (activityOffset !== null && activityOffset < row.offset) {
        // The setting came to ask for this file's activity after its conversation was read.
        await this.#read(row, descriptor, activityOffset, row.offset, 'activity', null, control, counter);
      }
      await this.#read(row, descriptor, row.offset, status.size, wanted ? 'both' : 'conversation', windows, control, counter);
      const id = row.id;
      this.#step('settled', () => this.#asHolder(() => catalogue.settle(id, status)));
    } finally {
      closeSync(descriptor);
    }
  }

  /** Reads the lines from `from` up to `to` in batches. `what` says which parts are put: with `activity` alone
   *  only how far the activity is indexed moves, and nothing is counted, since those lines were counted before. */
  async #read(row: SessionFile, descriptor: number, from: number, to: number, what: 'conversation' | 'both' | 'activity', windows: Windows | null, control: Pick<Control, 'stopped'>, counter: Counter): Promise<void> {
    const { catalogue, conversation, activity, redaction } = this.#ports;
    const { limits } = this.#options;
    let batch = { start: from, end: from, conversation: [] as Document[], activity: [] as Document[], textBytes: 0, seen: noText(), skippedLines: 0, unreadableParts: 0, name: undefined as string | null | undefined, lastEntry: undefined as string | undefined };
    const put = (index: SearchIndex, documents: Document[], step: Step): void => {
      if (documents.length === 0) return;
      this.#step(step, () => this.#inIndex(index, () => { for (const document of documents) putPart(index, { file: row.id, offset: document.offset, place: document.part.place }, document.part.text); }));
      counter.puts += documents.length;
      for (const document of documents) counter.textBytesPut += utf8Bytes(document.part.text);
    };
    const flush = (): void => {
      const done = batch;
      if (done.end === done.start) return;
      this.#beat('indexing');
      if (what !== 'activity' && done.conversation.length > 0) this.#conversationChanges();
      if (what !== 'activity') put(conversation, done.conversation, 'conversation-put');
      if (what !== 'conversation') put(activity, done.activity, 'activity-put');
      this.#step('advanced', () => this.#asHolder(() => {
        if (windows === null) catalogue.setActivityOffset(row.id, done.end);
        else catalogue.advance(row.id, { offset: done.end, activity: what === 'both', ...windows.digests(), skippedLines: done.skippedLines, unreadableParts: done.unreadableParts, seen: done.seen, name: done.name, lastEntry: done.lastEntry });
      }));
      batch = { start: done.end, end: done.end, conversation: [], activity: [], textBytes: 0, seen: noText(), skippedLines: 0, unreadableParts: 0, name: undefined, lastEntry: undefined };
    };
    for (const line of linesOf(descriptor, from, to)) {
      const entry = readEntry(line.bytes, redaction);
      if (windows !== null) { windows.extend(line.bytes); windows.extend(LINE_FEED_BYTES); }
      if (!entry.entry) batch.skippedLines += 1;
      batch.unreadableParts += entry.unreadable;
      if (entry.name !== undefined) batch.name = entry.name;
      if (entry.timestamp !== undefined) batch.lastEntry = entry.timestamp;
      for (const part of entry.parts) {
        const bytes = utf8Bytes(part.text);
        const counted: { parts: number; bytes: number } = batch.seen[part.kind as PartKind];
        counted.parts += 1;
        counted.bytes += bytes;
        const body = bodyOf(part.kind);
        if (body === 'conversation' ? what === 'activity' : what === 'conversation') continue;
        (body === 'conversation' ? batch.conversation : batch.activity).push({ offset: line.offset, part });
        batch.textBytes += bytes;
      }
      batch.end = line.end;
      if (batch.conversation.length + batch.activity.length >= limits.batchDocuments || batch.textBytes >= limits.batchTextBytes || batch.end - batch.start >= limits.batchFileBytes) {
        flush();
        await this.#rest(control);
      }
    }
    flush();
  }
}
