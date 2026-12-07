#!/usr/bin/env node
/**
 * What a worker of the session index pays on an index whose conversation is embedded already: a start (the graph
 * is resumed from its file, or built again where the file is not this engine's), the time until it records that
 * the embedding is complete, what it uses while live sessions go on being written, a stop, and a second start.
 * It runs on a private index that `meaning-trial.mjs` left, given with --root, which must lie under
 * $XDG_RUNTIME_DIR and is removed when this process ends. Read-only on the sessions, numbers only.
 *
 *   nice -n 19 node meaning-rest.mjs --extensions "$bundle" --root "$XDG_RUNTIME_DIR/…/index" [--rest-seconds 180]
 */
import { readFileSync, readdirSync, realpathSync, rmSync, statSync } from 'node:fs';
import { homedir, loadavg } from 'node:os';
import { dirname, join, sep } from 'node:path';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node meaning-rest.mjs --extensions PI_EXTENSIONS_BUNDLE --root INDEX_ROOT [--agent-directory DIR] [--rest-seconds 180] [--deadline-minutes 40]';
const SETTING = 'conversation-only';
const POLL_MILLISECONDS = 1_000;
const megabytes = (bytes) => (bytes / 1e6).toFixed(1);
const seconds = (milliseconds) => (milliseconds / 1000).toFixed(1);
const sum = (values) => values.reduce((total, value) => total + value, 0);
const sleep = (milliseconds) => new Promise((resolve) => { setTimeout(resolve, milliseconds); });
const load = () => loadavg().map((value) => value.toFixed(1)).join(' ');

function argumentsOf(argv) {
  const options = { extensions: null, root: null, agentDirectory: join(homedir(), '.pi', 'agent'), restSeconds: 180, deadlineMinutes: 40 };
  for (let at = 0; at < argv.length; at++) {
    if (argv[at] === '--extensions') options.extensions = argv[++at];
    else if (argv[at] === '--root') options.root = argv[++at];
    else if (argv[at] === '--agent-directory') options.agentDirectory = argv[++at];
    else if (argv[at] === '--rest-seconds') options.restSeconds = Number(argv[++at]);
    else if (argv[at] === '--deadline-minutes') options.deadlineMinutes = Number(argv[++at]);
    else throw new Error(USAGE);
  }
  if (options.extensions === null || options.root === null) throw new Error(USAGE);
  return options;
}
const options = argumentsOf(process.argv.slice(2));
const runtime = process.env.XDG_RUNTIME_DIR;
if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set');
const root = realpathSync(options.root);
if (!root.startsWith(realpathSync(runtime) + sep)) throw new Error('the index must lie under $XDG_RUNTIME_DIR: it is removed when this process ends');
const moduleOf = (name) => import(pathToFileURL(join(options.extensions, 'ponygirls-session-index', 'src', name)).href);
const { startWorker } = await moduleOf('worker-host.ts');
const { readCatalogue } = await moduleOf('catalogue.ts');
const { readMeaning } = await moduleOf('meaning-state.ts');
const { GRAPH_DIRECTORY } = await moduleOf('embedding.ts');

const live = new Set();
process.on('exit', () => { for (const pid of live) { try { process.kill(pid, 'SIGKILL'); } catch { /* ended already */ } } rmSync(dirname(root), { recursive: true, force: true, maxRetries: 50, retryDelay: 100 }); });
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));
const deadline = performance.now() + options.deadlineMinutes * 60_000;
const beforeDeadline = () => { if (performance.now() > deadline) throw new Error('the deadline has passed'); };
const directoryBytes = (directory) => { try { return sum(readdirSync(directory).map((name) => statSync(join(directory, name)).size)); } catch { return 0; } };
function processCost(pid) {
  const status = readFileSync(`/proc/${pid}/status`, 'utf8');
  const fields = readFileSync(`/proc/${pid}/stat`, 'utf8').split(') ')[1].split(' ');
  return { residentBytes: Number(/^VmRSS:\s+(\d+) kB$/m.exec(status)[1]) * 1024, cpuSeconds: (Number(fields[11]) + Number(fields[12])) / 100 };
}
/** What the catalogue says now: the worker's record of the embedding, and its word in the lease. */
function recorded() {
  const catalogue = readCatalogue(root);
  try { return { embedding: catalogue.embedding(), lease: catalogue.lease() }; } finally { catalogue.close(); }
}
const stateLine = (state) => `${state.withVector} of ${state.chunks} chunks have a vector; saved graph ${state.graph.saved === null ? `none (${state.graph.unusable})` : `generation ${state.graph.saved.generation}, ${state.graph.saved.vectors} vectors`}, ${state.graph.newer} newer than it`;

async function started(title) {
  const state = await readMeaning({ root, agentDirectory: options.agentDirectory });
  console.log(`\n${title}: before the start, ${stateLine(state)}; recorded complete ${state.recorded.complete}; load ${load()}`);
  const began = performance.now();
  const worker = startWorker({ root, agentDirectory: options.agentDirectory, setting: SETTING });
  live.add(worker.pid);
  let ended = false;
  void worker.exited.then(() => { ended = true; live.delete(worker.pid); });
  let holdsAt = null;
  for (;;) {
    await sleep(POLL_MILLISECONDS);
    beforeDeadline();
    if (ended) throw new Error('the worker ended by itself');
    const now = recorded();
    if (now.lease === null || now.lease.pid !== worker.pid) continue;
    if (holdsAt === null) holdsAt = performance.now();
    if (now.embedding.complete) break;
  }
  const cost = processCost(worker.pid);
  const after = await readMeaning({ root, agentDirectory: options.agentDirectory });
  console.log(`   the worker recorded "complete" ${seconds(performance.now() - began)} s after its start (${seconds(holdsAt - began)} s to the lease); processor ${cost.cpuSeconds.toFixed(1)} s; resident ${megabytes(cost.residentBytes)} MB`);
  console.log(`   then ${stateLine(after)}; ${after.recorded.unembedded} chunks without a vector at its count, which cannot be embedded; the graph's directory ${megabytes(directoryBytes(join(root, GRAPH_DIRECTORY)))} MB`);
  return worker;
}

async function rested(worker) {
  const before = processCost(worker.pid);
  const began = performance.now();
  let polls = 0;
  let incomplete = 0;
  let turns = 0;
  let was = true;
  const doing = {};
  const resident = [];
  while (performance.now() - began < options.restSeconds * 1000) {
    await sleep(POLL_MILLISECONDS);
    const now = recorded();
    polls += 1;
    if (!now.embedding.complete) incomplete += 1;
    if (was && !now.embedding.complete) turns += 1;
    was = now.embedding.complete;
    if (now.lease !== null) doing[now.lease.doing] = (doing[now.lease.doing] ?? 0) + 1;
    resident.push(processCost(worker.pid).residentBytes);
  }
  const after = processCost(worker.pid);
  const elapsed = (performance.now() - began) / 1000;
  console.log(`   ${elapsed.toFixed(0)} s while the host's sessions were written: the worker's processor ${(100 * (after.cpuSeconds - before.cpuSeconds) / elapsed).toFixed(1)} % of one; resident ${megabytes(Math.max(...resident))} MB at most; load ${load()}`);
  console.log(`   the embedding went from complete to not complete ${turns} times (text was put or removed) and was not complete at ${incomplete} of ${polls} looks of this script; the worker's word in the lease: ${Object.entries(doing).map(([word, count]) => `${word} ${count}`).join(', ')}`);
}

async function stopped(worker) {
  const began = performance.now();
  const exit = await worker.stop();
  live.delete(worker.pid);
  const state = await readMeaning({ root, agentDirectory: options.agentDirectory });
  console.log(`   told to stop: ended after ${seconds(performance.now() - began)} s with ${exit.signal ?? `code ${exit.code}`}; then ${stateLine(state)}`);
}

const first = await started('1. a worker of this version on the index that the trial left');
await rested(first);
await stopped(first);
const second = await started('2. a second worker, on the graph that the first saved');
await rested(second);
await stopped(second);
process.exit(0);
