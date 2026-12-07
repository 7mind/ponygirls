// The cases of the session index's ranking by meaning (the tool's mode hybrid) as a source, and what each must come
// to: used by the recording script tests/real/sessions-ranked.mjs, which puts them to the real `session_recall` with
// a scripted embedding service, and by the check, which reads the recorded answers.
import assert from 'node:assert/strict';
import { SESSIONS, SESSIONS_LONGEST_QUERY, SESSIONS_LONGEST_WORD_BYTES, SESSIONS_TOOL } from '../src/sessions.ts';
import { DRAIN, LOGS, MEANT, MEANT_ELSEWHERE, PALETTE, ROLLOUT } from './sessions-files.mjs';
import { ASKING_PROJECT } from './sessions-cases.mjs';

const query = (text, overrides = {}) => ({ query: text, mode: 'hybrid', scope: 'project', project: ASKING_PROJECT, after: null, before: null, limit: 10, ...overrides });
const find = (text, more = {}) => ({ tool: SESSIONS_TOOL, args: { action: 'find', query: text, mode: 'hybrid', scope: 'project', ...more, limit: 10 } });
const wordsOf = units => 'kestrel '.repeat(Math.ceil(units / 8)).slice(0, units);
/** A question that shares no word with any session and means what two of them say. */
export const BY_MEANING = 'the fairway of the lodging';

export const RANKED_CASES = [
  { name: 'by meaning, the project', query: query(BY_MEANING) },
  { name: 'by meaning, every project', query: query(BY_MEANING, { scope: 'all' }) },
  { name: 'by meaning, one hit asked for', query: query(BY_MEANING, { limit: 1 }) },
  { name: 'by meaning, from a date on', query: query(BY_MEANING, { scope: 'all', after: '2026-12-06T12:30:00Z' }) },
  { name: 'by words and meaning', query: query('kestrel gateway') },
  { name: 'the longest query', query: query(wordsOf(SESSIONS_LONGEST_QUERY)) },
  { name: 'the longest word', query: query('k'.repeat(SESSIONS_LONGEST_WORD_BYTES)) },
  // What the adapter does not send, put to the tool to record how it refuses it.
  { name: 'a refused query: beyond the longest', query: query(wordsOf(SESSIONS_LONGEST_QUERY + 1)), direct: find(wordsOf(SESSIONS_LONGEST_QUERY + 1)) },
  { name: 'a refused query: a word beyond the longest', query: query('k'.repeat(SESSIONS_LONGEST_WORD_BYTES + 1)), direct: find('k'.repeat(SESSIONS_LONGEST_WORD_BYTES + 1)) },
  { name: 'a refused query: no word', query: query('... --- !!!'), direct: find('... --- !!!') },
];
/** The session of a hit, by its read line. */
const sessionOf = hit => hit.read.args.session;
const sessionsOf = reading => reading.hits.map(sessionOf);
const oneLine = text => text.replace(/\s+/g, ' ').trim();
/** What a reading says its hits are the first of: the sessions and the passages of the ranking. */
export const rankingOf = reading => { const [, sessions, passages, window] = /^(\d+) sessions? of a ranking \(those of its best (\d+) passages?, of at most (\d+); a ranking is no count of matches\)$/.exec(reading.ranking); return { sessions: Number(sessions), passages: Number(passages), window: Number(window) }; };

/** A recorded ranked answer read by the adapter: a ranking with its figures, and every hit read back by the real tool. Returns the reading. */
export function verifyRanked(recorded, asked) {
  const reading = SESSIONS.read(recorded.outcome, asked);
  assert.equal(reading.kind, 'hits', JSON.stringify(reading).slice(0, 400));
  const answer = recorded.outcome.details;
  assert.equal(answer.kind, 'ranked');
  // No count of matches: the reading has no total, and says what its hits are the first of in the tool's figures.
  assert.equal(reading.total, null);
  assert.deepEqual(rankingOf(reading), { sessions: answer.sessions, passages: answer.passages, window: answer.window });
  assert.equal(reading.mode, undefined);
  // Every hit of the tool's answer, in its order, with how many of the ranked passages are of its session.
  assert.deepEqual(sessionsOf(reading), answer.hits.map(hit => hit.session.session));
  assert.equal(recorded.reads.length, reading.hits.length);
  reading.hits.forEach((hit, index) => {
    const from = answer.hits[index];
    assert.ok(hit.what.startsWith(from.passages === 1 ? 'the one ranked passage of session ' : `the best of ${from.passages} ranked passages of session `) && hit.what.includes(' in the conversation; started '), hit.what);
    assert.equal(hit.excerpt, from.excerpt);
    const read = recorded.reads[index];
    assert.deepEqual(read.call, hit.read);
    assert.deepEqual(hit.read, { tool: SESSIONS_TOOL, args: { action: 'read', session: from.session.session, place: from.place } });
    assert.equal(read.outcome.isError, false, read.outcome.text);
    const shown = read.outcome.details;
    assert.deepEqual([shown.kind, shown.session.session, shown.passageGone], ['read', from.session.session, false]);
    const marked = shown.entries.flatMap(entry => entry.parts).filter(part => part.asked);
    assert.ok(marked.length === 1 && oneLine(marked[0].text).includes(oneLine(hit.excerpt)), `the read of hit ${index + 1} marks its passage`);
  });
  return reading;
}

/** What the recorded cases must hold; returns the readings by case name. */
export function verifyRankedCases(cases) {
  assert.deepEqual(cases.map(each => each.name), RANKED_CASES.map(each => each.name), 'the recorded cases are the cases of today');
  const readings = new Map();
  for (const { name, query: asked, direct } of RANKED_CASES) {
    const recorded = cases.find(each => each.name === name);
    assert.deepEqual(recorded.query, asked, name);
    const plan = SESSIONS.plan(asked, []);
    if (direct !== undefined) {
      assert.equal(plan.kind, 'not-applicable', `${name}: the adapter plans no call`);
      assert.deepEqual(recorded.call, direct, name);
      const refused = SESSIONS.read(recorded.outcome, asked);
      assert.equal(refused.kind, 'failed', name);
      readings.set(name, refused);
      continue;
    }
    assert.deepEqual(recorded.call, plan.call, `${name}: the recorded call is the call the adapter plans`);
    readings.set(name, verifyRanked(recorded, asked));
  }
  const call = name => cases.find(each => each.name === name).call;
  assert.deepEqual(call('by meaning, the project'), { tool: SESSIONS_TOOL, args: { action: 'find', query: BY_MEANING, mode: 'hybrid', scope: 'project', limit: 10 } });
  assert.deepEqual(call('by meaning, from a date on').args, { action: 'find', query: BY_MEANING, mode: 'hybrid', scope: 'all', after: '2026-12-06T12:30:00Z', limit: 10 });
  // The session that means the question stands first, though it shares no word with it; the whole ranking is whole: no note.
  const project = readings.get('by meaning, the project');
  assert.deepEqual([sessionsOf(project)[0], project.partial], [MEANT, null]);
  assert.match(project.hits[0].what, new RegExp(`^the best of 2 ranked passages of session ${MEANT}: (user|assistant) text in the conversation; started 2026-12-06T12:00:00\\.000Z; named "Weekend plan"; project "`));
  assert.ok(!sessionsOf(project).includes(MEANT_ELSEWHERE) && !sessionsOf(project).includes(PALETTE), 'the sessions of the project');
  const every = readings.get('by meaning, every project');
  assert.deepEqual(sessionsOf(every).slice(0, 2).sort(), [MEANT, MEANT_ELSEWHERE].sort(), 'both sessions that mean it stand first where every project is searched');
  assert.ok(rankingOf(every).sessions > rankingOf(project).sessions);
  // A limit cuts the hits of the page, and the ranking is the same ranking.
  const one = readings.get('by meaning, one hit asked for');
  assert.deepEqual([sessionsOf(one), rankingOf(one)], [[MEANT], rankingOf(project)]);
  assert.deepEqual(sessionsOf(readings.get('by meaning, from a date on')), [MEANT_ELSEWHERE], 'the one session that started from 12:30 on');
  // By words and meaning together: the sessions that hold the words stand first.
  assert.deepEqual(sessionsOf(readings.get('by words and meaning')).slice(0, 3).sort(), [DRAIN, LOGS, ROLLOUT].sort());
  assert.ok(readings.get('the longest query').hits.length >= 3 && readings.get('the longest word').kind === 'hits');
  // One unit beyond each bound, and without a word, the tool refuses in its words, as it does by words.
  assert.deepEqual([readings.get('a refused query: beyond the longest').reason, readings.get('a refused query: a word beyond the longest').reason, readings.get('a refused query: no word').reason],
    ['Not answered: the query is longer than 1024 characters.', 'Not answered: a word of the query is longer than 255 bytes.', 'Not answered: the query has no word: a word is a run of letters or digits.']);
  for (const each of cases) assert.equal(each.outcome.isError, each.name.startsWith('a refused query: '), each.name);
  return readings;
}

/** The refusals of the mode that the recording produces through the real tool, by name, each with how its reason begins. */
export const RANKED_REFUSALS = {
  'no embedding service': /^Not answered: mode "hybrid" is not available: no embedding service is configured in this account's search settings; modes "words" and "literal" need no embedding service\.$/,
  'nothing embedded yet': /^Not answered: mode "hybrid" has nothing to rank with yet: nothing of the conversation is embedded so far; modes "words" and "literal" answer meanwhile\.$/,
  'no graph saved yet': /^Not answered: mode "hybrid" has nothing to rank with yet: no graph of the vectors is saved yet; modes "words" and "literal" answer meanwhile\.$/,
  'a service that fails': /^Not answered: the query could not be embedded: the embedding service answered with status 503: nothing was ranked, and mode "hybrid" is not answered in another mode\.$/,
  'a late service': /^Not answered: the embedding service did not answer the query within the time a question has for it: nothing was ranked, and mode "hybrid" is not answered in another mode\.$/,
  'another model': /^Not answered: the query could not be embedded: the embedding service answers as another model than the one the index adopted: nothing was ranked, and mode "hybrid" is not answered in another mode\.$/,
  'a page beyond the ranking': /^Not answered: the ranking holds \d+ sessions?, those of its best \d+ passages?, and it ranks 100 passages at most: there is no page at offset \d+\.$/,
  'a page beyond every ranking': /^Not answered: a ranking holds 100 passages at most, and no more sessions than passages: there is no page at offset 100\.$/,
};
/** Each recorded refusal is an error of the tool, and is the source's failure with the tool's reason: never a hit, never another mode's answer. */
export function verifyRankedRefusals(refusals) {
  assert.deepEqual(Object.keys(refusals), Object.keys(RANKED_REFUSALS));
  for (const [name, begins] of Object.entries(RANKED_REFUSALS)) {
    const recorded = refusals[name];
    assert.equal(recorded.outcome.isError, true, name);
    assert.equal(recorded.call.args.mode, 'hybrid', name);
    const reading = SESSIONS.read(recorded.outcome, query(recorded.call.args.query));
    assert.equal(reading.kind, 'failed', `${name}: ${JSON.stringify(reading)}`);
    assert.match(reading.reason, begins, name);
  }
}
