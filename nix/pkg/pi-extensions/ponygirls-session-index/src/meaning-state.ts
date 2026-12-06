import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { SearchSettingsError, VectorGraphUnavailable, openSemanticReader, type EmbeddingConfiguration, type SavedGraph, type UnusableGraphFile } from '@ponygirls/pi-search';
import { CATALOGUE_FILE_NAME, type EmbeddingState } from './catalogue.ts';
import { GRAPH_DIRECTORY, settingsWords } from './embedding.ts';
import type { Meaning } from './ranked.ts';
import type { Redaction } from './redaction.ts';
import { INDEX_DIRECTORIES, openSessionIndex } from './session-index.ts';

// How far the search by meaning of an index is, as data for whoever shows it. It is read from the search
// settings, the catalogue, the conversation index and the saved graph: nothing is made, and the embedding
// service is not asked.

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

/** The state of the search by meaning of the index under `root`, or null where there is no index there. */
export async function meaningState(root: string, redaction: Redaction, sources: Pick<Meaning, 'configured' | 'service' | 'files'>): Promise<MeaningState | null> {
  // Opening an index makes what is missing of it: an index that is not all there is not opened.
  if (![CATALOGUE_FILE_NAME, INDEX_DIRECTORIES.conversation, INDEX_DIRECTORIES.activity].every((name) => existsSync(join(root, name)))) return null;
  let configuration: EmbeddingConfiguration | null;
  let unreadable: string | null = null;
  try {
    configuration = await sources.configured();
  } catch (error) {
    if (!(error instanceof SearchSettingsError)) throw error;
    configuration = null;
    unreadable = settingsWords(error);
  }
  const index = openSessionIndex(root, redaction);
  try {
    const recorded = index.catalogue.embedding();
    const none = { model: null, chunks: index.conversation.counts().chunks, withVector: null, graph: null, recorded };
    if (unreadable !== null) return { ...none, service: null, unavailable: unreadable };
    if (configuration === null) return { ...none, service: false, unavailable: null };
    let reader;
    try {
      reader = openSemanticReader({ index: index.conversation, service: sources.service(configuration), graphDirectory: join(root, GRAPH_DIRECTORY), dependencies: { files: sources.files } });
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
    index.close();
  }
}
