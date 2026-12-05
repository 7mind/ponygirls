import { MAX_CHUNK_BYTES, MAX_QUERY_UNITS, MAX_WORD_BYTES, SearchRefusal, openSearchIndex, parts, runs, words, type SearchIndex, type WordPage } from '@ponygirls/pi-search';
import type { Revision } from './model.ts';

/** The index of a project's journal lives in the directory of this name beside the journal. */
export const SEARCH_DIRECTORY_NAME = 'search';
/** How many episodes one `find` may put into the index; the others are read from the journal in that call. */
export const MAX_EPISODES_INDEXED_A_CALL = 64;
/** How long one `find` may go on bringing the index up to date, in milliseconds. */
export const INDEXING_BUDGET_MILLISECONDS = 100;
/** What an episode's documents are made of. Another number makes every indexed episode one the index does not hold. */
const DOCUMENT_SCHEME = 1;
const UTF8 = 'utf8';

export type FindMode = 'words' | 'literal';
/** What the search takes from outside: the engine and the time. */
export interface SearchPorts {
  /** Opens the index that lives in `directory`, creating it. */
  open(directory: string): SearchIndex;
  /** Milliseconds of a clock that does not go back. */
  now(): number;
}
export const SYSTEM_SEARCH_PORTS: SearchPorts = {
  open: directory => openSearchIndex({ directory }),
  now: () => performance.now(),
};

/** One text of a latest revision that is searched: the episode's title (`claim` null) or the claim at a position from 0. */
export interface SearchedText { readonly revision: Revision; readonly claim: number | null; readonly key: string; readonly text: string }
/** A text that holds what was asked, and where in it an excerpt begins: at the literal, or at the first word asked for. */
export interface Found { readonly text: SearchedText; readonly at: number }
export interface FoundPage {
  readonly found: readonly Found[];
  readonly total: number;
  /** The episodes that were read from the journal because the index did not hold their latest revision. */
  readonly unindexed: number;
}

/** The title and the claims of a revision as documents of the index. A position holds no space, so the episode's id is all that follows it. */
function searchedTexts(revision: Revision): SearchedText[] {
  return [
    { revision, claim: null, key: titleKey(revision.episodeId), text: revision.title },
    ...revision.claims.map((claim, position) => ({ revision, claim: position, key: claimKey(revision.episodeId, position), text: claim.text })),
  ];
}
function titleKey(episodeId: string): string { return `title ${episodeId}`; }
function claimKey(episodeId: string, position: number): string { return `claim ${position} ${episodeId}`; }
/** The digest of every document of an episode names the revision they were made from. */
function revisionDigest(revision: Revision): string { return `${DOCUMENT_SCHEME}:${revision.revision}`; }

/** The engine ranks chunks, each by its own words. Only a text of one chunk is found by the index whenever it holds every word. */
function oneChunk(text: string): boolean { return Buffer.byteLength(text, UTF8) <= MAX_CHUNK_BYTES; }

/** What one run of word characters of a query asks for: its words, or its parts where they are other words. */
interface RunForms { readonly words: readonly string[]; readonly parts: readonly string[] | null }
function withinLimit(word: string): boolean { return Buffer.byteLength(word, UTF8) <= MAX_WORD_BYTES; }
/** A query as the engine reads it, refused where the engine refuses it. */
function askedForms(query: string): RunForms[] {
  if (query.length > MAX_QUERY_UNITS) throw new SearchRefusal({ kind: 'query-too-long', units: query.length, limit: MAX_QUERY_UNITS });
  const asked = runs(query).map((run): RunForms => {
    const whole = words(run), cut = parts(run);
    const long = [...whole, ...cut].find(word => !withinLimit(word));
    if (long !== undefined) throw new SearchRefusal({ kind: 'word-too-long', bytes: Buffer.byteLength(long, UTF8), limit: MAX_WORD_BYTES });
    return { words: whole, parts: cut.length === whole.length && cut.every((part, at) => part === whole[at]) ? null : cut };
  });
  if (asked.length === 0) throw new SearchRefusal({ kind: 'no-word' });
  return asked;
}
/** Whether a text holds every run of a query, by the words the engine indexes of a chunk that is the whole text. */
function holds(text: string, asked: readonly RunForms[]): boolean {
  const held = new Set([...words(text), ...parts(text)].filter(withinLimit));
  return asked.every(run => run.words.every(word => held.has(word)) || (run.parts !== null && run.parts.every(part => held.has(part))));
}
/** Where the first run of word characters of a text begins that has a word the query asks for; 0 where none is told apart. */
function firstAsked(text: string, asked: readonly RunForms[]): number {
  const wanted = new Set(asked.flatMap(run => [...run.words, ...(run.parts === null ? [] : run.parts)]));
  let from = 0;
  for (const run of runs(text)) {
    // Only characters that belong to no word stand between two runs, so the next place of a run's text is the run.
    const at = text.indexOf(run, from);
    if ([...words(run), ...parts(run)].some(word => wanted.has(word))) return at;
    from = at + run.length;
  }
  return 0;
}

type IndexState = { readonly kind: 'unopened' } | { readonly kind: 'open'; readonly index: SearchIndex } | { readonly kind: 'failed'; readonly reason: string };

/**
 * The search over the latest revisions of one project's journal, through the text index beside the journal.
 *
 * The index is derived from the journal and shared by the sessions of the project. Which revision of an episode it
 * holds is the digest of the episode's documents, so every `find` asks the index itself what it holds and trusts no
 * memory of its own. An episode whose latest revision the index does not hold when the question is asked is read
 * from the journal instead, so an answer never depends on how much the index holds.
 *
 * A failure of the index is kept here and never thrown: from then on every `find` of the session reads the journal.
 */
export class JournalSearch {
  private readonly ports: SearchPorts;
  private readonly directory: string;
  private state: IndexState = { kind: 'unopened' };

  constructor(ports: SearchPorts, directory: string) {
    this.ports = ports; this.directory = directory;
  }

  /** The texts of `latest`, the latest revision of every episode, that hold the query; `limit` of them from `offset`. */
  find(latest: readonly Revision[], mode: FindMode, query: string, offset: number, limit: number): FoundPage {
    return mode === 'words' ? this.words(latest, query, offset, limit) : this.literal(latest, query, offset, limit);
  }

  close(): void {
    if (this.state.kind !== 'open') return;
    const { index } = this.state;
    this.state = { kind: 'unopened' };
    try { index.close(); }
    catch { /* The index is given up either way, and it is derived data. */ }
  }

  /** One line for the status text. */
  statusLine(): string {
    if (this.state.kind === 'failed') return `Recall search index: failed (${this.state.reason}). find reads the journal itself; the index is derived data in ${this.directory}.`;
    return `Recall search index: ${this.state.kind === 'open' ? 'open' : 'not opened in this session'} (${this.directory}).`;
  }

  /** The hits of the index come first, best first; then what was read from the journal, in the journal's order. */
  private words(latest: readonly Revision[], query: string, offset: number, limit: number): FoundPage {
    const asked = askedForms(query);
    const texts = latest.flatMap(searchedTexts);
    const ranked = this.ask(latest, (index, held) => {
      const places = new Map(texts.filter(text => held.has(text.revision) && oneChunk(text.text)).map(text => [text.key, text]));
      return { places, page: rankedPage(index, query, new Set(places.keys()), offset, limit) };
    });
    const read = texts.filter(text => (ranked === null || !ranked.answer.places.has(text.key)) && holds(text.text, asked));
    const rankedTotal = ranked === null ? 0 : ranked.answer.page.total;
    const first = ranked === null ? [] : ranked.answer.page.hits.map(hit => {
      const text = ranked.answer.places.get(hit.key);
      if (text === undefined) throw new Error('The journal search index answered outside the episodes it was asked for');
      return text;
    });
    const total = rankedTotal + read.length;
    refuseBeyond(offset, total);
    const skipped = Math.max(0, offset - rankedTotal);
    const found = [...first, ...read.slice(skipped, skipped + limit - first.length)].map(text => ({ text, at: firstAsked(text.text, asked) }));
    return { found, total, unindexed: latest.length - (ranked === null ? 0 : ranked.held.size) };
  }

  /** The index names the texts that can hold the literal; each of those, and every text it does not hold, is read. */
  private literal(latest: readonly Revision[], query: string, offset: number, limit: number): FoundPage {
    const texts = latest.flatMap(searchedTexts);
    const narrowed = this.ask(latest, (index, held) =>
      index.literalCandidates(query, { kind: 'keys', keys: new Set(texts.filter(text => held.has(text.revision)).map(text => text.key)) }));
    const excluded = (text: SearchedText): boolean =>
      narrowed !== null && narrowed.held.has(text.revision) && narrowed.answer.kind === 'narrowed' && !narrowed.answer.keys.has(text.key);
    const matches = texts.filter(text => !excluded(text)).map(text => ({ text, at: text.text.indexOf(query) })).filter(match => match.at >= 0);
    refuseBeyond(offset, matches.length);
    return { found: matches.slice(offset, offset + limit), total: matches.length, unindexed: latest.length - (narrowed === null ? 0 : narrowed.held.size) };
  }

  /**
   * Brings the index up to date within the bounds of a call, then asks it one question about the revisions it holds.
   * What it holds is read in the transaction of the question, since another session may replace an episode's
   * documents at any other time. Null where the session has no index; a refusal of the question itself is thrown.
   */
  private ask<T>(latest: readonly Revision[], question: (index: SearchIndex, held: ReadonlySet<Revision>) => T): { readonly held: ReadonlySet<Revision>; readonly answer: T } | null {
    // A journal without an episode has nothing to index, and may have no directory to keep an index in.
    if (latest.length === 0) return null;
    if (this.state.kind === 'unopened') {
      try { this.state = { kind: 'open', index: this.ports.open(this.directory) }; }
      catch (error) { this.fail(error); }
    }
    if (this.state.kind !== 'open') return null;
    const { index } = this.state;
    try { this.bringUpToDate(index, latest); }
    catch (error) { this.fail(error); return null; }
    try {
      return index.transaction(() => {
        const held = new Set(latest.filter(revision => index.digestOf(titleKey(revision.episodeId)) === revisionDigest(revision)));
        return { held, answer: question(index, held) };
      });
    } catch (error) {
      if (error instanceof SearchRefusal) throw error;
      this.fail(error);
      return null;
    }
  }

  /** Puts the latest revisions that the index does not hold, the newest first, an episode a transaction. */
  private bringUpToDate(index: SearchIndex, latest: readonly Revision[]): void {
    const started = this.ports.now();
    let put = 0;
    for (const revision of latest) {
      if (put === MAX_EPISODES_INDEXED_A_CALL || this.ports.now() - started >= INDEXING_BUDGET_MILLISECONDS) return;
      const digest = revisionDigest(revision);
      if (index.digestOf(titleKey(revision.episodeId)) === digest) continue;
      index.transaction(() => {
        for (const { key, text } of searchedTexts(revision)) index.put({ key, digest, text });
        // The revision that was held may have had more claims.
        let position = revision.claims.length;
        while (index.remove(claimKey(revision.episodeId, position))) position++;
      });
      put++;
    }
  }

  private fail(error: unknown): void {
    this.close();
    this.state = { kind: 'failed', reason: String(error) };
  }
}

/** A page of the index's ranking. An offset beyond its hits is no refusal here: what was read from the journal follows them. */
function rankedPage(index: SearchIndex, query: string, keys: ReadonlySet<string>, offset: number, limit: number): WordPage {
  try { return index.words(query, { kind: 'keys', keys }, { limit, offset }); }
  catch (error) {
    if (error instanceof SearchRefusal && error.reason.kind === 'offset-beyond-total') return { hits: [], total: error.reason.total };
    throw error;
  }
}

/** An empty page has one meaning, as in the engine: nothing holds what was asked. */
function refuseBeyond(offset: number, total: number): void {
  if (offset > 0 && offset >= total) throw new Error(`find refused: the offset ${offset} is beyond the ${total} hits`);
}
