import { test } from 'node:test';
import assert from 'node:assert/strict';
import { controlKind, groupControls, shownValue, FormState, TEXT, OPTION, OPTIONS, RADIO, FLAG, SET, ACTION } from '../src/fields.js';
// Behavioral / Active / Blackbox / Atomic: how the controls of a document map to the values of its artifact.

/** A form of fields held in memory: what `domFields` is over real controls. `spec`: key → [kind, choices, shown]. */
function memoryFields(spec) {
  const shown = new Map(Object.entries(spec).map(([key, [, , value]]) => [key, value]));
  const fields = { keys: Object.keys(spec), kind: key => spec[key][0], choices: key => spec[key][1], read: key => shown.get(key),
    show: (key, value) => { shown.set(key, value); } };
  return { fields, shown, enter(key, value) { shown.set(key, value); } };
}

test('a control is bound by its tag and type; an input of any other type never is', () => {
  const kind = (tag, type = null, valued = false, multiple = false) => controlKind({ tag, type, valued, multiple });
  assert.deepEqual([kind('input', 'text'), kind('textarea'), kind('select'), kind('select', null, false, true), kind('input', 'radio', true),
    kind('input', 'checkbox'), kind('input', 'checkbox', true), kind('button', 'submit', true)], [TEXT, TEXT, OPTION, OPTIONS, RADIO, FLAG, SET, ACTION]);
  for (const type of ['file', 'password', 'hidden', 'image', 'submit', 'number', 'date', 'email', 'range', 'color']) assert.equal(kind('input', type), null, type);
  assert.equal(kind('div'), null);
});

test('the first control of a key decides its kind; radios, valued checkboxes and buttons share a key, every other second control takes no part', () => {
  const { groups, unbound } = groupControls([
    { key: 'window', kind: RADIO }, { key: 'reviewer', kind: TEXT }, { key: 'window', kind: RADIO }, { key: 'reviewer', kind: TEXT },
    { key: 'window', kind: TEXT }, { key: 'tags', kind: SET }, { key: 'tags', kind: SET }, { key: 'done', kind: FLAG }, { key: 'done', kind: FLAG },
    { key: 'decision', kind: ACTION }, { key: 'decision', kind: ACTION }, { key: 'upload', kind: null }, { key: 'shards', kind: OPTION }, { key: 'shards', kind: OPTION }]);
  assert.deepEqual([...groups], [['window', { kind: RADIO, members: [0, 2] }], ['reviewer', { kind: TEXT, members: [1] }], ['tags', { kind: SET, members: [5, 6] }],
    ['done', { kind: FLAG, members: [7] }], ['decision', { kind: ACTION, members: [9, 10] }], ['shards', { kind: OPTION, members: [12] }]]);
  assert.deepEqual(unbound, [3, 4, 8, 11, 13]);
  // A key that a control without a kind had first is still free for the next control.
  assert.deepEqual([...groupControls([{ key: 'k', kind: null }, { key: 'k', kind: TEXT }]).groups.keys()], ['k']);
});

test('a control shows the stored value of its key, what the document declares where the key has none, and never a value it does not offer', () => {
  assert.equal(shownValue(TEXT, [], undefined, 'declared'), 'declared');
  assert.deepEqual([shownValue(TEXT, [], 'stored', ''), shownValue(TEXT, [], '', 'd'), shownValue(TEXT, [], 42, ''), shownValue(TEXT, [], { a: [1] }, ''), shownValue(TEXT, [], null, 'd')],
    ['stored', '', '42', '{"a":[1]}', 'null']);
  assert.deepEqual([shownValue(OPTION, ['2', '4'], '2', '4'), shownValue(OPTION, ['2', '4'], '8', '4'), shownValue(OPTION, ['2', '4'], 2, '4'), shownValue(OPTION, ['2', '4'], undefined, '4')],
    ['2', '4', '4', '4']);
  assert.deepEqual([shownValue(OPTIONS, ['a', 'b', 'c'], ['c', 'x', 'a'], ['b']), shownValue(OPTIONS, ['a', 'b'], 'a', ['b']), shownValue(OPTIONS, ['a'], [], ['a'])], [['a', 'c'], ['b'], []]);
  assert.deepEqual([shownValue(RADIO, ['x', 'y'], 'y', 'x'), shownValue(RADIO, ['x', 'y'], 'z', 'x'), shownValue(RADIO, ['x', 'y'], undefined, null)], ['y', null, null]);
  assert.deepEqual([shownValue(FLAG, [], true, false), shownValue(FLAG, [], false, true), shownValue(FLAG, [], 'true', true), shownValue(FLAG, [], undefined, true)], [true, false, false, true]);
  assert.deepEqual([shownValue(SET, ['a', 'b'], ['b', 'a'], []), shownValue(SET, ['a', 'b'], 'a', ['a']), shownValue(SET, ['a', 'b'], undefined, ['a'])], [['a', 'b'], [], ['a']]);
});

test('a reader who changes nothing writes nothing, whatever the document declares and whatever is stored', () => {
  const { fields, shown } = memoryFields({ window: [RADIO, ['tonight', 'weekend'], 'weekend'], done: [FLAG, [], true], note: [TEXT, [], 'declared'] });
  const form = new FormState(fields);
  form.apply({});
  assert.deepEqual([form.unsaved(), form.pending()], [[], {}]);
  assert.deepEqual([...shown], [['window', 'weekend'], ['done', true], ['note', 'declared']]);
  form.apply({ window: 'tonight', note: 42, unknown: 'ignored' });
  assert.deepEqual([...shown], [['window', 'tonight'], ['done', true], ['note', '42']]);
  assert.deepEqual([form.unsaved(), form.pending()], [[], {}]);
});

test('a key is unsaved while its control was changed and shows another value than the stored one; only unsaved keys are written, in the order of the document', () => {
  const { fields, enter } = memoryFields({ window: [RADIO, ['tonight', 'weekend'], 'weekend'], done: [FLAG, [], false], note: [TEXT, [], ''] });
  const form = new FormState(fields);
  form.apply({ note: 'first' });
  enter('note', 'second'); form.touch('note');
  enter('window', 'tonight'); form.touch('window');
  assert.deepEqual([form.unsaved(), form.pending()], [['window', 'note'], { window: 'tonight', note: 'second' }]);
  // Changed back to what is stored: nothing to write for it. Changed to what the document declares while a value is stored: still a change.
  enter('note', 'first');
  assert.deepEqual(form.pending(), { window: 'tonight' });
  enter('note', '');
  assert.deepEqual(form.pending(), { window: 'tonight', note: '' });
  // A control that changed without the form being told is not a reader's change.
  enter('done', true);
  assert.deepEqual(form.unsaved(), ['window', 'note']);
  form.touch('not a key');
  assert.deepEqual(form.unsaved(), ['window', 'note']);
});

test('after a save the form shows what is stored, another reader\'s edits included, and keeps what its reader entered meanwhile', () => {
  const { fields, shown, enter } = memoryFields({ a: [TEXT, [], ''], b: [TEXT, [], ''], c: [FLAG, [], false] });
  const form = new FormState(fields);
  form.apply({});
  enter('a', 'mine'); form.touch('a');
  enter('b', 'typed while saving'); form.touch('b');
  // The save of `a` returned; another reader set `b` and `c` meanwhile.
  form.apply({ a: 'mine', b: 'theirs', c: true });
  assert.deepEqual([...shown], [['a', 'mine'], ['b', 'typed while saving'], ['c', true]]);
  assert.deepEqual(form.pending(), { b: 'typed while saving' });
  form.discard();
  assert.deepEqual([[...shown], form.unsaved()], [[['a', 'mine'], ['b', 'theirs'], ['c', true]], []]);
  // Discarded keys follow what is stored again.
  form.apply({ a: 'mine', b: 'newer', c: true });
  assert.equal(shown.get('b'), 'newer');
});

test('a stored value that a control cannot show is not overwritten until its reader chooses', () => {
  const { fields, shown, enter } = memoryFields({ window: [RADIO, ['tonight', 'weekend'], 'weekend'], shards: [OPTION, ['2', '4'], '4'] });
  const form = new FormState(fields);
  form.apply({ window: 'next month', shards: '16' });
  assert.deepEqual([[...shown], form.pending()], [[['window', null], ['shards', '4']], {}]);
  enter('window', 'tonight'); form.touch('window');
  assert.deepEqual(form.pending(), { window: 'tonight' });
});
