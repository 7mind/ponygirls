import type { PartKind, Body } from './parts.ts';
import type { Origin, Setting } from './setting.ts';

// What the tool asks of the index and what it gets: plain data, since a question is answered in a thread of its own.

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
/** How much text `read` gives before a place and after it, and how many parts of one entry. */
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
  /** Sessions that started at this instant or later, and before that one; in milliseconds. */
  readonly after: number | null;
  readonly before: number | null;
}

export type Question =
  | { readonly kind: 'find'; readonly query: string; readonly mode: Mode; readonly filter: Filter; readonly limit: number; readonly offset: number; readonly setting: Setting }
  | { readonly kind: 'list'; readonly filter: Filter; readonly limit: number; readonly offset: number; readonly setting: Setting }
  | { readonly kind: 'read'; readonly session: string; readonly place: string | null; readonly direction: Direction; readonly setting: Setting };

export interface SessionShown {
  readonly session: string;
  readonly name: string | null;
  /** The beginning of the first prompt, where the session has no name and the prompt was found. */
  readonly prompt: string | null;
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
  /** What `read` takes to show the passage in its place. */
  readonly place: string;
  /** Null where the passage's text can no longer be read from the session file. */
  readonly kind: PartKind | null;
  readonly excerpt: string | null;
  /** How many more passages of the session match, in each index; null where the bound left no time to count. */
  readonly more: { readonly conversation: number; readonly activity: number } | null;
}

export interface Found {
  readonly kind: 'found';
  readonly hits: readonly Hit[];
  /** Sessions that match: all of them where `exact`, else those found before the bound. */
  readonly sessions: number;
  readonly exact: boolean;
  /** The bound ended the search before this page was full: the hits are the first of the page, in their order. */
  readonly cut: boolean;
  /** `literal`: candidates of the index, in sessions that are no hit so far, that were not compared with their text; and
   *  candidates whose text could not be read. */
  readonly unchecked: number;
  readonly unreadable: number;
  readonly state: IndexState;
}

export interface Listed { readonly kind: 'listed'; readonly sessions: readonly SessionShown[]; readonly total: number; readonly state: IndexState }

export interface PartShown { readonly kind: PartKind; readonly text: string; readonly cutBytes: number }
export interface EntryShown { readonly place: string; readonly timestamp: string | null; readonly parts: readonly PartShown[]; readonly partsLeftOut: number; readonly asked: boolean }
export interface ReadOut {
  readonly kind: 'read';
  readonly session: SessionShown;
  readonly entries: readonly EntryShown[];
  /** What `read` takes with `direction` `before` and `after` to go on; null at that end of the session. */
  readonly earlier: string | null;
  readonly later: string | null;
  readonly state: IndexState;
}

export interface Refused { readonly kind: 'refused'; readonly reason: string }
export type Answer = Found | Listed | ReadOut | Refused;
