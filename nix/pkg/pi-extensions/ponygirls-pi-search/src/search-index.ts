import { chmodSync, mkdirSync, realpathSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { DatabaseSync, type SQLOutputValue, type StatementSync } from 'node:sqlite';
import { enableWal } from './sqlite.ts';
import { chunksOf } from './chunks.ts';
import { IndexDirectoryNotNameable, IndexDirectoryNotPrivate, IndexVersionChanged, SearchRefusal } from './errors.ts';
import { literalForm, trigramExpression } from './literal.ts';
import {
  DELETE_VECTORS_OF_DOCUMENT, DELETE_VECTORS_OF_KEY, DELETE_VECTORS_OF_OTHER_DIGESTS, INSERT_HIGHEST_VECTOR_ID, INSERT_VECTOR, INSERT_VECTOR_VERSION,
  SELECT_HIGHEST_VECTOR_ID, SELECT_VECTORS_OF_DOCUMENT, SELECT_VECTOR_VERSION,
  VECTOR_FORM_VERSION, VECTOR_SCHEMA, VECTOR_TABLE_PREFIX,
} from './vectors/schema.ts';
import { anyWordExpression, indexBody, wordExpression } from './word-tokens.ts';

/** `group`: the name of the one group the document belongs to, within the bound of a key; absent: it belongs to none. */
export interface SearchDocument { readonly key: string; readonly digest: string; readonly text: string; readonly group?: string }
/** `groups`: the documents of the groups named. */
export type Scope =
  | { readonly kind: 'all' }
  | { readonly kind: 'keys'; readonly keys: ReadonlySet<string> }
  | { readonly kind: 'groups'; readonly groups: ReadonlySet<string> };
/** `unnarrowed`: the index can exclude no document for this literal. */
export type Candidates = { readonly kind: 'narrowed'; readonly keys: ReadonlySet<string> } | { readonly kind: 'unnarrowed' };
export interface Page { readonly limit: number; readonly offset: number }
export interface WordHit { readonly key: string; readonly start: number; readonly length: number; readonly score: number }
export interface WordPage { readonly hits: readonly WordHit[]; readonly total: number }
export interface IndexCounts { readonly documents: number; readonly chunks: number }
/** What one call of `removeGroup` did: how many documents it removed, and whether documents of the group are left. */
export interface GroupRemoval { readonly removed: number; readonly more: boolean }

export interface SearchIndex {
  /** Indexes `text` under `key`. Same key, digest and group as held: nothing happens. Same key and digest and
   *  another group: the group is changed and nothing else. Another digest: the document's entries are replaced.
   *  The text itself is not stored. */
  put(document: SearchDocument): void;
  digestOf(key: string): string | null;
  /** The digest that the index holds under each key: every document, read in one statement. */
  digests(): ReadonlyMap<string, string>;
  remove(key: string): boolean;
  /** Removes documents of `group` with their chunks and vectors, as `remove` does: whole documents, in the order
   *  they were put, until those removed had `REMOVE_GROUP_CHUNKS` chunks together or none is left. `more`: call
   *  again. */
  removeGroup(group: string): GroupRemoval;
  counts(): IndexCounts;
  /** Every indexed document in scope whose text contains `literal` is among the keys, or the answer is `unnarrowed`. */
  literalCandidates(literal: string, scope: Scope): Candidates;
  /** The chunks in scope that hold every run of word characters of `query`, best first. */
  words(query: string, scope: Scope, page: Page): WordPage;
  /** The keys of the documents in scope of which some chunk holds every run of word characters of `query`: the
   *  keys that the pages of `words` name, all pages together, without a ranking and read in one statement. The
   *  query is refused as `words` refuses it. */
  wordKeys(query: string, scope: Scope): ReadonlySet<string>;
  /** The chunks in scope that hold at least one of the words the query asks for, best first. */
  anyWords(query: string, scope: Scope, page: Page): WordPage;
  /** Runs `body` in one transaction: all of its calls take effect, or none. */
  transaction<T>(body: () => T): T;
  /** Runs `body` in one read transaction: its calls read one state of the index, and no writer waits for it. A
   *  call that writes is refused inside it (`WriteInsideRead`). The transaction ends when `body` returns, so `body`
   *  is synchronous: one that returns a promise is not accepted by the type, and is refused (`ReadBodyNotSynchronous`). */
  read<T>(body: () => Synchronous<T>): T;
  close(): void;
}

/** What an index must record to be read by this code. Its text half is emptied when the format, the word rule or
 *  the chunk rule is another; its vectors are removed when the chunk rule or the vectors' stored form is another. */
export interface IndexVersions { readonly format: number; readonly wordRule: number; readonly chunkRule: number; readonly vectorForm: number }
export const INDEX_VERSIONS: IndexVersions = { format: 1, wordRule: 1, chunkRule: 1, vectorForm: VECTOR_FORM_VERSION };

/** The longest key and the longest digest, in UTF-16 units. */
export const MAX_NAME_UNITS = 1024;
export const MIN_PAGE_LIMIT = 1;
export const MAX_PAGE_LIMIT = 100;
/** How many chunks the documents that one `removeGroup` removes have together, at least: it bounds how long the
 *  call holds the write lock. A document without a chunk counts as one. */
export const REMOVE_GROUP_CHUNKS = 32;

const DIRECTORY_MODE = 0o700;
const ACCESS_OF_OTHERS = 0o077;
const ALREADY_EXISTS = 'EEXIST';
const BYTES = 'buffer';
const UTF8 = 'utf8';
/** The database of an index inside the index's directory. */
export const DATABASE_FILE_NAME = 'index.sqlite';
const IN_MEMORY = ':memory:';
/** How long a statement waits for another connection's write transaction before it fails. */
const BUSY_TIMEOUT_MILLISECONDS = 5_000;
const NULL_CHARACTER = '\u0000';

// Row ids are never used again (AUTOINCREMENT): an entry of a contentless FTS5 table is deleted by its row id alone.
const SCHEMA = `
  CREATE TABLE version(format INTEGER NOT NULL, word_rule INTEGER NOT NULL, chunk_rule INTEGER NOT NULL) STRICT;
  CREATE TABLE document(id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT NOT NULL UNIQUE, digest TEXT NOT NULL) STRICT;
  CREATE TABLE chunk(id INTEGER PRIMARY KEY AUTOINCREMENT, document INTEGER NOT NULL REFERENCES document(id), start INTEGER NOT NULL, length INTEGER NOT NULL) STRICT;
  CREATE INDEX chunk_document ON chunk(document);
  CREATE INDEX chunk_start ON chunk(document, start);
  CREATE VIRTUAL TABLE lit USING fts5(body, tokenize='trigram case_sensitive 1', detail='none', content='', contentless_delete=1);
  CREATE VIRTUAL TABLE words USING fts5(body, tokenize='ascii', content='', contentless_delete=1);
`;
// A document names its group by a row of `document_group`. The column is added to the table as the landed engine
// made it, here as in an index that engine wrote, so that both have one form; the statements of that engine name
// their columns and go on working beside it. No row of the index of the groups stands for a document without one.
const GROUP_SCHEMA = `
  CREATE TABLE document_group(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE) STRICT;
  ALTER TABLE document ADD COLUMN document_group INTEGER REFERENCES document_group(id);
  CREATE INDEX document_of_group ON document(document_group) WHERE document_group IS NOT NULL;
`;
const GROUP_TABLE = 'document_group';
export const IN_SCOPE = 'AND d.key IN (SELECT value FROM json_each(?))';
// The unary plus keeps SQLite on the plan of the search without a scope: the matches first, each then asked for its
// group. The names that are no group's name no document.
const IN_GROUPS = 'AND +d.document_group IN (SELECT g.id FROM document_group g WHERE g.name IN (SELECT value FROM json_each(?)))';
const LITERAL_MATCHES = 'SELECT d.key AS key FROM lit CROSS JOIN document d ON d.id = lit.rowid WHERE lit MATCH ?';
const WORD_MATCHES = 'FROM words CROSS JOIN chunk c ON c.id = words.rowid JOIN document d ON d.id = c.document WHERE words MATCH ?';
// bm25() is smaller for a better match.
const WORD_PAGE = 'ORDER BY bm25, d.key, c.start LIMIT ? OFFSET ?';

/** What a body of `SearchIndex.read` may return: anything but a promise. A body that returns one would go on after
 *  its read transaction has ended. */
export type Synchronous<T> = T extends PromiseLike<unknown> ? never : T;

/** The body of a `SearchIndex.read` returned a promise. The read transaction ends when its body returns: what the
 *  body does after that is no part of it. */
export class ReadBodyNotSynchronous extends Error {
  constructor() {
    super('the body of a read transaction of the search index returned a promise; a read transaction ends when its body returns');
    this.name = 'ReadBodyNotSynchronous';
  }
}

/** A call that writes was made inside `SearchIndex.read`. A read transaction is not turned into a writing one:
 *  it would have to wait for other writers, and could fail where another connection wrote meanwhile. */
export class WriteInsideRead extends Error {
  constructor() {
    super('a call that writes the search index was made inside a read transaction of it');
    this.name = 'WriteInsideRead';
  }
}

export type Row = Record<string, SQLOutputValue>;

export function integer(row: Row, column: string): number {
  const value = row[column];
  if (typeof value !== 'number' || !Number.isSafeInteger(value)) throw new TypeError(`column ${column} is not an integer`);
  return value;
}
function real(row: Row, column: string): number {
  const value = row[column];
  if (typeof value !== 'number') throw new TypeError(`column ${column} is not a number`);
  return value;
}
export function text(row: Row, column: string): string {
  const value = row[column];
  if (typeof value !== 'string') throw new TypeError(`column ${column} is not a text`);
  return value;
}

/** What the language takes for a promise when a value is awaited: an object or a function with a callable `then`. */
function isPromiseLike(value: unknown): value is PromiseLike<unknown> {
  return (typeof value === 'object' || typeof value === 'function') && value !== null && 'then' in value && typeof value.then === 'function';
}

/** Why a key or a digest cannot be stored as it is, or null. SQLite would store an unpaired surrogate as U+FFFD,
 *  and two different keys as one. */
export function unstorable(name: string): 'unpaired-surrogate' | 'null-character' | 'too-long' | null {
  if (name.length > MAX_NAME_UNITS) return 'too-long';
  if (!name.isWellFormed()) return 'unpaired-surrogate';
  if (name.includes(NULL_CHARACTER)) return 'null-character';
  return null;
}
function requireStorable(field: 'key' | 'digest' | 'group', name: string): void {
  const cause = unstorable(name);
  if (cause !== null) throw new SearchRefusal({ kind: 'name-not-storable', field, cause });
}

/** The versions of the text half that a database records; null for a database without tables. */
function recordedTextVersions(database: DatabaseSync, tables: readonly string[]): Pick<IndexVersions, 'format' | 'wordRule' | 'chunkRule'> | null {
  if (tables.length === 0) return null;
  if (!tables.includes('version')) throw new Error('the file is a database without a search index version: not a search index');
  const row = database.prepare('SELECT format, word_rule, chunk_rule FROM version').get();
  if (row === undefined) throw new Error('the search index records no version');
  return { format: integer(row, 'format'), wordRule: integer(row, 'word_rule'), chunkRule: integer(row, 'chunk_rule') };
}

/** The versions of the vectors that a database records; null for one without the vector tables, as an index made
 *  before there were vectors is. */
function recordedVectorVersions(database: DatabaseSync, tables: readonly string[]): Pick<IndexVersions, 'vectorForm' | 'chunkRule'> | null {
  if (!tables.includes('vector_version')) return null;
  const row = database.prepare(SELECT_VECTOR_VERSION).get();
  if (row === undefined) throw new Error('the search index records no version of its vectors');
  return { vectorForm: integer(row, 'stored_form'), chunkRule: integer(row, 'chunk_rule') };
}

/** Which of the two halves of a database are of `versions`, and whether its documents can name a group. */
function currentHalves(database: DatabaseSync, versions: IndexVersions): { readonly text: boolean; readonly vectors: boolean; readonly groups: boolean } {
  const tables = database.prepare("SELECT name FROM sqlite_schema WHERE type = 'table'").all().map((row) => text(row, 'name'));
  const texts = recordedTextVersions(database, tables);
  const vectors = recordedVectorVersions(database, tables);
  return {
    text: texts !== null && texts.format === versions.format && texts.wordRule === versions.wordRule && texts.chunkRule === versions.chunkRule,
    vectors: vectors !== null && vectors.vectorForm === versions.vectorForm && vectors.chunkRule === versions.chunkRule,
    groups: tables.includes(GROUP_TABLE),
  };
}

function quotedName(name: string): string {
  return `"${name.replaceAll('"', '""')}"`;
}

/** Removes, inside a transaction, the tables of the vectors or all the others. A virtual table goes first and takes
 *  its shadow tables with it. The tables of another format are dropped in no known order, so their references are
 *  checked at the commit only. */
function dropTables(database: DatabaseSync, half: 'text' | 'vectors'): void {
  database.exec('PRAGMA defer_foreign_keys = ON');
  const ofHalf = `name ${half === 'vectors' ? 'LIKE' : 'NOT LIKE'} '${VECTOR_TABLE_PREFIX}%'`;
  const tables = (where: string): string[] =>
    database.prepare(`SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND ${ofHalf} AND ${where}`).all().map((row) => text(row, 'name'));
  for (const name of tables("sql LIKE 'CREATE VIRTUAL TABLE%'")) database.exec(`DROP TABLE ${quotedName(name)}`);
  for (const name of tables('TRUE')) database.exec(`DROP TABLE ${quotedName(name)}`);
}

function inTransaction<T>(database: DatabaseSync, mode: 'DEFERRED' | 'IMMEDIATE', body: () => T): T {
  database.exec(`BEGIN ${mode}`);
  try {
    const result = body();
    database.exec('COMMIT');
    return result;
  } catch (error) {
    if (database.isTransaction) database.exec('ROLLBACK');
    throw error;
  }
}

/** The path of the database of the index that lives in `directory`, which is created where there is none. The
 *  directory is the index's privacy against other users of the host, by its owner and its mode bits: one that is
 *  not the user's own, or whose mode lets its group or others read, write or enter it, is refused as it is. The
 *  real path is taken so that a symbolic link and `..` mean what the operating system says; being absolute, it is
 *  none of SQLite's special names either. */
function databaseIn(directory: string): string {
  return join(privateDirectory(directory), DATABASE_FILE_NAME);
}

/** The real path of `directory`, which is created where there is none and refused where it is not private: what
 *  the directory of an index is held to, and the directory of the files of a graph. */
export function privateDirectory(directory: string): string {
  try {
    mkdirSync(directory, DIRECTORY_MODE);
    // The umask took part in the mode of the new directory; a directory that existed keeps its mode.
    chmodSync(directory, DIRECTORY_MODE);
  } catch (error) {
    if (!(error instanceof Error && 'code' in error && error.code === ALREADY_EXISTS)) throw error;
  }
  // The native call is the operating system's; Node's own realpathSync first reads `..` as text.
  const bytes = realpathSync.native(directory, BYTES);
  const real = bytes.toString(UTF8);
  if (!Buffer.from(real, UTF8).equals(bytes)) throw new IndexDirectoryNotNameable(directory);
  requirePrivate(real);
  return real;
}

/** Refuses a directory that is not the user's own, or whose mode lets its group or others read, write or enter it. */
export function requirePrivate(directory: string): void {
  const status = statSync(directory);
  if (process.geteuid === undefined) throw new Error('the search index needs a platform with user ids');
  if (status.uid !== process.geteuid()) throw new IndexDirectoryNotPrivate(directory, 'not-owned');
  if ((status.mode & ACCESS_OF_OTHERS) !== 0) throw new IndexDirectoryNotPrivate(directory, 'accessible-to-others');
}

/** Opens the index of `directory` (null: in memory) for code of `versions`; `openSearchIndex` gives the current ones. */
export function openSearchIndexOfVersions(directory: string | null, versions: IndexVersions): SearchIndex {
  const database = new DatabaseSync(directory === null ? IN_MEMORY : databaseIn(directory), { timeout: BUSY_TIMEOUT_MILLISECONDS });
  try {
    if (directory !== null) {
      enableWal(database);
      database.exec('PRAGMA synchronous = NORMAL;');
    }
    const current = (): boolean => { const halves = currentHalves(database, versions); return halves.text && halves.vectors && halves.groups; };
    // Read first: opening an index that is current must not wait for another connection's write transaction.
    if (!current()) {
      inTransaction(database, 'IMMEDIATE', () => {
        const halves = currentHalves(database, versions);
        if (!halves.text) {
          dropTables(database, 'text');
          database.exec(SCHEMA);
          database.prepare('INSERT INTO version(format, word_rule, chunk_rule) VALUES(?, ?, ?)').run(versions.format, versions.wordRule, versions.chunkRule);
        }
        // An index that the engine wrote before a document could name a group gains the groups and loses nothing.
        if (!halves.text || !halves.groups) database.exec(GROUP_SCHEMA);
        if (!halves.vectors) {
          // The vectors go; the ids they had are not given again to the vectors that come.
          const highest = database.prepare(SELECT_HIGHEST_VECTOR_ID).get();
          dropTables(database, 'vectors');
          database.exec(VECTOR_SCHEMA);
          database.prepare(INSERT_VECTOR_VERSION).run(versions.vectorForm, versions.chunkRule);
          if (highest !== undefined) database.prepare(INSERT_HIGHEST_VECTOR_ID).run(integer(highest, 'seq'));
        }
      });
    }
    return new SqliteSearchIndex(database, versions);
  } catch (error) {
    database.close();
    throw error;
  }
}

/** What the code of the vectors needs of an open index: its connection, and its transactions. */
export interface Store {
  readonly database: DatabaseSync;
  /** Runs `body` in a write transaction, or in the one that is open. */
  writing<T>(body: () => T): T;
  /** Runs `body` so that its statements read one state of the database. */
  reading<T>(body: () => T): T;
  /** Throws `WriteInsideRead` inside a consumer's read transaction: a member that writes calls it before it looks
   *  at what it was given. */
  refuseInsideRead(): void;
}

/** The store of an index that `openSearchIndex` returned. */
export function storeOf(index: SearchIndex): Store {
  if (!(index instanceof SqliteSearchIndex)) throw new TypeError('not an index opened by openSearchIndex');
  return index;
}

class SqliteSearchIndex implements SearchIndex, Store {
  readonly database: DatabaseSync;
  private readonly versions: IndexVersions;
  private readonly selectVersions: StatementSync;
  private readonly selectDocument: StatementSync;
  private readonly insertDocument: StatementSync;
  private readonly updateGroupOfDocument: StatementSync;
  private readonly selectGroup: StatementSync;
  private readonly insertGroup: StatementSync;
  private readonly deleteGroup: StatementSync;
  private readonly selectDocumentsOfGroup: StatementSync;
  private readonly anyDocumentOfGroup: StatementSync;
  private readonly anyDocumentOfGroups: StatementSync;
  private readonly deleteDocument: StatementSync;
  private readonly insertLiteral: StatementSync;
  private readonly deleteLiteral: StatementSync;
  private readonly insertChunk: StatementSync;
  private readonly deleteChunks: StatementSync;
  private readonly insertWords: StatementSync;
  private readonly deleteWords: StatementSync;
  private readonly deleteVectorsOfOtherDigests: StatementSync;
  private readonly selectVectorsOfDocument: StatementSync;
  private readonly deleteVectorsOfDocument: StatementSync;
  private readonly insertVector: StatementSync;
  private readonly deleteVectorsOfKey: StatementSync;
  private readonly countDocuments: StatementSync;
  private readonly countChunks: StatementSync;
  private readonly literalAll: StatementSync;
  private readonly literalScoped: StatementSync;
  private readonly literalGrouped: StatementSync;
  private readonly wordCountAll: StatementSync;
  private readonly wordCountScoped: StatementSync;
  private readonly wordCountGrouped: StatementSync;
  private readonly wordPageAll: StatementSync;
  private readonly wordPageScoped: StatementSync;
  private readonly wordPageGrouped: StatementSync;
  private readonly wordKeysAll: StatementSync;
  private readonly wordKeysScoped: StatementSync;
  private readonly wordKeysGrouped: StatementSync;
  private readonly selectDigests: StatementSync;
  /** How many bodies of `read` are running, one inside the other: a call that writes is refused while any is. */
  private readers = 0;

  constructor(database: DatabaseSync, versions: IndexVersions) {
    this.database = database;
    this.versions = versions;
    this.selectVersions = database.prepare('SELECT format, word_rule, chunk_rule, (SELECT stored_form FROM vector_version) AS vector_form, (SELECT chunk_rule FROM vector_version) AS vector_chunk_rule FROM version');
    this.selectDocument = database.prepare('SELECT id, digest, document_group FROM document WHERE key = ?');
    this.insertDocument = database.prepare('INSERT INTO document(key, digest, document_group) VALUES(?, ?, ?)');
    this.updateGroupOfDocument = database.prepare('UPDATE document SET document_group = ? WHERE id = ?');
    this.selectGroup = database.prepare('SELECT id FROM document_group WHERE name = ?');
    this.insertGroup = database.prepare('INSERT INTO document_group(name) VALUES(?)');
    this.deleteGroup = database.prepare('DELETE FROM document_group WHERE id = ?');
    this.selectDocumentsOfGroup = database.prepare('SELECT d.id AS id, d.key AS key, (SELECT count(*) FROM chunk c WHERE c.document = d.id) AS chunks FROM document d WHERE d.document_group = ? ORDER BY d.id LIMIT ?');
    this.anyDocumentOfGroup = database.prepare('SELECT EXISTS (SELECT 1 FROM document WHERE document_group = ?) AS n');
    this.anyDocumentOfGroups = database.prepare('SELECT EXISTS (SELECT 1 FROM document WHERE document_group IN (SELECT g.id FROM document_group g WHERE g.name IN (SELECT value FROM json_each(?)))) AS n');
    this.deleteDocument = database.prepare('DELETE FROM document WHERE id = ?');
    this.insertLiteral = database.prepare('INSERT INTO lit(rowid, body) VALUES(?, ?)');
    this.deleteLiteral = database.prepare('DELETE FROM lit WHERE rowid = ?');
    this.insertChunk = database.prepare('INSERT INTO chunk(document, start, length) VALUES(?, ?, ?)');
    this.deleteChunks = database.prepare('DELETE FROM chunk WHERE document = ?');
    this.insertWords = database.prepare('INSERT INTO words(rowid, body) VALUES(?, ?)');
    this.deleteWords = database.prepare('DELETE FROM words WHERE rowid IN (SELECT id FROM chunk WHERE document = ?)');
    this.deleteVectorsOfOtherDigests = database.prepare(DELETE_VECTORS_OF_OTHER_DIGESTS);
    this.selectVectorsOfDocument = database.prepare(SELECT_VECTORS_OF_DOCUMENT);
    this.deleteVectorsOfDocument = database.prepare(DELETE_VECTORS_OF_DOCUMENT);
    this.insertVector = database.prepare(INSERT_VECTOR);
    this.deleteVectorsOfKey = database.prepare(DELETE_VECTORS_OF_KEY);
    this.countDocuments = database.prepare('SELECT count(*) AS n FROM document');
    this.countChunks = database.prepare('SELECT count(*) AS n FROM chunk');
    this.literalAll = database.prepare(LITERAL_MATCHES);
    this.literalScoped = database.prepare(`${LITERAL_MATCHES} ${IN_SCOPE}`);
    this.literalGrouped = database.prepare(`${LITERAL_MATCHES} ${IN_GROUPS}`);
    this.wordCountAll = database.prepare(`SELECT count(*) AS n ${WORD_MATCHES}`);
    this.wordCountScoped = database.prepare(`SELECT count(*) AS n ${WORD_MATCHES} ${IN_SCOPE}`);
    this.wordCountGrouped = database.prepare(`SELECT count(*) AS n ${WORD_MATCHES} ${IN_GROUPS}`);
    const hit = 'SELECT d.key AS key, c.start AS start, c.length AS length, bm25(words) AS bm25';
    this.wordPageAll = database.prepare(`${hit} ${WORD_MATCHES} ${WORD_PAGE}`);
    this.wordPageScoped = database.prepare(`${hit} ${WORD_MATCHES} ${IN_SCOPE} ${WORD_PAGE}`);
    this.wordPageGrouped = database.prepare(`${hit} ${WORD_MATCHES} ${IN_GROUPS} ${WORD_PAGE}`);
    // A row for each chunk that matches: a document of several such chunks is named more than once.
    this.wordKeysAll = database.prepare(`SELECT d.key AS key ${WORD_MATCHES}`);
    this.wordKeysScoped = database.prepare(`SELECT d.key AS key ${WORD_MATCHES} ${IN_SCOPE}`);
    this.wordKeysGrouped = database.prepare(`SELECT d.key AS key ${WORD_MATCHES} ${IN_GROUPS}`);
    this.selectDigests = database.prepare('SELECT key, digest FROM document');
  }

  put(document: SearchDocument): void {
    this.refuseInsideRead();
    requireStorable('key', document.key);
    requireStorable('digest', document.digest);
    const group = document.group === undefined ? null : document.group;
    if (group !== null) requireStorable('group', group);
    this.writing(() => {
      const held = this.selectDocument.get(document.key);
      if (held !== undefined) {
        if (text(held, 'digest') === document.digest) {
          // The text is the one held: at most the group is another, and then nothing but the group is written.
          const named = group === null ? undefined : this.selectGroup.get(group);
          const heldGroup = held['document_group'];
          if (group === null ? heldGroup !== null : named === undefined || integer(named, 'id') !== heldGroup) {
            this.updateGroupOfDocument.run(group === null ? null : this.groupRow(group), integer(held, 'id'));
          }
          return;
        }
        this.deleteEntries(integer(held, 'id'));
      }
      // Also where no document was held: an index emptied for other text versions keeps its vectors.
      this.deleteVectorsOfOtherDigests.run(document.key, document.digest);
      // The vectors kept for this text were not live while the index did not hold it: they get new ids.
      const kept = this.selectVectorsOfDocument.all(document.key, document.digest);
      this.deleteVectorsOfDocument.run(document.key, document.digest);
      for (const vector of kept) {
        const value = vector['value'];
        if (!(value instanceof Uint8Array)) throw new TypeError('a stored vector is not a blob');
        this.insertVector.run(integer(vector, 'space'), document.key, document.digest, integer(vector, 'start'), integer(vector, 'length'), value);
      }
      const id = Number(this.insertDocument.run(document.key, document.digest, group === null ? null : this.groupRow(group)).lastInsertRowid);
      this.insertLiteral.run(id, literalForm(document.text));
      for (const chunk of chunksOf(document.text)) {
        const chunkId = Number(this.insertChunk.run(id, chunk.start, chunk.length).lastInsertRowid);
        this.insertWords.run(chunkId, indexBody(document.text.slice(chunk.start, chunk.start + chunk.length)));
      }
    });
  }

  digestOf(key: string): string | null {
    if (unstorable(key) !== null) return null;
    return this.reading(() => {
      const held = this.selectDocument.get(key);
      return held === undefined ? null : text(held, 'digest');
    });
  }

  digests(): ReadonlyMap<string, string> {
    return new Map(this.reading(() => this.selectDigests.all()).map((row) => [text(row, 'key'), text(row, 'digest')]));
  }

  remove(key: string): boolean {
    this.refuseInsideRead();
    if (unstorable(key) !== null) return false;
    return this.writing(() => {
      this.deleteVectorsOfKey.run(key);
      const held = this.selectDocument.get(key);
      if (held === undefined) return false;
      this.deleteEntries(integer(held, 'id'));
      return true;
    });
  }

  removeGroup(group: string): GroupRemoval {
    this.refuseInsideRead();
    if (unstorable(group) !== null) return { removed: 0, more: false };
    return this.writing(() => {
      const named = this.selectGroup.get(group);
      if (named === undefined) return { removed: 0, more: false };
      const row = integer(named, 'id');
      let removed = 0;
      // No more documents are read than the call can remove: each counts for one chunk at least.
      for (let chunks = 0; chunks < REMOVE_GROUP_CHUNKS;) {
        const documents = this.selectDocumentsOfGroup.all(row, REMOVE_GROUP_CHUNKS - chunks);
        if (documents.length === 0) break;
        for (const document of documents) {
          if (chunks >= REMOVE_GROUP_CHUNKS) break;
          this.deleteVectorsOfKey.run(text(document, 'key'));
          this.deleteEntries(integer(document, 'id'));
          removed += 1;
          chunks += Math.max(1, integer(document, 'chunks'));
        }
      }
      const more = this.count(this.anyDocumentOfGroup, row) > 0;
      if (!more) this.deleteGroup.run(row);
      return { removed, more };
    });
  }

  counts(): IndexCounts {
    return this.reading(() => ({ documents: this.count(this.countDocuments), chunks: this.count(this.countChunks) }));
  }

  literalCandidates(literal: string, scope: Scope): Candidates {
    const expression = trigramExpression(literal);
    if (expression === null) {
      // The index can exclude no document for this literal; groups that no document belongs to exclude them all.
      const none = scope.kind === 'groups' && this.reading(() => this.count(this.anyDocumentOfGroups, scopeJson(scope.groups)) === 0);
      return none ? { kind: 'narrowed', keys: new Set() } : { kind: 'unnarrowed' };
    }
    const rows = this.reading(() => {
      switch (scope.kind) {
        case 'all': return this.literalAll.all(expression);
        case 'keys': return this.literalScoped.all(expression, scopeJson(scope.keys));
        case 'groups': return this.literalGrouped.all(expression, scopeJson(scope.groups));
      }
    });
    return { kind: 'narrowed', keys: new Set(rows.map((row) => text(row, 'key'))) };
  }

  words(query: string, scope: Scope, page: Page): WordPage {
    return this.wordPage(wordExpression, query, scope, page);
  }

  wordKeys(query: string, scope: Scope): ReadonlySet<string> {
    const expression = wordExpression(query);
    const rows = this.reading(() => {
      switch (scope.kind) {
        case 'all': return this.wordKeysAll.all(expression);
        case 'keys': return this.wordKeysScoped.all(expression, scopeJson(scope.keys));
        case 'groups': return this.wordKeysGrouped.all(expression, scopeJson(scope.groups));
      }
    });
    return new Set(rows.map((row) => text(row, 'key')));
  }

  anyWords(query: string, scope: Scope, page: Page): WordPage {
    return this.wordPage(anyWordExpression, query, scope, page);
  }

  /** A page of the chunks in scope that match the expression of the query, ranked by BM25, then key, then start. */
  private wordPage(expressionOf: (query: string) => string, query: string, scope: Scope, page: Page): WordPage {
    if (!Number.isSafeInteger(page.limit) || page.limit < MIN_PAGE_LIMIT || page.limit > MAX_PAGE_LIMIT) {
      throw new SearchRefusal({ kind: 'limit-out-of-range', limit: page.limit, minimum: MIN_PAGE_LIMIT, maximum: MAX_PAGE_LIMIT });
    }
    if (!Number.isSafeInteger(page.offset) || page.offset < 0) throw new SearchRefusal({ kind: 'offset-out-of-range', offset: page.offset });
    const expression = expressionOf(query);
    return this.reading(() => {
      const scoped = this.wordStatements(scope);
      const total = this.count(scoped.count, expression, ...scoped.names);
      // An empty page has one meaning: no chunk in scope matches.
      if (page.offset > 0 && page.offset >= total) throw new SearchRefusal({ kind: 'offset-beyond-total', offset: page.offset, total });
      const rows = scoped.page.all(expression, ...scoped.names, page.limit, page.offset);
      const hits = rows.map((row) => ({ key: text(row, 'key'), start: integer(row, 'start'), length: integer(row, 'length'), score: -real(row, 'bm25') }));
      return { hits, total };
    });
  }

  /** The statements of a word search under `scope`, and the names that the scope's filter reads. */
  private wordStatements(scope: Scope): { readonly count: StatementSync; readonly page: StatementSync; readonly names: readonly string[] } {
    switch (scope.kind) {
      case 'all': return { count: this.wordCountAll, page: this.wordPageAll, names: [] };
      case 'keys': return { count: this.wordCountScoped, page: this.wordPageScoped, names: [scopeJson(scope.keys)] };
      case 'groups': return { count: this.wordCountGrouped, page: this.wordPageGrouped, names: [scopeJson(scope.groups)] };
    }
  }

  /** The row of the group of that name, made where there is none. */
  private groupRow(group: string): number {
    const named = this.selectGroup.get(group);
    return named === undefined ? Number(this.insertGroup.run(group).lastInsertRowid) : integer(named, 'id');
  }

  transaction<T>(body: () => T): T {
    return this.writing(body);
  }

  read<T>(body: () => Synchronous<T>): T {
    return this.reading(() => {
      this.readers += 1;
      try {
        const result: unknown = body();
        if (isPromiseLike(result)) {
          // The promise is nobody's any more: what it comes to is not to end the process as an unhandled failure.
          Promise.resolve(result).then(undefined, () => undefined);
          throw new ReadBodyNotSynchronous();
        }
        return result as T;
      } finally {
        this.readers -= 1;
      }
    });
  }

  close(): void {
    this.database.close();
  }

  private deleteEntries(document: number): void {
    this.deleteLiteral.run(document);
    this.deleteWords.run(document);
    this.deleteChunks.run(document);
    this.deleteDocument.run(document);
  }

  private count(statement: StatementSync, ...parameters: (string | number)[]): number {
    const row = statement.get(...parameters);
    if (row === undefined) throw new Error('a count returned no row');
    return integer(row, 'n');
  }

  writing<T>(body: () => T): T {
    this.refuseInsideRead();
    return this.within('IMMEDIATE', body);
  }

  refuseInsideRead(): void {
    if (this.readers > 0) throw new WriteInsideRead();
  }

  /** Several statements of one answer read one state of the file. */
  reading<T>(body: () => T): T {
    return this.within('DEFERRED', body);
  }

  private within<T>(mode: 'DEFERRED' | 'IMMEDIATE', body: () => T): T {
    if (this.database.isTransaction) return body();
    return inTransaction(this.database, mode, () => {
      this.requireVersions();
      return body();
    });
  }

  /** Another process may have emptied the file for other versions since this connection was opened. */
  private requireVersions(): void {
    const row = this.selectVersions.get();
    if (row === undefined) throw new IndexVersionChanged();
    const same = integer(row, 'format') === this.versions.format && integer(row, 'word_rule') === this.versions.wordRule &&
      integer(row, 'chunk_rule') === this.versions.chunkRule && integer(row, 'vector_form') === this.versions.vectorForm &&
      integer(row, 'vector_chunk_rule') === this.versions.chunkRule;
    if (!same) throw new IndexVersionChanged();
  }
}

/** The keys of a scope that can name a document, or its names that can name a group, as the JSON array that the
 *  scope's filter reads. */
export function scopeJson(keys: ReadonlySet<string>): string {
  return JSON.stringify([...keys].filter((key) => unstorable(key) === null));
}
