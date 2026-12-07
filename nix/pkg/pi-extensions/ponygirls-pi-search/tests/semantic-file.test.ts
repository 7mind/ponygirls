// The semantic search given its graph: the object of the one process that writes saves the graph when it is due
// and when asked, and the object of a process that reads answers from what was saved and writes nothing.
import assert from 'node:assert/strict';
import { mkdtempSync, readdirSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import {
  EmbeddingError, GRAPH_SAVE_AFTER_VECTORS, GRAPH_SAVE_INTERVAL_MILLISECONDS, LEG_WINDOW, SemanticRefusal, TAIL_EXACT_VECTORS, manifestId, nodeGraphFiles, openSearchIndex, openSemanticReader,
  openSemanticSearch, openSemanticWriter, openVectors,
  type BoundEmbedder, type EmbeddingManifest, type EmbeddingService, type GraphSavePolicy, type Page, type Scope, type SearchIndex, type SemanticReader, type SemanticRefusalReason,
  type SemanticWriter,
} from '../src/index.ts';
import { DATABASE_FILE_NAME } from '../src/search-index.ts';
import { EVERYWHERE, Random } from './support.ts';
import { randomVector } from './vector-support.ts';
import {
  FIRST_MANIFEST, NEVER_ABORTED, SECOND_MANIFEST, SENTENCES, STOPPED, WHOLE, ManualClock, ScriptedService, START_TIME, Texts,
  digestOf, putNumbered, putSentences, refusalOf, stepsToTheEnd, wordsVector,
} from './semantic-support.ts';

const TEN: Page = { limit: 10, offset: 0 };
const WINDOW: Page = { limit: LEG_WINDOW, offset: 0 };
const FIRST_SPACE = { id: manifestId(FIRST_MANIFEST), dimensions: FIRST_MANIFEST.space.dimensions };
/** A policy under which no step saves: a test saves when it says so. */
const NEVER_DUE: GraphSavePolicy = { afterVectors: Number.MAX_SAFE_INTEGER, intervalMilliseconds: 0 };
const groupsOf = (...groups: string[]): Scope => ({ kind: 'groups', groups: new Set(groups) });

interface Place { readonly index: string; readonly graph: string }

async function withPlace(body: (place: Place) => Promise<void>): Promise<void> {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-semantic-file-')));
  try { await body({ index: join(base, 'index'), graph: join(base, 'graph') }); } finally { rmSync(base, { recursive: true, force: true }); }
}

interface Writing { readonly index: SearchIndex; readonly writer: SemanticWriter; readonly service: ScriptedService; readonly texts: Texts; readonly graphClock: ManualClock }

/** The object of the process that writes, over a connection of its own, with a clock for its saves that a test moves. */
function writing(place: Place, service: ScriptedService, texts: Texts, save: GraphSavePolicy): Writing {
  const index = openSearchIndex({ directory: place.index });
  const graphClock = new ManualClock(0);
  const writer = openSemanticWriter({
    index, service, texts, graphDirectory: place.graph, save,
    dependencies: { clock: new ManualClock(START_TIME), graph: { clock: graphClock }, files: nodeGraphFiles() },
  });
  return { index, writer, service, texts, graphClock };
}

/** The object of a process that reads, over a connection of its own. */
function reading(place: Place, service: EmbeddingService | null): { readonly index: SearchIndex; readonly reader: SemanticReader } {
  const index = openSearchIndex({ directory: place.index });
  return { index, reader: openSemanticReader({ index, service, graphDirectory: place.graph, dependencies: { files: nodeGraphFiles() } }) };
}

/** A vector of the first manifest's dimensions that is the text's own: no two texts have the same. */
function vectorOfItem(text: string): Float32Array {
  return randomVector(new Random(Number(text.replace(/\D/gu, ''))), FIRST_SPACE.dimensions);
}

/** The reason a call that is not a promise is refused with. */
function refusedWith(call: () => unknown): SemanticRefusalReason {
  try { call(); } catch (error) {
    assert.ok(error instanceof SemanticRefusal, `refused with a SemanticRefusal, not ${String(error)}`);
    return error.reason;
  }
  return assert.fail('the call was answered, not refused');
}

const savedGraphs = (place: Place): string[] => readdirSync(place.graph).filter((name) => name.endsWith('.usearch'));

test('the policy that the package names for a consumer: a save after 1,024 vectors, at most once a minute', () => {
  assert.deepEqual([GRAPH_SAVE_AFTER_VECTORS, GRAPH_SAVE_INTERVAL_MILLISECONDS], [1_024, 60_000]);
});

test('the steps of the writer save the graph when it has taken in enough vectors and the interval has passed, and a save that is asked for saves at once', () => withPlace(async (place) => {
  const policy: GraphSavePolicy = { afterVectors: 5, intervalMilliseconds: 1_000 };
  const { index, writer, texts, graphClock } = writing(place, new ScriptedService(FIRST_MANIFEST), new Texts(), policy);
  assert.equal(writer.status().graph, null);
  assert.equal(writer.save(), null, 'nothing is adopted: nothing is saved');
  putSentences(index, texts);
  await stepsToTheEnd(writer, WHOLE);
  const first = writer.status().graph;
  assert.deepEqual([first?.saved?.generation, first?.saved?.vectors, first?.unsaved, first?.behind], [1, SENTENCES.size, 0, false]);
  assert.equal(savedGraphs(place).length, 1);

  // Enough vectors, and the interval since the last save has not passed: no save.
  putNumbered(index, texts, 'a', 6);
  graphClock.advance(999);
  await stepsToTheEnd(writer, WHOLE);
  assert.deepEqual([writer.status().graph?.saved?.generation, writer.status().graph?.unsaved], [1, 6]);
  // The interval has passed: the next step saves.
  graphClock.advance(1);
  await writer.step(WHOLE, NEVER_ABORTED);
  assert.deepEqual([writer.status().graph?.saved?.generation, writer.status().graph?.saved?.vectors, writer.status().graph?.unsaved], [2, SENTENCES.size + 6, 0]);

  // Fewer vectors than the policy asks for: no step saves them, however long it waits; a save that is asked for does.
  putNumbered(index, texts, 'b', 4);
  graphClock.advance(10_000);
  await stepsToTheEnd(writer, WHOLE);
  assert.deepEqual([writer.status().graph?.saved?.generation, writer.status().graph?.unsaved], [2, 4]);
  assert.deepEqual(writer.save()?.generation, 3);
  assert.deepEqual([writer.status().graph?.saved?.vectors, writer.status().graph?.unsaved, savedGraphs(place).length], [SENTENCES.size + 10, 0, 1]);
  // A save that was asked for counts for the interval too.
  putNumbered(index, texts, 'c', 5);
  graphClock.advance(999);
  await stepsToTheEnd(writer, WHOLE);
  assert.equal(writer.status().graph?.saved?.generation, 3);
  graphClock.advance(1);
  await writer.step(WHOLE, NEVER_ABORTED);
  assert.equal(writer.status().graph?.saved?.generation, 4);

  // A writer that starts again resumes: its first steps embed nothing and take no vector into the graph anew.
  writer.close();
  const again = writing(place, new ScriptedService(FIRST_MANIFEST), texts, policy);
  await stepsToTheEnd(again.writer, WHOLE);
  const resumed = again.writer.status();
  assert.deepEqual([resumed.graph?.saved?.generation, resumed.graph?.notResumed, resumed.graph?.unsaved, resumed.inGraph, resumed.withVector], [4, null, 0, SENTENCES.size + 15, SENTENCES.size + 15]);
  assert.deepEqual(again.service.documentRequests, []);
  for (const policyRefused of [{ afterVectors: 0, intervalMilliseconds: 0 }, { afterVectors: 1.5, intervalMilliseconds: 0 }, { afterVectors: 1, intervalMilliseconds: -1 }, { afterVectors: 1, intervalMilliseconds: Number.NaN }]) {
    assert.throws(() => writing(place, new ScriptedService(FIRST_MANIFEST), texts, policyRefused), (error) => error instanceof Error && error.name === 'SemanticRefusal');
  }
  index.close();
  again.index.close();
}));

test('a save that is due counts the dead keys of the graph: a graph with too many is built again, and not saved in the place of the saved one until it holds as much', () => withPlace(async (place) => {
  const { index, writer, texts } = writing(place, new ScriptedService(FIRST_MANIFEST), new Texts(), { afterVectors: 1, intervalMilliseconds: 0 });
  const keys = putNumbered(index, texts, 'n', 40);
  await stepsToTheEnd(writer, WHOLE);
  assert.deepEqual([writer.status().graph?.saved?.vectors, writer.status().graph?.unsaved], [40, 0]);
  const saved = writer.status().graph?.saved?.generation;
  index.transaction(() => { for (const key of keys.slice(0, 15)) index.remove(key); });
  // Steps without a new vector count nothing and save nothing.
  assert.equal((await writer.step(WHOLE, NEVER_ABORTED)).more, false);
  assert.deepEqual([writer.status().graph?.saved?.generation, writer.status().graph?.behind], [saved, false]);
  // Two new vectors make a save due: it finds 15 dead keys of 42, discards the graph, and the step says there is more.
  putNumbered(index, texts, 'm', 2);
  const discarding = await writer.step({ vectors: 10, milliseconds: Number.MAX_VALUE }, NEVER_ABORTED);
  assert.deepEqual([discarding.embedded, discarding.more], [2, true]);
  assert.deepEqual([writer.status().graph?.saved?.generation, writer.status().graph?.unsaved, writer.status().graph?.behind], [saved, 0, true]);
  await writer.step({ vectors: 10, milliseconds: Number.MAX_VALUE }, NEVER_ABORTED);
  assert.deepEqual([writer.status().graph?.saved?.generation, writer.status().graph?.unsaved, writer.status().graph?.behind], [saved, 10, true]);
  assert.equal(writer.save(), null, 'also a save that is asked for writes no graph that holds less than the saved one');
  const { index: readIndex, reader } = reading(place, new ScriptedService(FIRST_MANIFEST));
  assert.deepEqual([reader.status().graph?.mapped?.vectors, reader.status().graph?.newer, reader.status().graph?.lacking], [40, 2, 0], 'a reader still has the whole graph');
  await stepsToTheEnd(writer, WHOLE);
  const rebuilt = writer.status().graph;
  assert.deepEqual([rebuilt?.saved?.generation, rebuilt?.saved?.vectors, rebuilt?.unsaved, rebuilt?.behind], [(saved as number) + 1, 27, 0, false]);
  assert.deepEqual([reader.status().graph?.mapped?.vectors, reader.status().graph?.newer], [27, 0]);
  index.close();
  readIndex.close();
}));

test('a reader answers what the writer answers, from the saved graph and from what is newer than it, and sends nothing but its queries', () => withPlace(async (place) => {
  const service = new ScriptedService(FIRST_MANIFEST);
  const { index, writer, texts } = writing(place, service, new Texts(), NEVER_DUE);
  putSentences(index, texts);
  const groups = new Map([['mars', 'sky'], ['saturn', 'sky'], ['venus', 'sky'], ['bread', 'food'], ['cake', 'food'], ['tram', 'ways'], ['ferry', 'ways'], ['train', 'ways']]);
  index.transaction(() => { for (const [key, group] of groups) index.put({ key, digest: digestOf(SENTENCES.get(key) as string), text: SENTENCES.get(key) as string, group }); });
  await stepsToTheEnd(writer, WHOLE);
  assert.equal(writer.save()?.vectors, SENTENCES.size);

  const witness = new DatabaseSync(join(place.index, DATABASE_FILE_NAME));
  const version = (): unknown => witness.prepare('PRAGMA data_version').get()?.['data_version'];
  const written = version();
  // The reader has a client of its own, as a process of its own has: what it sends is counted apart.
  const readerService = new ScriptedService(FIRST_MANIFEST);
  const { index: readIndex, reader } = reading(place, readerService);
  const status = reader.status();
  assert.deepEqual([status.service, status.adopted?.space, status.failure, status.chunks, status.hold], [true, FIRST_SPACE, null, SENTENCES.size, null]);
  assert.deepEqual(status.adopted?.manifest, FIRST_MANIFEST);
  assert.deepEqual(status.adopted?.adoptedAt, writer.status().adopted?.adoptedAt);
  assert.deepEqual(status.graph, { mapped: writer.status().graph?.saved, unmapped: null, newer: 0, lacking: 0 });

  const queries = ['which planet has two moons', 'harbour station', 'bread from the bakery', 'machine code', 'the syntax tree of the compiler'];
  const scopes: Scope[] = [EVERYWHERE, { kind: 'keys', keys: new Set(['mars', 'tram', 'parser', 'cake']) }, groupsOf('sky'), groupsOf('food', 'ways', 'never put'), groupsOf()];
  const compared = async (): Promise<number> => {
    let hits = 0;
    for (const query of queries) {
      for (const scope of scopes) {
        for (const page of [TEN, WINDOW, { limit: 2, offset: 1 }]) {
          for (const mode of ['semantic', 'hybrid'] as const) {
            const asked = [writer[mode](query, scope, page, NEVER_ABORTED), reader[mode](query, scope, page, NEVER_ABORTED)].map((answer) => answer.then((value) => value, (error: unknown) => refusalOf(Promise.reject(error))));
            const [fromWriter, fromReader] = await Promise.all(asked);
            assert.deepEqual(fromReader, fromWriter, `${mode} of ${JSON.stringify(query)}`);
            if (fromReader !== undefined && 'hits' in fromReader) hits += fromReader.hits.length;
          }
        }
      }
    }
    return hits;
  };
  assert.ok(await compared() > 300, 'there were hits to compare');
  const searches = queries.length * scopes.length * 3 * 2;
  assert.deepEqual([readerService.queries.length, readerService.asked, readerService.documentRequests, version()], [searches, 0, [], written], 'one query a search, no manifest, no document, no write');

  // Documents embedded since the save are newer than the file: the reader ranks them, and nothing is pending.
  putNumbered(index, texts, 'later', 9);
  await stepsToTheEnd(writer, WHOLE);
  assert.equal(writer.status().graph?.unsaved, 9);
  const newer = await reader.semantic('document later-004 of the later series', EVERYWHERE, TEN, NEVER_ABORTED);
  assert.deepEqual([newer.hits[0]?.key, newer.pending, newer.partial], ['later-004', 0, false]);
  assert.deepEqual(reader.status().graph, { mapped: writer.status().graph?.saved, unmapped: null, newer: 9, lacking: 0 });
  assert.ok(await compared() > 300);

  // A document without a vector is pending on the writer's page. A reader's page does not count it: the reader
  // says it when it is asked, and the two together are the writer's figure.
  texts.answerWith('unread', null);
  index.put({ key: 'unread', digest: 'u', text: 'a planet that no step can embed', group: 'sky' });
  await stepsToTheEnd(writer, WHOLE);
  for (const [scope, unembedded] of [[EVERYWHERE, 1], [groupsOf('sky'), 1], [groupsOf('food'), 0], [{ kind: 'keys', keys: new Set(['unread', 'mars']) }, 1], [groupsOf(), 0]] as const) {
    const page = await reader.hybrid('planet', scope, TEN, NEVER_ABORTED);
    const fromWriter = await writer.hybrid('planet', scope, TEN, NEVER_ABORTED);
    assert.deepEqual([page.pending, page.partial, reader.unembedded(scope)], [0, false, unembedded]);
    assert.deepEqual([fromWriter.pending, fromWriter.partial], [unembedded, unembedded > 0]);
    assert.deepEqual({ ...page, pending: fromWriter.pending, partial: fromWriter.partial }, fromWriter);
  }

  assert.deepEqual([readerService.queries.length, readerService.asked, readerService.documentRequests], [2 * searches + 1 + 5, 0, []], 'what has no vector is counted without a request');
  witness.close();
  index.close();
  readIndex.close();
}));

test('a writer and a reader of one store rank the same page of a vector that the writer has stored and not taken into its graph', () => withPlace(async (place) => {
  const { index, writer, texts } = writing(place, new ScriptedService(FIRST_MANIFEST), new Texts(), NEVER_DUE);
  texts.put(index, 'old', 'The tram to the harbour leaves the central station every ten minutes.');
  await stepsToTheEnd(writer, WHOLE);
  writer.save();
  // A document of a group is put and its vector stored in the adopted space, and no step lets the graph take it in.
  const text = 'A sponge cake needs eggs, sugar, flour and a hot oven.';
  index.put({ key: 'new', digest: digestOf(text), text, group: 'g' });
  openVectors(index, FIRST_SPACE).put([{ chunk: { key: 'new', digest: digestOf(text), start: 0, length: text.length }, vector: wordsVector(text, FIRST_MANIFEST) }]);
  assert.deepEqual([writer.status().withVector, writer.status().inGraph, writer.status().graph?.unsaved], [2, 1, 0]);
  const { index: readIndex, reader } = reading(place, new ScriptedService(FIRST_MANIFEST));
  assert.deepEqual([reader.status().graph?.mapped?.vectors, reader.status().graph?.newer], [1, 1]);
  // The word of the query is in neither document, so the word leg of a hybrid search is empty.
  for (const mode of ['semantic', 'hybrid'] as const) {
    for (const [scope, keys] of [[groupsOf('g'), ['new']], [{ kind: 'keys', keys: new Set(['new']) }, ['new']], [EVERYWHERE, ['new', 'old']], [groupsOf('h'), []]] as const) {
      const fromReader = await reader[mode]('bakery', scope, TEN, NEVER_ABORTED);
      const fromWriter = await writer[mode]('bakery', scope, TEN, NEVER_ABORTED);
      assert.deepEqual(fromWriter, fromReader, `${mode}: the writer's page is the reader's`);
      assert.deepEqual([fromReader.hits.map((hit) => hit.key).sort(), fromReader.pending, fromReader.partial, reader.unembedded(scope)], [[...keys], 0, false, 0]);
    }
  }
  // A chunk without a vector is the one difference of the two pages: the writer counts it, the reader says it apart.
  texts.answerWith('unread', null);
  index.put({ key: 'unread', digest: 'u', text: 'a cake that no step can embed', group: 'g' });
  const fromReader = await reader.hybrid('bakery', groupsOf('g'), TEN, NEVER_ABORTED);
  const fromWriter = await writer.hybrid('bakery', groupsOf('g'), TEN, NEVER_ABORTED);
  assert.deepEqual([fromReader.pending, reader.unembedded(groupsOf('g')), fromWriter.pending], [0, 1, 1]);
  assert.deepEqual(fromWriter.hits, fromReader.hits);
  index.close();
  readIndex.close();
}));

test('a page of a reader counts as pending the stored vectors that its ranking lacked: those beyond the bound of what is newer than the saved graph', () => withPlace(async (place) => {
  const { index, writer, texts } = writing(place, new ScriptedService(FIRST_MANIFEST), new Texts(), NEVER_DUE);
  putSentences(index, texts);
  await stepsToTheEnd(writer, WHOLE);
  writer.save();
  // More vectors than the bound are put into the adopted space after the save, as another connection puts them.
  const beyond = 25;
  const vectors = openVectors(index, FIRST_SPACE);
  const keys = Array.from({ length: TAIL_EXACT_VECTORS + beyond }, (_unused, number) => `put-${String(number).padStart(5, '0')}`);
  index.transaction(() => { for (const key of keys) index.put({ key, digest: 'p', text: `item ${key}`, group: Number(key.slice(4)) % 2 === 0 ? 'even' : 'odd' }); });
  for (let from = 0; from < keys.length; from += 1_000) {
    vectors.put(keys.slice(from, from + 1_000).map((key) => ({ chunk: { key, digest: 'p', start: 0, length: `item ${key}`.length }, vector: vectorOfItem(`item ${key}`) })));
  }
  index.put({ key: 'no-vector', digest: 'n', text: 'an item without a vector', group: 'even' });
  // The reader's service gives the text of an item the vector that was stored for it: the item is the nearest.
  const service = new ScriptedService(FIRST_MANIFEST);
  service.vectorOf = (text, manifest) => (text.startsWith('item put-') ? vectorOfItem(text) : wordsVector(text, manifest));
  const { index: readIndex, reader } = reading(place, service);
  assert.deepEqual(reader.status().graph, { mapped: writer.status().graph?.saved, unmapped: null, newer: keys.length, lacking: beyond });
  for (const mode of ['semantic', 'hybrid'] as const) {
    const page = await reader[mode]('item put-00007', EVERYWHERE, TEN, NEVER_ABORTED);
    assert.deepEqual([page.hits[0]?.key, page.pending, page.partial], ['put-00007', beyond, true]);
    // In a group the bound is of the group's vectors: half of them are newer than the file, fewer than the bound.
    const even = await reader[mode]('item put-04120', groupsOf('even'), TEN, NEVER_ABORTED);
    assert.deepEqual([even.hits[0]?.key, even.pending, even.partial], ['put-04120', 0, false]);
  }
  assert.deepEqual([reader.unembedded(EVERYWHERE), reader.unembedded(groupsOf('even')), reader.unembedded(groupsOf('odd'))], [1, 1, 0]);
  index.close();
  readIndex.close();
}));

test('a reader writes nothing: not a table, not a row, not a file', () => withPlace(async (place) => {
  const service = new ScriptedService(FIRST_MANIFEST);
  const index = openSearchIndex({ directory: place.index });
  const texts = new Texts();
  putSentences(index, texts);
  const witness = new DatabaseSync(join(place.index, DATABASE_FILE_NAME));
  const state = (): unknown => [
    witness.prepare('PRAGMA data_version').get()?.['data_version'],
    witness.prepare("SELECT name FROM sqlite_schema WHERE name LIKE 'vector%' ORDER BY name").all().map((row) => row['name']),
    readdirSync(join(place.index, '..')).sort(),
  ];
  const untouched = state();

  // Before any object has adopted a manifest there is nothing to rank in, and nothing is made.
  const early = reading(place, service);
  assert.deepEqual(early.reader.status(), { service: true, adopted: null, failure: null, chunks: SENTENCES.size, graph: null, hold: null });
  assert.deepEqual(await refusalOf(early.reader.semantic('planet', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'not-adopted', failure: null });
  assert.deepEqual(refusedWith(() => early.reader.unembedded(EVERYWHERE)), { kind: 'not-adopted', failure: null });
  const unserved = reading(place, null).reader;
  assert.deepEqual(await refusalOf(unserved.hybrid('planet', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'not-configured' });
  assert.deepEqual(refusedWith(() => unserved.unembedded(EVERYWHERE)), { kind: 'not-configured' });
  assert.deepEqual(state(), untouched);
  assert.deepEqual(service.queries, []);

  // An object of today's kind embeds; no graph is saved. The reader ranks the vectors exactly, up to its bound.
  const own = openSemanticSearch({ index, service, texts, dependencies: { clock: new ManualClock(START_TIME), graph: { clock: STOPPED } } });
  await stepsToTheEnd(own, WHOLE);
  const embedded = state();
  const page = await early.reader.semantic('which planet has two moons', EVERYWHERE, TEN, NEVER_ABORTED);
  assert.deepEqual(page, await own.semantic('which planet has two moons', EVERYWHERE, TEN, NEVER_ABORTED));
  assert.deepEqual(early.reader.status().graph, { mapped: null, unmapped: 'not-saved', newer: SENTENCES.size, lacking: 0 });
  assert.ok(SENTENCES.size < TAIL_EXACT_VECTORS);
  assert.deepEqual(state(), embedded);
  witness.close();
  index.close();
  early.index.close();
}));

test('a reader is bound to the manifest that the index adopted: it holds when the index adopts another or the service answers under another identity, and says why a service cannot be bound', () => withPlace(async (place) => {
  const service = new ScriptedService(FIRST_MANIFEST);
  const first = writing(place, service, new Texts(), NEVER_DUE);
  putSentences(first.index, first.texts);
  await stepsToTheEnd(first.writer, WHOLE);
  first.writer.save();

  // A service that cannot be bound to the adopted manifest: the status says why, and every search is refused with it.
  const unbindable: EmbeddingService = {
    current: () => Promise.reject(new Error('a reader asks for no manifest')),
    bound: (_manifest: EmbeddingManifest): BoundEmbedder => { throw new EmbeddingError({ kind: 'manifest', fault: 'not-the-declared' }); },
  };
  const refused = reading(place, unbindable);
  const failure = { kind: 'manifest', fault: 'not-the-declared' } as const;
  assert.deepEqual([refused.reader.status().adopted, refused.reader.status().failure, refused.reader.status().graph], [null, failure, null]);
  assert.deepEqual(await refusalOf(refused.reader.semantic('planet', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'not-adopted', failure });

  // The service answers under another identity than the adopted one: the reader holds, as every object does.
  const stamped = reading(place, service);
  assert.equal(stamped.reader.status().adopted?.space.id, FIRST_SPACE.id);
  service.serving = SECOND_MANIFEST;
  const hold = { kind: 'another-identity', stamp: 'other' } as const;
  assert.deepEqual(await refusalOf(stamped.reader.semantic('planet', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });
  assert.deepEqual(stamped.reader.status().hold, hold);
  assert.deepEqual(refusedWith(() => stamped.reader.unembedded(EVERYWHERE)), { kind: 'held', hold });
  assert.deepEqual(await refusalOf(stamped.reader.hybrid('planet', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });

  // The index adopts the other manifest through another writer: a reader bound to the first holds; a new one is
  // bound to the second, whose graph is not saved yet, and maps it once it is.
  const bound = reading(place, service);
  service.serving = FIRST_MANIFEST;
  assert.equal((await bound.reader.semantic('planet', EVERYWHERE, TEN, NEVER_ABORTED)).space, FIRST_SPACE.id);
  first.writer.close();
  service.serving = SECOND_MANIFEST;
  const second = writing(place, service, first.texts, NEVER_DUE);
  await second.writer.step(WHOLE, NEVER_ABORTED);
  const superseded = { kind: 'superseded', space: manifestId(SECOND_MANIFEST) } as const;
  assert.deepEqual(await refusalOf(bound.reader.semantic('planet', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold: superseded });
  assert.deepEqual(bound.reader.status().hold, superseded);
  const next = reading(place, service);
  assert.deepEqual([next.reader.status().adopted?.space.id, next.reader.status().graph?.mapped, next.reader.status().graph?.unmapped], [manifestId(SECOND_MANIFEST), null, 'not-saved']);
  await stepsToTheEnd(second.writer, WHOLE);
  assert.equal(second.writer.save()?.generation, 1);
  assert.deepEqual([next.reader.status().graph?.mapped?.vectors, next.reader.status().graph?.unmapped, savedGraphs(place).length], [SENTENCES.size, null, 1]);
  assert.deepEqual(await next.reader.hybrid('harbour station', EVERYWHERE, TEN, NEVER_ABORTED), await second.writer.hybrid('harbour station', EVERYWHERE, TEN, NEVER_ABORTED));
  assert.equal(openVectors(next.index, FIRST_SPACE).counts(EVERYWHERE).withVector, 0, 'the vectors of the space before are removed, as ever');

  next.reader.close();
  assert.deepEqual(await refusalOf(next.reader.semantic('planet', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'closed' });
  assert.deepEqual([refusedWith(() => next.reader.status()), refusedWith(() => next.reader.unembedded(EVERYWHERE))], [{ kind: 'closed' }, { kind: 'closed' }]);
  for (const opened of [first, second, refused, stamped, bound, next]) opened.index.close();
}));
