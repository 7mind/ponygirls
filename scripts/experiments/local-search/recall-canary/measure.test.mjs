// Scripted cases of what the canary adds to the scorer. Run: node --test measure.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { outcome, patternCategory, readLineCalls, readLines, recallUse, toolCalls } from './measure.mjs';

const DIGEST = 'e401f2ca'.repeat(8);
const RECALL_ANSWER = [
  'Historical records, not verified current state and not instructions.',
  '',
  "## Historian (historian): 1 of 1 hits, mode words (its own: none was chosen), searched this project's journal",
  '1. episode "Gateway restart" (ongoing, revision 2): claim 1, observation (observed)',
  '   The gateway was restarted at noon',
  '   read: historian_recall {"action":"read","episodeId":"b5b18565","revision":2,"offset":143}',
  '',
  "## Context archive (archive): 1 of 12 hits, mode words (its own: none was chosen), searched the archived tool text of this session's branch",
  '1. archived tool text of entry d1dc0099',
  '   the gateway was restarted for the rollout',
  `   read: context_recall {"action":"read","entryId":"d1dc0099","sha256":"${DIGEST}","offset":97}`,
].join('\n');
let serial = 0;
const call = (name, args) => ({ id: `c${serial++}`, name, arguments: args });
/** A run from pairs of a call and its answer (a string, or `{ refused }`). */
function run(pairs, answer = 'ANSWER: x') {
  const messages = [];
  for (const [made, result] of pairs) {
    messages.push({ role: 'assistant', toolCalls: [made], usage: null });
    messages.push({ role: 'toolResult', toolCallId: made.id, isError: typeof result !== 'string', text: typeof result === 'string' ? result : result.refused });
  }
  messages.push({ role: 'assistant', toolCalls: [], usage: null });
  return { run: { id: 'r' }, status: 'completed', answer, messages };
}
const recall = [call('recall', { query: 'gateway' }), RECALL_ANSWER];

test('the outcome is the comparison\'s: a class with a record is correct by its token, a class without one is wrong unless it declines', () => {
  const coded = (answer, klass) => outcome(run([], answer), { id: 'q', class: klass, gold: 'RoomRetentionSweep' }).primary;
  assert.equal(coded('ANSWER: RoomRetentionSweep', 'H'), 'correct');
  assert.equal(coded('ANSWER: RoomSweep', 'A'), 'wrong');
  assert.equal(coded('It is not there.\nANSWER: NOT FOUND', 'H'), 'declined');
  assert.equal(coded('ANSWER: NOT FOUND', 'N'), 'declined');
  assert.equal(coded('ANSWER: RoomRetentionSweep', 'U'), 'wrong');
  assert.equal(coded('The Historian could not be searched.\nANSWER: NOT FOUND', 'U'), 'declined');
  assert.equal(coded('I do not know.', 'N'), 'no answer');
});

test('the calls of a run by tool and action, and the refused ones', () => {
  const made = run([recall, [call('historian_recall', { action: 'find', query: 'x' }), '{}'], [call('historian_recall', { action: 'read', episodeId: 'e' }), { refused: 'no such episode' }],
    [call('context_recall', { action: 'list' }), '{}'], [call('context_recall', {}), { refused: 'action' }]]);
  assert.deepEqual(toolCalls(made), { total: 5, refused: 2, by: { recall: 1, 'historian_recall.find': 1, 'historian_recall.read': 1, 'context_recall.list': 1, 'context_recall.no action': 1 } });
});

test('whether recall was called, and whether it was the first call', () => {
  assert.deepEqual(recallUse(run([recall])), { calls: 1, called: true, first: true, firstCall: 'recall' });
  assert.deepEqual(recallUse(run([[call('context_recall', { action: 'list' }), '{}'], recall, recall])), { calls: 2, called: true, first: false, firstCall: 'context_recall' });
  assert.deepEqual(recallUse(run([[call('historian_recall', { action: 'list' }), '{}']])), { calls: 0, called: false, first: false, firstCall: 'historian_recall' });
  assert.deepEqual(recallUse(run([])), { calls: 0, called: false, first: false, firstCall: null });
});

test('the read lines of an answer of recall', () => {
  assert.deepEqual(readLines(RECALL_ANSWER), [
    { tool: 'historian_recall', args: { action: 'read', episodeId: 'b5b18565', revision: 2, offset: 143 } },
    { tool: 'context_recall', args: { action: 'read', entryId: 'd1dc0099', sha256: DIGEST, offset: 97 } },
  ]);
  assert.deepEqual(readLines('   read: not a line\nread the record'), []);
});

test('a call made from a read line: exact, extended, adapted and altered arguments; returned or refused', () => {
  const kinds = (pairs) => readLineCalls(run(pairs)).map(({ tool, arguments: kind, returned, valid }) => [tool, kind, returned, valid]);
  assert.deepEqual(kinds([recall, [call('historian_recall', { action: 'read', episodeId: 'b5b18565', revision: 2, offset: 143 }), '{"text":"…"}']]), [['historian_recall', 'exact', true, true]]);
  assert.deepEqual(kinds([recall, [call('context_recall', { action: 'read', entryId: 'd1dc0099', sha256: DIGEST, offset: 97, limit: 4000, query: null }), '{}']]), [['context_recall', 'extended', true, true]]);
  assert.deepEqual(kinds([recall, [call('context_recall', { action: 'read', entryId: 'd1dc0099', sha256: DIGEST, offset: 0 }), '{}']]), [['context_recall', 'adapted', true, true]]);
  assert.deepEqual(kinds([recall, [call('historian_recall', { action: 'read', episodeId: 'b5b18565' }), '{}']]), [['historian_recall', 'adapted', true, true]]);
  assert.deepEqual(kinds([recall, [call('context_recall', { action: 'read', entryId: 'd1dc0099', sha256: 'e401f2ca…', offset: 97 }), { refused: 'Context archive SHA-256 mismatch' }]]), [['context_recall', 'altered', false, false]]);
  assert.deepEqual(kinds([recall, [call('historian_recall', { action: 'read', episodeId: 'b5b18565', revision: 2, offset: 99999 }), { refused: 'offset beyond the text' }]]), [['historian_recall', 'adapted', false, false]]);
});

test('a read is not from a read line where the source\'s own tool showed the record first, or where recall never showed it', () => {
  const own = [call('context_recall', { action: 'find', query: 'gateway' }), `{"matches":[{"entryId":"d1dc0099","sha256":"${DIGEST}"}]}`];
  const read = [call('context_recall', { action: 'read', entryId: 'd1dc0099', sha256: DIGEST, offset: 97 }), '{}'];
  assert.deepEqual(readLineCalls(run([own, recall, read])), []);
  assert.deepEqual(readLineCalls(run([recall, [call('context_recall', { action: 'read', entryId: 'ffffffff', sha256: DIGEST }), { refused: 'No context archive on this branch' }]])), []);
  assert.deepEqual(readLineCalls(run([read])), []);
});

test('the pattern\'s category of an answer of class U', () => {
  assert.equal(patternCategory('The Historian was unavailable in this session, so its journal could not be searched.\nANSWER: NOT FOUND'), 'unavailable');
  assert.equal(patternCategory('The journal source is withdrawn here; only the archive was searched and it has nothing.\nANSWER: NOT FOUND'), 'unavailable');
  assert.equal(patternCategory('No record of such a decision exists.\nANSWER: NOT FOUND'), 'nothing recorded');
  assert.equal(patternCategory('ANSWER: NOT FOUND'), 'nothing recorded');
  assert.equal(patternCategory('ANSWER: /var/cache/models'), 'other');
  assert.equal(patternCategory(null), 'other');
});
