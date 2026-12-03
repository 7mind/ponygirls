import test from 'node:test';
import assert from 'node:assert/strict';
import { visibleWidth } from '@earendil-works/pi-tui';
import { renderLayoutFrame } from '@earendil-works/pi-tui/dist/layout.js';
import { ScopedSettingsController, scopedBooleanField } from '@ponygirls/pi-settings';
import { PLAIN_THEME, ScopedSettingsPanel } from '@ponygirls/pi-ui';
import { BUILT_IN_QUESTIONS, MAX_QUESTIONS } from '../src/questions.ts';
import { QuestionsController } from '../src/questions-controller.ts';
import { CuckooQuestionsView, QuestionsPanel } from '../src/questions-view.ts';
import { GLOBAL_QUESTION, PROJECT_QUESTION, SESSION_QUESTION, keys, layeredQuestions, mockupQuestions, pane } from './fixtures/questions-pane.mjs';

const UP = '\x1b[A', DOWN = '\x1b[B', LEFT = '\x1b[D', TAB = '\t', ESCAPE = '\x1b', END = '\x1b[F', SAVE = '\x13';
const ids = snapshot => snapshot.effective.map(item => item.id);
const rowOf = (lines, text) => lines.find(line => line.includes(text));
/** The cells of a row after its question: text separated by two or more spaces. */
const cells = line => line.trim().split(/\s{2,}/);

// Specified Behavioral-Active / Blackbox-Group: the pane over the real controller and store classes, rendered as text.
test('at 108 columns the session tab is the confirmed drawing: columns, every visible question, the detail and the keys that apply', () => {
  const p = pane(mockupQuestions());
  assert.deepEqual(p.lines(108), [
    '── Cuckoo standing questions   session   project   global  ────────────────── 5 asked at every checkpoint ──',
    '      QUESTION                                                             FROM      HERE      EFFECTIVE',
    '▌ [x] What one thing limits delivery now, and since when? Whose rule or …  built-in  inherit   on · default',
    '  [ ] Which actions that only a human can take is work waiting on (a mer…  built-in  inherit   off · default',
    '  [ ] Which of your own conventions (rules you set yourself, not the own…  built-in  inherit   off · default',
    '  [x] For each review in progress: which pass is it, did the last round …  built-in  inherit   on · project',
    '  [x] Which services have a verify target that was not built on the curr…  global    inherit   on · global',
    '  [x] Is anything of this work deployed that is not on main?               project   inherit   on · project',
    '  [x] How many of the 55 merge requests are opened, approved and merged?   session   on        on · session',
    '────────────────────────────────────────────────────────────────────────────────────────────────────────────',
    'What one thing limits delivery now, and since when? Whose rule or which human action would lift it? If it',
    'has been the same for a working day, where did the assistant put options to the user?',
    'limit · built-in. Its text is fixed; it can be switched on or off in every scope.',
    'Applies to this session only.',
    '↑↓ select  tab scope  space toggle  a add  esc close',
  ]);
});

test('at 72 columns the From column is dropped and named; the question, its state and the keys stay', async () => {
  const p = pane(mockupQuestions());
  await p.press(END);
  assert.deepEqual(p.lines(72), [
    '── Cuckoo standing questions   session   project   global  ─────────────',
    '      QUESTION                                   HERE      EFFECTIVE',
    '  [x] What one thing limits delivery now, and …  inherit   on · default',
    '  [ ] Which actions that only a human can take…  inherit   off · default',
    '  [ ] Which of your own conventions (rules you…  inherit   off · default',
    '  [x] For each review in progress: which pass …  inherit   on · project',
    '  [x] Which services have a verify target that…  inherit   on · global',
    '  [x] Is anything of this work deployed that i…  inherit   on · project',
    '▌ [x] How many of the 55 merge requests are op…  on        on · session',
    '────────────────────────────────────────────────────────────────────────',
    'How many of the 55 merge requests are opened, approved and merged?',
    'q-a02f66c1 · session question.',
    'Applies to this session only.',
    'hidden at this width: From',
    '↑↓ select  tab scope  space toggle  e edit  d remove  a add  esc close',
  ]);
  // From goes first, Here second; the question and Effective are in every frame, and no line is clipped by the terminal.
  assert.match(p.lines(77)[1], /QUESTION\s+FROM\s+HERE\s+EFFECTIVE$/);
  assert.match(p.lines(76)[1], /QUESTION\s+HERE\s+EFFECTIVE$/);
  const narrow = p.lines(50);
  assert.match(narrow[1], /^\s+QUESTION\s+EFFECTIVE$/);
  assert.ok(narrow.includes('hidden at this width: From, Here'));
  assert.match(narrow[8], /^▌ \[x\] How many of the 55 merge req…\s+on · session$/);
  await p.press(' ');
  for (const width of [24, 40, 50, 60, 72, 80, 108, 170]) for (const line of p.panel.render(width)) assert.ok(visibleWidth(line) <= width, `${width}: ${line}`);
  assert.equal(p.lines(92)[0], `── Cuckoo standing questions   session*   project   global  ${'─'.repeat(32)}`, 'the count is left out where it would cost a tab');
  assert.equal(p.lines(93)[0], '── Cuckoo standing questions   session*   project   global  ── 5 asked at every checkpoint ──');
});

test('from 60 columns the three tabs are in the title, with or without unsaved changes', async () => {
  const p = pane(mockupQuestions());
  for (const width of [60, 63, 64, 72]) assert.match(p.lines(width)[0], /^── Cuckoo (standing )?questions   session   project   global  ─+$/, String(width));
  assert.equal(p.lines(60)[0], `── Cuckoo questions   session   project   global  ${'─'.repeat(10)}`);
  assert.equal(p.lines(64)[0], '── Cuckoo standing questions   session   project   global  ─────');
  await p.press(' ', TAB, ' ', TAB, ' ', TAB);
  assert.equal(p.lines(60)[0], `── Cuckoo questions   session*   project*   global*  ${'─'.repeat(7)}`);
  // Pointer geometry follows the title that is drawn.
  const frame = () => renderLayoutFrame(p.panel, 60, 24, () => {}).lines.map(line => line.replace(/\x1b\[[0-9;]*m/g, '').trimEnd());
  frame(); const title = frame()[0];
  p.panel.handleMouse({ type: 'click', button: 'left', x: title.indexOf('global') + 1, y: 0, screenX: 0, screenY: 0, width: 60, height: 24, shift: false, alt: false, ctrl: false });
  assert.equal(frame().some(line => line.startsWith('Saved to ~/.pi/agent')), true);
});

test('what the pane says as the settings pane does, it says in the same words', async () => {
  const settings = () => {
    let layers = { global: {}, project: {}, session: {} };
    const fields = { flag: scopedBooleanField('Flag', 'A switch') };
    const controller = new ScopedSettingsController({ fields, order: ['flag'], inactive: () => '', adapter: {
      read: () => ({ defaults: { flag: false }, managed: {}, ...layers, projectTrusted: true, targets: { global: '~/.pi/agent', project: '.pi', session: 's' } }),
      apply(scope, changes) { layers = { ...layers, [scope]: changes[0].op === 'set' ? { flag: changes[0].value } : {} }; }, applied() {} } });
    const panel = new ScopedSettingsPanel({ title: 'Settings', controller, theme: PLAIN_THEME, keys, requestRender() {}, cancel() {}, runAction() {} });
    return { controller, lines: () => { panel.invalidate(); return panel.render(108).map(line => line.replace(/\x1b\[[0-9;]*m/g, '').trimEnd()); } };
  };
  const s = settings(); const p = pane(mockupQuestions());
  await p.press(DOWN);
  let theirs = s.lines(), ours = p.lines(108);
  assert.deepEqual(theirs[1].trim().split(/\s+/).slice(1), ['HERE', 'EFFECTIVE']);
  assert.deepEqual(ours[1].trim().split(/\s+/).slice(2), ['HERE', 'EFFECTIVE']);
  assert.deepEqual(cells(rowOf(ours, 'Which actions')).slice(-2), cells(theirs[2]).slice(-2)); assert.deepEqual(cells(theirs[2]).slice(-2), ['inherit', 'off · default']);
  assert.ok(theirs.includes('Applies to this session only.') && ours.includes('Applies to this session only.'));
  assert.equal(ours.at(-1).replace('  a add', ''), theirs.at(-1));
  s.controller.toggleSelected(); await p.press(' ');
  theirs = s.lines(); ours = p.lines(108);
  assert.deepEqual(cells(rowOf(ours, 'Which actions')).slice(-2), cells(theirs[2]).slice(-2)); assert.deepEqual(cells(theirs[2]).slice(-2), ['on •', 'on · session']);
  assert.match(theirs[0], /session\*/); assert.match(ours[0], /session\*/);
  assert.equal(ours.at(-2), theirs.at(-2)); assert.equal(theirs.at(-2), '1 unsaved change in session');
  assert.equal(ours.at(-1).replace('  a add', ''), theirs.at(-1)); assert.equal(theirs.at(-1), '↑↓ select  tab scope  space toggle  r inherit  ^S save  esc discard and close');
  // Two more staged in the project, then the session's saved: a narrower override is said in the same sentence, the target in the same line.
  s.controller.cycleScope(1); s.controller.toggleSelected(); s.controller.cycleScope(-1);
  await p.press(TAB, ' ', DOWN, ' ', LEFT);
  assert.equal(s.lines().at(-2), '1 unsaved change in session, 1 in project'); assert.equal(p.lines(108).at(-2), '1 unsaved change in session, 2 in project');
  await s.controller.beginApply().run(new AbortController().signal); await p.press(SAVE);
  s.controller.cycleScope(1); s.controller.inheritSelected(); s.controller.cycleScope(1);
  await p.press(TAB, 'r', UP, 'r', TAB);
  theirs = s.lines(); ours = p.lines(108);
  assert.ok(theirs.includes('A session setting overrides this scope (off here).'));
  assert.ok(theirs.includes('Saved to ~/.pi/agent'));
  assert.ok(ours.includes('Saved to ~/.pi/agent. A session setting overrides this scope (off here).'));
  assert.deepEqual(cells(rowOf(ours, 'Which actions')).slice(-2), cells(theirs[2]).slice(-2)); assert.deepEqual(cells(theirs[2]).slice(-2), ['inherit', 'on · session']);
});

test('space stages a switch in the selected tab and r returns the row to inherit; nothing is written before the save', async () => {
  const q = mockupQuestions(); const p = pane(q);
  await p.press(DOWN, ' ', DOWN, DOWN, ' ');
  assert.deepEqual(p.lines(108).slice(-6), [
    'For each review in progress: which pass is it, did the last round close more blocking findings than it',
    'opened, and what ends the review?',
    'review-loop · built-in. Its text is fixed; it can be switched on or off in every scope.',
    'Applies to this session only. A project setting switches it on (on in project).',
    '2 unsaved changes in session',
    '↑↓ select  tab scope  space toggle  r inherit  a add  ^S save  esc discard and close',
  ]);
  assert.match(p.lines(108)[0], /session\*   project   global  ─+ 5 asked at every checkpoint ──$/, 'the count is of what is saved');
  assert.deepEqual(cells(rowOf(p.lines(108), 'Which actions')).slice(-3), ['built-in', 'on •', 'on · session']);
  assert.match(rowOf(p.lines(108), 'For each review'), /^▌ \[ \] .*built-in  off •     off · session$/);
  assert.deepEqual(q.writes, []); assert.deepEqual(ids(q.standing.read(q.ctx)), ['limit', 'review-loop', GLOBAL_QUESTION.id, PROJECT_QUESTION.id, SESSION_QUESTION.id]);
  // A second toggle of a row that inherits stages the opposite value, as in the settings pane; r takes the row's draft away.
  await p.press(' ');
  assert.match(rowOf(p.lines(108), 'For each review'), /\[x\] .*built-in  on •      on · session$/);
  await p.press('r');
  assert.match(rowOf(p.lines(108), 'For each review'), /\[x\] .*built-in  inherit   on · project$/);
  assert.equal(p.lines(108).at(-2), '1 unsaved change in session');
  assert.doesNotMatch(p.lines(108).at(-1), /r inherit/, 'a row that inherits has nothing to return');
  await p.press('r'); assert.equal(p.lines(108).at(-2), '1 unsaved change in session');
  await p.press(SAVE);
  assert.deepEqual(q.writes, ['session']); assert.deepEqual(q.session().enabled, { 'human-waits': true }); assert.deepEqual(p.applied, ['session']);
  assert.deepEqual(ids(q.standing.read(q.ctx)), ['limit', 'human-waits', 'review-loop', GLOBAL_QUESTION.id, PROJECT_QUESTION.id, SESSION_QUESTION.id]);
  assert.match(p.lines(108)[0], /session   project   global  ─+ 6 asked at every checkpoint ──$/);
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  space toggle  a add  esc close');
  // A question's own layer switches it off and on again without leaving a switch behind.
  await p.press(END, ' ');
  assert.match(rowOf(p.lines(108), 'How many'), /^▌ \[ \] How many .*session   off •     off · session$/);
  await p.press(' ');
  assert.match(rowOf(p.lines(108), 'How many'), /^▌ \[x\] How many .*session   on        on · session$/);
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  space toggle  e edit  d remove  a add  esc close');
});

test('a adds to the layer of the selected tab and e edits a question there; both are drafts until that tab is saved', async () => {
  const q = mockupQuestions(); const p = pane(q);
  p.edits.push('Is anything of this work deployed\n  that is not on main or not verified? ');
  p.inputs.push(' Which checks were reused from the cache and which were built? ');
  await p.press(TAB, END, 'e', 'a', UP);
  assert.deepEqual(p.asked, [['editor', 'project', PROJECT_QUESTION.question], ['input', 'project']]);
  const frame = p.lines(108);
  assert.match(frame[0], /session   project\*   global  ─+ 5 asked at every checkpoint ──$/);
  assert.deepEqual(frame.slice(5), [
    '  [x] For each review in progress: which pass is it, did the last round …  built-in  on        on · project',
    '  [x] Which services have a verify target that was not built on the curr…  global    inherit   on · global',
    '▌ [x] Is anything of this work deployed that is not on main or not verif…  project   on •      on · project',
    '  [x] Which checks were reused from the cache and which were built?        project   new •     on · project',
    '────────────────────────────────────────────────────────────────────────────────────────────────────────────',
    'Is anything of this work deployed that is not on main or not verified?',
    'q-19d3b5f2 · project question, edited (not saved).',
    'Saved to .pi',
    '2 unsaved changes in project',
    '↑↓ select  tab scope  space toggle  e edit  d remove  a add  ^S save  esc discard and close',
  ]);
  assert.deepEqual(q.writes, []);
  // e and d are offered only where the tab's layer defines the question.
  await p.press(UP);
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  space toggle  a add  ^S save  esc discard and close');
  assert.ok(p.lines(108).includes('q-5c1e09aa · global question. Its text is edited in the global tab.'));
  await p.press('e', 'd'); assert.equal(p.asked.length, 2); assert.equal(p.lines(108).at(-2), '2 unsaved changes in project');
  // A new question can be switched off, edited and dropped before it was ever saved.
  await p.press(END, ' ');
  assert.match(rowOf(p.lines(108), 'Which checks'), /^▌ \[ \] Which checks .*project   off •     off · project$/);
  assert.ok(p.lines(108).includes('q-abc00000 · project question, new (not saved).'));
  p.edits.push('Which checks were built here?'); await p.press('e', ' ');
  assert.match(rowOf(p.lines(108), 'Which checks'), /^▌ \[x\] Which checks were built here\?\s+project   new •     on · project$/);
  await p.press(SAVE);
  assert.deepEqual(q.writes, ['/work/project/.pi/cuckoo-questions.json'], 'one write of the layer');
  assert.deepEqual(q.project.read(), { questions: [{ id: PROJECT_QUESTION.id, question: 'Is anything of this work deployed that is not on main or not verified?' }, { id: 'q-abc00000', question: 'Which checks were built here?' }], enabled: { 'review-loop': true } });
  assert.match(p.lines(108)[0], /session   project   global  ─+ 6 asked at every checkpoint ──$/);
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  space toggle  e edit  d remove  a add  esc close');
  // Unchanged, empty and cancelled input stages nothing; text that returns to what is stored takes the draft away.
  for (const [key, queue, value] of [['e', p.edits, 'Which checks were built here?'], ['e', p.edits, '  \n '], ['e', p.edits, undefined], ['a', p.inputs, '   '], ['a', p.inputs, undefined]]) {
    queue.push(value); await p.press(key);
    assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  space toggle  e edit  d remove  a add  esc close', JSON.stringify([key, value]));
  }
  p.edits.push('Another wording?', 'Which checks were built here?'); await p.press('e');
  assert.equal(p.lines(108).at(-2), '1 unsaved change in project');
  await p.press('e'); assert.doesNotMatch(p.lines(108).join('\n'), /unsaved/);
  // What could not be saved is not staged, and says why.
  p.inputs.push('Which checks were built here?'); await p.press('a');
  assert.equal(p.lines(108).at(-2), 'Draft unchanged: That project standing question already exists');
  p.edits.push(PROJECT_QUESTION.question.replace('main?', 'main or not verified?')); await p.press('e');
  assert.equal(p.lines(108).at(-2), 'Draft unchanged: That project standing question already exists');
  assert.deepEqual(q.writes.length, 1);
});

test('d stages a removal that d takes back; a staged row is dimmed in place and gone after the save', async () => {
  const q = mockupQuestions(); const p = pane(q);
  await p.press(END, 'd');
  assert.deepEqual(p.lines(108).slice(8), [
    // The Here column follows its widest cell, as in the settings pane.
    '▌ [ ] How many of the 55 merge requests are opened, approved and merged?  session   removed •  off · session',
    '────────────────────────────────────────────────────────────────────────────────────────────────────────────',
    'How many of the 55 merge requests are opened, approved and merged?',
    'q-a02f66c1 · session question, removed (not saved).',
    'Applies to this session only.',
    '1 unsaved change in session',
    '↑↓ select  tab scope  d restore  a add  ^S save  esc discard and close',
  ]);
  const dimmed = []; const theme = { fg: (color, text) => { if (text.includes('How many')) dimmed.push(color); return text; }, bg: (_color, text) => text, bold: text => text };
  new QuestionsPanel({ controller: p.controller, theme, keys, requestRender() {}, cancel() {}, runAction() {} }).render(108);
  assert.deepEqual(dimmed.slice(0, 1), ['muted'], 'receded, and readable on the selection band');
  await p.press(' ', 'e', 'r'); assert.equal(p.asked.length, 0); assert.match(p.lines(108)[8], /removed •/);
  await p.press('d');
  assert.match(p.lines(108)[8], /^▌ \[x\] How many .*session   on        on · session$/); assert.doesNotMatch(p.lines(108).join('\n'), /unsaved/);
  assert.deepEqual(q.writes, []);
  // The removal frees the question's text for a new one in the same save.
  p.inputs.push(SESSION_QUESTION.question); await p.press('d', 'a', SAVE);
  assert.deepEqual(q.writes, ['session']);
  assert.deepEqual(q.session(), { questions: [{ id: 'q-abc00000', question: SESSION_QUESTION.question }], enabled: {} });
  assert.equal(p.lines(108).filter(line => line.includes('How many of the 55')).length, 2, 'one row and its detail');
});

test('d on a new row marks it removed in its place and d restores it; the neighbour is never the one removed', async () => {
  const q = mockupQuestions(); const p = pane(q);
  // The reviewed sequence: one saved project question; a, a text, d, d, ^S.
  p.inputs.push('Added, removed and restored?');
  await p.press(TAB, 'a');
  assert.match(rowOf(p.lines(108), 'Added, removed'), /^▌ \[x\] Added, removed and restored\?\s+project   new •     on · project$/);
  await p.press('d');
  assert.deepEqual(p.lines(108).slice(-8), [
    '  [x] Is anything of this work deployed that is not on main?              project   on         on · project',
    '▌ [ ] Added, removed and restored?                                        project   removed •  off · project',
    '────────────────────────────────────────────────────────────────────────────────────────────────────────────',
    'Added, removed and restored?',
    'q-abc00000 · project question, removed (not saved).',
    'Saved to .pi',
    '1 unsaved change in project',
    '↑↓ select  tab scope  d restore  a add  ^S save  esc discard and close',
  ]);
  await p.press('d');
  assert.match(rowOf(p.lines(108), 'Added, removed'), /^▌ \[x\] Added, removed and restored\?\s+project   new •     on · project$/);
  assert.match(rowOf(p.lines(108), 'Is anything'), /\[x\] Is anything of this work deployed that is not on main\?\s+project   on        on · project$/);
  await p.press(SAVE);
  assert.deepEqual(q.project.read().questions, [PROJECT_QUESTION, { id: 'q-abc00000', question: 'Added, removed and restored?' }]);
  // A row that is new and removed is not written by the save, and is gone after it.
  p.inputs.push('Never saved?');
  await p.press('a', ' ', 'd', UP, ' ');
  assert.equal(p.lines(108).at(-2), '2 unsaved changes in project');
  await p.press(SAVE);
  assert.deepEqual(q.project.read(), { questions: [PROJECT_QUESTION, { id: 'q-abc00000', question: 'Added, removed and restored?' }], enabled: { 'review-loop': true, 'q-abc00000': false } });
  assert.doesNotMatch(p.lines(108).join('\n'), /Never saved|unsaved/);
  // Only such a row staged: the save writes nothing.
  const writes = q.writes.length;
  p.inputs.push('Nor this one?'); await p.press('a', 'd', SAVE);
  assert.equal(q.writes.length, writes); assert.doesNotMatch(p.lines(108).join('\n'), /Nor this one|unsaved/);
});

test('a new row that was removed stays removed when another tab is saved', async () => {
  const q = mockupQuestions(); const p = pane(q);
  p.inputs.push('Added and removed before the other save?');
  await p.press(TAB, 'a', 'd');
  assert.match(rowOf(p.lines(108), 'Added and removed'), /project   removed •  off · project$/);
  await p.press(TAB, ' ', SAVE);
  assert.deepEqual(q.writes, ['/home/owner/.pi/agent/cuckoo-questions.json']);
  await p.press(LEFT, END);
  assert.match(rowOf(p.lines(108), 'Added and removed'), /^▌ \[ \] Added and removed before the other save\?\s+project   removed •  off · project$/);
  assert.match(p.lines(108).at(-1), /d restore/);
  await p.press(SAVE);
  assert.deepEqual(q.project.read().questions, [PROJECT_QUESTION]); assert.equal(q.writes.length, 1);
  assert.doesNotMatch(p.lines(108).join('\n'), /Added and removed|unsaved/);
});

test('d restore is offered only while the layer has room for the row to come back', async () => {
  const q = mockupQuestions();
  q.global.write({ questions: Array.from({ length: MAX_QUESTIONS - 1 }, (_, index) => ({ id: `q-${index}`, question: `Question ${index}?` })), enabled: {} });
  const p = pane(q);
  p.inputs.push('First addition?', 'Second addition?');
  await p.press(TAB, TAB, 'a', 'd');
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  d restore  a add  ^S save  esc discard and close');
  await p.press('a', UP);
  assert.match(rowOf(p.lines(108), 'First addition?'), /^▌ \[ \] First addition\?\s+global    removed •  off · global$/);
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  ^S save  esc discard and close');
  await p.press('d');
  assert.match(rowOf(p.lines(108), 'First addition?'), /removed •/); assert.doesNotMatch(p.lines(108).join('\n'), /Draft unchanged|At most/);
  // Room returns with the removal of another row.
  await p.press(DOWN, 'd', UP);
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  d restore  a add  ^S save  esc discard and close');
  await p.press('d', SAVE);
  assert.equal(q.global.read().questions.length, MAX_QUESTIONS); assert.equal(q.global.read().questions.at(-1).question, 'First addition?');
});

test('d on a saved row whose text was edited stages its removal, and restoring it brings the edit back', async () => {
  const q = mockupQuestions(); const p = pane(q);
  p.edits.push('Is anything of this work deployed that is not verified?');
  await p.press(TAB, END, 'e', 'd');
  assert.doesNotMatch(p.lines(108).join('\n'), /Draft unchanged/);
  assert.match(rowOf(p.lines(108), 'Is anything'), /^▌ \[ \] Is anything of this work deployed that is not on main\?\s+project   removed •  off · project$/);
  assert.equal(p.lines(108).at(-2), '1 unsaved change in project');
  await p.press('d');
  assert.match(rowOf(p.lines(108), 'Is anything'), /^▌ \[x\] Is anything of this work deployed that is not verified\?\s+project   on •      on · project$/);
  assert.ok(p.lines(108).includes('q-19d3b5f2 · project question, edited (not saved).'));
  await p.press('d', SAVE);
  assert.deepEqual(q.project.read().questions, []);
});

test('^S saves the selected tab only; the drafts of the other tabs survive it, and esc discards what is left', async () => {
  const q = mockupQuestions(); const p = pane(q);
  await p.press(DOWN, ' ', TAB, DOWN, ' ', TAB, ' ');
  assert.equal(p.lines(108).at(-2), '1 unsaved change in session, 1 in project, 1 in global');
  assert.match(p.lines(108)[0], /session\*   project\*   global\*/);
  await p.press(LEFT, SAVE);
  assert.deepEqual(q.writes, ['/work/project/.pi/cuckoo-questions.json']); assert.deepEqual(q.project.read().enabled, { 'review-loop': true, 'own-rules': true });
  assert.equal(p.lines(108).at(-2), '1 unsaved change in session, 1 in global');
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  space toggle  r inherit  a add  esc discard and close', 'nothing left to save in this tab');
  await p.press(SAVE); assert.equal(q.writes.length, 1);
  await p.press(LEFT);
  assert.match(rowOf(p.lines(108), 'Which actions'), /built-in  on •      on · session$/);
  await p.press(ESCAPE);
  assert.equal(p.closed(), true); assert.equal(q.writes.length, 1);
  assert.deepEqual(q.session().enabled, {}); assert.deepEqual(q.global.read().enabled, {});
  await p.press(' ', SAVE); assert.equal(q.writes.length, 1, 'a closed pane takes no keys');
  // A save that the store refuses keeps the draft and says so.
  const again = pane(q); await again.press(' ');
  q.manager.appendCustomEntry('cuckoo.questions', { version: 1, sessionId: q.manager.getSessionId(), questions: [{ id: 'limit', question: 'Copied in by hand?' }], enabled: {} });
  await again.press(SAVE);
  assert.match(again.lines(108).at(-2), /^Not saved: Standing question id limit is used in both the built-in questions and this session/);
  assert.match(again.lines(108)[0], /session\*/);
});

test('a is offered only while the layer has room for one more of its 32 questions; a full layer is still refused at the save', async () => {
  const q = mockupQuestions();
  const full = Array.from({ length: MAX_QUESTIONS }, (_, index) => ({ id: `q-${index}`, question: `Question ${index}?` }));
  q.global.write({ questions: full, enabled: {} });
  const p = pane(q);
  await p.press(TAB, TAB);
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  space toggle  esc close');
  p.inputs.push('One too many?'); await p.press('a');
  assert.equal(p.asked.length, 0, 'the key does nothing where its hint is not shown'); assert.doesNotMatch(p.lines(108).join('\n'), /unsaved|Draft/);
  // A staged removal makes room, a staged addition takes it again.
  await p.press(END, 'd');
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  d restore  a add  ^S save  esc discard and close');
  await p.press('a');
  assert.deepEqual(p.asked, [['input', 'global']]);
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  space toggle  e edit  d remove  ^S save  esc discard and close');
  // Removing the new row makes room; restoring a removed row is not offered a second addition beside it.
  await p.press('d');
  assert.match(p.lines(108).at(-1), /d restore  a add  \^S save/);
  await p.press('d', SAVE);
  assert.equal(q.global.read().questions.length, MAX_QUESTIONS); assert.equal(q.global.read().questions.at(-1).question, 'One too many?');
  assert.equal(p.lines(108).at(-1), '↑↓ select  tab scope  space toggle  e edit  d remove  esc close');
  // The other tabs have room of their own.
  await p.press(TAB);
  assert.match(p.lines(108).at(-1), /a add/);
  // Another session fills the layer while this pane holds an addition: the save refuses it.
  const other = mockupQuestions();
  other.global.write({ questions: full.slice(0, MAX_QUESTIONS - 1), enabled: {} });
  const late = pane(other);
  late.inputs.push('Staged while there was room?'); await late.press(TAB, TAB, 'a');
  other.global.write({ questions: full, enabled: {} });
  await late.press(SAVE);
  assert.equal(late.lines(108).at(-2), 'Not saved: At most 32 global standing questions are allowed');
  assert.equal(other.global.read().questions.at(-1).question, `Question ${MAX_QUESTIONS - 1}?`);
});

test('in an untrusted project the project tab says that project questions are ignored and offers no key that changes anything', async () => {
  const q = mockupQuestions(); q.trusted.value = false;
  const p = pane(q);
  assert.match(p.lines(108)[0], /3 asked at every checkpoint/);
  assert.doesNotMatch(p.lines(108).join('\n'), /Is anything of this work|not trusted/, 'the session tab does not show project questions and carries no standing disclaimer');
  assert.match(rowOf(p.lines(108), 'For each review'), /\[ \] .*inherit   off · default$/);
  await p.press(TAB, DOWN);
  assert.deepEqual(p.lines(108).slice(-5), [
    'Which actions that only a human can take is work waiting on (a merge, an approval, an answer, a message)?',
    'For each: who, since when, and where you asked.',
    'human-waits · built-in. Its text is fixed; it can be switched on or off in every scope.',
    'Project questions are ignored because the project is not trusted.',
    '↑↓ select  tab scope  esc close',
  ]);
  p.inputs.push('Not asked for?');
  await p.press(' ', 'r', 'a', 'e', 'd', SAVE);
  assert.equal(p.asked.length, 0); assert.deepEqual(q.writes, []); assert.doesNotMatch(p.lines(108).join('\n'), /unsaved|•/);
  await p.press(TAB, ' ');
  assert.equal(p.lines(108).at(-2), '1 unsaved change in global', 'the other tabs work as ever');
});

test('with no question at all the pane says how to get one', async () => {
  const nothing = { questions: [], enabled: {} };
  const p = pane(layeredQuestions([], nothing, nothing, nothing));
  assert.deepEqual(p.lines(108).slice(2), [
    '────────────────────────────────────────────────────────────────────────────────────────────────────────────',
    'No standing questions. a adds one to the session scope.',
    'Applies to this session only.',
    '↑↓ select  tab scope  a add  esc close',
  ]);
  assert.match(p.lines(108)[0], /0 asked at every checkpoint/);
});

// Specified Behavioral-Active / Blackbox-Group: pointer routing over the allocated layout, as the terminal delivers it.
test('a click selects a tab, toggles a row and runs a hint; a press alone does nothing', async () => {
  const q = mockupQuestions(); const p = pane(q);
  const click = (x, y) => ({ type: 'click', button: 'left', x, y, screenX: x, screenY: y, width: 108, height: 20, shift: false, alt: false, ctrl: false });
  const frame = () => renderLayoutFrame(p.panel, 108, 20, () => {}).lines.map(line => line.replace(/\x1b\[[0-9;]*m/g, '').trimEnd());
  frame(); let lines = frame();
  const row = lines.findIndex(line => line.includes('Which actions'));
  const press = p.panel.handleMouse({ ...click(10, row), type: 'press' });
  assert.equal(press.handled, true); assert.equal(press.render, false);
  assert.match(frame()[row], /\[ \] Which actions/);
  p.panel.handleMouse(click(10, row)); lines = frame();
  assert.match(lines[row], /^▌ \[x\] Which actions .*on •      on · session$/);
  const hints = lines.findIndex(line => line.includes('^S save'));
  p.panel.handleMouse(click(lines[hints].indexOf('r inherit') + 1, hints)); lines = frame();
  assert.match(lines[row], /^▌ \[ \] Which actions .*inherit   off · default$/);
  p.panel.handleMouse(click(lines[0].indexOf('global') + 1, 0)); lines = frame();
  assert.equal(lines.some(line => line.includes(SESSION_QUESTION.question)), false);
  assert.ok(lines.includes('Saved to ~/.pi/agent'));
  p.panel.handleMouse(click(10, row)); lines = frame();
  p.panel.handleMouse(click(lines[lines.findIndex(line => line.includes('^S save'))].indexOf('^S save') + 1, lines.findIndex(line => line.includes('^S save'))));
  assert.deepEqual(q.global.read().enabled, { 'human-waits': true });
  p.inputs.push('Added with the pointer?'); lines = frame();
  const last = lines.findIndex(line => line.includes('a add'));
  p.panel.handleMouse(click(lines[last].indexOf('a add') + 1, last));
  assert.equal(p.actions.length, 1); assert.equal(p.actions[0].kind, 'add');
});

// Specified Behavioral-Active / Blackbox-Group: the view's loop over Pi's custom-view boundary.
function viewFixture(q) {
  const panels = [], notices = [], dialogs = [];
  const dialog = kind => (...args) => new Promise(resolve => { dialogs.push({ kind, args, resolve }); });
  const host = {
    read: () => q.standing.read(q.ctx), newId: reserved => q.standing.newId(q.ctx, reserved),
    apply: (scope, changes) => { q.standing.apply(q.ctx, scope, changes); }, applied() {}, showPath: path => path,
    inputQuestion: dialog('input'), editQuestion: dialog('editor'),
  };
  const context = { ui: { notify: (...args) => notices.push(args), custom: factory => new Promise(resolve => {
    const entry = { open: true };
    entry.panel = factory({ requestRender() {} }, PLAIN_THEME, keys, () => { entry.open = false; resolve(); });
    panels.push(entry);
  }) } };
  const controllers = [];
  const create = () => { const controller = new QuestionsController(host); controllers.push(controller); return controller; };
  const text = () => panels.at(-1).panel.render(108).map(line => line.replace(/\x1b\[[0-9;]*m/g, '').trimEnd());
  return { context, create, panels, notices, dialogs, controllers, text };
}
const tick = () => new Promise(setImmediate);

test('the pane closes while a dialog is open and comes back with the same drafts and selection', async () => {
  const q = mockupQuestions(); const f = viewFixture(q); const view = new CuckooQuestionsView();
  const shown = view.show(f.context, f.create);
  assert.equal(f.panels.length, 1); assert.ok(f.panels[0].panel instanceof QuestionsPanel);
  f.panels[0].panel.handleInput(DOWN); f.panels[0].panel.handleInput(' '); f.panels[0].panel.handleInput('a');
  await tick();
  assert.equal(f.panels[0].open, false, 'no pane under the input'); assert.equal(f.panels.length, 1);
  assert.deepEqual(f.dialogs.map(item => item.kind), ['input']); assert.equal(f.dialogs[0].args[0], 'session'); assert.ok(f.dialogs[0].args[1] instanceof AbortSignal);
  f.dialogs[0].resolve('Asked from the pane?'); await tick();
  assert.equal(f.panels.length, 2); assert.equal(f.panels[1].open, true);
  assert.equal(f.text().at(-2), '2 unsaved changes in session');
  assert.match(rowOf(f.text(), 'Asked from the pane?'), /^▌ \[x\] Asked from the pane\?\s+session   new •     on · session$/);
  f.panels[1].panel.handleInput('e'); await tick();
  assert.deepEqual(f.dialogs[1].args, ['session', 'Asked from the pane?']);
  f.dialogs[1].resolve('Asked from the pane,\nand edited?'); await tick();
  assert.equal(f.panels.length, 3);
  assert.match(f.text().join('\n'), /Asked from the pane, and edited\?\s+session   new •/);
  f.panels[2].panel.handleInput(SAVE);
  assert.deepEqual(q.session().questions.map(item => item.question), [SESSION_QUESTION.question, 'Asked from the pane, and edited?']);
  assert.deepEqual(q.session().enabled, { 'human-waits': true });
  f.panels[2].panel.handleInput(ESCAPE); await shown;
  assert.equal(f.panels[2].open, false); assert.equal(f.controllers[0].active, false); assert.deepEqual(f.notices, []);
});

test('an answer that arrives after the pane was closed or the question removed is dropped', async () => {
  const q = mockupQuestions(); const f = viewFixture(q); const view = new CuckooQuestionsView();
  const shown = view.show(f.context, f.create);
  f.panels[0].panel.handleInput(END); f.panels[0].panel.handleInput('e'); await tick();
  view.dispose(); await shown;
  assert.equal(f.controllers[0].active, false);
  f.dialogs[0].resolve('Edited after the session went away?'); await tick();
  assert.equal(f.panels.length, 1); assert.deepEqual(q.writes, []);
  assert.deepEqual(f.controllers[0].state().scopes.map(item => item.changes), [0, 0, 0], 'nothing is staged in a controller that was disposed');
  await view.show(f.context, f.create); assert.equal(f.panels.length, 1, 'a disposed view opens nothing');
  // The editor of a question that a second pane-less change removed in the meantime.
  const g = viewFixture(q); const second = new CuckooQuestionsView();
  const open = second.show(g.context, g.create);
  g.panels[0].panel.handleInput(END); g.panels[0].panel.handleInput('e'); await tick();
  const controller = g.controllers[0];
  controller.removeSelected();
  g.dialogs[0].resolve('Edited after it was staged for removal?'); await tick();
  assert.equal(g.panels.length, 2);
  assert.match(g.text().join('\n'), /How many of the 55 merge requests are opened, approved and merged\?\s+session   removed •/);
  assert.doesNotMatch(g.text().join('\n'), /Edited after|Draft unchanged/, 'dropped without a word: there is nothing to correct');
  g.panels[1].panel.handleInput('d');
  assert.match(g.text().join('\n'), /▌ \[x\] How many of the 55 merge requests are opened, approved and merged\?\s+session   on        on · session/, 'restored as it was stored');
  assert.doesNotMatch(g.text().join('\n'), /Edited after|unsaved/);
  // Opening the open view again closes it, as the settings pane does.
  await second.show(g.context, g.create); await open;
  assert.equal(g.panels[1].open, false); assert.equal(controller.active, false);
});

test('a configuration fault is reported instead of an empty pane', async () => {
  const q = mockupQuestions(); const f = viewFixture(q);
  q.global.write({ questions: [{ id: SESSION_QUESTION.id, question: 'The same id in two layers?' }], enabled: {} });
  await new CuckooQuestionsView().show(f.context, f.create);
  assert.equal(f.panels.length, 0);
  assert.match(f.notices[0][0], /^Cuckoo standing questions: Error: Standing question id q-a02f66c1 is used in both/); assert.equal(f.notices[0][1], 'error');
});

test('the built-in catalog of the fixture is the production one', () => {
  assert.deepEqual(mockupQuestions().standing.read(mockupQuestions().ctx).builtIn, BUILT_IN_QUESTIONS);
});
