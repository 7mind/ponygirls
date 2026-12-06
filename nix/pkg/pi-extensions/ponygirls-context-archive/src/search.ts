import { rmSync } from "node:fs";
import { IndexDirectoryNotNameable, IndexDirectoryNotPrivate, IndexVersionChanged, SearchRefusal, openSearchIndex, type SearchIndex, type WordPage } from "@ponygirls/pi-search";
import { archivedTexts, type Archive, type ArchiveRecord, type FindIndex, type PlannedOriginal, type RankedPage, type TextPath } from "./archive.ts";

/** The index of a session lives in the directory of this suffix beside the session file. */
export const SEARCH_DIRECTORY_SUFFIX = ".search";
/** How long one boundary may go on indexing archives that the index does not hold yet. */
export const FILL_SLICE_MILLISECONDS = 50;

/** What the search takes from outside: the engine, the file system and the time. */
export interface SearchPorts {
  /** Opens the index that lives in `directory`, creating it; null opens one in memory. */
  open(directory: string | null): SearchIndex;
  /** Removes the directory of an index with all it holds. */
  discard(directory: string): void;
  /** Milliseconds of a clock that does not go back. */
  now(): number;
}
export const SYSTEM_SEARCH_PORTS: SearchPorts = {
  open: (directory) => openSearchIndex({ directory }),
  discard: (directory) => rmSync(directory, { recursive: true, force: true }),
  now: () => performance.now(),
};

/** One text of an archive as the index holds it. */
interface IndexedText { readonly key: string; readonly path: TextPath }
interface OpenIndex {
  readonly kind: "open";
  readonly index: SearchIndex;
  /** The digest this instance put each document under, by the document's key. */
  readonly digests: Map<string, string>;
  /** The documents of each archive this instance put into the index, by the archive's identity. */
  readonly archives: Map<string, readonly IndexedText[]>;
}
type IndexState = { readonly kind: "unopened" } | OpenIndex | { readonly kind: "failed"; readonly reason: string };

const UNOPENED: IndexState = { kind: "unopened" };
const NO_ARCHIVE: ReadonlySet<Archive> = new Set();

const PATH_SEPARATOR = "/";
const KEY_SEPARATOR = " ";
/** The path of a selected text as a document's key names it. */
export function pathName(path: TextPath): string {
  return path.join(PATH_SEPARATOR);
}
/** The key of the document of one selected text. A path holds no space, so the entry's id is all that follows the first one. */
function documentKey(entryId: string, path: TextPath): string {
  return `${pathName(path)}${KEY_SEPARATOR}${entryId}`;
}
/** The entry and the path that a document's key names; null for a string that is no such key. */
export function documentOf(key: string): { readonly entryId: string; readonly path: string } | null {
  const at = key.indexOf(KEY_SEPARATOR);
  return at < 0 ? null : { entryId: key.slice(at + KEY_SEPARATOR.length), path: key.slice(0, at) };
}
/** Where a document of the branch stands: the archive and the path of its text. */
export interface DocumentPlace { readonly archive: Archive; readonly path: TextPath }
/** The documents that the index holds of a branch's archives, by key; `unindexed`: the archives it does not hold. */
export interface BranchDocuments { readonly places: ReadonlyMap<string, DocumentPlace>; readonly unindexed: number }

/**
 * The text index of one session's archives, and what this extension instance knows the index to hold.
 *
 * The engine tells the digest of one document a call, and `find` may not ask it once per archive. So only what this
 * instance itself put into the index counts as held: after a session is opened again, its archives are put again in
 * slices, which costs their serialisation and hash and, where the index has them, no writing. Until then `find`
 * reads them as it does without an index.
 *
 * A failure of the index is kept here and never thrown to a boundary or to a literal `find`. The first failure
 * replaces the index by an empty one, which is filled again; a second one leaves the session without an index.
 */
export class ArchiveSearch implements FindIndex {
  private readonly ports: SearchPorts;
  private directory: string | null = null;
  private state: IndexState = UNOPENED;
  /** Why the index was replaced by an empty one; null while it was not. */
  private replacedAfter: string | null = null;
  /** The archives whose original cannot be indexed: they stay with the scan. */
  private readonly unindexable = new Set<string>();
  private readonly identities = new WeakMap<ArchiveRecord, string>();

  constructor(ports: SearchPorts) {
    this.ports = ports;
  }

  /** The search of the session whose index lives in `directory` (null: in memory). Another directory is another session. */
  at(directory: string | null): this {
    if (directory !== this.directory) {
      this.close();
      this.directory = directory;
    }
    return this;
  }

  /** Forgets the session: its index is closed, and nothing is known of it any more. */
  close(): void {
    this.closeIndex();
    this.state = UNOPENED;
    this.replacedAfter = null;
    this.unindexable.clear();
  }

  withoutLiteral(archives: readonly Archive[], query: string): ReadonlySet<Archive> {
    if (this.state.kind !== "open") return NO_ARCHIVE;
    const open = this.state;
    const scope = new Set<string>();
    const indexed: { archive: Archive; documents: readonly IndexedText[] }[] = [];
    for (const archive of archives) {
      const documents = this.documentsOf(open, archive.record);
      if (documents === null) continue;
      indexed.push({ archive, documents });
      for (const { key } of documents) scope.add(key);
    }
    if (indexed.length === 0) return NO_ARCHIVE;
    try {
      const candidates = open.index.literalCandidates(query, { kind: "keys", keys: scope });
      if (candidates.kind === "unnarrowed") return NO_ARCHIVE;
      return new Set(indexed.filter(({ documents }) => !documents.some(({ key }) => candidates.keys.has(key))).map(({ archive }) => archive));
    } catch (error) {
      this.fail(error);
      return NO_ARCHIVE;
    }
  }

  ranked(archives: readonly Archive[], query: string, offset: number, limit: number): RankedPage {
    const open = this.opened();
    if (open === null) throw new Error(this.unavailable());
    const { places, unindexed } = this.placed(open, archives);
    let page: WordPage;
    try {
      page = open.index.words(query, { kind: "keys", keys: new Set(places.keys()) }, { limit, offset });
    } catch (error) {
      if (error instanceof SearchRefusal) throw new Error(`Context archive ${error.message}`);
      this.fail(error);
      throw new Error(this.unavailable());
    }
    const chunks = page.hits.map(({ key, start, length, score }) => {
      const place = places.get(key);
      if (place === undefined) throw new Error("The context archive search index answered outside the branch");
      return { archive: place.archive, path: place.path, start, length, score };
    });
    return { chunks, total: page.total, unindexed };
  }

  /**
   * What a boundary does for the index: the batch it has just planned is indexed whole, and then the archives of the
   * branch that the index does not hold, in branch order, for what is left of the slice's time. Nothing is thrown.
   */
  fill(batch: readonly PlannedOriginal[], archives: readonly Archive[]): void {
    if (this.state.kind === "failed") return;
    try {
      const pending = archives.filter(({ record }) => !this.settled(record));
      if (batch.length === 0 && pending.length === 0) return;
      const open = this.opened();
      if (open === null) return;
      const started = this.ports.now();
      for (const { record, source, payload } of batch) this.index(open, record, source, payload);
      for (const { record, source } of pending) {
        if (this.ports.now() - started >= FILL_SLICE_MILLISECONDS) break;
        this.index(open, record, source, null);
      }
    } catch (error) {
      this.fail(error);
    }
  }

  /** One line for the status text. */
  statusLine(): string {
    const replaced = this.replacedAfter === null ? "" : `; replaced once by an empty one after a failure (${this.replacedAfter})`;
    if (this.state.kind === "failed") return `Search index: failed (${this.state.reason})${replaced}. find reads every archive; mode words is refused.`;
    if (this.state.kind === "unopened") return `Search index: not open${replaced}. find reads every archive until a boundary has indexed them.`;
    const place = this.directory === null ? "in memory" : this.directory;
    return `Search index: ${this.state.archives.size} archives indexed by this session (${place})${replaced}.`;
  }

  /** The engine's index of the session, opened if it was not, for what works on it beside the text search. Throws where the index has failed. */
  engine(): SearchIndex {
    return this.usable().index;
  }

  /** The documents of a branch's archives that the index holds, for a search under a scope of them. Throws where the index has failed. */
  branch(archives: readonly Archive[]): BranchDocuments {
    return this.placed(this.usable(), archives);
  }

  private usable(): OpenIndex {
    const open = this.opened();
    if (open === null) throw new Error(this.indexFailure());
    return open;
  }

  private placed(open: OpenIndex, archives: readonly Archive[]): BranchDocuments {
    const places = new Map<string, DocumentPlace>();
    let unindexed = 0;
    for (const archive of archives) {
      const documents = this.documentsOf(open, archive.record);
      if (documents === null) unindexed++;
      else for (const { key, path } of documents) places.set(key, { archive, path });
    }
    return { places, unindexed };
  }

  private indexFailure(): string {
    return `the search index failed (${this.state.kind === "failed" ? this.state.reason : this.replacedAfter})`;
  }

  private unavailable(): string {
    return `Context archive word search is unavailable: ${this.indexFailure()}. Use a literal find.`;
  }

  /** The documents of an archive, where every one of them is held under the archive's digest; null otherwise. */
  private documentsOf(open: OpenIndex, record: ArchiveRecord): readonly IndexedText[] | null {
    const documents = open.archives.get(this.identityOf(record));
    if (documents === undefined) return null;
    return documents.every(({ key }) => open.digests.get(key) === record.sha256) ? documents : null;
  }

  /** Whether nothing is left to do for an archive: the index holds it, or its original cannot be indexed. */
  private settled(record: ArchiveRecord): boolean {
    if (this.unindexable.has(this.identityOf(record))) return true;
    return this.state.kind === "open" && this.documentsOf(this.state, record) !== null;
  }

  /** An archive by its values, since a manifest that a boundary planned comes back from the session as another object. */
  private identityOf(record: ArchiveRecord): string {
    let identity = this.identities.get(record);
    if (identity === undefined) {
      const selection = record.selection.kind === "result" ? "result" : record.selection.fields.map(({ block, field }) => `${block}:${field}`).join(",");
      identity = `${record.sha256} ${selection} ${record.entryId}`;
      this.identities.set(record, identity);
    }
    return identity;
  }

  private index(open: OpenIndex, record: ArchiveRecord, source: PlannedOriginal["source"], payload: string | null): void {
    const identity = this.identityOf(record);
    const texts = archivedTexts(record, source, payload);
    if (texts === null) {
      this.unindexable.add(identity);
      return;
    }
    const documents = texts.map(({ path }) => ({ key: documentKey(record.entryId, path), path }));
    try {
      open.index.transaction(() => {
        for (const [at, { text }] of texts.entries()) open.index.put({ key: documents[at].key, digest: record.sha256, text });
      });
    } catch (error) {
      // An entry id that SQLite cannot store as it is names no document: such an archive stays with the scan.
      if (!(error instanceof SearchRefusal && error.reason.kind === "name-not-storable")) throw error;
      this.unindexable.add(identity);
      return;
    }
    for (const { key } of documents) open.digests.set(key, record.sha256);
    open.archives.set(identity, documents);
  }

  private opened(): OpenIndex | null {
    if (this.state.kind === "unopened") this.open();
    // A first opening that failed has replaced the index by an empty one: that one is opened, once.
    if (this.state.kind === "unopened") this.open();
    return this.state.kind === "open" ? this.state : null;
  }

  private open(): void {
    try {
      this.state = { kind: "open", index: this.ports.open(this.directory), digests: new Map(), archives: new Map() };
    } catch (error) {
      this.fail(error);
    }
  }

  /**
   * Records a failure of the index. The first one removes the index, which is derived data, so that an empty one is
   * opened in its place; any later one leaves this session without an index. A directory that the engine refused,
   * and an index that a process of other versions has taken over, are not this instance's to remove.
   */
  private fail(error: unknown): void {
    const reason = String(error);
    this.closeIndex();
    const removable = !(error instanceof IndexDirectoryNotPrivate || error instanceof IndexDirectoryNotNameable || error instanceof IndexVersionChanged);
    if (this.replacedAfter !== null || !removable) {
      this.state = { kind: "failed", reason };
      return;
    }
    try {
      if (this.directory !== null) this.ports.discard(this.directory);
      this.replacedAfter = reason;
      this.state = UNOPENED;
    } catch (discardFailure) {
      this.state = { kind: "failed", reason: `${reason}; and its directory could not be removed: ${String(discardFailure)}` };
    }
  }

  private closeIndex(): void {
    if (this.state.kind !== "open") return;
    try {
      this.state.index.close();
    } catch {
      // The index is given up either way; what failed before, if anything, is the reason that is kept.
    }
  }
}
