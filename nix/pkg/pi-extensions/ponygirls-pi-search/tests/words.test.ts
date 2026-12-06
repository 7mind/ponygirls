// The word leg: what a query requires is stated here with the word rule alone, and the index is held to it.
import assert from 'node:assert/strict';
import test from 'node:test';
import { MAX_PAGE_LIMIT, MAX_QUERY_UNITS, MAX_WORD_BYTES, SearchRefusal, parts, runs, words, type Refusal, type Scope, type SearchIndex, type WordHit } from '../src/index.ts';
import { chunksOf } from '../src/chunks.ts';
import { indexBody } from '../src/word-tokens.ts';
import { EVERYWHERE, Random, places, withIndex } from './support.ts';

const VOCABULARY = [
  'server', 'http', 'HTTPServer', 'httpserver', 'archive', 'index', 'archiveIndex', 'ArchiveIndex', 'archiveindex', 'ARCHIVEINDEX', 'sha256', 'sha256Sum',
  'k8s', 'K8S', 'deploy', 'gateway', 'py', 'ΟΔΟΣ', 'οδος', 'ΟΔΟΣ.Name', '\u0130stanbul', '東京', '東京タワー', 'Сервер', 'сервер', 'cafe\u0301s', 'v2', 'UTF8String', 'x', 'the', 'of',
];
const SEPARATORS = [' ', ' ', ' ', '\n', '.', '/', '_', '-', ', ', '\u0000', '\ud83d', '😀', '\t', '(', '";"'];
const QUERIES = [
  ...VOCABULARY, 'http server', 'HTTP_SERVER', 'archive index', 'Archive Index', 'server archive', 'sha256Sum k8s', 'deploy/gateway.py', 'the of x', 'K8S v2 UTF8String',
  'utf8 string', 'ΟΔΟΣ', 'name', 'istanbul', 'i stanbul', 'tower', 'タワー', 'СЕРВЕР', 'cafe', 'cafes', 'absentword', 'server absentword', '-- server !!', 'HTTPServer archiveIndex',
];

const all = (page: number): { limit: number; offset: number } => ({ limit: MAX_PAGE_LIMIT, offset: page * MAX_PAGE_LIMIT });

/** A chunk of a document with the words and the parts of its text. */
interface CutChunk { readonly key: string; readonly place: string; readonly tokens: ReadonlySet<string> }

function cutChunks(documents: ReadonlyMap<string, string>): CutChunk[] {
  return [...documents].flatMap(([key, text]) => chunksOf(text).map((chunk) => {
    const chunkText = text.slice(chunk.start, chunk.start + chunk.length);
    return { key, place: `${key} ${chunk.start} ${chunk.length}`, tokens: new Set([...words(chunkText), ...parts(chunkText)]) };
  }));
}

/** Whether a chunk holds what the query requires: of each run of the query all its words, or all its parts. */
function holds(chunk: CutChunk, query: string): boolean {
  return runs(query).every((run) => words(run).every((word) => chunk.tokens.has(word)) || parts(run).every((part) => chunk.tokens.has(part)));
}

function generatedDocuments(random: Random): Map<string, string> {
  const documents = new Map<string, string>();
  for (let number = 0; number < 40; number++) {
    let text = '';
    for (let count = random.below(1200); count > 0; count--) text += random.pick(VOCABULARY) + random.pick(SEPARATORS);
    documents.set(`document-${String(number).padStart(2, '0')}`, text);
  }
  return documents;
}

/** Every hit of a query, read in pages of `limit`. */
function everyHit(index: SearchIndex, query: string, scope: Scope, limit: number): { hits: WordHit[]; total: number } {
  const first = index.words(query, scope, { limit, offset: 0 });
  const hits = [...first.hits];
  while (hits.length < first.total) {
    const next = index.words(query, scope, { limit, offset: hits.length });
    assert.equal(next.total, first.total, 'every page states the same total');
    assert.ok(next.hits.length > 0 && next.hits.length <= limit);
    hits.push(...next.hits);
  }
  assert.ok(first.hits.length === Math.min(limit, first.total), 'a page is full unless it is the last');
  return { hits, total: first.total };
}

function refusal(call: () => unknown): Refusal {
  try { call(); } catch (error) {
    assert.ok(error instanceof SearchRefusal, `refused with a SearchRefusal, not ${String(error)}`);
    return error.reason;
  }
  return assert.fail('the call was answered, not refused');
}

for (const place of places()) {
  test(`${place.name}: every hit holds what the query requires, every chunk that holds it is counted, and pages are slices of one ordering`, () => withIndex(place, (index) => {
    const random = new Random(460);
    const documents = generatedDocuments(random);
    index.transaction(() => { for (const [key, text] of documents) index.put({ key, digest: 'first', text }); });
    const keys = [...documents.keys()];
    const chunks = cutChunks(documents);
    assert.ok(chunks.length > 3 * keys.length, 'the documents have several chunks');
    const some: Scope = { kind: 'keys', keys: new Set(keys.filter(() => random.below(3) === 0)) };
    const scopes: Scope[] = [EVERYWHERE, some];
    let matched = 0;
    for (const query of QUERIES) {
      for (const scope of scopes) {
        const expected: Set<string> = new Set(chunks.filter((chunk) => (scope.kind === 'all' || (scope.kind === 'keys' && scope.keys.has(chunk.key))) && holds(chunk, query)).map((chunk) => chunk.place));
        const { hits, total } = everyHit(index, query, scope, MAX_PAGE_LIMIT);
        assert.equal(total, expected.size, `the total of ${JSON.stringify(query)}`);
        assert.deepEqual(new Set(hits.map((hit) => `${hit.key} ${hit.start} ${hit.length}`)), expected, `the hits of ${JSON.stringify(query)}`);
        assert.equal(hits.length, total, 'no chunk is a hit twice');
        hits.forEach((hit, at) => {
          const next = hits[at + 1];
          if (next === undefined) return;
          const inOrder = hit.score > next.score || (hit.score === next.score && (hit.key < next.key || (hit.key === next.key && hit.start < next.start)));
          assert.ok(inOrder, `a better score first, then by key, then by start: ${JSON.stringify([hit, next])}`);
        });
        assert.deepEqual(everyHit(index, query, scope, 1 + random.below(9)).hits, hits, 'smaller pages are slices of the same ordering');
        matched += total;
      }
    }
    assert.ok(matched > 1000, 'the queries matched');
  }));

  test(`${place.name}: a compound is found by itself and by its parts, and parts are not found by their compound`, () => withIndex(place, (index) => {
    const texts = { server: 'the HTTPServer started', spaced: 'an archive index', joined: 'the archiveindex file', camel: 'see ArchiveIndex.scala', far: 'an index of every archive' };
    for (const [key, text] of Object.entries(texts)) index.put({ key, digest: 'd', text });
    const found = (query: string): string[] => index.words(query, EVERYWHERE, all(0)).hits.map((hit) => hit.key).sort();
    for (const query of ['server', 'http server', 'httpserver', 'HTTPServer', 'HttpServer', 'SERVER http']) assert.deepEqual(found(query), ['server'], query);
    assert.deepEqual(found('archiveindex'), ['camel', 'joined']);
    assert.deepEqual(found('archive index'), ['camel', 'far', 'spaced']);
    assert.deepEqual(found('ArchiveIndex'), ['camel', 'far', 'joined', 'spaced']);
    assert.deepEqual(found('archive_index started'), []);
    assert.deepEqual(found('serve'), [], 'no stemming and no prefix');
    assert.deepEqual(found('the'), ['joined', 'server'], 'no stop word');
  }));

  test(`${place.name}: a capital sigma of a chunk is folded by what stands around it in the chunk`, () => withIndex(place, (index) => {
    index.put({ key: 'before a name', digest: 'd', text: 'ΟΔΟΣ.Name' });
    index.put({ key: 'before a space', digest: 'd', text: 'ΟΔΟΣ ΤΗΣ' });
    const found = (query: string): string[] => index.words(query, EVERYWHERE, all(0)).hits.map((hit) => hit.key).sort();
    assert.deepEqual(found('οδοσ'), ['before a name'], 'a cased letter follows the sigma past the full stop: it is no final sigma');
    assert.deepEqual(found('οδος'), ['before a space'], 'nothing cased follows: a final sigma');
    assert.deepEqual(found('name'), ['before a name']);
    assert.deepEqual(found('ΟΔΟΣ'), ['before a space'], 'a run of a query is folded on its own, where its sigma is final');
    assert.deepEqual(found('ΟΔΟΣ.Name'), [], 'so the query that is the text itself does not find it');
  }));

  test(`${place.name}: a query at the bound is answered, however many runs it has, and one unit above it is refused`, () => withIndex(place, (index) => {
    const letters = [...'abcdefghijklmnopqrstuvwxyz'];
    const pairs = letters.flatMap((first) => letters.map((second) => first + second)).slice(0, 341);
    index.put({ key: 'pairs', digest: 'd', text: pairs.join(' ') });
    index.put({ key: 'camel', digest: 'd', text: 'x y' });
    index.put({ key: 'joined', digest: 'd', text: 'xy' });
    assert.deepEqual(index.counts(), { documents: 3, chunks: 3 });
    const found = (query: string): string[] => index.words(query, EVERYWHERE, all(0)).hits.map((hit) => hit.key).sort();
    const everyPair = `${pairs.toReversed().join(',')},,`;
    assert.equal(everyPair.length, MAX_QUERY_UNITS);
    assert.deepEqual(found(everyPair), ['pairs'], 'a query of 341 runs at the bound');
    assert.deepEqual(found(everyPair.replace('aa', 'zz')), [], 'the same with one word the chunk does not have');
    const everyUnitARun = 'x '.repeat(MAX_QUERY_UNITS / 2);
    assert.deepEqual(found(everyUnitARun), ['camel'], 'a query of 512 runs');
    const camelCase = 'xY '.repeat(341) + '.';
    assert.equal(camelCase.length, MAX_QUERY_UNITS);
    assert.deepEqual(found(camelCase), ['camel', 'joined'], 'a query of 341 runs that each ask for a compound or its parts');
    for (const query of [`${everyPair},`, `${everyUnitARun}x`, 'x'.repeat(MAX_QUERY_UNITS + 1), ' '.repeat(MAX_QUERY_UNITS + 1)]) {
      assert.deepEqual(refusal(() => index.words(query, EVERYWHERE, all(0))), { kind: 'query-too-long', units: MAX_QUERY_UNITS + 1, limit: MAX_QUERY_UNITS });
    }
  }));

  test(`${place.name}: a hit is a chunk of its document, and a better match scores higher`, () => withIndex(place, (index) => {
    const line = 'filler words fill this line up to its end\n';
    const text = `${line.repeat(120)}needle needle needle\n${line.repeat(120)}one needle\n${line.repeat(10)}`;
    index.put({ key: 'long', digest: 'd', text });
    const page = index.words('needle', EVERYWHERE, all(0));
    assert.equal(page.total, 2);
    const chunks = chunksOf(text);
    for (const hit of page.hits) {
      assert.ok(chunks.some((chunk) => chunk.start === hit.start && chunk.length === hit.length));
      assert.ok(text.slice(hit.start, hit.start + hit.length).includes('needle'));
    }
    const [best, second] = page.hits;
    assert.ok(best !== undefined && second !== undefined && best.score > second.score);
    assert.ok(text.slice(best.start, best.start + best.length).includes('needle needle needle'));
  }));

  test(`${place.name}: a word above the limit is not indexed, and one at the limit is`, () => withIndex(place, (index) => {
    const atLimit = 'é'.repeat(Math.floor(MAX_WORD_BYTES / 2)) + 'a'.repeat(MAX_WORD_BYTES % 2);
    const above = `${atLimit}a`;
    index.put({ key: 'at', digest: 'd', text: `short ${atLimit}.` });
    index.put({ key: 'above', digest: 'd', text: `short ${above}.` });
    assert.equal(index.words(atLimit, EVERYWHERE, all(0)).total, 1);
    assert.equal(index.words('short', EVERYWHERE, all(0)).total, 2);
    assert.deepEqual(refusal(() => index.words(`short ${above}`, EVERYWHERE, all(0))), { kind: 'word-too-long', bytes: MAX_WORD_BYTES + 1, limit: MAX_WORD_BYTES });
    assert.equal(indexBody(`short ${above}.`), indexBody('short'));
    assert.notEqual(indexBody(`short ${atLimit}.`), indexBody('short'));
  }));

  test(`${place.name}: what cannot be answered is refused with its reason, never answered with an empty page`, () => withIndex(place, (index) => {
    index.put({ key: 'one', digest: 'd', text: 'alpha beta' });
    index.put({ key: 'two', digest: 'd', text: 'alpha gamma' });
    const page = { limit: 10, offset: 0 };
    for (const query of ['', '   ', '-- !! ..', '\u0301\ud800\u0000', '²½']) assert.deepEqual(refusal(() => index.words(query, EVERYWHERE, page)), { kind: 'no-word' }, JSON.stringify(query));
    for (const limit of [0, -1, MAX_PAGE_LIMIT + 1, 1.5, Number.NaN]) {
      assert.deepEqual(refusal(() => index.words('alpha', EVERYWHERE, { limit, offset: 0 })), { kind: 'limit-out-of-range', limit, minimum: 1, maximum: MAX_PAGE_LIMIT });
    }
    for (const offset of [-1, 0.5, Number.POSITIVE_INFINITY]) assert.deepEqual(refusal(() => index.words('alpha', EVERYWHERE, { limit: 10, offset })), { kind: 'offset-out-of-range', offset });
    assert.deepEqual(refusal(() => index.words('alpha', EVERYWHERE, { limit: 10, offset: 2 })), { kind: 'offset-beyond-total', offset: 2, total: 2 });
    assert.deepEqual(refusal(() => index.words('delta', EVERYWHERE, { limit: 10, offset: 1 })), { kind: 'offset-beyond-total', offset: 1, total: 0 });
    assert.deepEqual(index.words('delta', EVERYWHERE, page), { hits: [], total: 0 }, 'no match is an answer: the one empty page');
    assert.equal(index.words('alpha', EVERYWHERE, { limit: 1, offset: 1 }).hits.length, 1);
  }));
}
