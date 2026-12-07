// What a search by meaning does with a query once it knows its space: what it refuses of a query and a page, and
// the page it makes of the two legs. The object that embeds and the object that only reads answer with it.
import { SearchRefusal } from '../errors.ts';
import type { Nearest } from '../graph/graph.ts';
import { MAX_PAGE_LIMIT, MIN_PAGE_LIMIT, type Page, type Scope, type SearchIndex } from '../search-index.ts';
import type { Vectors } from '../vectors/vectors.ts';
import { MAX_QUERY_UNITS } from '../word-tokens.ts';
import { SemanticRefusal, type SemanticRefusalReason } from './errors.ts';
import { joinedByReciprocalRank, type JoinedHit, type LegHit } from './fusion.ts';
import { LEG_WINDOW } from './settings.ts';

export interface RankedHit { readonly key: string; readonly start: number; readonly length: number; readonly score: number }

export interface RankedPage {
  readonly mode: 'semantic' | 'hybrid';
  /** The id of the space the vectors were ranked in. */
  readonly space: string;
  readonly hits: readonly RankedHit[];
  /** How many chunks were ranked, within the window of a leg; the page is of these. */
  readonly ranked: number;
  /** How many chunks in scope could not take part in the vector ranking: they have no vector in the adopted space,
   *  or the graph does not hold it yet. On a page of a `SemanticReader` it is the second part alone, the stored
   *  vectors in scope that its ranking lacked: the chunks without a vector are asked of it apart (`unembedded`). */
  readonly pending: number;
  /** Whether `pending` is above 0: the answer was made without those chunks. */
  readonly partial: boolean;
}

const BLANK = /^\p{White_Space}*$/u;
export const FIRST_PAGE_OFFSET = 0;

export function refuse(reason: SemanticRefusalReason): never {
  throw new SemanticRefusal(reason);
}

/** Refuses a query and a page that no search answers, before the query is sent anywhere. */
export function refuseUnanswerable(query: string, page: Page): void {
  if (query.length > MAX_QUERY_UNITS) refuse({ kind: 'query-too-long', units: query.length, limit: MAX_QUERY_UNITS });
  if (BLANK.test(query)) refuse({ kind: 'blank-query' });
  if (!Number.isSafeInteger(page.limit) || page.limit < MIN_PAGE_LIMIT || page.limit > MAX_PAGE_LIMIT) {
    refuse({ kind: 'limit-out-of-range', limit: page.limit, minimum: MIN_PAGE_LIMIT, maximum: MAX_PAGE_LIMIT });
  }
  if (!Number.isSafeInteger(page.offset) || page.offset < FIRST_PAGE_OFFSET) refuse({ kind: 'offset-out-of-range', offset: page.offset });
  if (page.offset + page.limit > LEG_WINDOW) refuse({ kind: 'beyond-window', offset: page.offset, limit: page.limit, window: LEG_WINDOW });
}

/** Runs a part of the word leg; what the word search refuses is the refusal of the hybrid search. */
export function wordLeg<T>(leg: () => T): T {
  try {
    return leg();
  } catch (error) {
    if (!(error instanceof SearchRefusal)) throw error;
    return refuse({ kind: 'words-refused', refusal: error.reason });
  }
}

/** What a page is made from: the index, the vectors of the adopted space, the question to the graph, and how many
 *  chunks in scope the page counts as pending because they have no vector. */
export interface PageSources {
  readonly index: SearchIndex;
  readonly vectors: Vectors;
  nearest(direction: Float32Array, k: number, scope: Scope): Nearest;
  unembedded(scope: Scope): number;
}

/** The chunks in scope that have no vector in the space of `vectors`. It reads every chunk of the scope. */
export function unembeddedChunks(vectors: Vectors, scope: Scope): number {
  const counts = vectors.counts(scope);
  return counts.chunks - counts.withVector;
}

/** The page of a search whose query is `direction` in the adopted space. Its caller runs it in one state of the
 *  store. */
export function rankedPage(mode: 'semantic' | 'hybrid', sources: PageSources, query: string, direction: Float32Array, scope: Scope, page: Page): RankedPage {
  const words = mode === 'hybrid' ? wordLeg(() => sources.index.words(query, scope, { limit: LEG_WINDOW, offset: FIRST_PAGE_OFFSET }).hits) : null;
  const unembedded = sources.unembedded(scope);
  const nearest = sources.nearest(direction, LEG_WINDOW, scope);
  const byVectors: JoinedHit[] = nearest.hits.map((hit) => ({ key: hit.chunk.key, start: hit.chunk.start, length: hit.chunk.length, score: hit.score }));
  const vectorLeg: readonly LegHit[] = byVectors;
  const ranked = words === null ? byVectors : joinedByReciprocalRank([words, vectorLeg]).slice(0, LEG_WINDOW);
  // An empty page has one meaning: nothing was ranked.
  if (page.offset > FIRST_PAGE_OFFSET && page.offset >= ranked.length) refuse({ kind: 'offset-beyond-ranked', offset: page.offset, ranked: ranked.length });
  const pending = unembedded + nearest.lacking;
  return { mode, space: sources.vectors.space.id, hits: ranked.slice(page.offset, page.offset + page.limit), ranked: ranked.length, pending, partial: pending > 0 };
}
