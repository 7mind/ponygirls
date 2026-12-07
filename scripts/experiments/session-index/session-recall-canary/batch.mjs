#!/usr/bin/env node
/**
 * Runs a batch of the canary as the earlier drivers do: each run a process of its own (run-one.mjs), at most eight
 * at a time, with the run's deadline and a hard one of the driver; a run whose record exists is never run again;
 * every started run is written to the ledger first. With `--dry yes` it builds the first request of one run a
 * subject, stops it unsent, checks it and writes the baseline profiles.json instead.
 *
 *   node batch.mjs --batch canary|pilot|counted --dry yes|no --pi PI_PACKAGE --extensions BUNDLE --prepared PREPARED_DIRECTORY \
 *     --auth PI_AUTH_FILE --gateway-extension PATH --concurrency N
 */
import { spawn } from 'node:child_process';
import { appendFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../../local-search/semantic-check/arguments.mjs';
import { planOf } from './plans.mjs';
import { PROFILES_FILE, cellOf, profileFaults } from './profiles.mjs';
import { MAX_CONCURRENT_RUNS, MAX_SUBJECT_RUNS, RUN_DEADLINE_MS, SUBJECTS, promptOf } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const LEDGER_FILE = join(HERE, 'ledger.jsonl');
const NAMES = ['batch', 'dry', 'pi', 'extensions', 'prepared', 'auth', 'gateway-extension', 'concurrency'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node batch.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const DRY = options.dry === 'yes';
const concurrency = Number(options.concurrency);
if (!Number.isSafeInteger(concurrency) || concurrency < 1 || concurrency > MAX_CONCURRENT_RUNS) throw new Error(`concurrency is 1 to ${MAX_CONCURRENT_RUNS}`);
const directory = DRY ? mkdtempSync(join(process.env.XDG_RUNTIME_DIR, 'v-')) : join(HERE, 'runs', options.batch);
mkdirSync(directory, { recursive: true });
const ledgerLength = () => existsSync(LEDGER_FILE) ? readFileSync(LEDGER_FILE, 'utf8').split('\n').filter((line) => line !== '').length : 0;
const plan = DRY ? SUBJECTS.map((subject) => ({ id: `dry-${subject.id}`, subject: subject.id, question: 'none', prompt: promptOf('Which command printed the longest output?') }))
  : planOf(options.batch).filter((run) => !existsSync(join(directory, `${run.id}.json`)));
if (!DRY && ledgerLength() + plan.length > MAX_SUBJECT_RUNS) throw new Error(`above the bound of ${MAX_SUBJECT_RUNS} runs`);

function runOne(run) {
  const recordFile = join(directory, `${run.id}.json`);
  if (!DRY) appendFileSync(LEDGER_FILE, `${JSON.stringify({ id: run.id, batch: options.batch, startedAt: new Date().toISOString() })}\n`);
  const provider = run.subject === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
  const child = spawn(process.execPath, [join(HERE, 'run-one.mjs'), '--pi', options.pi, '--extensions', options.extensions, '--prepared', options.prepared, '--record', recordFile,
    '--run', run.id, '--subject', run.subject, '--question', run.question, '--prompt', run.prompt, ...provider, '--dry', options.dry], { stdio: ['ignore', 'ignore', 'pipe'] });
  let complaint = '';
  child.stderr.on('data', (chunk) => { complaint = `${complaint}${chunk}`.slice(-1500); });
  return new Promise((done) => {
    const hard = setTimeout(() => child.kill('SIGKILL'), RUN_DEADLINE_MS + 240_000);
    child.on('close', () => {
      clearTimeout(hard);
      const record = existsSync(recordFile) ? JSON.parse(readFileSync(recordFile, 'utf8')) : null;
      console.log(JSON.stringify(record === null ? { id: run.id, status: 'no record', stderr: complaint } : { at: new Date().toISOString(), id: run.id, status: record.status, requests: record.requests, seconds: Math.round(record.run.durationMs / 1000), errors: record.errors }));
      done(record);
    });
  });
}
let next = 0;
const records = [];
await Promise.all(Array.from({ length: concurrency }, async () => { while (next < plan.length) records.push(await runOne(plan[next++])); }));
if (DRY) {
  try {
    const baseline = { cells: {} };
    for (const record of records) {
      if (record === null || record.requests !== 1 || record.errors.length !== 0) throw new Error(`a dry run did not stop at its first request: ${JSON.stringify(record === null ? null : record.errors)}`);
      const faults = profileFaults(record, null);
      if (faults.length > 0) throw new Error(`${record.run.subject}: ${faults.join('; ')}`);
      baseline.cells[record.run.subject] = cellOf(record);
      baseline.system = record.profile.system;
      console.log(`${record.run.subject}: model ${record.profile.requestModel}, effort ${record.profile.effort}, declared [${record.profile.toolNames}], bundle ${record.run.extensions}; the run's index: ${JSON.stringify(record.readiness)}; the worker gone after the session: ${record.worker.aliveAfter === false}`);
    }
    if (new Set(records.map((record) => record.profile.systemSha256)).size !== 1) throw new Error('the system prompt differs between the subjects');
    writeFileSync(PROFILES_FILE, `${JSON.stringify(baseline, null, 1)}\n`);
  } finally { rmSync(directory, { recursive: true, force: true }); }
} else console.log(JSON.stringify({ batch: options.batch, started: plan.length, ledger: ledgerLength() }));
