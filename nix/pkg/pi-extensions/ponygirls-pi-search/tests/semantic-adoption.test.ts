// Which manifest an index is bound to: adoption, another manifest than the last, and the hold.
import assert from 'node:assert/strict';
import { mkdtempSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import {
  BACKOFF_FIRST_MILLISECONDS, BACKOFF_MAX_MILLISECONDS, CHUNKS_PER_REQUEST, manifestId, openSearchIndex, openSemanticSearch, openVectors, vectorSpaces,
  type EmbeddingFailure, type EmbeddingManifest, type Page, type SearchIndex, type VectorSpace,
} from '../src/index.ts';
import { EVERYWHERE, places } from './support.ts';
import { SteppingClock } from './graph-support.ts';
import {
  FIRST_MANIFEST, NEVER_ABORTED, SECOND_MANIFEST, SENTENCES, START_TIME, STOPPED, VECTOR_SPACES_STATEMENT, WHOLE, ActingClock, ScriptedService,
  again, countingReads, numberedText, putNumbered, putSentences, refusalOf, setting, stepsToTheEnd, wordsVector,
} from './semantic-support.ts';

const TEN: Page = { limit: 10, offset: 0 };
const spaceOf = (manifest: EmbeddingManifest): VectorSpace => ({ id: manifestId(manifest), dimensions: manifest.space.dimensions });
const FIRST_SPACE = spaceOf(FIRST_MANIFEST);
const SECOND_SPACE = spaceOf(SECOND_MANIFEST);
const TRANSPORT: EmbeddingFailure = { kind: 'transport' };
const IDLE = { embedded: 0, superseded: 0, cancelled: false, more: false, nextAttemptAt: null };
const MOONS = 'which planet has two moons';

/** The live vectors of each space that the index holds, by the space's id. */
const vectorsBySpace = (index: SearchIndex): Map<string, number> => new Map(vectorSpaces(index).map((held) => [held.space.id, held.vectors]));

async function withMemoryIndex(body: (index: SearchIndex) => Promise<void>): Promise<void> {
  const index = openSearchIndex({ directory: null });
  try { await body(index); } finally { index.close(); }
}

for (const place of places()) {
  test(`${place.name}: another manifest than the last is adopted; chunks are embedded again, and the vectors of the space before stay until the new one lacks nothing`, async () => {
    const index = place.open();
    try {
      const first = setting(index);
      const { service, texts, clock } = first;
      putSentences(index, texts);
      const chunks = SENTENCES.size + putNumbered(index, texts, 'series', 30).length;
      await stepsToTheEnd(first.search, WHOLE);
      assert.deepEqual(first.search.status().adopted, { manifest: FIRST_MANIFEST, space: FIRST_SPACE, adoptedAt: START_TIME });
      first.search.close();
      assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, chunks]]));

      // The service serves another manifest. The text of one document cannot be given any more.
      service.serving = SECOND_MANIFEST;
      texts.answerWith('soup', null);
      clock.advance(5_000);
      const sentBefore = service.documentTexts.length;
      const second = again(index, first);
      assert.equal(second.status().adopted, null);
      await second.step(WHOLE, NEVER_ABORTED);
      assert.deepEqual(second.status().adopted, { manifest: SECOND_MANIFEST, space: SECOND_SPACE, adoptedAt: START_TIME + 5_000 });

      // Searches use the new space only, and count what it lacks.
      const early = await second.semantic(MOONS, EVERYWHERE, TEN, NEVER_ABORTED);
      assert.deepEqual([early.space, early.hits.length, early.pending, early.partial], [SECOND_SPACE.id, 0, chunks, true]);
      let report = await second.step(WHOLE, NEVER_ABORTED);
      assert.deepEqual([report.embedded, report.more], [CHUNKS_PER_REQUEST, true]);
      const halfWay = await second.semantic(MOONS, EVERYWHERE, TEN, NEVER_ABORTED);
      assert.deepEqual([halfWay.space, halfWay.pending, halfWay.ranked], [SECOND_SPACE.id, chunks - CHUNKS_PER_REQUEST, CHUNKS_PER_REQUEST]);

      // The vectors of the space before are all there for as long as a step still stores vectors of the new one.
      let stepsThatStored = 1;
      while (report.more) {
        assert.equal(vectorsBySpace(index).get(FIRST_SPACE.id), chunks);
        report = await second.step(WHOLE, NEVER_ABORTED);
        if (report.embedded > 0) stepsThatStored += 1;
      }
      assert.equal(stepsThatStored, Math.ceil((chunks - 1) / CHUNKS_PER_REQUEST));
      // The new space lacks nothing that can be embedded: the document without a text stays without a vector,
      // and the vectors of the space before are gone.
      assert.deepEqual(vectorsBySpace(index), new Map([[SECOND_SPACE.id, chunks - 1]]));
      assert.equal(service.documentTexts.length - sentBefore, chunks - 1);
      const status = second.status();
      assert.deepEqual([status.chunks, status.withVector, status.inGraph, status.unavailable], [chunks, chunks - 1, chunks - 1, 1]);
      const whole = await second.semantic(MOONS, EVERYWHERE, TEN, NEVER_ABORTED);
      assert.deepEqual([whole.space, whole.pending, whole.partial, whole.hits[0]?.key], [SECOND_SPACE.id, 1, true, 'mars']);
      const exact = openVectors(index, SECOND_SPACE).exact(wordsVector(MOONS, SECOND_MANIFEST), 10, EVERYWHERE);
      assert.deepEqual(whole.hits.map((hit) => [hit.key, hit.score]), exact.map((hit) => [hit.chunk.key, hit.score]));
      second.close();

      // The same manifest as last time: it is not adopted again, and nothing is embedded again.
      clock.advance(5_000);
      const third = again(index, first);
      await stepsToTheEnd(third, WHOLE);
      assert.deepEqual(third.status().adopted, { manifest: SECOND_MANIFEST, space: SECOND_SPACE, adoptedAt: START_TIME + 5_000 });
      assert.equal(service.documentTexts.length - sentBefore, chunks - 1);
      assert.deepEqual(await third.semantic(MOONS, EVERYWHERE, TEN, NEVER_ABORTED), whole);
      third.close();
    } finally {
      index.close();
      place.dispose();
    }
  });
}

test('the vectors of the space before are not removed while a chunk that can be embedded has no vector: not while requests fail, and not before documents put meanwhile are embedded', async () => withMemoryIndex(async (index) => {
  const first = setting(index);
  const { service, texts, clock } = first;
  const series = 2 * CHUNKS_PER_REQUEST;
  putNumbered(index, texts, 'series', series);
  await stepsToTheEnd(first.search, WHOLE);
  first.search.close();
  service.serving = SECOND_MANIFEST;
  const second = again(index, first);
  await second.step(WHOLE, NEVER_ABORTED);
  // The requests fail: the steps go on and nothing is removed.
  service.fail('documents', TRANSPORT, 3);
  for (let failures = 0; failures < 3; failures++) {
    const report = await second.step(WHOLE, NEVER_ABORTED);
    assert.deepEqual([report.embedded, report.more], [0, true]);
    clock.advance(BACKOFF_MAX_MILLISECONDS);
  }
  assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, series]]));
  await second.step(WHOLE, NEVER_ABORTED);
  await second.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, series], [SECOND_SPACE.id, series]]));
  // Every chunk the pass has seen has its vector now. Documents are put with keys that the pass has left behind.
  // The step that ends the pass finds nothing after its place, and removes nothing: only a pass that looked at
  // every chunk says that none is left.
  putNumbered(index, texts, 'added', 20);
  const ending = await second.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual([ending.embedded, ending.more], [0, true]);
  assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, series], [SECOND_SPACE.id, series]]));
  await second.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, series], [SECOND_SPACE.id, series + CHUNKS_PER_REQUEST]]));
  await stepsToTheEnd(second, WHOLE);
  assert.deepEqual(vectorsBySpace(index), new Map([[SECOND_SPACE.id, series + 20]]));
  second.close();
}));

test('a document that another connection commits between the look for chunks without a vector and the removal keeps the vectors of the space before, and the step says that more is left', async () => {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-adoption-')));
  try {
    // The clock of a step's budget is read between the pieces of its work. At each of its first readings in turn,
    // another connection commits a document: before the step looks for chunks, between its look and its removal,
    // or after both.
    const outcomes: string[] = [];
    for (let reading = 1; reading <= 8; reading++) {
      const directory = join(base, `index-${reading}`);
      const index = openSearchIndex({ directory });
      const other = openSearchIndex({ directory });
      try {
        const first = setting(index);
        const { service, texts } = first;
        putNumbered(index, texts, 'series', 5);
        await stepsToTheEnd(first.search, WHOLE);
        first.search.close();
        service.serving = SECOND_MANIFEST;
        const added = 'added-000';
        const commit = (): void => texts.put(other, added, numberedText('added', added));
        // The object of the new manifest embeds every chunk; the step after that is the one that would remove.
        let acting = false;
        const clock = { now: () => 0 };
        const second = openSemanticSearch({ index, service, texts, dependencies: { clock: first.clock, graph: { clock: { now: () => clock.now() } } } });
        await second.step(WHOLE, NEVER_ABORTED);
        await second.step(WHOLE, NEVER_ABORTED);
        assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, 5], [SECOND_SPACE.id, 5]]));
        const ticking = new ActingClock(reading, () => { acting = true; commit(); });
        clock.now = () => ticking.now();
        const requests = service.documentRequests.length;
        const report = await second.step({ vectors: 1_000_000, milliseconds: 1_000_000 }, NEVER_ABORTED);
        // A reading that this step did not come to commits nothing later either.
        clock.now = () => 0;
        const held = vectorsBySpace(index);
        const lacking = index.counts().chunks - (held.get(SECOND_SPACE.id) ?? 0);
        // Whenever the step ends with a chunk that lacks its vector, the space before is whole and more is left.
        if (lacking > 0) assert.deepEqual([held.get(FIRST_SPACE.id), report.more], [5, true], `reading ${reading}`);
        outcomes.push(!acting ? 'not committed' : service.documentRequests.length > requests ? 'embedded' : lacking > 0 ? 'committed after the look' : 'no chunk lacking');
        await stepsToTheEnd(second, WHOLE);
        assert.deepEqual(vectorsBySpace(index), new Map([[SECOND_SPACE.id, index.counts().chunks]]));
        second.close();
      } finally {
        other.close();
        index.close();
      }
    }
    // The readings of the step cover the case this test is for: committed after the look, before the removal.
    assert.ok(outcomes.includes('committed after the look'), outcomes.join('; '));
    assert.ok(outcomes.includes('embedded'), outcomes.join('; '));
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('vectors of a request that was out while another object adopted another manifest and removed the other spaces are not stored: the space is not made again', async () => withMemoryIndex(async (index) => {
  const first = setting(index);
  putNumbered(index, first.texts, 'series', 5);
  await first.search.step(WHOLE, NEVER_ABORTED);
  // The first object's request for documents is out.
  first.service.waitFor('documents');
  const step = first.search.step(WHOLE, NEVER_ABORTED);
  // Another object adopts another manifest, embeds everything and removes what is not of its space.
  const other = new ScriptedService(SECOND_MANIFEST);
  const second = openSemanticSearch({ index, service: other, texts: first.texts, dependencies: { clock: first.clock, graph: { clock: STOPPED } } });
  await stepsToTheEnd(second, WHOLE);
  assert.deepEqual(vectorsBySpace(index), new Map([[SECOND_SPACE.id, 5]]));
  // The request is answered now, under the first object's own identity.
  first.service.answer();
  assert.deepEqual(await step, IDLE);
  assert.deepEqual(first.search.status().hold, { kind: 'superseded', space: SECOND_SPACE.id });
  assert.deepEqual(vectorsBySpace(index), new Map([[SECOND_SPACE.id, 5]]));
  assert.equal(openVectors(index, FIRST_SPACE).counts(EVERYWHERE).withVector, 0);
  first.search.close();
  second.close();
}));

test('the proof before a removal is begun only where there is another space to remove, and not once the budget of the step is spent', async () => withMemoryIndex(async (index) => {
  const first = setting(index);
  const { service, texts, clock } = first;
  putNumbered(index, texts, 'series', 5);
  // No other space: the first step that finds nothing to embed looks for one, and no later step looks again.
  const looks = countingReads(index, VECTOR_SPACES_STATEMENT);
  await stepsToTheEnd(first.search, WHOLE);
  assert.equal(looks(), 1);
  putNumbered(index, texts, 'later', 3);
  await stepsToTheEnd(first.search, WHOLE);
  for (let steps = 0; steps < 3; steps++) await first.search.step(WHOLE, NEVER_ABORTED);
  assert.equal(looks(), 1);
  first.search.close();

  // Another manifest: there is a space to remove. On this clock a millisecond passes at every reading.
  service.serving = SECOND_MANIFEST;
  const second = openSemanticSearch({ index, service, texts, dependencies: { clock, graph: { clock: new SteppingClock(1) } } });
  const generous = { vectors: 1_000_000, milliseconds: 1_000_000 };
  await second.step(generous, NEVER_ABORTED);
  await second.step(generous, NEVER_ABORTED);
  assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, 8], [SECOND_SPACE.id, 8]]));
  // A step that finds nothing to embed and has spent its budget by then begins no proof and removes nothing.
  // (The test's own look at the spaces is counted too, so each count begins after it.)
  let before = looks();
  const spent = await second.step({ vectors: 1_000_000, milliseconds: 3 }, NEVER_ABORTED);
  assert.deepEqual([spent.embedded, looks() - before], [0, 0]);
  assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, 8], [SECOND_SPACE.id, 8]]));
  // With budget left, the next step that finds nothing proves and removes; no step after it looks again.
  before = looks();
  await second.step(generous, NEVER_ABORTED);
  for (let steps = 0; steps < 3; steps++) await second.step(generous, NEVER_ABORTED);
  assert.equal(looks() - before, 1);
  assert.deepEqual(vectorsBySpace(index), new Map([[SECOND_SPACE.id, 8]]));
  second.close();
}));

test('hold: after the service answers a request for documents under another identity, no text is sent, both searches are refused, nothing stored is touched, and a new object adopts', async () => withMemoryIndex(async (index) => {
  const first = setting(index);
  const { search, service, texts } = first;
  putNumbered(index, texts, 'series', 40);
  await search.step(WHOLE, NEVER_ABORTED);
  await search.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, CHUNKS_PER_REQUEST]]));
  const before = openVectors(index, FIRST_SPACE).read(0, 100);

  // The server is swapped: the bound client is answered under another identity.
  service.serving = SECOND_MANIFEST;
  assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), IDLE);
  const hold = { kind: 'another-identity', stamp: 'other' } as const;
  assert.deepEqual(search.status().hold, hold);
  assert.deepEqual(search.status().adopted?.space, FIRST_SPACE);
  const [requests, queries, asked] = [service.documentRequests.length, service.queries.length, service.asked];
  assert.equal(requests, 2);
  for (let steps = 0; steps < 5; steps++) assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), IDLE);
  assert.deepEqual(await refusalOf(search.semantic('the series', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });
  assert.deepEqual(await refusalOf(search.hybrid('the series', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });
  // The service serves the adopted manifest again: this object stays as it is for the rest of its life.
  service.serving = FIRST_MANIFEST;
  assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), IDLE);
  assert.deepEqual(await refusalOf(search.semantic('the series', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });
  assert.deepEqual([service.documentRequests.length, service.queries.length, service.asked], [requests, queries, asked]);
  assert.deepEqual(openVectors(index, FIRST_SPACE).read(0, 100), before);
  assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, CHUNKS_PER_REQUEST]]));
  assert.equal(index.words('series', EVERYWHERE, TEN).total, 40);
  search.close();

  // The next object adopts what the service serves then.
  service.serving = SECOND_MANIFEST;
  const next = again(index, first);
  await next.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual([next.status().adopted?.space, next.status().hold], [SECOND_SPACE, null]);
  await stepsToTheEnd(next, WHOLE);
  assert.deepEqual(vectorsBySpace(index), new Map([[SECOND_SPACE.id, 40]]));
  next.close();
}));

test('hold: a query that is answered under another identity holds the object too, and the step after it sends nothing', async () => withMemoryIndex(async (index) => {
  const { search, service, texts } = setting(index);
  putNumbered(index, texts, 'series', 40);
  await search.step(WHOLE, NEVER_ABORTED);
  await search.step(WHOLE, NEVER_ABORTED);
  service.serving = SECOND_MANIFEST;
  const hold = { kind: 'another-identity', stamp: 'other' } as const;
  assert.deepEqual(await refusalOf(search.hybrid('the series', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });
  const requests = service.documentRequests.length;
  assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), IDLE);
  assert.deepEqual([service.documentRequests.length, search.status().hold], [requests, hold]);
  assert.deepEqual(vectorsBySpace(index), new Map([[FIRST_SPACE.id, CHUNKS_PER_REQUEST]]));
  search.close();
}));

test('hold: vectors that come back after a search has held the object are not stored', async () => withMemoryIndex(async (index) => {
  const { search, service, texts } = setting(index);
  putNumbered(index, texts, 'series', 40);
  await search.step(WHOLE, NEVER_ABORTED);
  // A request for documents is out when the service is swapped, and a query is answered under the other identity.
  service.waitFor('documents');
  const step = search.step(WHOLE, NEVER_ABORTED);
  service.serving = SECOND_MANIFEST;
  const hold = { kind: 'another-identity', stamp: 'other' } as const;
  assert.deepEqual(await refusalOf(search.semantic('the series', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });
  // The request that was out is answered under the adopted identity after all.
  service.serving = FIRST_MANIFEST;
  service.answer();
  assert.deepEqual(await step, IDLE);
  assert.deepEqual(vectorsBySpace(index), new Map());
  assert.deepEqual([search.status().hold, search.status().withVector], [hold, 0]);
  search.close();
}));

test('hold: a query that comes back after a step has held the object is not ranked', async () => withMemoryIndex(async (index) => {
  const { search, service, texts } = setting(index);
  putNumbered(index, texts, 'series', 40);
  await search.step(WHOLE, NEVER_ABORTED);
  await search.step(WHOLE, NEVER_ABORTED);
  // A query is out when the service is swapped, and a request for documents is answered under the other identity.
  service.waitFor('query');
  const asked = refusalOf(search.semantic('the series', EVERYWHERE, TEN, NEVER_ABORTED));
  service.serving = SECOND_MANIFEST;
  assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), IDLE);
  // The query that was out is answered under the adopted identity after all.
  service.serving = FIRST_MANIFEST;
  service.answer();
  assert.deepEqual(await asked, { kind: 'held', hold: { kind: 'another-identity', stamp: 'other' } });
  search.close();
}));

test('hold: an answer without a stamp holds as one under another stamp does; before a manifest is adopted there is nothing to hold', async () => withMemoryIndex(async (index) => {
  const { search, service, texts, clock } = setting(index);
  putSentences(index, texts);
  // The manifest is asked for and the request fails in the way of a stamp: it is a failed request.
  service.fail('current', { kind: 'stamp', stamp: 'absent' }, 1);
  const report = await search.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual([report.more, report.nextAttemptAt, search.status().hold, search.status().lastFailure], [true, START_TIME + BACKOFF_FIRST_MILLISECONDS, null, { kind: 'stamp', stamp: 'absent' }]);
  clock.advance(BACKOFF_FIRST_MILLISECONDS);
  await stepsToTheEnd(search, WHOLE);
  assert.equal(search.status().withVector, SENTENCES.size);
  putNumbered(index, texts, 'later', 2);
  service.fail('documents', { kind: 'stamp', stamp: 'absent' }, 1);
  assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), IDLE);
  assert.deepEqual(search.status().hold, { kind: 'another-identity', stamp: 'absent' });
  assert.deepEqual(search.status().withVector, SENTENCES.size);
  search.close();
}));

test('hold: an object whose index another object has given another manifest sends no text, removes nothing and answers no search', async () => withMemoryIndex(async (index) => {
  const first = setting(index);
  putNumbered(index, first.texts, 'series', 40);
  await first.search.step(WHOLE, NEVER_ABORTED);
  await first.search.step(WHOLE, NEVER_ABORTED);
  // Another object, of a service of another manifest, adopts that manifest for the index and embeds.
  const other = new ScriptedService(SECOND_MANIFEST);
  const second = openSemanticSearch({ index, service: other, texts: first.texts, dependencies: { clock: first.clock, graph: { clock: STOPPED } } });
  await second.step(WHOLE, NEVER_ABORTED);
  await second.step(WHOLE, NEVER_ABORTED);
  const held = vectorsBySpace(index);
  assert.deepEqual(held, new Map([[FIRST_SPACE.id, CHUNKS_PER_REQUEST], [SECOND_SPACE.id, CHUNKS_PER_REQUEST]]));

  // A search finds it out before it sends its query, and so does a step before it sends a text.
  const requests = first.service.documentRequests.length;
  const hold = { kind: 'superseded', space: SECOND_SPACE.id } as const;
  assert.deepEqual(await refusalOf(first.search.hybrid('the series', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });
  assert.deepEqual(first.search.status().hold, hold);
  assert.deepEqual(await first.search.step(WHOLE, NEVER_ABORTED), IDLE);
  assert.deepEqual(await refusalOf(first.search.semantic('the series', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });
  assert.deepEqual([first.service.documentRequests.length, first.service.queries.length], [requests, 0]);
  assert.deepEqual(vectorsBySpace(index), held);
  // The object of the manifest adopted last goes on, and removes the other space when its own lacks nothing.
  await stepsToTheEnd(second, WHOLE);
  assert.deepEqual(vectorsBySpace(index), new Map([[SECOND_SPACE.id, 40]]));
  first.search.close();
  second.close();
}));
