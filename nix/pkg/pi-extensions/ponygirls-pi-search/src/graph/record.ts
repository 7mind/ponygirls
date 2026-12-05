// What the store knows of a space for its graph: the vector rows that exist, the live ones, and the record of the
// file that caches the graph.
import type { StatementSync } from 'node:sqlite';
import { integer, text, type Row, type Store } from '../search-index.ts';
import { VectorRefusal } from '../vectors/errors.ts';
import { LIVE_CHUNK, VECTOR_GRAPH_TABLE } from '../vectors/schema.ts';
import type { VectorSpace } from '../vectors/vectors.ts';

/** The record of the file that caches a space's graph: its generation, the greatest id and the number of the keys
 *  it holds, the SHA-256 of its bytes, and what the graph was built under. */
export interface GraphRecord { readonly generation: number; readonly lastId: number; readonly keys: number; readonly digest: string; readonly built: string }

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
const LIVE_OF_SPACE = `FROM vector v ${LIVE_CHUNK} WHERE +v.space = ?`;
const LIVE_OF_IDS = `FROM json_each(?) AS asked CROSS JOIN vector v ON v.id = asked.value ${LIVE_CHUNK} WHERE v.space = ?`;
const OF_KEYS = 'IN (SELECT value FROM json_each(?))';

function count(row: Row | undefined): number {
  if (row === undefined) throw new Error('a count returned no row');
  return integer(row, 'n');
}

/** The statements of one space. Every method reads the state its caller's transaction reads. */
export class GraphStore {
  private readonly store: Store;
  private readonly vectorSpace: VectorSpace;
  private readonly selectSpace: StatementSync;
  private readonly countLiveAbove: StatementSync;
  private readonly countLiveAboveInScope: StatementSync;
  private readonly countLiveUpTo: StatementSync;
  private readonly countLiveInScope: StatementSync;
  private readonly countLiveOf: StatementSync;
  private readonly countLiveOfInScope: StatementSync;
  private readonly countExistingUpTo: StatementSync;
  private readonly selectExistingBetween: StatementSync;
  private readonly selectExistingOf: StatementSync;
  private readonly selectRecord: StatementSync;
  private readonly selectRecords: StatementSync;
  private readonly upsertRecord: StatementSync;

  constructor(store: Store, space: VectorSpace) {
    this.store = store;
    this.vectorSpace = space;
    const database = store.database;
    this.selectSpace = database.prepare('SELECT id, dimensions FROM vector_space WHERE name = ?');
    this.countLiveAbove = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id > ?`);
    this.countLiveAboveInScope = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id > ? AND +v.key ${OF_KEYS}`);
    this.countLiveUpTo = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id <= ?`);
    this.countLiveInScope = database.prepare(`SELECT count(*) AS n FROM (SELECT 1 FROM vector v ${LIVE_CHUNK} WHERE v.space = ? AND v.key ${OF_KEYS} LIMIT ?)`);
    this.countLiveOf = database.prepare(`SELECT count(*) AS n ${LIVE_OF_IDS}`);
    this.countLiveOfInScope = database.prepare(`SELECT count(*) AS n ${LIVE_OF_IDS} AND v.key ${OF_KEYS}`);
    this.countExistingUpTo = database.prepare('SELECT count(*) AS n FROM vector WHERE space = ? AND id <= ?');
    this.selectExistingBetween = database.prepare('SELECT id FROM vector WHERE space = ? AND id > ? AND id <= ? ORDER BY id');
    this.selectExistingOf = database.prepare(`SELECT id FROM vector WHERE space = ? AND id ${OF_KEYS}`);
    this.selectRecord = database.prepare(`SELECT generation, last_id, keys, digest, built FROM ${VECTOR_GRAPH_TABLE} WHERE space = ?`);
    this.selectRecords = database.prepare(`SELECT space, generation FROM ${VECTOR_GRAPH_TABLE}`);
    this.upsertRecord = database.prepare(`INSERT INTO ${VECTOR_GRAPH_TABLE}(space, generation, last_id, keys, digest, built) VALUES(?, ?, ?, ?, ?, ?)
      ON CONFLICT(space) DO UPDATE SET generation = excluded.generation, last_id = excluded.last_id, keys = excluded.keys, digest = excluded.digest, built = excluded.built`);
  }

  /** The number of the space in the store, or null while no vector was put in it. A space dropped and held again
   *  has another number. Refuses, as the vectors do, a space that the index holds with other dimensions. */
  space(): number | null {
    const row = this.selectSpace.get(this.vectorSpace.id);
    if (row === undefined) return null;
    const held = integer(row, 'dimensions');
    if (held !== this.vectorSpace.dimensions) throw new VectorRefusal({ kind: 'space-of-other-dimensions', id: this.vectorSpace.id, dimensions: this.vectorSpace.dimensions, held });
    return integer(row, 'id');
  }

  /** How many live vectors of the space have an id above `id`. */
  liveAbove(space: number, id: number): number {
    return count(this.countLiveAbove.get(space, id));
  }

  /** How many live vectors of the space under one of the keys have an id above `id`. */
  liveAboveInScope(space: number, id: number, keys: string): number {
    return count(this.countLiveAboveInScope.get(space, id, keys));
  }

  /** How many live vectors of the space have an id up to `id`. */
  liveUpTo(space: number, id: number): number {
    return count(this.countLiveUpTo.get(space, id));
  }

  /** How many live vectors of the space are under one of the keys, counted up to `limit`. */
  liveInScope(space: number, keys: string, limit: number): number {
    return count(this.countLiveInScope.get(space, keys, limit));
  }

  /** How many of `ids` are the id of a live vector of the space; with `keys`, of one under one of the keys. */
  liveOf(space: number, ids: readonly number[], keys: string | null): number {
    return count(keys === null ? this.countLiveOf.get(JSON.stringify(ids), space) : this.countLiveOfInScope.get(JSON.stringify(ids), space, keys));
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
    if (row === undefined) return null;
    return { generation: integer(row, 'generation'), lastId: integer(row, 'last_id'), keys: integer(row, 'keys'), digest: text(row, 'digest'), built: text(row, 'built') };
  }

  writeRecord(space: number, record: GraphRecord): void {
    this.upsertRecord.run(space, record.generation, record.lastId, record.keys, record.digest, record.built);
  }

  /** Of `names`, the graph files that no record names. A file gets the name of a generation only inside a write
   *  transaction of the store, so inside one, with nothing written in it, no such file is a save under way. */
  unnamed(names: readonly string[]): string[] {
    const named = new Set(this.selectRecords.all().map((row) => graphFileName(integer(row, 'space'), integer(row, 'generation'))));
    return names.filter((name) => GRAPH_FILE.test(name) && !named.has(name));
  }

  reading<T>(body: () => T): T { return this.store.reading(body); }
  writing<T>(body: () => T): T { return this.store.writing(body); }
  get inTransaction(): boolean { return this.store.database.isTransaction; }
  get directory(): string | null { return this.store.directory; }
}
