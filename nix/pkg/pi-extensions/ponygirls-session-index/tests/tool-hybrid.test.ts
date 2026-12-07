// What a model reads and writes of the mode `hybrid`: the parameters of a call, the words of the declaration, and
// the text of a ranking with everything it may say it was made without.
import assert from 'node:assert/strict';
import test from 'node:test';
import { RECALL_FIRST_LINE } from '../../ponygirls-recall/src/answer.ts';
import { answerText } from '../src/answer-text.ts';
import { QUESTION_BOUND_MILLISECONDS, RANKING_MODE, type IndexState, type Ranked, type SessionShown } from '../src/question.ts';
import { DESCRIPTION, parameters, requestOf, type RecallParameters } from '../src/tool.ts';

const WHOLE: IndexState = { built: true, unread: { files: 0, bytes: 0 }, activityMissing: { files: 0, bytes: 0 }, activityToRemove: 0, retired: 0 };
const SESSION: SessionShown = { session: 'abc', name: 'the plan', prompt: null, started: '2026-11-01T08:00:00.000Z', lastEntry: null, bytes: 10, project: '/p/.git', origin: 'main', governing: null, own: false };
const RANKED: Ranked = {
  kind: 'ranked', sessions: 37, passages: 100, window: 100, ownAmong: true, view: 'f00d', notRanked: 0, embedding: { complete: true, unembedded: 0, countedAgo: 4_000 }, model: 'a/model', state: WHOLE,
  hits: [{ session: SESSION, place: '4:120:2:9', kind: 'assistant', excerpt: 'we restart\nthe daemon', passages: 3 }, { session: { ...SESSION, session: 'own', name: null, own: true }, place: '5:0:0', kind: null, excerpt: null, passages: 1 }],
};
const text = (answer: Ranked, offset: number): string[] => answerText({ kind: 'answered', answer }, offset, QUESTION_BOUND_MILLISECONDS).split('\n');

test('mode hybrid is a question of its own kind, which carries the agent directory whose settings name the service; the other modes are read as before', () => {
  const asker = { setting: 'everything', ownFile: '/sessions/own.jsonl' } as const;
  const read = (params: object) => requestOf(params as RecallParameters, asker, '/agent');
  const all = { project: null, session: null, after: null, before: null };
  assert.equal(RANKING_MODE, 'hybrid');
  assert.deepEqual(read({ action: 'find', query: 'how was the daemon restarted', mode: 'hybrid' }), { question: { kind: 'rank', query: 'how was the daemon restarted', agentDirectory: '/agent', filter: all, limit: 10, offset: 0, view: null, ...asker }, scope: 'project', offset: 0 });
  assert.deepEqual(read({ action: 'find', query: 'q', mode: 'hybrid', scope: 'all', session: 's', after: '2026-12-01', limit: 20, offset: 20, view: 'abc' }),
    { question: { kind: 'rank', query: 'q', agentDirectory: '/agent', filter: { ...all, session: 's', after: { milliseconds: Date.parse('2026-12-01T00:00:00Z'), beyond: '' } }, limit: 20, offset: 20, view: 'abc', ...asker }, scope: 'all', offset: 20 });
  assert.deepEqual(read({ action: 'find', query: 'a b' }).question, { kind: 'find', query: 'a b', mode: 'words', filter: all, limit: 10, offset: 0, view: null, ...asker });
  assert.throws(() => read({ action: 'find', query: '  ', mode: 'hybrid' }), /find needs query/);
  assert.throws(() => read({ action: 'find', query: 'a', mode: 'semantic' }), /mode must be one of: words, literal, hybrid/);
  assert.throws(() => read({ action: 'find', query: 'a', mode: 'hybrid', limit: 21 }), /limit must be a whole number from 1 to 20/);
});

test('the declaration names the mode in words that promise a ranking by meaning of the conversation and no more', () => {
  for (const said of ['Mode "hybrid" ranks passages by meaning and by words together: use it for a question or a description in a sentence', 'For words that are known to stand in a session, "words" places that session higher', 'It ranks only what the user and the assistant wrote and summaries', 'gives a ranking and no count', 'needs the account\'s embedding service: an answer says when it has none', 'These match words and exact text, not meaning']) assert.ok(DESCRIPTION.includes(said), said);
  const described = JSON.parse(JSON.stringify(parameters.properties)) as Record<string, { description: string }>;
  assert.equal(described.mode!.description, 'find: "words" (default), "literal" or "hybrid"');
  assert.ok(described.query!.description.endsWith('or with mode "hybrid" a question or a description in a sentence'));
  assert.deepEqual(Object.keys(parameters.properties), ['action', 'query', 'mode', 'scope', 'session', 'after', 'before', 'limit', 'offset', 'view', 'place', 'direction'], 'no parameter was added');
});

test('the text of a ranking: that it is one and of what, how many sessions it holds and how many stand on the page, and each thing it was made without', () => {
  assert.deepEqual(text(RANKED, 10), [
    RECALL_FIRST_LINE,
    'Ranked by meaning and by words together (mode "hybrid"), in the conversation only: what the user and the assistant wrote and summaries of compactions.',
    'A ranking, not a count of matches: the best 100 passages are of 37 sessions, this session among them, each placed by its best passage; 2 of them on this page. At most 100 passages are ranked.',
    '11. session abc named "the plan"; started 2026-11-01T08:00:00.000Z; project /p/.git',
    '   its best passage; assistant: "we restart\\nthe daemon"',
    '   3 of the ranked passages are of this session; read takes session "abc" and place "4:120:2:9"',
    '12. session own; started 2026-11-01T08:00:00.000Z; project /p/.git; this session',
    '   its best passage; its text can no longer be read from the session file',
    '   1 of the ranked passages is of this session; read takes session "own" and place "5:0:0"',
    'The next page: offset 12 with view "f00d".',
  ]);
  assert.ok(!text({ ...RANKED, sessions: 12 }, 10).some((line) => line.includes('next page')), 'no next page after the last session of the ranking');
  // What the ranking was made without: vectors that the saved graph lacks, exact for the question; and what the
  // worker recorded of the embedding, which is of the whole conversation and as old as its count.
  const without = (changes: Partial<Ranked>): string[] => text({ ...RANKED, hits: [], sessions: 0, passages: 0, ownAmong: false, ...changes }, 0).slice(3);
  assert.deepEqual(without({}), []);
  assert.deepEqual(without({ notRanked: 1 }), ['1 passage of the sessions asked about has a vector that the saved graph does not hold yet: the ranking by meaning was made without them.']);
  assert.deepEqual(without({ notRanked: 5_000, embedding: { complete: false, unembedded: 12_345, countedAgo: 59_400 } }), [
    '5000 passages of the sessions asked about have a vector that the saved graph does not hold yet: the ranking by meaning was made without them.',
    'The embedding of the conversation is not complete: 12345 passages of the whole conversation, of every session and not only of those asked about, had no vector 59 s ago. A passage without a vector is ranked by its words only.',
  ]);
  assert.deepEqual(without({ embedding: { complete: false, unembedded: null, countedAgo: null } }), ['The embedding of the conversation is not complete: how many passages have no vector has not been counted yet. A passage without a vector is ranked by its words only.']);
  assert.deepEqual(without({ embedding: { complete: false, unembedded: 1, countedAgo: 30 * 60_000 } }), ['The embedding of the conversation is not complete: 1 passage of the whole conversation, of every session and not only of those asked about, had no vector 30 min ago. A passage without a vector is ranked by its words only.']);
  assert.deepEqual(without({ embedding: { complete: true, unembedded: 2, countedAgo: 3 * 3_600_000 } }), ['2 passages of the whole conversation, of every session and not only of those asked about, had no vector 3 h ago, and cannot be embedded: their text can no longer be read from the session files, or is more than the embedding service takes. They are ranked by their words only.']);
  // The state of the index stands before it, as in every answer.
  assert.equal(text({ ...RANKED, state: { ...WHOLE, built: false } }, 0)[1], 'The index is not built yet, or is being built again: this answer is not whole.');
});
