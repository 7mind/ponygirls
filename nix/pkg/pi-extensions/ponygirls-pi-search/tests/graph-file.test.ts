// A graph as a file: what one writer saves and resumes from, what a reader maps, and what a reader finds whatever
// the writer was doing when it died.
import assert from 'node:assert/strict';
import { chmodSync, copyFileSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, truncateSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import {
  GRAPH_FILE_FORMAT, IndexDirectoryNotPrivate, IndexVersionChanged, SMALL_SCOPE_VECTORS, STALE_KEYS_SHARE, TAIL_EXACT_VECTORS, nodeGraphFiles, openSearchIndex,
  openVectorGraph, openVectors,
  type Scope, type VectorGraphReader,
} from '../src/index.ts';
import { openVectorGraphWriterOfFormat } from '../src/graph/graph.ts';
import { openVectorGraphReaderOfFormat } from '../src/graph/reader.ts';
import { DATABASE_FILE_NAME, INDEX_VERSIONS, openSearchIndexOfVersions } from '../src/search-index.ts';
import { EVERYWHERE, Random } from './support.ts';
import {
  STOPPED_CLOCK, TO_THE_END, assertHitsRight, chunkOf, clusteredVectors, graphRefusal, keyOf, putCorpus, putDocument, putDocumentInGroup, scoresOf, vectorsOnly,
} from './graph-support.ts';
import {
  Died, DyingFiles, agreementOf, connect, fileOf, graphFiles, readerOf, readerWith, withPlace, writerOf, type Connection, type Place, type SaveStep,
} from './graph-file-support.ts';

const DIMENSIONS = 24;
const SPACE = { id: 'space', dimensions: DIMENSIONS };
const CLUSTERS = 12;
const K = 10;
/** The bound of the README on the graph's agreement with the exact ranking. */
const AGREEMENT_BOUND = 0.97;
const groupsOf = (...groups: string[]): Scope => ({ kind: 'groups', groups: new Set(groups) });
const keysOf = (documents: readonly number[]): Scope => ({ kind: 'keys', keys: new Set(documents.map(keyOf)) });
const range = (from: number, to: number): number[] => Array.from({ length: to - from }, (_, at) => from + at);

/** The key of the chunk that `reader` ranks first for the stored vector of a document: the document's own, where
 *  the reader ranked it at all. */
function firstFor(reader: VectorGraphReader, vector: Float32Array): string | undefined {
  return reader.nearest(vector, K, EVERYWHERE).hits[0]?.chunk.key;
}

/** Holds a reader's answers to the exact ranking: every hit right, and each document asked for found first. */
function assertAnswersFromAll(reader: VectorGraphReader, connection: Connection, given: readonly Float32Array[], documents: readonly number[]): void {
  for (const document of documents) {
    const query = given[document] as Float32Array;
    const answer = reader.nearest(query, K, EVERYWHERE);
    assertHitsRight(answer, scoresOf(connection.vectors.exact(query, 100, { kind: 'keys', keys: new Set(answer.hits.map((hit) => hit.chunk.key)) })), K);
    assert.equal(answer.hits[0]?.chunk.key, keyOf(document), `document ${document} is the nearest to its own vector`);
  }
}

/** An index of `first` documents whose graph is saved as generation 1, then `more` documents that the writer's
 *  graph took in and did not save. */
function savedThenGrown(place: Place, files: DyingFiles, first: number, more: number): { readonly writing: Connection; readonly given: Float32Array[]; readonly writer: ReturnType<typeof writerOf> } {
  const given = clusteredVectors(new Random(7), first + more, DIMENSIONS, CLUSTERS);
  const writing = connect(place, SPACE);
  putCorpus(writing.index, writing.vectors, 0, given.slice(0, first));
  const writer = writerOf(place, writing, files);
  assert.equal(writer.advance(TO_THE_END), 0);
  assert.deepEqual(writer.save(), { generation: 1, frontier: first, vectors: first, bytes: statSync(fileOf(place, 1)).size });
  putCorpus(writing.index, writing.vectors, first, given.slice(first));
  assert.equal(writer.advance(TO_THE_END), 0);
  return { writing, given, writer };
}

const FIRST = 300;
const MORE = 200;
/** Each step at which a writer can die in a save, and the generation that a reader finds afterwards. `cut`: the
 *  file it was writing is half there. */
const DEATHS: readonly { readonly step: SaveStep; readonly cut: boolean; readonly found: 1 | 2 }[] = [
  { step: 'token', cut: false, found: 1 }, { step: 'append', cut: false, found: 1 }, { step: 'sync', cut: true, found: 1 }, { step: 'sync', cut: false, found: 1 }, { step: 'syncDirectory', cut: false, found: 1 },
  { step: 'list', cut: false, found: 2 }, { step: 'remove', cut: false, found: 2 },
];

for (const death of DEATHS) {
  test(`a writer that dies in a save at ${death.step}${death.cut ? ', its file half written,' : ''} leaves generation ${death.found} whole to a reader, which says what it lacks`, () => withPlace((place) => {
    const files = new DyingFiles();
    const { writing, given, writer } = savedThenGrown(place, files, FIRST, MORE);
    files.dieAt = death.step;
    files.cut = death.cut;
    assert.throws(() => writer.save(), Died);
    writing.index.close();

    const reading = connect(place, SPACE);
    const reader = readerOf(place, reading);
    const state = reader.state();
    assert.equal(state.unmapped, null);
    assert.equal(state.mapped?.generation, death.found);
    assert.deepEqual([state.mapped?.frontier, state.mapped?.vectors], death.found === 1 ? [FIRST, FIRST] : [FIRST + MORE, FIRST + MORE]);
    assert.deepEqual([state.newer, state.lacking], [death.found === 1 ? MORE : 0, 0]);
    // The documents of the saved graph and those newer than it are all ranked.
    assertAnswersFromAll(reader, reading, given, [0, 150, FIRST - 1, FIRST, FIRST + 77, FIRST + MORE - 1]);
    assert.equal(reader.nearest(given[0] as Float32Array, K, EVERYWHERE).lacking, 0);

    // A writer that starts again resumes from the generation the reader found, and removes what no row names.
    const resumed = writerOf(place, reading, nodeGraphFiles());
    assert.deepEqual([resumed.state().saved?.generation, resumed.state().notResumed, resumed.state().unsaved], [death.found, null, 0]);
    assert.deepEqual(graphFiles(place), [fileOf(place, death.found)].map((path) => path.slice(place.graph.length + 1)));
    assert.equal(resumed.advance(TO_THE_END), 0);
    assert.equal(resumed.state().unsaved, death.found === 1 ? MORE : 0, 'it takes in what is newer than the file, and no vector that the file holds');
    assert.equal(resumed.save()?.generation, death.found + 1);
    assert.deepEqual([reader.state().mapped?.generation, reader.state().newer], [death.found + 1, 0]);
    reading.index.close();
  }));
}

test('a reader maps what the store names for its space and nothing else: no graph of another space, of another generation, cut short, or of another format', () => withPlace((place) => {
  const other = { id: 'other space', dimensions: DIMENSIONS };
  const given = clusteredVectors(new Random(11), 400, DIMENSIONS, CLUSTERS);
  const writing = connect(place, SPACE);
  putCorpus(writing.index, writing.vectors, 0, given.slice(0, 300));
  const writer = writerOf(place, writing, nodeGraphFiles());
  writer.advance(TO_THE_END);
  writer.save();
  const firstFile = fileOf(place, 1);
  const kept = join(place.index, 'generation-1.kept');
  copyFileSync(firstFile, kept);

  // Another space: the model adopted since has vectors and no saved graph. Its reader maps none, and ranks its own.
  const otherVectors = openVectors(writing.index, other);
  otherVectors.put(range(0, 50).map((document) => ({ chunk: { key: keyOf(document), digest: 'digest 0', start: 0, length: `text 0 of document ${document}`.length }, vector: given[399 - document] as Float32Array })));
  const otherReader = readerOf(place, { index: writing.index, vectors: otherVectors });
  assert.deepEqual(otherReader.state(), { mapped: null, unmapped: 'not-saved', newer: 50, lacking: 0 });
  assert.deepEqual(otherReader.nearest(given[399] as Float32Array, K, EVERYWHERE).hits, otherVectors.exact(given[399] as Float32Array, K, EVERYWHERE));

  const fresh = (): { readonly reading: Connection; readonly reader: VectorGraphReader } => { const reading = connect(place, SPACE); return { reading, reader: readerOf(place, reading) }; };
  const refusedAs = (unmapped: string, why: string): void => {
    const { reading, reader } = fresh();
    const state = reader.state();
    assert.deepEqual([state.mapped, state.unmapped], [null, unmapped], why);
    // Without a graph it ranks what is newer than nothing, up to its bound, and counts the rest.
    assert.deepEqual(reader.nearest(given[5] as Float32Array, K, EVERYWHERE), { hits: reading.vectors.exact(given[5] as Float32Array, K, EVERYWHERE), lacking: 0, method: 'graph' });
    reading.index.close();
  };

  // Another generation: the store names generation 2, and the directory holds the file of generation 1 only.
  putCorpus(writing.index, writing.vectors, 300, given.slice(300));
  writer.advance(TO_THE_END);
  writer.save();
  const secondFile = fileOf(place, 2);
  assert.ok(!existsSync(firstFile), 'the file of the generation before is removed');
  const whole = join(place.index, 'generation-2.kept');
  copyFileSync(secondFile, whole);
  rmSync(secondFile);
  copyFileSync(kept, firstFile);
  refusedAs('missing', 'the file of generation 1 is not taken for the file of generation 2');
  // The same bytes under the name of generation 2 are shorter than the store says.
  copyFileSync(kept, secondFile);
  refusedAs('cut-short', 'the bytes of generation 1 under the name of generation 2');
  rmSync(firstFile);

  // Cut short, by a byte and to nothing.
  copyFileSync(whole, secondFile);
  truncateSync(secondFile, statSync(secondFile).size - 1);
  refusedAs('cut-short', 'a byte is missing');
  truncateSync(secondFile, 0);
  refusedAs('cut-short', 'every byte is missing');
  // As long as the store says, and not what it says: longer, and not a graph.
  writeFileSync(secondFile, Buffer.alloc(statSync(whole).size + 1));
  refusedAs('another-graph', 'a longer file');
  writeFileSync(secondFile, Buffer.alloc(statSync(whole).size));
  refusedAs('another-graph', 'a file of that size that is no graph');
  copyFileSync(whole, secondFile);
  assert.equal(fresh().reader.state().mapped?.generation, 2, 'the whole file is mapped');

  // Another format: what a writer of another version of the saved graph names is neither mapped nor resumed from.
  const later = openVectorGraphWriterOfFormat(writing.index, writing.vectors, place.graph, { clock: STOPPED_CLOCK, files: nodeGraphFiles() }, GRAPH_FILE_FORMAT + 1);
  assert.deepEqual([later.state().saved?.generation, later.state().notResumed], [2, 'another-format']);
  later.advance(TO_THE_END);
  assert.equal(later.save()?.generation, 3);
  refusedAs('another-format', 'a graph of another format');
  const laterReader = openVectorGraphReaderOfFormat(writing.index, writing.vectors, place.graph, { files: nodeGraphFiles() }, GRAPH_FILE_FORMAT + 1);
  assert.equal(laterReader.state().mapped?.generation, 3);
  const present = writerOf(place, fresh().reading, nodeGraphFiles());
  assert.deepEqual([present.state().saved?.generation, present.state().notResumed, present.state().behind], [3, 'another-format', false]);
  assert.equal(present.advance(vectorsOnly(100)), 300);
  assert.equal(present.state().unsaved, 100, 'it builds from the first vector');
  writing.index.close();
}));

test('a whole file of another space or of another generation, of the same size and with as many keys, is not taken for the file that the store names', () => withPlace((place) => {
  const other = { id: 'other space', dimensions: DIMENSIONS };
  const given = clusteredVectors(new Random(12), 3, DIMENSIONS, CLUSTERS);
  const writing = connect(place, SPACE);
  const otherVectors = openVectors(writing.index, other);
  putDocument(writing.index, 0, 0);
  writing.vectors.put([{ chunk: chunkOf(0, 0), vector: given[0] as Float32Array }]);
  otherVectors.put([{ chunk: chunkOf(0, 0), vector: given[1] as Float32Array }]);
  const writer = writerOf(place, writing, nodeGraphFiles());
  const otherWriter = writerOf(place, { index: writing.index, vectors: otherVectors }, nodeGraphFiles());
  writer.advance(TO_THE_END);
  otherWriter.advance(TO_THE_END);
  const saved = writer.save();
  const firstFile = fileOf(place, 1);
  const otherSaved = otherWriter.save();
  const otherFile = graphFiles(place).map((name) => join(place.graph, name)).find((path) => path !== firstFile);
  assert.ok(otherFile !== undefined);
  assert.deepEqual([saved?.generation, saved?.vectors, otherSaved?.generation, otherSaved?.vectors], [1, 1, 1, 1]);
  assert.deepEqual([statSync(firstFile).size, statSync(otherFile).size], [saved?.bytes, saved?.bytes], 'two files of one size');
  const query = given[0] as Float32Array;
  assert.equal(writing.vectors.exact(query, K, EVERYWHERE).length, 1);

  /** Puts the bytes of `from` under the name of `to`, and says what a new reader and a new writer of the space make of it. */
  const substituted = (from: Buffer, to: string, why: string): void => {
    const whole = readFileSync(to);
    assert.ok(from.length === whole.length && !from.equals(whole), `${why}: another file of the same size`);
    writeFileSync(to, from);
    const reading = connect(place, SPACE);
    const reader = readerOf(place, reading);
    assert.deepEqual(reader.state(), { mapped: null, unmapped: 'another-graph', newer: 1, lacking: 0 }, why);
    assert.deepEqual(reader.nearest(query, K, EVERYWHERE), { hits: reading.vectors.exact(query, K, EVERYWHERE), lacking: 0, method: 'graph' }, `${why}: the vector of the space is ranked, and nothing is lacking`);
    const resumed = writerOf(place, reading, nodeGraphFiles());
    assert.deepEqual([resumed.state().notResumed, resumed.advance(TO_THE_END), resumed.state().unsaved], ['another-graph', 0, 1], `${why}: a writer does not resume from it`);
    resumed.close();
    reading.index.close();
    writeFileSync(to, whole);
    assert.equal(readerOf(place, connect(place, SPACE)).state().mapped?.vectors, 1);
  };
  substituted(readFileSync(otherFile), firstFile, 'the file of another space');

  // Another generation of the same space with one key, as the first has: the document is replaced by another.
  const first = readFileSync(firstFile);
  writing.index.remove(keyOf(0));
  // The writer meets the key of the vector that is gone, and takes it out of its graph; the next one takes its place.
  assert.deepEqual(writer.nearest(query, K, EVERYWHERE).hits, []);
  putDocument(writing.index, 1, 0);
  writing.vectors.put([{ chunk: chunkOf(1, 0), vector: given[2] as Float32Array }]);
  writer.advance(TO_THE_END);
  const second = writer.save();
  assert.deepEqual([second?.generation, second?.vectors, second?.bytes], [2, 1, saved?.bytes]);
  substituted(first, fileOf(place, 2), 'the file of the generation before');
  writing.index.close();
}));

test('a reader that mapped a generation answers the same while the next is written, and from the next at its first call after the store names it', () => withPlace((place) => {
  const files = new DyingFiles();
  const { writing, given, writer } = savedThenGrown(place, files, FIRST, 0);
  const reading = connect(place, SPACE);
  const reader = readerOf(place, reading);
  const queries = [given[3], given[120], given[299]] as Float32Array[];
  const before = queries.map((query) => reader.nearest(query, K, EVERYWHERE));
  assert.equal(reader.state().mapped?.generation, 1);

  // The file of the next generation is written whole, and the store does not name it yet.
  files.dieAt = 'syncDirectory';
  assert.throws(() => writer.save(), Died);
  assert.equal(graphFiles(place).length, 2);
  assert.deepEqual(queries.map((query) => reader.nearest(query, K, EVERYWHERE)), before);
  assert.equal(reader.state().mapped?.generation, 1);

  // Inside a read of the reader's connection the store goes on naming generation 1, whose file is removed
  // meanwhile: the mapped graph answers on.
  const more = clusteredVectors(new Random(8), 120, DIMENSIONS, CLUSTERS);
  files.dieAt = null;
  reading.index.read(() => {
    const within = queries.map((query) => reader.nearest(query, K, EVERYWHERE));
    putCorpus(writing.index, writing.vectors, FIRST, more);
    writer.advance(TO_THE_END);
    assert.equal(writer.save()?.generation, 2);
    assert.deepEqual(graphFiles(place).length, 1, 'the file of generation 1 is gone');
    assert.deepEqual(queries.map((query) => reader.nearest(query, K, EVERYWHERE)), within);
    assert.deepEqual(within, before);
    return null;
  });

  // The next call maps the generation that the store names now.
  assert.equal(firstFor(reader, more[60] as Float32Array), keyOf(FIRST + 60));
  assert.deepEqual(reader.state(), { mapped: { generation: 2, frontier: FIRST + 120, vectors: FIRST + 120, bytes: statSync(fileOf(place, 2)).size }, unmapped: null, newer: 0, lacking: 0 });
  // A reader that opens inside a read whose state names a file that is gone has no graph, and says so.
  const late = connect(place, SPACE);
  late.index.read(() => {
    late.vectors.counts(EVERYWHERE);
    putCorpus(writing.index, writing.vectors, FIRST + 120, clusteredVectors(new Random(9), 10, DIMENSIONS, CLUSTERS));
    writer.advance(TO_THE_END);
    assert.equal(writer.save()?.generation, 3);
    const lateReader = readerOf(place, late);
    assert.deepEqual([lateReader.state().mapped, lateReader.state().unmapped, lateReader.state().newer], [null, 'missing', FIRST + 120]);
    return null;
  });
  // Outside it, the row is read again and the file that it names is there.
  const holding = readerOf(place, late);
  assert.equal(holding.state().mapped?.generation, 3);
  // The store names a generation whose file cannot be mapped: a reader that has a graph mapped answers from it,
  // ranks what is newer than it, and says both what is mapped and why the one named is not.
  const last = clusteredVectors(new Random(10), 7, DIMENSIONS, CLUSTERS);
  putCorpus(writing.index, writing.vectors, FIRST + 130, last);
  writer.advance(TO_THE_END);
  assert.equal(writer.save()?.generation, 4);
  truncateSync(fileOf(place, 4), statSync(fileOf(place, 4)).size - 1);
  assert.deepEqual([holding.state().mapped?.generation, holding.state().unmapped, holding.state().newer, holding.state().lacking], [3, 'cut-short', 7, 0]);
  assert.equal(firstFor(holding, last[3] as Float32Array), keyOf(FIRST + 133));
  assert.equal(firstFor(holding, given[120] as Float32Array), keyOf(120));
  writing.index.close();
  reading.index.close();
  late.index.close();
}));

test('for random corpora and scopes a reader answers what the writer answers from memory, and both agree with the exact ranking', () => withPlace((place) => {
  const random = new Random(31);
  const count = 3_000;
  const given = clusteredVectors(random, count, DIMENSIONS, CLUSTERS);
  const writing = connect(place, SPACE);
  putCorpus(writing.index, writing.vectors, 0, given);
  // Three documents of four are in one of five groups, one of which holds more than a small scope does.
  const groupOf = (document: number): string | null => (document % 4 === 3 ? null : document % 2 === 0 ? 'large' : `small-${document % 8}`);
  writing.index.transaction(() => { for (const document of range(0, count)) { const group = groupOf(document); if (group !== null) putDocumentInGroup(writing.index, document, 0, group); } });
  for (let document = 5; document < count; document += 17) writing.index.remove(keyOf(document));
  const writer = writerOf(place, writing, nodeGraphFiles());
  assert.equal(writer.advance(TO_THE_END), 0);
  writer.save();
  const reading = connect(place, SPACE);
  const reader = readerOf(place, reading);

  const scopes: readonly (readonly [string, Scope, 'graph' | 'exact'])[] = [
    ['everything', EVERYWHERE, 'graph'],
    ['few keys', keysOf(range(0, 60)), 'exact'], ['no key', keysOf([]), 'exact'], ['many keys', keysOf(range(100, 2_600)), 'graph'],
    ['a small group', groupsOf('small-1'), 'exact'], ['small groups and an unknown one', groupsOf('small-1', 'small-5', 'never put'), 'exact'], ['no group', groupsOf(), 'exact'],
    ['a large group', groupsOf('large'), 'graph'], ['every group', groupsOf('large', 'small-1', 'small-3', 'small-5', 'small-7'), 'graph'],
  ];
  assert.ok(reading.vectors.counts(groupsOf('large')).withVector > SMALL_SCOPE_VECTORS && reading.vectors.counts(groupsOf('small-1', 'small-5')).withVector <= SMALL_SCOPE_VECTORS);
  const queries = clusteredVectors(new Random(32), 30, DIMENSIONS, CLUSTERS);
  for (const [name, scope, method] of scopes) {
    for (const query of queries) {
      const k = 1 + random.below(40);
      const fromFile = reader.nearest(query, k, scope);
      assert.deepEqual(fromFile, writer.nearest(query, k, scope), `${name}: the reader and the writer answer the same`);
      assert.deepEqual([fromFile.method, fromFile.lacking], [method, 0], name);
      const exact = reading.vectors.exact(query, 100, scope);
      if (method === 'exact') assert.deepEqual(fromFile.hits, exact.slice(0, k), `${name}: ranked exactly`);
      else assertHitsRight(fromFile, scoresOf(reading.vectors.exact(query, 100, { kind: 'keys', keys: new Set(fromFile.hits.map((hit) => hit.chunk.key)) })), k);
    }
    if (method === 'graph') {
      const agreement = agreementOf(reading.vectors, queries, K, scope, (query) => reader.nearest(query, K, scope));
      assert.ok(agreement >= AGREEMENT_BOUND, `${name}: the reader agrees with the exact ranking (${agreement})`);
      assert.equal(agreementOf(reading.vectors, queries, K, scope, (query) => writer.nearest(query, K, scope)), agreement);
    }
  }
  // A hit of a scope of groups is in the groups: none of a document of another group or of none.
  for (const query of queries) {
    for (const hit of reader.nearest(query, 100, groupsOf('large')).hits) assert.equal(groupOf(Number(hit.chunk.key.slice(4))), 'large');
  }

  // With documents replaced and removed since the save, and vectors newer than it, every hit is still right.
  for (let document = 0; document < count; document += 9) writing.index.remove(keyOf(document));
  const newer = clusteredVectors(new Random(33), 500, DIMENSIONS, CLUSTERS);
  putCorpus(writing.index, writing.vectors, count, newer);
  writing.index.transaction(() => { for (const document of range(count, count + 500)) putDocumentInGroup(writing.index, document, 0, 'large'); });
  writer.advance(TO_THE_END);
  for (const [name, scope, method] of scopes) {
    for (const query of [...queries.slice(0, 10), ...newer.slice(0, 5)]) {
      const fromFile = reader.nearest(query, K, scope);
      assert.equal(fromFile.lacking, 0);
      const exact = reading.vectors.exact(query, K, scope);
      if (method === 'exact') assert.deepEqual(fromFile.hits, exact, name);
      else assertHitsRight(fromFile, scoresOf(reading.vectors.exact(query, 100, { kind: 'keys', keys: new Set(fromFile.hits.map((hit) => hit.chunk.key)) })), K);
    }
    if (method === 'graph') {
      for (const [who, ask] of [['reader', (query: Float32Array) => reader.nearest(query, K, scope)], ['writer', (query: Float32Array) => writer.nearest(query, K, scope)]] as const) {
        const agreement = agreementOf(reading.vectors, [...queries, ...newer.slice(0, 20)], K, scope, ask);
        assert.ok(agreement >= AGREEMENT_BOUND, `${name}, after changes: the ${who} agrees with the exact ranking (${agreement})`);
      }
    }
  }
  assert.equal(reader.state().newer, 500);
  writing.index.close();
  reading.index.close();
}));

test('the vectors put after the last save are ranked exactly up to the bound, and counted beyond it', () => withPlace((place) => {
  const dimensions = 8;
  const space = { id: 'space', dimensions };
  const saved = 200;
  const beyond = 300;
  const total = saved + TAIL_EXACT_VECTORS + beyond;
  const given = clusteredVectors(new Random(41), total, dimensions, 40);
  const writing = connect(place, space);
  putCorpus(writing.index, writing.vectors, 0, given.slice(0, saved));
  const writer = writerOf(place, writing, nodeGraphFiles());
  writer.advance(TO_THE_END);
  writer.save();
  putCorpus(writing.index, writing.vectors, saved, given.slice(saved));
  // Every second document newer than the file is in a group: more of them than a small scope holds.
  writing.index.transaction(() => { for (let document = saved; document < total; document += 2) putDocumentInGroup(writing.index, document, 0, 'even'); });
  const reader = readerOf(place, connect(place, space));
  assert.deepEqual([reader.state().newer, reader.state().lacking], [TAIL_EXACT_VECTORS + beyond, beyond]);

  const lastRanked = saved + TAIL_EXACT_VECTORS - 1;
  for (const document of [0, saved - 1, saved, saved + 1_000, lastRanked]) {
    const answer = reader.nearest(given[document] as Float32Array, K, EVERYWHERE);
    assert.equal(answer.hits[0]?.chunk.key, keyOf(document), `document ${document} is ranked`);
    assert.equal(answer.lacking, beyond);
  }
  // What the reader ranked is the exact ranking of the documents up to the bound.
  const ranked = keysOf(range(0, saved + TAIL_EXACT_VECTORS));
  for (const document of [lastRanked + 1, total - 1]) {
    const query = given[document] as Float32Array;
    const answer = reader.nearest(query, K, EVERYWHERE);
    assert.ok(answer.hits.every((hit) => hit.chunk.key <= keyOf(lastRanked)), `document ${document} is beyond the bound and in no answer`);
    // The saved graph has fewer keys than a search of it weighs, so its part of the answer is exact too.
    assert.deepEqual(answer.hits, writing.vectors.exact(query, K, ranked));
  }
  // The bound is of the vectors in scope: the group holds fewer newer ones than the bound, so none is lacking.
  const inGroup = reader.nearest(given[total - 2] as Float32Array, K, groupsOf('even'));
  assert.deepEqual([inGroup.hits[0]?.chunk.key, inGroup.lacking, inGroup.method], [keyOf(total - 2), 0, 'graph']);
  const manyKeys = keysOf(range(saved, total));
  const underKeys = reader.nearest(given[total - 1] as Float32Array, K, manyKeys);
  assert.equal(underKeys.lacking, beyond);
  assert.ok(underKeys.hits.every((hit) => hit.chunk.key <= keyOf(lastRanked)));
  // When the writer has taken them in and saved, nothing is lacking.
  writer.advance(TO_THE_END);
  writer.save();
  assert.deepEqual([reader.state().newer, reader.state().lacking], [0, 0]);
  assert.equal(firstFor(reader, given[total - 1] as Float32Array), keyOf(total - 1));
}));

test('a reader whose named file is removed while it is being mapped reads the row again and maps the next generation at that call', () => {
  // The writer names the next generation and removes the file after the reader has looked at the file's size, and
  // after it has read its last bytes: the last look before the addon maps it.
  for (const step of ['size', 'tail'] as const) {
    withPlace((place) => {
      const dimensions = 8;
      const space = { id: 'space', dimensions };
      const count = TAIL_EXACT_VECTORS + 1;
      const given = clusteredVectors(new Random(53), count, dimensions, 40);
      const writing = connect(place, space);
      putCorpus(writing.index, writing.vectors, 0, given);
      const writer = writerOf(place, writing, nodeGraphFiles());
      writer.advance(TO_THE_END);
      writer.save();
      const files = new DyingFiles();
      files.meanwhile = { at: step, after: true, act: () => assert.equal(writer.save()?.generation, 2) };
      const reader = readerWith(place, connect(place, space), files);
      const answer = reader.nearest(given[count - 1] as Float32Array, K, EVERYWHERE);
      assert.equal(files.meanwhile, null);
      assert.deepEqual([answer.hits[0]?.chunk.key, answer.lacking], [keyOf(count - 1), 0], `${step}: the first answer is made from the whole graph`);
      assert.deepEqual(reader.state(), { mapped: writer.state().saved, unmapped: null, newer: 0, lacking: 0 });
      writing.index.close();
    });
  }
});

test('a graph that is built again after the vectors of its highest ids went is saved when it lacks nothing, without a new vector', () => withPlace((place) => {
  const given = clusteredVectors(new Random(54), 4, DIMENSIONS, CLUSTERS);
  const writing = connect(place, SPACE);
  putCorpus(writing.index, writing.vectors, 0, given);
  const writer = writerOf(place, writing, nodeGraphFiles());
  writer.advance(TO_THE_END);
  assert.deepEqual([writer.save()?.frontier, writer.state().behind], [4, false]);
  // Two keys of four are dead, the highest two: the save discards the graph, and the graph built again ends at
  // the id 2, below the last id of the saved one.
  writing.index.remove(keyOf(2));
  writing.index.remove(keyOf(3));
  assert.equal(writer.save(), null);
  assert.deepEqual([writer.state().behind, writer.state().unsaved], [true, 0]);
  assert.equal(writer.advance(vectorsOnly(1)), 1);
  assert.deepEqual([writer.state().behind, writer.save()], [true, null]);
  assert.equal(writer.advance(TO_THE_END), 0);
  assert.deepEqual([writer.state().behind, writer.state().unsaved], [false, 2]);
  assert.deepEqual(writer.save(), { generation: 2, frontier: 2, vectors: 2, bytes: statSync(fileOf(place, 2)).size });
  const reading = connect(place, SPACE);
  const reader = readerOf(place, reading);
  assert.deepEqual(reader.state(), { mapped: writer.state().saved, unmapped: null, newer: 0, lacking: 0 });
  assert.deepEqual(reader.nearest(given[1] as Float32Array, K, EVERYWHERE).hits, reading.vectors.exact(given[1] as Float32Array, K, EVERYWHERE));
  // What is put later is newer than that graph, whose last id is below ids that were given before.
  putCorpus(writing.index, writing.vectors, 4, clusteredVectors(new Random(55), 1, DIMENSIONS, CLUSTERS));
  assert.deepEqual([reader.state().newer, reader.nearest(given[1] as Float32Array, K, EVERYWHERE).hits.length], [1, 3]);
  writing.index.close();
  reading.index.close();
}));

test('a second writer is found out at its save and at its next advance, and writes over no file', () => withPlace((place) => {
  const given = clusteredVectors(new Random(51), 260, DIMENSIONS, CLUSTERS);
  const one = connect(place, SPACE);
  const other = connect(place, SPACE);
  putCorpus(one.index, one.vectors, 0, given.slice(0, 200));
  const first = writerOf(place, one, nodeGraphFiles());
  first.advance(TO_THE_END);
  first.save();
  const second = writerOf(place, other, nodeGraphFiles());
  assert.equal(second.state().saved?.generation, 1);
  putCorpus(one.index, one.vectors, 200, given.slice(200));
  first.advance(TO_THE_END);
  second.advance(TO_THE_END);
  const reader = readerOf(place, connect(place, SPACE));
  assert.equal(second.save()?.generation, 2);
  assert.equal(reader.state().mapped?.generation, 2);
  const mapped = fileOf(place, 2);
  const bytes = statSync(mapped).size;

  assert.deepEqual(graphRefusal(() => first.save()), { kind: 'another-writer', expected: 1, found: 2 });
  assert.deepEqual(graphRefusal(() => first.advance(TO_THE_END)), { kind: 'another-writer', expected: 1, found: 2 });
  assert.deepEqual([fileOf(place, 2), statSync(mapped).size], [mapped, bytes], 'the file that the store names is as it was');
  assert.equal(firstFor(reader, given[250] as Float32Array), keyOf(250));
  assert.equal(second.save()?.generation, 3);
  assert.deepEqual(graphFiles(place).length, 1);

  // A writer that saves while another one is writing its file: the one that comes second to the row is refused
  // there, and the row and the file of the first stay.
  const racing = new DyingFiles();
  const third = writerOf(place, connect(place, SPACE), racing);
  assert.equal(third.state().saved?.generation, 3);
  racing.meanwhile = { at: 'syncDirectory', after: false, act: () => assert.equal(second.save()?.generation, 4) };
  assert.deepEqual(graphRefusal(() => third.save()), { kind: 'another-writer', expected: 3, found: 4 });
  assert.deepEqual([reader.state().mapped?.generation, reader.state().unmapped], [4, null]);
  assert.deepEqual(graphFiles(place), [fileOf(place, 4).slice(place.graph.length + 1)], 'the file of the refused save is one that no row names: the other writer removed it');
  assert.equal(firstFor(reader, given[250] as Float32Array), keyOf(250));
}));

test('a reader that finds the named file gone because a writer saved meanwhile reads the row again and maps the next generation', () => withPlace((place) => {
  const given = clusteredVectors(new Random(52), 150, DIMENSIONS, CLUSTERS);
  const writing = connect(place, SPACE);
  putCorpus(writing.index, writing.vectors, 0, given.slice(0, 100));
  const writer = writerOf(place, writing, nodeGraphFiles());
  writer.advance(TO_THE_END);
  writer.save();
  putCorpus(writing.index, writing.vectors, 100, given.slice(100));
  writer.advance(TO_THE_END);
  // Between the reader's reading of the row and its looking for the file, the writer names the next generation
  // and removes the file of the first.
  const files = new DyingFiles();
  files.meanwhile = { at: 'size', after: false, act: () => assert.equal(writer.save()?.generation, 2) };
  const reader = readerWith(place, connect(place, SPACE), files);
  assert.deepEqual(reader.state(), { mapped: writer.state().saved, unmapped: null, newer: 0, lacking: 0 });
  assert.equal(files.meanwhile, null);
  assert.equal(firstFor(reader, given[149] as Float32Array), keyOf(149));
}));

test('a writer that starts again resumes from the saved graph; it counts its dead keys at a save, builds the graph again for them, and saves it when it holds what the file holds', () => withPlace((place) => {
  const count = 800;
  const given = clusteredVectors(new Random(61), count, DIMENSIONS, CLUSTERS);
  const writing = connect(place, SPACE);
  putCorpus(writing.index, writing.vectors, 0, given);
  const built = writerOf(place, writing, nodeGraphFiles());
  assert.deepEqual(built.state(), { saved: null, notResumed: null, unsaved: 0, behind: false });
  built.advance(TO_THE_END);
  assert.equal(built.state().unsaved, count);
  built.save();
  const first = { generation: 1, frontier: count, vectors: count, bytes: statSync(fileOf(place, 1)).size };
  assert.deepEqual(built.state(), { saved: first, notResumed: null, unsaved: 0, behind: false });
  built.close();

  const resumed = writerOf(place, writing, nodeGraphFiles());
  assert.deepEqual(resumed.state(), { saved: first, notResumed: null, unsaved: 0, behind: false });
  assert.equal(resumed.nearest(given[400] as Float32Array, K, EVERYWHERE).hits[0]?.chunk.key, keyOf(400), 'it answers from the graph it read, and added nothing');
  assert.equal(resumed.advance(TO_THE_END), 0);
  assert.equal(resumed.state().unsaved, 0);

  // More than the share of its keys is of vectors that are not live any more. An advance of a writer does not
  // count them; a save does, discards the graph and writes nothing.
  const removed = Math.floor(count * STALE_KEYS_SHARE) + 10;
  writing.index.transaction(() => { for (const document of range(0, removed)) writing.index.remove(keyOf(document)); });
  assert.equal(resumed.advance(vectorsOnly(100)), 0);
  assert.deepEqual([resumed.state().unsaved, resumed.state().behind], [0, false]);
  assert.equal(resumed.save(), null);
  assert.deepEqual(resumed.state(), { saved: first, notResumed: null, unsaved: 0, behind: true });
  // While it is built again it holds less than the file, and is not saved in its place.
  assert.equal(resumed.advance(vectorsOnly(100)), count - removed - 100);
  assert.deepEqual([resumed.state().unsaved, resumed.state().behind], [100, true]);
  assert.equal(resumed.save(), null);
  const reader = readerOf(place, connect(place, SPACE));
  assert.deepEqual([reader.state().mapped, graphFiles(place).length], [first, 1]);
  assert.equal(firstFor(reader, given[count - 1] as Float32Array), keyOf(count - 1), 'a reader answers from the saved graph, past its dead keys');
  assert.equal(resumed.advance(TO_THE_END), 0);
  assert.deepEqual([resumed.state().unsaved, resumed.state().behind], [count - removed, false]);
  assert.deepEqual(resumed.save(), { generation: 2, frontier: count, vectors: count - removed, bytes: statSync(fileOf(place, 2)).size });
  assert.deepEqual([reader.state().mapped?.vectors, reader.state().newer], [count - removed, 0]);
  assert.equal(firstFor(reader, given[count - 1] as Float32Array), keyOf(count - 1));
  // Fewer dead keys than the share: the graph is saved with them.
  writing.index.remove(keyOf(count - 2));
  assert.deepEqual([resumed.save()?.generation, resumed.state().saved?.vectors], [3, count - removed]);
}));

test('a graph that is never asked for a file makes none, and a reader writes nothing', () => withPlace((place) => {
  const given = clusteredVectors(new Random(71), 120, DIMENSIONS, CLUSTERS);
  const { index, vectors } = connect(place, SPACE);
  putCorpus(index, vectors, 0, given);
  const witness = new DatabaseSync(join(place.index, DATABASE_FILE_NAME));
  const tables = (): string[] => witness.prepare("SELECT name FROM sqlite_schema WHERE type = 'table' AND name LIKE 'vector%' ORDER BY name").all().map((row) => String(row['name']));
  const version = (): unknown => witness.prepare('PRAGMA data_version').get()?.['data_version'];
  const before = [tables(), version(), readdirSync(place.index).sort()];
  const graph = openVectorGraph(index, vectors, { clock: STOPPED_CLOCK });
  assert.equal(graph.advance(TO_THE_END), 0);
  const fromMemory = graph.nearest(given[7] as Float32Array, K, EVERYWHERE);

  const reader = readerOf(place, { index, vectors });
  assert.deepEqual(reader.state(), { mapped: null, unmapped: 'not-saved', newer: 120, lacking: 0 });
  assert.deepEqual(reader.nearest(given[7] as Float32Array, K, EVERYWHERE).hits, vectors.exact(given[7] as Float32Array, K, EVERYWHERE));
  assert.deepEqual([tables(), version(), readdirSync(place.index).sort()], before, 'no table, no write and no file');
  assert.ok(!existsSync(place.graph), 'the directory of the graph is not made');
  assert.deepEqual(tables(), ['vector', 'vector_space', 'vector_version']);

  // The first writer makes the table and the directory, and the index keeps what it held.
  const exact = vectors.exact(given[7] as Float32Array, K, EVERYWHERE);
  const writer = writerOf(place, { index, vectors }, nodeGraphFiles());
  assert.deepEqual(tables(), ['vector', 'vector_graph', 'vector_space', 'vector_version']);
  assert.deepEqual([index.counts(), vectors.counts(EVERYWHERE), vectors.exact(given[7] as Float32Array, K, EVERYWHERE)], [{ documents: 120, chunks: 120 }, { chunks: 120, withVector: 120 }, exact]);
  assert.equal(statSync(place.graph).mode & 0o777, 0o700);
  writer.advance(TO_THE_END);
  assert.deepEqual(writer.nearest(given[7] as Float32Array, K, EVERYWHERE), fromMemory, 'the writer answers as the graph of today does');
  writer.save();
  assert.deepEqual(reader.nearest(given[7] as Float32Array, K, EVERYWHERE), fromMemory);
  witness.close();
  index.close();
}));

test('when the vectors are removed for other versions, the saved graph goes with them', () => withPlace((place) => {
  const given = clusteredVectors(new Random(91), 80, DIMENSIONS, CLUSTERS);
  const first = connect(place, SPACE);
  putCorpus(first.index, first.vectors, 0, given);
  const writer = writerOf(place, first, nodeGraphFiles());
  writer.advance(TO_THE_END);
  writer.save();
  const reader = readerOf(place, connect(place, SPACE));
  assert.equal(reader.state().mapped?.vectors, 80);
  // A process of another form of the stored vectors opens the index: every table of the vectors goes.
  openSearchIndexOfVersions(place.index, { ...INDEX_VERSIONS, vectorForm: INDEX_VERSIONS.vectorForm + 1 }).close();
  assert.throws(() => reader.state(), IndexVersionChanged);
  assert.throws(() => writer.save(), IndexVersionChanged);
  openSearchIndexOfVersions(place.index, INDEX_VERSIONS).close();
  const after = connect(place, SPACE);
  assert.equal(after.vectors.counts(EVERYWHERE).withVector, 0);
  assert.deepEqual(readerOf(place, after).state(), { mapped: null, unmapped: 'not-saved', newer: 0, lacking: 0 });
  assert.equal(graphFiles(place).length, 1, 'a reader removes nothing');
  putCorpus(after.index, after.vectors, 0, given.slice(0, 30).map((vector) => vector.map((value) => -value)));
  const next = writerOf(place, after, nodeGraphFiles());
  assert.deepEqual([next.state().saved, graphFiles(place)], [null, []], 'the writer that comes removes the file that no row names');
  next.advance(TO_THE_END);
  assert.deepEqual([next.save()?.generation, next.state().saved?.vectors], [1, 30]);
}));

test('a save is refused inside a transaction, a closed writer and reader refuse, and a directory that others can enter is refused', () => withPlace((place) => {
  const given = clusteredVectors(new Random(81), 50, DIMENSIONS, CLUSTERS);
  const { index, vectors } = connect(place, SPACE);
  const empty = writerOf(place, { index, vectors }, nodeGraphFiles());
  assert.equal(empty.save(), null, 'the store holds no vector of the space: nothing is saved');
  assert.deepEqual(graphFiles(place), []);
  putCorpus(index, vectors, 0, given);
  const writer = writerOf(place, { index, vectors }, nodeGraphFiles());
  writer.advance(TO_THE_END);
  assert.deepEqual(graphRefusal(() => index.transaction(() => writer.save())), { kind: 'in-transaction', operation: 'save' });
  assert.deepEqual(graphFiles(place), []);
  writer.save();
  const reader = readerOf(place, { index, vectors });
  reader.close();
  assert.deepEqual(graphRefusal(() => reader.nearest(given[0] as Float32Array, K, EVERYWHERE)), { kind: 'closed' });
  assert.deepEqual(graphRefusal(() => reader.state()), { kind: 'closed' });
  writer.close();
  assert.deepEqual(graphRefusal(() => writer.save()), { kind: 'closed' });
  assert.deepEqual(graphRefusal(() => writer.state()), { kind: 'closed' });

  const open = join(place.index, 'open-to-others');
  const shared = openSearchIndex({ directory: null });
  const sharedVectors = openVectors(shared, SPACE);
  const sharedWriter = writerOf({ index: place.index, graph: open }, { index: shared, vectors: sharedVectors }, nodeGraphFiles());
  putCorpus(shared, sharedVectors, 0, given);
  sharedWriter.advance(TO_THE_END);
  sharedWriter.save();
  rmSync(open, { recursive: true });
  mkdirSync(open);
  chmodSync(open, 0o755);
  assert.throws(() => writerOf({ index: place.index, graph: open }, { index: shared, vectors: sharedVectors }, nodeGraphFiles()), IndexDirectoryNotPrivate);
  assert.throws(() => readerOf({ index: place.index, graph: open }, { index: shared, vectors: sharedVectors }).state(), IndexDirectoryNotPrivate);
  shared.close();
  index.close();
}));
