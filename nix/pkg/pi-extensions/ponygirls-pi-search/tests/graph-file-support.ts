// What the tests of a saved graph share: an index in a directory with a directory for its graph, a second
// connection to it, and a file system on which a writer dies at the step of a save that a test names.
import assert from 'node:assert/strict';
import { mkdtempSync, readdirSync, realpathSync, rmSync, statSync, truncateSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  nodeGraphFiles, openSearchIndex, openVectorGraphReader, openVectorGraphWriter, openVectors,
  type GraphFiles, type Nearest, type Scope, type SearchIndex, type VectorGraphReader, type VectorGraphWriter, type VectorSpace, type Vectors,
} from '../src/index.ts';
import { STOPPED_CLOCK, nameOf } from './graph-support.ts';

export type SaveStep = 'token' | 'append' | 'sync' | 'syncDirectory' | 'list' | 'remove';
/** A call of the file system that a reader makes too. */
export type FileStep = SaveStep | 'size' | 'tail';

/** What a writer's process ends with when a test lets it die. */
export class Died extends Error {
  constructor(step: SaveStep) { super(`the writer died at ${step}`); }
}

/** The file system of a writer that dies when it comes to the step `dieAt`. `cut`: the file it was writing is
 *  half there, as when it died while writing. `meanwhile`: what another process does, once, when this one comes to
 *  the step `at`; `after`: when it has made that step. */
export class DyingFiles implements GraphFiles {
  dieAt: SaveStep | null = null;
  cut = false;
  meanwhile: { readonly at: FileStep; readonly after: boolean; readonly act: () => void } | null = null;
  private readonly files = nodeGraphFiles();

  token(): string { this.reached('token'); return this.files.token(); }
  append(path: string, bytes: Uint8Array): void { this.reached('append'); this.files.append(path, bytes); }
  tail(path: string, length: number): Uint8Array | null {
    this.reached('tail');
    const bytes = this.files.tail(path, length);
    this.made('tail');
    return bytes;
  }
  sync(path: string): void {
    if (this.dieAt === 'sync' && this.cut) truncateSync(path, Math.floor(statSync(path).size / 2));
    this.reached('sync');
    this.files.sync(path);
  }
  syncDirectory(directory: string): void { this.reached('syncDirectory'); this.files.syncDirectory(directory); }
  size(path: string): number | null {
    this.reached('size');
    const size = this.files.size(path);
    this.made('size');
    return size;
  }
  list(directory: string): readonly string[] { this.reached('list'); return this.files.list(directory); }
  remove(path: string): void { this.reached('remove'); this.files.remove(path); }

  private reached(step: FileStep): void {
    this.acted(step, false);
    if (this.dieAt === step) throw new Died(this.dieAt);
  }

  private made(step: FileStep): void {
    this.acted(step, true);
  }

  private acted(step: FileStep, after: boolean): void {
    const meanwhile = this.meanwhile;
    if (meanwhile === null || meanwhile.at !== step || meanwhile.after !== after) return;
    this.meanwhile = null;
    meanwhile.act();
  }
}

export interface Place { readonly index: string; readonly graph: string }

/** Runs `body` with the directories of an index and of its graph, neither there yet, removed afterwards. */
export function withPlace<T>(body: (place: Place) => T): T {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-graph-file-')));
  try { return body({ index: join(base, 'index'), graph: join(base, 'graph') }); } finally { rmSync(base, { recursive: true, force: true }); }
}

export interface Connection { readonly index: SearchIndex; readonly vectors: Vectors }

/** A connection to the index of `place`, as a process of its own has it. */
export function connect(place: Place, space: VectorSpace): Connection {
  const index = openSearchIndex({ directory: place.index });
  return { index, vectors: openVectors(index, space) };
}

export function writerOf(place: Place, connection: Connection, files: GraphFiles): VectorGraphWriter {
  return openVectorGraphWriter(connection.index, connection.vectors, place.graph, { clock: STOPPED_CLOCK, files });
}

export function readerOf(place: Place, connection: Connection): VectorGraphReader {
  return openVectorGraphReader(connection.index, connection.vectors, place.graph, { files: nodeGraphFiles() });
}

export function readerWith(place: Place, connection: Connection, files: GraphFiles): VectorGraphReader {
  return openVectorGraphReader(connection.index, connection.vectors, place.graph, { files });
}

/** The files of saved graphs in the graph's directory. */
export function graphFiles(place: Place): string[] {
  return readdirSync(place.graph).filter((name) => name.endsWith('.usearch')).sort();
}

/** The path of the one file of a saved graph of `generation` in the directory. */
export function fileOf(place: Place, generation: number): string {
  const names = graphFiles(place).filter((name) => name.startsWith(`graph-${generation}-`));
  assert.equal(names.length, 1, `one file of generation ${generation}`);
  return join(place.graph, names[0] as string);
}

/** Of the `k` nearest by `Vectors.exact` in `scope` for each query, the share that `ask` returns. */
export function agreementOf(vectors: Vectors, queries: readonly Float32Array[], k: number, scope: Scope, ask: (query: Float32Array) => Nearest): number {
  let wanted = 0;
  let returned = 0;
  for (const query of queries) {
    const exact = vectors.exact(query, k, scope);
    const names = new Set(ask(query).hits.map((hit) => nameOf(hit.chunk)));
    wanted += exact.length;
    returned += exact.filter((hit) => names.has(nameOf(hit.chunk))).length;
  }
  return wanted === 0 ? 1 : returned / wanted;
}
