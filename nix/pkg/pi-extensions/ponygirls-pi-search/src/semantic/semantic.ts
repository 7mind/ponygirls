// Semantic and hybrid search over one index: an object that adopts the manifest of an embedding service, embeds
// the chunks of the index in the background in bounded steps, and answers by meaning from the graph over the
// stored vectors, alone or joined with the word ranking. Its graph is its own, built in memory, or the one of the
// one process that writes: saved to a directory, for the objects that only read (`reader.ts`).
import { EmbeddingError, type EmbeddingFailure } from '../embedding/errors.ts';
import { manifestDocument, manifestId, type EmbeddingManifest } from '../embedding/manifest.ts';
import type { BoundEmbedder, EmbeddingService } from '../embedding/service.ts';
import { loadAddon } from '../graph/addon.ts';
import type { GraphFiles } from '../graph/files.ts';
import { openVectorGraph, openVectorGraphWriter, type GraphDependencies, type GraphWriterState, type VectorGraph, type VectorGraphWriter, type WorkBudget } from '../graph/graph.ts';
import type { SavedGraph } from '../graph/saved.ts';
import { storeOf, type Page, type Scope, type SearchIndex, type Store } from '../search-index.ts';
import { VectorRefusal } from '../vectors/errors.ts';
import { MIN_NEAREST, dropVectorSpace, openVectors, vectorSpaces, type ChunkRef, type ChunkVector, type VectorSpace, type Vectors } from '../vectors/vectors.ts';
import { wordExpression } from '../word-tokens.ts';
import { Adoptions } from './adoptions.ts';
import { DocumentTexts, type TextSource } from './documents.ts';
import type { HoldReason } from './errors.ts';
import { rankedPage, refuse, refuseUnanswerable, unembeddedChunks, wordLeg, type PageSources, type RankedPage } from './page.ts';
import { BACKOFF_FIRST_MILLISECONDS, BACKOFF_MAX_MILLISECONDS, CHUNKS_PER_REQUEST, MISSING_PAGE_CHUNKS } from './settings.ts';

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
  /** What this step saw. false: it found no chunk to embed and nothing for the graph to take in (or the object has
   *  no service, or holds). It is no promise about a later moment: another process, or a later `put`, adds work
   *  at any time, so a consumer goes on calling `step` at its own pace for as long as the object is open. */
  readonly more: boolean;
  /** The time before which a step makes no request to the service; null where one may be made now. */
  readonly nextAttemptAt: number | null;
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

/** When the one process that writes saves its graph of its own accord: once the graph has taken in `afterVectors`
 *  vectors since it was saved or resumed, and not before `intervalMilliseconds` have passed since its last save. */
export interface GraphSavePolicy { readonly afterVectors: number; readonly intervalMilliseconds: number }

/** What the object of the one process that writes touches besides what every object does: the file system of the
 *  files of its graph. */
export interface SemanticWriterDependencies extends SemanticDependencies { readonly files: GraphFiles }

export interface SemanticWriterParts {
  readonly index: SearchIndex;
  readonly service: EmbeddingService | null;
  readonly texts: TextSource;
  /** The directory of the saved graph: created where there is none, and held to the privacy of an index's. */
  readonly graphDirectory: string;
  readonly save: GraphSavePolicy;
  readonly dependencies: SemanticWriterDependencies;
}

export interface SemanticWriterStatus extends SemanticStatus {
  /** What the writer's graph knows of its saved one; null until a manifest is adopted. */
  readonly graph: GraphWriterState | null;
}

/** The semantic search of the one process that writes an index's graph to a directory. It is a `SemanticSearch`
 *  whose steps also save the graph when that is due. */
export interface SemanticWriter extends SemanticSearch {
  status(): SemanticWriterStatus;
  /** Saves the graph now, whatever the policy says. null: nothing was written, because no manifest is adopted yet,
   *  or for a reason of `VectorGraphWriter.save` (the graph is being built again, or was discarded just now for its
   *  keys that are not live, or the store holds no vector of the adopted space). */
  save(): SavedGraph | null;
}

const EVERYWHERE: Scope = { kind: 'all' };
const BACKOFF_GROWTH = 2;

/** Where the graph of the one process that writes is saved, and when. */
interface Saving { readonly directory: string; readonly policy: GraphSavePolicy; readonly files: GraphFiles }

interface Bound {
  readonly adoption: Adoption;
  readonly embedder: BoundEmbedder;
  readonly vectors: Vectors;
  readonly graph: VectorGraph;
  /** The same graph where it is one that is saved; null for a graph of this object's own. */
  readonly writer: VectorGraphWriter | null;
}

interface PlannedChunk { readonly chunk: ChunkRef; readonly text: string }
/** The chunks of one request, and how far the pass over the chunks without a vector has come with them. */
interface Planned {
  readonly chunks: readonly PlannedChunk[];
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

/** Opens the semantic search of `index`. It asks the service nothing and embeds nothing: `step` does. With a
 *  service it loads the USearch addon, and throws `VectorGraphUnavailable` where that cannot load. */
export function openSemanticSearch(parts: SemanticParts): SemanticSearch {
  const store = storeOf(parts.index);
  // A graph is opened when a manifest is adopted. Without the addon none ever can be: that is said here, at once.
  if (parts.service !== null) loadAddon();
  return new IndexSemanticSearch(parts, store, null);
}

/** Opens the semantic search of `index` for the one process that writes its graph to `graphDirectory`: the graph
 *  is resumed from what was saved there when a manifest is adopted, and saved by the steps when the policy says
 *  so. The caller guarantees that an index has one such object at a time. */
export function openSemanticWriter(parts: SemanticWriterParts): SemanticWriter {
  const store = storeOf(parts.index);
  const { afterVectors, intervalMilliseconds } = parts.save;
  if (!Number.isSafeInteger(afterVectors) || afterVectors < 1 || !(intervalMilliseconds >= 0)) refuse({ kind: 'save-policy-out-of-range', afterVectors, intervalMilliseconds });
  if (parts.service !== null) loadAddon();
  const search = new IndexSemanticSearch(parts, store, { directory: parts.graphDirectory, policy: parts.save, files: parts.dependencies.files });
  return {
    status: () => search.writerStatus(),
    step: (budget, signal) => search.step(budget, signal),
    semantic: (query, scope, page, signal) => search.semantic(query, scope, page, signal),
    hybrid: (query, scope, page, signal) => search.hybrid(query, scope, page, signal),
    save: () => search.save(),
    close: () => search.close(),
  };
}

class IndexSemanticSearch implements SemanticSearch {
  readonly #index: SearchIndex;
  readonly #store: Store;
  readonly #service: EmbeddingService | null;
  readonly #dependencies: SemanticDependencies;
  readonly #adoptions: Adoptions;
  readonly #documents: DocumentTexts;
  /** null: the graph is this object's own, and is not saved. */
  readonly #saving: Saving | null;
  /** The reading of the graph's clock at this object's last save; null before it. */
  #savedAt: number | null = null;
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

  constructor(parts: SemanticParts, store: Store, saving: Saving | null) {
    this.#index = parts.index;
    this.#store = store;
    this.#service = parts.service;
    this.#dependencies = parts.dependencies;
    this.#adoptions = new Adoptions(store);
    this.#documents = new DocumentTexts(store, parts.texts);
    this.#saving = saving;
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

  writerStatus(): SemanticWriterStatus {
    const status = this.status();
    const writer = this.#bound === null ? null : this.#bound.writer;
    return { ...status, graph: writer === null ? null : writer.state() };
  }

  save(): SavedGraph | null {
    this.requireOpen();
    const writer = this.#bound === null ? null : this.#bound.writer;
    return writer === null ? null : this.saved(writer);
  }

  private saved(writer: VectorGraphWriter): SavedGraph | null {
    const saved = writer.save();
    this.#savedAt = this.#dependencies.graph.clock.now();
    return saved;
  }

  /** Saves the graph where the policy says that it is due. A graph that is being built again holds less than the
   *  saved one, and is not saved in its place. Returns whether a save was due and wrote nothing: the graph was
   *  discarded for its keys that are not live, and is to be built again. */
  private dueSaveDiscarded(writer: VectorGraphWriter, policy: GraphSavePolicy): boolean {
    const state = writer.state();
    if (state.behind || state.unsaved < policy.afterVectors) return false;
    if (this.#savedAt !== null && this.#dependencies.graph.clock.now() - this.#savedAt < policy.intervalMilliseconds) return false;
    return this.saved(writer) === null;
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
    // The graph has its turn in every step: where the time is spent before it, it gets the time of the budget anew.
    const lacking = bound.graph.advance({ vectors: budget.vectors, milliseconds: left > 0 ? left : budget.milliseconds });
    const toBuild = bound.writer !== null && this.#saving !== null && this.dueSaveDiscarded(bound.writer, this.#saving.policy);
    // What the step saw: whether its pass found a chunk to embed, or stopped before the last one.
    let toEmbed = !passEnded;
    // The proof that the adopted space lacks nothing is not begun once the budget is spent.
    if (passEnded && !this.#othersRemoved && work.left() > 0) toEmbed = !this.otherSpacesRemoved(bound);
    return this.report(embedded, superseded, false, this.#hold === null && (toEmbed || lacking > 0 || toBuild));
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
    const saving = this.#saving;
    const writer = saving === null ? null : openVectorGraphWriter(this.#index, vectors, saving.directory, { clock: this.#dependencies.graph.clock, files: saving.files });
    const graph = writer ?? openVectorGraph(this.#index, vectors, this.#dependencies.graph);
    // Recorded last: an object that cannot open its vectors or its graph has adopted nothing.
    const recorded = this.#adoptions.adopt(space.id, manifestDocument(manifest), this.#dependencies.clock.now());
    this.#bound = { adoption: { manifest, space, adoptedAt: recorded.adoptedAt }, embedder, vectors, graph, writer };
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
   *  the next step goes on where this one stopped. A pass that has read a page deals with its first chunk whatever
   *  the budget, so no step stops where it began. */
  private planned(bound: Bound, work: Work): Planned {
    const chunks: PlannedChunk[] = [];
    let position = this.#cursor;
    let ended = false;
    let dealt = false;
    pass: while (work.left() > 0) {
      const page = position === null ? bound.vectors.missing(MISSING_PAGE_CHUNKS) : bound.vectors.missingAfter(position, MISSING_PAGE_CHUNKS);
      for (const chunk of page) {
        if (!this.#documents.knownUnavailable(chunk)) {
          if (!this.#documents.atHand(chunk) && work.left() <= 0 && dealt) break pass;
          const text = this.#documents.textOf(chunk);
          if (text !== null) chunks.push({ chunk, text });
        }
        position = chunk;
        dealt = true;
        if (chunks.length === CHUNKS_PER_REQUEST) break pass;
      }
      if (page.length < MISSING_PAGE_CHUNKS) {
        ended = true;
        break;
      }
    }
    return { chunks, position, ended };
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
      if (failure.kind === 'input' && failure.index !== null) {
        // The client refuses this text before it sends anything: no later request can hold it either.
        const refused = planned.chunks[failure.index];
        if (refused === undefined) throw new Error('the embedding client refused a text that it was not given');
        this.#documents.markUnavailable(refused.chunk, 'refused');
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

  /** Removes the vectors of every other space, once, and says whether the adopted space lacks no chunk that can
   *  be embedded. Where there is another space, the proof and the removal are one transaction: every chunk without
   *  a vector in the adopted space belongs to an unavailable document, and nothing is put between the look and the
   *  removal. Where there is none, there is nothing to prove. An object that the index has superseded removes
   *  nothing. */
  private otherSpacesRemoved(bound: Bound): boolean {
    return this.#index.transaction(() => {
      if (this.supersededNow(bound)) return true;
      const others = vectorSpaces(this.#index).filter((other) => other.space.id !== bound.adoption.space.id);
      if (others.length > 0) {
        const all = bound.vectors.counts(EVERYWHERE);
        if (all.chunks - all.withVector !== this.unavailableChunks(bound)) return false;
        for (const other of others) dropVectorSpace(this.#index, other.space.id);
      }
      this.#othersRemoved = true;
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
    refuseUnanswerable(query, page);
    // The word leg says what it refuses of a query before the query is sent anywhere.
    if (mode === 'hybrid') wordLeg(() => wordExpression(query));
    const direction = await this.queryVector(bound, query, signal);
    return this.#store.reading(() => {
      // A step may have held this object while the query was out, and another object may have adopted.
      this.refuseHeld(bound);
      // A graph of this object's own ranks only the vectors it holds, also in a scope of few keys: the rest is
      // counted. A writer ranks as the readers of its graph do: the graph, and what is newer than it up to a bound.
      const writer = bound.writer;
      const sources: PageSources = {
        index: this.#index, vectors: bound.vectors,
        nearest: (vector, k, within) => (writer === null ? bound.graph.nearestHeld(vector, k, within) : writer.nearestWithNewer(vector, k, within)),
        unembedded: (within) => unembeddedChunks(bound.vectors, within),
      };
      return rankedPage(mode, sources, query, direction, scope, page);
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
}
