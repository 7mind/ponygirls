#!/usr/bin/env node
/**
 * Runs a batch as the earlier drivers do: each run a process of its own (run-one.generated.mjs, which
 * derive-run-one.mjs writes), at most eight at a time, with the run's deadline and a hard one of the driver; a run
 * whose record exists is never run again; every started run is written to the ledger first. With `--dry yes` it
 * builds the first request of each subject and arm, stops it unsent, checks it and writes profiles.json.
 *
 *   node batch.mjs --batch pilot|counted --dry yes|no --pi PI_PACKAGE --extensions-a BUNDLE --extensions-b BUNDLE --prepared PREPARED_DIRECTORY \
 *     --sessions SESSIONS_PREPARED_DIRECTORY --control CONTROL_DIRECTORY --auth PI_AUTH_FILE --gateway-extension PATH --concurrency N
 */
import { spawn } from 'node:child_process';
import { appendFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { planOf } from './plans.mjs';
import { PROFILES_FILE, cellKey, cellOf, profileFaults } from './profiles.mjs';
import { ARMS, MAX_CONCURRENT_RUNS, MAX_SUBJECT_RUNS, RUN_DEADLINE_MS, SUBJECTS, promptOf } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const LEDGER_FILE = join(HERE, 'ledger.jsonl');
const NAMES = ['batch', 'dry', 'pi', 'extensions-a', 'extensions-b', 'prepared', 'sessions', 'control', 'auth', 'gateway-extension', 'concurrency'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node batch.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const DRY = options.dry === 'yes';
const concurrency = Number(options.concurrency);
if (!Number.isSafeInteger(concurrency) || concurrency < 1 || concurrency > MAX_CONCURRENT_RUNS) throw new Error(`concurrency is 1 to ${MAX_CONCURRENT_RUNS}`);
if (options['extensions-a'] === options['extensions-b']) throw new Error('the two bundles are one');
const directory = DRY ? mkdtempSync(join(process.env.XDG_RUNTIME_DIR, 'v-')) : join(HERE, 'runs', options.batch);
mkdirSync(directory, { recursive: true });
const ledgerLength = () => existsSync(LEDGER_FILE) ? readFileSync(LEDGER_FILE, 'utf8').split('\n').filter((line) => line !== '').length : 0;
const plan = DRY ? SUBJECTS.flatMap((subject) => Object.keys(ARMS).map((arm) => ({ id: `dry-${subject.id}-${arm}`, subject: subject.id, arm, question: 'none', prompt: promptOf('Which command printed the longest output?') })))
  : planOf(options.batch).filter((run) => !existsSync(join(directory, `${run.id}.json`)));
if (!DRY && ledgerLength() + plan.length > MAX_SUBJECT_RUNS) throw new Error(`above the bound of ${MAX_SUBJECT_RUNS} runs`);

function runOne(run) {
  const recordFile = join(directory, `${run.id}.json`);
  if (!DRY) appendFileSync(LEDGER_FILE, `${JSON.stringify({ id: run.id, batch: options.batch, startedAt: new Date().toISOString() })}\n`);
  const provider = run.subject === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
  const child = spawn(process.execPath, [join(HERE, 'run-one.generated.mjs'), '--pi', options.pi, '--extensions', options[`extensions-${ARMS[run.arm].bundle}`], '--prepared', options.prepared, '--sessions', options.sessions, '--control', options.control, '--record', recordFile,
    '--run', run.id, '--subject', run.subject, '--arm', run.arm, '--question', run.question, '--prompt', run.prompt, ...provider, '--dry', options.dry], { stdio: ['ignore', 'ignore', 'pipe'] });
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
      if (faults.length > 0) throw new Error(`${cellKey(record.run)}: ${faults.join('; ')}`);
      baseline.cells[cellKey(record.run)] = cellOf(record);
      baseline.system = record.profile.system;
      console.log(`${cellKey(record.run)}: declared [${record.profile.toolNames}], bundle ${record.run.extensions.slice(0, 12)}, tools ${record.profile.toolsSha256.slice(0, 10)}; session tool ${record.readiness.sessionTool}; index ${JSON.stringify(record.readiness.sessionIndex ?? null)}; recall names the source: ${record.profile.tools.find((tool) => tool.name === 'recall').description.includes('sessions (')}`);
    }
    writeFileSync(PROFILES_FILE, `${JSON.stringify(baseline, null, 1)}\n`);
  } finally { rmSync(directory, { recursive: true, force: true }); }
} else console.log(JSON.stringify({ batch: options.batch, started: plan.length, ledger: ledgerLength() }));
