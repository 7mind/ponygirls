#!/usr/bin/env node
/**
 * What a `find` of the Historian's tool historian_recall costs as a journal grows, on synthetic episodes of the shape
 * of the large real journals of 6 December 2026: four texts an episode, 35 words and 210 characters a text, the
 * widest word in 73% of the texts (the real ones: 3.9 texts an episode, 35 words and 217 characters a text, the most
 * frequent word in 72 to 73% of the texts). It runs the extension's own search (`JournalSearch.find`, which the tool's
 * `find` calls) with the real engine over an index in a private directory, and no journal file: the cost of reading
 * the journal (`JournalStore.latest`, 23 ms at 1,700 episodes) and of the evidence lines of a hit are not in its times.
 *
 *   search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
 *   node journal-find-scaling.mjs --search "$search" [--extension HISTORIAN_DIRECTORY] [EPISODES ...]
 *
 * The sizes default to 1700 3400 17000. `--extension` names the directory of the Historian extension whose search is
 * measured (default: this repository's), so that the sources of another commit can be measured with their engine.
 *
 * For each size: the first find on an empty index, for the widest word; then finds for a word that no text holds
 * until every episode is held or five in a row put none (the filling has stopped), as a session fills an index (at
 * most 64 episodes and 100 ms of putting a call), with the median and the longest of these calls; then, as the
 * median of five calls: a find for two rare words, for the widest
 * word (its first page, and a page from the middle of its hits), and for a literal. The index lives in a directory
 * made under $XDG_RUNTIME_DIR and removed at the end, on a failure and on a signal too. Synthetic text only; no
 * model, no network.
 */
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node journal-find-scaling.mjs --search PI_SEARCH_PACKAGE [--extension HISTORIAN_DIRECTORY] [EPISODES ...]';
const OWN_EXTENSION = new URL('../../../nix/pkg/pi-extensions/ponygirls-historian/', import.meta.url);
const SEED = 20261206;
const CLAIMS_AN_EPISODE = 3;
const WORDS_A_TEXT = 35;
const VOCABULARY = 9000;
/** The share of the texts that hold the widest word: that of the most frequent word of the real journals. */
const WIDEST_SHARE = 0.73;
const WIDEST_WORD = 'widest';
const REPEATS = 5;
/** After so many finds in a row that put no episode into the index, the filling is said to have stopped. */
const STALLED_CALLS = 5;
const PAGE = 10;

const named = {};
const positional = [];
for (let at = 0, argv = process.argv.slice(2); at < argv.length; at++) {
  if (argv[at] === '--search' || argv[at] === '--extension') named[argv[at].slice(2)] = argv[++at];
  else positional.push(argv[at]);
}
if (named.search === undefined) throw new Error(USAGE);
const sizes = positional.length === 0 ? [1700, 3400, 17000] : positional.map(Number);
if (sizes.some((size) => !Number.isSafeInteger(size) || size < 1)) throw new Error(USAGE);
const EXTENSION = named.extension === undefined ? OWN_EXTENSION : pathToFileURL(named.extension.endsWith('/') ? named.extension : `${named.extension}/`);

const manifest = JSON.parse(readFileSync(join(named.search, 'package.json'), 'utf8')).exports['.'];
const ENGINE = pathToFileURL(join(named.search, manifest.import === undefined ? manifest.default : manifest.import)).href;
registerHooks({ resolve: (specifier, context, nextResolve) => nextResolve(specifier === '@ponygirls/pi-search' ? ENGINE : specifier, context) });
const { JournalSearch, SYSTEM_SEARCH_PORTS } = await import(new URL('src/journal-search.ts', EXTENSION).href);

const now = () => performance.now();
const median = (values) => [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];
const breath = () => new Promise((resolve) => { setImmediate(resolve); });

let state = SEED >>> 0;
/** A deterministic number below `bound` (mulberry32). The stream begins anew for each size, so a size's journal is the same whatever sizes are run with it. */
function below(bound) {
  state = (state + 0x6d2b79f5) >>> 0;
  let mixed = state;
  mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
  mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
  return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
}
/** A text of words of five letters; the widest word stands in a fixed share of the texts. */
function syntheticText() {
  const drawn = Array.from({ length: WORDS_A_TEXT }, () => `w${String(below(VOCABULARY)).padStart(4, '0')}`);
  if (below(100) < WIDEST_SHARE * 100) drawn[below(drawn.length)] = WIDEST_WORD;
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

console.log(`synthetic journals: ${1 + CLAIMS_AN_EPISODE} texts an episode, ${WORDS_A_TEXT} words a text, the widest word in ${WIDEST_SHARE * 100}% of the texts; times in ms, after the filling the median of ${REPEATS} calls`);
console.log('episodes  texts first-call fill-calls  fill-s fill-call-median fill-call-longest left-unindexed rare-words widest-first-page widest-middle-page (hits) literal');
for (const episodes of sizes) {
  state = SEED >>> 0;
  const latest = syntheticJournal(episodes);
  const search = new JournalSearch(SYSTEM_SEARCH_PORTS, join(scratch, String(episodes)));
  opened.push(() => search.close());

  const firstStarted = now();
  let unindexed = search.find(latest, 'words', WIDEST_WORD, 0, PAGE).unindexed;
  const firstCall = now() - firstStarted;
  // Filling, by finds for a word that no text holds; the first find is counted with them.
  const fillStarted = now();
  let fillCalls = 1, stalled = 0;
  const fillTimes = [];
  while (unindexed !== 0 && stalled < STALLED_CALLS) {
    await breath();
    const callStarted = now();
    const left = search.find(latest, 'words', 'absentword', 0, 1).unindexed;
    fillTimes.push(now() - callStarted);
    fillCalls++;
    stalled = left < unindexed ? 0 : stalled + 1;
    unindexed = left;
  }
  const fillSeconds = (now() - fillStarted) / 1000;

  const rare = latest[Math.floor(episodes / 2)].claims[0].text.split(' ').filter((word) => word !== WIDEST_WORD).slice(0, 2).join(' ');
  const literal = latest[Math.floor(episodes / 3)].claims[1].text.slice(7, 23);
  const timed = async (mode, query, offsetOf) => {
    const times = [];
    let total = search.find(latest, mode, query, 0, PAGE).total;
    for (let repeat = 0; repeat < REPEATS; repeat++) {
      await breath();
      const started = now();
      total = search.find(latest, mode, query, offsetOf(total), PAGE).total;
      times.push(now() - started);
    }
    return { ms: median(times), total };
  };
  const first = () => 0, middle = (total) => Math.floor(total / 2);
  const rareTime = await timed('words', rare, first), widestFirst = await timed('words', WIDEST_WORD, first), widestMiddle = await timed('words', WIDEST_WORD, middle), literalTime = await timed('literal', literal, first);
  search.close();

  console.log(`${String(episodes).padStart(8)} ${String(latest.length * (1 + CLAIMS_AN_EPISODE)).padStart(6)} ${firstCall.toFixed(0).padStart(10)} ${String(fillCalls).padStart(10)} ${fillSeconds.toFixed(1).padStart(7)} ${(fillTimes.length === 0 ? 0 : median(fillTimes)).toFixed(0).padStart(16)} ${Math.max(0, ...fillTimes).toFixed(0).padStart(17)} ${String(unindexed).padStart(14)} ` +
    `${rareTime.ms.toFixed(0).padStart(10)} ${widestFirst.ms.toFixed(0).padStart(17)} ${widestMiddle.ms.toFixed(0).padStart(18)} (${widestFirst.total}) ${literalTime.ms.toFixed(0).padStart(7)}`);
}
