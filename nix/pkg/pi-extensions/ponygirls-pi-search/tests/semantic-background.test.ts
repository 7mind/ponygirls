// The background of the semantic search: what a step sends and stores, what it does when the service fails, and
// where the texts of the chunks come from.
import assert from 'node:assert/strict';
import test from 'node:test';
import {
  BACKOFF_FIRST_MILLISECONDS, BACKOFF_MAX_MILLISECONDS, CHUNKS_PER_REQUEST, manifestId, openSearchIndex, openSemanticSearch, openVectors,
  type EmbeddingFailure, type Page, type SearchIndex, type StepReport,
} from '../src/index.ts';
import { chunksOf } from '../src/chunks.ts';
import { EVERYWHERE } from './support.ts';
import { SteppingClock, vectorsOnly } from './graph-support.ts';
import { textOfChunks } from './vector-support.ts';
import {
  FIRST_MANIFEST, NEVER_ABORTED, SENTENCES, START_TIME, STOPPED, WHOLE, ManualClock, ScriptedService, Texts,
  digestOf, putNumbered, putSentences, refusalOf, setting, stepsToTheEnd, wordsVector,
} from './semantic-support.ts';

const TEN: Page = { limit: 10, offset: 0 };
const FIRST_SPACE = { id: manifestId(FIRST_MANIFEST), dimensions: FIRST_MANIFEST.space.dimensions };
const TRANSPORT: EmbeddingFailure = { kind: 'transport' };
const CANCELLED: StepReport = { embedded: 0, superseded: 0, cancelled: true, more: true, nextAttemptAt: null };

async function withMemoryIndex(body: (index: SearchIndex) => Promise<void>): Promise<void> {
  const index = openSearchIndex({ directory: null });
  try { await body(index); } finally { index.close(); }
}

test('a failed request is followed by a wait that grows with each failure in a row, up to its bound, and that a success ends', async () => withMemoryIndex(async (index) => {
  const { search, service, texts, clock } = setting(index);
  putSentences(index, texts);

  // The manifest cannot be learnt: the status carries the failure, the searches are refused with it, and the
  // text half answers as ever.
  service.fail('current', { kind: 'status', status: 502 }, 2);
  let report = await search.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual(report, { embedded: 0, superseded: 0, cancelled: false, more: true, nextAttemptAt: START_TIME + BACKOFF_FIRST_MILLISECONDS });
  assert.deepEqual(search.status(), {
    service: true, adopted: null, chunks: SENTENCES.size, withVector: 0, inGraph: 0, unavailable: 0,
    lastFailure: { kind: 'status', status: 502 }, nextAttemptAt: START_TIME + BACKOFF_FIRST_MILLISECONDS, hold: null,
  });
  assert.deepEqual(await refusalOf(search.semantic('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'not-adopted', failure: { kind: 'status', status: 502 } });
  assert.deepEqual(await refusalOf(search.hybrid('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'not-adopted', failure: { kind: 'status', status: 502 } });
  assert.equal(index.words('moons', EVERYWHERE, TEN).total, 2);
  assert.equal(index.literalCandidates('Phobos', EVERYWHERE).kind, 'narrowed');
  // No request before the time.
  clock.advance(BACKOFF_FIRST_MILLISECONDS - 1);
  for (let steps = 0; steps < 3; steps++) assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), report);
  assert.equal(service.asked, 1);
  clock.advance(1);
  report = await search.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual([service.asked, report.nextAttemptAt], [2, clock.now() + 2 * BACKOFF_FIRST_MILLISECONDS]);
  clock.advance(2 * BACKOFF_FIRST_MILLISECONDS);
  report = await search.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual([service.asked, report.nextAttemptAt, report.more, search.status().adopted?.space], [3, null, true, FIRST_SPACE]);
  assert.deepEqual([search.status().lastFailure, search.status().nextAttemptAt], [null, null]);

  // Requests for documents fail in a row: the wait doubles up to its bound.
  const failures = 12;
  service.fail('documents', TRANSPORT, failures);
  const waits: number[] = [];
  for (let failed = 0; failed < failures; failed++) {
    const requests = service.documentRequests.length;
    report = await search.step(WHOLE, NEVER_ABORTED);
    assert.equal(service.documentRequests.length, requests + 1);
    const { nextAttemptAt } = report;
    assert.ok(nextAttemptAt !== null && report.more);
    waits.push(nextAttemptAt - clock.now());
    assert.deepEqual([search.status().lastFailure, search.status().nextAttemptAt], [TRANSPORT, nextAttemptAt]);
    // One millisecond before the time no request is made, and the step says the time again.
    clock.advance(nextAttemptAt - clock.now() - 1);
    assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), { embedded: 0, superseded: 0, cancelled: false, more: true, nextAttemptAt });
    assert.equal(service.documentRequests.length, requests + 1);
    clock.advance(1);
  }
  assert.deepEqual(waits, [2_000, 4_000, 8_000, 16_000, 32_000, 64_000, 128_000, 256_000, 300_000, 300_000, 300_000, 300_000]);
  assert.deepEqual([waits[0], waits.at(-1)], [BACKOFF_FIRST_MILLISECONDS, BACKOFF_MAX_MILLISECONDS]);
  assert.equal(search.status().withVector, 0);

  // A search makes its own request while the background waits, and its outcome leaves the wait as it is.
  service.fail('documents', TRANSPORT, 1);
  await search.step(WHOLE, NEVER_ABORTED);
  const waiting = search.status();
  assert.equal(waiting.nextAttemptAt, clock.now() + BACKOFF_MAX_MILLISECONDS);
  const page = await search.semantic('moons', EVERYWHERE, TEN, NEVER_ABORTED);
  assert.deepEqual([service.queries, page.hits.length, page.pending], [['moons'], 0, SENTENCES.size]);
  service.fail('query', { kind: 'deadline', deadlineMs: 100 }, 1);
  assert.deepEqual(await refusalOf(search.semantic('moons', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'embedding-failed', failure: { kind: 'deadline', deadlineMs: 100 } });
  assert.deepEqual(search.status(), waiting);

  // A success ends the wait: the failure after it waits the first time again.
  clock.advance(BACKOFF_MAX_MILLISECONDS);
  report = await search.step(vectorsOnly(1), NEVER_ABORTED);
  assert.deepEqual([report.embedded, report.nextAttemptAt, search.status().lastFailure], [SENTENCES.size, null, null]);
  putNumbered(index, texts, 'later', 3);
  service.fail('documents', { kind: 'not-json' }, 1);
  report = await search.step(WHOLE, NEVER_ABORTED);
  assert.equal(report.nextAttemptAt, clock.now() + BACKOFF_FIRST_MILLISECONDS);
  // The graph is built while the background waits for the service.
  assert.deepEqual([search.status().withVector, search.status().inGraph], [SENTENCES.size, SENTENCES.size]);
  search.close();
}));

test('every failure of the service is recorded and waited for, and none is thrown by a step; what is no failure of the service is thrown', async () => withMemoryIndex(async (index) => {
  const { search, service, texts, clock } = setting(index);
  putSentences(index, texts);
  await search.step(WHOLE, NEVER_ABORTED);
  const failures: EmbeddingFailure[] = [
    { kind: 'transport' }, { kind: 'deadline', deadlineMs: 30_000 }, { kind: 'status', status: 500 }, { kind: 'response-bound', maxBytes: 1024 }, { kind: 'not-json' },
    { kind: 'output', fault: 'count' }, { kind: 'credential', fault: 'unavailable' }, { kind: 'manifest', fault: 'not-json' }, { kind: 'configuration', fault: 'bounds' },
  ];
  for (const failure of failures) {
    service.fail('documents', failure, 1);
    const report = await search.step(WHOLE, NEVER_ABORTED);
    assert.deepEqual([report.embedded, report.more, search.status().lastFailure], [0, true, failure]);
    assert.ok(report.nextAttemptAt !== null);
    clock.advance(BACKOFF_MAX_MILLISECONDS);
  }
  const broken = new ScriptedService(FIRST_MANIFEST);
  broken.vectorOf = () => { throw new RangeError('the scripted service is broken'); };
  const breaking = openSemanticSearch({ index, service: broken, texts, dependencies: { clock, graph: { clock: STOPPED } } });
  await breaking.step(WHOLE, NEVER_ABORTED);
  await assert.rejects(breaking.step(WHOLE, NEVER_ABORTED), RangeError);
  breaking.close();
  search.close();
}));

test('the text source: a document without a text and one whose text cuts into other chunks are unavailable, and the chunks after them are embedded', async () => withMemoryIndex(async (index) => {
  const { search, service, texts } = setting(index);
  // The unavailable documents stand first in the order of the store, with more chunks than one request holds.
  const long = textOfChunks(CHUNKS_PER_REQUEST + 4, 'long');
  texts.put(index, 'a-without-text', long);
  texts.put(index, 'b-other-text', textOfChunks(3, 'three'));
  texts.put(index, 'c-shorter-text', textOfChunks(2, 'two'));
  const available = putNumbered(index, texts, 'series', 20);
  texts.answerWith('a-without-text', null);
  // A text of the same number of chunks at other places (its lines are longer), and a text of fewer chunks.
  texts.answerWith('b-other-text', textOfChunks(3, 'longer'));
  texts.answerWith('c-shorter-text', textOfChunks(1, 'two'));
  const unavailable = CHUNKS_PER_REQUEST + 4 + 3 + 2;
  assert.equal(chunksOf(long).length, CHUNKS_PER_REQUEST + 4);

  await search.step(WHOLE, NEVER_ABORTED);
  const report = await search.step(WHOLE, NEVER_ABORTED);
  // The first request holds chunks of the documents that stand after the unavailable ones.
  assert.deepEqual([report.embedded, service.documentRequests.length], [CHUNKS_PER_REQUEST, 1]);
  assert.ok(service.documentTexts.every((text) => text.includes('series')));
  await stepsToTheEnd(search, WHOLE);
  const status = search.status();
  assert.deepEqual([status.chunks, status.withVector, status.inGraph, status.unavailable], [unavailable + 20, 20, 20, unavailable]);
  const page = await search.semantic('the series', EVERYWHERE, TEN, NEVER_ABORTED);
  assert.deepEqual([page.pending, page.partial, page.hits.every((hit) => available.includes(hit.key))], [unavailable, true, true]);
  // No text of an unavailable document was sent, and each of them was asked for once in all these steps.
  assert.equal(new Set(service.documentTexts.map((text) => digestOf(text))).size, 20);
  assert.equal(service.documentTexts.length, 20);
  for (const key of ['a-without-text', 'b-other-text', 'c-shorter-text']) assert.equal(texts.asked.filter((asked) => asked === key).length, 1, key);

  // A document that was unavailable is put again with another text: it is another document, and is embedded.
  texts.put(index, 'b-other-text', textOfChunks(2, 'replaced'));
  texts.answerWith('b-other-text', textOfChunks(2, 'replaced'));
  // Before a step has looked at it, it is a document to embed, not an unavailable one.
  assert.deepEqual([search.status().chunks, search.status().unavailable], [unavailable - 3 + 2 + 20, unavailable - 3]);
  await stepsToTheEnd(search, WHOLE);
  const after = search.status();
  assert.deepEqual([after.chunks, after.withVector, after.unavailable], [unavailable - 3 + 2 + 20, 22, unavailable - 3]);
  // Removed, an unavailable document is counted no more.
  index.remove('a-without-text');
  assert.deepEqual([search.status().chunks, search.status().unavailable], [2 + 2 + 20, 2]);
  search.close();
}));

test('the text source: a document of many chunks is asked for once and embedded over several steps, each chunk as its own text', async () => withMemoryIndex(async (index) => {
  const { search, service, texts } = setting(index);
  const chunks = 3 * CHUNKS_PER_REQUEST + 5;
  const text = textOfChunks(chunks, 'many');
  texts.put(index, 'many', text);
  await stepsToTheEnd(search, WHOLE);
  assert.deepEqual(texts.asked, ['many']);
  assert.deepEqual(service.documentRequests.map((request) => request.length), [CHUNKS_PER_REQUEST, CHUNKS_PER_REQUEST, CHUNKS_PER_REQUEST, 5]);
  assert.deepEqual(service.documentTexts, chunksOf(text).map((chunk) => text.slice(chunk.start, chunk.start + chunk.length)));
  assert.equal(search.status().withVector, chunks);
  search.close();
}));

test('a document replaced between the reading of its text and the storing of its vectors gets no vector of the old text, and the other documents of the request keep theirs', async () => withMemoryIndex(async (index) => {
  const { search, service, texts } = setting(index);
  const keys = putNumbered(index, texts, 'series', 6);
  const [replaced, removed] = [keys[2] as string, keys[4] as string];
  await search.step(WHOLE, NEVER_ABORTED);
  service.wait();
  const step = search.step(WHOLE, NEVER_ABORTED);
  // The texts were read and the request is out. One document gets another text, one is removed.
  const newText = 'an entirely new text about lighthouses';
  texts.put(index, replaced, newText);
  index.remove(removed);
  service.answer();
  assert.deepEqual(await step, { embedded: 4, superseded: 2, cancelled: false, more: true, nextAttemptAt: null });
  const vectors = openVectors(index, FIRST_SPACE);
  assert.deepEqual(vectors.counts({ kind: 'keys', keys: new Set([replaced, removed]) }), { chunks: 1, withVector: 0 });
  assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 5, withVector: 4 });
  assert.equal(service.documentTexts.includes(newText), false);

  // A later step embeds the new text, and the vector stored for the document is the new text's.
  await stepsToTheEnd(search, WHOLE);
  assert.deepEqual(vectors.counts(EVERYWHERE), { chunks: 5, withVector: 5 });
  assert.equal(service.documentTexts.at(-1), newText);
  const page = await search.semantic('a text about lighthouses', EVERYWHERE, TEN, NEVER_ABORTED);
  assert.deepEqual([page.hits[0]?.key, page.pending], [replaced, 0]);
  const [stored] = vectors.exact(wordsVector(newText, FIRST_MANIFEST), 1, { kind: 'keys', keys: new Set([replaced]) });
  assert.ok(stored !== undefined && stored.score > 0.99, 'the stored vector is that of the new text');
  search.close();
}));

test('a text that the embedding client refuses before it sends anything makes its document unavailable, without a wait, and the rest is embedded', async () => withMemoryIndex(async (index) => {
  const { search, service, texts } = setting(index);
  const keys = putNumbered(index, texts, 'series', 6);
  await search.step(WHOLE, NEVER_ABORTED);
  // The client names the text it refuses by its place in the request.
  service.fail('documents', { kind: 'input', fault: 'input-bound', index: 3 }, 1);
  assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), { embedded: 0, superseded: 0, cancelled: false, more: true, nextAttemptAt: null });
  assert.equal(search.status().lastFailure, null);
  await stepsToTheEnd(search, WHOLE);
  const status = search.status();
  assert.deepEqual([status.withVector, status.unavailable], [5, 1]);
  assert.deepEqual(openVectors(index, FIRST_SPACE).counts({ kind: 'keys', keys: new Set([keys[3] as string]) }), { chunks: 1, withVector: 0 });
  assert.deepEqual(service.documentRequests.map((request) => request.length), [6, 5]);
  search.close();
}));

test('a step makes at most one request to the service, of at most the named number of chunks', async () => withMemoryIndex(async (index) => {
  const { search, service, texts } = setting(index);
  putNumbered(index, texts, 'series', 5 * CHUNKS_PER_REQUEST + 3);
  let report = await search.step(WHOLE, NEVER_ABORTED);
  // The step that learns the manifest sends no chunk.
  assert.deepEqual([service.asked, service.documentRequests.length, report.more], [1, 0, true]);
  for (let steps = 1; report.more; steps++) {
    const [requests, asked] = [service.documentRequests.length, service.asked];
    report = await search.step(WHOLE, NEVER_ABORTED);
    assert.ok(service.documentRequests.length - requests <= 1, `step ${steps} made more than one request`);
    assert.equal(service.asked, asked);
    assert.equal(report.embedded, service.documentRequests.length > requests ? (service.documentRequests.at(-1) as string[]).length : 0);
  }
  assert.deepEqual(service.documentRequests.map((request) => request.length), [...Array.from({ length: 5 }, () => CHUNKS_PER_REQUEST), 3]);
  assert.equal(service.asked, 1);
  // A second step while one waits for the service is refused: it would be a second request.
  putNumbered(index, texts, 'later', 2);
  service.wait();
  const running = search.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual(await refusalOf(search.step(WHOLE, NEVER_ABORTED)), { kind: 'step-running' });
  service.answer();
  assert.equal((await running).embedded, 2);
  search.close();
}));

test('the budget of a step ends what the graph takes in, by its number of vectors and by its time, and no text is read once its time is spent', async () => withMemoryIndex(async (index) => {
  const service = new ScriptedService(FIRST_MANIFEST);
  const texts = new Texts();
  putNumbered(index, texts, 'series', 3 * CHUNKS_PER_REQUEST);
  // On this clock a millisecond passes at every reading.
  const ticking = () => ({ clock: new ManualClock(START_TIME), graph: { clock: new SteppingClock(1) } });
  const search = openSemanticSearch({ index, service, texts, dependencies: ticking() });
  const generous = 1_000_000;
  await search.step({ vectors: 1, milliseconds: generous }, NEVER_ABORTED);
  const inGraph = (): number => search.status().inGraph;
  await search.step({ vectors: 7, milliseconds: generous }, NEVER_ABORTED);
  assert.deepEqual([search.status().withVector, inGraph()], [CHUNKS_PER_REQUEST, 7]);
  await search.step({ vectors: 7, milliseconds: generous }, NEVER_ABORTED);
  assert.deepEqual([search.status().withVector, inGraph()], [2 * CHUNKS_PER_REQUEST, 14]);
  // Time: the graph takes in vectors until the time of the budget has passed, and the report says that more is left.
  const before = inGraph();
  const milliseconds = 40;
  const short = await search.step({ vectors: generous, milliseconds }, NEVER_ABORTED);
  const added = inGraph() - before;
  assert.ok(added > 0 && added < milliseconds && inGraph() < 3 * CHUNKS_PER_REQUEST, `the graph took in ${added} vectors in a step of ${milliseconds} readings of the clock`);
  assert.deepEqual([short.embedded, short.more, search.status().withVector], [CHUNKS_PER_REQUEST, true, 3 * CHUNKS_PER_REQUEST]);
  search.close();

  // A budget whose time is spent before a text is read sends nothing, and says that more is left.
  const other = new ScriptedService(FIRST_MANIFEST);
  const second = openSemanticSearch({ index, service: other, texts, dependencies: ticking() });
  putNumbered(index, texts, 'later', 4);
  await second.step({ vectors: 1, milliseconds: generous }, NEVER_ABORTED);
  const asked = texts.asked.length;
  const spent = await second.step({ vectors: 1, milliseconds: 1 }, NEVER_ABORTED);
  assert.deepEqual([spent.embedded, spent.more, other.documentRequests.length, texts.asked.length], [0, true, 0, asked]);
  const enough = await second.step({ vectors: 1, milliseconds: generous }, NEVER_ABORTED);
  assert.deepEqual([enough.embedded, other.documentRequests.map((request) => request.length)], [4, [4]]);
  second.close();
}));

test('a step that its caller cancels changes nothing, and neither does one that was running when the object was closed', async () => withMemoryIndex(async (index) => {
  const { search, service, texts } = setting(index);
  putSentences(index, texts);
  assert.deepEqual(await search.step(WHOLE, AbortSignal.abort()), CANCELLED);
  assert.equal(service.asked, 0);
  // Cancelled while the manifest is asked for: nothing is adopted, and no wait follows.
  service.wait();
  let caller = new AbortController();
  let step = search.step(WHOLE, caller.signal);
  caller.abort();
  assert.deepEqual(await step, CANCELLED);
  assert.deepEqual([search.status().adopted, search.status().lastFailure], [null, null]);
  service.answer();
  await search.step(WHOLE, NEVER_ABORTED);
  // Cancelled while the chunks are embedded: nothing is stored, and the next step sends the same chunks.
  service.wait();
  caller = new AbortController();
  step = search.step(WHOLE, caller.signal);
  caller.abort();
  assert.deepEqual(await step, CANCELLED);
  assert.deepEqual([search.status().withVector, search.status().lastFailure, search.status().nextAttemptAt], [0, null, null]);
  service.answer();
  assert.equal((await search.step(WHOLE, NEVER_ABORTED)).embedded, SENTENCES.size);
  assert.deepEqual(service.documentRequests[0], service.documentRequests[1]);

  // Closed while a request is out: its vectors are not stored.
  putNumbered(index, texts, 'later', 3);
  service.wait();
  step = search.step(WHOLE, NEVER_ABORTED);
  search.close();
  service.answer();
  assert.deepEqual(await step, CANCELLED);
  assert.deepEqual(openVectors(index, FIRST_SPACE).counts(EVERYWHERE), { chunks: SENTENCES.size + 3, withVector: SENTENCES.size });
}));
