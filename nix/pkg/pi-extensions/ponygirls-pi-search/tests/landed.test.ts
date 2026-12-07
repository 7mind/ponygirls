// The package as landed before a document could name a group and the present sources, on one index: what each
// does with an index the other wrote. The landed package is the one the flake builds from `tests/landed-3ff457ff8`
// (the package's sources at that commit, with its own package.nix), used through its entry point.
import assert from 'node:assert/strict';
import { mkdtempSync, readdirSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import {
  MAX_PAGE_LIMIT, MAX_VECTOR_BATCH, nodeGraphFiles, openSearchIndex, openVectorGraph, openVectorGraphReader, openVectorGraphWriter, openVectors,
  type Scope, type SearchIndex,
} from '../src/index.ts';
import { DATABASE_FILE_NAME } from '../src/search-index.ts';
import type { Scope as LandedScope, SearchIndex as LandedIndex } from './landed-3ff457ff8/src/index.ts';
import { Random } from './support.ts';
import { chunkRefs, randomVector, textOfChunks } from './vector-support.ts';

const SPACE = { id: 'space', dimensions: 8 };
const FIRST_PAGE = { limit: MAX_PAGE_LIMIT, offset: 0 };
const QUERIES = ['server', 'http server', 'HTTPServer', 'archive index', 'Drawer', 'bulky', 'absentword'];
const LITERALS = ['Drawer 12', 'archive', 'bulky bulky', 'absent literal', 'ab'];
const TEXTS: ReadonlyMap<string, string> = new Map([
  ['one', 'the HTTPServer started; Drawer 123'], ['two', 'an archive index and a server, drawer 124'], ['three', textOfChunks(3, 'bulky')],
  ['four', 'see ArchiveIndex.scala for the http server'], ['five', ''],
]);
const groupsOf = (...groups: string[]): Scope => ({ kind: 'groups', groups: new Set(groups) });

/** The directory of the built landed package: the flake's check gives it. */
const LANDED_PACKAGE = process.env['PI_SEARCH_LANDED'];
assert.ok(LANDED_PACKAGE !== undefined && LANDED_PACKAGE !== '', 'PI_SEARCH_LANDED is not set: it is the package that the flake builds from tests/landed-3ff457ff8');
const landedPackage: typeof import('./landed-3ff457ff8/src/index.ts') = await import(pathToFileURL(join(LANDED_PACKAGE, 'dist', 'index.js')).href);
const openLanded = (directory: string): LandedIndex => landedPackage.openSearchIndex({ directory });
const openLandedVectors = landedPackage.openVectors;

/** What both stores answer in the same words: the calls that the landed one has. */
type Answering = Pick<LandedIndex, 'counts' | 'digestOf' | 'words' | 'anyWords' | 'literalCandidates'>;

/** Every answer of the text half under the scopes that the landed store knows. */
function textAnswers(index: Answering, keys: readonly string[]): unknown {
  const scopes: LandedScope[] = [{ kind: 'all' }, { kind: 'keys', keys: new Set(keys.filter((_key, at) => at % 2 === 0)) }];
  return {
    counts: index.counts(),
    digests: keys.map((key) => index.digestOf(key)),
    words: scopes.map((scope) => QUERIES.map((query) => index.words(query, scope, FIRST_PAGE))),
    anyWords: scopes.map((scope) => QUERIES.map((query) => index.anyWords(query, scope, FIRST_PAGE))),
    literals: scopes.map((scope) => LITERALS.map((literal) => index.literalCandidates(literal, scope))),
  };
}

/** The tables and indexes of a database that are not SQLite's own or FTS5's shadow tables. */
function schemaOf(directory: string): string[] {
  const database = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
  try {
    return database.prepare("SELECT name FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%' AND name NOT LIKE 'lit\\_%' ESCAPE '\\' AND name NOT LIKE 'words\\_%' ESCAPE '\\' ORDER BY name").all()
      .map((row) => String(row['name']));
  } finally { database.close(); }
}

function withDirectory(body: (directory: string) => void): void {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-landed-')));
  try { body(join(base, 'index')); } finally { rmSync(base, { recursive: true, force: true }); }
}
function using<I extends { close(): void }, T>(index: I, body: (index: I) => T): T {
  try { return body(index); } finally { index.close(); }
}

/** An index as the landed store writes it: the documents of TEXTS and a vector for every chunk. */
function landedIndex(directory: string): { readonly answers: unknown; readonly vectors: unknown } {
  return using(openLanded(directory), (landed) => {
    const random = new Random(3);
    landed.transaction(() => { for (const [key, text] of TEXTS) landed.put({ key, digest: `digest of ${key}`, text }); });
    const vectors = openLandedVectors(landed, SPACE);
    vectors.put([...TEXTS].flatMap(([key, text]) => chunkRefs(key, `digest of ${key}`, text)).map((chunk) => ({ chunk, vector: randomVector(random, SPACE.dimensions) })));
    return { answers: textAnswers(landed, [...TEXTS.keys()]), vectors: vectors.read(0, MAX_VECTOR_BATCH) };
  });
}

test('an index that the landed store wrote opens, keeps its documents and vectors, answers as before, and its documents have no group', () => withDirectory((directory) => {
  const written = landedIndex(directory);
  const landedSchema = schemaOf(directory);
  assert.deepEqual(landedSchema, ['chunk', 'chunk_document', 'chunk_start', 'document', 'lit', 'vector', 'vector_key', 'vector_space', 'vector_version', 'version', 'words']);
  for (let opening = 1; opening <= 2; opening++) {
    using(openSearchIndex({ directory }), (index) => {
      assert.deepEqual(textAnswers(index, [...TEXTS.keys()]), written.answers, `opening ${opening}: every answer of the text half is the landed store's`);
      assert.deepEqual(openVectors(index, SPACE).read(0, MAX_VECTOR_BATCH), written.vectors, 'the vectors and their ids are the ones stored');
      assert.deepEqual(openVectors(index, SPACE).missing(MAX_VECTOR_BATCH), []);
      for (const scope of [groupsOf(), groupsOf(''), groupsOf('one', 'digest of one')]) {
        assert.deepEqual(index.words('server', scope, FIRST_PAGE), { hits: [], total: 0 }, 'no document of it has a group');
        assert.deepEqual(index.literalCandidates('archive', scope), { kind: 'narrowed', keys: new Set() });
      }
    });
    assert.deepEqual(schemaOf(directory), [...landedSchema, 'document_group', 'document_of_group'].sort(), 'the index gained the groups and nothing else changed');
  }
  // What it gained is of use: a document of it can be given a group without being put anew, and the group removed.
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    index.put({ key: 'three', digest: 'digest of three', text: TEXTS.get('three') as string, group: 'bulk' });
    assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH), written.vectors);
    assert.deepEqual(index.words('bulky', groupsOf('bulk'), FIRST_PAGE), index.words('bulky', { kind: 'all' }, FIRST_PAGE));
    assert.deepEqual(index.removeGroup('bulk'), { removed: 1, more: false });
    assert.deepEqual(index.counts(), { documents: TEXTS.size - 1, chunks: 3 });
    assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH).map((vector) => vector.chunk.key), ['one', 'two', 'four']);
  });
}));

test('the landed store works on an index that the present one has opened and written: it answers as the present one does without a scope', () => withDirectory((directory) => {
  const keys = [...TEXTS.keys(), 'added by the landed store'];
  using(openSearchIndex({ directory }), (index) => {
    index.transaction(() => { for (const [key, text] of TEXTS) index.put({ key, digest: `digest of ${key}`, text, ...(key === 'five' ? {} : { group: key === 'one' ? 'first' : 'rest' }) }); });
    const random = new Random(4);
    openVectors(index, SPACE).put([...TEXTS].flatMap(([key, text]) => chunkRefs(key, `digest of ${key}`, text)).map((chunk) => ({ chunk, vector: randomVector(random, SPACE.dimensions) })));
  });
  const present = using(openSearchIndex({ directory }), (index) => ({ answers: textAnswers(index, keys), vectors: openVectors(index, SPACE).read(0, MAX_VECTOR_BATCH) }));

  using(openLanded(directory), (landed) => {
    assert.deepEqual(textAnswers(landed, keys), present.answers, 'it reads the index as the present store does');
    assert.deepEqual(openLandedVectors(landed, SPACE).read(0, MAX_VECTOR_BATCH), present.vectors);
    // It writes as it always did: a new document, the text held again, another text under a key, a removal.
    landed.put({ key: 'added by the landed store', digest: 'a', text: 'a server added later' });
    landed.put({ key: 'one', digest: 'digest of one', text: TEXTS.get('one') as string });
    landed.put({ key: 'two', digest: 'another digest', text: 'the server of another text' });
    assert.equal(landed.remove('four'), true);
    assert.deepEqual(landed.words('server', { kind: 'all' }, FIRST_PAGE).hits.map((hit) => hit.key).sort(), ['added by the landed store', 'one', 'two']);
    assert.deepEqual(landed.words('HTTPServer', { kind: 'all' }, FIRST_PAGE).hits.map((hit) => hit.key), ['one']);
    assert.deepEqual(landed.counts(), { documents: 5, chunks: 6 });
  });
  assert.ok(schemaOf(directory).includes('document_group'), 'the landed store left the index of the form the present one gave it');

  // The present store reads what the landed one wrote. A document the landed store put or replaced has no group,
  // also one that had one; a document it left alone, or put again with the digest held, keeps its group.
  using(openSearchIndex({ directory }), (index) => {
    using(openLanded(directory), (landed) => assert.deepEqual(textAnswers(index, keys), textAnswers(landed, keys), 'both read one index in the same words, side by side'));
    const keysIn = (query: string, scope: Scope): string[] => index.words(query, scope, FIRST_PAGE).hits.map((hit) => hit.key).sort();
    assert.deepEqual(keysIn('server', { kind: 'all' }), ['added by the landed store', 'one', 'two']);
    assert.deepEqual(keysIn('server', groupsOf('rest')), [], 'the document replaced, which was in this group, is in none; nor is the one added');
    assert.deepEqual(keysIn('server', groupsOf('first', 'rest')), ['one'], 'the text held again kept its group');
    assert.deepEqual([...new Set(keysIn('bulky', groupsOf('rest')))], ['three'], 'a document left alone kept its group');
    assert.deepEqual(index.removeGroup('rest'), { removed: 1, more: false }, 'of the group, the document replaced and the one removed are gone from it');
    assert.deepEqual(index.counts(), { documents: 4, chunks: 3 });
    assert.equal(index.digestOf('two'), 'another digest');
  });
}));

test('the landed store and the present one write one index in turn, each open the whole time', () => withDirectory((directory) => {
  landedIndex(directory);
  const landed = openLanded(directory);
  const index: SearchIndex = openSearchIndex({ directory });
  try {
    index.put({ key: 'grouped', digest: 'g', text: 'a grouped server', group: 'g' });
    assert.deepEqual(landed.words('grouped', { kind: 'all' }, FIRST_PAGE).hits.map((hit) => hit.key), ['grouped'], 'a statement the landed store prepared before the index gained the groups goes on working');
    landed.put({ key: 'plain', digest: 'p', text: 'a plain server' });
    assert.deepEqual(index.words('server', groupsOf('g'), FIRST_PAGE).hits.map((hit) => hit.key), ['grouped']);
    assert.deepEqual(index.words('plain grouped', { kind: 'all' }, FIRST_PAGE).total, 0);
    assert.deepEqual(index.anyWords('plain grouped', { kind: 'all' }, FIRST_PAGE).hits.map((hit) => hit.key).sort(), ['grouped', 'plain']);
    assert.equal(landed.remove('grouped'), true);
    assert.deepEqual(index.removeGroup('g'), { removed: 0, more: false });
    assert.deepEqual(textAnswers(index, ['plain', 'grouped', 'one']), textAnswers(landed, ['plain', 'grouped', 'one']));
  } finally { landed.close(); index.close(); }
}));

test('an index that the landed store wrote gains the table of the saved graphs when a writer of a graph is first opened, and loses nothing; the landed store works on an index that has it', () => withDirectory((directory) => {
  const written = landedIndex(directory);
  const graphs = join(directory, '..', 'graph');
  const clock = { now: () => 0 };
  const everywhere = { kind: 'all' } as const;
  const query = Float32Array.of(1, 2, 3, 4, 5, 6, 7, 8);
  const opened = schemaOf(using(openSearchIndex({ directory }), () => directory));
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    // Neither a graph in memory nor a reader of a saved one changes the index.
    const inMemory = openVectorGraph(index, vectors, { clock });
    inMemory.advance({ vectors: 100, milliseconds: 1 });
    const reader = openVectorGraphReader(index, vectors, graphs, { files: nodeGraphFiles() });
    assert.deepEqual(reader.nearest(query, 3, everywhere).hits, vectors.exact(query, 3, everywhere));
    assert.deepEqual(schemaOf(directory), opened);
    // The first writer adds one table. The documents, the vectors and their ids are the ones the landed store wrote.
    const writer = openVectorGraphWriter(index, vectors, graphs, { clock, files: nodeGraphFiles() });
    assert.deepEqual(schemaOf(directory), [...opened, 'vector_graph'].sort());
    assert.deepEqual(textAnswers(index, [...TEXTS.keys()]), written.answers);
    assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH), written.vectors);
    assert.equal(writer.advance({ vectors: 100, milliseconds: 1 }), 0);
    assert.equal(writer.save()?.vectors, 6);
    assert.deepEqual(reader.state().mapped, writer.state().saved);
    assert.deepEqual(reader.nearest(query, 3, everywhere), inMemory.nearest(query, 3, everywhere));
  });

  // The landed store reads and writes that index as before, and drops the space without knowing the table.
  using(openLanded(directory), (landed) => {
    assert.deepEqual(textAnswers(landed, [...TEXTS.keys()]), written.answers);
    const vectors = openLandedVectors(landed, SPACE);
    assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH), written.vectors);
    landed.put({ key: 'later', digest: 'l', text: 'a later server' });
    vectors.put([{ chunk: { key: 'later', digest: 'l', start: 0, length: 14 }, vector: query }]);
    const graph = landedPackage.openVectorGraph(landed, vectors, { clock });
    assert.equal(graph.advance({ vectors: 100, milliseconds: 1 }), 0);
    assert.equal(graph.nearest(query, 1, everywhere).hits[0]?.chunk.key, 'later');
    using(openSearchIndex({ directory }), (index) => {
      const reader = openVectorGraphReader(index, openVectors(index, SPACE), graphs, { files: nodeGraphFiles() });
      assert.deepEqual([reader.state().mapped?.vectors, reader.state().newer], [6, 1], 'what the landed store put is newer than the file');
      assert.equal(reader.nearest(query, 1, everywhere).hits[0]?.chunk.key, 'later');
    });
    landedPackage.dropVectorSpace(landed, SPACE.id);
    vectors.put([{ chunk: { key: 'later', digest: 'l', start: 0, length: 14 }, vector: query }]);
  });

  // The space held again is another space: its reader maps nothing, and its writer starts from the first vector
  // and removes the file of the space that is gone.
  using(openSearchIndex({ directory }), (index) => {
    const vectors = openVectors(index, SPACE);
    const reader = openVectorGraphReader(index, vectors, graphs, { files: nodeGraphFiles() });
    assert.deepEqual(reader.state(), { mapped: null, unmapped: 'not-saved', newer: 1, lacking: 0 });
    assert.equal(readdirSync(graphs).length, 1);
    const writer = openVectorGraphWriter(index, vectors, graphs, { clock, files: nodeGraphFiles() });
    assert.deepEqual(writer.state(), { saved: null, notResumed: null, unsaved: 0, behind: false });
    writer.advance({ vectors: 100, milliseconds: 1 });
    assert.deepEqual([writer.save()?.generation, writer.state().saved?.vectors, readdirSync(graphs).length], [1, 1, 1]);
    assert.equal(reader.state().mapped?.vectors, 1);
  });
}));
