#!/usr/bin/env node
/**
 * What a `find` of the Historian's tool historian_recall costs as a journal grows, on synthetic episodes of the shape
 * of a large real journal of 6 December 2026 (1,700 episodes, 3.9 texts an episode, 220 characters a text, a common
 * word in two texts of five). It runs the extension's own search (`JournalSearch.find`, which the tool's `find`
 * calls) with the real engine over an index in a private directory, and no journal file: the cost of reading the
 * journal (`JournalStore.latest`, 23 ms at 1,700 episodes) and of the evidence lines of a hit are not in its times.
 *
 *   search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
 *   node journal-find-scaling.mjs --search "$search" [EPISODES ...]        (default: 1700 3400 6800)
 *
 * For each size it fills the index by finds, as a session does (at most 64 episodes and 100 ms a call), until every
 * episode is held or five finds in a row put none (the filling has stopped: `bringUpToDate` of `journal-search.ts`
 * spends its 100 ms on asking the index for the episodes it holds, the newest first, and returns before it reaches
 * one that it does not hold). Then it times, as the median of three calls: a find for two rare words, a find for the common word, a find for a literal; for the common word also
 * the part of the call that is spent in `SearchIndex.words` (the pages of 100 that `namedByWords` of
 * `journal-search.ts` reads to the end), and the time of one statement that names the same documents without a
 * ranking, which is what a change of the engine could give instead. The index lives in a directory made under
 * $XDG_RUNTIME_DIR and removed at the end, on a failure and on a signal too. Synthetic text only; no model, no network.
 */
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { DatabaseSync } from 'node:sqlite';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node journal-find-scaling.mjs --search PI_SEARCH_PACKAGE [EPISODES ...]';
const EXTENSION = new URL('../../../nix/pkg/pi-extensions/ponygirls-historian/', import.meta.url);
const SEED = 20261206;
const CLAIMS_AN_EPISODE = 3;
const WORDS_A_TEXT = 30;
const VOCABULARY = 5000;
/** The share of the texts that hold the common word: that of the most common word of the real journal. */
const COMMON_SHARE = 0.42;
const COMMON_WORD = 'common';
const REPEATS = 3;
/** After so many finds in a row that put no episode into the index, the filling is said to have stopped. */
const STALLED_CALLS = 5;
const PAGE = 10;

const argv = process.argv.slice(2);
if (argv[0] !== '--search' || argv[1] === undefined) throw new Error(USAGE);
const sizes = argv.slice(2).length === 0 ? [1700, 3400, 6800] : argv.slice(2).map(Number);
if (sizes.some((size) => !Number.isSafeInteger(size) || size < 1)) throw new Error(USAGE);

const manifest = JSON.parse(readFileSync(join(argv[1], 'package.json'), 'utf8')).exports['.'];
const ENGINE = pathToFileURL(join(argv[1], manifest.import === undefined ? manifest.default : manifest.import)).href;
registerHooks({ resolve: (specifier, context, nextResolve) => nextResolve(specifier === '@ponygirls/pi-search' ? ENGINE : specifier, context) });
const { JournalSearch, SYSTEM_SEARCH_PORTS } = await import(new URL('src/journal-search.ts', EXTENSION).href);

const now = () => performance.now();
const median = (values) => [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];
const breath = () => new Promise((resolve) => { setImmediate(resolve); });

let state = SEED >>> 0;
/** A deterministic number below `bound` (mulberry32). */
function below(bound) {
  state = (state + 0x6d2b79f5) >>> 0;
  let mixed = state;
  mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
  mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
  return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
}
/** A text of words of six letters; the common word stands in a fixed share of the texts. */
function syntheticText() {
  const drawn = Array.from({ length: WORDS_A_TEXT }, () => `w${String(below(VOCABULARY)).padStart(5, '0')}`);
  if (below(100) < COMMON_SHARE * 100) drawn[below(drawn.length)] = COMMON_WORD;
  return drawn.join(' ');
}
function syntheticJournal(episodes) {
  return Array.from({ length: episodes }, (_, at) => ({ episodeId: `episode-${at}`, revision: 1, owner: 'synthetic', recordedAt: '2026-12-06T00:00:00.000Z', title: syntheticText(),
    kind: 'discovery', status: 'active', claims: Array.from({ length: CLAIMS_AN_EPISODE }, () => ({ section: 'findings', basis: 'observed', text: syntheticText(), evidence: [] })) }));
}

const base = process.env.XDG_RUNTIME_DIR !== undefined && process.env.XDG_RUNTIME_DIR !== '' ? process.env.XDG_RUNTIME_DIR : join(homedir(), '.cache');
// mkdtemp creates the directory with mode 0700 whatever the umask.
const scratch = mkdtempSync(join(base, 'journal-find-scaling-'));
const opened = [];
process.on('exit', () => {
  for (const close of opened) { try { close(); } catch { /* The directory is removed either way. */ } }
  rmSync(scratch, { recursive: true, force: true });
});
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));

console.log(`synthetic journals: ${1 + CLAIMS_AN_EPISODE} texts an episode, ${WORDS_A_TEXT} words a text, the common word in ${COMMON_SHARE * 100}% of the texts; times in ms, the median of ${REPEATS} calls after the filling`);
console.log('episodes  texts fill-calls  fill-s left-unindexed rare-words common-word (hits; in SearchIndex.words; its calls) literal one-statement-for-the-common-word');
for (const episodes of sizes) {
  const latest = syntheticJournal(episodes);
  const directory = join(scratch, String(episodes));
  /** The time and the calls of `SearchIndex.words` since it was last reset. */
  const wordPages = { ms: 0, calls: 0 };
  const ports = { now: SYSTEM_SEARCH_PORTS.now, open: (where) => {
    const index = SYSTEM_SEARCH_PORTS.open(where);
    const words = index.words.bind(index);
    index.words = (...given) => { const started = now(); try { return words(...given); } finally { wordPages.ms += now() - started; wordPages.calls++; } };
    return index;
  } };
  const search = new JournalSearch(ports, directory);
  opened.push(() => search.close());

  // Filling, by finds for a word that no text holds.
  const fillStarted = now();
  let fillCalls = 0, unindexed = episodes, stalled = 0;
  while (unindexed !== 0 && stalled < STALLED_CALLS) {
    await breath();
    const left = search.find(latest, 'words', 'absentword', 0, 1).unindexed;
    fillCalls++;
    stalled = left < unindexed ? 0 : stalled + 1;
    unindexed = left;
  }
  const fillSeconds = (now() - fillStarted) / 1000;

  const rare = latest[Math.floor(episodes / 2)].claims[0].text.split(' ').filter((word) => word !== COMMON_WORD).slice(0, 2).join(' ');
  const literal = latest[Math.floor(episodes / 3)].claims[1].text.slice(7, 23);
  const timed = async (mode, query) => {
    const times = [], inWords = [];
    let total = 0, calls = 0;
    for (let repeat = 0; repeat < REPEATS; repeat++) {
      await breath();
      wordPages.ms = 0; wordPages.calls = 0;
      const started = now();
      total = search.find(latest, mode, query, 0, PAGE).total;
      times.push(now() - started); inWords.push(wordPages.ms); calls = wordPages.calls;
    }
    return { ms: median(times), inWords: median(inWords), calls, total };
  };
  const rareTime = await timed('words', rare), commonTime = await timed('words', COMMON_WORD), literalTime = await timed('literal', literal);

  // One statement that names every document that holds the common word, without a ranking and without pages: the
  // engine's own tables, read through a connection of this script that can write nothing.
  const database = new DatabaseSync(join(directory, 'index.sqlite'), { readOnly: true });
  opened.push(() => database.close());
  const term = `"${Buffer.from(COMMON_WORD, 'utf8').toString('hex')}"`;
  const statement = database.prepare('SELECT DISTINCT d.key AS key FROM words CROSS JOIN chunk c ON c.id = words.rowid JOIN document d ON d.id = c.document WHERE words MATCH ?');
  const oneTimes = [];
  let named = 0;
  for (let repeat = 0; repeat < REPEATS; repeat++) { const started = now(); named = statement.all(term).length; oneTimes.push(now() - started); }
  database.close();
  search.close();

  console.log(`${String(episodes).padStart(8)} ${String(latest.length * (1 + CLAIMS_AN_EPISODE)).padStart(6)} ${String(fillCalls).padStart(10)} ${fillSeconds.toFixed(1).padStart(7)} ${String(unindexed).padStart(14)} ${rareTime.ms.toFixed(0).padStart(10)} ` +
    `${commonTime.ms.toFixed(0).padStart(11)} (${commonTime.total}; ${commonTime.inWords.toFixed(0)}; ${commonTime.calls}) ${literalTime.ms.toFixed(0).padStart(7)} ${median(oneTimes).toFixed(0).padStart(6)} (${named} documents)`);
}
