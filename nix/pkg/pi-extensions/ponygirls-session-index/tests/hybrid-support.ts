// What the tests of the mode `hybrid` share: fixture sessions indexed by a worker that has the scripted embedding
// service, a question as the question's process puts it, and its pages compared with the oracle's ranking.
import assert from 'node:assert/strict';
import { mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { LEG_WINDOW, nodeGraphFiles, type EmbeddingConfiguration } from '@ponygirls/pi-search';
import { groupOf } from '../src/keys.ts';
import type { Step } from '../src/indexer.ts';
import type { Filter, Ranked, RankedHit, Refused } from '../src/question.ts';
import { rank, type Meaning } from '../src/ranked.ts';
import type { SessionIndex } from '../src/session-index.ts';
import { clientOf, configurationOf, conversationParts, leaves, oracleRanking, scriptedService, type ScannedPart, type ScriptedService } from './meaning-support.ts';
import { FIRST_START, VOCABULARY, jointFilters, jointFixtures, keyOfPlace, type Fixture } from './recall-support.ts';
import { Corpus, NO_REDACTION, Random, holdingBench, user, withScratch, write, type Bench } from './support.ts';

export const ALL: Filter = { project: null, session: null, after: null, before: null };
export const PAGE = 4;
const DAY = 24 * 3600 * 1000;
export const NEVER = new AbortController().signal;

export interface Scene {
  readonly scratch: string; readonly corpus: Corpus; readonly files: Fixture[]; readonly service: ScriptedService; readonly configuration: EmbeddingConfiguration;
  readonly root: string; readonly bench: Bench; readonly meaning: Meaning;
  /** Called after each step of the scene's worker: a test puts its own in. */
  readonly hooks: { observe: (step: Step) => void };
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
      const hooks = { observe: (_step: Step): void => {} };
      const bench = holdingBench({ root, agentDirectory: corpus.agentDirectory, embedding: sources, observe: (step) => hooks.observe(step) });
      try {
        await bench.pass('everything');
        await body({ scratch, corpus, files, service, configuration, root, bench, hooks, meaning: { ...sources, root, files: nodeGraphFiles(), expired: NEVER, now: () => 0 } });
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

