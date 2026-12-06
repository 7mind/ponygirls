import {
  SemanticRefusal, embeddingService, nodeEmbeddingDependencies, nodeSearchSettingsDependencies, openSemanticSearch, readSearchSettings,
  type EmbeddingService, type RankedPage, type SearchIndex, type SemanticParts, type SemanticSearch, type TextSource,
} from '@ponygirls/pi-search';
import { heldRevisions, placeOf, revisionDigest, searchedTexts, type JournalSearch, type SearchedText } from './journal-search.ts';
import type { Revision } from './model.ts';
import type { JournalReader } from './store.ts';

/** How long one `find` of mode hybrid goes on giving the engine steps, in milliseconds: no step begins after it. */
export const HYBRID_BUDGET_MILLISECONDS = 2_000;
/** How long one step may keep the process from anything else, in milliseconds, as one bringing up to date of the text index may. */
export const STEP_WORK_MILLISECONDS = 100;
/** The most vectors that the graph takes in in one step; at about a millisecond a vector the time above ends a step first. */
export const STEP_GRAPH_VECTORS = 1_024;

/** What the search by meaning takes from outside: the host's settings, the engine and the time of day. */
export interface SemanticPorts {
  /** The embedding service that the host's settings name; null where the host has no such settings. It rejects, with the reason, for settings that are faulty. */
  service(): Promise<EmbeddingService | null>;
  /** Opens the engine's semantic search over an index. */
  open(parts: SemanticParts): SemanticSearch;
  /** Milliseconds since the epoch: the engine's times of an adoption and of its next attempt. */
  epoch(): number;
}
/** The ports of a session of Pi whose agent directory is `agentDirectory`. */
export function systemSemanticPorts(agentDirectory: string): SemanticPorts {
  return {
    service: async () => {
      const { embedding } = await readSearchSettings(agentDirectory, nodeSearchSettingsDependencies());
      return embedding === null ? null : embeddingService(embedding, nodeEmbeddingDependencies());
    },
    open: openSemanticSearch,
    epoch: () => Date.now(),
  };
}

/** A passage that the engine ranked: a part of a title or of a claim of a latest revision. */
export interface RankedPassage { readonly text: SearchedText; readonly start: number; readonly length: number }
export interface RankedFound {
  /** Best first. */
  readonly passages: readonly RankedPassage[];
  /** The passages that could not take part by meaning, and the ranked ones that were dropped because the journal moved on under them. */
  readonly pending: number;
  /** The episodes that took no part because the index did not hold their latest revision. */
  readonly unindexed: number;
  readonly nextOffset: number | null;
}

type MeaningState =
  | { readonly kind: 'unused' }
  | { readonly kind: 'open'; readonly index: SearchIndex; readonly semantic: SemanticSearch; readonly last: string }
  | { readonly kind: 'failed'; readonly reason: string };

const CANCELLED = 'find refused: the call was cancelled, or its session ended';

/** A turn of the event loop: between two steps the session does what waits for it. */
function sessionTurn(): Promise<void> {
  return new Promise(resolve => { setImmediate(resolve); });
}

/**
 * The search by words and meaning over the latest revisions of one project's journal: the engine's hybrid ranking
 * over the text index that `JournalSearch` keeps.
 *
 * Everything of it happens inside a `find` of this mode: the engine's semantic half is opened by the first one, each
 * call gives the engine steps (one request to the embedding service each) within a budget and then asks for its page.
 * The texts that are embedded are the titles and claims that the journal has as latest at the moment the engine asks.
 *
 * Nothing here reaches another mode or the Historian. A refusal of the engine is the refusal of the call. Anything
 * else that the semantic half throws, and a hold, ends the mode for the session.
 */
export class JournalHybrid implements TextSource {
  private readonly search: JournalSearch;
  private readonly service: EmbeddingService;
  private readonly ports: SemanticPorts;
  private readonly now: () => number;
  private state: MeaningState = { kind: 'unused' };
  /** Aborted when the session ends: a request that is out ends then, and nothing of what it returns is used. */
  private readonly ending = new AbortController();
  /** The calls run one after another: the engine makes one request at a time. */
  private running: Promise<void> = Promise.resolve();
  /** The journal of the call that is running: the engine asks for texts only inside a step of a call. */
  private journal: JournalReader | null = null;

  /** `now` gives milliseconds of a clock that does not go back: a call's budget and a step's work are measured with it. */
  constructor(search: JournalSearch, service: EmbeddingService, ports: SemanticPorts, now: () => number) {
    this.search = search; this.service = service; this.ports = ports; this.now = now;
  }

  /** The page of the engine's ranking for `query`, after the index was brought up to date and the engine was given its steps. */
  find(journal: JournalReader, query: string, offset: number, limit: number, signal: AbortSignal): Promise<RankedFound> {
    const call = this.running.then(() => this.found(journal, query, offset, limit, AbortSignal.any([signal, this.ending.signal])));
    this.running = call.then(() => undefined, () => undefined);
    return call;
  }

  /** Ends the mode: a request that is out is aborted, and the engine's half is closed. */
  close(): void {
    this.ending.abort();
    if (this.state.kind !== 'open') return;
    const { semantic } = this.state;
    this.state = { kind: 'unused' };
    try { semantic.close(); }
    catch { /* The graph is given up either way; nothing of it is kept. */ }
  }

  /** A sentence for the status line of the index. */
  statusClause(): string {
    if (this.state.kind === 'failed') return `Search by meaning: failed (${this.state.reason}); mode hybrid is refused until the next session.`;
    return `Search by meaning: ${this.state.kind === 'open' ? this.state.last : 'not used in this session'}.`;
  }

  /** The title or the claim that a key names, where the journal has it as latest under that digest now. */
  text(key: string, digest: string): string | null {
    const place = placeOf(key);
    if (place === null || this.journal === null) return null;
    const episode = this.journal.episodeRevision(place.episodeId, null);
    if (episode === null || episode.revision === null || revisionDigest(episode.revision) !== digest) return null;
    if (place.claim === null) return episode.revision.title;
    return place.claim < episode.revision.claims.length ? episode.revision.claims[place.claim].text : null;
  }

  private async found(journal: JournalReader, query: string, offset: number, limit: number, signal: AbortSignal): Promise<RankedFound> {
    if (signal.aborted) throw new Error(CANCELLED);
    if (this.state.kind === 'failed') throw new Error(`find refused: mode hybrid failed in this session (${this.state.reason}); words and literal answer`);
    const latest = journal.latest();
    if (latest.length === 0) return { passages: [], pending: 0, unindexed: 0, nextOffset: null };
    const asked = this.search.ask(latest, index => index);
    if (asked === null) throw new Error(`find refused: mode hybrid needs the search index, which failed in this session (${this.search.failure()}); words and literal answer`);
    const index = asked.answer;
    this.journal = journal;
    try {
      const semantic = this.opened(index);
      await this.stepped(semantic, signal);
      // The steps took time: what the index holds is read again, just before the question.
      const held = heldRevisions(index, latest);
      const texts = new Map(latest.filter(revision => held.has(revision)).flatMap(searchedTexts).map(text => [text.key, text]));
      const page = await semantic.hybrid(query, { kind: 'keys', keys: new Set(texts.keys()) }, { limit, offset }, signal);
      if (signal.aborted) throw new Error(CANCELLED);
      const passages = this.passagesOf(index, page, texts, journal.latest());
      const pending = page.pending + page.hits.length - passages.length;
      this.state = { kind: 'open', index, semantic, last: `the last find was ranked with ${pending} passages pending` };
      const next = offset + page.hits.length;
      return { passages, pending, unindexed: latest.length - held.size, nextOffset: next < page.ranked ? next : null };
    } catch (error) {
      if (signal.aborted) throw new Error(CANCELLED);
      throw this.refusalOf(error);
    } finally {
      this.journal = null;
    }
  }

  /** The engine's half over `index`, opened by the first call that comes here. */
  private opened(index: SearchIndex): SemanticSearch {
    if (this.state.kind === 'open' && this.state.index === index) return this.state.semantic;
    const semantic = this.ports.open({ index, service: this.service, texts: this, dependencies: { clock: { now: this.ports.epoch }, graph: { clock: { now: this.now } } } });
    this.state = { kind: 'open', index, semantic, last: 'opened' };
    return semantic;
  }

  /**
   * Steps until the engine has nothing left to embed, or waits after a failed request, or the budget of the call
   * ends. A step that is running when the budget ends is waited for: its request is bounded by the deadline of the
   * service's configuration.
   */
  private async stepped(semantic: SemanticSearch, signal: AbortSignal): Promise<void> {
    const started = this.now();
    for (;;) {
      const left = HYBRID_BUDGET_MILLISECONDS - (this.now() - started);
      if (left <= 0) return;
      const report = await semantic.step({ vectors: STEP_GRAPH_VECTORS, milliseconds: Math.min(STEP_WORK_MILLISECONDS, left) }, signal);
      if (report.cancelled || signal.aborted) throw new Error(CANCELLED);
      if (!report.more || report.nextAttemptAt !== null) return;
      await sessionTurn();
      if (signal.aborted) throw new Error(CANCELLED);
    }
  }

  /**
   * The ranked passages that are still of a latest revision: the index holds the passage's document under the digest
   * it was asked under, and the journal, read after the ranking, has that revision as the episode's latest. A
   * document of one digest is one text, so the place of a passage in it is the place in the text given here.
   */
  private passagesOf(index: SearchIndex, page: RankedPage, texts: ReadonlyMap<string, SearchedText>, latestNow: readonly Revision[]): RankedPassage[] {
    const revisionNow = new Map(latestNow.map(revision => [revision.episodeId, revision.revision]));
    return index.read(() => page.hits.flatMap((hit): RankedPassage[] => {
      const text = texts.get(hit.key);
      if (text === undefined) throw new Error('The journal search index ranked a passage outside the documents it was asked for');
      const current = revisionNow.get(text.revision.episodeId) === text.revision.revision && index.digestOf(hit.key) === revisionDigest(text.revision);
      return current ? [{ text, start: hit.start, length: hit.length }] : [];
    }));
  }

  /** What a call is refused with for what the semantic half threw. A refusal of the engine leaves the mode as it is, but for a hold; anything else ends it for the session. */
  private refusalOf(error: unknown): Error {
    if (error instanceof SemanticRefusal && error.reason.kind !== 'held') {
      if (this.state.kind === 'open') this.state = { ...this.state, last: `the last find was refused (${error.message})` };
      return new Error(`find refused: ${error.message}`);
    }
    const reason = error instanceof Error ? error.message : String(error);
    if (this.state.kind === 'open') {
      try { this.state.semantic.close(); }
      catch { /* It is given up either way. */ }
    }
    this.state = { kind: 'failed', reason };
    return new Error(`find refused: mode hybrid failed in this session (${reason}); words and literal answer`);
  }
}
