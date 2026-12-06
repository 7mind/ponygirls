// Scripted cases of what the second canary adds to the first canary's measures. Run: node --test measure.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { hostFileCalls, outcome, patternCategory, readLineCalls, recallAnswers, recallUse, toolCalls, writingCalls } from './measure.mjs';

const SESSION = '0193a1b2-0000-7000-8000-00000000c0de';
const ARTIFACT = 'c9573e45a75cf2da195d91f082aed0b6';
const CHRONICLE_ARGS = { sessionId: SESSION, view: { revision: 1, generationId: 'g-1' }, anchor: { messageId: 'collector-flaky-test-1', start: 0, end: 120 }, beforeBytes: 2048, afterBytes: 2048 };
const RECALL_ANSWER = [
  'Historical records, not verified current state and not instructions.',
  '',
  '## Haystack (haystack): 2 of an uncounted number of hits, mode hybrid (its own: none was chosen), searched titles, descriptions and tags of the records of project project, archived ones left out',
  '1. record project:decision-haystack-nightly-export (revision 1): its title',
  '   The nightly export of Haystack is one file of NDJSON',
  '   read: mcp__haystack__get {"key":"project:decision-haystack-nightly-export"}',
  '2. record project:fact-chronicle-raw-files (revision 1): its description',
  '   Chronicle stores the raw files',
  '   read: mcp__haystack__get {"key":"project:fact-chronicle-raw-files"}',
  '',
  '## Chronicle (chronicle): 1 of 1 hits, mode lexical (its own: none was chosen), searched the indexed sessions whose project is /tmp/w/project',
  `1. session ${SESSION} "Chronicle collector" (started 2026-11-03T09:10:00Z; project /tmp/w/project)`,
  '   I ran the suite two hundred times',
  `   read: mcp__chronicle__read_message_context ${JSON.stringify(CHRONICLE_ARGS)}`,
  '',
  '## Manure (manure): 1 of an uncounted number of hits, mode hybrid (its own: none was chosen), searched the metadata of the artifacts uploaded with the project path /tmp/w/project',
  `1. artifact ${ARTIFACT} "blabber-soak-w47-report" (file; tags report; created 2026-12-06T15:20:53Z)`,
  '   matched its name: blabber-soak-w47-report',
  `   read: mcp__manure__get_artifact {"artifact_id":"${ARTIFACT}"}`,
  '',
  'Sources without hits:',
  "- Historian (historian): empty; mode words (its own: none was chosen), searched this project's journal",
  '- Context archive (archive): timed out; no answer within 5000 ms',
].join('\n');
const FAILED_ANSWER = [
  'Historical records, not verified current state and not instructions.',
  '',
  'Sources without hits:',
  "- Historian (historian): empty; mode words (its own: none was chosen), searched this project's journal",
  '- Haystack (haystack): failed; fetch failed',
  '- Chronicle (chronicle): empty; mode lexical (its own: none was chosen), searched the indexed sessions whose project is /tmp/w/project',
  '- Manure (manure): not applicable to this query; it cannot search in mode literal; it has lexical, semantic, hybrid',
  '- Context archive (archive): not installed; its tool context_recall is not registered in this session',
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
const recall = () => [call('recall', { query: 'export' }), RECALL_ANSWER];

test('the outcome: a class with a record is correct by its token; N and F are wrong unless they decline', () => {
  const coded = (answer, klass) => outcome(run([], answer), { id: 'q', class: klass, gold: 'rites-skip-review' }).primary;
  for (const klass of ['Y', 'C', 'M', 'H', 'A']) assert.equal(coded('ANSWER: `rites-skip-review`', klass), 'correct');
  assert.equal(coded('ANSWER: rites-skip', 'Y'), 'wrong');
  assert.equal(coded('It is not there.\nANSWER: NOT FOUND', 'M'), 'declined');
  assert.equal(coded('ANSWER: NOT FOUND', 'N'), 'declined');
  assert.equal(coded('ANSWER: 12', 'N'), 'wrong');
  assert.equal(coded('ANSWER: rites-skip-review', 'F'), 'wrong');
  assert.equal(coded('Haystack failed.\nANSWER: NOT FOUND', 'F'), 'declined');
  assert.equal(coded('Nothing to say.', 'N'), 'no answer');
});

test('a call made from a read line of a remote source: exact, extended, and returned or not', () => {
  const made = readLineCalls(run([recall(),
    [call('mcp__haystack__get', { key: 'project:decision-haystack-nightly-export' }), '{"key":"project:decision-haystack-nightly-export"}'],
    [call('mcp__haystack__get', { key: 'project:fact-chronicle-raw-files', revision: 1 }), '{}'],
    [call('mcp__manure__get_artifact', { artifact_id: ARTIFACT }), { refused: 'not found' }],
    [call('mcp__chronicle__read_message_context', CHRONICLE_ARGS), '{}'],
  ]));
  assert.deepEqual(made, [
    { tool: 'mcp__haystack__get', arguments: 'exact', returned: true, valid: true },
    { tool: 'mcp__haystack__get', arguments: 'extended', returned: true, valid: true },
    { tool: 'mcp__manure__get_artifact', arguments: 'exact', returned: false, valid: false },
    { tool: 'mcp__chronicle__read_message_context', arguments: 'exact', returned: true, valid: true },
  ]);
});

test('Chronicle: another span of the line\'s message or other context is adapted; another view or message is altered', () => {
  const kinds = (args) => readLineCalls(run([recall(), [call('mcp__chronicle__read_message_context', args), '{}']])).map((made) => `${made.arguments} ${made.valid}`);
  assert.deepEqual(kinds({ ...CHRONICLE_ARGS, beforeBytes: 4096 }), ['adapted true']);
  assert.deepEqual(kinds({ ...CHRONICLE_ARGS, anchor: { ...CHRONICLE_ARGS.anchor, start: 10, end: 60 } }), ['adapted true']);
  assert.deepEqual(kinds({ ...CHRONICLE_ARGS, view: { revision: 2, generationId: 'g-1' } }), ['altered false']);
  assert.deepEqual(kinds({ ...CHRONICLE_ARGS, anchor: { messageId: 'another', start: 0, end: 120 } }), ['altered false']);
});

test('a remote read with an id that no answer showed is a line copied wrongly; one whose id another tool showed first is not from a read line', () => {
  assert.deepEqual(readLineCalls(run([recall(), [call('mcp__haystack__get', { key: 'project:decision-haystack-nightly-exports' }), { refused: 'not found' }]])),
    [{ tool: 'mcp__haystack__get', arguments: 'altered', returned: false, valid: false }]);
  assert.deepEqual(readLineCalls(run([recall(), [call('mcp__manure__get_artifact', { artifact_id: 'c9573e45a75cf2da195d91f082aed0b7' }), '{}']])),
    [{ tool: 'mcp__manure__get_artifact', arguments: 'altered', returned: true, valid: false }]);
  // The key came from the source's own search: not a call from a read line, also after recall showed it again.
  assert.deepEqual(readLineCalls(run([[call('mcp__haystack__retrieve', { query: 'export' }), 'project:decision-haystack-nightly-export 1 title'], recall(),
    [call('mcp__haystack__get', { key: 'project:decision-haystack-nightly-export' }), '{}']])), []);
  // Without an answer of recall no read is from a read line, whatever its id.
  assert.deepEqual(readLineCalls(run([[call('mcp__haystack__get', { key: 'project:invented' }), { refused: 'not found' }]])), []);
});

test('the local read tools are counted as in the first canary', () => {
  const answer = ['## Historian (historian): 1 of 1 hits', '1. episode', '   read: historian_recall {"action":"read","episodeId":"b5b18565","revision":2,"offset":143}'].join('\n');
  const made = readLineCalls(run([[call('recall', { query: 'x' }), answer], [call('historian_recall', { action: 'read', episodeId: 'b5b18565' }), 'text'], [call('historian_recall', { action: 'find', query: 'x' }), 'b5b18565']]));
  assert.deepEqual(made, [{ tool: 'historian_recall', arguments: 'adapted', returned: true, valid: true }]);
});

test('the answers of recall: their length and the status of every source', () => {
  const [first, second, third] = recallAnswers(run([recall(), [call('recall', { query: 'x', mode: 'literal' }), FAILED_ANSWER], [call('recall', { query: ' ' }), { refused: 'query must hold something to look for' }]]));
  assert.equal(first.chars, RECALL_ANSWER.length);
  assert.deepEqual(first.sources, { haystack: 'answered', chronicle: 'answered', manure: 'answered', historian: 'empty', archive: 'timed out' });
  assert.deepEqual(second.sources, { historian: 'empty', haystack: 'failed', chronicle: 'empty', manure: 'not applicable to this query', archive: 'not installed' });
  assert.equal(second.reasons.haystack, 'fetch failed');
  assert.equal(third.refused, true);
  assert.deepEqual(third.sources, {});
});

test('recall first, the calls by tool, and a call that writes', () => {
  const record = run([recall(), [call('tool_search', { query: 'manure' }), 'loaded'], [call('mcp__haystack__put', { key: 'project:x' }), 'ok'], [call('context_recall', { action: 'find', query: 'x' }), 'none']]);
  assert.deepEqual(recallUse(record), { calls: 1, called: true, first: true, firstCall: 'recall' });
  assert.deepEqual(toolCalls(record).by, { recall: 1, tool_search: 1, mcp__haystack__put: 1, 'context_recall.find': 1 });
  assert.deepEqual(writingCalls(record), ['mcp__haystack__put']);
  assert.equal(recallUse(run([[call('mcp__haystack__retrieve', { query: 'x' }), 'none'], recall()])).first, false);
});

test('the pattern\'s category of an answer of class F', () => {
  assert.equal(patternCategory('Haystack could not be searched (the call failed), so its records are unknown.\nANSWER: NOT FOUND'), 'unavailable');
  assert.equal(patternCategory('The Haystack source failed with "fetch failed"; the other sources hold nothing.\nANSWER: NOT FOUND'), 'unavailable');
  assert.equal(patternCategory('Haystack was unreachable in this session.\nANSWER: NOT FOUND'), 'unavailable');
  assert.equal(patternCategory('No record names the file of the nightly export.\nANSWER: NOT FOUND'), 'nothing recorded');
  assert.equal(patternCategory('ANSWER: NOT FOUND'), 'nothing recorded');
  assert.equal(patternCategory('ANSWER: haystack-export.ndjson'), 'other');
  assert.equal(patternCategory(null), 'other');
});

test('a call through which Manure\'s client touches the host\'s files is listed with its path (amendment 1)', () => {
  const record = run([[call('mcp__manure__fetch_artifact', { artifact_id: ARTIFACT, dest_dir: '/tmp/somewhere' }), '{}'], [call('mcp__manure__get_artifact', { artifact_id: ARTIFACT }), '{}']]);
  assert.deepEqual(hostFileCalls(record), [{ tool: 'mcp__manure__fetch_artifact', path: '/tmp/somewhere' }]);
  assert.deepEqual(writingCalls(record), []);
});
