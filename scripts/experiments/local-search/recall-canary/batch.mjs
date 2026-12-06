#!/usr/bin/env node
/**
 * Runs a registered batch of subject runs: each run a process of its own (run-one.mjs), at most eight at a time,
 * each with the run's own deadline and a hard one of the driver. A run whose record exists is never run again.
 * Every started run is written to the ledger first; the ledger's length is the count against the bound of 150.
 * Start it detached from the shell (`setsid -f`), so that it does not end with the command that started it.
 *
 *   node batch.mjs --batch canary|pilot|counted --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --prepared PREPARED_DIRECTORY \
 *     --auth PI_AUTH_FILE --gateway-extension PATH --concurrency N
 */
import { spawn } from 'node:child_process';
import { appendFileSync, existsSync, mkdirSync, readFileSync } from 'node:fs';
import { loadavg } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { planOf } from './plans.mjs';
import { MAX_CONCURRENT_RUNS, MAX_SUBJECT_RUNS, RUN_DEADLINE_MS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const RUNS_DIRECTORY = join(HERE, 'runs');
/** Beside the scripts, not among the runs: the ledger is committed also where the runs are kept elsewhere. */
const LEDGER_FILE = join(HERE, 'ledger.jsonl');
/** What the driver gives a run beyond the run's own deadline before it ends the process. */
const HARD_DEADLINE_GRACE_MS = 240_000;
const STDERR_TAIL_UNITS = 1500;

const NAMES = ['batch', 'pi', 'extensions', 'prepared', 'auth', 'gateway-extension', 'concurrency'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node batch.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const concurrency = Number(options.concurrency);
if (!Number.isSafeInteger(concurrency) || concurrency < 1 || concurrency > MAX_CONCURRENT_RUNS) throw new Error(`concurrency is 1 to ${MAX_CONCURRENT_RUNS}`);
const directory = join(RUNS_DIRECTORY, options.batch);
mkdirSync(directory, { recursive: true });
const ledgerLength = () => existsSync(LEDGER_FILE) ? readFileSync(LEDGER_FILE, 'utf8').split('\n').filter((line) => line !== '').length : 0;

const plan = planOf(options.batch).filter((run) => !existsSync(join(directory, `${run.id}.json`)));
if (ledgerLength() + plan.length > MAX_SUBJECT_RUNS) throw new Error(`the batch has ${plan.length} runs to start and the ledger ${ledgerLength()}: above the bound of ${MAX_SUBJECT_RUNS}`);
let next = 0;
const started = Date.now();

function runOne(run) {
  const recordFile = join(directory, `${run.id}.json`);
  appendFileSync(LEDGER_FILE, `${JSON.stringify({ id: run.id, batch: options.batch, startedAt: new Date().toISOString() })}\n`);
  const provider = run.subject === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
  const child = spawn(process.execPath, [join(HERE, 'run-one.mjs'), '--pi', options.pi, '--extensions', options.extensions, '--prepared', options.prepared, '--record', recordFile,
    '--run', run.id, '--subject', run.subject, '--arm', run.arm, '--journal', run.journal ? 'yes' : 'no', '--question', run.question, '--prompt', run.prompt, ...provider, '--dry', 'no'], { stdio: ['ignore', 'ignore', 'pipe'] });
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
      console.log(JSON.stringify({ at: new Date().toISOString(), load: loadavg()[0], ...line }));
      done();
    });
  });
}

await Promise.all(Array.from({ length: concurrency }, async () => {
  while (next < plan.length) await runOne(plan[next++]);
}));
console.log(JSON.stringify({ batch: options.batch, started: next, planned: plan.length, minutes: (Date.now() - started) / 60_000, ledger: ledgerLength() }));
