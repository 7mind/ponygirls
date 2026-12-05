// Semantic and hybrid search over one index: an object that adopts the manifest of an embedding service, embeds
// the chunks of the index in the background in bounded steps, and answers by meaning from the graph over the
// stored vectors, alone or joined with the word ranking.
import { EmbeddingError, type EmbeddingFailure } from '../embedding/errors.ts';
import { manifestDocument, manifestId, type EmbeddingManifest } from '../embedding/manifest.ts';
import type { BoundEmbedder, EmbeddingService } from '../embedding/service.ts';
import { SearchRefusal } from '../errors.ts';
import { loadAddon } from '../graph/addon.ts';
import { openVectorGraph, type GraphDependencies, type VectorGraph, type WorkBudget } from '../graph/graph.ts';
import { MAX_PAGE_LIMIT, MIN_PAGE_LIMIT, storeOf, type Page, type Scope, type SearchIndex, type Store } from '../search-index.ts';
import { VectorRefusal } from '../vectors/errors.ts';
import { MIN_NEAREST, dropVectorSpace, openVectors, vectorSpaces, type ChunkRef, type ChunkVector, type VectorSpace, type Vectors } from '../vectors/vectors.ts';
import { MAX_QUERY_UNITS, wordExpression } from '../word-tokens.ts';
import { Adoptions } from './adoptions.ts';
import { DocumentTexts, type TextSource, type UnavailableDocument } from './documents.ts';
import { SemanticRefusal, type HoldReason, type SemanticRefusalReason } from './errors.ts';
import { joinedByReciprocalRank, type JoinedHit, type LegHit } from './fusion.ts';
import { BACKOFF_FIRST_MILLISECONDS, BACKOFF_MAX_MILLISECONDS, CHUNKS_PER_REQUEST, LEG_WINDOW, MISSING_PAGE_CHUNKS } from './settings.ts';

/** A clock in milliseconds since the epoch: the time of an adoption and the time of the next attempt are its readings. */
export interface SemanticClock { now(): number }
/** What a semantic search touches outside the index, the service and the text source: its clock, and what the
 *  graph needs (the clock that a step's budget is measured with; only differences of its readings are used). */
export interface SemanticDependencies { readonly clock: SemanticClock; readonly graph: GraphDependencies }

export interface SemanticParts {
  readonly index: SearchIndex;
  /** null: no embedding service is configured. */
  readonly service: EmbeddingService | null;
  readonly texts: TextSource;
  readonly dependencies: SemanticDependencies;
}

/** The manifest an object works under for its life. `adoptedAt`: when the index adopted it, which is earlier than
 *  this object where the index had adopted the same manifest before. */
export interface Adoption { readonly manifest: EmbeddingManifest; readonly space: VectorSpace; readonly adoptedAt: number }

export interface SemanticStatus {
  /** Whether an embedding service is configured. */
  readonly service: boolean;
  /** null until this object has learnt the service's manifest. */
  readonly adopted: Adoption | null;
  /** The chunks of the index. */
  readonly chunks: number;
  /** Of them, those that have a vector in the adopted space; 0 while nothing is adopted. */
  readonly withVector: number;
  /** Of those, the ones whose vector the graph holds. */
  readonly inGraph: number;
  /** The chunks without a vector whose document this object found unavailable: they are not embedded. */
  readonly unavailable: number;
  /** The failure of the last request of the background, where it failed; null after a success. */
  readonly lastFailure: EmbeddingFailure | null;
  /** The time before which the background makes no request; null where the last request did not fail. */
  readonly nextAttemptAt: number | null;
  /** null while this object does not hold. */
  readonly hold: HoldReason | null;
}

export interface StepReport {
  /** The chunks whose vectors this step stored. */
  readonly embedded: number;
  /** The chunks whose vectors this step made and did not store, because their document was replaced or removed
   *  meanwhile. */
  readonly superseded: number;
  /** Whether the caller's signal, or the closing of this object, ended the step: before it began, or before what
   *  its request came to was kept. Nothing was changed then. */
  readonly cancelled: boolean;
  /** Whether a further step has something to do, at once or from `nextAttemptAt` on. */
  readonly more: boolean;
  /** The time before which a step makes no request to the service; null where one may be made now. */
  readonly nextAttemptAt: number | null;
}

export interface RankedHit { readonly key: string; readonly start: number; readonly length: number; readonly score: number }

export interface RankedPage {
  readonly mode: 'semantic' | 'hybrid';
  /** The id of the space the vectors were ranked in. */
  readonly space: string;
  readonly hits: readonly RankedHit[];
  /** How many chunks were ranked, within the window of a leg; the page is of these. */
  readonly ranked: number;
  /** How many chunks in scope could not take part in the vector ranking: they have no vector in the adopted space,
   *  or the graph does not hold it yet. */
  readonly pending: number;
  /** Whether `pending` is above 0: the answer was made without those chunks. */
  readonly partial: boolean;
}

export interface SemanticSearch {
  /** What this object knows, without any request to the service. */
  status(): SemanticStatus;
  /** One bounded piece of background work. A failure of the service is recorded in the status, not thrown. */
  step(budget: WorkBudget, signal: AbortSignal): Promise<StepReport>;
  semantic(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage>;
  hybrid(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage>;
  close(): void;
}

const EVERYWHERE: Scope = { kind: 'all' };
const BLANK = /^\p{White_Space}*$/u;
const FIRST_PAGE_OFFSET = 0;
const BACKOFF_GROWTH = 2;

interface Bound {
  readonly adoption: Adoption;
  readonly embedder: BoundEmbedder;
  readonly vectors: Vectors;
  readonly graph: VectorGraph;
}

interface PlannedChunk { readonly chunk: ChunkRef; readonly text: string }
/** The chunks of one request, and what the pass over the chunks without a vector found on its way to them. Nothing
 *  of it is recorded before the step knows that it was not cancelled. */
interface Planned {
  readonly chunks: readonly PlannedChunk[];
  /** The documents that the pass found unavailable. */
  readonly unavailable: readonly UnavailableDocument[];
  /** The last chunk the pass has dealt with; null where it dealt with none. */
  readonly position: ChunkRef | null;
  /** Whether the pass came to the last chunk without a vector. */
  readonly ended: boolean;
}

type RequestOutcome =
  | { readonly kind: 'stored'; readonly embedded: number; readonly superseded: number }
  | { readonly kind: 'failed' | 'cancelled' | 'held' | 'refused' };

/** The time a step has spent working, without the time it waited for the service: a budget bounds the work that
 *  keeps the process from anything else. */
class Work {
  private readonly clock: GraphDependencies['clock'];
  private readonly budget: number;
  private spent = 0;
  /** The reading at which the work now running began; null while the step waits. */
  private since: number | null;

  constructor(clock: GraphDependencies['clock'], budget: number) {
    this.clock = clock;
    this.budget = budget;
    this.since = clock.now();
  }

  /** Runs `wait`, whose time is none of the work's. */
  async waiting<T>(wait: () => Promise<T>): Promise<T> {
    if (this.since !== null) this.spent += this.clock.now() - this.since;
    this.since = null;
    try {
      return await wait();
    } finally {
      this.since = this.clock.now();
    }
  }

  /** The milliseconds of the budget that are left. */
  left(): number {
    return this.budget - this.spent - (this.since === null ? 0 : this.clock.now() - this.since);
  }
}

function refuse(reason: SemanticRefusalReason): never {
  throw new SemanticRefusal(reason);
}

/** Opens the semantic search of `index`. It asks the service nothing and embeds nothing: `step` does. With a
 *  service it loads the USearch addon, and throws `VectorGraphUnavailable` where that cannot load. */
export function openSemanticSearch(parts: SemanticParts): SemanticSearch {
  const store = storeOf(parts.index);
  // A graph is opened when a manifest is adopted. Without the addon none ever can be: that is said here, at once.
  if (parts.service !== null) loadAddon();
  return new IndexSemanticSearch(parts, store);
}

class IndexSemanticSearch implements SemanticSearch {
  readonly #index: SearchIndex;
  readonly #store: Store;
  readonly #service: EmbeddingService | null;
  readonly #dependencies: SemanticDependencies;
  readonly #adoptions: Adoptions;
  readonly #documents: DocumentTexts;
  /** Aborted when this object begins to hold and when it is closed: every request of it that is out ends then,
   *  and one that was not sent yet is never sent. */
  readonly #halt = new AbortController();
  /** null until the service's manifest is learnt; then the same for the life of this object. */
  #bound: Bound | null = null;
  #hold: HoldReason | null = null;
  #closed = false;
  #stepping = false;
  /** The failed requests of the background in a row. */
  #failures = 0;
  #lastFailure: EmbeddingFailure | null = null;
  #notBefore: number | null = null;
  /** How far the pass over the chunks without a vector has come: the next step goes on after it. null: the next
   *  pass begins at the first one. */
  #cursor: ChunkRef | null = null;
  /** Whether the vectors of other spaces were removed, or there were none: it is done once. */
  #othersRemoved = false;

  constructor(parts: SemanticParts, store: Store) {
    this.#index = parts.index;
    this.#store = store;
    this.#service = parts.service;
    this.#dependencies = parts.dependencies;
    this.#adoptions = new Adoptions(store);
    this.#documents = new DocumentTexts(store, parts.texts);
  }

  status(): SemanticStatus {
    this.requireOpen();
    const bound = this.#bound;
    return this.#store.reading(() => {
      const state = { service: this.#service !== null, lastFailure: this.#lastFailure, nextAttemptAt: this.#notBefore, hold: this.#hold };
      const { chunks } = this.#index.counts();
      if (bound === null) return { ...state, adopted: null, chunks, withVector: 0, inGraph: 0, unavailable: 0 };
      const { withVector } = bound.vectors.counts(EVERYWHERE);
      return { ...state, adopted: bound.adoption, chunks, withVector, inGraph: withVector - this.graphLacks(bound), unavailable: this.unavailableChunks(bound) };
    });
  }

  async step(budget: WorkBudget, signal: AbortSignal): Promise<StepReport> {
    this.requireOpen();
    if (!Number.isSafeInteger(budget.vectors) || budget.vectors < 1 || !(budget.milliseconds > 0)) {
      refuse({ kind: 'budget-out-of-range', vectors: budget.vectors, milliseconds: budget.milliseconds });
    }
    // One request at a time: a second step would make a second one.
    if (this.#stepping) refuse({ kind: 'step-running' });
    const service = this.#service;
    const idle = service === null || this.#hold !== null;
    if (signal.aborted) return this.report(0, 0, true, !idle);
    if (service === null || idle) return this.report(0, 0, false, false);
    this.#stepping = true;
    try {
      return await this.stepped(service, budget, signal);
    } finally {
      this.#stepping = false;
    }
  }

  semantic(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage> {
    return this.searched('semantic', query, scope, page, signal);
  }

  hybrid(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage> {
    return this.searched('hybrid', query, scope, page, signal);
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

  private report(embedded: number, superseded: number, cancelled: boolean, more: boolean): StepReport {
    return { embedded, superseded, cancelled, more, nextAttemptAt: this.backingOff() ? this.#notBefore : null };
  }

  private backingOff(): boolean {
    return this.#notBefore !== null && this.#dependencies.clock.now() < this.#notBefore;
  }

  /** The signal of a request to the service: the caller's, and this object's own, which ends the request when
   *  the object begins to hold or is closed. */
  private requestSignal(signal: AbortSignal): AbortSignal {
    return AbortSignal.any([signal, this.#halt.signal]);
  }

  /** Whether the caller of a call has cancelled it, or the object was closed under it: nothing of the call is
   *  kept then, whatever its request came to. */
  private ended(signal: AbortSignal): boolean {
    return signal.aborted || this.#closed;
  }

  private held(reason: HoldReason): void {
    this.#hold = reason;
    this.#halt.abort();
  }

  /** The step: at most one request to the service, the manifest's or one of chunks; then the graph and the vectors
   *  of other spaces, which need no service. */
  private async stepped(service: EmbeddingService, budget: WorkBudget, signal: AbortSignal): Promise<StepReport> {
    const work = new Work(this.#dependencies.graph.clock, budget.milliseconds);
    let embedded = 0;
    let superseded = 0;
    // Whether the pass over the chunks without a vector came to its end and found none to embed.
    let passEnded = false;
    if (this.#bound === null) {
      if (this.backingOff()) return this.report(0, 0, false, true);
      const learnt = await work.waiting(() => this.learnt(service, signal));
      if (learnt !== 'adopted') return this.report(0, 0, learnt === 'cancelled', true);
    } else {
      if (this.supersededNow(this.#bound)) return this.report(0, 0, false, false);
      if (!this.backingOff()) {
        const bound = this.#bound;
        const planned = this.planned(bound, work);
        if (planned.chunks.length === 0) {
          // No request, so nothing can cancel what the pass found.
          this.#documents.record(planned.unavailable);
          this.#cursor = planned.ended ? null : planned.position;
          passEnded = planned.ended;
        } else {
          const outcome = await work.waiting(() => this.requested(bound, planned, signal));
          if (outcome.kind === 'cancelled') return this.report(0, 0, true, true);
          if (outcome.kind === 'held') return this.report(0, 0, false, false);
          if (outcome.kind === 'stored') ({ embedded, superseded } = outcome);
        }
      }
    }
    const bound = this.#bound;
    if (bound === null) throw new Error('a step went on without an adopted manifest');
    const left = work.left();
    const lacking = left > 0 ? bound.graph.advance({ vectors: budget.vectors, milliseconds: left }) : this.graphLacks(bound);
    const toEmbed = !(passEnded && this.nothingToEmbed(bound));
    return this.report(embedded, superseded, false, this.#hold === null && (toEmbed || lacking > 0));
  }

  /** Learns the service's manifest and adopts it for the life of this object. */
  private async learnt(service: EmbeddingService, signal: AbortSignal): Promise<'adopted' | 'failed' | 'cancelled'> {
    let embedder: BoundEmbedder;
    try {
      const manifest = await service.current(this.requestSignal(signal));
      // The answer may have come when the call was cancelled already: nothing is adopted then.
      if (this.ended(signal)) return 'cancelled';
      embedder = service.bound(manifest);
    } catch (error) {
      if (!(error instanceof EmbeddingError)) throw error;
      if (this.ended(signal) || error.reason.kind === 'cancelled') return 'cancelled';
      this.requestFailed(error.reason);
      return 'failed';
    }
    const manifest = embedder.manifest;
    const space: VectorSpace = { id: manifestId(manifest), dimensions: manifest.space.dimensions };
    const vectors = openVectors(this.#index, space);
    const graph = openVectorGraph(this.#index, vectors, this.#dependencies.graph);
    // Recorded last: an object that cannot open its vectors or its graph has adopted nothing.
    const recorded = this.#adoptions.adopt(space.id, manifestDocument(manifest), this.#dependencies.clock.now());
    this.#bound = { adoption: { manifest, space, adoptedAt: recorded.adoptedAt }, embedder, vectors, graph };
    this.requestSucceeded();
    return 'adopted';
  }

  /** A request of the background failed: the failure is kept for the status, and the next request waits. */
  private requestFailed(failure: EmbeddingFailure): void {
    this.#failures += 1;
    this.#lastFailure = failure;
    this.#notBefore = this.#dependencies.clock.now() + Math.min(BACKOFF_MAX_MILLISECONDS, BACKOFF_FIRST_MILLISECONDS * BACKOFF_GROWTH ** (this.#failures - 1));
  }

  private requestSucceeded(): void {
    this.#failures = 0;
    this.#lastFailure = null;
    this.#notBefore = null;
  }

  /** Whether the index has adopted another manifest than this object's since; this object holds then. */
  private supersededNow(bound: Bound): boolean {
    if (this.#hold !== null) return true;
    const last = this.#adoptions.last();
    if (last !== null && last.space === bound.adoption.space.id) return false;
    this.held({ kind: 'superseded', space: last === null ? null : last.space });
    return true;
  }

  /** The chunks of the next request: the first ones after the pass's place that have no vector and whose text is
   *  available, in the order of the store. Chunks of unavailable documents are passed over. The pass reads the
   *  store a page at a time and asks the source a document at a time, and begins neither once the budget is spent:
   *  the next step goes on where this one stopped. It records nothing. */
  private planned(bound: Bound, work: Work): Planned {
    const chunks: PlannedChunk[] = [];
    const unavailable = new Map<string, UnavailableDocument>();
    let position = this.#cursor;
    let ended = false;
    pass: while (work.left() > 0) {
      const page = position === null ? bound.vectors.missing(MISSING_PAGE_CHUNKS) : bound.vectors.missingAfter(position, MISSING_PAGE_CHUNKS);
      for (const chunk of page) {
        const passedOver = this.#documents.knownUnavailable(chunk) || unavailable.get(chunk.key)?.digest === chunk.digest;
        if (!passedOver) {
          if (!this.#documents.atHand(chunk) && work.left() <= 0) break pass;
          const read = this.#documents.read(chunk);
          if (read.kind === 'text') chunks.push({ chunk, text: read.text });
          else unavailable.set(chunk.key, { key: chunk.key, digest: chunk.digest, reason: read.reason });
        }
        position = chunk;
        if (chunks.length === CHUNKS_PER_REQUEST) break pass;
      }
      if (page.length < MISSING_PAGE_CHUNKS) {
        ended = true;
        break;
      }
    }
    return { chunks, unavailable: [...unavailable.values()], position, ended };
  }

  /** The one request of chunks of a step, and the storing of its vectors. One request holds as many of the chunks
   *  as the client's configuration lets it: the rest stays for the next step. */
  private async requested(bound: Bound, planned: Planned, signal: AbortSignal): Promise<RequestOutcome> {
    let made: Float32Array[];
    try {
      made = await bound.embedder.documentsInOneRequest(planned.chunks.map((chunk) => chunk.text), this.requestSignal(signal));
    } catch (error) {
      if (!(error instanceof EmbeddingError)) throw error;
      if (this.ended(signal)) return { kind: 'cancelled' };
      // The request was ended because this object began to hold while it was out.
      if (this.#hold !== null) return { kind: 'held' };
      const failure = error.reason;
      if (failure.kind === 'cancelled') return { kind: 'cancelled' };
      this.#documents.record(planned.unavailable);
      if (failure.kind === 'input' && failure.index !== null) {
        // The client refuses this text before it sends anything: no later request can hold it either.
        const refused = planned.chunks[failure.index];
        if (refused === undefined) throw new Error('the embedding client refused a text that it was not given');
        this.#documents.record([{ key: refused.chunk.key, digest: refused.chunk.digest, reason: 'refused' }]);
        return { kind: 'refused' };
      }
      if (failure.kind === 'stamp') {
        // The service answers under another identity than the adopted one.
        this.held({ kind: 'another-identity', stamp: failure.stamp });
        return { kind: 'held' };
      }
      this.requestFailed(failure);
      return { kind: 'failed' };
    }
    if (this.ended(signal)) return { kind: 'cancelled' };
    // A search held this object while the request was out: it replaces nothing any more.
    if (this.#hold !== null) return { kind: 'held' };
    const sent = planned.chunks.slice(0, made.length);
    if (made.length < 1 || sent.length !== made.length) throw new Error('the bound embedder gave no vector, or more vectors than it was given texts');
    const stored = this.stored(bound, sent.map(({ chunk }, at) => ({ chunk, vector: made[at] as Float32Array })));
    if (stored === null) return { kind: 'held' };
    this.#documents.record(planned.unavailable);
    this.requestSucceeded();
    // Where one request did not hold every chunk, the pass goes on after the last one it held. A pass that came
    // to the last chunk is over: the next one begins at the first chunk, and sees what was put meanwhile.
    const last = sent.at(-1);
    if (last !== undefined && sent.length < planned.chunks.length) this.#cursor = last.chunk;
    else this.#cursor = planned.ended ? null : planned.position;
    return { kind: 'stored', ...stored };
  }

  /** Stores the vectors, those of one document at a time: a document that was replaced or removed while its text
   *  was embedded loses its own vectors and no others. null, and nothing stored, where the index has adopted
   *  another manifest while the request was out: that is looked at in the transaction that stores. */
  private stored(bound: Bound, vectors: readonly ChunkVector[]): { readonly embedded: number; readonly superseded: number } | null {
    const documents: ChunkVector[][] = [];
    for (const vector of vectors) {
      const last = documents.at(-1);
      const first = last === undefined ? undefined : last[0];
      if (last !== undefined && first !== undefined && first.chunk.key === vector.chunk.key && first.chunk.digest === vector.chunk.digest) last.push(vector);
      else documents.push([vector]);
    }
    return this.#index.transaction(() => {
      if (this.supersededNow(bound)) return null;
      let embedded = 0;
      let superseded = 0;
      for (const ofDocument of documents) {
        try {
          bound.vectors.put(ofDocument);
          embedded += ofDocument.length;
        } catch (error) {
          if (!(error instanceof VectorRefusal && error.reason.kind === 'not-a-chunk')) throw error;
          superseded += ofDocument.length;
        }
      }
      return { embedded, superseded };
    });
  }

  /** Whether, in one state of the store, every chunk without a vector in the adopted space belongs to a document
   *  that is unavailable. Where that is so, the vectors of every other space are removed in the same transaction,
   *  once: the adopted space lacks no chunk that can be embedded, and nothing was put between the look and the
   *  removal. An object that the index has superseded removes nothing. */
  private nothingToEmbed(bound: Bound): boolean {
    return this.#index.transaction(() => {
      if (this.supersededNow(bound)) return true;
      const all = bound.vectors.counts(EVERYWHERE);
      if (all.chunks - all.withVector !== this.unavailableChunks(bound)) return false;
      if (!this.#othersRemoved) {
        for (const other of vectorSpaces(this.#index)) {
          if (other.space.id !== bound.adoption.space.id) dropVectorSpace(this.#index, other.space.id);
        }
        this.#othersRemoved = true;
      }
      return true;
    });
  }

  /** The chunks without a vector in the adopted space whose document was found unavailable and is still the
   *  document the index holds. */
  private unavailableChunks(bound: Bound): number {
    const keys = this.#documents.unavailableKeys((key) => this.#index.digestOf(key));
    if (keys.size === 0) return 0;
    const counts = bound.vectors.counts({ kind: 'keys', keys });
    return counts.chunks - counts.withVector;
  }

  /** How many live vectors of the adopted space the graph does not hold. A graph tells it with an answer, so it
   *  is asked for the one nearest to a vector that stands for nothing. */
  private graphLacks(bound: Bound): number {
    const probe = new Float32Array(bound.adoption.space.dimensions);
    probe[0] = 1;
    return bound.graph.nearest(probe, MIN_NEAREST, EVERYWHERE).lacking;
  }

  private async searched(mode: 'semantic' | 'hybrid', query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage> {
    this.requireOpen();
    if (signal.aborted) refuse({ kind: 'cancelled' });
    if (this.#service === null) refuse({ kind: 'not-configured' });
    const bound = this.#bound;
    if (bound !== null) this.refuseHeld(bound);
    if (this.#hold !== null) refuse({ kind: 'held', hold: this.#hold });
    if (bound === null) return refuse({ kind: 'not-adopted', failure: this.#lastFailure });
    if (query.length > MAX_QUERY_UNITS) refuse({ kind: 'query-too-long', units: query.length, limit: MAX_QUERY_UNITS });
    if (BLANK.test(query)) refuse({ kind: 'blank-query' });
    if (!Number.isSafeInteger(page.limit) || page.limit < MIN_PAGE_LIMIT || page.limit > MAX_PAGE_LIMIT) {
      refuse({ kind: 'limit-out-of-range', limit: page.limit, minimum: MIN_PAGE_LIMIT, maximum: MAX_PAGE_LIMIT });
    }
    if (!Number.isSafeInteger(page.offset) || page.offset < FIRST_PAGE_OFFSET) refuse({ kind: 'offset-out-of-range', offset: page.offset });
    if (page.offset + page.limit > LEG_WINDOW) refuse({ kind: 'beyond-window', offset: page.offset, limit: page.limit, window: LEG_WINDOW });
    // The word leg says what it refuses of a query before the query is sent anywhere.
    if (mode === 'hybrid') this.wordLeg(() => wordExpression(query));
    const direction = await this.queryVector(bound, query, signal);
    return this.#store.reading(() => {
      // A step may have held this object while the query was out, and another object may have adopted.
      this.refuseHeld(bound);
      const words = mode === 'hybrid' ? this.wordLeg(() => this.#index.words(query, scope, { limit: LEG_WINDOW, offset: FIRST_PAGE_OFFSET }).hits) : null;
      const counts = bound.vectors.counts(scope);
      // Only vectors that the graph holds are ranked, also in a scope of few keys: the rest is counted.
      const nearest = bound.graph.nearestHeld(direction, LEG_WINDOW, scope);
      const byVectors: JoinedHit[] = nearest.hits.map((hit) => ({ key: hit.chunk.key, start: hit.chunk.start, length: hit.chunk.length, score: hit.score }));
      const vectorLeg: readonly LegHit[] = byVectors;
      const ranked = words === null ? byVectors : joinedByReciprocalRank([words, vectorLeg]).slice(0, LEG_WINDOW);
      // An empty page has one meaning: nothing was ranked.
      if (page.offset > FIRST_PAGE_OFFSET && page.offset >= ranked.length) refuse({ kind: 'offset-beyond-ranked', offset: page.offset, ranked: ranked.length });
      const pending = counts.chunks - counts.withVector + nearest.lacking;
      return { mode, space: bound.adoption.space.id, hits: ranked.slice(page.offset, page.offset + page.limit), ranked: ranked.length, pending, partial: pending > 0 };
    });
  }

  /** Refuses a search of an object that holds, or that the index has superseded: no query of it is sent, and
   *  none is ranked. */
  private refuseHeld(bound: Bound): void {
    if (this.supersededNow(bound) && this.#hold !== null) refuse({ kind: 'held', hold: this.#hold });
  }

  /** The query as a vector of the adopted space: one request, whatever the background waits for. A call that was
   *  cancelled, or whose object was closed, ends so whatever its request came to, and changes nothing. */
  private async queryVector(bound: Bound, query: string, signal: AbortSignal): Promise<Float32Array> {
    let vector: Float32Array;
    try {
      vector = await bound.embedder.query(query, this.requestSignal(signal));
    } catch (error) {
      if (!(error instanceof EmbeddingError)) throw error;
      if (signal.aborted) return refuse({ kind: 'cancelled' });
      this.requireOpen();
      // The request was ended because this object began to hold while it was out.
      if (this.#hold !== null) return refuse({ kind: 'held', hold: this.#hold });
      const failure = error.reason;
      if (failure.kind === 'cancelled') return refuse({ kind: 'cancelled' });
      if (failure.kind === 'stamp') {
        this.held({ kind: 'another-identity', stamp: failure.stamp });
        return refuse({ kind: 'held', hold: { kind: 'another-identity', stamp: failure.stamp } });
      }
      return refuse({ kind: 'embedding-failed', failure });
    }
    if (signal.aborted) return refuse({ kind: 'cancelled' });
    this.requireOpen();
    return vector;
  }

  /** Runs a part of the word leg; what the word search refuses is the refusal of the hybrid search. */
  private wordLeg<T>(leg: () => T): T {
    try {
      return leg();
    } catch (error) {
      if (!(error instanceof SearchRefusal)) throw error;
      return refuse({ kind: 'words-refused', refusal: error.reason });
    }
  }
}
