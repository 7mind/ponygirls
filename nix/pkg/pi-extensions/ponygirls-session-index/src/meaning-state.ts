import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { SearchSettingsError, VectorGraphUnavailable, openSearchIndex, openSemanticReader, type EmbeddingConfiguration, type SavedGraph, type UnusableGraphFile } from '@ponygirls/pi-search';
import { readCatalogue, type EmbeddingState } from './catalogue.ts';
import { GRAPH_DIRECTORY, settingsWords } from './embedding.ts';
import { nodeMeaning, type Meaning } from './ranked.ts';
import { INDEX_DIRECTORIES } from './session-index.ts';

// How far the search by meaning of an index is, as data for whoever shows it. It is read from the search
// settings, the catalogue, the conversation index and the saved graph: where there is no index nothing is
// opened, and the embedding service is not asked.

export interface MeaningState {
  /** Whether the account's search settings name an embedding service; null where they cannot be read. */
  readonly service: boolean | null;
  /** Why no state of the vectors is given although a service may be configured, in words: the settings cannot
   *  be read, the addon of the graph cannot be loaded, or the service cannot be asked as the model that the index
   *  adopted. null otherwise. */
  readonly unavailable: string | null;
  /** The model that the index adopted last, as the embedding service named it, and when; null where it adopted
   *  none, and where no service is configured: without one the vectors are not looked at. */
  readonly model: { readonly name: string; readonly revision: string; readonly dimensions: number; readonly adoptedAt: number } | null;
  /** The passages (chunks) of the conversation index, and how many of them have a vector of that model, counted
   *  now: the count reads every chunk. `withVector` is null where no model is adopted or looked at. */
  readonly chunks: number;
  readonly withVector: number | null;
  /** The graph that the worker saved last and a question maps; null where the index has adopted no model.
   *  `saved`: null where none is saved or the saved one cannot be used (`unusable` says which). `newer`: the
   *  vectors that the saved graph does not hold, which a question ranks one by one; `lacking`: those of them
   *  beyond what a question ranks so, which a ranking under scope `all` is made without. */
  readonly graph: { readonly saved: SavedGraph | null; readonly unusable: 'not-saved' | UnusableGraphFile | null; readonly newer: number; readonly lacking: number } | null;
  /** What the worker recorded under its lease: whether the embedding is complete, its last count of the passages
   *  without a vector and when, and what its embedding failed at last. */
  readonly recorded: EmbeddingState;
}

/** The state of the search by meaning of the index under `root`, or null where there is no index there: no
 *  catalogue, or no conversation index. It opens the catalogue for reading only, and the conversation index as
 *  a question does: the engine's opening adds its own tables to an index that lacks them and empties an index of
 *  other versions. */
export async function meaningState(root: string, sources: Pick<Meaning, 'configured' | 'service' | 'files'>): Promise<MeaningState | null> {
  const directory = join(root, INDEX_DIRECTORIES.conversation);
  // Opening an index makes its directory: one that is not there is not opened.
  if (!existsSync(directory)) return null;
  let configuration: EmbeddingConfiguration | null;
  let unreadable: string | null = null;
  try {
    configuration = await sources.configured();
  } catch (error) {
    if (!(error instanceof SearchSettingsError)) throw error;
    configuration = null;
    unreadable = settingsWords(error);
  }
  const catalogue = readCatalogue(root);
  if (catalogue === null) return null;
  let recorded: EmbeddingState;
  try { recorded = catalogue.embedding(); } finally { catalogue.close(); }
  const conversation = openSearchIndex({ directory });
  try {
    const none = { model: null, chunks: conversation.counts().chunks, withVector: null, graph: null, recorded };
    if (unreadable !== null) return { ...none, service: null, unavailable: unreadable };
    if (configuration === null) return { ...none, service: false, unavailable: null };
    let reader;
    try {
      reader = openSemanticReader({ index: conversation, service: sources.service(configuration), graphDirectory: join(root, GRAPH_DIRECTORY), dependencies: { files: sources.files } });
    } catch (error) {
      if (!(error instanceof VectorGraphUnavailable)) throw error;
      return { ...none, service: true, unavailable: 'the addon of the vector graph cannot be loaded' };
    }
    try {
      const status = reader.status();
      if (status.adopted === null) return { ...none, service: true, unavailable: status.failure === null ? null : `the configured embedding service cannot be asked as the model that the index adopted (${status.failure.kind})` };
      const { space } = status.adopted.manifest;
      return {
        service: true, unavailable: null, model: { name: space.model, revision: space.revision, dimensions: space.dimensions, adoptedAt: status.adopted.adoptedAt },
        chunks: status.chunks, withVector: status.chunks - reader.unembedded({ kind: 'all' }), recorded,
        graph: status.graph === null ? null : { saved: status.graph.mapped, unusable: status.graph.unmapped, newer: status.graph.newer, lacking: status.graph.lacking },
      };
    } finally {
      reader.close();
    }
  } finally {
    conversation.close();
  }
}

/** What a reading of the state is started with, in a process of its own (`meaning-thread.ts`): the index's
 *  directory, and the agent directory whose search settings name the embedding service. */
export interface MeaningAsked { readonly root: string; readonly agentDirectory: string }

/** The module that reads the state in a thread of a process of its own: what `inProcess` of `asking.ts` takes. */
export const MEANING_THREAD = new URL('./meaning-thread.ts', import.meta.url);

/** The state as a Node process reads it: the count of the passages with a vector reads every chunk, so it runs
 *  where a pane's reading of the index runs, and not in a session's process. */
export function readMeaning(asked: MeaningAsked): Promise<MeaningState | null> {
  return meaningState(asked.root, nodeMeaning(asked.agentDirectory, asked.root, new AbortController().signal, () => Date.now()));
}
