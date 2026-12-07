// Records what the tool `session_recall` of this repository's session index answers in its mode hybrid to the calls
// of recall's adapter: a ranking by meaning and by words together, with the scripted embedding service of the session
// index's own tests in the account's search settings. Run through tests/real/record.sh. Nothing outside the run's
// directory is read, and the embedding service is one of this process.
import assert from 'node:assert/strict';
import { writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { scriptedService, writeSettings } from '../../../ponygirls-session-index/tests/meaning-support.ts';
import { SESSIONS, SESSIONS_TOOL } from '../../src/sessions.ts';
import { BY_MEANING, RANKED_CASES, RANKED_REFUSALS, verifyRanked, verifyRankedCases, verifyRankedRefusals } from '../ranked-cases.mjs';
import { ASKING_PROJECT } from '../sessions-cases.mjs';
import { overwrite, switchOn, user, writeFixtureSessions, writeMeaningSessions, writeSession } from '../sessions-files.mjs';
import { FIXTURES, checkoutIdentity, finish, piSession, until } from './support.mjs';

const EXTENSION = 'nix/pkg/pi-extensions/ponygirls-session-index';
/** The messages of the session that is written while the service holds its answers back, each with a word of its own that is written over to change its line. */
const LATER_MESSAGES = 60;
const marker = index => `mark-${String(index).padStart(2, '0')}`;
/** The messages of the session that outruns the saved graph: more than the 4,096 vectors a question ranks exactly beside it, and the 1,024 after which a graph is saved. */
const MANY_MESSAGES = 6_400;
const asked = (text, overrides = {}) => ({ query: text, mode: 'hybrid', scope: 'project', project: ASKING_PROJECT, after: null, before: null, limit: 10, ...overrides });
const callOf = query => SESSIONS.plan(query, []).call;
/** Every read of the hits of an outcome: with the outcome, what a fixture holds of one call. */
async function withReads(session, query, call, { outcome, ms }) {
  const reading = SESSIONS.read(outcome, query);
  const reads = [];
  if (reading.kind === 'hits') for (const hit of reading.hits) reads.push(hit.read === null ? null : { call: hit.read, outcome: await session.call(hit.read.tool, hit.read.args) });
  return { query, call, outcome, ms, reads };
}
/** One call of the tool with every read of its hits. */
const recorded = async (session, query, call = callOf(query)) => withReads(session, query, call, await session.timed(call.tool, call.args));
/** Asks by meaning until the answer is a ranking that `holds`, and gives that answer's record. */
const rankedWhen = async (session, what, holds, query = asked(BY_MEANING)) => {
  const call = callOf(query);
  const answer = await until(what, async () => {
    const timed = await session.timed(call.tool, call.args);
    return !timed.outcome.isError && timed.outcome.details.kind === 'ranked' && holds(timed.outcome.details) ? timed : null;
  });
  return withReads(session, query, call, answer);
};
/** Asks until the tool refuses with the reason that is expected under `name`, and gives that record. */
const refusedWhen = (session, name, ready = async () => true) => until(`the refusal: ${name}`, async () => {
  if (!(await ready())) return null;
  const record = await recorded(session, asked(BY_MEANING));
  const reading = SESSIONS.read(record.outcome, record.query);
  return reading.kind === 'failed' && RANKED_REFUSALS[name].test(reading.reason) ? record : null;
});
/** Whether the index of a session has read `files` session files whole. */
const hasRead = async (session, files) => {
  const listed = await session.timed(SESSIONS_TOOL, { action: 'list', scope: 'all', limit: 1 });
  return !listed.outcome.isError && listed.outcome.details.total === files && listed.outcome.details.state.unread.files === 0;
};
const NEVER = new Promise(() => {});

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
  // A page that no ranking has: an offset of the most passages a ranking holds, which the tool refuses before it asks anything.
  refusals['a page beyond every ranking'] = await recorded(session, asked(BY_MEANING), { tool: SESSIONS_TOOL, args: { ...beyondCall.args, offset: first.window } });

  // The service holds back what it is asked to embed of documents, and a session of sixty long messages is written.
  // The worker reads it and asks for the vectors of its first passages: the answer says that the conversation is not
  // all embedded. Then a line of a later passage is changed in place, between the two ends of the file that the worker
  // compares, and the service answers again: that passage's text can no longer be read from the file, so that it gets no
  // vector, and the worker's record is complete with one passage that cannot be embedded.
  let release = () => {};
  const held = new Promise(resolve => { release = resolve; });
  service.coming = each => each.kind === 'documents' ? held : undefined;
  const later = index => `Later note ${index}, ${marker(index)}: copied the tide tables of the week into the harbour log, each row with its height and its hour, and the keeper signed the page before the evening watch began.`;
  const laterPath = writeSession(session.agentDir, { id: 'written-later', cwd: session.cwd, started: '2026-12-07T09:00:00.000Z', parts: Array.from({ length: LATER_MESSAGES }, (_unused, index) => user(later(index))) });
  const askedOfLater = () => service.asked.filter(each => each.kind === 'documents').flatMap(each => each.texts).filter(text => text.includes('Later note '));
  await until('the worker asks for the vectors of the later session', async () => askedOfLater().length > 0 ? true : null);
  const incomplete = await rankedWhen(session, 'the embedding of the conversation is not complete', details => !details.embedding.complete);
  verifyRanked(incomplete, incomplete.query);
  // A passage that the worker has not asked for yet, and that is in neither end of the file.
  const requested = askedOfLater();
  const changed = Array.from({ length: LATER_MESSAGES }, (_unused, index) => index).find(index => index >= LATER_MESSAGES / 3 && index < 2 * LATER_MESSAGES / 3 && !requested.some(text => text.includes(marker(index))));
  assert.ok(changed !== undefined, 'a passage of the middle of the file is not asked for yet');
  overwrite(laterPath, marker(changed), marker(changed).replace('mark', 'gone'));
  service.coming = () => {};
  release();
  const unembeddable = await rankedWhen(session, 'the embedding is complete with a passage that cannot be embedded', details => details.embedding.complete && details.embedding.unembedded > 0);
  verifyRanked(unembeddable, unembeddable.query);

  // A session of thousands of short messages. The worker saves its graph a minute after the last save at the earliest,
  // and a question ranks exactly the first 4,096 vectors that the saved graph does not hold: while more than those
  // are unsaved, the answer says how many passages with a vector it ranked without.
  writeSession(session.agentDir, { id: 'many-tallies', cwd: session.cwd, started: '2026-12-07T10:00:00.000Z', parts: Array.from({ length: MANY_MESSAGES }, (_unused, index) => user(`Tally ${index} of the ledger was checked against the quay book.`)) });
  const notRanked = await rankedWhen(session, 'more vectors than a question ranks exactly are not in the saved graph', details => details.notRanked > 0);
  verifyRanked(notRanked, notRanked.query);

  // The service fails: the query cannot be embedded, and the mode is not answered in another.
  service.failing = 503;
  refusals['a service that fails'] = await recorded(session, asked(BY_MEANING));
  service.failing = null;
  // The service does not answer a query: the tool gives up within the time of a question.
  service.coming = each => each.kind === 'query' ? NEVER : undefined;
  refusals['a late service'] = await recorded(session, asked(BY_MEANING));
  service.coming = () => {};
  // The service serves another model than the one the vectors are of.
  service.revision = 'r2';
  refusals['another model'] = await refusedWhen(session, 'another model');

  // A session whose account names no embedding service.
  const bare = await piSession({ extensions: ['ponygirls-session-index'], prepare: (agentDir, cwd) => { writeMeaningSessions(agentDir, cwd, join(agentDir, '..', 'other-project')); switchOn(agentDir); } });
  refusals['no embedding service'] = await recorded(bare, asked(BY_MEANING));
  const refusedAnswer = await bare.recall({ query: BY_MEANING, mode: 'hybrid', sources: ['sessions'] });

  // A session whose service does not say which model it is: the worker has adopted none, and nothing is embedded.
  const mute = await scriptedService(); services.push(mute);
  mute.coming = each => each.kind === 'manifest' ? NEVER : undefined;
  const unadopted = await piSession({ extensions: ['ponygirls-session-index'], prepare: (agentDir, cwd) => { writeMeaningSessions(agentDir, cwd, join(agentDir, '..', 'other-project')); switchOn(agentDir); writeSettings(agentDir, mute); } });
  refusals['nothing embedded yet'] = await refusedWhen(unadopted, 'nothing embedded yet', () => hasRead(unadopted, 2));

  // A session whose service never answers a request for documents: a model is adopted, and no graph of vectors is saved.
  const silent = await scriptedService(); services.push(silent);
  silent.coming = each => each.kind === 'documents' ? NEVER : undefined;
  const waiting = await piSession({ extensions: ['ponygirls-session-index'], prepare: (agentDir, cwd) => { writeMeaningSessions(agentDir, cwd, join(agentDir, '..', 'other-project')); switchOn(agentDir); writeSettings(agentDir, silent); } });
  refusals['no graph saved yet'] = await refusedWhen(waiting, 'no graph saved yet', () => hasRead(waiting, 2));

  const ordered = Object.fromEntries(Object.keys(RANKED_REFUSALS).map(name => [name, refusals[name]]));
  verifyRankedRefusals(ordered);
  const fixture = { service: 'sessions-ranked', recorded: { ...checkoutIdentity(), at: new Date().toISOString(), extension: EXTENSION, by: 'tests/real/sessions-ranked.mjs' }, cases, incomplete, unembeddable, notRanked, refusals: ordered };
  writeFileSync(join(FIXTURES, 'sessions-ranked.json'), `${JSON.stringify(fixture, null, 1)}\n`);
  console.log(answer);
  console.log(refusedAnswer);
  for (const [name, each] of Object.entries(ordered)) console.log(`${name}: ${each.outcome.text.split('\n').slice(1).join(' ').slice(0, 300)}`);
  console.log(`incomplete: ${JSON.stringify(incomplete.outcome.details.embedding)}; cannot be embedded: ${JSON.stringify(unembeddable.outcome.details.embedding)}; not ranked: ${notRanked.outcome.details.notRanked} with ${JSON.stringify(notRanked.outcome.details.embedding)}`);
  for (const each of [session, bare, unadopted, waiting]) assert.deepEqual(each.errors, []);
} finally {
  for (const each of services) await each.close();
  await finish();
}
