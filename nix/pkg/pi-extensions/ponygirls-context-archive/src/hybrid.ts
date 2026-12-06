// The hybrid mode of find: an experiment behind a switch. Nothing of this file runs in a session without the
// switch file: the extension makes an `ArchiveHybrid` only where the file says so.
import { lstatSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import type { SessionMessageEntry } from "@earendil-works/pi-coding-agent";
import {
  SemanticRefusal, embeddingService, nodeEmbeddingDependencies, nodeSearchSettingsDependencies, openSemanticSearch, readSearchSettings,
  type EmbeddingService, type RankedPage, type SearchIndex, type SemanticDependencies, type SemanticParts, type SemanticSearch, type StepReport, type TextSource, type WorkBudget,
} from "@ponygirls/pi-search";
import { archivedTexts, type Archive, type ArchiveRecord, type HybridIndex, type HybridRankedPage } from "./archive.ts";
import { FILL_SLICE_MILLISECONDS, documentOf, pathName, type ArchiveSearch, type BranchDocuments } from "./search.ts";

/** The switch: this file in Pi's agent directory, holding `{"version":1,"enabled":true}`. */
export const HYBRID_SWITCH_FILENAME = "context-archive-hybrid.json";
export const HYBRID_SWITCH_VERSION = 1;
/** The switch file is two members; a file above this is not read. */
const MAX_SWITCH_BYTES = 1024;
/** How many stored vectors the graph takes in at one step, at most. */
const STEP_GRAPH_VECTORS = 2_000;
/** What one step may do between two waits: the time a boundary gives to filling the text index. */
const STEP_BUDGET: WorkBudget = { vectors: STEP_GRAPH_VECTORS, milliseconds: FILL_SLICE_MILLISECONDS };
/** What the engine reports of a step where no embedding service is configured: it did nothing, and nothing is left for it. */
const WITHOUT_SERVICE: StepReport = { embedded: 0, superseded: 0, cancelled: false, more: false, nextAttemptAt: null };

export type HybridSwitch = { readonly kind: "off" } | { readonly kind: "on" } | { readonly kind: "faulty"; readonly reason: string };

function faulty(reason: string): HybridSwitch {
  return { kind: "faulty", reason };
}

/**
 * What the switch file at `path` says. Nothing at the path is off; whatever is there and is not the switch is faulty,
 * and nothing is thrown. Whether anything is there is asked of the path itself: a link whose target is gone is
 * there, and cannot be read. What is read is the link's target, since Home Manager writes files as links.
 */
export function readHybridSwitch(path: string): HybridSwitch {
  let text: string;
  try {
    if (lstatSync(path, { throwIfNoEntry: false }) === undefined) return { kind: "off" };
    const status = statSync(path);
    if (!status.isFile()) return faulty("it is no regular file");
    if (status.size > MAX_SWITCH_BYTES) return faulty(`it is larger than ${MAX_SWITCH_BYTES} bytes`);
    text = readFileSync(path, "utf8");
  } catch (error) {
    return faulty(`it could not be read (${error instanceof Error && "code" in error ? String(error.code) : "unknown cause"})`);
  }
  let value: unknown;
  try {
    value = JSON.parse(text);
  } catch {
    return faulty("it is no JSON");
  }
  const expected = `{"version":${HYBRID_SWITCH_VERSION},"enabled":true}`;
  if (typeof value !== "object" || value === null || Array.isArray(value)) return faulty(`it is no JSON object like ${expected}`);
  const members = value as Record<string, unknown>;
  if (Object.keys(members).some((name) => name !== "version" && name !== "enabled")) return faulty(`it holds a member other than version and enabled`);
  if (members.version !== HYBRID_SWITCH_VERSION) return faulty(`its version is not ${HYBRID_SWITCH_VERSION}`);
  if (typeof members.enabled !== "boolean") return faulty("its member enabled is no truth value");
  return { kind: members.enabled ? "on" : "off" };
}

/** What the hybrid mode takes from outside: the embedding service, the engine's opener and the clocks. */
export interface HybridPorts {
  /** The embedding service that the host's search settings configure; null where they configure none. Rejects where the settings are faulty. */
  service(): Promise<EmbeddingService | null>;
  /** Opens the engine's semantic search over an index. */
  open(parts: SemanticParts): SemanticSearch;
  /** The clocks of the semantic search: of its adoptions and waits, and of a step's budget. */
  readonly clocks: SemanticDependencies;
}

export function systemHybridPorts(agentDirectory: string): HybridPorts {
  return {
    service: async () => {
      const { embedding } = await readSearchSettings(agentDirectory, nodeSearchSettingsDependencies());
      return embedding === null ? null : embeddingService(embedding, nodeEmbeddingDependencies());
    },
    open: openSemanticSearch,
    clocks: { clock: Date, graph: { clock: performance } },
  };
}

/** What a session start learns of the hybrid mode: off, off for a faulty switch file, or on with the ports it runs on. */
export type HybridOpening = { readonly kind: "off" } | { readonly kind: "faulty"; readonly reason: string } | { readonly kind: "on"; readonly ports: HybridPorts };
/** Asked once at each session start. */
export type HybridSource = () => HybridOpening;

/** No switch at all: the hybrid mode is off, and no file is looked for. */
export const NO_HYBRID: HybridSource = () => ({ kind: "off" });

/** The switch file of Pi's agent directory, and the ports of this process. */
export function systemHybrid(agentDirectory: string): HybridSource {
  return () => {
    const read = readHybridSwitch(join(agentDirectory, HYBRID_SWITCH_FILENAME));
    return read.kind === "on" ? { kind: "on", ports: systemHybridPorts(agentDirectory) } : read;
  };
}

/** What the hybrid half of a session has come to, as values. `ArchiveHybrid.statusLine` says the same in a sentence. */
export type HybridSessionStatus =
  | { readonly kind: "failed"; readonly reason: string }
  /** The settings were found to configure no embedding service. */
  | { readonly kind: "unconfigured" }
  /** Neither a boundary with archives nor a hybrid find has opened the engine's half. */
  | { readonly kind: "not-begun" }
  | {
    readonly kind: "embedding";
    /** The passages of the index; of them, those with a vector; of those, the ones the graph holds; and those that cannot be embedded in this session. */
    readonly chunks: number; readonly withVector: number; readonly inGraph: number; readonly unavailable: number;
    /** Whether the service has said what it serves. */
    readonly adopted: boolean;
    /** The kind of the failure of the last request to the service; null after a success. */
    readonly lastFailure: string | null;
    /** The kind of the hold that refuses the mode for the session; null while there is none. */
    readonly hold: string | null;
  };

/** An original of the session: an archive of the branch, or one whose manifest a boundary has just planned. */
export interface HybridOriginal { readonly record: ArchiveRecord; readonly source: SessionMessageEntry }

/**
 * The semantic half of the engine over one session's search index: it embeds the archived texts in steps and
 * answers `find` in mode hybrid.
 *
 * It owns at most one step in flight. A boundary starts one and does not wait; the step ends by itself, or is
 * aborted when this object fails or is released at the end of the session. Whatever the semantic half throws is
 * kept here as the one failure of the session: the mode is refused from then on, and nothing reaches a boundary.
 */
export class ArchiveHybrid implements HybridIndex, TextSource {
  private readonly ports: HybridPorts;
  private readonly search: ArchiveSearch;
  /** The service of the settings, asked for once. */
  private service: Promise<EmbeddingService | null> | null = null;
  /** Whether the settings were found to configure no service: nothing is opened then, the text index neither. */
  private unconfigured = false;
  /** The engine's object, and the index it was opened over. */
  private semantic: { readonly index: SearchIndex; readonly search: SemanticSearch } | null = null;
  /** The originals the engine may be given texts of, by entry id: those of the step asked for last. */
  private originals: ReadonlyMap<string, HybridOriginal> = new Map();
  /** The step that a boundary started and that has not ended. */
  private flight: AbortController | null = null;
  private failure: string | null = null;
  private released = false;

  /** `search`: the text index of the session, already at the session's directory. */
  constructor(ports: HybridPorts, search: ArchiveSearch) {
    this.ports = ports;
    this.search = search;
  }

  /**
   * One step of the engine's semantic search, with the texts of `originals` to embed from, and the engine's report
   * of it. It makes at most one request to the embedding service. Rejects with what the semantic half throws; a
   * second step while one is running is refused by the engine.
   */
  async step(originals: readonly HybridOriginal[], signal: AbortSignal): Promise<StepReport> {
    const service = await this.configured();
    if (service === null) return WITHOUT_SERVICE;
    const semantic = this.opened(service);
    this.originals = new Map(originals.map((original) => [original.record.entryId, original]));
    return semantic.step(STEP_BUDGET, signal);
  }

  /** What a boundary does: starts one step unless one is in flight, and does not wait for it. Nothing it comes to is thrown. */
  boundary(originals: readonly HybridOriginal[]): void {
    if (this.released || this.failure !== null || this.flight !== null || originals.length === 0) return;
    const flight = new AbortController();
    this.flight = flight;
    void this.step(originals, flight.signal)
      .then(() => undefined, (error: unknown) => { this.failed(error); })
      .finally(() => { if (this.flight === flight) this.flight = null; });
  }

  /** Ends what is in flight and closes the engine's object: the session is over. */
  release(): void {
    this.released = true;
    this.halt();
  }

  /**
   * The text of a document for the engine to embed: of an original of the last step's, serialised and hashed now
   * as `read` does it. Null, which the engine takes as unavailable, for a document of no such original and for an
   * original that no longer has its manifest's digest.
   */
  text(key: string, digest: string): string | null {
    const named = documentOf(key);
    if (named === null) return null;
    const original = this.originals.get(named.entryId);
    if (original === undefined || original.record.sha256 !== digest) return null;
    const texts = archivedTexts(original.record, original.source, null);
    if (texts === null) return null;
    const found = texts.find(({ path }) => pathName(path) === named.path);
    return found === undefined ? null : found.text;
  }

  async rankedByMeaning(archives: readonly Archive[], query: string, offset: number, limit: number, signal: AbortSignal): Promise<HybridRankedPage> {
    if (this.failure !== null) throw new Error(this.unavailable(this.failure));
    let semantic: SemanticSearch;
    let documents: BranchDocuments;
    try {
      const service = await this.configured();
      // The engine's own refusal, made here so that the text index is not opened for a mode that cannot answer.
      if (service === null) throw new SemanticRefusal({ kind: "not-configured" });
      semantic = this.opened(service);
      documents = this.search.branch(archives);
    } catch (error) {
      if (error instanceof SemanticRefusal) throw new Error(`Context archive ${error.message}`);
      throw new Error(this.unavailable(this.failed(error)));
    }
    let page: RankedPage;
    try {
      page = await semantic.hybrid(query, { kind: "keys", keys: new Set(documents.places.keys()) }, { limit, offset }, signal);
    } catch (error) {
      if (error instanceof SemanticRefusal) throw new Error(`Context archive ${error.message}`);
      throw new Error(this.unavailable(this.failed(error)));
    }
    const chunks = page.hits.map(({ key, start, length, score }) => {
      const place = documents.places.get(key);
      if (place === undefined) throw new Error("The context archive semantic search answered outside the branch");
      return { archive: place.archive, path: place.path, start, length, score };
    });
    return { chunks, ranked: page.ranked, pending: page.pending, unindexed: documents.unindexed };
  }

  /** What this half has come to, for the status pane and the status text. */
  status(): HybridSessionStatus {
    if (this.failure !== null) return { kind: "failed", reason: this.failure };
    if (this.unconfigured) return { kind: "unconfigured" };
    if (this.semantic === null) return { kind: "not-begun" };
    let status;
    try {
      status = this.semantic.search.status();
    } catch (error) {
      return { kind: "failed", reason: this.failed(error) };
    }
    return {
      kind: "embedding", chunks: status.chunks, withVector: status.withVector, inGraph: status.inGraph, unavailable: status.unavailable,
      adopted: status.adopted !== null, lastFailure: status.lastFailure === null ? null : status.lastFailure.kind, hold: status.hold === null ? null : status.hold.kind,
    };
  }

  /** One line for the status text. */
  statusLine(): string {
    const status = this.status();
    if (status.kind === "failed") return this.failureLine(status.reason);
    if (status.kind === "unconfigured") return "Hybrid search: on, but no embedding service is configured; mode hybrid is refused.";
    if (status.kind === "not-begun") return "Hybrid search: on; the embedding has not begun in this session.";
    const embedded = `${status.withVector} of ${status.chunks} passages embedded, ${status.inGraph} of them ready to rank`;
    const unavailable = status.unavailable === 0 ? "" : `; ${status.unavailable} passages are not of this branch or of an original that verifies`;
    const adopted = status.adopted ? "" : "; the embedding service has not said what it serves";
    const failing = status.lastFailure === null ? "" : `; the last request to the embedding service failed (${status.lastFailure})`;
    const held = status.hold === null ? "" : `; held for this session (${status.hold}): mode hybrid is refused`;
    return `Hybrid search: on; ${embedded}${unavailable}${adopted}${failing}${held}.`;
  }

  private failureLine(failure: string): string {
    return `Hybrid search: failed (${failure}); mode hybrid is refused in this session.`;
  }

  private unavailable(failure: string): string {
    return `Context archive hybrid search is unavailable: ${failure}. Use a literal or a words find.`;
  }

  /** The embedding service of the host's settings, which are read when it is first asked for; null where they configure none. */
  private async configured(): Promise<EmbeddingService | null> {
    if (this.service === null) this.service = this.ports.service();
    const service = await this.service;
    if (this.released) throw new Error("the session has ended");
    this.unconfigured = service === null;
    return service;
  }

  /** The engine's object, opened over the session's index when it is first needed. */
  private opened(service: EmbeddingService): SemanticSearch {
    const index = this.search.engine();
    if (this.semantic === null) this.semantic = { index, search: this.ports.open({ index, service, texts: this, dependencies: this.ports.clocks }) };
    // The vectors went with the index that failed: this object is of that index, and a session opens no second one.
    else if (this.semantic.index !== index) throw new Error("the search index was replaced by an empty one");
    return this.semantic.search;
  }

  /** Records the first failure of the session, ends what is in flight, and returns the failure that stands. */
  private failed(error: unknown): string {
    const reason = error instanceof Error ? error.message : String(error);
    if (this.released) return reason;
    if (this.failure === null) {
      this.failure = reason;
      this.halt();
    }
    return this.failure;
  }

  private halt(): void {
    if (this.flight !== null) this.flight.abort();
    if (this.semantic === null) return;
    try {
      this.semantic.search.close();
    } catch {
      // The object is given up either way.
    }
  }
}
