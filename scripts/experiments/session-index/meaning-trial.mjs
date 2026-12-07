#!/usr/bin/env node
/**
 * The session index's search by meaning over every session file of this host: what it costs to embed the
 * conversation and to keep it embedded, what a question in the mode `hybrid` costs, and what the mode finds
 * against `words`, with targets that need no reading of a session by a person or a model: the names of sessions
 * (a name is not indexed) and quotes of eight consecutive words. Read-only on the sessions, numbers only.
 *
 *   bundle=$(nix build --no-link --print-out-paths .#ponygirls-pi-extensions)
 *   nice -n 19 node meaning-trial.mjs --extensions "$bundle" [--deadline-minutes 120] [--agent-directory DIR]
 *
 * The worker is the extension's own, started as a session starts it: it reads the search settings of the agent
 * directory itself and sends text to the embedding service that they name and to nowhere else. The index lives
 * in a directory made with mkdtemp under $XDG_RUNTIME_DIR (never elsewhere), mode 0700, which is removed when the
 * process ends, on a failure and on a signal too. It prints counts, sizes, times and shares: never a path, a name,
 * an id, an address or a word of content.
 */
import { chmodSync, closeSync, fstatSync, mkdtempSync, openSync, readFileSync, readdirSync, rmSync, statSync } from 'node:fs';
import { homedir, loadavg } from 'node:os';
import { join } from 'node:path';
import { monitorEventLoopDelay, performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node meaning-trial.mjs --extensions PI_EXTENSIONS_BUNDLE [--deadline-minutes 120] [--agent-directory DIR] [--names 600] [--quotes 200] [--questions 50] [--seed 20261206]';
/** The conversation alone is embedded and ranked, so the trial indexes the conversation alone: `words` is asked
 *  of the same text as `hybrid`. */
const SETTING = 'conversation-only';
const POLL_MILLISECONDS = 2_000;
/** The state of the vectors is read this often while the worker embeds: reading it counts every vector. */
const STATE_EVERY_POLLS = 15;
const REST_SECONDS = 30;
const QUOTE_WORDS = 8;
const FIRST_SESSIONS = [3, 10];
const QUESTION_LIMIT = 10;
const Z95 = 1.96;
const megabytes = (bytes) => (bytes / 1e6).toFixed(1);
const seconds = (milliseconds) => (milliseconds / 1000).toFixed(1);
const sum = (values) => values.reduce((total, value) => total + value, 0);
const sleep = (milliseconds) => new Promise((resolve) => { setTimeout(resolve, milliseconds); });
const load = () => loadavg().map((value) => value.toFixed(1)).join(' ');
const percent = (share) => (100 * share).toFixed(1);
const median = (values) => { const sorted = [...values].sort((a, b) => a - b); return sorted.length === 0 ? NaN : sorted[Math.floor((sorted.length - 1) / 2)]; };

function argumentsOf(argv) {
  const options = { extensions: null, deadlineMinutes: 120, agentDirectory: join(homedir(), '.pi', 'agent'), names: 600, quotes: 200, questions: 50, seed: 20261206 };
  const numbers = { '--deadline-minutes': 'deadlineMinutes', '--names': 'names', '--quotes': 'quotes', '--questions': 'questions', '--seed': 'seed' };
  for (let at = 0; at < argv.length; at++) {
    if (argv[at] === '--extensions') options.extensions = argv[++at];
    else if (argv[at] === '--agent-directory') options.agentDirectory = argv[++at];
    else if (argv[at] in numbers) options[numbers[argv[at]]] = Number(argv[++at]);
    else throw new Error(USAGE);
  }
  if (options.extensions === null) throw new Error(USAGE);
  return options;
}
const options = argumentsOf(process.argv.slice(2));
const moduleOf = (name) => import(pathToFileURL(join(options.extensions, 'ponygirls-session-index', 'src', name)).href);
const { startWorker } = await moduleOf('worker-host.ts');
const { openSessionIndex } = await moduleOf('session-index.ts');
const { repositoryRedaction } = await moduleOf('redaction.ts');
const { meaningState } = await moduleOf('meaning-state.ts');
const { nodeMeaning, rank } = await moduleOf('ranked.ts');
const { find, identityOfFile } = await moduleOf('asked.ts');
const { ask, QUESTION_THREAD, WALL_CLOCK } = await moduleOf('asking.ts');
const { QUESTION_BOUND_MILLISECONDS, CHECKING_SHARE } = await moduleOf('question.ts');
const { GRAPH_DIRECTORY } = await moduleOf('embedding.ts');
const { linesOf } = await moduleOf('lines.ts');
const { readEntry, bodyOf } = await moduleOf('parts.ts');
const { keyOf } = await moduleOf('keys.ts');

const runtime = process.env.XDG_RUNTIME_DIR;
if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set: the index is built nowhere else');
const scratch = mkdtempSync(join(runtime, 'session-index-meaning-trial-'));
chmodSync(scratch, 0o700);
const live = new Set();
// A worker that is being killed may still write while the directory is removed: the removal is tried again.
process.on('exit', () => { for (const pid of live) { try { process.kill(pid, 'SIGKILL'); } catch { /* ended already */ } } rmSync(scratch, { recursive: true, force: true, maxRetries: 50, retryDelay: 100 }); });
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));
const began = performance.now();
const deadline = began + options.deadlineMinutes * 60_000;
const beforeDeadline = () => { if (performance.now() > deadline) throw new Error('the deadline of the trial has passed'); };
const since = () => seconds(performance.now() - began);

const directoryBytes = (directory) => { try { return sum(readdirSync(directory).map((name) => statSync(join(directory, name)).size)); } catch { return 0; } };
/** Resident memory now and at its peak in bytes, and processor time in seconds, of a process; null when it has ended. */
function processCost(pid) {
  try {
    const status = readFileSync(`/proc/${pid}/status`, 'utf8');
    const field = (name) => Number(new RegExp(`^${name}:\\s+(\\d+) kB$`, 'm').exec(status)[1]) * 1024;
    const fields = readFileSync(`/proc/${pid}/stat`, 'utf8').split(') ')[1].split(' ');
    return { residentBytes: field('VmRSS'), peakBytes: field('VmHWM'), cpuSeconds: (Number(fields[11]) + Number(fields[12])) / 100 };
  } catch { return null; }
}
const delaysOf = (histogram) => `median ${(histogram.percentile(50) / 1e6).toFixed(1)}, p99 ${(histogram.percentile(99) / 1e6).toFixed(1)}, longest ${(histogram.max / 1e6).toFixed(1)}`;

/** A generator of numbers below 1 from a seed (mulberry32): the samples are the same at every run on the same index. */
function randomOf(seed) {
  let state = seed >>> 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let mixed = Math.imul(state ^ (state >>> 15), 1 | state);
    mixed = (mixed + Math.imul(mixed ^ (mixed >>> 7), 61 | mixed)) ^ mixed;
    return ((mixed ^ (mixed >>> 14)) >>> 0) / 4294967296;
  };
}
function shuffled(values, random) {
  const order = [...values];
  for (let at = order.length - 1; at > 0; at--) { const other = Math.floor(random() * (at + 1)); [order[at], order[other]] = [order[other], order[at]]; }
  return order;
}
/** The Wilson interval of a share, at 95 %. */
function wilson(hits, n) {
  if (n === 0) return [NaN, NaN];
  const share = hits / n;
  const centre = (share + Z95 ** 2 / (2 * n)) / (1 + Z95 ** 2 / n);
  const half = (Z95 * Math.sqrt(share * (1 - share) / n + Z95 ** 2 / (4 * n ** 2))) / (1 + Z95 ** 2 / n);
  return [centre - half, centre + half];
}
/** The difference of two shares over the same questions, with its interval at 95 %: of the questions that one
 *  answered and the other did not, `onlyFirst` and `onlySecond`. */
function pairedDifference(onlyFirst, onlySecond, n) {
  const difference = (onlyFirst - onlySecond) / n;
  const error = Math.sqrt(onlyFirst + onlySecond - (onlyFirst - onlySecond) ** 2 / n) / n;
  return { difference, low: difference - Z95 * error, high: difference + Z95 * error };
}

const redaction = repositoryRedaction();
const root = join(scratch, 'index');
const sources = nodeMeaning(options.agentDirectory, root, new AbortController().signal, () => Date.now());
console.log(`setting ${SETTING}; deadline ${options.deadlineMinutes} min; load at the start ${load()}`);

// ------------------------------------------------------------------------------------------- 1. index and embed
const histogram = monitorEventLoopDelay({ resolution: 1 });
histogram.enable();
const hostBefore = process.cpuUsage();
const worker = startWorker({ root, agentDirectory: options.agentDirectory, setting: SETTING });
live.add(worker.pid);
let ended = null;
void worker.exited.then((exit) => { ended = exit; live.delete(worker.pid); });
let index = null;
let indexedAt = null;
let indexedBytes = 0;
let embeddingFrom = null;
const resident = [];
let state = null;
for (let polls = 1; ; polls++) {
  await sleep(POLL_MILLISECONDS);
  beforeDeadline();
  if (ended !== null) throw new Error(`the worker ended by itself with ${ended.signal ?? `code ${ended.code}`}`);
  if (index === null) { try { index = openSessionIndex(root, redaction); } catch { continue; } }
  const lease = index.catalogue.lease();
  const progress = index.catalogue.progress(SETTING);
  if (indexedAt === null) {
    // The first look is over when the worker begins to embed or to wait: every file that was there has been read.
    if (lease === null || !index.built() || (lease.doing !== 'embedding' && lease.doing !== 'waiting')) continue;
    indexedAt = performance.now();
    indexedBytes = directoryBytes(join(root, 'conversation'));
    const cost = processCost(worker.pid);
    const files = index.catalogue.files();
    console.log(`\n1. the conversation indexed: ${files.length} session files; ${seconds(indexedAt - began)} s; index directory ${megabytes(indexedBytes)} MB; worker peak resident ${megabytes(cost.peakBytes)} MB, processor ${cost.cpuSeconds.toFixed(0)} s; unread then ${progress.unread.files} files; load ${load()}`);
    state = await meaningState(root, sources);
    if (state === null || state.service !== true) throw new Error('the search settings of the agent directory name no embedding service: nothing would be embedded');
    embeddingFrom = { at: performance.now(), withVector: state.withVector ?? 0 };
  }
  const cost = processCost(worker.pid);
  if (lease !== null && lease.doing === 'embedding') resident.push(cost.residentBytes);
  if (polls % STATE_EVERY_POLLS === 0) {
    state = await meaningState(root, sources);
    console.log(`   ${since()} s: ${state.withVector} of ${state.chunks} chunks have a vector; worker resident ${megabytes(cost.residentBytes)} MB; saved graph ${state.graph === null || state.graph.saved === null ? 'none' : `${state.graph.saved.vectors} vectors`}; the worker's last count ${state.recorded.unembedded} without a vector; load ${load()}`);
  }
  // The worker's own word, recorded under its lease: a step found nothing left to embed.
  if (index.catalogue.embedding().complete) break;
}
const embeddedAt = performance.now();
state = await meaningState(root, sources);
const embedCost = processCost(worker.pid);
const embeddedSeconds = (embeddedAt - embeddingFrom.at) / 1000;
const embedded = state.withVector - embeddingFrom.withVector;
const conversationBytes = directoryBytes(join(root, 'conversation'));
const graphBytes = directoryBytes(join(root, GRAPH_DIRECTORY));
console.log(`\n2. the conversation embedded: ${state.withVector} of ${state.chunks} chunks have a vector (${state.chunks - state.withVector} have none); model of ${state.model.dimensions} dimensions`);
console.log(`   ${embedded} chunks in ${embeddedSeconds.toFixed(0)} s (${(embeddedSeconds / 60).toFixed(1)} min): ${(embedded / embeddedSeconds).toFixed(1)} chunks a second; load ${load()}`);
console.log(`   on disk: the conversation index ${megabytes(conversationBytes)} MB, of which ${megabytes(conversationBytes - indexedBytes)} MB came with the vectors; the saved graph ${megabytes(graphBytes)} MB (${state.graph.saved === null ? 'none saved' : `${state.graph.saved.vectors} vectors, ${megabytes(state.graph.saved.bytes)} MB`}); ${state.graph.newer} vectors newer than it`);
console.log(`   the worker: resident while it embedded median ${megabytes(median(resident))} MB, largest ${megabytes(Math.max(...resident))} MB, peak ${megabytes(embedCost.peakBytes)} MB; processor ${embedCost.cpuSeconds.toFixed(0)} s`);
console.log(`   what the worker recorded: complete ${state.recorded.complete}, ${state.recorded.unembedded} chunks without a vector at its last count, a failure of embedding ${state.recorded.failure === null ? 'none' : 'one'}`);
histogram.disable();
const hostCpu = process.cpuUsage(hostBefore);
console.log(`   the process that hosts the worker, from the start to here: event loop late by ms ${delaysOf(histogram)}; processor ${((hostCpu.user + hostCpu.system) / 1e6).toFixed(1)} s (with this trial's polling); resident ${megabytes(process.memoryUsage().rss)} MB`);

await sleep(REST_SECONDS * 1000);
const restBefore = processCost(worker.pid);
await sleep(REST_SECONDS * 1000);
const restAfter = processCost(worker.pid);
console.log(`   the worker at rest: resident ${megabytes(restAfter.residentBytes)} MB; processor ${((restAfter.cpuSeconds - restBefore.cpuSeconds) / REST_SECONDS * 100).toFixed(1)} % of one over ${REST_SECONDS} s`);

// ------------------------------------------------------------------------------------------------- 3. the samples
const random = randomOf(options.seed);
const files = index.catalogue.files();
const named = files.filter((file) => file.name !== null && file.name.trim() !== '');
const timesNamed = new Map();
for (const file of named) timesNamed.set(file.name, (timesNamed.get(file.name) ?? 0) + 1);
const sessionsOfId = new Map();
for (const file of files) sessionsOfId.set(file.session, (sessionsOfId.get(file.session) ?? 0) + 1);
// A name that two sessions have, and a session id that two files have, name no one target.
const nameable = named.filter((file) => timesNamed.get(file.name) === 1 && sessionsOfId.get(file.session) === 1);
const nameSample = shuffled(nameable, random).slice(0, options.names);
const heldOutFrom = Math.floor(nameSample.length / 2);
const nameTasks = nameSample.map((file, at) => ({ query: file.name, target: file, heldOut: at >= heldOutFrom }));
console.log(`\n3. samples (seed ${options.seed}): ${named.length} session files have a name, ${nameable.length} of them a name and an id of their own; ${nameTasks.length} taken, the second half of them held out`);

/** The conversation parts of one session file as far as it was read, by the reader of the index. */
function conversationPartsOf(file) {
  let descriptor;
  try { descriptor = openSync(file.path, 'r'); } catch { return []; }
  try {
    const status = fstatSync(descriptor, { bigint: true });
    if (String(status.dev) !== file.device || String(status.ino) !== file.inode) return [];
    const parts = [];
    for (const line of linesOf(descriptor, 0, file.offset)) {
      for (const part of readEntry(line.bytes, redaction).parts) if (bodyOf(part.kind) === 'conversation') parts.push({ key: keyOf({ file: file.id, offset: line.offset, place: part.place }), text: part.text });
    }
    return parts;
  } finally {
    closeSync(descriptor);
  }
}
// A passage is drawn evenly from the conversation parts of the host: a file by its share of them, then a part of it.
const weights = files.map((file) => { const seen = index.catalogue.textSeenOf(file.id); return seen.user.parts + seen.assistant.parts + seen.summary.parts; });
const totalParts = sum(weights);
const quoteTasks = [];
let drawn = 0;
while (quoteTasks.length < options.quotes && drawn < options.quotes * 50) {
  drawn += 1;
  let at = Math.floor(random() * totalParts);
  let chosen = 0;
  while (chosen < files.length - 1 && at >= weights[chosen]) { at -= weights[chosen]; chosen += 1; }
  const file = files[chosen];
  if (sessionsOfId.get(file.session) !== 1) continue;
  const parts = conversationPartsOf(file);
  if (parts.length === 0) continue;
  const part = parts[Math.floor(random() * parts.length)];
  const words = part.text.split(/\s+/u).filter((word) => word !== '');
  if (words.length < QUOTE_WORDS) continue;
  const from = Math.floor(random() * (words.length - QUOTE_WORDS + 1));
  quoteTasks.push({ query: words.slice(from, from + QUOTE_WORDS).join(' '), target: file, heldOut: true });
}
console.log(`   ${totalParts} conversation parts in the catalogue; ${quoteTasks.length} quotes of ${QUOTE_WORDS} consecutive words, each of a part drawn evenly (${drawn} draws: a part of fewer words, or of a session id that two files have, was drawn again)`);

// ---------------------------------------------------------------------------------------- 4. what a question costs
const ALL = { project: null, session: null, after: null, before: null };
const questionOf = (mode, query, filter) => mode === 'hybrid'
  ? { kind: 'rank', query, agentDirectory: options.agentDirectory, filter, limit: QUESTION_LIMIT, offset: 0, view: null, setting: SETTING, ownFile: null }
  : { kind: 'find', query, mode, filter, limit: QUESTION_LIMIT, offset: 0, view: null, setting: SETTING, ownFile: null };
const timed = nameTasks.filter((task) => !task.heldOut && task.target.project !== null).slice(0, options.questions);
console.log(`\n4. a question through the tool's own process (bound ${QUESTION_BOUND_MILLISECONDS} ms), ${timed.length} names that are not held out, first page of ${QUESTION_LIMIT}; load ${load()}`);
for (const mode of ['hybrid', 'words']) {
  for (const scope of ['project', 'all']) {
    const times = [];
    const outcomes = { answered: 0, refused: 0, 'timed-out': 0, failed: 0 };
    for (const task of timed) {
      beforeDeadline();
      const started = performance.now();
      const outcome = await ask({ root, question: questionOf(mode, task.query, scope === 'project' ? { ...ALL, project: task.target.project } : ALL), projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: new AbortController().signal, clock: WALL_CLOCK });
      times.push(performance.now() - started);
      outcomes[outcome.kind === 'answered' && outcome.answer.kind === 'refused' ? 'refused' : outcome.kind] += 1;
    }
    console.log(`   ${mode}, scope ${scope}: ms median ${median(times).toFixed(0)}, longest ${Math.max(...times).toFixed(0)}; answered ${outcomes.answered}, refused ${outcomes.refused}, ended at the bound ${outcomes['timed-out']}, failed ${outcomes.failed}`);
  }
}

// ----------------------------------------------------------------------------------- 5. what each mode finds
/** The place of the target among the sessions of the first page, from 1; null where it is not there. The question
 *  has the time that the tool gives it before it stops what it can leave undone. */
async function placeOf(mode, task, filter) {
  const asking = { index, redaction, own: identityOfFile(null) };
  const until = Date.now() + QUESTION_BOUND_MILLISECONDS * CHECKING_SHARE;
  let answer;
  if (mode === 'hybrid') {
    const expiry = new AbortController();
    const timer = setTimeout(() => expiry.abort(), QUESTION_BOUND_MILLISECONDS * CHECKING_SHARE);
    try { answer = await rank(asking, questionOf(mode, task.query, filter), nodeMeaning(options.agentDirectory, root, expiry.signal, () => Date.now())); } finally { clearTimeout(timer); }
  } else answer = find(asking, questionOf(mode, task.query, filter), { over: () => Date.now() >= until });
  if (answer.kind === 'refused') return { place: null, refused: true };
  const at = answer.hits.findIndex((hit) => hit.session.session === task.target.session);
  return { place: at < 0 ? null : at + 1, refused: false };
}

async function measured(title, tasks) {
  console.log(`\n${title}: ${tasks.length} questions; load ${load()}`);
  for (const scope of ['all', 'project']) {
    const asked = scope === 'project' ? tasks.filter((task) => task.target.project !== null) : tasks;
    const places = { words: [], hybrid: [] };
    const refused = { words: 0, hybrid: 0 };
    for (const task of asked) {
      beforeDeadline();
      for (const mode of ['words', 'hybrid']) {
        const found = await placeOf(mode, task, scope === 'project' ? { ...ALL, project: task.target.project } : ALL);
        places[mode].push(found.place);
        if (found.refused) refused[mode] += 1;
      }
    }
    for (const first of FIRST_SESSIONS) {
      const within = (mode) => places[mode].map((place) => place !== null && place <= first);
      const [words, hybrid] = [within('words'), within('hybrid')];
      const line = (mode, hits) => { const [low, high] = wilson(hits.filter(Boolean).length, asked.length); return `${mode} ${percent(hits.filter(Boolean).length / asked.length)} % (${percent(low)} to ${percent(high)})`; };
      const onlyHybrid = hybrid.filter((hit, at) => hit && !words[at]).length;
      const onlyWords = words.filter((hit, at) => hit && !hybrid[at]).length;
      const paired = pairedDifference(onlyHybrid, onlyWords, asked.length);
      console.log(`   scope ${scope}, n ${asked.length}, target among the first ${first} sessions: ${line('words', words)}; ${line('hybrid', hybrid)}; hybrid less words ${percent(paired.difference)} points (${percent(paired.low)} to ${percent(paired.high)}); only hybrid ${onlyHybrid}, only words ${onlyWords}`);
    }
    console.log(`   scope ${scope}: refused words ${refused.words}, hybrid ${refused.hybrid}`);
  }
}
await measured('5. names, held out', nameTasks.filter((task) => task.heldOut));
await measured('6. names, not held out', nameTasks.filter((task) => !task.heldOut));
await measured('7. quotes', quoteTasks);

// ------------------------------------------------------------------------------------------------------ the end
const stopping = performance.now();
const exit = await worker.stop();
live.delete(worker.pid);
index.close();
console.log(`\n8. the worker told to stop: ended after ${seconds(performance.now() - stopping)} s with ${exit.signal ?? `code ${exit.code}`}; the saved graph then ${megabytes(directoryBytes(join(root, GRAPH_DIRECTORY)))} MB`);
console.log(`the trial took ${since()} s; load at the end ${load()}`);
process.exit(0);
