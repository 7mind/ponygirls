// A step of the background moves on whatever its budget: one whose time is spent inside its one reading of a page
// of chunks without a vector still deals with a chunk of that page, and its graph still has a turn, so the steps
// come to an end at any size of the store. The time passes on a clock that the tests move inside the reading.
import assert from 'node:assert/strict';
import { mkdtempSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import {
  CHUNKS_PER_REQUEST, nodeGraphFiles, openSearchIndex, openSemanticSearch, openSemanticWriter,
  type GraphClock, type GraphSavePolicy, type SearchIndex, type SemanticSearch, type StepReport, type WorkBudget,
} from '../src/index.ts';
import { chunksOf } from '../src/chunks.ts';
import { textOfChunks } from './vector-support.ts';
import {
  FIRST_MANIFEST, MISSING_CHUNKS_STATEMENT, NEVER_ABORTED, START_TIME, ManualClock, ScriptedService, Texts, numberedText, putNumbered, watchingReads,
} from './semantic-support.ts';

/** The time is that of a step in the trial that found the defect; the vectors are more than any test stores. */
const BUDGET: WorkBudget = { vectors: 1_000_000, milliseconds: 250 };
/** A policy under which no step saves. */
const NEVER_DUE: GraphSavePolicy = { afterVectors: Number.MAX_SAFE_INTEGER, intervalMilliseconds: 0 };

type Opening = (index: SearchIndex, service: ScriptedService, texts: Texts, graphClock: GraphClock) => SemanticSearch;

const searching: Opening = (index, service, texts, graphClock) =>
  openSemanticSearch({ index, service, texts, dependencies: { clock: new ManualClock(START_TIME), graph: { clock: graphClock } } });

async function withMemoryIndex(body: (index: SearchIndex) => Promise<void>): Promise<void> {
  const index = openSearchIndex({ directory: null });
  try { await body(index); } finally { index.close(); }
}

/** A clock on which a millisecond passes at every reading, and as much more as a test says. */
class TickingClock extends ManualClock {
  override now(): number {
    this.advance(1);
    return super.now();
  }
}

/** From now on every reading of a page of chunks without a vector takes `milliseconds` on `clock`. The pages read
 *  are given back, each named by the key of its first chunk; null is an empty page. */
function slowPages(index: SearchIndex, clock: ManualClock, milliseconds: number): (string | null)[] {
  const pages: (string | null)[] = [];
  watchingReads(index, MISSING_CHUNKS_STATEMENT, (rows) => {
    clock.advance(milliseconds);
    const first = rows[0];
    pages.push(first === undefined ? null : String(first['key']));
  });
  return pages;
}

/** Runs steps of `BUDGET` until one says that nothing is left, at most `most` of them, and gives the reports. */
async function stepsWithin(search: SemanticSearch, most: number): Promise<StepReport[]> {
  const reports: StepReport[] = [];
  while (reports.length < most) {
    const report = await search.step(BUDGET, NEVER_ABORTED);
    reports.push(report);
    if (!report.more) break;
  }
  return reports;
}

/** Documents of one chunk and one of several chunks, which one request holds. Every reading of a page spends the
 *  budget of its step. */
async function everyChunkIsEmbedded(index: SearchIndex, opening: Opening): Promise<void> {
  const service = new ScriptedService(FIRST_MANIFEST);
  const texts = new Texts();
  const clock = new ManualClock(0);
  const pages = slowPages(index, clock, BUDGET.milliseconds);
  const single = putNumbered(index, texts, 'a', 4);
  const several = 3;
  const long = textOfChunks(several, 'word');
  texts.put(index, 'b-several', long);
  const documents = single.length + 1;
  const chunks = single.length + several;
  assert.ok(chunksOf(long).length === several && several <= CHUNKS_PER_REQUEST);
  const search = opening(index, service, texts, clock);
  // The first step learns the manifest and reads no page.
  const learning = await search.step(BUDGET, NEVER_ABORTED);
  assert.deepEqual([learning.more, pages], [true, []]);
  // Each of the next two steps reads one page, which takes all its time, and embeds the first chunk of the page.
  const first = await search.step(BUDGET, NEVER_ABORTED);
  const second = await search.step(BUDGET, NEVER_ABORTED);
  assert.deepEqual(
    [[first.embedded, first.more], [second.embedded, second.more], pages, texts.asked],
    [[1, true], [1, true], [single[0], single[1]], [single[0], single[1]]],
  );
  // The graph has taken in what the steps stored: no time passes on this clock while it works.
  const early = search.status();
  assert.deepEqual([early.withVector, early.inGraph], [2, 2]);
  // A step for the manifest, one for each document, and one that finds no chunk without a vector.
  const rest = await stepsWithin(search, documents + 2 - [learning, first, second].length);
  assert.deepEqual(rest.map((report) => [report.embedded, report.more]), [[1, true], [1, true], [several, true], [0, false]]);
  const status = search.status();
  assert.deepEqual([status.chunks, status.withVector, status.inGraph, status.unavailable], [chunks, chunks, chunks, 0]);
  assert.deepEqual(service.documentRequests, [...single.map((key) => [numberedText('a', key)]), chunksOf(long).map((chunk) => long.slice(chunk.start, chunk.start + chunk.length))]);
  search.close();
}

test('a step whose budget is spent inside its reading of a page embeds a chunk of the page and lets the graph take in: every chunk is embedded and in the graph after a step for each document and two more', async () => withMemoryIndex((index) => everyChunkIsEmbedded(index, searching)));

test('the same through the object of the process that writes the graph', async () => {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-semantic-progress-')));
  const index = openSearchIndex({ directory: join(base, 'index') });
  try {
    await everyChunkIsEmbedded(index, (opened, service, texts, graphClock) => openSemanticWriter({
      index: opened, service, texts, graphDirectory: join(base, 'graph'), save: NEVER_DUE,
      dependencies: { clock: new ManualClock(START_TIME), graph: { clock: graphClock }, files: nodeGraphFiles() },
    }));
  } finally {
    index.close();
    rmSync(base, { recursive: true, force: true });
  }
});

test('documents whose text cannot be read back are passed over a step each, asked for once, and the pass ends', async () => withMemoryIndex(async (index) => {
  const service = new ScriptedService(FIRST_MANIFEST);
  const texts = new Texts();
  const clock = new ManualClock(0);
  const pages = slowPages(index, clock, BUDGET.milliseconds);
  const chunksOfEach = 2;
  const keys = ['a-without-text', 'b-without-text', 'c-without-text'];
  for (const key of keys) {
    texts.put(index, key, textOfChunks(chunksOfEach, key));
    texts.answerWith(key, null);
  }
  const search = searching(index, service, texts, clock);
  await search.step(BUDGET, NEVER_ABORTED);
  const reports: StepReport[] = [];
  const askedInSteps: string[][] = [];
  while (reports.length < keys.length + 1) {
    const asked = texts.asked.length;
    const report = await search.step(BUDGET, NEVER_ABORTED);
    reports.push(report);
    askedInSteps.push(texts.asked.slice(asked));
    if (!report.more) break;
  }
  assert.deepEqual(askedInSteps, keys.map((key) => [key]));
  assert.deepEqual(reports.map((report) => [report.embedded, report.more]), [[0, true], [0, true], [0, false]]);
  assert.deepEqual(pages, keys);
  const status = search.status();
  assert.deepEqual([status.chunks, status.withVector, status.unavailable, service.documentRequests.length], [keys.length * chunksOfEach, 0, keys.length * chunksOfEach, 0]);
  search.close();
}));

test('the turn of the graph in a step whose budget was spent before it is bounded by the time of the budget: every such step takes in a vector, and fewer than the budget has milliseconds', async () => withMemoryIndex(async (index) => {
  const service = new ScriptedService(FIRST_MANIFEST);
  const texts = new Texts();
  const short: WorkBudget = { vectors: BUDGET.vectors, milliseconds: 4 };
  const clock = new TickingClock(0);
  slowPages(index, clock, short.milliseconds);
  // One document, whose chunks one request holds: the step after the manifest's stores a vector for each.
  texts.put(index, 'document', textOfChunks(CHUNKS_PER_REQUEST, 'word'));
  const search = searching(index, service, texts, clock);
  await search.step(short, NEVER_ABORTED);
  const taken: number[] = [];
  // A step that takes in one vector at least needs no more steps than there are vectors.
  while (taken.length < CHUNKS_PER_REQUEST) {
    const before = search.status().inGraph;
    const report = await search.step(short, NEVER_ABORTED);
    taken.push(search.status().inGraph - before);
    if (!report.more) break;
  }
  const status = search.status();
  assert.deepEqual([status.withVector, status.inGraph], [CHUNKS_PER_REQUEST, CHUNKS_PER_REQUEST]);
  assert.ok(taken.length > 1 && taken.every((vectors) => vectors >= 1 && vectors < short.milliseconds), `the steps took in ${taken.join(' ')} vectors`);
  search.close();
}));

test('a slow step, then a fast one whose request holds only a part of its chunks: every chunk is embedded, and no document is asked for more than twice', async () => withMemoryIndex(async (index) => {
  const service = new ScriptedService(FIRST_MANIFEST);
  service.perRequest = CHUNKS_PER_REQUEST - 2;
  const texts = new Texts();
  const clock = new ManualClock(0);
  // The first reading of a page takes the whole time of its step; no later one takes any.
  let slow = true;
  watchingReads(index, MISSING_CHUNKS_STATEMENT, () => {
    if (slow) clock.advance(BUDGET.milliseconds);
    slow = false;
  });
  // As many documents of one chunk as a request holds, one of two chunks, and one more of one chunk.
  const single = putNumbered(index, texts, 'a', service.perRequest);
  const several = 2;
  texts.put(index, 'b-several', textOfChunks(several, 'word'));
  const last = putNumbered(index, texts, 'c', 1);
  const chunks = single.length + several + last.length;
  const search = searching(index, service, texts, clock);
  // The manifest; the first chunk alone; a request of a part; the rest; and a step that finds none left.
  const expected = [[0, true], [1, true], [service.perRequest, true], [several, true], [0, false]];
  const reports = await stepsWithin(search, expected.length);
  assert.deepEqual(reports.map((report) => [report.embedded, report.more]), expected);
  const status = search.status();
  assert.deepEqual([status.chunks, status.withVector, status.inGraph, status.unavailable], [chunks, chunks, chunks, 0]);
  // The part that was sent ended inside the document of two chunks, and the text at hand was the last one's:
  // both are asked for again by the step after it.
  const asked = new Map<string, number>();
  for (const key of texts.asked) asked.set(key, (asked.get(key) ?? 0) + 1);
  assert.deepEqual([...asked].filter(([_key, times]) => times !== 1), [['b-several', 2], [last[0], 2]]);
  search.close();
}));
