// The USearch graph over the stored vectors of one space. The vectors are in the store; the graph is derived from
// them, lives in memory only and holds nothing of its own: its keys are vector ids, and every answer is checked
// against the table.
import { scopeJson, storeOf, type Scope, type SearchIndex } from '../search-index.ts';
import { VectorRefusal } from '../vectors/errors.ts';
import { unit } from '../vectors/stored-form.ts';
import { MAX_NEAREST, MIN_NEAREST, keysOf, type ChunkRef, type VectorHit, type Vectors } from '../vectors/vectors.ts';
import { loadAddon, type AddonIndex, type GraphAddon } from './addon.ts';
import { GraphCounts } from './counts.ts';
import { VectorGraphRefusal } from './errors.ts';
import {
  ADVANCE_PAGE_VECTORS, ASK_GROWTH, CHECK_BATCH_KEYS, GRAPH_CONNECTIVITY, GRAPH_EXPANSION_ADD, GRAPH_EXPANSION_SEARCH, GRAPH_THREADS,
  SCOPE_FIRST_ASK, SMALL_SCOPE_VECTORS, STALE_KEYS_SHARE,
} from './settings.ts';

/** A clock in milliseconds; only differences of its readings are used. */
export interface GraphClock { now(): number }
/** What a graph touches outside the store and the addon: the clock a budget is measured with. */
export interface GraphDependencies { readonly clock: GraphClock }
/** How much one `advance` may do: it stops after `vectors` insertions, or when `milliseconds` have passed. */
export interface WorkBudget { readonly vectors: number; readonly milliseconds: number }

export interface Nearest {
  readonly hits: readonly VectorHit[];
  /** How many live vectors in scope were not considered because the graph does not hold them. */
  readonly lacking: number;
  readonly method: 'graph' | 'exact';
}

export interface VectorGraph {
  /** Adds to the graph the stored vectors it does not hold yet, in the order of their ids, until the budget ends.
   *  Returns how many live vectors of the space the graph still lacks. */
  advance(budget: WorkBudget): number;
  /** The `k` chunks in scope nearest to `query`, each a chunk of the index now with the score of its stored vector. */
  nearest(query: Float32Array, k: number, scope: Scope): Nearest;
  /** As `nearest`, but no vector that the graph does not hold is ranked, also not in a scope of few keys: such a
   *  scope is ranked from the stored vectors only where the graph holds every one of them, and by the graph
   *  otherwise. `lacking` is then, under every scope, what the answer was made without. */
  nearestHeld(query: Float32Array, k: number, scope: Scope): Nearest;
  /** Of the `k` nearest by `Vectors.exact` for each query, the share that `nearest` returns: the graph measured. */
  agreement(queries: readonly Float32Array[], k: number): number;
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

/** Opens the graph of the space of `vectors` in `index`. It is empty: `advance` builds it from the table.
 *  `vectors` must be vectors of `index`. Throws `VectorGraphUnavailable` where the addon cannot load. */
export function openVectorGraph(index: SearchIndex, vectors: Vectors, dependencies: GraphDependencies): VectorGraph {
  const counts = new GraphCounts(storeOf(index), vectors.space);
  if (counts.inTransaction) throw new VectorGraphRefusal({ kind: 'in-transaction', operation: 'open' });
  counts.reading(() => counts.space());
  return new UsearchVectorGraph(loadAddon(), counts, vectors, dependencies.clock);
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
  private readonly counts: GraphCounts;
  private readonly vectors: Vectors;
  private readonly clock: GraphClock;
  /** Null once closed. Its keys are the ids of vectors of the space. */
  private graph: AddonIndex | null;
  /** The last id taken in. An id is live once, so every live vector that the graph does not hold has an id above
   *  it, and every live vector up to it is held. */
  private frontier = BEFORE_EVERY_ID;

  constructor(addon: GraphAddon, counts: GraphCounts, vectors: Vectors, clock: GraphClock) {
    this.addon = addon;
    this.counts = counts;
    this.vectors = vectors;
    this.clock = clock;
    this.graph = this.emptyGraph();
  }

  advance(budget: WorkBudget): number {
    const graph = this.open();
    if (this.counts.inTransaction) throw new VectorGraphRefusal({ kind: 'in-transaction', operation: 'advance' });
    if (!Number.isSafeInteger(budget.vectors) || budget.vectors < 1 || !(budget.milliseconds > 0)) {
      throw new VectorGraphRefusal({ kind: 'budget-out-of-range', vectors: budget.vectors, milliseconds: budget.milliseconds });
    }
    const started = this.clock.now();
    this.counts.reading(() => this.discardWhenStale(graph));
    for (let added = 0; added < budget.vectors;) {
      const page = this.vectors.read(this.frontier, Math.min(ADVANCE_PAGE_VECTORS, budget.vectors - added));
      if (page.length === 0) break;
      for (const vector of page) {
        if (this.clock.now() - started >= budget.milliseconds) return this.counts.reading(() => this.lacking(null));
        this.open().add(BigInt(vector.id), vector.vector, GRAPH_THREADS);
        this.frontier = vector.id;
        added++;
      }
    }
    return this.counts.reading(() => this.lacking(null));
  }

  nearest(query: Float32Array, k: number, scope: Scope): Nearest {
    return this.answered(query, k, scope, false);
  }

  nearestHeld(query: Float32Array, k: number, scope: Scope): Nearest {
    return this.answered(query, k, scope, true);
  }

  /** `heldOnly`: whether the answer may hold no vector that the graph does not hold. */
  private answered(query: Float32Array, k: number, scope: Scope, heldOnly: boolean): Nearest {
    const graph = this.open();
    if (!Number.isSafeInteger(k) || k < MIN_NEAREST || k > MAX_NEAREST) throw new VectorRefusal({ kind: 'k-out-of-range', k, minimum: MIN_NEAREST, maximum: MAX_NEAREST });
    const direction = unit(query, this.vectors.space.dimensions, NO_QUERY_PLACE);
    // Inside a transaction of the caller the table is the transaction's view, which may be taken back: the answer
    // is checked against it, and the graph is left as it is.
    const committed = !this.counts.inTransaction;
    return this.counts.reading(() => {
      const keys = scope.kind === 'all' ? null : scopeJson(keysOf(scope));
      const space = this.counts.space();
      const small = keys !== null && (space === null || this.counts.liveInScope(space, keys, SMALL_SCOPE_VECTORS + 1) <= SMALL_SCOPE_VECTORS);
      // The exact ranking reads every stored vector of the scope, those the graph has not taken in included.
      if (small && !(heldOnly && this.lacking(keys) > 0)) {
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
            else if (scope.kind === 'all' || keysOf(scope).has(stored.chunk.key)) hits.push({ chunk: stored.chunk, score: score(direction, stored.vector) });
          }
        }
        if (hits.length >= k || found.length < ask || ask >= held) break;
        ask = Math.min(held, ask * ASK_GROWTH);
      }
      // A vector that is not live is never live again under its id: its key leaves the graph.
      if (committed) for (const id of notLive) graph.remove(BigInt(id));
      return { hits: hits.sort(inOrder).slice(0, k), lacking: this.lacking(keys), method: 'graph' as const };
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

  /** How many live vectors, of the space or under `keys`, the graph does not hold: those after the last id taken
   *  in. `keys`: the keys of a scope of keys as the scope filter reads them. */
  private lacking(keys: string | null): number {
    const space = this.counts.space();
    return space === null ? 0 : this.counts.liveAbove(space, this.frontier, keys);
  }

  /** Discards a graph of which too many keys belong to vectors that are not live; `advance` builds it again from
   *  the first id. The keys of live vectors are the live vectors up to the last id taken in. */
  private discardWhenStale(graph: AddonIndex): void {
    const held = graph.size();
    if (held === 0) return;
    const space = this.counts.space();
    const live = space === null ? 0 : this.counts.liveUpTo(space, this.frontier);
    if (held - live <= STALE_KEYS_SHARE * held) return;
    this.graph = this.emptyGraph();
    this.frontier = BEFORE_EVERY_ID;
  }
}
