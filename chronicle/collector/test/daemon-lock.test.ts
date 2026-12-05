import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawn, spawnSync, type ChildProcess } from 'node:child_process';
import { once } from 'node:events';
import { DAEMON_LOCK_WAIT_MS, DaemonLock, SqliteSpool } from '../src/spool.ts';

const cli = fileURLToPath(new URL('../src/cli.js', import.meta.url));
/** How long the reader keeps its read transaction after it is told to end it. */
const READER_HOLD_MS = 500;
/** The wait given to the lock that must outlast the reader: its release may come this much late on a loaded host. */
const PATIENT_WAIT_MS = 10_000;
const READER_START_MS = 10_000;
/** A process that holds a read transaction on the lock database, as a command that asks whether the lock is held does for
 * an instant: it writes `held`, and `READER_HOLD_MS` after a line on its stdin it ends the transaction. */
const READER = `
  import { DatabaseSync } from 'node:sqlite';
  const database = new DatabaseSync(process.argv[1], { readOnly: true });
  database.exec('BEGIN'); database.prepare('SELECT count(*) FROM sqlite_master').get();
  process.stdout.write('held\\n');
  process.stdin.once('data', () => setTimeout(() => { database.exec('COMMIT'); database.close(); process.exit(0); }, ${READER_HOLD_MS}));
`;
async function reader(state: string): Promise<ChildProcess> {
  const child = spawn(process.execPath, ['--input-type=module', '-e', READER, join(state, 'daemon-lock.sqlite')], { stdio: ['pipe', 'pipe', 'inherit'] });
  assert.ok(child.stdout !== null);
  let timer: NodeJS.Timeout | undefined;
  try { await Promise.race([once(child.stdout, 'data'), new Promise<never>((_resolve, reject) => { timer = setTimeout(() => reject(new Error('the reader never held the lock database')), READER_START_MS); })]); }
  finally { clearTimeout(timer); }
  return child;
}
async function reap(child: ChildProcess): Promise<void> {
  if (child.exitCode !== null || child.signalCode !== null) return;
  const exited = once(child, 'exit'); child.kill('SIGKILL'); await exited;
}
function fixture(): { dir: string; state: string; config: string } {
  const dir = mkdtempSync(join(tmpdir(), 'chronicle-daemon-lock-'));
  const state = join(dir, 'state'), config = join(dir, 'collector.json');
  writeFileSync(config, JSON.stringify({ enabled: true, endpoint: 'http://127.0.0.1:9', tokenFile: join(dir, 'missing-token'), stateDir: state, discoverNative: false, discoverYolo: false }));
  new DaemonLock(state).close();
  return { dir, state, config };
}

// Real time: a lock of a database cannot be driven by a controlled clock.
test('DaemonLock waits for a reader of the lock database that ends within its wait, and takes the lock', async () => {
  const { dir, state } = fixture();
  const child = await reader(state);
  try {
    // Without a wait, the reader's instant is a running collector.
    assert.throws(() => new DaemonLock(state, 0), /collector-already-running/);
    assert.ok(child.stdin !== null); child.stdin.write('end\n');
    const lock = new DaemonLock(state, PATIENT_WAIT_MS);
    try { assert.throws(() => new DaemonLock(state, 0), /collector-already-running/); } finally { lock.close(); }
  } finally { await reap(child); rmSync(dir, { recursive: true }); }
});

test('DaemonLock reports a running collector after its wait of 250 ms when the lock database stays held', async () => {
  const { dir, state } = fixture();
  const child = await reader(state);
  try {
    assert.equal(DAEMON_LOCK_WAIT_MS, 250);
    const started = performance.now();
    assert.throws(() => new DaemonLock(state), /collector-already-running/);
    const ms = performance.now() - started;
    assert.ok(ms >= DAEMON_LOCK_WAIT_MS, `gave up after ${ms} ms, before its wait of ${DAEMON_LOCK_WAIT_MS} ms`);
  } finally { await reap(child); rmSync(dir, { recursive: true }); }
});

/** As in spool-wait.test.ts: at each close of a database, the process writes the wait SQLite holds for that connection. */
const REPORT_BUSY_TIMEOUT = 'data:text/javascript,' + encodeURIComponent(`
  import { DatabaseSync } from 'node:sqlite';
  import { basename } from 'node:path';
  const close = DatabaseSync.prototype.close;
  DatabaseSync.prototype.close = function () {
    const database = basename(this.prepare('PRAGMA database_list').get().file);
    process.stderr.write(JSON.stringify({ database, busyTimeout: this.prepare('PRAGMA busy_timeout').get().timeout }) + '\\n');
    return close.call(this);
  };
`);
test('DaemonLock is taken by --once with the wait of 250 ms', () => {
  const { dir, state, config } = fixture();
  try {
    // A paused cycle reads no credentials and sends nothing.
    const spool = new SqliteSpool(state); try { spool.setPaused(true); } finally { spool.close(); }
    const result = spawnSync(process.execPath, ['--import', REPORT_BUSY_TIMEOUT, cli, '--config', config, '--once'], { encoding: 'utf8', cwd: dir });
    assert.equal(result.status, 0, result.stderr);
    assert.deepEqual(result.stderr.split('\n').filter(line => line.startsWith('{')).map(line => JSON.parse(line) as unknown),
      [{ database: 'spool.sqlite', busyTimeout: 10_000 }, { database: 'daemon-lock.sqlite', busyTimeout: DAEMON_LOCK_WAIT_MS }]);
  } finally { rmSync(dir, { recursive: true }); }
});
