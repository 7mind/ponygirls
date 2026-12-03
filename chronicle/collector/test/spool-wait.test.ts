import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { DatabaseSync } from 'node:sqlite';
import { CollectorError } from '../src/domain.ts';
import { spoolBusy, SqliteSpool, SqliteStorage } from '../src/spool.ts';

const cli = fileURLToPath(new URL('../src/cli.js', import.meta.url));

/** A directory with an enabled configuration and the initialised spool it names. */
function fixture(): { dir: string; state: string; config: string; spoolFile: string } {
  const dir = mkdtempSync(join(tmpdir(), 'chronicle-spool-wait-'));
  const state = join(dir, 'state'), config = join(dir, 'collector.json');
  writeFileSync(config, JSON.stringify({ enabled: true, endpoint: 'http://127.0.0.1:9', tokenFile: join(dir, 'missing-token'), stateDir: state, discoverNative: false, discoverYolo: false }));
  new SqliteSpool(state).close();
  return { dir, state, config, spoolFile: join(state, 'spool.sqlite') };
}
interface Ended { status: number | null; stdout: string; stderr: string; ms: number }
/** One command of the CLI as a process of its own: how it ended, what it printed, and how long it ran. */
async function command(config: string, cwd: string, args: string[], nodeOptions: string[] = []): Promise<Ended> {
  const started = performance.now();
  const child = spawn(process.execPath, [...nodeOptions, cli, '--config', config, ...args], { cwd, stdio: ['ignore', 'pipe', 'pipe'] });
  let stdout = '', stderr = '';
  child.stdout.on('data', (data: Buffer) => { stdout += data.toString(); });
  child.stderr.on('data', (data: Buffer) => { stderr += data.toString(); });
  const [status] = await once(child, 'close') as [number | null];
  return { status, stdout, stderr, ms: Math.floor(performance.now() - started) };
}
const controlsOf = (state: string): unknown => { const spool = new SqliteSpool(state); try { return spool.controls(); } finally { spool.close(); } };

// Real time: a command has no way to shorten its wait, so these two hold a lock on the spool for as long as they say.
test('SpoolWait a control command waits for a spool whose write lock another connection holds for 2.5 s, and succeeds', async () => {
  const { dir, state, config, spoolFile } = fixture();
  const holder = new DatabaseSync(spoolFile);
  try {
    let released = false;
    holder.exec('BEGIN IMMEDIATE');
    const release = setTimeout(() => { released = true; holder.exec('ROLLBACK'); }, 2_500);
    let ended: Ended;
    try { ended = await command(config, dir, ['--exclude', join(dir, 'project')]); }
    finally { clearTimeout(release); if (!released) holder.exec('ROLLBACK'); }
    assert.deepEqual({ status: ended.status, stderr: ended.stderr }, { status: 0, stderr: '' }, `the command ended after ${ended.ms} ms`);
    assert.equal(released, true, `the command ended after ${ended.ms} ms, while the lock was held`);
    assert.deepEqual(controlsOf(state), { paused: false, exclusions: [join(dir, 'project')] });
  } finally { holder.close(); rmSync(dir, { recursive: true }); }
});

test('SpoolWait a command whose spool stays locked gives up after its wait of 10 s with spool-busy and exit 1, whichever way it opens the spool', async () => {
  const { dir, state, config, spoolFile } = fixture();
  const holder = new DatabaseSync(spoolFile);
  try {
    // Held until both commands have ended: --exclude opens the spool creating, the dry run of --clear-policy-tombstones read-only.
    holder.exec('BEGIN EXCLUSIVE');
    let ended: Ended[];
    try { ended = await Promise.all([command(config, dir, ['--exclude', join(dir, 'project')]), command(config, dir, ['--clear-policy-tombstones'])]); }
    finally { holder.exec('ROLLBACK'); }
    for (const { status, stdout, stderr, ms } of ended) {
      assert.deepEqual({ status, stdout, stderr }, { status: 1, stdout: '', stderr: '{"code":"spool-busy"}\n' }, `the command ended after ${ms} ms`);
      assert.ok(ms >= 10_000, `the command gave up after ${ms} ms, before its wait of 10,000 ms`);
    }
    assert.deepEqual(controlsOf(state), { paused: false, exclusions: [] });
  } finally { holder.close(); rmSync(dir, { recursive: true }); }
});

test('SpoolWait a failure of SQLite other than a lock that outlasted the wait stays collector-failed', async () => {
  const { dir, state, config, spoolFile } = fixture();
  try {
    writeFileSync(spoolFile, 'not a database '.repeat(100));
    const { status, stdout, stderr } = await command(config, dir, ['--exclusions']);
    assert.deepEqual({ status, stdout, stderr }, { status: 1, stdout: '', stderr: '{"code":"collector-failed"}\n' });
    // SQLITE_NOTADB (26), as the storage lets it through.
    assert.throws(() => new SqliteSpool(state), (error: unknown) => error instanceof Error && 'errcode' in error && error.errcode === 26 && !spoolBusy(error));
  } finally { rmSync(dir, { recursive: true }); }
});

/** A module a command under test loads first: at each close of a database, the process writes to stderr the wait that
 * SQLite holds for that connection. */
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
test('SpoolWait the commands open the spool with a wait of 10,000 ms, creating and read-only', async () => {
  const { dir, config } = fixture();
  try {
    // --exclusions opens the spool creating, the dry run of --clear-policy-tombstones read-only.
    for (const args of [['--exclusions'], ['--clear-policy-tombstones']]) {
      const { status, stderr } = await command(config, dir, args, ['--import', REPORT_BUSY_TIMEOUT]);
      assert.deepEqual({ status, stderr }, { status: 0, stderr: '{"database":"spool.sqlite","busyTimeout":10000}\n' }, args.join(' '));
    }
  } finally { rmSync(dir, { recursive: true }); }
});

// A short wait, given through the constructor parameter: everything else is what a command runs.
test("SpoolWait a statement of a spool that stays locked gives up with SQLite's busy error, not before its wait, and changes nothing", () => {
  const WAIT_MS = 100;
  const { dir, state, spoolFile } = fixture();
  const spool = new SqliteSpool(state, WAIT_MS), other = new DatabaseSync(spoolFile);
  const givesUp = (statement: string, operation: () => unknown): void => {
    const started = performance.now(); let error: unknown;
    try { operation(); assert.fail(`${statement}: did not give up`); } catch (thrown) { error = thrown; }
    const ms = performance.now() - started;
    // SQLite's own error, as the command line's last handler reads it.
    assert.ok(error instanceof Error && !(error instanceof CollectorError) && spoolBusy(error), `${statement}: ${String(error)}`);
    assert.deepEqual({ code: 'code' in error && error.code, errcode: 'errcode' in error && error.errcode }, { code: 'ERR_SQLITE_ERROR', errcode: 5 }, statement);
    assert.ok(ms >= WAIT_MS, `${statement}: gave up after ${ms} ms, before its wait of ${WAIT_MS} ms`);
  };
  const whileOther = (holds: () => void, run: () => void): void => { holds(); try { run(); } finally { other.exec('ROLLBACK'); } };
  try {
    whileOther(() => other.exec('BEGIN IMMEDIATE'), () => {
      givesUp('BEGIN IMMEDIATE of a mutation', () => spool.exclude(join(dir, 'project')));
      givesUp('a write outside a transaction', () => spool.diagnostic({ rootId: 'root', pathId: 'path', code: 'code' }));
      givesUp('the creating open, BEGIN IMMEDIATE for its namespace', () => new SqliteSpool(state, WAIT_MS));
    });
    whileOther(() => other.exec('BEGIN EXCLUSIVE'), () => {
      givesUp('a read in a read transaction', () => spool.controls());
      givesUp('a read outside a transaction', () => spool.head('source'));
      givesUp('the creating open, its pragmas', () => new SqliteSpool(state, WAIT_MS));
      const readOnly = new SqliteStorage(state, 'read-only', WAIT_MS);
      try { givesUp('the read-only open, its first read', () => readOnly.initialized()); } finally { readOnly.close(); }
    });
    whileOther(() => { other.exec('BEGIN'); other.prepare('SELECT count(*) FROM kv').get(); }, () => {
      givesUp('COMMIT of a mutation', () => spool.setPaused(true));
    });
    assert.deepEqual(spool.controls(), { paused: false, exclusions: [] }); assert.deepEqual(spool.diagnostics(), []);
    // First use: the spool file has no table yet and another connection holds its write lock.
    const fresh = join(dir, 'fresh'); mkdirSync(fresh);
    const first = new DatabaseSync(join(fresh, 'spool.sqlite'));
    try {
      first.exec('BEGIN IMMEDIATE');
      givesUp('the creating open at first use, CREATE TABLE', () => new SqliteSpool(fresh, WAIT_MS));
    } finally { first.close(); }
  } finally { other.close(); spool.close(); rmSync(dir, { recursive: true }); }
});
