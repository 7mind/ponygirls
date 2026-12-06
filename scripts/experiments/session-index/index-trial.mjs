#!/usr/bin/env node
/**
 * The search engine's text index at the size of a host's session files: what it costs to build, how large it is
 * and how long a search takes, at growing sizes. It builds the engine's own index (`openSearchIndex` and `put` as
 * landed) over the session files, newest first, one document a text part. Read-only on the sessions, numbers only.
 *
 *   search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
 *   nice -n 10 node --max-old-space-size=32768 index-trial.mjs --search "$search" --kind prose|all \
 *     [--targets-mb 256,1024,2048] [--deadline-minutes 55] [--groups]
 *
 * With --groups (an engine in which a document can name a group) every document names its session file as its
 * group, by the file's ordinal, and the trial ends with section 5: the searches narrowed to the groups of one
 * project and to one group, each beside the same calls without a scope, and the removal of the largest group.
 *
 * The key of a document is `<ordinal of the file>:<byte at which the entry's line begins>:<ordinal of the part>`,
 * its digest the SHA-256 of its text. Documents are put in transactions of 256. The index lives in a directory
 * made with mkdtemp under $XDG_RUNTIME_DIR (never elsewhere), which is removed when the process ends, on a failure
 * and on a signal too. It prints counts, sizes and times: never a path, a name, an id, a word of content or a query.
 */
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdtempSync, readdirSync, rmSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { PROSE_KINDS, lineAt, linesOf, partsOf, sessionFiles } from './session-parts.mjs';

const USAGE = 'usage: node index-trial.mjs --search PI_SEARCH_PACKAGE --kind prose|all [--targets-mb 256,1024,2048] [--deadline-minutes 55] [--groups]';
const SEED = 20261206;
const BATCH_DOCUMENTS = 256;
const RESERVOIR_CHUNKS = 400;
/** A chunk that queries are drawn from holds at least this many bytes. */
const MIN_SOURCE_BYTES = 64;
const WORD_QUERIES = 30;
const LITERAL_QUERIES = 30;
const FREQUENT_WORDS = 5;
/** Every so many documents one is cut into words to learn which words are frequent. */
const FREQUENCY_SAMPLE_EVERY = 64;
const FREQUENCY_TEXT_UNITS = 4096;
const FREQUENCY_WORDS_KEPT = 400_000;
const WORD_UNITS_FROM = 3;
const WORD_UNITS_TO = 32;
const LITERAL_UNITS_FROM = 12;
const LITERAL_UNITS_TO = 24;
const PAGE = { limit: 10, offset: 0 };
/** The confirmation of a literal search reads candidates until the page is full, or for this long. */
const CONFIRM_BUDGET_MILLISECONDS = 5_000;
const EVERYWHERE = { kind: 'all' };
/** How often each query of section 5 is asked without a scope and narrowed, the one first in half of the rounds and the other in the other half. */
const COMPARISON_ROUNDS = 6;
const OWN_QUERY_CHUNKS = 60;
/** The removal of a group is ended after this many calls, whatever is left. */
const REMOVAL_CALLS_AT_MOST = 100_000;
const megabytes = (bytes) => (bytes / 1e6).toFixed(1);
const ms = (value) => value.toFixed(1);
const sum = (values) => values.reduce((total, value) => total + value, 0);
const quantile = (values, q) => { const ordered = [...values].sort((a, b) => a - b); return ordered.length === 0 ? NaN : ordered[Math.min(ordered.length - 1, Math.floor(q * ordered.length))]; };
const spread = (values) => values.length === 0 ? 'none' : `median ${ms(quantile(values, 0.5))}, p90 ${ms(quantile(values, 0.9))}, longest ${ms(Math.max(...values))}`;
/** The spread of how long a write lock was held, with its far end: other writers wait 5 s for it. */
const lockSpread = (values) => values.length === 0 ? 'none' : `${spread(values)}; p99 ${ms(quantile(values, 0.99))}; above 1 s ${values.filter((value) => value > 1000).length}, above 5 s ${values.filter((value) => value > 5000).length} of ${values.length}`;
const directoryBytes = (directory) => sum(readdirSync(directory).map((name) => statSync(join(directory, name)).size));
const peakResident = () => megabytes(process.resourceUsage().maxRSS * 1024);

function argumentsOf(argv) {
  const options = { search: null, kind: null, targets: [256, 1024, 2048], deadlineMinutes: 55, cold: false, groups: false };
  for (let at = 0; at < argv.length; at++) {
    if (argv[at] === '--search') options.search = argv[++at];
    else if (argv[at] === '--kind') options.kind = argv[++at];
    else if (argv[at] === '--targets-mb') options.targets = argv[++at].split(',').map(Number);
    else if (argv[at] === '--deadline-minutes') options.deadlineMinutes = Number(argv[++at]);
    else if (argv[at] === '--cold') options.cold = true;
    else if (argv[at] === '--groups') options.groups = true;
    else throw new Error(USAGE);
  }
  if (options.search === null || (!options.cold && options.kind !== 'prose' && options.kind !== 'all')) throw new Error(USAGE);
  return options;
}
const options = argumentsOf(process.argv.slice(2));
const { openSearchIndex, runs, words } = await import(pathToFileURL(join(options.search, 'dist', 'index.js')).href);
const { chunksOf } = await import(pathToFileURL(join(options.search, 'dist', 'chunks.js')).href);

// ---------------------------------------------------------------------- a new process: open, and one first answer
if (options.cold) {
  const began = performance.now();
  const asked = JSON.parse(await new Promise((resolve) => { let text = ''; process.stdin.setEncoding('utf8'); process.stdin.on('data', (piece) => { text += piece; }); process.stdin.on('end', () => resolve(text)); }));
  const beforeOpen = performance.now();
  const index = openSearchIndex({ directory: asked.directory });
  const opened = performance.now();
  const answer = asked.literal === null ? index.words(asked.query, EVERYWHERE, PAGE).total : index.literalCandidates(asked.literal, EVERYWHERE).keys.size;
  const answered = performance.now();
  index.close();
  process.stdout.write(JSON.stringify({ importMs: beforeOpen - began, openMs: opened - beforeOpen, firstAnswerMs: answered - opened, matches: answer }));
  process.exit(0);
}

// ------------------------------------------------------------------------------------------------------ the trial
/** A deterministic stream of numbers (mulberry32). */
class Random {
  #state;
  constructor(seed) { this.#state = seed >>> 0; }
  below(bound) {
    this.#state = (this.#state + 0x6d2b79f5) >>> 0;
    let mixed = this.#state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
  }
}

const runtime = process.env.XDG_RUNTIME_DIR;
if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set: the index is built nowhere else');
const scratch = mkdtempSync(join(runtime, 'session-index-trial-'));
const directory = join(scratch, 'index');
let index = null;
process.on('exit', () => { try { if (index !== null) index.close(); } catch { /* the directory goes either way */ } rmSync(scratch, { recursive: true, force: true }); });
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));

const began = performance.now();
const deadline = began + options.deadlineMinutes * 60_000;
const files = sessionFiles().sort((a, b) => b.modified - a.modified);
console.log(`kind ${options.kind}; session files ${files.length} (${megabytes(sum(files.map((file) => file.size)))} MB), newest first; targets ${options.targets.join(', ')} MB of text; deadline ${options.deadlineMinutes} min`);
index = openSearchIndex({ directory });

const wanted = (kind) => options.kind === 'all' || PROSE_KINDS.has(kind);
const keyOf = (file, offset, part) => `${file}:${offset}:${part}`;
/** The text of the part that a key names, read from its session file again: the index stores no text. */
function textOf(key) {
  const [file, offset, part] = key.split(':').map(Number);
  let at = 0;
  for (const piece of partsOf(JSON.parse(lineAt(files[file].path, offset).toString('utf8')))) if (at++ === part) return typeof piece.text === 'string' ? piece.text : null;
  return null;
}

const random = new Random(SEED);
/** A sample of chunks of indexed documents, each equally likely (a reservoir), to draw queries from. */
const reservoir = [];
let reservoirSeen = 0;
/** In how many sampled documents a word occurs. */
const frequency = new Map();
/** The documents of each project directory of the main sessions: the file ordinal, the line's byte and the part, to rebuild their keys. */
const perProject = new Map();
/** With --groups, the documents of each session file: the line's byte and the part, to rebuild their keys. */
const perFile = new Map();
/** With --groups, the session files of each project directory that have documents in the index. */
const filesOfProject = new Map();
const state = { documents: 0, textBytes: 0, putMilliseconds: 0, measureMilliseconds: 0, filesRead: 0, fileBytes: 0, unparsable: 0 };
/** With --groups, how long each transaction of `put` took: what a writer on another connection would have waited. */
const putTransactions = [];

function sampled(text, bytes) {
  if (bytes >= MIN_SOURCE_BYTES) {
    reservoirSeen += 1;
    const slot = reservoir.length < RESERVOIR_CHUNKS ? reservoir.length : random.below(reservoirSeen);
    if (slot < RESERVOIR_CHUNKS) {
      const chunks = chunksOf(text);
      const chunk = chunks[random.below(chunks.length)];
      reservoir[slot] = text.slice(chunk.start, chunk.start + chunk.length);
    }
  }
  if (state.documents % FREQUENCY_SAMPLE_EVERY === 0) {
    for (const word of new Set(words(text.slice(0, FREQUENCY_TEXT_UNITS)))) frequency.set(word, (frequency.get(word) ?? 0) + 1);
    // Words seen once are dropped when the table is full: the frequent ones stay.
    if (frequency.size > FREQUENCY_WORDS_KEPT) for (const [word, n] of frequency) if (n === 1) frequency.delete(word);
  }
}

/** The queries of one measuring point, drawn from the reservoir as it is now. */
function drawnQueries(seed) {
  const draw = new Random(seed);
  const wordQueries = [], literals = [];
  for (let attempt = 0; attempt < 20_000 && (wordQueries.length < WORD_QUERIES || literals.length < LITERAL_QUERIES); attempt++) {
    const chunk = reservoir[draw.below(reservoir.length)];
    if (wordQueries.length < WORD_QUERIES) {
      const usable = [...new Set(runs(chunk).filter((word) => word.length >= WORD_UNITS_FROM && word.length <= WORD_UNITS_TO))];
      const count = 2 + draw.below(2);
      if (usable.length >= count) {
        const chosen = [];
        while (chosen.length < count) { const word = usable[draw.below(usable.length)]; if (!chosen.includes(word)) chosen.push(word); }
        wordQueries.push(chosen.join(' '));
      }
    }
    if (literals.length < LITERAL_QUERIES) {
      const units = LITERAL_UNITS_FROM + draw.below(LITERAL_UNITS_TO - LITERAL_UNITS_FROM + 1);
      if (chunk.length >= units) {
        const literal = chunk.slice(draw.below(chunk.length - units + 1)).slice(0, units);
        if (literal.trim().length >= LITERAL_UNITS_FROM / 2 && literal.isWellFormed()) literals.push(literal);
      }
    }
  }
  const top = [...frequency].sort((a, b) => b[1] - a[1]).slice(0, FREQUENT_WORDS).map(([word]) => word);
  const frequent = [];
  for (let first = 0; first < top.length; first++) for (let second = first + 1; second < top.length; second++) frequent.push(`${top[first]} ${top[second]}`);
  return { wordQueries, literals, frequent };
}

function timedWords(queries, scope) {
  const times = [], totals = [];
  let refused = 0;
  for (const query of queries) {
    const started = performance.now();
    try { totals.push(index.words(query, scope, PAGE).total); } catch { refused += 1; }
    times.push(performance.now() - started);
  }
  return { times, totals, refused };
}
/** A literal search as a consumer without stored text makes it: the engine's candidates, then each candidate's text read from its session file and searched, until the page is full. */
function timedLiterals(literals, scope) {
  const candidateTimes = [], totalTimes = [], candidates = [], confirmed = [], examined = [];
  let unnarrowed = 0, cut = 0;
  for (const literal of literals) {
    const started = performance.now();
    const answer = index.literalCandidates(literal, scope);
    const narrowed = performance.now();
    candidateTimes.push(narrowed - started);
    if (answer.kind !== 'narrowed') { unnarrowed += 1; totalTimes.push(narrowed - started); continue; }
    let found = 0, read = 0;
    for (const key of answer.keys) {
      if (found === PAGE.limit) break;
      if (performance.now() - narrowed > CONFIRM_BUDGET_MILLISECONDS) { cut += 1; break; }
      const text = textOf(key);
      read += 1;
      if (text !== null && text.includes(literal)) found += 1;
    }
    totalTimes.push(performance.now() - started);
    candidates.push(answer.keys.size); confirmed.push(found); examined.push(read);
  }
  return { candidateTimes, totalTimes, candidates, confirmed, examined, unnarrowed, cut };
}
const counts = (values) => values.length === 0 ? 'none' : `median ${quantile(values, 0.5)}, p90 ${quantile(values, 0.9)}, largest ${Math.max(...values)}`;

function reportQueries(queries, scope, label) {
  const worded = timedWords(queries.wordQueries, scope);
  console.log(`   ${label}words, ${queries.wordQueries.length} queries of two or three words of one indexed chunk, first page of ${PAGE.limit}: ms ${spread(worded.times)}; matching chunks ${counts(worded.totals)}; refused ${worded.refused}`);
  const literal = timedLiterals(queries.literals, scope);
  console.log(`   ${label}literal, ${queries.literals.length} substrings of ${LITERAL_UNITS_FROM} to ${LITERAL_UNITS_TO} units of one indexed chunk: candidates alone ms ${spread(literal.candidateTimes)}; with the candidates' texts read from the session files and searched until ${PAGE.limit} are confirmed: ms ${spread(literal.totalTimes)}`);
  console.log(`     candidate documents ${counts(literal.candidates)}; texts read ${counts(literal.examined)}; confirmed ${counts(literal.confirmed)}; not narrowed ${literal.unnarrowed}; ended by the budget of ${CONFIRM_BUDGET_MILLISECONDS} ms ${literal.cut}`);
  const frequent = timedWords(queries.frequent, scope);
  console.log(`   ${label}words, the ${queries.frequent.length} pairs of the ${FREQUENT_WORDS} most frequent words of the sample: ms ${spread(frequent.times)}; matching chunks ${counts(frequent.totals)}; refused ${frequent.refused}`);
}

let lastQueries = null;
function measure(target) {
  const measureStarted = performance.now();
  const held = index.counts();
  const seconds = (measureStarted - began) / 1000;
  const reading = seconds - (state.putMilliseconds + state.measureMilliseconds) / 1000;
  console.log(`\n== ${megabytes(state.textBytes)} MB of text put${target === null ? ' (the end)' : ` (target ${target} MB)`} ==`);
  console.log(`1. documents ${held.documents}, chunks ${held.chunks}; session files read ${state.filesRead} (${megabytes(state.fileBytes)} MB, ${state.unparsable} lines that are no JSON object)`);
  console.log(`   put: ${(state.putMilliseconds / 1000).toFixed(1)} s, ${(state.textBytes / 1e6 / (state.putMilliseconds / 1000)).toFixed(2)} MB/s of text, ${Math.round(held.documents / (state.putMilliseconds / 1000))} documents/s; listing, reading, parsing and hashing ${reading.toFixed(1)} s; since the start ${seconds.toFixed(1)} s`);
  console.log(`   index directory ${megabytes(directoryBytes(directory))} MB (${(directoryBytes(directory) / state.textBytes).toFixed(2)} bytes a byte of text); peak resident memory ${peakResident()} MB`);
  lastQueries = drawnQueries(SEED + Math.round(state.textBytes / 1e6));
  console.log(`2. scope: everything`);
  reportQueries(lastQueries, EVERYWHERE, '');
  state.measureMilliseconds += performance.now() - measureStarted;
}

// Put the documents, file by file, newest first.
const targets = options.targets.map((megabytesOfText) => megabytesOfText * 1e6);
let nextTarget = 0, deadlineReached = false;
let batch = [];
function flush() {
  if (batch.length === 0) return;
  const started = performance.now();
  index.transaction(() => { for (const document of batch) index.put(document); });
  state.putMilliseconds += performance.now() - started;
  if (options.groups) putTransactions.push(performance.now() - started);
  batch = [];
}
outer: for (const [ordinal, file] of files.entries()) {
  if (nextTarget >= targets.length) break;
  let lines;
  try { lines = linesOf(file.path); } catch { continue; }
  try {
    for (const { offset, bytes } of lines) {
      let entry;
      try { entry = JSON.parse(bytes.toString('utf8')); } catch { entry = undefined; }
      if (entry === null || typeof entry !== 'object' || Array.isArray(entry)) { state.unparsable += 1; continue; }
      let part = -1;
      for (const { kind, text } of partsOf(entry)) {
        part += 1;
        if (!wanted(kind) || typeof text !== 'string' || text.length === 0) continue;
        const size = Buffer.byteLength(text, 'utf8');
        const document = { key: keyOf(ordinal, offset, part), digest: createHash('sha256').update(text, 'utf8').digest('hex'), text };
        batch.push(options.groups ? { ...document, group: String(ordinal) } : document);
        state.documents += 1;
        state.textBytes += size;
        sampled(text, size);
        if (file.group !== null) { const of = perProject.get(file.group) ?? []; of.push(ordinal, offset, part); perProject.set(file.group, of); }
        if (options.groups) {
          const of = perFile.get(ordinal) ?? []; of.push(offset, part); perFile.set(ordinal, of);
          if (file.group !== null) { const sessions = filesOfProject.get(file.group) ?? new Set(); sessions.add(ordinal); filesOfProject.set(file.group, sessions); }
        }
        if (batch.length === BATCH_DOCUMENTS) flush();
        if (state.textBytes >= targets[nextTarget]) {
          flush();
          measure(options.targets[nextTarget]);
          nextTarget += 1;
          if (nextTarget >= targets.length) break outer;
        }
      }
      if (performance.now() > deadline) { deadlineReached = true; break outer; }
    }
  } catch {
    // A file that cannot be read to its end: what was read of it stays indexed.
  }
  flush();
  state.filesRead += 1;
  state.fileBytes += file.size;
}
flush();
if (nextTarget < targets.length) {
  console.log(deadlineReached ? '\nthe deadline ended the putting' : '\nthe corpus ended before the next target');
  measure(null);
}

// 3. A new process: the time to open the index and to give a first answer. The index is in a tmpfs: no disk is read.
index.close();
index = null;
const closedBytes = directoryBytes(directory);
function cold(query, literal) {
  const started = performance.now();
  const child = spawnSync(process.execPath, [fileURLToPath(import.meta.url), '--search', options.search, '--cold'], { input: JSON.stringify({ directory, query, literal }), encoding: 'utf8', stdio: ['pipe', 'pipe', 'ignore'] });
  const wall = performance.now() - started;
  if (child.status !== 0) return 'failed';
  const told = JSON.parse(child.stdout);
  return `process ${ms(wall)} ms, of which loading the engine ${ms(told.importMs)}, opening the index ${ms(told.openMs)}, the first answer ${ms(told.firstAnswerMs)}; matches ${told.matches}`;
}
console.log(`\n3. a new process on the index of ${megabytes(state.textBytes)} MB of text (directory ${megabytes(closedBytes)} MB after it was closed), three times each:`);
for (let time = 0; time < 3; time++) console.log(`   a words query of an indexed chunk: ${cold(lastQueries.wordQueries[time], null)}`);
for (let time = 0; time < 3; time++) console.log(`   the pair of the two most frequent words: ${cold(lastQueries.frequent[0], null)}`);
for (let time = 0; time < 3; time++) console.log(`   the candidates of a literal: ${cold(null, lastQueries.literals[time])}`);

// 4. The same searches under the engine's scope: the keys of one project directory of the main sessions.
// With --groups section 5 holds this scope beside the scope of groups, and this section is left out.
if (!options.groups && performance.now() < deadline && perProject.size > 0) {
  index = openSearchIndex({ directory });
  const bySize = [...perProject.values()].sort((a, b) => b.length - a.length);
  const chosen = [['the project with the most documents', bySize[0]], ['the project of median size', bySize[Math.floor(bySize.length / 2)]]];
  console.log(`\n4. scope: the documents of one project directory (${perProject.size} projects have documents in this index)`);
  for (const [title, places] of chosen) {
    if (performance.now() > deadline) { console.log('   the deadline ended the trial here'); break; }
    const keys = new Set();
    for (let at = 0; at < places.length; at += 3) keys.add(keyOf(places[at], places[at + 1], places[at + 2]));
    const scope = { kind: 'keys', keys };
    console.log(`   ${title}: ${keys.size} documents (${(100 * keys.size / state.documents).toFixed(1)} % of the index)`);
    // Queries of the whole index, most of which match nothing in one project; and queries drawn from this project's own documents.
    reportQueries(lastQueries, scope, '  queries of the whole index: ');
    const own = ownQueries([...keys], SEED + keys.size);
    if (own !== null) reportQueries(own, scope, '  queries of its own documents: ');
  }
}

/** Queries drawn from chunks of the documents of `keys`, as the queries of the whole index are drawn from the reservoir; null where no chunk could be read. */
function ownQueries(keys, seed) {
  const draw = new Random(seed);
  const saved = reservoir.splice(0, reservoir.length);
  for (let attempt = 0; attempt < 4000 && reservoir.length < OWN_QUERY_CHUNKS; attempt++) {
    const text = textOf(keys[draw.below(keys.length)]);
    if (text === null || Buffer.byteLength(text, 'utf8') < MIN_SOURCE_BYTES) continue;
    const chunks = chunksOf(text);
    const chunk = chunks[draw.below(chunks.length)];
    reservoir.push(text.slice(chunk.start, chunk.start + chunk.length));
  }
  const queries = reservoir.length > 0 ? drawnQueries(seed) : null;
  reservoir.splice(0, reservoir.length, ...saved);
  return queries;
}

// 5. The index by group: each search narrowed to a set of groups beside the same call without a scope, asked in turn.
if (options.groups && performance.now() < deadline && perFile.size > 0) {
  if (index === null) index = openSearchIndex({ directory });
  const keysOfFile = (ordinal) => { const places = perFile.get(ordinal); const keys = []; for (let at = 0; at < places.length; at += 2) keys.push(keyOf(ordinal, places[at], places[at + 1])); return keys; };
  /** The times of `call` for each query, without a scope and under `scope`, in turn; and what the narrowed call counted. */
  function compared(queries, scope, call) {
    const everywhere = [], narrowed = [], counted = [];
    const timed = (query, under, times) => {
      const started = performance.now();
      let told = null;
      try { told = call(query, under); } catch { /* a refused query is refused under every scope */ }
      times.push(performance.now() - started);
      return told;
    };
    // Whichever of the two is asked second finds what the first has read: each is first in every other round.
    for (let round = 0; round < COMPARISON_ROUNDS; round++) {
      for (const query of queries) {
        if (round % 2 === 0) timed(query, EVERYWHERE, everywhere);
        const told = timed(query, scope, narrowed);
        if (told !== null) counted.push(told);
        if (round % 2 === 1) timed(query, EVERYWHERE, everywhere);
      }
    }
    return { everywhere, narrowed, counted };
  }
  const wordsCall = (query, scope) => index.words(query, scope, PAGE).total;
  const literalCall = (literal, scope) => { const answer = index.literalCandidates(literal, scope); return answer.kind === 'narrowed' ? answer.keys.size : 0; };
  function reportCompared(label, queries, scope, call, allowed) {
    const told = compared(queries, scope, call);
    const without = quantile(told.everywhere, 0.5), under = quantile(told.narrowed, 0.5);
    console.log(`     ${label}, ${queries.length} queries, ${COMPARISON_ROUNDS} times each: without a scope ms ${spread(told.everywhere)}; narrowed ms ${spread(told.narrowed)}; counted in the scope ${counts(told.counted)}; allowed at the median ${ms(allowed(without))}: ${under <= allowed(without) ? 'within' : 'ABOVE'}`);
  }
  function reportScope(title, groups, keys, allowed, allowedOfLiteral, allowedText) {
    const scope = { kind: 'groups', groups };
    console.log(`   ${title}: ${groups.size} groups, ${keys.length} documents (${(100 * keys.length / state.documents).toFixed(1)} % of the index); allowed: ${allowedText}`);
    const own = ownQueries(keys, SEED + keys.length + 1);
    for (const [name, queries] of [['queries of the whole index', lastQueries], ['queries of its own documents', own]]) {
      if (queries === null) continue;
      reportCompared(`words, ${name}`, queries.wordQueries, scope, wordsCall, allowed);
      reportCompared(`literalCandidates, ${name}`, queries.literals, scope, literalCall, allowedOfLiteral);
      reportCompared(`words, pairs of frequent words, ${name}`, queries.frequent, scope, wordsCall, allowed);
    }
    return own;
  }
  console.log(`\n5. the index by group: a document's group is its session file (${perFile.size} groups; ${filesOfProject.size} projects have groups in this index)`);
  const projects = [...filesOfProject.values()].map((sessions) => ({ sessions, documents: sum([...sessions].map((ordinal) => perFile.get(ordinal).length / 2)) })).sort((a, b) => b.documents - a.documents);
  if (projects.length > 0) {
    const largest = projects[0];
    const keys = [...largest.sessions].flatMap(keysOfFile);
    const own = reportScope('the project with the most documents', new Set([...largest.sessions].map(String)), keys, (without) => 3 * without + 10, (without) => 3 * without + 10, 'three times the call without a scope plus 10 ms');
    // The same scope as the engine had it before: the keys of the project's documents.
    const byKeys = { kind: 'keys', keys: new Set(keys) };
    if (own !== null) {
      const worded = timedWords(own.wordQueries, byKeys);
      const started = performance.now();
      for (const literal of own.literals) index.literalCandidates(literal, byKeys);
      console.log(`     the same project as a scope of its ${keys.length} keys, queries of its own documents, once each: words ms ${spread(worded.times)}; literalCandidates ms ${ms((performance.now() - started) / Math.max(1, own.literals.length))} a call on average`);
    }
  }
  const bySize = [...perFile.entries()].sort((a, b) => a[1].length - b[1].length);
  const [medianFile] = bySize[Math.floor(bySize.length / 2)];
  reportScope('one session of median size', new Set([String(medianFile)]), keysOfFile(medianFile), (without) => without, (without) => without + Math.max(0.1 * without, 2), 'for words the call without a scope; for literalCandidates that plus the larger of 10 % and 2 ms');

  // For information, under no criterion: the literal of the most candidates among the frequent words, narrowed to
  // that one session. Every candidate is found first and then asked for its group.
  const oneSession = { kind: 'groups', groups: new Set([String(medianFile)]) };
  const frequentWords = [...frequency].sort((a, b) => b[1] - a[1]).map(([word]) => word).filter((word) => Array.from(word).length >= 3 && word.isWellFormed()).slice(0, 2 * FREQUENT_WORDS);
  let widest = null;
  for (const word of frequentWords) {
    const answer = index.literalCandidates(word, EVERYWHERE);
    if (answer.kind === 'narrowed' && (widest === null || answer.keys.size > widest.candidates)) widest = { word, candidates: answer.keys.size };
  }
  if (widest !== null) {
    const told = compared([widest.word], oneSession, literalCall);
    const inScope = told.counted.length === 0 ? 0 : told.counted[0];
    console.log(`   a literal that most documents hold (the frequent word of the most candidates: ${widest.candidates} documents, ${(100 * widest.candidates / state.documents).toFixed(1)} % of the index), narrowed to that session, ${COMPARISON_ROUNDS} times: without a scope ms ${spread(told.everywhere)}; narrowed ms ${spread(told.narrowed)}; candidates in the session ${inScope}, passed over ${widest.candidates - inScope}`);
  }

  // Every group of the index: the same documents as without a scope, so what is measured is the set of the names.
  const everyGroup = { kind: 'groups', groups: new Set([...perFile.keys()].map(String)) };
  console.log(`   every group of the index: ${everyGroup.groups.size} names, every document; what a narrowed call costs more here is the names`);
  reportCompared('words, queries of the whole index', lastQueries.wordQueries, everyGroup, wordsCall, (without) => 3 * without + 10);
  reportCompared('literalCandidates, queries of the whole index', lastQueries.literals, everyGroup, literalCall, (without) => 3 * without + 10);

  // The removal of the group with the most documents, call by call.
  const [largestFile, largestPlaces] = bySize[bySize.length - 1];
  const before = index.counts();
  const callTimes = [], removedByCall = [];
  let more = true;
  for (let calls = 0; calls < REMOVAL_CALLS_AT_MOST && more; calls++) {
    const started = performance.now();
    const told = index.removeGroup(String(largestFile));
    callTimes.push(performance.now() - started);
    removedByCall.push(told.removed);
    more = told.more;
  }
  const after = index.counts();
  console.log(`   the write lock of a transaction of ${BATCH_DOCUMENTS} puts while the index was filled, ms: ${lockSpread(putTransactions)}`);
  console.log(`   removeGroup of the group with the most documents (${largestPlaces.length / 2} documents): ${callTimes.length} calls, ms a call ${lockSpread(callTimes)}, ${(sum(callTimes) / 1000).toFixed(1)} s together; documents removed a call ${counts(removedByCall)}; more left ${more}`);
  console.log(`     documents ${before.documents} before and ${after.documents} after (${before.documents - after.documents} removed), chunks ${before.chunks} and ${after.chunks} (${before.chunks - after.chunks} removed, ${((before.chunks - after.chunks) / Math.max(1, callTimes.length)).toFixed(0)} a call)`);
  const gone = index.words(lastQueries.wordQueries[0], { kind: 'groups', groups: new Set([String(largestFile)]) }, PAGE).total;
  console.log(`     a words query narrowed to the removed group counts ${gone}`);
}
console.log(`\nthe whole trial took ${((performance.now() - began) / 1000).toFixed(1)} s; peak resident memory ${peakResident()} MB${deadlineReached ? '; the deadline ended the putting' : ''}`);
