import { join } from 'node:path';
import {
  LEG_WINDOW, SearchRefusal, SearchSettingsError, SemanticRefusal, VectorGraphUnavailable, embeddingService, nodeEmbeddingDependencies, nodeGraphFiles,
  nodeSearchSettingsDependencies, openSemanticReader, readSearchSettings, runs,
  type EmbeddingConfiguration, type EmbeddingService, type GraphFiles, type RankedHit as EngineHit, type SemanticReader, type SemanticRefusalReason,
} from '@ponygirls/pi-search';
import { EXCERPT_LEAD, excerptAt, fileOfKey, isOwn, refusalOf, sessionsOf, shown, staleView, stateOf, viewOf, type Asking } from './asked.ts';
import type { SessionFile } from './catalogue.ts';
import { GRAPH_DIRECTORY, failureWords, holdWords, settingsWords } from './embedding.ts';
import { groupOf } from './keys.ts';
import { EXCERPT_CHARACTERS, RANKING_MODE, type Question, type Ranked, type RankedHit, type Refused } from './question.ts';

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
export function nodeMeaning(agentDirectory: string, root: string, expired: AbortSignal): Meaning {
  const settings = nodeSearchSettingsDependencies();
  return {
    configured: async () => (await readSearchSettings(agentDirectory, settings)).embedding,
    service: (configuration) => embeddingService(configuration, nodeEmbeddingDependencies()),
    root, files: nodeGraphFiles(), expired, now: () => Date.now(),
  };
}

const SEPARATOR = ':';
const FIRST = 0;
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
    // What the worker recorded of the embedding: no question counts the passages without a vector.
    const recorded = index.catalogue.embedding();
    const embedding = { complete: recorded.complete, unembedded: recorded.unembedded, countedAgo: recorded.countedAt === null ? null : Math.max(0, meaning.now() - recorded.countedAt) };
    const model = status.adopted.manifest.space.model;
    const files = new Map(eligible.map((file) => [groupOf(file.id), file]));
    // A filter that names no session is answered as the other modes answer it, and nothing is sent anywhere.
    if (files.size === 0) {
      const stale = staleView(question, []);
      return stale ?? { kind: 'ranked', hits: [], sessions: 0, passages: 0, window: LEG_WINDOW, ownAmong: false, view: viewOf([]), notRanked: 0, embedding, model, state };
    }
    const page = await reader.hybrid(question.query, { kind: 'groups', groups: new Set(files.keys()) }, { limit: LEG_WINDOW, offset: FIRST }, meaning.expired);
    const sessions = sessionsRanked(page.hits, files);
    if (question.offset > FIRST && question.offset >= sessions.length) {
      return { kind: 'refused', reason: `the ranking holds ${sessions.length} ${sessions.length === 1 ? 'session' : 'sessions'}, those of its best ${page.ranked} passages, and it ranks ${LEG_WINDOW} passages at most: there is no page at offset ${question.offset}` };
    }
    const before = sessions.slice(FIRST, question.offset).map(({ file }) => file.id);
    const stale = staleView(question, before);
    if (stale !== null) return stale;
    const shownOnPage = sessions.slice(question.offset, question.offset + question.limit);
    const words = runs(question.query).map((word) => word.toLowerCase());
    const hits = shownOnPage.map(({ file, best, passages }): RankedHit => {
      const read = index.read(best.key);
      if (read === null) return { session: shown(asking, file), place: best.key, kind: null, excerpt: null, passages };
      // The first of the query's words in the passage, or the passage's beginning where it holds none.
      const lowered = read.text.slice(best.start, best.start + best.length).toLowerCase();
      const found = words.map((word) => lowered.indexOf(word)).filter((position) => position >= 0);
      const at = best.start + (found.length === 0 ? 0 : Math.min(...found));
      return { session: shown(asking, file), place: [best.key, at].join(SEPARATOR), kind: read.kind, excerpt: excerptAt(read.text, at, EXCERPT_CHARACTERS, found.length === 0 ? 0 : EXCERPT_LEAD, false), passages };
    });
    return {
      kind: 'ranked', hits, sessions: sessions.length, passages: page.ranked, window: LEG_WINDOW, ownAmong: sessions.some(({ file }) => isOwn(asking, file)),
      view: viewOf([...before, ...shownOnPage.map(({ file }) => file.id)]), notRanked: page.pending, embedding, model, state,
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
