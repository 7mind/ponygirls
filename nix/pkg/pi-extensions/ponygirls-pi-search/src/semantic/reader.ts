// The semantic search of a process that only reads: it answers by meaning from the graph that the one process
// that writes has saved, in the space that the index adopted last. It never steps, embeds a document or writes:
// its one request is the query's.
import { EmbeddingError, type EmbeddingFailure } from '../embedding/errors.ts';
import { manifestId, parseManifest } from '../embedding/manifest.ts';
import type { BoundEmbedder, EmbeddingService } from '../embedding/service.ts';
import { loadAddon } from '../graph/addon.ts';
import { openVectorGraphReader, type GraphReaderDependencies, type GraphReaderState, type VectorGraphReader } from '../graph/reader.ts';
import { storeOf, type Page, type Scope, type SearchIndex, type Store } from '../search-index.ts';
import { openVectors, type VectorSpace, type Vectors } from '../vectors/vectors.ts';
import { wordExpression } from '../word-tokens.ts';
import { lastAdoptionOf } from './adoptions.ts';
import type { HoldReason } from './errors.ts';
import { rankedPage, refuse, refuseUnanswerable, unembeddedChunks, wordLeg, type PageSources, type RankedPage } from './page.ts';
import type { Adoption } from './semantic.ts';

export interface SemanticReaderParts {
  readonly index: SearchIndex;
  /** null: no embedding service is configured. */
  readonly service: EmbeddingService | null;
  /** The directory that the one process that writes saves its graph to. Nothing is made or changed in it. */
  readonly graphDirectory: string;
  readonly dependencies: GraphReaderDependencies;
}

export interface SemanticReaderStatus {
  /** Whether an embedding service is configured. */
  readonly service: boolean;
  /** The manifest that the index adopted last, once this object is bound to it; null where the index has adopted
   *  none, where no service is configured, and where the service cannot be bound to it (`failure`). */
  readonly adopted: Adoption | null;
  /** Why the service cannot be bound to the manifest that the index adopted; null where it is, or none is adopted. */
  readonly failure: EmbeddingFailure | null;
  /** The chunks of the index. How many of them have no vector is not said here: it is dear (`unembedded`). */
  readonly chunks: number;
  /** What the saved graph holds and what an answer lacks; null while this object is bound to no space. */
  readonly graph: GraphReaderState | null;
  /** null while this object does not hold. */
  readonly hold: HoldReason | null;
}

export interface SemanticReader {
  /** What this object knows, without any request to the service. It looks at the store and maps the graph that
   *  the store names. It reads no chunk and no vector that the graph holds. */
  status(): SemanticReaderStatus;
  /** A page whose `pending` is what the ranking lacked of the stored vectors in scope (`Nearest.lacking`), and no
   *  more: the chunks in scope without a vector are not counted for it. */
  semantic(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage>;
  hybrid(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage>;
  /** The chunks in scope that have no vector in the adopted space: the part of `pending` that a page of this
   *  object leaves out, so that this number added to a page's `pending` is the `pending` of the other objects. It
   *  makes no request, and reads every chunk of the scope. Refused as a search is while this object is closed,
   *  has no service, holds, or is bound to no manifest. */
  unembedded(scope: Scope): number;
  close(): void;
}

interface Bound {
  readonly adoption: Adoption;
  readonly embedder: BoundEmbedder;
  readonly vectors: Vectors;
  readonly graph: VectorGraphReader;
}

/** Opens the semantic search of `index` for a process that reads. It asks the service nothing until a search.
 *  With a service it loads the USearch addon, and throws `VectorGraphUnavailable` where that cannot load. */
export function openSemanticReader(parts: SemanticReaderParts): SemanticReader {
  const store = storeOf(parts.index);
  if (parts.service !== null) loadAddon();
  return new IndexSemanticReader(parts, store);
}

class IndexSemanticReader implements SemanticReader {
  readonly #index: SearchIndex;
  readonly #store: Store;
  readonly #service: EmbeddingService | null;
  readonly #directory: string;
  readonly #dependencies: GraphReaderDependencies;
  /** Aborted when this object begins to hold and when it is closed: a query of it that is out ends then. */
  readonly #halt = new AbortController();
  /** null until the index has adopted a manifest that the service can be bound to; then the same for the life of
   *  this object. */
  #bound: Bound | null = null;
  #failure: EmbeddingFailure | null = null;
  #hold: HoldReason | null = null;
  #closed = false;

  constructor(parts: SemanticReaderParts, store: Store) {
    this.#index = parts.index;
    this.#store = store;
    this.#service = parts.service;
    this.#directory = parts.graphDirectory;
    this.#dependencies = parts.dependencies;
  }

  status(): SemanticReaderStatus {
    this.requireOpen();
    const bound = this.bound();
    // The graph looks at the store by itself, before the counts are read in one state of it.
    const graph = bound === null ? null : bound.graph.state();
    return this.#store.reading(() => {
      const state = { service: this.#service !== null, failure: this.#failure, hold: this.#hold };
      const { chunks } = this.#index.counts();
      return bound === null ? { ...state, adopted: null, chunks, graph: null } : { ...state, adopted: bound.adoption, chunks, graph };
    });
  }

  semantic(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage> {
    return this.searched('semantic', query, scope, page, signal);
  }

  hybrid(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage> {
    return this.searched('hybrid', query, scope, page, signal);
  }

  unembedded(scope: Scope): number {
    const bound = this.answering();
    return this.#store.reading(() => {
      this.refuseHeld(bound);
      return unembeddedChunks(bound.vectors, scope);
    });
  }

  close(): void {
    if (this.#closed) return;
    this.#closed = true;
    this.#halt.abort();
    if (this.#bound !== null) this.#bound.graph.close();
  }

  private requireOpen(): void {
    if (this.#closed) refuse({ kind: 'closed' });
  }

  private held(reason: HoldReason): void {
    this.#hold = reason;
    this.#halt.abort();
  }

  /** Binds this object to the manifest that the index adopted last, where it is bound to none yet: the index
   *  records the manifest's document, so the service is not asked what it serves. null where the index has adopted
   *  none, no service is configured, or the service refuses the manifest (`#failure` says why). */
  private bound(): Bound | null {
    if (this.#bound !== null || this.#service === null) return this.#bound;
    const last = lastAdoptionOf(this.#store);
    if (last === null) return null;
    let embedder: BoundEmbedder;
    try {
      embedder = this.#service.bound(parseManifest(last.manifest));
    } catch (error) {
      if (!(error instanceof EmbeddingError)) throw error;
      this.#failure = error.reason;
      return null;
    }
    const manifest = embedder.manifest;
    const space: VectorSpace = { id: manifestId(manifest), dimensions: manifest.space.dimensions };
    if (space.id !== last.space) throw new Error('the manifest that the index adopted is not the manifest of the space it names');
    const vectors = openVectors(this.#index, space);
    const graph = openVectorGraphReader(this.#index, vectors, this.#directory, this.#dependencies);
    this.#failure = null;
    this.#bound = { adoption: { manifest, space, adoptedAt: last.adoptedAt }, embedder, vectors, graph };
    return this.#bound;
  }

  /** Whether the index has adopted another manifest than this object's since; this object holds then. */
  private supersededNow(bound: Bound): boolean {
    if (this.#hold !== null) return true;
    const last = lastAdoptionOf(this.#store);
    if (last !== null && last.space === bound.adoption.space.id) return false;
    this.held({ kind: 'superseded', space: last === null ? null : last.space });
    return true;
  }

  private refuseHeld(bound: Bound): void {
    if (this.supersededNow(bound) && this.#hold !== null) refuse({ kind: 'held', hold: this.#hold });
  }

  /** What this object is bound to, or the refusal of an object that cannot answer: closed, without a service,
   *  holding, or bound to no manifest. */
  private answering(): Bound {
    this.requireOpen();
    if (this.#service === null) refuse({ kind: 'not-configured' });
    const bound = this.bound();
    if (bound !== null) this.refuseHeld(bound);
    if (this.#hold !== null) refuse({ kind: 'held', hold: this.#hold });
    if (bound === null) return refuse({ kind: 'not-adopted', failure: this.#failure });
    return bound;
  }

  private async searched(mode: 'semantic' | 'hybrid', query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage> {
    this.requireOpen();
    if (signal.aborted) refuse({ kind: 'cancelled' });
    const bound = this.answering();
    refuseUnanswerable(query, page);
    // The word leg says what it refuses of a query before the query is sent anywhere.
    if (mode === 'hybrid') wordLeg(() => wordExpression(query));
    const direction = await this.queryVector(bound, query, signal);
    // Outside the state that the page is read in, the graph finds the file that a writer named a moment ago.
    bound.graph.look();
    return this.#store.reading(() => {
      // The index may have adopted another manifest while the query was out.
      this.refuseHeld(bound);
      // The chunks without a vector are not counted for a page: that count reads every chunk of the scope.
      const sources: PageSources = { index: this.#index, vectors: bound.vectors, nearest: (vector, k, within) => bound.graph.nearest(vector, k, within), unembedded: () => 0 };
      return rankedPage(mode, sources, query, direction, scope, page);
    });
  }

  /** The query as a vector of the adopted space: one request. A call that was cancelled, or whose object was
   *  closed, ends so whatever its request came to. */
  private async queryVector(bound: Bound, query: string, signal: AbortSignal): Promise<Float32Array> {
    let vector: Float32Array;
    try {
      vector = await bound.embedder.query(query, AbortSignal.any([signal, this.#halt.signal]));
    } catch (error) {
      if (!(error instanceof EmbeddingError)) throw error;
      if (signal.aborted) return refuse({ kind: 'cancelled' });
      this.requireOpen();
      if (this.#hold !== null) return refuse({ kind: 'held', hold: this.#hold });
      const failure = error.reason;
      if (failure.kind === 'cancelled') return refuse({ kind: 'cancelled' });
      if (failure.kind === 'stamp') {
        // The service answers under another identity than the adopted one.
        this.held({ kind: 'another-identity', stamp: failure.stamp });
        return refuse({ kind: 'held', hold: { kind: 'another-identity', stamp: failure.stamp } });
      }
      return refuse({ kind: 'embedding-failed', failure });
    }
    if (signal.aborted) return refuse({ kind: 'cancelled' });
    this.requireOpen();
    return vector;
  }
}
