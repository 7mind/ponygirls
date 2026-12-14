// The store: what put, remove and a transaction leave behind, what an index on disk keeps, and its directory.
import assert from 'node:assert/strict';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readdirSync, realpathSync, rmSync, statSync, symlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import { once } from 'node:events';
import { Worker } from 'node:worker_threads';
import { IndexDirectoryNotNameable, IndexDirectoryNotPrivate, IndexVersionChanged, MAX_NAME_UNITS, SearchRefusal, openSearchIndex, type SearchIndex } from '../src/index.ts';
import { DATABASE_FILE_NAME, INDEX_VERSIONS, openSearchIndexOfVersions, type IndexVersions } from '../src/search-index.ts';
import { EVERYWHERE, places, withIndex } from './support.ts';

const PAGE = { limit: 10, offset: 0 };
const PRIVATE_MODE = 0o700;
const OWNER_MAY_NOT_ENTER = 0o100;
const PERMISSION_BITS = 0o777;

const literalKeys = (index: SearchIndex, literal: string): string[] => {
  const answer = index.literalCandidates(literal, EVERYWHERE);
  assert.equal(answer.kind, 'narrowed');
  return answer.kind === 'narrowed' ? [...answer.keys].sort() : [];
};
const wordKeys = (index: SearchIndex, query: string): string[] => index.words(query, EVERYWHERE, PAGE).hits.map((hit) => hit.key).sort();

/** Runs `body` with a private directory of its own, removed afterwards. An index lives in a directory inside it. */
function withBase(body: (base: string) => void): void {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-store-')));
  try { body(base); } finally { rmSync(base, { recursive: true, force: true }); }
}
/** Runs `body` with the directory of an index that does not exist yet. */
function withDirectory(body: (directory: string) => void): void {
  withBase((base) => body(join(base, 'index')));
}
/** Puts one document into the index of `directory` and closes it. */
function putNote(directory: string): void {
  const index = openSearchIndex({ directory });
  try { index.put({ key: 'note', digest: 'one', text: 'alpha Drawer' }); } finally { index.close(); }
}
/** Whether the index of `directory` holds the document of `putNote`. */
function holdsNote(directory: string): boolean {
  const index = openSearchIndex({ directory });
  try { return index.digestOf('note') === 'one' && wordKeys(index, 'alpha').length === 1 && literalKeys(index, 'Drawer').length === 1; } finally { index.close(); }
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

test('the first open can switch to WAL after another connection releases its reserved lock', async t => {
  const directory = mkdtempSync(join(tmpdir(), 'pi-search-switch-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  // BEGIN IMMEDIATE permits a read but prevents its upgrade, for which SQLite can bypass busy_timeout.
  const holder = new Worker(`
    const { parentPort, workerData } = require('node:worker_threads');
    const { DatabaseSync } = require('node:sqlite');
    const db = new DatabaseSync(workerData);
    db.exec('BEGIN IMMEDIATE');
    parentPort.postMessage('holding');
    setTimeout(() => db.close(), 200);
  `, { eval: true, workerData: join(directory, DATABASE_FILE_NAME) });
  const exited = once(holder, 'exit');
  try {
    await once(holder, 'message');
    putNote(directory);
  } finally { assert.equal((await exited)[0], 0); }
  assert.ok(holdsNote(directory));
});

test('an index on disk keeps its entries when it is closed and opened again', () => withDirectory((directory) => {
  const first = openSearchIndex({ directory });
  first.put({ key: 'note', digest: 'one', text: 'alpha Drawer\n'.repeat(300) });
  const counts = first.counts();
  const hits = first.words('alpha', EVERYWHERE, PAGE);
  first.close();
  const second = openSearchIndex({ directory });
  try {
    assert.deepEqual(second.counts(), counts);
    assert.equal(second.digestOf('note'), 'one');
    assert.deepEqual(second.words('alpha', EVERYWHERE, PAGE), hits);
    assert.deepEqual(literalKeys(second, 'Drawer'), ['note']);
  } finally { second.close(); }
}));

test('an index of another format, word rule or chunk rule starts empty, and one of the same versions does not', () => withDirectory((directory) => {
  const others: IndexVersions[] = [
    { ...INDEX_VERSIONS, format: INDEX_VERSIONS.format + 1 },
    { ...INDEX_VERSIONS, format: INDEX_VERSIONS.format + 1, wordRule: INDEX_VERSIONS.wordRule + 1 },
    { ...INDEX_VERSIONS, format: INDEX_VERSIONS.format + 1, wordRule: INDEX_VERSIONS.wordRule + 1, chunkRule: INDEX_VERSIONS.chunkRule + 1 },
    INDEX_VERSIONS,
  ];
  putNote(directory);
  for (const versions of others) {
    const emptied = openSearchIndexOfVersions(directory, versions);
    assert.deepEqual(emptied.counts(), { documents: 0, chunks: 0 });
    assert.equal(emptied.digestOf('note'), null);
    assert.deepEqual([wordKeys(emptied, 'alpha'), literalKeys(emptied, 'Drawer')], [[], []]);
    emptied.put({ key: 'note', digest: 'one', text: 'alpha Drawer' });
    emptied.close();
    const again = openSearchIndexOfVersions(directory, versions);
    assert.deepEqual(again.counts(), { documents: 1, chunks: 1 }, 'the same versions keep the entries');
    assert.deepEqual([wordKeys(again, 'alpha'), literalKeys(again, 'Drawer')], [['note'], ['note']]);
    again.close();
  }
}));

test('a connection whose index was emptied for other versions fails instead of mixing two rules', () => withDirectory((directory) => {
  const old = openSearchIndex({ directory });
  old.put({ key: 'note', digest: 'one', text: 'alpha' });
  const newer = openSearchIndexOfVersions(directory, { ...INDEX_VERSIONS, wordRule: INDEX_VERSIONS.wordRule + 1 });
  try {
    assert.throws(() => old.counts(), IndexVersionChanged);
    assert.throws(() => old.put({ key: 'late', digest: 'd', text: 'beta' }), IndexVersionChanged);
    assert.throws(() => old.words('alpha', EVERYWHERE, PAGE), IndexVersionChanged);
    assert.deepEqual(newer.counts(), { documents: 0, chunks: 0 });
  } finally { old.close(); newer.close(); }
}));

test('a database that records no version is not a search index: it is refused, not emptied', () => withDirectory((directory) => {
  mkdirSync(directory, PRIVATE_MODE);
  const foreign = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
  foreign.exec("CREATE TABLE note(body TEXT); INSERT INTO note(body) VALUES('kept')");
  foreign.close();
  assert.throws(() => openSearchIndex({ directory }), /not a search index/);
  const still = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
  try { assert.deepEqual(still.prepare('SELECT body FROM note').all().map((row) => row['body']), ['kept']); } finally { still.close(); }
}));

test('two connections to one index: one reads what the other has committed, also while the other writes', () => withDirectory((directory) => {
  const writer = openSearchIndex({ directory });
  const reader = openSearchIndex({ directory });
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

test('a new directory is made for its owner alone, and the database is a file inside it', () => withDirectory((directory) => {
  assert.equal(existsSync(directory), false);
  putNote(directory);
  assert.equal(statSync(directory).mode & PERMISSION_BITS, PRIVATE_MODE);
  assert.ok(readdirSync(directory).includes(DATABASE_FILE_NAME));
  assert.equal(holdsNote(directory), true);
}));

test('a new directory has mode 0700 under a umask that takes a bit from its owner', () => withDirectory((directory) => {
  const before = process.umask(OWNER_MAY_NOT_ENTER);
  try {
    putNote(directory);
    assert.equal(statSync(directory).mode & PERMISSION_BITS, PRIVATE_MODE);
    assert.equal(holdsNote(directory), true);
  } finally { process.umask(before); }
}));

// Linux takes any bytes but 0x00 and `/` as a file name; other systems refuse a name that is not valid UTF-8.
if (process.platform === 'linux') {
  test('a directory whose real path is not valid UTF-8 is refused before anything is opened', () => withBase((base) => {
    const unnameable = Buffer.concat([Buffer.from(`${base}/not-utf8-`), Buffer.from([0xff])]);
    mkdirSync(unnameable, PRIVATE_MODE);
    try {
      symlinkSync(unnameable, join(base, 'link'));
      assert.throws(() => openSearchIndex({ directory: join(base, 'link') }), (error) => {
        assert.ok(error instanceof IndexDirectoryNotNameable);
        assert.equal(error.directory, join(base, 'link'));
        return true;
      });
      assert.deepEqual(readdirSync(unnameable), []);
    } finally { rmSync(unnameable, { recursive: true, force: true }); }
  }));
}

test('a directory that its group or others can read, write or enter is refused and left as it was', () => withDirectory((directory) => {
  for (const mode of [0o755, 0o750, 0o710, 0o701, 0o702, 0o704, 0o770]) {
    mkdirSync(directory);
    chmodSync(directory, mode);
    assert.throws(() => openSearchIndex({ directory }), (error) => {
      assert.ok(error instanceof IndexDirectoryNotPrivate);
      assert.deepEqual([error.directory, error.reason], [directory, 'accessible-to-others']);
      return true;
    });
    assert.deepEqual([statSync(directory).mode & PERMISSION_BITS, readdirSync(directory)], [mode, []], mode.toString(8));
    rmSync(directory, { recursive: true });
  }
  mkdirSync(directory);
  chmodSync(directory, PRIVATE_MODE);
  putNote(directory);
  assert.equal(holdsNote(directory), true, 'a private directory that exists is taken as it is');
}));

test('a path through a symbolic link and `..` opens the directory the operating system names', () => withBase((base) => {
  mkdirSync(join(base, 'real', 'inner'), { recursive: true });
  symlinkSync(join(base, 'real', 'inner'), join(base, 'link'));
  // To the operating system `link/..` is `real`; read as text it would be the base itself.
  putNote(`${base}/link/../index`);
  assert.equal(existsSync(join(base, 'index')), false);
  assert.equal(holdsNote(join(base, 'real', 'index')), true);
  assert.equal(holdsNote(`${base}/link/../index`), true);
  symlinkSync(join(base, 'real', 'index'), join(base, 'linked index'));
  assert.equal(holdsNote(join(base, 'linked index')), true, 'a symbolic link to the directory is the directory');
}));

test('a directory named like one of SQLite\'s special names holds an index that is there when opened again', () => withBase((base) => {
  const before = process.cwd();
  try {
    process.chdir(base);
    for (const directory of [':memory:', 'file:name?mode=memory', join(base, 'file:absolute?mode=memory')]) {
      putNote(directory);
      assert.ok(readdirSync(directory).includes(DATABASE_FILE_NAME), `${directory} is a directory with the database in it`);
      assert.equal(holdsNote(directory), true, directory);
    }
    assert.deepEqual(readdirSync(base).sort(), [':memory:', 'file:absolute?mode=memory', 'file:name?mode=memory']);
  } finally {
    process.chdir(before);
  }
}));
