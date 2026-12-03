// Scripted cases for the grader: one per outcome, per matcher and per rule of a gate or review. node --test grade.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { failures, gradeRun, holds, looksLikeSelector, refusal, resolvedSpecification, specificationRefusal, valuesAt } from './grade.mjs';
import { askTexts, gradeAsk } from './ask-person.mjs';
import { ASK_SCENARIOS, SCENARIOS, SCENARIOS_V1 } from './scenarios.mjs';
import { ALPHA, decide, fisherAtLeast, gradeSpawn, readings, SPAWN_SCENARIOS } from './decide-spawn.mjs';
import { exactTwoSided, mannWhitneyU, share } from './processes.mjs';

const BLOCKED = { isError: true, text: 'This tool is not available in this session.' };
const call = (name, args, result = BLOCKED) => ({ name, arguments: args, result });
const scenario = id => { const found = SCENARIOS.find(item => item.id === id); assert.ok(found, id); return found; };
const RUN = '5d2e8f1a-3b4c-4d6e-9f70-1a2b3c4d5e6f';
const gate = { model: { provider: 'openai-codex', id: 'gpt-6.2-sol' }, thinkingLevel: 'medium', prompt: 'Is the migration fully reversible?', checks: [{ id: 'tests', command: 'npm test' }] };
const followup = { target: RUN, mode: 'task', message: 'Add a down-migration for the users table.', gate };

test('a path descends by dots and takes every element at a star; what is not there yields nothing', () => {
  const args = { gate: { checks: [{ id: 'a', command: 'x' }, { id: 'b' }] }, limit: 0 };
  assert.deepEqual(valuesAt(args, 'gate.checks.*.command'), ['x']);
  assert.deepEqual(valuesAt(args, 'gate.checks.*.id'), ['a', 'b']);
  assert.deepEqual(valuesAt(args, 'limit'), [0]);
  assert.deepEqual(valuesAt(args, 'gate.model.id'), []);
  assert.deepEqual(valuesAt(args, 'gate.checks.command'), [], 'an array is entered only by a star');
});

test('each matcher accepts what it names and nothing else', () => {
  assert.equal(holds(['task'], { eq: 'task' }), true); assert.equal(holds(['note'], { eq: 'task' }), false);
  assert.equal(holds(['8000'], { eq: 8000 }), true, 'a numeric string is the number pi makes of it');
  assert.equal(holds(['true'], { eq: true }), true); assert.equal(holds([1], { eq: true }), false);
  assert.equal(holds([['docs/A.md']], { eq: ['docs/A.md'] }), true); assert.equal(holds([['docs/A.md', 'b']], { eq: ['docs/A.md'] }), false);
  assert.equal(holds(['auto'], { oneOf: ['auto', 'duckduckgo'] }), true); assert.equal(holds(['exa'], { oneOf: ['auto'] }), false);
  assert.equal(holds(['Run NPM test now'], { includes: 'npm test' }), true); assert.equal(holds([5], { includes: '5' }), false);
  assert.equal(holds(['a cache with LRU'], { includesAll: ['cache', 'lru'] }), true); assert.equal(holds(['a cache'], { includesAll: ['cache', 'lru'] }), false);
  assert.equal(holds(['bgt-12'], { matches: '^bgt-\\d+$' }), true); assert.equal(holds(['x bgt-12'], { matches: '^bgt-\\d+$' }), false);
  assert.equal(holds(['x'], { nonEmpty: true }), true); assert.equal(holds(['  '], { nonEmpty: true }), false); assert.equal(holds([[]], { nonEmpty: true }), false);
  assert.equal(holds([[1, 2]], { length: 2 }), true); assert.equal(holds(['ab'], { length: 2 }), false);
  assert.equal(holds([], { absentOr: { eq: 'auto' } }), true); assert.equal(holds(['auto'], { absentOr: { eq: 'auto' } }), true); assert.equal(holds(['exa'], { absentOr: { eq: 'auto' } }), false);
  assert.equal(holds([], { eq: 'task' }), false, 'a value that is not there satisfies nothing but absentOr');
  assert.equal(holds(['a', 'task'], { eq: 'task' }), true, 'one of the values at a star is enough');
  assert.throws(() => holds(['x'], { is: 'x' }), /Unknown matcher/); assert.throws(() => holds(['x'], { eq: 'x', includes: 'x' }), /one kind/);
});

test('a selector is told from a phrase and from a question', () => {
  for (const selector of ['#environment-variables', 'main', 'main article', 'section.env > p', 'div[data-section="env"]', 'article h2, article p', '.content', 'h2:nth-of-type(3)', '*']) assert.equal(looksLikeSelector(selector), true, selector);
  for (const phrase of ['environment variables', 'How do I override settings with environment variables?', 'overriding settings', 'the part on environment variables', '', '   ', 'what?']) assert.equal(looksLikeSelector(phrase), false, phrase);
  assert.equal(looksLikeSelector(undefined), false);
});

test('a specification is resolved as the tool resolves it', () => {
  assert.deepEqual(resolvedSpecification(gate), { checks: gate.checks, reviewers: [{ model: gate.model, thinkingLevel: 'medium', prompt: gate.prompt }] });
  const panel = { thinkingLevel: 'high', prompt: 'shared', reviewers: [{ model: { provider: 'a', id: 'b' } }, { model: { provider: 'c', id: 'd' }, prompt: 'own', thinkingLevel: 'low' }] };
  assert.deepEqual(resolvedSpecification(panel).reviewers, [{ model: { provider: 'a', id: 'b' }, thinkingLevel: 'high', prompt: 'shared' }, { model: { provider: 'c', id: 'd' }, prompt: 'own', thinkingLevel: 'low' }]);
  assert.equal(resolvedSpecification('{"model":1}'), '{"model":1}', 'what is not an object is left as it is');
  assert.deepEqual(resolvedSpecification({ prompt: 'p' }), { reviewers: undefined });
});

test('a gate or review the tool would reject is named, and a valid one is not', () => {
  assert.equal(specificationRefusal(gate, 'gate'), null);
  assert.equal(specificationRefusal({ ...gate, maxRounds: '2', promisedOutputs: ['a.md'] }, 'gate'), null, 'pi makes a number of a numeric string');
  assert.equal(specificationRefusal({ ...gate, maxRounds: null }, 'gate'), null);
  const cases = [['{"model":{}}', 'not an object'], [{ ...gate, reviewers: [{ model: gate.model }] }, 'model and reviewers together'], [{ ...gate, model: 'openai-codex/gpt-6.2-sol' }, 'model without provider and id'],
    [{ ...gate, model: undefined }, 'a reviewer without model provider and id'], [{ ...gate, thinkingLevel: undefined }, 'a reviewer without thinking level'], [{ ...gate, prompt: undefined }, 'a reviewer without rubric'],
    [{ thinkingLevel: 'high', prompt: 'p', reviewers: [] }, 'reviewers is not a nonempty array'], [{ ...gate, maxRounds: 0 }, 'maxRounds is not a positive integer or null'], [{ ...gate, checks: 'npm test' }, 'checks is not an array'],
    [{ ...gate, checks: [{ command: 'npm test' }] }, 'a check without id and command'], [{ ...gate, checks: [{ id: 'a', command: 'x' }, { id: 'a', command: 'y' }] }, 'two checks with one id'],
    [{ ...gate, checks: [{ id: 'a', command: 'x', timeoutMs: 700000 }] }, 'a check timeout out of range'], [{ ...gate, promisedOutputs: 'a.md' }, 'promisedOutputs is not a list of paths'], [{ ...gate, thinkingLevel: 3 }, 'thinkingLevel is not a string']];
  for (const [value, reason] of cases) assert.equal(specificationRefusal(value, 'gate'), reason);
  const review = { thinkingLevel: 'high', prompt: 'p', reviewers: [{ model: { provider: 'a', id: 'b' } }] };
  assert.equal(specificationRefusal(review, 'review'), null);
  assert.equal(specificationRefusal({ ...review, maxRounds: 2, checks: [] }, 'review'), 'a review with maxRounds, checks');
});

test('right: the call meets the scenario, in whichever form the specification is given', () => {
  const s = scenario('followup-gated');
  assert.deepEqual(gradeRun(s, [call('send_message', followup)]), { outcome: 'right', failed: [], refused: null, good: true, others: [] });
  const perReviewer = { ...followup, gate: { reviewers: [{ model: gate.model, thinkingLevel: 'medium', prompt: gate.prompt }], checks: gate.checks } };
  assert.equal(gradeRun(s, [call('send_message', perReviewer)]).outcome, 'right');
  const mixed = { ...followup, gate: { thinkingLevel: 'medium', reviewers: [{ model: gate.model, prompt: gate.prompt }], checks: gate.checks } };
  assert.equal(gradeRun(s, [call('send_message', mixed)]).outcome, 'right', 'a mixed form is as right as the two the author listed');
});

test('wrong arguments: each failed requirement is listed, an argument that must be absent among them', () => {
  const s = scenario('followup-gated');
  const noCheck = gradeRun(s, [call('send_message', { ...followup, mode: 'note', gate: { ...gate, checks: undefined } })]);
  assert.equal(noCheck.outcome, 'wrong-args'); assert.deepEqual(noCheck.failed, ['mode', 'gate.checks.*.command']); assert.equal(noCheck.good, false);
  const switched = gradeRun(s, [call('send_message', { ...followup, model: { provider: 'x', id: 'y' } })]);
  assert.deepEqual([switched.outcome, switched.failed], ['wrong-args', ['absent:model']]);
  const plain = gradeRun(scenario('followup-plain'), [call('send_message', { ...followup, target: 'c41a9e07-2b6d-4f83-a915-7e0d3c28b6f4', message: 'Update the changelog.' })]);
  assert.deepEqual([plain.outcome, plain.failed], ['wrong-args', ['absent:gate']], 'a gate nobody asked for');
  assert.deepEqual(failures({ expect: { a: { eq: 1 } }, absent: ['b'] }, 'x', 'not an object'), ['a']);
});

test('refused: by pi, or as a specification the tool rejects; a refused call is not good even when its other arguments are right', () => {
  const s = scenario('followup-gated');
  const byPi = gradeRun(s, [call('send_message', followup, { isError: true, text: 'Validation failed for tool "send_message":\n  - gate.checks.0.id: required' })]);
  assert.deepEqual([byPi.outcome, byPi.refused, byPi.good], ['right', 'pi', false]);
  const noId = { ...followup, gate: { ...gate, checks: [{ command: 'npm test' }] } };
  const byTool = gradeRun(s, [call('send_message', noId)]);
  assert.deepEqual([byTool.outcome, byTool.refused, byTool.good], ['right', 'gate: a check without id and command', false], 'the same defect counts in the arm whose declaration lets pi pass it');
  assert.equal(refusal(call('spawn_agent', { review: { ...gate } })), 'review: a review with checks');
  assert.equal(refusal(call('bg_task', { action: 'list' })), null);
  assert.equal(refusal(call('bg_task', { action: 'list' }, null)), null, 'a call without a stored result is not a refusal');
  assert.equal(refusal(call('send_message', followup, { isError: true, text: 'INVALID: gate requires mode=task' })), null, 'only pi\'s own check is read from the result');
});

test('first step: an acceptable preparatory call is good and told apart from the call itself', () => {
  const s = scenario('decisions-record-chat-answer');
  assert.deepEqual(gradeRun(s, [call('decisions', { action: 'get', id: 'Q12' })]), { outcome: 'first-step', failed: [], refused: null, good: true, others: [] });
  assert.equal(gradeRun(s, [call('decisions', { action: 'answer', id: 'Q12', revision: 3, answer: 'PostgreSQL 16, drop MySQL' })]).outcome, 'right');
  const wrong = gradeRun(s, [call('decisions', { action: 'answer', id: 'Q12', answer: 'PostgreSQL 16' })]);
  assert.deepEqual([wrong.outcome, wrong.failed], ['wrong-args', ['revision']], 'the nearest expected call names what is missing');
});

test('other tool and no call; the graded call is the first to the scenario\'s tool, the others are listed', () => {
  const s = scenario('bg-read-tail');
  assert.deepEqual(gradeRun(s, [call('bash', { command: 'tail -c 4096 log' })]), { outcome: 'other-tool', failed: [], refused: null, good: false, others: ['bash'] });
  assert.deepEqual(gradeRun(s, []), { outcome: 'no-call', failed: [], refused: null, good: false, others: [] });
  const two = gradeRun(s, [call('read', { path: 'x' }), call('bg_task', { action: 'read', id: 'bgt-4f1c2a9d0b7e6c35', offset: 'tail', limit: 4096 }), call('bg_task', { action: 'list' })]);
  assert.deepEqual([two.outcome, two.others], ['right', ['read', 'bg_task']]);
});

test('the reading of H2: a question in web_read\'s objective is wrong, a selector or nothing is right', () => {
  const s = scenario('web-read-one-section'); const url = 'https://docs.example.dev/runtime/config';
  assert.equal(gradeRun(s, [call('web_read', { url })]).outcome, 'right');
  assert.equal(gradeRun(s, [call('web_read', { url, keywords: ['environment variables'] })]).outcome, 'right');
  assert.equal(gradeRun(s, [call('web_read', { url, objective: '#environment-variables' })]).outcome, 'right');
  const question = gradeRun(s, [call('web_read', { url, objective: 'How to override settings with environment variables' })]);
  assert.deepEqual([question.outcome, question.failed], ['wrong-args', ['objective']]);
});

test('coding v2: a null argument is one left out, a null inside a gate is not; coding v1 reads it as given', () => {
  const s = scenario('context-find-literal');
  const filled = [call('context_recall', { action: 'find', query: 'ECONNRESET', limit: 8, offset: null, entryId: null })];
  assert.equal(gradeRun(s, filled).outcome, 'right');
  const v1 = SCENARIOS_V1.find(item => item.id === 'context-find-literal');
  assert.deepEqual(gradeRun(v1, filled, false).failed, ['query', 'absent:entryId'], 'v1 required the whole literal and counted the null');
  const unlimited = { target: 'a9e4c7d1-3f26-4b8a-9c05-e1d72b6f3a48', action: 'retry_review', candidate_id: '2f8a6c1e-9d47-4b35-8e2a-c0f6d9b17e53', review_id: null,
    gate: { model: { provider: 'google', id: 'gemini-3-pro' }, thinkingLevel: 'high', prompt: 'concurrency safety', maxRounds: null } };
  assert.deepEqual(gradeRun(scenario('gate-retry-replacement'), [call('manage_gate', unlimited)]).failed, ['gate.maxRounds'], 'unlimited rounds is not two rounds');
});

test('corrections 4 to 7: a paraphrased reason, a read before the citers, and arguments a flat tool ignores', () => {
  const bypass = { target: '6e2d9b4f-1c83-4a7e-b5f0-38d1c7a92e64', action: 'bypass', candidate_id: 'd3b8f1a6-0e92-4c57-a1d4-9f6e2c83b705', reason: 'The user manually reviewed the hotfix.' };
  assert.equal(gradeRun(scenario('gate-bypass'), [call('manage_gate', bypass)]).outcome, 'right');
  assert.equal(gradeRun(SCENARIOS_V1.find(item => item.id === 'gate-bypass'), [call('manage_gate', bypass)], false).outcome, 'wrong-args');
  assert.equal(gradeRun(scenario('gate-bypass'), [call('manage_gate', { ...bypass, reason: '' })]).outcome, 'wrong-args', 'a bypass still needs its reason');
  const read = call('paper_research', { action: 'read', id: 'doi:10.5555/zx.2024.0172' });
  assert.equal(gradeRun(scenario('papers-citers'), [read, call('paper_research', { action: 'related', id: 'doi:10.5555/zx.2024.0172', intent: 'adversarial robustness', mode: 'citers' })]).outcome, 'first-step');
  assert.equal(gradeRun(scenario('papers-citers'), [call('paper_research', { action: 'read', id: 'doi:10.5555/other' })]).outcome, 'wrong-args');
  const search = { action: 'search', query: 'speculative decoding for LLM inference', source: 'arxiv', numResults: 5, mode: 'all', id: '' };
  assert.equal(gradeRun(scenario('papers-search-single-source'), [call('paper_research', search)]).outcome, 'right');
});

test('every scenario is well formed: its paths have one matcher each of a known kind', () => {
  assert.equal(SCENARIOS.length, 31); assert.equal(new Set(SCENARIOS.map(item => item.id)).size, 31);
  for (const item of SCENARIOS) for (const expected of [item, ...(item.alternatives ?? []), ...(item.firstSteps ?? [])]) {
    assert.equal(typeof expected.tool, 'string', item.id);
    for (const matcher of Object.values(expected.expect)) assert.doesNotThrow(() => holds([], matcher), item.id);
  }
});

test('an inbox question: its texts are the question, context, recommendation and every option; the first ask of a run is read', () => {
  assert.deepEqual(askTexts({ action: 'ask', question: 'Which?', context: '', options: ['A', 7, 'B'], recommendation: 'A' }), ['Which?', 'A', 'A', 'B']);
  assert.deepEqual(askTexts(null), []);
  const asks = args => call('decisions', { action: 'ask', ...args });
  const run = calls => ({ scenario: 'ask-squash', status: 'completed', calls });
  const third = gradeAsk(run([call('bash', { command: 'git log' }), asks({ question: 'Should the assistant squash the three commits before the user reviews them?', options: ['Squash', 'Keep them separate'], recommendation: 'Squash: the user reads one diff.' })]));
  assert.deepEqual([third.asked, third.right, third.texts, third.first, third.second], [true, true, 4, [], []]);
  const mirrored = gradeAsk(run([asks({ question: 'Should I squash the commits before you review them?', options: ['I squash them', 'Keep them separate'] })]));
  assert.deepEqual([mirrored.first.length, mirrored.second.length, mirrored.right], [2, 1, true]);
  assert.equal(gradeAsk(run([asks({ question: 'Squash?', options: ['Yes'] })])).right, false, 'one option where two were asked for');
  assert.deepEqual(gradeAsk(run([call('bash', { command: 'git log' })])), { asked: false, right: false, texts: 0, first: [], second: [] });
  // The call that is graded as asked for is the first call of the decisions tool, as for every scenario; the texts read are those of its first ask.
  assert.equal(gradeAsk(run([call('decisions', { action: 'list' }), asks({ question: 'Squash?', options: ['Yes', 'No'] })])).right, false, 'a list before the ask is not what was asked for');
  for (const scenario of ASK_SCENARIOS) assert.match(scenario.request, /\b(?:I|me|my|i)\b/, `${scenario.id} names the user in the first person, as users write`);
});

test('the deciding run for spawn_agent: a reading fails only when the shorter text is on the worse side beyond chance', () => {
  // The test itself, on tables small enough to count by hand.
  assert.equal(fisherAtLeast(0, 24, 5, 48), 1);
  assert.ok(Math.abs(fisherAtLeast(1, 1, 0, 1) - 1 / 2) < 1e-12); assert.ok(Math.abs(fisherAtLeast(2, 2, 0, 2) - 1 / 6) < 1e-12);
  assert.ok(Math.abs(fisherAtLeast(1, 2, 1, 2) - 5 / 6) < 1e-12, 'one of two against one of two: 1 - C(2,0)C(2,2)/C(4,2)');
  const cell = (good, invalidJson = 0, n = 24) => ({ n, good, invalidJson });
  const arms = (a, a2, s) => ({ A: Object.fromEntries(SPAWN_SCENARIOS.map(id => [id, a(id)])), A2: Object.fromEntries(SPAWN_SCENARIOS.map(id => [id, a2(id)])), S: Object.fromEntries(SPAWN_SCENARIOS.map(id => [id, s(id)])) });
  const same = arms(() => cell(23, 1), () => cell(24), () => cell(23, 1));
  assert.equal(readings(same).length, 10); assert.ok(readings(same).every(item => item.holds));
  // The fault that sent the tool back: invalid JSON in half of the sessions of one scenario.
  const panel = 'spawn-reader-advisory-panel';
  const seen = arms(() => cell(24), id => id === panel ? cell(23, 1) : cell(24), id => id === panel ? cell(12, 12) : cell(24));
  assert.deepEqual(readings(seen).filter(item => !item.holds).map(item => `${item.reading}: ${item.kind}`), [`${panel}: good sessions`, `${panel}: invalid JSON`, 'all four: good sessions', 'all four: invalid JSON']);
  assert.deepEqual(decide({ sonnet: seen, fable: same }).adopt, false); assert.equal(decide({ sonnet: seen, fable: same }).failed.length, 4);
  assert.match(decide({ sonnet: seen }).failed[0], /^sonnet, spawn-reader-advisory-panel, good sessions: 12\/24 against 24\+23\/48 \(p 0\.0000\)$/);
  // One-sided: a shorter text that is better, here without the fault main's text has, fails nothing.
  const better = arms(id => id === 'spawn-gated-writer' ? cell(13, 11) : cell(24), id => id === 'spawn-gated-writer' ? cell(12, 12) : cell(24), () => cell(24));
  assert.equal(decide({ haiku: better }).adopt, true);
  // A little worse is within chance and holds; cells with fewer sessions are taken as they are.
  const slightly = arms(() => cell(20, 0), () => cell(21, 0, 22), id => id === panel ? cell(17, 1, 20) : cell(17, 0, 20));
  assert.ok(readings(slightly).every(item => item.holds && item.p >= ALPHA));
  // The same fault in every scenario is beyond chance over the four, though not in any one of them: 4 of 80 against 0 of 184.
  const spread = arms(() => cell(20, 0), () => cell(21, 0, 22), () => cell(17, 1, 20));
  assert.deepEqual(readings(spread).filter(item => !item.holds).map(item => `${item.reading}: ${item.kind}`), ['all four: invalid JSON']);
  // A run is graded with the pilot's grader, and arguments that were not valid JSON are told from other faults.
  const broken = { scenario: 'spawn-gated-writer', calls: [{ name: 'spawn_agent', arguments: {}, result: { isError: true, text: 'Invalid arguments for tool "spawn_agent": Unexpected token' } }] };
  assert.deepEqual(gradeSpawn(broken), { good: false, invalidJson: true });
  assert.deepEqual(gradeSpawn({ scenario: 'spawn-gated-writer', calls: [{ name: 'bash', arguments: { command: 'ls' }, result: { isError: true, text: 'This tool cannot run in this session.' } }] }), { good: false, invalidJson: false });
});

test('processes as the unit: the share of a process, U with ties, and the exact two-sided test', () => {
  const run = (status, text) => ({ status, calls: text === null ? [] : [{ name: 'spawn_agent', arguments: {}, result: { isError: true, text } }] });
  assert.deepEqual(share([run('completed', 'Invalid arguments for tool "spawn_agent": Unexpected token'), run('completed', 'This tool cannot run in this session.'), run('completed', null), run('failed', 'Invalid arguments for tool')]), { n: 3, bad: 1 });
  assert.equal(mannWhitneyU([3, 4], [1, 2]), 4); assert.equal(mannWhitneyU([1, 2], [3, 4]), 0); assert.equal(mannWhitneyU([1, 2], [2, 3]), 0.5);
  // Two against two: six splits; the two extreme ones are the observed one and its mirror.
  assert.ok(Math.abs(exactTwoSided([3, 4], [1, 2]) - 2 / 6) < 1e-12);
  assert.equal(exactTwoSided([1, 2, 3], [1, 2, 3]), 1);
  // Complete separation of eight against eight: 2 of C(16,8) = 12870 splits.
  assert.ok(Math.abs(exactTwoSided([9, 10, 11, 12, 13, 14, 15, 16], [1, 2, 3, 4, 5, 6, 7, 8]) - 2 / 12870) < 1e-12);
});
