// The mode `hybrid` against an oracle: the ranking that a plain scan of the session files gives by the scripted
// vectors and by words. Every filter alone and joined, the pages, one hit a session; and the same answers of
// `words` and `literal` before and after the conversation is embedded.
import assert from 'node:assert/strict';
import { mkdirSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { LEG_WINDOW, SMALL_SCOPE_VECTORS, nodeGraphFiles, type EmbeddingConfiguration } from '@ponygirls/pi-search';
import { answerText } from '../src/answer-text.ts';
import { find } from '../src/asked.ts';
import { groupOf } from '../src/keys.ts';
import { meaningState } from '../src/meaning-state.ts';
import type { Filter, Ranked, RankedHit, Refused } from '../src/question.ts';
import { rank, type Meaning } from '../src/ranked.ts';
import type { SessionIndex } from '../src/session-index.ts';
import { clientOf, configurationOf, conversationParts, leaves, oracleRanking, scriptedService, type ScannedPart, type ScriptedService } from './meaning-support.ts';
import { FIRST_START, VOCABULARY, jointFilters, jointFixtures, keyOfPlace, type Fixture } from './recall-support.ts';
import { Corpus, NO_REDACTION, Random, holdingBench, user, withScratch, write, type Bench } from './support.ts';

const ALL: Filter = { project: null, session: null, after: null, before: null };
const PAGE = 4;
const DAY = 24 * 3600 * 1000;
const NEVER = new AbortController().signal;
const UNBOUNDED = { over: () => false };
/** Queries of words that passages hold, of words that mean what passages hold and stand in none, and of both. */
const QUERIES = ['alpha bravo', 'the apex of applause', 'golf', 'fairway and lodging', 'charlie delta echo', 'yankee', 'estuary bravo', 'alpha zz'];

export interface Scene {
  readonly scratch: string; readonly corpus: Corpus; readonly files: Fixture[]; readonly service: ScriptedService; readonly configuration: EmbeddingConfiguration;
  readonly root: string; readonly bench: Bench; readonly meaning: Meaning;
}

/** Sessions of one more project, with more conversation parts than a ranking holds. */
function largeSessions(corpus: Corpus, scratch: string, sessions: number, parts: number, seed: number): Fixture[] {
  const random = new Random(seed);
  const project = join(scratch, 'project-four');
  mkdirSync(project, { recursive: true });
  return Array.from({ length: sessions }, (_unused, at) => {
    const session = `large-${at}`;
    const started = FIRST_START + (40 + at) * DAY;
    const path = corpus.mainPath('--p4--', session);
    write(path, [
      { type: 'session', version: 3, id: session, timestamp: new Date(started).toISOString(), cwd: project },
      ...Array.from({ length: parts }, (_also, entry) => user(entry + 1, Array.from({ length: 2 + random.below(4) }, () => VOCABULARY[random.below(VOCABULARY.length)]!).join(' '))),
    ]);
    return { path, origin: 'main' as const, session, project, governing: null, started, lastEntry: started, name: null };
  });
}

/** The joint fixtures and the large sessions, indexed by a worker that has the scripted service; not embedded yet. */
export async function withScene(body: (scene: Scene) => Promise<void>): Promise<void> {
  await withScratch(async (scratch) => {
    const service = await scriptedService();
    try {
      const corpus = new Corpus(scratch);
      const files = [...jointFixtures(corpus, scratch, 71).files, ...largeSessions(corpus, scratch, 3, 30, 5)];
      const configuration = configurationOf(service, scratch);
      const root = join(scratch, 'index');
      const sources = { configured: () => Promise.resolve(configuration), service: clientOf };
      const bench = holdingBench({ root, agentDirectory: corpus.agentDirectory, embedding: sources });
      try {
        await bench.pass('everything');
        await body({ scratch, corpus, files, service, configuration, root, bench, meaning: { ...sources, root, files: nodeGraphFiles(), expired: NEVER, now: () => 0 } });
      } finally {
        bench.close();
      }
    } finally {
      await service.close();
    }
  });
}

export const ranked = (scene: Pick<Scene, 'bench' | 'corpus' | 'meaning'>, query: string, filter: Filter, page: { limit: number; offset: number; view: string | null }): Promise<Ranked | Refused> =>
  rank({ index: scene.bench.index, redaction: NO_REDACTION, own: null }, { kind: 'rank', query, agentDirectory: scene.corpus.agentDirectory, filter, ...page, setting: 'everything', ownFile: null }, scene.meaning);

/** Every page of a ranking, each asked with the view that the page before it gave. */
async function pages(scene: Scene, query: string, filter: Filter): Promise<{ hits: RankedHit[]; answers: Ranked[] }> {
  const hits: RankedHit[] = [];
  const answers: Ranked[] = [];
  let view: string | null = null;
  for (let offset = 0; ; offset += PAGE) {
    const answer = await ranked(scene, query, filter, { limit: PAGE, offset, view });
    assert.equal(answer.kind, 'ranked', answer.kind === 'refused' ? answer.reason : '');
    if (answer.kind !== 'ranked') break;
    view = answer.view;
    answers.push(answer);
    hits.push(...answer.hits);
    assert.ok(answer.hits.length === PAGE || offset + answer.hits.length === answer.sessions, 'a page is full, or the last');
    if (offset + answer.hits.length >= answer.sessions) break;
    assert.ok(offset < LEG_WINDOW);
  }
  return { hits, answers };
}

/** The order of the word leg, which the oracle takes from the engine: the parts that hold every word are the
 *  scan's, and the engine names exactly those, as far as its window goes. */
export function wordOrderOf(index: SessionIndex, files: readonly Fixture[], filter: Filter, query: string): (holding: ReadonlySet<string>) => readonly string[] {
  return (holding) => {
    const groups = new Set(files.filter((file) => leaves(filter, file)).map((file) => groupOf(index.catalogue.fileAt(file.path)!.id)));
    if (groups.size === 0 || holding.size === 0) return [];
    const order = index.conversation.words(query, { kind: 'groups', groups }, { limit: LEG_WINDOW, offset: 0 }).hits.map((hit) => hit.key);
    assert.equal(order.length, Math.min(holding.size, LEG_WINDOW), `"${query}": the word leg is as long as the scan says`);
    for (const key of order) assert.ok(holding.has(key), `"${query}": the word leg names a part that holds every word`);
    return order;
  };
}

/** One question on every page against the oracle. */
export async function againstOracle(scene: Scene, parts: readonly ScannedPart[], query: string, filter: Filter, label: string, hasVector: (part: ScannedPart) => boolean): Promise<{ expected: ReturnType<typeof oracleRanking>; answers: Ranked[] }> {
  const { index } = scene.bench;
  const expected = oracleRanking(parts, scene.files, filter, query, scene.service.revision, hasVector, wordOrderOf(index, scene.files, filter, query));
  const { hits, answers } = await pages(scene, query, filter);
  const textOf = new Map(parts.map((part) => [part.key, part.text]));
  assert.deepEqual(hits.map((hit) => keyOfPlace(hit.place)), expected.sessions.map((session) => session.key), `${label}: the sessions in the ranking's order, each at its best passage`);
  assert.deepEqual(hits.map((hit) => index.catalogue.fileAt(expected.sessions.find((session) => session.key === keyOfPlace(hit.place))!.path)!.session), hits.map((hit) => hit.session.session), `${label}: each hit names the session of its file`);
  assert.equal(new Set(hits.map((hit) => keyOfPlace(hit.place).split(':')[0])).size, hits.length, `${label}: no session file twice`);
  assert.deepEqual(hits.map((hit) => hit.passages), expected.sessions.map((session) => session.passages), `${label}: how many ranked passages each session has`);
  for (const hit of hits) assert.equal(hit.excerpt, textOf.get(keyOfPlace(hit.place)), `${label}: the excerpt is the passage's text`);
  for (const answer of answers) {
    assert.deepEqual({ sessions: answer.sessions, passages: answer.passages, window: answer.window, notRanked: answer.notRanked }, { sessions: expected.sessions.length, passages: expected.passages, window: LEG_WINDOW, notRanked: 0 }, label);
  }
  return { expected, answers };
}

test('hybrid under every filter alone and joined gives the sessions of the oracle\'s ranking, in its order, one hit a session, on pages that follow one another; words and literal answer as before the conversation was embedded', async () => {
  await withScene(async (scene) => {
    const { bench, files, service } = scene;
    const filters = jointFilters(files);
    const asking = { index: bench.index, redaction: NO_REDACTION, own: null };
    const landed = (): string[] => (['words', 'literal'] as const).flatMap((mode) => ['alpha bravo', 'golf hotel', 'zulu', 'nowhere'].flatMap((query) => filters.slice(0, 8).map(({ filter }) =>
      answerText({ kind: 'answered', answer: find(asking, { kind: 'find', query, mode, filter, limit: 5, offset: 0, view: null, setting: 'everything', ownFile: null }, UNBOUNDED) }, 0, 4_000))));
    const before = landed();
    assert.ok(before.some((text) => /\d+ sessions match/.test(text)));

    const steps = await bench.embed();
    const parts = conversationParts(bench.index, files, NO_REDACTION);
    assert.ok(parts.length > LEG_WINDOW && parts.length < SMALL_SCOPE_VECTORS && steps > parts.length / 16);
    assert.deepEqual([...service.documents()].sort(), parts.map((part) => part.text).sort(), 'the worker embedded every part of the conversation, each once, and no other text');
    assert.deepEqual(bench.index.catalogue.embedding(), { complete: true, unembedded: 0, countedAt: 1_000_000, failure: null });
    assert.deepEqual(landed(), before, 'words and literal give the same text as before');

    const asked = service.asked.length;
    let questions = 0;
    const seen = { cutAtTheWindow: 0, bothLegs: 0, meaningOnly: 0, nothingInScope: 0, severalPages: 0 };
    for (const query of QUERIES) {
      for (const { name, filter } of filters) {
        const queries = service.queries().length;
        const { expected, answers } = await againstOracle(scene, parts, query, filter, `"${query}", ${name}`, () => true);
        questions += answers.length;
        const inScope = files.some((file) => leaves(filter, file));
        assert.equal(service.queries().length - queries, inScope ? answers.length : 0, 'one request a question, and none for a filter that leaves no session');
        if (!inScope) seen.nothingInScope += 1;
        if (expected.passages === LEG_WINDOW) seen.cutAtTheWindow += 1;
        if (expected.wordMatches > 0 && expected.passages > expected.wordMatches) seen.bothLegs += 1;
        if (expected.wordMatches === 0 && expected.sessions.length > 0) seen.meaningOnly += 1;
        if (answers.length > 1) seen.severalPages += 1;
        for (const answer of answers) assert.deepEqual(answer.embedding, { complete: true, unembedded: 0, countedAgo: 0 });
      }
    }
    assert.ok(seen.cutAtTheWindow > 5 && seen.bothLegs > 50 && seen.meaningOnly > 50 && seen.nothingInScope > 10 && seen.severalPages > 50, JSON.stringify(seen));
    assert.deepEqual(service.asked.slice(asked).map((made) => made.kind), new Array(questions - seen.nothingInScope).fill('query'), 'a question asks the service for its query and for nothing else');

    // A session whose best passage is by meaning alone stands before one that only holds a word: the two legs are joined.
    const meant = await ranked(scene, 'fairway and lodging', ALL, { limit: 3, offset: 0, view: null });
    assert.ok(meant.kind === 'ranked' && meant.hits.every((hit) => /golf|hotel/.test(hit.excerpt!)), 'a question in other words than the passages finds what they mean');

    // The pages: a page after the first needs the view of the page before, and a page beyond the ranking is refused as such.
    const first = await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: 0, view: null });
    assert.ok(first.kind === 'ranked' && first.sessions > PAGE);
    assert.match(((await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: PAGE, view: null })) as Refused).reason, /a page after the first needs the view/);
    assert.match(((await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: PAGE, view: 'no-such-view' })) as Refused).reason, /this page would repeat or skip sessions/);
    assert.equal(((await ranked(scene, 'alpha bravo', ALL, { limit: PAGE, offset: first.sessions, view: first.view })) as Refused).reason,
      `the ranking holds ${first.sessions} sessions, those of its best ${LEG_WINDOW} passages, and it ranks ${LEG_WINDOW} passages at most: there is no page at offset ${first.sessions}`);
    assert.match(answerText({ kind: 'answered', answer: first }, 0, 4_000), new RegExp(`The next page: offset ${PAGE} with view "${first.view}"\\.$`));

    // What a query is refused for, before it is sent anywhere.
    const queries = service.queries().length;
    assert.equal(((await ranked(scene, '?!', ALL, { limit: PAGE, offset: 0, view: null })) as Refused).reason, 'the query has no word: a word is a run of letters or digits');
    assert.equal(service.queries().length, queries);

    // The state as a pane reads it: no request, and nothing made.
    const state = await meaningState(scene.root, NO_REDACTION, scene.meaning);
    assert.ok(state !== null && state.graph !== null && state.graph.saved !== null);
    assert.deepEqual({ ...state, model: { ...state.model, adoptedAt: 0 }, graph: { ...state.graph, saved: { ...state.graph.saved, bytes: 0, frontier: 0 } } },
      { service: true, unavailable: null, model: { name: 'scripted/model', revision: 'r1', dimensions: 256, adoptedAt: 0 }, chunks: parts.length, withVector: parts.length,
        graph: { saved: { generation: 1, vectors: parts.length, bytes: 0, frontier: 0 }, unusable: null, newer: 0, lacking: 0 }, recorded: { complete: true, unembedded: 0, countedAt: 1_000_000, failure: null } });
    assert.equal(service.queries().length, queries);
    assert.equal(await meaningState(join(scene.scratch, 'no-index-here'), NO_REDACTION, scene.meaning), null, 'no index: nothing is made');
  });
});
