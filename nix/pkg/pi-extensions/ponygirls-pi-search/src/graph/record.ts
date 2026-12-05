// What the store knows of a space for its graph: the vector rows that exist, the live ones the graph lacks, and
// the record of the file that caches the graph.
import { readdirSync, unlinkSync } from 'node:fs';
import { join } from 'node:path';
import type { StatementSync } from 'node:sqlite';
import { integer, text, type Row, type Store } from '../search-index.ts';
import { LIVE_CHUNK, VECTOR_GRAPH_TABLE } from '../vectors/schema.ts';

/** The record of the file that caches a space's graph. */
export interface GraphRecord { readonly generation: number; readonly lastId: number; readonly keys: number; readonly bytes: number; readonly built: string }

/** The generation of a space that has no record. */
export const NO_GENERATION = 0;

const FILE_PREFIX = 'graph-';
const FILE_SUFFIX = '.usearch';
const TEMPORARY_SUFFIX = '.tmp';
const GRAPH_FILE = new RegExp(`^${FILE_PREFIX}\\d+-\\d+\\${FILE_SUFFIX}$`);

/** The name of the file of a generation of the graph of the space of that number in the store. */
export function graphFileName(space: number, generation: number): string {
  return `${FILE_PREFIX}${space}-${generation}${FILE_SUFFIX}`;
}

/** A name that a graph is written under before it has the name of its generation; `unique` tells writers apart. */
export function temporaryFileName(space: number, generation: number, unique: string): string {
  return `${graphFileName(space, generation)}.${unique}${TEMPORARY_SUFFIX}`;
}

// A vector row exists from its `put` until its document is replaced or removed or its space dropped; it is live
// while the index also holds its document and chunk. The unary plus makes SQLite read the rows by id.
const LIVE_ABOVE = `FROM vector v ${LIVE_CHUNK} WHERE +v.space = ? AND v.id > ?`;
const OF_KEYS = 'IN (SELECT value FROM json_each(?))';

function count(row: Row | undefined): number {
  if (row === undefined) throw new Error('a count returned no row');
  return integer(row, 'n');
}

/** The statements of one space. Every method reads the state its caller's transaction reads. */
export class GraphStore {
  private readonly store: Store;
  private readonly spaceId: string;
  private readonly selectSpace: StatementSync;
  private readonly countLiveAbove: StatementSync;
  private readonly countLiveAboveInScope: StatementSync;
  private readonly countLiveInScope: StatementSync;
  private readonly countExistingUpTo: StatementSync;
  private readonly selectExistingBetween: StatementSync;
  private readonly selectExistingOf: StatementSync;
  private readonly selectRecord: StatementSync;
  private readonly selectRecords: StatementSync;
  private readonly upsertRecord: StatementSync;

  constructor(store: Store, spaceId: string) {
    this.store = store;
    this.spaceId = spaceId;
    const database = store.database;
    this.selectSpace = database.prepare('SELECT id FROM vector_space WHERE name = ?');
    this.countLiveAbove = database.prepare(`SELECT count(*) AS n ${LIVE_ABOVE}`);
    this.countLiveAboveInScope = database.prepare(`SELECT count(*) AS n ${LIVE_ABOVE} AND +v.key ${OF_KEYS}`);
    this.countLiveInScope = database.prepare(`SELECT count(*) AS n FROM (SELECT 1 FROM vector v ${LIVE_CHUNK} WHERE v.space = ? AND v.key ${OF_KEYS} LIMIT ?)`);
    this.countExistingUpTo = database.prepare('SELECT count(*) AS n FROM vector WHERE space = ? AND id <= ?');
    this.selectExistingBetween = database.prepare('SELECT id FROM vector WHERE space = ? AND id > ? AND id <= ? ORDER BY id');
    this.selectExistingOf = database.prepare(`SELECT id FROM vector WHERE space = ? AND id ${OF_KEYS}`);
    this.selectRecord = database.prepare(`SELECT generation, last_id, keys, bytes, built FROM ${VECTOR_GRAPH_TABLE} WHERE space = ?`);
    this.selectRecords = database.prepare(`SELECT space, generation FROM ${VECTOR_GRAPH_TABLE}`);
    this.upsertRecord = database.prepare(`INSERT INTO ${VECTOR_GRAPH_TABLE}(space, generation, last_id, keys, bytes, built) VALUES(?, ?, ?, ?, ?, ?)
      ON CONFLICT(space) DO UPDATE SET generation = excluded.generation, last_id = excluded.last_id, keys = excluded.keys, bytes = excluded.bytes, built = excluded.built`);
  }

  /** The number of the space in the store, or null while no vector was put in it. */
  space(): number | null {
    const row = this.selectSpace.get(this.spaceId);
    return row === undefined ? null : integer(row, 'id');
  }

  /** How many live vectors of the space have an id above `id`. */
  liveAbove(space: number, id: number): number {
    return count(this.countLiveAbove.get(space, id));
  }

  /** How many live vectors of the space under one of the keys have an id above `id`. */
  liveAboveInScope(space: number, id: number, keys: string): number {
    return count(this.countLiveAboveInScope.get(space, id, keys));
  }

  /** How many live vectors of the space are under one of the keys, counted up to `limit`. */
  liveInScope(space: number, keys: string, limit: number): number {
    return count(this.countLiveInScope.get(space, keys, limit));
  }

  /** How many vector rows of the space have an id up to `id`. */
  existingUpTo(space: number, id: number): number {
    return count(this.countExistingUpTo.get(space, id));
  }

  /** The ids of the vector rows of the space above `after` and up to `upTo`, ascending. */
  existingBetween(space: number, after: number, upTo: number): number[] {
    return this.selectExistingBetween.all(space, after, upTo).map((row) => integer(row, 'id'));
  }

  /** Of `ids`, those that are the id of a vector row of the space. */
  existingOf(space: number, ids: readonly number[]): Set<number> {
    return new Set(this.selectExistingOf.all(space, JSON.stringify(ids)).map((row) => integer(row, 'id')));
  }

  record(space: number): GraphRecord | null {
    const row = this.selectRecord.get(space);
    return row === undefined ? null : { generation: integer(row, 'generation'), lastId: integer(row, 'last_id'), keys: integer(row, 'keys'), bytes: integer(row, 'bytes'), built: text(row, 'built') };
  }

  writeRecord(space: number, record: GraphRecord): void {
    this.upsertRecord.run(space, record.generation, record.lastId, record.keys, record.bytes, record.built);
  }

  /** The graph files in `directory` that no record names. A file gets the name of a generation only inside a
   *  write transaction of the store, so inside one no such file is another process's save under way. */
  unnamedFiles(directory: string): string[] {
    const named = new Set(this.selectRecords.all().map((row) => graphFileName(integer(row, 'space'), integer(row, 'generation'))));
    return readdirSync(directory).filter((name) => GRAPH_FILE.test(name) && !named.has(name));
  }

  /** Removes the graph files that no record names. Call inside a write transaction of the store. */
  removeUnnamedFiles(directory: string): void {
    for (const name of this.unnamedFiles(directory)) unlinkSync(join(directory, name));
  }

  reading<T>(body: () => T): T { return this.store.reading(body); }
  writing<T>(body: () => T): T { return this.store.writing(body); }
  get inTransaction(): boolean { return this.store.database.isTransaction; }
  get directory(): string | null { return this.store.directory; }
}
