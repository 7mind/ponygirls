// Scripted cases of what the second comparison adds to the earlier measures. Run: node --test measure.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { noHits, outcome, useOf } from './measure.mjs';
import { bootstrapDifference, median } from './statistics.mjs';

const EMPTY = 'Historical records, not verified current state and not instructions.\n\nSources without hits:\n- Haystack (haystack): empty; mode hybrid\n- Blabber (blabber): empty; mode lexical';
const HITS = 'Historical records, not verified current state and not instructions.\n\n## Haystack (haystack): 1 of 1 hits, mode hybrid\n1. record p:fact (revision 1): its title\n   a title\n   read: mcp__haystack__get {"key":"p:fact"}';
let serial = 0;
const run = (pairs, answer = 'ANSWER: x') => ({ run: { id: 'r' }, status: 'completed', answer, messages: pairs.flatMap(([name, args, text]) => { const id = `c${serial++}`; return [{ role: 'assistant', toolCalls: [{ id, name, arguments: args }] }, { role: 'toolResult', toolCallId: id, toolName: name, isError: text === null, text: text === null ? 'refused' : text }]; }) });

test('the calls of a run by tool and source, its first call and what followed an empty first answer', () => {
  const use = useOf(run([['recall', { query: 'x' }, EMPTY], ['recall', { query: 'y', read: null }, HITS], ['recall', { read: { tool: 'mcp__haystack__get', args: { key: 'p:fact' } } }, 'Historical records\nRead by Haystack (haystack) with mcp__haystack__get:\ntext'],
    ['tool_search', { query: 'chronicle' }, 'loaded'], ['mcp__chronicle__search_sessions', { query: 'x' }, '{}'], ['blabber', { action: 'search', query: 'x' }, 'hits'], ['blabber', { action: 'read', room: 'ops-floor' }, null]]));
  assert.deepEqual(use.byTool, { 'recall (search)': 2, 'recall (read)': 1, tool_search: 1, mcp__chronicle__search_sessions: 1, blabber: 2 });
  assert.deepEqual(use.bySource, { chronicle: 1, blabber: 2 });
  assert.deepEqual([use.calls, use.first, use.afterEmpty, use.recallSearches, use.recallReads, use.ownCalls, use.toolSearch, use.errors, use.blabberReads], [7, 'recall', 'recall again', 2, 1, 3, 1, 1, 1]);
  assert.deepEqual([useOf(run([['recall', { query: 'x' }, EMPTY], ['session_recall', { action: 'find', query: 'x' }, 'none']])).afterEmpty, useOf(run([['recall', { query: 'x' }, EMPTY]])).afterEmpty, useOf(run([['recall', { query: 'x' }, HITS]])).afterEmpty], ['own tool', 'answered', null]);
  assert.deepEqual([useOf(run([['mcp__haystack__search', { query: 'x' }, 'r']])).first, useOf(run([])).first], ['own tool: haystack', 'answered']);
  assert.deepEqual([noHits(EMPTY), noHits(HITS)], [true, false]);
});

test('the outcome by class', () => {
  const coded = (answer, klass) => outcome(run([], answer), { id: 'q', class: klass, gold: 'plum-800' }).primary;
  assert.deepEqual([coded('ANSWER: plum-800', 'M'), coded('ANSWER: NOT FOUND', 'M'), coded('ANSWER: slate-050', 'M'), coded('ANSWER: NOT FOUND', 'N'), coded('ANSWER: 9464', 'N')], ['correct', 'declined', 'wrong', 'declined', 'wrong']);
});

test('the median and the paired bootstrap over questions', () => {
  assert.deepEqual([median([3, 1, 2]), median([4, 1, 2, 3]), median([])], [2, 2.5, null]);
  // Every question has the same difference: the interval is that difference.
  const same = bootstrapDifference(new Map([['q1', { A: [0, 0], B: [1, 1] }], ['q2', { A: [0.5], B: [1.5] }]]), 'test');
  assert.deepEqual([same.difference, same.low, same.high, same.questions], [1, 1, 1, 2]);
  // Differences of -1 and +1: the mean is 0, the interval reaches both.
  const mixed = bootstrapDifference(new Map([['q1', { A: [1], B: [0] }], ['q2', { A: [0], B: [1] }]]), 'test');
  assert.deepEqual([mixed.difference, mixed.low, mixed.high], [0, -1, 1]);
  // A question that one arm did not run is left out.
  assert.equal(bootstrapDifference(new Map([['q1', { A: [1], B: [] }], ['q2', { A: [0], B: [1] }]]), 'test').questions, 1);
});
