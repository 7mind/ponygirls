import assert from 'node:assert/strict';
import test from 'node:test';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync, unlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { HistorianController } from '../src/controller.ts';
import { HistorianWorker } from '../src/worker.ts';
import { PreferenceStore, DEFAULT_FOCUS } from '../src/preferences.ts';
import { ChroniclePreferences } from '../src/chronicle-preferences.ts';
import { JournalStore, acquireSessionLock } from '../src/store.ts';
import { digest } from '../src/evidence.ts';
import extension from '../index.ts';

/** In `statuses`: the server leaves that request unanswered, so the delivery stays in flight. */
const HOLD = 'hold';
async function fixture(t) {
  const directory = mkdtempSync(join(tmpdir(), 'historian-controller-upload-'));
  const preferences = new PreferenceStore(join(directory, 'historian.json'));
  const model = { provider: 'fixture', id: 'scripted', thinking: 'off' };
  preferences.write({ enabled: true, model, focus: DEFAULT_FOCUS });
  const entries = [], header = {}, received = [], notices = [], statuses = [];
  const ctx = { cwd: directory, isProjectTrusted: () => false, sessionManager: { getSessionId: () => 'root', getHeader: () => header, getEntryCount: () => entries.length, getEntries: () => entries }, modelRegistry: {}, ui: { notify(value) { notices.push(value); } } };
  const pi = { events: { emit() {} }, appendEntry() {} };
  const controller = new HistorianController(pi, preferences, ctx, () => {});
  const server = createServer(async (req, res) => {
    let payload = ''; for await (const chunk of req) payload += chunk;
    const parsed = JSON.parse(payload); received.push(parsed);
    const status = statuses.shift();
    if (status === HOLD) return;
    if (status !== undefined) { res.statusCode = status; res.end(); return; }
    res.end(JSON.stringify({ requestId: parsed.requestId, revision: parsed.expectedRevision + 1, sessionId: '00000000-0000-4000-8000-000000000001', jobId: '00000000-0000-4000-8000-000000000002' }));
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  t.after(async () => { await controller.dispose(); await new Promise(resolve => { server.closeAllConnections(); server.close(resolve); }); rmSync(directory, { recursive: true, force: true }); });
  const token = join(directory, 'token'); writeFileSync(token, 'synthetic-secret-'.repeat(4), { mode: 0o600 });
  await controller.configureChronicle(`http://127.0.0.1:${server.address().port}`, token, null);
  t.mock.method(HistorianWorker.prototype, 'run', async (batch, recent) => ({
    proposals: [{ episodeId: recent.length === 0 ? null : recent[0].episodeId, expectedRevision: recent.length === 0 ? 0 : recent[0].revision,
      title: 'Synthetic discovery', kind: 'discovery', status: 'ongoing', claims: [{ section: 'observation', basis: 'reported', text: `Summary revision ${recent.length === 0 ? 1 : recent[0].revision + 1}`, evidence: [batch.evidence[0].ref] }] }],
    metrics: { responseChars: 200, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v2', usage: null },
  }));
  async function publish(id) {
    entries.push({ type: 'message', id, parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: 'PRIVATE_SESSION_BODY', timestamp: 1 } });
    await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
    assert.match(controller.status(), /pending events: 0/);
  }
  /** A controller of another Pi session of the same project and agent directory. */
  const session = id => {
    const other = new HistorianController(pi, preferences, { ...ctx, sessionManager: { getSessionId: () => id, getHeader: () => ({}), getEntryCount: () => 0, getEntries: () => [] } }, () => {});
    t.after(() => other.dispose()); return other;
  };
  return { controller, preferences, token, received, publish, directory, notices, statuses, session };
}
async function eventually(check) {
  const deadline = performance.now() + 3000;
  while (!check()) { if (performance.now() > deadline) assert.fail('Observable upload postcondition did not complete'); await new Promise(resolve => setTimeout(resolve, 10)); }
}

test('controller uploads only commits made while explicitly enabled; first remote CAS does not equal local revision', async t => {
  const { controller, received, publish } = await fixture(t);
  await publish('old'); assert.match(controller.journalReader().render(), /Summary revision 1/);
  await controller.enableChronicle(true, null); await controller.reconcile();
  assert.equal(received.length, 0, 'enable must not enumerate old revisions');
  await publish('new'); await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('acknowledged: 1'));
  assert.equal(received.length, 1); assert.equal(received[0].expectedRevision, 0);
  assert.equal(JSON.parse(received[0].files[0].content).episode.revision, 2);
  assert.doesNotMatch(JSON.stringify(received), /PRIVATE_SESSION_BODY|synthetic-secret/);
  await controller.enableChronicle(false, null); await publish('off'); await controller.reconcile();
  assert.equal(received.length, 1); assert.match(controller.journalReader().render(), /Summary revision 3/);
  assert.match(controller.chronicleStatus(), /acknowledged: 1/, 'OFF must not erase the observable receipt count for the configured binding');
});

test('credential disappearance does not prevent new canonical summaries or lose their durable upload eligibility', async t => {
  const { controller, token, publish, received } = await fixture(t);
  await controller.enableChronicle(true, null); unlinkSync(token);
  await publish('first'); await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('token-file-unavailable'));
  await publish('second');
  assert.match(controller.journalReader().render(), /Summary revision 2/);
  assert.match(controller.chronicleStatus(), /pending: 2/);
  assert.equal(received.length, 0); assert.match(controller.status(), /Error: none/);
});

test('a retry while uploads are off is refused as `upload-off` and sends nothing', async t => {
  const { controller, publish, received } = await fixture(t);
  await publish('local');
  await assert.rejects(controller.retryChronicle(null), /^Error: upload-off$/);
  assert.equal(controller.chronicleConfiguration().enabled, false); assert.equal(received.length, 0);
});

test('a displayed destination that was replaced meanwhile cannot be enabled', async t => {
  const { controller, token } = await fixture(t);
  const displayed = controller.chronicleConfiguration();
  await controller.configureChronicle('https://replacement.example', token, null);
  await assert.rejects(() => controller.enableChronicle(true, displayed), /settings changed/);
  assert.equal(controller.chronicleConfiguration().enabled, false);
});

test('OFF between reconciliation and delivery prevents a new upload admission', async t => {
  const { controller, publish, received, directory } = await fixture(t);
  await controller.enableChronicle(true, null); await publish('queued');
  assert.equal(received.length, 0);
  const preferences = new ChroniclePreferences(join(directory, 'historian-chronicle.json'));
  const next = JournalStore.prototype.nextChronicle; let changed = false;
  t.mock.method(JournalStore.prototype, 'nextChronicle', function (...args) {
    const pending = next.apply(this, args);
    if (pending !== null && !changed) { changed = true; preferences.update(current => ({ ...current, enabled: false })); }
    return pending;
  });
  await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('Chronicle delivery: idle'));
  assert.equal(changed, true); assert.equal(received.length, 0, 'OFF completed before admission, so no HTTP request may start');
  assert.match(controller.chronicleStatus(), /pending: 1/);
});

test('invalid upload settings deny export without discarding local summaries or consuming model retries', async t => {
  const { controller, publish, directory, received } = await fixture(t);
  writeFileSync(join(directory, 'historian-chronicle.json'), '{');
  await publish('local-with-invalid-upload');
  assert.match(controller.journalReader().render(), /Summary revision 1/);
  assert.match(controller.status(), /failed attempts in a row: 0\n/);
  assert.match(controller.chronicleStatus(), /unavailable/); assert.equal(received.length, 0);
});

test('empty local publication does not report a nonexistent summary when upload settings are invalid', async t => {
  const { controller, publish, directory, notices } = await fixture(t);
  t.mock.method(HistorianWorker.prototype, 'run', async () => ({ proposals: [], metrics: { responseChars: 2, usage: null }, meta: { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v2', usage: null } }));
  writeFileSync(join(directory, 'historian-chronicle.json'), '{');
  await publish('mechanical');
  assert.doesNotMatch(controller.journalReader().render(), /Summary revision/);
  assert.doesNotMatch(notices.join('\n'), /summar(?:y|ies) saved locally|revisions? (?:was|were) not queued/);
});

test('a failed Chronicle settings read is reported; `project on` is not a command', async t => {
  const directory = mkdtempSync(join(tmpdir(), 'historian-dialog-upload-'));
  const previous = process.env.PI_CODING_AGENT_DIR; process.env.PI_CODING_AGENT_DIR = directory;
  const handlers = new Map(), header = {}, notices = []; let command;
  const pi = { registerCommand(_name, spec) { command = spec; }, registerTool() {}, on(name, handler) { handlers.set(name, handler); }, events: { emit() {}, on: () => () => {} }, appendEntry() {} };
  extension(pi);
  const ctx = { cwd: directory, mode: 'tui', hasUI: true, isProjectTrusted: () => false,
    sessionManager: { getSessionId: () => 'dialog-root', getHeader: () => header, getEntryCount: () => 0, getEntries: () => [] }, modelRegistry: {}, ui: { notify(value) { notices.push(value); }, setWidget() {} } };
  t.after(async () => { await handlers.get('session_shutdown')(); if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous; rmSync(directory, { recursive: true, force: true }); });
  await handlers.get('session_start')({}, ctx);
  writeFileSync(join(directory, 'historian-chronicle.json'), '{');
  await command.handler('chronicle settings', ctx);
  assert.match(notices.at(-1), /^Historian: Error: Invalid Historian Chronicle preferences/);
  await command.handler('project on', ctx);
  assert.match(notices.at(-1), /^Historian: Error: Usage: \/historian on\|off\|inherit\|/);
  assert.equal(notices.length, 2);
});

test('`Enable uploads` in the Chronicle settings dialog switches uploads on and asks nothing more', async t => {
  const directory = mkdtempSync(join(tmpdir(), 'historian-dialog-enable-'));
  const previous = process.env.PI_CODING_AGENT_DIR; process.env.PI_CODING_AGENT_DIR = directory;
  const handlers = new Map(), header = {}, notices = [], asked = []; let command;
  extension({ registerCommand(_name, spec) { command = spec; }, registerTool() {}, on(name, handler) { handlers.set(name, handler); }, events: { emit() {}, on: () => () => {} }, appendEntry() {} });
  const unexpected = kind => () => { throw new Error(`Unexpected ${kind}`); };
  const ctx = { cwd: directory, mode: 'tui', hasUI: true, isProjectTrusted: () => false,
    sessionManager: { getSessionId: () => 'dialog-root', getHeader: () => header, getEntryCount: () => 0, getEntries: () => [] }, modelRegistry: {},
    ui: { notify(value) { notices.push(value); }, setWidget() {}, async select(title, options) { asked.push({ title, options }); return 'Enable uploads'; }, custom: unexpected('pane'), input: unexpected('input'), confirm: unexpected('confirmation') } };
  t.after(async () => { await handlers.get('session_shutdown')(); if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous; rmSync(directory, { recursive: true, force: true }); });
  const token = join(directory, 'token'); writeFileSync(token, 'synthetic-secret-'.repeat(4), { mode: 0o600 });
  const preferences = new ChroniclePreferences(join(directory, 'historian-chronicle.json'));
  preferences.update(() => ({ enabled: false, endpoint: 'https://chronicle.example', tokenFile: token, collectorNamespace: 'fixture', tokenHash: null }));
  await handlers.get('session_start')({}, ctx);
  await command.handler('chronicle settings', ctx);
  assert.deepEqual(asked, [{ title: 'Chronicle upload — private global settings', options: ['Cancel', 'Configure destination (saves OFF)', 'Enable uploads', 'Retry stopped uploads'] }]);
  assert.deepEqual([preferences.read().enabled, /^[a-f0-9]{64}$/.test(preferences.read().tokenHash)], [true, true]);
  assert.equal(notices.length, 1); assert.match(notices[0], /^Chronicle upload: ON /);
});

test('ordinary Historian capture ON does not enable Chronicle upload or read an unconfigured token', async t => {
  const { controller, publish, token, received } = await fixture(t);
  unlinkSync(token); await publish('local'); await controller.reconcile();
  assert.equal(controller.chronicleConfiguration().enabled, false);
  assert.match(controller.chronicleStatus(), /Chronicle upload: OFF/);
  assert.equal(received.length, 0); assert.match(controller.journalReader().render(), /Summary revision 1/);
});

test('an uploader lock held by another session is not an upload error; the summary is delivered once the lock is free', async t => {
  const { controller, publish, received } = await fixture(t);
  await controller.enableChronicle(true, null);
  const release = acquireSessionLock(controller.directory, 'chronicle-uploader'); t.after(release);
  await publish('queued'); await controller.reconcile();
  assert.match(controller.chronicleStatus(), /Chronicle delivery: idle; pending: 1;/);
  assert.match(controller.chronicleStatus(), /Chronicle error: none/);
  assert.equal(controller.statusSnapshot().chronicle.error, null);
  assert.notEqual(controller.badge(), 'attention');
  assert.equal(received.length, 0, 'the holder of the lock delivers, not this session');
  release(); await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('acknowledged: 1'));
  assert.equal(received.length, 1); assert.match(controller.chronicleStatus(), /Chronicle error: none/);
});

test('the error of a failed delivery ends when another session of the project delivers the summary', async t => {
  const { controller, publish, received, statuses, session } = await fixture(t);
  await controller.enableChronicle(true, null);
  statuses.push(503); await publish('queued'); await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('Chronicle error: http-503'));
  assert.equal(controller.badge(), 'attention');
  const other = session('other'); await other.reconcile();
  await eventually(() => other.chronicleStatus().includes('acknowledged: 1'));
  assert.equal(received.length, 2);
  await controller.reconcile();
  assert.match(controller.chronicleStatus(), /Chronicle delivery: idle; pending: 0; stopped: 0; acknowledged: 1;/);
  assert.match(controller.chronicleStatus(), /Chronicle error: none/);
  assert.equal(controller.statusSnapshot().chronicle.error, null);
  assert.notEqual(controller.badge(), 'attention');
});

test('the error of a failed delivery ends when uploads are switched off; the queued summary keeps its own error', async t => {
  const { controller, publish, statuses, directory, received } = await fixture(t);
  await controller.enableChronicle(true, null);
  statuses.push(503); await publish('queued'); await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('Chronicle error: http-503'));
  await controller.reconcile(); await new Promise(resolve => setImmediate(resolve));
  assert.equal(received.length, 1, 'the wait after a failed delivery holds while the summary is still queued');
  assert.equal(controller.badge(), 'attention');
  new ChroniclePreferences(join(directory, 'historian-chronicle.json')).update(current => ({ ...current, enabled: false }));
  await controller.reconcile();
  assert.match(controller.chronicleStatus(), /Chronicle upload: OFF/);
  assert.notEqual(controller.badge(), 'attention');
  assert.match(controller.chronicleStatus(), /pending: 1;.*\nChronicle error: http-503\n/, 'the store still reports the error of the summary that waits');
});

test('unreadable upload settings are an upload error only until they can be read again', async t => {
  const { controller, directory } = await fixture(t);
  await controller.enableChronicle(true, null);
  const path = join(directory, 'historian-chronicle.json'), saved = readFileSync(path, 'utf8');
  writeFileSync(path, '{'); await controller.reconcile();
  assert.equal(controller.badge(), 'attention');
  writeFileSync(path, saved); await controller.reconcile();
  assert.match(controller.chronicleStatus(), /Chronicle error: none/);
  assert.notEqual(controller.badge(), 'attention');
});

test('a journal store that fails inside the upload pass is reported as storage, not as settings', async t => {
  const { controller, publish, received } = await fixture(t);
  await controller.enableChronicle(true, null); await publish('queued');
  const failing = t.mock.method(JournalStore.prototype, 'nextChronicle', () => { throw new Error('Synthetic storage failure'); });
  await controller.reconcile();
  assert.match(controller.chronicleStatus(), /Chronicle error: upload-storage-unavailable/);
  assert.equal(controller.badge(), 'attention'); assert.equal(received.length, 0);
  failing.mock.restore(); await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('acknowledged: 1'));
  assert.match(controller.chronicleStatus(), /Chronicle error: none/);
});

test('an uploader lock that cannot be taken for another reason than its holder is reported as a lock failure', async t => {
  const { controller, publish, received } = await fixture(t);
  await controller.enableChronicle(true, null);
  const lock = join(controller.directory, `session-${digest('chronicle-uploader')}.lock.sqlite`);
  mkdirSync(controller.directory, { recursive: true }); writeFileSync(lock, 'not a SQLite database', { mode: 0o600 });
  await publish('queued'); await controller.reconcile();
  assert.match(controller.chronicleStatus(), /Chronicle error: uploader-lock-unavailable/);
  assert.equal(controller.badge(), 'attention'); assert.equal(received.length, 0);
  unlinkSync(lock); await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('acknowledged: 1'));
  assert.match(controller.chronicleStatus(), /Chronicle error: none/);
});

test('the late result of a delivery that the pass aborted is not this session\'s upload error and sets no wait', async t => {
  const { controller, publish, received, statuses, directory } = await fixture(t);
  const settings = new ChroniclePreferences(join(directory, 'historian-chronicle.json'));
  await controller.enableChronicle(true, null);
  statuses.push(HOLD); await publish('queued'); await controller.reconcile();
  await eventually(() => received.length === 1);
  assert.match(controller.chronicleStatus(), /Chronicle delivery: uploading/);
  // The pass that publish() scheduled 100 ms ahead has run by now; the next one is ten seconds away.
  await new Promise(resolve => setTimeout(resolve, 150));
  settings.update(current => ({ ...current, enabled: false })); await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('Chronicle delivery: idle'));
  assert.notEqual(controller.badge(), 'attention', 'the aborted request settled after the pass had cleared the error');
  assert.match(controller.chronicleStatus(), /pending: 1;.*\nChronicle error: network-failed\n/, 'the store keeps what it recorded for the summary');
  settings.update(current => ({ ...current, enabled: true })); await controller.reconcile();
  await eventually(() => controller.chronicleStatus().includes('acknowledged: 1'));
  assert.equal(received.length, 2);
});
