import { MAX_CHUNK_BYTES, MAX_QUERY_UNITS, MAX_WORD_BYTES, SearchRefusal, fold, openSearchIndex, parts, runs, spaced, words, type Scope, type SearchIndex, type Synchronous } from '@ponygirls/pi-search';
import type { Revision } from './model.ts';

/** The index of a project's journal lives in the directory of this name beside the journal. */
export const SEARCH_DIRECTORY_NAME = 'search';
/** How many episodes one `find` may put into the index; the others are read from the journal in that call. */
export const MAX_EPISODES_INDEXED_A_CALL = 64;
/** How long one `find` may go on bringing the index up to date, in milliseconds. */
export const INDEXING_BUDGET_MILLISECONDS = 100;
/** What an episode's documents are made of. Another number makes every indexed episode one the index does not hold. */
const DOCUMENT_SCHEME = 1;
const EVERY_DOCUMENT: Scope = { kind: 'all' };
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
/** A text that holds what was asked, and where in it that begins: the literal, or the first word that the query asks for. */
export interface Found { readonly text: SearchedText; readonly at: number }
export interface FoundPage {
  readonly found: readonly Found[];
  readonly total: number;
  /** The episodes that were read from the journal because the index did not hold their latest revision. */
  readonly unindexed: number;
}

/** The title and the claims of a revision as documents of the index. A position holds no space, so the episode's id is all that follows it. */
export function searchedTexts(revision: Revision): SearchedText[] {
  return [
    { revision, claim: null, key: titleKey(revision.episodeId), text: revision.title },
    ...revision.claims.map((claim, position) => ({ revision, claim: position, key: claimKey(revision.episodeId, position), text: claim.text })),
  ];
}
const TITLE_KEY_PREFIX = 'title ';
const CLAIM_KEY = /^claim (\d+) (.*)$/s;
function titleKey(episodeId: string): string { return `${TITLE_KEY_PREFIX}${episodeId}`; }
function claimKey(episodeId: string, position: number): string { return `claim ${position} ${episodeId}`; }
/** The digest of every document of an episode names the revision they were made from. */
export function revisionDigest(revision: Revision): string { return `${DOCUMENT_SCHEME}:${revision.revision}`; }
const DIGEST = /^(\d+):(\d+)$/;
/** Whether a digest that the index holds names a later revision than `revision`, under this scheme of documents. */
function ofLaterRevision(digest: string | null, revision: Revision): boolean {
  const named = digest === null ? null : DIGEST.exec(digest);
  return named !== null && Number(named[1]) === DOCUMENT_SCHEME && Number(named[2]) > revision.revision;
}
/** What a document's key names: an episode's title (`claim` null) or its claim at a position; null for a key that is none of these. */
export function placeOf(key: string): { readonly episodeId: string; readonly claim: number | null } | null {
  if (key.startsWith(TITLE_KEY_PREFIX)) return { episodeId: key.slice(TITLE_KEY_PREFIX.length), claim: null };
  const claim = CLAIM_KEY.exec(key);
  return claim === null ? null : { episodeId: claim[2], claim: Number(claim[1]) };
}

/** The engine finds chunks, each by its own words. Only a text of one chunk is found by the index whenever it holds every word. */
function oneChunk(text: string): boolean { return Buffer.byteLength(text, UTF8) <= MAX_CHUNK_BYTES; }

/** What one run of word characters of a query asks for: its words, or its parts where they are other words. */
export interface RunForms { readonly words: readonly string[]; readonly parts: readonly string[] | null }
function withinLimit(word: string): boolean { return Buffer.byteLength(word, UTF8) <= MAX_WORD_BYTES; }
/** A query as the engine reads it, refused where the engine refuses it. */
export function askedForms(query: string): RunForms[] {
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
/**
 * Whether a text holds every run of a query, by the words the engine indexes of a chunk that is the whole text: its
 * words and its parts, without those above the limit. No form that `askedForms` returns is above the limit, so a
 * word above it is never looked for and is not sorted out here. A query that the words alone satisfy is satisfied
 * by the words and the parts, so the parts are cut only where the words do not suffice.
 */
function holds(text: string, asked: readonly RunForms[]): boolean {
  const whole = words(text);
  const satisfiedBy = (held: readonly string[]): boolean =>
    asked.every(run => run.words.every(word => held.includes(word)) || (run.parts !== null && run.parts.every(part => held.includes(part))));
  return satisfiedBy(whole) || satisfiedBy([...whole, ...parts(text)]);
}
/** A text derived from a source text, with the unit of the source that each of its UTF-16 units begins at. */
interface Derived { readonly text: string; readonly starts: readonly number[] }
/** The spaced form. `spaced` only ever puts a space between two word characters, so a unit that is not the source's next one is such a space. */
function spacedForm(source: Derived): Derived {
  const text = spaced(source.text);
  const starts: number[] = [];
  let at = 0;
  for (let unit = 0; unit < text.length; unit++) starts.push(source.starts[text.charCodeAt(unit) === source.text.charCodeAt(at) ? at++ : at]);
  return { text, starts };
}
/** The fold, taken of the whole text as the index takes it. A code point folds to as many units within a text as alone: its neighbours only decide which small sigma a capital one becomes. */
function foldedForm(source: Derived): Derived {
  const text = fold(source.text);
  const starts: number[] = [];
  let at = 0;
  for (const point of source.text) {
    for (let units = fold(point).length; units > 0; units--) starts.push(source.starts[at]);
    at += point.length;
  }
  if (starts.length !== text.length) throw new Error('The fold of a text is not the folds of its code points');
  return { text, starts };
}
/** Where in the source the words of a derived text begin that the query asks for. */
function askedStarts(derived: Derived, wanted: ReadonlySet<string>): number[] {
  const found: number[] = [];
  let from = 0;
  for (const word of runs(derived.text)) {
    // Only characters that belong to no word stand between two runs, so the next place of a run's text is the run.
    const at = derived.text.indexOf(word, from);
    from = at + word.length;
    if (wanted.has(word)) found.push(derived.starts[at]);
  }
  return found;
}
/**
 * Where in a text the first word begins that the query asks for, cut as the index cuts a text: the words of its fold
 * and the words of the fold of its spaced form. A text that holds the query has such a word.
 */
function firstAsked(text: string, asked: readonly RunForms[]): number {
  const wanted = new Set(asked.flatMap(run => [...run.words, ...(run.parts === null ? [] : run.parts)]));
  const written: Derived = { text, starts: Array.from({ length: text.length }, (_, at) => at) };
  return Math.min(...askedStarts(foldedForm(written), wanted), ...askedStarts(foldedForm(spacedForm(written)), wanted));
}

/** What one read of the index came to: the answer over the revisions it holds, or, where it is behind the journal, those revisions alone. */
type IndexRead<T> =
  | { readonly kind: 'answered'; readonly held: ReadonlySet<Revision>; readonly answer: T }
  | { readonly kind: 'behind'; readonly held: ReadonlySet<Revision> };

type IndexState = { readonly kind: 'unopened' } | { readonly kind: 'open'; readonly index: SearchIndex } | { readonly kind: 'failed'; readonly reason: string };

/**
 * The search over the latest revisions of one project's journal, through the text index beside the journal.
 *
 * The index is derived from the journal and shared by the sessions of the project. Which revision of an episode it
 * holds is the digest of the episode's documents, so every `find` asks the index itself what it holds, all digests in
 * one statement, and trusts no memory of its own. An episode whose latest revision the index does not hold when the
 * question is asked is read from the journal instead, so an answer never depends on how much the index holds.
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

  /** Why the session has no index; null while none failed. */
  failure(): string | null {
    return this.state.kind === 'failed' ? this.state.reason : null;
  }

  /** One line for the status text. */
  statusLine(): string {
    if (this.state.kind === 'failed') return `Recall search index: failed (${this.state.reason}). find reads the journal itself; the index is derived data in ${this.directory}.`;
    return `Recall search index: ${this.state.kind === 'open' ? 'open' : 'not opened in this session'} (${this.directory}).`;
  }

  /** The index names the texts that can hold every word; each of those, and every text it cannot answer for, is read and held to the word rule. */
  private words(latest: readonly Revision[], query: string, offset: number, limit: number): FoundPage {
    const asked = askedForms(query);
    const texts = latest.flatMap(searchedTexts);
    // Every document of the index that holds the words is named, in one statement. The index answers for a text of
    // one chunk of a revision it holds, and only such a text is left out for not being named, so naming the others too
    // changes no answer, and the index is spared a scope of every key of the journal.
    const narrowed = this.ask(latest, index => index.wordKeys(query, EVERY_DOCUMENT));
    const excluded = (text: SearchedText): boolean =>
      narrowed !== null && narrowed.held.has(text.revision) && !narrowed.answer.has(text.key) && oneChunk(text.text);
    const matches = texts.filter(text => !excluded(text) && holds(text.text, asked));
    const found = pageOf(matches, offset, limit).map(text => ({ text, at: firstAsked(text.text, asked) }));
    return { found, total: matches.length, unindexed: latest.length - (narrowed === null ? 0 : narrowed.held.size) };
  }

  /** The index names the texts that can hold the literal; each of those, and every text it does not hold, is read. */
  private literal(latest: readonly Revision[], query: string, offset: number, limit: number): FoundPage {
    const texts = latest.flatMap(searchedTexts);
    const narrowed = this.ask(latest, (index, held) =>
      index.literalCandidates(query, { kind: 'keys', keys: new Set(texts.filter(text => held.has(text.revision)).map(text => text.key)) }));
    const excluded = (text: SearchedText): boolean =>
      narrowed !== null && narrowed.held.has(text.revision) && narrowed.answer.kind === 'narrowed' && !narrowed.answer.keys.has(text.key);
    const matches = texts.filter(text => !excluded(text)).map(text => ({ text, at: text.text.indexOf(query) })).filter(match => match.at >= 0);
    return { found: pageOf(matches, offset, limit), total: matches.length, unindexed: latest.length - (narrowed === null ? 0 : narrowed.held.size) };
  }

  /**
   * Brings the index up to date within the bounds of a call, then asks it one question about the revisions it holds.
   * What it holds is read in the read transaction of the question, since another session may replace an episode's
   * documents at any other time; a read takes no write lock, so two sessions that ask at one moment do not wait for
   * each other. An index that holds every latest revision is read once. One that is behind is read for what it
   * holds, given the revisions that the call's bounds allow, and read again for the question. Null where the session
   * has no index; a refusal of the question itself is thrown.
   */
  ask<T>(latest: readonly Revision[], question: (index: SearchIndex, held: ReadonlySet<Revision>) => T): { readonly held: ReadonlySet<Revision>; readonly answer: T } | null {
    // A journal without an episode has nothing to index, and may have no directory to keep an index in.
    if (latest.length === 0) return null;
    if (this.state.kind === 'unopened') {
      try { this.state = { kind: 'open', index: this.ports.open(this.directory) }; }
      catch (error) { this.fail(error); }
    }
    if (this.state.kind !== 'open') return null;
    const { index } = this.state;
    const first = this.reading(index, (): IndexRead<T> => {
      const held = heldRevisions(index, latest);
      return held.size < latest.length ? { kind: 'behind', held } : { kind: 'answered', held, answer: question(index, held) };
    });
    if (first === null) return null;
    if (first.kind === 'answered') return { held: first.held, answer: first.answer };
    try { this.bringUpToDate(index, latest, first.held); }
    catch (error) { this.fail(error); return null; }
    return this.reading(index, () => {
      const held = heldRevisions(index, latest);
      return { held, answer: question(index, held) };
    });
  }

  /** One read transaction of the index. A refusal of the question is thrown; any other failure is the index's, and the answer is null. */
  private reading<R>(index: SearchIndex, body: () => Synchronous<R>): R | null {
    try { return index.read(body); }
    catch (error) {
      if (error instanceof SearchRefusal) throw error;
      this.fail(error);
      return null;
    }
  }

  /**
   * Puts the latest revisions that are not among `held`, the newest first, an episode a transaction. The time and the
   * number of episodes of a call are spent on these alone: a held revision costs no question and no look at the clock.
   * `held` is of a read that has ended, so the index is asked again about each revision that is to be put, before its
   * transaction (so that no write lock is taken for one that another session put meanwhile) and inside it. Only an
   * episode that this call put counts among the episodes of the call: not one that the index was found to hold, and
   * not one that it holds under a later revision.
   */
  private bringUpToDate(index: SearchIndex, latest: readonly Revision[], held: ReadonlySet<Revision>): void {
    const started = this.ports.now();
    let put = 0;
    for (const revision of latest) {
      if (held.has(revision)) continue;
      if (put === MAX_EPISODES_INDEXED_A_CALL || this.ports.now() - started >= INDEXING_BUDGET_MILLISECONDS) return;
      if (holdsRevision(key => index.digestOf(key), revision)) continue;
      const digest = revisionDigest(revision);
      const wasPut = index.transaction((): boolean => {
        const texts = searchedTexts(revision);
        const heldNow = texts.map(({ key }) => index.digestOf(key));
        // Another session may have read a later revision of the episode than this call did. Its documents are left as
        // they are: a document of the index never goes back to an earlier revision, so a digest that is the same at
        // two moments was the same in between.
        if (heldNow.some(heldDigest => ofLaterRevision(heldDigest, revision))) return false;
        // Or it put this revision after the question before the transaction.
        if (heldNow.every(heldDigest => heldDigest === digest)) return false;
        for (const { key, text } of texts) index.put({ key, digest, text });
        // The revision that was held may have had more claims.
        let position = revision.claims.length;
        while (index.remove(claimKey(revision.episodeId, position))) position++;
        return true;
      });
      if (wasPut) put++;
    }
  }

  private fail(error: unknown): void {
    this.close();
    this.state = { kind: 'failed', reason: String(error) };
  }
}

/** Whether an index that holds these digests holds a revision: every one of its documents is there under the revision's digest. `digestOf` gives the digest held under a key, if any. */
function holdsRevision(digestOf: (key: string) => string | null | undefined, revision: Revision): boolean {
  const digest = revisionDigest(revision);
  return digestOf(titleKey(revision.episodeId)) === digest && revision.claims.every((_, position) => digestOf(claimKey(revision.episodeId, position)) === digest);
}

/** The revisions of `latest` that the index holds, by one reading of all its digests. Inside a read of the caller's it is of that read's state. */
export function heldRevisions(index: SearchIndex, latest: readonly Revision[]): ReadonlySet<Revision> {
  const digests = index.digests();
  return new Set(latest.filter(revision => holdsRevision(key => digests.get(key), revision)));
}

/** A page of what was found, in the journal's order. An empty page has one meaning, as in the engine: nothing holds what was asked. */
function pageOf<T>(matches: readonly T[], offset: number, limit: number): T[] {
  if (offset > 0 && offset >= matches.length) throw new Error(`find refused: the offset ${offset} is beyond the ${matches.length} hits`);
  return matches.slice(offset, offset + limit);
}
