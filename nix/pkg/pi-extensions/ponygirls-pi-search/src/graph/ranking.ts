// What every graph over the stored vectors does with an answer of the addon, whether the graph was built in this
// process or mapped from a file: each key is looked up in the table before it is handed out.
import type { Scope } from '../search-index.ts';
import type { ChunkRef, VectorHit, Vectors } from '../vectors/vectors.ts';
import type { AddonIndex } from './addon.ts';
import { scopeNames, type GraphCounts, type ScopeNames } from './counts.ts';
import type { Nearest } from './graph.ts';
import { ASK_GROWTH, CHECK_BATCH_KEYS, GRAPH_THREADS, SCOPE_FIRST_ASK, SMALL_SCOPE_VECTORS, TAIL_EXACT_VECTORS } from './settings.ts';

const UTF8 = 'utf8';
/** No key can hold it, so it separates the parts of a chunk's name. */
const NAME_SEPARATOR = '\u0000';
const NO_IDS: ReadonlySet<number> = new Set();

/** The score of a stored vector for a query of unit length, as `Vectors.exact` gives it: the products of their
 *  components, added in the order of the components in double precision. */
function score(query: Float32Array, stored: Float32Array): number {
  let sum = 0;
  for (let component = 0; component < query.length; component++) sum += (query[component] as number) * (stored[component] as number);
  return sum;
}

/** The order of an answer, as `Vectors.exact` has it: the higher score, then the key by code point, then the start. */
export function inOrder(left: VectorHit, right: VectorHit): number {
  if (left.score !== right.score) return right.score - left.score;
  const keys = Buffer.compare(Buffer.from(left.chunk.key, UTF8), Buffer.from(right.chunk.key, UTF8));
  return keys !== 0 ? keys : left.chunk.start - right.chunk.start;
}

export function nameOf(chunk: ChunkRef): string {
  return [chunk.key, chunk.digest, chunk.start, chunk.length].join(NAME_SEPARATOR);
}

/** What a graph answered, checked: `hits` are chunks of the index now, in scope, each with the score of its own
 *  stored vector, in no order; `notLive` are the keys it returned that are the id of no live vector. */
export interface Asked { readonly hits: VectorHit[]; readonly notLive: readonly number[] }

/** Asks `graph` for the keys nearest to `direction` until `k` of them are live and in scope, or it has no more. A
 *  graph cannot filter: under a scope it is asked for more than `k`, and for `ASK_GROWTH` times as many while too
 *  few are left; the last question asks for every key it holds. `space`: the row of the space; null: it has no
 *  vector. `names`: the filter of `scope`. */
export function askedOfGraph(
  graph: AddonIndex, vectors: Vectors, counts: GraphCounts, space: number | null, direction: Float32Array, k: number, scope: Scope, names: ScopeNames | null,
): Asked {
  const hits: VectorHit[] = [];
  const notLive: number[] = [];
  const seen = new Set<number>();
  const held = graph.size();
  for (let ask = Math.min(held, scope.kind === 'all' ? k : Math.max(k, SCOPE_FIRST_ASK)); ask > 0;) {
    const found = Array.from(graph.search(direction, ask, GRAPH_THREADS).keys, Number);
    const unseen = found.filter((id) => !seen.has(id));
    for (let from = 0; from < unseen.length && hits.length < k; from += CHECK_BATCH_KEYS) {
      const ids = unseen.slice(from, from + CHECK_BATCH_KEYS);
      const live = new Map(vectors.stored(ids).map((stored) => [stored.id, stored]));
      const grouped = scope.kind !== 'groups' || names === null || space === null ? NO_IDS : counts.idsInGroups(space, ids, names.names);
      for (const id of ids) {
        seen.add(id);
        const stored = live.get(id);
        if (stored === undefined) notLive.push(id);
        else if (scope.kind === 'all' || (scope.kind === 'keys' ? scope.keys.has(stored.chunk.key) : grouped.has(id))) hits.push({ chunk: stored.chunk, score: score(direction, stored.vector) });
      }
    }
    if (hits.length >= k || found.length < ask || ask >= held) break;
    ask = Math.min(held, ask * ASK_GROWTH);
  }
  return { hits, notLive };
}

/** An answer from a graph and from the stored vectors that are newer than it, and the keys the graph returned
 *  that are the id of no live vector. */
export interface WithNewer { readonly nearest: Nearest; readonly notLive: readonly number[] }

/** The `k` chunks in scope nearest to `query`, whose unit form is `direction`: from `graph`, which holds every
 *  live vector up to the id `frontier` (null: there is no graph, and `frontier` is before every id), and from the
 *  first `TAIL_EXACT_VECTORS` live vectors in scope after `frontier`, ranked exactly. `lacking` is the live
 *  vectors in scope beyond those. A scope of few live vectors is ranked exactly as a whole. Its caller runs it in
 *  one state of the store. */
export function nearestWithNewer(
  graph: AddonIndex | null, frontier: number, vectors: Vectors, counts: GraphCounts, query: Float32Array, direction: Float32Array, k: number, scope: Scope,
): WithNewer {
  const names = scopeNames(scope);
  const space = counts.space();
  if (names !== null && (space === null || counts.liveInScope(space, names, SMALL_SCOPE_VECTORS + 1) <= SMALL_SCOPE_VECTORS)) {
    return { nearest: { hits: vectors.exact(query, k, scope), lacking: 0, method: 'exact' }, notLive: [] };
  }
  // An id is live once: every live vector that the graph does not hold has an id above its last one.
  const tail = vectors.exactAfter(query, k, scope, frontier, TAIL_EXACT_VECTORS);
  const lacking = space === null || tail.ranked < TAIL_EXACT_VECTORS ? 0 : counts.liveAbove(space, tail.lastId, names);
  if (graph === null) return { nearest: { hits: tail.hits, lacking, method: 'graph' }, notLive: [] };
  const asked = askedOfGraph(graph, vectors, counts, space, direction, k, scope, names);
  return { nearest: { hits: [...asked.hits, ...tail.hits].sort(inOrder).slice(0, k), lacking, method: 'graph' }, notLive: asked.notLive };
}
