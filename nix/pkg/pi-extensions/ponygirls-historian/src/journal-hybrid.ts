import {
  LEG_WINDOW, MAX_QUERY_UNITS, SearchRefusal, SemanticRefusal, embeddingService, nodeEmbeddingDependencies, nodeSearchSettingsDependencies, openSemanticSearch, readSearchSettings,
  type EmbeddingService, type RankedPage, type SearchIndex, type SemanticParts, type SemanticSearch, type TextSource,
} from '@ponygirls/pi-search';
import { askedForms, heldRevisions, placeOf, revisionDigest, searchedTexts, type JournalSearch, type SearchedText } from './journal-search.ts';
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
  /** The host name of the service that `service` gave last, for the status pane; null where it gave none. Ports without it show no host. */
  host?(): string | null;
}
/** The ports of a session of Pi whose agent directory is `agentDirectory`. */
export function systemSemanticPorts(agentDirectory: string): SemanticPorts {
  // Kept from the one reading of the settings that a session makes: the host name, and nothing else of the configuration.
  let host: string | null = null;
  return {
    service: async () => {
      host = null;
      const { embedding } = await readSearchSettings(agentDirectory, nodeSearchSettingsDependencies());
      if (embedding === null) return null;
      const service = embeddingService(embedding, nodeEmbeddingDependencies());
      host = new URL(embedding.operationUrl).hostname;
      return service;
    },
    open: openSemanticSearch,
    epoch: () => Date.now(),
    host: () => host,
  };
}

/** A passage that the engine ranked: a part of a title or of a claim of a latest revision. */
export interface RankedPassage { readonly text: SearchedText; readonly start: number; readonly length: number }
export interface RankedFound {
  /** Best first. */
  readonly passages: readonly RankedPassage[];
  /** The passages that could not take part by meaning, and the ranked ones that were dropped because the journal moved on under them. */
  readonly pending: number;
  /** The episodes, of the journal as it is when the call ends, whose latest revision took no part: the index did not hold it when the engine was asked. */
  readonly unindexed: number;
  readonly nextOffset: number | null;
}

/** What the last find of the mode came to in a session whose semantic half is open; none where no find has ended yet. */
export type LastFind =
  | { readonly kind: 'none' }
  | { readonly kind: 'ranked'; readonly pending: number; readonly unindexed: number }
  | { readonly kind: 'refused'; readonly refusal: string };
/** What the mode has come to in the session, as values: the state behind `JournalHybrid.statusClause`, and failed too where the text index failed. */
export type MeaningStatus =
  | { readonly kind: 'unused' }
  | { readonly kind: 'open'; readonly last: LastFind }
  | { readonly kind: 'failed'; readonly reason: string };

type MeaningState =
  | { readonly kind: 'unused' }
  | { readonly kind: 'open'; readonly index: SearchIndex; readonly semantic: SemanticSearch; readonly last: LastFind }
  | { readonly kind: 'failed'; readonly reason: string };

const CANCELLED = 'find refused: the call was cancelled, or its session ended';
const BLANK = /^\p{White_Space}*$/u;

/** A refusal of a call that leaves the mode in use. */
class HybridRefusal extends Error {}

/**
 * The answer over a journal without an episode, for which no index and no engine is opened: an empty first page, and
 * the engine's refusals of a query and of a page, in the engine's order.
 */
function emptyPage(query: string, offset: number, limit: number): RankedFound {
  if (query.length > MAX_QUERY_UNITS) throw new SemanticRefusal({ kind: 'query-too-long', units: query.length, limit: MAX_QUERY_UNITS });
  if (BLANK.test(query)) throw new SemanticRefusal({ kind: 'blank-query' });
  if (offset + limit > LEG_WINDOW) throw new SemanticRefusal({ kind: 'beyond-window', offset, limit, window: LEG_WINDOW });
  try { askedForms(query); }
  catch (error) {
    if (!(error instanceof SearchRefusal)) throw error;
    throw new SemanticRefusal({ kind: 'words-refused', refusal: error.reason });
  }
  if (offset > 0) throw new SemanticRefusal({ kind: 'offset-beyond-ranked', offset, ranked: 0 });
  return { passages: [], pending: 0, unindexed: 0, nextOffset: null };
}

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
 *
 * A text is handed to the engine only while the journal has its revision as the episode's latest. The engine keeps the
 * one text it was handed last and sends it again only for a document that the index still holds under the same
 * digest. So a request can carry a text of a revision that the journal has moved on from only until the index is
 * brought up to date with the revision that replaced it, and only that one text; its vector goes with the replaced
 * document. No passage of a superseded revision is returned: the journal is read again after the ranking.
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

  /**
   * What the mode has come to in this session, for the status pane. A text index that failed in the session refuses
   * the mode until the next one, whatever this half has come to: the status line says that of the index itself.
   */
  status(): MeaningStatus {
    if (this.state.kind === 'failed') return this.state;
    const index = this.search.failure();
    if (index !== null) return { kind: 'failed', reason: `the search index failed in this session (${index})` };
    return this.state.kind === 'open' ? { kind: 'open', last: this.state.last } : this.state;
  }

  /** A sentence for the status line of the index. */
  statusClause(): string {
    if (this.state.kind === 'failed') return `Search by meaning: failed (${this.state.reason}); mode hybrid is refused until the next session.`;
    if (this.state.kind === 'unused') return 'Search by meaning: not used in this session.';
    const { last } = this.state;
    return `Search by meaning: ${last.kind === 'none' ? 'opened' : last.kind === 'refused' ? `the last find was refused (${last.refusal})`
      : `the last find was ranked with ${last.pending} passages pending and ${last.unindexed} episodes unindexed`}.`;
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
    if (latest.length === 0) {
      try { return emptyPage(query, offset, limit); }
      catch (error) { throw this.refusalOf(error); }
    }
    const asked = this.search.ask(latest, index => index);
    if (asked === null) throw new Error(`find refused: mode hybrid needs the search index, which failed in this session (${this.search.failure()}); words and literal answer`);
    const index = asked.answer;
    this.journal = journal;
    try {
      const semantic = this.opened(index);
      if (await this.stepped(semantic, signal)) {
        // The engine waits after a request that failed. Before a manifest is adopted its own refusal of the question
        // names the failure; after that, a ranking would be one by words because the service failed.
        const { adopted, lastFailure } = semantic.status();
        if (adopted !== null && lastFailure !== null) {
          throw new HybridRefusal(`find refused: the embedding service failed a request for the journal's texts (${lastFailure.kind}); the engine asks it again after its wait`);
        }
      }
      // The steps took time: what the index holds is read again, just before the question.
      const held = heldRevisions(index, latest);
      const texts = new Map(latest.filter(revision => held.has(revision)).flatMap(searchedTexts).map(text => [text.key, text]));
      const page = await semantic.hybrid(query, { kind: 'keys', keys: new Set(texts.keys()) }, { limit, offset }, signal);
      if (signal.aborted) throw new Error(CANCELLED);
      // The journal as it is now says what took no part: a revision that was committed while the call ran.
      const latestNow = journal.latest();
      const passages = this.passagesOf(index, page, texts, latestNow);
      const pending = page.pending + page.hits.length - passages.length;
      const ranked = new Map([...held].map(revision => [revision.episodeId, revision.revision]));
      const unindexed = latestNow.filter(revision => ranked.get(revision.episodeId) !== revision.revision).length;
      this.state = { kind: 'open', index, semantic, last: { kind: 'ranked', pending, unindexed } };
      const next = offset + page.hits.length;
      return { passages, pending, unindexed, nextOffset: next < page.ranked ? next : null };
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
    this.state = { kind: 'open', index, semantic, last: { kind: 'none' } };
    return semantic;
  }

  /**
   * Steps until the engine has nothing left to embed, or waits after a failed request (the answer is true then), or
   * the budget of the call ends. A step that is running when the budget ends is waited for: its request is bounded
   * by the deadline of the service's configuration.
   */
  private async stepped(semantic: SemanticSearch, signal: AbortSignal): Promise<boolean> {
    const started = this.now();
    for (;;) {
      const left = HYBRID_BUDGET_MILLISECONDS - (this.now() - started);
      if (left <= 0) return false;
      const report = await semantic.step({ vectors: STEP_GRAPH_VECTORS, milliseconds: Math.min(STEP_WORK_MILLISECONDS, left) }, signal);
      if (report.cancelled || signal.aborted) throw new Error(CANCELLED);
      if (report.nextAttemptAt !== null) return true;
      if (!report.more) return false;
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
    if (error instanceof HybridRefusal || (error instanceof SemanticRefusal && error.reason.kind !== 'held')) {
      const refusal = error instanceof HybridRefusal ? error.message : `find refused: ${error.message}`;
      if (this.state.kind === 'open') this.state = { ...this.state, last: { kind: 'refused', refusal } };
      return new Error(refusal);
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
