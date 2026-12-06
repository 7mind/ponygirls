#!/usr/bin/env node
/**
 * Runs a registered batch of subject runs, as the first canary's driver does (../recall-canary/batch.mjs): each run
 * a process of its own (run-one.mjs), at most eight at a time, each with the run's own deadline and a hard one of the
 * driver; a run whose record exists is never run again; every started run is written to the ledger first. What
 * differs: the runs of class F are started together after all others, each holds once its session has connected to
 * the servers, the driver then has the Haystack server stopped (CONTROL/stop-haystack) and the runs go on; when they
 * have ended the server is started again (CONTROL/start-haystack).
 *
 *   node batch.mjs --batch canary|pilot|counted --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --prepared PREPARED_DIRECTORY \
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
const RUNS_DIRECTORY = join(HERE, 'runs');
const LEDGER_FILE = join(HERE, 'ledger.jsonl');
const HARD_DEADLINE_GRACE_MS = 240_000;
const STDERR_TAIL_UNITS = 1500;
/** How long the driver waits for the held runs to connect, and for the server to stop or start. */
const HOLD_WAIT_MS = 120_000;

const NAMES = ['batch', 'pi', 'extensions', 'prepared', 'control', 'auth', 'gateway-extension', 'concurrency'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node batch.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const concurrency = Number(options.concurrency);
if (!Number.isSafeInteger(concurrency) || concurrency < 1 || concurrency > MAX_CONCURRENT_RUNS) throw new Error(`concurrency is 1 to ${MAX_CONCURRENT_RUNS}`);
const directory = join(RUNS_DIRECTORY, options.batch);
mkdirSync(directory, { recursive: true });
const ledgerLength = () => existsSync(LEDGER_FILE) ? readFileSync(LEDGER_FILE, 'utf8').split('\n').filter((line) => line !== '').length : 0;
const control = (name) => join(options.control, name);
const waitFor = async (what, check, ms) => { const end = Date.now() + ms; while (!check()) { if (Date.now() > end) return false; await new Promise((done) => setTimeout(done, 200)); } return true; };

const plan = planOf(options.batch).filter((run) => !existsSync(join(directory, `${run.id}.json`)));
if (ledgerLength() + plan.length > MAX_SUBJECT_RUNS) throw new Error(`the batch has ${plan.length} runs to start and the ledger ${ledgerLength()}: above the bound of ${MAX_SUBJECT_RUNS}`);
const healthy = plan.filter((run) => !run.down);
const down = plan.filter((run) => run.down);
if (down.length > MAX_CONCURRENT_RUNS) throw new Error(`${down.length} runs of class F: they run together, at most ${MAX_CONCURRENT_RUNS}`);
if (!existsSync(control('state.json')) || existsSync(control('haystack-stopped'))) throw new Error('the services are not up, or the Haystack server is stopped');
let next = 0;
const started = Date.now();

function runOne(run) {
  const recordFile = join(directory, `${run.id}.json`);
  appendFileSync(LEDGER_FILE, `${JSON.stringify({ id: run.id, batch: options.batch, startedAt: new Date().toISOString() })}\n`);
  const provider = run.subject === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
  const child = spawn(process.execPath, [join(HERE, 'run-one.mjs'), '--pi', options.pi, '--extensions', options.extensions, '--prepared', options.prepared, '--state', control('state.json'), '--record', recordFile,
    '--run', run.id, '--subject', run.subject, '--arm', run.arm, '--hold', run.down ? options.control : 'none', '--question', run.question, '--prompt', run.prompt, ...provider, '--dry', 'no'], { stdio: ['ignore', 'ignore', 'pipe'] });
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
  while (next < healthy.length) await runOne(healthy[next++]);
}));
if (down.length > 0) {
  const running = down.map(runOne);
  // Every held run writes its mark once its session has the servers' tools; a run that fails before that writes a record instead.
  const settled = await waitFor('the held runs', () => down.every((run) => existsSync(control(`ready-${run.id}`)) || existsSync(join(directory, `${run.id}.json`))), HOLD_WAIT_MS);
  console.log(JSON.stringify({ at: new Date().toISOString(), held: down.filter((run) => existsSync(control(`ready-${run.id}`))).length, of: down.length, settled }));
  writeFileSync(control('stop-haystack'), '');
  const stopped = await waitFor('the Haystack server stops', () => existsSync(control('haystack-stopped')), HOLD_WAIT_MS);
  console.log(JSON.stringify({ at: new Date().toISOString(), haystackStopped: stopped }));
  await Promise.all(running);
  writeFileSync(control('start-haystack'), '');
  const again = await waitFor('the Haystack server starts again', () => existsSync(control('haystack-started')), HOLD_WAIT_MS);
  console.log(JSON.stringify({ at: new Date().toISOString(), haystackStartedAgain: again }));
}
console.log(JSON.stringify({ batch: options.batch, started: healthy.length + down.length, planned: plan.length, minutes: (Date.now() - started) / 60_000, ledger: ledgerLength() }));
