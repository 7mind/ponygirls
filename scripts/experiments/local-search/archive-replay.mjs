#!/usr/bin/env node
/**
 * A replay of the context archive's find, as landed, on one real session file: how its search index fills at
 * boundaries, what a boundary costs, whether a literal find through the index answers what the scan answers, what
 * a word find returns, and what the filling costs again after the session is opened again. It runs the extension's
 * own code with the real engine and the real clock. Run with Node 24.22+ from anywhere:
 *
 *   sdk=$(nix build --no-link --print-out-paths .#pi-coding-agent)/lib/node_modules/pi-monorepo
 *   search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
 *   node --max-old-space-size=65536 archive-replay.mjs --sdk "$sdk" --search "$search" SESSION.jsonl
 *
 * It reads the session file where it is and changes nothing of it: the file is not opened through Pi's session
 * manager, which rewrites a file of an older format. It writes numbers only: counts, sizes, times, booleans; never a
 * literal, a word, an excerpt, a key, an entry id or a path. The index of a session lets a reader reconstruct its
 * text, so it is built in a private directory of its own under $XDG_RUNTIME_DIR (the user's cache directory where
 * that is unset), never beside the session file, and that directory is removed when the process ends, on a failure
 * and on an interrupt too (not on SIGKILL). No model, no network.
 */
import { createReadStream, mkdtempSync, readFileSync, readdirSync, rmSync, statSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { cpus, homedir, loadavg } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node archive-replay.mjs --sdk PI_SDK_ROOT --search PI_SEARCH_PACKAGE SESSION.jsonl';
const EXTENSION = new URL('../../../nix/pkg/pi-extensions/ponygirls-context-archive/', import.meta.url);
/** The session format this replay reads as the session manager does; an older one is migrated by Pi, not here. */
const SESSION_VERSION = 3;
const SEED = 20261205;
const PRESENT_LITERALS = 20;
const ABSENT_LITERALS = 3;
const LITERAL_UNITS_FROM = 8;
const LITERAL_UNITS_TO = 24;
const ABSENT_UNITS = 24;
const WORD_QUERIES = 10;
const MAX_QUERY_WORDS = 3;
/** A word of a drawn query: long enough to mean something, short enough for three to fit a query. */
const WORD_UNITS_FROM = 3;
const WORD_UNITS_TO = 32;
/** How much text after a drawn place is cut into words. */
const WORD_WINDOW_UNITS = 600;
const MAX_PAGES = 5;
const IDLE_BOUNDARIES = 20;
const DRAW_ATTEMPTS = 500;
const SCRATCH_PREFIX = 'archive-replay-';

function argumentsOf(argv) {
  const named = {};
  const positional = [];
  for (let at = 0; at < argv.length; at++) {
    if (argv[at] === '--sdk' || argv[at] === '--search') named[argv[at].slice(2)] = argv[++at];
    else positional.push(argv[at]);
  }
  if (named.sdk === undefined || named.search === undefined || positional.length !== 1) throw new Error(USAGE);
  return { sdk: named.sdk, search: named.search, file: positional[0] };
}
const options = argumentsOf(process.argv.slice(2));

/** The entry module of a package, as its package.json exports it. */
function entryOf(root) {
  const main = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).exports['.'];
  const relative = main.import === undefined ? main.default : main.import;
  return pathToFileURL(join(root, relative)).href;
}
// The extension's sources import these two packages by name; Pi and the extensions' bundle supply them there.
const PACKAGES = new Map([['@earendil-works/pi-coding-agent', entryOf(options.sdk)], ['@ponygirls/pi-search', entryOf(options.search)]]);
registerHooks({ resolve: (specifier, context, nextResolve) => nextResolve(PACKAGES.has(specifier) ? PACKAGES.get(specifier) : specifier, context) });

// The counter of the extension's tests: every SHA-256 started in this process. An original that is read is hashed once.
const { hashesIn } = await import(new URL('tests/work-count.mjs', EXTENSION).href);
const { ArchiveLedger, MAX_FIND_ITEMS, MAX_FIND_QUERY_CHARS, archivedTexts, archivesOnBranch, recallArchiveThrough, recallArchiveWith } = await import(new URL('src/archive.ts', EXTENSION).href);
const { ArchiveSearch, FILL_SLICE_MILLISECONDS, SYSTEM_SEARCH_PORTS } = await import(new URL('src/search.ts', EXTENSION).href);
const { runs } = await import(PACKAGES.get('@ponygirls/pi-search'));

const now = () => performance.now();
const sorted = (values) => [...values].sort((a, b) => a - b);
const quantile = (values, q) => { const ordered = sorted(values); return ordered[Math.min(ordered.length - 1, Math.floor(q * ordered.length))]; };
const median = (values) => quantile(values, 0.5);
const sum = (values) => values.reduce((total, value) => total + value, 0);
const ms = (value) => value.toFixed(1);
const megabytes = (bytes) => (bytes / 1e6).toFixed(1);
const load = () => loadavg().map((value) => value.toFixed(0)).join(' / ');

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

/** Lines split at line feeds only: a JSON string may hold U+2028, which readline treats as a line end. */
async function* lines(path) {
  let rest = '';
  for await (const chunk of createReadStream(path, { encoding: 'utf8', highWaterMark: 1 << 24 })) {
    let from = 0;
    for (let at = chunk.indexOf('\n'); at >= 0; at = chunk.indexOf('\n', from)) {
      const line = rest + chunk.slice(from, at);
      rest = '';
      from = at + 1;
      if (line.length > 0) yield line;
    }
    rest += chunk.slice(from);
  }
  if (rest.length > 0) yield rest;
}

/** The branch of the file's last entry, as the session manager takes it: entries by id, from the leaf to the root. */
async function leafBranch(path) {
  const byId = new Map();
  let leaf = null, version = null, entries = 0, unreadable = 0;
  for await (const line of lines(path)) {
    let entry;
    // A session that is running may be writing its last line.
    try { entry = JSON.parse(line); } catch { unreadable++; continue; }
    if (entry === null || typeof entry !== 'object') { unreadable++; continue; }
    if (entry.type === 'session') { version = entry.version; continue; }
    entries++;
    byId.set(entry.id, entry);
    leaf = entry;
  }
  const branch = [];
  for (let current = leaf; current !== null && current !== undefined; current = current.parentId ? byId.get(current.parentId) : null) branch.push(current);
  branch.reverse();
  return { branch, entries, unreadable, version };
}

function privateScratch() {
  const runtime = process.env.XDG_RUNTIME_DIR;
  const cache = process.env.XDG_CACHE_HOME;
  const base = runtime !== undefined && runtime !== '' ? runtime : cache !== undefined && cache !== '' ? cache : join(homedir(), '.cache');
  // mkdtemp creates the directory with mode 0700 whatever the umask.
  return mkdtempSync(join(base, SCRATCH_PREFIX));
}
/** The bytes of the files of a directory whose names end with `suffix`. */
const directorySize = (directory, suffix) => sum(readdirSync(directory).filter((name) => name.endsWith(suffix)).map((name) => statSync(join(directory, name)).size));
/** SQLite keeps what is not yet in the database file in a file of this suffix beside it. */
const WRITE_AHEAD_LOG_SUFFIX = '-wal';

function outcome(run) {
  try { return { value: run() }; } catch (error) { return { error: String(error) }; }
}
const same = (left, right) => JSON.stringify(left) === JSON.stringify(right);

/** Up to MAX_PAGES pages of a literal find, each with its time and the originals it read. */
function pagesOf(recall, query) {
  const pages = [];
  for (let offset = 0; offset !== null && pages.length < MAX_PAGES;) {
    const started = now();
    const { hashes, value } = hashesIn(() => outcome(() => recall({ action: 'find', query, offset, limit: MAX_FIND_ITEMS })));
    pages.push({ ms: now() - started, read: hashes, answer: value });
    offset = value.value === undefined ? null : value.value.nextOffset;
  }
  return pages;
}
/** In what kinds two page sequences differ; empty where they are equal. Kinds only, nothing of the answers. */
function differences(indexed, scanned) {
  const kinds = new Set();
  if (indexed.length !== scanned.length) kinds.add('pages');
  for (let at = 0; at < Math.min(indexed.length, scanned.length); at++) {
    const left = indexed[at].answer, right = scanned[at].answer;
    if (same(left, right)) continue;
    if (left.value === undefined || right.value === undefined) { kinds.add('error'); continue; }
    const a = left.value.matches, b = right.value.matches;
    const ids = (matches) => matches.map((match) => match.entryId);
    if (a.length !== b.length) kinds.add('count');
    else if (!same(ids(a), ids(b))) kinds.add(same(ids(a).sort(), ids(b).sort()) ? 'order' : 'entries');
    else if (!same(a.map((match) => [match.readOffset, match.readLimit]), b.map((match) => [match.readOffset, match.readLimit]))) kinds.add('offsets');
    else if (!same(a, b)) kinds.add('content');
    if (left.value.nextOffset !== right.value.nextOffset) kinds.add('next-offset');
  }
  return [...kinds];
}

const scratch = privateScratch();
const search = new ArchiveSearch(SYSTEM_SEARCH_PORTS);
process.on('exit', () => { search.close(); rmSync(scratch, { recursive: true, force: true }); });
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));

console.log(`host: ${cpus().length} processors, load average ${load()} at the start`);
const readStarted = now();
const session = await leafBranch(options.file);
console.log(`session file: ${megabytes(statSync(options.file).size)} MB, format version ${session.version}, ${session.entries} entries, ${session.unreadable} unreadable lines; read in ${((now() - readStarted) / 1000).toFixed(1)} s`);
if (session.version !== SESSION_VERSION) { console.log('not replayed: the session manager would migrate this file first'); process.exit(0); }
const { branch } = session;
const ledger = new ArchiveLedger();
const verifyStarted = now();
const verified = hashesIn(() => outcome(() => archivesOnBranch(branch, ledger)));
if (verified.value.value === undefined) { console.log('not replayed: the branch does not verify, as it would not in the session'); process.exit(0); }
const archives = verified.value.value;
console.log(`branch of the last entry: ${branch.length} entries, ${archives.length} archives; first verification (each original hashed once, as before the first request of a session) ${ms(now() - verifyStarted)} ms`);
if (archives.length === 0) { console.log('nothing to replay: no archive on the branch'); process.exit(0); }
const indexDirectory = join(scratch, 'index');
search.at(indexDirectory);

/** What a boundary does (archivesOnBranch, then fill), again and again until one finds nothing left to index. */
function fillUntilSettled() {
  const calls = [];
  const begun = now();
  for (;;) {
    const started = now();
    const onBranch = archivesOnBranch(branch, ledger);
    const listed = now();
    const { hashes } = hashesIn(() => search.fill([], onBranch));
    const ended = now();
    if (hashes === 0) return { calls, total: now() - begun };
    calls.push({ fill: ended - listed, boundary: ended - started, archives: hashes });
  }
}
function reportFill({ calls, total }) {
  const times = calls.map((call) => call.fill), counts = calls.map((call) => call.archives), boundaries = calls.map((call) => call.boundary);
  console.log(`  calls ${calls.length}; archives put ${sum(counts)}; total ${(total / 1000).toFixed(1)} s`);
  console.log(`  a call (budget ${FILL_SLICE_MILLISECONDS} ms): median ${ms(median(times))} ms, 95th percentile ${ms(quantile(times, 0.95))} ms, maximum ${ms(Math.max(...times))} ms; calls above twice the budget ${times.filter((time) => time > 2 * FILL_SLICE_MILLISECONDS).length}; the first call, which opens the index, ${ms(times[0])} ms`);
  console.log(`  archives a call: median ${median(counts)}, minimum ${Math.min(...counts)}, maximum ${Math.max(...counts)}`);
  console.log(`  a boundary while filling (archivesOnBranch + fill): median ${ms(median(boundaries))} ms, maximum ${ms(Math.max(...boundaries))} ms`);
}

const rssBefore = process.memoryUsage().rss;
const filled = fillUntilSettled();
const status = search.statusLine();
const rssAfter = process.memoryUsage().rss;
if (filled.calls.length === 0) { console.log(`not replayed: no archive was put; index failed ${status.includes('failed')}`); process.exit(0); }
console.log('\nfill of an empty index, by calls of fill([], archives) as a boundary makes them');
reportFill(filled);
console.log(`  index failed ${status.includes('failed')}; index replaced ${status.includes('replaced')}`);
// A query of one letter: the answer's count of unindexed archives is what is asked for, not its hits.
const unindexable = outcome(() => search.ranked(archives, 'a', 0, 1));
console.log(`  archives that could not be indexed: ${unindexable.value === undefined ? 'unknown (the word search is unavailable)' : unindexable.value.unindexed}`);
console.log(`  index directory ${megabytes(directorySize(indexDirectory, ''))} MB, of which write-ahead log ${megabytes(directorySize(indexDirectory, WRITE_AHEAD_LOG_SUFFIX))} MB; resident memory ${megabytes(rssBefore)} MB before, ${megabytes(rssAfter)} MB after`);

const idle = [];
for (let count = 0; count < IDLE_BOUNDARIES; count++) {
  const started = now();
  const onBranch = archivesOnBranch(branch, ledger);
  const listed = now();
  search.fill([], onBranch);
  idle.push({ list: listed - started, fill: now() - listed, both: now() - started });
}
console.log(`\na boundary with nothing to do (everything indexed), median of ${IDLE_BOUNDARIES}: archivesOnBranch ${ms(median(idle.map((one) => one.list)))} ms + fill ${ms(median(idle.map((one) => one.fill)))} ms = ${ms(median(idle.map((one) => one.both)))} ms; maximum ${ms(Math.max(...idle.map((one) => one.both)))} ms`);

// Literals: runs of 8 to 24 units at a seeded place of a seeded archive, as they stand; and strings that occur nowhere.
const random = new Random(SEED);
function drawnText() {
  for (let attempt = 0; attempt < DRAW_ATTEMPTS; attempt++) {
    const { record, source } = archives[random.below(archives.length)];
    const texts = archivedTexts(record, source, null);
    const long = texts === null ? [] : texts.filter(({ text }) => text.length >= LITERAL_UNITS_TO);
    if (long.length > 0) return long[random.below(long.length)].text;
  }
  throw new Error('no archived text long enough to draw from');
}
function drawnLiteral() {
  for (let attempt = 0; attempt < DRAW_ATTEMPTS; attempt++) {
    const text = drawnText();
    const units = LITERAL_UNITS_FROM + random.below(LITERAL_UNITS_TO - LITERAL_UNITS_FROM + 1);
    const literal = text.slice(random.below(text.length - units + 1)).slice(0, units);
    if (literal.trim().length > 0) return literal;
  }
  throw new Error('no literal drawn');
}
const ALPHABET = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789';
const absentLiteral = () => Array.from({ length: ABSENT_UNITS }, () => ALPHABET[random.below(ALPHABET.length)]).join('');
const literals = [
  ...Array.from({ length: PRESENT_LITERALS }, () => ({ kind: 'drawn', query: drawnLiteral() })),
  ...Array.from({ length: ABSENT_LITERALS }, () => ({ kind: 'absent', query: absentLiteral() })),
];
console.log(`\nliteral find, pages of ${MAX_FIND_ITEMS}, up to ${MAX_PAGES} pages: through the index against the scan (times in ms; read = originals serialised and hashed)`);
console.log('  case kind   units well-formed pages matches equal | first page: index ms, scan ms, index read, scan read | all pages: index ms, scan ms, index read, scan read');
let unequal = 0;
const firstIndexed = [], firstScanned = [];
for (const [number, { kind, query }] of literals.entries()) {
  const indexed = pagesOf((request) => recallArchiveThrough(ledger, search, branch, request), query);
  const scanned = pagesOf((request) => recallArchiveWith(ledger, branch, request), query);
  const kinds = differences(indexed, scanned);
  if (kinds.length > 0) unequal++;
  const matches = sum(scanned.map((page) => page.answer.value === undefined ? 0 : page.answer.value.matches.length));
  const errors = scanned.filter((page) => page.answer.value === undefined).length;
  firstIndexed.push(indexed[0].ms); firstScanned.push(scanned[0].ms);
  console.log(`  ${String(number + 1).padStart(4)} ${kind.padEnd(6)} ${String(query.length).padStart(5)} ${String(query.isWellFormed()).padStart(11)} ${String(scanned.length).padStart(5)} ${String(matches).padStart(7)} ${String(kinds.length === 0).padStart(5)} | ` +
    `${ms(indexed[0].ms).padStart(8)} ${ms(scanned[0].ms).padStart(8)} ${String(indexed[0].read).padStart(6)} ${String(scanned[0].read).padStart(6)} | ` +
    `${ms(sum(indexed.map((page) => page.ms))).padStart(8)} ${ms(sum(scanned.map((page) => page.ms))).padStart(8)} ${String(sum(indexed.map((page) => page.read))).padStart(6)} ${String(sum(scanned.map((page) => page.read))).padStart(6)}` +
    (kinds.length === 0 ? '' : `  differs in: ${kinds.join(', ')}`) + (errors === 0 ? '' : `  pages the scan refused: ${errors}`));
}
console.log(`  cases that differ: ${unequal} of ${literals.length}; first page, median: index ${ms(median(firstIndexed))} ms, scan ${ms(median(firstScanned))} ms`);

// Word queries: one to three words that follow each other at a seeded place of a seeded archive.
function drawnWords() {
  for (let attempt = 0; attempt < DRAW_ATTEMPTS; attempt++) {
    const text = drawnText();
    const wanted = 1 + random.below(MAX_QUERY_WORDS);
    const found = runs(text.slice(random.below(text.length)).slice(0, WORD_WINDOW_UNITS)).filter((word) => word.length >= WORD_UNITS_FROM && word.length <= WORD_UNITS_TO).slice(1, 1 + wanted);
    if (found.length === wanted && found.join(' ').length <= MAX_FIND_QUERY_CHARS) return found;
  }
  throw new Error('no words drawn');
}
console.log(`\nword find, first page of ${MAX_FIND_ITEMS} (a hit is read back with its readOffset and readLimit)`);
console.log('  case words       ms   total unindexed hits read-back-equal refused');
for (let number = 0; number < WORD_QUERIES; number++) {
  const query = drawnWords();
  const started = now();
  const answer = outcome(() => recallArchiveThrough(ledger, search, branch, { action: 'find', mode: 'words', query: query.join(' '), offset: 0, limit: MAX_FIND_ITEMS }));
  const elapsed = now() - started;
  if (answer.value === undefined) { console.log(`  ${String(number + 1).padStart(4)} ${String(query.length).padStart(5)} ${ms(elapsed).padStart(8)}       -         -    -               -    true`); continue; }
  const readBack = answer.value.hits.filter((hit) => {
    const read = outcome(() => recallArchiveWith(ledger, branch, { action: 'read', entryId: hit.entryId, sha256: hit.sha256, offset: hit.readOffset, limit: hit.readLimit }));
    return read.value !== undefined && JSON.parse(`"${read.value.payload}"`) === hit.excerpt;
  }).length;
  console.log(`  ${String(number + 1).padStart(4)} ${String(query.length).padStart(5)} ${ms(elapsed).padStart(8)} ${String(answer.value.total).padStart(7)} ${String(answer.value.unindexed).padStart(9)} ${String(answer.value.hits.length).padStart(4)} ${`${readBack} of ${answer.value.hits.length}`.padStart(15)}   false`);
}
// A session opened again: the extension instance knows nothing of what the directory holds, and puts every archive again.
search.close();
search.at(indexDirectory);
const before = directorySize(indexDirectory, '');
const again = fillUntilSettled();
console.log('\nfill after the session is opened again (the same directory, a new instance of the search: every archive is put again, none is written)');
reportFill(again);
console.log(`  index failed ${search.statusLine().includes('failed')}; index directory grew by ${megabytes(directorySize(indexDirectory, '') - before)} MB`);

console.log(`\nhost: load average ${load()} at the end; resident memory ${megabytes(process.memoryUsage().rss)} MB`);
