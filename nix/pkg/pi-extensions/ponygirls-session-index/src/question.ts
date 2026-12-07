import type { Instant } from './dates.ts';
import type { PartKind, Body } from './parts.ts';
import type { Origin, Setting } from './setting.ts';

// What the tool asks of the index and what it gets: plain data, since a question is answered in a process of its own.

/** A question that has not ended after this long is ended, and answered as such. */
export const QUESTION_BOUND_MILLISECONDS = 4_000;
/** The share of the bound after which a question stops what it can stop (checking candidates, counting sessions)
 *  and says what it left: the rest of the bound is for the engine's call that is running then. */
export const CHECKING_SHARE = 0.75;

export const DEFAULT_LIMIT = 10;
export const MAX_LIMIT = 20;
/** An excerpt of a hit, a part of a message that is read, and a tool's result there, are cut at these lengths. */
export const EXCERPT_CHARACTERS = 300;
export const PART_BYTES = 2_000;
export const RESULT_BYTES = 1_000;
/** How much text `read` gives before a place and after it, and how many parts of one entry. Of the part that a
 *  place names, a quarter of its share stands before the passage. */
export const ANCHOR_LEAD_SHARE = 0.25;
export const READ_BYTES_EACH_WAY = 6_000;
export const PARTS_AN_ENTRY = 8;
/** How much of a session's first prompt stands for a name it does not have, and how far into the file it is looked for. */
export const PROMPT_CHARACTERS = 80;
export const PROMPT_SCAN_BYTES = 8 << 20;

export type Mode = 'words' | 'literal';
export const MODES: readonly Mode[] = ['words', 'literal'];
export type Direction = 'around' | 'before' | 'after';
export const DIRECTIONS: readonly Direction[] = ['around', 'before', 'after'];

/** Which sessions a question is about. Every member narrows; null leaves that member out. */
export interface Filter {
  readonly project: string | null;
  readonly session: string | null;
  /** Sessions that started at this instant or later, and before that one. */
  readonly after: Instant | null;
  readonly before: Instant | null;
}

/** What every question carries: the account's setting, and the file of the session that asks, where it has one. */
interface Asker { readonly setting: Setting; readonly ownFile: string | null }
/** A page after the first names the view that the page before it gave, which names the sessions given so far.
 *  The page is given where those are the sessions that stand before it now, and refused otherwise: it would
 *  repeat or skip sessions. */
interface Paged { readonly filter: Filter; readonly limit: number; readonly offset: number; readonly view: string | null }

/** The mode of `find` that ranks by meaning and words together. It is a question of its own kind (`rank`): it
 *  needs the account's embedding service and claims other things than a search by words or by an exact text. */
export const RANKING_MODE = 'hybrid';

export type Question =
  | ({ readonly kind: 'find'; readonly query: string; readonly mode: Mode } & Paged & Asker)
  /** `agentDirectory`: the directory whose search settings name the embedding service. */
  | ({ readonly kind: 'rank'; readonly query: string; readonly agentDirectory: string } & Paged & Asker)
  | ({ readonly kind: 'list' } & Paged & Asker)
  | ({ readonly kind: 'read'; readonly session: string; readonly place: string | null; readonly direction: Direction } & Asker);

export interface SessionShown {
  readonly session: string;
  readonly name: string | null;
  /** The beginning of the first prompt, where the session has no name and the prompt is read back as indexed. */
  readonly prompt: string | null;
  /** Whether it is the file of the session that asks. */
  readonly own: boolean;
  readonly started: string | null;
  readonly lastEntry: string | null;
  readonly bytes: number;
  readonly project: string | null;
  readonly origin: Origin;
  readonly governing: string | null;
}

/** How far the index is from holding everything: an answer is whole only where `built` holds and nothing is left. */
export interface IndexState {
  readonly built: boolean;
  readonly unread: { readonly files: number; readonly bytes: number };
  readonly activityMissing: { readonly files: number; readonly bytes: number };
  readonly activityToRemove: number;
  readonly retired: number;
}

export interface Hit {
  readonly session: SessionShown;
  readonly body: Body;
  /** What `read` takes to show the passage in its place: the part's key, and where in the part the passage is. */
  readonly place: string;
  /** Null where the passage's text can no longer be read from the session file. */
  readonly kind: PartKind | null;
  /** By words in one line, each run of white space one space; by an exact text as written, white space too. */
  readonly excerpt: string | null;
  /** How many more parts of the session match, in each index; null where that is not known: the bound left no
   *  time to count, or a candidate of the session could not be read back. */
  readonly more: { readonly conversation: number; readonly activity: number } | null;
}

export interface Found {
  readonly kind: 'found';
  readonly hits: readonly Hit[];
  /** Sessions that match: all of them where `exact`, else those found. */
  readonly sessions: number;
  /** The session that asks is one of the `sessions` counted, on this page or another. */
  readonly ownAmong: boolean;
  readonly exact: boolean;
  /** What the next page of this question names: the sessions given up to this page's end. */
  readonly view: string;
  /** The bound ended the search before this page was full: the hits are the first of the page, in their order. */
  readonly cut: boolean;
  /** `literal`: candidates of the index that were not compared with their text; candidates whose text could not
   *  be read back; and how many of both are in sessions that are no hit: each of those could be a session that the
   *  answer lacks, so the count is exact only where there is none. */
  readonly unchecked: number;
  readonly unreadable: number;
  readonly undecided: number;
  readonly state: IndexState;
}

/** A session of a ranking, with its best passage there. */
export interface RankedHit {
  readonly session: SessionShown;
  /** What `read` takes to show the passage in its place, as a hit of `find` has it. */
  readonly place: string;
  /** Null where the passage's text can no longer be read from the session file. */
  readonly kind: PartKind | null;
  readonly excerpt: string | null;
  /** How many of the ranked passages are of this session, the one shown among them. */
  readonly passages: number;
}

/** The answer of the mode `hybrid`: a ranking of passages of the conversation, a session placed by its best one.
 *  It is no count of what matches: it holds the best `passages` passages, at most `window`, and their sessions. */
export interface Ranked {
  readonly kind: 'ranked';
  readonly hits: readonly RankedHit[];
  /** The sessions that the ranked passages are of. */
  readonly sessions: number;
  readonly passages: number;
  readonly window: number;
  /** The session that asks is one of the `sessions`, on this page or another. */
  readonly ownAmong: boolean;
  readonly view: string;
  /** Passages of the sessions asked about that have a vector and were not ranked by meaning: the saved graph does
   *  not hold their vectors yet. Exact for this question. */
  readonly notRanked: number;
  /** Whether the embedding of the conversation is complete, as the worker recorded it; a passage without a
   *  vector is ranked by its words only. `unembedded`: how many passages of the whole conversation index, not of
   *  this question's sessions, had no vector when the worker last counted, `countedAgo` milliseconds before
   *  this answer; both null where it has not counted. */
  readonly embedding: { readonly complete: boolean; readonly unembedded: number | null; readonly countedAgo: number | null };
  /** The model that the vectors are of, as the embedding service names it. */
  readonly model: string;
  readonly state: IndexState;
}

export interface Listed {
  readonly kind: 'listed';
  readonly sessions: readonly SessionShown[];
  readonly total: number;
  /** The session that asks is one of the `total`, on this page or another. */
  readonly ownAmong: boolean;
  readonly view: string;
  readonly state: IndexState;
}

/** A part as far as it is shown: `skippedBytes` before the text and `cutBytes` after it are left out. `asked`: the
 *  part that the place names; its text is shown around the passage. */
export interface PartShown { readonly kind: PartKind; readonly text: string; readonly skippedBytes: number; readonly cutBytes: number; readonly asked: boolean }
export interface EntryShown { readonly place: string; readonly timestamp: string | null; readonly parts: readonly PartShown[]; readonly partsLeftOut: number; readonly asked: boolean }
export interface ReadOut {
  readonly kind: 'read';
  readonly session: SessionShown;
  /** The place was a hit's, and the passage of that hit is no longer in the session file as it was indexed: the
   *  entries are the session's text at that place as it is now, and none of them is marked. */
  readonly passageGone: boolean;
  readonly entries: readonly EntryShown[];
  /** What `read` takes with `direction` `before` and `after` to go on; null at that end of the session. */
  readonly earlier: string | null;
  readonly later: string | null;
  readonly state: IndexState;
}

export interface Refused { readonly kind: 'refused'; readonly reason: string }
export type Answer = Found | Ranked | Listed | ReadOut | Refused;
