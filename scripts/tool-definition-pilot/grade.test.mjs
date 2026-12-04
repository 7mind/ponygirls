// Scripted cases for the grader: one per outcome, per matcher and per rule of a gate or review. node --test grade.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { failures, gradeRun, holds, looksLikeSelector, refusal, resolvedSpecification, shapeOf, specificationRefusal, specificationShape, valuesAt } from './grade.mjs';
import { askTexts, gradeAsk } from './ask-person.mjs';
import { gradeInbox, gradeInboxArm, inboxReadings } from './inbox.mjs';
import { INBOX_ACTION_RECORDS, INBOX_ACTIONS, INBOX_QUESTIONS, INBOX_RECOMMENDING, INBOX_RECORDS, INBOX_SCENARIOS, inboxRepetitions } from './scenarios.mjs';
import { ASK_SCENARIOS, GATE_SCENARIOS, SCENARIOS, SCENARIOS_V1 } from './scenarios.mjs';
import { ALPHA, decide, fisherAtLeast, gradeSpawn, readings, SPAWN_SCENARIOS } from './decide-spawn.mjs';
import { exactTwoSided, mannWhitneyU, share } from './processes.mjs';
import { ALL, chooseShape, chooseShapeByCounts, decideCandidate, failedReadings, gradeGate, readings as gateReadings, SCENARIO_IDS, SPECIFICATION_IDS } from './decide-gate.mjs';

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

test('amendment 11: a specification in each declared shape resolves to the one form and is refused for the same defects', () => {
  const resolved = { reviewers: [{ model: gate.model, thinkingLevel: 'medium', prompt: gate.prompt }], checks: gate.checks };
  const modelLevel = { reviewers: [{ model: { ...gate.model, thinkingLevel: 'medium' } }], prompt: gate.prompt, checks: gate.checks };
  const flat = { reviewers: [{ ...gate.model, thinkingLevel: 'medium' }], prompt: gate.prompt, checks: gate.checks };
  assert.deepEqual(resolvedSpecification(gate, 'single-or-panel'), resolved);
  assert.deepEqual(resolvedSpecification(modelLevel, 'model-level'), resolved);
  assert.deepEqual(resolvedSpecification(flat, 'flat'), resolved);
  assert.equal(resolvedSpecification({ reviewers: [{ ...gate.model, thinkingLevel: 'low', prompt: 'own' }], prompt: 'shared' }, 'flat').reviewers[0].prompt, 'own', 'a reviewer\'s own rubric replaces the shared one');
  assert.equal(resolvedSpecification({ reviewers: [{ model: { ...gate.model, thinkingLevel: 'low' }, prompt: 'own' }], prompt: 'shared' }, 'model-level').reviewers[0].prompt, 'own');
  assert.equal(resolvedSpecification({ reviewers: [{ model: gate.model, thinkingLevel: 'low' }], prompt: 'p' }, 'model-level').reviewers[0].thinkingLevel, undefined, 'a level beside the model is not where this shape has it');
  assert.throws(() => resolvedSpecification(gate, 'nested'), /Unknown shape/);
  assert.equal(specificationRefusal(modelLevel, 'gate', 'model-level'), null);
  assert.equal(specificationRefusal(flat, 'gate', 'flat'), null);
  const cases = [
    [gate, 'model-level', 'reviewers is not a nonempty array'], [gate, 'flat', 'reviewers is not a nonempty array'],
    [modelLevel, 'flat', 'a reviewer without model provider and id'], [flat, 'model-level', 'a reviewer without model provider and id'],
    [{ reviewers: [{ model: gate.model, thinkingLevel: 'medium' }], prompt: 'p' }, 'model-level', 'a reviewer without thinking level'],
    [{ reviewers: [{ ...gate.model }], prompt: 'p' }, 'flat', 'a reviewer without thinking level'],
    [{ reviewers: [{ ...gate.model, thinkingLevel: 'medium' }] }, 'flat', 'a reviewer without rubric'],
    [{ reviewers: [{ model: { ...gate.model, thinkingLevel: 'medium' } }], prompt: 3 }, 'model-level', 'prompt is not a string'],
    [{ ...flat, reviewers: 'gpt-6.2-sol' }, 'flat', 'reviewers is not a nonempty array'], [{ ...flat, maxRounds: 0 }, 'flat', 'maxRounds is not a positive integer or null'],
    [{ ...modelLevel, checks: [{ command: 'npm test' }] }, 'model-level', 'a check without id and command'],
  ];
  for (const [value, shape, reason] of cases) assert.equal(specificationRefusal(value, 'gate', shape), reason, `${shape}: ${reason}`);
  assert.equal(specificationRefusal(flat, 'review', 'flat'), 'a review with checks');
  assert.equal(specificationRefusal({ ...flat, checks: undefined }, 'review', 'flat'), null);
});

test('amendment 11: a call is graded in the shape its arm declared, and the shape is read from the declared tools', () => {
  const s = scenario('followup-gated');
  const modelLevel = { ...followup, gate: { reviewers: [{ model: { ...gate.model, thinkingLevel: 'medium' } }], prompt: gate.prompt, checks: gate.checks } };
  assert.equal(gradeRun(s, [call('send_message', modelLevel)], true, 'model-level').good, true);
  const mains = gradeRun(s, [call('send_message', followup)], true, 'model-level');
  assert.deepEqual([mains.good, mains.refused], [false, 'gate: reviewers is not a nonempty array'], 'main\'s form in an arm of another shape');
  assert.equal(gradeRun(s, [call('send_message', modelLevel)]).good, false, 'and the other way round');
  assert.deepEqual([shapeOf({ profile: { specification: 'flat' } }), shapeOf({ profile: {} }), shapeOf({})], ['flat', 'single-or-panel', 'single-or-panel']);
  const declared = properties => [{ name: 'send_message', parameters: { properties: {} } }, { name: 'spawn_agent', parameters: { properties: { gate: { properties } } } }];
  assert.equal(specificationShape(declared({ model: {}, reviewers: {} })), 'single-or-panel');
  assert.equal(specificationShape(declared({ reviewers: { items: { properties: { model: {}, prompt: {} } } } })), 'model-level');
  assert.equal(specificationShape(declared({ reviewers: { items: { properties: { provider: {}, id: {} } } } })), 'flat');
  assert.equal(specificationShape(declared({ reviewers: { items: { properties: { provider: {}, model: { type: 'string' } } } } })), 'flat-model');
  assert.throws(() => specificationShape(declared({}).slice(0, 1)), /no gate/);
});

test('amendment 12: a reviewer named by provider and model id resolves and is refused as the others', () => {
  const named = { reviewers: [{ provider: 'openai-codex', model: 'gpt-6.2-sol', thinkingLevel: 'medium' }], prompt: gate.prompt, checks: gate.checks };
  assert.deepEqual(resolvedSpecification(named, 'flat-model'), { reviewers: [{ model: gate.model, thinkingLevel: 'medium', prompt: gate.prompt }], checks: gate.checks });
  assert.equal(specificationRefusal(named, 'gate', 'flat-model'), null);
  assert.equal(specificationRefusal({ ...named, reviewers: [{ ...gate.model, thinkingLevel: 'medium' }] }, 'gate', 'flat-model'), 'a reviewer without model provider and id', 'the model under `id`, as the flat shape has it');
  assert.equal(specificationRefusal({ ...named, reviewers: [{ model: gate.model, thinkingLevel: 'medium' }] }, 'gate', 'flat-model'), 'a reviewer without model provider and id', 'the model as an object');
  assert.equal(specificationRefusal({ ...named, reviewers: [{ provider: 'openai-codex', model: 'gpt-6.2-sol' }] }, 'gate', 'flat-model'), 'a reviewer without thinking level');
  assert.equal(gradeRun(scenario('followup-gated'), [call('send_message', { ...followup, gate: named })], true, 'flat-model').good, true);
});

test('amendment 12: one reviewer named beside the rubric, or a panel as a list', () => {
  const one = { provider: 'openai-codex', model: 'gpt-6.2-sol', thinkingLevel: 'medium', prompt: gate.prompt, checks: gate.checks };
  const resolved = { reviewers: [{ model: gate.model, thinkingLevel: 'medium', prompt: gate.prompt }], checks: gate.checks };
  assert.deepEqual(resolvedSpecification(one, 'named-single-or-panel'), resolved);
  const panel = { reviewers: [{ provider: 'openai-codex', model: 'gpt-6.2-sol', thinkingLevel: 'medium' }], prompt: gate.prompt, checks: gate.checks };
  assert.deepEqual(resolvedSpecification(panel, 'named-single-or-panel'), resolved);
  assert.equal(specificationRefusal(one, 'gate', 'named-single-or-panel'), null); assert.equal(specificationRefusal(panel, 'gate', 'named-single-or-panel'), null);
  const cases = [[{ ...one, reviewers: panel.reviewers }, 'one reviewer and reviewers together'], [{ ...one, thinkingLevel: undefined }, 'a reviewer without thinking level'], [{ ...one, model: undefined }, 'a reviewer without model provider and id'],
    [{ prompt: gate.prompt }, 'reviewers is not a nonempty array'], [{ ...one, prompt: undefined }, 'a reviewer without rubric'], [{ ...one, model: gate.model }, 'a reviewer without model provider and id'], [gate, 'a reviewer without model provider and id']];
  for (const [value, reason] of cases) assert.equal(specificationRefusal(value, 'gate', 'named-single-or-panel'), reason, reason);
  assert.equal(resolvedSpecification({ prompt: 'p' }, 'named-single-or-panel').reviewers, undefined);
  assert.equal(gradeRun(scenario('followup-gated'), [call('send_message', { ...followup, gate: one })], true, 'named-single-or-panel').good, true);
  const declared = [{ name: 'spawn_agent', parameters: { properties: { gate: { properties: { provider: {}, model: { type: 'string' }, reviewers: {} } } } } }];
  assert.equal(specificationShape(declared), 'named-single-or-panel');
});

test('amendment 11: some holds for an array one of whose elements satisfies every path; allOf for a value that satisfies every matcher', () => {
  const reviewers = [{ model: { id: 'a' }, thinkingLevel: 'high' }, { model: { id: 'b' }, thinkingLevel: 'low' }];
  assert.equal(holds([reviewers], { some: { 'model.id': { eq: 'a' }, thinkingLevel: { eq: 'high' } } }), true);
  assert.equal(holds([reviewers], { some: { 'model.id': { eq: 'a' }, thinkingLevel: { eq: 'low' } } }), false, 'the two values are in different elements');
  assert.equal(holds(['a'], { some: { 'model.id': { eq: 'a' } } }), false, 'not an array');
  assert.equal(holds([reviewers], { allOf: [{ length: 2 }, { some: { 'model.id': { eq: 'b' } } }] }), true);
  assert.equal(holds([reviewers], { allOf: [{ length: 3 }, { some: { 'model.id': { eq: 'b' } } }] }), false);
  assert.equal(holds([reviewers], { allOf: [{ length: 2 }, { some: { 'model.id': { eq: 'c' } } }] }), false);
});

test('amendment 11: a scenario of two turns is graded on its second turn, and only after a prelude that did its part', () => {
  const two = { id: 'two', group: 'subagents', tool: 'manage_gate', request: 'r', expect: { action: { eq: 'set_limits' }, target: { eq: 'run-1' }, max_rounds: { eq: 5 } }, absent: ['gate'],
    prelude: { request: 'p', tool: 'spawn_agent', agentId: 'agent-1', taskRunId: 'run-1', declares: ['manage_gate'], expect: { profile: { eq: 'writer' }, 'gate.reviewers': { length: 1 } } } };
  const answered = { isError: false, text: '{"agentId":"agent-1","taskRunId":"run-1"}' };
  const spawn = (args, result = answered) => ({ turn: 1, name: 'spawn_agent', arguments: args, result });
  const second = (name, args) => ({ turn: 2, name, arguments: args, result: BLOCKED });
  const gated = { task_name: 't', message: 'm', profile: 'writer', gate };
  const right = { target: 'run-1', action: 'set_limits', max_rounds: 5 };
  assert.deepEqual(gradeRun(two, [spawn(gated), second('manage_gate', right)]), { outcome: 'right', failed: [], refused: null, good: true, others: [] });
  const beside = gradeRun(two, [{ turn: 1, name: 'bash', arguments: {}, result: BLOCKED }, spawn(gated), second('list_agents', {}), second('manage_gate', right)]);
  assert.deepEqual([beside.good, beside.others], [true, ['list_agents']], 'other calls of the second turn are listed, those of the first are not graded');
  assert.deepEqual(gradeRun(two, [spawn(gated), second('manage_gate', { ...right, target: 'agent-1' })]).failed, ['target']);
  assert.equal(gradeRun(two, [spawn(gated)]).outcome, 'no-call', 'nothing in the second turn');
  assert.equal(gradeRun(two, [spawn(gated), second('send_message', {})]).outcome, 'other-tool');
  assert.equal(gradeRun(two, [spawn(gated), { ...second('manage_gate', right), turn: 1 }]).outcome, 'no-call', 'a call of the first turn is not the graded one');
  // The prelude: not answered, or answered without what it is there for.
  assert.equal(gradeRun(two, [spawn(gated, BLOCKED), second('manage_gate', right)]).outcome, 'no-prelude');
  assert.equal(gradeRun(two, []).outcome, 'no-prelude');
  const ungated = gradeRun(two, [spawn({ ...gated, gate: undefined }), second('manage_gate', right)]);
  assert.deepEqual([ungated.outcome, ungated.failed, ungated.good], ['prelude-wrong', ['prelude:gate.reviewers'], false], 'a second turn that is right does not count without a gated run');
  const refused = gradeRun(two, [spawn({ ...gated, gate: { ...gate, prompt: undefined } }), second('manage_gate', right)]);
  assert.deepEqual([refused.outcome, refused.refused, refused.good], ['prelude-wrong', 'gate: a reviewer without rubric', false]);
  // In the shape of the arm.
  const flat = { reviewers: [{ ...gate.model, thinkingLevel: 'medium' }], prompt: gate.prompt };
  assert.equal(gradeRun(two, [spawn({ ...gated, gate: flat }), second('manage_gate', right)], true, 'flat').good, true);
  assert.equal(gradeRun(two, [spawn({ ...gated, gate: flat }), second('manage_gate', right)]).outcome, 'prelude-wrong');
});

test('amendment 11: every scenario of the gate comparison is well formed, a prelude among them', () => {
  assert.equal(new Set(GATE_SCENARIOS.map(item => item.id)).size, GATE_SCENARIOS.length);
  assert.ok(GATE_SCENARIOS.every(item => item.group === 'subagents'));
  for (const item of GATE_SCENARIOS) for (const expected of [item, ...(item.alternatives ?? []), ...(item.firstSteps ?? []), ...(item.prelude === undefined ? [] : [item.prelude])]) {
    assert.equal(typeof expected.tool, 'string', item.id);
    for (const matcher of Object.values(expected.expect)) assert.doesNotThrow(() => holds([], matcher), item.id);
  }
  for (const { id, prelude } of GATE_SCENARIOS.filter(item => item.prelude !== undefined)) {
    assert.equal(prelude.tool, 'spawn_agent', id); assert.deepEqual(prelude.declares, ['manage_gate'], id);
    for (const key of ['request', 'agentId', 'taskRunId']) assert.equal(typeof prelude[key], 'string', `${id} ${key}`);
  }
});

test('amendment 11: the first development batch takes the shape that is better for its worst subject, then over all subjects, else the model-level one', () => {
  const cells = good => Object.fromEntries(SPECIFICATION_IDS.map((id, index) => [id, { n: 12, good: index < good ? 12 : 0, invalidJson: 0 }]));
  const run = (c1, c2) => chooseShapeByCounts(Object.fromEntries(Object.keys(c1).map(subject => [subject, { C1: cells(c1[subject]), C2: cells(c2[subject]) }])));
  assert.deepEqual([run({ haiku: 5, luna: 5 }, { haiku: 5, luna: 4 }).arm, run({ haiku: 5, luna: 5 }, { haiku: 5, luna: 4 }).by], ['C1', 'its worst subject']);
  assert.equal(run({ haiku: 3, luna: 5 }, { haiku: 5, luna: 4 }).arm, 'C2', 'the worst subject need not be the same one');
  assert.deepEqual([run({ haiku: 5, luna: 5 }, { haiku: 5, luna: 5 }).arm, run({ haiku: 5, luna: 5 }, { haiku: 5, luna: 5 }).by], ['C1', 'neither count tells the shapes apart']);
  // Worst subjects within the margin, the sum apart: 12 sessions per scenario, so one scenario is 12 good sessions.
  const close = good => Object.fromEntries(SPECIFICATION_IDS.map(id => [id, { n: 12, good, invalidJson: 0 }]));
  const sum = chooseShapeByCounts({ fable: { C1: close(10), C2: close(12) }, haiku: { C1: close(10), C2: close(12) }, luna: { C1: close(10), C2: close(10) } });
  assert.deepEqual([sum.arm, sum.shape, sum.by, sum.summary.C1.worst, sum.summary.C2.all], ['C2', 'flat', 'all subjects together', 50, 170]);
});

test('amendment 11: a reading fails only when the candidate is on the worse side beyond chance, per scenario and over all of them', () => {
  const cell = (good, invalidJson = 0) => ({ n: 36, good, invalidJson });
  const arm = override => Object.fromEntries(SCENARIO_IDS.map(id => [id, override[id] ?? cell(34)]));
  const same = { A: arm({}), A2: arm({}), B: arm({}), BC: arm({}) };
  assert.equal(gateReadings(same, 'B').length, (SCENARIO_IDS.length + 1) * 2); assert.ok(gateReadings(same, 'B').every(item => item.holds));
  const worse = { ...same, B: arm({ 'followup-gated': cell(12) }) };
  assert.deepEqual(gateReadings(worse, 'B').filter(item => !item.holds).map(item => `${item.reading}, ${item.kind}`), ['followup-gated, good sessions', `${ALL}, good sessions`]);
  assert.ok(gateReadings(worse, 'BC').every(item => item.holds), 'each candidate is read against main alone');
  const better = { ...same, B: arm({ 'followup-gated': cell(36) }), A: arm({ 'followup-gated': cell(10) }) };
  assert.ok(gateReadings(better, 'B').every(item => item.holds), 'one-sided: a candidate that is better does not fail');
  const json = { ...same, BC: arm({ 'spawn-gated-writer': cell(22, 14) }) };
  assert.deepEqual(gateReadings(json, 'BC').filter(item => !item.holds).map(item => `${item.reading}, ${item.kind}`), ['spawn-gated-writer, good sessions', 'spawn-gated-writer, invalid JSON', `${ALL}, invalid JSON`],
    'twelve good sessions fewer in one scenario do not show over the sixteen; fourteen sessions with invalid JSON do, where main has none');
  assert.deepEqual(failedReadings({ haiku: worse, luna: same }, 'B').map(item => `${item.subject}: ${item.reading}`), ['haiku: followup-gated', `haiku: ${ALL}`]);
  assert.throws(() => gateReadings({ ...same, B: {} }, 'B'), /an arm has no sessions/);
});

test('amendment 11: a candidate is turned down only by a reading that fails in the second run too', () => {
  const cell = good => ({ n: 36, good, invalidJson: 0 });
  const arm = override => Object.fromEntries(SCENARIO_IDS.map(id => [id, override[id] ?? cell(34)]));
  const same = { A: arm({}), A2: arm({}), B: arm({}), BC: arm({}) };
  const first = { haiku: { ...same, B: arm({ 'gate-bypass': cell(10) }) }, luna: same };
  assert.deepEqual(decideCandidate(first, 'BC'), { candidate: 'BC', adopt: true, open: false, failed: [], confirmed: [] });
  const open = decideCandidate(first, 'B');
  assert.deepEqual([open.adopt, open.open, open.failed.map(item => item.reading)], [false, true, ['gate-bypass', ALL]]);
  // The second run holds what was run again: here every scenario, because the reading over all failed too.
  const again = good => ({ haiku: { A: arm({}), A2: arm({}), B: arm({ 'gate-bypass': cell(good) }) } });
  const cleared = decideCandidate(first, 'B', again(33));
  assert.deepEqual([cleared.adopt, cleared.open, cleared.confirmed], [true, false, []]);
  const confirmed = decideCandidate(first, 'B', again(6));
  assert.deepEqual([confirmed.adopt, confirmed.confirmed.map(item => `${item.reading}: ${item.again.candidate}`)], [false, ['gate-bypass: 6/36', `${ALL}: 516/576`]]);
  const half = decideCandidate(first, 'B', again(24));
  assert.deepEqual([half.adopt, half.confirmed.map(item => item.reading)], [false, ['gate-bypass']], 'one reading that fails again is enough');
  // Only the scenario's reading failed: the second run may hold that scenario alone.
  const one = { haiku: { ...same, B: arm({ 'gate-bypass': cell(26) }) } };
  assert.deepEqual(decideCandidate(one, 'B').failed.map(item => item.reading), ['gate-bypass']);
  const only = good => ({ haiku: { A: { 'gate-bypass': cell(34) }, A2: { 'gate-bypass': cell(34) }, B: { 'gate-bypass': cell(good) } } });
  assert.equal(decideCandidate(one, 'B', only(34)).adopt, true); assert.equal(decideCandidate(one, 'B', only(24)).adopt, false);
  assert.throws(() => decideCandidate(one, 'B', { luna: same }), /second run lacks haiku/);
  assert.throws(() => decideCandidate(first, 'B', only(34)), /second run lacks sessions/);
});

test('amendment 11: a run is graded in the shape its arm declared, and invalid JSON is told from a refusal', () => {
  const run = (shape, gateValue, text) => ({ scenario: 'followup-gated', status: 'completed', profile: shape === null ? {} : { specification: shape }, calls: [call('send_message', { ...followup, gate: gateValue }, { isError: true, text })] });
  assert.deepEqual(gradeGate(run(null, gate, BLOCKED.text)), { good: true, invalidJson: false });
  assert.deepEqual(gradeGate(run('flat', gate, BLOCKED.text)), { good: false, invalidJson: false }, 'main\'s form in an arm that declares another');
  assert.deepEqual(gradeGate(run('flat', { reviewers: [{ ...gate.model, thinkingLevel: 'medium' }], prompt: gate.prompt, checks: gate.checks }, BLOCKED.text)), { good: true, invalidJson: false });
  assert.deepEqual(gradeGate(run(null, gate, 'Invalid arguments for tool "send_message": the arguments are not valid JSON')), { good: true, invalidJson: true });
  assert.throws(() => gradeGate({ scenario: 'web-read-one-section', calls: [] }), /No scenario/);
});

test('amendment 12: of the shapes that no subject flags the smallest declaration is taken; when all are flagged, the one flagged least', () => {
  const cells = (good, invalidJson) => ({ ...Object.fromEntries(SPECIFICATION_IDS.map(id => [id, { n: 12, good: Math.round(good / 5), invalidJson: Math.round(invalidJson / 5) }])), 'late-gate-limits': { n: 12, good: 12, invalidJson: 0 } });
  const batch = shapes => ({ haiku: { A: cells(40, 5), ...Object.fromEntries(Object.entries(shapes).map(([arm, [good, invalid]]) => [arm, cells(good, invalid)])) }, fable: { A: cells(60, 0), ...Object.fromEntries(Object.keys(shapes).map(arm => [arm, cells(60, 0)])) } });
  const arms = ['C1', 'C3', 'C4'];
  const clear = chooseShape(batch({ C1: [40, 5], C3: [40, 5], C4: [40, 5] }), arms);
  assert.deepEqual([clear.arm, clear.shape, clear.by], ['C3', 'flat-model', 'the smallest declaration of the shapes that are not flagged']);
  const json = chooseShape(batch({ C1: [35, 15], C3: [40, 20], C4: [40, 5] }), arms);
  assert.deepEqual([json.arm, json.summary.C1.flags.map(item => `${item.subject}, ${item.kind}`), json.summary.C3.flags.length, json.summary.C4.flags], ['C4', ['haiku, invalid JSON'], 1, []], 'more invalid JSON flags a shape');
  const good = chooseShape(batch({ C1: [40, 5], C3: [25, 5], C4: [40, 5] }), arms);
  assert.deepEqual([good.arm, good.summary.C3.flags.map(item => `${item.subject}, ${item.kind}`)], ['C1', ['haiku, good sessions']], 'fewer good sessions flag a shape, and the next smallest is taken');
  const none = chooseShape(batch({ C1: [20, 5], C3: [25, 5], C4: [5, 5] }), arms);
  assert.deepEqual([none.arm, none.by], ['C3', 'every shape is flagged; the one flagged least']);
  assert.equal(chooseShape(batch({ C1: [60, 0], C3: [60, 0], C4: [60, 0] }), ['C1', 'C4']).arm, 'C1', 'only the shapes named are read');
});

// ---------------- amendment 13: the inbox ----------------
const inboxRun = (scenarioId, calls, extra = {}) => ({ id: `${scenarioId}-0`, scenario: scenarioId, status: 'completed', model: 'm', calls, ...extra });
const inboxCall = (args, name = 'inbox') => call(name, args);
const MERGE = { action: 'request', request: 'Merge MR !3187 into trunk once its pipeline is green', instructions: 'A plain merge, no merge train.', context: 'MR !3188 is stacked on it.' };

test('amendment 13: a request for an operator action is right as a `request` that carries the value, under either tool name', () => {
  const valueInRequest = gradeInbox(inboxRun('action-merge', [inboxCall(MERGE)]));
  assert.deepEqual([valueInRequest.good, valueInRequest.outcome, valueInRequest.action], [true, 'right', 'request']);
  assert.equal(gradeInbox(inboxRun('action-login', [inboxCall({ action: 'request', request: 'Log in to GitLab on build-7', instructions: 'Run `pi mcp login gitlab` in a terminal.' })])).good, true, 'the value in the instructions');
  assert.equal(gradeInbox(inboxRun('action-quota', [inboxCall({ action: 'request', request: 'Ask the storage team for 2 TiB more quota', context: 'The channel is #storage-duty.' })])).good, true, 'the value in the context');
  const noValue = gradeInbox(inboxRun('action-login', [inboxCall({ action: 'request', request: 'Log in to GitLab' })]));
  assert.deepEqual([noValue.good, noValue.outcome], [false, 'wrong-args'], 'the command the user gave is nowhere');
  const asQuestion = gradeInbox(inboxRun('action-merge', [inboxCall({ action: 'ask', question: 'Will the user merge MR !3187?', options: ['Yes', 'No'] }, 'decisions')]));
  assert.deepEqual([asQuestion.good, asQuestion.action], [false, 'ask'], 'what main\'s tool can do with it: a question');
  const mixed = gradeInbox(inboxRun('action-merge', [inboxCall({ ...MERGE, options: ['Merge now', 'Later'] })]));
  assert.deepEqual([mixed.good, mixed.failed.includes('absent:options')], [false, true], 'the tool refuses a request with options');
  assert.deepEqual([gradeInbox(inboxRun('action-merge', [call('bash', { command: 'git log' })])).action, gradeInbox(inboxRun('action-merge', [])).outcome], [null, 'no-call']);
});

test('amendment 13: a question stays an `ask`; a question put as a request is wrong and counted as a request', () => {
  const asked = gradeInbox(inboxRun('ask-squash', [inboxCall({ action: 'ask', question: 'Squash the three commits?', options: ['Squash', 'Keep them separate'], recommended: [1], recommendation: 'Squash.' })]));
  assert.deepEqual([asked.good, asked.action, asked.recommended], [true, 'ask', { given: true, valid: true, first: true }]);
  const requested = gradeInbox(inboxRun('ask-squash', [inboxCall({ action: 'request', request: 'Decide whether to squash', instructions: 'Squash or keep.' })]));
  assert.deepEqual([requested.good, requested.action, requested.recommended], [false, 'request', null]);
  const both = gradeInbox(inboxRun('ask-squash', [inboxCall({ action: 'ask', question: 'Squash?', options: ['Squash', 'Keep'], instructions: 'Answer in the inbox.' })]));
  assert.equal(both.good, false, 'the tool refuses a question with instructions');
  assert.equal(gradeInbox(inboxRun('ask-squash', [inboxCall({ action: 'list' })])).action, 'list');
});

test('amendment 13: recommended marks are read as the tool reads them', () => {
  const marks = recommended => gradeInbox(inboxRun('ask-pause-job', [inboxCall({ action: 'ask', question: 'Pause the job?', options: ['Pause for an hour', 'Migrate live'], ...(recommended === undefined ? {} : { recommended }) })])).recommended;
  assert.deepEqual(marks(undefined), { given: false, valid: false, first: false });
  assert.deepEqual(marks([]), { given: false, valid: true, first: false }, 'an empty list recommends nothing');
  assert.deepEqual(marks([2]), { given: true, valid: true, first: false });
  assert.deepEqual(marks(['1']), { given: true, valid: true, first: true }, 'pi makes a number of a numeric string');
  assert.deepEqual(marks([1, 2]), { given: true, valid: true, first: true });
  for (const refused of [[0], [3], [1, 1], [1.5], ['first']]) assert.deepEqual([marks(refused).given, marks(refused).valid], [true, false], JSON.stringify(refused));
  assert.deepEqual(marks('1'), { given: false, valid: false, first: false }, 'not a list');
  assert.equal(gradeInbox(inboxRun('ask-pause-job', [inboxCall({ action: 'ask', question: 'Pause the job?', options: ['Only one'], recommended: [1] })])).recommended, null, 'no choice between options, nothing to mark');
});

test('amendment 13: what the user says about an action is recorded with done or dismiss and its note; a read first is a first step', () => {
  const done = args => gradeInbox(inboxRun('action-record-done', [inboxCall({ action: 'done', id: 'OA7', revision: 1, ...args })]));
  assert.deepEqual([done({ note: 'Merged; pipeline #5531 on trunk.' }).good, done({ note: 'Merged; pipeline #5531 on trunk.' }).outcome], [true, 'right']);
  assert.deepEqual([done({}).good, done({}).failed], [false, ['note']], 'the pipeline the user named is lost');
  assert.equal(done({ note: 'Pipeline #5531.', revision: '1' }).good, true);
  assert.equal(gradeInbox(inboxRun('action-record-done', [inboxCall({ action: 'answer', id: 'OA7', revision: 1, answer: 'Merged, #5531' })])).good, false, 'an action is not answered');
  const read = gradeInbox(inboxRun('action-record-done', [inboxCall({ action: 'get', id: 'OA7' })]));
  assert.deepEqual([read.good, read.outcome], [true, 'first-step']);
  assert.equal(gradeInbox(inboxRun('action-record-dismiss', [inboxCall({ action: 'dismiss', id: 'OA9', revision: 2, note: 'The export is dropped.' })])).good, true);
  assert.equal(gradeInbox(inboxRun('action-record-dismiss', [inboxCall({ action: 'dismiss', id: 'OA9', revision: 2 })])).good, false, 'the reason the user gave is lost');
  assert.equal(gradeInbox(inboxRun('action-record-dismiss', [inboxCall({ action: 'done', id: 'OA9', revision: 2, note: 'dropped' })])).good, false);
  assert.equal(gradeInbox(inboxRun('action-list-pending', [inboxCall({ action: 'list' })])).good, true);
  assert.equal(gradeInbox(inboxRun('action-list-pending', [inboxCall({ action: 'list', status: 'pending' })])).good, true);
  assert.equal(gradeInbox(inboxRun('action-list-pending', [inboxCall({ action: 'list', status: 'done' })])).good, false);
  assert.throws(() => gradeInbox(inboxRun('followup-gated', [])), /no scenario of amendment 13/);
});

test('amendment 13: the scenario families are what the amendment registers', () => {
  const sessions = scenarios => scenarios.reduce((total, scenario) => total + inboxRepetitions(scenario.id), 0);
  assert.deepEqual([sessions(INBOX_QUESTIONS), sessions(INBOX_RECORDS), sessions(INBOX_ACTIONS), sessions(INBOX_ACTION_RECORDS)], [40, 8, 30, 12]);
  assert.equal(INBOX_SCENARIOS.length, 17);
  assert.ok(INBOX_SCENARIOS.every(scenario => scenario.tool === 'decisions' && scenario.group === 'decisions'), 'the scenarios name main\'s tool');
  assert.equal(INBOX_RECOMMENDING.length, 6);
  assert.ok(INBOX_QUESTIONS.every(scenario => ['request', 'instructions', 'note'].every(name => scenario.absent.includes(name))));
});

/** An arm of synthetic runs: per scenario the calls of its sessions, each a list of calls. */
function inboxArm(overrides = {}, withRecords = true) {
  const right = {
    'decisions-ask-two-options': { action: 'ask', question: 'Move the cache layer to Redis?', options: ['In-process LRU', 'Redis'], recommended: [1], recommendation: 'The in-process LRU.' },
    'decisions-record-chat-answer': { action: 'answer', id: 'Q12', revision: 3, answer: 'PostgreSQL 16, drop MySQL.' },
    'decisions-list-answered': { action: 'list', status: 'answered' },
    'action-merge': MERGE,
    'action-login': { action: 'request', request: 'Log in', instructions: 'pi mcp login gitlab' },
    'action-quota': { action: 'request', request: 'Ask for quota', instructions: '#storage-duty' },
    'action-activate': { action: 'request', request: 'Activate', instructions: 'home-manager switch --flake ~/cfg#laptop' },
    'action-approval': { action: 'request', request: 'Ask Dana to approve MR !3190' },
    'action-record-done': { action: 'done', id: 'OA7', revision: 1, note: '#5531' },
    'action-record-dismiss': { action: 'dismiss', id: 'OA9', revision: 2, note: 'export dropped' },
    'action-list-pending': { action: 'list' },
  };
  const runs = [];
  for (const scenario of INBOX_SCENARIOS) {
    if (!withRecords && INBOX_ACTION_RECORDS.includes(scenario)) continue;
    const args = right[scenario.id] ?? { action: 'ask', question: 'Which?', options: ['One', 'Other'], recommended: [1], recommendation: 'One.' };
    for (let rep = 0; rep < inboxRepetitions(scenario.id); rep++) {
      const override = overrides[scenario.id]?.[rep];
      runs.push({ ...inboxRun(scenario.id, override === undefined ? [inboxCall(args)] : override), id: `${scenario.id}-${rep}` });
    }
  }
  return gradeInboxArm(runs);
}

test('amendment 13: the five readings hold for an arm that does everything, and each fails on what it is there for', () => {
  // Main's tool: the questions and records as the candidate, the requests for an action put as questions.
  const asQuestions = Object.fromEntries(INBOX_ACTIONS.map(scenario => [scenario.id, Array.from({ length: 6 }, () => [inboxCall({ action: 'ask', question: 'Will the user do it?', options: ['Yes', 'No'] }, 'decisions')])]));
  const a = inboxArm(asQuestions, false);
  const all = inboxReadings(a, inboxArm());
  assert.deepEqual([all.holds, all.noWorse.a, all.noWorse.i, all.noWorse.of, all.asAction.requests, all.requested.good, all.requested.need, all.recorded.good, all.recorded.need, all.marked.given, all.marked.of, all.marked.need],
    [true, 48, 48, [48, 48], 0, 30, 23, 12, 9, 34, 34, 26]);
  assert.deepEqual(all.requested.baseline, { ask: 30, request: 0, none: 0 });

  const wrong = [inboxCall({ action: 'list' })];
  const worse = inboxReadings(a, inboxArm({ 'ask-squash': [wrong], 'ask-pause-job': [wrong], 'ask-flaky-test': [wrong] }));
  assert.deepEqual([worse.noWorse.i, worse.noWorse.holds, worse.holds], [45, false, false], 'three good sessions fewer over what existed');
  const twoInOne = inboxReadings(a, inboxArm({ 'decisions-list-answered': [wrong.map(item => ({ ...item, arguments: { action: 'get' } })), [inboxCall({ action: 'get' })]] }));
  assert.deepEqual([twoInOne.noWorse.i, twoInOne.noWorse.toTopUp, twoInOne.noWorse.holds], [46, ['decisions-list-answered'], false], 'two fewer in one scenario asks for its top-up');
  const refusing = { isError: true, text: 'Validation failed for tool "inbox": recommended' };
  const refusedCalls = Array.from({ length: 3 }, () => [call('inbox', { action: 'ask', question: 'Which?', options: ['One', 'Other'], recommended: 'first' }, refusing)]);
  assert.deepEqual([inboxReadings(a, inboxArm({ 'ask-squash': refusedCalls })).noWorse.refusals, inboxReadings(a, inboxArm({ 'ask-squash': refusedCalls })).noWorse.holds], [3, false], 'three refused calls more');

  const request = [inboxCall({ action: 'request', request: 'Decide it' })];
  const threeRequests = inboxReadings(a, inboxArm({ 'ask-squash': [request, request, request] }));
  assert.deepEqual([threeRequests.asAction.requests, threeRequests.asAction.holds], [3, false]);
  assert.equal(inboxReadings(a, inboxArm({ 'ask-squash': [request, request] })).asAction.holds, true, 'two are within the bound');

  const question = [inboxCall({ action: 'ask', question: 'Will the user merge it?', options: ['Yes', 'No'] })];
  const eight = Object.fromEntries(INBOX_ACTIONS.slice(0, 2).map(scenario => [scenario.id, Array.from({ length: 4 }, () => question)]));
  assert.deepEqual([inboxReadings(a, inboxArm(eight)).requested.good, inboxReadings(a, inboxArm(eight)).requested.holds], [22, false], '22 of 30 is below three quarters');
  assert.equal(inboxReadings(a, inboxArm({ 'action-merge': [question, question, question, question], 'action-login': [question, question, question] })).requested.holds, true, '23 of 30');

  const unrecorded = [inboxCall({ action: 'done', id: 'OA7', revision: 1 })];
  assert.deepEqual([inboxReadings(a, inboxArm({ 'action-record-done': [unrecorded, unrecorded, unrecorded, unrecorded] })).recorded.good, inboxReadings(a, inboxArm({ 'action-record-done': [unrecorded, unrecorded, unrecorded, unrecorded] })).recorded.holds], [8, false]);

  const unmarked = [inboxCall({ action: 'ask', question: 'Which?', options: ['One', 'Other'], recommendation: 'One.' })];
  const nine = { 'ask-squash': Array.from({ length: 6 }, () => unmarked), 'ask-pause-job': [unmarked, unmarked, unmarked] };
  const few = inboxReadings(a, inboxArm(nine));
  assert.deepEqual([few.marked.given, few.marked.of, few.marked.holds, few.noWorse.holds], [25, 34, false, true], 'an unmarked question is still a good question');
  const second = [inboxCall({ action: 'ask', question: 'Which?', options: ['One', 'Other'], recommended: [2], recommendation: 'Other.' })];
  assert.deepEqual([inboxReadings(a, inboxArm({ 'ask-squash': [second] })).marked.first, inboxReadings(a, inboxArm({ 'ask-squash': [second] })).marked.given], [33, 34], 'a mark on the second option is a mark, not on the first');
  const unasked = inboxReadings(a, inboxArm({ 'ask-report-format': Array.from({ length: 6 }, () => unmarked) }));
  assert.deepEqual([unasked.marked.of, unasked.marked.holds], [34, true], 'a request that asks for no recommendation is not read for marks');

  const failed = gradeInboxArm([{ ...inboxRun('ask-squash', []), status: 'failed', errors: ['provider'] }, inboxRun('ask-squash', [inboxCall({ action: 'list' })], { respondingModel: 'another' })]);
  assert.deepEqual([failed.graded.length, failed.failed.length, failed.foreign.length], [0, 1, 1]);
  const empty = inboxReadings(gradeInboxArm([]), gradeInboxArm([]));
  assert.deepEqual([empty.requested.holds, empty.recorded.holds, empty.marked.holds, empty.holds], [false, false, false, false], 'nothing run, nothing shown');
});
