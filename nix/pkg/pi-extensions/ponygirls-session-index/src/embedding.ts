import {
  GRAPH_SAVE_INTERVAL_MILLISECONDS, SearchSettingsError, VectorGraphUnavailable, openSemanticWriter,
  type EmbeddingConfiguration, type EmbeddingFailure, type EmbeddingService, type GraphFiles, type GraphSavePolicy, type HoldReason, type SearchIndex, type SemanticWriter,
  type TextSource, type WorkBudget,
} from '@ponygirls/pi-search';
import type { PartRead } from './session-index.ts';

// The conversation's vectors, as the worker keeps them: the engine's semantic writer over the conversation index,
// opened for the embedding service that the account's search settings name and closed when they name none. The
// activity index is never embedded.

/** The directory of the conversation's saved graph, inside the index's root. Only a worker that embeds makes it. */
export const GRAPH_DIRECTORY = 'conversation-graph';

/** What one step may do beside its one request: how many stored vectors the graph takes in, and for how long the
 *  step works. Between two steps the worker hears a stop and renews its lease, so a step is the longest it goes
 *  without either: the time is the lease's renewal interval, half of what a stop waits before it kills. It must
 *  be more than the engine takes to find the chunks without a vector, which reads the whole store when few are
 *  left (0.7 s at 345,000 chunks, more under load): a step whose time ends before that read does plans no chunk.
 *  The vectors are what a graph that is being built again takes in a step, of which the worker makes one a look. */
export const STEP_VECTORS = 4_096;
export const STEP_MILLISECONDS = 5_000;
export const STEP_BUDGET: WorkBudget = { vectors: STEP_VECTORS, milliseconds: STEP_MILLISECONDS };
/** While there is more to embed, the chunks without a vector are counted when this long has passed since the
 *  last count: the count reads every vector, and this is the interval of the engine's saves of the graph. */
export const COUNT_INTERVAL_MILLISECONDS = GRAPH_SAVE_INTERVAL_MILLISECONDS;

/** The conversation index counted in one state of it: its chunks, those with a vector of the adopted model, and
 *  those without one whose document cannot be embedded. */
export interface Counted { readonly chunks: number; readonly withVector: number; readonly unavailable: number }

/** What a step came to. `more`: whether another step has work now: a chunk to embed, or a vector for the graph.
 *  `failure`: why nothing is embedded now, in words; null where the last request succeeded or none was needed.
 *  `counted`: the count of the index after the step, where one was made: when the step found nothing left, and
 *  while there is more, at the pace of the graph's saves; the count reads every vector.
 *  `cancelled`: the step was ended by a stop, and says nothing about the service. */
export type Stepped =
  | { readonly kind: 'stepped'; readonly embedded: number; readonly more: boolean; readonly failure: string | null; readonly counted: Counted | null }
  | { readonly kind: 'cancelled' };

/** What the settings came to. `open`: a writer is open and steps embed; `opened`: it was opened by this call, and
 *  may adopt another model than the index had. `failure`: why none is open although the settings may name a
 *  service, in words; null where they name none. */
export interface Followed { readonly open: boolean; readonly opened: boolean; readonly failure: string | null }

/** The conversation's search by meaning as the holder of the lease keeps it. */
export interface Embedding {
  /** Brings this object to what the account's search settings say now: with a service, the writer of that
   *  service is open; without one, none is, and nothing was made or asked. A writer that holds is closed, and
   *  another is opened, which adopts what the service serves then. */
  follow(): Promise<Followed>;
  /** One step: at most one request to the service. Without a writer it does nothing. A graph that was never
   *  saved is saved by the step that finds nothing left, so that a question has one to map. */
  step(): Promise<Stepped>;
  /** Saves the graph where it holds vectors that no saved graph has. */
  save(): void;
  /** Closes the writer, of whose graph nothing is kept beyond what was saved. */
  close(): void;
}

export interface EmbeddingClocks {
  /** Milliseconds since the epoch: the time of an adoption and of the next attempt after a failure. */
  readonly wall: { now(): number };
  /** Only differences of its readings are used: a step's budget and the time between two saves. */
  readonly work: { now(): number };
}

export interface EmbeddingPorts {
  /** The embedding service that the account's search settings name now, null where they name none; it rejects
   *  with `SearchSettingsError` where the settings cannot be read. */
  readonly configured: () => Promise<EmbeddingConfiguration | null>;
  /** The engine's client of a configuration. */
  readonly service: (configuration: EmbeddingConfiguration) => EmbeddingService;
  readonly conversation: SearchIndex;
  /** `read` of the open index: a part's text as it was indexed. */
  readonly read: (key: string) => PartRead | null;
  readonly graphDirectory: string;
  readonly save: GraphSavePolicy;
  readonly budget: WorkBudget;
  /** While there is more to embed, the index is counted when this long has passed since the last count. */
  readonly countEvery: number;
  readonly clocks: EmbeddingClocks;
  readonly files: GraphFiles;
  /** Aborted when the worker is told to stop: a request that is out ends then. */
  readonly halted: AbortSignal;
}

/** A chunk's document is embedded as the text that reads back under its key, redacted as it was indexed: `read`
 *  gives a text only where it is the one that the index holds a digest of. A part that can no longer be read
 *  back is not embedded. */
export function textsOf(read: (key: string) => PartRead | null): TextSource {
  return {
    text(key) {
      const part = read(key);
      return part === null ? null : part.text;
    },
  };
}

export function failureWords(failure: EmbeddingFailure): string {
  switch (failure.kind) {
    case 'status': return `the embedding service answered with status ${failure.status}`;
    case 'deadline': return `the embedding service did not answer within ${failure.deadlineMs} ms`;
    case 'transport': return 'the embedding service could not be reached';
    case 'credential': return `the credential file of the embedding service is ${failure.fault}`;
    case 'stamp': return 'the embedding service answered as another model than the one it was asked as';
    default: return `the embedding service failed (${failure.kind})`;
  }
}

export function holdWords(hold: HoldReason): string {
  return hold.kind === 'another-identity' ? 'the embedding service answers as another model than the one the index adopted' : 'the index has adopted another model since';
}

export function settingsWords(error: SearchSettingsError): string {
  return `the account's search settings cannot be read (${error.reason.kind})`;
}

/** `held`: the writer holds, and answers and embeds nothing for the rest of its life. `failed`: the failure that
 *  its requests wait after, until the time the writer names. */
interface Open {
  readonly configuration: string; readonly writer: SemanticWriter; held: boolean; failed: { readonly until: number; readonly words: string } | null;
  /** The reading of the work clock at this writer's last count; null before it. */
  countedAt: number | null;
}

class ConversationEmbedding implements Embedding {
  readonly #ports: EmbeddingPorts;
  #open: Open | null = null;

  constructor(ports: EmbeddingPorts) { this.#ports = ports; }

  async follow(): Promise<Followed> {
    let configuration: EmbeddingConfiguration | null;
    try {
      configuration = await this.#ports.configured();
    } catch (error) {
      if (!(error instanceof SearchSettingsError)) throw error;
      // Which service is meant is not known: nothing is sent anywhere until the settings read again.
      this.close();
      return { open: false, opened: false, failure: settingsWords(error) };
    }
    if (configuration === null) {
      this.close();
      return { open: false, opened: false, failure: null };
    }
    const named = JSON.stringify(configuration);
    if (this.#open !== null && this.#open.configuration === named && !this.#open.held) return { open: true, opened: false, failure: null };
    this.save();
    this.close();
    try {
      const writer = openSemanticWriter({
        index: this.#ports.conversation, service: this.#ports.service(configuration), texts: textsOf(this.#ports.read),
        graphDirectory: this.#ports.graphDirectory, save: this.#ports.save,
        dependencies: { clock: this.#ports.clocks.wall, graph: { clock: this.#ports.clocks.work }, files: this.#ports.files },
      });
      this.#open = { configuration: named, writer, held: false, failed: null, countedAt: null };
    } catch (error) {
      if (!(error instanceof VectorGraphUnavailable)) throw error;
      return { open: false, opened: false, failure: 'the addon of the vector graph cannot be loaded' };
    }
    return { open: true, opened: true, failure: null };
  }

  async step(): Promise<Stepped> {
    const open = this.#open;
    if (open === null) return { kind: 'stepped', embedded: 0, more: false, failure: null, counted: null };
    const report = await open.writer.step(this.#ports.budget, this.#ports.halted);
    if (report.cancelled) return { kind: 'cancelled' };
    if (report.nextAttemptAt !== null) {
      // A request is waited for after a failure. What failed is asked of the writer once for each failure: its
      // status counts the index.
      if (open.failed === null || open.failed.until !== report.nextAttemptAt) {
        const { lastFailure } = open.writer.status();
        open.failed = { until: report.nextAttemptAt, words: lastFailure === null ? 'the embedding service failed' : failureWords(lastFailure) };
      }
      return { kind: 'stepped', embedded: 0, more: false, failure: open.failed.words, counted: null };
    }
    open.failed = null;
    const now = this.#ports.clocks.work.now();
    if (report.more && open.countedAt !== null && now - open.countedAt < this.#ports.countEvery) return { kind: 'stepped', embedded: report.embedded, more: true, failure: null, counted: null };
    const status = open.writer.status();
    open.countedAt = now;
    if (status.hold !== null) {
      open.held = true;
      return { kind: 'stepped', embedded: report.embedded, more: false, failure: holdWords(status.hold), counted: null };
    }
    if (status.adopted === null) return { kind: 'stepped', embedded: report.embedded, more: report.more, failure: null, counted: null };
    if (!report.more && status.graph !== null && status.graph.saved === null && status.graph.unsaved > 0 && !status.graph.behind) open.writer.save();
    return { kind: 'stepped', embedded: report.embedded, more: report.more, failure: null, counted: { chunks: status.chunks, withVector: status.withVector, unavailable: status.unavailable } };
  }

  save(): void {
    const open = this.#open;
    if (open === null) return;
    const { graph, hold } = open.writer.status();
    if (hold === null && graph !== null && graph.unsaved > 0 && !graph.behind) open.writer.save();
  }

  close(): void {
    if (this.#open !== null) this.#open.writer.close();
    this.#open = null;
  }
}

export function conversationEmbedding(ports: EmbeddingPorts): Embedding {
  return new ConversationEmbedding(ports);
}
