// historian_recall in a session: when the tool is offered, whose journal it reads, what the handlers of the session
// do for the index (nothing), and what a failing index does to the Historian (nothing). One extension instance on a
// session as pi binds it; the engine is the real one, watched, or one that throws.
import assert from 'node:assert/strict';
import test from 'node:test';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { chmodSync, existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { DEFAULT_FOCUS, PreferenceStore } from '../src/preferences.ts';
import { JournalStore } from '../src/store.ts';
import { HistorianWorker } from '../src/worker.ts';
import { EVIDENCE_BODY, JOURNAL_INTERPRETATION, brokenPorts, instance, journalDirectory, journalIn, scratch, steppingClock, watchedPorts } from './recall-fixtures.mjs';

const MODEL = { provider: 'fixture', id: 'scripted', thinking: 'off' };
/** An agent directory and a project directory; the global setting is Historian `enabled`, with a model. */
function place(t, enabled) {
  const directory = scratch(t, 'recall-session');
  const agentDir = join(directory, 'agent'), cwd = join(directory, 'project');
  mkdirSync(agentDir); mkdirSync(cwd);
  new PreferenceStore(join(agentDir, 'historian.json')).write({ enabled, model: MODEL, focus: DEFAULT_FOCUS });
  return { directory, agentDir, cwd };
}
/** The journal of the project `cwd`, written through a connection of the test's own before or beside a session. */
const journalOf = (t, agentDir, cwd) => journalIn(t, journalDirectory(agentDir, cwd), resolveProject(cwd));
const WRITTEN_UP = 'Synthetic discovery';
/** A worker that writes each batch up as the next revision of one episode of its own, with a claim that names the revision. */
function scriptedWorker(t) {
  t.mock.method(HistorianWorker.prototype, 'run', async (batch, recent) => {
    const own = recent.find(revision => revision.title === WRITTEN_UP);
    const before = own === undefined ? 0 : own.revision;
    return {
      proposals: [{ episodeId: own === undefined ? null : own.episodeId, expectedRevision: before, title: WRITTEN_UP, kind: 'discovery', status: 'ongoing',
        claims: [{ section: 'observation', basis: 'reported', text: `Summary number ${before + 1} about the gateway`, evidence: [batch.evidence[0].ref] }] }],
      metrics: { responseChars: 200, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v2', usage: null },
    };
  });
}
async function eventually(check, what) {
  const deadline = performance.now() + 5000;
  while (!await check()) { if (performance.now() > deadline) assert.fail(`did not happen: ${what}`); await new Promise(resolve => setTimeout(resolve, 10)); }
}
const errors = session => session.notices.filter(notice => notice.level === 'error');
/** The journal's latest revision number of its one episode, as the tool lists it; 0 without an episode. */
const listed = async session => { const list = await session.recall({ action: 'list' }); return list.total === 0 ? 0 : list.episodes[0].revision; };

test('the tool is hidden without a journal while Historian is off, and offered with a journal or with Historian on', async t => {
  const { agentDir, cwd } = place(t, false);
  const ports = watchedPorts(steppingClock(0)).ports;
  const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports });
  assert.equal(session.exposure(), 'hidden', 'off, and the project has no journal');
  await session.command('on');
  assert.equal(session.exposure(), 'direct', 'on');
  assert.deepEqual(await session.recall({ action: 'list' }), { total: 0, episodes: [], nextOffset: null });
  await session.command('off');
  assert.equal(session.exposure(), 'hidden', 'off again: the journal that capture created has no episode');
  // Another session of the project commits the first episode: this one offers the journal at its next reconciliation.
  const journal = journalOf(t, agentDir, cwd);
  const episode = journal.begin('another-session', 'First episode', ['a claim about the gateway']);
  await session.emit('turn_end');
  await eventually(() => session.exposure() === 'direct', 'the tool is offered once the journal has an episode');
  assert.deepEqual((await session.recall({ action: 'list' })).episodes.map(listing => session.ids.resolve('episode', listing.episodeId)), [episode.episodeId]);
  // A session that starts in a project with a journal is offered it, also while Historian is off.
  await session.shutdown();
  const later = await instance(t, { agentDir, cwd, sessionId: 'later', ports });
  assert.equal(later.exposure(), 'direct');
  assert.match(await later.status(), /^Historian OFF \(global\)\n/);
  assert.deepEqual(errors(session).concat(errors(later)), []);
});

test('a configuration that cannot be read decides nothing: the tool stays as it was offered', async t => {
  const { agentDir, cwd } = place(t, false);
  const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watchedPorts(steppingClock(0)).ports });
  await session.command('on');
  assert.equal(session.exposure(), 'direct');
  const preferences = join(agentDir, 'historian.json'), valid = readFileSync(preferences, 'utf8');
  writeFileSync(preferences, '{');
  await session.emit('turn_end');
  await eventually(() => errors(session).some(notice => /Invalid Historian defaults/.test(notice.message)), 'the Historian reports the configuration');
  assert.match(await session.status(), /^Historian ERROR: /);
  assert.equal(session.exposure(), 'direct', 'the journal of a session that was on is still offered');
  writeFileSync(preferences, valid);
  await session.command('off');
  assert.equal(session.exposure(), 'hidden');
});

test('a session reads the journal of its own project and nothing of another project', async t => {
  const { directory, agentDir, cwd } = place(t, false);
  const otherCwd = join(directory, 'other-project');
  mkdirSync(otherCwd);
  const mine = journalOf(t, agentDir, cwd), theirs = journalOf(t, agentDir, otherCwd);
  assert.notEqual(mine.directory, theirs.directory);
  const own = mine.begin('session-a', 'ALPHA episode', ['shared words in the ALPHA claim']);
  const foreign = theirs.begin('session-b', 'BETA episode', ['shared words in the BETA claim', 'a second BETA claim']);
  const sessions = [
    { cwd, sessionId: 'in-alpha', episode: own, other: foreign, word: 'ALPHA', texts: 2, absent: 'BETA', journal: mine },
    { cwd: otherCwd, sessionId: 'in-beta', episode: foreign, other: own, word: 'BETA', texts: 3, absent: 'ALPHA', journal: theirs },
  ];
  let previous;
  for (const { cwd: project, sessionId, episode, other, word, texts, absent, journal } of sessions) {
    const session = await instance(t, { agentDir, cwd: project, sessionId, ports: watchedPorts(steppingClock(0)).ports });
    const outputs = [];
    const call = async params => { const { text, details } = await session.call(params); outputs.push(text); return details; };
    const listed = await call({ action: 'list' });
    assert.deepEqual(listed.episodes.map(item => session.ids.resolve('episode', item.episodeId)), [episode.episodeId]);
    if (previous !== undefined) await assert.rejects(call({ action: 'read', episodeId: previous }), /NOT_FOUND/);
    previous = listed.episodes[0].episodeId;
    assert.equal((await call({ action: 'read', episodeId: episode.episodeId })).title, `${word} episode`);
    await assert.rejects(session.call({ action: 'read', episodeId: other.episodeId }), /read refused: this project's journal has no episode of that episodeId/);
    assert.equal(existsSync(journal.searchDirectory), false);
    for (const mode of ['words', 'literal']) {
      assert.equal((await call({ action: 'find', mode, query: absent })).total, 0, `${mode}: nothing of the other project is found`);
      assert.deepEqual((await call({ action: 'find', mode, query: 'shared words' })).hits.map(hit => hit.episodeId), [previous]);
      assert.equal((await call({ action: 'find', mode, query: word })).total, texts);
    }
    assert.equal(existsSync(journal.searchDirectory), true, 'the index it opened is the one beside its own journal');
    assert.ok(outputs.every(output => !output.includes(absent) && !output.includes(other.episodeId)), 'no answer holds text or an id of the other journal');
    assert.ok(outputs.every(output => output.startsWith(`${JOURNAL_INTERPRETATION}\n`)));
  }
});

test('no handler of the session, and neither list nor read, opens the index: the first find does, and the session closes it', async t => {
  const { agentDir, cwd } = place(t, true);
  scriptedWorker(t);
  const journal = journalOf(t, agentDir, cwd);
  journal.begin('an-earlier-session', 'An earlier episode', ['a claim about the cache']);
  const watch = watchedPorts(steppingClock(0));
  const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watch.ports });
  assert.equal(session.exposure(), 'direct');
  // Capture, a worker's commit and the reconciliations they need, started by the events of a turn.
  session.say('PRIVATE_SESSION_BODY of a turn');
  for (const event of ['turn_end', 'agent_settled', 'session_tree']) await session.emit(event);
  await eventually(async () => (await session.recall({ action: 'list' })).total === 2, 'the worker commits an episode');
  const list = await session.recall({ action: 'list', limit: 1 });
  await session.recall({ action: 'read', episodeId: list.episodes[0].episodeId });
  await session.status();
  assert.deepEqual(watch.openings, [], 'nothing opened the index');
  assert.equal(existsSync(journal.searchDirectory), false);
  assert.match(await session.status(), /\nRecall search index: not opened in this session \([^\n]+\/search\)\.$/);

  assert.equal((await session.recall({ action: 'find', query: 'gateway' })).total, 1);
  assert.equal((await session.recall({ action: 'find', mode: 'literal', query: 'cache' })).total, 1);
  assert.deepEqual(watch.openings, [journal.searchDirectory], 'the first find opened it, once');
  assert.match(await session.status(), /\nRecall search index: open \([^\n]+\/search\)\.$/);
  assert.equal(statSync(journal.searchDirectory).mode & 0o777, 0o700);

  await session.shutdown();
  assert.equal(watch.calls.close, 1, 'closed with the session');
  await session.start();
  await session.recall({ action: 'list' });
  assert.equal(watch.openings.length, 1, 'a new session opens nothing before its first find');
  assert.equal((await session.recall({ action: 'find', query: 'gateway' })).total, 1);
  assert.equal(watch.openings.length, 2);
  assert.deepEqual(errors(session), []);
});

test('with an index that throws at every call, capture, the worker\'s commit and the upload go on, list and read answer, find reads the journal, and the status names the failure once', async t => {
  const { directory, agentDir, cwd } = place(t, true);
  scriptedWorker(t);
  const received = [];
  const server = createServer(async (request, response) => {
    let payload = ''; for await (const chunk of request) payload += chunk;
    const parsed = JSON.parse(payload); received.push(parsed);
    response.end(JSON.stringify({ requestId: parsed.requestId, revision: parsed.expectedRevision + 1, sessionId: '00000000-0000-4000-8000-000000000001', jobId: '00000000-0000-4000-8000-000000000002' }));
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  t.after(() => new Promise(resolve => { server.closeAllConnections(); server.close(resolve); }));
  const token = join(directory, 'token'); writeFileSync(token, 'synthetic-secret-'.repeat(4), { mode: 0o600 });
  const watch = brokenPorts();
  const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watch.ports });
  await session.command(`chronicle configure http://127.0.0.1:${server.address().port} ${token}`);
  await session.command('chronicle on');
  assert.equal(session.exposure(), 'direct');

  /** A turn of the session, and what the Historian makes of it: the next revision, committed and delivered. */
  const turn = async revision => {
    session.say(`PRIVATE_SESSION_BODY of turn ${revision}`);
    await session.emit('turn_end');
    await eventually(async () => await listed(session) === revision, `revision ${revision} is committed`);
    await eventually(async () => { await session.emit('agent_settled'); return (await session.status()).includes(`acknowledged: ${revision};`); }, `revision ${revision} is delivered`);
    assert.equal(received.length, revision);
    assert.equal(JSON.parse(received.at(-1).files[0].content).episode.revision, revision);
  };
  await turn(1);
  assert.deepEqual(watch.openings, [], 'the Historian did not touch the index');

  for (const mode of ['words', 'literal']) {
    const found = await session.recall({ action: 'find', mode, query: 'gateway' });
    assert.deepEqual([found.total, found.unindexed, found.hits.map(hit => [hit.matched, hit.claim, hit.excerpt])], [1, 1, [['claim', 1, 'Summary number 1 about the gateway']]], mode);
  }
  assert.equal(watch.openings.length, 1, 'opened once, and not again after it failed');
  const list = await session.recall({ action: 'list' });
  assert.deepEqual([list.total, list.episodes[0].title, list.episodes[0].claims], [1, WRITTEN_UP, 1]);
  const read = await session.recall({ action: 'read', episodeId: list.episodes[0].episodeId });
  assert.match(read.text, /^Claim 1 of 1: observation \(reported\)\nSummary number 1 about the gateway\nEvidence references: 1\n- \S+, root, session root\n\n$/);

  // The Historian goes on as before: the next turn is captured, committed and delivered, and found.
  await turn(2);
  assert.equal((await session.recall({ action: 'find', query: 'summary number 2' })).total, 1);
  assert.equal((await session.recall({ action: 'find', query: 'summary number 1' })).total, 0, 'the revision before is not searched');
  const status = await session.status();
  assert.equal(status.split('SYNTHETIC_INDEX_FAILURE').length - 1, 1, 'the status names the failure once');
  assert.match(status, /\nRecall search index: failed \(Error: SYNTHETIC_INDEX_FAILURE at open\)\. find reads the journal itself; the index is derived data in [^\n]+\/search\.$/);
  assert.match(status, /^Historian ON \(global\)\n/);
  assert.match(status, /\nError: none\nMarkdown projection error: none\n/);
  assert.match(status, /failed attempts in a row: 0\n/);
  assert.match(status, /Chronicle error: none\n/);
  assert.deepEqual(errors(session), [], 'nothing was reported to the session');
  assert.ok(!JSON.stringify(received).includes('PRIVATE_SESSION_BODY') && !JSON.stringify([list, read]).includes('PRIVATE_SESSION_BODY'));
});

test('an index directory that the engine refuses as not private is such a failure, and is left as it is', async t => {
  const { agentDir, cwd } = place(t, false);
  const journal = journalOf(t, agentDir, cwd);
  const episode = journal.begin('session-a', 'An episode', ['a claim about the gateway']);
  mkdirSync(journal.searchDirectory); chmodSync(journal.searchDirectory, 0o755);
  const watch = watchedPorts(steppingClock(0));
  const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watch.ports });
  for (const mode of ['words', 'literal']) {
    const found = await session.recall({ action: 'find', mode, query: 'gateway' });
    assert.deepEqual([found.total, found.unindexed, found.hits.map(hit => session.ids.resolve('episode', hit.episodeId))], [1, 1, [episode.episodeId]], mode);
  }
  assert.equal((await session.recall({ action: 'read', episodeId: episode.episodeId })).claims, 1);
  const status = await session.status();
  assert.match(status, /\nRecall search index: failed \(IndexDirectoryNotPrivate: the search index directory is not private \(accessible-to-others\): [^\n]+\/search\)\. find reads the journal itself; /);
  assert.equal(status.split('IndexDirectoryNotPrivate').length - 1, 1);
  assert.equal(statSync(journal.searchDirectory).mode & 0o777, 0o755);
  assert.deepEqual(readdirSync(journal.searchDirectory), []);
  assert.equal(watch.openings.length, 1);
  assert.deepEqual(errors(session), []);
  assert.ok(!status.includes(EVIDENCE_BODY));
});

test('a journal that the session could not open is not opened for the tool: a call is refused with the reason', async t => {
  const { agentDir, cwd } = place(t, true);
  const journal = journalOf(t, agentDir, cwd);
  journal.begin('an-earlier-session', 'An earlier episode', ['a claim about the cache']);
  const opening = t.mock.method(JournalStore.prototype, 'interruptAttempts', () => { throw new Error('Synthetic storage failure at opening'); });
  const watch = watchedPorts(steppingClock(0));
  const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watch.ports });
  assert.match(await session.status(), /\nError: Synthetic storage failure at opening\n/);
  assert.equal(session.exposure(), 'direct', 'Historian is on');
  const opened = opening.mock.callCount();
  for (const params of [{ action: 'list' }, { action: 'read', episodeId: 'any' }, { action: 'find', query: 'cache' }]) {
    await assert.rejects(session.call(params), new RegExp(`^Error: ${JOURNAL_INTERPRETATION}\nthe project journal is not open in this session; the Historian's status reports why$`));
  }
  assert.equal(opening.mock.callCount(), opened, 'no call opened the journal');
  assert.deepEqual(watch.openings, []);
});
