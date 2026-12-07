import { existsSync, readdirSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { SearchSettingsError, VectorGraphUnavailable, openSearchIndex, openSemanticReader, type EmbeddingConfiguration, type GraphFiles, type SavedGraph, type UnusableGraphFile } from '@ponygirls/pi-search';
import { readCatalogue, type EmbeddingState } from './catalogue.ts';
import { GRAPH_DIRECTORY, settingsWords } from './embedding.ts';
import { nodeMeaning, type Meaning } from './ranked.ts';
import { INDEX_DIRECTORIES } from './session-index.ts';

// How far the search by meaning of an index is, as data for whoever shows it. It is read from the search
// settings, the catalogue's record and the engine reader's status: where there is no index nothing is opened,
// the embedding service is not asked, and nothing is counted (the worker counts, and records what it found).

export interface MeaningState {
  /** Whether the account's search settings name an embedding service; null where they cannot be read. */
  readonly service: boolean | null;
  /** Why no state of the vectors is given although a service may be configured, in words: the settings cannot
   *  be read, the addon of the graph cannot be loaded, or the service cannot be asked as the model that the index
   *  adopted. null otherwise. */
  readonly unavailable: string | null;
  /** The model that the index adopted last, as the embedding service named it, and when; null where it adopted
   *  none, where no service is configured (without one the vectors are not looked at), and where no file of a
   *  graph is on disk: the engine tells the adopted model only together with a count of the vectors newer than
   *  the mapped graph, which without a graph is a count of every vector. */
  readonly model: { readonly name: string; readonly revision: string; readonly dimensions: number; readonly adoptedAt: number } | null;
  /** The passages (chunks) of the conversation index now. How many of them have a vector is not counted here:
   *  `recorded` has the worker's last count. */
  readonly chunks: number;
  /** The graph that the worker saved last and a question maps; null where the index has adopted no model, and
   *  where no file of a graph is on disk.
   *  `saved`: null where none is saved or the saved one cannot be used (`unusable` says which). `savedAt`: when
   *  the file of the saved graph was last written, by the file's own time; null where none is mapped or its
   *  file could not be told. `newer`: the vectors that the saved graph does not hold, which a question ranks one
   *  by one; `lacking`: those of them beyond what a question ranks so, which a ranking under scope `all` is
   *  made without. */
  readonly graph: { readonly saved: SavedGraph | null; readonly savedAt: number | null; readonly unusable: 'not-saved' | UnusableGraphFile | null; readonly newer: number; readonly lacking: number } | null;
  /** What the worker recorded under its lease: whether the embedding is complete, its last count of the passages
   *  without a vector and when, and what its embedding failed at last. */
  readonly recorded: EmbeddingState;
  /** Whether the record said "complete" from before the passages were counted until after, with no write of
   *  `complete` between: only then is `chunks` the number of passages that the record says are embedded. */
  readonly completeThroughout: boolean;
}

/** Whether any file of a graph is on disk under `directory`. */
function holdsGraph(directory: string): boolean {
  return existsSync(directory) && readdirSync(directory).length > 0;
}

/** The graph's files as the reader is given them, with the files it asked the size of: the engine names the file
 *  of a saved graph to nobody, and asks its size before it maps it. */
function watched(files: GraphFiles): { readonly files: GraphFiles; readonly sized: Set<string> } {
  const sized = new Set<string>();
  return { files: { ...files, size: (path) => { sized.add(path); return files.size(path); } }, sized };
}

/** When the file of the mapped graph was last written: told only where the reader asked the size of one file. */
function writtenAt(sized: ReadonlySet<string>): number | null {
  if (sized.size !== 1) return null;
  const [path] = sized;
  const status = path === undefined ? undefined : statSync(path, { throwIfNoEntry: false });
  return status === undefined ? null : Math.floor(status.mtimeMs);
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
  try {
    const conversation = openSearchIndex({ directory });
    try {
      // The worker's record is read before the passages are counted and again after, as a question does
      // (`ranked.ts`): the worker says "not complete" before it puts or removes text, so the passages that were
      // counted are those of the record only where both readings say "complete" and no such write came between.
      const before = catalogue.embedding();
      const after = (): Pick<MeaningState, 'recorded' | 'completeThroughout'> => {
        const recorded = catalogue.embedding();
        return { recorded, completeThroughout: before.complete && recorded.complete && before.changes === recorded.changes };
      };
      const none = (): Pick<MeaningState, 'model' | 'chunks' | 'graph' | 'recorded' | 'completeThroughout'> => {
        const { chunks } = conversation.counts();
        return { model: null, chunks, graph: null, ...after() };
      };
      if (unreadable !== null) return { ...none(), service: null, unavailable: unreadable };
      if (configuration === null) return { ...none(), service: false, unavailable: null };
      // Without a file of a graph on disk nothing can be mapped, and the reader's `status()` would count every
      // vector of the index to say how many are newer than no graph: it is not asked.
      if (!holdsGraph(join(root, GRAPH_DIRECTORY))) return { ...none(), service: true, unavailable: null };
      let reader;
      const graphFiles = watched(sources.files);
      try {
        reader = openSemanticReader({ index: conversation, service: sources.service(configuration), graphDirectory: join(root, GRAPH_DIRECTORY), dependencies: { files: graphFiles.files } });
      } catch (error) {
        if (!(error instanceof VectorGraphUnavailable)) throw error;
        return { ...none(), service: true, unavailable: 'the addon of the vector graph cannot be loaded' };
      }
      try {
        const status = reader.status();
        if (status.adopted === null) return { ...none(), service: true, unavailable: status.failure === null ? null : `the configured embedding service cannot be asked as the model that the index adopted (${status.failure.kind})` };
        const { space } = status.adopted.manifest;
        return {
          service: true, unavailable: null, model: { name: space.model, revision: space.revision, dimensions: space.dimensions, adoptedAt: status.adopted.adoptedAt },
          chunks: status.chunks, ...after(),
          graph: status.graph === null ? null : { saved: status.graph.mapped, savedAt: status.graph.mapped === null ? null : writtenAt(graphFiles.sized),
            unusable: status.graph.unmapped, newer: status.graph.newer, lacking: status.graph.lacking },
        };
      } finally {
        reader.close();
      }
    } finally {
      conversation.close();
    }
  } finally {
    catalogue.close();
  }
}

/** What a reading of the state is started with, in a process of its own (`meaning-thread.ts`): the index's
 *  directory, and the agent directory whose search settings name the embedding service. */
export interface MeaningAsked { readonly root: string; readonly agentDirectory: string }

/** The module that reads the state in a thread of a process of its own: what `inProcess` of `asking.ts` takes. */
export const MEANING_THREAD = new URL('./meaning-thread.ts', import.meta.url);

/** The state as a Node process reads it. It opens the conversation index, so it runs where a pane's reading of
 *  the index runs, and not in a session's process. */
export function readMeaning(asked: MeaningAsked): Promise<MeaningState | null> {
  return meaningState(asked.root, nodeMeaning(asked.agentDirectory, asked.root, new AbortController().signal, () => Date.now()));
}
