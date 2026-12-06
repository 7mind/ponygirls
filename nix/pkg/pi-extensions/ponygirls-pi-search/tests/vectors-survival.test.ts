// What the vectors of an index on disk outlive, and what they do not.
import assert from 'node:assert/strict';
import { mkdtempSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import { IndexVersionChanged, MAX_VECTOR_BATCH, openSearchIndex, openVectors, vectorSpaces, type ChunkRef, type ChunkVector, type SearchIndex, type StoredVector, type Vectors } from '../src/index.ts';
import { DATABASE_FILE_NAME, INDEX_VERSIONS, openSearchIndexOfVersions, type IndexVersions } from '../src/search-index.ts';
import { EVERYWHERE, Random } from './support.ts';
import { chunkRefs, place as placeOf, randomVector, storedForms, nearestByLoop, textOfChunks } from './vector-support.ts';

const DIMENSIONS = 16;
const SPACE = { id: 'space', dimensions: DIMENSIONS };
const OTHER_SPACE = { id: 'other space', dimensions: 4 };
const PAGE = { limit: 10, offset: 0 };
const TEXTS = new Map([['one', 'alpha Drawer'], ['four', textOfChunks(4, 'four')], ['two', textOfChunks(2, 'two')]]);
const CHUNKS = [...TEXTS].flatMap(([key, text]) => chunkRefs(key, `digest of ${key}`, text));
/** The tables and indexes of an index made by the store before it had vectors (merge ac10c5280), the rows of FTS5 aside. */
const EARLIER_FORM = ['chunk', 'chunk_document', 'document', 'lit', 'version', 'words'];

/** Runs `body` with the directory of an index that does not exist yet, removed afterwards. */
function withDirectory(body: (directory: string) => void): void {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-vectors-')));
  try { body(join(base, 'index')); } finally { rmSync(base, { recursive: true, force: true }); }
}

function using<T>(index: SearchIndex, body: (index: SearchIndex) => T): T {
  try { return body(index); } finally { index.close(); }
}

function putDocuments(index: SearchIndex): void {
  index.transaction(() => { for (const [key, text] of TEXTS) index.put({ key, digest: `digest of ${key}`, text }); });
}

/** Opens an index with the documents and a vector for every chunk in two spaces; the vectors given in the first. */
function seeded(directory: string, random: Random): ChunkVector[] {
  return using(openSearchIndex({ directory }), (index) => {
    putDocuments(index);
    const given = CHUNKS.map((chunk) => ({ chunk, vector: randomVector(random, DIMENSIONS) }));
    openVectors(index, SPACE).put(given);
    openVectors(index, OTHER_SPACE).put(CHUNKS.map((chunk) => ({ chunk, vector: randomVector(random, OTHER_SPACE.dimensions) })));
    return given;
  });
}

function nothingServed(vectors: Vectors, query: Float32Array): void {
  assert.deepEqual([vectors.read(0, MAX_VECTOR_BATCH), vectors.exact(query, 100, EVERYWHERE)], [[], []]);
}

test('an index emptied for other text versions keeps its vectors: the same documents put again have them, under new ids', () => withDirectory((directory) => {
  const random = new Random(11);
  const given = seeded(directory, random);
  const stored = storedForms(given);
  const query = randomVector(random, DIMENSIONS);
  const before = using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    return { read: vectors.read(0, MAX_VECTOR_BATCH), other: openVectors(index, OTHER_SPACE).read(0, MAX_VECTOR_BATCH), nearest: vectors.exact(query, 100, EVERYWHERE) };
  });
  assert.deepEqual(before.nearest, nearestByLoop(query, stored, 100));
  const withoutIds = (read: readonly StoredVector[]): unknown => read.map(({ chunk, vector }) => ({ chunk, vector })).toSorted((left, right) => placeOf(left.chunk).localeCompare(placeOf(right.chunk)));

  const others: IndexVersions[] = [{ ...INDEX_VERSIONS, wordRule: INDEX_VERSIONS.wordRule + 1 }, { ...INDEX_VERSIONS, wordRule: INDEX_VERSIONS.wordRule + 1, format: INDEX_VERSIONS.format + 1 }];
  // Every id a vector of the index was ever given.
  const everGiven = [...before.read, ...before.other].map((vector) => vector.id);
  for (const versions of others) {
    using(openSearchIndexOfVersions(directory, versions), (index) => {
      const vectors = openVectors(index, SPACE);
      const other = openVectors(index, OTHER_SPACE);
      assert.deepEqual(index.counts(), { documents: 0, chunks: 0 }, 'the text half is emptied');
      assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 0, withVector: 0 });
      assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), []);
      nothingServed(vectors, query);
      assert.deepEqual(vectors.live(everGiven), new Set(), 'no vector is served without its document');
      assert.deepEqual(vectors.stored(everGiven), []);
      assert.deepEqual(vectorSpaces(index), [{ space: OTHER_SPACE, vectors: 0 }, { space: SPACE, vectors: 0 }]);

      putDocuments(index);
      assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), [], 'nothing is to be embedded again');
      assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: CHUNKS.length, withVector: CHUNKS.length });
      const again = vectors.read(0, MAX_VECTOR_BATCH);
      const otherAgain = other.read(0, MAX_VECTOR_BATCH);
      assert.deepEqual(withoutIds(again), withoutIds(before.read), 'the vectors are the ones stored before');
      assert.deepEqual(withoutIds(otherAgain), withoutIds(before.other), 'in every space');
      // An id is live once: the vectors that are live again have ids above every id given before.
      const highest = Math.max(...everGiven);
      const newIds = [...again, ...otherAgain].map((vector) => vector.id);
      assert.ok(newIds.every((id) => id > highest), 'every id is new, and above every id given before');
      assert.equal(new Set(newIds).size, 2 * CHUNKS.length);
      assert.deepEqual([vectors.live(everGiven), vectors.stored(everGiven), other.live(everGiven)], [new Set(), [], new Set()], 'no id that was live before is live again');
      assert.deepEqual(vectors.read(highest, MAX_VECTOR_BATCH), again, 'whoever read up to the highest id finds them all above it');
      assert.deepEqual(vectors.exact(query, 100, EVERYWHERE), before.nearest);
      assert.deepEqual(vectorSpaces(index), [{ space: OTHER_SPACE, vectors: CHUNKS.length }, { space: SPACE, vectors: CHUNKS.length }]);
      // A document that the index holds, put again with its digest, keeps its vectors and their ids.
      putDocuments(index);
      assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH), again);
      everGiven.push(...newIds);
    });
  }
}));

test('documents put again one by one after the text half was emptied: the vectors of each get the next ids', () => withDirectory((directory) => {
  seeded(directory, new Random(111));
  const idsOf = (index: SearchIndex, above: number): number[] => [SPACE, OTHER_SPACE].flatMap((space) => openVectors(index, space).read(above, MAX_VECTOR_BATCH).map((vector) => vector.id));
  let highest = using(openSearchIndex({ directory }), (index) => Math.max(...idsOf(index, 0)));
  using(openSearchIndexOfVersions(directory, { ...INDEX_VERSIONS, wordRule: INDEX_VERSIONS.wordRule + 1 }), (index) => {
    const vectors = openVectors(index, SPACE);
    for (const key of ['two', 'one', 'four']) {
      const document = { key, digest: `digest of ${key}`, text: TEXTS.get(key) as string };
      // A put that is taken back gives no id that stays.
      const undone = new Error('taken back');
      assert.throws(() => index.transaction(() => { index.put(document); throw undone; }), undone);
      assert.deepEqual(idsOf(index, 0).filter((id) => id > highest), []);
      index.put(document);
      const ofDocument = CHUNKS.filter((chunk) => chunk.key === key);
      assert.deepEqual(vectors.read(highest, MAX_VECTOR_BATCH).map((vector) => placeOf(vector.chunk)), ofDocument.map(placeOf), 'the vectors of the document, in the order they had');
      assert.equal(idsOf(index, highest).length, 2 * ofDocument.length, 'in both spaces');
      highest = Math.max(...idsOf(index, highest));
    }
    assert.equal(vectors.read(0, MAX_VECTOR_BATCH).length, CHUNKS.length);
  });
}));

test('after the text half was emptied, a document put again with another text has lost its vectors, and one removed too', () => withDirectory((directory) => {
  const random = new Random(12);
  const given = seeded(directory, random);
  const query = randomVector(random, DIMENSIONS);
  using(openSearchIndexOfVersions(directory, { ...INDEX_VERSIONS, wordRule: INDEX_VERSIONS.wordRule + 1 }), (index) => {
    const vectors = openVectors(index, SPACE);
    const other = openVectors(index, OTHER_SPACE);
    index.put({ key: 'one', digest: 'digest of one', text: TEXTS.get('one') as string });
    // The same places as the chunks of the text the vectors were made from, in another text.
    const changed = (TEXTS.get('four') as string).replaceAll('four', 'FOUR');
    index.put({ key: 'four', digest: 'another digest', text: changed });
    assert.equal(index.remove('two'), false, 'the emptied index has no such document');
    index.put({ key: 'two', digest: 'digest of two', text: TEXTS.get('two') as string });

    const kept = storedForms(given.filter(({ chunk }) => chunk.key === 'one'));
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: CHUNKS.length, withVector: 1 });
    assert.deepEqual(other.counts(EVERYWHERE), { chunks: CHUNKS.length, withVector: 1 }, 'in every space');
    assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), [...chunkRefs('four', 'another digest', changed), ...chunkRefs('two', 'digest of two', TEXTS.get('two') as string)]);
    assert.deepEqual(vectors.exact(query, 100, EVERYWHERE), nearestByLoop(query, kept, 100));
    assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH).map((vector) => vector.chunk.key), ['one']);
    // The first text of `four` again: its vectors were deleted when the other text came, not kept aside.
    index.put({ key: 'four', digest: 'digest of four', text: TEXTS.get('four') as string });
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: CHUNKS.length, withVector: 1 });
  });
}));

for (const [name, versions] of [
  ['the chunk rule', { ...INDEX_VERSIONS, chunkRule: INDEX_VERSIONS.chunkRule + 1 }],
  ['the stored form of the vectors', { ...INDEX_VERSIONS, vectorForm: INDEX_VERSIONS.vectorForm + 1 }],
] as const) {
  test(`another version of ${name} removes every vector`, () => withDirectory((directory) => {
    const random = new Random(13);
    seeded(directory, random);
    const query = randomVector(random, DIMENSIONS);
    const earlierIds = using(openSearchIndex({ directory }), (index) => [SPACE, OTHER_SPACE].flatMap((space) => openVectors(index, space).read(0, MAX_VECTOR_BATCH).map((vector) => vector.id)));
    assert.equal(earlierIds.length, 2 * CHUNKS.length);
    using(openSearchIndexOfVersions(directory, versions), (index) => {
      assert.deepEqual(vectorSpaces(index), []);
      const vectors = openVectors(index, SPACE);
      putDocuments(index);
      assert.equal(index.digestOf('one'), 'digest of one');
      assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: CHUNKS.length, withVector: 0 });
      assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH).length, CHUNKS.length);
      nothingServed(vectors, query);
      assert.deepEqual(vectors.live(earlierIds), new Set());
      // The index is whole under its versions: vectors can be put, and are there when it is opened again.
      vectors.put([{ chunk: CHUNKS[0] as ChunkRef, vector: query }]);
      // No id of a vector that was removed is given to the vector that came.
      const [stored] = vectors.read(0, MAX_VECTOR_BATCH);
      assert.equal(stored?.id, Math.max(...earlierIds) + 1);
      assert.deepEqual(vectors.live(earlierIds), new Set());
      assert.deepEqual(openVectors(index, OTHER_SPACE).live(earlierIds), new Set());
    });
    using(openSearchIndexOfVersions(directory, versions), (index) => {
      assert.deepEqual(openVectors(index, SPACE).counts(EVERYWHERE), { chunks: CHUNKS.length, withVector: 1 });
    });
  }));
}

test('another version of the stored form of the vectors leaves the text half as it was', () => withDirectory((directory) => {
  seeded(directory, new Random(14));
  using(openSearchIndexOfVersions(directory, { ...INDEX_VERSIONS, vectorForm: INDEX_VERSIONS.vectorForm + 1 }), (index) => {
    assert.deepEqual(index.counts(), { documents: TEXTS.size, chunks: CHUNKS.length });
    assert.deepEqual(index.words('alpha', EVERYWHERE, PAGE).hits.map((hit) => hit.key), ['one']);
  });
}));

test('an index of the store\'s earlier form gains the tables of the vectors and keeps its text index', () => withDirectory((directory) => {
  using(openSearchIndex({ directory }), putDocuments);
  // Back to the form before the vectors: without their tables and without the index of the chunks' starts.
  const database = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
  try {
    database.exec('DROP TABLE vector; DROP TABLE vector_space; DROP TABLE vector_version; DROP INDEX chunk_start; DROP INDEX document_of_group; ALTER TABLE document DROP COLUMN document_group; DROP TABLE document_group;');
    const objects = database.prepare("SELECT name FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%' AND name NOT LIKE 'lit\\_%' ESCAPE '\\' AND name NOT LIKE 'words\\_%' ESCAPE '\\' ORDER BY name").all();
    assert.deepEqual(objects.map((row) => row['name']), EARLIER_FORM);
  } finally { database.close(); }

  using(openSearchIndex({ directory }), (index) => {
    assert.deepEqual(index.counts(), { documents: TEXTS.size, chunks: CHUNKS.length }, 'nothing of the text half is lost');
    assert.equal(index.digestOf('four'), 'digest of four');
    assert.deepEqual(index.words('alpha', EVERYWHERE, PAGE).hits.map((hit) => hit.key), ['one']);
    assert.deepEqual(index.literalCandidates('Drawer', EVERYWHERE), { kind: 'narrowed', keys: new Set(['one']) });
    assert.deepEqual(vectorSpaces(index), []);
    const vectors = openVectors(index, SPACE);
    assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH).length, CHUNKS.length);
    const random = new Random(15);
    const given = CHUNKS.map((chunk) => ({ chunk, vector: randomVector(random, DIMENSIONS) }));
    vectors.put(given);
    const query = randomVector(random, DIMENSIONS);
    assert.deepEqual(vectors.exact(query, 100, EVERYWHERE), nearestByLoop(query, storedForms(given), 100));
  });
}));

test('two connections to one index: vectors put through one are ranked, read and counted through the other', () => withDirectory((directory) => {
  const writer = openSearchIndex({ directory });
  const reader = openSearchIndex({ directory });
  try {
    putDocuments(writer);
    const random = new Random(16);
    const given = CHUNKS.map((chunk) => ({ chunk, vector: randomVector(random, DIMENSIONS) }));
    const query = randomVector(random, DIMENSIONS);
    const written = openVectors(writer, SPACE);
    const read = openVectors(reader, SPACE);
    assert.deepEqual(read.missing(MAX_VECTOR_BATCH).length, CHUNKS.length);
    written.put(given.slice(0, 3));
    assert.deepEqual(read.exact(query, 100, EVERYWHERE), nearestByLoop(query, storedForms(given.slice(0, 3)), 100));
    writer.transaction(() => {
      written.put(given.slice(3));
      writer.remove('one');
      assert.deepEqual(read.counts(EVERYWHERE), { chunks: CHUNKS.length, withVector: 3 }, 'what is not committed is not read');
      assert.deepEqual(read.exact(query, 100, EVERYWHERE), nearestByLoop(query, storedForms(given.slice(0, 3)), 100));
    });
    const left = storedForms(given.filter(({ chunk }) => chunk.key !== 'one'));
    assert.deepEqual(read.counts(EVERYWHERE), { chunks: CHUNKS.length - 1, withVector: left.length });
    assert.deepEqual(read.exact(query, 100, EVERYWHERE), nearestByLoop(query, left, 100));
    assert.deepEqual(read.read(0, MAX_VECTOR_BATCH), written.read(0, MAX_VECTOR_BATCH));
    assert.deepEqual(vectorSpaces(reader), [{ space: SPACE, vectors: left.length }]);
    // A space that the other connection holds with another number of dimensions is refused here as well.
    assert.throws(() => openVectors(reader, { id: SPACE.id, dimensions: DIMENSIONS + 1 }), /held with 16 dimensions/);
  } finally { writer.close(); reader.close(); }
}));

test('a vector stored for another digest than its document has now is not served, and gives way to a new one', () => withDirectory((directory) => {
  const random = new Random(17);
  const given = seeded(directory, random);
  const query = randomVector(random, DIMENSIONS);
  // What a process of the store's earlier form leaves when it replaces a document: it knows no vectors to delete.
  const database = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
  try { database.exec("UPDATE document SET digest = 'of a text put by earlier code' WHERE key = 'four'"); } finally { database.close(); }
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    const fresh = storedForms(given.filter(({ chunk }) => chunk.key !== 'four'));
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: CHUNKS.length, withVector: fresh.length });
    assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), chunkRefs('four', 'of a text put by earlier code', TEXTS.get('four') as string));
    assert.deepEqual(vectors.exact(query, 100, EVERYWHERE), nearestByLoop(query, fresh, 100));
    const read = vectors.read(0, MAX_VECTOR_BATCH);
    assert.deepEqual(read.map((vector) => vector.chunk), fresh.map(({ chunk }) => chunk));
    assert.deepEqual(vectors.live(Array.from({ length: 2 * CHUNKS.length }, (_, id) => id + 1)), new Set(read.map((vector) => vector.id)));
    assert.deepEqual(vectorSpaces(index), [{ space: OTHER_SPACE, vectors: fresh.length }, { space: SPACE, vectors: fresh.length }]);
    const again = vectors.missing(MAX_VECTOR_BATCH).map((chunk) => ({ chunk, vector: randomVector(random, DIMENSIONS) }));
    vectors.put(again);
    assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: CHUNKS.length, withVector: CHUNKS.length });
    assert.deepEqual(vectors.exact(query, 100, EVERYWHERE), nearestByLoop(query, [...fresh, ...storedForms(again)], 100));
  });
}));

test('a connection whose vectors were removed for another stored form fails instead of mixing two forms', () => withDirectory((directory) => {
  seeded(directory, new Random(18));
  const old = openSearchIndex({ directory });
  const vectors = openVectors(old, SPACE);
  const newer = openSearchIndexOfVersions(directory, { ...INDEX_VERSIONS, vectorForm: INDEX_VERSIONS.vectorForm + 1 });
  try {
    assert.throws(() => vectors.counts(EVERYWHERE), IndexVersionChanged);
    assert.throws(() => vectors.put([{ chunk: CHUNKS[0] as ChunkRef, vector: new Float32Array(DIMENSIONS).fill(1) }]), IndexVersionChanged);
    assert.throws(() => vectors.exact(new Float32Array(DIMENSIONS).fill(1), 1, EVERYWHERE), IndexVersionChanged);
    assert.throws(() => old.counts(), IndexVersionChanged);
    assert.deepEqual(vectorSpaces(newer), []);
  } finally { old.close(); newer.close(); }
}));
