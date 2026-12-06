#!/usr/bin/env node
/**
 * The session index's worker over every session file of this host: what the first build costs, whether the index
 * holds exactly what an independent count of the same files finds, what a second look costs, whether a worker that
 * is killed in the middle and started again arrives at the same, and what the process that hosts the worker pays.
 * Read-only on the sessions, numbers only.
 *
 *   bundle=$(nix build --no-link --print-out-paths .#ponygirls-pi-extensions)
 *   nice -n 10 node worker-trial.mjs --extensions "$bundle" [--deadline-minutes 50]
 *   nice -n 10 node worker-trial.mjs --extensions "$bundle" --decide 90     # a thread or a process: the host's event loop under each
 *
 * The index lives in a directory made with mkdtemp under $XDG_RUNTIME_DIR (never elsewhere), mode 0700, which is
 * removed when the process ends, on a failure and on a signal too. It prints counts, sizes and times: never a path,
 * a name, an id or a word of content.
 */
import { execFile } from 'node:child_process';
import { chmodSync, closeSync, mkdtempSync, openSync, readFileSync, readSync, readdirSync, rmSync, statSync } from 'node:fs';
import { homedir, loadavg } from 'node:os';
import { join } from 'node:path';
import { monitorEventLoopDelay, performance } from 'node:perf_hooks';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { promisify } from 'node:util';
import { Worker, isMainThread, parentPort, workerData } from 'node:worker_threads';
import { partsOf } from './session-parts.mjs';

const USAGE = 'usage: node worker-trial.mjs --extensions PI_EXTENSIONS_BUNDLE [--deadline-minutes 50] [--decide SECONDS]';
const SETTING = 'conversation-and-main-activity';
const POLL_MILLISECONDS = 1_000;
/** The worker is killed when this share of the bytes that were unread at the start is read. */
const KILL_AT_SHARE = 0.5;
const RECOUNT_THREADS = 7;
const BASELINE_SECONDS = 30;
const LINE_FEED = 0x0a;
const READ_BYTES = 1 << 22;
/** The census's names of the kinds, and the catalogue's. */
const KINDS = { 'user text': 'user', 'assistant text': 'assistant', 'summary (compaction, branch)': 'summary', 'assistant thinking': 'thinking', 'tool call arguments': 'call', 'tool result text': 'result' };
const CONVERSATION = ['user', 'assistant', 'summary'];
const ACTIVITY = ['thinking', 'call', 'result'];
const megabytes = (bytes) => (bytes / 1e6).toFixed(1);
const seconds = (milliseconds) => (milliseconds / 1000).toFixed(1);
const sum = (values) => values.reduce((total, value) => total + value, 0);
const sleep = (milliseconds) => new Promise((resolve) => { setTimeout(resolve, milliseconds); });
const load = () => loadavg().map((value) => value.toFixed(1)).join(' ');
const moduleOf = (bundle, name) => import(pathToFileURL(join(bundle, 'ponygirls-session-index', 'src', name)).href);

// ----------------------------------------------------------------------------------------------------- threads
if (!isMainThread && workerData.role === 'recount') {
  // The parts of some files up to the offsets the catalogue holds, by the census's reader and not the index's.
  const { repositoryRedaction } = await moduleOf(workerData.bundle, 'redaction.ts');
  const redaction = repositoryRedaction();
  const buffer = Buffer.allocUnsafe(READ_BYTES);
  const results = [];
  for (const file of workerData.files) {
    const counts = Object.fromEntries(Object.values(KINDS).map((kind) => [kind, { parts: 0, bytes: 0 }]));
    let descriptor;
    try { descriptor = openSync(file.path, 'r'); } catch { results.push({ id: file.id, gone: true, counts }); continue; }
    try {
      let pending = [];
      let longest = 0;
      for (let position = 0; position < file.offset;) {
        const read = readSync(descriptor, buffer, 0, Math.min(buffer.length, file.offset - position), position);
        if (read === 0) break;
        let from = 0;
        for (let at = buffer.indexOf(LINE_FEED, from); at >= 0 && at < read; at = buffer.indexOf(LINE_FEED, from)) {
          const line = pending.length === 0 ? buffer.subarray(from, at) : Buffer.concat([...pending, buffer.subarray(from, at)]);
          pending = [];
          from = at + 1;
          longest = Math.max(longest, line.length);
          let entry;
          try { entry = JSON.parse(line.toString('utf8')); } catch { continue; }
          if (entry === null || typeof entry !== 'object' || Array.isArray(entry)) continue;
          // The census gives a call without arguments the text `null`; the index holds no text that is not in the file.
          if (Array.isArray(entry.message?.content)) entry.message.content = entry.message.content.filter((block) => block === null || typeof block !== 'object' || block.type !== 'toolCall' || 'arguments' in block);
          for (const part of partsOf(entry)) {
            const kind = KINDS[part.kind];
            if (kind === undefined || typeof part.text !== 'string') continue;
            const text = kind === 'call' ? redaction.json(JSON.parse(part.text)) : part.text === '' ? '' : redaction.text(part.text);
            if (text === null || text === '') continue;
            counts[kind].parts += 1;
            counts[kind].bytes += Buffer.byteLength(text, 'utf8');
          }
        }
        if (from < read) pending.push(Buffer.from(buffer.subarray(from, read)));
        position += read;
      }
      results.push({ id: file.id, gone: false, counts, longest });
    } finally {
      closeSync(descriptor);
    }
  }
  parentPort.postMessage(results);
  process.exit(0);
}

if (!isMainThread && workerData.role === 'indexer') {
  // The worker as a thread of the hosting process, for the comparison only: the same loop that the process runs.
  const { Indexer, LIMITS, SYSTEM_CLOCK, TIMES } = await moduleOf(workerData.bundle, 'indexer.ts');
  const { repositoryRedaction } = await moduleOf(workerData.bundle, 'redaction.ts');
  const { openSessionIndex } = await moduleOf(workerData.bundle, 'session-index.ts');
  const { resolveProject } = await import(pathToFileURL(join(workerData.bundle, 'ponygirls-inbox', 'src', 'project.ts')).href);
  const redaction = repositoryRedaction();
  const index = openSessionIndex(workerData.root, redaction);
  let stopped = false;
  let wake = null;
  parentPort.on('message', () => { stopped = true; if (wake !== null) wake(); });
  const indexer = new Indexer({
    catalogue: index.catalogue, conversation: index.conversation, activity: index.activity, redaction, clock: SYSTEM_CLOCK, resolveProject,
    observe: () => {}, breathe: () => new Promise((resolve) => { setImmediate(resolve); }),
  }, { agentDirectory: workerData.agentDirectory, holder: 'thread', pid: process.pid, times: TIMES, limits: LIMITS });
  await indexer.run({ setting: () => SETTING, stopped: () => stopped, sleep: (milliseconds) => new Promise((resolve) => { const timer = setTimeout(resolve, milliseconds); wake = () => { clearTimeout(timer); resolve(); }; }) });
  index.close();
  process.exit(0);
}

// -------------------------------------------------------------------------------------------------------- main
function argumentsOf(argv) {
  const options = { extensions: null, deadlineMinutes: 50, decide: null };
  for (let at = 0; at < argv.length; at++) {
    if (argv[at] === '--extensions') options.extensions = argv[++at];
    else if (argv[at] === '--deadline-minutes') options.deadlineMinutes = Number(argv[++at]);
    else if (argv[at] === '--decide') options.decide = Number(argv[++at]);
    else throw new Error(USAGE);
  }
  if (options.extensions === null) throw new Error(USAGE);
  return options;
}
const options = argumentsOf(process.argv.slice(2));
const { startWorker } = await moduleOf(options.extensions, 'worker-host.ts');
const { openSessionIndex } = await moduleOf(options.extensions, 'session-index.ts');
const { repositoryRedaction } = await moduleOf(options.extensions, 'redaction.ts');
const { partDocuments } = await moduleOf(options.extensions, 'engine.ts');

const runtime = process.env.XDG_RUNTIME_DIR;
if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set: the index is built nowhere else');
const scratch = mkdtempSync(join(runtime, 'session-index-worker-trial-'));
chmodSync(scratch, 0o700);
const live = new Set();
// A worker that is being killed may still write while the directory is removed: the removal is tried again.
process.on('exit', () => { for (const pid of live) { try { process.kill(pid, 'SIGKILL'); } catch { /* ended already */ } } rmSync(scratch, { recursive: true, force: true, maxRetries: 50, retryDelay: 100 }); });
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));
const agentDirectory = join(homedir(), '.pi', 'agent');
const began = performance.now();
const deadline = began + options.deadlineMinutes * 60_000;
const beforeDeadline = () => { if (performance.now() > deadline) throw new Error('the deadline of the trial has passed'); };

const directoryBytes = (directory) => { try { return sum(readdirSync(directory).map((name) => statSync(join(directory, name)).size)); } catch { return 0; } };
/** Peak resident memory in bytes and processor time in seconds of a process, from /proc; null when it has ended. */
function processCost(pid) {
  try {
    const peak = /^VmHWM:\s+(\d+) kB$/m.exec(readFileSync(`/proc/${pid}/status`, 'utf8'));
    const fields = readFileSync(`/proc/${pid}/stat`, 'utf8').split(') ')[1].split(' ');
    return { peakBytes: Number(peak[1]) * 1024, cpuSeconds: (Number(fields[11]) + Number(fields[12])) / 100 };
  } catch { return null; }
}
const delaysOf = (histogram) => `median ${(histogram.percentile(50) / 1e6).toFixed(1)}, p99 ${(histogram.percentile(99) / 1e6).toFixed(1)}, longest ${(histogram.max / 1e6).toFixed(1)}`;

/** What this process's event loop is late by while it does what a host of the worker does: wait, and ask the
 *  catalogue each second how far the index is. */
async function watch(index, until) {
  const histogram = monitorEventLoopDelay({ resolution: 1 });
  histogram.enable();
  let polls = 0;
  for (;;) {
    await sleep(POLL_MILLISECONDS);
    beforeDeadline();
    polls += 1;
    if (until({ lease: index === null ? null : index.catalogue.lease(), progress: index === null ? null : index.catalogue.progress(SETTING), polls })) break;
  }
  histogram.disable();
  return histogram;
}

function textOf(index) {
  const [main, subagent] = [index.catalogue.textSeen('main'), index.catalogue.textSeen('subagent')];
  const of = (counts, kinds, field) => sum(kinds.map((kind) => counts[kind][field]));
  return {
    main, subagent,
    conversationParts: of(main, CONVERSATION, 'parts') + of(subagent, CONVERSATION, 'parts'),
    conversationBytes: of(main, CONVERSATION, 'bytes') + of(subagent, CONVERSATION, 'bytes'),
    activityParts: of(main, ACTIVITY, 'parts'),
    activityBytes: of(main, ACTIVITY, 'bytes'),
  };
}

// ------------------------------------------------------------------------------- a thread or a process: the decision
if (options.decide !== null) {
  console.log(`a thread or a process: the delay of this process's event loop, ${options.decide} s each; load ${load()}`);
  const idle = await watch(null, ({ polls }) => polls >= options.decide);
  console.log(`without a worker: delay ms ${delaysOf(idle)}`);
  for (const kind of ['process', 'thread']) {
    const root = join(scratch, `decide-${kind}`);
    const index = openSessionIndex(root, repositoryRedaction());
    const hostBefore = processCost(process.pid);
    let stop;
    let workerPid = null;
    if (kind === 'process') {
      const worker = startWorker({ root, agentDirectory, setting: SETTING });
      live.add(worker.pid);
      workerPid = worker.pid;
      stop = async () => { const cost = processCost(worker.pid); await worker.stop(); live.delete(worker.pid); return cost; };
    } else {
      const thread = new Worker(fileURLToPath(import.meta.url), { workerData: { role: 'indexer', bundle: options.extensions, root, agentDirectory } });
      stop = () => new Promise((resolve) => { thread.on('exit', () => resolve(null)); thread.postMessage('stop'); });
    }
    const delays = await watch(index, ({ polls }) => polls >= options.decide);
    const text = textOf(index);
    const workerCost = await stop();
    const host = processCost(process.pid);
    console.log(`worker as a ${kind}: delay ms ${delaysOf(delays)}; text put ${megabytes(text.conversationBytes + text.activityBytes)} MB (${((text.conversationBytes + text.activityBytes) / 1e6 / options.decide).toFixed(2)} MB/s); this process: peak memory ${megabytes(host.peakBytes)} MB, processor ${(host.cpuSeconds - hostBefore.cpuSeconds).toFixed(1)} s${workerCost === null ? '' : `; the worker's process: peak memory ${megabytes(workerCost.peakBytes)} MB, processor ${workerCost.cpuSeconds.toFixed(1)} s`}; load ${load()}`);
    index.close();
    rmSync(root, { recursive: true, force: true });
    if (workerPid !== null) live.delete(workerPid);
  }
  process.exit(0);
}

// --------------------------------------------------------------------------------------------------- the trial
console.log(`setting ${SETTING}; load ${load()}; deadline ${options.deadlineMinutes} min`);
const baseline = await watch(null, ({ polls }) => polls >= BASELINE_SECONDS);
console.log(`0. this process without a worker, ${BASELINE_SECONDS} s: delay of its event loop ms ${delaysOf(baseline)}`);

const root = join(scratch, 'index');
const index = openSessionIndex(root, repositoryRedaction());
const buildStarted = performance.now();
let worker = startWorker({ root, agentDirectory, setting: SETTING });
console.log(`   starting the worker took this process ${(performance.now() - buildStarted).toFixed(1)} ms`);
live.add(worker.pid);

// Until the kill: the worker has listed the files once the unread bytes are known, then they shrink.
let unreadAtStart = null;
let costBeforeKill = null;
let textBeforeKill = null;
const untilKill = await watch(index, ({ progress }) => {
  if (unreadAtStart === null) { if (progress.unread.bytes > 0 && index.catalogue.lease()?.doing !== 'starting') unreadAtStart = progress.unread.bytes; return false; }
  unreadAtStart = Math.max(unreadAtStart, progress.unread.bytes);
  if (progress.unread.bytes > unreadAtStart * (1 - KILL_AT_SHARE)) return false;
  costBeforeKill = processCost(worker.pid);
  textBeforeKill = textOf(index);
  process.kill(worker.pid, 'SIGKILL');
  return true;
});
const killedAt = performance.now();
await worker.exited;
live.delete(worker.pid);
const leftLease = index.catalogue.lease();
console.log(`1. the first worker, killed with SIGKILL when half of the ${megabytes(unreadAtStart)} MB of file bytes were read: ${seconds(killedAt - buildStarted)} s; text put ${megabytes(textBeforeKill.conversationBytes + textBeforeKill.activityBytes)} MB, ${((textBeforeKill.conversationBytes + textBeforeKill.activityBytes) / 1e6 / ((killedAt - buildStarted) / 1000)).toFixed(2)} MB/s`);
console.log(`   its process: peak memory ${megabytes(costBeforeKill.peakBytes)} MB, processor ${costBeforeKill.cpuSeconds.toFixed(1)} s; the lease it left: ${leftLease === null ? 'none' : 'held'}; delay of this process's event loop meanwhile ms ${delaysOf(untilKill)}; load ${load()}`);

worker = startWorker({ root, agentDirectory, setting: SETTING });
live.add(worker.pid);
let tookOverAt = null;
let cost = null;
const afterKill = await watch(index, ({ lease }) => {
  cost = processCost(worker.pid) ?? cost;
  if (lease !== null && lease.pid === worker.pid && tookOverAt === null) tookOverAt = performance.now();
  // The worker says that it waits when it renews its lease after a look that left nothing to do.
  return tookOverAt !== null && lease !== null && lease.pid === worker.pid && lease.doing === 'waiting';
});
const builtAt = performance.now();
await worker.stop();
live.delete(worker.pid);
const built = textOf(index);
const builtBytes = built.conversationBytes + built.activityBytes;
const secondSpan = builtAt - tookOverAt;
console.log(`2. the second worker took the lease ${seconds(tookOverAt - killedAt)} s after the kill (the expiry is 30 s) and waited for new text ${seconds(secondSpan)} s later (it says so up to 10 s after its look ended)`);
console.log(`   text put by it ${megabytes(builtBytes - textBeforeKill.conversationBytes - textBeforeKill.activityBytes)} MB, ${((builtBytes - textBeforeKill.conversationBytes - textBeforeKill.activityBytes) / 1e6 / (secondSpan / 1000)).toFixed(2)} MB/s; its process: peak memory ${megabytes(cost.peakBytes)} MB, processor ${cost.cpuSeconds.toFixed(1)} s; delay of this process's event loop meanwhile ms ${delaysOf(afterKill)}; load ${load()}`);
console.log(`   the build in all: ${seconds(builtAt - buildStarted)} s from the first start, of them ${seconds(tookOverAt - killedAt)} s without a worker that held the lease`);

function report(label) {
  const text = textOf(index);
  const files = index.catalogue.files();
  // An index holds one document more than its parts: the one that names its writer.
  const [conversation, activity] = [index.conversation, index.activity].map((body) => ({ documents: partDocuments(body), chunks: body.counts().chunks }));
  const failure = index.catalogue.failure();
  console.log(`${label} files ${files.length} (main ${files.filter((file) => file.origin === 'main').length}, subagent ${files.filter((file) => file.origin === 'subagent').length}); read ${megabytes(sum(files.map((file) => file.offset)))} MB of ${megabytes(sum(files.map((file) => file.size)))} MB; lines that are no entry ${sum(files.map((file) => file.skippedLines))}; parts the redaction could not read ${sum(files.map((file) => file.unreadableParts))}; sessions without a project ${files.filter((file) => file.project === null).length}; projects ${new Set(files.map((file) => file.project)).size}; a failure recorded: ${failure === null ? 'none' : failure.text.split(':')[0]}`);
  console.log(`   conversation index: ${conversation.documents} documents, ${conversation.chunks} chunks, ${megabytes(directoryBytes(join(root, 'conversation')))} MB for ${megabytes(text.conversationBytes)} MB of text; activity index: ${activity.documents} documents, ${activity.chunks} chunks, ${megabytes(directoryBytes(join(root, 'activity')))} MB for ${megabytes(text.activityBytes)} MB of text; catalogue ${megabytes(sum(readdirSync(root).filter((name) => name.startsWith('catalogue')).map((name) => statSync(join(root, name)).size)))} MB`);
  for (const origin of ['main', 'subagent']) console.log(`   text seen, ${origin}: ${Object.entries(text[origin]).map(([kind, counted]) => `${kind} ${counted.parts} parts ${megabytes(counted.bytes)} MB`).join('; ')}`);
  return { text, files, conversation, activity };
}
const state = report('3. the index after the build:');

// The count of the same files, up to the offsets read, by the census's reader in threads of this process.
async function recount(files) {
  const started = performance.now();
  const slices = Array.from({ length: RECOUNT_THREADS }, () => []);
  for (const [at, file] of [...files].sort((a, b) => b.offset - a.offset).entries()) slices[at % RECOUNT_THREADS].push({ id: file.id, path: file.path, offset: file.offset });
  const results = (await Promise.all(slices.map((slice) => new Promise((resolve, reject) => {
    const thread = new Worker(fileURLToPath(import.meta.url), { workerData: { role: 'recount', bundle: options.extensions, files: slice } });
    thread.on('message', resolve);
    thread.on('error', reject);
  })))).flat();
  return { results, milliseconds: performance.now() - started };
}
function compare(label, current) {
  return recount(current.files).then(({ results, milliseconds }) => {
    const byId = new Map(results.map((result) => [result.id, result]));
    let differing = 0, gone = 0, longest = 0;
    const totals = { main: {}, subagent: {} };
    for (const file of current.files) {
      const counted = byId.get(file.id);
      if (counted.gone) { gone += 1; continue; }
      longest = Math.max(longest, counted.longest);
      const held = index.catalogue.textSeenOf(file.id);
      for (const kind of Object.values(KINDS)) {
        if (held[kind].parts !== counted.counts[kind].parts || held[kind].bytes !== counted.counts[kind].bytes) differing += 1;
        const total = totals[file.origin][kind] ??= { parts: 0, bytes: 0 };
        total.parts += counted.counts[kind].parts;
        total.bytes += counted.counts[kind].bytes;
      }
    }
    const parts = (origin, kinds) => sum(kinds.map((kind) => totals[origin][kind]?.parts ?? 0));
    const expectedConversation = parts('main', CONVERSATION) + parts('subagent', CONVERSATION);
    const expectedActivity = parts('main', ACTIVITY);
    console.log(`${label} the recount took ${seconds(milliseconds)} s in ${RECOUNT_THREADS} threads; files gone since ${gone}; counts of a file and a kind that differ from the catalogue's (of ${current.files.length * 6}): ${differing}; the longest line ${megabytes(longest)} MB`);
    for (const origin of ['main', 'subagent']) console.log(`   recounted, ${origin}: ${Object.entries(totals[origin]).map(([kind, counted]) => `${kind} ${counted.parts} parts ${megabytes(counted.bytes)} MB`).join('; ')}`);
    console.log(`   documents: conversation index ${current.conversation.documents}, recounted ${expectedConversation}: ${current.conversation.documents === expectedConversation ? 'equal' : 'DIFFERENT'}; activity index ${current.activity.documents}, recounted (main sessions) ${expectedActivity}: ${current.activity.documents === expectedActivity ? 'equal' : 'DIFFERENT'}`);
    return differing === 0 && gone === 0 && current.conversation.documents === expectedConversation && current.activity.documents === expectedActivity;
  });
}
const equalAfterBuild = await compare('4. against a count of the same files up to the offsets read:', state);

// A second look, by a worker of its own: what grew meanwhile is all it puts.
const before = new Map(state.files.map((file) => [file.path, file.offset]));
const second = startWorker({ root, agentDirectory, setting: SETTING });
live.add(second.pid);
const secondStarted = performance.now();
let secondCost = null;
let secondHeld = null;
const secondDelays = await watch(index, ({ lease }) => {
  secondCost = processCost(second.pid) ?? secondCost;
  if (lease !== null && lease.pid === second.pid && secondHeld === null) secondHeld = performance.now();
  return secondHeld !== null && lease !== null && lease.doing === 'waiting';
});
const secondEnded = performance.now();
await second.stop();
live.delete(second.pid);
const after = report('5. after a second look by a new worker:');
const grown = after.files.filter((file) => before.has(file.path) && file.offset > before.get(file.path));
const appeared = after.files.filter((file) => !before.has(file.path));
console.log(`   it said that it waited ${seconds(secondEnded - secondStarted)} s after its start (a worker renews its lease, and says what it does, every 5 s; so the look took at most that less 5 s); processor ${secondCost.cpuSeconds.toFixed(1)} s, peak memory ${megabytes(secondCost.peakBytes)} MB`);
console.log(`   documents put: conversation ${after.conversation.documents - state.conversation.documents}, activity ${after.activity.documents - state.activity.documents}; text ${megabytes(after.text.conversationBytes + after.text.activityBytes - builtBytes)} MB; files that grew ${grown.length} by ${megabytes(sum(grown.map((file) => file.offset - before.get(file.path))))} MB; new files ${appeared.length}; files gone ${state.files.length - (after.files.length - appeared.length)}; delay of this process's event loop meanwhile ms ${delaysOf(secondDelays)}`);
const equalAfterSecond = await compare('6. against a count again:', after);

index.close();
console.log(`\nequal after the build with the kill: ${equalAfterBuild}; equal after the second look: ${equalAfterSecond}; the trial took ${seconds(performance.now() - began)} s; load ${load()}`);
process.exit(equalAfterBuild && equalAfterSecond ? 0 : 1);
