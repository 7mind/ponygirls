import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EditSession, READY, SAVING, FAILED } from '../src/session.js';
import { describeState, ago } from '../src/status.js';
import { ValuesError } from '../src/values.js';
// Behavioral / Active / Blackbox / Atomic: one reader's work on the form of an editable artifact, and its words.

const TIME = '2026-12-04T17:00:00Z';
/** A form whose unsaved keys are what the test puts into `entered`; applying stored values clears the keys they hold. */
function form() {
  const entered = {};
  const applied = [], texts = [];
  let asked = 0;
  return { entered, applied, texts, asked: () => asked,
    apply(values, json) { applied.push(values); texts.push(json); for (const key of Object.keys(entered)) if (entered[key] === values[key]) delete entered[key]; },
    unsaved: () => Object.keys(entered), pending: () => { asked++; return { ...entered }; }, discard() { for (const key of Object.keys(entered)) delete entered[key]; } };
}
/** A client whose `save` waits until the test answers it. */
function client() {
  const calls = [];
  return { calls, save(values) { return new Promise((resolve, reject) => calls.push({ values, resolve, reject })); } };
}
function loaded(overrides = {}) {
  const answer = { editable: true, revision: 0, updatedAt: null, values: {}, ...overrides };
  return { ...answer, json: Object.fromEntries(Object.entries(answer.values).map(([key, value]) => [key, JSON.stringify(value)])) };
}
function session(start = loaded()) {
  const f = form(), c = client(), states = [];
  return { f, c, states, s: new EditSession(c, f, start, state => states.push(state)) };
}

test('the stored values are applied at once; a change is unsaved and nothing is written until a save', () => {
  const { f, c, states, s } = session(loaded({ revision: 2, updatedAt: TIME, values: { a: 1 } }));
  assert.deepEqual([f.applied, f.texts], [[{ a: 1 }], [{ a: '1' }]]);
  assert.deepEqual(s.state, { phase: READY, error: null, editable: true, revision: 2, updatedAt: TIME, values: { a: 1 }, unsaved: [] });
  f.entered.note = 'x'; s.edited();
  assert.deepEqual([states.at(-1).unsaved, c.calls.length], [['note'], 0]);
});

test('a save writes the unsaved keys as one edit, shows what is stored after it, and a second save waits for the first', async () => {
  const { f, c, states, s } = session();
  f.entered.a = 1; f.entered.b = 'two'; s.edited();
  const first = s.save();
  assert.deepEqual([c.calls.map(call => call.values), states.at(-1).phase], [[{ a: 1, b: 'two' }], SAVING]);
  // While it is on its way nothing else is written, and the form is not asked again what is pending: it remembers
  // what it gave for the save that is on its way.
  const asked = f.asked();
  assert.equal(await s.save(), false);
  assert.equal(await s.act('decision', 'approve'), false);
  s.discard();
  assert.deepEqual([c.calls.length, f.unsaved(), f.asked()], [1, ['a', 'b'], asked]);
  c.calls[0].resolve(loaded({ revision: 1, updatedAt: TIME, values: { a: 1, b: 'two', other: true } }));
  assert.equal(await first, true);
  assert.deepEqual(states.at(-1), { phase: READY, error: null, editable: true, revision: 1, updatedAt: TIME, values: { a: 1, b: 'two', other: true }, unsaved: [] });
  assert.deepEqual([f.applied.at(-1), f.texts.at(-1)], [{ a: 1, b: 'two', other: true }, { a: '1', b: '"two"', other: 'true' }]);
});

test('a button writes its own key with whatever is unsaved; a save of nothing and a save of a closed artifact write nothing', async () => {
  const { f, c, s } = session();
  assert.equal(await s.save(), false);
  f.entered.note = 'x';
  const acted = s.act('decision', 'approve');
  assert.deepEqual(c.calls[0].values, { note: 'x', decision: 'approve' });
  c.calls[0].resolve(loaded({ revision: 1, updatedAt: TIME, values: { note: 'x', decision: 'approve' } }));
  assert.equal(await acted, true);
  const closed = session(loaded({ editable: false, revision: 3, updatedAt: TIME }));
  closed.f.entered.note = 'x';
  assert.deepEqual([await closed.s.save(), await closed.s.act('decision', 'approve'), closed.c.calls.length], [false, false, 0]);
});

test('a refused save keeps what was entered and says why; closing during the work ends the editing; discarding clears the failure', async () => {
  const { f, c, states, s } = session();
  f.entered.a = 1;
  const refused = s.save();
  c.calls[0].reject(new ValuesError('rate-limited', 429));
  assert.equal(await refused, false);
  assert.deepEqual([states.at(-1).phase, states.at(-1).error, states.at(-1).unsaved, states.at(-1).editable], [FAILED, 'rate-limited', ['a'], true]);
  const unanswered = s.save();
  c.calls[1].reject(new ValuesError('unavailable', 0));
  assert.equal(await unanswered, false);
  assert.equal(states.at(-1).error, 'unavailable');
  s.discard();
  assert.deepEqual([states.at(-1).phase, states.at(-1).error, states.at(-1).unsaved], [READY, null, []]);
  f.entered.a = 2;
  const closed = s.save();
  c.calls[2].reject(new ValuesError('not-editable', 409));
  await closed;
  assert.deepEqual([states.at(-1).phase, states.at(-1).error, states.at(-1).editable], [FAILED, 'not-editable', false]);
  assert.deepEqual([await s.save(), c.calls.length], [false, 3]);
});

test('a failure that is neither a refusal nor a missing answer is a defect: the reader is told nothing was saved, and the failure is not swallowed', async () => {
  const { f, c, states, s } = session();
  f.entered.a = 1;
  const broken = s.save();
  c.calls[0].reject(new RangeError('a defect'));
  await assert.rejects(broken, RangeError);
  assert.deepEqual([states.at(-1).phase, states.at(-1).error, states.at(-1).unsaved], [FAILED, 'unavailable', ['a']]);
  // The form is not stuck: the next save is sent.
  const next = s.save();
  c.calls[1].resolve(loaded({ revision: 1, updatedAt: TIME, values: { a: 1 } }));
  assert.equal(await next, true);
});

test('the state in words: saved with its age, unsaved with its count, saving, each refusal, and a closed artifact', () => {
  const now = Date.parse(TIME) + 12 * 60000;
  const state = overrides => ({ phase: READY, error: null, editable: true, revision: 3, updatedAt: TIME, values: {}, unsaved: [], ...overrides });
  assert.deepEqual(describeState(state(), now), { tone: 'ok', text: 'Revision 3 · last saved 12 min ago' });
  assert.deepEqual(describeState(state({ revision: 0, updatedAt: null }), now), { tone: 'idle', text: 'Nothing saved yet' });
  assert.deepEqual(describeState(state({ unsaved: ['a'] }), now), { tone: 'warn', text: '1 unsaved change' });
  assert.deepEqual(describeState(state({ unsaved: ['a', 'b', 'c'] }), now), { tone: 'warn', text: '3 unsaved changes' });
  assert.deepEqual(describeState(state({ phase: SAVING, unsaved: ['a'] }), now), { tone: 'run', text: 'Saving…' });
  assert.deepEqual(describeState(state({ editable: false }), now), { tone: 'idle', text: 'Revision 3 · the answers can be read, not changed' });
  assert.deepEqual(describeState(state({ editable: false, revision: 0, updatedAt: null }), now), { tone: 'idle', text: 'Nothing was entered' });
  const failed = error => describeState(state({ phase: FAILED, error, unsaved: ['a'] }), now);
  assert.deepEqual(failed('not-editable'), { tone: 'danger', text: 'Editing was closed: your changes were not saved' });
  assert.match(failed('rate-limited').text, /^Not saved: too many saves/);
  assert.match(failed('too-large').text, /^Not saved: the values are larger/);
  assert.match(failed('quota-exceeded').text, /^Not saved: the history/);
  assert.equal(failed('password-required').text, failed('grant-required').text);
  assert.match(failed('not-found').text, /no longer exists/);
  // No answer, and the service's answer that it is unavailable, leave open whether the edit was stored; a refusal
  // that has no words of its own is said as a refusal, with its code.
  assert.equal(failed('unavailable').text, 'The save was not confirmed: Manure is unavailable, try again');
  for (const code of ['forbidden', 'bad-envelope', 'toString', 'constructor']) assert.equal(failed(code).text, `Not saved: Manure refused the change (${code})`);
});

test('the age of a save is told in minutes, hours and days, and never as a time to come', () => {
  const at = Date.parse(TIME);
  assert.deepEqual([0, 59999, 60000, 59 * 60000, 60 * 60000, 23 * 3600000 + 59 * 60000, 24 * 3600000, 72 * 3600000, -5000].map(age => ago(TIME, at + age)),
    ['just now', 'just now', '1 min ago', '59 min ago', '1 h ago', '23 h ago', '1 d ago', '3 d ago', 'just now']);
});
