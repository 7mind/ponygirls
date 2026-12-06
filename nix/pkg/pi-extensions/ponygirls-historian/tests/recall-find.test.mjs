// find over a journal: an answer names exactly the claims and titles of the latest revisions that hold what was
// asked, whatever part of the journal the index holds, and whoever else writes the journal or the index meanwhile.
import assert from 'node:assert/strict';
import test from 'node:test';
import { existsSync } from 'node:fs';
import { MAX_CHUNK_BYTES, openSearchIndex } from '@ponygirls/pi-search';
import { MAX_EPISODES_INDEXED_A_CALL } from '../src/journal-search.ts';
import { JournalStore } from '../src/store.ts';
import { Random, brokenPorts, containing, episodesACall, everyHit, holdingEveryWord, journalIn, nameOf, named, scratch, steppingClock, toolOn, watchedPorts } from './recall-fixtures.mjs';

const PROJECT = '/fixture/project';
const WORDS = ['cache', 'Cache', 'gateway', 'HTTPServer', 'httpServer', 'http', 'server', 'parseJSON5Value', 'JSON5', 'json', 'value', 'restart', 'Restart', 'needle',
  'Drawer', '123', 'port8443', '8443', 'ΟΔΟΣ', 'οδος', 'Straße', 'İstanbul', 'istanbul', '中文検索', '検索', 'naïve', 'x', 'retry-after', 'max_tokens', 'tokens', 'a.b.c', '😀'];
const SEPARATORS = [' ', ' ', ' ', ', ', '. ', '\n', ': ', ' (', ') ', '/', ' - ', '\t', '"', "'s "];
function generatedText(random, tokens) {
  let text = '';
  for (let at = 0; at < tokens; at++) text += `${random.pick(WORDS)}${random.pick(SEPARATORS)}`;
  return text;
}
/** A journal of `episodes` episodes of generated claims, some revised, one claim in sixteen longer than a chunk of the index. */
function generatedJournal(t, random, episodes) {
  const journal = journalIn(t, scratch(t, 'recall-find'), PROJECT);
  const claims = () => Array.from({ length: 1 + random.below(5) }, () => generatedText(random, random.below(16) === 0 ? 320 + random.below(100) : 2 + random.below(12)));
  const begun = [];
  for (let at = 0; at < episodes; at++) {
    begun.push(journal.begin(`session-${at % 3}`, generatedText(random, 1 + random.below(4)), claims()));
    if (random.below(3) === 0) {
      const target = random.below(begun.length);
      begun[target] = journal.revise(`session-${at % 3}`, begun[target], generatedText(random, 1 + random.below(4)), claims());
    }
  }
  return journal;
}
function generatedQueries(random, latest) {
  const texts = latest.flatMap(revision => [revision.title, ...revision.claims.map(claim => claim.text)]);
  // Every word query has a word character: a query without one is refused, not answered.
  const words = [...WORDS.filter(word => word !== '😀'), 'Server', 'HTTP', 'parse', 'JSON', '5', 'port', 'retry', 'after', 'max', 'STRASSE', 'absent', 'ΟΔΟΣ.', 'σ'];
  const wordQueries = Array.from({ length: 40 }, () => Array.from({ length: 1 + random.below(3) }, () => random.pick(words)).join(random.pick([' ', ', ', '/'])));
  const literals = Array.from({ length: 40 }, () => {
    const text = random.pick(texts);
    const start = random.below(text.length);
    return text.slice(start, start + 1 + random.below(14));
  });
  return { words: wordQueries, literals: [...literals, 'absent literal', 'Cache', 'cache', 'x', '\n', 'S', '😀', '\ud83d'] };
}
/** That the finds of `tool` name what the references name, for every query, in pages of `limit`; returns how many hits there were. */
async function equalsTheReferences(tool, latest, queries, limit) {
  let hits = 0;
  for (const query of queries.words) {
    const found = await everyHit(tool, { mode: 'words', query }, limit);
    assert.deepEqual(found.map(nameOf).sort(), holdingEveryWord(latest, query), `words ${JSON.stringify(query)}`);
    hits += found.length;
  }
  for (const query of queries.literals) {
    const found = await everyHit(tool, { mode: 'literal', query }, limit);
    assert.deepEqual(found.map(nameOf).sort(), containing(latest, query), `literal ${JSON.stringify(query)}`);
    hits += found.length;
  }
  return hits;
}
const unindexed = async tool => (await tool.details({ action: 'find', query: 'cache' })).unindexed;
const documentsIn = directory => { const index = openSearchIndex({ directory }); try { return index.counts().documents; } finally { index.close(); } };

test('find leaves nothing out and adds nothing: with the index empty, half filled, full and failed, its answers are those of the word rule and of indexOf over every latest claim', async t => {
  const random = new Random(20261205);
  const journal = generatedJournal(t, random, 40);
  const latest = journal.store.latest();
  assert.equal(latest.length, 40);
  assert.ok(latest.some(revision => revision.revision > 1), 'some episodes were revised');
  assert.ok(latest.some(revision => revision.claims.some(claim => Buffer.byteLength(claim.text) > MAX_CHUNK_BYTES)), 'some claims are longer than a chunk');
  const queries = generatedQueries(random, latest);

  // Empty: the time of a call is spent before the first episode, so every call reads the whole journal.
  const empty = toolOn(t, journal, watchedPorts(steppingClock(1000)).ports);
  assert.equal(await unindexed(empty), 40);
  const hits = await equalsTheReferences(empty, latest, queries, 20);
  assert.ok(hits > 400, `the queries find something: ${hits} hits`);
  assert.equal(documentsIn(journal.searchDirectory), 0);

  // Half filled: the first call puts the newest 15 episodes and then its time is spent; after it the clock leaves a
  // call no time to put another.
  const step = 100 / 16;
  assert.equal(episodesACall(step), 15);
  const halfClock = steppingClock(step);
  const half = toolOn(t, journal, watchedPorts(halfClock).ports);
  assert.equal(await unindexed(half), 25);
  halfClock.step = 1000;
  assert.equal(await equalsTheReferences(half, latest, queries, 20), hits);
  assert.equal(await unindexed(half), 25);
  // In smaller pages, a few of the queries: a page begins where the one before ended.
  const few = { words: queries.words.slice(0, 6), literals: queries.literals.slice(0, 6) };
  for (const limit of [1, 7]) await equalsTheReferences(half, latest, few, limit);

  const full = toolOn(t, journal, watchedPorts(steppingClock(0)).ports);
  assert.equal(await unindexed(full), 0);
  assert.equal(await equalsTheReferences(full, latest, queries, 20), hits);
  for (const limit of [1, 7]) await equalsTheReferences(full, latest, few, limit);
  assert.equal(documentsIn(journal.searchDirectory), latest.reduce((sum, revision) => sum + 1 + revision.claims.length, 0), 'a document for every title and claim of a latest revision, and no other');

  const failed = toolOn(t, journal, brokenPorts().ports);
  assert.equal(await unindexed(failed), 40);
  assert.equal(await equalsTheReferences(failed, latest, queries, 20), hits);
});

test('one find puts a bounded number of episodes into the index, and further finds the rest', async t => {
  const journal = journalIn(t, scratch(t, 'recall-bound'), PROJECT);
  const episodes = MAX_EPISODES_INDEXED_A_CALL + 6;
  for (let at = 0; at < episodes; at++) journal.begin('session-a', `Episode ${at}`, [`claim of episode ${at} with a needle`]);
  const tool = toolOn(t, journal, watchedPorts(steppingClock(0)).ports);
  const first = await tool.details({ action: 'find', query: 'needle', limit: 20 });
  assert.deepEqual([first.total, first.unindexed], [episodes, 6]);
  assert.equal(documentsIn(journal.searchDirectory), 2 * MAX_EPISODES_INDEXED_A_CALL);
  const second = await tool.details({ action: 'find', query: 'needle', limit: 20 });
  assert.deepEqual([second.total, second.unindexed], [episodes, 0]);
  assert.equal(documentsIn(journal.searchDirectory), 2 * episodes);
});

test('the hits are in the order of the journal, whatever the index holds: the pages of a find join while the index is being filled', async t => {
  const journal = journalIn(t, scratch(t, 'recall-order'), PROJECT);
  const episodes = MAX_EPISODES_INDEXED_A_CALL + 1;
  const oldest = journal.begin('session-a', 'The oldest episode', ['needle needle needle']);
  for (let at = 2; at < episodes; at++) journal.begin('session-a', `Episode ${at}`, ['nothing that is asked for']);
  const newest = journal.begin('session-a', 'The newest episode', ['a needle among many unrelated words']);
  for (const mode of ['words', 'literal']) {
    // The first call puts all episodes but the oldest; the call for the second page puts that one too.
    const tool = toolOn(t, { store: journal.store, searchDirectory: `${journal.searchDirectory}-${mode}` }, watchedPorts(steppingClock(0)).ports);
    const first = await tool.details({ action: 'find', mode, query: 'needle', limit: 1 });
    assert.deepEqual([first.total, first.unindexed, first.nextOffset, first.hits.map(hit => hit.episodeId)], [2, 1, 1, [newest.episodeId]], mode);
    const second = await tool.details({ action: 'find', mode, query: 'needle', limit: 1, offset: first.nextOffset });
    assert.deepEqual([second.total, second.unindexed, second.nextOffset, second.hits.map(hit => hit.episodeId)], [2, 0, null, [oldest.episodeId]], mode);
  }
});

test('a claim longer than a chunk of the index is found by words that stand far apart in it', async t => {
  const journal = journalIn(t, scratch(t, 'recall-long'), PROJECT);
  const long = journal.begin('session-a', 'A long claim', [`needle ${'and much else '.repeat(200)} haystack`]);
  const tool = toolOn(t, journal, watchedPorts(steppingClock(0)).ports);
  const found = await tool.details({ action: 'find', query: 'haystack needle' });
  assert.deepEqual([found.total, found.unindexed, found.hits.map(nameOf)], [1, 0, [named(long.episodeId, 0)]]);
});

test('an index that holds a claim of a revision before under the title of the latest is not taken for up to date', async t => {
  for (const [state, step, unindexed] of [['repaired by the call', 0, 0], ['left as it is by a call without time', 1000, 1]]) {
    const journal = journalIn(t, scratch(t, 'recall-mixed'), PROJECT);
    const first = journal.begin('session-a', 'Gateway', ['droppedneedle']);
    journal.revise('session-a', first, 'Gateway', ['freshneedle']);
    // What a writer that stopped half-way leaves: the title of revision 2, the claim of revision 1.
    const seeded = openSearchIndex({ directory: journal.searchDirectory });
    seeded.put({ key: `title ${first.episodeId}`, digest: '1:2', text: 'Gateway' });
    seeded.put({ key: `claim 0 ${first.episodeId}`, digest: '1:1', text: 'droppedneedle' });
    seeded.close();
    const tool = toolOn(t, journal, watchedPorts(steppingClock(step)).ports);
    for (const mode of ['words', 'literal']) {
      const fresh = await tool.details({ action: 'find', mode, query: 'freshneedle' });
      assert.deepEqual([fresh.total, fresh.unindexed, fresh.hits.map(nameOf)], [1, unindexed, [named(first.episodeId, 0)]], `${state}, ${mode}`);
      assert.equal((await tool.details({ action: 'find', mode, query: 'droppedneedle' })).total, 0, `${state}, ${mode}`);
    }
    const index = openSearchIndex({ directory: journal.searchDirectory });
    try { assert.equal(index.digestOf(`claim 0 ${first.episodeId}`), unindexed === 0 ? '1:2' : '1:1', state); } finally { index.close(); }
  }
});

test('only latest revisions are searched; a revision committed through another connection is found by the next call', async t => {
  const journal = journalIn(t, scratch(t, 'recall-latest'), PROJECT);
  const first = journal.begin('session-a', 'Tuning the Dropped title', ['a kept claim', 'a claim with the word dropped', 'another kept claim']);
  const tool = toolOn(t, journal, watchedPorts(steppingClock(0)).ports);
  const names = async (mode, query) => (await everyHit(tool, { mode, query }, 5)).map(nameOf).sort();
  assert.deepEqual(await names('words', 'dropped'), [named(first.episodeId, 1), named(first.episodeId, null)].sort());
  assert.deepEqual(await names('literal', 'dropped'), [named(first.episodeId, 1)]);
  assert.equal(documentsIn(journal.searchDirectory), 4);

  // Another session of the project commits the second revision: fewer claims, and none of them holds the word.
  const other = new JournalStore(`${journal.directory}/journal.sqlite`, PROJECT);
  t.after(() => other.close());
  const second = journalRevision(other, first, 'Tuning, concluded', ['a kept claim', 'a claim that is new: arrived']);
  assert.equal(second.revision, 2);
  for (const mode of ['words', 'literal']) {
    assert.deepEqual(await names(mode, 'dropped'), [], `${mode}: the dropped claim and the old title are not found`);
    assert.deepEqual(await names(mode, 'another'), [], `${mode}: nor a claim at a position the new revision does not have`);
    assert.deepEqual(await names(mode, 'arrived'), [named(first.episodeId, 1)], `${mode}: the new claim is found`);
    assert.deepEqual(await names(mode, 'kept'), [named(first.episodeId, 0)]);
  }
  assert.equal(documentsIn(journal.searchDirectory), 3, 'the documents of the revision before are removed');
  assert.equal((await tool.details({ action: 'find', query: 'arrived' })).hits[0].revision, 2);
  const earlier = await tool.details({ action: 'read', episodeId: first.episodeId, revision: 1 });
  assert.match(earlier.text, /a claim with the word dropped/, 'the earlier revision is read, not searched');
});
/** Commits the next revision of an episode through `store`, a connection that is not the fixture's. */
function journalRevision(store, previous, title, texts) {
  const evidence = { ref: `ref-${title}`, digest: 'd'.repeat(64), nativeSessionId: 'session-b', entryId: 'entry', parentId: null, actor: 'root', at: '2026-12-05T11:00:00Z', text: 'EVIDENCE_BODY_MARKER', gaps: [] };
  store.capture('session-b', true, [], [evidence], []);
  return store.commit(store.batch('session-b', 48), [{ episodeId: previous.episodeId, expectedRevision: previous.revision, title, kind: 'experiment', status: 'succeeded',
    claims: texts.map(text => ({ section: 'outcome', basis: 'observed', text, evidence: [evidence.ref] })) }], { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v2', usage: null })[0];
}

test('two sessions of a project share the index: what one put the other finds held, and each answers from the journal as it read it', async t => {
  const journal = journalIn(t, scratch(t, 'recall-shared'), PROJECT);
  const first = journal.begin('session-a', 'Shared', ['a claim about the gateway', 'a claim about the cache']);
  const one = watchedPorts(steppingClock(0)), two = watchedPorts(steppingClock(0));
  const toolOne = toolOn(t, journal, one.ports), toolTwo = toolOn(t, journal, two.ports);
  assert.equal((await toolOne.details({ action: 'find', query: 'gateway' })).total, 1);
  assert.equal(one.calls.put, 3);
  const held = await toolTwo.details({ action: 'find', query: 'gateway' });
  assert.deepEqual([held.total, held.unindexed, two.calls.put], [1, 0, undefined], 'the second session writes nothing: the index says what it holds');

  // The second session replaces the episode's documents between the moment the first one has found the index up
  // to date and its question: the first one reads the episode from the journal as it knows it.
  const latestOfOne = journal.store.latest();
  let replaced = false;
  one.before = name => {
    if (name !== 'read' || replaced) return;
    replaced = true;
    journal.revise('session-b', first, 'Shared, revised', ['a claim about the proxy']);
    two.calls = {};
    toolTwo.search.find(journal.store.latest(), 'words', 'proxy', 0, 5);
    assert.equal(two.calls.put, 2, 'the other session put the new revision');
  };
  const stale = toolOne.search.find(latestOfOne, 'words', 'gateway', 0, 5);
  assert.equal(replaced, true);
  assert.deepEqual([stale.total, stale.unindexed, stale.found.map(({ text }) => [text.revision.revision, text.claim])], [1, 1, [[1, 0]]]);
  assert.deepEqual(toolOne.search.find(latestOfOne, 'literal', 'cache', 0, 5).found.map(({ text }) => [text.revision.revision, text.claim]), [[1, 1]]);
  // With the journal read again, both sessions answer from the second revision.
  for (const tool of [toolOne, toolTwo]) {
    assert.deepEqual((await tool.details({ action: 'find', query: 'gateway' })).total, 0);
    assert.deepEqual((await tool.details({ action: 'find', query: 'proxy' })).hits.map(nameOf), [named(first.episodeId, 0)]);
  }
});

test('a find that is reading the index keeps no other session from reading it or from writing to it', async t => {
  const journal = journalIn(t, scratch(t, 'recall-readers'), PROJECT);
  const first = journal.begin('session-a', 'Readers', ['a claim about the gateway']);
  journal.begin('session-a', 'Others', ['a claim about the cache']);
  const one = watchedPorts(steppingClock(0)), two = watchedPorts(steppingClock(0)), three = watchedPorts(steppingClock(0));
  const toolOne = toolOn(t, journal, one.ports), toolTwo = toolOn(t, journal, two.ports), toolThree = toolOn(t, journal, three.ports);
  assert.equal((await toolOne.details({ action: 'find', query: 'gateway' })).unindexed, 0);
  // While the first session's question is open on its connection, a second session asks and a third puts a new revision.
  let inside = false;
  one.before = name => {
    if (name !== 'wordKeys' || inside) return;
    inside = true;
    const read = toolTwo.search.find(journal.store.latest(), 'words', 'gateway', 0, 5);
    assert.deepEqual([read.total, read.unindexed], [1, 0], 'the second session read the index');
    journal.revise('session-b', first, 'Readers, revised', ['a claim about the proxy']);
    const written = toolThree.search.find(journal.store.latest(), 'literal', 'proxy', 0, 5);
    assert.deepEqual([written.total, written.unindexed, three.calls.put], [1, 0, 2], 'the third session wrote to the index');
  };
  const open = await toolOne.details({ action: 'find', query: 'gateway' });
  assert.equal(inside, true);
  assert.deepEqual([open.total, open.unindexed], [1, 0], 'the first session read the state its question began with');
  for (const tool of [toolOne, toolTwo, toolThree]) assert.doesNotMatch(tool.search.statusLine(), /failed/);
  assert.equal((await toolOne.details({ action: 'find', query: 'gateway' })).total, 0);
});

test('a failure of the index in the middle of a session leaves find with the journal, and the index closed', async t => {
  const journal = journalIn(t, scratch(t, 'recall-midway'), PROJECT);
  const episode = journal.begin('session-a', 'Midway', ['a claim about the gateway']);
  for (const broken of ['digests', 'digestOf', 'put', 'read', 'wordKeys', 'literalCandidates']) {
    const watch = watchedPorts(steppingClock(0));
    const tool = toolOn(t, journal, watch.ports);
    if (broken !== 'put') assert.equal((await tool.details({ action: 'find', query: 'gateway' })).unindexed, 0);
    watch.failure = name => name === broken ? new Error(`SYNTHETIC_INDEX_FAILURE at ${name}`) : null;
    // A put, and the digest that is asked before it, come with a revision that the index does not hold.
    if (broken === 'put' || broken === 'digestOf') journal.revise('session-a', journal.store.latest()[0], 'Midway', ['a claim about the gateway']);
    // The mode that makes the broken call goes first; after it the session has no index for either.
    for (const mode of broken === 'literalCandidates' ? ['literal', 'words'] : ['words', 'literal']) {
      const found = await tool.details({ action: 'find', mode, query: 'gateway' });
      assert.deepEqual([found.total, found.unindexed, found.hits.map(nameOf)], [1, 1, [named(episode.episodeId, 0)]], `${broken}, ${mode}`);
    }
    assert.match(tool.search.statusLine(), new RegExp(`^Recall search index: failed \\(Error: SYNTHETIC_INDEX_FAILURE at ${broken}\\)\\. find reads the journal itself; `));
    assert.equal(watch.calls.close, 1, 'the index that failed is closed');
    assert.equal(watch.openings.length, 1, 'and not opened again in the session');
  }
});

test('a journal without an episode opens no index', async t => {
  const journal = journalIn(t, scratch(t, 'recall-empty'), PROJECT);
  const watch = watchedPorts(steppingClock(0));
  const tool = toolOn(t, journal, watch.ports);
  for (const mode of ['words', 'literal']) assert.deepEqual(await tool.details({ action: 'find', mode, query: 'anything' }), { mode, total: 0, unindexed: 0, hits: [], nextOffset: null });
  assert.deepEqual(watch.openings, []);
  assert.equal(existsSync(journal.searchDirectory), false);
});
