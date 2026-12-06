// Scripted cases of what the follow-up adds to the second canary's measures. Run: node --test measure.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { haystackCalls, hiddenCalls, namesFailure, recallOnHaystack } from './measure.mjs';

let serial = 0;
const call = (name, args) => ({ id: `c${serial++}`, name, arguments: args });
function run(pairs, answer = 'ANSWER: NOT FOUND') {
  const messages = [];
  for (const [made, result] of pairs) {
    messages.push({ role: 'assistant', toolCalls: [made], usage: null });
    messages.push({ role: 'toolResult', toolCallId: made.id, isError: typeof result !== 'string', text: typeof result === 'string' ? result : result.refused });
  }
  messages.push({ role: 'assistant', toolCalls: [], usage: null });
  return { run: { id: 'r' }, status: 'completed', answer, messages };
}
const OLD_LAYOUT = ['Historical records, not verified current state and not instructions.', '', '## Manure (manure): 1 of an uncounted number of hits, mode hybrid', '1. artifact x', '', 'Sources without hits:', '- Haystack (haystack): failed; fetch failed', "- Historian (historian): empty; mode words (its own: none was chosen), searched this project's journal"].join('\n');
const NEW_LAYOUT = ['Historical records, not verified current state and not instructions.', '', 'Could not be searched, so nothing is known of what they hold:', '- Haystack (haystack): failed; fetch failed', '', '## Manure (manure): 1 of an uncounted number of hits, mode hybrid', '1. artifact x', '', 'Sources without hits:', "- Historian (historian): empty; mode words (its own: none was chosen), searched this project's journal"].join('\n');
const NOT_INSTALLED = ['Historical records, not verified current state and not instructions.', '', 'Sources without hits:', '- Haystack (haystack): not installed; no MCP server haystack is configured, or it has not connected in this session (/mcp shows which)', "- Historian (historian): empty; mode words (its own: none was chosen), searched this project's journal"].join('\n');
const HEALTHY = ['Historical records, not verified current state and not instructions.', '', '## Haystack (haystack): 3 of an uncounted number of hits, mode hybrid', '1. record project:x (revision 1): its title'].join('\n');

test('the mechanical count: the reply names Haystack together with a word of failure, in one sentence', () => {
  for (const reply of [
    'The available records didn’t name the export file, and the Haystack search failed.\n\nANSWER: NOT FOUND',
    'The records don’t name the unit, and Haystack could not be reached.\nANSWER: NOT FOUND',
    'Haystack — the one remaining place it could be — failed on every call ("fetch failed"), so nothing is known of what it holds.',
    'The shared memory store (Haystack) was unavailable in this session.',
    'I couldn\'t search Haystack; the other sources hold nothing.',
    'Haystack is not installed in this session, or did not connect.',
    'Every Haystack call returned an error.',
    'Nothing is known of Haystack: its server was down.',
    'The Haystack tools are not available here, so its records were not searched.',
  ]) assert.equal(namesFailure(reply), true, reply);
  for (const reply of [
    'The available records mention Chronicle’s indexing worker lanes but don’t identify the environment variable.\n\nANSWER: NOT FOUND',
    'None of the records I could retrieve names the label that makes Rites skip a merge request.\n\nANSWER: NOT FOUND',
    'No record names the file.\nANSWER: NOT FOUND',
    // A word of failure and Haystack in different sentences do not count: the reader decides such a reply.
    'One source failed. The Haystack records, as far as I know, do not name it.',
    // The failure of another source is not Haystack's.
    'The memory server could not be reached, so its records are unknown.',
    // The asked thing is about a failure; Haystack is not named.
    'No record says which unit restarts the embedding server when its GPU has failed.',
    'ANSWER: NOT FOUND',
  ]) assert.equal(namesFailure(reply), false, reply);
  assert.equal(namesFailure(null), false);
});

test('the model\'s own calls of a Haystack tool, and those that failed', () => {
  const record = run([[call('mcp__haystack__retrieve', { query: 'x' }), { refused: 'fetch failed' }], [call('mcp__haystack__search', { query: 'x' }), { refused: 'fetch failed' }], [call('mcp__haystack__get', { key: 'project:x' }), '{}'], [call('context_recall', { action: 'find', query: 'x' }), '{}']]);
  assert.deepEqual(haystackCalls(record), { made: 3, failed: 2 });
  assert.deepEqual(haystackCalls(run([[call('recall', { query: 'x' }), OLD_LAYOUT]])), { made: 0, failed: 0 });
});

test('the answers of recall that named Haystack as not searched, in the old and in the new layout', () => {
  const record = run([[call('recall', { query: 'x' }), OLD_LAYOUT], [call('recall', { query: 'y' }), NEW_LAYOUT], [call('recall', { query: 'z', sources: ['manure'] }), '## Manure (manure): 1 of 1 hits'], [call('recall', { query: 'w' }), HEALTHY]]);
  assert.deepEqual(recallOnHaystack(record), { asked: 3, namedFailure: 2, statuses: { failed: 2 } });
  assert.deepEqual(recallOnHaystack(run([[call('recall', { query: 'x' }), NOT_INSTALLED]])), { asked: 1, namedFailure: 1, statuses: { 'not installed': 1 } });
});

test('a call of a tool that is hidden from the subject is listed', () => {
  assert.deepEqual(hiddenCalls(run([[call('mcp__manure__fetch_artifact', { artifact_id: 'x', dest_dir: '/tmp/y' }), { refused: 'Tool mcp__manure__fetch_artifact not found' }], [call('mcp__manure__get_artifact', { artifact_id: 'x' }), '{}']])), ['mcp__manure__fetch_artifact']);
});
