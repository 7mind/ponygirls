// The vectors of an index: stored for a space, a document's key and digest and a chunk's start and length, and
// served only while the index has that document with that digest and that chunk.
import type { StatementSync } from 'node:sqlite';
import { IN_SCOPE, integer, scopeJson, storeOf, text, unstorable, type Row, type Scope, type SearchIndex, type Store } from '../search-index.ts';
import { VectorRefusal } from './errors.ts';
import { GROUPS_NAMED, LIVE_CHUNK, LIVE_VECTORS, LIVE_VECTORS_OF_GROUPS } from './schema.ts';
import { dot, requireLittleEndian, storedBytes, storedComponents, unit } from './stored-form.ts';

/** An embedding space: the id that its manifest gives it, and the length of its vectors. */
export interface VectorSpace { readonly id: string; readonly dimensions: number }
/** A chunk of one text of a document: the document's key, the digest of that text, and the chunk's place in UTF-16
 *  units of the text. The digest is what binds a vector to the text it was made from. */
export interface ChunkRef { readonly key: string; readonly digest: string; readonly start: number; readonly length: number }
export interface ChunkVector { readonly chunk: ChunkRef; readonly vector: Float32Array }
/** A vector as it is stored: at unit length, each component a 2-byte float. */
export interface StoredVector { readonly id: number; readonly chunk: ChunkRef; readonly vector: Float32Array }
export interface VectorHit { readonly chunk: ChunkRef; readonly score: number }
export interface VectorCounts { readonly chunks: number; readonly withVector: number }
export interface VectorSpaceCount { readonly space: VectorSpace; readonly vectors: number }
/** A ranking of the live vectors after an id. `ranked`: how many vectors it weighed. `lastId`: the id of the last
 *  of them, or the id given where there was none. */
export interface RankedAfter { readonly hits: readonly VectorHit[]; readonly ranked: number; readonly lastId: number }

export interface Vectors {
  readonly space: VectorSpace;
  /** Chunks of the index that have no vector in this space, by key, then start. */
  missing(limit: number): readonly ChunkRef[];
  /** The chunks that `missing` would give after `after` in its order: those of a later key, and those of the same
   *  key at a later start. `after` is a chunk that `missing` or this call gave; it need not be a chunk any more. */
  missingAfter(after: ChunkRef, limit: number): readonly ChunkRef[];
  /** Stores one vector for each chunk named; all of them or none. A chunk is named with the digest of the text that
   *  was embedded: it is refused when the index holds another text under the key by now. */
  put(vectors: readonly ChunkVector[]): void;
  counts(scope: Scope): VectorCounts;
  /** The `k` chunks in scope nearest to `query` by cosine. Exact: every vector in scope is compared. */
  exact(query: Float32Array, k: number, scope: Scope): readonly VectorHit[];
  /** As `exact`, over no more than the first `limit` live vectors in scope with an id above `afterId`, ids
   *  ascending: what is newer than a saved graph. `limit` is a whole number from 1. */
  exactAfter(query: Float32Array, k: number, scope: Scope, afterId: number, limit: number): RankedAfter;
  /** The stored vectors of live chunks with an id above `afterId`, ids ascending: what a graph index is built from. */
  read(afterId: number, limit: number): readonly StoredVector[];
  /** Of `ids`, those that are still the vector of a chunk of the index. */
  live(ids: readonly number[]): ReadonlySet<number>;
  /** The stored vectors of live chunks whose id is among `ids`, ids ascending, each with its chunk. */
  stored(ids: readonly number[]): readonly StoredVector[];
}

/** The most vectors one `put` stores, and the most chunks or vectors one `missing` or `read` returns. */
export const MAX_VECTOR_BATCH = 1024;
export const MIN_NEAREST = 1;
export const MAX_NEAREST = 100;
/** How many vectors `exact` holds at a time. */
export const EXACT_PAGE_VECTORS = 1024;

const UTF8 = 'utf8';
const NO_QUERY_PLACE = 0;
const BEFORE_EVERY_ID = 0;
const NOT_FOUND = -1;
/** Row ids start at 1. */
const NO_SPACE_ROW = 0;

const SELECT_SPACE = 'SELECT id, dimensions FROM vector_space WHERE name = ?';
// The unary plus keeps SQLite from reading the vectors by an index of the space or the key: a page is read by id.
const OF_SPACE_AFTER = 'WHERE +v.space = ? AND v.id > ?';
const SCOPED_VECTORS = 'AND +v.key IN (SELECT value FROM json_each(?))';
// The unary plus keeps the vectors first, in the order of their ids: each is then asked for its document's group.
const GROUPED_VECTORS = `AND +d.document_group IN (${GROUPS_NAMED})`;
const IN_GROUPS = `AND d.document_group IN (${GROUPS_NAMED})`;
const VECTOR_COLUMNS = 'SELECT v.id AS id, v.key AS key, v.digest AS digest, v.start AS start, v.length AS length, v.value AS value';
const VECTOR_PAGE = 'ORDER BY v.id LIMIT ?';
const CHUNKS = 'FROM document d JOIN chunk c ON c.document = d.id';
const VECTOR_OF_CHUNK = 'vector v WHERE v.space = ? AND v.key = d.key AND v.start = c.start AND v.length = c.length AND v.digest = d.digest';

function blob(row: Row, column: string): Uint8Array {
  const value = row[column];
  if (!(value instanceof Uint8Array)) throw new TypeError(`column ${column} is not a blob`);
  return value;
}

function requireSpace(space: VectorSpace): void {
  const cause = unstorable(space.id);
  if (cause !== null) throw new VectorRefusal({ kind: 'space-not-storable', cause });
  if (!Number.isSafeInteger(space.dimensions) || space.dimensions < 1) throw new VectorRefusal({ kind: 'space-not-storable', cause: 'dimensions' });
}

/** The names that a scope's filter reads: the keys or the groups, as a JSON array. */
function namesOf(scope: Exclude<Scope, { readonly kind: 'all' }>): string {
  return scopeJson(scope.kind === 'keys' ? scope.keys : scope.groups);
}

function requireLimit(limit: number): void {
  if (!Number.isSafeInteger(limit) || limit < 1 || limit > MAX_VECTOR_BATCH) throw new VectorRefusal({ kind: 'limit-out-of-range', limit, minimum: 1, maximum: MAX_VECTOR_BATCH });
}

/** The order of keys in the store: by code point, which is the order of their UTF-8 bytes. */
function compareKeys(left: string, right: string): number {
  return Buffer.compare(Buffer.from(left, UTF8), Buffer.from(right, UTF8));
}

/** Whether `left` stands before `right` in an answer of `exact`: the higher score, then the key, then the start. */
function before(left: VectorHit, right: VectorHit): boolean {
  if (left.score !== right.score) return left.score > right.score;
  const keys = compareKeys(left.chunk.key, right.chunk.key);
  return keys !== 0 ? keys < 0 : left.chunk.start < right.chunk.start;
}

/** The vectors of `space` in `index`. A space that the index holds with another number of dimensions is refused. */
export function openVectors(index: SearchIndex, space: VectorSpace): Vectors {
  requireSpace(space);
  requireLittleEndian();
  const vectors = new StoredVectors(storeOf(index), { id: space.id, dimensions: space.dimensions });
  vectors.requireDimensions();
  return vectors;
}

/** The spaces that have had a vector put and were not dropped, by id, each with the number of its live vectors. */
export function vectorSpaces(index: SearchIndex): readonly VectorSpaceCount[] {
  const store = storeOf(index);
  return store.reading(() => store.database.prepare(`SELECT s.name AS name, s.dimensions AS dimensions, (SELECT count(*) ${LIVE_VECTORS} WHERE v.space = s.id) AS n FROM vector_space s ORDER BY s.name`).all()
    .map((row) => ({ space: { id: text(row, 'name'), dimensions: integer(row, 'dimensions') }, vectors: integer(row, 'n') })));
}

/** Removes the space of that id with every vector of it. An id that no space is held under removes nothing; an id
 *  that SQLite would not keep as it is names no space, and must not reach SQLite to be taken for another. */
export function dropVectorSpace(index: SearchIndex, spaceId: string): void {
  const store = storeOf(index);
  store.refuseInsideRead();
  if (unstorable(spaceId) !== null) return;
  store.writing(() => {
    store.database.prepare('DELETE FROM vector WHERE space IN (SELECT id FROM vector_space WHERE name = ?)').run(spaceId);
    store.database.prepare('DELETE FROM vector_space WHERE name = ?').run(spaceId);
  });
}

class StoredVectors implements Vectors {
  readonly space: VectorSpace;
  private readonly store: Store;
  private readonly selectSpace: StatementSync;
  private readonly insertSpace: StatementSync;
  private readonly selectChunk: StatementSync;
  private readonly deleteVector: StatementSync;
  private readonly insertVector: StatementSync;
  private readonly missingChunks: StatementSync;
  private readonly missingChunksAfter: StatementSync;
  private readonly countChunksAll: StatementSync;
  private readonly countChunksScoped: StatementSync;
  private readonly countChunksGrouped: StatementSync;
  private readonly countVectorsAll: StatementSync;
  private readonly countVectorsScoped: StatementSync;
  private readonly countVectorsGrouped: StatementSync;
  private readonly pageAll: StatementSync;
  private readonly pageScoped: StatementSync;
  private readonly pageGrouped: StatementSync;
  private readonly vectorsOfGroups: StatementSync;
  private readonly liveIds: StatementSync;
  private readonly storedOfIds: StatementSync;

  constructor(store: Store, space: VectorSpace) {
    this.space = space;
    this.store = store;
    const database = store.database;
    this.selectSpace = database.prepare(SELECT_SPACE);
    this.insertSpace = database.prepare('INSERT INTO vector_space(name, dimensions) VALUES(?, ?)');
    this.selectChunk = database.prepare(`SELECT c.id AS id ${CHUNKS} WHERE d.key = ? AND d.digest = ? AND c.start = ? AND c.length = ?`);
    this.deleteVector = database.prepare('DELETE FROM vector WHERE space = ? AND key = ? AND start = ? AND length = ?');
    this.insertVector = database.prepare('INSERT INTO vector(space, key, digest, start, length, value) VALUES(?, ?, ?, ?, ?, ?)');
    this.missingChunks = database.prepare(`SELECT d.key AS key, d.digest AS digest, c.start AS start, c.length AS length ${CHUNKS} WHERE NOT EXISTS (SELECT 1 FROM ${VECTOR_OF_CHUNK}) ORDER BY d.key, c.start LIMIT ?`);
    this.missingChunksAfter = database.prepare(`SELECT d.key AS key, d.digest AS digest, c.start AS start, c.length AS length ${CHUNKS} WHERE NOT EXISTS (SELECT 1 FROM ${VECTOR_OF_CHUNK}) AND d.key >= ? AND (d.key > ? OR c.start > ?) ORDER BY d.key, c.start LIMIT ?`);
    this.countChunksAll = database.prepare(`SELECT count(*) AS n ${CHUNKS} WHERE TRUE`);
    this.countChunksScoped = database.prepare(`SELECT count(*) AS n ${CHUNKS} WHERE TRUE ${IN_SCOPE}`);
    this.countChunksGrouped = database.prepare(`SELECT count(*) AS n ${CHUNKS} WHERE TRUE ${IN_GROUPS}`);
    this.countVectorsAll = database.prepare(`SELECT count(*) AS n ${CHUNKS} WHERE EXISTS (SELECT 1 FROM ${VECTOR_OF_CHUNK})`);
    this.countVectorsScoped = database.prepare(`SELECT count(*) AS n ${CHUNKS} WHERE EXISTS (SELECT 1 FROM ${VECTOR_OF_CHUNK}) ${IN_SCOPE}`);
    this.countVectorsGrouped = database.prepare(`SELECT count(*) AS n ${LIVE_VECTORS_OF_GROUPS}`);
    this.pageAll = database.prepare(`${VECTOR_COLUMNS} ${LIVE_VECTORS} ${OF_SPACE_AFTER} ${VECTOR_PAGE}`);
    this.pageScoped = database.prepare(`${VECTOR_COLUMNS} ${LIVE_VECTORS} ${OF_SPACE_AFTER} ${SCOPED_VECTORS} ${VECTOR_PAGE}`);
    this.pageGrouped = database.prepare(`${VECTOR_COLUMNS} ${LIVE_VECTORS} ${OF_SPACE_AFTER} ${GROUPED_VECTORS} ${VECTOR_PAGE}`);
    this.vectorsOfGroups = database.prepare(`${VECTOR_COLUMNS} ${LIVE_VECTORS_OF_GROUPS}`);
    this.liveIds = database.prepare(`SELECT v.id AS id FROM json_each(?) AS asked CROSS JOIN vector v ON v.id = asked.value ${LIVE_CHUNK} WHERE v.space = ?`);
    this.storedOfIds = database.prepare(`${VECTOR_COLUMNS} FROM json_each(?) AS asked CROSS JOIN vector v ON v.id = asked.value ${LIVE_CHUNK} WHERE v.space = ? ORDER BY v.id`);
  }

  /** Refuses a space that the index holds with another number of dimensions. */
  requireDimensions(): void {
    this.store.reading(() => this.heldSpace());
  }

  missing(limit: number): readonly ChunkRef[] {
    requireLimit(limit);
    return this.store.reading(() => this.missingChunks.all(this.spaceRow(), limit).map(chunkOf));
  }

  missingAfter(after: ChunkRef, limit: number): readonly ChunkRef[] {
    requireLimit(limit);
    // SQLite would take a key that it cannot keep as it is for another key, and the order with it.
    if (unstorable(after.key) !== null) throw new TypeError('the chunk to read on from has a key that no document of an index can have');
    return this.store.reading(() => this.missingChunksAfter.all(this.spaceRow(), after.key, after.key, after.start, limit).map(chunkOf));
  }

  put(vectors: readonly ChunkVector[]): void {
    this.store.refuseInsideRead();
    if (vectors.length > MAX_VECTOR_BATCH) throw new VectorRefusal({ kind: 'too-many-vectors', vectors: vectors.length, limit: MAX_VECTOR_BATCH });
    const stored = vectors.map((given, at) => ({ chunk: given.chunk, bytes: storedBytes(unit(given.vector, this.space.dimensions, at)) }));
    this.store.writing(() => {
      // Every chunk is looked up before the first vector is written: the caller's own transaction may go on after
      // a refusal. The digest is the caller's, of the text it embedded: the index must hold that text now.
      stored.forEach(({ chunk }, at) => {
        const nameable = unstorable(chunk.key) === null && unstorable(chunk.digest) === null;
        if (!nameable || this.selectChunk.get(chunk.key, chunk.digest, chunk.start, chunk.length) === undefined) throw new VectorRefusal({ kind: 'not-a-chunk', at, chunk });
      });
      const space = this.heldSpace() ?? Number(this.insertSpace.run(this.space.id, this.space.dimensions).lastInsertRowid);
      for (const { chunk, bytes } of stored) {
        // A new row, not a changed one: the id of the vector replaced must not come to mean another vector.
        this.deleteVector.run(space, chunk.key, chunk.start, chunk.length);
        this.insertVector.run(space, chunk.key, chunk.digest, chunk.start, chunk.length, bytes);
      }
    });
  }

  counts(scope: Scope): VectorCounts {
    return this.store.reading(() => {
      const space = this.spaceRow();
      if (scope.kind === 'all') return { chunks: count(this.countChunksAll.get()), withVector: count(this.countVectorsAll.get(space)) };
      const names = namesOf(scope);
      if (scope.kind === 'groups') return { chunks: count(this.countChunksGrouped.get(names)), withVector: count(this.countVectorsGrouped.get(space, names)) };
      return { chunks: count(this.countChunksScoped.get(names)), withVector: count(this.countVectorsScoped.get(space, names)) };
    });
  }

  exact(query: Float32Array, k: number, scope: Scope): readonly VectorHit[] {
    if (!Number.isSafeInteger(k) || k < MIN_NEAREST || k > MAX_NEAREST) throw new VectorRefusal({ kind: 'k-out-of-range', k, minimum: MIN_NEAREST, maximum: MAX_NEAREST });
    const direction = unit(query, this.space.dimensions, NO_QUERY_PLACE);
    return this.store.reading(() => {
      if (scope.kind !== 'groups') return this.rankedAfter(direction, k, scope, BEFORE_EVERY_ID, Number.MAX_SAFE_INTEGER).hits;
      // The vectors of groups are found from the groups, a row at a time: no vector of another group is read.
      const nearest: VectorHit[] = [];
      for (const row of this.vectorsOfGroups.iterate(this.spaceRow(), namesOf(scope))) this.weigh(nearest, k, direction, row);
      return nearest;
    });
  }

  exactAfter(query: Float32Array, k: number, scope: Scope, afterId: number, limit: number): RankedAfter {
    if (!Number.isSafeInteger(k) || k < MIN_NEAREST || k > MAX_NEAREST) throw new VectorRefusal({ kind: 'k-out-of-range', k, minimum: MIN_NEAREST, maximum: MAX_NEAREST });
    if (!Number.isSafeInteger(afterId)) throw new VectorRefusal({ kind: 'id-out-of-range', id: afterId });
    if (!Number.isSafeInteger(limit) || limit < 1) throw new VectorRefusal({ kind: 'limit-out-of-range', limit, minimum: 1, maximum: Number.MAX_SAFE_INTEGER });
    const direction = unit(query, this.space.dimensions, NO_QUERY_PLACE);
    return this.store.reading(() => this.rankedAfter(direction, k, scope, afterId, limit));
  }

  /** The `k` best of the first `limit` live vectors in scope after `after`, read in pages by ascending id. */
  private rankedAfter(direction: Float32Array, k: number, scope: Scope, after: number, limit: number): RankedAfter {
    const space = this.spaceRow();
    const names = scope.kind === 'all' ? null : namesOf(scope);
    const scoped = scope.kind === 'groups' ? this.pageGrouped : this.pageScoped;
    const nearest: VectorHit[] = [];
    let ranked = 0;
    for (let afterId = after; ;) {
      const size = Math.min(EXACT_PAGE_VECTORS, limit - ranked);
      const page = names === null ? this.pageAll.all(space, afterId, size) : scoped.all(space, afterId, names, size);
      for (const row of page) this.weigh(nearest, k, direction, row);
      ranked += page.length;
      const last = page[page.length - 1];
      if (last !== undefined) afterId = integer(last, 'id');
      if (page.length < size || ranked === limit) return { hits: nearest, ranked, lastId: afterId };
    }
  }

  /** Puts the vector of `row` in its place among the `k` best so far, where it is one of them. */
  private weigh(nearest: VectorHit[], k: number, direction: Float32Array, row: Row): void {
    const hit = { chunk: chunkOf(row), score: dot(direction, storedComponents(blob(row, 'value'), this.space.dimensions)) };
    const worst = nearest[nearest.length - 1];
    if (nearest.length === k && worst !== undefined && !before(hit, worst)) return;
    const place = nearest.findIndex((held) => before(hit, held));
    nearest.splice(place === NOT_FOUND ? nearest.length : place, 0, hit);
    if (nearest.length > k) nearest.pop();
  }

  read(afterId: number, limit: number): readonly StoredVector[] {
    if (!Number.isSafeInteger(afterId)) throw new VectorRefusal({ kind: 'id-out-of-range', id: afterId });
    requireLimit(limit);
    return this.store.reading(() => this.pageAll.all(this.spaceRow(), afterId, limit).map((row) => this.storedOf(row)));
  }

  live(ids: readonly number[]): ReadonlySet<number> {
    const wholeIds = ids.filter((id) => Number.isSafeInteger(id));
    return this.store.reading(() => new Set(this.liveIds.all(JSON.stringify(wholeIds), this.spaceRow()).map((row) => integer(row, 'id'))));
  }

  stored(ids: readonly number[]): readonly StoredVector[] {
    const wholeIds = [...new Set(ids.filter((id) => Number.isSafeInteger(id)))];
    if (wholeIds.length > MAX_VECTOR_BATCH) throw new VectorRefusal({ kind: 'too-many-vectors', vectors: wholeIds.length, limit: MAX_VECTOR_BATCH });
    return this.store.reading(() => this.storedOfIds.all(JSON.stringify(wholeIds), this.spaceRow()).map((row) => this.storedOf(row)));
  }

  private storedOf(row: Row): StoredVector {
    return { id: integer(row, 'id'), chunk: chunkOf(row), vector: Float32Array.from(storedComponents(blob(row, 'value'), this.space.dimensions)) };
  }

  /** The row of this space, or null while no vector was put in it; refuses one held with other dimensions. */
  private heldSpace(): number | null {
    const row = this.selectSpace.get(this.space.id);
    if (row === undefined) return null;
    const held = integer(row, 'dimensions');
    if (held !== this.space.dimensions) throw new VectorRefusal({ kind: 'space-of-other-dimensions', id: this.space.id, dimensions: this.space.dimensions, held });
    return integer(row, 'id');
  }

  /** The row of this space for a statement that reads: a space without a row has no vector, and no row has this id. */
  private spaceRow(): number {
    return this.heldSpace() ?? NO_SPACE_ROW;
  }
}

function chunkOf(row: Row): ChunkRef {
  return { key: text(row, 'key'), digest: text(row, 'digest'), start: integer(row, 'start'), length: integer(row, 'length') };
}

function count(row: Row | undefined): number {
  if (row === undefined) throw new Error('a count returned no row');
  return integer(row, 'n');
}
