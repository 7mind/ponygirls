// The unified search of the dashboard (`POST /api/v1/find`), which the list and the cards both show: what a view sends
// for each interaction and how it words an answer. Pure: no network, no React.
import type { Evidence, FindAnswer, FindQuery, SearchSort } from "./api";
import { DEFAULT_SORT, type BrowseState, type ListOrder } from "./browse-state.ts";
import { directiveOf, type DirectiveMode } from "./query-edit.ts";

/** The generated `RetrievalMode` values. */
export type RetrievalModeName = "Lexical" | "Semantic" | "Hybrid";
export const MODES: readonly RetrievalModeName[] = ["Lexical", "Semantic", "Hybrid"];

/** The closed set of fixed 503 `unavailable` messages of semantic/hybrid retrieval (haystack/docs/api.md). */
export const NOT_CONFIGURED = "semantic retrieval is not configured; lexical-only capability";
export const EMBEDDING_FAILED = "query embedding failed";
export const UNAVAILABLE_REASONS: readonly string[] = [NOT_CONFIGURED, EMBEDDING_FAILED];

export const PAGE_SIZE = 20;
/** Largest page the unified search serves (limit 1–100). */
const FIND_LIMIT_MAX = 100;
/** A score of the unified search: a plain decimal with exactly 30 fractional digits. */
export const SCORE_TEXT = /^(?:0|[1-9][0-9]*)\.[0-9]{30}$/;
const SCORE_DIGITS = 4;
const ELLIPSIS = "…";
/** The field whose entries name their place by a pointer; the other fields are their own place. */
const POINTED_FIELD = "fields";

/** One request of `state`: the applied text exactly, the column in force (Modified, newest first, when none is) and the relevance preference. */
export function findQuery(state: BrowseState, limit: number, cursor: string | undefined): FindQuery {
  return state.order.kind === "column" ? { query: state.query, limit, cursor, sort: state.order.sort, preferRelevance: false }
    : { query: state.query, limit, cursor, sort: DEFAULT_SORT, preferRelevance: true };
}

/** The limit of the chain that reloads `rows` loaded rows. A cursor binds the limit of its chain: later pages keep it. */
export function refreshLimit(rows: number): number {
  return Math.min(FIND_LIMIT_MAX, rows);
}

/**
 * What a refusal with one of the server's fixed reasons leads to. `refused`: the query names the mode; it is never
 * replaced, and loaded rows stay. `continuation`: a later page of a query that names none; the refusal is shown under
 * the loaded rows and nothing is asked by itself. The reader searches again from the first page, which the server
 * answers lexically with the reason or in hybrid mode again: a page of another ranking is never appended.
 * `outage`: a first page of a query that names none, which the server never refuses.
 */
export type Refusal = { readonly kind: "refused"; readonly mode: DirectiveMode } | { readonly kind: "continuation" } | { readonly kind: "outage" };

export function afterRefusal(query: string, later: boolean): Refusal {
  const directive = directiveOf(query);
  if (directive !== null) return { kind: "refused", mode: directive.mode };
  return later ? { kind: "continuation" } : { kind: "outage" };
}

/**
 * What an event of the live connection does to a view. A view that holds no answer because its search `failed` asks
 * again, whatever its query and wherever the reader has scrolled, and announces nothing. A column-ordered first page
 * at the top reloads in place, and a list the reader has scrolled or extended announces, whatever the event. A
 * relevance-ordered answer that is shown is never reloaded by itself: that would call the embedding endpoint at every
 * change of any record and reorder the rows under the reader. It announces what `mayHaveChanged` records: a changed
 * record, or a resynchronisation after the connection was not live for a time; the replacement of a connection that
 * stayed live missed nothing. While no column is in force and a first page is in flight, the answer may be a
 * relevance-ordered one, and the same holds.
 */
export function liveChange(answer: FindAnswer | null, failed: boolean, order: ListOrder, atTop: boolean, loaded: number, mayHaveChanged: boolean): "reload" | "announce" | "ignore" {
  if (failed) return "reload";
  const columnOrdered = answer === null ? order.kind === "column" : !answer.relevanceOrdered;
  if (columnOrdered) return atTop && loaded <= PAGE_SIZE ? "reload" : "announce";
  return mayHaveChanged ? "announce" : "ignore";
}

/** The counts of the live connection's events: all of them, and those after which records may have changed. */
export interface LiveCounts { readonly version: number; readonly changes: number }

/**
 * Whether a retained answer that is shown again announces a change: a relevance-ordered one when an event that
 * qualifies for its announcement arrived since it was retained, a column-ordered one after any event, as before.
 * `answer` null: cards before a query was applied, which show nothing that changed.
 */
export function changedSince(answer: FindAnswer | null, retained: LiveCounts, now: LiveCounts): boolean {
  if (answer === null) return false;
  return answer.relevanceOrdered ? retained.changes !== now.changes : retained.version !== now.version;
}

/** The column the table header marks: the one of the request while it is unanswered, none under a relevance-ordered answer. */
export function shownSort(order: ListOrder, answer: FindAnswer | null): SearchSort | null {
  if (answer !== null && answer.relevanceOrdered) return null;
  return order.kind === "column" ? order.sort : DEFAULT_SORT;
}

/** The line above the results of a query with search text: the mode that answered, whether the query named it, and what it selects. */
export interface ModeLine { readonly mode: DirectiveMode; readonly origin: "default" | "chosen"; readonly rule: string }

const WORDS_RULE = "records containing every word";
export function modeLine(answer: FindAnswer): ModeLine | null {
  if (answer.mode === undefined) return null;
  const origin = answer.defaulted ? "default" : "chosen";
  if (answer.mode === "Lexical") return { mode: "lexical", origin, rule: WORDS_RULE };
  if (answer.nearestPerText === undefined) throw new Error("a semantic or hybrid answer names how many nearest records it takes");
  const nearest = `the ${answer.nearestPerText} nearest in meaning`;
  return answer.mode === "Semantic" ? { mode: "semantic", origin, rule: nearest } : { mode: "hybrid", origin, rule: `${WORDS_RULE}, and ${nearest}` };
}

export const lexicalNotice = (reason: string) => `Hybrid search is not available on this server: ${reason}; showing lexical results`;
export const pendingNotice = (pending: number) =>
  `${pending} ${pending === 1 ? "record is" : "records are"} not yet indexed for semantic search; results may be incomplete`;

export const records = (count: number) => `${count} ${count === 1 ? "record" : "records"}`;

/**
 * The counter of a list with rows: of all the query selects in relevance order, else of what is loaded. At the end of a
 * chain all are loaded only when the last page's total names as many: pages are live views, and while the chain was
 * read a record may have entered the result behind the cursor, which is not among the loaded ones, or a loaded one may
 * have left it.
 */
export function loadedCounter(loaded: number, more: boolean, answer: FindAnswer): string {
  if (answer.total === undefined) return more ? `${loaded} loaded · more available` : `All ${records(loaded)} loaded`;
  return more || answer.total !== loaded ? `${records(answer.total)} · ${loaded} loaded` : `All ${records(loaded)} loaded`;
}

/** An excerpt as drawn: an ellipsis where the text goes on before or after it, and its marked ranges. */
export function excerptParts(entry: Evidence): Array<{ text: string; marked: boolean }> {
  const parts: Array<{ text: string; marked: boolean }> = [];
  let at = 0;
  for (const mark of entry.marks) {
    if (mark.start > at) parts.push({ text: entry.excerpt.slice(at, mark.start), marked: false });
    parts.push({ text: entry.excerpt.slice(mark.start, mark.end), marked: true });
    at = mark.end;
  }
  if (at < entry.excerpt.length) parts.push({ text: entry.excerpt.slice(at), marked: false });
  const first = parts[0];
  if (entry.cutBefore) { if (first !== undefined && !first.marked) first.text = `${ELLIPSIS}${first.text}`; else parts.unshift({ text: ELLIPSIS, marked: false }); }
  const last = parts.at(-1);
  if (entry.cutAfter) { if (last !== undefined && !last.marked) last.text = `${last.text}${ELLIPSIS}`; else parts.push({ text: ELLIPSIS, marked: false }); }
  return parts;
}

/** Where an entry matched: its field, and the pointer where the field has more than one string. */
export function evidencePlace(entry: Evidence): { field: string; pointer: string | null } {
  return { field: entry.field, pointer: entry.field === POINTED_FIELD && entry.pointer !== "" ? entry.pointer : null };
}

/** What a list row says before its first entry's excerpt. */
export function rowEvidenceLabel(entry: Evidence, currentRevision: number): string {
  const place = evidencePlace(entry);
  const earlier = entry.kind === "Meaning" && entry.revision !== currentRevision ? ` · revision ${entry.revision}` : "";
  return `${entry.kind} · ${place.field}${place.pointer === null ? "" : ` ${place.pointer}`}${earlier}`;
}

/** What a card says of the revision a `Meaning` entry was indexed at; null for words, which are those of the current revision. */
export function cardRevision(entry: Evidence, currentRevision: number): string | null {
  if (entry.kind !== "Meaning") return null;
  return entry.revision === currentRevision ? `revision ${entry.revision}` : `revision ${entry.revision} · the current revision is ${currentRevision}`;
}

/** A score as drawn: the answer's exact decimal text, cut. */
export function shortScore(score: string): string {
  if (!SCORE_TEXT.test(score)) throw new Error(`not a score of the unified search: ${score}`);
  return score.slice(0, score.indexOf(".") + 1 + SCORE_DIGITS);
}
