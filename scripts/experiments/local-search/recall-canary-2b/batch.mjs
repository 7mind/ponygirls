#!/usr/bin/env node
/**
 * Runs a registered batch of the follow-up, as the second canary's driver does (../recall-canary-2/batch.mjs): each
 * run a process of its own (run-one.mjs), at most eight at a time, with the run's deadline and a hard one of the
 * driver; a run whose record exists is never run again; every started run is written to the ledger first. What
 * differs: a run has a condition, whose bundle of extensions the driver passes (`--extensions-b` for A and B, the
 * staging base; `--extensions-b2` for B2), and one of three states of the Haystack server. The runs with the server
 * up go first; then the held runs in groups of at most eight (each group starts together, holds once its sessions
 * have connected, the server is stopped, the group runs on, the server is started again); then the server is
 * stopped for the runs that start without it, and started again after them.
 *
 *   node batch.mjs --batch NAME --pi PI_PACKAGE --extensions-b BUNDLE --extensions-b2 BUNDLE|none --prepared PREPARED_DIRECTORY \
 *     --control CONTROL_DIRECTORY --auth PI_AUTH_FILE --gateway-extension PATH --concurrency N
 */
import { spawn } from 'node:child_process';
import { appendFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { loadavg } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { planOf } from './plans.mjs';
import { MAX_CONCURRENT_RUNS, MAX_SUBJECT_RUNS, RUN_DEADLINE_MS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const LEDGER_FILE = join(HERE, 'ledger.jsonl');
const HARD_DEADLINE_GRACE_MS = 240_000;
const STDERR_TAIL_UNITS = 1500;
const WAIT_MS = 120_000;

const NAMES = ['batch', 'pi', 'extensions-b', 'extensions-b2', 'prepared', 'control', 'auth', 'gateway-extension', 'concurrency'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node batch.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const concurrency = Number(options.concurrency);
if (!Number.isSafeInteger(concurrency) || concurrency < 1 || concurrency > MAX_CONCURRENT_RUNS) throw new Error(`concurrency is 1 to ${MAX_CONCURRENT_RUNS}`);
const directory = join(HERE, 'runs', options.batch);
mkdirSync(directory, { recursive: true });
const ledgerLength = () => existsSync(LEDGER_FILE) ? readFileSync(LEDGER_FILE, 'utf8').split('\n').filter((line) => line !== '').length : 0;
const control = (name) => join(options.control, name);
const waitFor = async (check, ms) => { const end = Date.now() + ms; while (!check()) { if (Date.now() > end) return false; await new Promise((done) => setTimeout(done, 200)); } return true; };
const note = (line) => console.log(JSON.stringify({ at: new Date().toISOString(), ...line }));

const plan = planOf(options.batch).filter((run) => !existsSync(join(directory, `${run.id}.json`)));
if (ledgerLength() + plan.length > MAX_SUBJECT_RUNS) throw new Error(`the batch has ${plan.length} runs to start and the ledger ${ledgerLength()}: above the bound of ${MAX_SUBJECT_RUNS}`);
if (plan.some((run) => run.condition === 'B2') && options['extensions-b2'] === 'none') throw new Error('the batch has runs of B2 and no bundle for them');
if (options['extensions-b2'] === options['extensions-b']) throw new Error('the two bundles are one: B and B2 must differ');
if (!existsSync(control('state.json')) || existsSync(control('haystack-stopped'))) throw new Error('the services are not up, or the Haystack server is stopped');
const started = Date.now();

function runOne(run) {
  const recordFile = join(directory, `${run.id}.json`);
  appendFileSync(LEDGER_FILE, `${JSON.stringify({ id: run.id, batch: options.batch, startedAt: new Date().toISOString() })}\n`);
  const provider = run.subject === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
  const child = spawn(process.execPath, [join(HERE, 'run-one.mjs'), '--pi', options.pi, '--extensions', run.condition === 'B2' ? options['extensions-b2'] : options['extensions-b'], '--prepared', options.prepared, '--control', options.control, '--record', recordFile,
    '--run', run.id, '--subject', run.subject, '--condition', run.condition, '--haystack', run.haystack, '--question', run.question, '--prompt', run.prompt, ...provider, '--dry', 'no'], { stdio: ['ignore', 'ignore', 'pipe'] });
  let complaint = '';
  child.stderr.on('data', (chunk) => { complaint = `${complaint}${chunk}`.slice(-STDERR_TAIL_UNITS); });
  return new Promise((done) => {
    const hard = setTimeout(() => child.kill('SIGKILL'), RUN_DEADLINE_MS + HARD_DEADLINE_GRACE_MS);
    child.on('close', () => {
      clearTimeout(hard);
      let line = { id: run.id, status: 'no record: the process was ended or failed before it wrote one', stderr: complaint };
      if (existsSync(recordFile)) {
        const record = JSON.parse(readFileSync(recordFile, 'utf8'));
        line = { id: run.id, status: record.status, requests: record.requests, seconds: Math.round(record.run.durationMs / 1000), errors: record.errors };
      }
      note({ load: loadavg()[0], ...line });
      done();
    });
  });
}
const pooled = async (runs) => { let next = 0; await Promise.all(Array.from({ length: concurrency }, async () => { while (next < runs.length) await runOne(runs[next++]); })); };
const stopHaystack = async () => { writeFileSync(control('stop-haystack'), ''); const stopped = await waitFor(() => existsSync(control('haystack-stopped')), WAIT_MS); note({ haystackStopped: stopped }); if (!stopped) throw new Error('the Haystack server did not stop'); };
const startHaystack = async () => { writeFileSync(control('start-haystack'), ''); const again = await waitFor(() => existsSync(control('haystack-started')) && !existsSync(control('haystack-stopped')), WAIT_MS); note({ haystackStartedAgain: again }); if (!again) throw new Error('the Haystack server did not start again'); };

await pooled(plan.filter((run) => run.haystack === 'up'));
const held = plan.filter((run) => run.haystack === 'held');
for (let from = 0; from < held.length; from += MAX_CONCURRENT_RUNS) {
  const group = held.slice(from, from + MAX_CONCURRENT_RUNS);
  const running = group.map(runOne);
  // Every held run writes its mark once its session has the servers' tools; a run that fails before that writes a record instead.
  const settled = await waitFor(() => group.every((run) => existsSync(control(`ready-${run.id}`)) || existsSync(join(directory, `${run.id}.json`))), WAIT_MS);
  note({ held: group.filter((run) => existsSync(control(`ready-${run.id}`))).length, of: group.length, settled });
  await stopHaystack();
  await Promise.all(running);
  await startHaystack();
}
const absent = plan.filter((run) => run.haystack === 'absent');
if (absent.length > 0) {
  await stopHaystack();
  await pooled(absent);
  await startHaystack();
}
console.log(JSON.stringify({ batch: options.batch, started: plan.length, minutes: (Date.now() - started) / 60_000, ledger: ledgerLength() }));
