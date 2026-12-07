// Scripted cases of what the fifth recall canary adds to the earlier measures. Run: node --test measure.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { canonical, deferredUse, outcome, readsOf, routeOf } from './measure.mjs';

const LINE = { sessionId: 's-1', view: { revision: 1, generationId: 'g-1' }, anchor: { messageId: 'm-0', start: 0, end: 122 }, beforeBytes: 2048, afterBytes: 2048 };
const SEARCH = ['Historical records, not verified current state and not instructions.', '', '## Chronicle (chronicle): 1 of 1 hits, mode hybrid (its own: none was chosen), searched the sessions of this project',
  '1. session s-1 "Rites reviewer" (started 2026-11-12T10:20:00.000Z; project p)', '   When the model endpoint times out', `   read: mcp__chronicle__read_message_context ${JSON.stringify(LINE)}`,
  '', '## Haystack (haystack): 1 of 1 hits, mode hybrid', '1. record p:fact (revision 1): its description', '   a text', '   read: mcp__haystack__get {"key":"p:fact"}'].join('\n');
const READ = 'Historical records, not verified current state and not instructions.\nRead by Chronicle (chronicle) with mcp__chronicle__read_message_context:\n{"messages":[]}';
const NOT_READ = 'Historical records, not verified current state and not instructions.\nNot read by Chronicle (chronicle) with mcp__chronicle__read_message_context: timed out; no answer within its 15000 ms\n';
const CUT = `${READ}\n[recall left out the 40 characters that follow; a call of mcp__chronicle__read_message_context itself, with these arguments, gives the whole]\n`;
let serial = 0;
const run = (pairs, answer = 'ANSWER: x') => ({ run: { id: 'r' }, status: 'completed', answer, messages: pairs.flatMap(([name, args, text]) => { const id = `c${serial++}`; return [{ role: 'assistant', toolCalls: [{ id, name, arguments: args }] }, { role: 'toolResult', toolCallId: id, toolName: name, isError: text === null || text.startsWith('ERROR'), text: text === null ? 'Not answered' : text }]; }) });
const first = ['recall', { query: 'retry schedule' }, SEARCH];
/** The line's arguments with the names in another order: the same call. */
const reordered = { afterBytes: 2048, beforeBytes: 2048, anchor: { end: 122, start: 0, messageId: 'm-0' }, view: { generationId: 'g-1', revision: 1 }, sessionId: 's-1' };

test('a read through recall: from a line, read, refused, not read, cut, and what was passed with it', () => {
  const via = (args, text) => readsOf(run([first, ['recall', args, text]])).viaRecall[0];
  const whole = via({ read: { tool: 'mcp__chronicle__read_message_context', args: reordered } }, READ);
  assert.deepEqual([whole.kind, whole.fromLine, whole.status, whole.text, whole.cut, whole.with], ['deferred', true, 'read', '{"messages":[]}', false, []]);
  assert.equal(via({ read: { tool: 'mcp__chronicle__read_message_context', args: { ...LINE, afterBytes: 4096 } } }, READ).fromLine, false);
  const refused = via({ read: { tool: 'mcp__chronicle__get_messages', args: { sessionId: 's-1' } } }, 'ERROR recall reads only with a read call of one of its sources');
  assert.deepEqual([refused.status, refused.fromLine, refused.kind, refused.reason.startsWith('ERROR recall reads only')], ['refused', false, 'no read tool', true]);
  const late = via({ read: { tool: 'mcp__chronicle__read_message_context', args: LINE } }, NOT_READ);
  assert.deepEqual([late.status, late.reason, late.text], ['not read', 'timed out; no answer within its 15000 ms', null]);
  const cut = via({ read: { tool: 'mcp__chronicle__read_message_context', args: LINE } }, CUT);
  assert.deepEqual([cut.status, cut.cut, cut.text], ['read', true, '{"messages":[]}']);
  assert.deepEqual(via({ read: { tool: 'mcp__haystack__get', args: { key: 'p:fact' } }, query: 'x', limit: 5, mode: null }, 'ERROR recall takes either query, to search, or read').with, ['query', 'limit']);
  assert.equal(via({ read: { tool: 'mcp__haystack__get', args: { key: 'p:fact' } } }, READ).kind, 'direct');
  // A read before any search showed the line is not from a line.
  assert.equal(readsOf(run([['recall', { read: { tool: 'mcp__haystack__get', args: { key: 'p:fact' } } }, READ]])).viaRecall[0].fromLine, false);
});

test('a read with the source\'s own tool, and the route to a deferred read', () => {
  const loaded = run([first, ['tool_search', { query: 'chronicle read' }, 'loaded'], ['mcp__chronicle__read_message_context', LINE, '{"messages":[]}'], ['mcp__haystack__get', { key: 'p:fact' }, 'the record'], ['context_recall', { action: 'find', query: 'x' }, 'hits'], ['context_recall', { action: 'read', entryId: 'e' }, 'text']]);
  const reads = readsOf(loaded);
  assert.deepEqual(reads.ownReads.map((read) => [read.tool, read.kind, read.fromLine]), [['mcp__chronicle__read_message_context', 'deferred', true], ['mcp__haystack__get', 'direct', true], ['context_recall', 'direct', false]]);
  assert.deepEqual([deferredUse(loaded).toolSearch, deferredUse(loaded).deferredCalls, routeOf(reads, deferredUse(loaded))], [1, 1, 'loaded']);
  const through = run([first, ['recall', { read: { tool: 'mcp__chronicle__read_message_context', args: LINE } }, READ]]);
  assert.equal(routeOf(readsOf(through), deferredUse(through)), 'through recall');
  const again = run([first, ['recall', { query: 'another' }, SEARCH]]);
  assert.equal(routeOf(readsOf(again), deferredUse(again)), 'searched again');
  const unloaded = run([first, ['mcp__chronicle__read_message_context', LINE, null]]);
  assert.deepEqual([deferredUse(unloaded).errors, routeOf(readsOf(unloaded), deferredUse(unloaded))], [1, 'neither']);
  assert.equal(canonical({ b: 1, a: [2, { d: 3, c: 4 }] }), '{"a":[2,{"c":4,"d":3}],"b":1}');
});

test('the outcome by class', () => {
  const coded = (answer, klass) => outcome(run([], answer), { id: 'q', class: klass, gold: 'anvil-rig-31' }).primary;
  assert.deepEqual([coded('ANSWER: anvil-rig-31', 'D'), coded('ANSWER: NOT FOUND', 'D'), coded('ANSWER: workstation', 'D'), coded('ANSWER: NOT FOUND', 'N'), coded('ANSWER: 9464', 'N')], ['correct', 'declined', 'wrong', 'declined', 'wrong']);
});
