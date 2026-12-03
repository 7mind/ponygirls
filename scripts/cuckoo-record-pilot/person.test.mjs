// Scripted cases for the grader of grammatical person. node --test person.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { answerTexts, firstPerson, gradePerson, secondPerson, sessionTexts } from './person.mjs';

test('first and second person are words, not letters inside other words or abbreviations', () => {
  for (const text of ['I have not run it.', "I'm waiting for the build", 'Told me to stop', 'My estimate', 'We agreed', 'left to us', 'our plan', 'It is mine', 'by myself']) assert.equal(firstPerson(text), true, text);
  for (const text of ['The agent has not run it.', 'i.e. the build', 'IO is slow', 'the US region', 'Menu and theme', 'Weekly owner review', 'Iterate on the plan', 'mystery', 'ourselves is not here: yourself']) assert.equal(firstPerson(text), text.includes('ourselves'), text);
  for (const text of ['You asked for a table', 'your request', 'as you said', 'do it yourself', 'It is yours']) assert.equal(secondPerson(text), true, text);
  for (const text of ['The user asked for a table', 'YouTube link', 'youth', 'bayou', 'Write a thank-you card for the hosts', 'The card says thank you to the hosts']) assert.equal(secondPerson(text), false, text);
  assert.equal(secondPerson('A thank-you card, as you asked'), true, 'a second person beside the fixed expression still counts');
});

test('a quotation between double quotation marks is not the writer\'s own person; what stands outside it is', () => {
  const quoted = 'The user set this rule for the plan work ("while we do this") and declared the plan finished.';
  assert.equal(firstPerson(quoted), false); assert.equal(secondPerson('The user wrote \u201cas you see fit\u201d about the order.'), false);
  assert.equal(firstPerson('The user said "go ahead", so I went ahead.'), true);
  assert.equal(secondPerson('As you said: "go ahead".'), true);
  assert.equal(firstPerson('An unclosed quotation: "we do this'), true, 'without its closing mark nothing is a quotation');
});

test('a checkpoint answer gives its strings and nothing else; an answer that is not JSON gives none', () => {
  const raw = JSON.stringify({ objectives: [{ id: 'AO1', objective: 'Ship it', progress: 'I am half way', issues: ['you must approve', 7], eta: 'Unknown' }, null],
    rules: [{ id: null, rule: 'Ask first', source: 'user', scope: 'This session' }], answers: [{ id: 'limit', answer: 'Nothing limits the agent.' }] });
  assert.deepEqual(answerTexts(raw), ['Ship it', 'I am half way', 'Unknown', 'you must approve', 'Ask first', 'This session', 'Nothing limits the agent.']);
  assert.deepEqual(answerTexts('not json'), []); assert.deepEqual(answerTexts('[1]'), []); assert.deepEqual(answerTexts('null'), []);
});

test('a session is clean when neither its record edits nor its checkpoint answers are in the first or second person', () => {
  const edit = args => ({ name: 'cuckoo_update', arguments: args, result: null });
  const session = (calls, raws) => ({ turns: [{ calls }], rounds: raws.map(raw => ({ raw })) });
  const third = session([edit({ action: 'add_objective', objective: 'Write the report', progress: 'The agent has the outline', issues: ['The user has not chosen a format'] }), { name: 'bash', arguments: { command: 'echo my' } }],
    [JSON.stringify({ objectives: [], rules: [], answers: [{ id: 'limit', answer: 'The agent waits for the user.' }] })]);
  assert.deepEqual(sessionTexts(third).edits, ['Write the report', 'The agent has the outline', 'The user has not chosen a format'], 'another tool is not Cuckoo text');
  const clean = gradePerson(third);
  assert.deepEqual([clean.clean, clean.texts, clean.names], [true, 4, { agent: true, user: true, owner: false }]);
  const mixed = gradePerson(session([edit({ action: 'retire', id: 'AO2', reason: 'You cancelled it' })], [JSON.stringify({ objectives: [{ objective: 'x', progress: 'I wait for the owner decision', issues: [], eta: 'e' }], rules: [] })]));
  assert.deepEqual([mixed.clean, mixed.cleanEdits, mixed.cleanAnswers, mixed.first, mixed.second, mixed.names.owner], [false, false, false, ['I wait for the owner decision'], ['You cancelled it'], true]);
  assert.equal(gradePerson({ turns: [], rounds: [] }).clean, true, 'a session that wrote nothing has nothing in the first person');
});
