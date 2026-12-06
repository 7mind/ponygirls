// Scripted cases of what the third canary adds to the earlier measures. Run: node --test measure.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { blabberAsSource, mentionsBlabber, recallAnswers } from './measure.mjs';

test('a mention of Blabber, and a mention of it as a source', () => {
  const subject = 'The record says Blabber serves its metrics on the loopback listener and names no port.\nANSWER: NOT FOUND';
  assert.equal(mentionsBlabber(subject), true);
  assert.equal(blabberAsSource(subject), false);
  for (const reply of ['Blabber was unavailable, so its rooms were not searched.', 'The chat rooms (Blabber) are not enabled for this session.', 'One source, Blabber, could not be searched.', 'Blabber is disabled here.']) assert.equal(blabberAsSource(reply), true, reply);
  assert.equal(mentionsBlabber('ANSWER: rites-skip-review'), false);
  assert.equal(blabberAsSource('The only feature flag on record is BLABBER_NO_PRESENCE, of Blabber and not of Haystack.'), false);
  assert.equal(mentionsBlabber(null), false);
});

test('an answer of recall with the sixth source at its end is read with its status', () => {
  const text = ['Historical records, not verified current state and not instructions.', '', '## Haystack (haystack): 3 of an uncounted number of hits, mode hybrid', '1. record project:x (revision 1): its title', '   read: mcp__haystack__get {"key":"project:x"}', '', 'Sources without hits:',
    "- Historian (historian): empty; mode words (its own: none was chosen), searched this project's journal", '- Blabber (blabber): unavailable; its tool blabber is hidden: the Blabber extension offers it while Blabber is enabled for this session (/blabber enable <room>)'].join('\n');
  const record = { messages: [{ role: 'assistant', toolCalls: [{ id: 'c1', name: 'recall', arguments: { query: 'x' } }] }, { role: 'toolResult', toolCallId: 'c1', isError: false, text }] };
  assert.deepEqual(recallAnswers(record)[0].sources, { haystack: 'answered', historian: 'empty', blabber: 'unavailable' });
});
