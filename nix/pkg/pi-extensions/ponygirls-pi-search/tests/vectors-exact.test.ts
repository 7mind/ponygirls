// The exact ranking, held to a plain loop over every vector in its stored form.
import assert from 'node:assert/strict';
import test from 'node:test';
import { MAX_NEAREST, VectorRefusal, openVectors, type ChunkRef, type ChunkVector, type Scope, type VectorRefusalReason } from '../src/index.ts';
import { EXACT_PAGE_VECTORS } from '../src/vectors/vectors.ts';
import { EVERYWHERE, Random, places, withIndex } from './support.ts';
import { chunkRefs, nearestByLoop, putAll, randomVector, storedForm, storedForms, textOfChunks } from './vector-support.ts';

const LARGE_SCOPE_KEYS = 20_000;

function refusal(call: () => unknown): VectorRefusalReason {
  try { call(); } catch (error) {
    assert.ok(error instanceof VectorRefusal, `refused with a VectorRefusal, not ${String(error)}`);
    return error.reason;
  }
  return assert.fail('the call was answered, not refused');
}

/** `items` in an order that the stream of `random` decides. */
function shuffled<T>(random: Random, items: readonly T[]): T[] {
  const result = [...items];
  for (let at = result.length - 1; at > 0; at--) {
    const other = random.below(at + 1);
    [result[at], result[other]] = [result[other] as T, result[at] as T];
  }
  return result;
}

for (const place of places()) {
  for (const { vectors: wanted, dimensions } of [{ vectors: 300, dimensions: 8 }, { vectors: 2 * EXACT_PAGE_VECTORS, dimensions: 64 }, { vectors: 2500, dimensions: 768 }]) {
    test(`${place.name}: the nearest of ${wanted} vectors of ${dimensions} dimensions are those of a plain loop over every stored vector`, () => withIndex(place, (index) => {
      const random = new Random(wanted + dimensions);
      // Documents of one chunk and of several, under keys whose order is not the order they are put in.
      const chunks: ChunkRef[] = [];
      index.transaction(() => {
        for (let number = 0; chunks.length < wanted; number++) {
          const key = `document ${random.below(1_000_000)} ${number}`;
          const text = number % 40 === 0 ? textOfChunks(Math.min(5, wanted - chunks.length), `w${number}`) : `text ${number}`;
          index.put({ key, digest: `digest ${number}`, text });
          chunks.push(...chunkRefs(key, `digest ${number}`, text));
        }
      });
      assert.equal(chunks.length, wanted);
      assert.equal(index.counts().chunks, wanted);
      // Every eleventh chunk has one and the same vector: their scores are equal for every query.
      const shared = randomVector(random, dimensions);
      const given: ChunkVector[] = chunks.map((chunk, number) => ({ chunk, vector: number % 11 === 0 ? shared : randomVector(random, dimensions) }));
      const vectors = openVectors(index, { id: 'space', dimensions });
      putAll(vectors, shuffled(random, given));
      assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: wanted, withVector: wanted });

      const stored = storedForms(given);
      const keys = [...new Set(chunks.map((chunk) => chunk.key))];
      const some: Scope = { kind: 'keys', keys: new Set(keys.filter(() => random.below(3) === 0)) };
      const scopes: Scope[] = [EVERYWHERE, some];
      const queries = [shared, (given[1] as ChunkVector).vector, storedForm((given[2] as ChunkVector).vector), ...Array.from({ length: 5 }, () => randomVector(random, dimensions))];
      let ties = 0;
      for (const query of queries) {
        for (const scope of scopes) {
          const inScope = stored.filter(({ chunk }) => scope.kind === 'all' || (scope.kind === 'keys' && scope.keys.has(chunk.key)));
          for (const k of [1, 10, MAX_NEAREST]) {
            const expected = nearestByLoop(query, inScope, k);
            assert.deepEqual(vectors.exact(query, k, scope), expected);
            ties += expected.filter((hit, at) => at > 0 && hit.score === expected[at - 1]?.score).length;
          }
        }
      }
      assert.ok(ties > 10, 'answers held hits of equal score, in the order of key and start');
    }));
  }

  test(`${place.name}: hits of equal score are in the order of their keys by code point, then of their starts`, () => withIndex(place, (index) => {
    const several = textOfChunks(3, 'several');
    const texts: [string, string][] = [['😀', 'astral'], ['b', 'second'], ['\uff5e', 'the last of the basic plane'], ['a', several], ['c', 'another direction']];
    for (const [key, text] of texts) index.put({ key, digest: 'd', text });
    const vectors = openVectors(index, { id: 'space', dimensions: 3 });
    const same = Float32Array.of(1, 2, 2);
    const all = texts.flatMap(([key, text]) => chunkRefs(key, 'd', text));
    vectors.put(all.toReversed().map((chunk) => ({ chunk, vector: chunk.key === 'c' ? Float32Array.of(-2, 1, 0) : same })));
    const hits = vectors.exact(same, MAX_NEAREST, EVERYWHERE);
    assert.deepEqual(hits.map((hit) => `${hit.chunk.key} ${hit.chunk.start}`), [...chunkRefs('a', 'd', several).map((chunk) => `a ${chunk.start}`), 'b 0', '\uff5e 0', '😀 0', 'c 0']);
    assert.equal(new Set(hits.slice(0, -1).map((hit) => hit.score)).size, 1);
    assert.ok((hits.at(-1)?.score as number) < (hits[0]?.score as number));
    assert.deepEqual(vectors.exact(same, 4, EVERYWHERE), hits.slice(0, 4), 'a smaller k is the head of the same order');
    assert.deepEqual(vectors.exact(same, 2, { kind: 'keys', keys: new Set(['😀', '\uff5e', 'c']) }).map((hit) => hit.chunk.key), ['\uff5e', '😀']);
  }));

  test(`${place.name}: exact refuses a k outside its bounds and a query that put would refuse, and answers an empty scope with nothing`, () => withIndex(place, (index) => {
    index.put({ key: 'a', digest: 'd', text: 'alpha' });
    const vectors = openVectors(index, { id: 'space', dimensions: 3 });
    const query = Float32Array.of(1, 0, 0);
    assert.deepEqual(vectors.exact(query, 5, EVERYWHERE), [], 'no vector is stored yet');
    vectors.put([{ chunk: { key: 'a', digest: 'd', start: 0, length: 5 }, vector: query }]);
    for (const k of [0, -1, MAX_NEAREST + 1, 1.5, Number.NaN]) assert.deepEqual(refusal(() => vectors.exact(query, k, EVERYWHERE)), { kind: 'k-out-of-range', k, minimum: 1, maximum: MAX_NEAREST });
    assert.deepEqual(refusal(() => vectors.exact(Float32Array.of(1, 0), 1, EVERYWHERE)), { kind: 'wrong-dimensions', at: 0, dimensions: 2, expected: 3 });
    assert.deepEqual(refusal(() => vectors.exact(Float32Array.of(1, Number.NaN, 0), 1, EVERYWHERE)), { kind: 'not-finite', at: 0, component: 1 });
    assert.deepEqual(refusal(() => vectors.exact(Float32Array.of(1, 0, Number.POSITIVE_INFINITY), 1, EVERYWHERE)), { kind: 'not-finite', at: 0, component: 2 });
    assert.deepEqual(refusal(() => vectors.exact(Float32Array.of(0, 0, 0), 1, EVERYWHERE)), { kind: 'zero-vector', at: 0 });
    assert.deepEqual(vectors.exact(query, 5, { kind: 'keys', keys: new Set() }), []);
    assert.deepEqual(vectors.exact(Float32Array.of(1000, 0, 0), 5, EVERYWHERE), [{ chunk: { key: 'a', digest: 'd', start: 0, length: 5 }, score: 1 }], 'the query is brought to unit length');
  }));

  test(`${place.name}: a scope of ${LARGE_SCOPE_KEYS} keys spans several pages of exact`, () => withIndex(place, (index) => {
    const random = new Random(20_000);
    const dimensions = 8;
    const outside = 700;
    const key = (number: number): string => `document "${number}" 🔑`;
    const total = LARGE_SCOPE_KEYS + outside;
    index.transaction(() => { for (let number = 0; number < total; number++) index.put({ key: key(number), digest: 'd', text: `text ${number}` }); });
    const given: ChunkVector[] = Array.from({ length: total }, (_, number) => ({ chunk: { key: key(number), digest: 'd', start: 0, length: `text ${number}`.length }, vector: randomVector(random, dimensions) }));
    const vectors = openVectors(index, { id: 'space', dimensions });
    index.transaction(() => putAll(vectors, given));
    // Every second of the first documents is outside, so the scope is no range of keys or of ids.
    const inScope = (number: number): boolean => number < 2 * outside ? number % 2 === 0 : true;
    const stored = storedForms(given);
    const scoped = stored.filter((_, number) => inScope(number));
    const scope: Scope = { kind: 'keys', keys: new Set(scoped.map(({ chunk }) => chunk.key)) };
    assert.equal(scope.keys.size, LARGE_SCOPE_KEYS);
    assert.ok(LARGE_SCOPE_KEYS > 3 * EXACT_PAGE_VECTORS);
    assert.deepEqual(vectors.counts(scope), { chunks: LARGE_SCOPE_KEYS, withVector: LARGE_SCOPE_KEYS });
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: total, withVector: total });
    for (const query of [randomVector(random, dimensions), (given[1] as ChunkVector).vector, (given.at(-1) as ChunkVector).vector]) {
      assert.deepEqual(vectors.exact(query, 20, scope), nearestByLoop(query, scoped, 20));
      assert.deepEqual(vectors.exact(query, 20, EVERYWHERE), nearestByLoop(query, stored, 20));
    }
  }));
}
