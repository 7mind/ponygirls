import { test } from 'node:test';
import assert from 'node:assert/strict';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readdirSync, realpathSync, rmSync, statSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawn, type ChildProcess } from 'node:child_process';
import { once } from 'node:events';
import { randomUUID } from 'node:crypto';
import { DatabaseSync } from 'node:sqlite';
import { hash } from '../src/domain.ts';
import { DaemonLock, SqliteSpool, SUMMARY_BUSY_TIMEOUT_MS, type Pending } from '../src/spool.ts';
import { formatCollectorSummary, type CollectorStatus, type CollectorSummary } from '../src/status.ts';
import { FakeChronicle } from './fake-server.ts';

const cli = fileURLToPath(new URL('../src/cli.js', import.meta.url));
const KEYS = ['daemon', 'controls', 'path', 'uploadProtocol', 'server', 'lastRun', 'queue', 'diagnostics', 'reporting'];
const READY_WAIT_MS = 10_000;
/** The other commands' wait for a lock of the spool (spool-wait.test.ts pins it). */
const COMMAND_WAIT_MS = 10_000;

interface Ended { status: number | null; stdout: string; stderr: string; ms: number }
/** One command of the CLI as a process of its own. */
async function command(config: string, cwd: string, args: string[], nodeOptions: string[] = []): Promise<Ended> {
  const started = performance.now();
  const child = spawn(process.execPath, [...nodeOptions, cli, '--config', config, ...args], { cwd, stdio: ['ignore', 'pipe', 'pipe'] });
  let stdout = '', stderr = '';
  child.stdout.on('data', (data: Buffer) => { stdout += data.toString(); });
  child.stderr.on('data', (data: Buffer) => { stderr += data.toString(); });
  const [status] = await once(child, 'close') as [number | null];
  return { status, stdout, stderr, ms: Math.floor(performance.now() - started) };
}
async function answer(config: string, cwd: string, ...args: string[]): Promise<string> {
  const { status, stdout, stderr } = await command(config, cwd, args);
  assert.deepEqual({ status, stderr }, { status: 0, stderr: '' }, args.join(' ')); return stdout;
}
const summaryOf = async (config: string, cwd: string, path: string): Promise<CollectorSummary> => JSON.parse(await answer(config, cwd, '--summary', path, '--json')) as CollectorSummary;
const settings = (dir: string, state: string, extra: Record<string, unknown> = {}) => ({ enabled: true, endpoint: 'http://127.0.0.1:9', tokenFile: join(dir, 'missing-token'), stateDir: state, discoverNative: false, discoverYolo: false, ...extra });
/** Identity, size, mode and times of change of a directory and of every file in it. Stats only: opening and closing the
 * lock database here would release a lock this process holds on it. */
function snapshot(directory: string): unknown[] {
  const row = (path: string): unknown[] => { const stat = statSync(path, { bigint: true }); return [path, stat.ino, stat.size, stat.mode, stat.mtimeNs, stat.ctimeNs]; };
  return [row(directory), ...readdirSync(directory).sort().map(name => row(join(directory, name)))];
}
async function reap(child: ChildProcess): Promise<void> {
  if (child.exitCode !== null || child.signalCode !== null) return;
  const exited = once(child, 'exit'); child.kill('SIGKILL'); await exited;
}

test('Summary answers that there is no collector state without creating any: no state directory, no spool file, a spool without a namespace', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'chronicle-summary-absent-'));
  try {
    const state = join(dir, 'state'), config = join(dir, 'config.json');
    writeFileSync(config, JSON.stringify(settings(dir, state)));
    const absent = async (): Promise<void> => {
      assert.equal(await answer(config, dir, '--summary', dir), 'No collector state yet.\n');
      assert.deepEqual(JSON.parse(await answer(config, dir, '--summary', dir, '--json')) as unknown, { initialized: false });
    };
    await absent(); assert.equal(existsSync(state), false);
    mkdirSync(state, { mode: 0o750 });
    let before = snapshot(state); await absent(); assert.deepEqual(snapshot(state), before);
    writeFileSync(join(state, 'spool.sqlite'), '', { mode: 0o640 });
    before = snapshot(state); await absent(); assert.deepEqual(snapshot(state), before);
    // The table without a namespace: a first open that another process has not finished.
    const database = new DatabaseSync(join(state, 'spool.sqlite'));
    try { database.exec('CREATE TABLE kv (bucket TEXT NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(bucket,key));'); } finally { database.close(); }
    before = snapshot(state); await absent(); assert.deepEqual(snapshot(state), before);
  } finally { rmSync(dir, { recursive: true }); }
});

test('Summary refuses an endpoint that --status refuses, with the same error and without printing it', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'chronicle-summary-endpoint-'));
  try {
    const refused: [string, string][] = [['https://user:SYNTHETIC_ENDPOINT_SECRET@chronicle.example', 'endpoint-credentials-forbidden'], ['https://chronicle.example/?key=SYNTHETIC_ENDPOINT_SECRET', 'endpoint-credentials-forbidden'], ['http://chronicle.example', 'insecure-endpoint']];
    const forms = [['--summary', dir], ['--summary', dir, '--json']];
    for (const [index, [endpoint, code]] of refused.entries()) {
      const state = join(dir, `state-${index}`), config = join(dir, `config-${index}.json`), absent = join(dir, `absent-${index}`), absentConfig = join(dir, `absent-${index}.json`);
      writeFileSync(config, JSON.stringify(settings(dir, state, { endpoint }))); writeFileSync(absentConfig, JSON.stringify(settings(dir, absent, { endpoint })));
      new SqliteSpool(state).close();
      const failure = { status: 1, stdout: '', stderr: `{"code":"${code}"}\n` };
      const ended = async (selected: string, ...args: string[]): Promise<unknown> => { const { status, stdout, stderr } = await command(selected, dir, args); return { status, stdout, stderr }; };
      assert.deepEqual(await ended(config, '--status'), failure, endpoint);
      for (const form of forms) assert.deepEqual(await ended(config, ...form), failure, `${endpoint} ${form.join(' ')}`);
      // Without a state too, as --status, which checks the endpoint whatever the state holds.
      for (const form of forms) assert.deepEqual(await ended(absentConfig, ...form), failure, `${endpoint} ${form.join(' ')}, no state`);
      assert.equal(existsSync(absent), false);
    }
  } finally { rmSync(dir, { recursive: true }); }
});

const pending = (sourceKey: string, status: Pending['status']): Pending => ({ requestId: randomUUID(), sourceKey, sourceDigest: hash(sourceKey), payload: 'synthetic', payloadDigest: hash('synthetic'), expectedRevision: 0, policyDigest: 'policy', attempts: status === 'pending' ? 0 : 8, nextAt: 0, status, error: status === 'pending' ? null : `synthetic-${status}` });
// Without a working directory: no git metadata is looked up.
const session = (id: string): string => `{"type":"session","version":3,"id":"${id}","timestamp":"2026-01-01T00:00:00Z"}\n{"type":"message","id":"m","parentId":null,"message":{"role":"user","content":[{"type":"text","text":"synthetic summary source"}]}}\n`;

test('Summary after real scans reports exactly its fields, the counters and server of --status, and the queue by status with its held entries, and changes no file of the state', async () => {
  const dir = realpathSync(mkdtempSync(join(tmpdir(), 'chronicle-summary-')));
  const server = new FakeChronicle(); await server.start();
  try {
    const state = join(dir, 'state'), config = join(dir, 'config.json'), sessions = join(dir, 'sessions'), project = join(dir, 'project'), held = join(dir, 'held');
    mkdirSync(sessions); mkdirSync(project); writeFileSync(join(dir, 'token'), 'synthetic-summary-token\n', { mode: 0o600 });
    writeFileSync(config, JSON.stringify(settings(dir, state, { endpoint: server.url, tokenFile: join(dir, 'token'), homeDir: dir, quietMs: 0, roots: [{ id: 'fixture', format: 'pi', path: sessions }] })));
    // The fake server has no progress endpoint: each scan ends with a failed report, which the summary shows.
    writeFileSync(join(sessions, 'first.jsonl'), session('summary-first'));
    const first = await command(config, dir, ['--once']);
    assert.deepEqual([first.status, (JSON.parse(first.stdout) as { uploaded: number }).uploaded], [1, 1], first.stderr);
    // The second scan leaves a part upload pending after a refused open, and a diagnostic for a malformed file.
    writeFileSync(join(sessions, 'second.jsonl'), session('summary-second')); writeFileSync(join(sessions, 'bad.jsonl'), 'SYNTHETIC_MALFORMED\n');
    server.failOpen = true;
    const second = await command(config, dir, ['--once']);
    assert.deepEqual([second.status, (JSON.parse(second.stdout) as { uploadFailures: number }).uploadFailures], [1, 1], second.stderr);
    const queued = { pending: pending('summary-pending', 'pending'), stopped: pending('summary-stopped', 'stopped'), conflict: pending('summary-conflict', 'conflict'), held: pending('summary-held', 'pending') };
    const spool = new SqliteSpool(state);
    try {
      for (const entry of [queued.pending, queued.stopped, queued.conflict]) spool.enqueue(entry, { kind: 'explicit' }, { paths: [join(dir, 'elsewhere')] });
      spool.enqueue(queued.held, { kind: 'explicit' }, { paths: [join(held, 'project')] });
    } finally { spool.close(); }
    await answer(config, dir, '--exclude', held);
    const status = JSON.parse(await answer(config, dir, '--status', '--json')) as CollectorStatus;
    const statusText = await answer(config, dir, '--status');
    assert.deepEqual([status.uploads.map(entry => entry.status), status.heldRequests], [['pending'], [queued.held.requestId]]);

    chmodSync(state, 0o750); chmodSync(join(state, 'spool.sqlite'), 0o640);
    const before = snapshot(state);
    assert.deepEqual(before.map(row => (row as unknown[])[0]), [state, join(state, 'daemon-lock.sqlite'), join(state, 'spool.sqlite')]);
    const output = await answer(config, project, '--summary', '.', '--json');
    const text = await answer(config, project, '--summary', '.');
    assert.deepEqual(snapshot(state), before);

    assert.match(output, /^\{.*\}\n$/);
    const summary = JSON.parse(output) as CollectorSummary;
    assert.deepEqual(Object.keys(summary), KEYS);
    assert.deepEqual([Object.keys(summary.controls), Object.keys(summary.path), Object.keys(summary.server), Object.keys(summary.lastRun ?? {}), Object.keys(summary.queue), Object.keys(summary.reporting)],
      [['paused', 'exclusions'], ['path', 'excludedBy', 'excludedByConfiguration'], ['endpoint', 'probe'], ['at', 'counters'], ['pending', 'stopped', 'conflicts', 'held'], ['acceptedAt', 'error', 'cause']]);
    assert.ok(status.lastRun !== null);
    assert.deepEqual(summary, {
      daemon: 'stopped', controls: { paused: false, exclusions: [held] }, path: { path: project, excludedBy: null, excludedByConfiguration: false },
      uploadProtocol: 'parts', server: status.server, lastRun: { at: status.lastRun.at, counters: status.lastRun.counters },
      // The part upload, the plain pending entry and the held one are pending.
      queue: { pending: 3, stopped: 1, conflicts: 1, held: 1 },
      diagnostics: Number(/^Diagnostics: (\d+)$/m.exec(statusText)?.[1]),
      reporting: { acceptedAt: null, error: 'report-failed', cause: 'http:404' },
    } satisfies CollectorSummary);
    assert.deepEqual([status.server.probe?.outcome, status.lastRun.counters.uploadFailures, status.lastRun.counters.quarantined, summary.diagnostics], ['supported', 1, 1, 2]);
    assert.equal(text, formatCollectorSummary(summary));
    assert.doesNotMatch(output + text, /SYNTHETIC_MALFORMED|synthetic-summary-token/);
  } finally { await server.close(); rmSync(dir, { recursive: true }); }
});

test('Summary text gives the daemon, the control, the path, the non-zero counters of the last scan, the queue, the server and a reporting error', () => {
  const summary: CollectorSummary = {
    daemon: 'running', controls: { paused: true, exclusions: ['/synthetic'] }, path: { path: '/synthetic/pro\nject', excludedBy: '/synthetic', excludedByConfiguration: true },
    uploadProtocol: 'parts', server: { endpoint: 'https://chronicle.example', probe: { outcome: 'failed', code: 'network-failed', at: Date.parse('2026-01-02T03:05:00Z') } },
    lastRun: { at: Date.parse('2026-01-02T03:04:05Z'), counters: { enabled: true, discovered: 12815, scanned: 7, scannedBytes: 1792738972, waiting: 0, excluded: 3, unchanged: 12805, enqueued: 0, uploaded: 6, uploadFailures: 1, quarantined: 0, pending: 1, stopped: 0, conflicts: 0 } },
    queue: { pending: 1200, stopped: 1, conflicts: 2, held: 3 }, diagnostics: 2236,
    reporting: { acceptedAt: null, error: 'report-failed', cause: 'connection-refused' },
  };
  assert.equal(formatCollectorSummary(summary), [
    'Daemon: running', 'Collection control: paused',
    'Path: /synthetic/pro\\u000aject · excluded by /synthetic (--exclude) · excluded by the configuration (exclusions.projects)',
    'Last saved scan started: 2026-01-02T03:04:05.000Z',
    '  Discovered: 12,815 · Scanned: 7 · Unchanged: 12,805 · Read: 1.67 GiB · Excluded: 3 · Uploaded: 6 · Upload failures: 1 · Pending: 1',
    'Queue: 1,203 entries · Pending: 1,200 · Stopped: 1 · Conflicts: 2 · Held among them: 3', 'Diagnostics: 2,236',
    'Server: https://chronicle.example · upload protocol parts · not reached (network-failed) · probed 2026-01-02T03:05:00.000Z',
    'Reporting error: report-failed · connection refused', ''].join('\n'));
  const quiet: CollectorSummary = { ...summary, daemon: 'stopped', controls: { paused: false, exclusions: [] }, path: { path: '/synthetic/project', excludedBy: null, excludedByConfiguration: false },
    uploadProtocol: 'whole', lastRun: null, queue: { pending: 0, stopped: 0, conflicts: 0, held: 0 }, diagnostics: 0, reporting: { acceptedAt: 1, error: null, cause: null } };
  assert.equal(formatCollectorSummary(quiet), ['Daemon: stopped', 'Collection control: resumed', 'Path: /synthetic/project · not excluded', 'No saved scan recorded.', 'Queue: empty', 'Server: https://chronicle.example · upload protocol whole', ''].join('\n'));
  assert.equal(formatCollectorSummary({ ...quiet, queue: { pending: 1, stopped: 0, conflicts: 0, held: 0 } }).split('\n')[4], 'Queue: 1 entry · Pending: 1');
});

test('Summary reports the controls, and for its path the dynamic exclusion that covers it now and whether exclusions.projects cover it', async () => {
  const dir = realpathSync(mkdtempSync(join(tmpdir(), 'chronicle-summary-path-')));
  try {
    const state = join(dir, 'state'), config = join(dir, 'config.json'), work = join(dir, 'work'), project = join(work, 'project'), link = join(dir, 'link'), configured = join(dir, 'configured'), stored = join(dir, 'stored');
    mkdirSync(project, { recursive: true }); mkdirSync(configured); symlinkSync(project, link); symlinkSync(configured, join(dir, 'configured-link'));
    writeFileSync(config, JSON.stringify(settings(dir, state, { exclusions: { projects: [configured], paths: [stored] } })));
    const free = { path: project, excludedBy: null, excludedByConfiguration: false };
    assert.deepEqual(JSON.parse(await answer(config, project, '--pause', '--json')) as unknown, { paused: true, exclusions: [] });
    let summary = await summaryOf(config, project, '.');
    assert.deepEqual([summary.controls, summary.path], [{ paused: true, exclusions: [] }, free]);
    assert.match(await answer(config, project, '--summary', '.'), /^Collection control: paused\n/m);
    await answer(config, project, '--resume');
    assert.deepEqual((await summaryOf(config, project, '.')).controls, { paused: false, exclusions: [] });

    // A directory whose name begins with two hyphens is named with a path that does not.
    assert.deepEqual((await summaryOf(config, dir, './--json')).path, { path: join(dir, '--json'), excludedBy: null, excludedByConfiguration: false });
    // The path itself, and through it a directory below it that does not exist.
    await answer(config, project, '--exclude', '.');
    summary = await summaryOf(config, dir, 'work/project');
    assert.deepEqual([summary.controls, summary.path], [{ paused: false, exclusions: [project] }, { ...free, excludedBy: project }]);
    assert.deepEqual((await summaryOf(config, dir, join(project, 'absent', 'below'))).path, { path: join(project, 'absent', 'below'), excludedBy: project, excludedByConfiguration: false });
    assert.equal((await answer(config, dir, '--summary', project)).split('\n')[2], `Path: ${project} · excluded by ${project} (--exclude)`);
    // A symlink to the excluded directory is an alias of it.
    assert.deepEqual((await summaryOf(config, dir, link)).path, { path: link, excludedBy: project, excludedByConfiguration: false });
    assert.deepEqual((await summaryOf(config, dir, work)).path, { path: work, excludedBy: null, excludedByConfiguration: false });
    // A parent beside the path's own exclusion: the first covering entry is reported; --unexclude of the path leaves the parent and names it.
    await answer(config, dir, '--exclude', work);
    assert.deepEqual((await summaryOf(config, dir, project)).path, { ...free, excludedBy: work });
    assert.equal(await answer(config, dir, '--unexclude', project), `Still excluded: ${project} is under ${work}.\n`);
    assert.deepEqual((await summaryOf(config, dir, project)).path, { ...free, excludedBy: work });
    assert.equal(await answer(config, dir, '--unexclude', work), `No longer excluded: ${work}.\n`);
    assert.deepEqual((await summaryOf(config, dir, project)).path, free);
    // Excluded through the symlink: the directory it links to is stored with it.
    await answer(config, dir, '--exclude', link);
    summary = await summaryOf(config, dir, project);
    assert.deepEqual([summary.controls.exclusions, summary.path], [[link, project].sort(), { ...free, excludedBy: project }]);
    assert.equal(await answer(config, dir, '--unexclude', link), `No longer excluded: ${link}.\n`);
    assert.deepEqual((await summaryOf(config, dir, project)).path, free);

    // exclusions.projects, as the scan compares a recorded working directory: a prefix of whole components, no aliases.
    // exclusions.paths names where transcripts are stored and is not part of the answer.
    const byConfiguration = async (path: string): Promise<boolean> => { const { path: answered } = await summaryOf(config, dir, path); assert.deepEqual([answered.path, answered.excludedBy], [path, null]); return answered.excludedByConfiguration; };
    assert.deepEqual([await byConfiguration(configured), await byConfiguration(join(configured, 'below')), await byConfiguration(configured + '-other'), await byConfiguration(join(dir, 'configured-link')), await byConfiguration(stored)], [true, true, false, false, false]);
    assert.equal((await answer(config, dir, '--summary', configured)).split('\n')[2], `Path: ${configured} · excluded by the configuration (exclusions.projects)`);
  } finally { rmSync(dir, { recursive: true }); }
});

test('Summary reports the daemon as running while a daemon holds its lock, and as stopped after SIGKILL and without a lock file, changing nothing', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'chronicle-summary-daemon-'));
  const state = join(dir, 'state'), config = join(dir, 'config.json');
  writeFileSync(config, JSON.stringify(settings(dir, state, { pollMs: 60_000 })));
  const daemonOf = async (): Promise<string> => {
    const before = snapshot(state);
    const { daemon } = await summaryOf(config, dir, dir);
    assert.match(await answer(config, dir, '--summary', dir), new RegExp(`^Daemon: ${daemon}\n`));
    assert.deepEqual(snapshot(state), before); return daemon;
  };
  const child = spawn(process.execPath, [cli, '--config', config], { stdio: ['ignore', 'pipe', 'pipe'] });
  try {
    assert.ok(child.stdout !== null && child.stderr !== null); child.stderr.resume();
    let timer: NodeJS.Timeout | undefined;
    // The first result line: the daemon has scanned once and sleeps for its poll interval.
    try { await Promise.race([once(child.stdout, 'data'), new Promise<never>((_resolve, reject) => { timer = setTimeout(() => reject(new Error('the daemon never finished its first scan')), READY_WAIT_MS); })]); }
    finally { clearTimeout(timer); }
    assert.equal(await daemonOf(), 'running');
    // The probe left the lock with the daemon.
    assert.throws(() => new DaemonLock(state), /collector-already-running/);
    assert.equal(await daemonOf(), 'running');
    await reap(child);
    assert.equal(await daemonOf(), 'stopped');
    const lock = new DaemonLock(state);
    try { assert.equal(await daemonOf(), 'running'); } finally { lock.close(); }
    assert.equal(await daemonOf(), 'stopped');
    // A state that no daemon, --once, --retry or --drop has opened has no lock file.
    const fresh = join(dir, 'fresh'), freshConfig = join(dir, 'fresh.json');
    writeFileSync(freshConfig, JSON.stringify(settings(dir, fresh)));
    new SqliteSpool(fresh).close();
    assert.equal((await summaryOf(freshConfig, dir, dir)).daemon, 'stopped');
    assert.deepEqual(readdirSync(fresh), ['spool.sqlite']);
    // A lock database that cannot be read is a failure, not a stopped daemon.
    writeFileSync(join(fresh, 'daemon-lock.sqlite'), 'not a database '.repeat(100));
    const unreadable = await command(freshConfig, dir, ['--summary', dir, '--json']);
    assert.deepEqual({ status: unreadable.status, stdout: unreadable.stdout, stderr: unreadable.stderr }, { status: 1, stdout: '', stderr: '{"code":"collector-failed"}\n' });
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
test('Summary opens the spool with a wait of 2,000 ms and the lock database with none', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'chronicle-summary-wait-'));
  try {
    const state = join(dir, 'state'), config = join(dir, 'config.json');
    writeFileSync(config, JSON.stringify(settings(dir, state)));
    new SqliteSpool(state).close(); new DaemonLock(state).close();
    assert.equal(SUMMARY_BUSY_TIMEOUT_MS, 2_000);
    const { status, stderr } = await command(config, dir, ['--summary', dir], ['--import', REPORT_BUSY_TIMEOUT]);
    assert.deepEqual({ status, stderr: stderr.split('\n').filter(line => line.length > 0).map(line => JSON.parse(line) as unknown) },
      { status: 0, stderr: [{ database: 'daemon-lock.sqlite', busyTimeout: 0 }, { database: 'spool.sqlite', busyTimeout: SUMMARY_BUSY_TIMEOUT_MS }] });
  } finally { rmSync(dir, { recursive: true }); }
});

// Real time, as in spool-wait.test.ts: the command has no way to shorten its wait.
test('Summary gives up on a spool that stays locked after its wait of 2 s with spool-busy and exit 1', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'chronicle-summary-busy-'));
  const state = join(dir, 'state'), config = join(dir, 'config.json');
  writeFileSync(config, JSON.stringify(settings(dir, state)));
  new SqliteSpool(state).close();
  const holder = new DatabaseSync(join(state, 'spool.sqlite'));
  try {
    holder.exec('BEGIN EXCLUSIVE');
    let ended: Ended;
    try { ended = await command(config, dir, ['--summary', dir, '--json']); } finally { holder.exec('ROLLBACK'); }
    assert.deepEqual({ status: ended.status, stdout: ended.stdout, stderr: ended.stderr }, { status: 1, stdout: '', stderr: '{"code":"spool-busy"}\n' }, `the command ended after ${ended.ms} ms`);
    assert.ok(ended.ms >= SUMMARY_BUSY_TIMEOUT_MS, `the command gave up after ${ended.ms} ms, before its wait of ${SUMMARY_BUSY_TIMEOUT_MS} ms`);
    assert.ok(ended.ms < COMMAND_WAIT_MS, `the command gave up after ${ended.ms} ms, not before the other commands' wait of ${COMMAND_WAIT_MS} ms`);
  } finally { holder.close(); rmSync(dir, { recursive: true }); }
});
