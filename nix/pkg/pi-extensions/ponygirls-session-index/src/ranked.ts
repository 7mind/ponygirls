import { join } from 'node:path';
import {
  LEG_WINDOW, SearchRefusal, SearchSettingsError, SemanticRefusal, VectorGraphUnavailable, embeddingService, nodeEmbeddingDependencies, nodeGraphFiles,
  nodeSearchSettingsDependencies, openSemanticReader, readSearchSettings, runs,
  type EmbeddingConfiguration, type EmbeddingService, type GraphFiles, type RankedHit as EngineHit, type RankedPage, type SemanticReader, type SemanticRefusalReason,
} from '@ponygirls/pi-search';
import { EXCERPT_LEAD, excerptAt, fileOfKey, isOwn, refusalOf, sessionsOf, shown, staleView, stateOf, viewOf, type Asking } from './asked.ts';
import type { SessionFile } from './catalogue.ts';
import { GRAPH_DIRECTORY, failureWords, holdWords, settingsWords } from './embedding.ts';
import { groupOf } from './keys.ts';
import { EXCERPT_CHARACTERS, RANKING_MODE, type Question, type Ranked, type RankedHit, type Refused } from './question.ts';
import type { SessionIndex } from './session-index.ts';

// The mode `hybrid` of `find`: the engine's hybrid search over the conversation index, narrowed to the groups of
// the sessions that the filters leave, from a reader that maps the graph the worker saved. It makes one request,
// the query's, and is answered as a ranking or refused: never in another mode.

/** What a ranking needs beside the open index. */
export interface Meaning {
  /** The embedding service that the account's search settings name now, null where they name none; it rejects
   *  with `SearchSettingsError` where the settings cannot be read. */
  readonly configured: () => Promise<EmbeddingConfiguration | null>;
  /** The engine's client of a configuration. */
  readonly service: (configuration: EmbeddingConfiguration) => EmbeddingService;
  /** The index's root: the conversation's saved graph is in its `GRAPH_DIRECTORY`. */
  readonly root: string;
  readonly files: GraphFiles;
  /** Aborted when the time is over in which the embedding service may answer the query. */
  readonly expired: AbortSignal;
  /** Milliseconds since the epoch: the age of the worker's last count is told by it. */
  readonly now: () => number;
}

/** What a ranking needs of a Node process: the search settings of `agentDirectory`, the engine's client, the
 *  files of the graph under `root`. The settings are read when asked for, and nothing is asked of the service. */
export function nodeMeaning(agentDirectory: string, root: string, expired: AbortSignal, now: () => number): Meaning {
  const settings = nodeSearchSettingsDependencies();
  return {
    configured: async () => (await readSearchSettings(agentDirectory, settings)).embedding,
    service: (configuration) => embeddingService(configuration, nodeEmbeddingDependencies()),
    root, files: nodeGraphFiles(), expired, now,
  };
}

const SEPARATOR = ':';
const FIRST = 0;
const BLANK = /^\p{White_Space}*$/u;
const unavailable = (why: string): Refused => ({ kind: 'refused', reason: `mode "${RANKING_MODE}" is not available: ${why}; modes "words" and "literal" need no embedding service` });
const notYet = (why: string): Refused => ({ kind: 'refused', reason: `mode "${RANKING_MODE}" has nothing to rank with yet: ${why}; modes "words" and "literal" answer meanwhile` });
const notRanked = (why: string): Refused => ({ kind: 'refused', reason: `${why}: nothing was ranked, and mode "${RANKING_MODE}" is not answered in another mode` });

/** Why the engine refused, in the tool's words; null for a refusal that this code must not cause. */
function refusedWords(reason: SemanticRefusalReason): Refused | null {
  switch (reason.kind) {
    case 'cancelled': return notRanked('the embedding service did not answer the query within the time a question has for it');
    case 'embedding-failed': return notRanked(`the query could not be embedded: ${failureWords(reason.failure)}`);
    case 'held': return notRanked(`the query could not be embedded: ${holdWords(reason.hold)}`);
    case 'not-adopted': return notYet('nothing of the conversation is embedded so far');
    case 'words-refused': return { kind: 'refused', reason: refusalOf(new SearchRefusal(reason.refusal)) };
    case 'query-too-long': return { kind: 'refused', reason: `the query is longer than ${reason.limit} characters` };
    case 'blank-query': return { kind: 'refused', reason: 'the query has no word: a word is a run of letters or digits' };
    default: return null;
  }
}

const REGEXP_SPECIAL = /[.*+?^${}()|[\]\\]/g;

/** Where the first of `words` stands in `passage`, in the passage's own UTF-16 units, whatever the case of
 *  either; null where it holds none. The passage is searched as it is written: a lowered copy can be longer than
 *  its text, and a place found in one is no place of the other. */
function firstWordIn(passage: string, words: readonly string[]): number | null {
  let first: number | null = null;
  for (const word of words) {
    const found = new RegExp(word.replace(REGEXP_SPECIAL, '\\$&'), 'iu').exec(passage);
    if (found !== null && (first === null || found.index < first)) first = found.index;
  }
  return first;
}

/** The page of a question that no session is left for: nothing is ranked. The query is refused as the engine's
 *  hybrid search refuses one, without a request. */
function unranked(index: SessionIndex, query: string): Pick<RankedPage, 'hits' | 'ranked' | 'pending'> {
  if (BLANK.test(query)) throw new SemanticRefusal({ kind: 'blank-query' });
  try {
    index.conversation.wordKeys(query, { kind: 'groups', groups: new Set() });
  } catch (error) {
    if (!(error instanceof SearchRefusal)) throw error;
    throw new SemanticRefusal({ kind: 'words-refused', refusal: error.reason });
  }
  return { hits: [], ranked: 0, pending: 0 };
}

/** The sessions of a ranking of passages, each once, at its first passage, with how many passages are its own. */
function sessionsRanked(hits: readonly EngineHit[], files: ReadonlyMap<string, SessionFile>): Array<{ readonly file: SessionFile; readonly best: EngineHit; passages: number }> {
  const placed = new Map<string, { readonly file: SessionFile; readonly best: EngineHit; passages: number }>();
  for (const hit of hits) {
    const group = fileOfKey(hit.key);
    const held = placed.get(group);
    if (held !== undefined) { held.passages += 1; continue; }
    const file = files.get(group);
    if (file === undefined) throw new Error('the engine ranked a passage of a session that the question was not narrowed to');
    placed.set(group, { file, best: hit, passages: 1 });
  }
  return [...placed.values()];
}

/** One hit a session: the sessions of the engine's best passages of the conversation, by meaning and by words
 *  together, in the ranking's order, each at its best passage. The reads keep the order of `find`: how far the
 *  index is, then the session files, then the index; the engine reads its page in one state of the index. */
export async function rank(asking: Asking, question: Extract<Question, { kind: 'rank' }>, meaning: Meaning): Promise<Ranked | Refused> {
  const { index } = asking;
  const state = stateOf(index, question.setting);
  const eligible = sessionsOf(index, question.filter);
  let configuration: EmbeddingConfiguration | null;
  try {
    configuration = await meaning.configured();
  } catch (error) {
    if (!(error instanceof SearchSettingsError)) throw error;
    return unavailable(settingsWords(error));
  }
  if (configuration === null) return unavailable('no embedding service is configured in this account\'s search settings');
  let reader: SemanticReader;
  try {
    reader = openSemanticReader({ index: index.conversation, service: meaning.service(configuration), graphDirectory: join(meaning.root, GRAPH_DIRECTORY), dependencies: { files: meaning.files } });
  } catch (error) {
    if (!(error instanceof VectorGraphUnavailable)) throw error;
    return unavailable('the addon of the vector graph cannot be loaded');
  }
  try {
    const status = reader.status();
    if (status.adopted === null) {
      return status.failure === null ? notYet('nothing of the conversation is embedded so far')
        : unavailable(`the configured embedding service cannot be asked as the model that the index was embedded with (${status.failure.kind})`);
    }
    if (status.graph === null || status.graph.mapped === null) {
      return notYet(status.graph === null || status.graph.unmapped === null || status.graph.unmapped === 'not-saved' ? 'no graph of the vectors is saved yet' : `the saved graph of the vectors cannot be used (${status.graph.unmapped})`);
    }
    // A ranking holds no more sessions than passages: a page at or beyond the window is none of any ranking, and
    // is refused before anything is asked of the service.
    if (question.offset >= LEG_WINDOW) return { kind: 'refused', reason: `a ranking holds ${LEG_WINDOW} passages at most, and no more sessions than passages: there is no page at offset ${question.offset}` };
    const model = status.adopted.manifest.space.model;
    const files = new Map(eligible.map((file) => [groupOf(file.id), file]));
    // What the worker recorded of the embedding, read before the index is ranked and again after it: no question
    // counts the passages without a vector.
    const before = index.catalogue.embedding();
    // A filter that leaves no session ranks nothing, and nothing is sent anywhere: the query is still refused
    // for what the engine refuses it for.
    const page = files.size === 0 ? unranked(index, question.query)
      : await reader.hybrid(question.query, { kind: 'groups', groups: new Set(files.keys()) }, { limit: LEG_WINDOW, offset: FIRST }, meaning.expired);
    const after = index.catalogue.embedding();
    // The worker writes "not complete" before it puts text. So the state that was ranked, which is one between
    // the two readings, lacked no vector only where both say "complete" and no such write came between them.
    const embedding = { complete: before.complete && after.complete && before.changes === after.changes, unembedded: after.unembedded, countedAgo: after.countedAt === null ? null : Math.max(0, meaning.now() - after.countedAt) };
    const sessions = sessionsRanked(page.hits, files);
    if (question.offset > FIRST && question.offset >= sessions.length) {
      return { kind: 'refused', reason: `the ranking holds ${sessions.length} ${sessions.length === 1 ? 'session' : 'sessions'}, those of its best ${page.ranked} passages, and it ranks ${LEG_WINDOW} passages at most: there is no page at offset ${question.offset}` };
    }
    const earlier = sessions.slice(FIRST, question.offset).map(({ file }) => file.id);
    const stale = staleView(question, earlier);
    if (stale !== null) return stale;
    const shownOnPage = sessions.slice(question.offset, question.offset + question.limit);
    const words = runs(question.query);
    const hits = shownOnPage.map(({ file, best, passages }): RankedHit => {
      const read = index.read(best.key);
      if (read === null) return { session: shown(asking, file), place: best.key, kind: null, excerpt: null, passages };
      // The first of the query's words in the passage, found in the text as it is written, or the passage's
      // beginning where it holds none: the place is always one of the passage that was ranked.
      const found = firstWordIn(read.text.slice(best.start, best.start + best.length), words);
      const at = best.start + (found ?? 0);
      return { session: shown(asking, file), place: [best.key, at].join(SEPARATOR), kind: read.kind, excerpt: excerptAt(read.text, at, EXCERPT_CHARACTERS, found === null ? 0 : EXCERPT_LEAD, false), passages };
    });
    return {
      kind: 'ranked', hits, sessions: sessions.length, passages: page.ranked, window: LEG_WINDOW, ownAmong: sessions.some(({ file }) => isOwn(asking, file)),
      view: viewOf([...earlier, ...shownOnPage.map(({ file }) => file.id)]), notRanked: page.pending, embedding, model, state,
    };
  } catch (error) {
    if (!(error instanceof SemanticRefusal)) throw error;
    const refused = refusedWords(error.reason);
    if (refused === null) throw error;
    return refused;
  } finally {
    reader.close();
  }
}
