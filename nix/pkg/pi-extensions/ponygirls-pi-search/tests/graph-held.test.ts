// `nearestHeld`: an answer that ranks no vector the graph does not hold, also in a scope of few keys.
import assert from 'node:assert/strict';
import test from 'node:test';
import { openVectors, type Scope } from '../src/index.ts';
import { EVERYWHERE, Random, places, withIndex } from './support.ts';
import { TO_THE_END, assertHitsRight, clusteredVectors, keyOf, openGraph, putCorpus, scoresOf, vectorsOnly } from './graph-support.ts';

const DIMENSIONS = 16;
const SPACE = { id: 'space', dimensions: DIMENSIONS };
const COUNT = 60;
const K = 10;
const keysOf = (from: number, to: number): Scope => ({ kind: 'keys', keys: new Set(Array.from({ length: to - from }, (_unused, at) => keyOf(from + at))) });

for (const place of places()) {
  test(`${place.name}: nearestHeld ranks only vectors that the graph holds and counts the rest, where nearest ranks a scope of few keys from the store`, () => withIndex(place, (index) => {
    const random = new Random(71);
    const vectors = openVectors(index, SPACE);
    putCorpus(index, vectors, 0, clusteredVectors(random, COUNT, DIMENSIONS, 4));
    const graph = openGraph(index, vectors);
    const [query] = clusteredVectors(random, 1, DIMENSIONS, 4) as [Float32Array];
    // The graph has taken in the vectors of the first twenty documents.
    assert.equal(graph.advance(vectorsOnly(20)), COUNT - 20);
    const held = keysOf(0, 20);
    const across = keysOf(15, 30);
    const behind = keysOf(30, 45);

    // A scope the graph holds whole is ranked from the store, as nearest ranks it.
    assert.deepEqual(graph.nearestHeld(query, K, held), graph.nearest(query, K, held));
    assert.equal(graph.nearestHeld(query, K, held).method, 'exact');
    // A scope it holds a part of: the part is ranked, with the scores and the order of the exact ranking of that
    // part, and the rest is counted.
    const partly = graph.nearestHeld(query, K, across);
    assert.deepEqual([partly.lacking, partly.method], [10, 'graph']);
    assert.deepEqual(partly.hits, vectors.exact(query, K, keysOf(15, 20)));
    assertHitsRight(partly, scoresOf(vectors.exact(query, 100, keysOf(15, 20))), K);
    // A scope it holds nothing of.
    assert.deepEqual(graph.nearestHeld(query, K, behind), { hits: [], lacking: 15, method: 'graph' });
    // The standalone answer is as it was: every stored vector of a small scope, and nothing lacking.
    assert.deepEqual(graph.nearest(query, K, behind), { hits: vectors.exact(query, K, behind), lacking: 0, method: 'exact' });
    assert.deepEqual(graph.nearestHeld(query, K, EVERYWHERE), graph.nearest(query, K, EVERYWHERE));

    // Built to the end, the two agree under every scope.
    assert.equal(graph.advance(TO_THE_END), 0);
    for (const scope of [held, across, behind, EVERYWHERE]) assert.deepEqual(graph.nearestHeld(query, K, scope), graph.nearest(query, K, scope));
    graph.close();
  }));
}
