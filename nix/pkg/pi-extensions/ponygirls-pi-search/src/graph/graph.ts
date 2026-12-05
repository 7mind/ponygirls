// The USearch graph over the stored vectors of one space. The vectors are in the store; the graph is derived from
// them and holds nothing of its own: its keys are vector ids, and every answer is checked against the table.
import { randomUUID } from 'node:crypto';
import { renameSync, rmSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { scopeJson, storeOf, type Scope, type SearchIndex } from '../search-index.ts';
import { VectorRefusal } from '../vectors/errors.ts';
import { unit } from '../vectors/stored-form.ts';
import { MAX_NEAREST, MAX_VECTOR_BATCH, MIN_NEAREST, type ChunkRef, type StoredVector, type VectorHit, type Vectors } from '../vectors/vectors.ts';
import { loadAddon, type AddonIndex, type GraphAddon } from './addon.ts';
import { VectorGraphRefusal } from './errors.ts';
import { GraphStore, NO_GENERATION, graphFileName, temporaryFileName } from './record.ts';
import {
  ADVANCE_PAGE_VECTORS, ASK_GROWTH, CHECK_BATCH_KEYS, GRAPH_CONNECTIVITY, GRAPH_EXPANSION_ADD, GRAPH_EXPANSION_SEARCH, GRAPH_FORM_VERSION, GRAPH_THREADS,
  SAVE_MIN_VECTORS, SAVE_SHARE, SCOPE_FIRST_ASK, SMALL_SCOPE_VECTORS, STALE_KEYS_SHARE,
} from './settings.ts';

/** A clock in milliseconds; only differences of its readings are used. */
export interface GraphClock { now(): number }
/** What a graph touches outside the store and the addon. */
export interface GraphDependencies { readonly clock: GraphClock }
/** How much one `advance` may do: it stops after `vectors` insertions, or when `milliseconds` have passed. */
export interface WorkBudget { readonly vectors: number; readonly milliseconds: number }

export interface Nearest {
  readonly hits: readonly VectorHit[];
  /** How many live vectors in scope were not considered because the graph does not hold them. */
  readonly lacking: number;
  readonly method: 'graph' | 'exact';
}

/** What `save` did. `superseded`: another graph recorded a file for the space since this one was opened. */
export type Saved =
  | { readonly kind: 'saved'; readonly generation: number; readonly keys: number }
  | { readonly kind: 'not-saved'; readonly reason: 'in-memory' | 'nothing-new' | 'below-threshold' | 'superseded' };

export interface VectorGraph {
  /** Adds to the graph the stored vectors it does not hold yet, in the order of their ids, until the budget ends.
   *  Returns how many live vectors of the space the graph still lacks. */
  advance(budget: WorkBudget): number;
  /** The `k` chunks in scope nearest to `query`, each a chunk of the index now with the score of its stored vector. */
  nearest(query: Float32Array, k: number, scope: Scope): Nearest;
  /** Of the `k` nearest by `Vectors.exact` for each query, the share that `nearest` returns: the graph measured. */
  agreement(queries: readonly Float32Array[], k: number): number;
  /** Writes the graph to its file when it holds enough more than the file, or when forced. */
  save(force: boolean): Saved;
  close(): void;
}

const EVERYWHERE: Scope = { kind: 'all' };
const NO_QUERY_PLACE = 0;
const BEFORE_EVERY_ID = 0;
const UTF8 = 'utf8';
/** The share that is reported when there was nothing to agree on. */
const FULL_AGREEMENT = 1;
/** No key can hold it, so it separates the parts of a chunk's name. */
const NAME_SEPARATOR = '\u0000';

/** Opens the graph of the space of `vectors` in `index`: from its file where the store names one that fits, empty
 *  otherwise. `vectors` must be vectors of `index`. Throws `VectorGraphUnavailable` where the addon cannot load. */
export function openVectorGraph(index: SearchIndex, vectors: Vectors, dependencies: GraphDependencies): VectorGraph {
  const store = new GraphStore(storeOf(index), vectors.space.id);
  if (store.inTransaction) throw new VectorGraphRefusal({ kind: 'in-transaction', operation: 'open' });
  return new UsearchVectorGraph(loadAddon(), store, vectors, dependencies.clock);
}

/** What a graph of these dimensions is built under; a file recorded under anything else is not loaded. */
function builtUnder(addon: GraphAddon, dimensions: number): string {
  return JSON.stringify({
    form: GRAPH_FORM_VERSION, metric: addon.MetricKind.IP, quantization: addon.ScalarKind.F16, dimensions,
    connectivity: GRAPH_CONNECTIVITY, expansionAdd: GRAPH_EXPANSION_ADD,
  });
}

/** The score of a stored vector for a query of unit length, as `Vectors.exact` gives it: the products of their
 *  components, added in the order of the components in double precision. */
function score(query: Float32Array, stored: Float32Array): number {
  let sum = 0;
  for (let component = 0; component < query.length; component++) sum += (query[component] as number) * (stored[component] as number);
  return sum;
}

/** The order of an answer, as `Vectors.exact` has it: the higher score, then the key by code point, then the start. */
function inOrder(left: VectorHit, right: VectorHit): number {
  if (left.score !== right.score) return right.score - left.score;
  const keys = Buffer.compare(Buffer.from(left.chunk.key, UTF8), Buffer.from(right.chunk.key, UTF8));
  return keys !== 0 ? keys : left.chunk.start - right.chunk.start;
}

function nameOf(chunk: ChunkRef): string {
  return [chunk.key, chunk.digest, chunk.start, chunk.length].join(NAME_SEPARATOR);
}

class UsearchVectorGraph implements VectorGraph {
  private readonly addon: GraphAddon;
  private readonly store: GraphStore;
  private readonly vectors: Vectors;
  private readonly clock: GraphClock;
  private readonly built: string;
  /** Null once closed. Its keys are the ids of vector rows of the space. */
  private graph: AddonIndex | null;
  /** Every vector row of the space with an id up to this one is in the graph or among `waiting`. */
  private frontier = BEFORE_EVERY_ID;
  /** Ids up to the frontier whose rows existed and were not live when last looked at: the graph does not hold them,
   *  and they are live again when their document is put again. */
  private readonly waiting = new Set<number>();
  /** The number of the space and the generation that this graph started from or last recorded. */
  private base: { readonly space: number | null; readonly generation: number };
  /** The keys of the file this graph was loaded from or last wrote. */
  private fileKeys = 0;
  /** How many vectors were added since the graph was loaded from or written to its file. */
  private unsaved = 0;
  private superseded = false;

  constructor(addon: GraphAddon, store: GraphStore, vectors: Vectors, clock: GraphClock) {
    this.addon = addon;
    this.store = store;
    this.vectors = vectors;
    this.clock = clock;
    this.built = builtUnder(addon, vectors.space.dimensions);
    this.graph = this.emptyGraph();
    this.base = this.store.reading(() => this.start());
    const directory = this.store.directory;
    if (directory !== null && this.store.unnamedFiles(directory).length > 0) this.store.writing(() => this.store.removeUnnamedFiles(directory));
  }

  advance(budget: WorkBudget): number {
    const graph = this.open();
    if (this.store.inTransaction) throw new VectorGraphRefusal({ kind: 'in-transaction', operation: 'advance' });
    if (!Number.isSafeInteger(budget.vectors) || budget.vectors < 1 || !(budget.milliseconds > 0)) {
      throw new VectorGraphRefusal({ kind: 'budget-out-of-range', vectors: budget.vectors, milliseconds: budget.milliseconds });
    }
    const started = this.clock.now();
    const liveAgain = this.store.reading(() => {
      this.forgetWaitingRowsThatAreGone();
      this.discardWhenStale(graph);
      return this.waiting.size === 0 ? [] : [...this.vectors.live([...this.waiting])].sort((left, right) => left - right);
    });
    let added = 0;
    for (let taken = 0; added < budget.vectors;) {
      const limit = Math.min(ADVANCE_PAGE_VECTORS, budget.vectors - added);
      // In the order of the ids: first the waiting vectors that are live again, then those after the frontier.
      const again = liveAgain.slice(taken, taken + limit);
      taken += again.length;
      const page = this.store.reading(() => (again.length > 0 ? { vectors: this.vectors.stored(again), notLive: [] } : this.afterFrontier(limit)));
      if (again.length === 0 && page.vectors.length === 0) break;
      let passed = 0;
      for (const vector of page.vectors) {
        if (added >= budget.vectors || this.clock.now() - started >= budget.milliseconds) return this.store.reading(() => this.lacking(EVERYWHERE, null));
        this.open().add(BigInt(vector.id), vector.vector, GRAPH_THREADS);
        this.waiting.delete(vector.id);
        // The rows that the frontier passes were not live: they wait, in case their documents are put again.
        for (; passed < page.notLive.length && (page.notLive[passed] as number) < vector.id; passed++) this.waiting.add(page.notLive[passed] as number);
        this.frontier = Math.max(this.frontier, vector.id);
        this.unsaved++;
        added++;
      }
    }
    return this.store.reading(() => this.lacking(EVERYWHERE, null));
  }

  nearest(query: Float32Array, k: number, scope: Scope): Nearest {
    const graph = this.open();
    if (!Number.isSafeInteger(k) || k < MIN_NEAREST || k > MAX_NEAREST) throw new VectorRefusal({ kind: 'k-out-of-range', k, minimum: MIN_NEAREST, maximum: MAX_NEAREST });
    const direction = unit(query, this.vectors.space.dimensions, NO_QUERY_PLACE);
    // Inside a transaction of the caller the table is the transaction's view, which may be taken back: the answer
    // is checked against it, and the graph is left as it is.
    const committed = !this.store.inTransaction;
    return this.store.reading(() => {
      const keys = scope.kind === 'all' ? null : scopeJson(scope.keys);
      const space = this.store.space();
      if (keys !== null && (space === null || this.store.liveInScope(space, keys, SMALL_SCOPE_VECTORS + 1) <= SMALL_SCOPE_VECTORS)) {
        return { hits: this.vectors.exact(query, k, scope), lacking: 0, method: 'exact' as const };
      }
      const hits: VectorHit[] = [];
      const notLive: number[] = [];
      const seen = new Set<number>();
      const held = graph.size();
      for (let ask = Math.min(held, scope.kind === 'all' ? k : Math.max(k, SCOPE_FIRST_ASK)); ask > 0;) {
        const found = Array.from(graph.search(direction, ask, GRAPH_THREADS).keys, Number);
        const unseen = found.filter((id) => !seen.has(id));
        for (let from = 0; from < unseen.length && hits.length < k; from += CHECK_BATCH_KEYS) {
          const ids = unseen.slice(from, from + CHECK_BATCH_KEYS);
          const live = new Map(this.vectors.stored(ids).map((stored) => [stored.id, stored]));
          for (const id of ids) {
            seen.add(id);
            const stored = live.get(id);
            if (stored === undefined) notLive.push(id);
            else if (scope.kind === 'all' || scope.keys.has(stored.chunk.key)) hits.push({ chunk: stored.chunk, score: score(direction, stored.vector) });
          }
        }
        if (hits.length >= k || found.length < ask || ask >= held) break;
        ask = Math.min(held, ask * ASK_GROWTH);
      }
      if (committed) this.takeOut(graph, space, notLive);
      return { hits: hits.sort(inOrder).slice(0, k), lacking: this.lacking(scope, keys), method: 'graph' as const };
    });
  }

  agreement(queries: readonly Float32Array[], k: number): number {
    let wanted = 0;
    let returned = 0;
    for (const query of queries) {
      const exact = this.vectors.exact(query, k, EVERYWHERE);
      const names = new Set(this.nearest(query, k, EVERYWHERE).hits.map((hit) => nameOf(hit.chunk)));
      wanted += exact.length;
      returned += exact.filter((hit) => names.has(nameOf(hit.chunk))).length;
    }
    return wanted === 0 ? FULL_AGREEMENT : returned / wanted;
  }

  save(force: boolean): Saved {
    const graph = this.open();
    if (this.store.inTransaction) throw new VectorGraphRefusal({ kind: 'in-transaction', operation: 'save' });
    const directory = this.store.directory;
    if (directory === null) return { kind: 'not-saved', reason: 'in-memory' };
    if (this.superseded) return { kind: 'not-saved', reason: 'superseded' };
    if (this.unsaved === 0) return { kind: 'not-saved', reason: 'nothing-new' };
    if (!force && (this.unsaved < SAVE_MIN_VECTORS || this.unsaved < SAVE_SHARE * this.fileKeys)) return { kind: 'not-saved', reason: 'below-threshold' };
    const space = this.store.reading(() => this.store.space());
    // A graph that holds a vector was built from rows of a space, and a space is not dropped and held again under
    // its number: with another number, or none, this graph is of a space that is gone.
    if (space === null || (this.base.space !== null && this.base.space !== space)) return this.lost();
    const generation = this.base.generation + 1;
    const temporary = join(directory, temporaryFileName(space, generation, randomUUID()));
    const file = join(directory, graphFileName(space, generation));
    const keys = graph.size();
    try {
      graph.save(temporary);
      const bytes = statSync(temporary).size;
      const recorded = this.store.writing(() => {
        if ((this.store.record(space)?.generation ?? NO_GENERATION) !== this.base.generation) return false;
        // The name of a generation is given inside the write transaction that records it, so two savers never
        // write the same name, and a graph file without a record is nobody's save under way.
        renameSync(temporary, file);
        try {
          this.store.writeRecord(space, { generation, lastId: this.frontier, keys, bytes, built: this.built });
          this.store.removeUnnamedFiles(directory);
        } catch (error) {
          rmSync(file, { force: true });
          throw error;
        }
        return true;
      });
      if (!recorded) return this.lost();
    } finally {
      rmSync(temporary, { force: true });
    }
    this.base = { space, generation };
    this.fileKeys = keys;
    this.unsaved = 0;
    return { kind: 'saved', generation, keys };
  }

  close(): void {
    this.graph = null;
  }

  private open(): AddonIndex {
    if (this.graph === null) throw new VectorGraphRefusal({ kind: 'closed' });
    return this.graph;
  }

  private emptyGraph(): AddonIndex {
    return new this.addon.Index({
      dimensions: this.vectors.space.dimensions, metric: this.addon.MetricKind.IP, quantization: this.addon.ScalarKind.F16,
      connectivity: GRAPH_CONNECTIVITY, expansion_add: GRAPH_EXPANSION_ADD, expansion_search: GRAPH_EXPANSION_SEARCH, multi: false,
    });
  }

  /** Takes the graph from the file that the store names, where there is one that fits; otherwise the graph stays
   *  empty and `advance` builds it. Returns what a save of this graph is compared against. */
  private start(): { readonly space: number | null; readonly generation: number } {
    const space = this.store.space();
    const record = space === null ? null : this.store.record(space);
    const directory = this.store.directory;
    if (space === null || record === null) return { space, generation: NO_GENERATION };
    const base = { space, generation: record.generation };
    if (directory === null || record.built !== this.built) return base;
    const file = join(directory, graphFileName(space, record.generation));
    // A file of another size is not the file that was recorded, and the addon is not given it: of a file that is
    // no graph it reads a number of vectors and makes room for them before it finds that out.
    if (statSync(file, { throwIfNoEntry: false })?.size !== record.bytes) return base;
    const loaded = this.emptyGraph();
    try {
      loaded.load(file);
    } catch {
      // A file that does not load is no cache: the graph is built from the table.
      return base;
    }
    // The addon takes the dimensions and the connectivity from the file, whatever the object was made with.
    if (loaded.size() !== record.keys || loaded.dimensions() !== this.vectors.space.dimensions || loaded.connectivity() !== GRAPH_CONNECTIVITY) return base;
    this.graph = loaded;
    this.frontier = record.lastId;
    this.fileKeys = record.keys;
    const existing = this.store.existingBetween(space, BEFORE_EVERY_ID, record.lastId);
    const held = loaded.contains(BigUint64Array.from(existing, BigInt));
    if (!Array.isArray(held)) throw new TypeError('the addon answered several keys with one value');
    existing.forEach((id, at) => { if (held[at] !== true) this.waiting.add(id); });
    return base;
  }

  /** The next `limit` live vectors after the frontier, and the ids of the rows among them that are not live. */
  private afterFrontier(limit: number): { readonly vectors: readonly StoredVector[]; readonly notLive: readonly number[] } {
    const space = this.store.space();
    const vectors = this.vectors.read(this.frontier, limit);
    const last = vectors[vectors.length - 1];
    if (space === null || last === undefined) return { vectors, notLive: [] };
    const live = new Set(vectors.map((vector) => vector.id));
    return { vectors, notLive: this.store.existingBetween(space, this.frontier, last.id).filter((id) => !live.has(id)) };
  }

  /** A waiting id whose row is gone never comes back. */
  private forgetWaitingRowsThatAreGone(): void {
    if (this.waiting.size === 0) return;
    const space = this.store.space();
    const stillThere = space === null ? new Set<number>() : this.store.existingOf(space, [...this.waiting]);
    for (const id of [...this.waiting]) if (!stillThere.has(id)) this.waiting.delete(id);
  }

  /** How many live vectors in scope the graph does not hold: those after the frontier, and those waiting that are
   *  live again. `keys`: the keys of a scope of keys as the scope filter reads them. */
  private lacking(scope: Scope, keys: string | null): number {
    const space = this.store.space();
    if (space === null) return 0;
    const above = keys === null ? this.store.liveAbove(space, this.frontier) : this.store.liveAboveInScope(space, this.frontier, keys);
    if (this.waiting.size === 0) return above;
    const liveAgain = [...this.vectors.live([...this.waiting])];
    if (scope.kind === 'all') return above + liveAgain.length;
    let inScope = 0;
    for (let from = 0; from < liveAgain.length; from += MAX_VECTOR_BATCH) {
      inScope += this.vectors.stored(liveAgain.slice(from, from + MAX_VECTOR_BATCH)).filter((stored) => scope.keys.has(stored.chunk.key)).length;
    }
    return above + inScope;
  }

  /** Takes keys whose vectors are not live out of the graph. A row that still exists waits: it is live again when
   *  its document is put again. `space`: null when the space is not held, and so has no row. */
  private takeOut(graph: AddonIndex, space: number | null, notLive: readonly number[]): void {
    if (notLive.length === 0) return;
    const stillThere = space === null ? new Set<number>() : this.store.existingOf(space, notLive);
    for (const id of notLive) {
      graph.remove(BigInt(id));
      if (stillThere.has(id)) this.waiting.add(id);
    }
  }

  /** Discards a graph of which too many keys belong to vector rows that are gone; `advance` builds it again. Every
   *  row up to the frontier is held or waits, so the rows that are neither gone nor waiting are the keys not gone. */
  private discardWhenStale(graph: AddonIndex): void {
    const held = graph.size();
    if (held === 0) return;
    const space = this.store.space();
    const heldRows = space === null ? 0 : this.store.existingUpTo(space, this.frontier) - this.waiting.size;
    if (held - heldRows <= STALE_KEYS_SHARE * held) return;
    this.graph = this.emptyGraph();
    this.frontier = BEFORE_EVERY_ID;
    this.waiting.clear();
    this.unsaved = 0;
  }

  private lost(): Saved {
    this.superseded = true;
    return { kind: 'not-saved', reason: 'superseded' };
  }
}
