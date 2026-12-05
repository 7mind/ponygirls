// The graph measured against the exact ranking, at the settings it is built and searched under.
import assert from 'node:assert/strict';
import test from 'node:test';
import { MAX_NEAREST, openSearchIndex, openVectors } from '../src/index.ts';
import { EVERYWHERE, Random } from './support.ts';
import { TO_THE_END, clusteredVectors, nameOf, openGraph, putCorpus, scoresOf, using, vectorsOnly } from './graph-support.ts';

const DIMENSIONS = 64;
const SPACE = { id: 'space', dimensions: DIMENSIONS };
const VECTORS = 6_000;
const CLUSTERS = 40;
const QUERIES = 300;
const K = 10;
/** How many of the queries measure the graph while it is empty and while it holds half of the vectors. */
const FEWER_QUERIES = 40;
/** Observed: 0.99867 (2,996 of the 3,000 exact nearest returned), the same at every run, since insertion is on one
 *  thread. The bound is a few points under it. */
const LEAST_AGREEMENT = 0.97;

test('the graph returns nearly all of the exact ten nearest; half a graph returns about half', (context) => using(openSearchIndex({ directory: null }), (index) => {
  const random = new Random(41);
  const vectors = openVectors(index, SPACE);
  putCorpus(index, vectors, 0, clusteredVectors(random, VECTORS, DIMENSIONS, CLUSTERS));
  const queries = clusteredVectors(random, QUERIES, DIMENSIONS, CLUSTERS);
  const graph = openGraph(index, vectors);
  assert.equal(graph.agreement(queries.slice(0, FEWER_QUERIES), K), 0, 'an empty graph returns none of them');
  assert.equal(graph.advance(vectorsOnly(VECTORS / 2)), VECTORS / 2);
  const half = graph.agreement(queries.slice(0, FEWER_QUERIES), K);
  assert.ok(half > 0.3 && half < 0.7, `half a graph agrees on ${half}`);
  assert.equal(graph.advance(TO_THE_END), 0);
  const agreement = graph.agreement(queries, K);
  context.diagnostic(`agreement of the graph with the exact ranking: ${agreement} over ${QUERIES} queries on ${VECTORS} vectors of ${DIMENSIONS} dimensions`);
  assert.ok(agreement >= LEAST_AGREEMENT, `the graph agrees on ${agreement}, below ${LEAST_AGREEMENT}`);
  // What agreement counts, written out for one query.
  const query = queries[0] as Float32Array;
  const exact = scoresOf(vectors.exact(query, MAX_NEAREST, EVERYWHERE));
  const returned = graph.nearest(query, MAX_NEAREST, EVERYWHERE).hits.filter((hit) => exact.has(nameOf(hit.chunk))).length;
  assert.equal(graph.agreement([query], MAX_NEAREST), returned / MAX_NEAREST);
  graph.close();
}));
