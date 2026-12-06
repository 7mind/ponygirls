#!/usr/bin/env node
/**
 * Runs a registered batch of subject runs: each run a process of its own (run-one.mjs), at most eight at a time,
 * each with the run's own deadline and a hard one of the driver. A run whose record exists is never run again.
 * Every started run is written to the ledger first; the ledger's length is the count against the bound of 600.
 *
 *   node batch.mjs --batch canary|pilot|counted --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --prepared PREPARED_DIRECTORY \
 *     --operation-url URL --manifest-url URL --key-file PATH --auth PI_AUTH_FILE --gateway-extension PATH --concurrency N
 *
 * A run in which the embedding service or the hybrid mode failed stops the batch: no further run is started.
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
export const RUNS_DIRECTORY = join(HERE, 'runs');
export const LEDGER_FILE = join(RUNS_DIRECTORY, 'ledger.jsonl');
/** What the driver gives a run beyond the run's own deadline before it ends the process. */
const HARD_DEADLINE_GRACE_MS = 240_000;
/** What an answer of the tool says when the embedding service or the hybrid mode failed. */
const STDERR_TAIL_UNITS = 1500;
const SERVICE_FAILURE = /could not be embedded|no manifest is adopted|hybrid search is unavailable|the service has not said/i;

const NAMES = ['batch', 'pi', 'extensions', 'prepared', 'operation-url', 'manifest-url', 'key-file', 'auth', 'gateway-extension', 'concurrency'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node batch.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const concurrency = Number(options.concurrency);
if (!Number.isSafeInteger(concurrency) || concurrency < 1 || concurrency > MAX_CONCURRENT_RUNS) throw new Error(`concurrency is 1 to ${MAX_CONCURRENT_RUNS}`);
const directory = join(RUNS_DIRECTORY, options.batch);
mkdirSync(directory, { recursive: true });
const ledgerLength = () => existsSync(LEDGER_FILE) ? readFileSync(LEDGER_FILE, 'utf8').split('\n').filter((line) => line !== '').length : 0;

const plan = planOf(options.batch).filter((run) => !existsSync(join(directory, `${run.id}.json`)));
if (ledgerLength() + plan.length > MAX_SUBJECT_RUNS) throw new Error(`the batch has ${plan.length} runs to start and the ledger ${ledgerLength()}: above the bound of ${MAX_SUBJECT_RUNS}`);
let halted = null;
let next = 0;
const started = Date.now();

function runOne(run) {
  const recordFile = join(directory, `${run.id}.json`);
  appendFileSync(LEDGER_FILE, `${JSON.stringify({ id: run.id, batch: options.batch, startedAt: new Date().toISOString() })}\n`);
  const provider = run.subject === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
  const child = spawn(process.execPath, [join(HERE, 'run-one.mjs'), '--pi', options.pi, '--extensions', options.extensions, '--prepared', options.prepared, '--record', recordFile,
    '--run', run.id, '--subject', run.subject, '--arm', run.arm, '--history', run.history, '--question', run.question, '--prompt', run.prompt,
    '--operation-url', options['operation-url'], '--manifest-url', options['manifest-url'], '--key-file', options['key-file'], ...provider, '--dry', 'no'], { stdio: ['ignore', 'ignore', 'pipe'] });
  // What a run's process wrote to its error stream, of which the end is logged where the run left no record (amendment 2).
  let complaint = '';
  child.stderr.on('data', (chunk) => { complaint = `${complaint}${chunk}`.slice(-STDERR_TAIL_UNITS); });
  return new Promise((done) => {
    const hard = setTimeout(() => child.kill('SIGKILL'), RUN_DEADLINE_MS + HARD_DEADLINE_GRACE_MS);
    child.on('close', () => {
      clearTimeout(hard);
      let line = { id: run.id, status: 'no record: the process was ended or failed before it wrote one', stderr: complaint };
      if (existsSync(recordFile)) {
        const record = JSON.parse(readFileSync(recordFile, 'utf8'));
        const failures = [...record.errors, ...record.messages.filter((message) => message.role === 'toolResult' && message.isError).map((message) => message.text)].filter((text) => SERVICE_FAILURE.test(text) || text.includes('indexes are not whole'));
        if (failures.length > 0 && halted === null) halted = `${run.id}: ${failures[0].slice(0, 300)}`;
        line = { id: run.id, status: record.status, requests: record.requests, seconds: Math.round(record.run.durationMs / 1000), errors: record.errors };
      }
      console.log(JSON.stringify({ at: new Date().toISOString(), load: loadavg()[0], ...line }));
      done();
    });
  });
}

await Promise.all(Array.from({ length: concurrency }, async () => {
  while (next < plan.length && halted === null) await runOne(plan[next++]);
}));
console.log(JSON.stringify({ batch: options.batch, started: next, planned: plan.length, halted, minutes: (Date.now() - started) / 60_000, ledger: ledgerLength() }));
process.exitCode = halted === null ? 0 : 1;
