// What a graph counts in the store: the live vectors of its space above or up to an id, and under a scope of keys.
// No statement here reads a vector.
import type { StatementSync } from 'node:sqlite';
import { integer, type Row, type Store } from '../search-index.ts';
import { VectorRefusal } from '../vectors/errors.ts';
import { LIVE_CHUNK } from '../vectors/schema.ts';
import type { VectorSpace } from '../vectors/vectors.ts';

// The unary plus makes SQLite read the rows by id.
const LIVE_OF_SPACE = `FROM vector v ${LIVE_CHUNK} WHERE +v.space = ?`;
const OF_KEYS = 'IN (SELECT value FROM json_each(?))';

function count(row: Row | undefined): number {
  if (row === undefined) throw new Error('a count returned no row');
  return integer(row, 'n');
}

/** The counts of one space. Every method reads the state its caller's transaction reads. */
export class GraphCounts {
  private readonly store: Store;
  private readonly vectorSpace: VectorSpace;
  private readonly selectSpace: StatementSync;
  private readonly countLiveAbove: StatementSync;
  private readonly countLiveAboveInScope: StatementSync;
  private readonly countLiveUpTo: StatementSync;
  private readonly countLiveInScope: StatementSync;

  constructor(store: Store, space: VectorSpace) {
    this.store = store;
    this.vectorSpace = space;
    const database = store.database;
    this.selectSpace = database.prepare('SELECT id, dimensions FROM vector_space WHERE name = ?');
    this.countLiveAbove = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id > ?`);
    this.countLiveAboveInScope = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id > ? AND +v.key ${OF_KEYS}`);
    this.countLiveUpTo = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id <= ?`);
    this.countLiveInScope = database.prepare(`SELECT count(*) AS n FROM (SELECT 1 FROM vector v ${LIVE_CHUNK} WHERE v.space = ? AND v.key ${OF_KEYS} LIMIT ?)`);
  }

  /** The row of the space in the store, or null while no vector was put in it. Refuses, as the vectors do, a space
   *  that the index holds with other dimensions. */
  space(): number | null {
    const row = this.selectSpace.get(this.vectorSpace.id);
    if (row === undefined) return null;
    const held = integer(row, 'dimensions');
    if (held !== this.vectorSpace.dimensions) throw new VectorRefusal({ kind: 'space-of-other-dimensions', id: this.vectorSpace.id, dimensions: this.vectorSpace.dimensions, held });
    return integer(row, 'id');
  }

  /** How many live vectors of the space have an id above `id`; with `keys`, those under one of the keys. */
  liveAbove(space: number, id: number, keys: string | null): number {
    return count(keys === null ? this.countLiveAbove.get(space, id) : this.countLiveAboveInScope.get(space, id, keys));
  }

  /** How many live vectors of the space have an id up to `id`. */
  liveUpTo(space: number, id: number): number {
    return count(this.countLiveUpTo.get(space, id));
  }

  /** How many live vectors of the space are under one of the keys, counted up to `limit`. */
  liveInScope(space: number, keys: string, limit: number): number {
    return count(this.countLiveInScope.get(space, keys, limit));
  }

  reading<T>(body: () => T): T { return this.store.reading(body); }
  get inTransaction(): boolean { return this.store.database.isTransaction; }
}
