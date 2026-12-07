// A document can name a group: the text searches, the vectors, the graph and the search by meaning narrowed to
// groups, the change of a group and the removal of a group.
import assert from 'node:assert/strict';
import { mkdtempSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import {
  MAX_NAME_UNITS, MAX_PAGE_LIMIT, MAX_VECTOR_BATCH, REMOVE_GROUP_CHUNKS, SearchRefusal, WriteInsideRead, openSearchIndex,
  openSemanticSearch, openVectors, openVectorGraph,
  type Candidates, type ChunkVector, type Page, type Scope, type SearchDocument, type SearchIndex, type WordHit, type WordPage,
} from '../src/index.ts';
import { DATABASE_FILE_NAME } from '../src/search-index.ts';
import { EVERYWHERE, Random, places, withIndex } from './support.ts';
import { STOPPED_CLOCK } from './graph-support.ts';
import {
  NEVER_ABORTED, SENTENCES, STOPPED, WHOLE, ManualClock, START_TIME, Texts, digestOf, numberedText, putNumbered, putSentences, refusalOf, setting, stepsToTheEnd,
} from './semantic-support.ts';
import { chunkRefs, nearestByLoop, putAll, randomVector, storedForms, textOfChunks } from './vector-support.ts';

const FIRST_PAGE: Page = { limit: MAX_PAGE_LIMIT, offset: 0 };
const groupsOf = (...groups: string[]): Scope => ({ kind: 'groups', groups: new Set(groups) });
type Search = (index: SearchIndex, query: string, scope: Scope, page: Page) => WordPage;
const WORD_SEARCHES: readonly (readonly [string, Search])[] = [
  ['words', (index, query, scope, page) => index.words(query, scope, page)],
  ['anyWords', (index, query, scope, page) => index.anyWords(query, scope, page)],
];

/** Every hit of a search, read in pages of `limit`, and the total that every page states. */
function everyHit(search: Search, index: SearchIndex, query: string, scope: Scope, limit: number): { readonly hits: WordHit[]; readonly total: number } {
  const first = search(index, query, scope, { limit, offset: 0 });
  const hits = [...first.hits];
  while (hits.length < first.total) {
    const next = search(index, query, scope, { limit, offset: hits.length });
    assert.equal(next.total, first.total, 'every page states the same total');
    assert.equal(next.hits.length, Math.min(limit, first.total - hits.length), 'a page is full unless it is the last');
    hits.push(...next.hits);
  }
  assert.equal(first.hits.length, Math.min(limit, first.total), 'a page is full unless it is the last');
  return { hits, total: first.total };
}

const VOCABULARY = ['server', 'http', 'HTTPServer', 'archive', 'index', 'archiveIndex', 'sha256', 'k8s', 'deploy', 'gateway', 'ΟΔΟΣ', '東京', 'сервер', 'v2', 'the', 'of', 'restart', 'timeout'];
const SEPARATORS = [' ', ' ', ' ', '\n', '.', '/', '_', ', ', '\t', '('];
const QUERIES = ['server', 'http server', 'HTTPServer', 'archive index', 'the of', 'k8s v2 deploy', 'сервер', '東京', 'gateway restart timeout', 'absentword', 'server absentword', 'needle'];
const LITERALS = ['server', 'HTTPServer', 'archive', 'sha256', 'k8s_', 'the of', 'сервер', '東京', 'needle needle', 'needle', 'absent literal', 'se', ''];
const GROUPS = ['alpha', 'beta', 'gamma "quoted" 🔑', 'δ', ''];
/** How many documents hold the needle thrice, in a group of their own: more than the first hundred of any ranking. */
const NEAR_DOCUMENTS = 130;
const FAR_DOCUMENTS = 12;

/** A corpus of documents of one chunk and of several, in five groups and in none, and a needle: thrice in each
 *  document of the group `near`, once among many words in each of the group `far`. */
function generatedCorpus(random: Random): SearchDocument[] {
  const documents: SearchDocument[] = [];
  const words = (count: number): string => { let text = ''; for (let word = 0; word < count; word++) text += random.pick(VOCABULARY) + random.pick(SEPARATORS); return text; };
  for (let number = 0; number < 120; number++) {
    const key = `document-${String(random.below(1000)).padStart(3, '0')}-${number}`;
    const group = random.below(4) === 0 ? {} : { group: random.pick(GROUPS) };
    documents.push({ key, digest: `digest ${number}`, text: words(random.below(5) === 0 ? 900 : 1 + random.below(60)), ...group });
  }
  for (let number = 0; number < NEAR_DOCUMENTS; number++) documents.push({ key: `near-${number}`, digest: 'n', text: 'needle needle needle', group: 'near' });
  for (let number = 0; number < FAR_DOCUMENTS; number++) documents.push({ key: `far-${number}`, digest: 'f', text: `${words(150)} needle ${words(150)}`, group: 'far' });
  return documents;
}

const SCOPES: readonly (readonly [string, readonly string[]])[] = [
  ['one group', ['alpha']], ['another group', ['gamma "quoted" 🔑']], ['the group of the empty name', ['']], ['several groups', ['alpha', 'δ', 'far']],
  ['every group', [...GROUPS, 'near', 'far']], ['no group', []], ['an unknown name', ['never put']], ['known and unknown names', ['never put', 'beta', 'a\ud800', 'x'.repeat(MAX_NAME_UNITS + 1)]],
  ['the group beyond the first hundred', ['far']], ['the group of the first hundred', ['near']],
];

for (const place of places()) {
  test(`${place.name}: a search narrowed to groups is the search without a scope with the other documents left out, on every page`, () => withIndex(place, (index) => {
    const random = new Random(2026);
    const documents = generatedCorpus(random);
    index.transaction(() => { for (const document of documents) index.put(document); });
    const groupOf = new Map(documents.map((document) => [document.key, document.group]));
    const inScope = (key: string, groups: readonly string[]): boolean => { const group = groupOf.get(key); return group !== undefined && groups.includes(group); };
    assert.ok(documents.some((document) => document.group === undefined) && GROUPS.every((group) => documents.some((document) => document.group === group)));

    // The group `far` matches the needle and has no hit among the first hundred of the ranking without a scope.
    const firstHundred = index.words('needle', EVERYWHERE, FIRST_PAGE);
    assert.equal(firstHundred.total, NEAR_DOCUMENTS + FAR_DOCUMENTS);
    assert.ok(firstHundred.hits.length === MAX_PAGE_LIMIT && firstHundred.hits.every((hit) => groupOf.get(hit.key) === 'near'));
    assert.equal(index.words('needle', groupsOf('far'), FIRST_PAGE).hits.length, FAR_DOCUMENTS);

    let narrowedHits = 0;
    for (const [searchName, search] of WORD_SEARCHES) {
      for (const query of QUERIES) {
        const everywhere = everyHit(search, index, query, EVERYWHERE, MAX_PAGE_LIMIT).hits;
        for (const [scopeName, groups] of SCOPES) {
          const expected = everywhere.filter((hit) => inScope(hit.key, groups));
          const name = `${searchName} of ${JSON.stringify(query)} in ${scopeName}`;
          const narrowed = everyHit(search, index, query, groupsOf(...groups), MAX_PAGE_LIMIT);
          assert.deepEqual(narrowed.hits, expected, `${name}: the same hits, in the same order, with the same scores`);
          assert.equal(narrowed.total, expected.length, `${name}: the total counts what is left`);
          assert.deepEqual(everyHit(search, index, query, groupsOf(...groups), 1 + random.below(9)).hits, expected, `${name}: in small pages`);
          narrowedHits += expected.length;
        }
      }
    }
    assert.ok(narrowedHits > 2000, 'the narrowed searches had hits to compare');

    let narrowedCandidates = 0;
    for (const literal of LITERALS) {
      const everywhere = index.literalCandidates(literal, EVERYWHERE);
      for (const [scopeName, groups] of SCOPES) {
        // A literal that the index cannot narrow excludes no document of the groups: only groups without a document do.
        const anyInScope = documents.some((document) => inScope(document.key, groups));
        const expected: Candidates = everywhere.kind === 'unnarrowed' ? (anyInScope ? everywhere : { kind: 'narrowed', keys: new Set() })
          : { kind: 'narrowed', keys: new Set([...everywhere.keys].filter((key) => inScope(key, groups))) };
        assert.deepEqual(index.literalCandidates(literal, groupsOf(...groups)), expected, `literalCandidates of ${JSON.stringify(literal)} in ${scopeName}`);
        narrowedCandidates += expected.kind === 'narrowed' ? expected.keys.size : 0;
      }
    }
    assert.ok(narrowedCandidates > 300, 'the narrowed literal searches had candidates to compare');
  }));

  test(`${place.name}: an empty set of groups and unknown names give the empty answer, and a page beyond it is refused as ever`, () => withIndex(place, (index) => {
    index.put({ key: 'one', digest: 'd', text: 'alpha Needle', group: 'held' });
    index.put({ key: 'two', digest: 'd', text: 'alpha Needle' });
    for (const scope of [groupsOf(), groupsOf('unknown'), groupsOf('a\ud800')]) {
      assert.deepEqual(index.words('alpha', scope, FIRST_PAGE), { hits: [], total: 0 });
      assert.deepEqual(index.anyWords('alpha omega', scope, FIRST_PAGE), { hits: [], total: 0 });
      assert.deepEqual(index.literalCandidates('Needle', scope), { kind: 'narrowed', keys: new Set() });
      for (const literal of ['Ne', '', 'N\ud800eedle']) assert.deepEqual(index.literalCandidates(literal, scope), { kind: 'narrowed', keys: new Set() }, 'also for a literal that the index cannot narrow');
      assert.throws(() => index.words('alpha', scope, { limit: 10, offset: 1 }), (error) => error instanceof SearchRefusal && error.reason.kind === 'offset-beyond-total');
    }
    assert.deepEqual(index.words('alpha', groupsOf('held'), FIRST_PAGE).hits.map((hit) => hit.key), ['one']);
    for (const scope of [groupsOf('held'), groupsOf('unknown', 'held'), EVERYWHERE, { kind: 'keys', keys: new Set<string>() } as const]) {
      assert.deepEqual(index.literalCandidates('Ne', scope), { kind: 'unnarrowed' }, 'where a document is in scope, and under a scope of keys as ever, such a literal is unnarrowed');
    }
    assert.deepEqual(index.words('alpha', EVERYWHERE, FIRST_PAGE).hits.map((hit) => hit.key), ['one', 'two']);
  }));

  test(`${place.name}: a group is a name within the bound of a key, and another one is refused`, () => withIndex(place, (index) => {
    const refused = (group: string): unknown => {
      try { index.put({ key: 'k', digest: 'd', text: 'alpha', group }); } catch (error) { assert.ok(error instanceof SearchRefusal); return error.reason; }
      return assert.fail('stored');
    };
    assert.deepEqual(refused('g\ud800'), { kind: 'name-not-storable', field: 'group', cause: 'unpaired-surrogate' });
    assert.deepEqual(refused('g\u0000'), { kind: 'name-not-storable', field: 'group', cause: 'null-character' });
    assert.deepEqual(refused('g'.repeat(MAX_NAME_UNITS + 1)), { kind: 'name-not-storable', field: 'group', cause: 'too-long' });
    assert.deepEqual(index.counts(), { documents: 0, chunks: 0 });
    index.put({ key: 'k', digest: 'd', text: 'alpha', group: 'g'.repeat(MAX_NAME_UNITS) });
    assert.equal(index.words('alpha', groupsOf('g'.repeat(MAX_NAME_UNITS)), FIRST_PAGE).total, 1);
    assert.deepEqual([index.removeGroup('g\ud800'), index.removeGroup('never put')], [{ removed: 0, more: false }, { removed: 0, more: false }]);
    assert.equal(index.counts().documents, 1);
  }));

  test(`${place.name}: a put with the digest held and another group changes the group and nothing else`, () => withIndex(place, (index) => {
    const text = textOfChunks(3, 'moved');
    index.put({ key: 'moved', digest: 'm', text, group: 'first' });
    index.put({ key: 'stays', digest: 's', text: 'moved elsewhere', group: 'first' });
    const vectors = openVectors(index, { id: 'space', dimensions: 4 });
    const random = new Random(7);
    vectors.put([...chunkRefs('moved', 'm', text), ...chunkRefs('stays', 's', 'moved elsewhere')].map((chunk) => ({ chunk, vector: randomVector(random, 4) })));
    const stored = vectors.read(0, MAX_VECTOR_BATCH);
    const everywhere = index.words('moved', EVERYWHERE, FIRST_PAGE);
    const inGroups = (...groups: string[]): string[] => index.words('moved', groupsOf(...groups), FIRST_PAGE).hits.map((hit) => `${hit.key} ${hit.start}`);
    const ofMoved = everywhere.hits.filter((hit) => hit.key === 'moved').map((hit) => `${hit.key} ${hit.start}`);
    const unchanged = (): void => {
      assert.deepEqual(index.words('moved', EVERYWHERE, FIRST_PAGE), everywhere, 'the chunks, their ranking and their scores are as they were');
      assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH), stored, 'no vector is lost or stored anew');
      assert.deepEqual(index.counts(), { documents: 2, chunks: 4 });
      assert.equal(index.digestOf('moved'), 'm');
    };
    assert.deepEqual([inGroups('first').length, inGroups('second')], [4, []]);

    // The text is not read when the digest is the one held: any text will do.
    index.put({ key: 'moved', digest: 'm', text: 'not this text', group: 'second' });
    unchanged();
    assert.deepEqual([inGroups('first'), inGroups('second')], [['stays 0'], ofMoved]);
    index.put({ key: 'moved', digest: 'm', text });
    unchanged();
    assert.deepEqual([inGroups('first'), inGroups('second'), inGroups('first', 'second')], [['stays 0'], [], ['stays 0']], 'a put without a group takes the document out of its group');
    index.put({ key: 'moved', digest: 'm', text, group: 'first' });
    unchanged();
    assert.deepEqual(inGroups('first').length, 4);
    // Another digest replaces the document, in the group the put names.
    index.put({ key: 'moved', digest: 'm2', text: 'moved once', group: 'second' });
    assert.deepEqual([inGroups('first'), inGroups('second')], [['stays 0'], ['moved 0']]);
    assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH).map((vector) => vector.chunk.key), ['stays']);
  }));

  test(`${place.name}: removeGroup removes exactly the group's documents, chunks and vectors, a bounded number a call, and says what is left`, () => withIndex(place, (index) => {
    const random = new Random(11);
    // The group to remove: documents of one chunk, of none and of several, more chunks than two calls remove.
    const large: SearchDocument[] = Array.from({ length: 2 * REMOVE_GROUP_CHUNKS + 40 }, (_, number) => (
      { key: `large-${String(number).padStart(4, '0')}`, digest: 'l', text: number % 50 === 7 ? '' : number % 60 === 3 ? textOfChunks(3, 'bulky') : `shared large ${number}`, group: 'large' }));
    const others: SearchDocument[] = [
      { key: 'other-a', digest: 'o', text: 'shared other', group: 'other' }, { key: 'other-b', digest: 'o', text: textOfChunks(2, 'shared'), group: 'other' },
      { key: 'none-a', digest: 'o', text: 'shared none' }, { key: 'large-like', digest: 'o', text: 'shared large 1', group: 'larger' },
    ];
    index.transaction(() => { for (const document of [...others.slice(0, 2), ...large, ...others.slice(2)]) index.put(document); });
    const chunksOf = (document: SearchDocument): number => chunkRefs(document.key, document.digest, document.text).length;
    const vectors = openVectors(index, { id: 'space', dimensions: 4 });
    const withVectors = [...others, ...large.filter((_, number) => number % 9 === 0)];
    for (const document of withVectors) vectors.put(chunkRefs(document.key, document.digest, document.text).map((chunk) => ({ chunk, vector: randomVector(random, 4) })));
    const keptVectors = vectors.read(0, MAX_VECTOR_BATCH).filter((vector) => !vector.chunk.key.startsWith('large-0') && !vector.chunk.key.startsWith('large-1'));
    assert.equal(keptVectors.length, others.reduce((sum, document) => sum + chunksOf(document), 0));
    const candidatesOfOthers = new Set(others.map((document) => document.key));
    const places = (page: WordPage): string[] => page.hits.map((hit) => `${hit.key} ${hit.start} ${hit.length}`).sort();
    const sharedOfOthers = places(index.words('shared', { kind: 'keys', keys: candidatesOfOthers }, FIRST_PAGE));
    assert.equal(sharedOfOthers.length, 5);

    let left = [...large];
    for (let call = 1; left.length > 0; call++) {
      assert.ok(call <= 8, 'the removal comes to an end');
      const told = index.removeGroup('large');
      // Whole documents in the order they were put, until those removed had the bound's chunks together.
      let removed = 0, chunks = 0;
      while (removed < left.length && chunks < REMOVE_GROUP_CHUNKS) { chunks += Math.max(1, chunksOf(left[removed] as SearchDocument)); removed += 1; }
      assert.deepEqual(told, { removed, more: left.length > removed }, `call ${call}`);
      left = left.slice(removed);
      assert.equal(index.counts().documents, others.length + left.length);
      assert.equal(index.counts().chunks, [...others, ...left].reduce((sum, document) => sum + chunksOf(document), 0));
      assert.deepEqual(index.words('large', groupsOf('large'), { limit: 1, offset: 0 }).total, left.filter((document) => document.text.startsWith('shared large')).length);
      assert.equal(vectors.counts(EVERYWHERE).withVector, [...others, ...left.filter((document) => withVectors.includes(document))].reduce((sum, document) => sum + chunksOf(document), 0));
      for (const document of left.slice(0, 3)) assert.equal(index.digestOf(document.key), 'l', 'what is left is the documents put later');
    }
    assert.deepEqual(index.removeGroup('large'), { removed: 0, more: false });
    assert.deepEqual(index.counts(), { documents: others.length, chunks: others.reduce((sum, document) => sum + chunksOf(document), 0) });
    assert.deepEqual(places(index.words('shared', EVERYWHERE, FIRST_PAGE)), sharedOfOthers, 'the chunks of the other documents are found, and no other');
    assert.deepEqual(index.literalCandidates('shared', EVERYWHERE), { kind: 'narrowed', keys: candidatesOfOthers });
    assert.deepEqual([index.words('shared', groupsOf('other'), FIRST_PAGE).total, index.words('shared', groupsOf('larger'), FIRST_PAGE).total], [3, 1]);
    assert.deepEqual(vectors.read(0, MAX_VECTOR_BATCH), keptVectors, 'the vectors of the other documents are the ones stored before');
    // The vectors of the group were deleted, not hidden: its document put again with the text they were made from has none.
    const again = large[0] as SearchDocument;
    index.put(again);
    assert.deepEqual(vectors.missing(MAX_VECTOR_BATCH), chunkRefs(again.key, again.digest, again.text));
    assert.deepEqual(index.removeGroup('large'), { removed: 1, more: false });
  }));

  test(`${place.name}: removeGroup is a call that writes: inside a transaction it is undone with it, inside a read it is refused`, () => withIndex(place, (index) => {
    for (const key of ['a', 'b', 'c']) index.put({ key, digest: 'd', text: `shared ${key}`, group: 'g' });
    assert.throws(() => index.transaction(() => {
      assert.deepEqual(index.removeGroup('g'), { removed: 3, more: false });
      assert.equal(index.counts().documents, 0);
      throw new RangeError('given up');
    }), RangeError);
    assert.equal(index.words('shared', groupsOf('g'), FIRST_PAGE).total, 3);
    assert.throws(() => index.read(() => index.removeGroup('g')), WriteInsideRead);
    assert.equal(index.counts().documents, 3);
  }));

  test(`${place.name}: the vectors and the graph narrowed to groups are those of the groups' documents, counted and ranked exactly`, () => withIndex(place, (index) => {
    const random = new Random(2027);
    const dimensions = 8;
    const documents = generatedCorpus(random);
    index.transaction(() => { for (const document of documents) index.put(document); });
    const groupOf = new Map(documents.map((document) => [document.key, document.group]));
    const inScope = (key: string, groups: readonly string[]): boolean => { const group = groupOf.get(key); return group !== undefined && groups.includes(group); };
    const vectors = openVectors(index, { id: 'space', dimensions });
    // The documents of `near` lie about the query, those of `far` away from it; every seventh other chunk has no vector.
    const query = randomVector(random, dimensions);
    const chunks = documents.flatMap((document) => chunkRefs(document.key, document.digest, document.text));
    const given: ChunkVector[] = chunks.filter((chunk, at) => groupOf.get(chunk.key) === 'near' || groupOf.get(chunk.key) === 'far' || at % 7 !== 0).map((chunk) => {
      const noise = randomVector(random, dimensions);
      const near = groupOf.get(chunk.key) === 'near';
      return { chunk, vector: near ? query.map((value, component) => value + 0.05 * (noise[component] as number)) : groupOf.get(chunk.key) === 'far' ? query.map((value) => -value) : noise };
    });
    putAll(vectors, given);
    const stored = storedForms(given);
    const graph = openVectorGraph(index, vectors, { clock: STOPPED_CLOCK });
    try {
      // A graph that holds nothing ranks nothing under `nearestHeld`, and counts the vectors of the groups.
      const alpha = given.filter(({ chunk }) => inScope(chunk.key, ['alpha'])).length;
      assert.deepEqual(graph.nearestHeld(query, 10, groupsOf('alpha')), { hits: [], lacking: alpha, method: 'graph' });
      assert.equal(graph.advance({ vectors: Number.MAX_SAFE_INTEGER, milliseconds: Number.MAX_VALUE }), 0);
      const firstHundred = vectors.exact(query, MAX_PAGE_LIMIT, EVERYWHERE);
      assert.ok(firstHundred.length === MAX_PAGE_LIMIT && firstHundred.every((hit) => groupOf.get(hit.chunk.key) === 'near'), 'the first hundred of everything are of one group');
      let ranked = 0;
      for (const [scopeName, groups] of SCOPES) {
        const scope = groupsOf(...groups);
        assert.deepEqual(vectors.counts(scope), { chunks: chunks.filter((chunk) => inScope(chunk.key, groups)).length, withVector: given.filter(({ chunk }) => inScope(chunk.key, groups)).length }, `counts in ${scopeName}`);
        for (const asked of [query, randomVector(random, dimensions), randomVector(random, dimensions)]) {
          for (const k of [1, 10, MAX_PAGE_LIMIT]) {
            const expected = nearestByLoop(asked, stored.filter(({ chunk }) => inScope(chunk.key, groups)), k);
            assert.deepEqual(vectors.exact(asked, k, scope), expected, `exact in ${scopeName}`);
            assert.deepEqual(graph.nearest(asked, k, scope), { hits: expected, lacking: 0, method: 'exact' }, `nearest in ${scopeName}`);
            assert.deepEqual(graph.nearestHeld(asked, k, scope), { hits: expected, lacking: 0, method: 'exact' }, `nearestHeld in ${scopeName}`);
            ranked += expected.length;
          }
        }
      }
      assert.ok(ranked > 1000, `the narrowed rankings had hits to compare (${ranked})`);
      const far = graph.nearest(query, MAX_PAGE_LIMIT, groupsOf('far')).hits;
      assert.ok(far.length >= FAR_DOCUMENTS && far.length === given.filter(({ chunk }) => groupOf.get(chunk.key) === 'far').length, 'the group beyond the first hundred is ranked');
    } finally { graph.close(); }
  }));

  test(`${place.name}: semantic and hybrid narrowed to groups answer as the same search narrowed to the keys of the groups' documents`, async () => {
    const index = place.open();
    try {
      const { search, texts } = setting(index);
      putSentences(index, texts);
      const groupOfKey = new Map<string, string>([['mars', 'sky'], ['saturn', 'sky'], ['venus', 'sky'], ['bread', 'food'], ['cake', 'food'], ['soup', ''], ['tram', 'ways'], ['ferry', 'ways'], ['train', 'ways']]);
      const inGroups = (): void => index.transaction(() => {
        for (const [key, group] of groupOfKey) { const text = SENTENCES.get(key) ?? numberedText('near', key); index.put({ key, digest: digestOf(text), text, group }); }
      });
      inGroups();
      // A document that no step can embed is pending in its group and in no other.
      texts.answerWith('unread', null);
      index.put({ key: 'unread', digest: 'u', text: 'a planet that is not embedded', group: 'sky' });
      await stepsToTheEnd(search, WHOLE);
      const keysOf = (groups: readonly string[]): Scope => ({ kind: 'keys', keys: new Set([...groupOfKey, ['unread', 'sky'] as const].filter(([, group]) => groups.includes(group)).map(([key]) => key)) });
      const scopes: readonly (readonly [string, readonly string[]])[] = [
        ['one group', ['sky']], ['the group of the empty name', ['']], ['several groups', ['sky', 'ways']], ['every group', ['sky', 'food', '', 'ways', 'near']], ['no group', []],
        ['an unknown name', ['never put']], ['known and unknown names', ['never put', 'food', 'a\ud800', 'x'.repeat(MAX_NAME_UNITS + 1)]],
      ];
      const window: Page = { limit: MAX_PAGE_LIMIT, offset: 0 };
      const queries = ['which planet has two moons', 'harbour station', 'bread', 'document of the near series tells of item', 'machine code of the compiler'];
      /** Every search under every scope, held to the same search under the keys; returns the hits compared. */
      const compared = async (whole: boolean): Promise<number> => {
        let hits = 0;
        for (const query of queries) {
          const everywhere = await search.semantic(query, EVERYWHERE, window, NEVER_ABORTED);
          for (const [scopeName, groups] of scopes) {
            for (const mode of ['semantic', 'hybrid'] as const) {
              const narrowed = await search[mode](query, groupsOf(...groups), window, NEVER_ABORTED);
              assert.deepEqual(narrowed, await search[mode](query, keysOf(groups), window, NEVER_ABORTED), `${mode} of ${JSON.stringify(query)} in ${scopeName}`);
              assert.ok(narrowed.hits.every((hit) => groups.includes(groupOfKey.get(hit.key) ?? 'none')), 'every hit is of the groups');
              assert.equal(narrowed.pending, groups.includes('sky') ? 1 : 0, `what is pending in ${scopeName}`);
              hits += narrowed.hits.length;
              // Where the ranking of everything holds every chunk, the narrowed one is what is left of it.
              if (whole && mode === 'semantic') {
                assert.deepEqual(narrowed.hits, everywhere.hits.filter((hit) => groups.includes(groupOfKey.get(hit.key) ?? 'none')), `${scopeName}: the same hits, in the same order, with the same scores`);
              }
            }
          }
        }
        return hits;
      };
      assert.ok(SENTENCES.size < MAX_PAGE_LIMIT);
      assert.ok(await compared(true) > 200, 'the narrowed searches had hits to compare');

      // A group of more documents than a page of everything holds, all nearer to a query than any other document.
      for (const key of putNumbered(index, texts, 'near', NEAR_DOCUMENTS)) groupOfKey.set(key, 'near');
      inGroups();
      await stepsToTheEnd(search, WHOLE);
      assert.ok(await compared(false) > 800);
      const nearQuery = 'document of the near series tells of item';
      const firstHundred = await search.semantic(nearQuery, EVERYWHERE, window, NEVER_ABORTED);
      assert.ok(firstHundred.hits.length === MAX_PAGE_LIMIT && firstHundred.hits.every((hit) => groupOfKey.get(hit.key) === 'near'));
      assert.deepEqual((await search.semantic(nearQuery, groupsOf('ways', 'food'), window, NEVER_ABORTED)).hits.map((hit) => hit.key).sort(), ['bread', 'cake', 'ferry', 'train', 'tram']);
      // Without a service the search is refused as ever, also under a scope of groups.
      const without = openSemanticSearch({ index, service: null, texts: new Texts(), dependencies: { clock: new ManualClock(START_TIME), graph: { clock: STOPPED } } });
      assert.deepEqual(await refusalOf(without.hybrid('harbour station', groupsOf('any'), window, NEVER_ABORTED)), { kind: 'not-configured' });
    } finally { index.close(); place.dispose(); }
  });
}

/** Runs `body` with the directory of an index that does not exist yet, removed afterwards. */
function withDirectory(body: (directory: string) => void): void {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-groups-')));
  try { body(join(base, 'index')); } finally { rmSync(base, { recursive: true, force: true }); }
}

test('a put that changes nothing writes nothing, and one that changes only the group writes no chunk and no document anew', () => withDirectory((directory) => {
  const index = openSearchIndex({ directory });
  const witness = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
  /** A number that SQLite changes for a connection whenever another connection has committed a change. */
  const version = (): unknown => witness.prepare('PRAGMA data_version').get()?.['data_version'];
  const rows = (): unknown => [witness.prepare('SELECT id, key, digest FROM document ORDER BY id').all(), witness.prepare('SELECT id, document, start, length FROM chunk ORDER BY id').all()];
  try {
    const text = textOfChunks(2, 'held');
    index.put({ key: 'grouped', digest: 'd', text, group: 'g' });
    index.put({ key: 'plain', digest: 'd', text });
    const [written, held] = [version(), rows()];
    index.put({ key: 'grouped', digest: 'd', text, group: 'g' });
    index.put({ key: 'plain', digest: 'd', text });
    index.put({ key: 'grouped', digest: 'd', text: 'another text under the digest held', group: 'g' });
    index.transaction(() => { index.put({ key: 'grouped', digest: 'd', text, group: 'g' }); index.put({ key: 'plain', digest: 'd', text }); });
    assert.equal(version(), written, 'nothing was committed');
    index.put({ key: 'grouped', digest: 'd', text, group: 'h' });
    assert.notEqual(version(), written, 'the change of the group was');
    assert.deepEqual(rows(), held, 'the document and its chunks are the rows they were');
    const moved = version();
    index.put({ key: 'grouped', digest: 'd', text, group: 'h' });
    assert.equal(version(), moved);
    index.put({ key: 'plain', digest: 'd', text, group: 'h' });
    index.put({ key: 'grouped', digest: 'd', text });
    assert.deepEqual(rows(), held);
    assert.deepEqual(index.words('held', groupsOf('h'), FIRST_PAGE).hits.map((hit) => hit.key), ['plain', 'plain']);
  } finally { witness.close(); index.close(); }
}));

test('a removal that fails part of the way leaves the whole group, and another connection reads the state before a call or after it', () => withDirectory((directory) => {
  const writer = openSearchIndex({ directory });
  const reader = openSearchIndex({ directory });
  try {
    const keys = Array.from({ length: 20 }, (_, number) => `doc-${String(number).padStart(2, '0')}`);
    writer.transaction(() => { for (const key of keys) writer.put({ key, digest: 'd', text: `shared ${key}`, group: 'g' }); });
    writer.put({ key: 'outside', digest: 'd', text: 'shared outside' });
    const observed = (index: SearchIndex): unknown => [index.counts(), index.words('shared', EVERYWHERE, FIRST_PAGE).total, index.words('shared', groupsOf('g'), FIRST_PAGE).total, index.digestOf('doc-00'), index.digestOf('doc-19')];
    const before = observed(reader);
    assert.deepEqual(before, [{ documents: 21, chunks: 21 }, 21, 20, 'd', 'd']);

    // The deletion of the group's last document fails: SQLite takes back that statement only, the call the rest.
    const database = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
    try { database.exec("CREATE TRIGGER refuse_the_last BEFORE DELETE ON document WHEN old.key = 'doc-19' BEGIN SELECT RAISE(ABORT, 'the test refuses this deletion'); END"); } finally { database.close(); }
    assert.throws(() => writer.removeGroup('g'), /the test refuses this deletion/);
    assert.deepEqual([observed(writer), observed(reader)], [before, before], 'nothing of the group is removed');
    const dropping = new DatabaseSync(join(directory, DATABASE_FILE_NAME));
    try { dropping.exec('DROP TRIGGER refuse_the_last'); } finally { dropping.close(); }

    // A reader that began before the call reads the state before it to its end, and the state after it from then on.
    const after = [{ documents: 1, chunks: 1 }, 1, 0, null, null];
    reader.read(() => {
      assert.deepEqual(observed(reader), before);
      assert.deepEqual(writer.removeGroup('g'), { removed: 20, more: false });
      assert.deepEqual(observed(writer), after);
      assert.deepEqual(observed(reader), before, 'the read transaction goes on reading its state');
    });
    assert.deepEqual(observed(reader), after);
    // Inside a transaction of the writer the removal is not read by the other connection before the commit.
    writer.transaction(() => { for (const key of keys) writer.put({ key, digest: 'd', text: `shared ${key}`, group: 'g' }); });
    writer.transaction(() => {
      assert.deepEqual(writer.removeGroup('g'), { removed: 20, more: false });
      assert.deepEqual(observed(reader), before);
    });
    assert.deepEqual(observed(reader), after);
  } finally { writer.close(); reader.close(); }
}));
