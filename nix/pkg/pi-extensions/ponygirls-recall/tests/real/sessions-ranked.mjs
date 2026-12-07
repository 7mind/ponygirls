// Records what the tool `session_recall` of this repository's session index answers in its mode hybrid to the calls
// of recall's adapter: a ranking by meaning and by words together, with the scripted embedding service of the session
// index's own tests in the account's search settings. Run through tests/real/record.sh. Nothing outside the run's
// directory is read, and the embedding service is one of this process.
import assert from 'node:assert/strict';
import { writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { scriptedService, writeSettings } from '../../../ponygirls-session-index/tests/meaning-support.ts';
import { SESSIONS, SESSIONS_TOOL } from '../../src/sessions.ts';
import { BY_MEANING, RANKED_CASES, verifyRanked, verifyRankedCases, verifyRankedRefusals } from '../ranked-cases.mjs';
import { ASKING_PROJECT } from '../sessions-cases.mjs';
import { switchOn, user, writeFixtureSessions, writeMeaningSessions, writeSession } from '../sessions-files.mjs';
import { FIXTURES, checkoutIdentity, finish, piSession, until } from './support.mjs';

const EXTENSION = 'nix/pkg/pi-extensions/ponygirls-session-index';
/** How long the scripted service takes for a request to embed documents while a state between two of the worker's steps is to be seen. */
const SLOW_DOCUMENTS_MS = 8_000;
/** How many sessions are written to catch a state between two saves of the graph, and how long each is waited for. */
const LATER_FILES = 5, LATER_FILE_MS = 25_000;
const asked = (text, overrides = {}) => ({ query: text, mode: 'hybrid', scope: 'project', project: ASKING_PROJECT, after: null, before: null, limit: 10, ...overrides });
const callOf = query => SESSIONS.plan(query, []).call;
/** One call of the tool with every read of its hits: what a fixture holds of it. */
async function recorded(session, query, call = callOf(query)) {
  const { outcome, ms } = await session.timed(call.tool, call.args);
  const reading = SESSIONS.read(outcome, query);
  const reads = [];
  if (reading.kind === 'hits') for (const hit of reading.hits) reads.push(hit.read === null ? null : { call: hit.read, outcome: await session.call(hit.read.tool, hit.read.args) });
  return { query, call, outcome, ms, reads };
}
/** Asks by meaning until the answer is a ranking that `holds`, and gives that record. */
const rankedWhen = (session, what, holds, query = asked(BY_MEANING)) => until(what, async () => {
  const record = await recorded(session, query);
  return !record.outcome.isError && record.outcome.details.kind === 'ranked' && holds(record.outcome.details) ? record : null;
});

const services = [];
try {
  // The session that asks, with the fixture's sessions and two that mean the question; the service embeds what the worker asks.
  const service = await scriptedService(); services.push(service);
  const session = await piSession({ extensions: ['ponygirls-session-index'], prepare: (agentDir, cwd) => {
    writeFixtureSessions(agentDir, cwd, join(agentDir, '..', 'other-project'));
    writeMeaningSessions(agentDir, cwd, join(agentDir, '..', 'other-project'));
    switchOn(agentDir);
    writeSettings(agentDir, service);
  } });
  const whole = details => details.state.built && details.state.unread.files === 0 && details.embedding.complete && details.notRanked === 0;
  await rankedWhen(session, 'the conversation is embedded and its graph is saved', details => whole(details) && details.sessions >= 8);

  const cases = [];
  for (const { name, query, direct } of RANKED_CASES) cases.push({ name, ...(await recorded(session, query, direct === undefined ? callOf(query) : direct)) });
  verifyRankedCases(cases);
  const answer = await session.recall({ query: BY_MEANING, mode: 'hybrid', sources: ['sessions'], limit: 2 });

  // A page beyond the ranking, asked with the view that the first page gave: the tool's refusal.
  const first = cases[0].outcome.details;
  const beyondCall = { tool: SESSIONS_TOOL, args: { action: 'find', query: BY_MEANING, mode: 'hybrid', scope: 'project', offset: first.sessions + 50, view: first.view, limit: 10 } };
  const refusals = {};
  refusals['a page beyond the ranking'] = await recorded(session, asked(BY_MEANING), beyondCall);

  // The service is slow with documents: a session written now is without vectors for a while, which the answer says
  // from the worker's record; then its passages have vectors that the saved graph does not hold until it is saved again.
  service.coming = each => each.kind === 'documents' ? new Promise(resolve => setTimeout(resolve, SLOW_DOCUMENTS_MS)) : undefined;
  writeSession(session.agentDir, { id: 'written-later', cwd: session.cwd, started: '2026-12-07T09:00:00.000Z', parts: [user('A later note about the golf course and the hotel.')] });
  const incomplete = await rankedWhen(session, 'the embedding of the conversation is not complete', details => !details.embedding.complete);
  verifyRanked(incomplete, incomplete.query);
  // The worker saves its graph a minute after the last save at the earliest: the vectors of a session that is embedded
  // just after a save are not in the saved graph for a while. Sessions are written one after another until an answer says so.
  let notRanked = null;
  for (let file = 0; file < LATER_FILES && notRanked === null; file++) {
    writeSession(session.agentDir, { id: `written-later-${file}`, cwd: session.cwd, started: `2026-12-07T10:00:0${file}.000Z`, parts: [user(`Note ${file} about the golf course and the hotel.`)] });
    const deadline = performance.now() + LATER_FILE_MS;
    while (notRanked === null && performance.now() < deadline) {
      const record = await recorded(session, asked(BY_MEANING));
      if (!record.outcome.isError && record.outcome.details.kind === 'ranked' && record.outcome.details.notRanked > 0) notRanked = record;
      else await new Promise(resolve => setTimeout(resolve, 200));
    }
  }
  assert.ok(notRanked !== null, 'an answer with vectors that the saved graph lacks');
  verifyRanked(notRanked, notRanked.query);
  service.coming = () => {};

  // The service fails: the query cannot be embedded, and the mode is not answered in another.
  service.failing = 503;
  refusals['a service that fails'] = await recorded(session, asked(BY_MEANING));
  service.failing = null;
  // The service serves another model than the one the vectors are of.
  service.revision = 'r2';
  refusals['another model'] = await until('the tool refuses the ranking under another model', async () => {
    const record = await recorded(session, asked('the applause of the estuary'));
    return record.outcome.isError ? record : null;
  });

  // A session whose account names no embedding service.
  const bare = await piSession({ extensions: ['ponygirls-session-index'], prepare: (agentDir, cwd) => { writeMeaningSessions(agentDir, cwd, join(agentDir, '..', 'other-project')); switchOn(agentDir); } });
  refusals['no embedding service'] = await recorded(bare, asked(BY_MEANING));
  const refusedAnswer = await bare.recall({ query: BY_MEANING, mode: 'hybrid', sources: ['sessions'] });

  // A session whose service never answers a request for documents: nothing is embedded, and there is nothing to rank with.
  const silent = await scriptedService(); services.push(silent);
  silent.coming = each => each.kind === 'documents' ? new Promise(() => {}) : undefined;
  const waiting = await piSession({ extensions: ['ponygirls-session-index'], prepare: (agentDir, cwd) => { writeMeaningSessions(agentDir, cwd, join(agentDir, '..', 'other-project')); switchOn(agentDir); writeSettings(agentDir, silent); } });
  refusals['nothing embedded yet'] = await until('the index has read the sessions and has no vector', async () => {
    const listed = await waiting.timed(SESSIONS_TOOL, { action: 'list', scope: 'all', limit: 1 });
    if (listed.outcome.isError || listed.outcome.details.total !== 2 || listed.outcome.details.state.unread.files !== 0) return null;
    const record = await recorded(waiting, asked(BY_MEANING));
    return record.outcome.isError ? record : null;
  });

  const ordered = Object.fromEntries(['no embedding service', 'nothing embedded yet', 'a service that fails', 'another model', 'a page beyond the ranking'].map(name => [name, refusals[name]]));
  verifyRankedRefusals(ordered);
  const fixture = { service: 'sessions-ranked', recorded: { ...checkoutIdentity(), at: new Date().toISOString(), extension: EXTENSION, by: 'tests/real/sessions-ranked.mjs' }, cases, incomplete, notRanked, refusals: ordered };
  writeFileSync(join(FIXTURES, 'sessions-ranked.json'), `${JSON.stringify(fixture, null, 1)}\n`);
  console.log(answer);
  console.log(refusedAnswer);
  for (const [name, each] of Object.entries(ordered)) console.log(`${name}: ${each.outcome.text.split('\n').slice(1).join(' ').slice(0, 300)}`);
  console.log(`incomplete: ${JSON.stringify(incomplete.outcome.details.embedding)}; not ranked: ${notRanked.outcome.details.notRanked}`);
  for (const each of [session, bare, waiting]) assert.deepEqual(each.errors, []);
} finally {
  for (const each of services) await each.close();
  await finish();
}
