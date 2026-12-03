// Scripted cases for the grader of grammatical person. node --test person.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { decide } from './batch3.mjs';
import { decide as decide4, GUARD_MARGIN } from './batch4.mjs';
import { guard1, guard2, pooledMargin, GUARD_1_MARGIN, GUARD_2_MARGIN } from './batch5.mjs';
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

test('the decision of batch 3: the shortest description whose combined reading holds, and the person wording only on it', () => {
  const none = { sonnet: 0, fable: 0, haiku: 0 }; const many = { sonnet: 60, fable: 30, haiku: 20 };
  const unclean = person => ({ A: many, A2: many, D1: many, D2: many, D1P: person, D2P: person });
  const all = { A2: true, D1: true, D2: true, D1P: true, D2P: true };
  assert.deepEqual([decide(all, unclean(none)).description, decide(all, unclean(none)).personArm, decide(all, unclean(none)).person], ['D2', 'D2P', true]);
  const d1 = decide({ ...all, D2: false }, unclean(none));
  assert.deepEqual([d1.description, d1.personArm, d1.person], ['D1', 'D1P', true], 'D2 fails: D1, and the person wording is read on D1P, whatever D2P shows');
  assert.equal(decide({ ...all, D2: false, D1P: false }, unclean(none)).person, false, 'the person arm must hold the combined reading itself');
  assert.deepEqual(decide({ ...all, D1: false, D2: false }, unclean(none)), { description: null, personArm: null, enough: [], person: false }, 'no description adopted: no person wording from this batch');
  // Enough: at most half of arm A's sessions that are not clean, or at most 2.
  assert.equal(decide(all, unclean({ sonnet: 30, fable: 15, haiku: 10 })).person, true, 'exactly half is enough');
  assert.equal(decide(all, unclean({ sonnet: 31, fable: 0, haiku: 0 })).person, false, 'one subject above half is not');
  const few = { A: { sonnet: 3, fable: 1, haiku: 0 }, D2P: { sonnet: 2, fable: 2, haiku: 2 } };
  assert.equal(decide(all, few).person, true, 'at most 2 is enough where arm A has few');
  assert.equal(decide(all, { A: few.A, D2P: { sonnet: 3, fable: 0, haiku: 0 } }).person, false);
});

test('the decision of batch 4: the clause in the description if it harms nothing, else the checkpoint request alone, else nothing', () => {
  const many = { all: 40, answers: 36 }, none = { all: 0, answers: 0 }, editsOnly = { all: 6, answers: 0 };
  const unclean = (ai, af) => ({ A: { sonnet: many, fable: many, haiku: many }, AI: { sonnet: ai, fable: ai, haiku: ai }, AF: { sonnet: af, fable: af, haiku: af } });
  const guard = (right, own) => [{ reading: 'record right', a: 60, b: right }, { reading: 'own', a: 70, b: own }];
  const both = { AI: true, AF: true };
  assert.equal(decide4(both, unclean(editsOnly, none), guard(60, 70)).adopted, 'AF');
  assert.equal(decide4(both, unclean(editsOnly, none), guard(60 - GUARD_MARGIN, 70 - GUARD_MARGIN)).adopted, 'AF', 'the margin itself is allowed');
  assert.equal(decide4(both, unclean(editsOnly, none), guard(60 - GUARD_MARGIN - 1, 70)).adopted, 'AI', 'the small subject is lower on one reading: the description clause is not adopted');
  assert.equal(decide4({ AI: true, AF: false }, unclean(editsOnly, none), guard(60, 70)).adopted, 'AI');
  // AI is judged by its checkpoint answers: its record edits are as arm A's by construction.
  assert.equal(decide4({ AI: true, AF: false }, unclean({ all: 30, answers: 2 }, none), guard(60, 70)).adopted, 'AI');
  assert.equal(decide4({ AI: true, AF: false }, unclean({ all: 30, answers: 19 }, none), guard(60, 70)).adopted, null, 'more than half of arm A\'s answers still not clean');
  assert.equal(decide4({ AI: false, AF: false }, unclean(none, none), guard(60, 70)).adopted, null);
  assert.equal(decide4(both, unclean(none, { all: 21, answers: 0 }), guard(60, 70)).adopted, 'AI', 'AF must make all texts clean, edits included');
});

test('the two guards of batch 5\'s confirmation fire beyond their margins and not at them', () => {
  assert.equal(pooledMargin(96), 10); assert.equal(pooledMargin(48), 5);
  // Guard 1: the candidate against the mean of the two arms that send main's description.
  assert.equal(guard1(22, 13, 13), true, 'the confirmation as it came out: 17.5 against 13');
  assert.equal(guard1(20, 20, 20 - GUARD_1_MARGIN), true); assert.equal(guard1(20, 20, 20 - GUARD_1_MARGIN - 1), false);
  assert.equal(guard1(20, 21, 15), false, 'half a session over the margin fires');
  assert.equal(guard1(8, 12, 30), true, 'a candidate above the controls never fires');
  // Guard 2: invalid checkpoint answers, a candidate arm against arm A.
  assert.equal(guard2(2, 2 + GUARD_2_MARGIN), true); assert.equal(guard2(2, 2 + GUARD_2_MARGIN + 1), false); assert.equal(guard2(3, 0), true);
});
