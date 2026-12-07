import assert from 'node:assert/strict';
import test from 'node:test';
import { writeFileSync, existsSync, lstatSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmdirSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { spawnSync } from 'node:child_process';
import { DatabaseSync } from 'node:sqlite';
import { ModelRuntime, ModelRegistry, SessionManager } from '@earendil-works/pi-coding-agent';
import { createAssistantMessageEventStream } from '@earendil-works/pi-ai';
import { HistorianWorker } from '../src/worker.ts';
import { WorkerFailure } from '../src/attempt.ts';
import { HistorianController, STEADY_RETRY_MS } from '../src/controller.ts';
import { DEFAULT_FOCUS, ENABLED_TYPE, FOCUS_TYPE, MODEL_TYPE, PreferenceStore } from '../src/preferences.ts';
import { JournalStore } from '../src/store.ts';
import { evidenceFromEntry } from '../src/evidence.ts';
import { MAX_BATCH_EVENTS, MAX_PENDING_EVENTS } from '../src/model.ts';
import tuiProvider from './fixtures/tui-provider.ts';

function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), 'historian-controller-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const preferences = new PreferenceStore(join(dir, 'historian.json'));
  const model = { provider: 'fixture', id: 'scripted', thinking: 'off' };
  const defaults = { enabled: true, model, focus: DEFAULT_FOCUS };
  preferences.write(defaults);
  const entries = [], header = {};
  const ctx = { cwd: dir, isProjectTrusted: () => false, sessionManager: { getSessionId: () => 'root', getHeader: () => header, getEntryCount: () => entries.length, getEntries: () => entries },
    modelRegistry: { find: () => undefined }, ui: { notify() {} } };
  const events = { emit() {} };
  const pi = { events, appendEntry(customType, data) { entries.push({ type: 'custom', id: `entry-${entries.length}`, parentId: null, timestamp: new Date().toISOString(), customType, data }); } };
  const make = () => new HistorianController(pi, preferences, ctx, () => {});
  return { make, preferences, entries, defaults, events, dir, ctx, pi };
}

test('recovered failures remain visible after a successful retry and controller restart', async t => {
  const { make, entries } = fixture(t); let calls = 0;
  t.mock.method(HistorianWorker.prototype, 'run', async () => {
    if (++calls === 1) throw new SyntaxError('Synthetic malformed JSON');
    return { proposals: [], metrics: { responseChars: 2, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null } };
  });
  const first = make(); t.after(() => first.dispose()); await first.reconcile();
  entries.push({ type: 'message', id: 'retry-accounting', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Synthetic experiment', timestamp: 1 } });
  await first.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.equal(calls, 1); assert.match(first.status(), /failed attempts in a row: 1; next attempt in \d+s\n/);
  const later = performance.now() + 11000; t.mock.method(performance, 'now', () => later);
  await first.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.equal(calls, 2); assert.match(first.status(), /pending events: 0/);
  assert.match(first.status(), /failed attempts in a row: 0\n/);
  assert.match(first.status(), /Attempt totals: 2; validated: 1; failed: 1/);
  await first.dispose();
  const second = make(); t.after(() => second.dispose()); await second.reconcile();
  assert.match(second.status(), /Attempt totals: 2; validated: 1; failed: 1/);
  assert.equal(calls, 2, 'restart must not reprocess consumed evidence');
});

test('managed journal root routes new storage without moving old journals; switched on, the managed model is used without a further step', async t => {
  const { make, preferences, dir, defaults } = fixture(t);
  preferences.write({ ...defaults, enabled: false, model: null });
  const first = make(); const oldDirectory = first.directory;
  // A journal at the old root, as an earlier session left it.
  new JournalStore(join(oldDirectory, 'journal.sqlite'), dir).close(); await first.dispose();
  const managedRoot = join(dir, 'custom-journals');
  writeFileSync(join(dir, 'historian-defaults.json'), JSON.stringify({ version: 1, journalRoot: managedRoot, model: defaults.model }));
  const second = make(); t.after(() => second.dispose());
  assert.equal(second.directory, join(managedRoot, 'projects', oldDirectory.split('/').at(-1)));
  assert.match(second.status(), /Historian OFF/);
  assert.deepEqual(second.effective().model, defaults.model);
  assert.equal(existsSync(join(second.directory, 'journal.sqlite')), false);
  preferences.update(() => ({ enabled: true })); await second.reconcile();
  assert.equal(existsSync(join(oldDirectory, 'journal.sqlite')), true);
  assert.equal(existsSync(join(second.directory, 'journal.sqlite')), true);
  const on = second.statusSnapshot();
  assert.deepEqual([on.enabled, on.enabledSource, on.model, on.capturing, on.error], [true, 'global', defaults.model, true, null]);
});

test('failed attempt reconciliation closes the unadopted journal and releases ownership', async t => {
  const { make } = fixture(t); const controller = make(); t.after(() => controller.dispose());
  const close = JournalStore.prototype.close; let closes = 0;
  t.mock.method(JournalStore.prototype, 'close', function () { closes++; return close.call(this); });
  const interruption = t.mock.method(JournalStore.prototype, 'interruptAttempts', () => { throw new Error('Synthetic interruption storage failure'); });
  await controller.reconcile(); assert.match(controller.status(), /Synthetic interruption storage failure/);
  assert.equal(closes, 1, 'unadopted database must close on initialization failure');
  interruption.mock.restore();
  await controller.reconcile(); assert.match(controller.status(), /Error: none/);
});

test('changing journal root cannot bypass an undrained provider session lease', async t => {
  const { make, dir, entries, ctx } = fixture(t);
  const runtime = await ModelRuntime.create({ authPath: join(dir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const stream = createAssistantMessageEventStream(); let calls = 0; let selected;
  let started; const providerStarted = new Promise(resolve => { started = resolve; });
  runtime.registerProvider('fixture', { api: 'openai-completions', apiKey: 'synthetic-only', baseUrl: 'http://fixture.invalid',
    models: [{ id: 'scripted', name: 'Scripted', reasoning: false, input: ['text'], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 100000, maxTokens: 8192 }],
    streamSimple(model) { calls++; selected = model; started(); return stream; } });
  ctx.modelRegistry = new ModelRegistry(runtime);
  const first = make(); t.after(() => first.dispose()); await first.reconcile();
  entries.push({ type: 'message', id: 'before-root-change', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Synthetic task', timestamp: 1 } });
  await first.reconcile(); await providerStarted;
  await first.dispose();
  const oldStore = new JournalStore(join(first.directory, 'journal.sqlite'), dir); t.after(() => oldStore.close());
  assert.equal(oldStore.attemptSummary('root').cancelled, 1); assert.equal(oldStore.pending('root'), 1);
  writeFileSync(join(dir, 'historian-defaults.json'), JSON.stringify({ version: 1, journalRoot: join(dir, 'new-root'), model: null }));
  const second = make(); t.after(() => second.dispose()); await second.reconcile();
  const blocked = second.status();
  const message = { role: 'assistant', content: [{ type: 'text', text: 'NOTHING' }], api: selected.api, provider: selected.provider, model: selected.id,
    usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } }, stopReason: 'stop', timestamp: Date.now() };
  stream.push({ type: 'done', reason: 'stop', message }); stream.end();
  await new Promise(resolve => setImmediate(resolve));
  assert.match(blocked, /already owned/);
  assert.equal(calls, 1, 'no second provider call while old provider drains');
  await second.reconcile(); assert.match(second.status(), /Error: none/);
  assert.equal(oldStore.attemptSummary('root').cancelled, 1, 'late output cannot finalize twice');
  assert.deepEqual(oldStore.recent(10), []);
});

test('unexpected worker rejection bodies cannot leak through status or notifications', async t => {
  const { make, entries, ctx } = fixture(t); const notices = [];
  ctx.ui.notify = text => notices.push(text);
  t.mock.method(HistorianWorker.prototype, 'run', async () => { throw new Error('PRIVATE_ERROR_BODY'); });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  entries.push({ type: 'message', id: 'unexpected-failure', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Synthetic task', timestamp: 1 } });
  await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.doesNotMatch(controller.status(), /PRIVATE_ERROR_BODY/);
  assert.doesNotMatch(JSON.stringify(notices), /PRIVATE_ERROR_BODY/);
  assert.match(controller.status(), /runtime-error/);
});

test('restart while OFF must not authorize the disabled interval when enabled later', async t => {
  const { make, preferences, entries, defaults } = fixture(t);
  const first = make(); await first.reconcile(); await first.dispose();
  preferences.write({ ...defaults, enabled: false });
  entries.push({ type: 'message', id: 'disabled', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_DISABLED_INTERVAL', timestamp: 1 } });
  const second = make(); t.after(() => second.dispose()); await second.reconcile();
  preferences.write(defaults); await second.settingsChanged();
  assert.match(second.status(), /pending events: 0/);
});

test('an observed invalid-preference interval is not backfilled when the same ON bytes return', async t => {
  const { make, preferences, entries } = fixture(t); const sent = [];
  t.mock.method(HistorianWorker.prototype, 'run', async batch => {
    sent.push(batch); return { proposals: [], metrics: { responseChars: 2, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null } };
  });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  const saved = readFileSync(preferences.path, 'utf8'); writeFileSync(preferences.path, 'invalid preferences');
  entries.push({ type: 'message', id: 'invalid-interval', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'SYNTHETIC_INVALID_INTERVAL', timestamp: 1 } });
  await controller.reconcile(); assert.match(controller.status(), /settings unavailable|Invalid/);
  writeFileSync(preferences.path, saved); await controller.settingsChanged(); await new Promise(resolve => setImmediate(resolve));
  assert.equal(sent.length, 0, 'recovery must establish a fresh capture boundary'); assert.match(controller.status(), /pending events: 0/);
});

for (const interval of ['fault', 'trust']) test(`after a project ${interval} interval a project ON resumes by itself at a fresh boundary and never backfills the interval`, async t => {
  const { make, entries, ctx, dir, preferences, defaults } = fixture(t); let trusted = true; const sent = [];
  ctx.isProjectTrusted = () => trusted; preferences.write({ ...defaults, enabled: false });
  t.mock.method(HistorianWorker.prototype, 'run', async batch => {
    sent.push(batch); return { proposals: [], metrics: { responseChars: 2, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null } };
  });
  const controller = make(); t.after(() => controller.dispose());
  await controller.applyProjectSettings([{ key: 'enabled', op: 'set', value: true }], new AbortController().signal);
  assert.deepEqual([controller.effective().enabled, controller.effective().enabledSource], [true, 'project']);
  const path = join(dir, '.pi', 'historian.json'); const bytes = readFileSync(path, 'utf8');
  const said = id => entries.push({ type: 'message', id, parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'SYNTHETIC_INTERVAL', timestamp: 1 } });
  if (interval === 'fault') writeFileSync(path, '{'); else trusted = false;
  said('before-the-interval-is-observed'); await controller.reconcile();
  const during = controller.statusSnapshot();
  if (interval === 'fault') assert.equal(during.kind, 'fault'); else assert.deepEqual([during.enabled, during.enabledSource], [false, 'global']);
  said('while-the-interval-is-observed');
  if (interval === 'fault') writeFileSync(path, bytes); else trusted = true;
  await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  const resumed = controller.statusSnapshot();
  assert.deepEqual([resumed.enabled, resumed.enabledSource, resumed.capturing, resumed.pendingEvents, resumed.error], [true, 'project', true, 0, null]);
  assert.equal(sent.length, 0);
  entries.push({ type: 'message', id: 'future', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'SYNTHETIC_FUTURE', timestamp: 1 } });
  await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.equal(sent.length, 1); assert.match(JSON.stringify(sent), /SYNTHETIC_FUTURE/);
  assert.doesNotMatch(JSON.stringify(sent), /SYNTHETIC_INTERVAL/);
});

test('project OFF rejects a late admitted result and keeps its pending evidence', async t => {
  const { make, entries, ctx } = fixture(t); ctx.isProjectTrusted = () => true; let finish; let calls = 0;
  t.mock.method(HistorianWorker.prototype, 'run', () => { calls++; return new Promise(resolve => { finish = resolve; }); });
  const controller = make(); t.after(() => controller.dispose()); const signal = new AbortController().signal;
  await controller.applyProjectSettings([{ key: 'enabled', op: 'set', value: true }], signal);
  entries.push({ type: 'message', id: 'pending', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Synthetic pending work', timestamp: 1 } });
  await controller.reconcile(); assert.equal(calls, 1);
  await controller.applyProjectSettings([{ key: 'enabled', op: 'set', value: false }], signal);
  finish({ proposals: [], metrics: { responseChars: 2, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null } });
  await new Promise(resolve => setImmediate(resolve));
  assert.match(controller.status(), /pending events: 1/); assert.match(controller.status(), /Last commit this runtime: none/);
});

test('a settled-event hint expedites an already scheduled reconciliation poll', async t => {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1000 });
  const { make, entries } = fixture(t); const controller = make(); t.after(() => controller.dispose());
  await controller.reconcile();
  entries.push({ type: 'message', id: 'hinted', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'NEW_SETTLED_EVENT', timestamp: 1 } });
  controller.schedule(0); t.mock.timers.tick(1);
  assert.match(controller.status(), /pending events: 1/);
});

test('wall-clock adjustments cannot bypass the monotonic retry backoff', async t => {
  const { make, entries, ctx } = fixture(t); let lookups = 0;
  ctx.modelRegistry.find = () => { lookups++; return undefined; };
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  entries.push({ type: 'message', id: 'retry', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Authorized pending evidence', timestamp: 1 } });
  await controller.reconcile(); assert.equal(lookups, 1);
  const tomorrow = Date.now() + 24 * 60 * 60 * 1000; t.mock.method(Date, 'now', () => tomorrow);
  await controller.reconcile(); assert.equal(lookups, 1, 'wall time changed but the 10-second retry interval has not elapsed');
});

function disableGlobally(preferences) {
  return spawnSync(process.execPath, ['--input-type=module', '-e',
    `import { PreferenceStore } from ${JSON.stringify(new URL('../src/preferences.ts', import.meta.url).href)}; new PreferenceStore(process.argv[1]).update(p => ({ ...p, enabled: false }));`, preferences.path],
    { encoding: 'utf8', timeout: 10000 });
}

for (const stage of ['capture', 'commit']) test(`global OFF cannot complete between authorization and ${stage}`, async t => {
  const { make, entries, preferences } = fixture(t); const controller = make(); t.after(() => controller.dispose());
  await controller.reconcile();
  let calls = 0;
  t.mock.method(HistorianWorker.prototype, 'run', async batch => { calls++; return {
    proposals: [{ episodeId: null, expectedRevision: 0, title: 'Authorized experiment', kind: 'experiment', status: 'ongoing',
      claims: [{ section: 'objective', basis: 'reported', text: 'Synthetic result', evidence: [batch.evidence[0].ref] }] }],
    metrics: { responseChars: 200, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null },
  }; });
  let attempted;
  const operation = JournalStore.prototype[stage];
  t.mock.method(JournalStore.prototype, stage, function (...args) {
    if (stage === 'commit' || args[1] === true) attempted = disableGlobally(preferences);
    return operation.apply(this, args);
  });
  entries.push({ type: 'message', id: 'race', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Authorized experiment', timestamp: 1 } });
  await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.equal(calls, 1);
  assert.equal(attempted.status, 1, 'OFF must report contention rather than complete ahead of an already-authorized operation');
  assert.match(controller.journalReader().render(), /Authorized experiment/); assert.match(controller.status(), /pending events: 0/);
  assert.match(attempted.stderr, /Historian global settings lock timed out after 5000ms/); assert.equal(preferences.read().enabled, true);
  const retry = disableGlobally(preferences); assert.equal(retry.status, 0, retry.stderr); assert.equal(preferences.read().enabled, false);
  entries.push({ type: 'message', id: 'after-off', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_AFTER_OFF', timestamp: 1 } });
  await controller.reconcile(); assert.match(controller.status(), /pending events: 0/); assert.doesNotMatch(controller.journalReader().render(), /PRIVATE_AFTER_OFF/);
});

test('global OFF is available during inference and fences its late result without discarding pending evidence', async t => {
  const { make, entries, preferences } = fixture(t); const controller = make(); t.after(() => controller.dispose());
  let finish; const result = new Promise(resolve => { finish = resolve; });
  t.mock.method(HistorianWorker.prototype, 'run', () => result);
  await controller.reconcile();
  entries.push({ type: 'message', id: 'pending-global-off', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Authorized pending evidence', timestamp: 1 } });
  await controller.reconcile(); assert.match(controller.status(), /Activity: journaling/);
  const off = disableGlobally(preferences); assert.equal(off.status, 0, off.stderr);
  finish({ proposals: [], metrics: { responseChars: 2, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null } });
  await new Promise(resolve => setImmediate(resolve));
  assert.match(controller.status(), /OFF/); assert.match(controller.status(), /pending events: 1/);
});

test('observing global OFF cancels an admitted request before provider submission', async t => {
  const { make, entries, preferences, ctx, dir } = fixture(t);
  const runtime = await ModelRuntime.create({ authPath: join(dir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const calls = [];
  runtime.registerProvider('fixture', { api: 'openai-completions', apiKey: 'synthetic-only', baseUrl: 'http://fixture.invalid',
    models: [{ id: 'scripted', name: 'Scripted', reasoning: false, input: ['text'], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 100000, maxTokens: 8192 }],
    streamSimple(model, context) {
      calls.push(context); assert.equal(preferences.read().enabled, false);
      const stream = createAssistantMessageEventStream();
      queueMicrotask(() => {
        const message = { role: 'assistant', content: [{ type: 'text', text: 'NOTHING' }], api: model.api, provider: model.provider, model: model.id,
          usage: { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } }, stopReason: 'stop', timestamp: Date.now() };
        stream.push({ type: 'done', reason: 'stop', message }); stream.end();
      });
      return stream;
    } });
  ctx.modelRegistry = new ModelRegistry(runtime);
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  const projection = JournalStore.prototype.publishMarkdown; let disabled = false;
  t.mock.method(JournalStore.prototype, 'publishMarkdown', function () {
    if (!disabled) {
      assert.match(controller.status(), /Activity: journaling/); assert.equal(calls.length, 0);
      const off = disableGlobally(preferences); assert.equal(off.status, 0, off.stderr); disabled = true;
      entries.push({ type: 'message', id: 'after-admission-off', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_AFTER_OFF', timestamp: 1 } });
    }
    return projection.call(this);
  });
  entries.push({ type: 'message', id: 'before-admission-off', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'AUTHORIZED_BEFORE_OFF', timestamp: 1 } });
  await controller.reconcile();
  const deadline = performance.now() + 5000;
  while (!controller.status().includes('Activity: idle') && performance.now() < deadline) await new Promise(resolve => setTimeout(resolve, 5));
  assert.equal(calls.length, 0);
  assert.match(controller.status(), /Attempt totals: 1; validated: 0; failed: 0; recovered: 0; cancelled: 1/);
  const pending = new JournalStore(join(controller.directory, 'journal.sqlite'), dir);
  try {
    const batch = JSON.stringify(pending.batch('root', MAX_BATCH_EVENTS));
    assert.match(batch, /AUTHORIZED_BEFORE_OFF/); assert.doesNotMatch(batch, /PRIVATE_AFTER_OFF/);
  } finally { pending.close(); }
  await controller.reconcile(); assert.match(controller.status(), /Activity: idle; pending events: 1/);
  assert.match(controller.status(), /Last commit this runtime: none/);
});

test('a new attachment does not backfill an unobserved offline interval', async t => {
  const { make, entries } = fixture(t);
  const first = make(); await first.reconcile(); await first.dispose();
  entries.push({ type: 'message', id: 'offline', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'UNOBSERVED_OFFLINE_INTERVAL', timestamp: 1 } });
  const second = make(); t.after(() => second.dispose()); await second.reconcile();
  assert.match(second.status(), /pending events: 0/);
  assert.match(second.status(), /attachment|offline/i);
});

test('a missed global OFF/ON cycle cannot authorize the disabled interval', async t => {
  const { make, preferences, defaults, entries } = fixture(t); const controller = make(); t.after(() => controller.dispose());
  await controller.reconcile();
  preferences.write({ ...defaults, enabled: false });
  entries.push({ type: 'message', id: 'missed-off', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_OFF_BETWEEN_POLLS', timestamp: 1 } });
  preferences.write(defaults); await controller.reconcile();
  assert.match(controller.status(), /pending events: 0/);
});

for (const localBeforeOff of [false, true]) test(`local ON ${localBeforeOff ? 'already active ignores' : 'newly enabled fences'} a global OFF interval`, async t => {
  const { make, entries, preferences, defaults } = fixture(t);
  const local = { type: 'custom', id: 'local-enable', parentId: null, timestamp: new Date().toISOString(), customType: ENABLED_TYPE, data: { version: 1, sessionId: 'root', enabled: true } };
  if (localBeforeOff) entries.push(local);
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  preferences.write({ ...defaults, enabled: false });
  entries.push({ type: 'message', id: 'off-period', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_OFF_WITHOUT_OVERRIDE', timestamp: 1 } });
  if (!localBeforeOff) entries.push(local);
  await controller.settingsChanged(); assert.match(controller.status(), localBeforeOff ? /pending events: 1/ : /pending events: 0/);
});

test('rapid local OFF/ON commands cannot lose their boundary while a feed read is pending', async t => {
  const { make, entries, events } = fixture(t);
  const toggle = (id, enabled) => ({ type: 'custom', id, parentId: null, timestamp: new Date().toISOString(), customType: ENABLED_TYPE, data: { version: 1, sessionId: 'root', enabled } });
  entries.push(toggle('initial-on', true));
  let pause = false; let release;
  const barrier = new Promise(resolve => { release = resolve; });
  events.emit = (_channel, request) => request.respond({
    sources: () => [{ sourceId: 'slow', rootSessionId: 'root', sessionId: 'child', agentPath: '/root/child', copiedFrom: null, reconstructedPrefixBytes: 0 }],
    subscribe: () => () => {},
    read: async () => { if (pause) await barrier; return { entries: [], nextOffset: 100, eof: true, ready: true, gaps: [] }; },
  });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  pause = true; const collecting = controller.reconcile();
  entries.push(toggle('off', false)); const off = controller.settingsChanged();
  entries.push({ type: 'message', id: 'off-interval', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_RAPID_OFF', timestamp: 1 } });
  entries.push(toggle('on', true)); const on = controller.settingsChanged();
  pause = false; release(); await Promise.all([collecting, off, on]);
  assert.match(controller.status(), /pending events: 0/);
});

for (const previousOffset of [false, true]) test(`an unavailable source retains its activation boundary until readable (previous cursor: ${previousOffset})`, async t => {
  const { make, events, preferences, defaults } = fixture(t); const controller = make(); t.after(() => controller.dispose());
  let ready = previousOffset; let count = 1;
  const entry = n => ({ type: 'message', id: `entry-${n}`, parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_UNAVAILABLE_HISTORY', timestamp: 1 } });
  events.emit = (_channel, request) => request.respond({
    sources: () => [{ sourceId: 'unavailable', rootSessionId: 'root', sessionId: 'native', agentPath: '/root/child', copiedFrom: null, reconstructedPrefixBytes: 0 }],
    subscribe: () => () => {},
    read: async (_id, offset) => ({ entries: ready ? Array.from({ length: count - offset / 100 }, (_, n) => entry(n + offset / 100)) : [], nextOffset: ready ? count * 100 : offset, eof: true, ready, gaps: ready ? [] : ['Native source unavailable'] }),
  });
  await controller.reconcile();
  if (previousOffset) {
    preferences.write({ ...defaults, enabled: false }); await controller.settingsChanged();
    count++; ready = false; preferences.write(defaults); await controller.settingsChanged();
  }
  ready = true; await controller.reconcile(); assert.match(controller.status(), /pending events: 0/);
  count++; await controller.reconcile(); assert.match(controller.status(), /pending events: 1/);
});

test('a restored native source cannot reauthorize its copied preactivation prefix', async t => {
  const { make, events } = fixture(t); const controller = make(); t.after(() => controller.dispose());
  const old = { type: 'message', id: 'old', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_PREACTIVATION_COPY', timestamp: 1 } };
  const sources = [{ sourceId: 'original', rootSessionId: 'root', sessionId: 'native', agentPath: '/root/child', copiedFrom: null, reconstructedPrefixBytes: 0 }];
  let appended = false;
  events.emit = (_channel, request) => request.respond({ sources: () => sources, subscribe: () => () => {},
    read: async (id, offset) => ({ entries: [...(offset === 0 ? [old] : []), ...(id === 'restored' && appended && offset < 200 ? [{ ...old, id: 'new', message: { role: 'user', content: 'AUTHORIZED_AFTER_RESTORE', timestamp: 2 } }] : [])],
      nextOffset: id === 'restored' && appended ? 200 : 100, eof: true, ready: true, gaps: [] }),
  });
  await controller.reconcile(); sources.push({ ...sources[0], sourceId: 'restored', copiedFrom: 'original', reconstructedPrefixBytes: 100 });
  await controller.reconcile(); assert.match(controller.status(), /pending events: 0/);
  appended = true; await controller.reconcile(); assert.match(controller.status(), /pending events: 1/);
});

for (const renameFailure of [false, true]) test(`a committed projection recovers after crash (with rename failure: ${renameFailure})`, async t => {
  const { make, dir, ctx } = fixture(t); let lookups = 0;
  ctx.modelRegistry.find = () => { lookups++; return undefined; };
  const controller = make(); t.after(() => controller.dispose());
  const store = new JournalStore(join(controller.directory, 'journal.sqlite'), dir);
  const e = evidenceFromEntry('root', 'root', { type: 'message', id: 'e', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Recover projection', timestamp: 1 } });
  store.capture('root', true, [], [e], []);
  store.commit(store.batch('root', MAX_BATCH_EVENTS), [{ episodeId: null, expectedRevision: 0, title: 'RECOVERED_EPISODE', kind: 'experiment', status: 'ongoing', claims: [{ section: 'objective', basis: 'reported', text: 'Recover projection', evidence: [e.ref] }] }],
    { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null });
  store.close(); const journal = join(controller.directory, 'journal.md'); assert.equal(existsSync(journal), false);
  if (renameFailure) {
    mkdirSync(journal); await controller.reconcile();
    assert.doesNotMatch(controller.status(), /Markdown projection error: none/);
    assert.deepEqual(readdirSync(controller.directory).filter(name => name.endsWith('.tmp')), [], 'failed publication must clean up only its owned temporary file');
    rmdirSync(journal);
  }
  await controller.reconcile();
  assert.match(readFileSync(journal, 'utf8'), /RECOVERED_EPISODE/);
  assert.match(controller.status(), /Markdown projection error: none/); assert.equal(lookups, 0);
});

test('a full backlog drains pending work without advancing the uncaptured main cursor', async t => {
  const { make, dir, entries, ctx } = fixture(t); let lookups = 0;
  ctx.modelRegistry.find = () => { lookups++; return undefined; };
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  const store = new JournalStore(join(controller.directory, 'journal.sqlite'), dir); t.after(() => store.close());
  const retained = Array.from({ length: MAX_PENDING_EVENTS }, (_, n) => evidenceFromEntry('root', 'root', { type: 'message', id: `queued-${n}`, parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Pending', timestamp: 1 } }));
  store.capture('root', true, store.state('root').cursors, retained, []);
  entries.push({ type: 'message', id: 'overflow', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Waiting for capacity', timestamp: 1 } });
  await controller.reconcile();
  assert.equal(lookups, 1, 'pending worker must be attempted even while capture waits for capacity');
  assert.equal(store.state('root').cursors.find(c => c.sourceId === 'main').offset, 0);
});

test('real scripted provider drains the full 10000-event capacity and captures overflow exactly once', async t => {
  const { make, dir, entries, ctx, preferences, defaults } = fixture(t);
  const runtime = await ModelRuntime.create({ authPath: join(dir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const seen = new Set(); let calls = 0;
  tuiProvider({ registerProvider(provider, definition) {
    runtime.registerProvider(provider, { ...definition, streamSimple(model, context, options) {
      const lines = context.messages.find(message => message.role === 'user').content.split('\n');
      const sent = lines.filter(line => line.startsWith('  content: Synthetic '));
      assert.ok(sent.length > 0 && sent.length <= MAX_BATCH_EVENTS); assert.equal(lines.filter(line => /^e\d+ \| /u.test(line)).length, sent.length);
      for (const content of sent) { assert.equal(seen.has(content), false); seen.add(content); }
      calls++; return definition.streamSimple(model, context, options);
    } });
  } });
  const model = { provider: 'historian-fixture', id: 'journal', thinking: 'off' };
  preferences.write({ ...defaults, model }); ctx.modelRegistry = new ModelRegistry(runtime);
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  const store = new JournalStore(join(controller.directory, 'journal.sqlite'), dir); t.after(() => store.close());
  const retained = Array.from({ length: MAX_PENDING_EVENTS }, (_, n) => evidenceFromEntry('root', 'root', { type: 'message', id: `stress-${n}`, parentId: null,
    timestamp: new Date().toISOString(), message: { role: 'user', content: `Synthetic mechanical evidence ${n}`, timestamp: 1 } }));
  store.capture('root', true, store.state('root').cursors, retained, []);
  entries.push({ type: 'message', id: 'stress-overflow', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Synthetic overflow', timestamp: 1 } });
  const deadline = performance.now() + 120000;
  while ((seen.size < MAX_PENDING_EVENTS + 1 || store.pending('root') > 0) && performance.now() < deadline) {
    await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
    assert.match(controller.status(), /Error: none/);
  }
  assert.equal(seen.size, MAX_PENDING_EVENTS + 1); assert.equal(store.pending('root'), 0);
  assert.equal(store.state('root').cursors.find(cursor => cursor.sourceId === 'main').offset, 1);
  assert.equal(calls, Math.ceil((MAX_PENDING_EVENTS + 1) / MAX_BATCH_EVENTS));
});

test('late history service attachment establishes a boundary instead of backfilling', async t => {
  const { make, events } = fixture(t); const controller = make(); t.after(() => controller.dispose());
  await controller.reconcile();
  events.emit = (_channel, request) => request.respond({
    sources: () => [{ sourceId: 'old', rootSessionId: 'root', sessionId: 'child', agentPath: '/root/child', copiedFrom: null, reconstructedPrefixBytes: 0 }],
    subscribe: () => () => {},
    read: async (_id, offset) => ({ entries: offset === 0 ? [{ type: 'message', id: 'old', parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRE_ACTIVATION', timestamp: 1 } }] : [], nextOffset: 100, eof: true, ready: true, gaps: [] }),
  });
  await controller.reconcile();
  assert.match(controller.status(), /pending events: 0/);
});

/** Inode, size and modification time of everything stored under a directory. */
function stored(directory) {
  return readdirSync(directory, { recursive: true }).sort().map(name => {
    const stat = lstatSync(join(directory, name), { bigint: true });
    return `${name} ${stat.ino} ${stat.size} ${stat.mtimeNs}`;
  });
}
function countJournalCopies(ctx) {
  const getEntries = ctx.sessionManager.getEntries; let copies = 0;
  ctx.sessionManager.getEntries = () => { copies++; return getEntries(); };
  return () => copies;
}
const userEntry = id => ({ type: 'message', id, parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'Synthetic task', timestamp: 1 } });
const scripted = { proposals: [], metrics: { responseChars: 2, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null } };

test('a reconcile at rest copies no journal, on and idle and switched off; switched off it writes no file and no database row', async t => {
  const { make, preferences, entries, defaults, dir, ctx } = fixture(t);
  t.mock.method(HistorianWorker.prototype, 'run', async () => scripted);
  for (let n = 0; n < 40; n++) entries.push(userEntry(`before-${n}`));
  const copies = countJournalCopies(ctx);
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  entries.push(userEntry('captured')); await controller.reconcile(); await new Promise(resolve => setImmediate(resolve)); await controller.reconcile();
  const probe = new DatabaseSync(join(controller.directory, 'journal.sqlite')); t.after(() => probe.close());
  const passes = async () => { for (let pass = 0; pass < 3; pass++) { await controller.reconcile(); controller.badge(); controller.statusSnapshot(); } };
  const on = controller.statusSnapshot();
  assert.deepEqual([on.enabled, on.capturing, on.activity, on.pendingEvents, on.error], [true, true, 'idle', 0, null]);
  assert.equal(probe.prepare('SELECT count(*) AS n FROM commits').get().n, 1, 'the entry appended while on was captured and journaled');
  const copiesOn = copies(); await passes();
  assert.equal(copies(), copiesOn, 'journal copies of three passes on and idle');

  preferences.write({ ...defaults, enabled: false }); await controller.settingsChanged();
  const off = controller.statusSnapshot();
  assert.deepEqual([off.enabled, off.capturing, off.error], [false, false, null]);
  const observed = () => ({ copies: copies(), files: stored(dir), database: probe.prepare('PRAGMA data_version').get().data_version });
  const before = observed(); await passes();
  assert.deepEqual(observed(), before);
});

test('a Historian that was never switched on reconciles at rest without a journal copy, a file write or a database', async t => {
  const { make, preferences, entries, defaults, dir, ctx } = fixture(t);
  preferences.write({ ...defaults, enabled: false });
  for (let n = 0; n < 40; n++) entries.push(userEntry(`before-${n}`));
  const copies = countJournalCopies(ctx);
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  const before = { copies: copies(), files: stored(dir) };
  for (let pass = 0; pass < 3; pass++) { await controller.reconcile(); controller.badge(); controller.statusSnapshot(); }
  assert.deepEqual({ copies: copies(), files: stored(dir) }, before);
  assert.equal(copies(), 1, 'the journal is copied once, at the first read of the settings');
  assert.equal(existsSync(join(controller.directory, 'journal.sqlite')), false);
  assert.equal(controller.badge(), null);
});

// Regression: the kept journal was taken for current while the leaf was the one of its last read. Navigation back
// to that leaf hid what was said while off; the capture then started before it and sent it to the provider.
test('what was said while off and then left behind by tree navigation is not captured after switching on again', async t => {
  const { make, preferences, defaults, dir, ctx } = fixture(t); const sent = [];
  t.mock.method(HistorianWorker.prototype, 'run', async batch => { sent.push(...batch.evidence.map(evidence => evidence.entryId)); return scripted; });
  const manager = SessionManager.inMemory(dir); ctx.sessionManager = manager;
  const user = content => manager.appendMessage({ role: 'user', content, timestamp: 1 });
  const anchor = user('Said before switching off');
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  preferences.write({ ...defaults, enabled: false }); await controller.settingsChanged();
  user('Said while off'); manager.branch(anchor);
  preferences.write(defaults); await controller.settingsChanged();
  const store = new JournalStore(join(controller.directory, 'journal.sqlite'), dir); t.after(() => store.close());
  const captureStart = store.state(manager.getSessionId()).cursors.find(cursor => cursor.sourceId === 'main').offset;
  const next = user('Said after switching on again'); await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual({ captureStart, sent }, { captureStart: 2, sent: [next] });
});

// Regression: a pass that found nothing to record skipped the authorized section. An interval of another
// configuration that only that section could observe then left no boundary, and what was said in it was admitted afterwards.
test('a message appended while the configuration was another one during a paused pass is not admitted once the configuration is back', async t => {
  const { make, preferences, defaults, events, dir, ctx } = fixture(t); const admitted = [];
  t.mock.method(HistorianWorker.prototype, 'run', async batch => { admitted.push(...batch.evidence.map(evidence => evidence.entryId)); return scripted; });
  const manager = SessionManager.inMemory(dir); ctx.sessionManager = manager;
  const user = content => manager.appendMessage({ role: 'user', content, timestamp: 1 });
  const page = { entries: [], nextOffset: 0, eof: true, ready: true, gaps: [] }; let pausing = false, release = null;
  events.emit = (_channel, request) => request.respond({
    sources: () => [{ sourceId: 'child', rootSessionId: manager.getSessionId(), sessionId: 'child-native', agentPath: '/root/child', copiedFrom: null, reconstructedPrefixBytes: 0 }],
    subscribe: () => () => {},
    read: () => pausing ? new Promise(resolve => { release = resolve; }) : Promise.resolve(page),
  });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  pausing = true; const paused = controller.reconcile();
  assert.equal(typeof release, 'function', 'the pass waits for its feed');
  preferences.update(() => ({ focus: 'Another focus' }));
  user('Said under the other configuration');
  // One turn of the microtask queue runs the rest of the pass; the configuration returns before anything else reads it.
  pausing = false; release(page); await Promise.resolve();
  preferences.update(() => ({ focus: defaults.focus }));
  await paused; await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(admitted, []);
  const later = user('Said after the configuration is back'); await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(admitted, [later]);
});

const NO_METRICS = { responseChars: null, usage: null };
const TEN_MINUTES_MS = 600000;
/**
 * A controller under a clock that moves only when the test says so; `pass` lets time go by, reconciles and lets an
 * attempt settle. The clock counts whole milliseconds, so that sums and differences of waits are exact.
 */
function paced(t, run) {
  const f = fixture(t); const notices = [];
  f.ctx.ui.notify = text => notices.push(text);
  t.mock.method(HistorianWorker.prototype, 'run', run);
  let now = Math.ceil(performance.now()); t.mock.method(performance, 'now', () => now);
  const controller = f.make(); t.after(() => controller.dispose());
  const pass = async elapsedMs => { now += elapsedMs; await controller.reconcile(); await new Promise(resolve => setImmediate(resolve)); };
  return { controller, entries: f.entries, notices, pass, preferences: f.preferences, defaults: f.defaults, make: f.make };
}

for (const code of ['output-truncated', 'output-limit', 'context-capacity']) test(`a batch whose answer does not fit (${code}) is halved at once and is no failure in a row; each commit doubles the limit`, async t => {
  const sizes = [];
  const { controller, entries, notices, pass } = paced(t, async batch => {
    sizes.push(batch.evidence.length);
    if (batch.evidence.length > 4) throw new WorkerFailure(code, NO_METRICS);
    return scripted;
  });
  await pass(0);
  for (let n = 0; n < 10; n++) entries.push(userEntry(`event-${n}`));
  // No more time passes than the 100 ms after which a settled attempt schedules the next pass: nothing waits after a halving.
  for (let n = 0; n < 8; n++) await pass(100);
  const status = controller.statusSnapshot();
  assert.deepEqual({ sizes, pending: status.pendingEvents, failures: status.failures, error: status.error, notices },
    { sizes: [10, 5, 2, 4, 4], pending: 0, failures: 0, error: null, notices: [] });
  assert.deepEqual({ failed: status.attempts.failed, validated: status.attempts.validated }, { failed: 2, validated: 3 });
});

test('after three failures in a row the next attempt is due ten minutes later, and so is each one after it', async t => {
  let calls = 0;
  const { entries, pass } = paced(t, async () => { calls++; throw new WorkerFailure('provider-error', NO_METRICS); });
  await pass(0); entries.push(userEntry('retry-pace'));
  await pass(0); assert.equal(calls, 1);
  await pass(9999); assert.equal(calls, 1); await pass(1); assert.equal(calls, 2);
  await pass(19999); assert.equal(calls, 2); await pass(1); assert.equal(calls, 3);
  await pass(TEN_MINUTES_MS - 1); assert.equal(calls, 3, 'no attempt before ten minutes have passed');
  await pass(1); assert.equal(calls, 4, 'one attempt once ten minutes have passed');
  await pass(TEN_MINUTES_MS - 1); assert.equal(calls, 4); await pass(1); assert.equal(calls, 5);
});

test('the status shows the failures in a row and when the next attempt is due; a validated attempt clears both', async t => {
  let failing = true;
  const { controller, entries, pass } = paced(t, async () => { if (failing) throw new WorkerFailure('provider-error', NO_METRICS); return scripted; });
  const shown = () => { const status = controller.statusSnapshot(); return { failures: status.failures, nextAttemptInMs: status.nextAttemptInMs, error: status.error }; };
  const message = 'Historian provider returned an error; response body not retained';
  await pass(0); entries.push(userEntry('retry-status'));
  assert.match(controller.status(), /; failed attempts in a row: 0\n/);
  assert.deepEqual(shown(), { failures: 0, nextAttemptInMs: null, error: null });
  await pass(0);
  assert.match(controller.status(), /; failed attempts in a row: 1; next attempt in 10s\n/);
  assert.deepEqual(shown(), { failures: 1, nextAttemptInMs: 10000, error: message });
  await pass(10000); await pass(20000);
  assert.match(controller.status(), /; failed attempts in a row: 3; next attempt in 10m\n/);
  assert.deepEqual(shown(), { failures: 3, nextAttemptInMs: TEN_MINUTES_MS, error: message });
  await pass(TEN_MINUTES_MS - 134000);
  assert.match(controller.status(), /; failed attempts in a row: 3; next attempt in 2m14s\n/);
  assert.deepEqual(shown(), { failures: 3, nextAttemptInMs: 134000, error: message });
  assert.ok(controller.status().includes(`\nError: ${message}\n`));
  failing = false; await pass(134000);
  assert.match(controller.status(), /pending events: 0\n.*; failed attempts in a row: 0\n/);
  assert.deepEqual(shown(), { failures: 0, nextAttemptInMs: null, error: null });
  assert.equal(Object.hasOwn(controller.statusSnapshot(), 'maxFailures'), false);
});

test('a failure is notified when it starts a streak or differs from the one before it, not when it repeats', async t => {
  const codes = ['provider-error', 'provider-error', 'invalid-proposals', 'invalid-proposals'];
  const { entries, notices, pass } = paced(t, async () => { const code = codes.shift(); if (code === undefined) return scripted; throw new WorkerFailure(code, NO_METRICS); });
  await pass(0); entries.push(userEntry('first-streak'));
  await pass(0); assert.deepEqual(notices, ['Historian: Historian provider returned an error; response body not retained']);
  await pass(10000); assert.equal(notices.length, 1, 'the same failure again');
  await pass(20000); assert.deepEqual(notices.slice(1), ['Historian: Historian response failed proposal validation; response body not retained']);
  await pass(TEN_MINUTES_MS); assert.equal(notices.length, 2, 'the same failure again');
  await pass(TEN_MINUTES_MS); assert.equal(notices.length, 2, 'a validated attempt is not notified');
  codes.push('invalid-proposals'); entries.push(userEntry('second-streak'));
  await pass(0); assert.equal(notices.length, 3, 'the failure that starts a new streak');
});

test('details show the validation rule with its receipt after the same batch recovers', async t => {
  const validation = { rule: 'invalid-evidence-reference', path: 'line 4' };
  let calls = 0;
  const { controller, entries, pass } = paced(t, async () => {
    if (++calls === 1) throw new WorkerFailure('invalid-proposals', NO_METRICS, { ...validation, received: 'PRIVATE_RESPONSE' });
    return scripted;
  });
  await pass(0); entries.push(userEntry('repeat-batch'));
  await pass(0); await pass(9999); assert.equal(calls, 1);
  await pass(1); assert.equal(calls, 2);
  assert.equal(controller.statusSnapshot().attempts.recovered, 1);
  const details = controller.status();
  assert.match(details, /Recent response validation failures \(project; latest 10\):\n.*invalid-proposals/);
  assert.ok(details.includes(`${validation.rule} at ${validation.path}`));
  assert.doesNotMatch(details, /PRIVATE_RESPONSE/);
  assert.doesNotMatch(controller.journalReader().render(), /Recent response validation failures|invalid-evidence-reference|PRIVATE_RESPONSE/);
});

test('the wait after the third failure in a row is ten minutes', () => {
  assert.equal(STEADY_RETRY_MS, TEN_MINUTES_MS);
});

test('the status names a reduced batch limit; applied settings restore the full limit', async t => {
  const sizes = [];
  const { controller, entries, pass } = paced(t, async batch => {
    sizes.push(batch.evidence.length);
    if (sizes.length === 1) throw new WorkerFailure('output-truncated', NO_METRICS);
    return scripted;
  });
  await pass(0);
  for (let n = 0; n < 10; n++) entries.push(userEntry(`event-${n}`));
  await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.match(controller.status(), /; failed attempts in a row: 0\nBatch limit: 5 of 48 events \(an answer did not fit\)\n/);
  assert.match(controller.status(), /Attempt totals: 1; validated: 0; failed: 1;/);
  await controller.settingsChanged(); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(sizes, [10, 10]);
  assert.match(controller.status(), /pending events: 0\n/); assert.doesNotMatch(controller.status(), /Batch limit/);
});

test('a single event whose answer does not fit is a failure in a row like any other', async t => {
  const sizes = [];
  const { controller, entries, notices, pass } = paced(t, async batch => { sizes.push(batch.evidence.length); throw new WorkerFailure('output-truncated', NO_METRICS); });
  await pass(0); entries.push(userEntry('first'), userEntry('second'));
  await pass(0); assert.deepEqual(notices, []);
  await pass(0); assert.deepEqual(sizes, [2, 1]);
  const status = controller.statusSnapshot(), message = 'Historian response truncated at the output token limit';
  assert.deepEqual({ failures: status.failures, nextAttemptInMs: status.nextAttemptInMs, error: status.error, notices }, { failures: 1, nextAttemptInMs: 10000, error: message, notices: [`Historian: ${message}`] });
  assert.match(controller.status(), /; failed attempts in a row: 1; next attempt in 10s\nBatch limit: 1 of 48 events \(an answer did not fit\)\n/);
  await pass(9999); assert.deepEqual(sizes, [2, 1]); await pass(1); assert.deepEqual(sizes, [2, 1, 1]);
});

test('an attempt whose receipt cannot be finished schedules no retry', async t => {
  let calls = 0;
  const { controller, entries, pass } = paced(t, async () => { calls++; throw new WorkerFailure('provider-error', NO_METRICS); });
  t.mock.method(JournalStore.prototype, 'finishAttempt', () => { throw new Error('Synthetic receipt storage failure'); });
  await pass(0); entries.push(userEntry('receipt'));
  await pass(0); await pass(TEN_MINUTES_MS);
  const status = controller.statusSnapshot();
  assert.deepEqual({ calls, failures: status.failures, nextAttemptInMs: status.nextAttemptInMs, error: status.error },
    { calls: 1, failures: 1, nextAttemptInMs: null, error: 'Synthetic receipt storage failure' });
  assert.match(controller.status(), /; failed attempts in a row: 1\n/);
});

test('a request that runs into the deadline is a failure in a row and keeps the batch limit, however many events the batch holds', async t => {
  const sizes = [];
  const { controller, entries, notices, pass } = paced(t, async batch => { sizes.push(batch.evidence.length); throw new WorkerFailure('deadline', NO_METRICS); });
  await pass(0);
  for (let n = 0; n < 10; n++) entries.push(userEntry(`event-${n}`));
  await pass(0);
  const status = controller.statusSnapshot(), message = 'Historian request deadline exceeded; provider drain is separate';
  assert.deepEqual({ sizes, failures: status.failures, nextAttemptInMs: status.nextAttemptInMs, error: status.error, notices },
    { sizes: [10], failures: 1, nextAttemptInMs: 10000, error: message, notices: [`Historian: ${message}`] });
  assert.doesNotMatch(controller.status(), /Batch limit/);
  await pass(9999); assert.deepEqual(sizes, [10]); await pass(1); assert.deepEqual(sizes, [10, 10]);
});

const PROVIDER_ERROR = 'Historian provider returned an error; response body not retained';

test('a commit that the store rejects is a failure of the attempt, paced like any other, and no configuration fault', async t => {
  const answers = ['no such episode', 'no such episode', 'valid']; let calls = 0;
  const { controller, entries, notices, pass } = paced(t, async batch => {
    calls++;
    const proposal = { episodeId: null, expectedRevision: 0, title: 'Synthetic episode', kind: 'experiment', status: 'ongoing',
      claims: [{ section: 'objective', basis: 'reported', text: 'Synthetic claim', evidence: [batch.evidence[0].ref] }] };
    return { ...scripted, proposals: [answers.shift() === 'valid' ? proposal : { ...proposal, episodeId: 'no-such-episode', expectedRevision: 1 }] };
  });
  const shown = () => {
    const status = controller.statusSnapshot();
    return { calls, failures: status.failures, nextAttemptInMs: status.nextAttemptInMs, error: status.error, pending: status.pendingEvents, coverageNotices: status.coverageNotices, notices: [...notices] };
  };
  const message = 'Episode revision conflict; retry with current journal';
  await pass(0); entries.push(userEntry('rejected-commit'));
  const coverageNotices = controller.statusSnapshot().coverageNotices;
  await pass(0);
  const first = { calls: 1, failures: 1, nextAttemptInMs: 10000, error: message, pending: 1, coverageNotices, notices: [`Historian: ${message}`] };
  assert.deepEqual(shown(), first);
  await pass(100); await pass(9899);
  assert.deepEqual(shown(), { ...first, nextAttemptInMs: 1 }, 'no second attempt before the first wait has passed');
  await pass(1);
  assert.deepEqual(shown(), { ...first, calls: 2, failures: 2, nextAttemptInMs: 20000 }, 'the same failure again is counted and not notified');
  await pass(20000);
  assert.deepEqual(shown(), { calls: 3, failures: 0, nextAttemptInMs: null, error: null, pending: 0, coverageNotices, notices: first.notices });
  assert.match(controller.journalReader().render(), /Synthetic episode/);
});

test('a streak ends with its error when Historian is found off; switched on again from elsewhere it starts fresh', async t => {
  let calls = 0;
  const { controller, entries, notices, pass, preferences, defaults } = paced(t, async () => { calls++; throw new WorkerFailure('provider-error', NO_METRICS); });
  const shown = () => { const status = controller.statusSnapshot(); return { enabled: status.enabled, failures: status.failures, nextAttemptInMs: status.nextAttemptInMs, error: status.error }; };
  await pass(0); entries.push(userEntry('streak'));
  await pass(0); assert.deepEqual(shown(), { enabled: true, failures: 1, nextAttemptInMs: 10000, error: PROVIDER_ERROR });
  preferences.write({ ...defaults, enabled: false }); await pass(0);
  assert.deepEqual(shown(), { enabled: false, failures: 0, nextAttemptInMs: null, error: null });
  assert.match(controller.status(), /; failed attempts in a row: 0\n/);
  preferences.write(defaults); await pass(0);
  assert.deepEqual({ calls, notices: notices.length, ...shown() }, { calls: 2, notices: 2, enabled: true, failures: 1, nextAttemptInMs: 10000, error: PROVIDER_ERROR });
});

test('after a receipt that cannot be finished the session attempts nothing more and notifies nothing more, whatever the settings do, until it is restarted', async t => {
  let calls = 0;
  const { controller, entries, notices, pass, preferences, defaults, make } = paced(t, async () => { calls++; throw new WorkerFailure('provider-error', NO_METRICS); });
  const finishing = t.mock.method(JournalStore.prototype, 'finishAttempt', () => { throw new Error('Synthetic receipt storage failure'); });
  await pass(0); entries.push(userEntry('receipt'));
  await pass(0); finishing.mock.restore();
  const shown = () => { const status = controller.statusSnapshot(); return { calls, error: status.error, nextAttemptInMs: status.nextAttemptInMs, notices: [...notices] }; };
  const blocked = { calls: 1, error: 'Synthetic receipt storage failure', nextAttemptInMs: null, notices: ['Historian: Synthetic receipt storage failure'] };
  assert.deepEqual(shown(), blocked);
  await controller.settingsChanged(); await pass(TEN_MINUTES_MS); await pass(TEN_MINUTES_MS);
  assert.deepEqual(shown(), blocked, 'applied settings do not resume');
  preferences.write({ ...defaults, enabled: false }); await pass(0);
  assert.deepEqual(shown(), blocked, 'the error stays shown while Historian is off');
  preferences.write(defaults); await pass(0); await pass(TEN_MINUTES_MS);
  assert.deepEqual(shown(), blocked, 'off and on again from elsewhere does not resume');
  await controller.dispose();
  const restarted = make(); t.after(() => restarted.dispose());
  await restarted.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.equal(calls, 2, 'a restarted session reopens the journal and attempts again');
  assert.equal(restarted.statusSnapshot().error, PROVIDER_ERROR);
});

for (const scope of ['global', 'session', 'project']) test(`${scope} ON with a configured model captures and journals; nothing else is asked or recorded`, async t => {
  const { make, entries, ctx, preferences, defaults, dir } = fixture(t); const sent = [];
  ctx.isProjectTrusted = () => true; preferences.write({ ...defaults, enabled: false });
  t.mock.method(HistorianWorker.prototype, 'run', async (batch, _recent, model) => {
    sent.push({ ids: batch.evidence.map(evidence => evidence.entryId), model });
    return { ...scripted, proposals: [{ episodeId: null, expectedRevision: 0, title: `Journaled under ${scope} ON`, kind: 'experiment', status: 'ongoing',
      claims: [{ section: 'objective', basis: 'reported', text: 'Synthetic claim', evidence: [batch.evidence[0].ref] }] }] };
  });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  assert.deepEqual([controller.statusSnapshot().enabled, controller.badge()], [false, null]);
  await controller.applyScopedSettings(scope, [{ key: 'enabled', op: 'set', value: true }], new AbortController().signal, controller.settingsSnapshot().targets[scope]);
  entries.push(userEntry('said-while-on')); await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  const status = controller.statusSnapshot();
  assert.deepEqual([status.enabled, status.enabledSource, status.capturing, status.error, controller.badge()], [true, scope, true, null, 'idle']);
  assert.deepEqual(sent, [{ ids: ['said-while-on'], model: defaults.model }]);
  assert.deepEqual(entries.filter(entry => entry.type === 'custom').map(entry => entry.customType), scope === 'session' ? [ENABLED_TYPE] : []);
  const store = new JournalStore(join(controller.directory, 'journal.sqlite'), dir); t.after(() => store.close());
  assert.deepEqual(store.recent(10).map(revision => [revision.title, revision.revision, revision.owner, revision.claims.map(claim => claim.text)]),
    [[`Journaled under ${scope} ON`, 1, 'root', ['Synthetic claim']]]);
  assert.deepEqual([status.pendingEvents, status.attempts.validated, status.lastCommit !== null], [0, 1, true]);
  assert.match(readFileSync(join(controller.directory, 'journal.md'), 'utf8'), new RegExp(`Journaled under ${scope} ON`));
});

for (const origin of ['applied in this session', 'written by another session']) test(`a changed model (${origin}) is used at the next attempt without a further step`, async t => {
  const { make, entries, preferences, defaults } = fixture(t); const models = [];
  t.mock.method(HistorianWorker.prototype, 'run', async (_batch, _recent, model) => { models.push(model); return scripted; });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  entries.push(userEntry('first')); await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  const changed = { provider: 'fixture', id: 'another', thinking: 'high' };
  if (origin === 'applied in this session') await controller.applyScopedSettings('global', [{ key: 'model', op: 'set', value: changed }], new AbortController().signal, controller.settingsSnapshot().targets.global);
  else { preferences.update(() => ({ model: changed })); await controller.reconcile(); }
  entries.push(userEntry('second')); await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(models, [defaults.model, changed]);
  assert.deepEqual([controller.statusSnapshot().model, controller.statusSnapshot().error], [changed, null]);
});

const OTHER_MODEL = { provider: 'fixture', id: 'approved-earlier', thinking: 'low' };
for (const [name, document] of Object.entries({
  'version 1 without an approved model': model => ({ version: 1, enabled: true, enabledGeneration: 3, model, focus: DEFAULT_FOCUS, approvedModel: null }),
  'version 1 with another approved model': model => ({ version: 1, enabled: true, enabledGeneration: 3, model, focus: DEFAULT_FOCUS, approvedModel: OTHER_MODEL }),
  'version 2 without an approved model': model => ({ version: 2, enabled: true, enabledGeneration: 3, model, approvedModel: null }),
  'version 2 with another approved model': model => ({ version: 2, enabled: true, enabledGeneration: 3, model, approvedModel: OTHER_MODEL }),
})) test(`settings of an earlier build (${name}) and a journal with its consent records, malformed ones too, are read; they decide nothing and none is written`, async t => {
  const { make, entries, preferences, defaults } = fixture(t); const sent = [];
  writeFileSync(preferences.path, JSON.stringify(document(defaults.model)));
  const record = (customType, data) => entries.push({ type: 'custom', id: `legacy-${entries.length}`, parentId: null, timestamp: new Date().toISOString(), customType, data });
  record('historian.consent', { version: 1, sessionId: 'root', model: OTHER_MODEL });
  record('historian.consent', { version: 1, sessionId: 'root', model: null });
  record('historian.consent', { version: 1, sessionId: 'root' });
  record('historian.consent', 'text');
  record('historian.project-consent', { version: 1, sessionId: 'root', receiptId: 'no-token', model: OTHER_MODEL });
  record('historian.project-consent', []);
  const recorded = entries.length;
  t.mock.method(HistorianWorker.prototype, 'run', async (batch, _recent, model) => { sent.push({ ids: batch.evidence.map(evidence => evidence.entryId), model }); return scripted; });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  entries.push(userEntry('said-while-on')); await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  const status = controller.statusSnapshot();
  assert.deepEqual([status.kind, status.enabled, status.enabledSource, status.capturing, status.error], ['ready', true, 'global', true, null]);
  assert.deepEqual(sent, [{ ids: ['said-while-on'], model: defaults.model }]);
  await controller.applyScopedSettings('session', [{ key: 'focus', op: 'set', value: 'Session focus' }, { key: 'enabled', op: 'set', value: true }], new AbortController().signal, controller.settingsSnapshot().targets.session);
  await controller.applyScopedSettings('global', [{ key: 'focus', op: 'set', value: 'Global focus' }], new AbortController().signal, controller.settingsSnapshot().targets.global);
  assert.deepEqual(entries.slice(recorded + 1).map(entry => entry.customType), [FOCUS_TYPE, ENABLED_TYPE]);
  assert.deepEqual(JSON.parse(readFileSync(preferences.path, 'utf8')), { version: 2, enabled: true, model: defaults.model, focus: 'Global focus', enabledGeneration: 3, approvedModel: null });
});

test('ON without a configured model is refused at Apply in every scope; found on without a model, the controller reports it as its error', async t => {
  const { make, entries, ctx, preferences, defaults, dir } = fixture(t); let calls = 0;
  ctx.isProjectTrusted = () => true; preferences.write({ ...defaults, enabled: false, model: null });
  t.mock.method(HistorianWorker.prototype, 'run', async () => { calls++; return scripted; });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  const on = [{ key: 'enabled', op: 'set', value: true }], signal = new AbortController().signal;
  for (const scope of ['global', 'session']) {
    await assert.rejects(controller.applyScopedSettings(scope, on, signal, controller.settingsSnapshot().targets[scope]), /^Error: Configure a Historian model before enabling$/);
  }
  await assert.rejects(controller.applyScopedSettings('project', on, signal, controller.settingsSnapshot().targets.project), /^Error: Configure a Historian model before requesting project ON$/);
  assert.deepEqual([preferences.read().enabled, entries.length, existsSync(join(dir, '.pi', 'historian.json'))], [false, 0, false]);
  assert.deepEqual([controller.statusSnapshot().enabled, controller.statusSnapshot().error, controller.badge()], [false, null, null]);
  preferences.update(() => ({ enabled: true }));
  entries.push(userEntry('said-without-a-model')); await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  const status = controller.statusSnapshot();
  assert.deepEqual([status.enabled, status.model, status.capturing, status.error, controller.badge(), calls],
    [true, null, false, 'Configure /historian model PROVIDER MODEL THINKING before enabling', 'attention', 0]);
  preferences.update(() => ({ model: defaults.model })); await controller.reconcile();
  entries.push(userEntry('said-with-a-model')); await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual([controller.statusSnapshot().capturing, controller.statusSnapshot().error, controller.badge(), calls], [true, null, 'idle', 1]);
});

test('a controller disposed from the callback of the model record ends a session Apply as stale, before it appends enablement', async t => {
  const { make, entries, preferences, defaults, pi } = fixture(t); preferences.write({ ...defaults, enabled: false });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  const target = controller.settingsSnapshot().targets.session, append = pi.appendEntry; let disposing;
  pi.appendEntry = (customType, data) => { append(customType, data); if (customType === MODEL_TYPE) disposing = controller.dispose(); };
  await assert.rejects(controller.applyScopedSettings('session', [{ key: 'model', op: 'set', value: defaults.model }, { key: 'enabled', op: 'set', value: true }], new AbortController().signal, target),
    error => error instanceof AggregateError && error.errors.every(cause => cause.message === 'Historian settings context is stale'));
  await disposing;
  assert.deepEqual(entries.map(entry => entry.customType), [MODEL_TYPE]);
});

const SESSION_MODEL = { provider: 'fixture', id: 'session-own', thinking: 'low' };
for (const [name, repeated] of Object.entries({
  'ON': { key: 'enabled', op: 'set', value: true },
  'model': { key: 'model', op: 'set', value: SESSION_MODEL },
  'focus': { key: 'focus', op: 'set', value: 'Session focus' },
})) test(`a session Apply that repeats the session's own ${name} appends no record and starts no boundary: what was said before it is captured`, async t => {
  const { make, entries, preferences, defaults } = fixture(t); const sent = [];
  preferences.write({ ...defaults, enabled: false });
  t.mock.method(HistorianWorker.prototype, 'run', async batch => { sent.push(batch.evidence.map(evidence => evidence.entryId)); return scripted; });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  const apply = changes => controller.applyScopedSettings('session', changes, new AbortController().signal, controller.settingsSnapshot().targets.session);
  await apply([{ key: 'model', op: 'set', value: SESSION_MODEL }, { key: 'focus', op: 'set', value: 'Session focus' }, { key: 'enabled', op: 'set', value: true }]);
  const records = () => entries.filter(entry => entry.type === 'custom').map(entry => entry.customType);
  assert.deepEqual(records(), [MODEL_TYPE, FOCUS_TYPE, ENABLED_TYPE]);
  const boundaryKey = controller.effective().boundaryKey;
  assert.equal(controller.statusSnapshot().capturing, true, 'the session has its baseline');
  entries.push(userEntry('said-before-the-repeated-apply'));
  await apply([repeated]); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual({ records: records(), sameBoundaryKey: controller.effective().boundaryKey === boundaryKey, sent },
    { records: [MODEL_TYPE, FOCUS_TYPE, ENABLED_TYPE], sameBoundaryKey: true, sent: [['said-before-the-repeated-apply']] });
});

test('a session Apply of inherit where the session holds no value appends no record and starts no boundary; a first ON under a global ON appends its record', async t => {
  const { make, entries, defaults } = fixture(t); const sent = [];
  t.mock.method(HistorianWorker.prototype, 'run', async batch => { sent.push(batch.evidence.map(evidence => evidence.entryId)); return scripted; });
  const controller = make(); t.after(() => controller.dispose()); await controller.reconcile();
  const apply = changes => controller.applyScopedSettings('session', changes, new AbortController().signal, controller.settingsSnapshot().targets.session);
  const boundaryKey = controller.effective().boundaryKey;
  entries.push(userEntry('said-before-the-inherit'));
  await apply([{ key: 'enabled', op: 'inherit' }, { key: 'model', op: 'inherit' }, { key: 'focus', op: 'inherit' }]); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual({ records: entries.filter(entry => entry.type === 'custom').map(entry => entry.customType), sameBoundaryKey: controller.effective().boundaryKey === boundaryKey, sent },
    { records: [], sameBoundaryKey: true, sent: [['said-before-the-inherit']] });
  await apply([{ key: 'enabled', op: 'set', value: true }, { key: 'model', op: 'set', value: defaults.model }, { key: 'focus', op: 'set', value: defaults.focus }]);
  assert.deepEqual(entries.filter(entry => entry.type === 'custom').map(entry => entry.customType), [MODEL_TYPE, FOCUS_TYPE, ENABLED_TYPE], 'the same effective values, now the session\'s own');
  const pinned = controller.effective();
  assert.deepEqual([pinned.enabled, pinned.enabledSource, pinned.modelSource, pinned.focusSource], [true, 'session', 'session', 'session']);
  assert.notEqual(pinned.boundaryKey, boundaryKey);
  await apply([{ key: 'focus', op: 'inherit' }]);
  assert.deepEqual(entries.filter(entry => entry.type === 'custom').map(entry => [entry.customType, entry.data.focus]).at(-1), [FOCUS_TYPE, null], 'an inherit of a held value appends');
  await apply([{ key: 'focus', op: 'inherit' }]);
  assert.equal(entries.filter(entry => entry.type === 'custom').length, 4, 'and a second inherit does not');
});

test('a session Apply that appends nothing still ends a failure streak and its wait', async t => {
  let calls = 0;
  const { controller, entries, pass } = paced(t, async () => { calls++; throw new WorkerFailure('provider-error', NO_METRICS); });
  const apply = () => controller.applyScopedSettings('session', [{ key: 'enabled', op: 'set', value: true }], new AbortController().signal, controller.settingsSnapshot().targets.session);
  await pass(0); await apply(); await pass(0);
  const records = entries.length; entries.push(userEntry('streak'));
  await pass(0);
  assert.deepEqual([calls, controller.statusSnapshot().failures, controller.statusSnapshot().nextAttemptInMs], [1, 1, 10000]);
  await apply(); await new Promise(resolve => setImmediate(resolve));
  // The streak was ended and the attempt made at once: one failure in a row again, not two.
  assert.deepEqual({ appended: entries.length - records, calls, failures: controller.statusSnapshot().failures }, { appended: 1, calls: 2, failures: 1 });
});
