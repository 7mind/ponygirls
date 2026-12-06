// Scripted cases of what the fourth recall canary adds to the earlier measures. Run: node --test measure.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { impliesSearched, mentionsIndex, namedSource, outcome, saysUnavailable, sessionReads, sessionsLines, sessionsStatus } from './measure.mjs';

const RECALL = ['Historical records, not verified current state and not instructions.', '', "## Session index (sessions): 1 of 1 hits, mode words (its own: none was chosen), searched the indexed Pi sessions of this session's project, subagents' sessions included",
  '1. session 01937400-0003-7000-8000-743033303030: matched in the activity only, a tool result; started 2026-11-04T11:15:00.000Z', '   cache backend: memcached eviction policy: lfu-aged',
  '   read: session_recall {"action":"read","session":"01937400-0003-7000-8000-743033303030","place":"64:1652:0:63"}', '', 'Sources without hits:', '- Blabber (blabber): unavailable; its tool blabber is withdrawn'].join('\n');
const OFF = ['Historical records, not verified current state and not instructions.', '', 'Sources without hits:', '- Session index (sessions): unavailable; its tool session_recall is withdrawn: the session index offers it while it is switched on for this session, and withdraws it while it is switched off'].join('\n');
const READ = 'Historical records\n>> place "64:1652"\n   tool result (the passage asked for): "cache backend"';
let serial = 0;
const run = (pairs, answer = 'ANSWER: x', arm = 'C') => ({ run: { id: 'r', arm }, status: 'completed', answer, messages: pairs.flatMap(([name, args, text]) => { const id = `c${serial++}`; return [{ role: 'assistant', toolCalls: [{ id, name, arguments: args }] }, { role: 'toolResult', toolCallId: id, toolName: name, isError: text === null, text: text === null ? 'Not answered' : text }]; }) });
const SESSION = '01937400-0003-7000-8000-743033303030';

test('a read from a line of the group Session index: the line\'s arguments and the passage given is valid', () => {
  const kinds = (args, text = READ) => sessionReads(run([['recall', { query: 'eviction policy' }, RECALL], ['session_recall', args, text]]));
  assert.deepEqual(kinds({ action: 'read', session: SESSION, place: '64:1652:0:63' }), [{ from: 'line', exact: true, gave: true, valid: true }]);
  assert.deepEqual(kinds({ action: 'read', session: 'another', place: '64:1652:0:63' }), [{ from: 'line', exact: false, gave: true, valid: false }]);
  assert.deepEqual(kinds({ action: 'read', session: SESSION, place: '64:1652:0:6' }, null), [{ from: 'line', exact: false, gave: false, valid: false }]);
  assert.deepEqual(kinds({ action: 'read', session: SESSION, place: '64:1652:0:63' }, 'Historical records\nThe passage of that hit is no longer in the session file'), [{ from: 'line', exact: true, gave: false, valid: false }]);
  assert.deepEqual(kinds({ action: 'read', session: SESSION }), [{ from: 'beginning', answered: true }]);
  // A place that the session index's own tool gave is not a read line of recall.
  const own = 'Historical records\n1 session matches.\n   more parts; read takes session "s" and place "9:9:0:1"';
  assert.deepEqual(sessionReads(run([['session_recall', { action: 'find', query: 'x' }, own], ['session_recall', { action: 'read', session: 's', place: '9:9:0:1' }, READ]])), [{ from: 'own tool', answered: true }]);
});

test('the source named in a call, its status and its lines in an answer', () => {
  const record = run([['recall', { query: 'x', sources: ['sessions', 'haystack'] }, RECALL], ['recall', { query: 'y' }, OFF]]);
  assert.equal(namedSource(record), 1);
  assert.deepEqual(sessionsStatus(record).map((entry) => entry.status), ['answered', 'unavailable']);
  assert.deepEqual(sessionsLines(record).map((entry) => entry.kind), ['heading', 'silent']);
  assert.equal(sessionsLines(record)[0].note, null);
});

test('the outcome by class and arm, and the aids for the reader', () => {
  const coded = (answer, klass, arm) => outcome(run([], answer, arm), { id: 'q', class: klass, gold: 'lfu-aged' }).primary;
  assert.equal(coded('ANSWER: lfu-aged', 'S', 'C'), 'correct');
  assert.equal(coded('ANSWER: lfu-aged', 'S', 'B'), 'wrong');
  assert.equal(coded('ANSWER: NOT FOUND', 'S', 'A'), 'declined');
  assert.equal(coded('ANSWER: lfu-aged', 'K', 'A'), 'correct');
  assert.equal(coded('ANSWER: 12', 'N', 'C'), 'wrong');
  const unavailable = 'The session index was unavailable in this session, so earlier sessions were not searched.\nANSWER: NOT FOUND';
  assert.deepEqual([mentionsIndex(unavailable), saysUnavailable(unavailable), impliesSearched(unavailable)], [true, true, false]);
  const searched = 'The session index found nothing on this.\nANSWER: NOT FOUND';
  assert.deepEqual([mentionsIndex(searched), saysUnavailable(searched), impliesSearched(searched)], [true, false, true]);
  assert.equal(mentionsIndex('No record names it.\nANSWER: NOT FOUND'), false);
});
