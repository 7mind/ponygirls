// The ranking by any word of a query: which chunks it names, in which order, and that it asks and refuses as the
// search for every word does.
import assert from 'node:assert/strict';
import test from 'node:test';
import { MAX_PAGE_LIMIT, MAX_QUERY_UNITS, SearchRefusal, parts, runs, words, type Page, type Refusal, type Scope, type SearchIndex, type WordHit } from '../src/index.ts';
import { chunksOf } from '../src/chunks.ts';
import { anyWordExpression, wordExpression } from '../src/word-tokens.ts';
import { EVERYWHERE, Random, places, withIndex } from './support.ts';
import { compareByCodePoint } from './vector-support.ts';

const FIRST: Page = { limit: MAX_PAGE_LIMIT, offset: 0 };
const keysOf = (hits: readonly WordHit[]): string[] => hits.map((hit) => hit.key);
const hex = (word: string): string => Buffer.from(word, 'utf8').toString('hex');

function refusal(call: () => unknown): Refusal {
  try { call(); } catch (error) {
    assert.ok(error instanceof SearchRefusal, `refused with a SearchRefusal, not ${String(error)}`);
    return error.reason;
  }
  return assert.fail('the call was answered, not refused');
}

/** The words a query asks for, by the word rule alone: of every run its words and its parts. */
const askedBy = (query: string): Set<string> => new Set(runs(query).flatMap((run) => [...words(run), ...parts(run)]));
/** The words and the parts of a text, as a chunk's row of the word index has them. */
const heldBy = (text: string): Set<string> => new Set([...words(text), ...parts(text)]);

/** Every page of an answer, read to its end. */
function allHits(index: SearchIndex, query: string, scope: Scope): WordHit[] {
  const first = index.anyWords(query, scope, FIRST);
  const hits = [...first.hits];
  while (hits.length < first.total) hits.push(...index.anyWords(query, scope, { limit: MAX_PAGE_LIMIT, offset: hits.length }).hits);
  return hits;
}

test('the expression of a query asks for the words of every run and the parts of a compound, each once, any of them', () => {
  assert.equal(anyWordExpression('restart HTTPServer now'), ['restart', 'httpserver', 'http', 'server', 'now'].map((word) => `"${hex(word)}"`).join(' OR '));
  assert.equal(anyWordExpression('restart HTTPServer now'), '"72657374617274" OR "68747470736572766572" OR "68747470" OR "736572766572" OR "6e6f77"');
  // A word that is asked twice, as a word and as a part or in two runs, is one term.
  assert.equal(anyWordExpression('server HTTPServer Server http'), ['server', 'httpserver', 'http'].map((word) => `"${hex(word)}"`).join(' OR '));
  // One run of one word is asked alike by both searches.
  assert.equal(anyWordExpression('-- restart !!'), `"${hex('restart')}"`);
  assert.equal(wordExpression('-- restart !!'), `("${hex('restart')}")`);
});

for (const place of places()) {
  test(`${place.name}: a chunk with one of the asked words is a hit, one with all of them stands before it, and one with none is no hit`, () => withIndex(place, (index) => {
    const texts = new Map([
      ['all', 'alpha beta gamma are named here'],
      ['two', 'alpha and beta are named here'],
      ['one', 'only gamma is named here today'],
      ['none', 'nothing of the kind is named here'],
      ['other', 'alphabet soup, betas and gammas'],
    ]);
    for (const [key, text] of texts) index.put({ key, digest: `digest of ${key}`, text });
    const page = index.anyWords('alpha beta gamma', EVERYWHERE, FIRST);
    assert.deepEqual([keysOf(page.hits), page.total], [['all', 'two', 'one'], 3]);
    assert.ok(page.hits.every((hit) => hit.score > 0));
    assert.deepEqual(page.hits.map((hit) => hit.score), page.hits.map((hit) => hit.score).toSorted((left, right) => right - left));
    assert.deepEqual(page.hits.map((hit) => [hit.start, hit.length]), ['all', 'two', 'one'].map((key) => [0, (texts.get(key) as string).length]));
    // The search for every word names the one chunk that holds them all.
    assert.deepEqual(keysOf(index.words('alpha beta gamma', EVERYWHERE, FIRST).hits), ['all']);
    // A word that no chunk holds changes nothing; a query of such words alone has no hit, and an empty page says so.
    assert.deepEqual(index.anyWords('alpha beta gamma absentword', EVERYWHERE, FIRST), page);
    assert.deepEqual(index.anyWords('absentword otherabsent', EVERYWHERE, FIRST), { hits: [], total: 0 });
    // Asking a word twice is asking it once.
    assert.deepEqual(index.anyWords('gamma gamma GAMMA alpha beta', EVERYWHERE, FIRST), page);
    // A query of one word in one run is answered as the search for every word answers it.
    assert.deepEqual(index.anyWords('beta', EVERYWHERE, FIRST), index.words('beta', EVERYWHERE, FIRST));
  }));

  test(`${place.name}: a rarer word counts for more, and a compound is asked by its word and by its parts`, () => withIndex(place, (index) => {
    for (let number = 0; number < 12; number++) index.put({ key: `common-${number}`, digest: 'd', text: `the server answered request ${number} and went on` });
    index.put({ key: 'rare', digest: 'd', text: 'the quorum was lost and nothing went on' });
    index.put({ key: 'compound', digest: 'd', text: 'the HTTPServer was started and went on' });
    index.put({ key: 'part', digest: 'd', text: 'plain http was refused and nothing went on' });
    // One asked word that one chunk holds outweighs one that many hold.
    const page = index.anyWords('server quorum', EVERYWHERE, FIRST);
    assert.deepEqual([page.hits[0]?.key, page.total], ['rare', 14]);
    // The chunk that holds the compound holds its word and both its parts; a chunk that holds one part is a hit too.
    const compound = index.anyWords('HTTPServer', EVERYWHERE, FIRST);
    assert.deepEqual([compound.hits[0]?.key, new Set(keysOf(compound.hits)).has('part'), compound.total], ['compound', true, 14]);
    assert.deepEqual(keysOf(index.words('HTTPServer', EVERYWHERE, FIRST).hits), ['compound']);
  }));

  test(`${place.name}: the hits are every chunk in scope that holds an asked word, the total counts them, and the pages are that ranking cut`, () => withIndex(place, (index) => {
    const random = new Random(41);
    const vocabulary = ['server', 'http', 'HTTPServer', 'archive', 'index', 'archiveIndex', 'deploy', 'gateway', 'restart', 'timeout', 'Сервер', '東京', 'k8s', 'the', 'of', 'x'];
    const documents = new Map<string, string>();
    for (let number = 0; number < 260; number++) {
      const text = Array.from({ length: 1 + random.below(9) }, () => random.pick(vocabulary)).join(random.pick([' ', '\n', '.', '_', '/']));
      documents.set(`doc-${String(number).padStart(3, '0')}`, text);
    }
    // Two documents of the same text: the same score, so the key decides; and one of two chunks.
    documents.set('same-b', 'gateway restart timeout');
    documents.set('same-a', 'gateway restart timeout');
    // Three chunks: lines that fill a chunk each, with an asked word in the second and in the third.
    documents.set('long', `${'filler '.repeat(291)}\ngateway ${'filler '.repeat(291)}\nrestart`);
    assert.equal(chunksOf(documents.get('long') as string).length, 3);
    for (const [key, text] of documents) index.put({ key, digest: 'd', text });
    const chunks = [...documents].flatMap(([key, text]) => chunksOf(text).map((chunk) => ({ key, start: chunk.start, held: heldBy(text.slice(chunk.start, chunk.start + chunk.length)) })));
    const scopes: Scope[] = [EVERYWHERE, { kind: 'keys', keys: new Set([...documents.keys()].filter((_key, at) => at % 3 === 0)) }, { kind: 'keys', keys: new Set(['same-a', 'same-b', 'long', 'not indexed']) }, { kind: 'keys', keys: new Set() }];
    for (const query of ['gateway restart', 'HTTPServer deploy', 'archive_index сервер', 'the of x', 'k8s 東京 timeout absentword', 'ArchiveIndex']) {
      const asked = askedBy(query);
      for (const scope of scopes) {
        const expected = chunks.filter((chunk) => (scope.kind === 'all' || (scope.kind === 'keys' && scope.keys.has(chunk.key))) && [...asked].some((word) => chunk.held.has(word)));
        const hits = allHits(index, query, scope);
        const name = `${query} in ${scope.kind === 'keys' ? `${scope.keys.size} keys` : 'all'}`;
        assert.equal(index.anyWords(query, scope, { limit: 1, offset: 0 }).total, expected.length, name);
        assert.deepEqual(hits.map((hit) => `${hit.key} ${hit.start}`).toSorted(), expected.map((chunk) => `${chunk.key} ${chunk.start}`).toSorted(), name);
        // Higher score first, then the key by code point, then the start.
        assert.deepEqual(hits, hits.toSorted((left, right) => right.score - left.score || compareByCodePoint(left.key, right.key) || left.start - right.start), name);
        // Pages of other sizes are the same ranking, cut.
        for (const limit of [1, 7]) {
          for (let offset = 0; offset < Math.min(hits.length, 30); offset += limit) assert.deepEqual(index.anyWords(query, scope, { limit, offset }).hits, hits.slice(offset, offset + limit), `${name} from ${offset}`);
        }
      }
    }
    const same = allHits(index, 'gateway restart timeout', { kind: 'keys', keys: new Set(['same-a', 'same-b', 'long']) });
    assert.deepEqual(keysOf(same), ['same-a', 'same-b', 'long', 'long']);
    assert.equal(same[0]?.score, same[1]?.score);
  }));

  test(`${place.name}: what the search for every word refuses, the search for any word refuses with the same reason`, () => withIndex(place, (index) => {
    for (let number = 0; number < 5; number++) index.put({ key: `doc-${number}`, digest: 'd', text: `gateway restart ${number}` });
    const long = 'word '.repeat(MAX_QUERY_UNITS / 5 + 1);
    const queries = ['', '   ', '?! --', long, 'a'.repeat(256), `ok ${'é'.repeat(128)}`, 'server Camel'.concat('x'.repeat(260))];
    for (const query of queries) {
      const reason = refusal(() => index.words(query, EVERYWHERE, FIRST));
      assert.deepEqual(refusal(() => index.anyWords(query, EVERYWHERE, FIRST)), reason, JSON.stringify(query.slice(0, 30)));
    }
    assert.deepEqual(refusal(() => index.anyWords('?!', EVERYWHERE, FIRST)), { kind: 'no-word' });
    assert.deepEqual(refusal(() => index.anyWords(long, EVERYWHERE, FIRST)), { kind: 'query-too-long', units: long.length, limit: MAX_QUERY_UNITS });
    assert.deepEqual(refusal(() => index.anyWords('a'.repeat(256), EVERYWHERE, FIRST)), { kind: 'word-too-long', bytes: 256, limit: 255 });
    const pages: Page[] = [{ limit: 0, offset: 0 }, { limit: 101, offset: 0 }, { limit: 1.5, offset: 0 }, { limit: 10, offset: -1 }, { limit: 10, offset: 0.5 }, { limit: 10, offset: 5 }, { limit: 10, offset: 6 }];
    for (const page of pages) {
      const reason = refusal(() => index.words('gateway', EVERYWHERE, page));
      assert.deepEqual(refusal(() => index.anyWords('gateway restart', EVERYWHERE, page)), reason, JSON.stringify(page));
    }
    assert.deepEqual(refusal(() => index.anyWords('gateway restart', EVERYWHERE, { limit: 10, offset: 5 })), { kind: 'offset-beyond-total', offset: 5, total: 5 });
    // The last chunk is a page of its own; an offset is beyond the total only above 0.
    assert.equal(index.anyWords('gateway restart', EVERYWHERE, { limit: 10, offset: 4 }).hits.length, 1);
    assert.deepEqual(index.anyWords('absentword', EVERYWHERE, { limit: 10, offset: 0 }), { hits: [], total: 0 });
    // A page is refused before the query is read, as in the search for every word.
    assert.deepEqual(refusal(() => index.anyWords('?!', EVERYWHERE, { limit: 0, offset: 0 })), refusal(() => index.words('?!', EVERYWHERE, { limit: 0, offset: 0 })));
  }));
}

test('the longest query the bound allows is answered: every run a word of its own, and every run a compound of three terms', () => {
  const index = places()[0]?.open();
  assert.ok(index !== undefined);
  try {
    // 512 runs of one letter each, and 341 runs of a small and a capital letter, which ask for a word and two parts.
    const letters = Array.from({ length: 512 }, (_unused, number) => String.fromCodePoint(0x4e00 + number));
    // Each is padded with separators to the bound itself: a query of exactly that many units is answered.
    const single = letters.join(' ').padEnd(MAX_QUERY_UNITS, ' ');
    const small = [...'abcdefghijklmnopqrstuvwxyzαβγδεζηθικλμνξοπρστυφχψωабвгдежзийклмнопрстуфхцчшщ'];
    const capital = [...'ABCDEFGHIJKLMNOPQRSTUVWXYZΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡΣΤΥΦΧΨΩАБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩ'];
    const compounds = Array.from({ length: 341 }, (_unused, number) => `${small[number % small.length]}${capital[(number + 5 * Math.floor(number / small.length) + 3) % capital.length]}`).join(' ').padEnd(MAX_QUERY_UNITS, '.');
    assert.deepEqual([single.length, compounds.length], [MAX_QUERY_UNITS, MAX_QUERY_UNITS]);
    // One unit more is beyond the bound.
    for (const query of [single, compounds]) assert.deepEqual(refusal(() => index.anyWords(`${query} `, EVERYWHERE, FIRST)), { kind: 'query-too-long', units: MAX_QUERY_UNITS + 1, limit: MAX_QUERY_UNITS });
    assert.equal(askedBy(single).size, 512);
    assert.ok(askedBy(compounds).size > 400, `${askedBy(compounds).size} terms`);
    // Chunks of a few of those letters each, and chunks that hold none of them.
    const random = new Random(43);
    const pool = [...letters, ...small, ...capital, 'unasked', 'words', 'only'];
    const documents = new Map<string, string>();
    for (let number = 0; number < 1500; number++) documents.set(`doc-${String(number).padStart(4, '0')}`, Array.from({ length: 1 + random.below(6) }, () => random.pick(pool)).join(' '));
    for (let number = 0; number < 100; number++) documents.set(`none-${number}`, 'unasked words only');
    index.transaction(() => { for (const [key, text] of documents) index.put({ key, digest: 'd', text }); });
    for (const query of [single, compounds]) {
      const asked = askedBy(query);
      const expected = [...documents].filter(([, text]) => [...heldBy(text)].some((word) => asked.has(word))).map(([key]) => key);
      const page = index.anyWords(query, EVERYWHERE, FIRST);
      assert.equal(page.total, expected.length);
      assert.ok(expected.length > 500 && expected.length < documents.size);
      assert.deepEqual(keysOf(allHits(index, query, EVERYWHERE)).toSorted(), expected.toSorted());
      // The search for every word has an expression of the same query too, and finds no chunk that holds them all.
      assert.equal(index.words(query, EVERYWHERE, FIRST).total, 0);
    }
  } finally {
    index.close();
    places()[0]?.dispose();
  }
});
