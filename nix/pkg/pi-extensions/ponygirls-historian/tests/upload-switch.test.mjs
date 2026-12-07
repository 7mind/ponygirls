import assert from 'node:assert/strict';
import test from 'node:test';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, unlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { HistorianController } from '../src/controller.ts';
import { HistorianWorker } from '../src/worker.ts';
import { DEFAULT_FOCUS, FOCUS_TYPE, PreferenceStore, UPLOAD_TYPE } from '../src/preferences.ts';
import { ChroniclePreferences } from '../src/chronicle-preferences.ts';
import { JournalStore, acquireSessionLock } from '../src/store.ts';
import { digest } from '../src/evidence.ts';

const ON = { key: 'upload', op: 'set', value: true };
const OFF = { key: 'upload', op: 'set', value: false };
const INHERIT = { key: 'upload', op: 'inherit' };
const SCOPES = ['session', 'project', 'global'];
const TOKEN = 'synthetic-secret-'.repeat(4);
/** In `statuses`: the server keeps that request unanswered until its entry of `held` is called. */
const HOLD = 'hold';
const summary = (batch, recent) => ({
  proposals: [{ episodeId: recent.length === 0 ? null : recent[0].episodeId, expectedRevision: recent.length === 0 ? 0 : recent[0].revision,
    title: 'Synthetic discovery', kind: 'discovery', status: 'ongoing', claims: [{ section: 'observation', basis: 'reported', text: `Summary revision ${recent.length === 0 ? 1 : recent[0].revision + 1}`, evidence: [batch.evidence[0].ref] }] }],
  metrics: { responseChars: 200, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v2', usage: null },
});
const tick = () => new Promise(resolve => setImmediate(resolve));
async function eventually(check) {
  const deadline = performance.now() + 3000;
  while (!check()) { if (performance.now() > deadline) assert.fail('Observable upload postcondition did not complete'); await new Promise(resolve => setTimeout(resolve, 10)); }
}

/**
 * One agent directory and one trusted project with capture on globally, a loopback Chronicle server and a token file.
 * `destination` stores a complete destination with the global upload switch not set; `session(id)` is a Pi session of
 * the project with a journal of its own.
 */
async function fixture(t) {
  const directory = mkdtempSync(join(tmpdir(), 'historian-upload-switch-'));
  const agentDir = join(directory, 'agent'), cwd = join(directory, 'project'); mkdirSync(agentDir); mkdirSync(cwd);
  const preferences = new PreferenceStore(join(agentDir, 'historian.json'));
  preferences.write({ enabled: true, model: { provider: 'fixture', id: 'scripted', thinking: 'off' }, focus: DEFAULT_FOCUS });
  const chronicle = new ChroniclePreferences(join(agentDir, 'historian-chronicle.json'));
  const received = [], statuses = [], held = [], controllers = [], attempts = [], state = { trusted: true };
  const server = createServer(async (req, res) => {
    let payload = ''; for await (const chunk of req) payload += chunk;
    const parsed = JSON.parse(payload); received.push(parsed);
    const acknowledge = () => res.end(JSON.stringify({ requestId: parsed.requestId, revision: parsed.expectedRevision + 1, sessionId: '00000000-0000-4000-8000-000000000001', jobId: '00000000-0000-4000-8000-000000000002' }));
    const status = statuses.shift();
    if (status === HOLD) held.push(acknowledge);
    else if (status !== undefined) { res.statusCode = status; res.end(); }
    else acknowledge();
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  t.after(async () => {
    for (const attempt of attempts) attempt.finish();
    for (const controller of controllers) await controller.dispose();
    await new Promise(resolve => { server.closeAllConnections(); server.close(resolve); });
    rmSync(directory, { recursive: true, force: true });
  });
  const token = join(agentDir, 'token'); writeFileSync(token, TOKEN, { mode: 0o600 });
  const destination = () => chronicle.update(current => ({ ...current, endpoint: `http://127.0.0.1:${server.address().port}`, tokenFile: token, collectorNamespace: 'historian-fixture', tokenHash: null }));
  t.mock.method(HistorianWorker.prototype, 'run', async (batch, recent) => summary(batch, recent));
  /** From here on the worker holds every answer until the attempt's `finish` is called. */
  const holdAttempts = () => {
    t.mock.method(HistorianWorker.prototype, 'run', (batch, recent, _model, _focus, signal) => new Promise(resolve => {
      attempts.push({ ids: batch.evidence.map(evidence => evidence.entryId), signal, finish: () => resolve(summary(batch, recent)) });
    }));
    return attempts;
  };
  const session = id => {
    const entries = [], header = {};
    const ctx = { cwd, isProjectTrusted: () => state.trusted, sessionManager: { getSessionId: () => id, getHeader: () => header, getEntryCount: () => entries.length, getEntries: () => entries }, modelRegistry: {}, ui: { notify() {} } };
    const pi = { events: { emit() {} }, appendEntry(customType, data) { entries.push({ type: 'custom', id: `${id}-record-${entries.length}`, parentId: null, timestamp: new Date().toISOString(), customType, data }); } };
    const controller = new HistorianController(pi, preferences, ctx, () => {}); controllers.push(controller);
    return {
      controller, entries, pi,
      say: entryId => { entries.push({ type: 'message', id: entryId, parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_SESSION_BODY', timestamp: 1 } }); },
      pass: async () => { await controller.reconcile(); await tick(); },
      apply: (scope, changes) => controller.applyScopedSettings(scope, changes, new AbortController().signal, controller.settingsSnapshot().targets[scope]),
      records: () => entries.filter(entry => entry.type === 'custom').map(entry => entry.customType),
    };
  };
  const stored = () => JSON.parse(readFileSync(chronicle.path, 'utf8'));
  return { agentDir, cwd, preferences, chronicle, token, received, statuses, held, state, destination, session, stored, holdAttempts, projectFile: join(cwd, '.pi', 'historian.json') };
}

const CAPTURE_HELD = [{ key: 'enabled', op: 'set', value: true }, { key: 'focus', op: 'set', value: 'Held beside the switch' }];
for (const [scope, held] of [...SCOPES.map(scope => [scope, false]), ['session', true], ['project', true]])
test(`U5 ${scope}${held ? ', which also holds capture ON and a focus' : ''}: switching uploads starts no capture boundary, moves no coverage notice and leaves a running attempt running`, async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root'), attempts = f.holdAttempts();
  if (held) await root.apply(scope, CAPTURE_HELD);
  await root.pass();
  root.say('first'); await root.pass();
  const probe = new DatabaseSync(join(root.controller.directory, 'journal.sqlite')); t.after(() => probe.close());
  const capture = () => {
    const captured = JSON.parse(probe.prepare('SELECT state FROM owners WHERE owner=?').get('root').state);
    const cursors = new Map(captured.cursors.map(cursor => [cursor.sourceId, cursor.offset]));
    const main = cursors.get('main'); cursors.delete('main');
    return { epoch: captured.epoch, notices: captured.gaps, main, otherCursors: [...cursors] };
  };
  const before = { ...capture(), boundaryKey: root.controller.effective().boundaryKey };
  assert.deepEqual([attempts.length, root.controller.statusSnapshot().activity, before.main], [1, 'journaling', root.entries.length]);
  const said = [];
  for (const [step, change] of [ON, OFF, INHERIT, ON].entries()) {
    // Not captured yet when the switch is applied: a boundary would leave it out for good.
    root.say(`said-before-switch-${step}`); said.push(`said-before-switch-${step}`);
    await root.apply(scope, [change]); await tick();
    const after = capture(), status = root.controller.statusSnapshot();
    assert.deepEqual({
      sameBoundaryKey: root.controller.effective().boundaryKey === before.boundaryKey, epoch: after.epoch, notices: after.notices, otherCursors: after.otherCursors,
      mainAtJournalEnd: after.main === root.entries.length, pending: status.pendingEvents, attempts: attempts.length, aborted: attempts[0].signal.aborted, activity: status.activity, error: status.error,
    }, {
      sameBoundaryKey: true, epoch: before.epoch, notices: before.notices, otherCursors: before.otherCursors,
      mainAtJournalEnd: true, pending: 1 + said.length, attempts: 1, aborted: false, activity: 'journaling', error: null,
    }, `after ${JSON.stringify(change)}`);
  }
  attempts[0].finish();
  await eventually(() => attempts.length === 2);
  assert.match(root.controller.journalReader().render(), /Summary revision 1/, 'the attempt that ran through the switches was committed');
  assert.deepEqual(attempts.map(attempt => attempt.ids), [['first'], said], 'what was said before each switch was captured');
});

const effective = session => { const { enabled, source } = session.controller.statusSnapshot().chronicle; return [enabled, source]; };

test('U1: the session decides, else the trusted project, else the global switch, else off; an untrusted project does not count', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root'), other = f.session('other');
  assert.deepEqual([effective(root), Object.hasOwn(f.stored(), 'enabled')], [[false, 'default'], false], 'no scope holds the switch');
  await root.apply('global', [ON]);
  assert.deepEqual([effective(root), f.stored().enabled], [[true, 'global'], true]);
  await root.apply('project', [OFF]);
  assert.deepEqual([effective(root), JSON.parse(readFileSync(f.projectFile, 'utf8')).upload], [[false, 'project'], false]);
  f.state.trusted = false;
  assert.deepEqual(effective(root), [true, 'global'], 'the file of an untrusted project is not read');
  f.state.trusted = true;
  await root.apply('session', [ON]);
  assert.deepEqual([effective(root), effective(other)], [[true, 'session'], [false, 'project']], 'a session switch is that session\'s alone');
  await root.apply('session', [OFF]); await root.apply('project', [ON]);
  assert.deepEqual([effective(root), effective(other)], [[false, 'session'], [true, 'project']]);
  await root.apply('session', [INHERIT]);
  assert.deepEqual(effective(root), [true, 'project']);
  await root.apply('project', [INHERIT]);
  assert.deepEqual([effective(root), Object.hasOwn(JSON.parse(readFileSync(f.projectFile, 'utf8')), 'upload')], [[true, 'global'], false]);
  await root.apply('global', [OFF]);
  assert.deepEqual([effective(root), f.stored().enabled], [[false, 'global'], false]);
  await root.apply('global', [INHERIT]);
  assert.deepEqual([effective(root), Object.hasOwn(f.stored(), 'enabled'), f.stored().version], [[false, 'default'], false, 1], 'inherit at the global scope leaves `enabled` out of the file');
  assert.deepEqual(root.records(), [UPLOAD_TYPE, UPLOAD_TYPE, UPLOAD_TYPE]);
  assert.deepEqual(root.entries.map(entry => entry.data), [true, false, null].map(enabled => ({ version: 1, sessionId: 'root', enabled })));
});

test('U1/U8: a project file and a session journal written by hand are read; a managed destination never switches uploads on', async t => {
  const f = await fixture(t);
  const { collectorNamespace, endpoint, tokenFile } = (f.destination(), f.stored()); unlinkSync(f.chronicle.path);
  writeFileSync(join(f.agentDir, 'historian-chronicle-defaults.json'), JSON.stringify({ version: 1, endpoint, tokenFile, collectorNamespace }));
  const root = f.session('root');
  assert.deepEqual(effective(root), [false, 'default']);
  mkdirSync(join(f.cwd, '.pi'));
  const uuid = n => `00000000-0000-4000-8000-00000000000${n}`;
  writeFileSync(f.projectFile, JSON.stringify({ version: 1, enabledGeneration: uuid(1), revision: uuid(2), upload: true }));
  assert.deepEqual(effective(root), [true, 'project']);
  writeFileSync(f.projectFile, JSON.stringify({ version: 1, enabledGeneration: uuid(1), revision: uuid(3), focus: 'A file of an earlier build' }));
  assert.deepEqual(effective(root), [false, 'default']);
  root.pi.appendEntry(UPLOAD_TYPE, { version: 1, sessionId: 'root', enabled: true });
  root.pi.appendEntry(UPLOAD_TYPE, { version: 1, sessionId: 'another-session', enabled: false });
  assert.deepEqual(effective(root), [true, 'session']);
  writeFileSync(f.projectFile, JSON.stringify({ version: 1, enabledGeneration: uuid(1), revision: uuid(4), upload: 'yes' }));
  assert.equal(root.controller.statusSnapshot().kind, 'fault', 'a project file with an `upload` that is no boolean is refused, as every other invalid field');
});

for (const scope of ['session', 'project']) test(`U2 ${scope}: ON binds the global destination to the token its file holds and leaves the global switch as it is; ON again binds a rotated token`, async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root'), { enabled: _unset, tokenHash: _none, ...destination } = f.stored();
  await root.apply(scope, [ON]);
  assert.deepEqual(f.stored(), { ...destination, tokenHash: digest(TOKEN) }, 'the fingerprint is stored; `enabled` stays out of the file');
  assert.deepEqual(effective(root), [true, scope]);
  await root.controller.enableChronicle(false, null);
  const rotated = 'rotated-secret-'.repeat(4); writeFileSync(f.token, rotated, { mode: 0o600 });
  await root.apply(scope, [ON]);
  assert.deepEqual(f.stored(), { version: 1, enabled: false, ...Object.fromEntries(Object.entries(destination).filter(([key]) => key !== 'version')), tokenHash: digest(rotated) });
  assert.deepEqual(root.records(), scope === 'session' ? [UPLOAD_TYPE] : [], 'a session that holds ON appends no second record');
  assert.equal(existsSync(f.projectFile), scope === 'project');
});

const FOCUS = { key: 'focus', op: 'set', value: 'Staged beside the switch' };
for (const scope of SCOPES) for (const [fault, arrange, message] of [
  ['an unreadable token file', f => { f.destination(); unlinkSync(f.token); }, /^Error: The Chronicle token file cannot be read: /],
  ['no destination', () => {}, /^Error: No Chronicle destination is configured: \/historian chronicle configure URL TOKEN_FILE sets one$/],
  ['a destination without a token file', f => { f.destination(); f.chronicle.update(current => ({ ...current, tokenFile: '' })); }, /^Error: No Chronicle destination is configured: /],
]) test(`U2 ${scope}: ON with ${fault} is refused by name and saves nothing in any scope, also not the capture settings applied with it`, async t => {
  const f = await fixture(t); arrange(f);
  const root = f.session('root');
  const saved = () => ({ chronicle: existsSync(f.chronicle.path) ? readFileSync(f.chronicle.path, 'utf8') : null, global: readFileSync(f.preferences.path, 'utf8'),
    project: existsSync(f.projectFile), records: root.records(), effective: effective(root) });
  const before = saved();
  await assert.rejects(root.apply(scope, [ON]), message);
  await assert.rejects(root.apply(scope, [FOCUS, ON]), message);
  assert.deepEqual(saved(), before);
  if (scope === 'global') await assert.rejects(root.controller.enableChronicle(true, null), message, '`/historian chronicle on` says the same');
});

test('U2: OFF and inherit read no token file in any scope', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root');
  for (const scope of SCOPES) await root.apply(scope, [ON]);
  const bound = f.stored().tokenHash; unlinkSync(f.token);
  for (const scope of SCOPES) { await root.apply(scope, [OFF]); await root.apply(scope, [INHERIT]); }
  assert.deepEqual([effective(root), f.stored().tokenHash, Object.hasOwn(f.stored(), 'enabled')], [[false, 'default'], bound, false]);
});

test('U3: project OFF under a global ON commits without queueing; the status names the scope that decides', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root');
  await root.controller.enableChronicle(true, null); await root.apply('project', [OFF]);
  root.say('local-only'); await root.pass(); await root.pass();
  assert.match(root.controller.journalReader().render(), /Summary revision 1/);
  assert.match(root.controller.chronicleStatus(), /^Chronicle upload: OFF \(project setting; new commits only\)\n/);
  assert.match(root.controller.chronicleStatus(), /Chronicle delivery: idle; pending: 0; stopped: 0; acknowledged: 0; paused\/other destinations: 0\nChronicle error: none\n/);
  assert.deepEqual([f.received.length, f.stored().enabled, root.controller.badge()], [0, true, 'idle']);
});

test('U3/U4: session ON under a global OFF queues and delivers; `/historian chronicle on|off` keep switching the global scope', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root');
  await root.controller.enableChronicle(false, null); await root.apply('session', [ON]);
  root.say('uploaded'); await root.pass(); await root.pass();
  await eventually(() => root.controller.chronicleStatus().includes('acknowledged: 1'));
  assert.match(root.controller.chronicleStatus(), /^Chronicle upload: ON \(session setting; new commits only\)\n/);
  assert.equal(f.received.length, 1); assert.equal(JSON.parse(f.received[0].files[0].content).episode.revision, 1);
  assert.doesNotMatch(JSON.stringify(f.received), /PRIVATE_SESSION_BODY|synthetic-secret/);
  assert.equal(f.stored().enabled, false, 'the global switch is as it was');
  await root.apply('session', [OFF]); await root.controller.enableChronicle(true, null);
  assert.deepEqual([f.stored().enabled, effective(root)], [true, [false, 'session']]);
  root.say('not-uploaded'); await root.pass(); await root.pass();
  assert.match(root.controller.journalReader().render(), /Summary revision 2/);
  assert.match(root.controller.chronicleStatus(), /^Chronicle upload: OFF \(session setting; new commits only\)\n/);
  assert.equal(f.received.length, 1);
});

test('U4: a session whose upload is off does not deliver what another session queued; switched on, it does', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root'), other = f.session('other');
  await root.apply('session', [ON]);
  // Held as by a delivering session: the summary is queued and this pass sends nothing.
  const release = acquireSessionLock(root.controller.directory, 'chronicle-uploader'); t.after(release);
  root.say('queued'); await root.pass(); await root.pass();
  assert.match(root.controller.chronicleStatus(), /Chronicle delivery: idle; pending: 1;/);
  await root.apply('session', [OFF]); release();
  for (let pass = 0; pass < 3; pass++) { await other.pass(); await root.pass(); }
  assert.match(other.controller.chronicleStatus(), /^Chronicle upload: OFF \(default; new commits only\)\nChronicle destination: \S+\nChronicle delivery: idle; pending: 1; stopped: 0; acknowledged: 0;/);
  assert.deepEqual([f.received.length, other.controller.statusSnapshot().chronicle.error, other.controller.badge()], [0, null, 'idle'], 'no session of the project has uploads on: the summary stays queued');
  await other.apply('session', [ON]);
  await eventually(() => other.controller.chronicleStatus().includes('acknowledged: 1'));
  assert.equal(f.received.length, 1);
});

test('U4: a session switch set to OFF between the upload pass and the admission of its request sends nothing', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root');
  await root.apply('session', [ON]);
  const release = acquireSessionLock(root.controller.directory, 'chronicle-uploader'); t.after(release);
  root.say('queued'); await root.pass(); await root.pass(); release();
  const next = JournalStore.prototype.nextChronicle; let switched = 0;
  t.mock.method(JournalStore.prototype, 'nextChronicle', function (...args) {
    const pending = next.apply(this, args);
    // The second read of the queue is the delivery's own, after the pass found uploads on.
    if (pending !== null && ++switched === 2) root.pi.appendEntry(UPLOAD_TYPE, { version: 1, sessionId: 'root', enabled: false });
    return pending;
  });
  await root.pass();
  await eventually(() => root.controller.chronicleStatus().includes('Chronicle delivery: idle'));
  assert.deepEqual([switched >= 2, f.received.length], [true, 0], 'OFF was recorded before the admission, so no request may start');
  assert.match(root.controller.chronicleStatus(), /pending: 1;/);
});

test('U3: a destination reconfigured under a session ON queues nothing and is `upload-binding-required` until uploads are switched on again in some scope', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root');
  await root.apply('session', [ON]);
  const { endpoint } = f.stored();
  await root.controller.configureChronicle(endpoint, f.token, null);
  assert.deepEqual([f.stored().tokenHash, f.stored().enabled, effective(root)], [null, false, [true, 'session']]);
  assert.match(root.controller.chronicleStatus(), /^Chronicle upload: ON \(session setting; new commits only\)\n(?:.*\n)*Chronicle error: upload-binding-required\n/);
  root.say('local-only'); await root.pass(); await root.pass();
  assert.match(root.controller.journalReader().render(), /Summary revision 1/);
  assert.match(root.controller.status(), /pending events: 0\n(?:.*\n)*Chronicle error: upload-binding-required\n(?:.*\n)*Error: none\n/);
  assert.deepEqual([f.received.length, root.controller.statusSnapshot().chronicle.error, root.controller.badge()], [0, 'upload-binding-required', 'attention']);
  await assert.rejects(root.controller.retryChronicle(null), /^Error: upload-binding-required$/);
  await root.apply('project', [ON]);
  assert.deepEqual([f.stored().tokenHash, root.controller.statusSnapshot().chronicle.error, effective(root)], [digest(TOKEN), null, [true, 'session']]);
  root.say('uploaded'); await root.pass(); await root.pass();
  await eventually(() => root.controller.chronicleStatus().includes('acknowledged: 1'));
  assert.equal(f.received.length, 1); assert.equal(JSON.parse(f.received[0].files[0].content).episode.revision, 2, 'the revision committed without a binding is not queued afterwards');
  assert.match(root.controller.chronicleStatus(), /Chronicle error: none\n/);
});

test('U6: an Apply of a capture setting with the switch saves the capture setting first; a failing upload record is reported with what was saved', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root'), append = root.pi.appendEntry;
  root.pi.appendEntry = (customType, data) => { if (customType === UPLOAD_TYPE) throw new Error('Synthetic journal failure'); append(customType, data); };
  await assert.rejects(root.apply('session', [ON, FOCUS]),
    /^Error: The other settings of this Apply were saved; Chronicle upload was not: Synthetic journal failure$/);
  assert.deepEqual([root.records(), root.controller.effective().focus, effective(root)], [[FOCUS_TYPE], FOCUS.value, [false, 'default']]);
  await assert.rejects(root.apply('session', [ON]), /^Error: Synthetic journal failure$/, 'alone, the switch fails as itself');
  root.pi.appendEntry = append;
  await root.apply('session', [ON, { key: 'focus', op: 'inherit' }]);
  assert.deepEqual([root.records(), effective(root)], [[FOCUS_TYPE, FOCUS_TYPE, UPLOAD_TYPE], [true, 'session']], 'the capture records precede the upload record');
});

test('review 1: a switch that a narrower one shadows leaves a delivery in flight alone, also the last attempt of its summary; the switch that decides ends it', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root');
  const real = performance.now.bind(performance); let skipped = 0;
  t.mock.method(performance, 'now', () => real() + skipped);
  const delivery = () => /\nChronicle delivery: ([^\n]*)\n/.exec(root.controller.chronicleStatus())[1];
  await root.apply('session', [ON]);
  f.statuses.push(503, 503, HOLD);
  root.say('queued'); await root.pass(); await root.pass();
  await eventually(() => f.received.length === 1 && delivery().startsWith('idle'));
  // Past the wait after a failed delivery.
  skipped += 11000; await root.pass();
  await eventually(() => f.received.length === 2 && delivery().startsWith('idle'));
  skipped += 11000; await root.pass();
  await eventually(() => f.received.length === 3);
  assert.match(delivery(), /^uploading; pending: 1;/, 'the third and last attempt is in flight');
  await root.controller.enableChronicle(false, null);
  await root.apply('project', [OFF]);
  await root.apply('global', [INHERIT]);
  assert.deepEqual([effective(root)[0], f.received.length], [true, 3]);
  assert.match(delivery(), /^uploading; pending: 1;/, 'none of the three decides for this session: its request continues');
  f.held.shift()();
  await eventually(() => delivery().startsWith('idle'));
  assert.equal(delivery(), 'idle; pending: 0; stopped: 0; acknowledged: 1; paused/other destinations: 0');
  assert.deepEqual([root.controller.statusSnapshot().chronicle.error, root.controller.badge()], [null, 'idle']);

  f.statuses.push(HOLD);
  root.say('queued-next'); await root.pass(); await root.pass();
  await eventually(() => f.received.length === 4);
  await root.apply('session', [OFF]);
  assert.equal(delivery(), 'idle; pending: 1; stopped: 0; acknowledged: 1; paused/other destinations: 0', 'the session switch decides: OFF ends the request');
  assert.notEqual(root.controller.badge(), 'attention', 'and its late result is no error of the session');
});

test('review 2: an ON whose session record cannot be appended stores no fingerprint, so a session that is on stays unbound', async t => {
  const f = await fixture(t); f.destination();
  const a = f.session('a'), b = f.session('b');
  await a.apply('session', [ON]);
  await a.controller.configureChronicle(f.stored().endpoint, f.token, null);
  const append = b.pi.appendEntry;
  b.pi.appendEntry = (customType, data) => { if (customType === UPLOAD_TYPE) throw new Error('Synthetic journal failure'); append(customType, data); };
  await assert.rejects(b.apply('session', [ON]), /^Error: Synthetic journal failure$/);
  assert.deepEqual([f.stored().tokenHash, b.records(), b.controller.statusSnapshot().chronicle.enabled], [null, [], false], 'the session that failed is not on and has bound nothing');
  a.say('local-only'); await a.pass(); await a.pass();
  assert.match(a.controller.journalReader().render(), /Summary revision 1/);
  assert.match(a.controller.chronicleStatus(), /Chronicle delivery: idle; pending: 0; stopped: 0; acknowledged: 0;.*\nChronicle error: upload-binding-required\n/);
  assert.equal(f.received.length, 0);
});

test('review 2: the fingerprint is stored last: when that fails the session is on without a binding, and the Apply says what was saved', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root');
  // The agent directory accepts no new file: the upload settings in it cannot be replaced, and stay readable.
  chmodSync(f.agentDir, 0o500);
  try {
    await assert.rejects(root.apply('session', [ON]),
      /^Error: The settings of this Apply were saved; the fingerprint of the token was not stored, switch Chronicle upload on again to store it: EACCES/);
  } finally { chmodSync(f.agentDir, 0o700); }
  await root.pass();
  assert.deepEqual([root.records(), f.stored().tokenHash, root.controller.statusSnapshot().chronicle.enabled, root.controller.statusSnapshot().chronicle.error],
    [[UPLOAD_TYPE], null, true, 'upload-binding-required']);
  await root.apply('session', [ON]);
  assert.deepEqual([root.records(), f.stored().tokenHash, root.controller.statusSnapshot().chronicle.error], [[UPLOAD_TYPE], digest(TOKEN), null], 'switched on again, it is bound');
});

test('review 3: `upload-binding-required` in the status follows the settings read for that status, in both directions, before the session\'s next pass', async t => {
  const f = await fixture(t); f.destination();
  const a = f.session('a'), b = f.session('b');
  await a.apply('session', [ON]);
  const shown = () => [a.controller.statusSnapshot().chronicle.error, /\nChronicle error: (\S+)\n/.exec(a.controller.status())[1], /\nChronicle error: (\S+)\n/.exec(a.controller.chronicleStatus())[1], a.controller.badge()];
  assert.deepEqual(shown(), [null, 'none', 'none', 'idle']);
  await b.controller.configureChronicle(f.stored().endpoint, f.token, null);
  assert.deepEqual(shown(), ['upload-binding-required', 'upload-binding-required', 'upload-binding-required', 'attention'], 'another session reconfigured the destination');
  await a.pass();
  assert.deepEqual(shown(), ['upload-binding-required', 'upload-binding-required', 'upload-binding-required', 'attention']);
  await b.apply('session', [ON]);
  assert.deepEqual(shown(), [null, 'none', 'none', 'idle'], 'another session bound the destination again');
});

test('review 5: with no scope setting the switch, OFF is the default, not a global setting, in the status text and the structured status', async t => {
  const f = await fixture(t); f.destination();
  const root = f.session('root');
  assert.deepEqual(effective(root), [false, 'default']);
  assert.match(root.controller.chronicleStatus(), /^Chronicle upload: OFF \(default; new commits only\)\n/);
  assert.match(root.controller.status(), /\nChronicle upload: OFF \(default; new commits only\)\n/);
  await root.apply('global', [OFF]);
  assert.deepEqual(effective(root), [false, 'global']);
  assert.match(root.controller.chronicleStatus(), /^Chronicle upload: OFF \(global setting; new commits only\)\n/);
  await root.apply('global', [INHERIT]);
  assert.deepEqual(effective(root), [false, 'default']);
});
