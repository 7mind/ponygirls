// wordKeys and digests: what all pages of `words` name and what `digestOf` says of every key, each read in one
// statement, inside a read transaction and outside, and without the write lock.
import assert from 'node:assert/strict';
import { mkdtempSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import {
  MAX_NAME_UNITS, MAX_PAGE_LIMIT, MAX_QUERY_UNITS, MAX_WORD_BYTES, SearchRefusal, openSearchIndex,
  type Page, type Refusal, type Scope, type SearchDocument, type SearchIndex,
} from '../src/index.ts';
import { chunksOf } from '../src/chunks.ts';
import { EVERYWHERE, Random, places, withIndex } from './support.ts';

const FIRST_PAGE: Page = { limit: MAX_PAGE_LIMIT, offset: 0 };
const VOCABULARY = ['server', 'http', 'HTTPServer', 'archive', 'index', 'archiveIndex', 'sha256', 'k8s', 'deploy', 'gateway', 'ΟΔΟΣ', '東京', 'сервер', 'v2', 'the', 'of', 'restart', 'timeout'];
const SEPARATORS = [' ', ' ', ' ', '\n', '.', '/', '_', ', ', '\t', '('];
const QUERIES = ['server', 'http server', 'HTTPServer', 'HTTP_SERVER', 'archive index', 'archiveIndex', 'the of', 'k8s v2 deploy', 'сервер', 'ΟΔΟΣ', '東京', 'gateway restart timeout', 'absentword', 'server absentword', 'needle', '-- the !!'];
const GROUPS = ['alpha', 'beta', 'gamma "quoted" 🔑', ''];

/** Documents of one chunk and of many, in four groups and in none, and one word that only a few of them hold. */
function generatedCorpus(random: Random): SearchDocument[] {
  const documents: SearchDocument[] = [];
  for (let number = 0; number < 160; number++) {
    let text = '';
    for (let count = random.below(4) === 0 ? 400 + random.below(900) : 1 + random.below(60); count > 0; count--) text += random.pick(VOCABULARY) + random.pick(SEPARATORS);
    if (random.below(10) === 0) text += ' needle';
    const group = random.below(4) === 0 ? {} : { group: random.pick(GROUPS) };
    documents.push({ key: `document ${String(random.below(1000)).padStart(3, '0')} "${number}"`, digest: `digest ${number}`, text, ...group });
  }
  return documents;
}

/** The keys that the pages of `words` name, all pages together, and how many chunks they name them by. */
function keysOfEveryPage(index: SearchIndex, query: string, scope: Scope): { readonly keys: string[]; readonly chunks: number } {
  const keys = new Set<string>();
  let chunks = 0;
  for (;;) {
    const page = index.words(query, scope, { limit: MAX_PAGE_LIMIT, offset: chunks });
    for (const hit of page.hits) keys.add(hit.key);
    chunks += page.hits.length;
    if (chunks >= page.total) return { keys: [...keys].sort(), chunks };
    assert.ok(page.hits.length > 0, 'a page before the last has hits');
  }
}

function refusal(call: () => unknown): Refusal {
  try { call(); } catch (error) {
    assert.ok(error instanceof SearchRefusal, `refused with a SearchRefusal, not ${String(error)}`);
    return error.reason;
  }
  return assert.fail('the call was answered, not refused');
}

/** Scopes of each kind over a corpus: every document, sets of keys (also keys that name no document), sets of groups. */
function scopesOver(random: Random, documents: readonly SearchDocument[]): (readonly [string, Scope])[] {
  const keys = documents.map((document) => document.key);
  const some = (share: number): Set<string> => new Set(keys.filter(() => random.below(100) < share));
  return [
    ['every document', EVERYWHERE],
    ['every key', { kind: 'keys', keys: new Set(keys) }],
    ['half of the keys', { kind: 'keys', keys: some(50) }],
    ['a few keys', { kind: 'keys', keys: some(5) }],
    ['no key', { kind: 'keys', keys: new Set() }],
    ['keys that name no document among others', { kind: 'keys', keys: new Set([...some(30), 'never put', 'a\ud800', 'x'.repeat(MAX_NAME_UNITS + 1)]) }],
    ['one group', { kind: 'groups', groups: new Set(['alpha']) }],
    ['the group of the empty name and another', { kind: 'groups', groups: new Set(['', 'gamma "quoted" 🔑']) }],
    ['every group', { kind: 'groups', groups: new Set(GROUPS) }],
    ['no group', { kind: 'groups', groups: new Set() }],
    ['an unknown group among others', { kind: 'groups', groups: new Set(['never put', 'beta']) }],
  ];
}

for (const place of places()) {
  test(`${place.name}: wordKeys names the keys that the pages of words name, all pages together, under every kind of scope, inside a read and outside`, () => withIndex(place, (index) => {
    const random = new Random(20261206);
    const documents = generatedCorpus(random);
    index.transaction(() => { for (const document of documents) index.put(document); });
    const ofManyChunks = documents.filter((document) => chunksOf(document.text).length >= 3).length;
    assert.ok(ofManyChunks > 20, `the corpus has documents of three chunks and more: ${ofManyChunks}`);
    let named = 0, chunksNamed = 0, empty = 0;
    for (const [scopeName, scope] of scopesOver(random, documents)) {
      for (const query of QUERIES) {
        const name = `${JSON.stringify(query)} in ${scopeName}`;
        const expected = keysOfEveryPage(index, query, scope);
        const outside = index.wordKeys(query, scope);
        assert.deepEqual([...outside].sort(), expected.keys, name);
        assert.deepEqual(index.read(() => [...index.wordKeys(query, scope)].sort()), expected.keys, `${name}, inside a read`);
        named += expected.keys.length;
        chunksNamed += expected.chunks;
        if (expected.keys.length === 0) empty += 1;
      }
    }
    assert.ok(named > 3000, `the queries name documents: ${named}`);
    assert.ok(chunksNamed > 1.5 * named, `and many of them by several chunks, each named once: ${chunksNamed} chunks of ${named} documents`);
    assert.ok(empty > 20, 'and some name none: the empty set is an answer');
  }));

  test(`${place.name}: wordKeys refuses a query as words refuses it, and answers one at the bounds`, () => withIndex(place, (index) => {
    const atLimit = 'w'.repeat(MAX_WORD_BYTES);
    index.put({ key: 'one', digest: 'd', text: `alpha beta ${atLimit}`, group: 'alpha' });
    index.put({ key: 'two', digest: 'd', text: 'alpha gamma' });
    const scopes: readonly Scope[] = [EVERYWHERE, { kind: 'keys', keys: new Set(['one', 'two']) }, { kind: 'groups', groups: new Set(['alpha']) }];
    const refused = ['', '   ', '-- !! ..', '\u0301\ud800\u0000', '²½', `alpha ${'w'.repeat(MAX_WORD_BYTES + 1)}`, 'alpha '.repeat(Math.ceil(MAX_QUERY_UNITS / 6)), 'é'.repeat(Math.ceil(MAX_WORD_BYTES / 2) + 1)];
    for (const scope of scopes) {
      for (const query of refused) {
        const reason = refusal(() => index.words(query, scope, FIRST_PAGE));
        assert.deepEqual(refusal(() => index.wordKeys(query, scope)), reason, `${scope.kind}: ${query.length} units, ${reason.kind}`);
        assert.deepEqual(refusal(() => index.read(() => index.wordKeys(query, scope))), reason, `${scope.kind}, inside a read: ${reason.kind}`);
      }
    }
    assert.deepEqual(new Set(refused.map((query) => refusal(() => index.wordKeys(query, EVERYWHERE)).kind)), new Set(['no-word', 'word-too-long', 'query-too-long']));
    const longest = 'alpha '.repeat(Math.floor(MAX_QUERY_UNITS / 6)).padEnd(MAX_QUERY_UNITS, ' ');
    assert.equal(longest.length, MAX_QUERY_UNITS);
    assert.deepEqual([...index.wordKeys(longest, EVERYWHERE)].sort(), ['one', 'two']);
    assert.deepEqual([...index.wordKeys(atLimit, EVERYWHERE)], ['one']);
    assert.deepEqual([...index.wordKeys('delta', EVERYWHERE)], [], 'no match is an answer');
  }));

  test(`${place.name}: digests is digestOf for every key, after puts, replacements, changes of a group and removals, inside a read and outside`, () => withIndex(place, (index) => {
    const random = new Random(612);
    const keys = Array.from({ length: 60 }, (_, number) => random.pick(['key', 'claim 0', 'title', '"quoted"', '東京 🔑', '']) + ` ${number % 45}`);
    const unstorable = ['a\ud800', 'null\u0000character', 'x'.repeat(MAX_NAME_UNITS + 1)];
    const agrees = (step: string): number => {
      const expected = new Map<string, string>();
      for (const key of new Set(keys)) { const digest = index.digestOf(key); if (digest !== null) expected.set(key, digest); }
      const outside = index.digests();
      assert.deepEqual([...outside].sort(), [...expected].sort(), step);
      assert.deepEqual(index.read(() => [...index.digests()].sort()), [...expected].sort(), `${step}, inside a read`);
      for (const key of unstorable) assert.deepEqual([outside.has(key), index.digestOf(key)], [false, null]);
      assert.equal(outside.size, index.counts().documents, `${step}: a digest for every document`);
      return outside.size;
    };
    assert.equal(agrees('an empty index'), 0);
    const sizes = new Set<number>();
    for (let step = 0; step < 400; step++) {
      const key = random.pick(keys);
      const action = random.below(10);
      if (action < 5) index.put({ key, digest: `digest ${random.below(4)}`, text: `text ${random.below(50)} of ${step}`, ...(random.below(2) === 0 ? {} : { group: random.pick(GROUPS) }) });
      else if (action < 8) index.remove(key);
      else if (action < 9) index.removeGroup(random.pick(GROUPS));
      else index.transaction(() => { for (let count = 0; count < 5; count++) index.put({ key: random.pick(keys), digest: `digest ${step}`, text: 'put in one transaction' }); });
      sizes.add(agrees(`after step ${step}`));
    }
    assert.ok(sizes.size > 10 && Math.max(...sizes) > 20, 'the index grew and shrank');
  }));
}

/** Runs `body` with three connections to one index in a directory. */
function withConnections(body: (first: SearchIndex, second: SearchIndex, third: SearchIndex) => void): void {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-word-keys-')));
  const connections: SearchIndex[] = [];
  try {
    for (let number = 0; number < 3; number++) connections.push(openSearchIndex({ directory: join(base, 'index') }));
    const [first, second, third] = connections as [SearchIndex, SearchIndex, SearchIndex];
    body(first, second, third);
  } finally {
    for (const connection of connections) connection.close();
    rmSync(base, { recursive: true, force: true });
  }
}

/** What the two members tell of an index. */
function told(index: SearchIndex): unknown {
  return { keys: [...index.wordKeys('gateway', EVERYWHERE)].sort(), scoped: [...index.wordKeys('gateway', { kind: 'keys', keys: new Set(['one', 'new']) })].sort(), digests: [...index.digests()].sort() };
}

test('wordKeys and digests take no write lock: they answer while another connection is inside a write transaction, and no writer waits for a read that holds them', () => withConnections((first, second, third) => {
  first.put({ key: 'one', digest: 'first', text: 'the gateway did restart' });
  first.put({ key: 'two', digest: 'first', text: 'a gateway timeout' });
  const before = told(first);
  assert.deepEqual(before, { keys: ['one', 'two'], scoped: ['one'], digests: [['one', 'first'], ['two', 'first']] });
  // The first connection holds the write lock: a call of the second that needed it would wait for it and fail.
  first.transaction(() => {
    first.put({ key: 'new', digest: 'first', text: 'a lighthouse beside the gateway' });
    first.remove('two');
    assert.deepEqual(told(second), before, 'the second connection reads the state before the write, without waiting');
    assert.deepEqual(second.read(() => told(second)), before);
    assert.notDeepEqual(told(first), before, 'the writer reads its own write');
  });
  const after = told(second);
  assert.deepEqual(after, { keys: ['new', 'one'], scoped: ['new', 'one'], digests: [['new', 'first'], ['one', 'first']] });
  // Inside a read both are of that read's state, and a third connection writes and commits meanwhile.
  second.read(() => {
    assert.deepEqual(told(second), after);
    third.put({ key: 'one', digest: 'second', text: 'nothing of the kind' });
    third.put({ key: 'late', digest: 'first', text: 'the gateway again' });
    assert.deepEqual(told(second), after, 'the read still tells the state it began with');
    assert.notDeepEqual(told(first), after);
  });
  assert.deepEqual(told(second), { keys: ['late', 'new'], scoped: ['new'], digests: [['late', 'first'], ['new', 'first'], ['one', 'second']] });
}));
