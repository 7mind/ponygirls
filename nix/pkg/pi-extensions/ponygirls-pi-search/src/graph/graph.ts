// The USearch graph over the stored vectors of one space. The vectors are in the store; the graph is derived from
// them and holds nothing of its own: its keys are vector ids, and every answer is checked against the table. It
// is built in memory; a writer can save it to a file that readers map (`reader.ts`) and resume from what it saved.
import { join } from 'node:path';
import { privateDirectory, storeOf, type Scope, type SearchIndex } from '../search-index.ts';
import { VectorRefusal } from '../vectors/errors.ts';
import { unit } from '../vectors/stored-form.ts';
import { MAX_NEAREST, MIN_NEAREST, type VectorHit, type Vectors } from '../vectors/vectors.ts';
import { emptyGraph, loadAddon, type AddonIndex, type GraphAddon } from './addon.ts';
import { GraphCounts, scopeNames, type ScopeNames } from './counts.ts';
import { VectorGraphRefusal } from './errors.ts';
import type { GraphFiles } from './files.ts';
import { askedOfGraph, inOrder, nameOf, nearestWithNewer } from './ranking.ts';
import { SavedGraphs, fileNameOf, isGraphFileName, openedFile, trailerOf, type NamedGraph, type SavedGraph, type UnusableGraphFile } from './saved.ts';
import { ADVANCE_PAGE_VECTORS, GRAPH_FILE_FORMAT, GRAPH_THREADS, SMALL_SCOPE_VECTORS, STALE_KEYS_SHARE } from './settings.ts';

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

/** What a writer touches besides the store and the addon: the clock of a budget, and the file system of its files. */
export interface GraphWriterDependencies extends GraphDependencies { readonly files: GraphFiles }

/** What a writer knows of its saved graph. */
export interface GraphWriterState {
  /** The saved graph that the store names, as this writer saved it or found it named when it was opened; null: none. */
  readonly saved: SavedGraph | null;
  /** Why this writer did not resume from the graph it found named when it was opened, and builds from the first
   *  vector; null where it resumed from it, where none was named, and once it has saved. */
  readonly notResumed: UnusableGraphFile | null;
  /** How many vectors the graph took in since it was saved or resumed. */
  readonly unsaved: number;
  /** Whether the graph is being built again and does not hold yet what the saved one holds of the live vectors:
   *  it is not saved in that one's place. */
  readonly behind: boolean;
}

/** The graph of one process that writes: the graph in memory, which can be saved to a directory and is resumed
 *  from what was saved there. The caller guarantees that an index has one writer at a time. */
export interface VectorGraphWriter extends VectorGraph {
  /** Writes the graph as it is to a new file of the directory and, when the file is whole and on the disk, names
   *  it in the store as the next generation; then removes the files that the store does not name. It first counts
   *  the keys of vectors that are not live, which `advance` of a writer does not: where they are more than
   *  `STALE_KEYS_SHARE` of the keys, the graph is discarded, to be built again by `advance`, and nothing is written.
   *  null: nothing was written, for that reason, or because the graph holds less than the saved one (`behind`),
   *  or because the store holds no vector of the space. It blocks while it counts and writes. */
  save(): SavedGraph | null;
  /** As a reader's `nearest`, from the graph in memory: the graph, and the first `TAIL_EXACT_VECTORS` live vectors
   *  in scope that it has not taken in, ranked exactly; `lacking` is the live vectors in scope beyond those. So a
   *  writer and a reader of one store rank the same vectors while neither is further behind than that bound. */
  nearestWithNewer(query: Float32Array, k: number, scope: Scope): Nearest;
  state(): GraphWriterState;
}

const EVERYWHERE: Scope = { kind: 'all' };
const NO_QUERY_PLACE = 0;
const BEFORE_EVERY_ID = 0;
/** The share that is reported when there was nothing to agree on. */
const FULL_AGREEMENT = 1;
/** The generation before the first save. */
const NO_GENERATION = 0;

/** Opens the graph of the space of `vectors` in `index`. It is empty: `advance` builds it from the table.
 *  `vectors` must be vectors of `index`. Throws `VectorGraphUnavailable` where the addon cannot load. */
export function openVectorGraph(index: SearchIndex, vectors: Vectors, dependencies: GraphDependencies): VectorGraph {
  const counts = new GraphCounts(storeOf(index), vectors.space);
  if (counts.inTransaction) throw new VectorGraphRefusal({ kind: 'in-transaction', operation: 'open' });
  counts.reading(() => counts.space());
  return new UsearchVectorGraph(loadAddon(), counts, vectors, dependencies.clock);
}

/** Opens the graph of the space of `vectors` in `index` for the one process that writes it: the graph that
 *  `directory` holds as the store names it, read into memory, or an empty one where there is none that can be
 *  used. The directory is created where there is none and held to the privacy of an index's directory. The files
 *  in it that have the name of a saved graph and that the store does not name are removed. */
export function openVectorGraphWriter(index: SearchIndex, vectors: Vectors, directory: string, dependencies: GraphWriterDependencies): VectorGraphWriter {
  return openVectorGraphWriterOfFormat(index, vectors, directory, dependencies, GRAPH_FILE_FORMAT);
}

/** `openVectorGraphWriter` for code of `format`, which gives the current one. */
export function openVectorGraphWriterOfFormat(
  index: SearchIndex, vectors: Vectors, directory: string, dependencies: GraphWriterDependencies, format: number,
): VectorGraphWriter {
  const store = storeOf(index);
  const counts = new GraphCounts(store, vectors.space);
  if (counts.inTransaction) throw new VectorGraphRefusal({ kind: 'in-transaction', operation: 'open' });
  counts.reading(() => counts.space());
  const addon = loadAddon();
  const saved = new SavedGraphs(store);
  saved.ensure();
  return new FileVectorGraph(addon, counts, vectors, dependencies, saved, privateDirectory(directory), format);
}

class UsearchVectorGraph implements VectorGraph {
  private readonly addon: GraphAddon;
  protected readonly counts: GraphCounts;
  protected readonly vectors: Vectors;
  private readonly clock: GraphClock;
  /** Null once closed. Its keys are the ids of vectors of the space. */
  protected graph: AddonIndex | null;
  /** The last id taken in. An id is live once, so every live vector that the graph does not hold has an id above
   *  it, and every live vector up to it is held. */
  protected frontier = BEFORE_EVERY_ID;
  /** The vectors taken in since the graph was last empty or resumed. */
  protected insertions = 0;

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
    if (this.countsDeadKeysAtAdvance()) this.counts.reading(() => this.discardWhenStale(graph));
    for (let added = 0; added < budget.vectors;) {
      const page = this.vectors.read(this.frontier, Math.min(ADVANCE_PAGE_VECTORS, budget.vectors - added));
      if (page.length === 0) break;
      for (const vector of page) {
        if (this.clock.now() - started >= budget.milliseconds) return this.counts.reading(() => this.lacking(null));
        this.open().add(BigInt(vector.id), vector.vector, GRAPH_THREADS);
        this.frontier = vector.id;
        this.insertions++;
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
      const names = scopeNames(scope);
      const space = this.counts.space();
      const small = names !== null && (space === null || this.counts.liveInScope(space, names, SMALL_SCOPE_VECTORS + 1) <= SMALL_SCOPE_VECTORS);
      // The exact ranking reads every stored vector of the scope, those the graph has not taken in included.
      if (small && !(heldOnly && this.lacking(names) > 0)) {
        return { hits: this.vectors.exact(query, k, scope), lacking: 0, method: 'exact' as const };
      }
      const { hits, notLive } = askedOfGraph(graph, this.vectors, this.counts, space, direction, k, scope, names);
      // A vector that is not live is never live again under its id: its key leaves the graph.
      if (committed) for (const id of notLive) graph.remove(BigInt(id));
      return { hits: hits.sort(inOrder).slice(0, k), lacking: this.lacking(names), method: 'graph' as const };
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

  protected open(): AddonIndex {
    if (this.graph === null) throw new VectorGraphRefusal({ kind: 'closed' });
    return this.graph;
  }

  protected emptyGraph(): AddonIndex {
    return emptyGraph(this.addon, this.vectors.space.dimensions);
  }

  /** How many live vectors, of the space or in `scope`, the graph does not hold: those after the last id taken in. */
  private lacking(scope: ScopeNames | null): number {
    const space = this.counts.space();
    return space === null ? 0 : this.counts.liveAbove(space, this.frontier, scope);
  }

  /** Discards a graph of which too many keys belong to vectors that are not live; `advance` builds it again from
   *  the first id. The keys of live vectors are the live vectors up to the last id taken in. */
  protected discardWhenStale(graph: AddonIndex): void {
    const held = graph.size();
    if (held === 0) return;
    const space = this.counts.space();
    const live = space === null ? 0 : this.counts.liveUpTo(space, this.frontier);
    if (held - live <= STALE_KEYS_SHARE * held) return;
    this.graph = this.emptyGraph();
    this.frontier = BEFORE_EVERY_ID;
    this.insertions = 0;
    this.discarded();
  }

  /** The graph was discarded for its keys that are not live. */
  protected discarded(): void {}

  /** Whether every `advance` counts the keys that are not live. */
  protected countsDeadKeysAtAdvance(): boolean {
    return true;
  }
}

class FileVectorGraph extends UsearchVectorGraph implements VectorGraphWriter {
  private readonly saved: SavedGraphs;
  private readonly directory: string;
  private readonly files: GraphFiles;
  private readonly format: number;
  /** What the store named when this writer last read or wrote it: another one there is another writer's. */
  private named: NamedGraph | null;
  /** Whether the graph named is one that this writer resumed from or saved. */
  private usable: boolean;
  private notResumed: UnusableGraphFile | null;
  /** What `insertions` was when the graph was saved or resumed. */
  private insertionsSaved = 0;
  /** Whether the graph was discarded for its dead keys and has not come since to hold every live vector, or
   *  those up to the last id of the saved one. */
  private rebuilding = false;

  constructor(addon: GraphAddon, counts: GraphCounts, vectors: Vectors, dependencies: GraphWriterDependencies, saved: SavedGraphs, directory: string, format: number) {
    super(addon, counts, vectors, dependencies.clock);
    this.saved = saved;
    this.directory = directory;
    this.files = dependencies.files;
    this.format = format;
    this.named = this.counts.reading(() => this.nowNamed());
    const resumed = this.named === null ? null : openedFile(() => this.emptyGraph(), 'load', this.files, directory, this.named, format, vectors.space.dimensions);
    this.usable = resumed !== null && typeof resumed !== 'string';
    this.notResumed = typeof resumed === 'string' ? resumed : null;
    if (this.named !== null && resumed !== null && typeof resumed !== 'string') {
      this.graph = resumed;
      this.frontier = this.named.saved.frontier;
    }
    this.sweep();
  }

  override advance(budget: WorkBudget): number {
    this.open();
    if (!this.counts.inTransaction) this.counts.reading(() => this.requireSoleWriter());
    const lacking = super.advance(budget);
    // The last id of the saved graph may be of a vector that is not live any more: a graph that lacks nothing
    // holds what the saved one holds, whatever its own last id is.
    if (lacking === 0) this.rebuilding = false;
    return lacking;
  }

  nearestWithNewer(query: Float32Array, k: number, scope: Scope): Nearest {
    const graph = this.open();
    if (!Number.isSafeInteger(k) || k < MIN_NEAREST || k > MAX_NEAREST) throw new VectorRefusal({ kind: 'k-out-of-range', k, minimum: MIN_NEAREST, maximum: MAX_NEAREST });
    const direction = unit(query, this.vectors.space.dimensions, NO_QUERY_PLACE);
    const committed = !this.counts.inTransaction;
    return this.counts.reading(() => {
      const { nearest, notLive } = nearestWithNewer(graph, this.frontier, this.vectors, this.counts, query, direction, k, scope);
      if (committed) for (const id of notLive) graph.remove(BigInt(id));
      return nearest;
    });
  }

  save(): SavedGraph | null {
    const graph = this.open();
    if (this.counts.inTransaction) throw new VectorGraphRefusal({ kind: 'in-transaction', operation: 'save' });
    const space = this.counts.reading(() => {
      this.requireSoleWriter();
      return this.counts.space();
    });
    if (space === null || this.behind()) return null;
    this.counts.reading(() => this.discardWhenStale(graph));
    if (this.graph !== graph) return null;
    const generation = (this.named === null ? NO_GENERATION : this.named.saved.generation) + 1;
    const token = this.files.token();
    const path = join(this.directory, fileNameOf(generation, token));
    graph.save(path);
    this.files.append(path, trailerOf(generation, token));
    this.files.sync(path);
    const bytes = this.files.size(path);
    if (bytes === null) throw new Error('the file of the graph that was saved is not there');
    this.files.syncDirectory(this.directory);
    const named: NamedGraph = { format: this.format, token, saved: { generation, frontier: this.frontier, vectors: graph.size(), bytes } };
    // The row is written last: until then the store names the generation before, whose file is untouched.
    const recorded = this.counts.writing(() => {
      this.requireSoleWriter();
      if (this.counts.space() !== space) return false;
      this.saved.name(space, named);
      return true;
    });
    if (recorded) {
      this.named = named;
      this.usable = true;
      this.notResumed = null;
      this.rebuilding = false;
      this.insertionsSaved = this.insertions;
    }
    // Where the space was dropped meanwhile, the file is one that the store does not name.
    this.sweep();
    return recorded ? named.saved : null;
  }

  state(): GraphWriterState {
    this.open();
    return { saved: this.named === null ? null : this.named.saved, notResumed: this.notResumed, unsaved: this.insertions - this.insertionsSaved, behind: this.behind() };
  }

  /** Whether the graph, being built again, does not hold yet what the saved one that this writer resumed from or
   *  saved holds of the live vectors. */
  private behind(): boolean {
    return this.rebuilding && this.usable && this.named !== null && this.frontier < this.named.saved.frontier;
  }

  protected override discarded(): void {
    this.insertionsSaved = 0;
    this.rebuilding = true;
  }

  /** The count reads every vector row up to the last one taken in, which at the size a graph is saved for takes
   *  longer than a step of work should. A writer counts where the count matters: before it saves. */
  protected override countsDeadKeysAtAdvance(): boolean {
    return false;
  }

  /** What the store names for the space now; null where it names nothing, or holds no vector of the space. */
  private nowNamed(): NamedGraph | null {
    const space = this.counts.space();
    return space === null ? null : this.saved.named(space);
  }

  /** Throws where the store names another graph than this writer saw last: another writer has saved. */
  private requireSoleWriter(): void {
    const found = this.nowNamed();
    const expected = this.named;
    const same = found === null || expected === null ? found === expected : found.saved.generation === expected.saved.generation && found.token === expected.token;
    if (!same) {
      throw new VectorGraphRefusal({ kind: 'another-writer', expected: expected === null ? null : expected.saved.generation, found: found === null ? null : found.saved.generation });
    }
  }

  /** Removes the files of saved graphs that the store does not name: those of generations before, and those of
   *  saves that did not come to their row. */
  private sweep(): void {
    const kept = this.saved.fileNames();
    for (const name of this.files.list(this.directory)) {
      if (isGraphFileName(name) && !kept.has(name)) this.files.remove(join(this.directory, name));
    }
  }
}
