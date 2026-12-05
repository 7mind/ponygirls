import type { SearchSort, SearchSortField } from "./api";
import { appendFilter, conjoinTerms, filterTerm, type DirectiveMode } from "./query-edit.ts";

/**
 * The order of a list. `relevance`: no column is in force, so the answer is in relevance order when the query has
 * search text and by Modified, newest first, when it has none. `column`: that column and direction, never relevance.
 */
export type ListOrder = { readonly kind: "relevance" } | { readonly kind: "column"; readonly sort: SearchSort };
export const BY_RELEVANCE: ListOrder = { kind: "relevance" };

export interface BrowseState {
  query: string;
  order: ListOrder;
  migrationError: string | null;
}

/** The five navigation presets: each is a route (`#/<preset>`) whose default query is its preset expression. */
export type Preset = "browse" | "inbox" | "upstream" | "skills" | "archive";
export const PRESETS: Readonly<Record<Preset, { readonly label: string; readonly query: string }>> = {
  browse: { label: "Browse", query: "" },
  inbox: { label: "Inbox", query: "human-attention:required" },
  upstream: { label: "Upstream", query: "type:github-issue OR type:github-pr" },
  skills: { label: "Skill drafts", query: "type:skill-draft" },
  archive: { label: "Archive", query: "archived:true" },
};
export const PRESET_ORDER: readonly Preset[] = ["browse", "inbox", "upstream", "skills", "archive"];

export const SEARCH_PATH = "search";
export const SEARCH_LABEL = "Search";
const SEARCH_HASH = `#/${SEARCH_PATH}`;

/** A view of one query: the list of a preset, or the cards of Search (`#/search?q=`), which have no column order. */
export type View = { readonly presentation: "list"; readonly preset: Preset } | { readonly presentation: "cards" };
export const SEARCH_VIEW: View = { presentation: "cards" };
/** The list that the cards of a query switch to. */
const LIST_OF_SEARCH: Preset = "browse";

export const DEFAULT_SORT: SearchSort = { field: "modified-at", direction: "desc" };
const SORT_FIELDS: readonly SearchSortField[] = ["key", "title", "project", "type", "status", "importance", "human-attention", "modified-at", "revision"];
/** Members of the routes before every filter became a term of the query: Browse's, and those of the earlier Search view. */
const LEGACY_LIST_PARAMS: readonly string[] = ["project", "tag", "archive"];
const LEGACY_SEARCH_PARAMS: readonly string[] = ["mode", "project", "archived"];
const LEGACY_SEARCH_MODES: readonly DirectiveMode[] = ["lexical", "semantic", "hybrid"];
const LEGACY_SEARCH_ARCHIVED = "true";
const migrationError = (label: string) =>
  `Cannot safely migrate legacy URL filters into this query. No search was run. Open ${label} to reset, or complete the query in the original URL.`;

export function isSearchHash(hash: string): boolean {
  return hash === SEARCH_HASH || hash.startsWith(`${SEARCH_HASH}?`);
}

export function viewLabel(view: View): string {
  return view.presentation === "cards" ? SEARCH_LABEL : PRESETS[view.preset].label;
}

function paramsOf(hash: string): URLSearchParams {
  const start = hash.indexOf("?");
  return new URLSearchParams(start === -1 ? "" : hash.slice(start + 1));
}

export function readBrowseState(hash: string, preset: Preset): BrowseState {
  const params = paramsOf(hash);
  const original = params.get("q") ?? PRESETS[preset].query;
  const project = (params.get("project") ?? "").trim();
  const tag = (params.get("tag") ?? "").trim();
  const archive = params.get("archive");
  const filters = [
    { field: "project", value: project },
    { field: "tag", value: tag },
    { field: "archived", value: archive === "show" ? "all" : archive === "only" ? "true" : "" },
  ].filter(({ value }) => value !== "");
  let query = original;
  let failure: string | null = null;
  for (const { field, value } of filters) {
    const next = appendFilter(query, field, value);
    if (next === null) { query = original; failure = migrationError(PRESETS.browse.label); break; }
    query = next;
  }
  const candidate = params.get("sort");
  const direction = params.get("direction");
  if (candidate === null && direction === null) return { query, migrationError: failure, order: BY_RELEVANCE };
  const field = SORT_FIELDS.find((field) => field === candidate) ?? DEFAULT_SORT.field;
  return {
    query, migrationError: failure,
    order: { kind: "column", sort: { field, direction: direction === "asc" || direction === "desc" ? direction : field === "modified-at" || field === "revision" ? "desc" : "asc" } },
  };
}

export function browseHash(state: BrowseState, preset: Preset): string {
  if (state.migrationError !== null) throw new Error("Cannot serialize a failed legacy URL migration.");
  const params = new URLSearchParams();
  if (state.query !== PRESETS[preset].query) params.set("q", state.query);
  if (state.order.kind === "column") {
    params.set("sort", state.order.sort.field);
    params.set("direction", state.order.sort.direction);
  }
  return `#/${preset}${params.size > 0 ? `?${params.toString()}` : ""}`;
}

/**
 * The Search route. A link of the earlier Search view (`#/search?q=&mode=&project=&archived=`) becomes one visible
 * query: its mode, project and archived members as terms, conjoined with the whole old text in parentheses. The old
 * text is not rewritten: what the unified language reads otherwise or refuses is the server's to say.
 */
function readSearchState(hash: string): BrowseState {
  const params = paramsOf(hash);
  const text = params.get("q") ?? "";
  const mode = LEGACY_SEARCH_MODES.find((candidate) => candidate === params.get("mode"));
  const project = params.get("project") ?? "";
  const terms = [
    ...(project === "" ? [] : [filterTerm("project", project)]),
    ...(params.get("archived") === LEGACY_SEARCH_ARCHIVED ? ["archived:all"] : []),
    ...(mode === undefined ? [] : [`mode:${mode}`]),
  ];
  if (terms.length === 0) return { query: text, order: BY_RELEVANCE, migrationError: null };
  const query = conjoinTerms(text, terms);
  return query === null ? { query: text, order: BY_RELEVANCE, migrationError: migrationError(SEARCH_LABEL) } : { query, order: BY_RELEVANCE, migrationError: null };
}

function searchHash(state: BrowseState): string {
  if (state.migrationError !== null) throw new Error("Cannot serialize a failed legacy URL migration.");
  return state.query === "" ? SEARCH_HASH : `${SEARCH_HASH}?${new URLSearchParams({ q: state.query }).toString()}`;
}

export function readViewState(hash: string, view: View): BrowseState {
  return view.presentation === "cards" ? readSearchState(hash) : readBrowseState(hash, view.preset);
}

export function viewHash(state: BrowseState, view: View): string {
  return view.presentation === "cards" ? searchHash(state) : browseHash(state, view.preset);
}

/**
 * Whether `hash` is a link of the earlier Search view that carries a text. That text was web-search syntax; it is now
 * read as a query, which can read it otherwise, and the view says so.
 */
export function carriesEarlierSearchText(hash: string): boolean {
  const params = paramsOf(hash);
  return LEGACY_SEARCH_PARAMS.some((name) => params.has(name)) && (params.get("q") ?? "").trim() !== "";
}

/** Whether `hash` has members of an earlier form of the view's route, which `readViewState` reads into the query. */
export function isLegacyHash(hash: string, view: View): boolean {
  const params = paramsOf(hash);
  return (view.presentation === "cards" ? LEGACY_SEARCH_PARAMS : LEGACY_LIST_PARAMS).some((name) => params.has(name));
}

/** The route of the other presentation with the query applied in `view`; null when none is applied. */
export function otherPresentationHash(applied: BrowseState, view: View): string | null {
  if (applied.migrationError !== null) return null;
  const state: BrowseState = { query: applied.query, order: BY_RELEVANCE, migrationError: null };
  return view.presentation === "cards" ? browseHash(state, LIST_OF_SEARCH) : searchHash(state);
}

function sameOrder(left: ListOrder, right: ListOrder): boolean {
  if (left.kind === "relevance" || right.kind === "relevance") return left.kind === right.kind;
  return left.sort.field === right.sort.field && left.sort.direction === right.sort.direction;
}

export function sameBrowseState(left: BrowseState, right: BrowseState): boolean {
  return left.query === right.query && left.migrationError === right.migrationError && sameOrder(left.order, right.order);
}
