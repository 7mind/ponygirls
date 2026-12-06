// What a find asks of the index: a number of calls that does not grow with the journal or with the hits, and a
// bringing up to date that spends a call's time on the episodes it puts.
import assert from 'node:assert/strict';
import test from 'node:test';
import { join } from 'node:path';
import { openSearchIndex } from '@ponygirls/pi-search';
import { INDEXING_BUDGET_MILLISECONDS, MAX_EPISODES_INDEXED_A_CALL } from '../src/journal-search.ts';
import { nameOf, named, scratch, steppingClock, toolOn, watchedPorts } from './recall-fixtures.mjs';

/** A latest revision of an episode as the journal gives it; its claims cite no evidence, so reading a hit asks the journal for none. */
function revisionOf(episode, revision, title, texts) {
  return { episodeId: `episode-${String(episode).padStart(5, '0')}`, revision, owner: 'session-a', recordedAt: '2026-12-06T10:00:00.000Z', title, kind: 'experiment', status: 'ongoing',
    claims: texts.map(text => ({ section: 'observation', basis: 'observed', text, evidence: [] })) };
}
/** A journal that holds these latest revisions, the newest first, and nothing else: `latest` is what a test changes. */
function journalOf(t, name, latest) {
  const journal = { latest, searchDirectory: join(scratch(t, name), 'search') };
  journal.store = { latest: () => journal.latest, episodeRevision: () => { throw new Error('a find reads no single revision'); }, evidenceSource: () => { throw new Error('these claims cite no evidence'); } };
  return journal;
}
/** Finds until the index holds every episode, with a clock that never ends a call's work; returns how many it took. */
async function filled(t, journal) {
  const tool = toolOn(t, journal, watchedPorts(steppingClock(0)).ports);
  const enough = Math.ceil(journal.latest.length / MAX_EPISODES_INDEXED_A_CALL);
  for (let calls = 1; calls <= enough; calls++) if ((await tool.details({ action: 'find', query: 'absent' })).unindexed === 0) return calls;
  return assert.fail(`the index does not hold every episode after ${enough} finds that may each put ${MAX_EPISODES_INDEXED_A_CALL}`);
}
const documentsIn = directory => { const index = openSearchIndex({ directory }); try { return index.counts().documents; } finally { index.close(); } };

test('a find reaches a revision that the index does not hold however many it holds: the time of a call is spent on what it puts, not on asking', async t => {
  const held = 2000;
  const oldest = revisionOf(0, 1, 'The oldest episode', ['the one claim with a needle']);
  const newer = Array.from({ length: held }, (_, at) => revisionOf(held - at, 1, `Episode ${held - at}`, ['a claim that holds nothing asked for']));
  const journal = journalOf(t, 'recall-cost-reach', newer);
  assert.equal(await filled(t, journal), Math.ceil(held / MAX_EPISODES_INDEXED_A_CALL), 'every call put as many episodes as a call may');
  assert.equal(documentsIn(journal.searchDirectory), 2 * held);

  // The journal gains nothing new; the episode that the index does not hold is the oldest, after 2,000 held ones.
  journal.latest = [...newer, oldest];
  // A clock that a call may read a hundred times before its time is spent: asking it before each held episode
  // would end the call long before the oldest.
  const step = 1;
  assert.ok(held * step > INDEXING_BUDGET_MILLISECONDS);
  const clock = steppingClock(step);
  const watch = watchedPorts(clock);
  const tool = toolOn(t, journal, watch.ports);
  for (const mode of ['words', 'literal']) {
    const found = await tool.details({ action: 'find', mode, query: 'needle' });
    assert.deepEqual([found.total, found.unindexed, found.hits.map(nameOf)], [1, 0, [named(oldest.episodeId, 0)]], mode);
  }
  assert.equal(clock.time, 2 * step, 'the clock was read when the first call began and before the one episode it put, and by the second call not at all');
  // The digest of the episode's title is asked before its transaction (it is not there: the episode is to be put), and those of its two documents inside it.
  assert.deepEqual([watch.calls.put, watch.calls.transaction, watch.calls.digestOf], [2, 1, 3], 'one episode was put, and digests were asked for its documents alone');
  assert.equal(documentsIn(journal.searchDirectory), 2 * held + 2);
});

test('the calls a find makes of the index do not grow with the journal or with the hits: all digests once, the documents that hold the words once, and no page of a ranking', async t => {
  const made = {};
  for (const episodes of [30, 300]) {
    // Every episode holds the needle, in its title and in two claims: three hits an episode.
    const latest = Array.from({ length: episodes }, (_, at) => revisionOf(episodes - at, 1, `Needle ${at}`, ['a needle here', 'nothing here', 'and a needle there']));
    const journal = journalOf(t, `recall-cost-calls-${episodes}`, latest);
    await filled(t, journal);
    const watch = watchedPorts(steppingClock(0));
    const tool = toolOn(t, journal, watch.ports);
    const calls = async request => { watch.calls = {}; const answer = await tool.details({ action: 'find', ...request }); return { calls: watch.calls, total: answer.total, unindexed: answer.unindexed }; };
    made[episodes] = {
      words: await calls({ query: 'needle' }),
      lastPage: await calls({ query: 'needle', offset: 3 * episodes - 1 }),
      literal: await calls({ mode: 'literal', query: 'needle' }),
      absent: await calls({ query: 'absent' }),
    };
    assert.deepEqual(made[episodes].words, { calls: { read: 1, digests: 1, wordKeys: 1 }, total: 3 * episodes, unindexed: 0 }, `${episodes} episodes, words`);
    assert.deepEqual(made[episodes].lastPage, made[episodes].words, `${episodes} episodes, the last page of the hits`);
    assert.deepEqual(made[episodes].literal, { calls: { read: 1, digests: 1, literalCandidates: 1 }, total: 2 * episodes, unindexed: 0 }, `${episodes} episodes, literal`);
    assert.deepEqual(made[episodes].absent, { calls: { read: 1, digests: 1, wordKeys: 1 }, total: 0, unindexed: 0 }, `${episodes} episodes, no hit`);

    // Two episodes gain a revision: the call that puts them reads the digests before and after, and asks a digest
    // for the documents of these two alone: of each the title's before its transaction (it is of the revision
    // before: the episode is to be put), and inside the transaction every document's.
    const revised = [revisionOf(episodes, 2, 'Needle, revised', ['a needle here', 'and a new claim', 'and another', 'and a fourth']), revisionOf(episodes - 1, 2, 'Needle, revised', ['one claim'])];
    journal.latest = [...revised, ...latest.slice(2)];
    const putting = await calls({ query: 'needle' });
    // Five and two documents; a removal is tried for each claim that the revision before had beyond the new one, and once more.
    assert.deepEqual(putting, { calls: { read: 2, digests: 2, transaction: 2, digestOf: 9, put: 7, remove: 4, wordKeys: 1 }, total: 3 * episodes - 3, unindexed: 0 }, `${episodes} episodes, a call that puts two`);
    assert.deepEqual((await calls({ query: 'needle' })).calls, { read: 1, digests: 1, wordKeys: 1 }, 'and the next call puts nothing');
  }
  assert.deepEqual(Object.values(made[300]).map(({ calls }) => calls), Object.values(made[30]).map(({ calls }) => calls), 'ten times the episodes and the hits, the same calls');
});

test('what another session put while a call was about to bring the index up to date is not put again and not counted', async t => {
  const episodes = MAX_EPISODES_INDEXED_A_CALL + 6;
  const journal = journalOf(t, 'recall-cost-meanwhile', Array.from({ length: episodes }, (_, at) => revisionOf(episodes - at, 1, `Episode ${at}`, ['a claim with a needle'])));
  const one = watchedPorts(steppingClock(0)), two = watchedPorts(steppingClock(0));
  const toolOne = toolOn(t, journal, one.ports), toolTwo = toolOn(t, journal, two.ports);
  // The first session has read that the index holds nothing; before it asks about the first episode it is to put,
  // the second session puts them all.
  let filledMeanwhile = false;
  one.before = name => {
    if (name !== 'digestOf' || filledMeanwhile) return;
    filledMeanwhile = true;
    for (let calls = 0; calls < 2; calls++) toolTwo.search.find(journal.latest, 'words', 'needle', 0, 1);
    assert.equal(two.calls.put, 2 * episodes);
  };
  const found = await toolOne.details({ action: 'find', query: 'needle', limit: 1 });
  assert.equal(filledMeanwhile, true);
  assert.deepEqual([found.total, found.unindexed], [episodes, 0], 'the answer is of the index as the question found it');
  assert.deepEqual([one.calls.put, one.calls.transaction, one.calls.digestOf], [undefined, undefined, 2 * episodes], 'the first session asked about every episode and wrote nothing');
  assert.equal(documentsIn(journal.searchDirectory), 2 * episodes);
});

test('an episode that another session put between the question about it and its transaction is not counted among the episodes of the call', async t => {
  const episodes = 2 * MAX_EPISODES_INDEXED_A_CALL;
  const journal = journalOf(t, 'recall-cost-between', Array.from({ length: episodes }, (_, at) => revisionOf(episodes - at, 1, `Episode ${at}`, ['a claim with a needle'])));
  const one = watchedPorts(steppingClock(0)), two = watchedPorts(steppingClock(0));
  const toolOne = toolOn(t, journal, one.ports), toolTwo = toolOn(t, journal, two.ports);
  // The first session has asked about the newest episode and found it not held; before its transaction begins, the
  // second session puts the newest 64.
  let putMeanwhile = false;
  one.before = name => {
    if (name !== 'transaction' || putMeanwhile) return;
    putMeanwhile = true;
    assert.equal(toolTwo.search.find(journal.latest, 'words', 'needle', 0, 1).unindexed, episodes - MAX_EPISODES_INDEXED_A_CALL);
  };
  const found = await toolOne.details({ action: 'find', query: 'needle', limit: 1 });
  assert.equal(putMeanwhile, true);
  // The first session has the time and the 64 episodes of a call for the 64 that nobody put.
  assert.deepEqual([found.total, found.unindexed], [episodes, 0]);
  assert.deepEqual([one.calls.transaction, one.calls.put], [1 + MAX_EPISODES_INDEXED_A_CALL, 2 * MAX_EPISODES_INDEXED_A_CALL], 'one transaction that found the episode held and put nothing, and 64 that put');
  assert.equal(documentsIn(journal.searchDirectory), 2 * episodes);
});

test('episodes that the index holds under a later revision are not counted among the episodes of the call: it reaches the one that is missing behind 64 of them', async t => {
  const later = MAX_EPISODES_INDEXED_A_CALL;
  const oldest = revisionOf(0, 1, 'The oldest episode', ['the one claim with a needle']);
  const asRead = Array.from({ length: later }, (_, at) => revisionOf(later - at, 1, `Episode ${at}`, ['a claim with a needle']));
  // Another session has read a second revision of each of the 64 and put it; the oldest episode nobody has put.
  const journal = journalOf(t, 'recall-cost-later', asRead.map(revision => revisionOf(Number(revision.episodeId.slice('episode-'.length)), 2, revision.title, ['a claim without it'])));
  assert.equal(await filled(t, journal), 1);
  // This session read the journal before those revisions were committed.
  journal.latest = [...asRead, oldest];
  const watch = watchedPorts(steppingClock(0));
  const tool = toolOn(t, journal, watch.ports);
  const found = await tool.details({ action: 'find', query: 'needle', limit: 1 });
  assert.deepEqual([found.total, found.unindexed], [later + 1, later], 'the 64 are read from the journal as this session read it, and the oldest is indexed');
  assert.deepEqual([watch.calls.transaction, watch.calls.put], [later + 1, 2], 'no later revision was written over, and the oldest episode was put');
  const index = openSearchIndex({ directory: journal.searchDirectory });
  try { assert.deepEqual([index.digestOf(`claim 0 ${oldest.episodeId}`), index.digestOf(`claim 0 ${asRead[0].episodeId}`), index.counts().documents], ['1:1', '1:2', 2 * later + 2]); } finally { index.close(); }
});

test('a find that finds the index behind reads all digests twice, also where it then puts nothing; one that finds it up to date reads them once', async t => {
  const journal = journalOf(t, 'recall-cost-behind', Array.from({ length: 3 }, (_, at) => revisionOf(3 - at, 1, `Episode ${at}`, ['a claim with a needle'])));
  // A clock whose first reading spends the time of a call: nothing is put.
  const spent = watchedPorts(steppingClock(1000));
  const behind = await toolOn(t, journal, spent.ports).details({ action: 'find', query: 'needle' });
  assert.deepEqual([behind.total, behind.unindexed, spent.calls], [3, 3, { read: 2, digests: 2, wordKeys: 1 }]);
  await filled(t, journal);
  const upToDate = watchedPorts(steppingClock(1000));
  const whole = await toolOn(t, journal, upToDate.ports).details({ action: 'find', query: 'needle' });
  assert.deepEqual([whole.total, whole.unindexed, upToDate.calls], [3, 0, { read: 1, digests: 1, wordKeys: 1 }]);
});
