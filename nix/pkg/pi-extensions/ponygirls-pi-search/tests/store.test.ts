// The store: what put, remove and a transaction leave behind, and what a file keeps.
import assert from 'node:assert/strict';
import { chmodSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import { IndexVersionChanged, MAX_NAME_UNITS, SearchRefusal, openSearchIndex, type SearchIndex } from '../src/index.ts';
import { INDEX_VERSIONS, openSearchIndexOfVersions, type IndexVersions } from '../src/search-index.ts';
import { EVERYWHERE, places, withIndex } from './support.ts';

const PAGE = { limit: 10, offset: 0 };
const PRIVATE_MODE = 0o600;
const READABLE_BY_OTHERS = 0o644;
const PERMISSION_BITS = 0o777;

const literalKeys = (index: SearchIndex, literal: string): string[] => {
  const answer = index.literalCandidates(literal, EVERYWHERE);
  assert.equal(answer.kind, 'narrowed');
  return answer.kind === 'narrowed' ? [...answer.keys].sort() : [];
};
const wordKeys = (index: SearchIndex, query: string): string[] => index.words(query, EVERYWHERE, PAGE).hits.map((hit) => hit.key).sort();

/** Runs `body` with the path of an index file in a directory of its own, removed afterwards. */
function withFile(body: (path: string) => void): void {
  const directory = mkdtempSync(join(tmpdir(), 'pi-search-store-'));
  try { body(join(directory, 'index.sqlite')); } finally { rmSync(directory, { recursive: true, force: true }); }
}

for (const place of places()) {
  test(`${place.name}: put with the digest held changes nothing, another digest replaces, remove takes everything`, () => withIndex(place, (index) => {
    assert.deepEqual(index.counts(), { documents: 0, chunks: 0 });
    assert.equal(index.digestOf('note'), null);
    index.put({ key: 'note', digest: 'one', text: 'alpha Drawer' });
    assert.equal(index.digestOf('note'), 'one');
    assert.deepEqual(index.counts(), { documents: 1, chunks: 1 });

    index.put({ key: 'note', digest: 'one', text: 'omega Cupboard, never indexed: the digest says the text is the one held' });
    assert.equal(index.digestOf('note'), 'one');
    assert.deepEqual(index.counts(), { documents: 1, chunks: 1 });
    assert.deepEqual([wordKeys(index, 'alpha'), wordKeys(index, 'omega')], [['note'], []]);
    assert.deepEqual([literalKeys(index, 'Drawer'), literalKeys(index, 'Cupboard')], [['note'], []]);

    index.put({ key: 'note', digest: 'two', text: 'beta Shelf\n'.repeat(400) });
    assert.equal(index.digestOf('note'), 'two');
    assert.deepEqual(index.counts(), { documents: 1, chunks: 3 });
    assert.deepEqual([wordKeys(index, 'alpha'), literalKeys(index, 'Drawer')], [[], []], 'the entries of the text replaced are gone');
    assert.equal(index.words('beta', EVERYWHERE, PAGE).total, 3);
    assert.deepEqual(literalKeys(index, 'Shelf'), ['note']);

    index.put({ key: 'other', digest: 'two', text: 'beta' });
    index.put({ key: 'empty', digest: 'none', text: '' });
    assert.deepEqual(index.counts(), { documents: 3, chunks: 4 }, 'an empty text is a document without a chunk');
    assert.equal(index.digestOf('empty'), 'none');

    assert.equal(index.remove('note'), true);
    assert.equal(index.remove('note'), false);
    assert.equal(index.remove('never there'), false);
    assert.equal(index.digestOf('note'), null);
    assert.deepEqual(index.counts(), { documents: 2, chunks: 1 });
    assert.deepEqual([wordKeys(index, 'beta'), literalKeys(index, 'Shelf')], [['other'], []]);
    index.put({ key: 'note', digest: 'one', text: 'alpha Drawer' });
    assert.deepEqual([wordKeys(index, 'alpha'), literalKeys(index, 'Drawer')], [['note'], ['note']], 'a removed key can be put again');
  }));

  test(`${place.name}: a transaction takes effect as a whole or not at all`, () => withIndex(place, (index) => {
    index.put({ key: 'kept', digest: 'd', text: 'alpha' });
    assert.throws(() => index.transaction(() => {
      index.put({ key: 'kept', digest: 'changed', text: 'beta' });
      index.put({ key: 'added', digest: 'd', text: 'beta' });
      index.remove('kept');
      assert.deepEqual(wordKeys(index, 'beta'), ['added'], 'a transaction reads what it wrote');
      throw new RangeError('given up');
    }), RangeError);
    assert.deepEqual(index.counts(), { documents: 1, chunks: 1 });
    assert.deepEqual([index.digestOf('kept'), wordKeys(index, 'alpha'), wordKeys(index, 'beta')], ['d', ['kept'], []]);
    const result = index.transaction(() => {
      index.put({ key: 'added', digest: 'd', text: 'beta' });
      return index.transaction(() => index.remove('kept'));
    });
    assert.equal(result, true);
    assert.deepEqual([wordKeys(index, 'alpha'), wordKeys(index, 'beta')], [[], ['added']]);
  }));

  test(`${place.name}: a key or a digest that SQLite would not keep as it is is refused, and names no document`, () => withIndex(place, (index) => {
    index.put({ key: 'a\ufffd', digest: 'd', text: 'alpha' });
    const refused = (key: string, digest: string): unknown => {
      try { index.put({ key, digest, text: 'alpha' }); } catch (error) { assert.ok(error instanceof SearchRefusal); return error.reason; }
      return assert.fail('stored');
    };
    assert.deepEqual(refused('a\ud800', 'd'), { kind: 'name-not-storable', field: 'key', cause: 'unpaired-surrogate' });
    assert.deepEqual(refused('a\u0000', 'd'), { kind: 'name-not-storable', field: 'key', cause: 'null-character' });
    assert.deepEqual(refused('k'.repeat(MAX_NAME_UNITS + 1), 'd'), { kind: 'name-not-storable', field: 'key', cause: 'too-long' });
    assert.deepEqual(refused('b', 'd\udfff'), { kind: 'name-not-storable', field: 'digest', cause: 'unpaired-surrogate' });
    assert.deepEqual([index.digestOf('a\ud800'), index.remove('a\ud800')], [null, false]);
    assert.equal(index.words('alpha', { kind: 'keys', keys: new Set(['a\ud800', 'a\u0000']) }, PAGE).total, 0);
    index.put({ key: 'k'.repeat(MAX_NAME_UNITS), digest: 'ключ 🔑 "quoted" \\ \n', text: 'alpha' });
    assert.equal(index.digestOf('k'.repeat(MAX_NAME_UNITS)), 'ключ 🔑 "quoted" \\ \n');
    assert.deepEqual(index.counts(), { documents: 2, chunks: 2 });
  }));
}

test('a file keeps its entries when it is closed and opened again', () => withFile((path) => {
  const first = openSearchIndex({ path });
  first.put({ key: 'note', digest: 'one', text: 'alpha Drawer\n'.repeat(300) });
  const counts = first.counts();
  const hits = first.words('alpha', EVERYWHERE, PAGE);
  first.close();
  const second = openSearchIndex({ path });
  try {
    assert.deepEqual(second.counts(), counts);
    assert.equal(second.digestOf('note'), 'one');
    assert.deepEqual(second.words('alpha', EVERYWHERE, PAGE), hits);
    assert.deepEqual(literalKeys(second, 'Drawer'), ['note']);
  } finally { second.close(); }
}));

test('an index of another format, word rule or chunk rule starts empty, and one of the same versions does not', () => withFile((path) => {
  const others: IndexVersions[] = [
    { ...INDEX_VERSIONS, format: INDEX_VERSIONS.format + 1 },
    { ...INDEX_VERSIONS, format: INDEX_VERSIONS.format + 1, wordRule: INDEX_VERSIONS.wordRule + 1 },
    { format: INDEX_VERSIONS.format + 1, wordRule: INDEX_VERSIONS.wordRule + 1, chunkRule: INDEX_VERSIONS.chunkRule + 1 },
    INDEX_VERSIONS,
  ];
  const seed = openSearchIndex({ path });
  seed.put({ key: 'note', digest: 'one', text: 'alpha Drawer' });
  seed.close();
  for (const versions of others) {
    const emptied = openSearchIndexOfVersions(path, versions);
    assert.deepEqual(emptied.counts(), { documents: 0, chunks: 0 });
    assert.equal(emptied.digestOf('note'), null);
    assert.deepEqual([wordKeys(emptied, 'alpha'), literalKeys(emptied, 'Drawer')], [[], []]);
    emptied.put({ key: 'note', digest: 'one', text: 'alpha Drawer' });
    emptied.close();
    const again = openSearchIndexOfVersions(path, versions);
    assert.deepEqual(again.counts(), { documents: 1, chunks: 1 }, 'the same versions keep the entries');
    assert.deepEqual([wordKeys(again, 'alpha'), literalKeys(again, 'Drawer')], [['note'], ['note']]);
    again.close();
  }
}));

test('a connection whose file was emptied for other versions fails instead of mixing two rules', () => withFile((path) => {
  const old = openSearchIndex({ path });
  old.put({ key: 'note', digest: 'one', text: 'alpha' });
  const newer = openSearchIndexOfVersions(path, { ...INDEX_VERSIONS, wordRule: INDEX_VERSIONS.wordRule + 1 });
  try {
    assert.throws(() => old.counts(), IndexVersionChanged);
    assert.throws(() => old.put({ key: 'late', digest: 'd', text: 'beta' }), IndexVersionChanged);
    assert.throws(() => old.words('alpha', EVERYWHERE, PAGE), IndexVersionChanged);
    assert.deepEqual(newer.counts(), { documents: 0, chunks: 0 });
  } finally { old.close(); newer.close(); }
}));

test('a database that records no version is not a search index: it is refused, not emptied', () => withFile((path) => {
  const foreign = new DatabaseSync(path);
  foreign.exec("CREATE TABLE note(body TEXT); INSERT INTO note(body) VALUES('kept')");
  foreign.close();
  chmodSync(path, PRIVATE_MODE);
  assert.throws(() => openSearchIndex({ path }), /not a search index/);
  const still = new DatabaseSync(path);
  try { assert.deepEqual(still.prepare('SELECT body FROM note').all().map((row) => row['body']), ['kept']); } finally { still.close(); }
}));

test('two connections to one file: one reads what the other has committed, also while the other writes', () => withFile((path) => {
  const writer = openSearchIndex({ path });
  const reader = openSearchIndex({ path });
  try {
    writer.put({ key: 'first', digest: 'd', text: 'alpha Drawer' });
    assert.deepEqual([wordKeys(reader, 'alpha'), literalKeys(reader, 'Drawer')], [['first'], ['first']]);
    writer.transaction(() => {
      writer.put({ key: 'second', digest: 'd', text: 'alpha Drawer' });
      writer.remove('first');
      assert.deepEqual(writer.counts(), { documents: 1, chunks: 1 });
      assert.deepEqual(reader.counts(), { documents: 1, chunks: 1 });
      assert.deepEqual([wordKeys(reader, 'alpha'), literalKeys(reader, 'Drawer'), reader.digestOf('second')], [['first'], ['first'], null], 'what is not committed is not read');
    });
    assert.deepEqual([wordKeys(reader, 'alpha'), literalKeys(reader, 'Drawer'), reader.digestOf('first')], [['second'], ['second'], null]);
    reader.put({ key: 'third', digest: 'd', text: 'alpha' });
    assert.deepEqual(wordKeys(writer, 'alpha'), ['second', 'third'], 'either connection may write');
  } finally { writer.close(); reader.close(); }
}));

test('a file that others can read is refused and left as it was', () => withFile((path) => {
  writeFileSync(path, '');
  chmodSync(path, READABLE_BY_OTHERS);
  assert.throws(() => openSearchIndex({ path }), /accessible to others/);
  assert.deepEqual([statSync(path).size, statSync(path).mode & PERMISSION_BITS], [0, READABLE_BY_OTHERS]);
  chmodSync(path, PRIVATE_MODE);
  const index = openSearchIndex({ path });
  try {
    index.put({ key: 'note', digest: 'one', text: 'alpha' });
    assert.equal(statSync(path).mode & PERMISSION_BITS, PRIVATE_MODE, 'an empty private file is taken as it is');
  } finally { index.close(); }
}));

test('a relative path is a file, also one that SQLite would read as a name of its own', () => {
  const directory = mkdtempSync(join(tmpdir(), 'pi-search-store-'));
  const before = process.cwd();
  try {
    process.chdir(directory);
    for (const path of [':memory:', 'file:index.sqlite?mode=memory', 'index.sqlite']) {
      const first = openSearchIndex({ path });
      first.put({ key: 'note', digest: 'one', text: 'alpha Drawer' });
      first.close();
      assert.ok(readdirSync(directory).includes(path), `${path} is a file of the directory`);
      const second = openSearchIndex({ path });
      try { assert.deepEqual([second.digestOf('note'), wordKeys(second, 'alpha')], ['one', ['note']], path); } finally { second.close(); }
    }
  } finally {
    process.chdir(before);
    rmSync(directory, { recursive: true, force: true });
  }
});

test('the index file and its journal files are readable and writable by their owner only', () => withFile((path) => {
  const index = openSearchIndex({ path });
  try {
    index.put({ key: 'note', digest: 'one', text: 'alpha' });
    const files = readdirSync(join(path, '..'));
    assert.ok(files.includes('index.sqlite') && files.length > 1, `the journal files exist while the index is open: ${files.join(' ')}`);
    for (const file of files) assert.equal(statSync(join(path, '..', file)).mode & PERMISSION_BITS, PRIVATE_MODE, file);
  } finally { index.close(); }
}));

test('the file holds no text of a document', () => withFile((path) => {
  const text = 'The quick brown fox jumps over the lazy dog; Zwölf Boxkämpfer jagen Viktor quer über den großen Sylter Deich.';
  const index = openSearchIndex({ path });
  index.put({ key: 'pangram', digest: 'd', text });
  assert.deepEqual([wordKeys(index, 'boxkämpfer'), literalKeys(index, 'lazy dog')], [['pangram'], ['pangram']]);
  index.close();
  const directory = join(path, '..');
  for (const file of readdirSync(directory)) {
    const bytes = readFileSync(join(directory, file));
    for (const word of text.match(/\p{Alphabetic}{4,}/gu) ?? []) {
      for (const encoding of ['utf8', 'utf16le'] as const) {
        for (const form of [word, word.toLowerCase()]) assert.equal(bytes.includes(Buffer.from(form, encoding)), false, `${file} holds ${form} as ${encoding}`);
      }
    }
  }
}));

test('the word index does not hold the order of a chunk\'s words', () => withFile((path) => {
  const texts = ['owner code red owner', 'red owner owner code', 'code red owner owner'];
  const index = openSearchIndex({ path });
  texts.forEach((text, number) => index.put({ key: `order-${number}`, digest: 'd', text }));
  assert.equal(index.words('owner code red', EVERYWHERE, PAGE).total, texts.length);
  index.close();
  // What anybody can read from the file: every term of every row of the word index with its place in the row.
  const file = new DatabaseSync(path);
  try {
    file.exec("CREATE VIRTUAL TABLE temp.term_places USING fts5vocab(main, words, 'instance')");
    const rows = file.prepare('SELECT doc, term FROM temp.term_places ORDER BY doc, "offset"').all();
    const read = new Map<number, string[]>();
    for (const row of rows) {
      const terms = read.get(row['doc'] as number) ?? [];
      terms.push(Buffer.from(row['term'] as string, 'hex').toString('utf8'));
      read.set(row['doc'] as number, terms);
    }
    const sequences = [...read.values()].map((terms) => terms.join(' '));
    assert.equal(sequences.length, texts.length);
    assert.deepEqual(sequences, texts.map(() => 'code owner owner red'), 'the same words in any order leave the same row');
    for (const text of texts) assert.ok(!sequences.includes(text));
  } finally { file.close(); }
}));
