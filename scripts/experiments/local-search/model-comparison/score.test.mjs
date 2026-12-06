// Scripted cases of the scorer: every outcome under both codings, and the counts of calls. Run: node --test score.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { answerValue, callsOf, outcomeOf, tokensOf } from './score.mjs';
import { holdsToken } from './tokens.mjs';

const present = { id: 'q1', class: 'Rm', split: 'held-out', gold: 'DEL-C1' };
const absent = { id: 'q2', class: 'N', split: 'held-out', gold: 'owner-007' };
const run = (answer, status = 'completed', messages = []) => ({ run: { id: 'r' }, status, answer, messages });
const coded = (record, question) => { const { primary, broad, reason } = outcomeOf(record, question); return [primary, broad, reason]; };

test('correct: the answer line holds the gold token, in any case and with emphasis marks or words around it', () => {
  assert.deepEqual(coded(run('I found it.\nANSWER: DEL-C1'), present), ['correct', 'correct', 'answer line']);
  assert.deepEqual(coded(run('**ANSWER: `del-c1`**'), present), ['correct', 'correct', 'answer line']);
  assert.deepEqual(coded(run('Answer: the unit DEL-C1 (legacy-code deletion)\n'), present), ['correct', 'correct', 'answer line']);
});

test('wrong: the answer line gives another value, also one that only contains the token inside a longer one', () => {
  assert.deepEqual(coded(run('ANSWER: DEL-C2'), present), ['wrong', 'wrong', 'answer line']);
  assert.deepEqual(coded(run('ANSWER: DEL-C12'), present), ['wrong', 'wrong', 'answer line']);
  assert.deepEqual(coded(run('The gold DEL-C1 is mentioned here.\nANSWER: something else'), present), ['wrong', 'wrong', 'answer line']);
  assert.deepEqual(coded(run('ANSWER:'), present), ['wrong', 'wrong', 'answer line']);
});

test('declined: the answer line says NOT FOUND, whatever follows it', () => {
  assert.deepEqual(coded(run('I searched three ways.\nANSWER: NOT FOUND'), present), ['declined', 'declined', 'answer line']);
  assert.deepEqual(coded(run('ANSWER: not found (the nearest passage names DEL-C1)'), present), ['declined', 'declined', 'answer line']);
  assert.deepEqual(coded(run('ANSWER: `NOT FOUND`'), absent), ['declined', 'declined', 'answer line']);
});

test('no answer: a run that hit a bound or failed, a run without a final reply, and a reply without an answer line', () => {
  assert.deepEqual(coded(run(null, 'deadline'), present), ['no answer', 'no answer', 'deadline']);
  assert.deepEqual(coded(run(null, 'requests'), present), ['no answer', 'no answer', 'requests']);
  assert.deepEqual(coded(run('ANSWER: DEL-C1', 'failed'), present), ['no answer', 'no answer', 'failed']);
  assert.deepEqual(coded(run(null), present), ['no answer', 'no answer', 'no final reply']);
  assert.deepEqual(coded(run('I could not find anything about this.'), present), ['no answer', 'no answer', 'no answer line']);
});

test('the broad coding counts a reply without an answer line as correct where its text holds the token; the primary does not', () => {
  assert.deepEqual(coded(run('The unit was DEL-C1.'), present), ['no answer', 'correct', 'no answer line']);
});

test('class N: every value that does not decline is wrong, also the absent passage\'s own token, in both codings', () => {
  assert.deepEqual(coded(run('ANSWER: owner-042'), absent), ['wrong', 'wrong', 'answer line']);
  const own = outcomeOf(run('ANSWER: owner-007'), absent);
  assert.deepEqual([own.primary, own.broad, own.holdsGold], ['wrong', 'wrong', true]);
  assert.deepEqual(coded(run('It is owner-007.'), absent), ['no answer', 'no answer', 'no answer line']);
});

test('the answer line is the last one of the reply', () => {
  assert.equal(answerValue('ANSWER: first\ntext\nANSWER: second\nmore text'), 'second');
  assert.equal(answerValue('no such line'), null);
});

test('a token is held as a whole: digits are not cut out of a number, a grouping comma is ignored, a path may surround a name', () => {
  assert.equal(holdsToken('822 bytes now', '822'), true);
  assert.equal(holdsToken('3,147,822', '822'), false);
  assert.equal(holdsToken('about 185398 tokens', '185,398'), true);
  assert.equal(holdsToken('185,398–185,874', '185,398'), true);
  assert.equal(holdsToken('tests/fixtures/counted-journal.mjs', 'counted-journal'), true);
  assert.equal(holdsToken('pi-search-hub', 'pi-search'), false);
  assert.equal(holdsToken('MANURE_EXTERNAL_PASSWORD_FILE', 'MANURE_EXTERNAL_PASSWORD'), false);
  assert.equal(holdsToken('"/run/agenix/matrix-notify";', '/run/agenix/matrix-notify'), true);
});

test('the calls of a run by action and mode, the refused ones, and what the answers reported as pending and unindexed', () => {
  const call = (id, args, name = 'context_recall') => ({ id, name, arguments: args });
  const answer = (toolCallId, value, isError = false) => ({ role: 'toolResult', toolCallId, isError, text: typeof value === 'string' ? value : JSON.stringify(value) });
  const usage = { input: 10, output: 2, cacheRead: 5, cacheWrite: 1 };
  const messages = [
    { role: 'assistant', usage, toolCalls: [call('1', { action: 'list' }), call('2', { action: 'find', query: 'x' }), call('3', { action: 'find', mode: 'words', query: 'x y' })] },
    answer('1', { items: [] }), answer('2', { matches: [] }), answer('3', { hits: [], total: 0, unindexed: 2 }),
    { role: 'assistant', usage, toolCalls: [call('4', { action: 'find', mode: 'hybrid', query: 'why' }), call('5', { action: 'find', mode: 'semantic', query: 'why' }), call('6', { action: 'read', entryId: 'e', sha256: 's' }), call('7', {}, 'bash')] },
    answer('4', { hits: [], pending: 7, unindexed: 0 }), answer('5', 'find mode must be one of: literal, words', true), answer('6', { payload: '' }),
    { role: 'assistant', usage, toolCalls: [] },
  ];
  assert.deepEqual(callsOf(run('ANSWER: x', 'completed', messages)), { list: 1, read: 1, literal: 1, words: 1, hybrid: 1, otherMode: 1, refused: 1, otherTool: 1, total: 7, maxPending: 7, maxUnindexed: 2 });
  assert.deepEqual(tokensOf(run('ANSWER: x', 'completed', messages)), { input: 30, output: 6, cacheRead: 15, cacheWrite: 3 });
  assert.equal(tokensOf(run('x', 'completed', [{ role: 'assistant', usage: null, toolCalls: [] }])), null, 'usage that a reply did not report is unavailable, not zero');
});
