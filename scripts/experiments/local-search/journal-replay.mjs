#!/usr/bin/env node
/**
 * A replay of the Historian's tool historian_recall, as landed, on the real project journals of a host: what `read`
 * answers for every revision, how the search index of `find` fills, whether a `find` through the index answers what a
 * `find` that reads the journal alone answers, and what both cost. It runs the extension's own code (the tool, the
 * search, the store's reader methods) with the real engine and the real clock. Run with Node 24.22+ from anywhere:
 *
 *   sdk=$(nix build --no-link --print-out-paths .#pi-coding-agent)/lib/node_modules/pi-monorepo
 *   search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
 *   node journal-replay.mjs --sdk "$sdk" --search "$search" [--extension HISTORIAN_DIRECTORY] PROJECTS_DIRECTORY
 *
 * `--extension` names the directory of the Historian extension whose code is replayed (default: this repository's),
 * so that the sources of another commit can be replayed with their engine; `../ponygirls-inbox/src/project.ts`, which
 * the store imports, must stand beside it.
 *
 * With the three options `--operation URL --manifest URL --credential FILE` (the embedding service's operation and
 * manifest addresses and the path of its key file) it also tries the mode hybrid of `find` against that service: how
 * the journal's texts are embedded by finds of that mode, and what the mode finds for questions made of the journal
 * itself. The titles and claims of the latest revisions and the questions go to that service and nowhere else. The
 * key file is read by the engine's client at each request and never by this script.
 *
 * PROJECTS_DIRECTORY holds one directory a project with its `journal.sqlite` (the agent directory's
 * `historian/projects`). A journal is read where it is and nothing of it is changed: it is opened read-only with
 * node:sqlite and never through the store's constructor, which creates tables and migrates an older schema. The
 * store's reader methods run over that connection; no statement holds a lock longer than its own execution, since a
 * journal may be in use by running sessions. Nothing is written beside a journal either: the index that `find` fills
 * lets a reader reconstruct the claims, so it is built in a private directory of its own under $XDG_RUNTIME_DIR (the
 * user's cache directory where that is unset), which is removed when the process ends, on a failure and on an
 * interrupt too (not on SIGKILL).
 *
 * It writes numbers and booleans only: never a title, a claim, a word, a literal, an excerpt, an episode id, a session
 * id, a project name or a path. The journals are numbered by the size of their files, the largest first. The queries
 * are drawn inside the process by a seeded rule and are neither printed nor written. No model, no network.
 *
 * What bounds a run on a large journal that sessions are writing. A call of `find` costs a time that grows with the
 * journal, and a query for a common word has thousands of hits, so the replay does not ask the tool for every page of
 * every answer (pages of 20, each a whole `find`): it compares the whole answer, every hit by its place, through the
 * search that the tool's `find` calls (one call of `JournalSearch.find` through the index, one without it, over one
 * reading of the journal, so a revision that a session commits meanwhile cannot part them), and asks the tool itself
 * for the first pages and the last page only. Not fetched through the tool are then the pages between those of an
 * answer of more than 80 hits; the table says how many hits that is. Where the journal gained a revision during the
 * tool's pages of a case, they are asked again, and after the last time they are counted as not settled and not
 * compared. Between two calls the replay lets the event loop run, so that a signal ends it and removes its index. It
 * writes to standard error, as it goes, the seconds of each part of each journal.
 *
 * It also times the tool's own calls as a session makes them, one each, on a second index of the journal: `list`,
 * `read` of the newest episode, and finds on the empty index, while it fills and when it is full, among them a find
 * for the word that most texts of the journal hold.
 */
import { mkdtempSync, readFileSync, readdirSync, rmSync, statSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { cpus, homedir, loadavg } from 'node:os';
import { dirname, join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { DatabaseSync } from 'node:sqlite';
import { pathToFileURL } from 'node:url';
import { profileIds, sessionIds } from '../../../nix/pkg/pi-extensions/model-ids.ts';

const USAGE = 'usage: node journal-replay.mjs --sdk PI_SDK_ROOT --search PI_SEARCH_PACKAGE [--extension HISTORIAN_DIRECTORY] [--operation URL --manifest URL --credential FILE] PROJECTS_DIRECTORY';
const OWN_EXTENSION = new URL('../../../nix/pkg/pi-extensions/ponygirls-historian/', import.meta.url);
const JOURNAL_FILE = 'journal.sqlite';
const SEED = 20261205;
const WORD_QUERIES = 20;
const ABSENT_WORD_QUERIES = 3;
const MAX_QUERY_WORDS = 3;
/** A word of a drawn query: long enough to mean something, short enough to stand whole in an excerpt. */
const WORD_UNITS_FROM = 3;
const WORD_UNITS_TO = 32;
const LITERALS = 20;
const ABSENT_LITERALS = 3;
const LITERAL_UNITS_FROM = 8;
const LITERAL_UNITS_TO = 24;
const ABSENT_UNITS = 24;
const DRAW_ATTEMPTS = 500;
/** How often `find` is called to fill an index before the replay says that it does not fill. */
const MAX_FILL_CALLS = 500;
/** After so many finds in a row that put no episode into the index, its filling is said to have stopped. */
const STALLED_CALLS = 5;
/** How often a call is made whose time is given as a median. */
const TIMED_REPEATS = 5;
/** The queries of the tool's own calls are drawn by a stream of their own, so that they do not move the cases. */
const OWN_CALLS_SEED = 1000;
const OWN_QUERY_WORDS = 2;
const OWN_LITERAL_UNITS = 16;
/** How often a comparison is made again because the journal gained a revision while it ran. */
const MAX_REPEATS = 3;
/** How many pages of an answer the tool is asked for from its beginning; of a longer answer the last page is asked for too. */
const MAX_PAGES_FOLLOWED = 3;
/** The limit of a call of the search that returns every hit. */
const ALL_HITS = Number.MAX_SAFE_INTEGER;
/** The bounds of a request to the embedding service: those the Home Manager option gives by default. */
const EMBEDDING_BOUNDS = { deadlineMs: 30_000, maxBatch: 16, maxInputBytes: 16_384, maxRequestBytes: 1_048_576, maxResponseBytes: 1_048_576 };
/** How often `find` of mode hybrid is called to embed a journal before the replay says that it does not end. */
const MAX_HYBRID_FILL_CALLS = 200;
/** The query of the finds that only embed; its hits are not looked at. */
const HYBRID_FILL_QUERY = 'what happened';
/** The first page of a question of the trial. */
const TRIAL_PAGE = 10;
const KNOWN_WORDS_CLAIMS = 50;
const KNOWN_WORDS = 8;
/** How long a statement waits for a session that is writing the journal. */
const BUSY_TIMEOUT_MILLISECONDS = 5_000;
const SCRATCH_PREFIX = 'journal-replay-';

function argumentsOf(argv) {
  const named = {};
  const positional = [];
  for (let at = 0; at < argv.length; at++) {
    if (['--sdk', '--search', '--extension', '--operation', '--manifest', '--credential'].includes(argv[at])) named[argv[at].slice(2)] = argv[++at];
    else positional.push(argv[at]);
  }
  if (named.sdk === undefined || named.search === undefined || positional.length !== 1) throw new Error(USAGE);
  const service = [named.operation, named.manifest, named.credential];
  if (service.some((value) => value !== undefined) && service.some((value) => value === undefined)) throw new Error(USAGE);
  const embedding = named.operation === undefined ? null : { operationUrl: named.operation, manifestUrl: named.manifest, credentialFile: named.credential };
  return { sdk: named.sdk, search: named.search, extension: named.extension === undefined ? null : named.extension, projects: positional[0], embedding };
}
const options = argumentsOf(process.argv.slice(2));
const EXTENSION = options.extension === null ? OWN_EXTENSION : pathToFileURL(options.extension.endsWith('/') ? options.extension : `${options.extension}/`);

/** The entry module of a package, as its package.json exports it. */
function entryOf(root) {
  const main = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).exports['.'];
  const relative = main.import === undefined ? main.default : main.import;
  return pathToFileURL(join(root, relative)).href;
}
// The extension's sources import these packages by name; Pi and the extensions' bundle supply them there. What Pi
// itself depends on (typebox) is resolved from Pi's root.
const PACKAGES = new Map([['@earendil-works/pi-coding-agent', entryOf(options.sdk)], ['@ponygirls/pi-search', entryOf(options.search)]]);
const SDK_DEPENDENCIES = new Set(['typebox']);
const SDK_PARENT = pathToFileURL(join(options.sdk, 'package.json')).href;
registerHooks({ resolve: (specifier, context, nextResolve) =>
  PACKAGES.has(specifier) ? nextResolve(PACKAGES.get(specifier), context)
    : SDK_DEPENDENCIES.has(specifier) ? nextResolve(specifier, { ...context, parentURL: SDK_PARENT })
      : nextResolve(specifier, context) });

const { JournalStore } = await import(new URL('src/store.ts', EXTENSION).href);
const { JournalSearch, SYSTEM_SEARCH_PORTS } = await import(new URL('src/journal-search.ts', EXTENSION).href);
const { JournalHybrid } = await import(new URL('src/journal-hybrid.ts', EXTENSION).href);
const { MAX_PAGE_ITEMS, hybridRecallTool, recallTool } = await import(new URL('src/recall.ts', EXTENSION).href);
const { JOURNAL_INTERPRETATION } = await import(new URL('src/chronicle-model.ts', EXTENSION).href);
const { MAX_CHUNK_BYTES, embeddingService, nodeEmbeddingDependencies, openSemanticSearch, parts, runs, words } = await import(PACKAGES.get('@ponygirls/pi-search'));

const now = () => performance.now();
const median = (values) => values.length === 0 ? Number.NaN : [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];
const sum = (values) => values.reduce((total, value) => total + value, 0);
const ms = (value) => Number.isNaN(value) ? '-' : value.toFixed(1);
const megabytes = (bytes) => (bytes / 1e6).toFixed(2);
const load = () => loadavg().map((value) => value.toFixed(0)).join(' / ');
const same = (left, right) => JSON.stringify(left) === JSON.stringify(right);
/** Lets the event loop run: a loop of calls that never wait would keep a signal's handler from ever running. */
const breath = () => new Promise((resolve) => { setImmediate(resolve); });
const seconds = (milliseconds) => (milliseconds / 1000).toFixed(1);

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

function privateScratch() {
  const runtime = process.env.XDG_RUNTIME_DIR;
  const cache = process.env.XDG_CACHE_HOME;
  const base = runtime !== undefined && runtime !== '' ? runtime : cache !== undefined && cache !== '' ? cache : join(homedir(), '.cache');
  // mkdtemp creates the directory with mode 0700 whatever the umask.
  return mkdtempSync(join(base, SCRATCH_PREFIX));
}
/** The bytes of the files of a directory; 0 for a directory that was never made. */
function directorySize(directory) {
  let names;
  try { names = readdirSync(directory); } catch { return 0; }
  return sum(names.map((name) => statSync(join(directory, name)).size));
}

/**
 * The kind of what a call threw, and nothing of its message beyond that: the contract's refusals by their first words,
 * anything else by the name and the code of the error.
 */
function kindOf(error) {
  const message = error instanceof Error ? error.message : String(error);
  const reason = message.startsWith(`${JOURNAL_INTERPRETATION}\n`) ? message.slice(JOURNAL_INTERPRETATION.length + 1) : message;
  // The refusals of the mode hybrid, the more particular first. A failure of the service is named by the kind that
  // the engine's client gives it, one of a closed set of words.
  const service = /\((configuration|credential|manifest|input|transport|deadline|cancelled|status|response-bound|stamp|not-json|output)\)/.exec(reason);
  const failure = service === null ? '' : `: ${service[1]}`;
  for (const [part, kind] of [['no manifest is adopted yet', `hybrid refused (the service's manifest was not learnt${failure})`],
    ["failed a request for the journal's texts", `hybrid refused (a request for texts failed${failure})`],
    ['the query could not be embedded', `hybrid refused (the query was not embedded${failure})`],
    ['the word search refuses the query', 'hybrid refused (the query has no word, or a word too long)'], ['the query is blank', 'hybrid refused (the query is blank)'],
    ['mode hybrid failed in this session', 'hybrid ended for the session'], ['mode hybrid needs the search index', 'hybrid refused (the text index failed)'],
    ['the call was cancelled', 'hybrid refused (cancelled)'], ['semantic search refused', 'hybrid refused (another refusal of the engine)']]) {
    if (reason.startsWith('find refused: ') && reason.includes(part)) return kind;
  }
  for (const [prefix, kind] of [['Journal evidence unavailable', 'evidence unavailable'], ['Invalid evidence time', 'invalid evidence time'],
    ['Invalid evidence actor', 'invalid evidence actor'], ['Invalid evidence session', 'invalid evidence session'], ['read refused: the offset', 'read refused (offset)'],
    ['read refused: the episode has no revision', 'read refused (no such revision)'], ['read refused: this project', 'read refused (no such episode)'],
    ['find refused', 'find refused (offset)'], ['search refused', 'search refused (the query)'], ['list refused', 'list refused (offset)']]) {
    if (reason.startsWith(prefix)) return kind;
  }
  const code = error instanceof Error && typeof error.code === 'string' ? ` ${error.code}` : '';
  return `other (${error instanceof Error ? error.name : typeof error}${code})`;
}
/** Counts by kind. */
class Tally {
  counts = new Map();
  add(kind) { this.counts.set(kind, (this.counts.get(kind) ?? 0) + 1); }
  get total() { return sum([...this.counts.values()]); }
  toString() { return this.counts.size === 0 ? 'none' : [...this.counts].map(([kind, count]) => `${kind}: ${count}`).join('; '); }
}

/**
 * The journal's reader as the tool gets it: the store's own three reading methods, run over a connection that can
 * write nothing. The store's constructor is not run; its instance holds the connection under the name `db`.
 */
function readerOver(database, number) {
  const store = Object.create(JournalStore.prototype);
  store.db = database;
  // Both searches share a private namespace. Compare tool hits with the journal by native identity.
  const ids = profileIds(scratch, number);
  return { addresses: { ids, shortSession: sessionIds(scratch).short }, nativeEpisode: id => ids.resolve('episode', id),
    latest: () => store.latest(), episodeRevision: (episodeId, revision) => store.episodeRevision(episodeId, revision), evidenceSource: (ref) => store.evidenceSource(ref) };
}
/** The tool over a reader and a search; a call gives the details of its answer or throws its refusal. */
function toolOver(journal, search) {
  const tool = recallTool(() => ({ journal, search, ...journal.addresses }));
  return async (params) => (await tool.execute('replay', params, undefined, undefined, undefined)).details;
}
/** The tool of a host with an embedding service, over a reader, a search and the search by words and meaning. */
function hybridToolOver(journal, search, hybrid) {
  const tool = hybridRecallTool(() => ({ journal, search, hybrid, ...journal.addresses }));
  return async (params) => (await tool.execute('replay', params, undefined, undefined, undefined)).details;
}
async function outcome(run) {
  try { return { value: await run() }; } catch (error) { return { kind: kindOf(error) }; }
}

/**
 * The pages of a find that the tool is asked for: the first ones, followed by `nextOffset`, and the last one of an
 * answer that goes on after them. The hits with the offset of each, the total of the first page, the time of each
 * call, and how many hits of the answer were not asked for.
 */
async function pagesAnswer(call, mode, query) {
  const hits = [], offsets = [], times = [];
  let total = null, unindexed = null, firstPage = null;
  for (let offset = 0, pages = 0; offset !== null; pages++) {
    // The last page begins at the last multiple of the page's size below the total, as following `nextOffset` gets there.
    if (pages === MAX_PAGES_FOLLOWED) offset = Math.max(offset, Math.floor((total - 1) / MAX_PAGE_ITEMS) * MAX_PAGE_ITEMS);
    await breath();
    const started = now();
    const page = await outcome(() => call({ action: 'find', mode, query, offset, limit: MAX_PAGE_ITEMS }));
    times.push(now() - started);
    if (page.value === undefined) return { refused: page.kind, hits, offsets, total, unindexed, times, firstPage, notAsked: null };
    if (total === null) { total = page.value.total; unindexed = page.value.unindexed; firstPage = page.value.hits; }
    page.value.hits.forEach((hit, at) => { hits.push(hit); offsets.push(offset + at); });
    offset = pages === MAX_PAGES_FOLLOWED ? null : page.value.nextOffset;
  }
  return { refused: null, hits, offsets, total, unindexed, times, firstPage, notAsked: total - hits.length };
}
const identity = (hit) => `${hit.episodeId} ${hit.revision} ${hit.matched === 'title' ? 'title' : hit.claim}`;
/** In what kinds the pages of two answers differ; empty where they are equal. Kinds only, nothing of the answers. */
function differences(indexed, scanned) {
  if (indexed.refused !== null || scanned.refused !== null) return indexed.refused === scanned.refused && same(indexed.hits, scanned.hits) ? [] : ['refusal'];
  const kinds = [];
  const left = indexed.hits.map(identity), right = scanned.hits.map(identity);
  if (indexed.total !== scanned.total || left.length !== right.length) kinds.push('count');
  else if (!same(left, right)) kinds.push(same([...left].sort(), [...right].sort()) ? 'order' : 'identity');
  else if (!same(indexed.hits, scanned.hits) || !same(indexed.offsets, scanned.offsets)) kinds.push('content');
  return kinds;
}
/**
 * The whole answer of the search that the tool's `find` calls, over one reading of the journal: every hit as its
 * episode, revision, title or claim, and the place in the text where what was asked begins.
 */
function wholeFound(search, latest, mode, query) {
  const started = now();
  try {
    const page = search.find(latest, mode, query, 0, ALL_HITS);
    const places = page.found.map(({ text, at }) => `${text.revision.episodeId} ${text.revision.revision} ${text.claim === null ? 'title' : text.claim + 1} ${at}`);
    return { refused: null, places, total: page.total, ms: now() - started };
  } catch (error) { return { refused: kindOf(error), places: [], total: null, ms: now() - started }; }
}
/** In what kinds two whole answers differ. */
function wholeDifferences(indexed, scanned) {
  if (indexed.refused !== null || scanned.refused !== null) return indexed.refused === scanned.refused ? [] : ['refusal'];
  if (indexed.total !== scanned.total || indexed.places.length !== scanned.places.length || indexed.total !== indexed.places.length) return ['count'];
  if (same(indexed.places, scanned.places)) return [];
  return [same([...indexed.places].sort(), [...scanned.places].sort()) ? 'order' : 'identity or place'];
}
/** Whether the hits that the tool's pages gave are, by episode, revision and claim, those of the whole answer at their offsets. */
function pagesOfWhole(pages, whole, nativeEpisode) {
  if (pages.refused !== null || whole.refused !== null) return pages.refused !== null && whole.refused !== null;
  return pages.total === whole.total && pages.hits.every((hit, at) => {
    const place = whole.places[pages.offsets[at]];
    return place !== undefined && place.startsWith(`${identity({ ...hit, episodeId: nativeEpisode(hit.episodeId) })} `);
  });
}

const scratch = privateScratch();
const opened = [];
process.on('exit', () => {
  for (const close of opened) { try { close(); } catch { /* The directory is removed either way. */ } }
  rmSync(scratch, { recursive: true, force: true });
});
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));
// An error's message may hold text of a journal: nothing that is thrown is printed as it is.
process.on('uncaughtException', (error) => { console.log(`the replay stopped: ${kindOf(error)}`); process.exit(1); });

const journals = readdirSync(options.projects)
  .map((name) => join(options.projects, name, JOURNAL_FILE))
  .filter((path) => { try { return statSync(path).isFile(); } catch { return false; } })
  .map((path) => ({ path, bytes: statSync(path).size }))
  .sort((a, b) => b.bytes - a.bytes);

console.log(`host: ${cpus().length} processors, load average ${load()} at the start; ${journals.length} journals, numbered by the size of their files, the largest first`);
console.log(`a find is asked for pages of ${MAX_PAGE_ITEMS}; times in ms; a text is a title or a claim of a latest revision`);

const exceptions = new Tally();
const rows = { sizes: [], read: [], calls: [], fill: [], find: [], cost: [], hits: [], parts: [], embedded: [], proxy: [], known: [] };
// The embedding service of the trial of the mode hybrid; no request is made here.
const service = options.embedding === null ? null : embeddingService({ ...options.embedding, model: null, revision: null, dimensions: null, sendDimensions: null,
  queryPrefix: null, documentPrefix: null, normalization: null, ...EMBEDDING_BOUNDS }, nodeEmbeddingDependencies());
/** Set when the service did not answer: the trial of the mode stops, for every journal that follows too. */
let serviceFailure = null;
const trial = { episodes: 0, hybridOwn: 0, wordsOwn: 0, chanceAsked: 0, hybridNext: 0, wordsNext: 0, claims: 0, knownWords: 0, knownHybrid: 0, hybridTimes: [], wordsTimes: [] };
const besides = [];

/** The replay of one journal: a row of each table. */
async function replay(index, { path, bytes }) {
  const number = String(index + 1).padStart(7);
  /** The names in the journal's directory: the replay adds none (a running session may). */
  const beside = () => readdirSync(dirname(path)).sort();
  const besideBefore = beside();
  const database = new DatabaseSync(path, { readOnly: true, timeout: BUSY_TIMEOUT_MILLISECONDS });
  opened.push(() => database.close());
  const reader = readerOver(database, number);
  /** What changes when a session commits a revision while the replay runs. */
  const state = () => { const row = database.prepare('SELECT count(*) AS revisions, coalesce(max(seq), 0) AS last FROM revisions').get(); return `${row.revisions} ${row.last}`; };
  const schema = database.prepare('PRAGMA user_version').get().user_version;

  // The seconds of each part, written to standard error as it ends and into a table at the end.
  const partSeconds = [];
  let partStarted = now();
  const partEnds = (name) => { partSeconds.push(seconds(now() - partStarted)); console.error(`journal ${index + 1}: ${name} ended after ${partSeconds.at(-1)} s`); partStarted = now(); };

  // Sizes.
  const latest = reader.latest();
  const texts = latest.flatMap((revision) => [revision.title, ...revision.claims.map((claim) => claim.text)]);
  const revisions = database.prepare('SELECT count(*) AS n FROM revisions').get().n;
  rows.sizes.push(`${number} ${megabytes(bytes).padStart(8)} ${String(schema).padStart(6)} ${String(latest.length).padStart(8)} ${String(revisions).padStart(9)} ${String(texts.length).padStart(6)} ` +
    `${String(sum(texts.map((text) => text.length))).padStart(10)} ${String(Math.max(0, ...texts.map((text) => text.length))).padStart(8)} ${String(texts.filter((text) => Buffer.byteLength(text, 'utf8') > MAX_CHUNK_BYTES).length).padStart(11)}`);

  const indexDirectory = join(scratch, String(index + 1));
  const search = new JournalSearch(SYSTEM_SEARCH_PORTS, indexDirectory);
  opened.push(() => search.close());
  const scanning = new JournalSearch({ open: () => { throw new Error('the replay gives this search no index'); }, now }, join(scratch, `${index + 1}-none`));
  const call = toolOver(reader, search), scan = toolOver(reader, scanning);

  // read: every revision of every episode, page by page to the end. The revisions of an episode are numbered from 1.
  const readKinds = new Tally();
  let answered = 0, pagesRead = 0, largestText = 0, mostPages = 0;
  partEnds('sizes');
  const readStarted = now();
  for (const head of latest) {
    for (let revision = 1; revision <= head.revision; revision++) {
      await breath();
      let pages = 0, failed = false, episodeId = head.episodeId;
      for (let offset = 0; offset !== null;) {
        const page = await outcome(() => call({ action: 'read', episodeId, revision, offset }));
        if (page.value === undefined) { readKinds.add(page.kind); failed = true; break; }
        pages++;
        largestText = Math.max(largestText, page.value.totalChars);
        episodeId = page.value.episodeId;
        offset = page.value.nextOffset;
      }
      if (!failed) answered++;
      pagesRead += pages;
      mostPages = Math.max(mostPages, pages);
    }
  }
  const readTime = now() - readStarted;
  partEnds('read');
  // list: its pages join to the episodes that the journal has. Each page is a reading of the journal of its own, so
  // the pages are asked for again where the journal gained a revision meanwhile; `unsettled` where it did every time.
  let listJoins = 'unsettled';
  for (let attempt = 0; attempt <= MAX_REPEATS && listJoins === 'unsettled'; attempt++) {
    const before = state();
    const listed = [];
    let listRefused = false;
    for (let offset = 0; offset !== null && latest.length > 0;) {
      await breath();
      const page = await outcome(() => call({ action: 'list', offset, limit: MAX_PAGE_ITEMS }));
      if (page.value === undefined) { exceptions.add(page.kind); listRefused = true; break; }
      listed.push(...page.value.episodes.map((episode) => reader.nativeEpisode(episode.episodeId)));
      offset = page.value.nextOffset;
    }
    const joins = !listRefused && same(listed, reader.latest().map((revision) => revision.episodeId));
    if (state() === before || listRefused) listJoins = joins;
  }
  partEnds('list');

  // The tool's own calls, one each, as a session makes them, on an index of their own: with the index empty, while
  // it fills, and with every episode held. The queries are two words and a literal of the journal, and its most
  // frequent word: the one that most texts hold.
  if (texts.length > 0) {
    const ownSearch = new JournalSearch(SYSTEM_SEARCH_PORTS, join(scratch, `${index + 1}-calls`));
    opened.push(() => ownSearch.close());
    const own = toolOver(reader, ownSearch);
    const ownRandom = new Random(SEED + OWN_CALLS_SEED + index);
    const ownDrawn = (make, otherwise) => { for (let attempt = 0; attempt < DRAW_ATTEMPTS; attempt++) { const value = make(); if (value !== null) return value; } return otherwise; };
    const twoWords = ownDrawn(() => {
      const text = texts[ownRandom.below(texts.length)];
      const found = runs(text.slice(ownRandom.below(text.length))).filter((word) => word.length >= WORD_UNITS_FROM && word.length <= WORD_UNITS_TO).slice(1, 1 + OWN_QUERY_WORDS);
      return found.length === OWN_QUERY_WORDS ? found.join(' ') : null;
    }, 'a');
    const literal = ownDrawn(() => {
      const text = texts[ownRandom.below(texts.length)];
      if (text.length < OWN_LITERAL_UNITS) return null;
      const drawn = text.slice(ownRandom.below(text.length - OWN_LITERAL_UNITS + 1)).slice(0, OWN_LITERAL_UNITS);
      return drawn.trim().length > 0 ? drawn : null;
    }, 'a');
    const textsHolding = new Map();
    for (const text of texts) for (const word of new Set([...words(text), ...parts(text)])) textsHolding.set(word, (textsHolding.get(word) ?? 0) + 1);
    const widest = [...textsHolding].reduce((most, entry) => entry[1] > most[1] ? entry : most, ['a', 0])[0];
    /** One call: its time, and its answer or null where it threw. */
    const timed = async (params) => {
      await breath();
      const started = now();
      const answer = await outcome(() => own(params));
      const time = now() - started;
      if (answer.value === undefined) { exceptions.add(answer.kind); return { ms: time, value: null }; }
      return { ms: time, value: answer.value };
    };
    const medianOf = async (params) => {
      const times = [];
      let value = null;
      for (let repeat = 0; repeat < TIMED_REPEATS; repeat++) { const call = await timed(params); times.push(call.ms); value = call.value; }
      return { ms: median(times), value };
    };
    const listed = await timed({ action: 'list' }), readNewest = await timed({ action: 'read', episodeId: latest[0].episodeId });
    const first = await timed({ action: 'find', query: twoWords }), second = await timed({ action: 'find', query: twoWords }), third = await timed({ action: 'find', mode: 'literal', query: literal });
    // The filling goes on by finds of the two words until nothing is unindexed, or no call puts an episode any more.
    let ownCalls = 3, left = third.value === null ? null : third.value.unindexed, stalled = 0, longestFilling = Math.max(first.ms, second.ms, third.ms);
    while (left !== null && left > 0 && stalled < STALLED_CALLS && ownCalls < MAX_FILL_CALLS) {
      const filling = await timed({ action: 'find', query: twoWords, limit: 1 });
      ownCalls++;
      longestFilling = Math.max(longestFilling, filling.ms);
      const leftNow = filling.value === null ? null : filling.value.unindexed;
      stalled = leftNow !== null && leftNow < left ? 0 : stalled + 1;
      left = leftNow;
    }
    const fullWords = await medianOf({ action: 'find', query: twoWords }), fullLiteral = await medianOf({ action: 'find', mode: 'literal', query: literal });
    const widestFirst = await medianOf({ action: 'find', query: widest });
    const widestHits = widestFirst.value === null ? null : widestFirst.value.total;
    const widestMiddle = widestHits === null ? { ms: Number.NaN } : await medianOf({ action: 'find', query: widest, offset: Math.floor(widestHits / 2) });
    ownSearch.close();
    rows.calls.push(`${number} ${ms(listed.ms).padStart(6)} ${ms(readNewest.ms).padStart(11)} ${ms(first.ms).padStart(11)} ${ms(second.ms).padStart(12)} ${ms(third.ms).padStart(7)} | ${String(ownCalls).padStart(10)} ${ms(longestFilling).padStart(12)} ${String(left).padStart(14)} | ` +
      `${ms(fullWords.ms).padStart(9)} ${ms(fullLiteral.ms).padStart(7)} ${ms(widestFirst.ms).padStart(17)} ${ms(widestMiddle.ms).padStart(18)} ${String(widestHits).padStart(11)} ${String(texts.length).padStart(8)}`);
  }
  partEnds('own calls');
  rows.read.push(`${number} ${String(answered + readKinds.total).padStart(9)} ${String(answered).padStart(8)} ${String(readKinds.total).padStart(5)} ${String(pagesRead).padStart(6)} ${String(largestText).padStart(13)} ${String(mostPages).padStart(10)} ` +
    `${ms(readTime).padStart(8)} ${String(listJoins).padStart(10)}  ${readKinds}`);

  // find, filling: calls until the index holds every episode. The query asks for one letter; its hits are not looked at.
  const fillTimes = [];
  let firstUnindexed = null, lastUnindexed = null, fillRefused = null;
  for (let calls = 0; calls < MAX_FILL_CALLS && lastUnindexed !== 0; calls++) {
    await breath();
    const started = now();
    const answer = await outcome(() => call({ action: 'find', query: 'a', limit: 1 }));
    fillTimes.push(now() - started);
    if (answer.value === undefined) { fillRefused = answer.kind; exceptions.add(answer.kind); break; }
    lastUnindexed = answer.value.unindexed;
    if (firstUnindexed === null) firstUnindexed = lastUnindexed;
  }
  const indexFailed = search.statusLine().includes('failed');
  rows.fill.push(`${number} ${ms(fillTimes[0]).padStart(13)} ${String(firstUnindexed).padStart(15)} ${String(fillTimes.length).padStart(5)} ${ms(sum(fillTimes)).padStart(8)} ${String(lastUnindexed).padStart(14)} ` +
    `${megabytes(directorySize(indexDirectory)).padStart(8)} ${String(indexFailed).padStart(12)}${fillRefused === null ? '' : `  refused: ${fillRefused}`}`);
  besides.push({ number, before: besideBefore, after: beside });
  partEnds('filling');

  // find, answers: the same question through the index and from the journal alone.
  const random = new Random(SEED + index);
  const drawn = (make) => { for (let attempt = 0; attempt < DRAW_ATTEMPTS; attempt++) { const value = make(); if (value !== null) return value; } return null; };
  const drawnWords = () => drawn(() => {
    const text = texts[random.below(texts.length)];
    const wanted = 1 + random.below(MAX_QUERY_WORDS);
    const found = runs(text.slice(random.below(text.length))).filter((word) => word.length >= WORD_UNITS_FROM && word.length <= WORD_UNITS_TO).slice(1, 1 + wanted);
    return found.length === wanted ? found.join(' ') : null;
  });
  const drawnLiteral = () => drawn(() => {
    const text = texts[random.below(texts.length)];
    const units = LITERAL_UNITS_FROM + random.below(LITERAL_UNITS_TO - LITERAL_UNITS_FROM + 1);
    if (text.length < units) return null;
    const literal = text.slice(random.below(text.length - units + 1)).slice(0, units);
    return literal.trim().length > 0 ? literal : null;
  });
  const ALPHABET = 'abcdefghijklmnopqrstuvwxyz';
  const absent = () => Array.from({ length: ABSENT_UNITS }, () => ALPHABET[random.below(ALPHABET.length)]).join('');
  const cases = texts.length === 0 ? [] : [
    ...Array.from({ length: WORD_QUERIES }, () => ({ mode: 'words', query: drawnWords() })),
    ...Array.from({ length: ABSENT_WORD_QUERIES }, () => ({ mode: 'words', query: absent() })),
    ...Array.from({ length: LITERALS }, () => ({ mode: 'literal', query: drawnLiteral() })),
    ...Array.from({ length: ABSENT_LITERALS }, () => ({ mode: 'literal', query: absent() })),
  ].filter(({ query }) => query !== null);
  const tallyOfMode = () => ({ cases: 0, equal: 0, hits: 0, empty: 0, indexed: [], scanned: [], whole: [], pages: 0, notAsked: 0, unsettled: 0 });
  const result = { words: tallyOfMode(), literal: tallyOfMode() };
  const kinds = new Tally();
  let repeated = 0, unindexedDuring = 0;
  const checks = { claims: 0, readBegins: 0, excerptHolds: 0, titles: 0 };
  for (const { mode, query } of cases) {
    await breath();
    // The whole answer, through the index and without it, over one reading of the journal; and the tool's pages, each
    // call of which reads the journal again. The pages are compared, with each other and with the whole answer, only
    // where the journal stayed as it was from before that reading to after the last page.
    let wholeIndexed, wholeScanned, indexed, scanned, settled, ofWhole;
    for (let attempt = 0; ; attempt++) {
      const before = state();
      const read = reader.latest();
      wholeIndexed = wholeFound(search, read, mode, query);
      wholeScanned = wholeFound(scanning, read, mode, query);
      indexed = await pagesAnswer(call, mode, query);
      scanned = await pagesAnswer(scan, mode, query);
      settled = state() === before;
      ofWhole = pagesOfWhole(indexed, wholeIndexed, reader.nativeEpisode);
      if (settled || attempt === MAX_REPEATS) break;
      repeated++;
    }
    const tally = result[mode];
    tally.cases++;
    const differing = wholeDifferences(wholeIndexed, wholeScanned).map((kind) => `whole answer: ${kind}`);
    if (settled) differing.push(...differences(indexed, scanned).map((kind) => `pages: ${kind}`), ...(ofWhole ? [] : ['pages: not those of the whole answer']));
    else tally.unsettled++;
    if (differing.length === 0) tally.equal++;
    for (const kind of differing) kinds.add(`${mode}, ${kind}`);
    for (const side of [indexed, scanned, wholeIndexed, wholeScanned]) if (side.refused !== null) exceptions.add(side.refused);
    tally.hits += wholeScanned.places.length;
    if (wholeScanned.total === 0) tally.empty++;
    tally.pages += indexed.times.length;
    tally.notAsked += indexed.notAsked === null ? 0 : indexed.notAsked;
    tally.indexed.push(indexed.times[0]);
    tally.scanned.push(scanned.times[0]);
    tally.whole.push(wholeIndexed.ms);
    if (indexed.unindexed !== null && indexed.unindexed > 0) unindexedDuring++;

    // Hits of the first page: read at the hit's offset begins with its claim, and the excerpt holds what was asked.
    const asked = new Set(runs(query).flatMap((run) => [...words(run), ...parts(run)]));
    for (const hit of indexed.firstPage === null ? [] : indexed.firstPage) {
      if (hit.matched === 'title') { checks.titles++; continue; }
      checks.claims++;
      const read = await outcome(() => call({ action: 'read', episodeId: hit.episodeId, revision: hit.revision, offset: hit.readOffset }));
      if (read.value === undefined) exceptions.add(read.kind);
      else {
        // The revision of the hit, which may be later than the one that the replay began with.
        const episode = reader.episodeRevision(reader.nativeEpisode(hit.episodeId), hit.revision);
        const revision = episode === null || episode.revision === null ? undefined : episode.revision;
        const claim = revision === undefined ? undefined : revision.claims[hit.claim - 1];
        const whole = claim === undefined ? null : `Claim ${hit.claim} of ${revision.claims.length}: ${claim.section} (${claim.basis})\n${claim.text}\n`;
        // A claim longer than a page of read is compared as far as the page goes.
        if (whole !== null && (read.value.text.startsWith(whole) || (read.value.nextOffset !== null && whole.startsWith(read.value.text)))) checks.readBegins++;
      }
      const holds = mode === 'literal' ? hit.excerpt.includes(query) : [...words(hit.excerpt), ...parts(hit.excerpt)].some((word) => asked.has(word));
      if (holds) checks.excerptHolds++;
    }
  }
  const part = (tally) => `${String(tally.cases).padStart(5)} ${String(tally.equal).padStart(5)} ${String(tally.empty).padStart(8)} ${String(tally.hits).padStart(6)} ${String(tally.pages).padStart(5)} ${String(tally.notAsked).padStart(9)} ${String(tally.unsettled).padStart(9)}`;
  rows.find.push(`${number} | ${part(result.words)} | ${part(result.literal)} | ${String(repeated).padStart(8)} ${String(unindexedDuring).padStart(15)}  ${kinds}`);
  const longest = (values) => values.length === 0 ? Number.NaN : Math.max(...values);
  rows.cost.push(`${number} ${ms(median(result.words.indexed)).padStart(11)} ${ms(longest(result.words.indexed)).padStart(9)} ${ms(median(result.words.scanned)).padStart(10)} ${ms(longest(result.words.scanned)).padStart(9)} ` +
    `${ms(median(result.literal.indexed)).padStart(13)} ${ms(longest(result.literal.indexed)).padStart(9)} ${ms(median(result.literal.scanned)).padStart(12)} ${ms(longest(result.literal.scanned)).padStart(9)} ${ms(longest([...result.words.whole, ...result.literal.whole])).padStart(13)}`);
  rows.hits.push(`${number} ${String(checks.claims).padStart(10)} ${String(checks.readBegins).padStart(21)} ${String(checks.excerptHolds).padStart(18)} ${String(checks.titles).padStart(10)}`);
  for (const [kind, count] of readKinds.counts) for (let n = 0; n < count; n++) exceptions.add(`read: ${kind}`);
  partEnds('answers');
  rows.parts.push(`${number} ${partSeconds.map((value) => value.padStart(8)).join(' ')}`);
  if (service !== null && serviceFailure === null) await hybridTrial(number, random, reader, search);
}

/** Whether a refusal says that the embedding service did not answer as it must. */
const ofTheService = (kind) => kind.includes("the service's manifest") || kind.includes('a request for texts failed') || kind.includes('the query was not embedded') || kind.includes('ended for the session');

/** The trial of the mode hybrid on one journal, through the tool: the embedding of its texts, and two sets of questions made of the journal itself. */
async function hybridTrial(number, random, reader, search) {
  const hybrid = new JournalHybrid(search, service, { service: async () => service, open: openSemanticSearch, epoch: () => Date.now() }, now);
  opened.push(() => hybrid.close());
  const ask = hybridToolOver(reader, search, hybrid);
  const refused = new Tally();
  /** One find: its answer or null, and its time. A refusal that is the service's stops the trial. */
  const asked = async (params) => {
    await breath();
    const started = now();
    const answer = await outcome(() => ask(params));
    if (answer.value === undefined) {
      refused.add(answer.kind);
      exceptions.add(answer.kind);
      if (ofTheService(answer.kind)) serviceFailure = answer.kind;
    }
    return { value: answer.value === undefined ? null : answer.value, ms: now() - started };
  };

  // Filling: finds of the mode with one fixed query until nothing is pending and nothing unindexed.
  const fill = { calls: 0, ms: 0, longest: 0, pending: null, unindexed: null };
  while (fill.calls < MAX_HYBRID_FILL_CALLS && serviceFailure === null) {
    const { value, ms: time } = await asked({ action: 'find', mode: 'hybrid', query: HYBRID_FILL_QUERY, limit: 1 });
    fill.calls++; fill.ms += time; fill.longest = Math.max(fill.longest, time);
    if (value === null) break;
    fill.pending = value.pending; fill.unindexed = value.unindexed;
    if (value.pending === 0 && value.unindexed === 0) break;
  }
  rows.embedded.push(`${number} ${String(fill.calls).padStart(5)} ${(fill.ms / 1000).toFixed(1).padStart(7)} ${(fill.longest / 1000).toFixed(1).padStart(14)} ${String(fill.pending).padStart(7)} ${String(fill.unindexed).padStart(9)}  ${refused}`);

  // What meaning adds, a proxy: the question is an episode's title, and its own claims are what should be found. The
  // level of chance is how often the page holds a claim of the next episode of the journal.
  const latest = reader.latest();
  const own = { asked: 0, hybrid: 0, words: 0, chanceAsked: 0, hybridNext: 0, wordsNext: 0, partial: 0 };
  const times = { hybrid: [], words: [] };
  const holdsClaimOf = (page, revision) => page.hits.some((hit) => hit.matched === 'claim' && reader.nativeEpisode(hit.episodeId) === revision.episodeId);
  for (const [at, revision] of latest.entries()) {
    if (serviceFailure !== null) break;
    if (revision.title.trim() === '' || revision.claims.length === 0) continue;
    const next = latest.length > 1 ? latest[(at + 1) % latest.length] : null;
    own.asked++;
    if (next !== null) own.chanceAsked++;
    for (const mode of ['hybrid', 'words']) {
      const { value, ms: time } = await asked({ action: 'find', mode, query: revision.title, limit: TRIAL_PAGE });
      times[mode].push(time);
      if (value === null) continue;
      if (mode === 'hybrid' && (value.pending > 0 || value.unindexed > 0)) own.partial++;
      if (holdsClaimOf(value, revision)) own[mode]++;
      if (next !== null && holdsClaimOf(value, next)) own[`${mode}Next`]++;
    }
  }
  rows.proxy.push(`${number} ${String(own.asked).padStart(8)} ${String(own.hybrid).padStart(10)} ${String(own.words).padStart(9)} | ${String(own.chanceAsked).padStart(8)} ${String(own.hybridNext).padStart(11)} ${String(own.wordsNext).padStart(10)} | ` +
    `${ms(median(times.hybrid)).padStart(9)} ${ms(Math.max(0, ...times.hybrid)).padStart(9)} ${ms(median(times.words)).padStart(9)} ${ms(Math.max(0, ...times.words)).padStart(9)} ${String(own.partial).padStart(8)}`);

  // Nothing lost for known words: the question is the first words of a claim, and that claim is what should be found.
  const claims = latest.flatMap((revision) => revision.claims.map((claim, position) => ({ revision, position, query: runs(claim.text).slice(0, KNOWN_WORDS).join(' ') }))).filter(({ query }) => query !== '');
  const drawn = [];
  for (let left = [...claims]; drawn.length < KNOWN_WORDS_CLAIMS && left.length > 0;) drawn.push(...left.splice(random.below(left.length), 1));
  const known = { asked: 0, words: 0, hybrid: 0 };
  for (const { revision, position, query } of drawn) {
    if (serviceFailure !== null) break;
    known.asked++;
    for (const mode of ['words', 'hybrid']) {
      const { value } = await asked({ action: 'find', mode, query, limit: TRIAL_PAGE });
      if (value !== null && value.hits.some((hit) => hit.matched === 'claim' && reader.nativeEpisode(hit.episodeId) === revision.episodeId && hit.claim === position + 1 && hit.revision === revision.revision)) known[mode]++;
    }
  }
  rows.known.push(`${number} ${String(known.asked).padStart(7)} ${String(known.words).padStart(6)} ${String(known.hybrid).padStart(7)}  ${refused}`);

  trial.episodes += own.asked; trial.hybridOwn += own.hybrid; trial.wordsOwn += own.words;
  trial.chanceAsked += own.chanceAsked; trial.hybridNext += own.hybridNext; trial.wordsNext += own.wordsNext;
  trial.claims += known.asked; trial.knownWords += known.words; trial.knownHybrid += known.hybrid;
  trial.hybridTimes.push(...times.hybrid); trial.wordsTimes.push(...times.words);
  hybrid.close();
}

const stopped = [];
const began = now();
for (const [index, journal] of journals.entries()) {
  // What a journal's replay throws may hold text of the journal: only its kind is kept.
  try { await replay(index, journal); }
  catch (error) { stopped.push(`journal ${index + 1}: ${kindOf(error)}`); }
}

console.log('\nsizes');
console.log('journal file MB schema episodes revisions  texts characters  longest over-a-chunk');
for (const row of rows.sizes) console.log(row);
console.log('\nread of every revision of every episode, page by page to the end; list in pages');
console.log('journal revisions answered threw  pages largest-chars most-pages       ms list-joins  threw by kind');
for (const row of rows.read) console.log(row);
console.log(`\nthe tool's own calls, on an index of their own: the first calls of a session on an empty index (list, read of the newest episode, a find by two words twice, a find by a literal); the calls until nothing is unindexed, these three among them; then with that index, the median of ${TIMED_REPEATS} calls`);
console.log('journal   list read-newest words-first words-second literal | fill-calls longest-call left-unindexed | two-words literal widest-first-page widest-middle-page widest-hits of-texts');
for (const row of rows.calls) console.log(row);
console.log('\nfind, filling an empty index: calls until unindexed is 0');
console.log('journal first-call-ms first-unindexed calls total-ms last-unindexed index-MB index-failed');
for (const row of rows.fill) console.log(row);
console.log(`\nfind, answers: the whole answer through the index against the whole answer from the journal alone, every hit by its place, through the search of the tool; through the tool the first ${MAX_PAGES_FOLLOWED} pages and the last`);
console.log('journal | words: cases equal no-match   hits pages not-asked unsettled | literal: cases equal no-match   hits pages not-asked unsettled | repeated cases-unindexed  differing by kind');
for (const row of rows.find) console.log(row);
console.log('not-asked: hits of the pages between, which the tool was not asked for; unsettled: cases whose pages were not compared, since the journal gained a revision each time they were asked for');
console.log('\nfind, cost: the first page of a case through the tool, median and longest; the longest call for a whole answer through the index');
console.log('journal words-index   longest words-scan   longest literal-index   longest literal-scan   longest whole-longest');
for (const row of rows.cost) console.log(row);
console.log('\nclaim hits of the first pages (through the index)');
console.log('journal claim-hits read-begins-with-claim excerpt-holds-asked title-hits');
for (const row of rows.hits) console.log(row);
if (service !== null) {
  console.log(`\nmode hybrid, filling: finds of the mode with one fixed query until pending and unindexed are 0, at most ${MAX_HYBRID_FILL_CALLS} calls`);
  console.log('journal calls seconds longest-call-s pending unindexed  refused by kind');
  for (const row of rows.embedded) console.log(row);
  console.log(`\nmode hybrid, a proxy for what meaning adds: the question is an episode's title; counted is a first page of ${TRIAL_PAGE} that holds a claim of that episode, and, as the level of chance, one that holds a claim of the next episode`);
  console.log('journal episodes hybrid-own words-own | of-these hybrid-next words-next | hybrid-ms   longest  words-ms   longest  partial');
  for (const row of rows.proxy) console.log(row);
  console.log(`\nknown words: the question is the first ${KNOWN_WORDS} words of a claim (up to ${KNOWN_WORDS_CLAIMS} claims a journal, drawn by the seed); counted is a first page of ${TRIAL_PAGE} that holds that claim`);
  console.log('journal  claims  words  hybrid  refused by kind (the whole trial of the journal)');
  for (const row of rows.known) console.log(row);
  console.log(`\nall journals: titles ${trial.episodes}: hybrid ${trial.hybridOwn}, words ${trial.wordsOwn}; next episode, of ${trial.chanceAsked}: hybrid ${trial.hybridNext}, words ${trial.wordsNext}; ` +
    `known words, of ${trial.claims}: words ${trial.knownWords}, hybrid ${trial.knownHybrid}; a title query, median and longest ms: hybrid ${ms(median(trial.hybridTimes))} and ${ms(Math.max(0, ...trial.hybridTimes))}, words ${ms(median(trial.wordsTimes))} and ${ms(Math.max(0, ...trial.wordsTimes))}`);
  console.log(`the embedding service: ${serviceFailure === null ? 'answered every request the trial needed' : `did not answer as it must, and the trial of the mode stopped (${serviceFailure})`}`);
}
console.log('\nthe parts of a replay, seconds');
console.log('journal    sizes     read     list own-calls filling  answers');
for (const row of rows.parts) console.log(row);
/**
 * The names that a running session makes and removes beside a journal: SQLite's own files of a write, the lock of a
 * session, the journal's Markdown projection and its temporary file, the directory of the search index. The replay
 * opens a journal read-only and keeps its index elsewhere, so it makes none of them.
 */
const OF_A_RUNNING_SESSION = [/^journal\.sqlite-(journal|wal|shm)$/, /^session-[0-9a-f]+\.lock\.sqlite(-journal|-wal|-shm)?$/, /^journal\.md(\.[0-9a-f-]+\.tmp)?$/, /^search$/];
const besideSame = (before, after) => {
  if (same(before, after)) return 'true';
  const changed = [...before.filter((name) => !after.includes(name)), ...after.filter((name) => !before.includes(name))];
  const others = changed.filter((name) => !OF_A_RUNNING_SESSION.some((kind) => kind.test(name))).length;
  return `false (${changed.length} names came or went, ${others === 0 ? 'each of a kind that a running session makes' : `${others} of them of no kind that a session makes`})`;
};
console.log(`\nnames in a journal's directory the same after the replay as before it: ${besides.map(({ number, before, after }) => `${number.trim()}: ${besideSame(before, after())}`).join('; ')}`);
console.log(`calls that threw, by kind, all journals: ${exceptions}`);
console.log(`replays that stopped before their end: ${stopped.length === 0 ? 'none' : stopped.join('; ')}`);
console.log(`host: the replays took ${seconds(now() - began)} s; load average ${load()} at the end; resident memory ${megabytes(process.memoryUsage().rss)} MB`);
if (serviceFailure !== null) process.exitCode = 1;
