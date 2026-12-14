import { chmodSync, closeSync, mkdirSync, openSync, readSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { DatabaseSync, type SQLInputValue, type SQLOutputValue } from 'node:sqlite';
import { enableWal } from '@ponygirls/pi-search';
import type { FileStatus } from './discovery.ts';
import { PART_KINDS, type PartKind } from './parts.ts';
import { activityWanted, isSetting, type Origin, type Setting } from './setting.ts';

export const CATALOGUE_FILE_NAME = 'catalogue.sqlite';
/** The form of the catalogue's tables. A catalogue of another form is refused, not converted. */
export const CATALOGUE_FORMAT = 1;
const ROOT_MODE = 0o700;
const ACCESS_OF_OTHERS = 0o077;
const ALREADY_EXISTS = 'EEXIST';
/** How long a statement waits for another connection's write transaction, as the engine's indices do. */
const BUSY_TIMEOUT_MILLISECONDS = 5_000;

const SCHEMA = `
  CREATE TABLE version(format INTEGER NOT NULL) STRICT;
  CREATE TABLE file(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    path TEXT NOT NULL,
    retired INTEGER NOT NULL,
    device TEXT NOT NULL,
    inode TEXT NOT NULL,
    origin TEXT NOT NULL,
    session TEXT NOT NULL,
    cwd TEXT,
    started TEXT,
    name TEXT,
    project TEXT,
    governing TEXT,
    read_offset INTEGER NOT NULL,
    activity_offset INTEGER,
    size INTEGER NOT NULL,
    seen_size INTEGER,
    seen_modified TEXT,
    seen_changed TEXT,
    head_digest TEXT NOT NULL,
    tail_digest TEXT NOT NULL,
    skipped_lines INTEGER NOT NULL,
    unreadable_parts INTEGER NOT NULL,
    last_entry TEXT
  ) STRICT;
  CREATE UNIQUE INDEX file_live_path ON file(path) WHERE retired = 0;
  CREATE INDEX file_session ON file(session);
  CREATE INDEX file_governing ON file(governing);
  CREATE INDEX file_project ON file(project);
  CREATE TABLE text_seen(
    file INTEGER NOT NULL REFERENCES file(id),
    kind TEXT NOT NULL,
    parts INTEGER NOT NULL,
    bytes INTEGER NOT NULL,
    PRIMARY KEY(file, kind)
  ) STRICT, WITHOUT ROWID;
  CREATE TABLE lease(
    only INTEGER PRIMARY KEY CHECK(only = 1),
    holder TEXT NOT NULL,
    pid INTEGER NOT NULL,
    acquired INTEGER NOT NULL,
    renewed INTEGER NOT NULL,
    doing TEXT NOT NULL
  ) STRICT;
  CREATE TABLE state(
    only INTEGER PRIMARY KEY CHECK(only = 1),
    setting TEXT,
    texts TEXT,
    failure TEXT,
    failure_at INTEGER
  ) STRICT;
  INSERT INTO state(only) VALUES (1);
`;

/** How far the embedding of the conversation is. The table is no part of the catalogue's form: a worker that
 *  embeds adds it to a catalogue that lacks it, and a version that does not know it does not look at it.
 *  `holder`: the worker that found the embedding complete. Whoever takes the lease after it, of whatever version,
 *  may put text that has no vector, and a version that does not embed says nothing of it: so the taking itself,
 *  which every version does by the same statement, ends "complete" unless the taker is that worker.
 *  `changes` counts the writes of `complete`, whichever way: two readings that both say "complete" with the same
 *  count have no such write between them, so no text was put between them either. */
const EMBEDDING_TABLE = 'embedding';
const EMBEDDING_SCHEMA = `
  CREATE TABLE IF NOT EXISTS ${EMBEDDING_TABLE}(
    only INTEGER PRIMARY KEY CHECK(only = 1),
    complete INTEGER NOT NULL,
    changes INTEGER NOT NULL DEFAULT 0,
    holder TEXT,
    unembedded INTEGER,
    counted_at INTEGER,
    failure TEXT,
    failure_at INTEGER
  ) STRICT;
  INSERT OR IGNORE INTO ${EMBEDDING_TABLE}(only, complete) VALUES (1, 0);
  CREATE TRIGGER IF NOT EXISTS embedding_of_another_holder AFTER INSERT ON lease
    WHEN NEW.holder IS NOT (SELECT holder FROM ${EMBEDDING_TABLE})
    BEGIN UPDATE ${EMBEDDING_TABLE} SET complete = 0, changes = changes + 1; END;
`;

/** The root of an index is not the user's own, or its group or others can read, write or enter it. */
export class RootNotPrivate extends Error {
  constructor(root: string) {
    super(`the session index's directory is not private: ${root}`);
    this.name = 'RootNotPrivate';
  }
}

/** The catalogue was written in another form than this code reads. */
export class CatalogueFormatChanged extends Error {
  constructor(found: number) {
    super(`the session index's catalogue has format ${found}, and this code reads format ${CATALOGUE_FORMAT}: remove the index's directory to have it built again`);
    this.name = 'CatalogueFormatChanged';
  }
}

/** A worker wrote as a holder of the lease that it no longer is. */
export class LeaseLost extends Error {
  constructor() {
    super('the lease of the session index is held by another worker');
    this.name = 'LeaseLost';
  }
}

/** A session file as the catalogue holds it. */
export interface SessionFile {
  /** The file's id: the first member of its documents' keys, and their group. A file that changed other than
   *  by an append gets a new one. */
  readonly id: number;
  readonly path: string;
  readonly device: string;
  readonly inode: string;
  readonly origin: Origin;
  /** The session's id, working directory and start as the file's header gives them. */
  readonly session: string;
  readonly cwd: string | null;
  readonly started: string | null;
  readonly name: string | null;
  /** Null where the working directory gives none, or Git could not say (the last failure then tells). */
  readonly project: string | null;
  /** For a subagent's session: the id of the session that governed it. */
  readonly governing: string | null;
  /** How far the file was read: the byte after the last line whose conversation parts are indexed and whose
   *  text is counted. */
  readonly offset: number;
  /** How far its activity parts are indexed; null where the index holds none of this file. */
  readonly activityOffset: number | null;
  /** The file's size at the worker's last listing. */
  readonly size: number;
  /** The file's status when the worker last read it to its end; null before that. */
  readonly seen: Pick<FileStatus, 'size' | 'modified' | 'changed'> | null;
  readonly headDigest: string;
  readonly tailDigest: string;
  /** Lines that are no JSON object or longer than the reader holds. */
  readonly skippedLines: number;
  readonly unreadableParts: number;
  /** The timestamp of the last entry read that has one. */
  readonly lastEntry: string | null;
}

export interface NewFile {
  readonly path: string;
  readonly device: string;
  readonly inode: string;
  readonly origin: Origin;
  readonly session: string;
  readonly cwd: string | null;
  readonly started: string | null;
  readonly project: string | null;
  readonly governing: string | null;
  readonly offset: number;
  readonly size: number;
  readonly headDigest: string;
  readonly tailDigest: string;
  readonly skippedLines: number;
}

export type TextCounts = Readonly<Record<PartKind, { readonly parts: number; readonly bytes: number }>>;

/** What reading on to `offset` adds to a file's row. */
export interface Advance {
  readonly offset: number;
  /** Whether the activity parts up to `offset` were put as well. */
  readonly activity: boolean;
  readonly headDigest: string;
  readonly tailDigest: string;
  readonly skippedLines: number;
  readonly unreadableParts: number;
  readonly seen: TextCounts;
  /** Undefined: no entry read set the name. */
  readonly name: string | null | undefined;
  readonly lastEntry: string | undefined;
}

export interface Lease {
  readonly holder: string;
  readonly pid: number;
  readonly acquired: number;
  readonly renewed: number;
  /** What the holder was doing when it last renewed. */
  readonly doing: string;
}

export interface Failure { readonly at: number; readonly text: string }

/** How far the embedding of the conversation is, as the holder of the lease recorded it. */
export interface EmbeddingState {
  /** Every passage of the conversation index that can be embedded has a vector of the adopted model. It is
   *  false from before text of the conversation is put or removed, and from when another worker takes the lease,
   *  until a step of the worker has found nothing left to embed; and in a catalogue in which no worker has embedded. */
  readonly complete: boolean;
  /** How often `complete` was written, whichever way: a reader that finds "complete" twice with the same count
   *  knows that nothing was put or removed between its two readings. */
  readonly changes: number;
  /** How many passages of the whole conversation index had no vector when the worker last counted, and when
   *  that was; null where it has not counted. Where `complete`, these are passages that cannot be embedded. */
  readonly unembedded: number | null;
  readonly countedAt: number | null;
  /** What the embedding failed at last; null where its last request succeeded. */
  readonly failure: Failure | null;
}
const NOTHING_EMBEDDED: EmbeddingState = { complete: false, changes: 0, unembedded: null, countedAt: null, failure: null };

/** What the index does not hold yet of what it should. */
export interface Progress {
  /** The setting the worker last worked under; null before the first pass. */
  readonly setting: Setting | null;
  /** Files with bytes after what was read, and those bytes: also a last line without its line feed. */
  readonly unread: { readonly files: number; readonly bytes: number };
  /** Files whose activity the setting asks for and the index does not hold as far as their conversation, with
   *  the bytes between. */
  readonly activityMissing: { readonly files: number; readonly bytes: number };
  /** Files whose activity the index may hold and the setting leaves out. */
  readonly activityToRemove: number;
  /** Files that are gone or changed, whose documents are not removed yet. */
  readonly retired: number;
}

type Row = Record<string, SQLOutputValue>;
const number = (row: Row, column: string): number => {
  const value = row[column];
  if (typeof value !== 'number' || !Number.isSafeInteger(value)) throw new TypeError(`column ${column} is not an integer`);
  return value;
};
const text = (row: Row, column: string): string => {
  const value = row[column];
  if (typeof value !== 'string') throw new TypeError(`column ${column} is not a text`);
  return value;
};
const optionalText = (row: Row, column: string): string | null => row[column] === null ? null : text(row, column);
const optionalNumber = (row: Row, column: string): number | null => row[column] === null ? null : number(row, column);

function sessionFile(row: Row): SessionFile {
  const origin = text(row, 'origin');
  if (origin !== 'main' && origin !== 'subagent') throw new TypeError(`the origin ${origin} is none`);
  const seenSize = optionalNumber(row, 'seen_size');
  return {
    id: number(row, 'id'), path: text(row, 'path'), device: text(row, 'device'), inode: text(row, 'inode'), origin,
    session: text(row, 'session'), cwd: optionalText(row, 'cwd'), started: optionalText(row, 'started'), name: optionalText(row, 'name'),
    project: optionalText(row, 'project'), governing: optionalText(row, 'governing'),
    offset: number(row, 'read_offset'), activityOffset: optionalNumber(row, 'activity_offset'), size: number(row, 'size'),
    seen: seenSize === null ? null : { size: seenSize, modified: text(row, 'seen_modified'), changed: text(row, 'seen_changed') },
    headDigest: text(row, 'head_digest'), tailDigest: text(row, 'tail_digest'),
    skippedLines: number(row, 'skipped_lines'), unreadableParts: number(row, 'unreadable_parts'), lastEntry: optionalText(row, 'last_entry'),
  };
}

export function noText(): Record<PartKind, { parts: number; bytes: number }> {
  const counts = {} as Record<PartKind, { parts: number; bytes: number }>;
  for (const kind of PART_KINDS) counts[kind] = { parts: 0, bytes: 0 };
  return counts;
}

const LIVE = 'retired = 0';

/** The catalogue of an index: which file is which session of which project, how far each was read, the worker's
 *  lease and what the worker last did. One connection; several processes may each open one. */
export class Catalogue {
  readonly #database: DatabaseSync;
  #depth = 0;

  constructor(database: DatabaseSync) { this.#database = database; }

  close(): void { this.#database.close(); }

  #all(sql: string, ...values: SQLInputValue[]): Row[] { return this.#database.prepare(sql).all(...values); }
  #one(sql: string, ...values: SQLInputValue[]): Row | undefined { return this.#database.prepare(sql).get(...values); }
  #run(sql: string, ...values: SQLInputValue[]): number { return Number(this.#database.prepare(sql).run(...values).changes); }

  /** Runs `body` in one write transaction, or in the one that is open. */
  #write<T>(body: () => T): T {
    if (this.#depth > 0) return body();
    this.#database.exec('BEGIN IMMEDIATE');
    this.#depth += 1;
    try {
      const result = body();
      this.#database.exec('COMMIT');
      return result;
    } catch (error) {
      this.#database.exec('ROLLBACK');
      throw error;
    } finally {
      this.#depth -= 1;
    }
  }

  /** Runs `body` in one read transaction: what it reads is the catalogue of one moment, whatever a worker
   *  commits meanwhile. */
  reading<T>(body: () => T): T {
    this.#database.exec('BEGIN');
    try {
      return body();
    } finally {
      this.#database.exec('COMMIT');
    }
  }

  // ------------------------------------------------------------------------------------------------- the lease

  lease(): Lease | null {
    const row = this.#one('SELECT holder, pid, acquired, renewed, doing FROM lease');
    return row === undefined ? null : { holder: text(row, 'holder'), pid: number(row, 'pid'), acquired: number(row, 'acquired'), renewed: number(row, 'renewed'), doing: text(row, 'doing') };
  }

  /** Takes the lease where nobody holds it, or its holder has not renewed it for `expiry` milliseconds. */
  acquireLease(holder: string, pid: number, now: number, expiry: number, doing: string): boolean {
    return this.#write(() => {
      const held = this.lease();
      if (held !== null && held.holder !== holder && now - held.renewed < expiry) return false;
      this.#run('INSERT OR REPLACE INTO lease(only, holder, pid, acquired, renewed, doing) VALUES (1, ?, ?, ?, ?, ?)', holder, pid, now, now, doing);
      return true;
    });
  }

  /** Whether `holder` still held the lease, which is then renewed. */
  renewLease(holder: string, now: number, doing: string): boolean {
    return this.#run('UPDATE lease SET renewed = ?, doing = ? WHERE holder = ?', now, doing, holder) === 1;
  }

  releaseLease(holder: string): void {
    this.#run('DELETE FROM lease WHERE holder = ?', holder);
  }

  /** Runs `body` in one write transaction as the holder of the lease, or throws `LeaseLost` and writes nothing:
   *  everything a worker writes into the catalogue goes through here. */
  holding<T>(holder: string, body: () => T): T {
    return this.#write(() => {
      const held = this.lease();
      if (held === null || held.holder !== holder) throw new LeaseLost();
      return body();
    });
  }

  // ----------------------------------------------------------------------------------------- what a worker writes

  register(file: NewFile): SessionFile {
    const inserted = this.#database.prepare(`
      INSERT INTO file(path, retired, device, inode, origin, session, cwd, started, project, governing, read_offset, size, head_digest, tail_digest, skipped_lines, unreadable_parts)
      VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)`).run(
      file.path, file.device, file.inode, file.origin, file.session, file.cwd, file.started, file.project, file.governing, file.offset, file.size, file.headDigest, file.tailDigest, file.skippedLines);
    if (file.origin === 'main') this.#placeSubagentsOf(file.session);
    const registered = this.file(Number(inserted.lastInsertRowid));
    if (registered === null) throw new Error('a registered file is not in the catalogue');
    return registered;
  }

  /** The project of the live main session files of this id, where one has a project. Several files can carry one
   *  id (`pi --session-id` in two directories): then it is that of the file whose path sorts first by its bytes,
   *  which does not depend on the order in which the files were found. */
  projectOfSession(session: string): string | null {
    const row = this.#one(`SELECT project FROM file WHERE session = ? AND origin = 'main' AND ${LIVE} AND project IS NOT NULL ORDER BY path LIMIT 1`, session);
    return row === undefined ? null : text(row, 'project');
  }

  /** A subagent's session has the project of the session that governed it, whichever of the two was found
   *  first: whenever the main files of an id change, its subagents' sessions are placed again. Where no main
   *  file with a project is left, they stay where they are. */
  #placeSubagentsOf(session: string): void {
    const project = this.projectOfSession(session);
    if (project !== null) this.#run(`UPDATE file SET project = ? WHERE governing = ? AND origin = 'subagent' AND ${LIVE}`, project, session);
  }

  #placeSubagentsOfFile(id: number): void {
    const row = this.#one(`SELECT session FROM file WHERE id = ? AND origin = 'main'`, id);
    if (row !== undefined) this.#placeSubagentsOf(text(row, 'session'));
  }

  setProject(id: number, project: string): void {
    this.#run('UPDATE file SET project = ? WHERE id = ?', project, id);
    this.#placeSubagentsOfFile(id);
  }

  /** The file is gone or changed: its documents are to be removed, and nothing is read back under its id. */
  retire(id: number): void {
    this.#run('UPDATE file SET retired = 1 WHERE id = ?', id);
    this.#placeSubagentsOfFile(id);
  }

  retireAll(): void { this.#run(`UPDATE file SET retired = 1 WHERE ${LIVE}`); }

  retired(): number[] { return this.#all('SELECT id FROM file WHERE retired = 1 ORDER BY id').map((row) => number(row, 'id')); }

  /** Drops the row of a retired file whose documents are removed. */
  forget(id: number): void {
    this.#run('DELETE FROM text_seen WHERE file = ?', id);
    this.#run('DELETE FROM file WHERE id = ? AND retired = 1', id);
  }

  setSize(id: number, size: number): void { this.#run('UPDATE file SET size = ? WHERE id = ?', size, id); }

  /** 0 before the first activity part of a file is put; null once the index holds none. */
  setActivityOffset(id: number, offset: number | null): void { this.#run('UPDATE file SET activity_offset = ? WHERE id = ?', offset, id); }

  advance(id: number, advance: Advance): void {
    this.#run(`UPDATE file SET read_offset = ?, head_digest = ?, tail_digest = ?, skipped_lines = skipped_lines + ?, unreadable_parts = unreadable_parts + ?, last_entry = coalesce(?, last_entry) WHERE id = ?`,
      advance.offset, advance.headDigest, advance.tailDigest, advance.skippedLines, advance.unreadableParts, advance.lastEntry === undefined ? null : advance.lastEntry, id);
    if (advance.activity) this.setActivityOffset(id, advance.offset);
    if (advance.name !== undefined) this.#run('UPDATE file SET name = ? WHERE id = ?', advance.name, id);
    for (const kind of PART_KINDS) {
      const counted = advance.seen[kind];
      if (counted.parts === 0) continue;
      this.#run('INSERT INTO text_seen(file, kind, parts, bytes) VALUES (?1, ?2, ?3, ?4) ON CONFLICT(file, kind) DO UPDATE SET parts = parts + ?3, bytes = bytes + ?4', id, kind, counted.parts, counted.bytes);
    }
  }

  /** The file was read to the end it had under this status. */
  settle(id: number, status: FileStatus): void {
    this.#run('UPDATE file SET seen_size = ?, seen_modified = ?, seen_changed = ? WHERE id = ?', status.size, status.modified, status.changed, id);
  }

  setSetting(setting: Setting): void { this.#run('UPDATE state SET setting = ?', setting); }

  /** The identity of what makes a part's text. A worker of another identity retires every file. */
  setTexts(identity: string): void { this.#run('UPDATE state SET texts = ?', identity); }

  setFailure(failure: Failure | null): void {
    this.#run('UPDATE state SET failure = ?, failure_at = ?', failure === null ? null : failure.text, failure === null ? null : failure.at);
  }

  #embedding(sql: string, ...values: SQLInputValue[]): void {
    this.#write(() => {
      this.#database.exec(EMBEDDING_SCHEMA);
      this.#run(sql, ...values);
    });
  }

  /** The embedding of the conversation is not complete: written before its text is put or removed. */
  setEmbeddingIncomplete(): void { this.#embedding(`UPDATE ${EMBEDDING_TABLE} SET complete = 0, changes = changes + 1`); }

  /** How many passages of the conversation had no vector at `at`, and whether `holder`, the worker that counted,
   *  found that this is all that can be embedded. */
  setEmbeddingCount(unembedded: number, at: number, complete: boolean, holder: string): void {
    this.#embedding(`UPDATE ${EMBEDDING_TABLE} SET unembedded = ?, counted_at = ?, complete = ?, changes = changes + 1, holder = ?`, unembedded, at, complete ? 1 : 0, holder);
  }

  /** What the embedding of the conversation failed at last; null: its last request succeeded. */
  setEmbeddingFailure(failure: Failure | null): void {
    this.#embedding(`UPDATE ${EMBEDDING_TABLE} SET failure = ?, failure_at = ?`, failure === null ? null : failure.text, failure === null ? null : failure.at);
  }

  // ------------------------------------------------------------------------------------------- what anyone reads

  /** A live file by its id; null for a file that is gone, changed, or was never there. */
  file(id: number): SessionFile | null {
    const row = this.#one(`SELECT * FROM file WHERE id = ? AND ${LIVE}`, id);
    return row === undefined ? null : sessionFile(row);
  }

  fileAt(path: string): SessionFile | null {
    const row = this.#one(`SELECT * FROM file WHERE path = ? AND ${LIVE}`, path);
    return row === undefined ? null : sessionFile(row);
  }

  /** Every live file, in the order of their ids. */
  files(): SessionFile[] { return this.#all(`SELECT * FROM file WHERE ${LIVE} ORDER BY id`).map(sessionFile); }

  /** The live files of one project: their ids are the groups of that project's documents. */
  filesOfProject(project: string): SessionFile[] { return this.#all(`SELECT * FROM file WHERE project = ? AND ${LIVE} ORDER BY id`, project).map(sessionFile); }

  setting(): Setting | null {
    const value = this.#one('SELECT setting FROM state')?.setting;
    return isSetting(value) ? value : null;
  }

  texts(): string | null {
    const row = this.#one('SELECT texts FROM state');
    return row === undefined ? null : optionalText(row, 'texts');
  }

  failure(): Failure | null {
    const row = this.#one('SELECT failure, failure_at FROM state');
    return row === undefined || row.failure === null ? null : { at: number(row, 'failure_at'), text: text(row, 'failure') };
  }

  /** How far the embedding of the conversation is, as a worker recorded it under its lease. */
  embedding(): EmbeddingState {
    if (this.#one(`SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = ?`, EMBEDDING_TABLE) === undefined) return NOTHING_EMBEDDED;
    const row = this.#one(`SELECT complete, changes, unembedded, counted_at, failure, failure_at FROM ${EMBEDDING_TABLE}`);
    if (row === undefined) return NOTHING_EMBEDDED;
    return {
      complete: number(row, 'complete') === 1, changes: number(row, 'changes'), unembedded: optionalNumber(row, 'unembedded'), countedAt: optionalNumber(row, 'counted_at'),
      failure: row.failure === null ? null : { at: number(row, 'failure_at'), text: text(row, 'failure') },
    };
  }

  /** The text seen in the live files of one origin, by kind: of every kind, whatever the setting indexes. */
  textSeen(origin: Origin): TextCounts {
    const counts = noText();
    for (const row of this.#all(`SELECT s.kind AS kind, sum(s.parts) AS parts, sum(s.bytes) AS bytes FROM text_seen s JOIN file f ON f.id = s.file WHERE f.origin = ? AND f.${LIVE} GROUP BY s.kind`, origin)) {
      const kind = PART_KINDS.find((candidate) => candidate === row.kind);
      if (kind === undefined) throw new TypeError(`the kind ${String(row.kind)} is none`);
      counts[kind] = { parts: number(row, 'parts'), bytes: number(row, 'bytes') };
    }
    return counts;
  }

  /** How many live files have text in these counts: a file adds to them from its first part on, also while more
   *  of it waits to be read; a file without any text never does. */
  filesWithText(): number {
    const row = this.#one(`SELECT count(DISTINCT s.file) AS files FROM text_seen s JOIN file f ON f.id = s.file WHERE f.${LIVE}`);
    if (row === undefined) throw new Error('the catalogue gave no count');
    return number(row, 'files');
  }

  textSeenOf(id: number): TextCounts {
    const counts = noText();
    for (const row of this.#all('SELECT kind, parts, bytes FROM text_seen WHERE file = ?', id)) {
      const kind = PART_KINDS.find((candidate) => candidate === row.kind);
      if (kind === undefined) throw new TypeError(`the kind ${String(row.kind)} is none`);
      counts[kind] = { parts: number(row, 'parts'), bytes: number(row, 'bytes') };
    }
    return counts;
  }

  /** How far the index is from what `setting` asks for, as the rows say now. */
  progress(setting: Setting): Progress {
    const wanted = (origin: Origin): number => activityWanted(setting, origin) ? 1 : 0;
    const row = this.#one(`
      SELECT
        coalesce(sum(size > read_offset), 0) AS unread_files,
        coalesce(sum(max(size - read_offset, 0)), 0) AS unread_bytes,
        coalesce(sum(wanted AND coalesce(activity_offset, 0) < read_offset), 0) AS missing_files,
        coalesce(sum(CASE WHEN wanted THEN read_offset - coalesce(activity_offset, 0) ELSE 0 END), 0) AS missing_bytes,
        coalesce(sum(NOT wanted AND activity_offset IS NOT NULL), 0) AS to_remove
      FROM (SELECT *, CASE origin WHEN 'main' THEN ?1 ELSE ?2 END AS wanted FROM file WHERE ${LIVE})`, wanted('main'), wanted('subagent'));
    const retired = this.#one('SELECT count(*) AS retired FROM file WHERE retired = 1');
    if (row === undefined || retired === undefined) throw new Error('the catalogue gave no counts');
    return {
      setting: this.setting(),
      unread: { files: number(row, 'unread_files'), bytes: number(row, 'unread_bytes') },
      activityMissing: { files: number(row, 'missing_files'), bytes: number(row, 'missing_bytes') },
      activityToRemove: number(row, 'to_remove'),
      retired: number(retired, 'retired'),
    };
  }
}

/** Creates the root where there is none (its parent must exist), with mode 0700 whatever the umask, and refuses
 *  one that is not the user's own or that others can enter. */
export function privateRoot(root: string): void {
  try {
    mkdirSync(root, { mode: ROOT_MODE });
    chmodSync(root, ROOT_MODE);
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== ALREADY_EXISTS) throw error;
  }
  const status = statSync(root);
  if (!status.isDirectory() || status.uid !== process.getuid?.() || (status.mode & ACCESS_OF_OTHERS) !== 0) throw new RootNotPrivate(root);
}

/** Opens the catalogue of the index under `root`, and makes it where there is none. */
export function openCatalogue(root: string): Catalogue {
  privateRoot(root);
  const database = new DatabaseSync(join(root, CATALOGUE_FILE_NAME), { timeout: BUSY_TIMEOUT_MILLISECONDS });
  try {
    enableWal(database);
    database.exec('PRAGMA synchronous = NORMAL;');
    const made = (): boolean => database.prepare(`SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = 'version'`).get() !== undefined;
    if (!made()) {
      database.exec('BEGIN IMMEDIATE');
      try {
        // Another process may have made it while this one waited for the lock.
        if (!made()) {
          database.exec(SCHEMA);
          database.prepare('INSERT INTO version(format) VALUES (?)').run(CATALOGUE_FORMAT);
        }
        database.exec('COMMIT');
      } catch (error) {
        database.exec('ROLLBACK');
        throw error;
      }
    }
    const format = database.prepare('SELECT format FROM version').get()?.format;
    if (format !== CATALOGUE_FORMAT) throw new CatalogueFormatChanged(Number(format));
    return new Catalogue(database);
  } catch (error) {
    database.close();
    throw error;
  }
}

/** The first bytes of a database file of the engine: its header, and the header of the page that holds the schema. */
const DATABASE_MAGIC = 'SQLite format 3\u0000';
const SCHEMA_PAGE_HEADER = 100;
const SCHEMA_CELLS_AT = SCHEMA_PAGE_HEADER + 3;
const SCHEMA_HEAD_BYTES = SCHEMA_CELLS_AT + 2;
/** A page of a table that holds rows and no further pages. */
const LEAF_TABLE_PAGE = 0x0d;
const WRITE_AHEAD_LOG_SUFFIX = '-wal';

/** Whether the file at `path` holds no table and nothing waits beside it in a write-ahead log: a file that was
 *  made and not written (a worker that was interrupted before its first transaction), or an empty one. Read from
 *  the file's own bytes: asking the engine would put the write-ahead log's two files beside such a file. */
function holdsNoTable(path: string): boolean {
  const log = statSync(`${path}${WRITE_AHEAD_LOG_SUFFIX}`, { throwIfNoEntry: false });
  if (log !== undefined && log.size > 0) return false;
  const head = Buffer.alloc(SCHEMA_HEAD_BYTES);
  const descriptor = openSync(path, 'r');
  let read: number;
  try { read = readSync(descriptor, head, 0, SCHEMA_HEAD_BYTES, 0); } finally { closeSync(descriptor); }
  if (read === 0) return true;
  if (read < SCHEMA_HEAD_BYTES || head.toString('latin1', 0, DATABASE_MAGIC.length) !== DATABASE_MAGIC) return false;
  return head[SCHEMA_PAGE_HEADER] === LEAF_TABLE_PAGE && head.readUInt16BE(SCHEMA_CELLS_AT) === 0;
}

/** Opens the catalogue of the index under `root` for reading where there is one, and makes nothing: null where
 *  the root, the file or its tables are not there (yet). The engine keeps a read-only connection from writing;
 *  beside a catalogue whose last connection has closed it puts the two files of the write-ahead log back. */
export function readCatalogue(root: string): Catalogue | null {
  const path = join(root, CATALOGUE_FILE_NAME);
  if (statSync(path, { throwIfNoEntry: false }) === undefined || holdsNoTable(path)) return null;
  const database = new DatabaseSync(path, { readOnly: true, timeout: BUSY_TIMEOUT_MILLISECONDS });
  try {
    if (database.prepare(`SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = 'version'`).get() === undefined) {
      database.close();
      return null;
    }
    const format = database.prepare('SELECT format FROM version').get()?.format;
    if (format !== CATALOGUE_FORMAT) throw new CatalogueFormatChanged(Number(format));
    return new Catalogue(database);
  } catch (error) {
    if (database.isOpen) database.close();
    throw error;
  }
}
