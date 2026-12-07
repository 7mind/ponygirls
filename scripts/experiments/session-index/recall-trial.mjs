#!/usr/bin/env node
/**
 * The tool `session_recall` on the index of this host's real sessions: how long its questions take, how many run
 * into the bound, and how many hits' texts cannot be read back. Read-only on the sessions, numbers only.
 *
 *   bundle=$(nix build --no-link --print-out-paths .#ponygirls-pi-extensions)
 *   root=$(mktemp -d "$XDG_RUNTIME_DIR/session-recall-trial-XXXXXX")
 *   nice -n 10 node recall-trial.mjs --extensions "$bundle" --root "$root" --build     # about half an hour; leaves the root
 *   nice -n 10 node recall-trial.mjs --extensions "$bundle" --root "$root"             # asks, and removes the root
 *
 * The root is a directory under $XDG_RUNTIME_DIR (never elsewhere), mode 0700. The second step removes it when it
 * ends, on a failure and on a signal too, unless it is run with --keep to be run again. It prints counts and times: never a query, a name, a path or a text.
 */
import { chmodSync, realpathSync, rmSync, statSync } from 'node:fs';
import { homedir, loadavg } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node recall-trial.mjs --extensions PI_EXTENSIONS_BUNDLE --root DIRECTORY_UNDER_XDG_RUNTIME_DIR [--build] [--keep] [--deadline-minutes 50]';
const SETTING = 'conversation-and-main-activity';
const POLL_MILLISECONDS = 1_000;
const sleep = (milliseconds) => new Promise((resolve) => { setTimeout(resolve, milliseconds); });
const load = () => loadavg().map((value) => value.toFixed(1)).join(' ');
const seconds = (milliseconds) => (milliseconds / 1000).toFixed(1);

function argumentsOf(argv) {
  const options = { extensions: null, root: null, build: false, keep: false, deadlineMinutes: 50 };
  for (let at = 0; at < argv.length; at++) {
    if (argv[at] === '--extensions') options.extensions = argv[++at];
    else if (argv[at] === '--root') options.root = argv[++at];
    else if (argv[at] === '--build') options.build = true;
    else if (argv[at] === '--keep') options.keep = true;
    else if (argv[at] === '--deadline-minutes') options.deadlineMinutes = Number(argv[++at]);
    else throw new Error(USAGE);
  }
  if (options.extensions === null || options.root === null) throw new Error(USAGE);
  return options;
}
const options = argumentsOf(process.argv.slice(2));
const moduleOf = (name) => import(pathToFileURL(join(options.extensions, 'ponygirls-session-index', 'src', name)).href);

const runtime = process.env.XDG_RUNTIME_DIR;
if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set: the index is built nowhere else');
const scratch = realpathSync(options.root);
if (!scratch.startsWith(`${realpathSync(runtime)}/`) || (statSync(scratch).mode & 0o077) !== 0) throw new Error('the root is not a private directory under XDG_RUNTIME_DIR');
chmodSync(scratch, 0o700);
const root = join(scratch, 'index');
const agentDirectory = join(homedir(), '.pi', 'agent');
const began = performance.now();
const deadline = began + options.deadlineMinutes * 60_000;

if (options.build) {
  // The index as the extension's worker builds it. On a failure the root goes; on success it stays for the second step.
  const { startWorker } = await moduleOf('worker-host.ts');
  const { openSessionIndex } = await moduleOf('session-index.ts');
  const { repositoryRedaction } = await moduleOf('redaction.ts');
  let worker = null;
  let built = false;
  process.on('exit', () => {
    if (worker !== null) { try { process.kill(worker.pid, 'SIGKILL'); } catch { /* ended already */ } }
    if (!built) rmSync(scratch, { recursive: true, force: true, maxRetries: 50, retryDelay: 100 });
  });
  for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));
  console.log(`building with the setting ${SETTING}; load ${load()}`);
  const index = openSessionIndex(root, repositoryRedaction());
  worker = startWorker({ root, agentDirectory, setting: SETTING });
  for (;;) {
    await sleep(POLL_MILLISECONDS);
    if (performance.now() > deadline) throw new Error('the deadline of the build has passed');
    const lease = index.catalogue.lease();
    // The worker says that it waits when it renews its lease after a look that left nothing to do.
    if (lease !== null && lease.pid === worker.pid && lease.doing === 'waiting') break;
  }
  await worker.stop();
  worker = null;
  const progress = index.catalogue.progress(SETTING);
  console.log(`built in ${seconds(performance.now() - began)} s: files ${index.catalogue.files().length}; unread files ${progress.unread.files}; built ${index.built()}; load ${load()}`);
  index.close();
  built = true;
  process.exit(0);
}

// ------------------------------------------------------------------------------------------------ the questions
// With --keep the root stays for another run of this step; the last run is made without it.
process.on('exit', () => { if (!options.keep) rmSync(scratch, { recursive: true, force: true, maxRetries: 50, retryDelay: 100 }); });
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));

const { openSessionIndex } = await moduleOf('session-index.ts');
const { repositoryRedaction } = await moduleOf('redaction.ts');
const { ask, QUESTION_THREAD, WALL_CLOCK } = await moduleOf('asking.ts');
const { QUESTION_BOUND_MILLISECONDS } = await moduleOf('question.ts');
const { linesOf } = await moduleOf('lines.ts');
const { readEntry, bodyOf } = await moduleOf('parts.ts');
const { activityWanted } = await moduleOf('setting.ts');
const { closeSync, openSync } = await import('node:fs');
// The engine's own cut of a text into chunks: a query by words is drawn from one chunk, as `words` matches within one.
const { chunksOf } = await import(pathToFileURL(join(options.extensions, 'node_modules', '@ponygirls', 'pi-search', 'dist', 'chunks.js')).href);

const SEED = 20261206;
const QUERIES_A_GROUP = 30;
const SAMPLED_FILES = 400;
const PARTS_A_FILE = 12;
const WORD_UNITS = [3, 32];
const LITERAL_UNITS = [12, 24];
const NEVER = new AbortController().signal;
/** A deterministic stream of numbers (mulberry32). */
function random(seed) {
  let state = seed >>> 0;
  return (bound) => {
    state = (state + 0x6d2b79f5) >>> 0;
    let mixed = state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
  };
}
const quantile = (values, q) => { const ordered = [...values].sort((a, b) => a - b); return ordered.length === 0 ? NaN : ordered[Math.min(ordered.length - 1, Math.floor(q * ordered.length))]; };
const spread = (values) => values.length === 0 ? 'none' : `median ${quantile(values, 0.5).toFixed(0)}, p90 ${quantile(values, 0.9).toFixed(0)}, longest ${Math.max(...values).toFixed(0)}`;

const redaction = repositoryRedaction();
const index = openSessionIndex(root, redaction);
const files = index.catalogue.files();
const progress = index.catalogue.progress(SETTING);
const bytesOf = new Map();
for (const file of files) if (file.project !== null) bytesOf.set(file.project, (bytesOf.get(file.project) ?? 0) + file.size);
const [largest] = [...bytesOf].sort((a, b) => b[1] - a[1])[0];
const ofLargest = files.filter((file) => file.project === largest);
console.log(`the index: ${files.length} session files, built ${index.built()}, unread files ${progress.unread.files}; projects ${bytesOf.size}; the largest project has ${ofLargest.length} session files and ${(bytesOf.get(largest) / 1e6).toFixed(0)} MB; bound ${QUESTION_BOUND_MILLISECONDS} ms; load ${load()}`);

/** Indexed passages of some files, drawn with a seed: each is one chunk of a part, as the engine cuts it. */
function passagesOf(from, draw) {
  const passages = [];
  for (let picked = 0; picked < SAMPLED_FILES && from.length > 0; picked++) {
    const file = from[draw(from.length)];
    let descriptor;
    try { descriptor = openSync(file.path, 'r'); } catch { continue; }
    try {
      const ofFile = [];
      for (const line of linesOf(descriptor, 0, Math.min(file.offset, 1 << 24))) {
        for (const part of readEntry(line.bytes, redaction).parts) {
          if (bodyOf(part.kind) === 'activity' && !activityWanted(SETTING, file.origin)) continue;
          if (part.text.length < 2 * LITERAL_UNITS[1]) continue;
          const chunks = chunksOf(part.text);
          const chunk = chunks[draw(chunks.length)];
          if (chunk.length >= 2 * LITERAL_UNITS[1]) ofFile.push(part.text.slice(chunk.start, chunk.start + chunk.length));
        }
        if (ofFile.length >= 20 * PARTS_A_FILE) break;
      }
      for (let taken = 0; taken < PARTS_A_FILE && ofFile.length > 0; taken++) passages.push(ofFile[draw(ofFile.length)]);
    } finally {
      closeSync(descriptor);
    }
  }
  return passages;
}
const wordsOf = (text) => [...new Set(text.match(/[\p{Alphabetic}\p{Nd}]+/gu) ?? [])].filter((word) => word.length >= WORD_UNITS[0] && word.length <= WORD_UNITS[1]);
function queriesOf(passages, draw) {
  const worded = [], literals = [];
  for (let attempt = 0; attempt < 20_000 && (worded.length < QUERIES_A_GROUP || literals.length < QUERIES_A_GROUP) && passages.length > 0; attempt++) {
    const passage = passages[draw(passages.length)];
    if (worded.length < QUERIES_A_GROUP) {
      const usable = wordsOf(passage);
      const wanted = 2 + draw(2);
      if (usable.length >= wanted) {
        const chosen = [];
        while (chosen.length < wanted) { const word = usable[draw(usable.length)]; if (!chosen.includes(word)) chosen.push(word); }
        worded.push(chosen.join(' '));
      }
    }
    if (literals.length < QUERIES_A_GROUP) {
      const units = LITERAL_UNITS[0] + draw(LITERAL_UNITS[1] - LITERAL_UNITS[0] + 1);
      const literal = passage.slice(draw(passage.length - units + 1)).slice(0, units);
      if (literal.trim().length >= LITERAL_UNITS[0] / 2 && literal.isWellFormed()) literals.push(literal);
    }
  }
  return { worded, literals };
}
const draw = random(SEED);
const everywhere = passagesOf(files, draw);
const inLargest = passagesOf(ofLargest, draw);
const frequency = new Map();
for (const passage of everywhere) for (const word of wordsOf(passage.toLowerCase())) frequency.set(word, (frequency.get(word) ?? 0) + 1);
const frequent = [...frequency].sort((a, b) => b[1] - a[1]).slice(0, 2).map(([word]) => word).join(' ');
const asked = { all: queriesOf(everywhere, draw), project: queriesOf(inLargest, draw) };
console.log(`passages drawn: ${everywhere.length} of all projects, ${inLargest.length} of the largest`);

const filterOf = (scope) => ({ project: scope === 'project' ? largest : null, session: null, after: null, before: null });
const hitsSeen = [];
/** One group of questions through the tool's own way of asking: a process a question, ended at the bound. A
 *  question that is a function is a later page: it is made from the answer before it, whose view it names. */
async function group(label, questions) {
  const times = [];
  const counted = { timedOut: 0, failed: 0, refused: 0, atLeast: 0, cut: 0, hits: 0, unreadable: 0, empty: 0, unchecked: 0, unreadableCandidates: 0, undecided: 0 };
  let before = null;
  for (const made of questions) {
    const question = typeof made === 'function' ? made(before) : made;
    const started = performance.now();
    const outcome = await ask({ root, question, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: WALL_CLOCK });
    times.push(performance.now() - started);
    before = outcome.kind === 'answered' && outcome.answer.kind !== 'refused' ? outcome.answer : null;
    if (outcome.kind === 'timed-out') counted.timedOut += 1;
    else if (outcome.kind === 'failed') counted.failed += 1;
    else if (outcome.answer.kind === 'refused') counted.refused += 1;
    else if (outcome.answer.kind === 'found') {
      if (!outcome.answer.exact) counted.atLeast += 1;
      if (outcome.answer.cut) counted.cut += 1;
      if (outcome.answer.hits.length === 0) counted.empty += 1;
      if (outcome.answer.unchecked > 0) counted.unchecked += 1;
      if (outcome.answer.unreadable > 0) counted.unreadableCandidates += 1;
      if (outcome.answer.undecided > 0) counted.undecided += 1;
      counted.hits += outcome.answer.hits.length;
      counted.unreadable += outcome.answer.hits.filter((hit) => hit.excerpt === null).length;
      if (question.mode === 'words') for (const hit of outcome.answer.hits) hitsSeen.push({ session: hit.session.session, place: hit.place });
    }
  }
  console.log(`${label}: ${questions.length} questions; ms ${spread(times)}; ran into the bound ${counted.timedOut}; failed ${counted.failed}; refused ${counted.refused}; answered with "at least" ${counted.atLeast}; page cut by the bound ${counted.cut}; with candidates not compared ${counted.unchecked}; with candidates that could not be read back ${counted.unreadableCandidates}; with such candidates in sessions that are no hit ${counted.undecided}; without a hit ${counted.empty}; hits ${counted.hits}, of them with a text that could not be read back ${counted.unreadable}`);
}
const find = (mode, scope) => (query, at) => ({ kind: 'find', query, mode, filter: filterOf(scope), limit: 10, offset: 0, view: null, setting: SETTING, ownFile: null });
/** Five pages of ten, each asked with the view that the page before it gave. */
const pagesOf = (question) => [0, 10, 20, 30, 40].map((offset) => (before) => ({ ...question, limit: 10, offset, view: offset === 0 || before === null ? null : before.view }));
for (const scope of ['project', 'all']) {
  await group(`find by words, scope ${scope === 'project' ? 'the largest project' : 'all'}`, asked[scope].worded.map(find('words', scope)));
  await group(`find by literal, scope ${scope === 'project' ? 'the largest project' : 'all'}`, asked[scope].literals.map(find('literal', scope)));
}
await group('find the two most frequent words (5 at the largest project, 5 at all; pages of 10 from 0 to 40)',
  ['project', 'all'].flatMap((scope) => pagesOf({ kind: 'find', query: frequent, mode: 'words', filter: filterOf(scope), setting: SETTING, ownFile: null })));
await group('list (5 at the largest project, 5 at all; pages of 10 from 0 to 40)',
  ['project', 'all'].flatMap((scope) => pagesOf({ kind: 'list', filter: filterOf(scope), setting: SETTING, ownFile: null })));
const places = Array.from({ length: Math.min(20, hitsSeen.length) }, () => hitsSeen[draw(hitsSeen.length)]);
{
  const times = [];
  const counted = { timedOut: 0, failed: 0, refused: 0, entries: 0, passages: 0 };
  for (const place of places) {
    const started = performance.now();
    const outcome = await ask({ root, question: { kind: 'read', session: place.session, place: place.place, direction: 'around', setting: SETTING, ownFile: null }, projectOf: null, bound: QUESTION_BOUND_MILLISECONDS, thread: QUESTION_THREAD, signal: NEVER, clock: WALL_CLOCK });
    times.push(performance.now() - started);
    if (outcome.kind === 'timed-out') counted.timedOut += 1;
    else if (outcome.kind === 'failed') counted.failed += 1;
    else if (outcome.answer.kind === 'refused') counted.refused += 1;
    else if (outcome.answer.kind === 'read') {
      counted.entries += outcome.answer.entries.length;
      if (outcome.answer.entries.some((entry) => entry.asked && entry.parts.some((part) => part.asked))) counted.passages += 1;
    }
  }
  console.log(`read around a hit: ${places.length} questions; ms ${spread(times)}; ran into the bound ${counted.timedOut}; failed ${counted.failed}; refused ${counted.refused}; entries shown ${counted.entries}; answers that show the part of the hit ${counted.passages}`);
}
index.close();
console.log(`the questions took ${seconds(performance.now() - began)} s; load ${load()}`);
process.exit(0);
