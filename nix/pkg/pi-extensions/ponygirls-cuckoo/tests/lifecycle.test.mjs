import test from 'node:test';
import assert from 'node:assert/strict';
import { SessionManager } from '@earendil-works/pi-coding-agent';
import { PONY_ENTER, PONY_ORDER, collectPonyEntries } from '@ponygirls/pi-ui';
import { registerCuckoo } from '../index.ts';
import { inertNetworkServices } from './fixtures/task-network.mjs';
import { eventBus } from './fixtures/event-bus.mjs';
import { REPORT_TYPE, checkpoint, checkpoints } from '../src/report.ts';
import { currentSet } from '../src/current.ts';
import { STATE_TYPE, INQUIRY_TYPE, RESUME_TYPE, stateOnBranch } from '../src/state.ts';

const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
const assistant = (text, stopReason = 'stop') => ({ role: 'assistant', content: [{ type: 'text', text }], stopReason, usage, api: 'openai-completions', provider: 'fixture', model: 'fixture', timestamp: 1 });
function fixture() {
  const manager = SessionManager.inMemory(); const handlers = new Map(); const commands = new Map(); const shortcuts = new Map(); const notifications = []; const widgets = [];
  let defaults = { enabled: false, policy: { kind: 'relative', value: 15 } }; let tokens = 20000;
  const preferences = { path: 'memory:cuckoo', read: () => ({ ...defaults }), update(merge) { defaults = merge(this.read()); } };
  const sent = []; const activeTools = new Set();
  const pi = { registerTool(tool) { if (tool.defaultActive !== false) activeTools.add(tool.name); }, getActiveTools: () => [...activeTools], setActiveTools(names) { activeTools.clear(); for (const name of names) activeTools.add(name); }, sendMessage: (...args) => sent.push(args), on: (name, fn) => handlers.set(name, fn), registerCommand: (name, command) => commands.set(name, command), registerShortcut: (key, value) => shortcuts.set(key, value), appendEntry: (type, data) => manager.appendCustomEntry(type, data), events: eventBus() };
  const ctx = { cwd: '/fixture', isProjectTrusted: () => false, sessionManager: manager, isIdle: () => true, mode: 'rpc', model: { provider: 'fixture', id: 'fixture' }, getContextUsage: () => tokens === null ? { tokens: null, contextWindow: 200000, percent: null } : { tokens, contextWindow: 200000, percent: tokens / 2000 }, ui: { notify: (...args) => notifications.push(args), setWidget: (...args) => widgets.push(args) } };
  registerCuckoo(pi, preferences, { place: 'memory:questions', read: () => ({ questions: [], enabled: {} }), write() { assert.fail('standing questions write not expected'); } }, [], inertNetworkServices()); handlers.get('session_start')({}, ctx);
  function boundary(message = assistant('ordinary work'), overrides = {}) {
    const messageEntryId = manager.appendMessage(message);
    const event = { message, messageEntryId, outcome: 'completed', entries: [], continue: false, context: { pendingMessages: [] }, ...overrides };
    const result = handlers.get('turn_end')(event, ctx);
    if (result?.entries) for (const entry of result.entries) {
      if (entry.type === 'custom') manager.appendCustomEntry(entry.customType, entry.data);
      else if (entry.type === 'custom_message') manager.appendCustomMessageEntry(entry.customType, entry.content, entry.display, entry.details);
    }
    return result;
  }
  return { manager, ctx, handlers, commands, events: pi.events, sent, shortcuts, notifications, widgets, preferences, boundary, completions: prefix => commands.get('cuckoo').getArgumentCompletions(prefix), tokens: value => { tokens = value; }, command: value => commands.get('cuckoo').handler(value, ctx) };
}

// Specified Behavioral-Active / Blackbox-Group through public extension events and real session projection.
test('explicit off is inert; 20k to exactly 23k triggers JSON checkpoint at 15% and no extra inquiry', async () => {
  const f = fixture(); assert.equal(f.boundary(), undefined);
  await f.command('on'); f.boundary();
  f.tokens(22999); assert.equal(f.boundary().continue, undefined);
  f.tokens(23000); const issue = f.boundary();
  assert.equal(issue.continue, true); assert.equal(issue.entries.at(-1).customType, INQUIRY_TYPE);
  assert.equal(stateOnBranch(f.manager.getBranch()).baseline, 23000);
  const reply = f.boundary(assistant('{"objectives":[{"id":null,"objective":"Ship Cuckoo","progress":"Testing","issues":["Serial validation"],"eta":"Unknown: tests pending"}],"rules":[]}'));
  assert.equal(reply.continue, undefined); assert.equal(checkpoints(f.manager.getBranch())[0].report.objectives.length, 1);
  assert.equal(checkpoints(f.manager.getBranch())[0].version, 6); assert.equal(checkpoints(f.manager.getBranch())[0].report.objectives[0].id, 'AO1');
  assert.equal(stateOnBranch(f.manager.getBranch()).pending, null);
  assert.ok(!reply.entries.some(entry => entry.customType === INQUIRY_TYPE));
});

/** The record an inquiry closes with. */
const recordOf = content => JSON.parse(content.slice(content.indexOf(' The record now, as JSON: ', content.indexOf(' This request grants no new authority.')) + ' The record now, as JSON: '.length));

test('an inquiry states the record: what a reply numbered, completed and reopened is what the next one is asked to restate', async () => {
  const f = fixture(); await f.command('on'); f.boundary();
  const report = (id, objective, eta, rules = []) => assistant(JSON.stringify({ objectives: [{ id, objective, progress: 'Stated', issues: ['One caveat'], eta }], rules }));
  f.tokens(23000); const first = f.boundary();
  assert.deepEqual(recordOf(first.entries.at(-1).content), { objectives: [], completed: [], rules: [] }, 'nothing was recorded yet');
  f.boundary(report(null, 'Ship the parser', 'Complete', [{ id: null, rule: 'Ask before pushing', source: 'user', scope: 'This repository' }]));
  f.tokens(26450); const second = f.boundary();
  assert.equal(second.entries.at(-1).customType, INQUIRY_TYPE);
  assert.deepEqual(recordOf(second.entries.at(-1).content), { objectives: [], completed: [{ id: 'AO1', objective: 'Ship the parser' }], rules: [{ id: 'AR1', rule: 'Ask before pushing', source: 'user', scope: 'This repository' }] });
  assert.doesNotMatch(second.entries.at(-1).content, /already reported these objectives/, 'titles are named separately only for reports saved before numbering');
  // The reply reopens the completed objective by its id and leaves the rule out.
  f.boundary(report('AO1', 'Ship the parser', 'About an hour: the user asked for a change'));
  await f.command('inquire now');
  assert.equal(f.sent.at(-1)[0].customType, INQUIRY_TYPE);
  assert.deepEqual(recordOf(f.sent.at(-1)[0].content), { objectives: [{ id: 'AO1', objective: 'Ship the parser' }], completed: [], rules: [] }, 'a reopened objective is active again; a rule the reply left out is closed');
  assert.deepEqual(currentSet(f.manager.getBranch()).rules.map(item => [item.id, item.status]), [['AR1', 'retired']]);
});

test('a reply that names an entry the record never held is invalid, and the record keeps its state', async () => {
  const f = fixture(); await f.command('on'); f.boundary();
  const reply = objectives => assistant(JSON.stringify({ objectives, rules: [] }));
  const item = (id, objective) => ({ id, objective, progress: 'Stated', issues: [], eta: 'Unknown' });
  f.tokens(23000); f.boundary(); f.boundary(reply([item(null, 'Ship the parser')]));
  f.tokens(26450); f.boundary(); f.boundary(reply([item('AO1', 'Ship the parser'), item('AO2', 'Invented id')]));
  const [, invalid] = checkpoints(f.manager.getBranch());
  assert.equal(invalid.report, null); assert.match(invalid.error, /Unknown objective id AO2/); assert.equal(invalid.assigned, null);
  assert.deepEqual(currentSet(f.manager.getBranch()).objectives.map(entry => [entry.id, entry.status]), [['AO1', 'active']]);
  assert.ok(f.notifications.some(args => /Unknown objective id AO2/.test(String(args[0]))), 'the fault is shown');
  await f.command('inquire now');
  assert.deepEqual(recordOf(f.sent.at(-1)[0].content).objectives, [{ id: 'AO1', objective: 'Ship the parser' }], 'the next inquiry still states the record as it was');
});

test('titles completed in reports saved before numbering are named until an entry of the record carries them', async () => {
  const f = fixture(); await f.command('on');
  f.manager.appendCustomEntry(REPORT_TYPE, checkpoint('legacy', JSON.stringify({ objectives: [{ objective: 'Ship the parser', progress: 'Shipped', issues: [], eta: 'Complete' }, { objective: 'Write the docs', progress: 'Written', issues: [], eta: 'Complete' }], rules: [] })));
  f.boundary(); f.tokens(23000); const first = f.boundary();
  assert.ok(first.entries.at(-1).content.includes('already reported these objectives as complete, so do not report their completion again: ["Ship the parser","Write the docs"].'));
  assert.deepEqual(recordOf(first.entries.at(-1).content), { objectives: [], completed: [], rules: [] }, 'reports without ids do not enter the record');
  // The docs are taken up again under an id: from then on the record says whether they are complete.
  f.boundary(assistant(JSON.stringify({ objectives: [{ id: null, objective: 'Write the docs', progress: 'Reopened', issues: [], eta: 'Unknown' }], rules: [] })));
  await f.command('inquire now');
  const content = f.sent.at(-1)[0].content;
  assert.ok(content.includes('do not report their completion again: ["Ship the parser"].'), 'only the title without an entry is still named');
  assert.deepEqual(recordOf(content).objectives, [{ id: 'AO1', objective: 'Write the docs' }]);
});

test('unfinished tool turn resumes once; checkpoint tools blocked and malformed response preserved without retries', async () => {
  const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000); f.boundary(assistant('tool completed', 'toolUse'));
  assert.equal(f.handlers.get('tool_call')({}, f.ctx).block, true);
  const reply = f.boundary(assistant('not JSON'));
  assert.equal(reply.continue, true); assert.equal(reply.entries.at(-1).customType, RESUME_TYPE);
  const saved = checkpoints(f.manager.getBranch())[0]; assert.equal(saved.raw, 'not JSON'); assert.equal(saved.report, null);
  assert.equal(f.handlers.get('tool_call')({}, f.ctx), undefined);
  f.tokens(90000); const resume = f.boundary();
  assert.equal(resume.continue, undefined); assert.ok(!resume.entries.some(entry => entry.customType === INQUIRY_TYPE));
});

test('JSON accompanying tool calls is invalid and retains original response identity/content', async () => {
  const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000); f.boundary();
  const message = assistant('{"objectives":[],"rules":[]}', 'toolUse'); message.content.push({ type: 'toolCall', id: 'forbidden', name: 'bash', arguments: { command: 'exit 0' } });
  f.boundary(message);
  const saved = f.manager.getBranch().findLast(entry => entry.type === 'custom' && entry.customType === 'cuckoo.report');
  assert.ok(saved.data.messageEntryId); assert.equal(saved.data.content.length, 2);
  assert.equal(checkpoints(f.manager.getBranch())[0].report, null);
  // Nothing of the rejected reply is saved as valid: no report, and no numbers that a later reader could take as given.
  assert.equal(saved.data.report, null); assert.equal(saved.data.assigned, null); assert.equal(saved.data.raw, '{"objectives":[],"rules":[]}');
  assert.match(saved.data.error, /interrupted, failed, or attempted tool use/);
});

test('length-truncated source tool turn resumes, and forbidden checkpoint tool turns get a bounded normal-task follow-up', async () => {
  const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000);
  const source = assistant('truncated', 'length'); source.content.push({ type: 'toolCall', id: 'source', name: 'bash', arguments: {} });
  f.boundary(source);
  assert.equal(stateOnBranch(f.manager.getBranch()).pending.resume, true);
  const valid = f.boundary(assistant('{"objectives":[],"rules":[]}')); assert.equal(valid.continue, true);
  f.boundary(); f.tokens(30000); f.boundary();
  const invalid = assistant('{"objectives":[],"rules":[]}', 'toolUse'); invalid.content.push({ type: 'toolCall', id: 'blocked', name: 'bash', arguments: {} });
  const captured = f.boundary(invalid);
  assert.equal(captured.entries.at(-1).customType, RESUME_TYPE);
  assert.equal(captured.continue, true);
});

test('unknown usage and foreign context edits defer; decreases and model changes rebaseline', async () => {
  const f = fixture(); await f.command('on'); f.boundary();
  f.tokens(null); assert.equal(f.boundary(), undefined);
  f.tokens(25000); assert.equal(f.boundary(undefined, { entries: [{ type: 'compaction' }] }), undefined);
  f.tokens(21000); f.boundary(); f.tokens(20500); f.boundary();
  assert.equal(stateOnBranch(f.manager.getBranch()).baseline, 20500);
  f.ctx.model.id = 'new-model'; f.tokens(50000); f.boundary();
  assert.equal(stateOnBranch(f.manager.getBranch()).baseline, 50000);
  assert.equal(f.manager.getBranch().filter(entry => entry.type === 'custom_message' && entry.customType === INQUIRY_TYPE).length, 0);
});

test('abort and reload cancel pending inquiry, never capture the next user answer', async () => {
  for (const action of ['abort', 'reload', 'user', 'tree']) {
    const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000); f.boundary();
    if (action === 'abort') f.handlers.get('agent_settled')({ aborted: true }, f.ctx);
    if (action === 'reload') f.handlers.get('session_start')({}, f.ctx);
    if (action === 'user') f.handlers.get('before_agent_start')({ messageType: 'user', systemPromptOptions: { sections: {} } }, f.ctx);
    if (action === 'tree') f.handlers.get('session_tree')({}, f.ctx);
    assert.equal(stateOnBranch(f.manager.getBranch()).pending, null, action);
    f.tokens(23000); f.boundary(assistant('ordinary answer'));
    assert.equal(checkpoints(f.manager.getBranch()).length, 1, action);
    assert.notEqual(checkpoints(f.manager.getBranch())[0].raw, 'ordinary answer', action);
  }
});

test('aborted report retains partial output without continuation; aborted normal turn never issues', async () => {
  const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000);
  assert.equal(f.boundary(undefined, { outcome: 'aborted' }), undefined);
  f.boundary(assistant('unfinished', 'toolUse'));
  const result = f.boundary(assistant('{"objectives":['), { outcome: 'aborted' });
  assert.equal(result.continue, undefined); assert.equal(checkpoints(f.manager.getBranch())[0].raw, '{"objectives":[');
});

test('prior drafts/continuation survive and queued user messages defer inquiries', async () => {
  const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000);
  assert.equal(f.boundary(undefined, { context: { pendingMessages: [{}] } }), undefined);
  const prior = { type: 'custom', customType: 'foreign', data: { preserved: true } };
  const result = f.boundary(undefined, { entries: [prior], continue: true });
  assert.deepEqual(result.entries[0], prior); assert.equal(result.continue, true);
  const capture = f.boundary(assistant('{"objectives":[],"rules":[]}'));
  assert.equal(capture.continue, true, 'earlier continuation intent is resumed after checkpoint');
});

test('delivered steering cancels checkpoint before tools and neutralizes the stale inquiry in provider context', async () => {
  const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000); f.boundary();
  const inquiry = f.manager.buildSessionProjection().messages.findLast(message => message.role === 'custom' && message.customType === INQUIRY_TYPE);
  f.handlers.get('message_start')?.({ message: { role: 'user', content: 'New instruction', timestamp: 2 } }, f.ctx);
  assert.equal(f.handlers.get('tool_call')({}, f.ctx), undefined, 'new user turn must not be tool-blocked as a checkpoint');
  const context = f.handlers.get('context_with_system')?.({ messages: [inquiry] }, f.ctx);
  assert.ok(context, 'cancelled inquiry must be neutralized before provider dispatch');
  assert.doesNotMatch(context.messages[0].content, /JSON only/);
  assert.match(context.messages[0].content, /cancelled/i);
});

test('configuration notifications do not render model-supplied terminal control bytes', async () => {
  const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000); f.boundary();
  f.boundary(assistant('\x1b]52;c;p\x07'));
  await f.command('off');
  for (const [message] of f.notifications) assert.doesNotMatch(message, /[\x1b\x07]/);
});

test('history shows persisted session answers across branches without changing active state or requesting inference', async () => {
  const f = fixture();
  await f.command('history');
  assert.match(f.notifications.at(-1)[0], /No Cuckoo answers in this session yet/);
  const root = f.manager.appendMessage(assistant('Work before branching'));
  f.manager.appendCustomEntry('cuckoo.report', { version: 1, requestId: 'old-branch', raw: '{"objectives":[{"objective":"Earlier objective","progress":"Earlier answer"}]}', error: null });
  f.manager.branch(root);
  f.manager.appendCustomEntry('cuckoo.report', { version: 1, requestId: 'active-branch', raw: 'partial answer', error: 'Interrupted' });
  const before = f.manager.getEntries();
  await f.command('history');
  const text = f.notifications.at(-1)[0];
  assert.match(text, /Earlier answer/); assert.match(text, /partial answer/); assert.match(text, /Interrupted/);
  assert.match(text, /other branch/); assert.match(text, /current branch/);
  assert.ok(text.indexOf('active-branch') < text.indexOf('old-branch'), 'newest answer first');
  assert.deepEqual(f.manager.getEntries(), before);
  assert.ok(f.completions('hist').some(value => value.value === 'history'));
  await f.command('reports'); assert.doesNotMatch(f.notifications.at(-1)[0], /Earlier answer/);
});

test('commands independently layer thresholds and enablement, reject invalid syntax, and shortcut views reports', async () => {
  const f = fixture(); await f.command('default on'); await f.command('off'); await f.command('threshold 5');
  assert.deepEqual(f.preferences.read(), { enabled: true, policy: { kind: 'relative', value: 15 } });
  await f.command('default threshold 20'); await f.command('threshold inherit');
  await f.command('status'); assert.match(f.notifications.at(-1)[0], /OFF \(session\).*\nGrowth policy: 20% relative token growth \(global\)/);
  for (const command of ['on extra', 'threshold 0', 'threshold NaN', 'default threshold inherit']) { await f.command(command); assert.equal(f.notifications.at(-1)[1], 'error'); }
  await f.shortcuts.get('ctrl+alt+c').handler(f.ctx); assert.match(f.notifications.at(-1)[0], /No Cuckoo reports/);
});

test('policy commands configure units atomically, inherit independently, expose completions and show exact next token threshold', async () => {
  const f = fixture(); await f.command('on'); f.boundary();
  for (const [command, threshold, description] of [['policy relative 15', 23000, /15% relative token growth/], ['policy window 15', 50000, /15% of context-window capacity/], ['policy tokens 10000', 30000, /10000 additional tokens/]]) {
    await f.command(command); await f.command('status');
    const status = f.notifications.at(-1)[0]; assert.match(status, description); assert.match(status, new RegExp(`next inquiry: ${threshold} tokens`));
    assert.deepEqual(f.preferences.read(), { enabled: false, policy: { kind: 'relative', value: 15 } }, 'session policy does not write global defaults');
  }
  await f.command('default policy window 20'); await f.command('status');
  assert.match(f.notifications.at(-1)[0], /10000 additional tokens \(session\)/);
  await f.command('policy inherit'); await f.command('status');
  assert.match(f.notifications.at(-1)[0], /20% of context-window capacity.*\(global\).*next inquiry: 60000 tokens/);
  assert.match(f.notifications.at(-1)[0], /ON \(session\)/);
  assert.ok(f.completions('policy ').some(value => value.value === 'policy tokens '));
  assert.ok(f.completions('default policy w').some(value => value.value === 'default policy window '));
  const entries = f.manager.getEntries().length; const defaults = structuredClone(f.preferences.read());
  for (const command of ['policy', 'policy unknown 15', 'policy tokens 0', 'policy tokens 1.5', 'policy window 101', 'policy relative NaN', 'default policy inherit', 'policy tokens 10 extra', 'policy window 0x10', 'policy window -1']) {
    await f.command(command); assert.equal(f.notifications.at(-1)[1], 'error', command);
    assert.equal(f.manager.getEntries().length, entries, command); assert.deepEqual(f.preferences.read(), defaults, command);
  }
});

for (const [kind, value, threshold] of [['window', 15, 50000], ['tokens', 10000, 30000]]) {
  test(`${kind} command drives actual scheduling rather than just status text`, async () => {
    const f = fixture(); await f.command('on'); await f.command(`policy ${kind} ${value}`); f.boundary();
    f.tokens(threshold - 1); assert.equal(f.boundary().continue, undefined);
    f.tokens(threshold); assert.equal(f.boundary().continue, true);
  });
}

// BG regression: complete grammar tokens, not fixed example command strings.
test('argument completion walks policy grammar and preserves the full prefix', () => {
  const f = fixture();
  const values = prefix => f.completions(prefix)?.map(item => item.value) ?? null;
  assert.deepEqual(values('pol'), ['policy ']);
  assert.deepEqual(values('  default\tpol'), ['  default\tpolicy ']);
  assert.deepEqual(values('policy '), ['policy relative ', 'policy window ', 'policy tokens ', 'policy inherit']);
  assert.deepEqual(values('default policy '), ['default policy relative ', 'default policy window ', 'default policy tokens ']);
  assert.deepEqual(values('threshold i'), ['threshold inherit']);
  for (const prefix of ['policy tokens ', 'policy tokens 123', 'default threshold ', 'on ', 'unknown ', 'default policy inherit ']) assert.equal(values(prefix), null, prefix);
});

// Specified BG: manual requests share checkpoint capture and continuation semantics.
test('inquire now completes both words and requests one checkpoint while automatic mode is off', async () => {
  const f = fixture();
  assert.deepEqual(f.completions('inq').map(item => item.value), ['inquire ']);
  assert.deepEqual(f.completions('inquire n').map(item => item.value), ['inquire now']);
  assert.equal(f.completions('inquire now '), null);
  await f.command('inquire now');
  assert.equal(f.sent.length, 1);
  assert.equal(f.sent[0][0].customType, INQUIRY_TYPE);
  assert.equal(f.sent[0][1].triggerTurn, true);
  assert.equal(f.preferences.read().enabled, false);
  await f.command('inquire now'); assert.equal(f.sent.length, 1);
  f.boundary(assistant('{"objectives":[],"rules":[]}'));
  assert.equal(checkpoints(f.manager.getBranch()).length, 1);
  assert.equal(stateOnBranch(f.manager.getBranch()).pending, null);
});

test('busy manual inquiry waits for a safe boundary and resumes unfinished work once', async () => {
  const f = fixture(); f.ctx.isIdle = () => false;
  await f.command('inquire now'); await f.command('inquire now');
  assert.equal(f.sent.length, 0);
  assert.equal(stateOnBranch(f.manager.getBranch()), null);
  const issue = f.boundary(assistant('tool work', 'toolUse'));
  assert.equal(issue.entries.at(-1).customType, INQUIRY_TYPE);
  assert.equal(issue.continue, true);
  const captured = f.boundary(assistant('{"objectives":[],"rules":[]}'));
  assert.equal(captured.continue, true);
  f.boundary(); assert.equal(f.sent.length, 0);
});

test('manual inquiry without known usage is explicit and does not invent cadence state', async () => {
  const f = fixture(); f.tokens(null); await f.command('inquire now');
  assert.equal(f.sent.length, 0); assert.equal(stateOnBranch(f.manager.getBranch()), null);
  assert.match(f.notifications.at(-1)[0], /known context usage/i);
});

test('queued manual requests cancel on user input, navigation, reload, abort or an unusable final boundary', async () => {
  for (const action of ['user', 'tree', 'reload', 'abort', 'unknown']) {
    const f = fixture(); f.ctx.isIdle = () => false; await f.command('inquire now');
    if (action === 'user') f.handlers.get('before_agent_start')({ messageType: 'user', systemPromptOptions: { sections: {} } }, f.ctx);
    if (action === 'tree') f.handlers.get('session_tree')({}, f.ctx);
    if (action === 'reload') f.handlers.get('session_start')({}, f.ctx);
    if (action === 'abort') f.handlers.get('agent_settled')({ aborted: true }, f.ctx);
    if (action === 'unknown') {
      f.tokens(null); f.boundary(); f.handlers.get('agent_settled')({ aborted: false }, f.ctx);
      assert.match(f.notifications.at(-1)[0], /no automatic retry/);
    }
    f.tokens(20000); assert.equal(f.boundary(), undefined, action);
    assert.equal(f.sent.length, 0, action);
  }
});

test('manual queue respects foreign drafts and pending messages before issuing once', async () => {
  const f = fixture(); f.ctx.isIdle = () => false; await f.command('inquire now');
  for (const overrides of [{ entries: [{ type: 'compaction' }] }, { entries: [{ type: 'custom_message' }] }, { context: { pendingMessages: [{}] } }]) {
    assert.equal(f.boundary(undefined, overrides), undefined);
    assert.equal(stateOnBranch(f.manager.getBranch()), null);
  }
  assert.equal(f.boundary().entries.at(-1).customType, INQUIRY_TYPE);
  f.boundary(assistant('{"objectives":[],"rules":[]}'));
  assert.equal(f.boundary(), undefined);
});

// Regression (review): saved data this version cannot read, on another branch, let an inquiry start that could not be captured.
const UNREADABLE_EDIT = { version: 2, edit: {} };

test('a session whose record cannot be numbered issues no inquiry and says why', async () => {
  const f = fixture(); await f.command('on');
  const anchor = f.manager.appendCustomEntry('anchor', {});
  f.manager.appendCustomEntry('cuckoo.edit', UNREADABLE_EDIT);
  f.manager.branch(anchor); f.handlers.get('session_tree')({}, f.ctx);
  f.boundary(); f.tokens(23000); f.boundary();
  const issued = f.manager.getBranch().filter(entry => entry.type === 'custom_message' && entry.customType === INQUIRY_TYPE);
  assert.equal(issued.length, 0, 'no inquiry was issued');
  const state = stateOnBranch(f.manager.getBranch());
  assert.ok(state === null || state.pending === null, 'nothing is pending');
  assert.ok(f.notifications.some(args => args[1] === 'error' && /Invalid saved Cuckoo edit.*automatic inquiries stopped/.test(args[0])), 'the fault is shown');
  assert.equal(f.handlers.get('tool_call')({}, f.ctx), undefined, 'tools stay available');
  await f.command('inquire now');
  assert.equal(f.sent.length, 0, 'a manual inquiry is refused as well'); assert.match(f.notifications.at(-1)[0], /Invalid saved Cuckoo edit/);
});

test('a reply that cannot be numbered is kept as an invalid checkpoint with its raw text, and the checkpoint ends', async () => {
  const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000);
  assert.equal(f.boundary().entries.at(-1).customType, INQUIRY_TYPE);
  assert.equal(f.handlers.get('tool_call')({}, f.ctx).block, true);
  // While the checkpoint is pending the session gains an entry this version cannot read.
  f.manager.appendCustomEntry('cuckoo.edit', UNREADABLE_EDIT);
  const raw = '{"objectives":[{"id":null,"objective":"Ship","progress":"Stated","issues":[],"eta":"Unknown"}],"rules":[]}';
  f.boundary(assistant(raw));
  assert.equal(stateOnBranch(f.manager.getBranch()).pending, null, 'the checkpoint ended');
  assert.equal(f.handlers.get('tool_call')({}, f.ctx), undefined, 'tools are no longer blocked');
  const saved = f.manager.getBranch().filter(entry => entry.type === 'custom' && entry.customType === REPORT_TYPE).map(entry => entry.data);
  assert.equal(saved.length, 1);
  assert.equal(saved[0].raw, raw); assert.equal(saved[0].report, null); assert.equal(saved[0].assigned, null);
  assert.match(saved[0].error, /The record of this session cannot be read, so the reply was not numbered: .*Invalid saved Cuckoo edit/);
  assert.ok(f.notifications.some(args => args[1] === 'warning' && /raw response preserved/.test(args[0])));
});

// Regression (review): one saved report that could not be read left every closed inquiry active in model context.
test('closed inquiries are replaced in model context even when a saved report on the branch cannot be read', async () => {
  const f = fixture(); await f.command('on'); f.boundary(); f.tokens(23000);
  const inquiry = f.boundary().entries.at(-1);
  f.boundary(assistant('{"objectives":[{"id":null,"objective":"Ship","progress":"Stated","issues":[],"eta":"Unknown"}],"rules":[]}'));
  f.manager.appendCustomEntry(REPORT_TYPE, { version: 6, requestId: 'damaged', raw: '{"objectives":[],"rules":[]}', error: null, questions: [], assigned: 'not an object' });
  const closed = 'This Cuckoo checkpoint is closed or cancelled. Its historical inquiry is no longer active; follow the current user task.';
  const message = (content, requestId) => ({ role: 'custom', customType: INQUIRY_TYPE, content, display: false, details: { version: 1, requestId, tokens: 1 } });
  const given = [{ role: 'system', content: 'The prompt' }, message(inquiry.content, inquiry.details.requestId), message('What the damaged round asked', 'damaged'), message('Still open', 'not-closed'), { role: 'user', content: 'Untouched' }];
  const { messages } = f.handlers.get('context_with_system')({ messages: given }, f.ctx);
  assert.ok(messages[1].content.startsWith(`${closed} `), 'the readable round is closed'); assert.ok(messages[1].content.includes('"id":"AO1"'), 'and names what it numbered');
  assert.equal(messages[2].content, closed, 'the unreadable round is closed without that note');
  // What is not replaced is the object given, at its place: the system message too.
  assert.deepEqual([0, 3, 4].map(index => messages[index] === given[index]), [true, true, true]);
  assert.equal(given[1].content, inquiry.content, 'the message given is not written to');
  // A request without a closed inquiry is left as it is; and the request is not edited by a `context` handler, which would move its system messages.
  assert.equal(f.handlers.get('context_with_system')({ messages: [given[0], given[3], given[4]] }, f.ctx), undefined);
  assert.equal(f.handlers.has('context'), false);
});

// Regression (mutation pass): titles from numbered reports must not come back through the list kept for older reports.
test('a numbered objective that was completed and then reworded and reopened is not named as completed by its old title', async () => {
  const f = fixture(); await f.command('on'); f.boundary();
  const reply = (id, title, eta) => assistant(JSON.stringify({ objectives: [{ id, objective: title, progress: 'Stated', issues: [], eta }], rules: [] }));
  f.tokens(23000); f.boundary(); f.boundary(reply(null, 'Ship the parser', 'Complete'));
  f.tokens(26450); f.boundary(); f.boundary(reply('AO1', 'Ship the parser with recovery', 'About an hour: reopened'));
  await f.command('inquire now');
  const content = f.sent.at(-1)[0].content;
  assert.doesNotMatch(content, /already reported these objectives/, 'no title list: every completion of this session has an ID');
  assert.deepEqual(recordOf(content), { objectives: [{ id: 'AO1', objective: 'Ship the parser with recovery' }], completed: [], rules: [] });
});

// Regression (mutation pass): the set reaches the badge, the shortcut and the status text, and capture numbers across branches.
const badgeText = f => { const factory = f.widgets.findLast(args => args[0] === 'cuckoo')[1]; return factory({ invalidate() {} }, { fg: (_token, text) => text, bg: (_token, text) => text, bold: text => text }).render(80)[0]; };

test('the badge, the shortcut and the status text show the current set as edits change it', async () => {
  const f = fixture(); await f.command('on'); f.boundary();
  const edit = value => f.manager.appendCustomEntry('cuckoo.edit', { version: 1, edit: value });
  edit({ action: 'add_objective', id: 'AO1', objective: 'Ship the parser', progress: null, issues: null, eta: null });
  edit({ action: 'add_objective', id: 'AO2', objective: 'Write the docs', progress: null, issues: null, eta: null });
  f.handlers.get('turn_start')({}, f.ctx);
  assert.equal(badgeText(f), ' 🐦 2 ', 'two active objectives, before any checkpoint');
  edit({ action: 'retire', id: 'AO2', reason: 'Cancelled' });
  f.handlers.get('agent_settled')({ aborted: false }, f.ctx);
  assert.equal(badgeText(f), ' 🐦 1 ');
  await f.shortcuts.get('ctrl+alt+c').handler(f.ctx);
  assert.match(f.notifications.at(-1)[0], /^Current set · 1 active objective · 0 active rules · last change: cuckoo_update/m, 'the shortcut shows the set');
  assert.match(f.notifications.at(-1)[0], /AO1\. Ship the parser/);
  await f.command('policy tokens 10000');
  assert.match(f.notifications.at(-1)[0], /Growth policy: 10000 additional tokens/); assert.match(f.notifications.at(-1)[0], /^Current set · 1 active objective/m, 'and so does the status after a settings change');
});

test('the /pony overview is offered one entry: the state behind the badge, and the panes by this extension\'s command', async () => {
  const f = fixture();
  const entries = collectPonyEntries(f.events);
  assert.deepEqual(entries.map(({ id, title, glyph, order, actions }) => ({ id, title, glyph, order, actions })), [{
    id: 'cuckoo', title: 'Cuckoo', glyph: '🐦', order: PONY_ORDER.cuckoo,
    actions: [{ key: PONY_ENTER, label: 'reports', command: 'cuckoo' }, { key: 's', label: 'settings', command: 'cuckoo settings' },
      { key: 'h', label: 'history', command: 'cuckoo history' }, { key: '?', label: 'questions', command: 'cuckoo questions' }],
  }]);
  for (const action of entries[0].actions) assert.ok(f.commands.has(action.command.split(' ')[0]), `${action.command} is a registered command`);
  const summary = () => entries[0].summary(f.ctx);
  const noReports = { label: 'Record', value: [{ text: 'no reports on this branch yet' }, { text: '/cuckoo inquire now requests a checkpoint' }] };

  assert.deepEqual(summary(), { state: { text: 'off', state: 'settled' }, facts: [[
    { label: 'Checkpoints', value: [{ text: 'off (global)', state: 'settled' }, { text: '15% relative token growth' }] }, noReports]] });
  await f.command('on');
  assert.deepEqual(summary(), { state: { text: 'on', state: 'ok' }, facts: [[
    { label: 'Checkpoints', value: [{ text: 'on (session)', state: 'ok' }, { text: '15% relative token growth' }] }, noReports]] });

  // A checkpoint is reported once the run that captured it has settled, as on the badge.
  const reply = assistant('{"objectives":[{"id":null,"objective":"Ship Cuckoo","progress":"Testing","issues":["Serial validation"],"eta":"Unknown: tests pending"}],"rules":[{"id":null,"rule":"Ask before pushing","source":"user","scope":"This repository"}]}');
  f.boundary(); f.tokens(23000); f.boundary(); f.boundary(reply);
  f.handlers.get('agent_settled')({ aborted: false }, f.ctx);
  const checkpointsNow = { label: 'Checkpoints', value: [{ text: 'on (session)', state: 'ok' }, { text: '15% relative token growth' }, { text: 'last just now' }] };
  const record = { label: 'Record', value: [{ text: '1 objective' }, { text: '1 rule' }] };
  assert.deepEqual(summary(), { state: { text: 'on · 1 objective', state: 'ok' }, facts: [[checkpointsNow, record]] });
  assert.equal(badgeText(f), ' 🐦 1 ');

  // A user prompt supersedes the next checkpoint: the badge warns and the overview says why.
  f.tokens(26450); f.boundary();
  f.handlers.get('before_agent_start')({ messageType: 'user', systemPromptOptions: { sections: {} } }, f.ctx);
  f.handlers.get('turn_start')({}, f.ctx);
  const invalid = { label: 'Invalid report', value: [{ text: 'Checkpoint superseded by a new user prompt', state: 'attention' }] };
  assert.deepEqual(summary(), { state: { text: 'attention · last checkpoint invalid', state: 'attention' }, facts: [[checkpointsNow, invalid, record]] });
  assert.equal(badgeText(f), ' 🐦 1 ! ');

  // A record that cannot be read is a fault: inquiries stop, and the saved reports stay readable.
  f.manager.appendCustomEntry('cuckoo.edit', { version: 1, edit: { action: 'unknown' } });
  f.handlers.get('turn_start')({}, f.ctx);
  const faulty = summary();
  assert.deepEqual(faulty.state, { text: 'attention · inquiries stopped', state: 'attention' });
  assert.deepEqual(faulty.facts[0].map(fact => fact.label), ['Error', 'Checkpoints', 'Invalid report', 'Record']);
  assert.match(faulty.facts[0][0].value[0].text, /^Error: Invalid saved Cuckoo edit at entry /);
  assert.equal(faulty.facts[0][0].value[0].state, 'error');
});

test('before its session starts the entry of the /pony overview fails with the reason', () => {
  const events = eventBus();
  registerCuckoo({ registerTool() {}, getActiveTools: () => [], setActiveTools() {}, on() {}, registerCommand() {}, registerShortcut() {}, events },
    { path: 'memory:cuckoo', read: () => ({}), write() { assert.fail('preference write not expected'); } },
    { place: 'memory:questions', read: () => ({ questions: [], enabled: {} }), write() { assert.fail('standing questions write not expected'); } }, [], inertNetworkServices());
  const [entry] = collectPonyEntries(events);
  assert.throws(() => entry.summary({}), { message: 'Cuckoo is unavailable for this session' });
});

test('a checkpoint reply on one branch is numbered after the entries of every other branch', async () => {
  const f = fixture(); await f.command('on');
  const anchor = f.manager.appendCustomEntry('anchor', {});
  const reply = (...titles) => assistant(JSON.stringify({ objectives: titles.map(title => ({ id: null, objective: title, progress: 'Stated', issues: [], eta: 'Unknown' })), rules: [{ id: null, rule: `Rule for ${titles[0]}`, source: 'assistant', scope: 'Here' }] }));
  f.boundary(); f.tokens(23000); f.boundary(); f.boundary(reply('First branch A', 'First branch B'));
  assert.deepEqual(checkpoints(f.manager.getBranch())[0].assigned, { objectives: ['AO1', 'AO2'], rules: ['AR1'] });
  f.manager.branch(anchor); f.handlers.get('session_tree')({}, f.ctx);
  f.tokens(20000); f.boundary(); f.tokens(23000); f.boundary(); f.boundary(reply('Second branch'));
  const [second] = checkpoints(f.manager.getBranch());
  assert.equal(second.error, null); assert.deepEqual(second.assigned, { objectives: ['AO3'], rules: ['AR2'] }, 'the other branch used AO1, AO2 and AR1');
  assert.deepEqual(currentSet(f.manager.getBranch()).objectives.map(item => item.id), ['AO3']);
});
