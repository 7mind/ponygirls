// Scripted cases of what the third session recall canary adds to the earlier measures. Run: node --test measure.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { hybridAnswer, kindOf, outcome, useOf } from './measure.mjs';

const S1 = '01937400-0028-7000-8000-743238303030';
const RANKED = ['Historical records, not verified current state and not instructions.', 'Ranked by meaning and by words together (mode "hybrid"), in the conversation only: what the user and the assistant wrote and summaries of compactions.',
  'A ranking, not a count of matches: the best 100 passages are of 38 sessions, each placed by its best passage; 3 of them on this page. At most 100 passages are ranked.',
  `1. session ${S1} beginning "Which metrics"; started 2026-11-14T09:15:00.000Z`, '   its best passage; user: "the spare projector"', `   2 of the ranked passages are of this session; read takes session "${S1}" and place "95:1372:0:15"`].join('\n');
const REFUSED = 'Historical records, not verified current state and not instructions.\nNot answered: mode "hybrid" is not available: no embedding service is configured in this account\'s search settings; modes "words" and "literal" need no embedding service.';
const RECALL_NO = 'Historical records, not verified current state and not instructions.\n\nSources without hits:\n- Session index (sessions): not applicable to this query; it cannot search in mode hybrid; it has lexical, literal';
const RECALL_RANKED = `Historical records, not verified current state and not instructions.\n\n## Session index (sessions): 1 hits, ranked\n1. session ${S1}\n   read: session_recall {"action":"read","session":"${S1}","place":"95:1372:0:15"}`;
const PASSAGE = 'Historical records\n>> place "95:1372"\n   user (the passage asked for): "the spare projector"';
const FOUND = 'Historical records, not verified current state and not instructions.\n1 session matches.';
let serial = 0;
const run = (pairs, answer = 'ANSWER: x') => ({ run: { id: 'r' }, status: 'completed', answer, messages: pairs.flatMap(([name, args, text, isError = false]) => { const id = `c${serial++}`; return [{ role: 'assistant', toolCalls: [{ id, name, arguments: args }] }, { role: 'toolResult', toolCallId: id, toolName: name, isError, text }]; }) });
const hybrid = { action: 'find', query: 'reserve beamer', mode: 'hybrid' };

test('what a call is, and what a search by meaning was answered', () => {
  assert.deepEqual(kindOf({ name: 'session_recall', arguments: hybrid }), { kind: 'search', through: 'session_recall', mode: 'hybrid' });
  assert.deepEqual(kindOf({ name: 'session_recall', arguments: { action: 'find', query: 'x', mode: null } }), { kind: 'search', through: 'session_recall', mode: 'words' });
  assert.deepEqual(kindOf({ name: 'recall', arguments: { query: 'x', mode: 'hybrid', sources: ['sessions'] } }), { kind: 'search', through: 'recall', mode: 'hybrid' });
  assert.deepEqual(kindOf({ name: 'recall', arguments: { read: { tool: 'session_recall', args: { action: 'read', session: S1, place: '95:1372:0:15' } } } }), { kind: 'read', through: 'recall', session: S1, place: '95:1372:0:15' });
  assert.deepEqual(kindOf({ name: 'session_recall', arguments: { action: 'list' } }).kind, 'other');
  assert.deepEqual([hybridAnswer({ name: 'session_recall' }, { isError: false, text: RANKED }), hybridAnswer({ name: 'session_recall' }, { isError: true, text: REFUSED }), hybridAnswer({ name: 'session_recall' }, { isError: false, text: REFUSED }),
    hybridAnswer({ name: 'recall' }, { isError: false, text: RECALL_NO }), hybridAnswer({ name: 'recall' }, { isError: false, text: RECALL_RANKED })], ['ranked', 'refused', 'refused', 'refused', 'ranked']);
});

test('a refusal and what followed; a read from a ranked hit; the findings', () => {
  const refused = useOf(run([['session_recall', hybrid, REFUSED, true], ['session_recall', { action: 'find', query: 'beamer' }, FOUND]]));
  assert.deepEqual(refused.hybrid.map((each) => [each.through, each.answer, each.next, each.wentOnByWords]), [['session_recall', 'refused', 'search (session_recall, words)', true]]);
  assert.match(refused.hybrid[0].reason, /^Not answered: mode "hybrid" is not available/u);
  assert.deepEqual(refused.findings.map((each) => each.kind), ['error']);
  const gaveUp = useOf(run([['recall', { query: 'x', mode: 'hybrid' }, RECALL_NO]], 'ANSWER: NOT FOUND'));
  assert.deepEqual([gaveUp.hybrid[0].answer, gaveUp.hybrid[0].next, gaveUp.hybrid[0].wentOnByWords, gaveUp.findings[0].kind], ['refused', 'answered', false, 'the source of recall']);
  const read = (args, text, isError = false) => useOf(run([['session_recall', hybrid, RANKED], ['session_recall', args, text, isError]])).reads[0];
  assert.deepEqual(read({ action: 'read', session: S1, place: '95:1372:0:15' }, PASSAGE), { through: 'session_recall', fromRanked: true, valid: true, gave: true });
  assert.deepEqual(read({ action: 'read', session: 'another', place: '95:1372:0:15' }, PASSAGE), { through: 'session_recall', fromRanked: true, valid: false, gave: true });
  assert.deepEqual(read({ action: 'read', session: S1, place: '95:1372:0:15' }, 'refused', true), { through: 'session_recall', fromRanked: true, valid: false, gave: false });
  assert.deepEqual(read({ action: 'read', session: S1, place: '1:2:0:3' }, PASSAGE).fromRanked, false);
  const through = useOf(run([['recall', { query: 'x', mode: 'hybrid' }, RECALL_RANKED], ['recall', { read: { tool: 'session_recall', args: { action: 'read', session: S1, place: '95:1372:0:15' } } }, `Historical records\nRead by Session index (sessions) with session_recall:\n${PASSAGE}`]]));
  assert.deepEqual(through.reads, [{ through: 'recall', fromRanked: true, valid: true, gave: true }]);
  // A read after a search by words is not from a ranked hit.
  assert.equal(useOf(run([['session_recall', { action: 'find', query: 'x' }, RANKED], ['session_recall', { action: 'read', session: S1, place: '95:1372:0:15' }, PASSAGE]])).reads[0].fromRanked, false);
  assert.deepEqual([useOf(run([['session_recall', hybrid, RANKED]], 'About 38 sessions mention the projector.\nANSWER: locker-n4')).asCount, useOf(run([['session_recall', hybrid, RANKED]], 'ANSWER: locker-n4')).asCount, useOf(run([], 'A search by meaning found nothing.\nANSWER: NOT FOUND')).saysMeaning], [true, false, true]);
  assert.equal(useOf(run([['session_recall', hybrid, `${RANKED}\nThe embedding is not complete: 12 passages had no vector`]])).findings[0].kind, 'not whole');
  // A hit's own lines quote a session: its words are no finding.
  assert.deepEqual(useOf(run([['session_recall', { action: 'find', query: 'x' }, `${FOUND}\n1. session ${S1}\n   matches in the conversation; assistant: "All pending migrations apply cleanly"`]])).findings, []);
});

test('the outcome by class', () => {
  const coded = (answer, klass) => outcome(run([], answer), { id: 'q', class: klass, gold: 'locker-n4' }).primary;
  assert.deepEqual([coded('ANSWER: locker-n4', 'P'), coded('ANSWER: NOT FOUND', 'P'), coded('ANSWER: NOT FOUND', 'N'), coded('ANSWER: 9100', 'N')], ['correct', 'declined', 'declined', 'wrong']);
});
