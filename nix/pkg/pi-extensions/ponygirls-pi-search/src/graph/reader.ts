// A graph for a process that reads: it maps the file that the store names, never builds, and ranks the live
// vectors that are newer than the file exactly, up to a bound. What it ranked in neither way it counts.
import { statSync } from 'node:fs';
import { storeOf, type Scope, type SearchIndex } from '../search-index.ts';
import { IndexDirectoryNotPrivate } from '../errors.ts';
import { VectorRefusal } from '../vectors/errors.ts';
import { unit } from '../vectors/stored-form.ts';
import { MAX_NEAREST, MIN_NEAREST, type Vectors } from '../vectors/vectors.ts';
import { emptyGraph, loadAddon, type AddonIndex, type GraphAddon } from './addon.ts';
import { GraphCounts, scopeNames } from './counts.ts';
import { VectorGraphRefusal } from './errors.ts';
import type { GraphFiles } from './files.ts';
import type { Nearest } from './graph.ts';
import { askedOfGraph, inOrder } from './ranking.ts';
import { SavedGraphs, openedFile, type NamedGraph, type SavedGraph, type UnusableGraphFile } from './saved.ts';
import { GRAPH_FILE_FORMAT, MAP_ATTEMPTS, SMALL_SCOPE_VECTORS, TAIL_EXACT_VECTORS } from './settings.ts';

/** What a reader touches besides the store and the addon: the file system of the files it maps. */
export interface GraphReaderDependencies { readonly files: GraphFiles }

export interface GraphReaderState {
  /** The saved graph that this reader has mapped and answers from; null: none. */
  readonly mapped: SavedGraph | null;
  /** Why the graph that the store names now is not the one mapped: the store names none for the space
   *  (`not-saved`), or the file it names cannot be used; null where the one mapped is the one named. */
  readonly unmapped: 'not-saved' | UnusableGraphFile | null;
  /** The live vectors of the space that are newer than the mapped graph; all of them where none is mapped. */
  readonly newer: number;
  /** Of those, the ones beyond the bound of an answer: what an answer under scope `all` is made without. */
  readonly lacking: number;
}

export interface VectorGraphReader {
  /** The `k` chunks in scope nearest to `query`, each a chunk of the index now with the score of its stored
   *  vector: from the mapped graph, and from the first `TAIL_EXACT_VECTORS` live vectors in scope that are newer
   *  than it, ranked exactly. `lacking`: the live vectors in scope beyond those. A scope of few live vectors is
   *  ranked exactly as a whole. */
  nearest(query: Float32Array, k: number, scope: Scope): Nearest;
  /** Looks at the store and maps the graph it names, where that is another than the one mapped. `nearest` and
   *  `state` do so themselves; inside a transaction of the caller's they see the store as the transaction does,
   *  so a caller that reads in one calls this before it begins. */
  look(): void;
  /** Looks at the store, and tells what is mapped and what is newer than it. */
  state(): GraphReaderState;
  close(): void;
}

const BEFORE_EVERY_ID = 0;
const NO_QUERY_PLACE = 0;
const ACCESS_OF_OTHERS = 0o077;
const NOT_FOUND = 'ENOENT';

/** Opens the graph of the space of `vectors` in `index` for a process that reads. It maps what the store names
 *  in `directory` at each call and writes nothing, in the store or in the directory. Throws
 *  `VectorGraphUnavailable` where the addon cannot load. */
export function openVectorGraphReader(index: SearchIndex, vectors: Vectors, directory: string, dependencies: GraphReaderDependencies): VectorGraphReader {
  return openVectorGraphReaderOfFormat(index, vectors, directory, dependencies, GRAPH_FILE_FORMAT);
}

/** `openVectorGraphReader` for code of `format`, which gives the current one. */
export function openVectorGraphReaderOfFormat(
  index: SearchIndex, vectors: Vectors, directory: string, dependencies: GraphReaderDependencies, format: number,
): VectorGraphReader {
  const store = storeOf(index);
  const counts = new GraphCounts(store, vectors.space);
  counts.reading(() => counts.space());
  return new MappedVectorGraph(loadAddon(), counts, vectors, new SavedGraphs(store), directory, dependencies.files, format);
}

/** Whether there is such a directory. One that is not the user's own, or that its group or others can read, write
 *  or enter, is refused as the directory of an index is. */
function privateDirectoryExists(directory: string): boolean {
  let status;
  try {
    status = statSync(directory);
  } catch (error) {
    if (error instanceof Error && 'code' in error && error.code === NOT_FOUND) return false;
    throw error;
  }
  if (process.geteuid === undefined) throw new Error('the search index needs a platform with user ids');
  if (status.uid !== process.geteuid()) throw new IndexDirectoryNotPrivate(directory, 'not-owned');
  if ((status.mode & ACCESS_OF_OTHERS) !== 0) throw new IndexDirectoryNotPrivate(directory, 'accessible-to-others');
  return true;
}

class MappedVectorGraph implements VectorGraphReader {
  private readonly addon: GraphAddon;
  private readonly counts: GraphCounts;
  private readonly vectors: Vectors;
  private readonly saved: SavedGraphs;
  private readonly directory: string;
  private readonly files: GraphFiles;
  private readonly format: number;
  /** The graph that answers: a file that was what the store said when it was mapped. It stays a whole graph of
   *  the space whatever the store names later, so it answers until another one is mapped. */
  private mapped: { readonly named: NamedGraph; readonly graph: AddonIndex } | null = null;
  private unmapped: GraphReaderState['unmapped'] = 'not-saved';
  private closed = false;

  constructor(addon: GraphAddon, counts: GraphCounts, vectors: Vectors, saved: SavedGraphs, directory: string, files: GraphFiles, format: number) {
    this.addon = addon;
    this.counts = counts;
    this.vectors = vectors;
    this.saved = saved;
    this.directory = directory;
    this.files = files;
    this.format = format;
  }

  nearest(query: Float32Array, k: number, scope: Scope): Nearest {
    this.requireOpen();
    if (!Number.isSafeInteger(k) || k < MIN_NEAREST || k > MAX_NEAREST) throw new VectorRefusal({ kind: 'k-out-of-range', k, minimum: MIN_NEAREST, maximum: MAX_NEAREST });
    const direction = unit(query, this.vectors.space.dimensions, NO_QUERY_PLACE);
    this.look();
    return this.counts.reading(() => {
      const names = scopeNames(scope);
      const space = this.counts.space();
      if (names !== null && (space === null || this.counts.liveInScope(space, names, SMALL_SCOPE_VECTORS + 1) <= SMALL_SCOPE_VECTORS)) {
        return { hits: this.vectors.exact(query, k, scope), lacking: 0, method: 'exact' as const };
      }
      const mapped = this.mapped;
      // An id is live once: every live vector that the mapped graph does not hold has an id above its last one.
      const tail = this.vectors.exactAfter(query, k, scope, mapped === null ? BEFORE_EVERY_ID : mapped.named.saved.frontier, TAIL_EXACT_VECTORS);
      const lacking = space === null || tail.ranked < TAIL_EXACT_VECTORS ? 0 : this.counts.liveAbove(space, tail.lastId, names);
      if (mapped === null) return { hits: tail.hits, lacking, method: 'graph' as const };
      const fromFile = askedOfGraph(mapped.graph, this.vectors, this.counts, space, direction, k, scope, names).hits;
      return { hits: [...fromFile, ...tail.hits].sort(inOrder).slice(0, k), lacking, method: 'graph' as const };
    });
  }

  state(): GraphReaderState {
    this.requireOpen();
    this.look();
    return this.counts.reading(() => {
      const space = this.counts.space();
      const frontier = this.mapped === null ? BEFORE_EVERY_ID : this.mapped.named.saved.frontier;
      const newer = space === null ? 0 : this.counts.liveAbove(space, frontier, null);
      return { mapped: this.mapped === null ? null : this.mapped.named.saved, unmapped: this.unmapped, newer, lacking: Math.max(0, newer - TAIL_EXACT_VECTORS) };
    });
  }

  close(): void {
    this.closed = true;
    this.mapped = null;
  }

  private requireOpen(): void {
    if (this.closed) throw new VectorGraphRefusal({ kind: 'closed' });
  }

  /** Maps the graph that the store names now, where it is another than the one mapped. A file that is gone may
   *  be one that a writer removed after it named the next: the row is read again, which shows that next one
   *  where this call is in no transaction of the caller's. */
  look(): void {
    this.requireOpen();
    for (let attempt = 1; attempt <= MAP_ATTEMPTS; attempt++) {
      const named = this.counts.reading(() => {
        const space = this.counts.space();
        return space === null ? null : this.saved.named(space);
      });
      if (named === null) {
        this.mapped = null;
        this.unmapped = 'not-saved';
        return;
      }
      if (this.mapped !== null && this.mapped.named.saved.generation === named.saved.generation && this.mapped.named.token === named.token) {
        this.unmapped = null;
        return;
      }
      const opened = this.opened(named);
      if (typeof opened !== 'string') {
        this.mapped = { named, graph: opened };
        this.unmapped = null;
        return;
      }
      this.unmapped = opened;
      if (opened !== 'missing') return;
    }
  }

  private opened(named: NamedGraph): AddonIndex | UnusableGraphFile {
    if (!privateDirectoryExists(this.directory)) return 'missing';
    const dimensions = this.vectors.space.dimensions;
    return openedFile(() => emptyGraph(this.addon, dimensions), 'view', this.files, this.directory, named, this.format, dimensions);
  }
}
