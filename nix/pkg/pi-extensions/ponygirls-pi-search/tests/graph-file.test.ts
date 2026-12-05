// The file of a graph: a cache for the next start, used only when the store names it and it fits the record.
import assert from 'node:assert/strict';
import { copyFileSync, existsSync, readdirSync, rmSync, statSync, truncateSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import {
  MAX_NEAREST, SAVE_MIN_VECTORS, SAVE_SHARE, SMALL_SCOPE_VECTORS, STALE_KEYS_SHARE, dropVectorSpace, nodeGraphFiles, openSearchIndex, openVectorGraph, openVectors,
  type GraphFiles, type Nearest, type Scope, type SearchIndex, type VectorGraph, type Vectors,
} from '../src/index.ts';
import { graphFileName, temporaryFileName } from '../src/graph/record.ts';
import { DATABASE_FILE_NAME, INDEX_VERSIONS, openSearchIndexOfVersions } from '../src/search-index.ts';
import { EVERYWHERE, Random } from './support.ts';
import { STOPPED_CLOCK, TO_THE_END, chunkOf, clusteredVectors, keyOf, openGraph, putCorpus, putDocument, using, vectorsOnly, withDirectory } from './graph-support.ts';

const DIMENSIONS = 24;
const SPACE = { id: 'space', dimensions: DIMENSIONS };
const OTHER_SPACE = { id: 'other space', dimensions: 8 };
const CLUSTERS = 12;
const K = 10;
const COUNT = 400;
/** The number of the first space of an index in its store, and of the second. */
const FIRST_SPACE = 1;
const SECOND_SPACE = 2;

const graphFiles = (directory: string): string[] => readdirSync(directory).filter((name) => name.startsWith('graph-')).sort();

interface Opened { readonly index: SearchIndex; readonly vectors: Vectors; readonly graph: VectorGraph }

function opening<T>(directory: string, body: (opened: Opened) => T): T {
  return using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    const graph = openGraph(index, vectors);
    try { return body({ index, vectors, graph }); } finally { graph.close(); }
  });
}

/** An index of `COUNT` documents whose graph was built and saved; returns the vectors and the answers of the graph. */
function saved(directory: string, seed: number): { readonly given: Float32Array[]; readonly queries: Float32Array[]; readonly answers: Nearest[] } {
  const random = new Random(seed);
  const given = clusteredVectors(random, COUNT, DIMENSIONS, CLUSTERS);
  const queries = clusteredVectors(random, 40, DIMENSIONS, CLUSTERS);
  return opening(directory, ({ index, vectors, graph }) => {
    putCorpus(index, vectors, 0, given);
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 1, keys: COUNT });
    return { given, queries, answers: queries.map((query) => graph.nearest(query, K, EVERYWHERE)) };
  });
}

/** Holds a graph opened on `directory` to have started empty and to give `answers` once advance has built it. */
function assertBuiltFromTheTable(directory: string, queries: readonly Float32Array[], answers: readonly Nearest[]): void {
  opening(directory, ({ graph }) => {
    for (const query of queries) assert.deepEqual(graph.nearest(query, K, EVERYWHERE), { hits: [], lacking: COUNT, method: 'graph' }, 'the graph starts empty');
    assert.equal(graph.advance(vectorsOnly(COUNT - 1)), 1, 'advance adds every vector');
    assert.equal(graph.advance(TO_THE_END), 0);
    // Insertion is on one thread in the order of the ids, so the graph built again is the graph that was saved.
    assert.deepEqual(queries.map((query) => graph.nearest(query, K, EVERYWHERE)), answers);
  });
}

function sql(directory: string, statement: string): void {
  const database = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
  try { database.exec(statement); } finally { database.close(); }
}

/** What the store records of the graph files, by the number of the space. */
function records(directory: string): unknown[] {
  const database = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
  try { return database.prepare('SELECT space, generation, last_id, keys FROM vector_graph ORDER BY space').all().map((row) => ({ ...row })); } finally { database.close(); }
}

/** An index of `count` documents and their vectors, without a graph. */
function corpus(directory: string, seed: number, count: number): Float32Array[] {
  const given = clusteredVectors(new Random(seed), count, DIMENSIONS, CLUSTERS);
  using(openSearchIndex({ directory }), (index) => { putCorpus(index, openVectors(index, SPACE), 0, given); });
  return given;
}

test('a saved graph is the graph of the next start: the same answers, and nothing for advance to add', () => withDirectory((directory) => {
  const { queries, answers } = saved(directory, 21);
  assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 1)]);
  opening(directory, ({ graph }) => {
    // Only advance grows a graph, and it was not called: these answers come from the file.
    assert.deepEqual(queries.map((query) => graph.nearest(query, K, EVERYWHERE)), answers);
    assert.equal(graph.advance(vectorsOnly(1)), 0);
    assert.deepEqual(graph.save(true), { kind: 'not-saved', reason: 'nothing-new' });
    assert.deepEqual(graph.save(false), { kind: 'not-saved', reason: 'nothing-new' });
  });
  assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 1)]);
}));

test('vectors put and documents removed after the save: the graph of the file lacks the first and drops the second', () => withDirectory((directory) => {
  const { given, queries } = saved(directory, 22);
  const more = clusteredVectors(new Random(23), 30, DIMENSIONS, CLUSTERS);
  using(openSearchIndex({ directory }), (index) => {
    putCorpus(index, openVectors(index, SPACE), COUNT, more);
    for (let document = 0; document < 50; document++) index.remove(keyOf(document));
    putDocument(index, 50, 1);
  });
  opening(directory, ({ graph }) => {
    for (const query of [...queries, ...given.slice(0, 60)]) {
      const answer = graph.nearest(query, K, EVERYWHERE);
      assert.deepEqual([answer.hits.length, answer.lacking], [K, more.length]);
      assert.ok(answer.hits.every((hit) => hit.chunk.key > keyOf(50) && hit.chunk.key < keyOf(COUNT)));
    }
    assert.equal(graph.advance(vectorsOnly(more.length - 1)), 1);
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(graph.nearest(more[3] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(COUNT + 3));
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 2, keys: COUNT - 51 + more.length }, 'every key of a removed or replaced document was met by a query and left the graph');
  });
  assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 2)], 'the file of the generation before is removed');
}));

test('a missing file, a file of other bytes than were recorded, and a record that the file does not fit: each starts empty and builds', () => {
  const unusable: [string, (directory: string, file: string) => void][] = [
    ['a missing file', (_directory, file) => rmSync(file)],
    ['a file cut short', (_directory, file) => truncateSync(file, Math.floor(statSync(file).size / 2))],
    ['a file that is no graph', (_directory, file) => writeFileSync(file, 'not a graph')],
    ['an empty file', (_directory, file) => truncateSync(file, 0)],
    ['a file of the recorded size that is no graph', (_directory, file) => writeFileSync(file, new Uint8Array(statSync(file).size))],
    // The graph of another index of as many vectors of the same dimensions: the same size, keys, settings and ids.
    ['a file of the same size from another index', (_directory, file) => withDirectory((other) => {
      opening(other, ({ index, vectors, graph }) => {
        putCorpus(index, vectors, 0, clusteredVectors(new Random(240), COUNT, DIMENSIONS, CLUSTERS));
        graph.advance(TO_THE_END);
        assert.deepEqual(graph.save(true), { kind: 'saved', generation: 1, keys: COUNT });
      });
      const foreign = join(other, graphFileName(FIRST_SPACE, 1));
      assert.equal(statSync(foreign).size, statSync(file).size);
      copyFileSync(foreign, file);
    })],
    ['a file of a graph of fewer keys', (_directory, file) => withDirectory((other) => {
      opening(other, ({ index, vectors, graph }) => {
        putCorpus(index, vectors, 0, clusteredVectors(new Random(24), COUNT - 1, DIMENSIONS, CLUSTERS));
        graph.advance(TO_THE_END);
        graph.save(true);
      });
      copyFileSync(join(other, graphFileName(FIRST_SPACE, 1)), file);
    })],
    ['a record of other settings', (directory) => sql(directory, "UPDATE vector_graph SET built = replace(built, '\"connectivity\":32', '\"connectivity\":16')")],
    ['a record of another number of keys', (directory) => sql(directory, 'UPDATE vector_graph SET keys = keys + 1')],
    ['a record of other bytes', (directory) => sql(directory, "UPDATE vector_graph SET digest = 'other bytes'")],
  ];
  for (const [name, spoil] of unusable) {
    withDirectory((directory) => {
      const { queries, answers } = saved(directory, 25);
      spoil(directory, join(directory, graphFileName(FIRST_SPACE, 1)));
      assertBuiltFromTheTable(directory, queries, answers);
      // The graph that was built is saved as the next generation, and that file is loaded.
      opening(directory, ({ graph }) => {
        graph.advance(TO_THE_END);
        assert.deepEqual(graph.save(true), { kind: 'saved', generation: 2, keys: COUNT }, name);
      });
      assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 2)], name);
      opening(directory, ({ graph }) => assert.deepEqual(queries.map((query) => graph.nearest(query, K, EVERYWHERE)), answers, name));
    });
  }
});

test('a file without a record is not loaded and is removed; a file that may be a save under way, and any other file, is left', () => withDirectory((directory) => {
  const { queries, answers } = saved(directory, 26);
  sql(directory, 'DELETE FROM vector_graph');
  const strays = [graphFileName(9, 9), graphFileName(FIRST_SPACE, 2)];
  const kept = [temporaryFileName(FIRST_SPACE, 2, 'another-process'), 'graph-notes.txt', `${graphFileName(FIRST_SPACE, 1)}.bak`];
  for (const name of [...strays, ...kept]) writeFileSync(join(directory, name), 'x');
  assertBuiltFromTheTable(directory, queries, answers);
  assert.deepEqual(graphFiles(directory), kept.toSorted());
  assert.ok(existsSync(join(directory, DATABASE_FILE_NAME)));
}));

test('two graphs on one index both save: one generation is recorded, the file of the other is gone, both keep answering', () => withDirectory((directory) => {
  const random = new Random(27);
  const given = clusteredVectors(random, COUNT, DIMENSIONS, CLUSTERS);
  const one = openSearchIndex({ directory });
  const two = openSearchIndex({ directory });
  try {
    const first = openGraph(one, openVectors(one, SPACE));
    const second = openGraph(two, openVectors(two, SPACE));
    putCorpus(one, openVectors(one, SPACE), 0, given.slice(0, COUNT - 100));
    assert.equal(first.advance(TO_THE_END), 0);
    putCorpus(two, openVectors(two, SPACE), COUNT - 100, given.slice(COUNT - 100));
    assert.equal(second.advance(TO_THE_END), 0, 'a vector put through one connection is added by the graph of the other');
    assert.deepEqual(first.save(true), { kind: 'saved', generation: 1, keys: COUNT - 100 });
    assert.deepEqual(second.save(true), { kind: 'not-saved', reason: 'superseded' });
    assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 1)], 'the file the second graph wrote is removed');
    assert.equal(first.advance(TO_THE_END), 0);
    for (const graph of [first, second]) {
      for (const document of [0, COUNT - 1]) assert.equal(graph.nearest(given[document] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(document));
    }
    assert.deepEqual(second.save(true), { kind: 'not-saved', reason: 'superseded' });
    assert.deepEqual(first.save(true), { kind: 'saved', generation: 2, keys: COUNT });
    assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 2)]);
    // The file that was recorded is the first graph's: a third graph starts from it and lacks nothing.
    const third = openGraph(two, openVectors(two, SPACE));
    assert.deepEqual([third.nearest(given[5] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, third.nearest(given[5] as Float32Array, 1, EVERYWHERE).lacking], [keyOf(5), 0]);
    for (const graph of [first, second, third]) graph.close();
  } finally {
    one.close();
    two.close();
  }
}));

test('a document removed through one connection is not answered by the graph of another', () => withDirectory((directory) => {
  const { given } = saved(directory, 28);
  const one = openSearchIndex({ directory });
  const two = openSearchIndex({ directory });
  try {
    const graph = openGraph(two, openVectors(two, SPACE));
    assert.equal(graph.nearest(given[8] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(8));
    one.remove(keyOf(8));
    putDocument(one, 9, 1);
    for (const document of [8, 9]) {
      const answer = graph.nearest(given[document] as Float32Array, MAX_NEAREST, EVERYWHERE);
      assert.deepEqual([answer.hits.length, answer.lacking], [MAX_NEAREST, 0]);
      assert.ok(answer.hits.every((hit) => hit.chunk.key !== keyOf(8) && hit.chunk.key !== keyOf(9)));
    }
    graph.close();
  } finally {
    one.close();
    two.close();
  }
}));

test('an unforced save waits for the least number of new vectors, and for their share of the file', () => withDirectory((directory) => {
  const random = new Random(29);
  const firstFile = Math.ceil(4 * SAVE_MIN_VECTORS / (4 * SAVE_SHARE)) + 400;
  const share = Math.ceil(SAVE_SHARE * firstFile);
  assert.ok(share > SAVE_MIN_VECTORS, 'the share of this file asks for more than the least number');
  opening(directory, ({ index, vectors, graph }) => {
    putCorpus(index, vectors, 0, clusteredVectors(random, firstFile + share, DIMENSIONS, CLUSTERS));
    assert.deepEqual(graph.save(false), { kind: 'not-saved', reason: 'nothing-new' });
    graph.advance(vectorsOnly(SAVE_MIN_VECTORS - 1));
    assert.deepEqual(graph.save(false), { kind: 'not-saved', reason: 'below-threshold' });
    assert.deepEqual(graphFiles(directory), []);
    graph.advance(vectorsOnly(1));
    assert.deepEqual(graph.save(false), { kind: 'saved', generation: 1, keys: SAVE_MIN_VECTORS });
    graph.advance(vectorsOnly(firstFile - SAVE_MIN_VECTORS));
    assert.deepEqual(graph.save(false), { kind: 'saved', generation: 2, keys: firstFile });
    // Now the least number is not enough: the share of the file is more.
    graph.advance(vectorsOnly(share - 1));
    assert.deepEqual(graph.save(false), { kind: 'not-saved', reason: 'below-threshold' });
    assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 2)]);
    graph.advance(vectorsOnly(1));
    assert.deepEqual(graph.save(false), { kind: 'saved', generation: 3, keys: firstFile + share });
    // A forced save writes whatever the file does not hold.
    putCorpus(index, vectors, firstFile + share, clusteredVectors(random, 1, DIMENSIONS, CLUSTERS));
    graph.advance(TO_THE_END);
    assert.deepEqual(graph.save(false), { kind: 'not-saved', reason: 'below-threshold' });
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 4, keys: firstFile + share + 1 });
  });
  opening(directory, ({ graph }) => assert.equal(graph.advance(vectorsOnly(1)), 0));
}));

test('a space dropped loses the record of its file: the graph of the space held again builds from nothing, and the old file is removed', () => withDirectory((directory) => {
  const { given, queries, answers } = saved(directory, 30);
  using(openSearchIndex({ directory }), (index) => {
    // Another space keeps its graph and its file.
    const others = openVectors(index, OTHER_SPACE);
    others.put(given.slice(0, 20).map((_, document) => ({ chunk: { key: keyOf(document), digest: 'digest 0', start: 0, length: `text 0 of document ${document}`.length }, vector: Float32Array.from({ length: OTHER_SPACE.dimensions }, (_unused, at) => Math.sin(document + at)) })));
    const other = openGraph(index, others);
    assert.equal(other.advance(TO_THE_END), 0);
    assert.deepEqual(other.save(true), { kind: 'saved', generation: 1, keys: 20 });
    other.close();
    dropVectorSpace(index, SPACE.id);
    const vectors = openVectors(index, SPACE);
    putCorpus(index, vectors, 0, given);
  });
  assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 1), graphFileName(SECOND_SPACE, 1)], 'the file of the dropped space is still there, unnamed');
  assertBuiltFromTheTable(directory, queries, answers);
  assert.deepEqual(graphFiles(directory), [graphFileName(SECOND_SPACE, 1)]);
  using(openSearchIndex({ directory }), (index) => {
    const other = openGraph(index, openVectors(index, OTHER_SPACE));
    assert.equal(other.nearest(Float32Array.from({ length: OTHER_SPACE.dimensions }, (_unused, at) => Math.sin(4 + at)), 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(4));
    other.close();
  });
}));

test('a graph whose space was dropped while it was open answers nothing of it and saves nothing', () => withDirectory((directory) => {
  const { given } = saved(directory, 31);
  opening(directory, ({ index, vectors, graph }) => {
    dropVectorSpace(index, SPACE.id);
    assert.deepEqual(graph.nearest(given[0] as Float32Array, K, EVERYWHERE), { hits: [], lacking: 0, method: 'graph' });
    assert.equal(graph.advance(TO_THE_END), 0);
    putCorpus(index, vectors, 0, given.slice(0, 50));
    assert.equal(graph.nearest(given[0] as Float32Array, K, EVERYWHERE).lacking, 50);
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(graph.nearest(given[7] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(7));
    assert.deepEqual(graph.save(true), { kind: 'not-saved', reason: 'superseded' });
  });
}));

test('versions that remove the vectors remove the records: the next graph builds from nothing and never loads the old file', () => withDirectory((directory) => {
  const { given, queries } = saved(directory, 32);
  const later = { ...INDEX_VERSIONS, vectorForm: INDEX_VERSIONS.vectorForm + 1 };
  using(openSearchIndexOfVersions(directory, later), (index) => {
    assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 1)]);
    const vectors = openVectors(index, SPACE);
    // The space is held again under the number it had, by other vectors: the documents in reverse.
    putCorpus(index, vectors, 0, given.toReversed());
    const graph = openGraph(index, vectors);
    assert.deepEqual(graphFiles(directory), [], 'the old file is removed');
    for (const query of queries) assert.deepEqual(graph.nearest(query, K, EVERYWHERE), { hits: [], lacking: COUNT, method: 'graph' });
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(graph.nearest(given[0] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(COUNT - 1));
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 1, keys: COUNT });
    graph.close();
  });
}));

test('vectors whose documents are put again after the text half was emptied are lacking until advance adds them', () => withDirectory((directory) => {
  const random = new Random(34);
  const count = SMALL_SCOPE_VECTORS + 300;
  const given = clusteredVectors(random, count, DIMENSIONS, CLUSTERS);
  opening(directory, ({ index, vectors, graph }) => {
    putCorpus(index, vectors, 0, given);
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 1, keys: count });
  });
  // A scope of more live vectors than a small scope has, which leaves some of the documents out.
  const inScope = SMALL_SCOPE_VECTORS + 150;
  const most: Scope = { kind: 'keys', keys: new Set(given.slice(0, inScope).map((_, document) => keyOf(document))) };
  const lackingOf = (graph: VectorGraph): number[] => [graph.nearest(given[0] as Float32Array, K, EVERYWHERE).lacking, graph.nearest(given[0] as Float32Array, K, most).lacking];
  const putAgain = (index: SearchIndex, documents: readonly number[]): void => index.transaction(() => { for (const document of documents) putDocument(index, document, 0); });
  const odd = given.map((_, document) => document).filter((document) => document % 2 === 1);
  const even = given.map((_, document) => document).filter((document) => document % 2 === 0);
  const assertWhole = (graph: VectorGraph): void => {
    for (let document = 0; document < count; document += 7) assert.equal(graph.nearest(given[document] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(document));
  };
  // An index of another word rule: its text half is emptied, its vectors and the record of the graph file stay.
  const laterText = { ...INDEX_VERSIONS, wordRule: INDEX_VERSIONS.wordRule + 1 };
  using(openSearchIndexOfVersions(directory, laterText), (index) => {
    const vectors = openVectors(index, SPACE);
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 0, withVector: 0 });
    // One graph starts from the file, and holds the keys of vectors that are not live; another starts empty.
    const fromFile = openGraph(index, vectors);
    sql(directory, "UPDATE vector_graph SET digest = 'other bytes'");
    const fromNothing = openGraph(index, vectors);
    for (const graph of [fromFile, fromNothing]) {
      assert.deepEqual(graph.nearest(given[0] as Float32Array, K, EVERYWHERE), { hits: [], lacking: 0, method: 'graph' }, 'no vector is live');
      assert.equal(graph.advance(TO_THE_END), 0);
    }
    putAgain(index, odd);
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: odd.length, withVector: odd.length }, 'the vectors of the documents put again are live again');
    assert.deepEqual(lackingOf(fromFile), [odd.length, 0], 'a scope of few live vectors is ranked exactly');
    assert.deepEqual(lackingOf(fromNothing), [odd.length, 0]);
    for (const graph of [fromFile, fromNothing]) {
      assert.equal(graph.advance(vectorsOnly(100)), odd.length - 100);
      assert.equal(graph.advance(TO_THE_END), 0);
      assert.equal(graph.nearest(given[1] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(1));
    }
    // The second graph has now passed the rows of the even documents, which were not live; they come back.
    putAgain(index, even);
    for (const graph of [fromFile, fromNothing]) {
      assert.deepEqual(lackingOf(graph), [even.length, inScope / 2], 'those that came back are counted, and under a scope those in scope');
      assert.equal(graph.advance(vectorsOnly(even.length - 1)), 1);
      assert.equal(graph.advance(TO_THE_END), 0);
      assert.deepEqual(lackingOf(graph), [0, 0]);
      assertWhole(graph);
      graph.close();
    }
  });
}));

test('an index made before the store recorded graph files gains the record and loses nothing', () => withDirectory((directory) => {
  const random = new Random(33);
  const given = clusteredVectors(random, 50, DIMENSIONS, CLUSTERS);
  using(openSearchIndex({ directory }), (index) => { putCorpus(index, openVectors(index, SPACE), 0, given); });
  sql(directory, 'DROP TABLE vector_graph');
  opening(directory, ({ vectors, graph }) => {
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 50, withVector: 50 });
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 1, keys: 50 });
  });
  opening(directory, ({ graph }) => assert.equal(graph.nearest(given[9] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(9)));
}));

test('a save that ends before its record is committed leaves the recorded generation and its file as they were', () => withDirectory((directory) => {
  const { given } = saved(directory, 35);
  const more = clusteredVectors(new Random(36), 20, DIMENSIONS, CLUSTERS);
  const interrupted = new Error('the saver ends here');
  const endingAfterRename: GraphFiles = { ...nodeGraphFiles, rename: (from, to) => { nodeGraphFiles.rename(from, to); throw interrupted; } };
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    putCorpus(index, vectors, COUNT, more);
    const graph = openVectorGraph(index, vectors, { clock: STOPPED_CLOCK, files: endingAfterRename });
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.throws(() => graph.save(true), interrupted);
    graph.close();
  });
  assert.deepEqual(records(directory), [{ space: FIRST_SPACE, generation: 1, last_id: COUNT, keys: COUNT }], 'the record is the one that was committed');
  assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 1), graphFileName(FIRST_SPACE, 2)], 'its file is still there, beside the file that was not recorded');
  opening(directory, ({ graph }) => {
    assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 1)], 'the file without a record is removed');
    const answer = graph.nearest(given[0] as Float32Array, 1, EVERYWHERE);
    assert.deepEqual([answer.hits[0]?.chunk.key, answer.lacking], [keyOf(0), more.length], 'the graph starts from the recorded file');
  });
}));

test('the file of the generation before is removed only when the next is recorded: a save that ends there leaves a record with its file', () => withDirectory((directory) => {
  const { given } = saved(directory, 44);
  const more = clusteredVectors(new Random(45), 20, DIMENSIONS, CLUSTERS);
  const interrupted = new Error('the saver ends here');
  const before = join(directory, graphFileName(FIRST_SPACE, 1));
  const endingAfterRemoval: GraphFiles = { ...nodeGraphFiles, remove: (path) => { nodeGraphFiles.remove(path); if (path === before) throw interrupted; } };
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    putCorpus(index, vectors, COUNT, more);
    const graph = openVectorGraph(index, vectors, { clock: STOPPED_CLOCK, files: endingAfterRemoval });
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.throws(() => graph.save(true), interrupted);
    graph.close();
  });
  assert.deepEqual(records(directory), [{ space: FIRST_SPACE, generation: 2, last_id: COUNT + more.length, keys: COUNT + more.length }]);
  assert.deepEqual(graphFiles(directory), [graphFileName(FIRST_SPACE, 2)]);
  opening(directory, ({ graph }) => {
    const answer = graph.nearest(given[0] as Float32Array, 1, EVERYWHERE);
    assert.deepEqual([answer.hits[0]?.chunk.key, answer.lacking], [keyOf(0), 0], 'the graph starts from the recorded file');
  });
}));

test('a graph opened before its space was held is of the space it was built from: dropped and held again, the space gets no file of it', () => withDirectory((directory) => {
  const random = new Random(37);
  const given = clusteredVectors(random, 30, DIMENSIONS, CLUSTERS);
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    const graph = openGraph(index, vectors);
    putCorpus(index, vectors, 0, given);
    assert.equal(graph.advance(TO_THE_END), 0);
    dropVectorSpace(index, SPACE.id);
    putCorpus(index, vectors, 0, given.toReversed());
    assert.deepEqual(graph.save(true), { kind: 'not-saved', reason: 'superseded' });
    assert.deepEqual([records(directory), graphFiles(directory)], [[], []]);
    // The graph answers from the table as before: its keys are of rows that are gone.
    assert.deepEqual(graph.nearest(given[0] as Float32Array, 1, EVERYWHERE), { hits: [], lacking: given.length, method: 'graph' });
    graph.close();
    // A graph opened before the space was held, and not dropped under it, saves.
    const second = openVectors(index, OTHER_SPACE);
    const other = openGraph(index, second);
    second.put(given.slice(0, 5).map((_, document) => ({ chunk: chunkOf(document, 0), vector: Float32Array.from({ length: OTHER_SPACE.dimensions }, (_unused, at) => Math.sin(document + at)) })));
    assert.equal(other.advance(TO_THE_END), 0);
    assert.deepEqual(other.save(true), { kind: 'saved', generation: 1, keys: 5 });
    other.close();
  });
}));

test('a space dropped while its graph is being saved: the save is lost, and nothing of it is left', () => withDirectory((directory) => {
  const given = corpus(directory, 38, 30);
  const one = openSearchIndex({ directory });
  const two = openSearchIndex({ directory });
  try {
    const vectors = openVectors(one, SPACE);
    // The other connection drops the space after the graph was written and before it is recorded.
    const droppedMeanwhile: GraphFiles = { ...nodeGraphFiles, digest: (path) => { dropVectorSpace(two, SPACE.id); return nodeGraphFiles.digest(path); } };
    const graph = openVectorGraph(one, vectors, { clock: STOPPED_CLOCK, files: droppedMeanwhile });
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.deepEqual(graph.save(true), { kind: 'not-saved', reason: 'superseded' });
    assert.deepEqual([records(directory), graphFiles(directory)], [[], []]);
    assert.deepEqual(graph.nearest(given[0] as Float32Array, 1, EVERYWHERE), { hits: [], lacking: 0, method: 'graph' });
    graph.close();
  } finally {
    one.close();
    two.close();
  }
}));

test('keys taken out between advance and save are not saved, and the record names the greatest id the file holds', () => withDirectory((directory) => {
  const given = corpus(directory, 39, 5);
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    const ids = vectors.read(0, 5).map((stored) => stored.id);
    const graph = openGraph(index, vectors);
    assert.equal(graph.advance(vectorsOnly(1)), 4);
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 1, keys: 1 });
    // The second vector is added, its document removed, and a search meets its key and takes it out.
    assert.equal(graph.advance(vectorsOnly(1)), 3);
    index.remove(keyOf(1));
    assert.deepEqual(graph.nearest(given[1] as Float32Array, 2, EVERYWHERE).hits.map((hit) => hit.chunk.key), [keyOf(0)]);
    assert.deepEqual(graph.save(true), { kind: 'not-saved', reason: 'nothing-new' }, 'the graph holds what its file holds');
    assert.deepEqual(records(directory), [{ space: FIRST_SPACE, generation: 1, last_id: ids[0], keys: 1 }]);
    // The third and the fourth are added and the fourth is taken out: the file holds the first and the third.
    assert.equal(graph.advance(vectorsOnly(2)), 1);
    index.remove(keyOf(3));
    assert.equal(graph.nearest(given[3] as Float32Array, 3, EVERYWHERE).hits.length, 2);
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 2, keys: 2 });
    assert.deepEqual(records(directory), [{ space: FIRST_SPACE, generation: 2, last_id: ids[2], keys: 2 }], 'the greatest id held, not the last one read');
    graph.close();
  });
  opening(directory, ({ graph }) => {
    const answer = graph.nearest(given[0] as Float32Array, 5, EVERYWHERE);
    assert.deepEqual([answer.hits.map((hit) => hit.chunk.key).toSorted(), answer.lacking], [[keyOf(0), keyOf(2)], 1], 'the fifth vector is lacking');
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(graph.nearest(given[4] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(4));
  });
}));

test('an unforced save counts the keys the graph holds beyond its file, not the vectors that were ever added', () => withDirectory((directory) => {
  const count = SAVE_MIN_VECTORS + 40;
  const given = corpus(directory, 41, count);
  using(openSearchIndex({ directory }), (index) => {
    const graph = openGraph(index, openVectors(index, SPACE));
    assert.equal(graph.advance(TO_THE_END), 0);
    // Fewer than a quarter of the keys are of vectors that are gone, so the graph is kept; searches take them out.
    for (let document = 0; document < 41; document++) index.remove(keyOf(document));
    for (let document = 0; document < 41; document++) graph.nearest(given[document] as Float32Array, 1, EVERYWHERE);
    assert.deepEqual(graph.save(false), { kind: 'not-saved', reason: 'below-threshold' }, `${count} were added, ${count - 41} are held`);
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 1, keys: count - 41 });
    graph.close();
  });
}));

test('a graph from a file of which too many vectors are not live is built again, before any search met them', () => withDirectory((directory) => {
  const given = corpus(directory, 42, 4);
  opening(directory, ({ graph }) => {
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 1, keys: 4 });
  });
  // The text half is emptied; two of the four documents are put again, and their vectors are live again.
  using(openSearchIndexOfVersions(directory, { ...INDEX_VERSIONS, wordRule: INDEX_VERSIONS.wordRule + 1 }), (index) => {
    const vectors = openVectors(index, SPACE);
    putDocument(index, 1, 0);
    putDocument(index, 3, 0);
    assert.ok(2 > STALE_KEYS_SHARE * 4);
    const graph = openGraph(index, vectors);
    assert.equal(graph.advance(vectorsOnly(1)), 1, 'the graph of four keys is discarded, one of the two live vectors is added, one is lacking');
    assert.deepEqual(graph.nearest(given[3] as Float32Array, 4, EVERYWHERE).hits.map((hit) => hit.chunk.key), [keyOf(1)]);
    assert.equal(graph.advance(TO_THE_END), 0);
    // The other two come back: they are counted, and added.
    putDocument(index, 0, 0);
    putDocument(index, 2, 0);
    assert.equal(graph.nearest(given[0] as Float32Array, 4, EVERYWHERE).lacking, 2);
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(graph.nearest(given[0] as Float32Array, 4, EVERYWHERE).hits.length, 4);
    graph.close();
  });
}));

test('code that deletes a space without knowing of the graph records still deletes it, and the record goes with it', () => withDirectory((directory) => {
  corpus(directory, 43, 20);
  // The index as the store made it before there were graph records, opened by this code and given a graph file.
  sql(directory, 'DROP TABLE vector_graph');
  opening(directory, ({ graph }) => {
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.deepEqual(graph.save(true), { kind: 'saved', generation: 1, keys: 20 });
  });
  assert.equal(records(directory).length, 1);
  // What dropVectorSpace did before: the vectors of the space, then the space.
  sql(directory, "DELETE FROM vector WHERE space IN (SELECT id FROM vector_space WHERE name = 'space'); DELETE FROM vector_space WHERE name = 'space';");
  assert.deepEqual(records(directory), []);
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    const graph = openGraph(index, vectors);
    assert.deepEqual(graphFiles(directory), []);
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 20, withVector: 0 });
    graph.close();
  });
}));
