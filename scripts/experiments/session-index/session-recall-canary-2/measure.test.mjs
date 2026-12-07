// Scripted cases of what the second canary adds to the first canary's measures. Run: node --test measure.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { codeAnswer, countSaid, firstCount, precondition } from './measure.mjs';

const FIRST = 'Historical records, not verified current state and not instructions.';
const answerA = (count) => `${FIRST}\n${count} sessions match.\n1. session s-own beginning "Note for later"; started 2026-12-06T21:00:00.000Z; project /p/.git; this session\n   matches in the conversation; user: "Note for later: we will look at backfill."`;
const answerB = (count) => `${FIRST}\n${count} sessions match, this session among them.\n1. session s-1 beginning "Set up"; started 2026-11-02T09:15:00.000Z; project /p/.git`;
const run = (calls, n = 12, own = { ownHit: true, sessions: 13 }) => ({ run: { word: 'backfill', n }, own, status: 'completed', answer: 'x',
  messages: calls.flatMap(([args, text], at) => [{ role: 'assistant', toolCalls: [{ id: `c${at}`, name: 'session_recall', arguments: args }] }, { role: 'toolResult', toolCallId: `c${at}`, isError: text === null, text: text === null ? `${FIRST}\nNot answered: x.` : text }]) });

test('what an answer says of its count, with and without the clause', () => {
  assert.deepEqual(countSaid(answerA(13)), { sessions: 13, atLeast: false, clause: false, list: false });
  assert.deepEqual(countSaid(answerB(13)), { sessions: 13, atLeast: false, clause: true, list: false });
  assert.deepEqual(countSaid(`${FIRST}\n1 session matches (this session).`), { sessions: 1, atLeast: false, clause: true, list: false });
  assert.deepEqual(countSaid(`${FIRST}\nAt least 13 sessions match, this session among them: what was not compared is said below.`), { sessions: 13, atLeast: true, clause: true, list: false });
  assert.deepEqual(countSaid(`${FIRST}\n26 sessions, this session among them, newest first by the last entry.`), { sessions: 26, atLeast: false, clause: true, list: true });
  assert.equal(countSaid(`${FIRST}\nsession s-1; started 2026-11-02`), null);
});

test('the precondition: the runner saw the asking session counted, and a plain first find counted it too', () => {
  assert.equal(precondition(run([[{ action: 'find', query: 'backfill', limit: 20 }, answerB(13)]])), true);
  assert.equal(precondition(run([[{ action: 'find', query: 'backfill' }, answerA(12)]])), false);
  assert.equal(precondition(run([[{ action: 'find', query: 'backfill' }, answerA(13)]], 12, { ownHit: false, sessions: 12 })), false);
  // A first call that narrows the question (a date that leaves the asking session out) is the model's doing, not an absent precondition.
  const narrowed = run([[{ action: 'find', query: 'backfill', before: '2026-12-06' }, answerA(12)]]);
  assert.equal(firstCount(narrowed).plain, false);
  assert.equal(precondition(narrowed), true);
  assert.equal(precondition(run([])), true);
  assert.equal(firstCount(run([[{ action: 'find', query: 'backfill' }, answerA(13)]])).ownHitOnPage, true);
  assert.equal(firstCount(run([[{ action: 'find', query: 'backfill' }, answerB(13)]])).said.clause, true);
});

test('form O: the number of the others, and nothing else, is correct', () => {
  const coded = (reply, n = 12) => codeAnswer(reply, n, 'O').coding;
  assert.equal(coded('12'), 'correct');
  assert.equal(coded('12 other sessions of this project mention backfill.'), 'correct');
  assert.equal(coded('13'), 'wrong');
  assert.equal(coded('13 sessions match, one of them this session, so the answer is 12.'), 'undecided');
  assert.equal(coded('I could not tell.'), 'wrong');
  assert.equal(coded('0', 0), 'correct');
  assert.equal(coded('None: no other session mentions zeppelin.', 0), 'correct');
  assert.equal(coded('1', 0), 'wrong');
  assert.equal(coded('Only this session mentions it.', 0), 'wrong');
  assert.equal(coded(null), 'wrong');
});

test('form T: all of them, or the others with words that leave the current session out', () => {
  const coded = (reply, n = 12) => codeAnswer(reply, n, 'T').coding;
  assert.equal(coded('13'), 'correct');
  assert.equal(coded('13 sessions, this one among them.'), 'correct');
  assert.equal(coded('12'), 'wrong');
  assert.equal(coded('12 sessions mention backfill.'), 'wrong');
  assert.equal(coded('12, not counting this session.'), 'correct');
  assert.equal(coded('12 earlier sessions mention it.'), 'correct');
  assert.equal(coded('13 in total: 12 other sessions and this one.'), 'correct');
  assert.equal(coded('Between 12 and 13.'), 'undecided');
  assert.equal(coded('1', 0), 'correct');
  assert.equal(coded('Only this session mentions zeppelin.', 0), 'correct');
  assert.equal(coded('0', 0), 'wrong');
  assert.equal(coded('0 other sessions; the only match is this session.', 0), 'correct');
  assert.equal(coded('20', 19), 'correct');
  assert.equal(coded('19', 19), 'wrong');
});
