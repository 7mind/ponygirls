// find in mode hybrid: the engine's ranking by words and meaning over a journal, with a scripted embedding service.
// The engine, the store and the graph are the real ones; no socket is opened.
import assert from 'node:assert/strict';
import test from 'node:test';
import { DatabaseSync } from 'node:sqlite';
import { join } from 'node:path';
import { CHUNKS_PER_REQUEST, openSearchIndex } from '@ponygirls/pi-search';
import { HYBRID_BUDGET_MILLISECONDS } from '../src/journal-hybrid.ts';
import { MAX_EPISODES_INDEXED_A_CALL } from '../src/journal-search.ts';
import { EVIDENCE_BODY, JOURNAL_INTERPRETATION, OTHER_MANIFEST, ScriptedService, hybridToolOn, journalIn, manualClock, scratch, toolOn, watchedPorts, watchedSemantic } from './recall-fixtures.mjs';

const PROJECT = '/fixture/project';
const TRANSPORT = { kind: 'transport' };
/** A journal, a tool with the mode hybrid on it, the scripted service and what watches the two halves. */
function fixture(t) {
  const journal = journalIn(t, scratch(t, 'recall-hybrid'), PROJECT);
  const clock = manualClock();
  const service = new ScriptedService(clock);
  const index = watchedPorts(clock), semantic = watchedSemantic(service, clock);
  return { journal, clock, service, index, semantic, tool: hybridToolOn(t, journal, index.ports, semantic) };
}
/** Three episodes of different subjects; the first was revised and its first revision is not the latest. */
function subjects(journal) {
  const first = journal.begin('session-a', 'Gateway outage', ['SUPERSEDED the gateway was thought to be down']);
  const gateway = journal.revise('session-a', first, 'Gateway restart', ['The HTTPServer was restarted at noon', 'The restart cleared the queue of pending jobs']);
  const disk = journal.begin('session-b', 'Disk pressure', ['The disk of the build host filled up overnight', 'Old artifacts were deleted to free space']);
  const latency = journal.begin('session-b', 'Latency of the index', ['Latency rose when the index was rebuilt', 'A smaller batch brought the latency down']);
  return { gateway, disk, latency };
}
const hybrid = (query, more) => ({ action: 'find', mode: 'hybrid', query, ...more });
/** Finds in mode hybrid until nothing is pending; returns the last answer. */
async function settled(tool, query) {
  for (let calls = 0; calls < 50; calls++) {
    const answer = await tool.details(hybrid(query, {}));
    if (answer.pending === 0 && answer.unindexed === 0) return answer;
  }
  return assert.fail('the journal is never embedded whole');
}
/** What the tool refused a call with. */
async function refusal(tool, params) {
  try { await tool.call(params); } catch (error) { return error.message; }
  return assert.fail(`not refused: ${JSON.stringify(params)}`);
}
/** Everything a journal's file holds, as the test's own connection reads it. */
function contentsOf(journal) {
  const database = new DatabaseSync(join(journal.directory, 'journal.sqlite'), { readOnly: true });
  try {
    const tables = database.prepare("SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").all().map(row => String(row.name));
    return JSON.stringify(tables.map(name => [name, database.prepare(`SELECT * FROM ${name}`).all()]));
  } finally { database.close(); }
}
const names = answer => answer.hits.map(hit => `${hit.episodeId} ${hit.matched === 'title' ? 'title' : hit.claim}`);

test('a question in other words than a claim\'s finds the claim first, once the journal is embedded; every hit reads back at its offset', async t => {
  const { journal, service, tool } = fixture(t);
  const { gateway, disk } = subjects(journal);
  // No word of the question stands in any text: the word leg finds nothing, the scripted meaning does.
  const answer = await settled(tool, 'reboot web daemon');
  assert.deepEqual({ ...answer, hits: null }, { mode: 'hybrid', pending: 0, unindexed: 0, hits: null, nextOffset: null });
  assert.deepEqual(answer.hits[0], { episodeId: gateway.episodeId, title: 'Gateway restart', status: 'ongoing', revision: 2, matched: 'claim', claim: 1,
    section: 'observation', basis: 'observed', excerpt: 'The HTTPServer was restarted at noon', readOffset: 0 });
  assert.equal(answer.hits.length, 9, 'every title and claim of a latest revision is ranked');
  assert.equal((await settled(tool, 'storage of the build machine')).hits[0].episodeId, disk.episodeId);
  for (const hit of answer.hits.filter(candidate => candidate.matched === 'claim')) {
    const read = await tool.details({ action: 'read', episodeId: hit.episodeId, offset: hit.readOffset });
    assert.ok(read.text.startsWith(`Claim ${hit.claim} of ${read.claims}: ${hit.section} (${hit.basis})\n${hit.excerpt}`), 'read at the offset begins with the claim, and the excerpt with the passage');
  }
  const { text } = await tool.call(hybrid('reboot web daemon', { limit: 2 }));
  assert.ok(text.startsWith(`${JOURNAL_INTERPRETATION}\n{"mode":"hybrid","pending":0,"unindexed":0,"hits":[`));
  const paged = await tool.details(hybrid('reboot web daemon', { limit: 2 }));
  assert.deepEqual([names(paged), paged.nextOffset], [names(answer).slice(0, 2), 2]);
  assert.deepEqual(names(await tool.details(hybrid('reboot web daemon', { limit: 2, offset: 2 }))), names(answer).slice(2, 4));
  assert.deepEqual(service.queries.slice(0, 1), ['reboot web daemon']);
});

test('what is sent to the service is titles and claims of latest revisions, and the queries: no evidence, and nothing of a revision that was replaced before the call', async t => {
  const { journal, service, tool } = fixture(t);
  subjects(journal);
  const long = `${'A long claim of many words about the cooling of the machine room. '.repeat(60)}`;
  journal.begin('session-c', 'Machine room', [long]);
  await settled(tool, 'reboot web daemon');
  const latest = journal.store.latest().flatMap(revision => [revision.title, ...revision.claims.map(claim => claim.text)]);
  assert.equal(latest.length, 11);
  const sent = service.documentTexts;
  // A claim longer than a chunk of the index is sent as its chunks.
  assert.equal(sent.filter(text => !latest.includes(text)).join(''), long);
  assert.deepEqual([...new Set(sent.filter(text => latest.includes(text)))].sort(), latest.filter(text => text !== long).sort());
  assert.ok(sent.every(text => !text.includes(EVIDENCE_BODY) && !text.includes('SUPERSEDED') && !text.includes('Gateway outage')), 'no evidence and nothing of an earlier revision');
  assert.deepEqual(service.queries, service.requests.filter(kind => kind === 'query').map(() => 'reboot web daemon'));
});

test('a text is handed to the engine only while the journal has its revision as latest: nothing of a revision that was replaced before the engine asked is sent', async t => {
  const { journal, service, tool } = fixture(t);
  const { latency } = subjects(journal);
  // Each new text is as long as the one at its place: only its digest tells the engine's question apart.
  const REPLACED = ['Latency of the queue', 'Latency fell when the index was rebuilt', 'A greater batch brought the latency down'];
  // The journal moves on after the call has brought the index up to date and before the engine asks for the texts.
  service.during = kind => {
    if (kind !== 'current') return;
    service.during = () => {};
    journal.revise('session-b', latency, REPLACED[0], REPLACED.slice(1));
  };
  const first = await tool.details(hybrid('reboot web daemon', {}));
  assert.equal(service.documentTexts.length, 6, 'the texts of the two other episodes');
  assert.ok(service.documentTexts.every(text => !text.includes('atency')), 'nothing of the episode that moved on: not what the index held, not what replaced it');
  assert.deepEqual([first.pending, first.unindexed], [3, 1], 'the three texts that the index still held, and the episode whose latest revision took no part');
  assert.ok(first.hits.length > 0 && !first.hits.some(hit => hit.episodeId === latency.episodeId));
  const second = await tool.details(hybrid('reboot web daemon', {}));
  assert.deepEqual([second.pending, second.unindexed], [0, 0]);
  assert.deepEqual(service.documentTexts.filter(text => text.includes('atency')).sort(), [...REPLACED].sort());
});

/** One episode whose revision 2, with another title, a second connection commits while the first request for texts is out. */
function supersededDuringARequest(t) {
  const set = fixture(t);
  const first = set.journal.begin('session-a', 'Old gateway', ['Restarted at noon']);
  const other = journalIn(t, set.journal.directory, PROJECT);
  const title = `title ${first.episodeId}`;
  const given = [];
  // One text a request: the engine asks for the claim and the title, sends the claim, and keeps the title, the text
  // it was handed last, for its next request.
  set.service.perRequest = 1;
  const committing = then => {
    set.service.during = kind => {
      if (kind !== 'documents') return;
      set.service.during = () => {};
      given.push(set.tool.hybrid.text(title, '1:1'), set.tool.hybrid.text(title, '1:2'));
      other.revise('session-b', first, 'New gateway', ['Restarted at noon']);
      given.push(set.tool.hybrid.text(title, '1:1'), set.tool.hybrid.text(title, '1:2'));
      then(other);
    };
  };
  return { ...set, first, given, committing };
}

test('the one text the engine kept can be sent after the journal moved on, until the index holds the later revision; nothing of the revision before is handed over or returned', async t => {
  const { service, tool, given, committing } = supersededDuringARequest(t);
  committing(() => {});
  const answer = await tool.details(hybrid('gateway', {}));
  assert.deepEqual(given, ['Old gateway', null, null, 'New gateway'], 'a text is handed over by its key and digest, and only while the journal has it as latest');
  assert.deepEqual(service.documentRequests, [['Restarted at noon'], ['Old gateway']], 'the kept text, and no other text of the revision before');
  assert.deepEqual([answer.hits, answer.unindexed], [[], 1], 'no passage of the revision before is returned');
  // The next call brings the index up to date: the document of the kept text is replaced, and the text is sent no more.
  const next = await settled(tool, 'gateway');
  assert.deepEqual(service.documentTexts.slice(2).sort(), ['New gateway', 'Restarted at noon']);
  assert.deepEqual(next.hits.map(hit => hit.revision), [2, 2]);
});

test('the text the engine kept is not sent once the index holds the later revision', async t => {
  const { journal, service, tool, committing } = supersededDuringARequest(t);
  // Another session brings the index up to date while the request is out.
  const another = toolOn(t, journal, watchedPorts(manualClock()).ports);
  committing(other => { assert.equal(another.search.find(other.store.latest(), 'words', 'gateway', 0, 5).unindexed, 0); });
  const answer = await tool.details(hybrid('gateway', {}));
  assert.deepEqual([answer.hits, answer.unindexed], [[], 1], 'the call read the revision before, which took no part');
  assert.deepEqual([...service.documentTexts].sort(), ['New gateway', 'Restarted at noon', 'Restarted at noon'], 'the title of the revision before was never sent');
  assert.deepEqual((await settled(tool, 'gateway')).hits.map(hit => hit.revision), [2, 2]);
});

/** Moves the journal on by more than one call brings up to date: an episode's new revision, then as many new episodes as a call indexes. */
function leftBehind(other, episode, special) {
  other.revise('session-c', episode, 'Gateway restart, explained', ['The restart was planned']);
  for (let at = 1; at < MAX_EPISODES_INDEXED_A_CALL; at++) other.begin('session-c', `Episode ${at}`, [`claim number ${at} about the cooling`]);
  return other.begin('session-c', 'Proxy', [special]);
}
const digestIn = (journal, key) => { const index = openSearchIndex({ directory: journal.searchDirectory }); try { return index.digestOf(key); } finally { index.close(); } };

test('while the engine waits after a failed request for texts every find is refused with the reason, also one whose bringing up to date leaves an older episode behind', async t => {
  const { journal, service, tool } = fixture(t);
  const { gateway } = subjects(journal);
  const REFUSAL = `${JOURNAL_INTERPRETATION}\nfind refused: the embedding service failed a request for the journal's texts (status); the engine asks it again after its wait`;
  service.fail('documents', { kind: 'status', status: 503 }, 1);
  assert.equal(await refusal(tool, hybrid('gateway', {})), REFUSAL);
  leftBehind(journalIn(t, journal.directory, PROJECT), gateway, 'a claim about the proxy');
  assert.equal(await refusal(tool, hybrid('gateway', {})), REFUSAL);
  assert.equal(digestIn(journal, `title ${gateway.episodeId}`), '1:2', 'the index still holds the revision before of the older episode');
  assert.deepEqual(service.requests, ['current', 'documents'], 'no query was sent, and the texts were not asked for again inside the wait');
  assert.match(tool.status(), / Search by meaning: the last find was refused \(find refused: the embedding service failed a request for the journal's texts \(status\); the engine asks it again after its wait\)\.$/);
});

test('with an older episode left behind by the bringing up to date, the texts that the index holds are embedded and found', async t => {
  const { journal, service, tool } = fixture(t);
  const { gateway } = subjects(journal);
  await settled(tool, 'reboot web daemon');
  const proxy = leftBehind(journalIn(t, journal.directory, PROJECT), gateway, 'The HTTPServer of the proxy was restarted');
  const answer = await tool.details(hybrid('reboot web daemon proxy', {}));
  assert.equal(digestIn(journal, `title ${gateway.episodeId}`), '1:2', 'the index still holds the revision before of the older episode');
  assert.deepEqual([answer.pending, answer.unindexed], [0, 1]);
  assert.deepEqual([answer.hits[0].episodeId, answer.hits[0].claim, answer.hits[0].excerpt], [proxy.episodeId, 1, 'The HTTPServer of the proxy was restarted']);
  assert.ok(service.documentTexts.includes('The HTTPServer of the proxy was restarted'));
  assert.ok(!answer.hits.some(hit => hit.episodeId === gateway.episodeId), 'nothing of the revision that was left behind');
});

test('what was committed while a call ran took no part, and the answer says so also where no hit of its page was dropped', async t => {
  const { journal, service, tool } = fixture(t);
  const { gateway, disk } = subjects(journal);
  const whole = await settled(tool, 'reboot web daemon');
  const other = journalIn(t, journal.directory, PROJECT);
  // A new episode is committed while the query is out.
  service.during = kind => { if (kind === 'query') { service.during = () => {}; other.begin('session-c', 'Proxy', ['Gateway traffic now goes through the proxy']); } };
  const appended = await tool.details(hybrid('reboot web daemon', {}));
  assert.deepEqual([names(appended), appended.pending, appended.unindexed], [names(whole), 0, 1]);
  await settled(tool, 'reboot web daemon');
  // An episode is revised while the query is out, and none of its passages is on the page.
  service.during = kind => { if (kind === 'query') { service.during = () => {}; other.revise('session-c', disk, 'Disk pressure, resolved', ['The disk was replaced']); } };
  const revised = await tool.details(hybrid('reboot web daemon', { limit: 1 }));
  assert.deepEqual([names(revised), revised.pending, revised.unindexed], [[`${gateway.episodeId} 1`], 0, 1]);
});

test('a session that read an earlier revision does not put it back into the index: a ranked passage is of the revision that is shown', async t => {
  const { journal, service, tool } = fixture(t);
  const first = journal.begin('session-a', 'Gateway', [`${'filler '.repeat(310)}needle`]);
  // A second session has read the first revision and not yet indexed it; then the second revision is committed.
  const behind = watchedPorts(manualClock()), third = watchedPorts(manualClock());
  const toolBehind = toolOn(t, journal, behind.ports), toolThird = toolOn(t, journal, third.ports);
  const readBehind = journal.store.latest();
  journal.revise('session-a', first, 'Gateway', ['all clear']);
  // While this session's query is out, the second one goes on with what it read, and a third one searches.
  service.during = kind => {
    if (kind !== 'query') return;
    service.during = () => {};
    const found = toolBehind.search.find(readBehind, 'words', 'needle', 0, 5);
    assert.deepEqual([found.total, found.unindexed, behind.calls.put], [1, 1, undefined], 'it answers from the journal as it read it, and writes nothing');
    assert.equal(toolThird.search.find(journal.store.latest(), 'words', 'clear', 0, 5).unindexed, 0);
  };
  const answer = await tool.details(hybrid('needle', {}));
  assert.deepEqual(answer.hits.map(hit => [hit.matched, hit.revision, hit.excerpt]).sort(), [['claim', 2, 'all clear'], ['title', 2, undefined]]);
  assert.deepEqual([answer.pending, answer.unindexed], [0, 0]);
});

test('a request for the journal\'s texts that the service fails refuses the mode with the reason, until the engine has asked again', async t => {
  const { journal, clock, service, tool } = fixture(t);
  const episode = journal.begin('session-a', 'Gateway', ['gateway restarted']);
  const REFUSAL = "find refused: the embedding service failed a request for the journal's texts (status); the engine asks it again after its wait";
  service.fail('documents', { kind: 'status', status: 503 }, 1);
  assert.equal(await refusal(tool, hybrid('gateway', {})), `${JOURNAL_INTERPRETATION}\n${REFUSAL}`);
  assert.deepEqual(service.requests, ['current', 'documents'], 'no ranking by words alone: the query is not even sent');
  assert.equal(tool.status().split(REFUSAL).length - 1, 1, 'the status names the reason once');
  // The engine's wait decides when the texts are asked for again.
  assert.equal(await refusal(tool, hybrid('gateway', {})), `${JOURNAL_INTERPRETATION}\n${REFUSAL}`);
  assert.deepEqual(service.requests, ['current', 'documents']);
  assert.equal((await tool.details({ action: 'find', query: 'gateway' })).total, 2);
  assert.equal((await tool.details({ action: 'read', episodeId: episode.episodeId })).claims, 1);
  clock.time += 2_000;
  const answer = await tool.details(hybrid('gateway', {}));
  assert.deepEqual([answer.pending, answer.unindexed, answer.hits.length], [0, 0, 2]);
  assert.match(tool.status(), / Search by meaning: the last find was ranked with 0 passages pending and 0 episodes unindexed\.$/);
});

test('a call ends at its budget, with what is left counted in pending; a step makes at most one request', async t => {
  const { journal, service, semantic, tool } = fixture(t);
  const EPISODES = 30;
  for (let at = 0; at < EPISODES; at++) journal.begin('session-a', `Episode ${at}`, [`first claim of episode ${at}`, `second claim of episode ${at}`]);
  const texts = 3 * EPISODES;
  // Before anything is embedded: the request for the manifest takes the whole budget of the first call.
  service.takes = HYBRID_BUDGET_MILLISECONDS;
  const before = await tool.details(hybrid('claim of episode 7', {}));
  assert.deepEqual([before.pending, before.unindexed, service.requests], [texts, 0, ['current', 'query']]);
  assert.deepEqual(before.hits.map(hit => hit.excerpt).sort(), ['first claim of episode 7', 'second claim of episode 7'], 'ranked by its words alone: the texts that hold every word');
  // In the middle: a request takes 600 ms, so a call of 2 s makes four of them, of 16 texts each.
  service.takes = 600;
  const requestsACall = Math.ceil(HYBRID_BUDGET_MILLISECONDS / service.takes);
  const middle = await tool.details(hybrid('claim of episode 7', {}));
  assert.equal(service.documentRequests.length, requestsACall);
  assert.ok(service.documentRequests.every(request => request.length === CHUNKS_PER_REQUEST));
  assert.deepEqual([middle.pending, middle.unindexed], [texts - requestsACall * CHUNKS_PER_REQUEST, 0]);
  const after = await tool.details(hybrid('claim of episode 7', {}));
  assert.deepEqual([after.pending, service.documentTexts.length], [0, texts]);
  assert.equal(semantic.openings, 1);
  assert.ok(service.requests.filter(kind => kind !== 'query').length <= semantic.calls.step, 'no step made two requests');
  assert.equal(service.requests.filter(kind => kind === 'query').length, semantic.calls.hybrid);
});

test('pending and unindexed say what took no part: a new revision, an episode the index does not hold, a hit under which the journal moved on', async t => {
  const { journal, service, tool } = fixture(t);
  const { gateway, disk } = subjects(journal);
  assert.equal((await settled(tool, 'reboot web daemon')).pending, 0);

  // Another session commits a revision of 21 texts; the one request that the budget of the next call allows embeds 16.
  const other = journalIn(t, journal.directory, PROJECT);
  const claims = Array.from({ length: 20 }, (_, at) => `The disk was replaced by a larger one, step ${at}`);
  const revised = other.revise('session-c', disk, 'Disk pressure, resolved', claims);
  service.takes = HYBRID_BUDGET_MILLISECONDS;
  const behind = await tool.details(hybrid('larger disk', {}));
  assert.deepEqual([behind.pending, behind.unindexed], [1 + claims.length - CHUNKS_PER_REQUEST, 0], 'the texts of the new revision that were not embedded yet');
  assert.ok(behind.hits.length > 0 && behind.hits.every(hit => hit.episodeId === disk.episodeId && hit.revision === revised.revision), 'the new revision is ranked, and nothing of the one before');
  service.takes = 0;
  assert.equal((await tool.details(hybrid('larger disk', {}))).pending, 0);

  // The journal moves on while the query is out: the ranked passages of that episode are dropped, and counted.
  service.during = kind => {
    if (kind !== 'query') return;
    service.during = () => {};
    other.revise('session-c', gateway, 'Gateway restart, explained', ['The restart was planned']);
  };
  const moved = await tool.details(hybrid('reboot web daemon', {}));
  assert.ok(!moved.hits.some(hit => hit.episodeId === gateway.episodeId), 'no hit of an episode whose latest revision is another now');
  assert.ok(moved.pending >= 1, 'the claim that was ranked first, at the least');
  assert.deepEqual([moved.pending, moved.unindexed], [10 - moved.hits.length, 1], 'what was dropped of the page, and the episode whose latest revision took no part');
  const next = await settled(tool, 'planned restart');
  assert.deepEqual(next.hits.filter(hit => hit.episodeId === gateway.episodeId).map(hit => hit.revision), [3, 3]);
});

test('an episode that the text index does not hold yet takes no part, and unindexed counts it', async t => {
  const { journal, tool } = fixture(t);
  const oldest = journal.begin('session-a', 'The oldest episode', ['a needle that only this claim holds']);
  for (let at = 1; at <= MAX_EPISODES_INDEXED_A_CALL; at++) journal.begin('session-a', `Episode ${at}`, ['nothing that is asked for']);
  const first = await tool.details(hybrid('needle', {}));
  assert.equal(first.unindexed, 1);
  assert.ok(!first.hits.some(hit => hit.episodeId === oldest.episodeId));
  const second = await settled(tool, 'needle');
  assert.deepEqual([second.unindexed, second.hits[0].episodeId, second.hits[0].claim], [0, oldest.episodeId, 1]);
});

test('the engine\'s refusals of a question are refusals of the call, and the mode goes on', async t => {
  const { journal, tool } = fixture(t);
  subjects(journal);
  await settled(tool, 'reboot web daemon');
  const PREFACE = `${JOURNAL_INTERPRETATION}\nfind refused: semantic search refused: `;
  assert.equal(await refusal(tool, hybrid('... !', {})), `${PREFACE}the word search refuses the query (no-word)`);
  assert.equal(await refusal(tool, hybrid('   ', {})), `${PREFACE}the query is blank`);
  assert.equal(await refusal(tool, hybrid('restart', { offset: 50 })), `${PREFACE}the offset 50 is beyond the 9 ranked chunks`);
  assert.equal(await refusal(tool, hybrid('restart', { offset: 90, limit: 20 })), `${PREFACE}a page of 20 from 90 does not lie within the best 100 of a leg`);
  assert.equal(await refusal(tool, hybrid('restart', { limit: 21 })), 'limit must be a whole number from 1 to 20');
  assert.equal(await refusal(tool, { action: 'find', mode: 'semantic', query: 'restart' }), 'find mode must be one of: words, literal, hybrid');
  assert.equal((await tool.details(hybrid('restart', {}))).pending, 0);
  assert.match(tool.status(), / Search by meaning: the last find was ranked with 0 passages pending and 0 episodes unindexed\.$/);
});

test('a journal without an episode is answered without the engine', async t => {
  const { service, index, semantic, tool } = fixture(t);
  assert.deepEqual(await tool.details(hybrid('anything', {})), { mode: 'hybrid', pending: 0, unindexed: 0, hits: [], nextOffset: null });
  // What the engine refuses of a query and of a page is refused here too.
  const REFUSED = `${JOURNAL_INTERPRETATION}\nfind refused: semantic search refused: `;
  assert.equal(await refusal(tool, hybrid('... !', {})), `${REFUSED}the word search refuses the query (no-word)`);
  assert.equal(await refusal(tool, hybrid('  ', {})), `${REFUSED}the query is blank`);
  assert.equal(await refusal(tool, hybrid('gateway', { offset: 1 })), `${REFUSED}the offset 1 is beyond the 0 ranked chunks`);
  assert.equal(await refusal(tool, hybrid('gateway', { offset: 90, limit: 20 })), `${REFUSED}a page of 20 from 90 does not lie within the best 100 of a leg`);
  assert.equal(await refusal(tool, hybrid('a'.repeat(1025), {})), `${REFUSED}the query has 1025 UTF-16 units, above the limit of 1024`);
  assert.deepEqual([index.openings, semantic.openings, service.requests], [[], 0, []]);
  assert.match(tool.status(), / Search by meaning: not used in this session\.$/);
});

/** What the other actions and modes answer on the journal of `subjects`. */
async function othersOf(tool, episodeId) {
  return [await tool.details({ action: 'list' }), await tool.details({ action: 'read', episodeId }), await tool.details({ action: 'find', query: 'restart' }),
    await tool.details({ action: 'find', mode: 'literal', query: 'restart' })];
}
const FAILURES = [
  { name: 'the service is down when its manifest is asked for', embedded: false,
    arrange: ({ service }) => service.fail('current', TRANSPORT, 1),
    reason: 'semantic search refused: no manifest is adopted yet: the service could not be asked (transport)', ends: false },
  { name: 'the service fails the query', embedded: true,
    arrange: ({ service }) => service.fail('query', { kind: 'status', status: 503 }, 1),
    reason: 'semantic search refused: the query could not be embedded (status)', ends: false },
  { name: 'the addon cannot be loaded, or the engine\'s opening throws', embedded: false,
    arrange: ({ semantic }) => { semantic.failure = name => name === 'open' ? new Error('SYNTHETIC_FAILURE at the opening') : null; },
    reason: 'SYNTHETIC_FAILURE at the opening', ends: true },
  { name: 'a step throws', embedded: true,
    arrange: ({ semantic }) => { semantic.failure = name => name === 'step' ? new Error('SYNTHETIC_FAILURE at a step') : null; },
    reason: 'SYNTHETIC_FAILURE at a step', ends: true },
  { name: 'the question throws', embedded: true,
    arrange: ({ semantic }) => { semantic.failure = name => name === 'hybrid' ? new Error('SYNTHETIC_FAILURE at the question') : null; },
    reason: 'SYNTHETIC_FAILURE at the question', ends: true },
  { name: 'the service answers a query under another identity', embedded: true,
    arrange: ({ service }) => { service.serving = OTHER_MANIFEST; },
    reason: 'semantic search refused: the embedding service answers under another identity than the adopted one', ends: true },
  { name: 'the service answers a step\'s texts under another identity', embedded: true,
    arrange: ({ journal, service }) => { journal.begin('session-c', 'A new episode', ['a claim that is still to be embedded']); service.serving = OTHER_MANIFEST; },
    reason: 'semantic search refused: the embedding service answers under another identity than the adopted one', ends: true },
];
for (const failure of FAILURES) {
  test(`failure of the half by meaning (${failure.name}): hybrid is refused with the reason, everything else answers as before, the journal is untouched`, async t => {
    const set = fixture(t);
    const { journal, service, semantic, tool } = set;
    const { gateway } = subjects(journal);
    const plain = toolOn(t, { store: journal.store, searchDirectory: `${journal.searchDirectory}-plain` }, watchedPorts(manualClock()).ports);
    if (failure.embedded) await settled(tool, 'reboot web daemon');
    failure.arrange(set);
    const expected = await othersOf(plain, gateway.episodeId);
    const contents = contentsOf(journal);
    const refused = await refusal(tool, hybrid('reboot web daemon', {}));
    assert.equal(refused, failure.ends
      ? `${JOURNAL_INTERPRETATION}\nfind refused: mode hybrid failed in this session (${failure.reason}); words and literal answer`
      : `${JOURNAL_INTERPRETATION}\nfind refused: ${failure.reason}`);
    assert.deepEqual(await othersOf(tool, gateway.episodeId), expected, 'list, read, words and literal answer as on a host without the mode');
    assert.equal(tool.status().split(failure.reason).length - 1, 1, 'the status names the reason once');
    assert.equal(contentsOf(journal), contents, 'the journal is as it was');
    const requests = service.requests.length, calls = { ...semantic.calls }, openings = semantic.openings;
    if (failure.ends) {
      // Refused until the next session: the half is not opened again, not stepped, not asked, and nothing is requested.
      semantic.failure = () => null;
      assert.equal(await refusal(tool, hybrid('reboot web daemon', {})), refused);
      assert.deepEqual([service.requests.length, semantic.openings, semantic.calls.step, semantic.calls.hybrid], [requests, openings, calls.step, calls.hybrid]);
      assert.match(tool.status(), /mode hybrid is refused until the next session\.$/);
    } else {
      // Nothing is asked again in a loop: the engine's wait decides when the manifest is asked for again.
      await tool.call(hybrid('reboot web daemon', {})).catch(() => {});
      assert.equal(service.requests.slice(requests).filter(kind => kind === 'current').length, 0);
    }
    assert.deepEqual(await othersOf(tool, gateway.episodeId), expected);
  });
}

test('the text index failing refuses hybrid with that reason and opens no semantic half', async t => {
  const { journal, service, index, semantic, tool } = fixture(t);
  subjects(journal);
  index.failure = name => name === 'open' ? new Error('SYNTHETIC_INDEX_FAILURE') : null;
  assert.equal(await refusal(tool, hybrid('reboot web daemon', {})),
    `${JOURNAL_INTERPRETATION}\nfind refused: mode hybrid needs the search index, which failed in this session (Error: SYNTHETIC_INDEX_FAILURE); words and literal answer`);
  assert.deepEqual([semantic.openings, service.requests], [0, []]);
  assert.equal((await tool.details({ action: 'find', query: 'restart' })).total, 2);
});

test('a request that is out when the session ends is aborted; what it answers afterwards is not used, and nothing is left unhandled', async t => {
  const unhandled = [];
  const record = reason => unhandled.push(reason);
  process.on('unhandledRejection', record);
  t.after(() => process.off('unhandledRejection', record));
  for (const waitingFor of ['current', 'documents', 'query']) {
    const { journal, service, semantic, tool } = fixture(t);
    subjects(journal);
    if (waitingFor === 'query') await settled(tool, 'reboot web daemon');
    // A first call whose only step learns the manifest: the texts are still to be embedded.
    if (waitingFor === 'documents') { service.takes = HYBRID_BUDGET_MILLISECONDS; await tool.details(hybrid('reboot web daemon', {})); service.takes = 0; }
    const contents = contentsOf(journal), sent = service.documentTexts.length;
    // The service holds its answer; a second call waits behind the first.
    service.wait();
    const first = tool.call(hybrid('reboot web daemon', {})), second = tool.call(hybrid('restart', {}));
    const outcomes = Promise.allSettled([first, second]);
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(service.requests.at(-1), waitingFor, `the request for ${waitingFor} is out`);
    const out = service.requests.length;
    tool.hybrid.close();
    for (const outcome of await outcomes) {
      assert.equal(outcome.status, 'rejected');
      assert.equal(outcome.reason.message, `${JOURNAL_INTERPRETATION}\nfind refused: the call was cancelled, or its session ended`);
    }
    service.answer();
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(service.requests.length, out, `${waitingFor}: no request after the end`);
    assert.equal(semantic.calls.close, 1, 'the engine\'s half is closed');
    assert.equal(contentsOf(journal), contents);
    assert.ok(service.documentTexts.length - sent <= CHUNKS_PER_REQUEST);
  }
  // A service that does not heed the abort and fails its request afterwards: the rejection comes after the end.
  {
    const { journal, service, tool } = fixture(t);
    subjects(journal);
    service.ignoresAbort = true;
    service.fail('current', TRANSPORT, 1);
    service.wait();
    let outcome = null;
    tool.call(hybrid('reboot web daemon', {})).then(() => { outcome = 'answered'; }, error => { outcome = error.message; });
    await new Promise(resolve => setImmediate(resolve));
    tool.hybrid.close();
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(outcome, null, 'the request is still out');
    service.answer();
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(outcome, `${JOURNAL_INTERPRETATION}\nfind refused: the call was cancelled, or its session ended`);
    assert.deepEqual(service.requests, ['current'], 'what came back is not used: nothing is asked again and no failure is kept');
    assert.match(tool.status(), / Search by meaning: not used in this session\.$/);
  }
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(unhandled, []);
});

test('two calls of one session run one after the other, each with its own steps and its own answer', async t => {
  const { journal, service, semantic, tool } = fixture(t);
  const { gateway, disk } = subjects(journal);
  const [first, second] = await Promise.all([tool.details(hybrid('reboot web daemon', {})), tool.details(hybrid('storage of the build machine', {}))]);
  assert.deepEqual([first.hits[0].episodeId, second.hits[0].episodeId], [gateway.episodeId, disk.episodeId]);
  assert.deepEqual(service.requests, ['current', 'documents', 'query', 'query']);
  // An engine that throws when it is closed does not fail the end of a session.
  semantic.failure = name => name === 'close' ? new Error('SYNTHETIC_FAILURE at the closing') : null;
  tool.hybrid.close();
  assert.equal(semantic.calls.close, 1);
});
