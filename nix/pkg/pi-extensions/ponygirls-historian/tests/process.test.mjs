import assert from 'node:assert/strict';
import test from 'node:test';
import { fork } from 'node:child_process';
import { once } from 'node:events';
import { mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { acquireSessionLock, JournalStore, LockHeld } from '../src/store.ts';
import { MAX_BATCH_EVENTS } from '../src/model.ts';
import { HistorianController } from '../src/controller.ts';
import { PreferenceStore } from '../src/preferences.ts';

function fixture(t) {
  const directory = mkdtempSync(join(tmpdir(), 'historian-process-'));
  const children = [];
  t.after(async () => {
    for (const child of children) if (child.exitCode === null && child.signalCode === null) {
      const exited = once(child, 'exit'); child.kill('SIGKILL'); await exited;
    }
    rmSync(directory, { recursive: true, force: true });
  });
  const spawn = (mode, owner) => {
    const child = fork(new URL('./fixtures/store-child.mjs', import.meta.url), [mode, directory, owner], { stdio: ['ignore', 'ignore', 'inherit', 'ipc'] });
    children.push(child);
    const ready = once(child, 'message').then(([value]) => value);
    const exited = once(child, 'exit');
    return { child, ready, exited };
  };
  return { directory, spawn };
}

test('per-session SQLite ownership excludes another process and is released by process death', { timeout: 15000 }, async t => {
  const { spawn } = fixture(t);
  const first = spawn('lock', 'root'); assert.deepEqual(await first.ready, { ready: true });
  const contender = spawn('lock', 'root'); assert.match((await contender.ready).error, /locked|owned/i);
  assert.equal((await contender.exited)[0], 1);
  const other = spawn('lock', 'other-root'); assert.deepEqual(await other.ready, { ready: true });
  first.child.kill('SIGKILL'); assert.equal((await first.exited)[1], 'SIGKILL');
  const replacement = spawn('lock', 'root'); assert.deepEqual(await replacement.ready, { ready: true });
  replacement.child.send('release'); other.child.send('release');
  assert.equal((await replacement.exited)[0], 0); assert.equal((await other.exited)[0], 0);
});

test('rejecting a local duplicate does not release the session lease to another process', { timeout: 15000 }, async t => {
  const { directory, spawn } = fixture(t);
  const release = acquireSessionLock(directory, 'root');
  try {
    assert.throws(() => acquireSessionLock(directory, 'root'), LockHeld);
    const contender = spawn('lock', 'root');
    const response = await contender.ready;
    assert.equal(response.held, true, JSON.stringify(response));
    assert.equal((await contender.exited)[0], 1);
  } finally { release(); }
});

test('two OS processes publish into one journal without losing revisions or projection updates', { timeout: 15000 }, async t => {
  const { directory, spawn } = fixture(t);
  const first = spawn('commit', 'first'); const second = spawn('commit', 'second');
  assert.deepEqual(await first.ready, { ready: true }); assert.deepEqual(await second.ready, { ready: true });
  const a = once(first.child, 'message'); const b = once(second.child, 'message');
  first.child.send('commit'); second.child.send('commit');
  assert.deepEqual((await a)[0], { committed: true }); assert.deepEqual((await b)[0], { committed: true });
  assert.equal((await first.exited)[0], 0); assert.equal((await second.exited)[0], 0);
  const store = new JournalStore(join(directory, 'journal.sqlite'), '/synthetic-project');
  try {
    assert.deepEqual(store.recent(10).map(r => r.owner).sort(), ['first', 'second']);
    assert.equal(store.batch('first', MAX_BATCH_EVENTS), null); assert.equal(store.batch('second', MAX_BATCH_EVENTS), null);
    const markdown = readFileSync(join(directory, 'journal.md'), 'utf8');
    assert.match(markdown, /first/); assert.match(markdown, /second/);
  } finally { store.close(); }
});

test('a session can start and publish while another holds a journal read snapshot', { timeout: 15000 }, async t => {
  const { directory, spawn } = fixture(t);
  const path = join(directory, 'journal.sqlite');
  new JournalStore(path, '/synthetic-project').close();
  const reader = new DatabaseSync(path, { readOnly: true });
  try {
    reader.exec('BEGIN');
    const count = () => reader.prepare('SELECT count(*) AS n FROM revisions').get().n;
    assert.equal(count(), 0);
    const writer = spawn('commit', 'publisher');
    assert.deepEqual(await writer.ready, { ready: true });
    writer.child.send('commit');
    assert.equal((await writer.exited)[0], 0);
    assert.equal(count(), 0);
    reader.exec('COMMIT');
    assert.equal(count(), 1);
    assert.match(readFileSync(join(directory, 'journal.md'), 'utf8'), /publisher/);
  } finally { reader.close(); }
});

test('a slow Markdown render neither blocks nor overwrites a newer publication, even after another coverage change', t => {
  const { directory } = fixture(t);
  const path = join(directory, 'journal.sqlite');
  const slow = new JournalStore(path, '/synthetic-project'); t.after(() => slow.close());
  const peer = new JournalStore(path, '/synthetic-project'); t.after(() => peer.close());
  slow.capture('first', true, [], [], ['initial gap']);
  const render = slow.render.bind(slow);
  t.mock.method(slow, 'render', () => {
    const stale = render();
    peer.capture('second', true, [], [], ['published gap']);
    peer.publishMarkdown();
    peer.capture('second', true, [], [], ['pending gap']);
    return stale;
  }, { times: 1 });
  const markdown = () => readFileSync(join(directory, 'journal.md'), 'utf8');
  slow.publishMarkdown();
  assert.match(markdown(), /published gap/);
  slow.publishMarkdown();
  assert.match(markdown(), /pending gap/);
  assert.equal(markdown(), peer.render());
  assert.deepEqual(readdirSync(directory).filter(name => name.endsWith('.tmp')), []);
});

test('controller cannot interrupt a live owner; process death leaves an unknown attempt and pending evidence', { timeout: 15000 }, async t => {
  const { directory, spawn } = fixture(t);
  const first = spawn('attempt', 'root'); assert.deepEqual(await first.ready, { ready: true });
  const other = spawn('attempt', 'other'); assert.deepEqual(await other.ready, { ready: true });
  const preferences = new PreferenceStore(join(directory, 'historian.json'));
  const header = {};
  const ctx = { cwd: directory, isProjectTrusted: () => false, sessionManager: { getSessionId: () => 'root', getHeader: () => header, getEntryCount: () => 0, getEntries: () => [] }, modelRegistry: { find: () => undefined }, ui: { notify() {} } };
  const controller = new HistorianController({ events: { emit() {} } }, preferences, ctx, () => {});
  t.after(() => controller.dispose()); await controller.reconcile();
  assert.match(controller.status(), /already owned/);
  const store = new JournalStore(join(controller.directory, 'journal.sqlite'), directory); t.after(() => store.close());
  assert.equal(store.attemptSummary('root').running, 1);
  first.child.kill('SIGKILL'); assert.equal((await first.exited)[1], 'SIGKILL');
  await controller.reconcile(); assert.match(controller.status(), /Error: none/);
  assert.equal(store.attemptSummary('root').interrupted, 1); assert.equal(store.pending('root'), 1);
  assert.equal(store.attempts('root', 1)[0].durationMs, null);
  assert.equal(store.attemptSummary('other').running, 1, 'another live root is untouched');
  other.child.send('release'); assert.equal((await other.exited)[0], 0);
});

test('captured pending evidence survives an owner process dying before publication', { timeout: 15000 }, async t => {
  const { directory, spawn } = fixture(t);
  const first = spawn('commit', 'pending'); assert.deepEqual(await first.ready, { ready: true });
  first.child.kill('SIGKILL'); await first.exited;
  const store = new JournalStore(join(directory, 'journal.sqlite'), '/synthetic-project');
  try { assert.equal(store.batch('pending', MAX_BATCH_EVENTS).evidence.length, 1); assert.deepEqual(store.recent(10), []); }
  finally { store.close(); }
});
