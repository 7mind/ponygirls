// Records what the tool `session_recall` of this repository's session index answers to the calls of recall's adapter,
// in a Pi session with the index switched on, over session files written here and indexed by the extension's own
// worker. Run through tests/real/record.sh. No server takes part, and nothing outside the run's directory is read.
import assert from 'node:assert/strict';
import { chmodSync, mkdirSync, writeFileSync } from 'node:fs';
import { delimiter, join } from 'node:path';
import { SESSIONS, SESSIONS_TOOL } from '../../src/sessions.ts';
import { BEHIND_QUERY, SESSIONS_CASES, verifyBehind, verifySessions } from '../sessions-cases.mjs';
import { LONG, SAID, TOLD, TWIN, TWIN_SAID, TWIN_TOLD, overwrite, switchOn, toolResult, writeFixtureSessions, writeSession } from '../sessions-files.mjs';
import { FIXTURES, checkoutIdentity, finish, piSession, scratch, until } from './support.mjs';

/** Where the extension is loaded from, as a fixture names it: the source of this checkout. */
const EXTENSION = 'nix/pkg/pi-extensions/ponygirls-session-index';
/** The session files that keep a worker reading for a while, and the size of each: 24 files of about 4 MB. */
const BULK_FILES = 24, BULK_RESULTS = 2_000, BULK_RESULT = `bulk ${'lorem ipsum dolor sit amet '.repeat(74)}`;

/** Waits until the index of the session's agent directory is built and has read `files` session files, all of them whole. */
const indexed = (session, files) => until(`the index has read ${files} session files`, async () => {
  const { outcome } = await session.timed(SESSIONS_TOOL, { action: 'list', scope: 'all', limit: 1 });
  if (outcome.isError) return null;
  const { total, state } = outcome.details;
  return total === files && state.built && state.unread.files === 0 && state.activityMissing.files === 0 && state.activityToRemove === 0 && state.retired === 0 ? true : null;
});

try {
  // The session that asks, with the nine session files of the fixture in its agent directory. Its own file is kept
  // outside that directory, so that the index holds the fixture and nothing else.
  let paths;
  const session = await piSession({ extensions: ['ponygirls-session-index'], prepare: (agentDir, cwd) => {
    paths = writeFixtureSessions(agentDir, cwd, join(agentDir, '..', 'other-project'));
    switchOn(agentDir);
  } });
  const files = Object.keys(paths).length;
  await indexed(session, files);
  // A line of each of two long sessions changes in place, where the worker does not look again: what the index holds of it
  // can no longer be read back.
  overwrite(paths[LONG], TOLD, SAID);
  overwrite(paths[TWIN], TWIN_TOLD, TWIN_SAID);

  // A `git` that never answers, for the one case of a question that does not end: a question asks Git for the
  // project of the working directory, in a process of its own that the tool ends at its bound.
  const slow = scratch('slow-git');
  writeFileSync(join(slow, 'git'), '#!/bin/sh\nexec sleep 60\n'); chmodSync(join(slow, 'git'), 0o755);
  const path = process.env.PATH;

  const cases = [];
  for (const { name, query, direct, slowGit } of SESSIONS_CASES) {
    const plan = direct === undefined ? SESSIONS.plan(query, []) : { kind: 'call', call: direct };
    assert.equal(plan.kind, 'call', `${name}: the adapter plans a call`);
    let answered = null;
    if (slowGit === true) {
      process.env.PATH = `${slow}${delimiter}${path}`;
      try { answered = await session.timed(plan.call.tool, plan.call.args); } finally { process.env.PATH = path; }
    } else answered = await session.timed(plan.call.tool, plan.call.args);
    const { outcome, ms } = answered;
    const reading = SESSIONS.read(outcome, query);
    const reads = [];
    // A hit without a read line has no read to record.
    if (reading.kind === 'hits') for (const hit of reading.hits) reads.push(hit.read === null ? null : { call: hit.read, outcome: await session.call(hit.read.tool, hit.read.args) });
    cases.push({ name, query, call: plan.call, outcome, ms, reads });
  }
  verifySessions(cases);
  const answer = await session.recall({ query: 'kestrel gateway', sources: ['sessions'], limit: 2 });

  // A session whose own file the index reads: once the worker has read the call below, the session itself matches it.
  const own = await piSession({ extensions: ['ponygirls-session-index'], sessionsIn: (_directory, agentDir) => join(agentDir, 'sessions', '--own--'), prepare: agentDir => {
    mkdirSync(join(agentDir, 'sessions', '--own--'), { recursive: true });
    switchOn(agentDir);
  } });
  const ownQuery = { query: 'zephyrine manifest', mode: 'words', scope: 'project', project: SESSIONS_CASES[0].query.project, after: null, before: null, limit: 10 };
  const ownCall = SESSIONS.plan(ownQuery, []).call;
  const ownOutcome = await until('the session finds its own earlier call', async () => {
    const outcome = await own.call(ownCall.tool, ownCall.args);
    return !outcome.isError && outcome.details.hits.some(hit => hit.session.own) ? outcome : null;
  });

  // A session whose worker has much to read: a question asked meanwhile is answered from what the index has read,
  // and says what it has not.
  const reading = await piSession({ extensions: ['ponygirls-session-index'], prepare: (agentDir, cwd) => {
    writeFixtureSessions(agentDir, cwd, join(agentDir, '..', 'other-project'));
    for (let file = 0; file < BULK_FILES; file++) {
      writeSession(agentDir, { id: `bulk-${file}`, cwd, started: `2026-10-01T09:00:${String(file).padStart(2, '0')}.000Z`, parts: Array.from({ length: BULK_RESULTS }, (_unused, at) => toolResult(`${BULK_RESULT}${file}-${at}`)) });
    }
    switchOn(agentDir);
  } });
  const behindCall = SESSIONS.plan(BEHIND_QUERY, []).call;
  const behind = await until('a question finds the index behind', async () => {
    const { outcome, ms } = await reading.timed(behindCall.tool, behindCall.args);
    return !outcome.isError && outcome.details.state.unread.files > 0 ? { query: BEHIND_QUERY, call: behindCall, outcome, ms } : null;
  });
  verifyBehind(behind);

  // A session with the index switched off: its tool is registered and hidden, and recall does not call it.
  const off = await piSession({ extensions: ['ponygirls-session-index'], prepare: () => null });
  const hidden = { registered: off.exposed(SESSIONS.tools), answer: await off.recall({ query: 'kestrel gateway', sources: ['sessions'] }) };
  assert.deepEqual(off.seen.filter(call => call.tool === SESSIONS_TOOL), [], 'no call of the hidden tool');

  const fixture = { service: 'sessions', recorded: { ...checkoutIdentity(), at: new Date().toISOString(), extension: EXTENSION, by: 'tests/real/sessions.mjs' },
    cases, behind, own: { query: ownQuery, call: ownCall, outcome: ownOutcome }, hidden };
  writeFileSync(join(FIXTURES, 'sessions.json'), `${JSON.stringify(fixture, null, 1)}\n`);
  console.log(answer);
  console.log(hidden.answer);
  console.log(cases.map(each => `${each.ms} ms: ${each.name}`).join('\n'));
  console.log(`${behind.ms} ms: an index that is behind`);
  for (const each of [session, own, reading, off]) assert.deepEqual(each.errors, []);
} finally {
  await finish();
}
