#!/usr/bin/env node
/**
 * Runs a batch of the second canary as the first canary's driver does: each run a process of its own (run-one.mjs),
 * at most eight at a time, with the run's deadline and a hard one of the driver; a run whose record exists is never
 * run again; every started run is written to the ledger first. What differs: a run has an arm, whose bundle the
 * driver passes; and after a pass the runs whose precondition was absent (measure.mjs) are run again under a new
 * id, at most twice, each first run kept. With `--dry yes` it builds the first request of each subject and arm,
 * stops it unsent, checks it and writes the baseline profiles.json.
 *
 *   node batch.mjs --batch pilot|counted --dry yes|no --pi PI_PACKAGE --extensions-a BUNDLE --extensions-b BUNDLE --prepared PREPARED_DIRECTORY \
 *     --auth PI_AUTH_FILE --gateway-extension PATH --concurrency N
 */
import { spawn } from 'node:child_process';
import { appendFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../../local-search/semantic-check/arguments.mjs';
import { precondition } from './measure.mjs';
import { planOf } from './plans.mjs';
import { PROFILES_FILE, cellKey, cellOf, profileFaults } from './profiles.mjs';
import { ARMS, MAX_CONCURRENT_RUNS, MAX_REPEATS, MAX_SUBJECT_RUNS, PILOT_WORD, RUN_DEADLINE_MS, SUBJECTS, questionOf } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const LEDGER_FILE = join(HERE, 'ledger.jsonl');
const NAMES = ['batch', 'dry', 'pi', 'extensions-a', 'extensions-b', 'prepared', 'auth', 'gateway-extension', 'concurrency'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node batch.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const DRY = options.dry === 'yes';
const concurrency = Number(options.concurrency);
if (!Number.isSafeInteger(concurrency) || concurrency < 1 || concurrency > MAX_CONCURRENT_RUNS) throw new Error(`concurrency is 1 to ${MAX_CONCURRENT_RUNS}`);
if (options['extensions-a'] === options['extensions-b']) throw new Error('the two bundles are one');
const bundle = { A: options['extensions-a'], B: options['extensions-b'] };
const directory = DRY ? mkdtempSync(join(process.env.XDG_RUNTIME_DIR, 'v-')) : join(HERE, 'runs', options.batch);
mkdirSync(directory, { recursive: true });
const ledgerLength = () => existsSync(LEDGER_FILE) ? readFileSync(LEDGER_FILE, 'utf8').split('\n').filter((line) => line !== '').length : 0;

function runOne(run) {
  const recordFile = join(directory, `${run.id}.json`);
  if (!DRY) {
    if (ledgerLength() >= MAX_SUBJECT_RUNS) throw new Error(`the bound of ${MAX_SUBJECT_RUNS} runs is reached`);
    appendFileSync(LEDGER_FILE, `${JSON.stringify({ id: run.id, batch: options.batch, startedAt: new Date().toISOString() })}\n`);
  }
  const provider = run.subject === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
  const child = spawn(process.execPath, [join(HERE, 'run-one.mjs'), '--pi', options.pi, '--extensions', bundle[run.arm], '--prepared', options.prepared, '--record', recordFile, '--run', run.id, '--subject', run.subject, '--arm', run.arm,
    '--word', run.word, '--n', String(run.n), '--question', run.question, '--prompt', run.prompt, ...provider, '--dry', options.dry], { stdio: ['ignore', 'ignore', 'pipe'] });
  let complaint = '';
  child.stderr.on('data', (chunk) => { complaint = `${complaint}${chunk}`.slice(-1500); });
  return new Promise((done) => {
    const hard = setTimeout(() => child.kill('SIGKILL'), RUN_DEADLINE_MS + 240_000);
    child.on('close', () => {
      clearTimeout(hard);
      const record = existsSync(recordFile) ? JSON.parse(readFileSync(recordFile, 'utf8')) : null;
      console.log(JSON.stringify(record === null ? { id: run.id, status: 'no record', stderr: complaint } : { at: new Date().toISOString(), id: run.id, status: record.status, requests: record.requests, seconds: Math.round(record.run.durationMs / 1000), own: record.own, errors: record.errors }));
      done(record);
    });
  });
}
const pooled = async (runs) => { let next = 0; const records = []; await Promise.all(Array.from({ length: concurrency }, async () => { while (next < runs.length) records.push(await runOne(runs[next++])); })); return records; };

if (DRY) {
  try {
    const records = await pooled(SUBJECTS.flatMap((subject) => Object.keys(ARMS).map((arm) => ({ id: `dry-${subject.id}-${arm}`, subject: subject.id, arm, word: PILOT_WORD.word, n: PILOT_WORD.n, question: 'none', prompt: questionOf(PILOT_WORD.word, 'T') }))));
    const baseline = { cells: {} };
    for (const record of records) {
      if (record === null || record.requests !== 1 || record.errors.length !== 0) throw new Error(`a dry run did not stop at its first request: ${JSON.stringify(record === null ? null : record.errors)}`);
      const faults = profileFaults(record, null);
      if (faults.length > 0) throw new Error(`${cellKey(record.run)}: ${faults.join('; ')}`);
      baseline.cells[cellKey(record.run)] = cellOf(record);
      baseline.system = record.profile.system;
      console.log(`${cellKey(record.run)}: model ${record.profile.requestModel}, effort ${record.profile.effort}, declared [${record.profile.toolNames}], bundle ${record.run.extensions}, tools ${record.profile.toolsSha256.slice(0, 12)}; the run's index whole after ${record.readiness.milliseconds} ms; the worker gone: ${record.worker.aliveAfter === false}`);
    }
    writeFileSync(PROFILES_FILE, `${JSON.stringify(baseline, null, 1)}\n`);
  } finally { rmSync(directory, { recursive: true, force: true }); }
} else {
  for (let attempt = 0; attempt <= MAX_REPEATS; attempt++) {
    // A run is due where it has no record yet and, for a repeat, where the attempt before it has a record without the precondition.
    const due = planOf(options.batch, attempt).filter((run) => {
      if (existsSync(join(directory, `${run.id}.json`))) return false;
      if (attempt === 0) return true;
      const before = join(directory, `${run.base}${attempt === 1 ? '' : `-r${attempt - 1}`}.json`);
      if (!existsSync(before)) return false;
      const record = JSON.parse(readFileSync(before, 'utf8'));
      return !(record.status === 'completed' && precondition(record));
    });
    if (due.length === 0) continue;
    await pooled(due);
    console.log(JSON.stringify({ batch: options.batch, attempt, started: due.length, ledger: ledgerLength() }));
  }
}
