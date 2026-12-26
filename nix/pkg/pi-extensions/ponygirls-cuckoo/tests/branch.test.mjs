import test from 'node:test';
import assert from 'node:assert/strict';
import { SessionManager } from '@earendil-works/pi-coding-agent';
import { journalOf } from '@ponygirls/pi-settings';
import { CuckooBranch } from '../src/branch.ts';
import { COMMENT_TYPE, COMMENTS_TYPE, commentDelivery, savedComments, undeliveredComments } from '../src/comments.ts';
import { EDIT_TYPE, currentSet, editRecord, knownIds, nextNumbers } from '../src/current.ts';
import { ENABLED_TYPE, FEATURE_TYPE_PREFIX, POLICY_TYPE, PREFERENCES_TYPE, SessionPreferenceReader, sessionPreferences } from '../src/preferences.ts';
import { QUESTIONS_TYPE, SessionQuestionStore } from '../src/questions.ts';
import { REPORT_TYPE, capturedCheckpoint, checkpoint, checkpointRequestIds, checkpoints, closedCheckpoints, lastCheckpointTime } from '../src/report.ts';
import { INQUIRY_TYPE, RESUME_TYPE, STATE_TYPE, stateOnBranch } from '../src/state.ts';
import { counting } from './fixtures/counting-session.mjs';

const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
const assistant = text => ({ role: 'assistant', content: [{ type: 'text', text }], stopReason: 'stop', usage, api: 'openai-completions', provider: 'fixture', model: 'fixture', timestamp: 1 });
const user = text => ({ role: 'user', content: text, timestamp: 1 });
const noWrites = { appendEntry() { assert.fail('a read does not write'); } };
/** What a derivation returns, or the message of what it throws. */
const outcome = derive => { try { return { value: derive() }; } catch (error) { return { thrown: String(error) }; } };

/**
 * Every value Cuckoo derives from the branch or the journal: the fold as it reads `getBranch()` or `getEntries()`,
 * and the same value from the readers that are kept between events.
 */
const DERIVED = {
  state: { fold: manager => stateOnBranch(manager.getBranch()), kept: (readers, manager) => readers.branch.stateOnBranch(manager) },
  input: {
    fold: manager => manager.getBranch().findLast(entry => entry.type === 'custom_message' ? entry.customType === INQUIRY_TYPE : entry.type === 'message' && entry.message.role !== 'system'),
    kept: (readers, manager) => readers.branch.lastInput(manager),
  },
  checkpoints: { fold: manager => checkpoints(manager.getBranch()), kept: (readers, manager) => readers.branch.checkpoints(manager) },
  // A Map compares without its order: the order of the closed checkpoints is compared as well.
  closed: { fold: manager => [...closedCheckpoints(manager.getBranch())], kept: (readers, manager) => [...readers.branch.closedCheckpoints(manager)] },
  requestIds: { fold: manager => [...checkpointRequestIds(manager.getBranch())], kept: (readers, manager) => [...readers.branch.checkpointRequestIds(manager)] },
  lastCheckpointTime: { fold: manager => lastCheckpointTime(manager.getBranch()), kept: (readers, manager) => readers.branch.lastCheckpointTime(manager) },
  currentSet: { fold: manager => currentSet(manager.getBranch()), kept: (readers, manager) => readers.branch.currentSet(manager) },
  savedComments: { fold: manager => savedComments(manager.getBranch()), kept: (readers, manager) => readers.branch.savedComments(manager) },
  undelivered: { fold: manager => undeliveredComments(manager.getBranch()), kept: (readers, manager) => readers.branch.undeliveredComments(manager) },
  questions: {
    fold: manager => new SessionQuestionStore(noWrites, manager).read(),
    kept: (readers, manager) => new SessionQuestionStore(noWrites, { getSessionId: () => manager.getSessionId(), getBranch: () => readers.branch.questionRecords(manager) }).read(),
  },
  preferences: {
    fold: manager => sessionPreferences(manager.getEntries(), manager.getSessionId()),
    kept: (readers, manager) => readers.preferences.read(journalOf(manager)),
  },
};
const newReaders = () => ({ branch: new CuckooBranch(), preferences: new SessionPreferenceReader() });
/** Compare every derived value; returns the names of the ones whose fold throws, for tests that expect a failure. */
function compare(readers, manager, step) {
  const thrown = [];
  for (const [name, { fold, kept }] of Object.entries(DERIVED)) {
    const expected = outcome(() => fold(manager));
    assert.deepEqual(outcome(() => kept(readers, manager)), expected, `${name} after ${step}`);
    if ('thrown' in expected) thrown.push(name);
  }
  return thrown;
}

const state = (pending = null) => ({ version: 1, baseline: 20000, observed: 21000, model: 'fixture:fixture:200000', pending, resuming: false });
const numbered = (manager, requestId, reply) => {
  const value = capturedCheckpoint(requestId, JSON.stringify(reply), [], knownIds(currentSet(manager.getBranch())), nextNumbers(manager.getEntries()));
  assert.equal(value.error, null, String(value.error));
  return manager.appendCustomEntry(REPORT_TYPE, { ...value, messageEntryId: 'm', content: [] });
};
const objective = (id, title, eta = 'Unknown') => ({ id, objective: title, progress: 'Stated', issues: [], eta });
const comment = (manager, commentId, requestId) => manager.appendCustomEntry(COMMENT_TYPE,
  { version: 1, commentId, requestId, target: { kind: 'objective', index: 0 }, subject: 'Objective AO1: Ship', text: `Comment ${commentId}`, createdAt: '2026-01-01T00:00:00.000Z' });
const deliver = manager => {
  const message = commentDelivery(undeliveredComments(manager.getBranch()), checkpointRequestIds(manager.getBranch()), id => id);
  return manager.appendCustomMessageEntry(message.customType, message.content, message.display, message.details);
};
const questions = (manager, sessionId, text) => manager.appendCustomEntry(QUESTIONS_TYPE, { version: 1, sessionId, questions: [{ id: 'q-one', question: text }], enabled: {} });
const preference = (manager, sessionId, changes) => manager.appendCustomEntry(PREFERENCES_TYPE, { version: 1, sessionId, changes });

// Specified Behavioral-Active / Blackbox-Group: the kept readers against the folds over a real session manager.
test('an empty journal derives what the folds derive from no entries', () => {
  const manager = SessionManager.inMemory(); const readers = newReaders();
  assert.deepEqual(compare(readers, manager, 'nothing'), []);
  assert.equal(readers.branch.stateOnBranch(manager), null);
  assert.deepEqual(readers.branch.currentSet(manager), { objectives: [], rules: [], events: 0, last: null });
  assert.equal(readers.branch.lastInput(manager), undefined);
});

test('a journal that grows entry by entry derives at every step what the folds derive from the whole branch', () => {
  const manager = SessionManager.inMemory(); const readers = newReaders(); const id = manager.getSessionId();
  const steps = [
    ['a user message', () => manager.appendMessage(user('Start'))],
    ['an assistant message', () => manager.appendMessage(assistant('Working'))],
    ['a cadence state', () => manager.appendCustomEntry(STATE_TYPE, state())],
    ['a session preference', () => preference(manager, id, [{ field: 'enabled', value: false }])],
    ['a pending inquiry', () => manager.appendCustomEntry(STATE_TYPE, state({ requestId: 'r1', resume: false, questions: [] }))],
    ['the inquiry message', () => manager.appendCustomMessageEntry(INQUIRY_TYPE, 'inquiry', false, { version: 1, requestId: 'r1', tokens: 21000 })],
    ['its reply', () => manager.appendMessage(assistant('{}'))],
    ['a numbered report', () => numbered(manager, 'r1', { objectives: [objective(null, 'Ship'), objective(null, 'Document')], rules: [{ id: null, rule: 'Ask first', source: 'user', scope: 'Here' }] })],
    ['the state after it', () => manager.appendCustomEntry(STATE_TYPE, state())],
    ['the resume message', () => manager.appendCustomMessageEntry(RESUME_TYPE, 'resume', false)],
    ['an edit', () => manager.appendCustomEntry(EDIT_TYPE, editRecord({ action: 'complete', id: 'AO2', progress: 'Written', issues: [] }))],
    ['a comment', () => comment(manager, 'c-1', 'r1')],
    ['a second comment', () => comment(manager, 'c-2', 'r-elsewhere')],
    ['a delivery', () => deliver(manager)],
    ['a comment after the delivery', () => comment(manager, 'c-3', 'r1')],
    ['standing questions of the session', () => questions(manager, id, 'What limits delivery?')],
    ['a report saved before numbering', () => manager.appendCustomEntry(REPORT_TYPE, { ...checkpoint('r0', JSON.stringify({ objectives: [{ objective: 'Old', progress: 'Done', issues: [], eta: 'Complete' }], rules: [] })), messageEntryId: 'm', content: [] })],
    ['a report that leaves an objective out', () => numbered(manager, 'r2', { objectives: [], rules: [{ id: 'AR1', rule: 'Ask first', source: 'user', scope: 'Here' }] })],
    ['a second report for the same request', () => manager.appendCustomEntry(REPORT_TYPE, { version: 6, requestId: 'r2', raw: '', report: null, error: 'Cancelled', questions: [], assigned: null })],
    ['a policy of the session', () => manager.appendCustomEntry(POLICY_TYPE, { version: 1, sessionId: id, policy: { kind: 'tokens', value: 5000 } })],
    ['a feature switch of the session', () => manager.appendCustomEntry(`${FEATURE_TYPE_PREFIX}evidence`, { version: 1, sessionId: id, enabled: true })],
    ['a compaction', () => manager.appendCompaction('Summary of the work so far', manager.getBranch()[2].id, 21000)],
    ['a label', () => manager.appendLabelChange(manager.getBranch()[0].id, 'start')],
    ['a model change', () => manager.appendModelChange('fixture', 'other')],
    ['a message after the compaction', () => manager.appendMessage(user('Continue'))],
    ['an edit after the compaction', () => manager.appendCustomEntry(EDIT_TYPE, editRecord({ action: 'reopen', id: 'AO1' }))],
  ];
  for (const [name, step] of steps) { step(); assert.deepEqual(compare(readers, manager, name), [], name); }
  assert.equal(readers.branch.checkpoints(manager).length, 4);
  assert.deepEqual(readers.branch.currentSet(manager).objectives.map(item => [item.id, item.status]), [['AO1', 'active'], ['AO2', 'complete']]);
  assert.deepEqual(readers.branch.undeliveredComments(manager).map(item => item.commentId), ['c-3']);
  assert.deepEqual(readers.preferences.read(journalOf(manager)), { enabled: false, policy: { kind: 'tokens', value: 5000 }, features: { evidence: true } });
  // Where the record's entries were created and last stated: the place on the whole branch and the count of its saved reports.
  const [rule] = readers.branch.currentSet(manager).rules;
  assert.deepEqual([rule.created.checkpoint, rule.created.position, rule.stated.checkpoint, rule.stated.position], [1, 7, 3, 17]);
  assert.deepEqual(readers.branch.currentSet(manager).last, { entryId: manager.getLeafId(), timestamp: manager.getLeafEntry().timestamp, via: 'tool', position: 25 });
  // Several entries appended between two reads continue the folds like one at a time.
  const late = newReaders();
  assert.deepEqual(compare(late, manager, 'a first read of the grown journal'), []);
  manager.appendMessage(assistant('More')); manager.appendCustomEntry(STATE_TYPE, state()); comment(manager, 'c-4', 'r2');
  assert.deepEqual(compare(late, manager, 'three entries between two reads'), []);
});

test('a branch left by navigation gives nothing to the branch navigated to, back or forward', () => {
  const manager = SessionManager.inMemory(); const readers = newReaders();
  manager.appendMessage(user('Start'));
  const root = manager.appendCustomEntry(STATE_TYPE, state());
  numbered(manager, 'r1', { objectives: [objective(null, 'First branch')], rules: [] });
  const first = comment(manager, 'c-1', 'r1');
  assert.deepEqual(compare(readers, manager, 'the first branch'), []);
  manager.branch(root);
  assert.deepEqual(compare(readers, manager, 'the switch back'), []);
  assert.deepEqual(readers.branch.checkpoints(manager), []);
  assert.equal(readers.branch.currentSet(manager).events, 0);
  manager.appendCustomEntry(STATE_TYPE, state({ requestId: 'r2', resume: true, questions: [] }));
  assert.deepEqual(compare(readers, manager, 'the first entry of a second branch'), []);
  numbered(manager, 'r2', { objectives: [objective(null, 'Second branch')], rules: [] });
  assert.deepEqual(compare(readers, manager, 'a report on the second branch'), []);
  assert.deepEqual(readers.branch.currentSet(manager).objectives.map(item => [item.id, item.objective]), [['AO2', 'Second branch']]);
  assert.deepEqual(readers.branch.savedComments(manager), []);
  // Forward again: to the leaf of the first branch, then to an entry in its middle, then to before every entry.
  manager.branch(first);
  assert.deepEqual(compare(readers, manager, 'the return to the first branch'), []);
  assert.deepEqual(readers.branch.currentSet(manager).objectives.map(item => [item.id, item.objective]), [['AO1', 'First branch']]);
  manager.branch(manager.getBranch()[2].id);
  assert.deepEqual(compare(readers, manager, 'a leaf in the middle of the first branch'), []);
  manager.branch(first);
  assert.deepEqual(compare(readers, manager, 'a descendant of the leaf read before'), []);
  manager.branchWithSummary(root, 'What the first branch did');
  assert.deepEqual(compare(readers, manager, 'a branch summary'), []);
  manager.resetLeaf();
  assert.deepEqual(compare(readers, manager, 'the leaf before every entry'), []);
  manager.appendMessage(user('A second root'));
  assert.deepEqual(compare(readers, manager, 'a second root'), []);
});

// Regression: the preferences were taken for unchanged while the leaf was the one of the previous read.
test('a session preference on a branch the leaf came back from stays in force: preferences span branches', () => {
  const manager = SessionManager.inMemory(); const readers = newReaders(); const id = manager.getSessionId();
  manager.appendMessage(user('Start'));
  const read = manager.appendCustomEntry(STATE_TYPE, state());
  assert.deepEqual(compare(readers, manager, 'the leaf that is read'), []);
  preference(manager, id, [{ field: 'enabled', value: false }]);
  manager.branch(read);
  assert.equal(manager.getLeafId(), read);
  assert.deepEqual(compare(readers, manager, 'the same leaf after a preference was appended and left behind'), []);
  assert.deepEqual(readers.preferences.read(journalOf(manager)), { enabled: false });
  manager.appendCustomEntry(`${FEATURE_TYPE_PREFIX}evidence`, { version: 1, sessionId: id, enabled: true });
  manager.resetLeaf();
  assert.deepEqual(compare(readers, manager, 'the leaf before every entry'), []);
  assert.deepEqual(readers.preferences.read(journalOf(manager)), { enabled: false, features: { evidence: true } });
});

test('records of another session in the journal configure and state nothing', () => {
  const manager = SessionManager.inMemory(); const readers = newReaders(); const id = manager.getSessionId();
  questions(manager, id, 'Asked here?');
  preference(manager, id, [{ field: 'enabled', value: false }]);
  assert.deepEqual(compare(readers, manager, 'the records of this session'), []);
  questions(manager, 'another-session', 'Asked elsewhere?');
  preference(manager, 'another-session', [{ field: 'enabled', value: true }, { field: 'showJson', value: true }]);
  manager.appendCustomEntry(ENABLED_TYPE, { version: 1, sessionId: 'another-session', enabled: true });
  assert.deepEqual(compare(readers, manager, 'records copied from another session'), []);
  assert.deepEqual(DERIVED.questions.kept(readers, manager).questions, [{ id: 'q-one', question: 'Asked here?' }]);
  assert.deepEqual(DERIVED.preferences.kept(readers, manager), { enabled: false });
});

/** A record no fold accepts, by the derived values that throw while it is on the branch. */
const MALFORMED = [
  { name: 'a cadence state', append: manager => manager.appendCustomEntry(STATE_TYPE, { version: 1 }), throws: ['state'] },
  { name: 'a report without an object', append: manager => manager.appendCustomEntry(REPORT_TYPE, null), throws: ['checkpoints', 'requestIds', 'currentSet'] },
  { name: 'a report of an unknown version', append: manager => manager.appendCustomEntry(REPORT_TYPE, { version: 9, requestId: 'r-bad', raw: '{}', error: null }), throws: ['checkpoints', 'currentSet'] },
  { name: 'a numbered report without its numbering', append: manager => manager.appendCustomEntry(REPORT_TYPE, { version: 6, requestId: 'r-bad', raw: '{"objectives":[],"rules":[]}', error: null, questions: [] }), throws: ['checkpoints', 'currentSet'] },
  { name: 'an edit of an entry the record does not hold', append: manager => manager.appendCustomEntry(EDIT_TYPE, editRecord({ action: 'retire', id: 'AO99', reason: 'Never existed' })), throws: ['currentSet'] },
  { name: 'an edit that cannot be decoded', append: manager => manager.appendCustomEntry(EDIT_TYPE, { version: 2 }), throws: ['currentSet'] },
  { name: 'a comment', append: manager => manager.appendCustomEntry(COMMENT_TYPE, { version: 1 }), throws: ['savedComments', 'undelivered'] },
  { name: 'a delivery', append: manager => manager.appendCustomMessageEntry(COMMENTS_TYPE, 'delivery', true, { version: 2 }), throws: ['undelivered'] },
  { name: 'standing questions without a session', append: manager => manager.appendCustomEntry(QUESTIONS_TYPE, { version: 1 }), throws: ['questions'] },
  { name: 'standing questions that are not questions', append: manager => manager.appendCustomEntry(QUESTIONS_TYPE, { version: 1, sessionId: manager.getSessionId(), questions: 'none', enabled: {} }), throws: ['questions'] },
  { name: 'a preference without a session', append: manager => manager.appendCustomEntry(PREFERENCES_TYPE, { version: 1 }), throws: ['preferences'] },
  { name: 'a custom entry without a type', append: manager => manager.appendCustomEntry(undefined, {}), throws: ['preferences'] },
];
for (const malformed of MALFORMED) test(`a malformed record (${malformed.name}) throws what the fold throws, for as long as it is on the branch`, () => {
  const manager = SessionManager.inMemory(); const readers = newReaders();
  manager.appendMessage(user('Start'));
  numbered(manager, 'r1', { objectives: [objective(null, 'Ship')], rules: [] });
  comment(manager, 'c-1', 'r1');
  const sound = manager.appendCustomEntry(STATE_TYPE, state());
  assert.deepEqual(compare(readers, manager, 'the sound branch'), []);
  malformed.append(manager);
  assert.deepEqual(compare(readers, manager, 'the malformed record'), malformed.throws);
  assert.deepEqual(compare(readers, manager, 'a second read with nothing appended'), malformed.throws);
  manager.appendMessage(assistant('An unrelated entry'));
  assert.deepEqual(compare(readers, manager, 'a read after an unrelated append'), malformed.throws);
  assert.deepEqual(compare(readers, manager, 'and once more'), malformed.throws);
  // Sound records of other kinds after it do not repair the branch.
  manager.appendMessage(assistant('More'));
  manager.appendCustomEntry(EDIT_TYPE, editRecord({ action: 'add_rule', id: 'AR7', rule: 'Later rule', source: 'assistant', scope: 'Here' }));
  manager.appendCustomEntry(REPORT_TYPE, { ...checkpoint('r-later', '{"objectives":[],"rules":[]}'), messageEntryId: 'm', content: [] });
  comment(manager, 'c-2', 'r1');
  manager.appendCustomEntry(`${FEATURE_TYPE_PREFIX}evidence`, { version: 1, sessionId: manager.getSessionId(), enabled: true });
  assert.deepEqual(compare(readers, manager, 'sound records after the malformed one'), malformed.throws);
  const leaf = manager.getLeafId();
  // Preferences span branches: the leaf before the record still reads it. Everything else follows the branch.
  manager.branch(sound);
  assert.deepEqual(compare(readers, manager, 'the leaf before the malformed record'), malformed.throws.filter(name => name === 'preferences'));
  manager.branch(leaf);
  assert.deepEqual(compare(readers, manager, 'the leaf after it again'), malformed.throws);
  // The cadence state and the standing questions are their newest record: a sound one after the malformed one decides again.
  manager.appendCustomEntry(STATE_TYPE, state());
  questions(manager, manager.getSessionId(), 'Asked after the malformed record?');
  assert.deepEqual(compare(readers, manager, 'a newer state and newer questions'), malformed.throws.filter(name => name !== 'state' && name !== 'questions'));
});

// Regression: the reader passed the batch that held the unreadable entry, threw once and then read the journal as if
// the batch, the valid record in it included, had never been there.
test('a session preference followed by a custom entry without a type: the preferences stay unreadable, as over the whole journal', () => {
  const manager = SessionManager.inMemory(); const readers = newReaders(); const id = manager.getSessionId();
  manager.appendMessage(user('Start'));
  assert.deepEqual(readers.preferences.read(journalOf(manager)), {});
  // Both are in one batch of new entries.
  preference(manager, id, [{ field: 'enabled', value: false }]);
  manager.appendCustomEntry(undefined, {});
  const failure = outcome(() => sessionPreferences(manager.getEntries(), id));
  assert.ok('thrown' in failure);
  for (const step of ['the first read', 'a second read with nothing appended']) assert.deepEqual(outcome(() => readers.preferences.read(journalOf(manager))), failure, step);
  manager.appendMessage(assistant('An ordinary entry'));
  assert.deepEqual(outcome(() => readers.preferences.read(journalOf(manager))), failure, 'after an ordinary append');
  assert.deepEqual(compare(readers, manager, 'after an ordinary append'), ['preferences']);
  preference(manager, id, [{ field: 'enabled', value: true }]);
  assert.deepEqual(compare(readers, manager, 'after a newer preference of the same setting'), ['preferences']);
  // A reader that first reads the journal as it stands fails the same way.
  assert.deepEqual(outcome(() => new SessionPreferenceReader().read(journalOf(manager))), failure);
});

test('another session read through the same session manager starts from nothing', () => {
  const manager = SessionManager.inMemory(); const readers = newReaders();
  manager.appendMessage(user('Start'));
  manager.appendCustomEntry(STATE_TYPE, state({ requestId: 'r1', resume: false, questions: [] }));
  numbered(manager, 'r1', { objectives: [objective(null, 'Ship')], rules: [] });
  preference(manager, manager.getSessionId(), [{ field: 'enabled', value: false }]);
  const leaf = comment(manager, 'c-1', 'r1');
  assert.deepEqual(compare(readers, manager, 'the first session'), []);
  // A fork keeps the entry ids of the path and gives the journal another session id and other entry objects.
  const before = manager.getSessionId();
  manager.createBranchedSession(leaf);
  assert.notEqual(manager.getSessionId(), before);
  assert.equal(manager.getLeafId(), leaf);
  assert.deepEqual(compare(readers, manager, 'the fork'), []);
  assert.deepEqual(DERIVED.preferences.kept(readers, manager), {}, 'the preference of the first session does not configure the fork');
  manager.appendCustomEntry(EDIT_TYPE, editRecord({ action: 'complete', id: 'AO1', progress: 'Shipped', issues: [] }));
  assert.deepEqual(compare(readers, manager, 'an edit in the fork'), []);
  manager.newSession();
  assert.deepEqual(compare(readers, manager, 'a new session'), []);
  assert.equal(readers.branch.stateOnBranch(manager), null);
  assert.deepEqual(readers.branch.checkpoints(manager), []);
  manager.appendCustomEntry(STATE_TYPE, state());
  assert.deepEqual(compare(readers, manager, 'the first entry of the new session'), []);
  // Two session managers read in turn: neither is given what was derived for the other.
  const other = SessionManager.inMemory();
  other.appendCustomEntry(STATE_TYPE, state({ requestId: 'r-other', resume: true, questions: [] }));
  assert.deepEqual(compare(readers, other, 'another session manager'), []);
  assert.deepEqual(compare(readers, manager, 'the first session manager again'), []);
});

/** A journal of plain entries, as a session manager a test can replace piece by piece. */
function journal(sessionId, entries) {
  const byId = new Map(entries.map(entry => [entry.id, entry]));
  return { sessionId, leaf: entries.at(-1), byId, branch() { const path = []; for (let entry = this.leaf; entry !== undefined; entry = entry.parentId ? byId.get(entry.parentId) : undefined) path.unshift(entry); return path; } };
}
const stateEntry = (id, parentId, requestId) => ({ type: 'custom', customType: STATE_TYPE, id, parentId, timestamp: 't', data: state({ requestId, resume: false, questions: [] }) });
const messageEntry = (id, parentId) => ({ type: 'message', id, parentId, timestamp: 't', message: user(id) });

test('a journal that does not continue the one read is folded from its root, also under the same leaf id or the same leaf entry', () => {
  let current = journal('session-one', [stateEntry('s', null, 'first'), messageEntry('x', 's')]);
  const source = { getSessionId: () => current.sessionId, getLeafEntry: () => current.leaf, getEntry: id => current.byId.get(id) };
  const branch = new CuckooBranch();
  const pending = from => branch.stateOnBranch(from).pending.requestId;
  assert.equal(pending(source), 'first');
  // The file was rewritten and read again: the same ids name other entries.
  current = journal('session-one', [stateEntry('s', null, 'rewritten'), messageEntry('x', 's')]);
  assert.equal(pending(source), 'rewritten', 'the same leaf id');
  current = journal('session-one', [stateEntry('s', null, 'rewritten again'), messageEntry('x', 's'), messageEntry('y', 'x')]);
  assert.equal(pending(source), 'rewritten again', 'the id of the leaf read before, among the ancestors of the new leaf');
  assert.deepEqual(outcome(() => branch.stateOnBranch(source)), outcome(() => stateOnBranch(current.branch())));
  // Another session whose journal shares the leaf entry.
  const shared = current.leaf;
  current = { sessionId: 'session-two', leaf: shared, byId: new Map([['x', stateEntry('x', null, 'other session')], ['y', shared]]) };
  assert.equal(pending(source), 'other session', 'another session id');
  // Another session manager of the same session id that shares the leaf entry.
  const other = { getSessionId: () => 'session-two', getLeafEntry: () => shared, getEntry: id => id === 'x' ? stateEntry('x', null, 'other manager') : undefined };
  assert.equal(pending(other), 'other manager', 'another session manager');
  assert.equal(pending(source), 'other session', 'the first one again');
});

test('a branch that starts at an entry whose parent the journal does not hold is folded from that entry', () => {
  const header = { type: 'session', version: 3, id: 'orphan-session', timestamp: 't', cwd: '/fixture' };
  const manager = SessionManager.inMemory('/fixture', undefined, [header, stateEntry('a', null, 'above'), messageEntry('b', 'a'), messageEntry('c', 'missing'), messageEntry('d', 'c')]);
  const readers = newReaders();
  manager.branch('b');
  assert.deepEqual(compare(readers, manager, 'the whole branch'), []);
  assert.equal(readers.branch.stateOnBranch(manager).pending.requestId, 'above');
  manager.branch('d');
  assert.deepEqual(manager.getBranch().map(entry => entry.id), ['c', 'd']);
  assert.deepEqual(compare(readers, manager, 'the branch below the missing parent'), []);
  assert.equal(readers.branch.stateOnBranch(manager), null);
});

const readAll = (readers, source) => { for (const { kept } of Object.values(DERIVED)) kept(readers, source); };

test('the leaf read before costs no walk and no journal copy; an appended entry is walked once', () => {
  const manager = SessionManager.inMemory(); const readers = newReaders(); const { counted, counts } = counting(manager);
  for (let index = 0; index < 50; index++) { manager.appendMessage(user(`Message ${index}`)); manager.appendCustomEntry(STATE_TYPE, state()); }
  numbered(manager, 'r1', { objectives: [objective(null, 'Ship')], rules: [] });
  const length = manager.getBranch().length;
  readAll(readers, counted);
  assert.deepEqual(counts, { getBranch: 0, getEntries: 1, getEntry: length - 1 }, 'a first read walks the branch once and copies the journal once');
  readAll(readers, counted); readAll(readers, counted);
  assert.deepEqual(counts, { getBranch: 0, getEntries: 1, getEntry: length - 1 }, 'the same leaf again');
  manager.appendMessage(assistant('One more'));
  readAll(readers, counted); readAll(readers, counted);
  assert.deepEqual(counts, { getBranch: 0, getEntries: 2, getEntry: length }, 'one appended entry: one step of the walk, one copy for the records that span branches');
  manager.appendCustomEntry(STATE_TYPE, state()); manager.appendMessage(user('Next')); manager.appendMessage(assistant('Done'));
  readAll(readers, counted);
  assert.deepEqual(counts, { getBranch: 0, getEntries: 3, getEntry: length + 3 }, 'three appended entries between two reads');
  // What was derived is dropped on request: the next read walks the branch from its leaf to its root again.
  readers.branch.forget(); readers.preferences.forget();
  readAll(readers, counted);
  assert.deepEqual(counts, { getBranch: 0, getEntries: 4, getEntry: length + 3 + length + 3 }, 'after forgetting');
  assert.deepEqual(compare(readers, manager, 'forgetting'), []);
});

/** A deterministic sequence of pseudo-random numbers in [0, 1). */
function sequence(seed) {
  let value = seed >>> 0;
  return () => { value = (Math.imul(value, 1664525) + 1013904223) >>> 0; return value / 2 ** 32; };
}

// Specified Behavioral-Active / Blackbox-Group, generated: journals built by a seeded walk over appends of every
// record kind, sound and malformed, navigation to any entry, forks and new sessions, read at irregular steps.
for (const seed of [1, 2, 3, 4, 5, 6]) test(`a generated journal (seed ${seed}) derives at every read what the folds derive`, () => {
  const random = sequence(seed); const pick = items => items[Math.floor(random() * items.length)];
  const manager = SessionManager.inMemory(); const readers = newReaders();
  let serial = 0; let compared = 0; const seenThrown = new Set(); let navigations = 0; let preferencesRead = 0;
  /** An append the folds over the branch as it stands may refuse to prepare: then the journal gets a plain message instead. */
  const prepared = append => { try { append(); } catch { manager.appendMessage(assistant('Could not be prepared')); } };
  const sound = [
    () => manager.appendMessage(user(`Message ${++serial}`)),
    () => manager.appendMessage(assistant(`Reply ${++serial}`)),
    () => manager.appendCustomEntry(STATE_TYPE, state()),
    () => manager.appendCustomEntry(STATE_TYPE, state({ requestId: `r${++serial}`, resume: random() < 0.5, questions: [] })),
    () => manager.appendCustomMessageEntry(INQUIRY_TYPE, 'inquiry', false, { version: 1, requestId: `r${serial}`, tokens: 1 }),
    () => manager.appendCustomMessageEntry(RESUME_TYPE, 'resume', false),
    () => prepared(() => {
      const set = currentSet(manager.getBranch());
      const kept = set.objectives.filter(item => item.status !== 'retired' && random() < 0.7).map(item => objective(item.id, item.objective, random() < 0.3 ? 'Complete' : 'Unknown'));
      numbered(manager, `r${++serial}`, { objectives: [...kept, ...(random() < 0.6 ? [objective(null, `Objective ${serial}`)] : [])],
        rules: [...set.rules.filter(item => item.status === 'active' && random() < 0.7).map(item => ({ id: item.id, rule: item.rule, source: item.source, scope: item.scope })),
          ...(random() < 0.4 ? [{ id: null, rule: `Rule ${serial}`, source: 'user', scope: 'Here' }] : [])] });
    }),
    () => manager.appendCustomEntry(REPORT_TYPE, { ...checkpoint(`r${++serial}`, random() < 0.5 ? 'not JSON' : JSON.stringify({ objectives: [{ objective: `Old ${serial}`, progress: 'Done', issues: [], eta: 'Complete' }], rules: [] })), messageEntryId: 'm', content: [] }),
    () => prepared(() => manager.appendCustomEntry(EDIT_TYPE, editRecord({ action: 'add_objective', id: `AO${nextNumbers(manager.getEntries()).objective}`, objective: `Added ${++serial}`, progress: null, issues: null, eta: null }))),
    () => prepared(() => {
      const active = currentSet(manager.getBranch()).objectives.filter(item => item.status === 'active');
      if (active.length === 0) throw new Error('nothing to complete');
      manager.appendCustomEntry(EDIT_TYPE, editRecord({ action: 'complete', id: pick(active).id, progress: 'Done', issues: [] }));
    }),
    () => comment(manager, `c-${++serial}`, `r${serial}`),
    () => prepared(() => deliver(manager)),
    () => questions(manager, random() < 0.7 ? manager.getSessionId() : 'another-session', `Question ${++serial}?`),
    () => preference(manager, random() < 0.7 ? manager.getSessionId() : 'another-session', [{ field: pick(['enabled', 'showJson']), value: pick([true, false, null]) }]),
    () => manager.appendCustomEntry(ENABLED_TYPE, { version: 1, sessionId: manager.getSessionId(), enabled: random() < 0.5 }),
    () => manager.appendCustomEntry(`${FEATURE_TYPE_PREFIX}${pick(['evidence', 'reader', 'critic'])}`, { version: 1, sessionId: manager.getSessionId(), enabled: random() < 0.5 }),
    () => { const branch = manager.getBranch(); if (branch.length > 0) manager.appendCompaction(`Summary ${++serial}`, pick(branch).id, 1000); },
    () => { const branch = manager.getBranch(); if (branch.length > 0) manager.appendLabelChange(pick(branch).id, `label ${++serial}`); },
  ];
  /** The readers are told nothing of a navigation. */
  const navigated = move => { move(); navigations++; };
  const navigation = [
    () => { const entries = manager.getEntries(); if (entries.length > 0) navigated(() => manager.branch(pick(entries).id)); },
    () => { const branch = manager.getBranch(); if (branch.length > 0) navigated(() => manager.branch(pick(branch).id)); },
    () => { const entries = manager.getEntries(); if (entries.length > 0) navigated(() => manager.branchWithSummary(pick(entries).id, `Summary ${++serial}`)); },
    () => navigated(() => manager.resetLeaf()),
  ];
  const replacement = [
    () => { const leaf = manager.getLeafId(); if (leaf !== null) manager.createBranchedSession(leaf); },
    () => manager.newSession(),
  ];
  for (let step = 0; step < 700; step++) {
    const kind = random();
    if (kind < 0.80) pick(sound)();
    // A record that fails the preferences fails them on every branch until the session is replaced: it is appended rarely, so that most reads compare values.
    else if (kind < 0.855) pick(MALFORMED.filter(item => !item.throws.includes('preferences'))).append(manager);
    else if (kind < 0.86) pick(MALFORMED.filter(item => item.throws.includes('preferences'))).append(manager);
    else if (kind < 0.985) pick(navigation)();
    else pick(replacement)();
    if (random() < 0.6) {
      const thrown = compare(readers, manager, `step ${step}`);
      for (const name of thrown) seenThrown.add(name);
      compared++;
      if (!thrown.includes('preferences') && Object.keys(DERIVED.preferences.fold(manager)).length > 0) preferencesRead++;
    }
  }
  // The walk reached what it is meant to cover: many reads, navigation, failures of the folds, and preferences that hold values.
  assert.ok(compared > 300 && navigations > 40 && seenThrown.size >= 4 && preferencesRead > 50, `reads ${compared}, navigations ${navigations}, failing folds ${[...seenThrown].join(' ')}, reads of preferences with values ${preferencesRead}`);
});
