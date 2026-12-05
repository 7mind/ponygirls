// The check of the flake's package `usearch-node`: the addon, linked as
// `node_modules/usearch`, builds, searches, saves and maps an index under the
// settings the search engine uses. Its one argument is a directory to write in.
import assert from "node:assert/strict";
import { join } from "node:path";
import { Index, MetricKind, ScalarKind } from "usearch";

const DIMENSIONS = 768;
const CONNECTIVITY = 32;
const EXPANSION_ADD = 256;
const EXPANSION_SEARCH = 1024;
const VECTOR_COUNT = 2000;
const QUERY_COUNT = 200;
const RESULTS_PER_QUERY = 10;
const SEED = 20261205;
const KEY_BASE = 1_000_000n;
// One thread, so that the graph is the same on every run.
const THREADS = 1;

const UINT32_RANGE = 2 ** 32;

function seededUniform(seed) {
  // Mulberry32.
  let state = seed >>> 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let mixed = state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return ((mixed ^ (mixed >>> 14)) >>> 0) / UINT32_RANGE;
  };
}

function seededUnitVectors(count, dimensions, seed) {
  const uniform = seededUniform(seed);
  const vectors = new Float32Array(count * dimensions);
  for (let row = 0; row < count; row += 1) {
    const vector = vectors.subarray(row * dimensions, (row + 1) * dimensions);
    let squaredLength = 0;
    for (let column = 0; column < dimensions; column += 1) {
      const component = uniform() * 2 - 1;
      vector[column] = component;
      squaredLength += component * component;
    }
    const length = Math.sqrt(squaredLength);
    for (let column = 0; column < dimensions; column += 1) vector[column] /= length;
  }
  return vectors;
}

function newIndex() {
  return new Index({
    dimensions: DIMENSIONS,
    metric: MetricKind.IP,
    quantization: ScalarKind.F16,
    connectivity: CONNECTIVITY,
    expansion_add: EXPANSION_ADD,
    expansion_search: EXPANSION_SEARCH,
    multi: false,
  });
}

const scratchDirectory = process.argv[2];
assert.equal(typeof scratchDirectory, "string", "usage: check.mjs <directory to write in>");

const vectors = seededUnitVectors(VECTOR_COUNT, DIMENSIONS, SEED);
const keys = BigUint64Array.from({ length: VECTOR_COUNT }, (_, row) => KEY_BASE + BigInt(row));
const vectorOfRow = (row) => vectors.subarray(row * DIMENSIONS, (row + 1) * DIMENSIONS);

const index = newIndex();
index.add(keys, vectors, THREADS);
assert.equal(index.size(), VECTOR_COUNT, "the index holds every vector added");

const queryRows = Array.from({ length: QUERY_COUNT }, (_, query) => query * (VECTOR_COUNT / QUERY_COUNT));

const answers = queryRows.map((row) => {
  const matches = index.search(vectorOfRow(row), RESULTS_PER_QUERY, THREADS);
  assert.ok(matches.keys instanceof BigUint64Array, "keys are a BigUint64Array");
  assert.ok(matches.distances instanceof Float32Array, "distances are a Float32Array");
  assert.equal(matches.keys.length, RESULTS_PER_QUERY, `the query of row ${row} gets the results asked for`);
  assert.equal(matches.distances.length, RESULTS_PER_QUERY, `the query of row ${row} gets a distance for each key`);
  assert.equal(matches.keys[0], keys[row], `the stored vector of row ${row} comes back first under its own key`);
  return matches.keys;
});

const indexPath = join(scratchDirectory, "check.usearch");
index.save(indexPath);
const viewed = newIndex();
viewed.view(indexPath);
assert.equal(viewed.size(), VECTOR_COUNT, "the viewed index holds every vector saved");
queryRows.forEach((row, query) => {
  const matches = viewed.search(vectorOfRow(row), RESULTS_PER_QUERY, THREADS);
  assert.deepEqual(matches.keys, answers[query], `the viewed index gives the same keys for the query of row ${row}`);
});

const removedRow = queryRows[0];
assert.equal(index.remove(keys[removedRow]), 1, "one vector is removed");
const afterRemoval = index.search(vectorOfRow(removedRow), RESULTS_PER_QUERY, THREADS);
assert.ok(!afterRemoval.keys.includes(keys[removedRow]), "a removed key is no longer returned");
