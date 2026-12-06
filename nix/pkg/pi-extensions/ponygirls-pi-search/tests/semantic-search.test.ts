// Searching by meaning and by meaning joined with words: what a page ranks, what it says it could not rank, and
// what is refused.
import assert from 'node:assert/strict';
import { mkdtempSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import {
  CHUNKS_PER_REQUEST, LEG_WINDOW, MAX_QUERY_UNITS, RECIPROCAL_RANK_CONSTANT, manifestId, openSearchIndex, openSemanticSearch, openVectors,
  type Page, type RankedHit, type RankedPage, type SearchIndex,
} from '../src/index.ts';
import { joinedByReciprocalRank } from '../src/semantic/fusion.ts';
import { EVERYWHERE, places } from './support.ts';
import { vectorsOnly } from './graph-support.ts';
import { compareByCodePoint } from './vector-support.ts';
import {
  FIRST_MANIFEST, NEVER_ABORTED, SENTENCES, STOPPED, WHOLE, ManualClock, ScriptedService, START_TIME, Texts,
  again, putNumbered, putSentences, refusalOf, setting, stepsToTheEnd, wordsVector,
} from './semantic-support.ts';

const TEN: Page = { limit: 10, offset: 0 };
const WINDOW: Page = { limit: LEG_WINDOW, offset: 0 };
const SPACE = { id: manifestId(FIRST_MANIFEST), dimensions: FIRST_MANIFEST.space.dimensions };
const keysOf = (page: RankedPage): string[] => page.hits.map((hit) => hit.key);
/** The term of one leg for a chunk of rank `rank`, written out here apart from the code under test. */
const term = (rank: number): number => 1 / (RECIPROCAL_RANK_CONSTANT + rank);

/** The join of two legs as the contract states it, worked out here from each leg's own answer. */
function joined(index: SearchIndex, query: string): RankedHit[] {
  const wordLeg = index.words(query, EVERYWHERE, WINDOW).hits;
  const vectorLeg = openVectors(index, SPACE).exact(wordsVector(query, FIRST_MANIFEST), LEG_WINDOW, EVERYWHERE);
  const scores = new Map<string, RankedHit>();
  const add = (key: string, start: number, length: number, rank: number): void => {
    const name = JSON.stringify([key, start, length]);
    scores.set(name, { key, start, length, score: (scores.get(name)?.score ?? 0) + term(rank) });
  };
  wordLeg.forEach((hit, place) => add(hit.key, hit.start, hit.length, place + 1));
  vectorLeg.forEach((hit, place) => add(hit.chunk.key, hit.chunk.start, hit.chunk.length, place + 1));
  return [...scores.values()].sort((left, right) => right.score - left.score || compareByCodePoint(left.key, right.key) || left.start - right.start);
}

for (const place of places()) {
  test(`${place.name}: documents are put, steps embed them to the end, and the chunk nearest in meaning is ranked first`, async () => {
    const index = place.open();
    try {
      const { search, service, texts } = setting(index);
      putSentences(index, texts);
      const reports = await stepsToTheEnd(search, WHOLE);
      assert.equal(reports.reduce((sum, report) => sum + report.embedded, 0), SENTENCES.size);
      assert.deepEqual(new Set(service.documentTexts), new Set(SENTENCES.values()));
      const status = search.status();
      assert.deepEqual([status.chunks, status.withVector, status.inGraph, status.unavailable], [SENTENCES.size, SENTENCES.size, SENTENCES.size, 0]);

      const moons = await search.semantic('which planet has two moons', EVERYWHERE, TEN, NEVER_ABORTED);
      assert.deepEqual([moons.mode, moons.space, moons.pending, moons.partial, moons.ranked], ['semantic', SPACE.id, 0, false, SENTENCES.size]);
      assert.equal(keysOf(moons)[0], 'mars');
      assert.equal(keysOf(await search.semantic('machine code of the compiler', EVERYWHERE, TEN, NEVER_ABORTED))[0], 'compiler');
      assert.equal(keysOf(await search.semantic('sourdough bread and rye loaves', EVERYWHERE, TEN, NEVER_ABORTED))[0], 'bread');
      // The page is the ranking of the stored vectors, best first.
      const exact = openVectors(index, SPACE).exact(wordsVector('which planet has two moons', FIRST_MANIFEST), 10, EVERYWHERE);
      assert.deepEqual(moons.hits, exact.map((hit) => ({ key: hit.chunk.key, start: hit.chunk.start, length: hit.chunk.length, score: hit.score })));

      const harbour = await search.hybrid('harbour station', EVERYWHERE, WINDOW, NEVER_ABORTED);
      assert.deepEqual([harbour.mode, harbour.pending, harbour.partial], ['hybrid', 0, false]);
      assert.deepEqual(harbour.hits, joined(index, 'harbour station'));
      // The tram alone has both words; every other chunk is ranked by its vector only.
      assert.equal(keysOf(harbour)[0], 'tram');
      assert.equal(harbour.ranked, SENTENCES.size);

      // A second object over the same index finds every vector there and sends no text.
      const requests = service.documentRequests.length;
      const second = again(index, { search, service, texts, clock: new ManualClock(START_TIME) });
      const secondReports = await stepsToTheEnd(second, WHOLE);
      assert.equal(service.documentRequests.length, requests);
      assert.equal(secondReports.reduce((sum, report) => sum + report.embedded, 0), 0);
      assert.deepEqual(await second.semantic('which planet has two moons', EVERYWHERE, TEN, NEVER_ABORTED), moons);
      assert.deepEqual(await second.hybrid('harbour station', EVERYWHERE, WINDOW, NEVER_ABORTED), harbour);
      second.close();
      search.close();
    } finally {
      index.close();
      place.dispose();
    }
  });

  test(`${place.name}: a page says how many chunks could not take part, and ranks only chunks whose vector the graph holds`, async () => {
    const index = place.open();
    try {
      const { search, service, texts } = setting(index);
      const keys = putNumbered(index, texts, 'first', 40);
      const query = 'the first series';
      const asked = (): Promise<RankedPage> => search.semantic(query, EVERYWHERE, WINDOW, NEVER_ABORTED);

      // The manifest is adopted and nothing is embedded yet: every chunk is pending.
      await search.step(WHOLE, NEVER_ABORTED);
      assert.equal(service.documentRequests.length, 0);
      assert.deepEqual(await asked(), { mode: 'semantic', space: SPACE.id, hits: [], ranked: 0, pending: 40, partial: true });
      const hybridBefore = await search.hybrid(query, EVERYWHERE, WINDOW, NEVER_ABORTED);
      assert.deepEqual([hybridBefore.pending, hybridBefore.partial, hybridBefore.ranked], [40, true, 40]);

      // Half-way: one request of chunks is stored, and the graph has taken in five of its vectors.
      await search.step(vectorsOnly(5), NEVER_ABORTED);
      const stored = keys.slice(0, CHUNKS_PER_REQUEST);
      assert.deepEqual(service.documentRequests.map((request) => request.length), [CHUNKS_PER_REQUEST]);
      const status = search.status();
      assert.deepEqual([status.chunks, status.withVector, status.inGraph], [40, CHUNKS_PER_REQUEST, 5]);
      const halfWay = await asked();
      assert.deepEqual([halfWay.pending, halfWay.partial, halfWay.ranked], [35, true, 5]);
      assert.deepEqual(new Set(keysOf(halfWay)), new Set(stored.slice(0, 5)));
      // A scope of few keys: the chunks whose vector the graph does not hold are pending there too, and none of
      // them is ranked, though a vector is stored for six of these ten.
      const behind = { kind: 'keys', keys: new Set(keys.slice(10, 20)) } as const;
      assert.deepEqual(await search.semantic(query, behind, WINDOW, NEVER_ABORTED), { mode: 'semantic', space: SPACE.id, hits: [], ranked: 0, pending: 10, partial: true });
      const across = { kind: 'keys', keys: new Set(keys.slice(3, 12)) } as const;
      const scoped = await search.semantic(query, across, WINDOW, NEVER_ABORTED);
      assert.deepEqual([keysOf(scoped).toSorted(), scoped.pending, scoped.partial], [keys.slice(3, 5), 7, true]);
      const scopedHybrid = await search.hybrid(query, across, WINDOW, NEVER_ABORTED);
      assert.deepEqual([scopedHybrid.pending, scopedHybrid.partial, scopedHybrid.ranked], [7, true, 9]);

      await stepsToTheEnd(search, WHOLE);
      const whole = await asked();
      assert.deepEqual([whole.pending, whole.partial, whole.ranked], [0, false, 40]);

      // Documents are added: they are pending until a step has embedded them and the graph holds them.
      const added = putNumbered(index, texts, 'later', 3);
      const afterAdding = await asked();
      assert.deepEqual([afterAdding.pending, afterAdding.partial, afterAdding.ranked], [3, true, 40]);
      assert.ok(keysOf(afterAdding).every((key) => !added.includes(key)));
      await search.step(vectorsOnly(1), NEVER_ABORTED);
      const afterOne = await asked();
      assert.deepEqual([afterOne.pending, afterOne.ranked], [2, 41]);
      assert.equal(keysOf(afterOne).filter((key) => added.includes(key)).length, 1);
      await stepsToTheEnd(search, WHOLE);
      const afterAll = await search.hybrid('the later series', EVERYWHERE, WINDOW, NEVER_ABORTED);
      assert.deepEqual([afterAll.pending, afterAll.partial, afterAll.ranked], [0, false, 43]);
      assert.deepEqual(new Set(keysOf(afterAll).slice(0, 3)), new Set(added));
      search.close();
    } finally {
      index.close();
      place.dispose();
    }
  });
}

test('a scope of few keys ranks no vector that the graph does not hold: the chunk is pending while its request is out, and while the graph is behind', async () => {
  const index = openSearchIndex({ directory: null });
  try {
    const { search, service, texts } = setting(index);
    const [first, second] = putNumbered(index, texts, 'series', 2) as [string, string];
    const onlySecond = { kind: 'keys', keys: new Set([second]) } as const;
    const onlyFirst = { kind: 'keys', keys: new Set([first]) } as const;
    const query = 'the series';
    await search.step(WHOLE, NEVER_ABORTED);
    // The request for the two documents is out: no chunk has a vector, under any scope.
    service.waitFor('documents');
    const step = search.step(vectorsOnly(1), NEVER_ABORTED);
    for (const scope of [onlySecond, onlyFirst]) {
      assert.deepEqual(await search.semantic(query, scope, TEN, NEVER_ABORTED), { mode: 'semantic', space: SPACE.id, hits: [], ranked: 0, pending: 1, partial: true });
    }
    assert.deepEqual((await search.semantic(query, EVERYWHERE, TEN, NEVER_ABORTED)).pending, 2);
    // The reply stores both vectors, and the graph takes in one: the first document's.
    service.answer();
    assert.equal((await step).embedded, 2);
    const status = search.status();
    assert.deepEqual([status.withVector, status.inGraph], [2, 1]);
    for (const ask of [search.semantic.bind(search), search.hybrid.bind(search)]) {
      const behind = await ask(query, onlySecond, TEN, NEVER_ABORTED);
      assert.deepEqual([behind.pending, behind.partial], [1, true]);
      const held = await ask(query, onlyFirst, TEN, NEVER_ABORTED);
      assert.deepEqual([keysOf(held), held.pending, held.partial], [[first], 0, false]);
    }
    // The vector that is stored and not held is not a hit: only the words rank its chunk in a hybrid page.
    assert.deepEqual((await search.semantic(query, onlySecond, TEN, NEVER_ABORTED)).hits, []);
    assert.deepEqual((await search.hybrid(query, onlySecond, TEN, NEVER_ABORTED)).hits.map((hit) => [hit.key, hit.score]), [[second, term(1)]]);
    // The graph takes the second in: its chunk is ranked, and nothing is pending.
    await search.step(vectorsOnly(1), NEVER_ABORTED);
    const whole = await search.semantic(query, onlySecond, TEN, NEVER_ABORTED);
    assert.deepEqual([keysOf(whole), whole.pending, whole.partial], [[second], 0, false]);
    search.close();
  } finally {
    index.close();
  }
});

test('the join by reciprocal rank: the sum of the terms of the legs that returned a chunk, higher first, equal scores by key, then start', () => {
  const chunk = (key: string, start: number) => ({ key, start, length: 5 });
  const wordLeg = [chunk('a', 0), chunk('b', 0), chunk('c', 0), chunk('words-only', 0), chunk('z', 5), chunk('z', 0)];
  const vectorLeg = [chunk('c', 0), chunk('b', 0), chunk('a', 0), chunk('vectors-only', 0), chunk('z', 0), chunk('z', 5)];
  assert.deepEqual(joinedByReciprocalRank([wordLeg, vectorLeg]), [
    // Ranks 1 and 3 in the one order and in the other are the same score: the key decides.
    { ...chunk('a', 0), score: term(1) + term(3) },
    { ...chunk('c', 0), score: term(3) + term(1) },
    { ...chunk('b', 0), score: term(2) + term(2) },
    // The same key and the same score: the start decides.
    { ...chunk('z', 0), score: term(6) + term(5) },
    { ...chunk('z', 5), score: term(5) + term(6) },
    // A chunk of one leg has that leg's term alone; of two keys with the same score the first by code point leads.
    { ...chunk('vectors-only', 0), score: term(4) },
    { ...chunk('words-only', 0), score: term(4) },
  ]);
  assert.ok(term(1) + term(3) > term(2) + term(2));
  assert.equal(term(1), 1 / 61);
  // A chunk of the same key and start and another length is another chunk.
  assert.deepEqual(joinedByReciprocalRank([[chunk('a', 0)], [{ key: 'a', start: 0, length: 6 }]]).map((hit) => hit.score), [term(1), term(1)]);
  assert.deepEqual(joinedByReciprocalRank([[], []]), []);
  // Keys are ordered by code point, where a character beyond the basic plane stands after U+FFFF.
  assert.deepEqual(joinedByReciprocalRank([[chunk('\u{1f600}', 0)], [chunk('\uffff', 0)]]).map((hit) => hit.key), ['\uffff', '\u{1f600}']);
});

test('a hybrid search joins the two legs: known ranks in both, a chunk that only the vectors rank, and one that only the words can', async () => {
  const index = openSearchIndex({ directory: null });
  try {
    const { search, service, texts } = setting(index);
    // The word leg ranks by how often a chunk says the word, the chunks being of one length: a, b, c, then f.
    const saying = (times: number): string => `${'zebra '.repeat(times)}${'filler '.repeat(8 - times)}`.trim();
    const documents: [string, string, number][] = [['a', saying(4), 0.5], ['b', saying(3), 0.7], ['c', saying(2), 0.9], ['e', 'nothing of the animal here at all', 0.3], ['f', saying(1), 0]];
    for (const [key, text] of documents) texts.put(index, key, text);
    // The vector leg ranks by the cosine each text is given with the query: c, b, a, then e. The text of f is not
    // available, so f has no vector and only the words can rank it.
    texts.answerWith('f', null);
    const cosines = new Map(documents.map(([, text, cosine]) => [text, cosine]));
    service.vectorOf = (text) => {
      const vector = new Float32Array(FIRST_MANIFEST.space.dimensions);
      const cosine = text === 'zebra' ? 1 : cosines.get(text);
      assert.ok(cosine !== undefined, `a text the test did not expect: ${text}`);
      vector[0] = cosine;
      vector[1] = Math.sqrt(1 - cosine * cosine);
      return vector;
    };
    await stepsToTheEnd(search, WHOLE);
    assert.deepEqual(index.words('zebra', EVERYWHERE, WINDOW).hits.map((hit) => hit.key), ['a', 'b', 'c', 'f']);
    assert.deepEqual(keysOf(await search.semantic('zebra', EVERYWHERE, WINDOW, NEVER_ABORTED)), ['c', 'b', 'a', 'e']);

    const page = await search.hybrid('zebra', EVERYWHERE, WINDOW, NEVER_ABORTED);
    assert.deepEqual(page.hits.map((hit) => [hit.key, hit.score]), [
      ['a', term(1) + term(3)],
      ['c', term(3) + term(1)],
      ['b', term(2) + term(2)],
      ['e', term(4)],
      ['f', term(4)],
    ]);
    // The chunk without a vector is ranked by its words, and the page says that one chunk did not take part.
    assert.deepEqual([page.pending, page.partial, page.ranked, search.status().unavailable], [1, true, 5, 1]);
    assert.deepEqual((await search.hybrid('zebra', EVERYWHERE, { limit: 2, offset: 1 }, NEVER_ABORTED)).hits.map((hit) => hit.key), ['c', 'b']);
    search.close();
  } finally {
    index.close();
  }
});

test('a search is refused with its reason, and never answered in another mode', async () => {
  const index = openSearchIndex({ directory: null });
  try {
    const texts = new Texts();
    putSentences(index, texts);
    const clock = new ManualClock(START_TIME);
    const dependencies = { clock, graph: { clock: STOPPED } };

    // No service is configured: a step does nothing, and the text half answers as before.
    const without = openSemanticSearch({ index, service: null, texts, dependencies });
    assert.deepEqual(await without.step(WHOLE, NEVER_ABORTED), { embedded: 0, superseded: 0, cancelled: false, more: false, nextAttemptAt: null });
    assert.deepEqual(await refusalOf(without.semantic('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'not-configured' });
    assert.deepEqual(await refusalOf(without.hybrid('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'not-configured' });
    assert.deepEqual(without.status(), { service: false, adopted: null, chunks: SENTENCES.size, withVector: 0, inGraph: 0, unavailable: 0, lastFailure: null, nextAttemptAt: null, hold: null });
    assert.equal(index.words('moons', EVERYWHERE, TEN).total, 2);
    without.close();

    // A service whose manifest is not learnt yet.
    const service = new ScriptedService(FIRST_MANIFEST);
    const search = openSemanticSearch({ index, service, texts, dependencies });
    assert.deepEqual(await refusalOf(search.semantic('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'not-adopted', failure: null });
    assert.deepEqual(await refusalOf(search.hybrid('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'not-adopted', failure: null });
    assert.deepEqual([service.asked, service.queries.length], [0, 0]);

    await stepsToTheEnd(search, WHOLE);
    for (const ask of [search.semantic.bind(search), search.hybrid.bind(search)]) {
      for (const blank of ['', ' ', '\n\t ', '\u00a0\u2003']) assert.deepEqual(await refusalOf(ask(blank, EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'blank-query' }, JSON.stringify(blank));
      const long = 'moons '.repeat(200);
      assert.deepEqual(await refusalOf(ask(long, EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'query-too-long', units: long.length, limit: MAX_QUERY_UNITS });
      for (const limit of [0, -1, 1.5, 101, Number.NaN]) {
        assert.deepEqual(await refusalOf(ask('moons', EVERYWHERE, { limit, offset: 0 }, NEVER_ABORTED)), { kind: 'limit-out-of-range', limit, minimum: 1, maximum: 100 });
      }
      for (const offset of [-1, 0.5, Number.POSITIVE_INFINITY]) assert.deepEqual(await refusalOf(ask('moons', EVERYWHERE, { limit: 10, offset }, NEVER_ABORTED)), { kind: 'offset-out-of-range', offset });
      assert.deepEqual(await refusalOf(ask('moons', EVERYWHERE, { limit: 10, offset: 91 }, NEVER_ABORTED)), { kind: 'beyond-window', offset: 91, limit: 10, window: LEG_WINDOW });
      assert.deepEqual(await refusalOf(ask('moons', EVERYWHERE, { limit: 10, offset: SENTENCES.size }, NEVER_ABORTED)), { kind: 'offset-beyond-ranked', offset: SENTENCES.size, ranked: SENTENCES.size });
      assert.deepEqual(await refusalOf(ask('moons', EVERYWHERE, TEN, AbortSignal.abort())), { kind: 'cancelled' });
    }
    // None of the refused queries was sent to the service.
    assert.deepEqual(service.queries, ['moons', 'moons']);
    assert.equal((await search.semantic('moons', EVERYWHERE, { limit: 10, offset: 90 }, NEVER_ABORTED).catch(() => null)), null);
    assert.equal((await search.semantic('moons', EVERYWHERE, { limit: 5, offset: SENTENCES.size - 1 }, NEVER_ABORTED)).hits.length, 1);

    // The word leg refuses a query that the vectors would rank: the hybrid search is refused, not answered by one leg.
    const sent = service.queries.length;
    assert.deepEqual(await refusalOf(search.hybrid('?!', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'words-refused', refusal: { kind: 'no-word' } });
    const word = 'a'.repeat(300);
    assert.deepEqual(await refusalOf(search.hybrid(word, EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'words-refused', refusal: { kind: 'word-too-long', bytes: 300, limit: 255 } });
    assert.equal(service.queries.length, sent);
    assert.equal((await search.semantic('?!', EVERYWHERE, TEN, NEVER_ABORTED)).mode, 'semantic');

    // The embedding of the query fails: both searches are refused with the client's failure.
    service.fail('query', { kind: 'status', status: 503 }, 2);
    assert.deepEqual(await refusalOf(search.semantic('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'embedding-failed', failure: { kind: 'status', status: 503 } });
    assert.deepEqual(await refusalOf(search.hybrid('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'embedding-failed', failure: { kind: 'status', status: 503 } });
    assert.equal((await search.hybrid('moons', EVERYWHERE, TEN, NEVER_ABORTED)).mode, 'hybrid');

    // A call that is cancelled while the service works ends as cancelled and changes nothing.
    const before = search.status();
    service.wait();
    const caller = new AbortController();
    const waiting = refusalOf(search.semantic('moons', EVERYWHERE, TEN, caller.signal));
    caller.abort();
    assert.deepEqual(await waiting, { kind: 'cancelled' });
    service.answer();
    assert.deepEqual(search.status(), before);

    for (const budget of [{ vectors: 0, milliseconds: 1 }, { vectors: 1.5, milliseconds: 1 }, { vectors: 1, milliseconds: 0 }, { vectors: 1, milliseconds: Number.NaN }]) {
      assert.deepEqual(await refusalOf(search.step(budget, NEVER_ABORTED)), { kind: 'budget-out-of-range', ...budget });
    }
    search.close();
    search.close();
    assert.deepEqual(await refusalOf(search.semantic('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'closed' });
    assert.deepEqual(await refusalOf(search.step(WHOLE, NEVER_ABORTED)), { kind: 'closed' });
    assert.throws(() => search.status(), { name: 'SemanticRefusal' });
  } finally {
    index.close();
  }
});

test('an index in a directory that is closed and opened again needs no text and no embedding: the stored vectors are ranked again', async () => {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-semantic-')));
  const directory = join(base, 'index');
  try {
    const service = new ScriptedService(FIRST_MANIFEST);
    const texts = new Texts();
    const clock = new ManualClock(START_TIME);
    const open = (index: SearchIndex) => openSemanticSearch({ index, service, texts, dependencies: { clock, graph: { clock: STOPPED } } });
    const first = await usingIndex(openSearchIndex({ directory }), async (index) => {
      putSentences(index, texts);
      const search = open(index);
      await stepsToTheEnd(search, WHOLE);
      const pages = [await search.semantic('which planet has two moons', EVERYWHERE, TEN, NEVER_ABORTED), await search.hybrid('harbour station', EVERYWHERE, TEN, NEVER_ABORTED)];
      const adopted = search.status().adopted;
      search.close();
      return { pages, adopted };
    });
    const [requests, asked] = [service.documentRequests.length, texts.asked.length];
    clock.advance(60_000);
    await usingIndex(openSearchIndex({ directory }), async (index) => {
      const search = open(index);
      // The graph is in memory only: before a step it holds nothing, and a page says so.
      await search.step(vectorsOnly(1), NEVER_ABORTED);
      const early = await search.semantic('which planet has two moons', EVERYWHERE, TEN, NEVER_ABORTED);
      assert.deepEqual([early.pending, early.partial, early.ranked], [SENTENCES.size - 1, true, 1]);
      await stepsToTheEnd(search, WHOLE);
      assert.deepEqual([await search.semantic('which planet has two moons', EVERYWHERE, TEN, NEVER_ABORTED), await search.hybrid('harbour station', EVERYWHERE, TEN, NEVER_ABORTED)], first.pages);
      // The manifest is the one adopted before, at the time it was adopted then.
      assert.deepEqual(search.status().adopted, first.adopted);
      assert.equal(first.adopted?.adoptedAt, START_TIME);
      search.close();
    });
    assert.deepEqual([service.documentRequests.length, texts.asked.length], [requests, asked]);
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

async function usingIndex<T>(index: SearchIndex, body: (index: SearchIndex) => Promise<T>): Promise<T> {
  try { return await body(index); } finally { index.close(); }
}
