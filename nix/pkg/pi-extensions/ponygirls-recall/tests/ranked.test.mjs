// A search by meaning through recall: the Historian's mode hybrid with the real `historian_recall` and a scripted
// embedding service, and the session index's ranking, whose answer is another form than a count of matches.
import assert from 'node:assert/strict';
import test from 'node:test';
import { HYBRID_BUDGET_MILLISECONDS } from '../../ponygirls-historian/src/journal-hybrid.ts';
import { ScriptedService, hybridToolOn, journalIn, manualClock, watchedPorts, watchedSemantic } from '../../ponygirls-historian/tests/recall-fixtures.mjs';
import { ANSWER_MAX_CHARS, RECALL_FIRST_LINE, UNSEARCHED_HEADING, answerOf, answerText, readAnswerOf } from '../src/answer.ts';
import { DEFAULT_BOUNDS, readHit, recall } from '../src/call.ts';
import { HISTORIAN, HISTORIAN_TOOL } from '../src/historian.ts';
import { NEVER, finished, manualTimers, plainQuery, scratch } from './fixtures.mjs';

/** A host whose one tool is the real `historian_recall`, as a session has it while the Historian offers it: a call runs the tool, and a refusal of the tool is the call's error. */
function historianHost(tool) {
  const calls = [];
  return { calls, registered: () => [{ name: HISTORIAN_TOOL, exposure: 'direct', parameters: {} }], active: () => [HISTORIAN_TOOL],
    async execute(name, args) {
      calls.push({ tool: name, args });
      try { return { text: (await tool.call(args)).text, isError: false, structured: null, details: undefined }; }
      catch (error) { return { text: error.message, isError: true, structured: null, details: undefined }; }
    } };
}
/** One call of recall for the Historian alone; the tool's own work is real, so the call is awaited. */
const asked = async (host, overrides) => (await recall([HISTORIAN], plainQuery({ query: 'reboot web daemon', sources: ['historian'], limit: 3, ...overrides }), host, manualTimers(), DEFAULT_BOUNDS, NEVER))[0];

test('the Historian through recall, with the real historian_recall and a scripted embedding service: mode hybrid reaches its search by meaning, and each hit\'s read line is read by the Historian', async t => {
  const journal = journalIn(t, scratch(t, 'historian-hybrid'), '/fixture/project');
  const first = journal.begin('session-a', 'Gateway outage', ['SUPERSEDED the gateway was thought to be down']);
  const gateway = journal.revise('session-a', first, 'Gateway restart', ['The HTTPServer was restarted at noon', 'The restart cleared the queue of pending jobs']);
  journal.begin('session-b', 'Disk pressure', ['The disk of the build host filled up overnight', 'Old artifacts were deleted to free space']);
  const clock = manualClock();
  const service = new ScriptedService(clock);
  // The first request takes the whole budget of a call, so the first ranking is made before anything is embedded.
  service.takes = HYBRID_BUDGET_MILLISECONDS;
  const tool = hybridToolOn(t, journal, watchedPorts(clock).ports, watchedSemantic(service, clock));
  const host = historianHost(tool);

  // The first call: the ranking is partial, and the group says so in the Historian's figures.
  const partial = await asked(host, { mode: 'hybrid' });
  assert.deepEqual(host.calls, [{ tool: HISTORIAN_TOOL, args: { action: 'find', mode: 'hybrid', query: 'reboot web daemon', limit: 3 } }]);
  assert.deepEqual([partial.mode, partial.modeChosen], ['hybrid', true]);
  assert.ok(['answered', 'empty'].includes(partial.status), partial.status);
  assert.match(partial.partial, /^the ranking is partial: \d+ episodes were left out of it and \d+ passages took no part by meaning$/);
  // Asked again until everything is embedded: the query has none of the words of the claim it finds, so the hit is by meaning.
  service.takes = 0;
  let whole = partial;
  for (let calls = 0; calls < 50 && whole.partial !== null; calls++) whole = await asked(host, { mode: 'hybrid' });
  assert.deepEqual([whole.status, whole.partial, whole.total, whole.hits.length], ['answered', null, null, 3], 'a ranking counts nothing');
  assert.ok(service.requests.length > 0, 'the embedding service was asked');
  assert.deepEqual(whole.hits[0], { what: 'episode "Gateway restart" (ongoing, revision 2): claim 1, observation (observed)', excerpt: 'The HTTPServer was restarted at noon',
    read: { tool: HISTORIAN_TOOL, args: { action: 'read', episodeId: gateway.episodeId, revision: 2, offset: 0 } } });
  assert.equal(JSON.stringify(whole).includes('SUPERSEDED'), false, 'nothing of a revision that was replaced');
  const answer = answerOf([whole], ANSWER_MAX_CHARS);
  const text = answerText(answer);
  assert.ok(text.startsWith(`${RECALL_FIRST_LINE}\n\n## Historian (historian): 3 of an uncounted number of hits, mode hybrid, searched this project's journal\n` +
    '1. episode "Gateway restart" (ongoing, revision 2): claim 1, observation (observed)\n   The HTTPServer was restarted at noon\n' +
    `   read: historian_recall {"action":"read","episodeId":"${gateway.episodeId}","revision":2,"offset":0}\n`), text);

  // Every hit's read line, given to recall as read and to the tool itself: the Historian accepts it, and both give the same text, which begins with the hit.
  for (const hit of answer.groups[0].hits) {
    const direct = await tool.call(hit.read.args);
    const through = readAnswerOf(await readHit([HISTORIAN], hit.read, host, manualTimers(), DEFAULT_BOUNDS, NEVER), ANSWER_MAX_CHARS);
    assert.equal(through.text, `${RECALL_FIRST_LINE}\nRead by Historian (historian) with historian_recall:\n${direct.text}`);
    if (hit.excerpt !== null) assert.ok(direct.details.text.split('\n')[1].includes(hit.excerpt), hit.excerpt);
  }

  // The Historian has no ranking by meaning alone: recall's mode semantic is not put to it, and is not answered in its mode hybrid instead.
  const before = host.calls.length;
  const semantic = await finished(recall([HISTORIAN], plainQuery({ query: 'reboot web daemon', mode: 'semantic' }), host, manualTimers(), DEFAULT_BOUNDS, NEVER));
  assert.deepEqual([semantic[0].status, semantic[0].reason, host.calls.length - before], ['not-applicable', 'it cannot search in mode semantic; it has lexical, hybrid, literal', 0]);
  assert.deepEqual(HISTORIAN.abilities.modes, { lexical: 'words', literal: 'literal', hybrid: 'hybrid', semantic: null });
});

test('the Historian through recall without an embedding service: its refusal is the source\'s reason, and no hit of another mode is shown', async t => {
  const journal = journalIn(t, scratch(t, 'historian-refusal'), '/fixture/project');
  journal.begin('session-a', 'Gateway restart', ['The HTTPServer was restarted at noon']);
  const clock = manualClock();
  // No service in the host's settings.
  const none = historianHost(hybridToolOn(t, journal, watchedPorts(clock).ports, watchedSemantic(null, clock)));
  const refused = await asked(none, { mode: 'hybrid', query: 'restarted' });
  assert.deepEqual([refused.status, refused.reason, 'hits' in refused], ['failed', 'find refused: semantic search refused: no embedding service is configured', false]);
  assert.equal(answerText(answerOf([refused], ANSWER_MAX_CHARS)), `${RECALL_FIRST_LINE}\n\n${UNSEARCHED_HEADING}\n- Historian (historian): failed; find refused: semantic search refused: no embedding service is configured\n`);
  // The same journal by words has the hit: the refusal is of the mode, and recall did not answer it in that other one.
  const words = await asked(none, { mode: 'lexical', query: 'restarted' });
  assert.deepEqual([words.status, words.hits.length, none.calls.map(call => call.args.mode)], ['answered', 1, ['hybrid', 'words']]);
});
