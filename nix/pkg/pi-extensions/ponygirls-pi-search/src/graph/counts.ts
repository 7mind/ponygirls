// What a graph counts in the store: the live vectors of its space above or up to an id, and under a scope of keys
// or of groups.
// No statement here reads a vector.
import type { StatementSync } from 'node:sqlite';
import { integer, scopeJson, type Row, type Scope, type Store } from '../search-index.ts';
import { VectorRefusal } from '../vectors/errors.ts';
import { GROUPS_NAMED, LIVE_CHUNK, LIVE_VECTORS_OF_GROUPS } from '../vectors/schema.ts';
import type { VectorSpace } from '../vectors/vectors.ts';

// The unary plus makes SQLite read the rows by id.
const LIVE_OF_SPACE = `FROM vector v ${LIVE_CHUNK} WHERE +v.space = ?`;
const OF_KEYS = 'IN (SELECT value FROM json_each(?))';
const OF_GROUPS = `IN (${GROUPS_NAMED})`;

/** The filter of a scope that is not everything: its kind, and its keys or groups as the JSON array that the
 *  statements read. */
export interface ScopeNames { readonly kind: 'keys' | 'groups'; readonly names: string }

/** The filter of `scope`; null for everything. */
export function scopeNames(scope: Scope): ScopeNames | null {
  switch (scope.kind) {
    case 'all': return null;
    case 'keys': return { kind: 'keys', names: scopeJson(scope.keys) };
    case 'groups': return { kind: 'groups', names: scopeJson(scope.groups) };
  }
}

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
  private readonly countLiveAboveInGroups: StatementSync;
  private readonly countLiveUpTo: StatementSync;
  private readonly countLiveInScope: StatementSync;
  private readonly countLiveInGroups: StatementSync;
  private readonly selectIdsInGroups: StatementSync;

  constructor(store: Store, space: VectorSpace) {
    this.store = store;
    this.vectorSpace = space;
    const database = store.database;
    this.selectSpace = database.prepare('SELECT id, dimensions FROM vector_space WHERE name = ?');
    this.countLiveAbove = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id > ?`);
    this.countLiveAboveInScope = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id > ? AND +v.key ${OF_KEYS}`);
    this.countLiveAboveInGroups = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id > ? AND +d.document_group ${OF_GROUPS}`);
    this.countLiveUpTo = database.prepare(`SELECT count(*) AS n ${LIVE_OF_SPACE} AND v.id <= ?`);
    this.countLiveInScope = database.prepare(`SELECT count(*) AS n FROM (SELECT 1 FROM vector v ${LIVE_CHUNK} WHERE v.space = ? AND v.key ${OF_KEYS} LIMIT ?)`);
    this.countLiveInGroups = database.prepare(`SELECT count(*) AS n FROM (SELECT 1 ${LIVE_VECTORS_OF_GROUPS} LIMIT ?)`);
    this.selectIdsInGroups = database.prepare(`SELECT v.id AS id FROM json_each(?) AS asked CROSS JOIN vector v ON v.id = asked.value ${LIVE_CHUNK} WHERE v.space = ? AND d.document_group ${OF_GROUPS}`);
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

  /** How many live vectors of the space have an id above `id`; with `scope`, those in it. */
  liveAbove(space: number, id: number, scope: ScopeNames | null): number {
    if (scope === null) return count(this.countLiveAbove.get(space, id));
    return count((scope.kind === 'keys' ? this.countLiveAboveInScope : this.countLiveAboveInGroups).get(space, id, scope.names));
  }

  /** How many live vectors of the space have an id up to `id`. */
  liveUpTo(space: number, id: number): number {
    return count(this.countLiveUpTo.get(space, id));
  }

  /** How many live vectors of the space are in `scope`, counted up to `limit`. */
  liveInScope(space: number, scope: ScopeNames, limit: number): number {
    return count((scope.kind === 'keys' ? this.countLiveInScope : this.countLiveInGroups).get(space, scope.names, limit));
  }

  /** Of `ids`, those of live vectors of the space whose document belongs to one of the groups. */
  idsInGroups(space: number, ids: readonly number[], groups: string): ReadonlySet<number> {
    return new Set(this.selectIdsInGroups.all(JSON.stringify(ids), space, groups).map((row) => integer(row, 'id')));
  }

  reading<T>(body: () => T): T { return this.store.reading(body); }
  writing<T>(body: () => T): T { return this.store.writing(body); }
  get inTransaction(): boolean { return this.store.database.isTransaction; }
}
