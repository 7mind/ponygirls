// The cases of the session index as a source and what each must come to: used by the recording script
// tests/real/sessions.mjs, which puts these questions to the real tool `session_recall` in a session of Pi and fails
// when an answer no longer reads as expected, and by the check, which reads the recorded answers.
import assert from 'node:assert/strict';
import { SESSIONS, SESSIONS_LONGEST_QUERY, SESSIONS_LONGEST_WORD_BYTES, SESSIONS_TOOL } from '../src/sessions.ts';
import { DRAIN, LEDGER, LIGHTHOUSE, LOGS, LONG, LONG_ID, PALETTE, ROLLOUT, ROLLOUT_NAME, TWIN } from './sessions-files.mjs';

/** The project of the asking session as recall names it: the tool takes none of it, and asks Git itself. */
export const ASKING_PROJECT = { directory: '/fixture/project', repository: { kind: 'named', name: 'project', root: '/fixture/project' } };
const query = (text, mode, overrides = {}) => ({ query: text, mode, scope: 'project', project: ASKING_PROJECT, after: null, before: null, limit: 10, ...overrides });
const find = (text, mode, more = {}) => ({ tool: SESSIONS_TOOL, args: { action: 'find', query: text, mode, scope: 'project', ...more, limit: 10 } });
/** A text of exactly `units` UTF-16 units made of one word again and again. */
const wordsOf = units => 'kestrel '.repeat(Math.ceil(units / 8)).slice(0, units);

/**
 * A case is the call the adapter plans for a query; with `direct`, a call the adapter does not make, put to the tool
 * to record how it answers what recall does not send. `slowGit`: the question's own call of Git is made to take longer
 * than the tool gives a question, which the tool then ends.
 */
export const SESSIONS_CASES = [
  { name: 'words, the project', query: query('kestrel gateway', 'words') },
  { name: 'words, every project', query: query('kestrel gateway', 'words', { scope: 'all' }) },
  { name: 'words, one hit asked for', query: query('kestrel gateway', 'words', { limit: 1 }) },
  { name: 'words, no hit', query: query('zeppelin', 'words') },
  { name: 'words, from a date on', query: query('kestrel gateway', 'words', { after: '2026-12-01' }) },
  { name: 'words, before an instant', query: query('kestrel gateway', 'words', { before: '2026-11-25T12:00:00Z' }) },
  { name: 'words, between two instants, every project', query: query('kestrel gateway', 'words', { scope: 'all', after: '2026-11-25T12:00:00Z', before: '2026-12-02T10:00:00+01:00' }) },
  { name: 'words, quotes and a minus', query: query('"kestrel gateway" -restarted', 'words') },
  { name: 'literal, in the conversation', query: query('kestrel gateway was restarted', 'literal') },
  { name: 'literal, in the activity only', query: query('status kestrel-gateway', 'literal') },
  { name: 'literal, counted at least, with a hit', query: query('harbour light', 'literal') },
  { name: 'literal, counted at least, without a hit', query: query('harbour light was told', 'literal') },
  { name: 'literal, an exact count beside a candidate that cannot be read', query: query('beacon lamp', 'literal') },
  { name: 'words, a passage that can no longer be read', query: query('harbour light told', 'words') },
  { name: 'words, a session whose id has 129 characters', query: query('lantern room swept', 'words') },
  { name: 'words, the longest query', query: query(wordsOf(SESSIONS_LONGEST_QUERY), 'words') },
  { name: 'words, the longest word', query: query('k'.repeat(SESSIONS_LONGEST_WORD_BYTES), 'words') },
  { name: 'words, the longest word in lower case', query: query('Ⱥ'.repeat(85), 'words') },
  { name: 'literal, the shortest text', query: query('kes', 'literal') },
  { name: 'literal, the longest text', query: query(wordsOf(SESSIONS_LONGEST_QUERY), 'literal') },
  { name: 'a refused query: words beyond the longest', query: query(wordsOf(SESSIONS_LONGEST_QUERY + 1), 'words'), direct: find(wordsOf(SESSIONS_LONGEST_QUERY + 1), 'words') },
  { name: 'a refused query: a word beyond the longest', query: query('k'.repeat(SESSIONS_LONGEST_WORD_BYTES + 1), 'words'), direct: find('k'.repeat(SESSIONS_LONGEST_WORD_BYTES + 1), 'words') },
  // A word is asked in lower case: 86 of U+023A are 172 bytes as written and 258 in lower case, 85 are 255.
  { name: 'a refused query: a word beyond the longest in lower case', query: query('Ⱥ'.repeat(86), 'words'), direct: find('Ⱥ'.repeat(86), 'words') },
  { name: 'a refused query: no word', query: query('... --- !!!', 'words'), direct: find('... --- !!!', 'words') },
  { name: 'a refused query: a literal of two characters', query: query('😀k', 'literal'), direct: find('😀k', 'literal') },
  { name: 'a refused query: a literal beyond the longest', query: query(wordsOf(SESSIONS_LONGEST_QUERY + 1), 'literal'), direct: find(wordsOf(SESSIONS_LONGEST_QUERY + 1), 'literal') },
  { name: 'a refused query: a literal with half of a character pair', query: query('kes\ud83d', 'literal'), direct: find('kes\ud83d', 'literal') },
  { name: 'a question ended at the bound of the tool', query: query('kestrel gateway', 'words'), slowGit: true },
];
/** The question that is asked of an index while its worker still reads the session files it has found. */
export const BEHIND_QUERY = query('kestrel gateway', 'words');
const byName = (cases, name) => { const found = cases.find(each => each.name === name); assert.ok(found !== undefined, `the case "${name}" is recorded`); return found; };
const sessionOf = hit => /^session (\S+?)[ :]/.exec(hit.what)[1];
const sessionsOf = reading => reading.hits.map(sessionOf);
const oneLine = text => text.replace(/\s+/g, ' ').trim();
const refusals = {
  'a refused query: words beyond the longest': 'Not answered: the query is longer than 1024 characters.',
  'a refused query: a word beyond the longest': 'Not answered: a word of the query is longer than 255 bytes.',
  'a refused query: a word beyond the longest in lower case': 'Not answered: a word of the query is longer than 255 bytes.',
  'a refused query: no word': 'Not answered: the query has no word: a word is a run of letters or digits.',
  'a refused query: a literal of two characters': 'Not answered: an exact text must have at least three characters and at most 1,024, and no half of a character pair.',
  'a refused query: a literal beyond the longest': 'Not answered: an exact text must have at least three characters and at most 1,024, and no half of a character pair.',
  'a refused query: a literal with half of a character pair': 'Not answered: an exact text must have at least three characters and at most 1,024, and no half of a character pair.',
};

/** What the recorded cases must hold; returns the readings by case name. */
export function verifySessions(cases) {
  assert.deepEqual(cases.map(each => each.name), SESSIONS_CASES.map(each => each.name), 'the recorded cases are the cases of today');
  const readings = new Map();
  for (const { name, query: asked, direct } of SESSIONS_CASES) {
    const recorded = byName(cases, name);
    assert.deepEqual(recorded.query, asked, name);
    const plan = SESSIONS.plan(asked, []);
    if (direct === undefined) {
      assert.equal(plan.kind, 'call', `${name}: ${JSON.stringify(plan)}`);
      assert.deepEqual(recorded.call, plan.call, `${name}: the recorded call is the call the adapter plans`);
    } else {
      // What the tool refuses is what the adapter does not send.
      assert.equal(plan.kind, 'not-applicable', `${name}: the adapter plans no call`);
      assert.deepEqual(recorded.call, direct, `${name}: the recorded call is the one put to the tool directly`);
    }
    assert.ok(Number.isInteger(recorded.ms) && recorded.ms >= 0, `${name}: how long the call took`);
    const reading = SESSIONS.read(recorded.outcome, asked);
    readings.set(name, reading);
    if (reading.kind !== 'hits') { assert.deepEqual(recorded.reads, [], name); continue; }
    assert.equal(recorded.reads.length, reading.hits.length, `${name}: one read a hit`);
    reading.hits.forEach((hit, index) => {
      const read = recorded.reads[index];
      // A hit without a read line has no read to record.
      if (hit.read === null) { assert.equal(read, null, `${name}: hit ${index + 1} has no read call`); return; }
      assert.deepEqual(read.call, hit.read, `${name}: the read call of hit ${index + 1}`);
      assert.deepEqual([read.call.tool, Object.keys(read.call.args), read.call.args.action], [SESSIONS_TOOL, ['action', 'session', 'place'], 'read']);
      assert.equal(read.outcome.isError, false, `${name}: the read of hit ${index + 1} was answered: ${read.outcome.text}`);
      // The read gives that session, and marks the passage of the hit: the part that holds the excerpt.
      const shown = read.outcome.details;
      assert.deepEqual([shown.kind, shown.session.session, shown.passageGone], ['read', hit.read.args.session, false], `${name}: hit ${index + 1}`);
      const marked = shown.entries.flatMap(entry => entry.parts).filter(part => part.asked);
      assert.equal(marked.length, 1, `${name}: one part is marked as the passage asked for`);
      assert.ok(hit.excerpt !== null && oneLine(marked[0].text).includes(oneLine(hit.excerpt)), `${name}: the marked part holds the excerpt of hit ${index + 1}`);
    });
  }
  const hits = name => { const reading = readings.get(name); assert.equal(reading.kind, 'hits', `${name}: ${JSON.stringify(reading)}`); return reading; };
  const plan = name => byName(cases, name).call;

  assert.deepEqual(plan('words, the project'), { tool: SESSIONS_TOOL, args: { action: 'find', query: 'kestrel gateway', mode: 'words', scope: 'project', limit: 10 } });
  assert.deepEqual(plan('words, between two instants, every project').args, { action: 'find', query: 'kestrel gateway', mode: 'words', scope: 'all', after: '2026-11-25T12:00:00Z', before: '2026-12-02T10:00:00+01:00', limit: 10 }, 'the dates as they were written');
  assert.equal(plan('literal, in the conversation').args.mode, 'literal');

  // By words: the sessions of the project that match in what was said, then the one that matches in a tool call and its result only.
  const project = hits('words, the project');
  assert.deepEqual([project.total, project.partial, project.mode], [4, null, undefined], 'a count of sessions, exact, and an answer that is whole');
  assert.deepEqual(sessionsOf(project).slice(0, 3).sort(), [DRAIN, LOGS, ROLLOUT].sort());
  assert.equal(sessionsOf(project)[3], LEDGER, 'what matches in the activity only stands last');
  const rollout = project.hits.find(hit => sessionOf(hit) === ROLLOUT);
  assert.match(rollout.what, new RegExp(`^session ${ROLLOUT}: (user|assistant) text in the conversation; started 2026-11-20T10:00:00\\.000Z; named "${ROLLOUT_NAME}"; project "\\S*/project"$`));
  assert.match(rollout.excerpt, /kestrel gateway/);
  assert.deepEqual(rollout.read, { tool: SESSIONS_TOOL, args: { action: 'read', session: ROLLOUT, place: rollout.read.args.place } });
  assert.match(rollout.read.args.place, /^\d+:\d+:\d+:\d+$/, "a hit's place names the file, the entry, the part and where in it the passage is");
  const logs = project.hits.find(hit => sessionOf(hit) === LOGS);
  assert.match(logs.what, new RegExp(`^session ${LOGS} \\(a subagent's session of session ${ROLLOUT}\\): user text in the conversation; started 2026-11-20T11:00:00\\.000Z; beginning "Check the logs of the kestrel gateway after the rollout\\."; project "\\S*/project"$`));
  const ledger = project.hits.find(hit => sessionOf(hit) === LEDGER);
  assert.match(ledger.what, new RegExp(`^session ${LEDGER}: a tool (call|result) in the activity only; started 2026-11-25T12:00:00\\.000Z; named "Harbour ledger rebuild"; project `));
  // The other project is reached by the scope all alone; a limit cuts the hits and not the count.
  const every = hits('words, every project');
  assert.deepEqual([sessionsOf(every).slice().sort(), every.total], [[DRAIN, LEDGER, LOGS, PALETTE, ROLLOUT].sort(), 5]);
  assert.match(every.hits.find(hit => sessionOf(hit) === PALETTE).what, /; project "\S*\/other-project"; beginning "The dashboards take the palette of the kestrel gateway\."$/);
  const one = hits('words, one hit asked for');
  assert.deepEqual([one.hits.length, one.total], [1, 4]);
  assert.deepEqual(hits('words, no hit'), { kind: 'hits', hits: [], total: 0, partial: null });
  // The dates are on a session's start: `after` includes its instant and `before` does not.
  assert.deepEqual(sessionsOf(hits('words, from a date on')), [DRAIN]);
  assert.deepEqual(sessionsOf(hits('words, before an instant')).sort(), [LOGS, ROLLOUT].sort(), 'not the session that started at that instant');
  assert.deepEqual(sessionsOf(hits('words, between two instants, every project')).sort(), [LEDGER, PALETTE].sort(), 'from 25 November 12:00 on, and not the session that started at 09:00 UTC on 2 December');
  // The tool has no operators: a quote and a minus are no words, and every word of the query must be in one passage.
  assert.deepEqual(sessionsOf(hits('words, quotes and a minus')), [ROLLOUT], 'the minus leaves nothing out: the session that holds the word is the one found');
  // An exact text, in what was said and in a tool call.
  const said = hits('literal, in the conversation');
  assert.deepEqual([sessionsOf(said), said.total, said.partial], [[ROLLOUT], 1, null]);
  assert.match(said.hits[0].what, new RegExp(`^session ${ROLLOUT}: assistant text in the conversation; `));
  const called = hits('literal, in the activity only');
  assert.deepEqual([sessionsOf(called), called.total], [[LEDGER], 1]);
  assert.match(called.hits[0].what, new RegExp(`^session ${LEDGER}: a tool call in the activity only; `));
  // A text of the index that can no longer be read back from its file: the count is "at least", in the tool's figures.
  const least = hits('literal, counted at least, with a hit');
  assert.deepEqual([sessionsOf(least), least.total], [[LIGHTHOUSE], null]);
  assert.equal(least.partial, 'at least 1 session matches: the text of 1 candidate could not be read back from its session file; 1 of these in sessions that are no hit, so sessions may be missing');
  assert.deepEqual(hits('literal, counted at least, without a hit'), { kind: 'hits', hits: [], total: null,
    partial: 'at least 0 sessions match: the text of 1 candidate could not be read back from its session file; 1 of these in sessions that are no hit, so sessions may be missing' });
  // Candidates that could not be read back are said also where the count is exact: all of them are in the session that is the hit.
  const twin = hits('literal, an exact count beside a candidate that cannot be read');
  assert.deepEqual([sessionsOf(twin), twin.total, twin.partial], [[TWIN], 1, 'the text of 1 candidate could not be read back from its session file; all of these in sessions that are hits, so no session is missing']);
  assert.equal(twin.hits[0].excerpt, 'The beacon lamp was lit at dusk.');
  // A passage that the index holds and the file no longer does: the hit is shown, without an excerpt and without a read line.
  const stale = hits('words, a passage that can no longer be read');
  assert.deepEqual([sessionsOf(stale), stale.total, stale.hits[0].excerpt, stale.hits[0].read], [[LONG], 1, null, null]);
  assert.match(stale.hits[0].what, new RegExp(`^session ${LONG} \\(no read line: its text can no longer be read from the session file\\): matches in the conversation; started 2026-12-04T09:00:00\\.000Z; beginning `));
  // An id of 129 characters is read like any other: the read line names it whole, and the tool gave that session's passage.
  const long = hits('words, a session whose id has 129 characters');
  assert.equal(LONG_ID.length, 129);
  assert.deepEqual([long.hits.length, long.total, long.hits[0].read], [1, 1, { tool: SESSIONS_TOOL, args: { action: 'read', session: LONG_ID, place: long.hits[0].read.args.place } }]);
  assert.ok(long.hits[0].what.startsWith(`session "${LONG_ID.slice(0, 59)}…": user text in the conversation; `), long.hits[0].what);
  assert.equal(byName(cases, 'words, a session whose id has 129 characters').reads[0].outcome.details.session.session, LONG_ID);
  // At its bounds a query is answered, and one unit beyond each the tool refuses, in its words.
  assert.equal(hits('words, the longest query').hits.length, 4);
  assert.deepEqual(hits('words, the longest word').hits, []);
  assert.deepEqual(hits('words, the longest word in lower case').hits, []);
  assert.ok(hits('literal, the shortest text').hits.length >= 4);
  assert.deepEqual(hits('literal, the longest text').hits, []);
  for (const [name, said] of Object.entries(refusals)) assert.deepEqual(readings.get(name), { kind: 'failed', reason: said }, name);
  // A question that the tool ended at its own bound is this source's timeout, with what the tool says of it.
  assert.deepEqual(readings.get('a question ended at the bound of the tool'), { kind: 'timed-out',
    reason: 'Not answered: the question did not end within 4 s and was ended; nothing of its result is given. A narrower question ends sooner: rarer words, scope "project", one session, or after and before.' });
  for (const each of cases) assert.equal(each.outcome.isError, /^(a refused query: |a question ended )/.test(each.name), each.name);
  return readings;
}

/**
 * The answer of an index that had found session files and not read them all: it says so in the tool's figures, and
 * the hits it has are shown, each a session of the fixture. Returns the reading.
 */
export function verifyBehind(recorded) {
  assert.deepEqual(recorded.query, BEHIND_QUERY);
  assert.deepEqual(recorded.call, SESSIONS.plan(BEHIND_QUERY, []).call);
  const reading = SESSIONS.read(recorded.outcome, BEHIND_QUERY);
  assert.equal(reading.kind, 'hits', JSON.stringify(reading));
  assert.match(reading.partial, /^(the index is not built yet, or is being built again: this answer is not whole; )?the index has not read [1-9]\d* session files? yet \([1-9]\d* bytes\)(; the tool calls, results and thinking of [1-9]\d* sessions? are not indexed yet)?$/);
  assert.equal(reading.total, reading.hits.length, 'the sessions that match in what the index has read');
  for (const found of sessionsOf(reading)) assert.ok([DRAIN, LEDGER, LOGS, ROLLOUT].includes(found), found);
  return reading;
}
