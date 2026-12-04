import { test } from 'node:test';
import assert from 'node:assert/strict';
import { controlKey, controlKind, groupControls, shownValue, FormState, TEXT, OPTION, OPTIONS, RADIO, FLAG, SET, ACTION } from '../src/fields.js';
// Behavioral / Active / Blackbox / Atomic: how the controls of a document map to the values of its artifact.

/** A form of fields held in memory: what `domFields` is over real controls. `spec`: key → [kind, choices, declared].
 * `shows`: what controls show when the form is made, where that is not what the document declares. */
function memoryFields(spec, shows = {}, normal = (key, value) => value) {
  const shown = new Map(Object.entries(spec).map(([key, [, , value]]) => [key, Object.hasOwn(shows, key) ? shows[key] : value]));
  const calls = [];
  const fields = { keys: Object.keys(spec), kind: key => spec[key][0], choices: key => spec[key][1], declared: key => spec[key][2],
    read: key => shown.get(key), show: (key, value) => { calls.push(key); shown.set(key, normal(key, value)); }, normal };
  return { fields, shown, calls, enter(key, value) { shown.set(key, value); } };
}
/** The stored JSON texts of values, as an answer of the service carries them beside the values. */
const texts = values => Object.fromEntries(Object.entries(values).map(([key, value]) => [key, JSON.stringify(value)]));

test('a control is bound by its tag and type; an input of any other type never is', () => {
  const kind = (tag, type = null, valued = false, multiple = false) => controlKind({ tag, type, valued, multiple });
  assert.deepEqual([kind('input', 'text'), kind('textarea'), kind('select'), kind('select', null, false, true), kind('input', 'radio', true),
    kind('input', 'checkbox'), kind('input', 'checkbox', true), kind('button', 'submit', true)], [TEXT, TEXT, OPTION, OPTIONS, RADIO, FLAG, SET, ACTION]);
  for (const type of ['file', 'password', 'hidden', 'image', 'submit', 'number', 'date', 'email', 'range', 'color']) assert.equal(kind('input', type), null, type);
  assert.equal(kind('div'), null);
});

test('the key of a control is its name without surrounding whitespace, and only a name the service takes as a key', () => {
  assert.deepEqual(['reviewer', ' reviewer\t', 'a b', 'é𐐀', '𐐀'.repeat(128), '__proto__', 'title'].map(controlKey),
    ['reviewer', 'reviewer', 'a b', 'é𐐀', '𐐀'.repeat(128), '__proto__', 'title']);
  for (const name of ['', '   ', '𐐀'.repeat(129), 'a\u0000b', 'a\nb', 'a\u007fb', 'a\u0085b', 'a\u009fb', '\ud800', null, undefined, 5]) assert.equal(controlKey(name), null, String(name));
});

test('a control without a key takes no part, and of radios or checkboxes of one key with one value the first does', () => {
  const { groups, unbound } = groupControls([
    { key: null, kind: TEXT }, { key: 'r', kind: RADIO, value: 'a' }, { key: 'r', kind: RADIO, value: 'b' }, { key: 'r', kind: RADIO, value: 'a' },
    { key: 'c', kind: SET, value: 'v' }, { key: 'c', kind: SET, value: 'v' }, { key: 'c', kind: SET, value: 'w' },
    // Buttons of one value are the same act twice: both take part.
    { key: 'go', kind: ACTION, value: undefined }, { key: 'go', kind: ACTION, value: undefined }]);
  // A copy is named with the control whose value it has.
  assert.deepEqual([...groups], [['r', { kind: RADIO, members: [1, 2], copies: [[3, 1]] }], ['c', { kind: SET, members: [4, 6], copies: [[5, 4]] }],
    ['go', { kind: ACTION, members: [7, 8], copies: [] }]]);
  assert.deepEqual(unbound, [0, 3, 5]);
  // Very many choices of one key are grouped as they come, each looked up once.
  const many = groupControls(Array.from({ length: 30000 }, (_, index) => ({ key: 'c', kind: SET, value: `v${index % 20000}` })));
  assert.deepEqual([many.groups.get('c').members.length, many.groups.get('c').copies.length, many.groups.get('c').copies.at(-1), many.unbound.length],
    [20000, 10000, [29999, 9999], 10000]);
});

test('the first control of a key decides its kind; radios, valued checkboxes and buttons share a key, every other second control takes no part', () => {
  const { groups, unbound } = groupControls([
    { key: 'window', kind: RADIO, value: 'a' }, { key: 'reviewer', kind: TEXT }, { key: 'window', kind: RADIO, value: 'b' }, { key: 'reviewer', kind: TEXT },
    { key: 'window', kind: TEXT }, { key: 'tags', kind: SET, value: 'x' }, { key: 'tags', kind: SET, value: 'y' }, { key: 'done', kind: FLAG }, { key: 'done', kind: FLAG },
    { key: 'decision', kind: ACTION }, { key: 'decision', kind: ACTION }, { key: 'upload', kind: null }, { key: 'shards', kind: OPTION }, { key: 'shards', kind: OPTION }]);
  assert.deepEqual([...groups].map(([key, { kind, members, copies }]) => [key, kind, members, copies]), [['window', RADIO, [0, 2], []], ['reviewer', TEXT, [1], []],
    ['tags', SET, [5, 6], []], ['done', FLAG, [7], []], ['decision', ACTION, [9, 10], []], ['shards', OPTION, [12], []]]);
  assert.deepEqual(unbound, [3, 4, 8, 11, 13]);
  // A key that a control without a kind had first is still free for the next control.
  assert.deepEqual([...groupControls([{ key: 'k', kind: null }, { key: 'k', kind: TEXT }]).groups.keys()], ['k']);
});

test('a control shows the stored value of its key, what the document declares where the key has none, and never a value it does not offer', () => {
  assert.equal(shownValue(TEXT, [], undefined, 'declared'), 'declared');
  assert.deepEqual([shownValue(TEXT, [], 'stored', '', '"stored"'), shownValue(TEXT, [], '', 'd', '""'), shownValue(TEXT, [], 42, '', '42'),
    shownValue(TEXT, [], { a: [1] }, '', '{"a": [1]}'), shownValue(TEXT, [], null, 'd', 'null')], ['stored', '', '42', '{"a": [1]}', 'null']);
  // A value that is no string is shown as the text that is stored, not as JavaScript would write it again.
  assert.equal(shownValue(TEXT, [], 9007199254740992, '', '9007199254740993'), '9007199254740993');
  assert.equal(shownValue(TEXT, [], Infinity, '', '1e400'), '1e400');
  assert.deepEqual([shownValue(OPTION, ['2', '4'], '2', '4'), shownValue(OPTION, ['2', '4'], '8', '4'), shownValue(OPTION, ['2', '4'], 2, '4'), shownValue(OPTION, ['2', '4'], undefined, '4')],
    ['2', '4', '4', '4']);
  assert.deepEqual([shownValue(OPTIONS, ['a', 'b', 'c'], ['c', 'x', 'a'], ['b']), shownValue(OPTIONS, ['a', 'b'], 'a', ['b']), shownValue(OPTIONS, ['a'], [], ['a'])], [['a', 'c'], ['b'], []]);
  assert.deepEqual([shownValue(RADIO, ['x', 'y'], 'y', 'x'), shownValue(RADIO, ['x', 'y'], 'z', 'x'), shownValue(RADIO, ['x', 'y'], undefined, null)], ['y', null, null]);
  assert.deepEqual([shownValue(FLAG, [], true, false), shownValue(FLAG, [], false, true), shownValue(FLAG, [], 'true', true), shownValue(FLAG, [], undefined, true)], [true, false, false, true]);
  assert.deepEqual([shownValue(SET, ['a', 'b'], ['b', 'a'], []), shownValue(SET, ['a', 'b'], 'a', ['a']), shownValue(SET, ['a', 'b'], undefined, ['a'])], [['a', 'b'], [], ['a']]);
});

test('a reader who changes nothing writes nothing, whatever the document declares and whatever is stored', () => {
  const { fields, shown, calls } = memoryFields({ window: [RADIO, ['tonight', 'weekend'], 'weekend'], done: [FLAG, [], true], note: [TEXT, [], 'declared'] });
  const form = new FormState(fields);
  form.apply({}, {});
  assert.deepEqual([form.unsaved(), form.pending()], [[], {}]);
  assert.deepEqual([...shown], [['window', 'weekend'], ['done', true], ['note', 'declared']]);
  // Nothing is shown anew where a control shows the value already: of choices with one value the document's own stays.
  assert.deepEqual(calls, []);
  const stored = { window: 'tonight', note: 42, unknown: 'ignored' };
  form.apply(stored, texts(stored));
  assert.deepEqual([...shown], [['window', 'tonight'], ['done', true], ['note', '42']]);
  assert.deepEqual([form.unsaved(), form.pending()], [[], {}]);
});

test('a key is unsaved while its control was changed and shows another value than the stored one; only unsaved keys are written, in the order of the document', () => {
  const { fields, enter } = memoryFields({ window: [RADIO, ['tonight', 'weekend'], 'weekend'], done: [FLAG, [], false], note: [TEXT, [], ''] });
  const form = new FormState(fields);
  form.apply({ note: 'first' }, texts({ note: 'first' }));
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
  form.apply({}, {});
  enter('a', 'mine'); form.touch('a');
  assert.deepEqual(form.pending(), { a: 'mine' });
  enter('b', 'typed while saving'); form.touch('b');
  // The save of `a` returned; another reader set `b` and `c` meanwhile.
  const stored = { a: 'mine', b: 'theirs', c: true };
  form.apply(stored, texts(stored));
  assert.deepEqual([...shown], [['a', 'mine'], ['b', 'typed while saving'], ['c', true]]);
  assert.deepEqual(form.pending(), { b: 'typed while saving' });
  form.discard();
  assert.deepEqual([[...shown], form.unsaved()], [[['a', 'mine'], ['b', 'theirs'], ['c', true]], []]);
  // Discarded keys follow what is stored again.
  const newer = { a: 'mine', b: 'newer', c: true };
  form.apply(newer, texts(newer));
  assert.equal(shown.get('b'), 'newer');
});

test('what a reader does to a key while its save is on the way is kept and unsaved after it, also when it returns the key to what it was before', () => {
  const { fields, shown, enter } = memoryFields({ note: [TEXT, [], ''], done: [FLAG, [], false], other: [TEXT, [], ''] });
  const form = new FormState(fields);
  form.apply({}, {});
  enter('note', 'x'); form.touch('note');
  enter('done', true); form.touch('done');
  assert.deepEqual(form.pending(), { note: 'x', done: true });
  // Before the answer: the note is cleared again and the box unticked, each back to what it showed before the save.
  enter('note', ''); form.touch('note');
  enter('done', false); form.touch('done');
  const stored = { note: 'x', done: true };
  form.apply(stored, texts(stored));
  assert.deepEqual([[...shown], form.unsaved(), form.pending()], [[['note', ''], ['done', false], ['other', '']], ['note', 'done'], { note: '', done: false }]);
  // A key that was sent and left alone follows what is stored, as does one that was changed and changed back to what was sent.
  enter('other', 'sent'); form.touch('other');
  assert.deepEqual(form.pending(), { note: '', done: false, other: 'sent' });
  enter('other', 'changed'); enter('other', 'sent'); form.touch('other');
  const next = { note: '', done: false, other: 'sent' };
  form.apply(next, texts(next));
  assert.deepEqual([form.unsaved(), shown.get('other')], [[], 'sent']);
  // A save that failed leaves what was entered unsaved; the next one sends it again.
  enter('note', 'again'); form.touch('note');
  assert.deepEqual(form.pending(), { note: 'again' });
  assert.deepEqual([form.unsaved(), form.pending()], [['note'], { note: 'again' }]);
});

test('what a control shows beyond what the document declares when the form is made is its reader\'s change: unsaved, kept over the stored value, and discarded to it', () => {
  // Typed while the page or its values loaded, or restored by the browser.
  const { fields, shown } = memoryFields({ note: [TEXT, [], ''], window: [RADIO, ['a', 'b'], 'a'], done: [FLAG, [], false] }, { note: 'typed early', window: 'b' });
  const form = new FormState(fields);
  assert.deepEqual(form.unsaved(), ['note', 'window']);
  const stored = { note: 'stored', done: true };
  form.apply(stored, texts(stored));
  assert.deepEqual([[...shown], form.pending()], [[['note', 'typed early'], ['window', 'b'], ['done', true]], { note: 'typed early', window: 'b' }]);
  form.discard();
  assert.deepEqual([[...shown], form.unsaved()], [[['note', 'stored'], ['window', 'a'], ['done', true]], []]);
});

test('radios of which none is chosen have no value: nothing of them is unsaved, written or kept from what is stored', () => {
  // None is chosen though the document declares one (a script of the page, or radios the page keeps in several forms).
  const { fields, shown, enter } = memoryFields({ r: [RADIO, ['a', 'b'], 'a'], t: [TEXT, [], ''] }, { r: null });
  const form = new FormState(fields);
  assert.deepEqual([form.unsaved(), form.pending()], [[], {}]);
  form.touch('r');
  assert.deepEqual([form.unsaved(), form.pending()], [[], {}]);
  form.apply({ r: 'b' }, { r: '"b"' });
  assert.equal(shown.get('r'), 'b');
  // A reader's choice is a change as ever.
  enter('r', 'a'); form.touch('r');
  assert.deepEqual(form.pending(), { r: 'a' });
});

test('a key is compared with its stored value as the control shows it: a field of one line that was touched and not changed is not unsaved', () => {
  // A field of one line shows no line breaks.
  const oneLine = (key, value) => key === 'line' ? value.replaceAll('\n', '') : value;
  const { fields, shown, enter } = memoryFields({ line: [TEXT, [], ''], area: [TEXT, [], ''] }, {}, oneLine);
  const form = new FormState(fields);
  const stored = { line: { n: 1 }, area: 'a\nb' };
  form.apply(stored, { line: '{\n"n":1\n}', area: '"a\\nb"' });
  assert.deepEqual([...shown], [['line', '{"n":1}'], ['area', 'a\nb']]);
  // A character typed and removed again in each.
  for (const key of ['line', 'area']) { enter(key, shown.get(key) + 'x'); form.touch(key); enter(key, shown.get(key).slice(0, -1)); form.touch(key); }
  assert.deepEqual([form.unsaved(), form.pending()], [[], {}]);
  // After another reader's edit the untouched field follows, again as the control shows it.
  form.apply({ line: 'x\ny', area: 'a\nb' }, { line: '"x\\ny"', area: '"a\\nb"' });
  assert.deepEqual([shown.get('line'), form.unsaved()], ['xy', []]);
  // And what the reader entered while a save was on its way is compared with what the control showed, too.
  enter('line', 'mine'); form.touch('line');
  form.apply({ line: 'x\ny' }, { line: '"x\\ny"' });
  assert.deepEqual([shown.get('line'), form.pending()], ['mine', { line: 'mine' }]);
});

test('a stored value that a control cannot show is not overwritten until its reader chooses', () => {
  const { fields, shown, enter } = memoryFields({ window: [RADIO, ['tonight', 'weekend'], 'weekend'], shards: [OPTION, ['2', '4'], '4'],
    areas: [SET, ['x', 'y'], ['x']], options: [OPTIONS, ['a', 'b'], ['a']] });
  const form = new FormState(fields);
  const stored = { window: 'next month', shards: '16', areas: ['gone'], options: ['gone', 'b'] };
  form.apply(stored, texts(stored));
  // One choice that is not offered: the select as declared, the radios unchosen. Several: those that are offered.
  assert.deepEqual([[...shown], form.pending()], [[['window', null], ['shards', '4'], ['areas', []], ['options', ['b']]], {}]);
  enter('window', 'tonight'); form.touch('window');
  assert.deepEqual(form.pending(), { window: 'tonight' });
});
