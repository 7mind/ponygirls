// What a graph answers: only chunks of the index now, in scope, each with the score of its own stored vector, and
// a true count of the live vectors it did not consider.
import assert from 'node:assert/strict';
import test from 'node:test';
import {
  ADVANCE_PAGE_VECTORS, MAX_NEAREST, SMALL_SCOPE_VECTORS, STALE_KEYS_SHARE, VectorRefusal, nodeGraphFiles, openVectorGraph, openVectors,
  type Scope, type SearchIndex, type VectorGraph, type Vectors,
} from '../src/index.ts';
import { EVERYWHERE, Random, places, withIndex } from './support.ts';
import {
  SteppingClock, TO_THE_END, assertHitsRight, chunkOf, clusteredVectors, graphRefusal, keyOf, openGraph, putCorpus, putDocument, scoresOf, vectorsOnly,
} from './graph-support.ts';
import { randomVector } from './vector-support.ts';

const DIMENSIONS = 24;
const SPACE = { id: 'space', dimensions: DIMENSIONS };
const CLUSTERS = 12;
const K = 10;

interface Fixture { readonly index: SearchIndex; readonly vectors: Vectors; readonly graph: VectorGraph; readonly given: readonly Float32Array[]; readonly random: Random }

/** An index with `count` documents and their vectors, and a graph that holds none of them yet. */
function withCorpus(place: ReturnType<typeof places>[number], seed: number, count: number, body: (fixture: Fixture) => void): void {
  withIndex(place, (index) => {
    const random = new Random(seed);
    const vectors = openVectors(index, SPACE);
    const given = clusteredVectors(random, count, DIMENSIONS, CLUSTERS);
    putCorpus(index, vectors, 0, given);
    const graph = openGraph(index, vectors);
    try { body({ index, vectors, graph, given, random }); } finally { graph.close(); }
  });
}

/** The scores `Vectors.exact` gives the chunks under the keys of `answer`'s hits, within `scope`. */
function exactScores(vectors: Vectors, query: Float32Array, hitKeys: readonly string[], scope: Scope): Map<string, number> {
  const keys = new Set(hitKeys.filter((key) => scope.kind === 'all' || scope.keys.has(key)));
  return scoresOf(vectors.exact(query, MAX_NEAREST, { kind: 'keys', keys }));
}

function assertRight(vectors: Vectors, graph: VectorGraph, query: Float32Array, k: number, scope: Scope): void {
  const answer = graph.nearest(query, k, scope);
  assertHitsRight(answer, exactScores(vectors, query, answer.hits.map((hit) => hit.chunk.key), scope), k);
}

const keysOf = (documents: readonly number[]): Scope => ({ kind: 'keys', keys: new Set(documents.map(keyOf)) });
const range = (from: number, to: number): number[] => Array.from({ length: to - from }, (_, at) => from + at);

for (const place of places()) {
  test(`${place.name}: every hit is a live chunk in scope with the score of its own stored vector, also after documents were replaced and removed`, () => withCorpus(place, 1, 2_000, ({ index, vectors, graph, given, random }) => {
    assert.equal(graph.advance(TO_THE_END), 0);
    // A fifth of the documents is replaced by another text, half of those with a new vector; a tenth is removed.
    for (let document = 0; document < given.length; document += 5) {
      putDocument(index, document, 1);
      if (document % 10 === 0) vectors.put([{ chunk: chunkOf(document, 1), vector: randomVector(random, DIMENSIONS) }]);
    }
    for (let document = 3; document < given.length; document += 10) index.remove(keyOf(document));
    // Everything, a scope that is ranked exactly, and a scope of more live vectors than that, which the graph answers.
    const large = keysOf(range(200, given.length));
    const scopes: Scope[] = [EVERYWHERE, keysOf(range(0, 40)), large];
    assert.ok(vectors.counts(large).withVector > SMALL_SCOPE_VECTORS);
    const queries = [...clusteredVectors(random, 60, DIMENSIONS, CLUSTERS), ...given.slice(0, 40), ...given.slice(200, 240)];
    for (const query of queries) {
      for (const scope of scopes) for (const k of [1, K, MAX_NEAREST]) assertRight(vectors, graph, query, k, scope);
      assert.deepEqual(scopes.map((scope) => graph.nearest(query, K, scope).method), ['graph', 'exact', 'graph']);
    }
    // The vectors put for replaced documents are not in the graph yet: the answers were right without them.
    assert.equal(graph.advance(TO_THE_END), 0);
    for (const query of queries) for (const scope of scopes) assertRight(vectors, graph, query, K, scope);
  }));

  test(`${place.name}: lacking counts every live vector in scope that the graph does not hold`, () => withCorpus(place, 2, 300, ({ index, vectors, graph, given, random }) => {
    const query = given[7] as Float32Array;
    const some = keysOf(range(0, 2 * SMALL_SCOPE_VECTORS));
    assert.deepEqual(graph.nearest(query, K, EVERYWHERE), { hits: [], lacking: 300, method: 'graph' }, 'an empty graph answers no hits and counts every vector');
    assert.equal(graph.advance(vectorsOnly(150)), 150);
    const half = graph.nearest(query, K, EVERYWHERE);
    assert.deepEqual([half.hits.length, half.lacking, half.method], [K, 150, 'graph']);
    assert.ok(half.hits.every((hit) => hit.chunk.key < keyOf(150)), 'only the half that the graph holds is answered from');
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(graph.nearest(query, K, EVERYWHERE).lacking, 0);
    // Vectors put after the graph caught up are lacking until the next advance.
    const more = clusteredVectors(random, 2 * SMALL_SCOPE_VECTORS, DIMENSIONS, CLUSTERS);
    putCorpus(index, vectors, 300, more);
    assert.equal(graph.nearest(query, K, EVERYWHERE).lacking, more.length);
    assert.deepEqual([graph.nearest(query, K, some).lacking, graph.nearest(query, K, some).method], [2 * SMALL_SCOPE_VECTORS - 300, 'graph'], 'under a scope only those in scope are counted');
    // A document removed takes its vector out of the count; one replaced without a new vector has none to lack.
    index.remove(keyOf(300));
    putDocument(index, 301, 1);
    assert.equal(graph.nearest(query, K, EVERYWHERE).lacking, more.length - 2);
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(graph.nearest(more[5] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(305));
  }));

  test(`${place.name}: advance stops at the number of vectors and at the time, resumes where it stopped, and adds each vector once`, () => withIndex(place, (index) => {
    const random = new Random(3);
    const vectors = openVectors(index, SPACE);
    const count = 3 * ADVANCE_PAGE_VECTORS + 10;
    const given = clusteredVectors(random, count, DIMENSIONS, CLUSTERS);
    putCorpus(index, vectors, 0, given);
    // The clock is read once when advance begins and once before each insertion, and tells 10 more each time.
    const graph = openVectorGraph(index, vectors, { clock: new SteppingClock(10), files: nodeGraphFiles });
    assert.equal(graph.advance({ vectors: 7, milliseconds: 1_000_000 }), count - 7, 'the number of vectors ends the budget');
    assert.equal(graph.advance({ vectors: 1_000, milliseconds: 45 }), count - 7 - 4, 'the time ends the budget: readings at 10, 20, 30 and 40 are within 45 of the first');
    assert.equal(graph.advance({ vectors: ADVANCE_PAGE_VECTORS + 3, milliseconds: 1_000_000 }), count - 7 - 4 - ADVANCE_PAGE_VECTORS - 3, 'a budget of more than one reading');
    const held = 7 + 4 + ADVANCE_PAGE_VECTORS + 3;
    for (const document of [0, 6, 7, 10, 11, held - 1]) assert.equal(graph.nearest(given[document] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(document), `document ${document} is held`);
    assert.ok(graph.nearest(given[held] as Float32Array, MAX_NEAREST, EVERYWHERE).hits.every((hit) => hit.chunk.key < keyOf(held)), 'the vectors are added in the order of their ids');
    assert.equal(graph.advance({ vectors: 1_000, milliseconds: 1_000_000 }), 0);
    assert.equal(graph.advance({ vectors: 1_000, milliseconds: 1_000_000 }), 0, 'nothing is left to add');
    // Each vector once: a second insertion of a key would be refused by the addon, and every vector answers for itself.
    for (let document = 0; document < count; document++) {
      const first = graph.nearest(given[document] as Float32Array, 2, EVERYWHERE).hits;
      assert.deepEqual([first.length, first[0]?.chunk.key], [2, keyOf(document)]);
    }
    for (const budget of [{ vectors: 0, milliseconds: 1 }, { vectors: 1.5, milliseconds: 1 }, { vectors: 1, milliseconds: 0 }, { vectors: 1, milliseconds: Number.NaN }]) {
      assert.deepEqual(graphRefusal(() => graph.advance(budget)), { kind: 'budget-out-of-range', ...budget });
    }
    graph.close();
  }));

  test(`${place.name}: a scope of keys returns only chunks of those keys, and k of them when it has k; a small scope is ranked exactly`, () => withIndex(place, (index) => {
    const random = new Random(4);
    const vectors = openVectors(index, SPACE);
    // Three clusters; the documents of each are a scope of more vectors than a small scope has.
    const perCluster = SMALL_SCOPE_VECTORS + 60;
    const given = clusteredVectors(random, 3 * perCluster, DIMENSIONS, 3);
    putCorpus(index, vectors, 0, given);
    const graph = openGraph(index, vectors);
    assert.equal(graph.advance(TO_THE_END), 0);
    const ofCluster = (cluster: number): number[] => range(0, given.length).filter((document) => document % 3 === cluster);
    for (const query of [given[0], given[1], given[2], given[300]] as Float32Array[]) {
      for (const cluster of [0, 1, 2]) {
        // For a query of another cluster the nearest vectors of the graph are all outside the scope: it is asked for more.
        const scope = keysOf(ofCluster(cluster));
        const answer = graph.nearest(query, K, scope);
        assert.deepEqual([answer.hits.length, answer.lacking, answer.method], [K, 0, 'graph']);
        assert.ok(answer.hits.every((hit) => scope.kind === 'keys' && scope.keys.has(hit.chunk.key)), 'only chunks of the scope');
        assertRight(vectors, graph, query, K, scope);
      }
      assert.equal(graph.nearest(query, K, EVERYWHERE).method, 'graph');
    }
    const query = given[4] as Float32Array;
    // A scope of exactly k vectors, and one at the bound of a small scope: ranked exactly, and nothing is lacking.
    for (const documents of [range(500, 500 + K), range(0, SMALL_SCOPE_VECTORS)]) {
      const scope = keysOf(documents);
      assert.deepEqual(graph.nearest(query, K, scope), { hits: vectors.exact(query, K, scope), lacking: 0, method: 'exact' });
    }
    assert.equal(graph.nearest(query, K, keysOf(range(0, SMALL_SCOPE_VECTORS + 1))).method, 'graph', 'one vector more than a small scope has');
    assert.deepEqual(graph.nearest(query, K, keysOf([])), { hits: [], lacking: 0, method: 'exact' });
    assert.deepEqual(graph.nearest(query, K, { kind: 'keys', keys: new Set(['not a document', '\ud800']) }), { hits: [], lacking: 0, method: 'exact' });
    // A small scope is answered in full also by a graph that holds nothing.
    const empty = openGraph(index, vectors);
    assert.deepEqual(empty.nearest(query, K, keysOf(range(500, 520))), { hits: vectors.exact(query, K, keysOf(range(500, 520))), lacking: 0, method: 'exact' });
    assert.deepEqual(empty.nearest(query, K, keysOf(ofCluster(1))), { hits: [], lacking: perCluster, method: 'graph' });
    assert.deepEqual(empty.nearest(query, K, EVERYWHERE), { hits: [], lacking: given.length, method: 'graph' });
    empty.close();
    graph.close();
  }));

  test(`${place.name}: a replaced or removed document is never among the hits, and its key leaves the graph`, () => withCorpus(place, 5, 200, ({ index, vectors, graph, given }) => {
    assert.equal(graph.advance(TO_THE_END), 0);
    const other = openGraph(index, vectors);
    assert.equal(other.advance(TO_THE_END), 0);
    index.remove(keyOf(10));
    putDocument(index, 11, 1);
    for (const each of [graph, other]) {
      for (const document of [10, 11]) {
        const answer = each.nearest(given[document] as Float32Array, MAX_NEAREST, EVERYWHERE);
        assert.equal(answer.hits.length, MAX_NEAREST, 'the graph is asked again for what the dropped keys left open');
        assert.ok(answer.hits.every((hit) => hit.chunk.key !== keyOf(10) && hit.chunk.key !== keyOf(11)));
        assert.equal(answer.lacking, 0);
      }
    }
    // The same key with the first text again has no vector: the one that was stored went with the replacement.
    putDocument(index, 11, 0);
    assert.ok(graph.nearest(given[11] as Float32Array, MAX_NEAREST, EVERYWHERE).hits.every((hit) => hit.chunk.key !== keyOf(11)));
    vectors.put([{ chunk: chunkOf(11, 0), vector: given[11] as Float32Array }]);
    assert.equal(graph.nearest(given[11] as Float32Array, 1, EVERYWHERE).lacking, 1);
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(other.advance(TO_THE_END), 0);
    for (const each of [graph, other]) assert.equal(each.nearest(given[11] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(11));
    other.close();
  }));

  test(`${place.name}: a graph of which more keys are gone than the share allows is built again by advance`, () => withCorpus(place, 6, 200, ({ index, graph, given }) => {
    assert.equal(graph.advance(TO_THE_END), 0);
    const allowed = STALE_KEYS_SHARE * given.length;
    for (let document = 0; document < allowed; document++) index.remove(keyOf(document));
    assert.equal(graph.advance(vectorsOnly(5)), 0, 'at the share the graph is kept: it lacks nothing');
    index.remove(keyOf(allowed));
    const live = given.length - allowed - 1;
    assert.equal(graph.advance(vectorsOnly(5)), live - 5, 'above the share the graph is discarded, and this advance began to build it again');
    const partly = graph.nearest(given[199] as Float32Array, K, EVERYWHERE);
    assert.deepEqual([partly.hits.length, partly.lacking], [5, live - 5], 'until it is built, nearest answers from what is there and counts the rest');
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.equal(graph.nearest(given[199] as Float32Array, 1, EVERYWHERE).hits[0]?.chunk.key, keyOf(199));
    assert.equal(graph.nearest(given[0] as Float32Array, MAX_NEAREST, EVERYWHERE).hits.length, MAX_NEAREST);
  }));

  test(`${place.name}: advance and save are refused inside a transaction; nearest answers there from the graph as it is, checked against the transaction's view`, () => withCorpus(place, 7, 120, ({ index, vectors, graph, given, random }) => {
    assert.equal(graph.advance(TO_THE_END), 0);
    const query = given[30] as Float32Array;
    const before = graph.nearest(query, K, EVERYWHERE);
    assert.equal(before.hits[0]?.chunk.key, keyOf(30));
    const undone = new Error('taken back');
    assert.throws(() => index.transaction(() => {
      assert.deepEqual(graphRefusal(() => graph.advance(TO_THE_END)), { kind: 'in-transaction', operation: 'advance' });
      assert.deepEqual(graphRefusal(() => graph.save(true)), { kind: 'in-transaction', operation: 'save' });
      assert.deepEqual(graphRefusal(() => openGraph(index, vectors)), { kind: 'in-transaction', operation: 'open' });
      index.remove(keyOf(30));
      putCorpus(index, vectors, 120, clusteredVectors(random, 3, DIMENSIONS, CLUSTERS));
      const inside = graph.nearest(query, K, EVERYWHERE);
      assert.ok(inside.hits.every((hit) => hit.chunk.key !== keyOf(30)), 'a document removed in the transaction is not answered');
      assert.deepEqual([inside.hits.length, inside.lacking], [K, 3], 'the vectors put in the transaction are counted as lacking');
      assertRight(vectors, graph, query, K, EVERYWHERE);
      throw undone;
    }), undone);
    // The transaction was taken back: the document is in the index, and the graph still holds its vector.
    assert.deepEqual(graph.nearest(query, K, EVERYWHERE), before);
    assert.equal(graph.advance(TO_THE_END), 0);
    index.transaction(() => {
      index.remove(keyOf(31));
      assert.ok(graph.nearest(given[31] as Float32Array, K, EVERYWHERE).hits.every((hit) => hit.chunk.key !== keyOf(31)));
    });
    assert.ok(graph.nearest(given[31] as Float32Array, K, EVERYWHERE).hits.every((hit) => hit.chunk.key !== keyOf(31)), 'and after the transaction was committed');
  }));

  test(`${place.name}: the query and k are checked as the exact ranking checks them, and a closed graph refuses`, () => withCorpus(place, 8, 20, ({ vectors, graph, given }) => {
    graph.advance(TO_THE_END);
    const query = given[0] as Float32Array;
    const reasonOf = (call: () => unknown): unknown => {
      try { call(); } catch (error) { assert.ok(error instanceof VectorRefusal, String(error)); return error.reason; }
      return assert.fail('answered, not refused');
    };
    const calls: ((target: { nearest: VectorGraph['nearest'] } | { nearest: Vectors['exact'] }) => unknown)[] = [
      (target) => target.nearest(query, 0, EVERYWHERE),
      (target) => target.nearest(query, MAX_NEAREST + 1, EVERYWHERE),
      (target) => target.nearest(query, 1.5, EVERYWHERE),
      (target) => target.nearest(query.subarray(1), K, EVERYWHERE),
      (target) => target.nearest(new Float32Array(DIMENSIONS), K, EVERYWHERE),
      (target) => target.nearest(query.with(3, Number.POSITIVE_INFINITY), K, EVERYWHERE),
    ];
    const exactly = { nearest: (asked: Float32Array, k: number, scope: Scope) => vectors.exact(asked, k, scope) };
    for (const call of calls) assert.deepEqual(reasonOf(() => call(graph)), reasonOf(() => call(exactly)));
    // A query of another length than 1 is brought to unit length: the answer is that of its direction.
    const longer = query.map((value) => value * 7);
    assertRight(vectors, graph, longer, K, EVERYWHERE);
    assert.deepEqual(graph.nearest(longer, K, EVERYWHERE).hits.map((hit) => hit.chunk), graph.nearest(query, K, EVERYWHERE).hits.map((hit) => hit.chunk));
    assert.equal(graph.agreement([], K), 1);
    graph.close();
    for (const call of [() => graph.nearest(query, K, EVERYWHERE), () => graph.advance(TO_THE_END), () => graph.save(true), () => graph.agreement([query], K)]) {
      assert.deepEqual(graphRefusal(call), { kind: 'closed' });
    }
  }));
  test(`${place.name}: a space held with other dimensions than the graph's is refused, as the vectors refuse it`, () => withIndex(place, (index) => {
    index.put({ key: 'k', digest: 'd', text: 'a text' });
    const flat = openVectors(index, { id: 'space', dimensions: 2 });
    const graph = openGraph(index, flat);
    assert.deepEqual(graph.nearest(Float32Array.of(1, 0), 1, EVERYWHERE), { hits: [], lacking: 0, method: 'graph' });
    // Another handle holds the space first, with three dimensions: its vector is none of the graph's space.
    openVectors(index, { id: 'space', dimensions: 3 }).put([{ chunk: { key: 'k', digest: 'd', start: 0, length: 6 }, vector: Float32Array.of(1, 2, 3) }]);
    const refused = { kind: 'space-of-other-dimensions', id: 'space', dimensions: 2, held: 3 };
    const reasonOf = (call: () => unknown): unknown => {
      try { call(); } catch (error) { assert.ok(error instanceof VectorRefusal, String(error)); return error.reason; }
      return assert.fail('answered, not refused');
    };
    assert.deepEqual(reasonOf(() => flat.counts(EVERYWHERE)), refused);
    for (const scope of [EVERYWHERE, keysOf([0])]) assert.deepEqual(reasonOf(() => graph.nearest(Float32Array.of(1, 0), 1, scope)), refused);
    assert.deepEqual(reasonOf(() => graph.advance(TO_THE_END)), refused);
    assert.deepEqual(reasonOf(() => openGraph(index, flat)), refused);
    graph.close();
  }));
}

test('an index in memory has a graph in memory and no file', () => {
  const [memory] = places();
  if (memory === undefined) throw new Error('no place in memory');
  withCorpus(memory, 9, 30, ({ graph }) => {
    assert.equal(graph.advance(TO_THE_END), 0);
    assert.deepEqual(graph.save(true), { kind: 'not-saved', reason: 'in-memory' });
  });
});
