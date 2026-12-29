import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import { api, ApiError, AuthError, NetworkError, RetrievalUnavailable, summaryKey, type FindAnswer, type FoundPage, type FoundRecord, type SearchSort, type SearchSortField } from "./api";
import {
  BY_RELEVANCE, DEFAULT_SORT, otherPresentationHash, PRESETS, readViewState, sameBrowseState, viewHash, viewLabel,
  type BrowseState, type ListOrder, type Preset, type View,
} from "./browse-state";
import {
  afterRefusal, changedSince, findQuery, lexicalNotice, liveChange, loadedCounter, modeLine, PAGE_SIZE, pendingNotice, records, refreshLimit, shownSort, type LiveCounts,
} from "./find-state";
import { RecordCard, RecordRow } from "./Found";
import { useConnection, useLiveUpdates } from "./Live";
import { connectionLabel } from "./connection";
import { UiIcon } from "./Masthead";
import { QueryInput } from "./QueryInput";
import { appendField, appendFilter, DIRECTIVE_FIELD, directiveOf, directiveValueRange, filterTerm, hasArchiveSelector, hasConjunct, replaceDirective, toggleConjunct, type DirectiveMode } from "./query-edit";

// One query in two presentations (`POST /api/v1/find`): the list of a preset and the cards of Search. Both have the
// same query editor; the search mode is a term of the query (`mode:lexical`, `mode:semantic`, `mode:hybrid`).

/** The next page is requested when the end of the list comes this close to the viewport (the document scrolls). */
const PREFETCH_MARGIN = "0px 0px 240px 0px";
const SKELETON_ROWS = 14;
const SKELETON_CARDS = 4;
const SKELETON_CARD_LINES = 3;
/**
 * What a Search of the route shown (with the applied query) was started from: the settled first page the reader saw
 * (`firstPage`), compared with the answer so that an unchanged list says so, and the visit and user action it was
 * clicked in (`Confirmation`).
 */
interface Recheck { shown: string; visit: number; action: number }
/**
 * The "No changes" confirmation of one Search: shown only while this list is on screen in the same visit, no later
 * user Search or sort was made, its load is the latest settled one, and nothing newer (a load, a live change, a
 * rejected query) is shown. A response that settles after the visit ended applies its rows but never confirms.
 */
interface Confirmation { visit: number; action: number; load: number }
/** Where a chain of pages goes on: the cursor of its next page and the limit the cursor is bound to. */
interface Continuation { cursor: string; limit: number }
/**
 * first: a new query or sort (the list restarts), or the route shown searched again (`recheck`); append: the next page
 * of the chain; refresh: reload the first `rows` rows of the same query in place — rows stay until the new chain
 * arrives and the first visible row keeps its position (live updates, spec §5 rule 6).
 */
type Load = { kind: "first"; recheck: Recheck | null } | { kind: "append"; continuation: Continuation } | { kind: "refresh"; rows: number };
/**
 * The load whose failure is shown: its Retry repeats it. `refusal`: the server refused the load with one of its fixed
 * reasons, and no other mode was used; `mode` is the mode the query names, null for a later page of a query that
 * names none. `restart`: the page asked for cannot be asked again (the mode of its chain was refused for a query that
 * names none, or its cursor was), so only a search from the first page goes on.
 */
type Failure = { load: Load["kind"]; message: string; refusal: { mode: DirectiveMode | null; reason: string } | null; restart: boolean };
interface Anchor { key: string; top: number }
type Diagnostic = { message: string; start: number; end: number };
/**
 * A route this list showed before another query or sort replaced it (spec §5 rule 2). Only a settled search is kept:
 * `complete` — its settled chain (`continuation` undefined: the end was reached) with what its answer said of itself
 * (`answer` null: cards before a query is applied), an append or refresh failure exactly as shown, whether live
 * changes were pending, and where the reader was; `failed` — the initial search failed, with its
 * error and diagnostics exactly as shown. A route left while its initial search was in flight is not kept: it
 * searches again on return. Returning (Back, Forward, an address or link) restores a kept route without searching;
 * an explicit Search or sort runs anew. `counts` are the live connection's event counts when kept: later changes are
 * announced (`changedSince`).
 */
type Kept =
  | { tag: "complete"; found: FoundRecord[]; continuation: Continuation | undefined; answer: FindAnswer | null; failure: Failure | null; changesPending: boolean;
      counts: LiveCounts; pageTop: number; focus: Element | null }
  | { tag: "failed"; failure: Failure; diagnostics: Diagnostic[]; pageTop: number; focus: Element | null };
/** Settlement of the initial search of the route shown: only a settled route may be kept. */
type Phase = "loading" | "settled" | "failed";
const MAX_KEPT_ROUTES = 6;
const INVALID_QUERY = "Invalid search query.";
/** The server's code for a cursor it does not continue (haystack/docs/api.md). */
const CURSOR_REFUSED = "invalid-cursor";
const UNREACHABLE = "Server unreachable — the service may be down.";
/** What the cards offer before a query is applied. */
const EXAMPLES: readonly string[] = ["rollback of a failed deploy", "type:decision deploy", 'tag:nix "flake lock"', "mode:lexical project:ponygirls migration -draft"];

/** One table column; `hide` names the shared responsive class that drops it at narrower widths (spec §3.2). */
/** Skeleton cell of the loading state (mockup "loading"): bar widths as shared classes, `record` the icon tile + two lines. */
type Skeleton = "record" | "two-line" | "bar" | "short" | "full" | "none";
interface Column { label: string; sort: { field: SearchSortField; name: string } | null; col: string; hide: "" | "hide-md" | "hide-sm"; skeleton: Skeleton }
const COLUMNS: readonly Column[] = [
  { label: "Record", sort: { field: "title", name: "Record" }, col: "", hide: "", skeleton: "record" },
  { label: "Type", sort: { field: "type", name: "Type" }, col: "col-type", hide: "hide-sm", skeleton: "bar" },
  { label: "Project", sort: { field: "project", name: "Project" }, col: "col-project", hide: "hide-md", skeleton: "bar" },
  { label: "Tags", sort: null, col: "col-tags", hide: "hide-sm", skeleton: "full" },
  { label: "Attention", sort: { field: "human-attention", name: "Attention" }, col: "col-attn", hide: "hide-sm", skeleton: "none" },
  { label: "Importance", sort: { field: "importance", name: "Importance" }, col: "col-imp", hide: "hide-sm", skeleton: "short" },
  { label: "Modified", sort: { field: "modified-at", name: "Modified" }, col: "col-mod", hide: "", skeleton: "two-line" },
  { label: "Rev", sort: { field: "revision", name: "Revision" }, col: "col-rev", hide: "hide-md", skeleton: "none" },
];
/** Filter toggles of `userId`: on while their term is a conjunct of the draft (query-edit `hasConjunct`). */
const toggles = (userId: string): ReadonlyArray<{ label: string; term: string }> => [
  { label: "Needs review", term: PRESETS.inbox.query },
  { label: "Modified by me", term: filterTerm("modified-by", userId) },
  { label: "Archived", term: PRESETS.archive.query },
];
/** Lists of the records agents write to the activity namespace: they name it. */
const ACTIVITY_PRESETS: ReadonlySet<Preset> = new Set(["upstream", "skills"]);
const FIELD_INSERTERS: ReadonlyArray<{ field: string; hide: "" | "hide-md" }> = [
  { field: "type", hide: "" }, { field: "project", hide: "" }, { field: "tag", hide: "" }, { field: "status", hide: "" },
  { field: "importance", hide: "" }, { field: "modified-by", hide: "hide-md" }, { field: "created-by", hide: "hide-md" }, { field: DIRECTIVE_FIELD, hide: "" },
];
/** The first page of a list: its records at their revisions, and whether more follow. */
const firstPage = (found: readonly FoundRecord[], more: boolean) =>
  JSON.stringify([found.slice(0, PAGE_SIZE).map((record) => [summaryKey(record.summary), record.summary.revision]), more || found.length > PAGE_SIZE]);
const keyOf = (record: FoundRecord) => summaryKey(record.summary);
/** The name of the column a sort field belongs to, as its header button says it. */
function columnName(field: SearchSortField): string {
  for (const column of COLUMNS) if (column.sort !== null && column.sort.field === field) return column.sort.name;
  return field;
}
const capitalized = (text: string) => `${text.slice(0, 1).toUpperCase()}${text.slice(1)}`;
const defaultDirection = (field: SearchSortField): SearchSort["direction"] => field === "modified-at" || field === "revision" ? "desc" : "asc";
/** A column order as an address spells it, for the dependencies of an effect. */
const orderKey = (order: ListOrder) => order.kind === "column" ? `${order.sort.field}:${order.sort.direction}` : "";
const visible = (element: Element | null) => element !== null && element.getClientRects().length > 0;

function SkeletonCell({ shape }: { shape: Skeleton }) {
  switch (shape) {
    case "record": return <div className="rec"><span className="rec-icon" /><div className="grow"><span className="skeleton sk-60" /><span className="skeleton sk-30" /></div></div>;
    case "two-line": return <><span className="skeleton sk-60" /><span className="skeleton sk-30" /></>;
    case "bar": return <span className="skeleton sk-60" />;
    case "short": return <span className="skeleton sk-30" />;
    case "full": return <span className="skeleton" />;
    case "none": return null;
  }
}

/** The query with every diagnostic span marked, and clickable diagnostic items that jump to the offending UTF-16 span. */
function QueryDiagnostics({ id, query, diagnostics, onSelect }: { id?: string; query: string; diagnostics: readonly Diagnostic[]; onSelect?: (start: number, end: number) => void }) {
  const marked = (index: number) => diagnostics.some((d) => index >= d.start && index < Math.max(d.end, d.start + 1));
  const segments: Array<{ text: string; marked: boolean }> = [];
  // A span at the end of the query marks the position after it.
  const text = diagnostics.some((d) => d.start >= query.length) ? `${query} ` : query;
  for (let index = 0; index < text.length; index++) {
    const last = segments.at(-1);
    if (last !== undefined && last.marked === marked(index)) last.text += text[index];
    else segments.push({ text: text[index]!, marked: marked(index) });
  }
  return <div id={id} className="query-diag">
    <div aria-hidden="true">{segments.map((segment, index) => segment.marked ? <span key={index} className="diag-span">{segment.text}</span> : segment.text)}</div>
    <ul className="diag-caret" aria-label="Search errors">{diagnostics.map((d, index) => <li key={index}>
      <span>position {d.start + 1}: {d.message}</span>
      {onSelect !== undefined && <button type="button" className="link-button diag-jump" onClick={() => onSelect(d.start, Math.max(d.end, d.start))}>Select span</button>}
    </li>)}</ul>
  </div>;
}

/** The list's notice while the live connection is stale or offline (masthead tones; mockup "offline"): the rows stay. */
function ConnectionNotice() {
  const { stats, retry } = useConnection();
  const view = connectionLabel(stats, Date.now());
  if (view.tone !== "stale" && view.tone !== "offline") return null;
  return <div className="inline-notice">
    <div className="notice notice-warn notice-row" role="status"><UiIcon name="alert" /><div className="grow">
      <span className="notice-title">{view.label} — showing the last loaded data.</span> New changes will be announced, the list is not reset.</div>
      <button type="button" className="btn btn-sm" onClick={retry}>Reconnect now</button></div>
  </div>;
}

/** Opens the masthead indicator's connection details. */
function ConnectionDetailsButton() {
  const { details } = useConnection();
  return <button type="button" className="btn btn-sm btn-ghost" onClick={details.show}>Connection details</button>;
}

/** The List and Cards switch: each presentation as a link that carries the applied query; without one applied it leads nowhere. */
function PresentationSwitch({ view, applied, place }: { view: View; applied: BrowseState; place: "hide-sm" | "show-sm" }) {
  const here = applied.migrationError === null ? viewHash(applied, view) : null;
  const other = otherPresentationHash(applied, view);
  const cards = view.presentation === "cards";
  const href = (hash: string | null) => hash === null ? undefined : hash;
  return <div className={`segmented ${place}`} role="group" aria-label="Presentation">
    <a href={href(cards ? other : here)} aria-current={cards ? undefined : "true"}>List</a>
    <a href={href(cards ? here : other)} aria-current={cards ? "true" : undefined}>Cards</a>
  </div>;
}

export function Browse({ initial, view, earlierSearchText, active, userId, activityProjectId, onOpen, onAuthLost }: {
  initial: BrowseState;
  /** The list of a preset, or the cards of Search. */
  view: View;
  /** The route came from a link of the earlier Search view with a text, which is now read as a query. */
  earlierSearchText: boolean;
  /** This list is the view shown: not hidden behind another route or covered by the account page. */
  active: boolean;
  /** The signed-in user: "Modified by me". */
  userId: string;
  /** Where agents write upstream activity and skill drafts. */
  activityProjectId: string;
  onOpen: (key: string) => void;
  onAuthLost: () => void;
}) {
  const cards = view.presentation === "cards";
  const preset: Preset | null = view.presentation === "list" ? view.preset : null;
  const [query, setQuery] = useState(initial.query);
  const [order, setOrder] = useState<ListOrder>(initial.order);
  const [found, setFound] = useState<FoundRecord[]>([]);
  const [continuation, setContinuation] = useState<Continuation | undefined>(undefined);
  // What the answer shown says of itself; null until the first page of a route is there, and for cards before a query is applied.
  const [answer, setAnswer] = useState<FindAnswer | null>(null);
  const [diagnostics, setDiagnostics] = useState<Diagnostic[]>([]);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [busy, setBusy] = useState(true);
  const sequence = useRef(0);
  const composing = useRef(false);
  const blockedSearchPointer = useRef(false);
  const pending = useRef<number | null>(null);
  const following = useRef<Continuation | undefined>(undefined);
  const applied = useRef(initial);
  const table = useRef<HTMLTableElement>(null);
  const sentinel = useRef<HTMLDivElement>(null);
  const queryInput = useRef<HTMLInputElement | null>(null);
  const editedByShortcut = useRef(false);
  const syntax = useRef<HTMLDialogElement>(null);
  // The syntax dialog is rendered only while open: a closed one would still be found by its label ("Query syntax").
  const [syntaxOpen, setSyntaxOpen] = useState(false);
  const [changed, setChanged] = useState(false);
  const [confirmation, setConfirmation] = useState<Confirmation | null>(null);
  // Visits of this list: a new one starts each time it stops being the view on screen.
  const visit = useRef(0);
  useEffect(() => { if (!active) visit.current++; }, [active]);
  // User Searches and sorts, also those the analyzer rejects: numbered synchronously for the stamps, and held in state
  // so that a new one re-renders at once (a changed query waits for the analyzer before anything else changes).
  const action = useRef(0);
  const [actions, setActions] = useState(0);
  const act = () => { action.current++; setActions(action.current); };
  // The latest settled load or restored route.
  const settledLoad = useRef(0);
  // A submitted query the server's analyzer rejected: it is not applied, the list keeps the applied query's rows.
  const [rejected, setRejected] = useState<{ query: string; diagnostics: Diagnostic[] } | null>(null);
  const [shortcutError, setShortcutError] = useState<string | null>(null);
  const [analyzing, setAnalyzing] = useState(false);
  const validation = useRef(0);
  const diagId = useId();
  const anchor = useRef<Anchor | null>(null);
  const section = useRef<HTMLElement>(null);
  const kept = useRef(new Map<string, Kept>());
  const shown = useRef<BrowseState | null>(null);
  const fresh = useRef(false);
  const restored = useRef<Kept | null>(null);
  const phase = useRef<Phase>("loading");
  // A live-change refresh in flight: if the route is left meanwhile, the change is still pending on return.
  const refreshing = useRef(false);
  // Where the page was while this list was last shown: the list may be hidden when its route changes.
  const pageTop = useRef(0);
  useEffect(() => {
    const onScroll = () => { if (visible(section.current)) pageTop.current = window.scrollY; };
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => window.removeEventListener("scroll", onScroll);
  }, []);
  const headingId = useId();
  const syntaxId = useId();
  const live = useLiveUpdates();

  // The first row below the sticky table header and its offset, so that a refreshed chain keeps it in place. The
  // header cells are what sticks (components.css `.table th`); <thead> itself scrolls away with the table. Cards
  // have no header of their own: the view bar is what sticks above them.
  const rowsShown = () => section.current === null ? [] : [...section.current.querySelectorAll<HTMLElement>("tbody tr[data-row-id], li[data-hit-key]")];
  const rowKey = (row: HTMLElement) => row.dataset.rowId ?? row.dataset.hitKey!;
  function captureAnchor(): Anchor | null {
    if (!visible(section.current) || window.scrollY === 0) return null;
    const sticky = table.current === null ? section.current!.querySelector(".viewbar")! : table.current.tHead!.rows[0]!.cells[0]!;
    const top = sticky.getBoundingClientRect().bottom;
    for (const row of rowsShown()) {
      const rect = row.getBoundingClientRect();
      if (rect.bottom > top) return { key: rowKey(row), top: rect.top };
    }
    return null;
  }
  useLayoutEffect(() => {
    const kept = anchor.current;
    anchor.current = null;
    if (kept === null) return;
    const row = rowsShown().find((candidate) => rowKey(candidate) === kept.key);
    if (row !== undefined) window.scrollBy(0, row.getBoundingClientRect().top - kept.top);
  }, [found]);
  // A restored route gets its scroll position and focus back once its rows are rendered.
  useLayoutEffect(() => {
    const route = restored.current;
    restored.current = null;
    if (route === null) return;
    window.scrollTo(0, route.pageTop);
    if (route.focus instanceof HTMLElement && route.focus.isConnected) route.focus.focus({ preventScroll: true });
  }, [found]);
  useLayoutEffect(() => { if (syntaxOpen) syntax.current!.showModal(); }, [syntaxOpen]);
  // A filter shortcut edited the draft: the caret goes to its end so that completions follow the inserted term.
  useLayoutEffect(() => {
    if (!editedByShortcut.current || queryInput.current === null) return;
    editedByShortcut.current = false;
    queryInput.current.setSelectionRange(query.length, query.length);
    queryInput.current.focus({ preventScroll: true });
  }, [query]);

  const run = useCallback(async (state: BrowseState, load: Load) => {
    if (load.kind === "append" && (pending.current !== null || following.current === undefined || load.continuation.cursor !== following.current.cursor)) return;
    const request = ++sequence.current;
    pending.current = request;
    setBusy(true);
    setFailure(null);
    setDiagnostics([]);
    if (load.kind !== "append") setChanged(false);
    refreshing.current = load.kind === "refresh";
    if (load.kind === "first") {
      phase.current = "loading";
      setFound([]);
      setAnswer(null);
      following.current = undefined;
      setContinuation(undefined);
      // A new query or sort starts at the top of its list.
      if (visible(section.current) && window.scrollY > 0) window.scrollTo(0, 0);
    }
    // The cursor of the request in flight: a refusal of a later page is not one of a first page.
    let next = load.kind === "append" ? load.continuation.cursor : undefined;
    try {
      if (state.migrationError !== null) { phase.current = "failed"; setFailure({ load: "first", message: state.migrationError, refusal: null, restart: false }); return; }
      // Cards before a query is applied: nothing is requested.
      if (cards && state.query.trim() === "") { phase.current = "settled"; refreshing.current = false; return; }
      // One limit for the whole chain: a cursor is bound to the limit of the page it came with.
      const limit = load.kind === "refresh" ? refreshLimit(load.rows) : load.kind === "append" ? load.continuation.limit : PAGE_SIZE;
      const wanted = load.kind === "refresh" ? load.rows : limit;
      const rows: FoundRecord[] = [];
      let page: FoundPage;
      do {
        page = await api.find(findQuery(state, limit, next));
        if (request !== sequence.current) return;
        if (next !== undefined && page.cursor === next) throw new Error("Search returned a repeated continuation cursor.");
        rows.push(...page.records);
        next = page.cursor;
      } while (load.kind === "refresh" && next !== undefined && rows.length < wanted);
      if (load.kind === "refresh") anchor.current = captureAnchor();
      setFound((previous) => [...new Map([...(load.kind === "append" ? previous : []), ...rows].map((record) => [keyOf(record), record])).values()]);
      const onward = next === undefined ? undefined : { cursor: next, limit };
      following.current = onward;
      setContinuation(onward);
      setAnswer({ mode: page.mode, defaulted: page.defaulted, fallbackReason: page.fallbackReason, relevanceOrdered: page.relevanceOrdered, total: page.total,
        nearestPerText: page.nearestPerText, pending: page.pending });
      if (load.kind === "first" && load.recheck !== null && firstPage(rows, next !== undefined) === load.recheck.shown)
        setConfirmation({ visit: load.recheck.visit, action: load.recheck.action, load: request });
      if (load.kind !== "append") phase.current = "settled";
      refreshing.current = false;
    } catch (err) {
      if (request !== sequence.current) return;
      // A failed first search fails the route, and an announcement raised while it was pending goes with it; a failed
      // append or refresh keeps the settled rows and shows the error.
      if (load.kind === "first") { phase.current = "failed"; setChanged(false); }
      // A failed refresh of shown rows announces the change again; a failed route offers Retry instead.
      if (load.kind === "refresh") { refreshing.current = false; if (phase.current === "settled") setChanged(true); }
      if (err instanceof AuthError) {
        onAuthLost();
        return;
      }
      if (err instanceof ApiError && err.code === "invalid-query") {
        // Whatever page was asked for: the applied text is refused, so nothing is shown as its result and nothing continues it.
        phase.current = "failed";
        setChanged(false);
        setFound([]);
        setAnswer(null);
        following.current = undefined;
        setContinuation(undefined);
        setDiagnostics(err.spans ?? []);
        setFailure({ load: "first", message: INVALID_QUERY, refusal: null, restart: false });
        return;
      }
      const refusal = err instanceof RetrievalUnavailable ? afterRefusal(state.query, next !== undefined) : null;
      if (err instanceof RetrievalUnavailable && refusal !== null && refusal.kind !== "outage") {
        setFailure({ load: load.kind, message: `The server answered: ${err.reason}.`, refusal: { mode: refusal.kind === "refused" ? refusal.mode : null, reason: err.reason },
          restart: refusal.kind === "continuation" });
        return;
      }
      setFailure({ load: load.kind, refusal: null, restart: err instanceof ApiError && err.code === CURSOR_REFUSED,
        message: err instanceof NetworkError || err instanceof RetrievalUnavailable ? UNREACHABLE : `Search failed: ${err instanceof Error ? err.message : "unknown"}.` });
    } finally {
      if (request === sequence.current) { pending.current = null; settledLoad.current = request; setBusy(false); }
    }
  }, [onAuthLost, cards]);

  useEffect(() => {
    // A submitted route can arrive after the user starts a newer draft.
    if (!sameBrowseState(initial, applied.current)) {
      setQuery(initial.query);
    }
    validation.current++;
    setRejected(null);
    setOrder(initial.order);
    applied.current = initial;
    const outgoing = shown.current;
    shown.current = initial;
    if (outgoing !== null && outgoing.migrationError === null && !sameBrowseState(outgoing, initial)) {
      const key = viewHash(outgoing, view);
      const focused = document.activeElement;
      const focus = focused !== null && section.current !== null && section.current.contains(focused) ? focused : null;
      const top = visible(section.current) ? window.scrollY : pageTop.current;
      kept.current.delete(key);
      // `continuation` is the settled one: an append in flight has not replaced it, so the next append can follow.
      if (phase.current === "settled") kept.current.set(key, { tag: "complete", found, continuation, answer, failure, changesPending: changed || refreshing.current,
        counts: { version: live.version, changes: live.changes }, pageTop: top, focus });
      else if (phase.current === "failed" && failure !== null) kept.current.set(key, { tag: "failed", failure, diagnostics, pageTop: top, focus });
      if (kept.current.size > MAX_KEPT_ROUTES) kept.current.delete(kept.current.keys().next().value!);
    }
    const hash = initial.migrationError === null ? viewHash(initial, view) : null;
    const back = hash === null || fresh.current ? undefined : kept.current.get(hash);
    fresh.current = false;
    if (hash !== null) kept.current.delete(hash);
    if (back === undefined) { void run(initial, { kind: "first", recheck: null }); return; }
    sequence.current++;
    pending.current = null;
    settledLoad.current = sequence.current;
    refreshing.current = false;
    restored.current = back;
    setBusy(false);
    setFailure(back.failure);
    if (back.tag === "failed") {
      phase.current = "failed";
      following.current = undefined;
      setFound([]);
      setContinuation(undefined);
      setAnswer(null);
      setDiagnostics(back.diagnostics);
      setChanged(false);
      return;
    }
    phase.current = "settled";
    following.current = back.continuation;
    setFound(back.found);
    setContinuation(back.continuation);
    setAnswer(back.answer);
    setDiagnostics([]);
    setChanged(back.changesPending || changedSince(back.answer, back.counts, { version: live.version, changes: live.changes }));
  }, [initial.query, initial.migrationError, orderKey(initial.order), run]);

  // A live change never resets a list: an untouched first page in column order reloads in place; a list the reader
  // has scrolled or extended announces the change, and so does an answer in relevance order when records may have
  // changed since it was read; Show reloads the whole loaded chain in place (spec §1.5, §5 rule 6; find specification R42).
  const refresh = () => run(applied.current, { kind: "refresh", rows: Math.max(found.length, PAGE_SIZE) });
  // The first connection's resynchronisation follows the list's own first load and does not refetch it (spec §5
  // rule 6, H-03); a list mounted later starts from the live version it was mounted at.
  const mountedVersion = useRef(live.version);
  useEffect(() => {
    if (live.version === mountedVersion.current) return;
    // Cards before a query is applied show nothing that could have changed.
    if (cards && applied.current.query.trim() === "") return;
    const failed = phase.current === "failed";
    // Only a view whose search failed asks again at the first resynchronisation.
    if (live.version === 1 && live.key === null && !failed) return;
    const top = visible(section.current) ? window.scrollY : pageTop.current;
    const change = liveChange(answer, failed, applied.current.order, top === 0, found.length, live.key !== null || live.interrupted);
    if (change === "reload") void refresh();
    else if (change === "announce") setChanged(true);
  }, [live.version, run]);
  useEffect(() => () => { sequence.current++; validation.current++; }, []);

  const blocked = failure !== null && failure.load === "append";
  useEffect(() => {
    if (continuation === undefined || busy || blocked || sentinel.current === null || typeof IntersectionObserver === "undefined") return;
    const observer = new IntersectionObserver((entries) => {
      if (entries.some((entry) => entry.isIntersecting)) void run(applied.current, { kind: "append", continuation });
    }, { rootMargin: PREFETCH_MARGIN });
    observer.observe(sentinel.current);
    return () => observer.disconnect();
  }, [continuation, busy, blocked, run]);

  function apply(state: BrowseState) {
    if (state.migrationError !== null) return;
    validation.current++;
    act();
    setRejected(null);
    // Invalidate an in-flight page before the hashchange event can arrive.
    pending.current = ++sequence.current;
    following.current = undefined;
    setBusy(true);
    applied.current = state;
    // The route shown is searched again where it is: navigating to it would not search (its address may also be spelled
    // otherwise than `viewHash`: the address without a fragment shows Browse). An address another Search or sort has
    // just set, whose route is not shown yet, is replaced by this one: the `fresh` flag set with that address ends with
    // it, as no route change is left to consume it.
    if (shown.current !== null && sameBrowseState(state, shown.current)) {
      fresh.current = false;
      void run(state, { kind: "first", recheck: phase.current === "settled"
        ? { shown: firstPage(found, continuation !== undefined), visit: visit.current, action: action.current } : null });
      if (!sameBrowseState(state, readViewState(location.hash, view))) location.hash = viewHash(state, view);
      return;
    }
    const hash = viewHash(state, view);
    // An explicit Search or sort searches again even where a kept route exists.
    if (location.hash !== hash) { fresh.current = true; location.hash = hash; return; }
    void run(state, { kind: "first", recheck: null });
  }

  function changeOrder(next: ListOrder) {
    setOrder(next);
    apply({ ...applied.current, order: next });
  }

  /** A column heading: that column, never relevance; the column the header marks, in its other direction. */
  function changeSort(field: SearchSortField) {
    const direction = headerSort !== null && headerSort.field === field ? headerSort.direction === "asc" ? "desc" : "asc" : defaultDirection(field);
    changeOrder({ kind: "column", sort: { field, direction } });
  }

  /** Search: a changed expression is checked by the server's analyzer first, so that an invalid one is not applied. */
  async function submit() {
    const state: BrowseState = { query, order, migrationError: initial.migrationError };
    if (query === applied.current.query) { apply(state); return; }
    act();
    const check = ++validation.current;
    // A submission the reader has navigated away from (a record, another list) is dropped.
    const from = location.hash;
    const current = () => check === validation.current && location.hash === from;
    setAnalyzing(true);
    let result: { valid: boolean; diagnostics: Diagnostic[] };
    try { result = await api.findAnalyze(query); }
    catch (err) {
      if (current()) setAnalyzing(false);
      if (!current()) return;
      if (err instanceof AuthError) { onAuthLost(); return; }
      // The search reports what the analyzer could not.
      apply(state);
      return;
    }
    if (!current()) return;
    setAnalyzing(false);
    if (result.valid) { setRejected(null); apply(state); }
    else setRejected({ query, diagnostics: result.diagnostics });
  }

  function changeDraft(next: string) {
    setShortcutError(null);
    if (next.trim() === "") setRejected(null);
    setQuery(next);
  }

  function editDraft(next: string | null, focusInput: boolean) {
    if (next === null) {
      setShortcutError("Complete the current quote, group or operator before applying a filter shortcut.");
      return;
    }
    setShortcutError(null);
    if (focusInput) editedByShortcut.current = true;
    changeDraft(next);
  }

  function selectDiagnosticSpan(start: number, end: number) {
    if (queryInput.current === null) return;
    queryInput.current.focus({ preventScroll: true });
    queryInput.current.setSelectionRange(Math.min(start, query.length), Math.min(end, query.length));
  }

  /** A field inserter: the field's prefix as the next term of the draft; for a draft that holds a directive, `mode:` inserts nothing and selects its value. */
  function insertField(field: string) {
    const held = field === DIRECTIVE_FIELD ? directiveValueRange(query) : null;
    if (held === null) { editDraft(appendField(query, field), true); return; }
    if (queryInput.current === null) return;
    queryInput.current.focus({ preventScroll: true });
    queryInput.current.setSelectionRange(held.start, held.end);
  }

  function retry(load: Failure["load"]) {
    if (load === "first") void run(applied.current, { kind: "first", recheck: null });
    else if (load === "refresh") void refresh();
    else if (continuation !== undefined) void run(applied.current, { kind: "append", continuation });
  }

  /** The applied query with the value of its directive replaced by `lexical`; null when it has none or the result passes the query limit. */
  function lexicalQuery(): string | null {
    const directive = directiveOf(applied.current.query);
    return directive === null ? null : replaceDirective(applied.current.query, directive, "lexical");
  }
  function searchLexically(next: string) {
    changeDraft(next);
    apply({ ...applied.current, query: next });
  }

  const migration = initial.migrationError !== null;
  const draft = !migration && query !== applied.current.query;
  const appliedQuery = applied.current.query;
  // Cards before a query is applied: nothing is requested, the examples are offered.
  const idle = cards && !migration && appliedQuery.trim() === "";
  const firstFailure = failure !== null && found.length === 0 ? failure : null;
  const laterFailure = failure !== null && found.length > 0 ? failure : null;
  // The mode the query names was refused for the first page: the refusal stands where the results would.
  const refusedFirst = firstFailure !== null ? firstFailure.refusal : null;
  const refused = refusedFirst !== null && refusedFirst.mode !== null ? { mode: refusedFirst.mode, reason: refusedFirst.reason } : null;
  // The mode a refused later load names; null also for a later page of a query that names none.
  const laterMode = laterFailure !== null && laterFailure.refusal !== null ? laterFailure.refusal.mode : null;
  const loadingFirst = busy && found.length === 0 && failure === null && !idle;
  const empty = !busy && failure === null && found.length === 0 && !idle;
  const inboxEmpty = empty && preset === "inbox" && appliedQuery === PRESETS.inbox.query;
  const counter = rejected !== null ? `Query not applied · ${found.length} loaded`
    : migration || (firstFailure !== null && diagnostics.length === 0) ? "Not loaded"
    : firstFailure !== null ? "Query not applied"
    : idle ? ""
    : loadingFirst || answer === null ? "Loading records…"
    : empty ? inboxEmpty ? "Nothing to review" : "No matches"
    : loadedCounter(found.length, continuation !== undefined, answer);
  const includeArchived = appendFilter(appliedQuery, "archived", "all");
  const line = answer === null ? null : modeLine(answer);
  const headerSort = shownSort(order, answer);
  const lexically = failure !== null && failure.refusal !== null ? lexicalQuery() : null;
  // Show would repeat the reload, and with it the page that cannot be asked again: it is not offered while that failure stands.
  const reloadRefused = failure !== null && failure.load === "refresh" && failure.restart;
  const noun = cards ? "results" : "records";
  const confirmed = confirmation !== null && active && !busy && !changed && rejected === null && confirmation.visit === visit.current
    && confirmation.action === actions && confirmation.load === settledLoad.current;

  const emptyState = empty && !inboxEmpty && <div className="empty" data-empty="no-matches">
    <UiIcon name="search" />
    <h2>No matching records</h2>
    <p>{appliedQuery.trim() === "" ? "There are no records yet." : <>Nothing matches <code>{appliedQuery}</code>.</>} Archived records are not searched unless the query says <code>archived:all</code>.</p>
    <div className="row">
      {appliedQuery !== "" && <button type="button" className="btn" onClick={() => { changeDraft(""); apply({ ...applied.current, query: "" }); }}>Clear query</button>}
      {includeArchived !== null && !hasArchiveSelector(appliedQuery) && <button type="button" className="btn" onClick={() => { changeDraft(includeArchived); apply({ ...applied.current, query: includeArchived }); }}>Include archived</button>}
      <button type="button" className="btn btn-ghost" onClick={() => setSyntaxOpen(true)}>Query syntax</button>
    </div>
  </div>;
  const foot = found.length > 0 && (laterFailure !== null ? <div className="inline-notice foot-notice">
    <div className="notice notice-danger notice-row" role="alert" data-notice={laterFailure.refusal === null ? undefined : "unavailable"}><UiIcon name="alert" /><div className="grow">
      <span className="notice-title">{laterFailure.load === "refresh" ? `The changed ${noun} could not be loaded` : `The next ${noun} could not be loaded`}
        {laterMode === null ? "." : `: ${capitalized(laterMode)} search is unavailable.`}</span>
      {" "}{laterFailure.message} The {records(found.length)} above {found.length === 1 ? "is" : "are"} kept{laterMode === null ? "." : "; no other mode was used."}
      {laterFailure.load === "append" && " Automatic loading is paused."}
    </div>
    {laterFailure.refusal !== null && lexically !== null && <button type="button" className="btn btn-sm" onClick={() => searchLexically(lexically)}>Search lexically instead</button>}
    {/* The page that failed cannot be asked again: the same page is not offered; the first page is asked for, by the reader. */}
    {laterFailure.restart ? <button type="button" className="btn btn-sm" onClick={() => retry("first")}>Search again</button>
      : <button type="button" className="btn btn-sm" onClick={() => retry(laterFailure.load)}>Retry loading {noun}</button>}</div>
  </div> : continuation === undefined ? <div className="list-foot list-end" data-list-end="">End of list · {records(found.length)}</div>
    : <div ref={sentinel} className="list-foot">{busy && <span className="spinner" aria-hidden="true" />}{busy ? `Loading more ${noun}…` : `More ${noun} load as you scroll`}</div>);

  return (<section ref={section} className={cards ? "retrieve" : "browse"} aria-labelledby={headingId} aria-busy={busy}>
    <h1 id={headingId} className="sr-only">{viewLabel(view)}</h1>
    <form className="viewbar" role="search" aria-label="Search records" onSubmit={(e) => {
      e.preventDefault();
      if (composing.current) return;
      void submit();
    }}>
      <QueryInput value={query} draft={draft && rejected === null} invalid={rejected !== null || diagnostics.length > 0} errorId={rejected !== null || diagnostics.length > 0 ? diagId : undefined} inputRef={queryInput} onChange={changeDraft} onAuthLost={onAuthLost} onCompositionChange={(state) => { composing.current = state; }}>
        <button className="btn btn-primary" type="submit" disabled={migration || analyzing}
          onPointerDownCapture={(event) => { blockedSearchPointer.current = composing.current; if (composing.current) event.preventDefault(); }}
          onClickCapture={(event) => { if (composing.current || blockedSearchPointer.current) { event.preventDefault(); event.stopPropagation(); } blockedSearchPointer.current = false; }}>{analyzing ? "Checking…" : "Search"}</button>
      </QueryInput>
      <div className="viewbar-meta" role="status" aria-live="polite">{counter}</div>
      <PresentationSwitch view={view} applied={applied.current} place="hide-sm" />
    </form>
    <div className="filterbar" role="group" aria-label="Filter shortcuts">
      {toggles(userId).map(({ label, term }) => <button key={term} type="button" className="filter" aria-pressed={hasConjunct(query, term)} title={term}
        disabled={migration} onClick={() => editDraft(toggleConjunct(query, term), true)}>{label}</button>)}
      <span className="filter-divider hide-sm" aria-hidden="true" />
      {FIELD_INSERTERS.map(({ field, hide }) => <button key={field} type="button" className={`filter filter-field ${hide}`} aria-label={`Add ${field} filter`}
        disabled={migration} onClick={() => insertField(field)}>{field}:</button>)}
      <div className="sortline">
        {preset !== null && ACTIVITY_PRESETS.has(preset) && <span className="chip" title="Upstream activity and skill drafts are written to this project">namespace {activityProjectId}</span>}
        {/* Shown while the answer names a mode: without search text there is no relevance to order by. */}
        {!cards && line !== null && <><span aria-hidden="true">Order</span><div className="segmented" role="group" aria-label="Result order">
          <button type="button" aria-pressed={order.kind === "relevance"} onClick={() => { if (order.kind !== "relevance") changeOrder(BY_RELEVANCE); }}>Relevance</button>
          {order.kind === "column"
            ? <button type="button" aria-pressed="true" aria-label={`${columnName(order.sort.field)}, ${order.sort.direction === "asc" ? "ascending" : "descending"}; activate to reverse`} onClick={() => changeSort(order.sort.field)}>{columnName(order.sort.field)} <span aria-hidden="true">{order.sort.direction === "asc" ? "↑" : "↓"}</span></button>
            : <button type="button" aria-pressed="false" onClick={() => changeOrder({ kind: "column", sort: DEFAULT_SORT })}>Modified</button>}
        </div></>}
        {/* At phone widths the switch stands here and scrolls away with the row: the sticky view bar keeps its width for the query. */}
        <PresentationSwitch view={view} applied={applied.current} place="show-sm" />
        <button type="button" className="link-button" aria-haspopup="dialog" aria-controls={syntaxOpen ? syntaxId : undefined} onClick={() => setSyntaxOpen(true)}>Query syntax</button>
      </div>
      {shortcutError !== null && <p className="field-error" role="alert">{shortcutError}</p>}
    </div>
    {answer !== null && line !== null && <p className="retrieve-summary" data-effective-mode={answer.mode}>Mode <strong>{line.mode}</strong> ({line.origin}) · {line.rule}</p>}
    {cards && answer !== null && line === null && found.length > 0 && <p className="retrieve-summary">No search text: ordered by Modified, newest first</p>}
    {rejected !== null && <div className="inline-notice">
      <div className="notice notice-danger" role="alert"><UiIcon name="alert" /><div className="grow">
        <div className="notice-title">{INVALID_QUERY}</div>
        The query was not applied; the list below still shows the previous query.
        <QueryDiagnostics id={diagId} query={rejected.query} diagnostics={rejected.diagnostics} onSelect={selectDiagnosticSpan} />
      </div></div>
    </div>}
    {firstFailure !== null && (migration || diagnostics.length > 0) && <div className="inline-notice">
      <div className="notice notice-danger" role="alert"><UiIcon name="alert" /><div className="grow">
        {migration ? firstFailure.message : <>
          <div className="notice-title">{INVALID_QUERY}</div>
          <QueryDiagnostics id={diagId} query={appliedQuery} diagnostics={diagnostics} onSelect={selectDiagnosticSpan} />
        </>}
      </div></div>
    </div>}
    <ConnectionNotice />
    <div className="retrieve-notices">
      {earlierSearchText && !migration && <div className="notice notice-row" role="status" data-notice="earlier-search"><UiIcon name="info" /><div className="grow">
        This link was made for the earlier Search. Its text is now read as a query, which can read it otherwise than that Search did:
        what has the form of a term of the query language is one.</div></div>}
      {answer !== null && answer.fallbackReason !== undefined &&
        <div className="notice notice-warn notice-row" role="status" data-notice="lexical"><UiIcon name="alert" /><div className="grow">{lexicalNotice(answer.fallbackReason)}</div></div>}
      {answer !== null && answer.pending > 0 &&
        <div className="notice notice-row" role="status" data-notice="pending"><UiIcon name="info" /><div className="grow">{pendingNotice(answer.pending)}</div></div>}
      {refused !== null && <div className="notice notice-warn" role="alert" data-notice="unavailable"><UiIcon name="alert" /><div className="grow">
        <div className="notice-title">{capitalized(refused.mode)} search is unavailable</div>
        The server answered: {refused.reason}. No other mode was used.
        {lexically !== null && <div className="notice-actions"><button type="button" className="btn btn-sm" onClick={() => searchLexically(lexically)}>Search lexically instead</button></div>}
      </div></div>}
    </div>
    {firstFailure !== null && !migration && diagnostics.length === 0 && refused === null && <div className="page">
      <div className="notice notice-danger" role="alert"><UiIcon name="alert" /><div className="grow">
        <div className="notice-title">Records could not be loaded</div>
        {firstFailure.message} Your query is unchanged and nothing was modified.
        <div className="notice-actions"><button type="button" className="btn btn-sm" onClick={() => retry("first")}>Retry</button><ConnectionDetailsButton /></div>
      </div></div>
    </div>}
    {changed && !reloadRefused && <div className="update-pill" role="status"><button type="button" onClick={() => void refresh()}><UiIcon name="arrow-up" />Records changed · Show</button></div>}
    {/* Success is a toast (spec §1.8), as on the record page: the counter is not shown on phones. */}
    <div className="toasts" role="status" aria-live="polite">
      {confirmed && <div className="toast"><UiIcon name="check" /><span>No changes</span>
        <button type="button" className="btn btn-sm btn-icon" aria-label="Dismiss" onClick={() => setConfirmation(null)}><UiIcon name="x" /></button></div>}
    </div>
    {cards ? <div className="retrieve-results" role="region" aria-label="Search results" data-state={idle ? "idle" : loadingFirst ? "loading" : firstFailure !== null ? "failed" : "settled"}>
      {loadingFirst && <ol className="retrieve-hits" aria-hidden="true" data-skeleton="">
        {Array.from({ length: SKELETON_CARDS }, (_, index) => <li key={index} className="hit-row"><span className="skeleton sk-30" />
          {Array.from({ length: SKELETON_CARD_LINES }, (_, row) => <span key={row} className="skeleton" />)}</li>)}
      </ol>}
      {found.length > 0 && <ol className="retrieve-hits">{found.map((record) => <RecordCard key={keyOf(record)} record={record} onOpen={onOpen} />)}</ol>}
      {idle && <div className="empty" data-empty="idle">
        <UiIcon name="search" />
        <h2>Search records by words, meaning and attributes</h2>
        <p>The same query language as Browse. Text is searched by words and by meaning (hybrid) unless the query says <code>mode:lexical</code> or <code>mode:semantic</code>.</p>
        {/* An example fills the query bar: Enter or Search applies it. */}
        <div className="row row-wrap retrieve-examples">{EXAMPLES.map((example) => <button key={example} type="button" className="filter filter-field"
          onClick={() => editDraft(example, true)}>{example}</button>)}</div>
      </div>}
      {emptyState}
      {foot}
    </div> : <div className="records" role="region" aria-label="Record results">
      {(found.length > 0 || loadingFirst) && <table ref={table} className="table table-2line" aria-label="Records">
        <colgroup>{COLUMNS.map((column) => <col key={column.label} className={`${column.col} ${column.hide}`} />)}</colgroup>
        <thead><tr>{COLUMNS.map((column) => {
          const sorted = column.sort !== null && headerSort !== null && headerSort.field === column.sort.field ? headerSort : null;
          return <th key={column.label} scope="col" className={column.label === "Rev" ? `col-num ${column.hide}` : column.hide}
            aria-sort={sorted === null ? undefined : sorted.direction === "asc" ? "ascending" : "descending"}>
            {column.sort === null ? column.label : <button type="button" className="th-sort" disabled={migration} aria-label={`Sort by ${column.sort.name}`}
              onClick={() => changeSort(column.sort!.field)}>{column.label}</button>}
          </th>;
        })}</tr></thead>
        {loadingFirst ? <tbody aria-hidden="true" data-skeleton="">
          {Array.from({ length: SKELETON_ROWS }, (_, row) => <tr key={row}>{COLUMNS.map((column) => <td key={column.label} className={column.hide}>
            <SkeletonCell shape={column.skeleton} /></td>)}</tr>)}
        </tbody> : <tbody>{found.map((record) => <RecordRow key={keyOf(record)} record={record} onOpen={onOpen} />)}</tbody>}
      </table>}
      {inboxEmpty && <div className="empty">
        <UiIcon name="check-circle" />
        <h2>Inbox zero</h2>
        <p>No record is waiting for human review. Records flagged by agents or people appear here automatically.</p>
        <div className="row"><a className="btn" href="#/browse">Browse all records</a></div>
      </div>}
      {emptyState}
      {foot}
    </div>}
    {syntaxOpen && <dialog ref={syntax} id={syntaxId} className="dialog dialog-wide" aria-labelledby={`${syntaxId}-title`} onClose={() => setSyntaxOpen(false)}>
      <div className="dialog-head"><h2 id={`${syntaxId}-title`}>Query syntax</h2>
        <button type="button" className="btn btn-ghost btn-icon" aria-label="Close" onClick={() => syntax.current!.close()}><UiIcon name="x" /></button></div>
      <div className="dialog-body">
        <p>Text is searched by its words and by meaning; quoted text matches a phrase. All filters belong in the expression: combine them with <code>AND</code>, <code>OR</code>, <code>NOT</code> and parentheses. A space means <code>AND</code>; quote values that contain spaces or colons.</p>
        <dl className="dl syntax-dl">
          <dt><code>mode:lexical</code></dt><dd>how text is searched: every word must occur; <code>mode:semantic</code> nearest in meaning; <code>mode:hybrid</code> both (default)</dd>
          <dt><code>type:todo</code></dt><dd>record type</dd>
          <dt><code>project:example</code></dt><dd>project (namespace) of the record</dd>
          <dt><code>tag:"machine learning"</code></dt><dd>has the tag</dd>
          <dt><code>human-attention:required</code></dt><dd>waiting for human review (the Inbox)</dd>
          <dt><code>importance:high</code></dt><dd>also <code>status:</code>, <code>id:</code></dd>
          <dt><code>modified-by:op</code></dt><dd>author of the latest revision; <code>created-by:</code> of the first</dd>
          <dt><code>archived:true</code></dt><dd>only archived; <code>archived:all</code> includes them (default: hidden)</dd>
        </dl>
        <p>Time comparison: <code>modified-at &gt;= "2026-10-01T00:00:00Z"</code>.</p>
        <p>Example: <code>(type:todo OR type:fact) tag:"machine learning"</code>. Press <span className="kbd">Enter</span> or Search to apply exactly the visible query; <span className="kbd">Ctrl</span> <span className="kbd">Space</span> asks for suggestions.</p>
      </div>
      <div className="dialog-foot"><button type="button" className="btn" onClick={() => syntax.current!.close()}>Close</button></div>
    </dialog>}
  </section>);
}
