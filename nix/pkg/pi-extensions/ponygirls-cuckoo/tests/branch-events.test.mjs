import test from 'node:test';
import assert from 'node:assert/strict';
import { SessionManager } from '@earendil-works/pi-coding-agent';
import { registerCuckoo } from '../index.ts';
import { inertNetworkServices } from './fixtures/task-network.mjs';
import { counting } from './fixtures/counting-session.mjs';
import { eventBus } from './fixtures/event-bus.mjs';
import { UPDATE_TOOL, currentSet, knownIds, nextNumbers } from '../src/current.ts';
import { PREFERENCES_TYPE } from '../src/preferences.ts';
import { REPORT_TYPE, capturedCheckpoint } from '../src/report.ts';
import { INQUIRY_TYPE, STATE_TYPE } from '../src/state.ts';

const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
const assistant = text => ({ role: 'assistant', content: [{ type: 'text', text }], stopReason: 'stop', usage, api: 'openai-completions', provider: 'fixture', model: 'fixture', timestamp: 1 });
const state = { version: 1, baseline: 20000, observed: 20000, model: 'fixture:fixture:200000', pending: null, resuming: false };
const inquiry = { role: 'custom', customType: INQUIRY_TYPE, content: 'the inquiry as it was asked', display: false, details: { version: 1, requestId: 'r1', tokens: 20000 } };

/** How many preference records of another session the fixture's journal holds; each counts the reads of its session id. */
const FOREIGN_PREFERENCES = 5;

/**
 * Cuckoo, switched on, bound to a session that holds a conversation, cadence states, one closed numbered checkpoint
 * and preference records copied from another session.
 */
function fixture() {
  const manager = SessionManager.inMemory(); const { counted, counts } = counting(manager);
  const handlers = new Map(); const activeTools = new Set(); const notices = []; let preferenceReads = 0;
  const pi = { registerTool(tool) { if (tool.defaultActive !== false) activeTools.add(tool.name); }, getActiveTools: () => [...activeTools], setActiveTools(names) { activeTools.clear(); for (const name of names) activeTools.add(name); },
    sendMessage() { assert.fail('no message is expected'); }, enqueueMessage() { assert.fail('no message is expected'); }, on: (name, fn) => handlers.set(name, fn),
    registerCommand() {}, registerShortcut() {}, appendEntry: (type, data) => manager.appendCustomEntry(type, data), events: eventBus() };
  const ctx = { cwd: '/fixture', isProjectTrusted: () => false, sessionManager: counted, isIdle: () => true, mode: 'rpc', signal: undefined, model: { provider: 'fixture', id: 'fixture' },
    getContextUsage: () => ({ tokens: 20000, contextWindow: 200000, percent: 10 }), ui: { notify: (...args) => notices.push(args), setWidget() {} } };
  for (let index = 0; index < 40; index++) {
    manager.appendMessage({ role: 'user', content: `Message ${index}`, timestamp: 1 });
    manager.appendMessage(assistant(`Reply ${index}`));
    manager.appendCustomEntry(STATE_TYPE, state);
  }
  manager.appendCustomMessageEntry(inquiry.customType, inquiry.content, inquiry.display, inquiry.details);
  const report = capturedCheckpoint('r1', JSON.stringify({ objectives: [{ id: null, objective: 'Ship', progress: 'Stated', issues: [], eta: 'Unknown' }], rules: [] }), [],
    knownIds(currentSet(manager.getBranch())), nextNumbers(manager.getEntries()));
  manager.appendCustomEntry(REPORT_TYPE, { ...report, messageEntryId: 'm', content: [] });
  manager.appendCustomEntry(STATE_TYPE, state);
  for (let index = 0; index < FOREIGN_PREFERENCES; index++) {
    manager.appendCustomEntry(PREFERENCES_TYPE, { version: 1, get sessionId() { preferenceReads++; return 'another-session'; }, changes: [{ field: 'enabled', value: false }] });
  }
  registerCuckoo(pi, { path: 'memory:cuckoo', read: () => ({ enabled: true, policy: { kind: 'relative', value: 15 } }), write() { assert.fail('no preference write is expected'); } },
    { place: 'memory:questions', read: () => ({ questions: [], enabled: {} }), write() { assert.fail('no standing questions write is expected'); } }, [], inertNetworkServices());
  const emit = (name, event) => handlers.get(name)(event, ctx);
  emit('session_start', {});
  /** Every event of a turn at one leaf; returns what the boundary would append. */
  const events = () => {
    emit('before_agent_start', { messageType: 'user', systemPromptOptions: { sections: {} } });
    emit('message_start', { message: { role: 'user', content: 'go on', timestamp: 1 } });
    emit('turn_start', {});
    const context = emit('context_with_system', { messages: [inquiry] });
    assert.notEqual(context.messages[0].content, inquiry.content, 'the closed inquiry is replaced: the saved report was found');
    assert.equal(emit('tool_call', { toolName: 'bash', input: {} }), undefined);
    const message = assistant('ordinary work');
    const boundary = emit('turn_end', { type: 'turn_end', turnIndex: 0, message, messageEntryId: manager.getLeafId(), outcome: 'completed', continue: false, entries: [], toolResults: [], context: { pendingMessages: [], canContinue: false } });
    emit('agent_settled', { aborted: false });
    assert.deepEqual(notices, []);
    return boundary.entries;
  };
  const measured = (t, run) => {
    const before = { ...counts, preferenceReads }; const parse = t.mock.method(JSON, 'parse');
    const result = run();
    const decoded = parse.mock.callCount(); parse.mock.restore();
    return { result, work: { getBranch: counts.getBranch - before.getBranch, getEntries: counts.getEntries - before.getEntries, getEntry: counts.getEntry - before.getEntry, decoded, preferenceReads: preferenceReads - before.preferenceReads } };
  };
  /** A run start; returns whether it left the tool selected that Cuckoo declares only while automatic mode is on. */
  const runStart = () => { emit('before_agent_start', { messageType: 'user', systemPromptOptions: { sections: {} } }); return activeTools.has(UPDATE_TOOL); };
  return { manager, emit, events, measured, runStart };
}
const switchOff = manager => manager.appendCustomEntry(PREFERENCES_TYPE, { version: 1, sessionId: manager.getSessionId(), changes: [{ field: 'enabled', value: false }] });

// Specified Behavioral-Active / Blackbox-Group through the registered event handlers, counting the work asked of the session manager.
test('agent events at an unchanged journal walk no branch, copy no journal, decode no saved report and read no preference record after the first', t => {
  const f = fixture(); const leaf = f.manager.getLeafId();
  f.events();
  const second = f.measured(t, () => f.events());
  assert.equal(f.manager.getLeafId(), leaf, 'the events appended nothing');
  assert.deepEqual(second.result.map(entry => entry.customType), [STATE_TYPE], 'the boundary observed the cadence');
  assert.deepEqual(second.work, { getBranch: 0, getEntries: 0, getEntry: 0, decoded: 0, preferenceReads: 0 });
});

test('one appended entry costs the events that follow one step of the branch and one copy of the journal', t => {
  const f = fixture();
  f.events();
  f.manager.appendMessage(assistant('one more entry'));
  assert.deepEqual(f.measured(t, () => f.events()).work, { getBranch: 0, getEntries: 1, getEntry: 1, decoded: 0, preferenceReads: 0 });
  // What the boundary appends is one entry like any other.
  const [draft] = f.events();
  f.manager.appendCustomEntry(draft.customType, draft.data);
  assert.deepEqual(f.measured(t, () => f.events()).work, { getBranch: 0, getEntries: 1, getEntry: 1, decoded: 0, preferenceReads: 0 });
});

test('what was derived for a session is dropped when the session shuts down and when it starts', t => {
  const f = fixture(); const length = f.manager.getBranch().length;
  f.events();
  // The next read walks the branch from its leaf to its root again, once, and decodes its report again for each of the three folds that read it.
  const afterShutdown = f.measured(t, () => { f.emit('session_shutdown', {}); f.emit('tool_call', { toolName: 'bash', input: {} }); f.emit('tool_call', { toolName: 'bash', input: {} }); });
  assert.deepEqual(afterShutdown.work, { getBranch: 0, getEntries: 0, getEntry: length - 1, decoded: 3, preferenceReads: 0 });
  // The session's preferences are folded again, once: the fold reads the session id of a record twice.
  const afterStart = f.measured(t, () => { f.emit('session_start', {}); f.events(); });
  assert.deepEqual(afterStart.work, { getBranch: 0, getEntries: 1, getEntry: length - 1, decoded: 3, preferenceReads: 2 * FOREIGN_PREFERENCES });
});

// Regression: a tree navigation that fails after it moved the leaf emits no event. The leaf is then the one of the
// previous read, and the session's preferences were taken for unchanged.
test('a session preference appended before the leaf returns to where it was read, without any event, is in force at the next run start', () => {
  const f = fixture(); const leaf = f.manager.getLeafId();
  assert.equal(f.runStart(), true, 'automatic mode is on');
  switchOff(f.manager);
  f.manager.branch(leaf);
  assert.equal(f.manager.getLeafId(), leaf);
  assert.equal(f.runStart(), false, 'automatic mode is off: the preference spans branches');
  const message = assistant('ordinary work');
  assert.equal(f.emit('turn_end', { type: 'turn_end', turnIndex: 0, message, messageEntryId: leaf, outcome: 'completed', continue: false, entries: [], toolResults: [], context: { pendingMessages: [], canContinue: false } }), undefined,
    'the boundary observes nothing');
});

// Regression: the settings failed at the first read after the unreadable entry and were read as switched on from the
// second, which the same run start already makes.
test('a custom entry without a type keeps the settings unavailable at every run start while it is in the journal', () => {
  const f = fixture();
  assert.equal(f.runStart(), true, 'automatic mode is on');
  switchOff(f.manager);
  f.manager.appendCustomEntry(undefined, {});
  assert.equal(f.runStart(), false, 'the first run start');
  assert.equal(f.runStart(), false, 'a second one with nothing appended');
  f.manager.appendMessage(assistant('an ordinary entry'));
  assert.equal(f.runStart(), false, 'one after an ordinary append');
});
