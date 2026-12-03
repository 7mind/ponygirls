import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, mkdirSync, rmSync, readFileSync, writeFileSync, existsSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { CONFIG_DIR_NAME, SessionManager } from '@earendil-works/pi-coding-agent';
import { BUILT_IN_QUESTIONS, FileQuestionStore, MAX_QUESTIONS, MAX_QUESTION_CHARS, QUESTIONS_FILE, QUESTIONS_TYPE, SWITCHES_FILE, SessionQuestionStore, StandingQuestions, questionText, questionsText, resolveQuestions, validateAskedQuestions, validateLayer } from '../src/questions.ts';
import { EMPTY_RECORD, INQUIRY, inquiryText, stateOnBranch, STATE_TYPE } from '../src/state.ts';
import { REPORT_TYPE, answeredCheckpoint, capturedCheckpoint, checkpoint, checkpoints, historyText, parseAnsweredReport, parseReport, reportText } from '../src/report.ts';
import { checkpointDetail } from '../src/presentation.ts';

const theme = { fg: (_token, text) => text, bold: text => text };
const objective = { objective: 'Ship', progress: 'Testing', issues: [], eta: 'Unknown: tests pending' };
const asked = [{ id: 'q-verify', question: 'What did you verify since the last checkpoint?', scope: 'global' }, { id: 'q-risk', question: 'Which assumption is least tested?', scope: 'project' }];
const answers = [{ id: 'q-verify', answer: 'The decoder tests ran and passed.' }, { id: 'q-risk', answer: 'Unknown: no assumption was measured.' }];
const raw = JSON.stringify({ objectives: [objective], rules: [], answers });

const catalog = [{ id: 'limit', enabled: true, question: 'What limits delivery?' }, { id: 'review-loop', enabled: false, question: 'Which review pass is it?' }];
const sessionRecords = manager => ({ appendEntry: (type, data) => { manager.appendCustomEntry(type, structuredClone(data)); } });

function stores(t, trusted, builtIn) {
  const dir = mkdtempSync(join(tmpdir(), 'cuckoo-questions-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const cwd = join(dir, 'project'); mkdirSync(cwd);
  const global = new FileQuestionStore(join(dir, 'agent', QUESTIONS_FILE));
  const projectPath = join(cwd, CONFIG_DIR_NAME, QUESTIONS_FILE);
  let next = 0; const ids = ['aaaaaaaa-1', 'bbbbbbbb-2', 'cccccccc-3', 'dddddddd-4'];
  const manager = SessionManager.inMemory();
  const session = ctx => new SessionQuestionStore(sessionRecords(ctx.sessionManager), ctx.sessionManager);
  const standing = new StandingQuestions(builtIn, global, path => new FileQuestionStore(path), session, () => ids[next++ % ids.length]);
  const ctx = { cwd, isProjectTrusted: () => trusted.value, sessionManager: manager };
  return { standing, ctx, global, projectPath, manager, session };
}
const states = snapshot => snapshot.visible.map(item => `${item.id} ${item.scope} ${item.enabled ? 'on' : 'off'} ${item.origin}`);

// Specified Behavioral-Active / Effectual-GoodCommunication: the real file adapter in an owned temporary directory.
test('standing questions are durable in global and trusted-project files and asked global-first', t => {
  const f = stores(t, { value: true }, []);
  assert.deepEqual(f.standing.read(f.ctx).effective, []);
  assert.equal(existsSync(f.global.path), false, 'reading never creates a store');
  const first = f.standing.add(f.ctx, 'global', '  What did you\n verify?\t ');
  assert.deepEqual(first, { id: 'q-aaaaaaaa', question: 'What did you verify?', scope: 'global' });
  const second = f.standing.add(f.ctx, 'project', 'Which assumption is least tested?');
  assert.equal(second.scope, 'project');
  assert.deepEqual(JSON.parse(readFileSync(f.global.path, 'utf8')), { version: 1, questions: [{ id: 'q-aaaaaaaa', question: 'What did you verify?' }] });
  assert.deepEqual(JSON.parse(readFileSync(f.projectPath, 'utf8')).questions.map(item => item.id), [second.id]);
  // A second instance over the same files observes the same questions: nothing lives in process memory.
  const reopened = new StandingQuestions([], new FileQuestionStore(f.global.path), path => new FileQuestionStore(path), f.session, () => 'unused');
  assert.deepEqual(reopened.read(f.ctx).effective, [first, second]);
  assert.match(questionsText(reopened.read(f.ctx)), /^Cuckoo standing questions: 2 of 2 asked at every checkpoint\n  q-aaaaaaaa \(global, on · global\): What did you verify\?\n/);
  assert.deepEqual(f.standing.remove(f.ctx, null, second.id), second);
  assert.deepEqual(f.standing.read(f.ctx).effective, [first]);
  assert.throws(() => f.standing.remove(f.ctx, 'project', first.id), /No project standing question/);
  assert.deepEqual(f.standing.remove(f.ctx, 'global', first.id), first);
  assert.deepEqual(JSON.parse(readFileSync(f.global.path, 'utf8')), { version: 1, questions: [] });
  assert.match(questionsText(f.standing.read(f.ctx)), /No Cuckoo standing questions/);
});

test('an untrusted project store is neither read nor written, and its questions are not asked', t => {
  const trusted = { value: true }; const f = stores(t, trusted, []);
  const project = f.standing.add(f.ctx, 'project', 'Project-only question?');
  const before = readFileSync(f.projectPath, 'utf8');
  trusted.value = false;
  assert.deepEqual(f.standing.read(f.ctx).effective, []);
  assert.equal(f.standing.read(f.ctx).projectTrusted, false);
  assert.match(questionsText(f.standing.read(f.ctx)), /ignored: untrusted project/);
  assert.throws(() => f.standing.add(f.ctx, 'project', 'Another?'), /trusted project/);
  assert.throws(() => f.standing.remove(f.ctx, 'project', project.id), /trusted project/);
  assert.throws(() => f.standing.remove(f.ctx, null, project.id), /No standing question/);
  assert.throws(() => f.standing.switch(f.ctx, 'project', project.id, false), /trusted project/);
  assert.throws(() => f.standing.switch(f.ctx, 'session', project.id, false), /No standing question that the session scope can switch/);
  assert.equal(readFileSync(f.projectPath, 'utf8'), before);
});

test('question ids stay unique across stores; duplicates, limits and malformed text are rejected without partial writes', t => {
  const f = stores(t, { value: true }, []);
  const collide = new StandingQuestions([], f.global, path => new FileQuestionStore(path), f.session, () => 'aaaaaaaa');
  collide.add(f.ctx, 'global', 'First?');
  assert.throws(() => collide.add(f.ctx, 'project', 'Second?'), /unique standing question id/);
  assert.throws(() => collide.add(f.ctx, 'session', 'Second?'), /unique standing question id/);
  assert.equal(existsSync(f.projectPath), false); assert.equal(f.manager.getEntries().length, 0);
  assert.throws(() => f.standing.add(f.ctx, 'global', 'First?'), /already exists/);
  for (const invalid of ['', '   ', '\n\t', 'x'.repeat(MAX_QUESTION_CHARS + 1)]) assert.throws(() => f.standing.add(f.ctx, 'global', invalid), /standing question/);
  assert.equal(questionText('Keep\x1b[31m this\x07 \u202eplain'), 'Keep[31m this plain');
  assert.equal(questionText('x'.repeat(MAX_QUESTION_CHARS)).length, MAX_QUESTION_CHARS);
  f.global.write({ questions: Array.from({ length: MAX_QUESTIONS }, (_, index) => ({ id: `q-${index}`, question: `Question ${index}?` })), enabled: {} });
  assert.throws(() => f.standing.add(f.ctx, 'global', 'One too many?'), /At most 32 global/);
  assert.equal(f.global.read().questions.length, MAX_QUESTIONS);
  // The limit is per layer: a full global layer leaves room in the session's.
  assert.equal(f.standing.add(f.ctx, 'session', 'One more, here?').scope, 'session');
});

test('malformed question files fail visibly instead of silently asking nothing', t => {
  const f = stores(t, { value: true }, []);
  mkdirSync(join(f.global.path, '..'), { recursive: true });
  for (const content of ['not JSON', '[]', '{"version":2,"questions":[]}', '{"version":1}', '{"version":1,"questions":[{"id":"q-1"}]}',
    '{"version":1,"questions":[{"id":"bad id","question":"Q?"}]}', '{"version":1,"questions":[{"id":"q-1","question":"line\\nbreak"}]}',
    '{"version":1,"questions":[{"id":"q-1","question":"A?"},{"id":"q-1","question":"B?"}]}', '{"version":1,"questions":[],"extra":true}',
    '{"version":1,"questions":[],"enabled":{}}', '{"version":2,"questions":[],"enabled":{}}', '{"version":1,"questions":[{"id":"q-1","question":"A?","enabled":true}]}']) {
    writeFileSync(f.global.path, content);
    assert.throws(() => f.standing.read(f.ctx), error => error.message.startsWith(`Invalid Cuckoo standing questions in ${f.global.path}: `), content);
  }
  writeFileSync(f.global.path, '{"version":1,"questions":[]}');
  // The switches beside the questions file are read as strictly, and a malformed file is the same fault.
  const switches = join(f.global.path, '..', SWITCHES_FILE);
  for (const content of ['not JSON', '[]', '{}', '{"version":1}', '{"version":2,"enabled":{}}', '{"version":1,"enabled":[]}', '{"version":1,"enabled":{"q-1":"on"}}',
    '{"version":1,"enabled":{"q-1":null}}', '{"version":1,"enabled":{"bad id":true}}', '{"version":1,"enabled":{},"extra":true}', '{"version":1,"enabled":{},"questions":[]}']) {
    writeFileSync(switches, content);
    assert.throws(() => f.standing.read(f.ctx), error => error.message.startsWith(`Invalid Cuckoo standing question switches in ${switches}: `), content);
    assert.throws(() => f.standing.add(f.ctx, 'global', 'Not while the switches cannot be read?'), /Invalid Cuckoo standing question switches/, content);
  }
  assert.equal(readFileSync(f.global.path, 'utf8'), '{"version":1,"questions":[]}');
  rmSync(switches);
  assert.throws(() => f.global.write({ questions: [{ id: 'q-1', question: '' }], enabled: {} }), /standing question/);
  assert.throws(() => f.global.write({ questions: [], enabled: { 'q-1': 'yes' } }), /booleans/);
  assert.equal(existsSync(switches), false);
});

test('a file layer keeps its questions file in the format of before and its switches in a file beside it', t => {
  const f = stores(t, { value: true }, catalog);
  const switches = join(f.global.path, '..', SWITCHES_FILE);
  const questionsFile = () => JSON.parse(readFileSync(f.global.path, 'utf8'));
  const present = () => { assert.deepEqual(Object.keys(questionsFile()), ['version', 'questions']); assert.equal(questionsFile().version, 1); };
  mkdirSync(join(f.global.path, '..'), { recursive: true });
  const before = '{"version":1,"questions":[{"id":"q-old","question":"Kept from before?"}]}\n';
  writeFileSync(f.global.path, before);
  assert.deepEqual(f.global.read(), { questions: [{ id: 'q-old', question: 'Kept from before?' }], enabled: {} });
  // A switch is written beside the questions file, which is not touched: a session of the extension as it was reads it as ever.
  const untouched = statSync(f.global.path).ino;
  f.standing.switch(f.ctx, 'session', 'q-old', false);
  assert.equal(existsSync(switches), false, 'another layer\'s save writes neither file');
  f.standing.switch(f.ctx, 'global', 'review-loop', true); f.standing.switch(f.ctx, 'global', 'q-old', false);
  assert.equal(readFileSync(f.global.path, 'utf8'), before); assert.equal(statSync(f.global.path).ino, untouched);
  assert.deepEqual(JSON.parse(readFileSync(switches, 'utf8')), { version: 1, enabled: { 'review-loop': true, 'q-old': false } });
  // A second instance over the same directory reads the switches back.
  assert.deepEqual(new FileQuestionStore(f.global.path).read(), { questions: [{ id: 'q-old', question: 'Kept from before?' }], enabled: { 'review-loop': true, 'q-old': false } });
  // Every kind of save leaves the questions file with its two keys; one that changes no switch leaves the switches file alone.
  const kept = statSync(switches).ino;
  const added = f.standing.add(f.ctx, 'global', 'Added now?'); present();
  f.standing.apply(f.ctx, 'global', [{ kind: 'edit', id: added.id, question: 'Added and edited?' }]); present();
  assert.equal(statSync(switches).ino, kept);
  f.standing.apply(f.ctx, 'global', [{ kind: 'add', id: 'q-both', question: 'Added switched off?' }, { kind: 'switch', id: 'q-both', enabled: false }]); present();
  assert.deepEqual(JSON.parse(readFileSync(switches, 'utf8')).enabled, { 'review-loop': true, 'q-old': false, 'q-both': false });
  f.standing.remove(f.ctx, 'global', 'q-old'); present();
  assert.deepEqual(questionsFile().questions, [{ id: added.id, question: 'Added and edited?' }, { id: 'q-both', question: 'Added switched off?' }]);
  assert.deepEqual(JSON.parse(readFileSync(switches, 'utf8')), { version: 1, enabled: { 'review-loop': true, 'q-both': false } }, 'a removed question takes its switch with it');
  // Without a switch left there is no switches file.
  const settled = statSync(f.global.path).ino;
  f.standing.switch(f.ctx, 'global', 'review-loop', null); f.standing.switch(f.ctx, 'global', 'q-both', true);
  assert.equal(existsSync(switches), false); assert.equal(statSync(f.global.path).ino, settled); present();
  assert.deepEqual(states(f.standing.read(f.ctx)).slice(0, 2), ['limit built-in on default', 'review-loop built-in off default']);
  // The project's layer is kept the same way.
  const project = f.standing.add(f.ctx, 'project', 'Project question?'); f.standing.switch(f.ctx, 'project', 'limit', false);
  assert.deepEqual(JSON.parse(readFileSync(f.projectPath, 'utf8')), { version: 1, questions: [{ id: project.id, question: 'Project question?' }] });
  assert.deepEqual(JSON.parse(readFileSync(join(f.projectPath, '..', SWITCHES_FILE), 'utf8')), { version: 1, enabled: { limit: false } });
  assert.match(questionsText(f.standing.read(f.ctx)), new RegExp(`\nGlobal: ${f.global.path}; switches: ${switches}\nProject: ${f.projectPath}; switches: ${join(f.projectPath, '..', SWITCHES_FILE)}\nSession: the records of this session$`));
});

test('the questions that ship with Cuckoo: one switched on, three switched off, with these exact texts', () => {
  assert.deepEqual(BUILT_IN_QUESTIONS, [
    { id: 'limit', enabled: true, question: 'What one thing limits delivery now, and since when? Whose rule or which human action would lift it? If it has been the same for a working day, where did the assistant put options to the user?' },
    { id: 'human-waits', enabled: false, question: 'Which actions that only a human can take is work waiting on (a merge, an approval, an answer, a message)? For each: who, since when, and where you asked.' },
    { id: 'own-rules', enabled: false, question: 'Which of your own conventions (rules you set yourself, not the owner or the repository) costs the most time now? Would you change it, and have you told the owner?' },
    { id: 'review-loop', enabled: false, question: 'For each review in progress: which pass is it, did the last round close more blocking findings than it opened, and what ends the review?' }]);
  const manager = SessionManager.inMemory();
  const standing = new StandingQuestions(BUILT_IN_QUESTIONS, memoryStore(), () => memoryStore(), () => new SessionQuestionStore(sessionRecords(manager), manager), () => 'unused');
  assert.deepEqual(standing.read({ cwd: '/nowhere', isProjectTrusted: () => false, sessionManager: manager }).effective.map(item => item.id), ['limit']);
});

// One contract for every place a layer is kept: the two files and the session's records, each through its real adapter,
// and a store held in memory.
function memoryStore() {
  let content = { questions: [], enabled: {} };
  return { place: 'memory', read: () => content, write: value => { content = validateLayer(value); } };
}
for (const [name, open] of [
  ['a store in memory', () => memoryStore()],
  ['a file', t => { const dir = mkdtempSync(join(tmpdir(), 'cuckoo-layer-')); t.after(() => rmSync(dir, { recursive: true, force: true })); return new FileQuestionStore(join(dir, 'nested', QUESTIONS_FILE)); }],
  ['the session records', () => { const manager = SessionManager.inMemory(); return new SessionQuestionStore(sessionRecords(manager), manager); }],
]) {
  test(`${name} keeps a layer's questions and switches together, in order, and refuses a malformed layer`, t => {
    const store = open(t);
    assert.deepEqual(store.read(), { questions: [], enabled: {} });
    const layer = { questions: [{ id: 'q-2', question: 'Second defined, first asked?' }, { id: 'q-1', question: 'Then this one?' }], enabled: { 'q-1': false, limit: true, constructor: false } };
    store.write(layer);
    assert.deepEqual(store.read(), layer);
    store.write({ questions: [layer.questions[1]], enabled: {} });
    assert.deepEqual(store.read(), { questions: [layer.questions[1]], enabled: {} }, 'a save replaces the whole layer');
    for (const invalid of [{ questions: [{ id: 'q-1', question: 'two\nlines' }], enabled: {} }, { questions: [{ id: 'q-1', question: 'A?' }, { id: 'q-1', question: 'B?' }], enabled: {} },
      { questions: [], enabled: { 'q-1': 1 } }, { questions: Array.from({ length: MAX_QUESTIONS + 1 }, (_, index) => ({ id: `q-${index}`, question: `Q${index}?` })), enabled: {} }]) {
      assert.throws(() => store.write(invalid), /standing question/i);
    }
    assert.deepEqual(store.read(), { questions: [layer.questions[1]], enabled: {} }, 'a refused save changes nothing');
  });
}

test('the session layer is the latest record of this session on the current branch', () => {
  const manager = SessionManager.inMemory(); const store = new SessionQuestionStore(sessionRecords(manager), manager);
  const first = { questions: [{ id: 'q-1', question: 'Asked on both branches?' }], enabled: {} };
  store.write(first);
  const fork = manager.getLeafId();
  assert.deepEqual(manager.getBranch().at(-1).data, { version: 1, sessionId: manager.getSessionId(), ...first });
  store.write({ questions: [], enabled: { limit: false } });
  assert.deepEqual(store.read(), { questions: [], enabled: { limit: false } });
  // A branch taken before the second record still has the first.
  manager.branch(fork);
  assert.deepEqual(store.read(), first);
  // A record copied from another session does not configure this one.
  manager.appendCustomEntry(QUESTIONS_TYPE, { version: 1, sessionId: 'another-session', questions: [], enabled: { limit: false } });
  assert.deepEqual(store.read(), first);
  for (const data of [{ version: 1, questions: [], enabled: {} }, { version: 2, sessionId: manager.getSessionId(), questions: [], enabled: {} },
    { version: 1, sessionId: manager.getSessionId(), questions: [] }, { version: 1, sessionId: manager.getSessionId(), questions: [{ id: 'q-1' }], enabled: {} },
    { version: 1, sessionId: manager.getSessionId(), questions: [], enabled: {}, extra: true }]) {
    const leaf = manager.getLeafId();
    manager.appendCustomEntry(QUESTIONS_TYPE, data);
    assert.throws(() => store.read(), /session setting|standing question/i, JSON.stringify(data));
    manager.branch(leaf);
  }
  assert.deepEqual(store.read(), first);
});

// Specified Behavioral-Active / Blackbox-Group: resolution over the four layers through the real stores.
test('a question is on by the narrowest layer that says so, else by its default; the asked list keeps the layer order', t => {
  const f = stores(t, { value: true }, catalog);
  assert.deepEqual(states(f.standing.read(f.ctx)), ['limit built-in on default', 'review-loop built-in off default']);
  assert.deepEqual(f.standing.read(f.ctx).effective, [{ id: 'limit', question: 'What limits delivery?', scope: 'built-in' }]);
  const session = f.standing.add(f.ctx, 'session', 'Session question?');
  const project = f.standing.add(f.ctx, 'project', 'Project question?');
  const global = f.standing.add(f.ctx, 'global', 'Global question?');
  assert.deepEqual(f.standing.read(f.ctx).effective.map(item => item.scope), ['built-in', 'global', 'project', 'session'], 'not the order they were added in');
  assert.deepEqual(f.standing.switch(f.ctx, 'global', 'review-loop', true), { id: 'review-loop', question: 'Which review pass is it?', scope: 'built-in', enabled: true, origin: 'global' });
  f.standing.switch(f.ctx, 'project', 'review-loop', false); f.standing.switch(f.ctx, 'project', global.id, false);
  f.standing.switch(f.ctx, 'session', 'review-loop', true); f.standing.switch(f.ctx, 'session', 'limit', false);
  assert.deepEqual(states(f.standing.read(f.ctx)), ['limit built-in off session', 'review-loop built-in on session',
    `${global.id} global off project`, `${project.id} project on project`, `${session.id} session on session`]);
  assert.deepEqual(f.standing.read(f.ctx).effective.map(item => item.id), ['review-loop', project.id, session.id]);
  // What each scope sees and says without the narrower ones.
  const { builtIn, layers } = f.standing.read(f.ctx);
  assert.deepEqual(resolveQuestions(builtIn, layers, 'project').map(item => `${item.id} ${item.enabled} ${item.origin}`),
    ['limit true default', 'review-loop false project', `${global.id} false project`, `${project.id} true project`]);
  assert.deepEqual(resolveQuestions(builtIn, layers, 'global').map(item => `${item.id} ${item.enabled} ${item.origin}`),
    ['limit true default', 'review-loop true global', `${global.id} true global`]);
  // Inherit removes one layer's word; a question's own layer can switch it off and on again.
  assert.equal(f.standing.switch(f.ctx, 'session', 'review-loop', null).origin, 'project');
  assert.deepEqual(f.session(f.ctx).read().enabled, { limit: false });
  assert.deepEqual(f.standing.switch(f.ctx, 'session', session.id, false), { ...session, enabled: false, origin: 'session' });
  assert.deepEqual(f.standing.switch(f.ctx, 'session', session.id, null), { ...session, enabled: true, origin: 'session' });
  // In its own layer a question is on unless switched off there: switching it on again leaves no switch behind.
  f.standing.switch(f.ctx, 'session', session.id, false);
  assert.deepEqual(f.standing.switch(f.ctx, 'session', session.id, true), { ...session, enabled: true, origin: 'session' });
  assert.deepEqual(f.session(f.ctx).read().enabled, { limit: false });
  f.standing.switch(f.ctx, 'session', global.id, true);
  assert.deepEqual(f.session(f.ctx).read().enabled, { limit: false, [global.id]: true }, 'a narrower layer keeps its on');
  f.standing.switch(f.ctx, 'session', global.id, null);
  const text = questionsText(f.standing.read(f.ctx));
  assert.match(text, /^Cuckoo standing questions: 2 of 5 asked at every checkpoint\n  limit \(built-in, off · session\): What limits delivery\?\n  review-loop \(built-in, off · project\): /);
  assert.match(text, /\nGlobal: .*; switches: .*\nProject: .*; switches: .*\nSession: the records of this session$/);
});

test('a layer cannot switch a question that only a narrower layer defines, and nothing can remove a built-in one', t => {
  const f = stores(t, { value: true }, catalog);
  const project = f.standing.add(f.ctx, 'project', 'Project question?');
  const session = f.standing.add(f.ctx, 'session', 'Session question?');
  assert.throws(() => f.standing.switch(f.ctx, 'global', project.id, false), /No standing question that the global scope can switch/);
  assert.throws(() => f.standing.switch(f.ctx, 'project', session.id, false), /No standing question that the project scope can switch/);
  assert.throws(() => f.standing.switch(f.ctx, 'session', 'q-unknown', true), /No standing question that the session scope can switch/);
  assert.throws(() => f.standing.apply(f.ctx, 'global', [{ kind: 'switch', id: session.id, enabled: true }]), /global scope can switch/);
  assert.throws(() => f.standing.remove(f.ctx, null, 'limit'), /built in; it can be switched off, not removed/);
  assert.equal(existsSync(f.global.path), false);
  // An override written by hand into a broader layer than the question's own is not read as one.
  f.global.write({ questions: [], enabled: { [project.id]: false } });
  assert.deepEqual(states(f.standing.read(f.ctx)).slice(2), [`${project.id} project on project`, `${session.id} session on session`]);
});

test('an override whose question is gone is ignored, and dropped when its layer is next saved', t => {
  const trusted = { value: true }; const f = stores(t, trusted, catalog);
  const global = f.standing.add(f.ctx, 'global', 'Global question?');
  const project = f.standing.add(f.ctx, 'project', 'Project question?');
  f.standing.switch(f.ctx, 'session', global.id, false); f.standing.switch(f.ctx, 'session', project.id, false); f.standing.switch(f.ctx, 'global', global.id, false);
  f.standing.remove(f.ctx, 'global', global.id);
  assert.deepEqual(f.global.read(), { questions: [], enabled: {} }, 'a removed question takes its own layer\'s override with it');
  assert.deepEqual(f.session(f.ctx).read().enabled, { [global.id]: false, [project.id]: false }, 'another layer is not written');
  assert.deepEqual(states(f.standing.read(f.ctx)), ['limit built-in on default', 'review-loop built-in off default', `${project.id} project off session`]);
  f.standing.switch(f.ctx, 'session', 'limit', false);
  assert.deepEqual(f.session(f.ctx).read().enabled, { [project.id]: false, limit: false });
});

test('a session\'s switch of an untrusted project\'s question is kept and holds again when the project is trusted', t => {
  const trusted = { value: true }; const f = stores(t, trusted, catalog);
  const project = f.standing.add(f.ctx, 'project', 'Project question?');
  f.standing.switch(f.ctx, 'session', project.id, false); f.standing.switch(f.ctx, 'session', 'limit', false);
  // The question exists and cannot be read: it is not asked, and saving the session layer does not take its switch for a stale one.
  trusted.value = false;
  assert.deepEqual(states(f.standing.read(f.ctx)), ['limit built-in off session', 'review-loop built-in off default']);
  f.standing.switch(f.ctx, 'session', 'limit', null);
  f.standing.add(f.ctx, 'session', 'Added while untrusted?');
  assert.deepEqual(f.session(f.ctx).read().enabled, { [project.id]: false });
  assert.throws(() => f.standing.switch(f.ctx, 'session', project.id, true), /No standing question that the session scope can switch/, 'what cannot be read cannot be switched');
  trusted.value = true;
  assert.deepEqual(states(f.standing.read(f.ctx)).slice(2, 3), [`${project.id} project off session`]);
  assert.equal(f.standing.read(f.ctx).effective.some(item => item.id === project.id), false, 'it is still not asked');
  // With the project readable, a switch of a question that is gone is dropped at the next save, as in every layer.
  f.standing.remove(f.ctx, 'project', project.id);
  f.standing.switch(f.ctx, 'session', 'limit', false);
  assert.deepEqual(f.session(f.ctx).read().enabled, { limit: false });
});

test('one id names one question: a duplicate across layers, or an id of a built-in question, is a fault that names both places', t => {
  const f = stores(t, { value: true }, catalog);
  f.global.write({ questions: [{ id: 'q-copied', question: 'Global wording?' }], enabled: {} });
  new FileQuestionStore(f.projectPath).write({ questions: [{ id: 'q-copied', question: 'Project wording?' }], enabled: {} });
  assert.throws(() => f.standing.read(f.ctx), error => error.message === `Standing question id q-copied is used in both ${f.global.path} and ${f.projectPath}; remove it from one of them`);
  new FileQuestionStore(f.projectPath).write({ questions: [], enabled: {} });
  f.session(f.ctx).write({ questions: [{ id: 'q-copied', question: 'Session wording?' }], enabled: {} });
  assert.throws(() => f.standing.read(f.ctx), error => error.message === `Standing question id q-copied is used in both ${f.global.path} and this session; remove it from one of them`);
  f.session(f.ctx).write({ questions: [{ id: 'limit', question: 'My own limit?' }], enabled: {} });
  f.global.write({ questions: [], enabled: {} });
  assert.throws(() => f.standing.read(f.ctx), error => error.message === 'Standing question id limit is used in both the built-in questions and this session; remove it from this session');
  // The fault stops every change but the removal that corrects it.
  assert.throws(() => f.standing.switch(f.ctx, 'global', 'limit', false), /used in both/);
  assert.throws(() => new StandingQuestions([catalog[0], catalog[0]], f.global, path => new FileQuestionStore(path), f.session, () => 'unused'), /Duplicate/);
});

test('a duplicate id is repaired by removing the question from one of the two layers; nothing else is saved while it lasts', t => {
  const f = stores(t, { value: true }, catalog);
  // The usual cause: the project file is a copy of the global one, both written before the switches existed.
  const copied = '{"version":1,"questions":[{"id":"q-copied","question":"In both files?"},{"id":"q-also","question":"This one too?"}]}\n';
  mkdirSync(join(f.global.path, '..'), { recursive: true }); mkdirSync(join(f.projectPath, '..'), { recursive: true });
  writeFileSync(f.global.path, copied); writeFileSync(f.projectPath, copied);
  assert.throws(() => f.standing.read(f.ctx), /Standing question id q-copied is used in both/);
  for (const change of [() => f.standing.add(f.ctx, 'project', 'Another?'), () => f.standing.switch(f.ctx, 'session', 'limit', false),
    () => f.standing.apply(f.ctx, 'project', [{ kind: 'edit', id: 'q-copied', question: 'Reworded?' }]), () => f.standing.apply(f.ctx, 'session', [{ kind: 'switch', id: 'limit', enabled: false }])]) {
    assert.throws(change, /used in both/);
  }
  assert.equal(readFileSync(f.projectPath, 'utf8'), copied); assert.equal(f.manager.getEntries().length, 0);
  // A copied file repeats every id: each removal is saved, and the read after it names the duplicate that is left.
  assert.deepEqual(f.standing.remove(f.ctx, 'project', 'q-copied'), { id: 'q-copied', question: 'In both files?', scope: 'project' });
  assert.throws(() => f.standing.read(f.ctx), /Standing question id q-also is used in both/);
  assert.deepEqual(f.standing.remove(f.ctx, 'project', 'q-also'), { id: 'q-also', question: 'This one too?', scope: 'project' });
  assert.deepEqual(JSON.parse(readFileSync(f.projectPath, 'utf8')), { version: 1, questions: [] });
  assert.equal(readFileSync(f.global.path, 'utf8'), copied);
  assert.deepEqual(states(f.standing.read(f.ctx)).slice(2), ['q-copied global on global', 'q-also global on global']);
});

test('changes of one save are applied in order onto the layer as it is stored, in one write', t => {
  const f = stores(t, { value: true }, catalog);
  const kept = f.standing.add(f.ctx, 'project', 'Kept as it is?'); const edited = f.standing.add(f.ctx, 'project', 'Before the edit?'); const removed = f.standing.add(f.ctx, 'project', 'To be removed?');
  f.standing.switch(f.ctx, 'project', removed.id, false);
  const snapshot = f.standing.apply(f.ctx, 'project', [{ kind: 'remove', id: removed.id }, { kind: 'edit', id: edited.id, question: ' After\tthe edit? ' },
    { kind: 'add', id: 'q-new', question: 'Added and switched off?' }, { kind: 'switch', id: 'q-new', enabled: false }, { kind: 'switch', id: 'review-loop', enabled: true }]);
  const stored = { questions: [kept, { id: edited.id, question: 'After the edit?' }, { id: 'q-new', question: 'Added and switched off?' }].map(({ id, question }) => ({ id, question })), enabled: { 'q-new': false, 'review-loop': true } };
  const saved = () => ({ questions: JSON.parse(readFileSync(f.projectPath, 'utf8')).questions, enabled: JSON.parse(readFileSync(join(f.projectPath, '..', SWITCHES_FILE), 'utf8')).enabled });
  assert.deepEqual(saved(), stored);
  assert.deepEqual(snapshot.layers.project, stored);
  assert.deepEqual(snapshot.effective.map(item => item.id), ['limit', 'review-loop', kept.id, edited.id]);
  for (const changes of [[{ kind: 'edit', id: 'q-missing', question: 'Nothing to edit?' }], [{ kind: 'remove', id: 'limit' }], [{ kind: 'edit', id: kept.id, question: 'After the edit?' }],
    [{ kind: 'add', id: 'q-new', question: 'Same id?' }], [{ kind: 'add', id: 'limit', question: 'A built-in id?' }], [{ kind: 'add', id: 'q-other', question: 'Kept as it is?' }],
    [{ kind: 'switch', id: 'review-loop', enabled: false }, { kind: 'edit', id: kept.id, question: 'two\u0000' }, { kind: 'edit', id: kept.id, question: '' }]]) {
    assert.throws(() => f.standing.apply(f.ctx, 'project', changes), /standing question/i, JSON.stringify(changes));
    assert.deepEqual(saved(), stored, 'a refused save writes nothing');
  }
});

test('saved rounds keep validating: the layers of before, the two new ones, and nothing else', () => {
  const before = [{ id: 'q-verify', question: 'What did you verify?', scope: 'global' }, { id: 'q-risk', question: 'Which assumption is least tested?', scope: 'project' }];
  assert.deepEqual(validateAskedQuestions(before), before);
  const now = [{ id: 'limit', question: 'What limits delivery?', scope: 'built-in' }, ...before, { id: 'q-here', question: 'Only in this session?', scope: 'session' }];
  assert.deepEqual(validateAskedQuestions(now), now);
  assert.throws(() => validateAskedQuestions([{ id: 'q-1', question: 'Q?', scope: 'managed' }]), /scope/);
  assert.throws(() => validateAskedQuestions([{ id: 'q-1', question: 'Q?', scope: 'global', enabled: true }]), /only id, question, scope/);
  const reply = JSON.stringify({ objectives: [], rules: [], answers: now.map(item => ({ id: item.id, answer: `Answer to ${item.id}.` })) });
  const manager = SessionManager.inMemory();
  manager.appendCustomEntry(REPORT_TYPE, structuredClone(answeredCheckpoint('four-layers', reply, now)));
  manager.appendCustomEntry(STATE_TYPE, { version: 1, baseline: 20000, observed: 20000, model: 'fixture', resuming: false, pending: { requestId: 'next', resume: false, questions: now } });
  assert.deepEqual(checkpoints(manager.getBranch())[0].report.answers.map(item => item.scope), ['built-in', 'global', 'project', 'session']);
  assert.deepEqual(stateOnBranch(manager.getBranch()).pending.questions, now);
  assert.match(reportText(checkpoints(manager.getBranch()), []), /Q1\. What limits delivery\? \(built-in, limit\)\n   Answer: Answer to limit\./);
});

// Specified Behavioral-Active / Blackbox-Atomic: prompt and response contract, not live-model compliance.
test('the inquiry is unchanged without standing questions and otherwise requests exactly one answer per question', () => {
  // Length and SHA-256 of the base inquiry: a session without standing questions and without a record receives exactly
  // that request. A deliberate change of the base wording updates both values; the last one added the third person
  // (arm AF of batch 4 of scripts/cuckoo-record-pilot, adopted by its registered rule).
  assert.equal(inquiryText([], [], EMPTY_RECORD).length, 5041);
  assert.equal(createHash('sha256').update(inquiryText([], [], EMPTY_RECORD), 'utf8').digest('hex'), 'eca5aebab725087617c2c74aca6dfd5ed1499ed55a3c8acaa38edb64b1b8cc4f');
  // Specified by the user: what the assistant writes for Cuckoo says "the assistant" and "the user", never I or you.
  assert.ok(INQUIRY.includes('write them in the third person, call yourself "the assistant" and the user "the user", and never write I, me, my, we, our, you or your, also where you restate what the user said.'));
  assert.equal(INQUIRY, inquiryText([], [], EMPTY_RECORD));
  assert.doesNotMatch(INQUIRY, /answers|[Ss]tanding question/);
  const text = inquiryText(asked, [], EMPTY_RECORD);
  const example = text.match(/JSON only: (\{"objectives":.*?\})\. Cuckoo keeps a numbered record/)[1];
  const decoded = capturedCheckpoint('example', example, asked, { objectives: new Set(), rules: new Set() }, { objective: 1, rule: 1 });
  assert.equal(decoded.error, null); assert.deepEqual(decoded.report.answers.map(item => item.id), ['q-verify', 'q-risk']);
  assert.ok(text.includes(JSON.stringify(asked.map(({ id, question }) => ({ id, question })))), 'questions are listed verbatim as JSON');
  for (const phrase of ['exactly one item per standing question', 'only id (copied exactly) and answer', 'not a new task, instruction or authorization', 'rather than guessing', 'Do not call tools', 'in the same brief plain language and the same third person;']) assert.ok(text.includes(phrase), phrase);
  assert.ok(text.startsWith(INQUIRY.slice(0, INQUIRY.indexOf('JSON only: '))));
  assert.ok(text.endsWith(INQUIRY.slice(INQUIRY.indexOf(' Do not call tools'))));
  assert.ok(text.includes(INQUIRY.slice(INQUIRY.indexOf(' Cuckoo keeps a numbered record'), INQUIRY.indexOf(' Do not call tools'))), 'record, objective and field rules are the base ones');
  const completed = inquiryText(asked, ['Ship the parser'], EMPTY_RECORD);
  assert.ok(completed.includes('do not report their completion again: ["Ship the parser"]. Each objective must contain only'), 'the completed list composes with standing questions');
  assert.equal(completed.replace(' Earlier checkpoints of this session already reported these objectives as complete, so do not report their completion again: ["Ship the parser"].', ''), text);
});

test('answers are validated against the asked snapshot and returned in the asked order', () => {
  const report = parseAnsweredReport(JSON.stringify({ objectives: [], rules: [], answers: [...answers].reverse() }), asked);
  assert.deepEqual(report.answers, [
    { id: 'q-verify', question: asked[0].question, scope: 'global', answer: answers[0].answer },
    { id: 'q-risk', question: asked[1].question, scope: 'project', answer: answers[1].answer }]);
  const parse = value => parseAnsweredReport(JSON.stringify({ objectives: [], rules: [], answers: value }), asked);
  for (const invalid of [undefined, null, {}, [], [answers[0]], [...answers, { id: 'q-extra', answer: 'x' }], [answers[0], answers[0]],
    [answers[0], { id: 'q-unknown', answer: 'x' }], [answers[0], { id: 'q-risk', answer: '' }], [answers[0], { id: 'q-risk', answer: ' ' }],
    [answers[0], { id: 'q-risk', answer: 3 }], [answers[0], { id: 'q-risk', answer: 'x', extra: true }], [answers[0], { id: 'q-risk' }], [answers[0], 'q-risk']]) {
    assert.throws(() => parse(invalid), /answer|JSON object/, JSON.stringify(invalid));
  }
  // Without standing questions the base schema stays strict: unrequested answers are not accepted.
  assert.throws(() => parseReport(raw), /only objectives, rules/);
  assert.throws(() => parseAnsweredReport(raw, []), /only objectives, rules/);
  assert.throws(() => parseAnsweredReport('{"objectives":[],"rules":[]}', asked), /objectives, rules, answers/);
  assert.equal(parseAnsweredReport('{"objectives":[],"rules":[]}', []).answers, null);
});

test('a checkpoint keeps the questions it asked, so history survives later edits and removals', () => {
  const value = answeredCheckpoint('with-questions', raw, asked);
  assert.equal(value.version, 5); assert.deepEqual(value.questions, asked);
  assert.equal(answeredCheckpoint('none', '{"objectives":[],"rules":[]}', []).version, 4);
  assert.equal(checkpoint('base', '{"objectives":[],"rules":[]}').version, 4);
  const manager = SessionManager.inMemory();
  manager.appendCustomEntry(REPORT_TYPE, structuredClone(value));
  const saved = checkpoints(manager.getBranch())[0];
  assert.equal(saved.version, 5); assert.equal(saved.raw, raw);
  assert.deepEqual(saved.report.answers.map(item => [item.id, item.question, item.answer]), asked.map((item, index) => [item.id, item.question, answers[index].answer]));
  for (const text of [reportText(checkpoints(manager.getBranch()), []), historyText(manager.getEntries(), manager.getBranch()), checkpointDetail(theme, saved, 160, [])]) {
    assert.equal((text.match(/Standing questions/g) ?? []).length, 1);
    for (const item of asked) assert.ok(text.includes(item.question), item.question);
    for (const item of answers) assert.ok(text.includes(item.answer), item.answer);
    assert.ok(text.indexOf('Ship') < text.indexOf('Standing questions'), 'answers follow objectives');
  }
  assert.doesNotMatch(reportText([checkpoint('base', '{"objectives":[],"rules":[]}')], []), /Standing questions/);
});

test('an unanswered or malformed reply stays invalid with its raw text and the questions that were asked', () => {
  const missing = answeredCheckpoint('missing', '{"objectives":[],"rules":[]}', asked);
  assert.equal(missing.report, null); assert.equal(missing.version, 5); assert.match(missing.error, /answers/);
  for (const text of [reportText([missing], []), checkpointDetail(theme, missing, 120, [])]) {
    assert.match(text, /Invalid report/); assert.match(text, /Standing questions asked/);
    assert.ok(text.includes(asked[0].question)); assert.ok(text.includes('{"objectives":[],"rules":[]}'));
  }
  const entry = data => ({ type: 'custom', customType: REPORT_TYPE, id: 'e', parentId: null, timestamp: '2026-11-17T21:00:00Z', data });
  assert.throws(() => checkpoints([entry({ version: 5, requestId: 'r', raw, error: null })]), /standing questions/i);
  assert.throws(() => checkpoints([entry({ version: 5, requestId: 'r', raw, error: null, questions: [] })]), /version 5 requires standing questions/);
  assert.throws(() => checkpoints([entry({ version: 5, requestId: 'r', raw, error: null, questions: [{ id: 'q-verify', question: 'Q?' }] })]), /standing question/);
  // Version 4 records written with an empty snapshot stay readable as base reports.
  assert.equal(checkpoints([entry({ version: 4, requestId: 'r', raw: '{"objectives":[],"rules":[]}', error: null, questions: [] })])[0].report.answers, null);
  assert.throws(() => validateAskedQuestions([asked[0], asked[0]]), /Duplicate/);
});

test('a pending inquiry carries its question snapshot through persisted cadence state; older state asked none', () => {
  const manager = SessionManager.inMemory();
  const state = { version: 1, baseline: 20000, observed: 20000, model: 'fixture', resuming: false };
  manager.appendCustomEntry(STATE_TYPE, { ...state, pending: { requestId: 'legacy', resume: false } });
  assert.deepEqual(stateOnBranch(manager.getBranch()).pending.questions, []);
  manager.appendCustomEntry(STATE_TYPE, { ...state, pending: { requestId: 'current', resume: true, questions: asked } });
  assert.deepEqual(stateOnBranch(manager.getBranch()).pending.questions, asked);
  manager.appendCustomEntry(STATE_TYPE, { ...state, pending: { requestId: 'bad', resume: true, questions: [{ id: 'q-1' }] } });
  assert.throws(() => stateOnBranch(manager.getBranch()), /standing question/);
});
