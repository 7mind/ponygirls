// What the vectors' tables hold and serve: only the vectors of chunks the index has now.
import assert from 'node:assert/strict';
import test from 'node:test';
import {
  MAX_VECTOR_BATCH, VectorRefusal, dropVectorSpace, openVectors, vectorSpaces,
  type ChunkRef, type ChunkVector, type SearchIndex, type StoredVector, type VectorRefusalReason, type Vectors,
} from '../src/index.ts';
import { EVERYWHERE, Random, places, withIndex } from './support.ts';
import { chunkRefs, place as placeOf, randomVector, storedForm, textOfChunks } from './vector-support.ts';

const DIMENSIONS = 6;
const SPACE = { id: 'space one', dimensions: DIMENSIONS };

function refusal(call: () => unknown): VectorRefusalReason {
  try { call(); } catch (error) {
    assert.ok(error instanceof VectorRefusal, `refused with a VectorRefusal, not ${String(error)}`);
    return error.reason;
  }
  return assert.fail('the call was answered, not refused');
}

/** Every stored vector the space serves, read in pages of `page`. */
function readAll(vectors: Vectors, page: number): StoredVector[] {
  const all: StoredVector[] = [];
  for (let batch = vectors.read(0, page); batch.length > 0; batch = vectors.read((all.at(-1) as StoredVector).id, page)) all.push(...batch);
  return all;
}

/** Everything a caller can observe of the vectors of a space, for comparing two states. */
function observed(vectors: Vectors, query: Float32Array): unknown {
  return { counts: vectors.counts(EVERYWHERE), missing: vectors.missing(MAX_VECTOR_BATCH), read: readAll(vectors, 7), nearest: vectors.exact(query, 100, EVERYWHERE) };
}

interface Corpus { readonly texts: ReadonlyMap<string, string>; readonly chunks: readonly ChunkRef[] }

/** Three documents: of one chunk, of four, and of two. */
function putCorpus(index: SearchIndex): Corpus {
  const texts = new Map([['one', 'a single chunk'], ['four', textOfChunks(4, 'four')], ['two', textOfChunks(2, 'two')]]);
  for (const [key, text] of texts) index.put({ key, digest: `first ${key}`, text });
  return { texts, chunks: [...texts].flatMap(([key, text]) => chunkRefs(key, `first ${key}`, text)) };
}

function vectorsFor(random: Random, chunks: readonly ChunkRef[]): ChunkVector[] {
  return chunks.map((chunk) => ({ chunk, vector: randomVector(random, DIMENSIONS) }));
}

for (const place of places()) {
  test(`${place.name}: missingAfter reads on from a chunk in the order of missing, so that a pass sees every chunk without a vector once`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    // Keys beyond the basic plane and beside it: the order is by code point, not by UTF-16 unit.
    index.put({ key: '\u{1f600}', digest: 'first', text: 'beyond the basic plane' });
    index.put({ key: '\uffff', digest: 'first', text: 'the last of the basic plane' });
    const vectors = openVectors(index, SPACE);
    const all = vectors.missing(MAX_VECTOR_BATCH);
    assert.deepEqual(all.map((chunk) => chunk.key).slice(-2), ['\uffff', '\u{1f600}']);
    assert.equal(all.length, chunks.length + 2);
    all.forEach((chunk, at) => {
      assert.deepEqual(vectors.missingAfter(chunk, MAX_VECTOR_BATCH), all.slice(at + 1), `everything after chunk ${at}`);
      assert.deepEqual(vectors.missingAfter(chunk, 2), all.slice(at + 1, at + 3), `two after chunk ${at}`);
    });
    for (const page of [1, 2, 3, MAX_VECTOR_BATCH]) {
      const pass: ChunkRef[] = [...vectors.missing(page)];
      for (let more = pass; more.length > 0;) {
        more = [...vectors.missingAfter(pass.at(-1) as ChunkRef, page)];
        pass.push(...more);
      }
      assert.deepEqual(pass, all, `pages of ${page}`);
    }
    // A chunk that has a vector by now, or is no chunk any more, is still a place to read on from.
    const random = new Random(5);
    const [first, second, third] = all as [ChunkRef, ChunkRef, ChunkRef];
    vectors.put(vectorsFor(random, [first, third]));
    assert.deepEqual(vectors.missingAfter(first, MAX_VECTOR_BATCH), [second, ...all.slice(3)]);
    index.remove(second.key);
    assert.deepEqual(vectors.missingAfter(second, MAX_VECTOR_BATCH), all.slice(2).filter((chunk) => chunk.key !== second.key));
    assert.deepEqual(vectors.missingAfter({ key: '', digest: 'none', start: -1, length: 0 }, MAX_VECTOR_BATCH), vectors.missing(MAX_VECTOR_BATCH));
    assert.deepEqual(vectors.missingAfter(all.at(-1) as ChunkRef, MAX_VECTOR_BATCH), []);
    for (const limit of [0, -1, 1.5, MAX_VECTOR_BATCH + 1]) assert.deepEqual(refusal(() => vectors.missingAfter(first, limit)), { kind: 'limit-out-of-range', limit, minimum: 1, maximum: MAX_VECTOR_BATCH });
    assert.throws(() => vectors.missingAfter({ ...first, key: 'unpaired \ud800' }, 1), TypeError);
  }));

  test(`${place.name}: missing is every chunk without a vector, by key and start, and shrinks by exactly what was put`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const vectors = openVectors(index, SPACE);
    const byKeyAndStart = chunks.toSorted((left, right) => (left.key < right.key ? -1 : left.key > right.key ? 1 : left.start - right.start));
    assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), byKeyAndStart);
    assert.deepEqual(vectors.missing(3), byKeyAndStart.slice(0, 3));
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 7, withVector: 0 });
    const random = new Random(1);
    const put = [byKeyAndStart[1], byKeyAndStart[4], byKeyAndStart[6]] as ChunkRef[];
    vectors.put(vectorsFor(random, put));
    assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), byKeyAndStart.filter((chunk) => !put.includes(chunk)));
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 7, withVector: 3 });
    assert.deepEqual(vectors.counts({ kind: 'keys', keys: new Set(['four', 'not indexed']) }), { chunks: 4, withVector: put.filter((chunk) => chunk.key === 'four').length });
    vectors.put([]);
    vectors.put(vectorsFor(random, byKeyAndStart.filter((chunk) => !put.includes(chunk))));
    assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), []);
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 7, withVector: 7 });
    for (const limit of [0, -1, 1.5, MAX_VECTOR_BATCH + 1]) assert.deepEqual(refusal(() => vectors.missing(limit)), { kind: 'limit-out-of-range', limit, minimum: 1, maximum: MAX_VECTOR_BATCH });
  }));

  test(`${place.name}: a vector is stored at unit length as 2-byte floats, and read back as stored`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const vectors = openVectors(index, SPACE);
    const given = vectorsFor(new Random(2), chunks);
    (given[0] as ChunkVector).vector.set([3e30, -4e30, 0, 0, 0, 0]);
    (given[1] as ChunkVector).vector.set([1e-30, 0, 0, 0, 0, -1e-30]);
    vectors.put(given);
    const read = readAll(vectors, MAX_VECTOR_BATCH);
    assert.deepEqual(read.map((stored) => stored.chunk), chunks, 'in the order they were put');
    read.forEach((stored, at) => assert.deepEqual(stored.vector, storedForm((given[at] as ChunkVector).vector)));
    assert.deepEqual([...(read[0] as StoredVector).vector], [Math.f16round(0.6), Math.f16round(-0.8), 0, 0, 0, 0]);
    for (const stored of read) assert.ok(Math.abs(Math.hypot(...stored.vector) - 1) < 1e-3);
  }));

  test(`${place.name}: each refusal of put stores nothing of its call`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const vectors = openVectors(index, SPACE);
    const random = new Random(3);
    const query = randomVector(random, DIMENSIONS);
    vectors.put(vectorsFor(random, chunks.slice(0, 2)));
    const before = observed(vectors, query);
    const good = vectorsFor(random, chunks.slice(1, 5));
    const withLast = (last: ChunkVector): ChunkVector[] => [...good, last];
    const chunk = chunks[5] as ChunkRef;
    const refused: [ChunkVector[], VectorRefusalReason][] = [
      [withLast({ chunk, vector: new Float32Array(DIMENSIONS - 1).fill(1) }), { kind: 'wrong-dimensions', at: 4, dimensions: DIMENSIONS - 1, expected: DIMENSIONS }],
      [withLast({ chunk, vector: new Float32Array(DIMENSIONS + 1).fill(1) }), { kind: 'wrong-dimensions', at: 4, dimensions: DIMENSIONS + 1, expected: DIMENSIONS }],
      [withLast({ chunk, vector: Float32Array.of(1, 2, Number.NaN, 4, 5, 6) }), { kind: 'not-finite', at: 4, component: 2 }],
      [withLast({ chunk, vector: Float32Array.of(1, 2, 3, 4, 5, Number.NEGATIVE_INFINITY) }), { kind: 'not-finite', at: 4, component: 5 }],
      [withLast({ chunk, vector: new Float32Array(DIMENSIONS) }), { kind: 'zero-vector', at: 4 }],
      [withLast({ chunk: { ...chunk, start: chunk.start + 1 }, vector: randomVector(random, DIMENSIONS) }), { kind: 'not-a-chunk', at: 4, chunk: { ...chunk, start: chunk.start + 1 } }],
      [withLast({ chunk: { ...chunk, length: chunk.length - 1 }, vector: randomVector(random, DIMENSIONS) }), { kind: 'not-a-chunk', at: 4, chunk: { ...chunk, length: chunk.length - 1 } }],
      [withLast({ chunk: { ...chunk, key: 'not indexed' }, vector: randomVector(random, DIMENSIONS) }), { kind: 'not-a-chunk', at: 4, chunk: { ...chunk, key: 'not indexed' } }],
      [withLast({ chunk: { ...chunk, key: 'a\ud800' }, vector: randomVector(random, DIMENSIONS) }), { kind: 'not-a-chunk', at: 4, chunk: { ...chunk, key: 'a\ud800' } }],
      [withLast({ chunk: { ...chunk, digest: 'of another text' }, vector: randomVector(random, DIMENSIONS) }), { kind: 'not-a-chunk', at: 4, chunk: { ...chunk, digest: 'of another text' } }],
      [withLast({ chunk: { ...chunk, digest: 'first two\ud800' }, vector: randomVector(random, DIMENSIONS) }), { kind: 'not-a-chunk', at: 4, chunk: { ...chunk, digest: 'first two\ud800' } }],
      [Array.from({ length: MAX_VECTOR_BATCH + 1 }, () => good[0] as ChunkVector), { kind: 'too-many-vectors', vectors: MAX_VECTOR_BATCH + 1, limit: MAX_VECTOR_BATCH }],
    ];
    for (const [call, reason] of refused) {
      assert.deepEqual(refusal(() => vectors.put(call)), reason);
      assert.deepEqual(observed(vectors, query), before, `after ${reason.kind}`);
      // Also where the caller's own transaction goes on after the refusal.
      index.transaction(() => assert.deepEqual(refusal(() => vectors.put(call)), reason));
      assert.deepEqual(observed(vectors, query), before, `after ${reason.kind} inside a transaction`);
    }
    vectors.put(Array.from({ length: MAX_VECTOR_BATCH }, () => good[0] as ChunkVector));
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 7, withVector: 2 }, 'the bound itself is taken; the same chunk again and again is one vector');
  }));

  test(`${place.name}: a second vector for a chunk replaces the first, under a new id`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const vectors = openVectors(index, SPACE);
    const random = new Random(4);
    vectors.put(vectorsFor(random, chunks));
    const first = readAll(vectors, MAX_VECTOR_BATCH);
    const chunk = chunks[2] as ChunkRef;
    const replaced = first.find((stored) => placeOf(stored.chunk) === placeOf(chunk)) as StoredVector;
    const second = randomVector(random, DIMENSIONS);
    vectors.put([{ chunk, vector: second }]);
    const now = readAll(vectors, MAX_VECTOR_BATCH);
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 7, withVector: 7 });
    assert.deepEqual(now.slice(0, -1), first.filter((stored) => stored.id !== replaced.id), 'the others are as they were');
    const last = now.at(-1) as StoredVector;
    assert.deepEqual([last.chunk, last.vector], [chunk, storedForm(second)]);
    assert.ok(last.id > Math.max(...first.map((stored) => stored.id)));
    assert.deepEqual(vectors.live([replaced.id, last.id]), new Set([last.id]));
    assert.deepEqual(vectors.exact(second, 1, EVERYWHERE)[0]?.chunk, chunk);
    assert.equal(vectors.exact(replaced.vector, 100, EVERYWHERE).filter((hit) => placeOf(hit.chunk) === placeOf(chunk)).length, 1);
  }));

  test(`${place.name}: after a document is replaced or removed its vectors are neither counted, ranked nor read`, () => withIndex(place, (index) => {
    const { texts, chunks } = putCorpus(index);
    const vectors = openVectors(index, SPACE);
    const random = new Random(5);
    const given = vectorsFor(random, chunks);
    vectors.put(given);
    const ids = new Map(readAll(vectors, MAX_VECTOR_BATCH).map((stored) => [placeOf(stored.chunk), stored.id]));
    const idsOf = (key: string): number[] => chunks.filter((chunk) => chunk.key === key).map((chunk) => ids.get(placeOf(chunk)) as number);
    const servedKeys = (): string[] => [...new Set([
      ...readAll(vectors, 2).map((stored) => stored.chunk.key),
      ...given.flatMap(({ vector }) => vectors.exact(vector, 100, EVERYWHERE).map((hit) => hit.chunk.key)),
    ])].sort();
    assert.deepEqual(servedKeys(), ['four', 'one', 'two']);

    // Replaced by a text that is cut at the same places: every chunk of the old text is a chunk of the new one.
    const replacement = (texts.get('four') as string).replaceAll('four', 'FOUR');
    index.put({ key: 'four', digest: 'second four', text: replacement });
    assert.deepEqual(chunkRefs('four', 'first four', replacement), chunks.filter((chunk) => chunk.key === 'four'));
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 7, withVector: 3 });
    assert.deepEqual(vectors.counts({ kind: 'keys', keys: new Set(['four']) }), { chunks: 4, withVector: 0 });
    assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), chunkRefs('four', 'second four', replacement));
    assert.deepEqual(servedKeys(), ['one', 'two']);
    assert.deepEqual(vectors.live([...ids.values()]), new Set([...idsOf('one'), ...idsOf('two')]));
    assert.deepEqual(vectorSpaces(index), [{ space: SPACE, vectors: 3 }]);

    // The text that the vectors were made from, put again: they were deleted, not hidden.
    index.put({ key: 'four', digest: 'first four', text: texts.get('four') as string });
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 7, withVector: 3 });
    assert.deepEqual(servedKeys(), ['one', 'two']);

    assert.equal(index.remove('two'), true);
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 5, withVector: 1 });
    assert.deepEqual(servedKeys(), ['one']);
    assert.deepEqual(vectors.live([...ids.values()]), new Set(idsOf('one')));
    index.put({ key: 'two', digest: 'first two', text: texts.get('two') as string });
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 7, withVector: 1 }, 'removed and put again with the same digest: its vectors are gone');
    assert.deepEqual(servedKeys(), ['one']);

    // New vectors for the chunks that lost theirs take ids above every earlier one.
    vectors.put(vectorsFor(random, vectors.missing(MAX_VECTOR_BATCH)));
    const after = readAll(vectors, MAX_VECTOR_BATCH);
    assert.equal(after.length, 7);
    assert.deepEqual(after.filter((stored) => ids.has(placeOf(stored.chunk)) && [...ids.values()].includes(stored.id)).map((stored) => stored.chunk.key), ['one']);
    assert.ok(after.slice(1).every((stored) => stored.id > Math.max(...ids.values())), 'no id of a deleted vector is used again');
  }));

  test(`${place.name}: a put that names a chunk of a replaced text is refused`, () => withIndex(place, (index) => {
    index.put({ key: 'note', digest: 'one', text: 'the first text' });
    const vectors = openVectors(index, SPACE);
    const asked = vectors.missing(1);
    index.put({ key: 'note', digest: 'two', text: 'a second and longer text' });
    assert.deepEqual(refusal(() => vectors.put(vectorsFor(new Random(6), asked))), { kind: 'not-a-chunk', at: 0, chunk: asked[0] as ChunkRef });
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 1, withVector: 0 });
  }));

  test(`${place.name}: a vector made from a text is refused once another text stands at the same place under the key`, () => withIndex(place, (index) => {
    index.put({ key: 'note', digest: 'a', text: 'cat' });
    const vectors = openVectors(index, SPACE);
    const asked = vectors.missing(1);
    assert.deepEqual(asked, [{ key: 'note', digest: 'a', start: 0, length: 3 }]);
    const ofCat = vectorsFor(new Random(6), asked);
    // While `cat` was being embedded the document became `dog`: the same key, start and length.
    index.put({ key: 'note', digest: 'b', text: 'dog' });
    const ofDog = { key: 'note', digest: 'b', start: 0, length: 3 };
    assert.deepEqual(refusal(() => vectors.put(ofCat)), { kind: 'not-a-chunk', at: 0, chunk: asked[0] as ChunkRef });
    assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), [ofDog], 'the chunk of the new text is still to be embedded');
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 1, withVector: 0 });
    assert.deepEqual([vectors.read(0, 10), vectors.exact((ofCat[0] as ChunkVector).vector, 10, EVERYWHERE), vectorSpaces(index)], [[], [], []]);
    vectors.put([{ chunk: ofDog, vector: (ofCat[0] as ChunkVector).vector }]);
    assert.deepEqual(vectors.read(0, 10).map((stored) => stored.chunk), [ofDog]);
    assert.deepEqual(vectors.exact((ofCat[0] as ChunkVector).vector, 10, EVERYWHERE).map((hit) => hit.chunk), [ofDog]);
  }));

  test(`${place.name}: read inside a transaction returns the committed vectors`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const vectors = openVectors(index, SPACE);
    vectors.put(vectorsFor(new Random(10), chunks));
    const committed = vectors.read(0, MAX_VECTOR_BATCH);
    assert.equal(committed.length, 7);
    index.transaction(() => {
      assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH), committed);
      assert.deepEqual(vectors.read((committed[3] as StoredVector).id, 2), committed.slice(4, 6));
      assert.deepEqual(vectors.live(committed.map((stored) => stored.id)), new Set(committed.map((stored) => stored.id)));
    });
  }));

  test(`${place.name}: read gives the vectors by ascending id above the one named, and live the ids still served`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const vectors = openVectors(index, SPACE);
    assert.deepEqual(vectors.read(0, 5), []);
    assert.deepEqual(vectors.live([1, 2, 3]), new Set());
    vectors.put(vectorsFor(new Random(7), chunks));
    const all = vectors.read(0, MAX_VECTOR_BATCH);
    const ids = all.map((stored) => stored.id);
    assert.equal(ids.length, 7);
    assert.ok(ids.every((id, at) => at === 0 || id > (ids[at - 1] as number)));
    assert.deepEqual(vectors.read(0, 3), all.slice(0, 3));
    assert.deepEqual(vectors.read(ids[2] as number, 3), all.slice(3, 6));
    assert.deepEqual(vectors.read(ids[5] as number, 3), all.slice(6));
    assert.deepEqual(vectors.read(ids[6] as number, 3), []);
    assert.deepEqual(vectors.read(-5, 2), all.slice(0, 2));
    assert.deepEqual(readAll(vectors, 2), all);
    assert.deepEqual(vectors.live([...ids, (ids[6] as number) + 1, 0, -1, 1.5, Number.NaN, ids[0] as number]), new Set(ids));
    assert.deepEqual(vectors.live([]), new Set());
    for (const limit of [0, 1.5, MAX_VECTOR_BATCH + 1]) assert.deepEqual(refusal(() => vectors.read(0, limit)), { kind: 'limit-out-of-range', limit, minimum: 1, maximum: MAX_VECTOR_BATCH });
    assert.deepEqual(refusal(() => vectors.read(0.5, 1)), { kind: 'id-out-of-range', id: 0.5 });
  }));

  test(`${place.name}: stored gives the live stored vectors of the ids asked, by id, each with its chunk`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const vectors = openVectors(index, SPACE);
    const other = openVectors(index, { id: 'another space', dimensions: 2 });
    assert.deepEqual(vectors.stored([1, 2, 3]), []);
    vectors.put(vectorsFor(new Random(17), chunks));
    other.put(chunks.slice(0, 2).map((chunk) => ({ chunk, vector: Float32Array.of(1, 2) })));
    const all = vectors.read(0, MAX_VECTOR_BATCH);
    const ids = all.map((stored) => stored.id);
    assert.deepEqual(vectors.stored(ids), all);
    assert.deepEqual(vectors.stored([ids[5], ids[1], ids[5], ids[3]] as number[]), [all[1], all[3], all[5]], 'by id, each once');
    assert.deepEqual(vectors.stored([...ids, (ids[6] as number) + 100, 0, -1, 1.5, Number.NaN]), all, 'what is no id of a vector is left out');
    assert.deepEqual(vectors.stored([]), []);
    const otherIds = other.read(0, MAX_VECTOR_BATCH).map((stored) => stored.id);
    assert.deepEqual(vectors.stored(otherIds), [], 'an id of another space is no id of this one');
    assert.deepEqual(other.stored([...ids, ...otherIds]).map((stored) => stored.id), otherIds);
    // A document replaced or removed takes its vectors out of what is stored.
    index.put({ key: 'four', digest: 'second four', text: 'another text' });
    index.remove('one');
    assert.deepEqual(vectors.stored(ids), all.filter((stored) => stored.chunk.key === 'two'));
    const tooMany = Array.from({ length: MAX_VECTOR_BATCH + 1 }, (_, at) => at + 1);
    assert.deepEqual(refusal(() => vectors.stored(tooMany)), { kind: 'too-many-vectors', vectors: MAX_VECTOR_BATCH + 1, limit: MAX_VECTOR_BATCH });
    assert.deepEqual(vectors.stored(tooMany.slice(1)).length, 2);
  }));

  test(`${place.name}: two spaces over one index do not see each other, and dropping one leaves the other whole`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const random = new Random(8);
    const narrow = openVectors(index, { id: 'narrow', dimensions: 3 });
    const wide = openVectors(index, { id: 'wide "space" 🔑', dimensions: 5 });
    assert.deepEqual(vectorSpaces(index), [], 'a space is held from its first vector on');
    const narrowVectors = chunks.slice(0, 4).map((chunk) => ({ chunk, vector: randomVector(random, 3) }));
    const wideVectors = chunks.slice(2).map((chunk) => ({ chunk, vector: randomVector(random, 5) }));
    narrow.put(narrowVectors);
    wide.put(wideVectors);
    assert.deepEqual(vectorSpaces(index), [{ space: narrow.space, vectors: 4 }, { space: wide.space, vectors: 5 }]);
    assert.deepEqual([narrow.counts(EVERYWHERE), wide.counts(EVERYWHERE)], [{ chunks: 7, withVector: 4 }, { chunks: 7, withVector: 5 }]);
    assert.deepEqual(readAll(narrow, 3).map((stored) => stored.vector), narrowVectors.map(({ vector }) => storedForm(vector)));
    assert.deepEqual(readAll(wide, 3).map((stored) => stored.vector), wideVectors.map(({ vector }) => storedForm(vector)));
    const wideIds = readAll(wide, MAX_VECTOR_BATCH).map((stored) => stored.id);
    assert.deepEqual(narrow.live(wideIds), new Set(), 'an id of another space is no id of this one');
    assert.equal(narrow.exact(Float32Array.of(1, 1, 1), 100, EVERYWHERE).length, 4);
    assert.deepEqual(narrow.missing(MAX_VECTOR_BATCH).length, 3);

    assert.deepEqual(refusal(() => openVectors(index, { id: 'narrow', dimensions: 4 })), { kind: 'space-of-other-dimensions', id: 'narrow', dimensions: 4, held: 3 });
    for (const dimensions of [0, -3, 2.5, Number.NaN]) assert.deepEqual(refusal(() => openVectors(index, { id: 'new', dimensions })), { kind: 'space-not-storable', cause: 'dimensions' });
    assert.deepEqual(refusal(() => openVectors(index, { id: 'a\ud800', dimensions: 3 })), { kind: 'space-not-storable', cause: 'unpaired-surrogate' });

    const wideBefore = observed(wide, Float32Array.of(1, 2, 3, 4, 5));
    dropVectorSpace(index, 'narrow');
    dropVectorSpace(index, 'never held');
    dropVectorSpace(index, 'wide "space" 🔑\ud800');
    assert.deepEqual(vectorSpaces(index), [{ space: wide.space, vectors: 5 }]);
    assert.deepEqual(observed(wide, Float32Array.of(1, 2, 3, 4, 5)), wideBefore);
    assert.deepEqual([narrow.counts(EVERYWHERE), narrow.read(0, 10), narrow.exact(Float32Array.of(1, 1, 1), 10, EVERYWHERE)], [{ chunks: 7, withVector: 0 }, [], []]);
    // The id is free again: the space can be held with another number of dimensions.
    const again = openVectors(index, { id: 'narrow', dimensions: 4 });
    again.put([{ chunk: chunks[0] as ChunkRef, vector: Float32Array.of(1, 0, 0, 0) }]);
    assert.deepEqual(vectorSpaces(index), [{ space: again.space, vectors: 1 }, { space: wide.space, vectors: 5 }]);
    assert.deepEqual(refusal(() => narrow.counts(EVERYWHERE)), { kind: 'space-of-other-dimensions', id: 'narrow', dimensions: 3, held: 4 });
  }));

  test(`${place.name}: dropping a space under an id that no space can have leaves the space that SQLite would take it for`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const replacement = openVectors(index, { id: '\ufffd', dimensions: 2 });
    replacement.put([{ chunk: chunks[0] as ChunkRef, vector: Float32Array.of(1, 2) }]);
    for (const id of ['\ud800', '\udfff', '\ufffd\u0000']) dropVectorSpace(index, id);
    assert.deepEqual(vectorSpaces(index), [{ space: replacement.space, vectors: 1 }]);
    assert.deepEqual(replacement.counts(EVERYWHERE), { chunks: 7, withVector: 1 });
    dropVectorSpace(index, '\ufffd');
    assert.deepEqual(vectorSpaces(index), []);
  }));

  test(`${place.name}: a transaction that fails takes its vectors and its documents back together`, () => withIndex(place, (index) => {
    const { chunks } = putCorpus(index);
    const vectors = openVectors(index, SPACE);
    const random = new Random(9);
    const query = randomVector(random, DIMENSIONS);
    vectors.put(vectorsFor(random, chunks.slice(0, 3)));
    const before = observed(vectors, query);
    assert.throws(() => index.transaction(() => {
      vectors.put(vectorsFor(random, chunks.slice(2)));
      index.remove('one');
      index.put({ key: 'four', digest: 'another', text: 'another text' });
      assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 3, withVector: 2 }, 'the transaction reads what it wrote');
      throw new RangeError('given up');
    }), RangeError);
    assert.deepEqual(observed(vectors, query), before);
  }));
}
