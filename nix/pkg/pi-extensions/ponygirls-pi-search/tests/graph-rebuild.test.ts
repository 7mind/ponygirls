// A graph lives in memory only: each one is built from the table, and what the table loses or gains it follows.
import assert from 'node:assert/strict';
import test from 'node:test';
import { MAX_NEAREST, MAX_VECTOR_BATCH, SMALL_SCOPE_VECTORS, dropVectorSpace, openSearchIndex, openVectors, type Nearest, type Scope, type SearchIndex, type VectorGraph } from '../src/index.ts';
import { INDEX_VERSIONS, openSearchIndexOfVersions } from '../src/search-index.ts';
import { EVERYWHERE, Random, places, withIndex } from './support.ts';
import { TO_THE_END, assertHitsRight, clusteredVectors, keyOf, openGraph, putCorpus, putDocument, scoresOf, using, vectorsOnly, withDirectory } from './graph-support.ts';

const DIMENSIONS = 24;
const SPACE = { id: 'space', dimensions: DIMENSIONS };
const CLUSTERS = 12;
const K = 10;
const COUNT = 400;

const answersOf = (graph: VectorGraph, queries: readonly Float32Array[]): Nearest[] => queries.map((query) => graph.nearest(query, K, EVERYWHERE));
const NOTHING: Nearest = { hits: [], lacking: 0, method: 'graph' };

for (const place of places()) {
  test(`${place.name}: a graph opened after another was closed is built from the table alone and gives the same answers`, () => withIndex(place, (index) => {
    const random = new Random(51);
    const vectors = openVectors(index, SPACE);
    const given = clusteredVectors(random, COUNT, DIMENSIONS, CLUSTERS);
    putCorpus(index, vectors, 0, given);
    const queries = clusteredVectors(random, 40, DIMENSIONS, CLUSTERS);
    const first = openGraph(index, vectors);
    assert.equal(first.advance(TO_THE_END), 0);
    const answers = answersOf(first, queries);
    first.close();
    const second = openGraph(index, vectors);
    for (const query of queries) assert.deepEqual(second.nearest(query, K, EVERYWHERE), { hits: [], lacking: COUNT, method: 'graph' }, 'a graph starts empty');
    // In slices this time; insertion is on one thread in the order of the ids, so the graph is the same graph.
    for (let lacking = COUNT; lacking > 0;) lacking = second.advance(vectorsOnly(37));
    assert.deepEqual(answersOf(second, queries), answers);
    second.close();
  }));

  test(`${place.name}: a space dropped leaves a graph that answers nothing and lacks nothing until vectors are put`, () => withIndex(place, (index) => {
    const random = new Random(52);
    const vectors = openVectors(index, SPACE);
    const given = clusteredVectors(random, COUNT, DIMENSIONS, CLUSTERS);
    putCorpus(index, vectors, 0, given);
    const graph = openGraph(index, vectors);
    assert.equal(graph.advance(TO_THE_END), 0);
    dropVectorSpace(index, SPACE.id);
    const fresh = openGraph(index, vectors);
    for (const each of [graph, fresh]) {
      assert.deepEqual(each.nearest(given[0] as Float32Array, K, EVERYWHERE), NOTHING);
      assert.equal(each.advance(TO_THE_END), 0);
      assert.deepEqual(each.nearest(given[0] as Float32Array, K, EVERYWHERE), NOTHING);
    }
    // The space held again, by the vectors in reverse: the graphs take them in.
    putCorpus(index, vectors, 0, given.toReversed());
    for (const each of [graph, fresh]) {
      assert.deepEqual(each.nearest(given[0] as Float32Array, K, EVERYWHERE), { hits: [], lacking: COUNT, method: 'graph' });
      assert.equal(each.advance(TO_THE_END), 0);
      assert.equal(each.nearest(given[0] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(COUNT - 1));
      each.close();
    }
  }));
}

test('versions that remove the vectors leave a graph that answers nothing and lacks nothing until vectors are put', () => withDirectory((directory) => {
  const random = new Random(53);
  const given = clusteredVectors(random, COUNT, DIMENSIONS, CLUSTERS);
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    putCorpus(index, vectors, 0, given);
    const graph = openGraph(index, vectors);
    assert.equal(graph.advance(TO_THE_END), 0);
    graph.close();
  });
  using(openSearchIndexOfVersions(directory, { ...INDEX_VERSIONS, vectorForm: INDEX_VERSIONS.vectorForm + 1 }), (index) => {
    const vectors = openVectors(index, SPACE);
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: COUNT, withVector: 0 });
    const graph = openGraph(index, vectors);
    assert.deepEqual(graph.nearest(given[0] as Float32Array, K, EVERYWHERE), NOTHING);
    assert.equal(graph.advance(TO_THE_END), 0);
    vectors.put(vectors.missing(MAX_VECTOR_BATCH).map((chunk) => ({ chunk, vector: given[Number(chunk.key.slice(-5))] as Float32Array })));
    assert.deepEqual(graph.nearest(given[0] as Float32Array, K, EVERYWHERE), { hits: [], lacking: COUNT, method: 'graph' });
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(graph.nearest(given[7] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(7));
    graph.close();
  });
}));

test('two connections to one index, each with its graph: a vector put through one is added by the other, a document removed through one is not answered by the other', () => withDirectory((directory) => {
  const random = new Random(54);
  const given = clusteredVectors(random, COUNT, DIMENSIONS, CLUSTERS);
  const one = openSearchIndex({ directory });
  const two = openSearchIndex({ directory });
  try {
    const first = openGraph(one, openVectors(one, SPACE));
    const second = openGraph(two, openVectors(two, SPACE));
    putCorpus(one, openVectors(one, SPACE), 0, given.slice(0, COUNT - 100));
    assert.equal(first.advance(TO_THE_END), 0);
    assert.equal(second.advance(TO_THE_END), 0);
    putCorpus(two, openVectors(two, SPACE), COUNT - 100, given.slice(COUNT - 100));
    assert.equal(first.nearest(given[0] as Float32Array, K, EVERYWHERE).lacking, 100);
    assert.equal(first.advance(TO_THE_END), 0);
    assert.equal(second.advance(TO_THE_END), 0);
    for (const graph of [first, second]) {
      for (const document of [0, COUNT - 1]) assert.equal(graph.nearest(given[document] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(document));
    }
    one.remove(keyOf(8));
    putDocument(one, 9, 1);
    for (const graph of [first, second]) {
      for (const document of [8, 9]) {
        const answer = graph.nearest(given[document] as Float32Array, MAX_NEAREST, EVERYWHERE);
        assert.deepEqual([answer.hits.length, answer.lacking], [MAX_NEAREST, 0]);
        assert.ok(answer.hits.every((hit) => hit.chunk.key !== keyOf(8) && hit.chunk.key !== keyOf(9)));
      }
      graph.close();
    }
  } finally {
    one.close();
    two.close();
  }
}));

test('an id is live once: documents put again after the text half was emptied are taken in by advance alone, by a graph that was built before they came back', () => withDirectory((directory) => {
  const random = new Random(55);
  const count = SMALL_SCOPE_VECTORS + 300;
  const given = clusteredVectors(random, count, DIMENSIONS, CLUSTERS);
  const queries = clusteredVectors(random, 30, DIMENSIONS, CLUSTERS);
  const oldIds = using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    putCorpus(index, vectors, 0, given);
    return [0, MAX_VECTOR_BATCH].flatMap((page) => vectors.read(page, MAX_VECTOR_BATCH).map((stored) => stored.id));
  });
  assert.deepEqual(oldIds, given.map((_, document) => document + 1));
  // A scope of more live vectors than a small scope has, which leaves some of the documents out.
  const inScope = SMALL_SCOPE_VECTORS + 150;
  const most: Scope = { kind: 'keys', keys: new Set(given.slice(0, inScope).map((_, document) => keyOf(document))) };
  const lackingOf = (graph: VectorGraph): number[] => [graph.nearest(given[0] as Float32Array, K, EVERYWHERE).lacking, graph.nearest(given[0] as Float32Array, K, most).lacking];
  const putAgain = (index: SearchIndex, documents: readonly number[]): void => index.transaction(() => { for (const document of documents) putDocument(index, document, 0); });
  const odd = given.map((_, document) => document).filter((document) => document % 2 === 1);
  const even = given.map((_, document) => document).filter((document) => document % 2 === 0);
  // An index of another word rule: its text half is emptied, its vectors stay and are not live.
  using(openSearchIndexOfVersions(directory, { ...INDEX_VERSIONS, wordRule: INDEX_VERSIONS.wordRule + 1 }), (index) => {
    const vectors = openVectors(index, SPACE);
    const graph = openGraph(index, vectors);
    assert.deepEqual(graph.nearest(given[0] as Float32Array, K, EVERYWHERE), NOTHING, 'no vector is live');
    assert.equal(graph.advance(TO_THE_END), 0);
    putAgain(index, odd);
    assert.deepEqual(lackingOf(graph), [odd.length, 0], 'a scope of few live vectors is ranked exactly');
    assert.equal(graph.advance(vectorsOnly(100)), odd.length - 100);
    assert.equal(graph.advance(TO_THE_END), 0);
    // The graph is built, and its last id is above the old ids of the even documents. They come back under new
    // ids, above it: advance alone takes them in.
    putAgain(index, even);
    assert.deepEqual(vectors.stored(oldIds.slice(0, MAX_VECTOR_BATCH)), [], 'no old id is live again');
    assert.deepEqual(lackingOf(graph), [even.length, inScope / 2], 'those that came back are counted, and under a scope those in scope');
    assert.equal(graph.advance(vectorsOnly(even.length - 1)), 1);
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.deepEqual(lackingOf(graph), [0, 0]);
    for (let document = 0; document < count; document += 7) assert.equal(graph.nearest(given[document] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(document));
    for (const query of queries) {
      const answer = graph.nearest(query, K, EVERYWHERE);
      assertHitsRight(answer, scoresOf(vectors.exact(query, MAX_NEAREST, { kind: 'keys', keys: new Set(answer.hits.map((hit) => hit.chunk.key)) })), K);
      assert.equal(answer.hits.length, K);
    }
    graph.close();
  });
}));
