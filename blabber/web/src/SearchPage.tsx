/**
 * The search page (U18; design 9.8; views 9a to 9g, 9i to 9m of the confirmed mockup, choice 10, notes N16, N17). One
 * field and its filters: the scope ("This room" / "All my rooms", or an administrator's one room of others as a chip,
 * 9i), the mode (Automatic or one the server lists), the kind (Q207: All / Room messages / Direct messages), the sender
 * account (N17, a free-text field) and archived rooms. A search runs when the person presses Enter (or presses Search, or
 * changes a filter control of a search already made, which submits the form as it stands, exactly as Enter does), never
 * while they type. What the results say (summary, scope, query, the not-found room, the administrator's notice) is the
 * page's own search, never the form's draft, whose scope has its own indicator (the chip of 9i). Handles, room ids, the server's messages and
 * excerpts are plain text; an excerpt is a chunk of a Markdown body, cut anywhere, so it is shown as text with the words of
 * the query marked, never formatted (`excerptOf`).
 */
import { useEffect, useState, type FormEvent, type ReactNode } from "react";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { SearchHit } from "@ponygirls/blabber-api/blabber/api/SearchHit.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { UiIcon } from "./Masthead.tsx";
import { RetryButton } from "./Retry.tsx";
import { roomHash } from "./router.ts";
import {
  COUNT_SCOPE, excerptOf, nextOffset, offeredModes, SEARCH_BOUNDS, SEARCH_PAGE_LIMIT, type ModeChoice, type SearchCheck, type SearchKind, type SearchPage as Page,
  type SearchSnapshot, type SearchSpec,
} from "./search.ts";
import { formatInt, localDay, localTime, personHandle, secondsUntil, utcTitle } from "./words.ts";

const SECOND_MS = 1000;
export const MODE_WORDS: Readonly<Record<SearchMode, string>> = { [SearchMode.Lexical]: "Lexical", [SearchMode.Semantic]: "Semantic", [SearchMode.Hybrid]: "Hybrid" };
const MODES: readonly ModeChoice[] = ["automatic", SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid];
const KINDS: ReadonlyArray<{ kind: SearchKind; label: string }> = [{ kind: "all", label: "All" }, { kind: "room", label: "Room messages" }, { kind: "direct", label: "Direct messages" }];

/** The confirmed words of the search page (build brief, section 7) and those this unit added where the mockup has none. */
export const SEARCH_WORDS = Object.freeze({
  idleTitle: "Search messages",
  idle: "Search runs when you press Enter, never while you type. Words and meaning: automatic mode uses hybrid search when the server offers it. Only messages you may read are searched.",
  allRooms: "All my rooms",
  administrator: "Searching as administrator",
  administratorRest: " in one room of which you are not a member. Direct messages between others are not included.",
  noSemantic: "Semantic search is not configured on this server. Lexical search finds messages by their words.",
  failed: "Search failed",
  answered: "The server answered with an error. Your query is unchanged.",
  noAnswer: "There was no answer from the server. Your query is unchanged.",
  offline: "Offline: search needs the server. The results below are from your last search.",
  noMatch: "No messages match.",
  semanticMatch: "No word of the query in this chunk: a semantic match.",
  notFoundTitle: "This room cannot be searched",
  windowEnd: "End of the candidate window",
  emptyPage: "No messages on this page.",
});

/** The fallback notice (9e): the reason is the server's message, or the contract's fixed text, shown as it is. */
export function fallbackWords(reason: string): string { return `Hybrid search is not available on this server: ${reason}; showing lexical results`; }
/** The pending notice (9f). */
export function pendingWords(pending: bigint): string {
  return pending === 1n ? "1 message is not yet indexed for semantic search; results may be incomplete"
    : `${formatInt(Number(pending))} messages are not yet indexed for semantic search; results may be incomplete`;
}
function roomCount(count: number): string { return count === 1 ? "in 1 room" : `in ${formatInt(count)} rooms`; }
function messages(count: bigint): string { return count === 1n ? "1 message" : `${formatInt(Number(count))} messages`; }
/** The count of an answer, worded by its `countScope` (R42): every match, or the candidate window of a ranking mode. */
export function countWords(page: { result: { total: bigint; countScope: string; rankingLimit?: number | undefined } }): string {
  const { total, countScope, rankingLimit } = page.result;
  if (countScope === COUNT_SCOPE.window && rankingLimit !== undefined) return `${messages(total)} in the candidate window of ${formatInt(rankingLimit)}`;
  return total === 0n ? "no messages" : messages(total);
}
/** The page's own refusals (checks before sending): nothing was sent. */
export function checkWords(check: SearchCheck): string {
  switch (check.kind) {
    case "blank": return "Type what to search for: the search text may not be empty or only white space.";
    case "too-long": return `The search text has ${formatInt(check.units)} characters; at most ${formatInt(SEARCH_BOUNDS.queryUnits)} are allowed.`;
    case "nul": return "The search text may not contain a NUL character.";
    case "sender": return "Sender account: not an account id. An account id is 1 to 32 characters: lower-case letters, digits, \".\", \"_\" and \"-\", starting with a letter or digit.";
    case "offset": return "This page lies beyond the ranking window of the search.";
    case "mode-not-offered": return `${MODE_WORDS[check.mode]} search is not offered by this server.`;
    case "kind-not-indexed": return "Direct messages are not indexed for search on this server.";
  }
}

export interface SearchActions {
  submit(spec: SearchSpec): void;
  page(offset: number): void;
  retry(): void;
  open(room: string, seq: number): void;
  wantModes(): void;
}

export interface SearchPageProps {
  search: SearchSnapshot;
  account: string;
  /** An administrator's room of which the account is no member (9i). */
  privileged(room: string): boolean;
  /** The route's `Retry-After` deadline (P5), if any. */
  pacedUntil: number | null;
  offline: boolean;
  updateRequired: boolean;
  notice: ReactNode;
  now: () => number;
  actions: SearchActions;
}

/** Re-renders every second while `until` lies ahead (a wait shown in seconds). */
function useSeconds(until: number | null, now: () => number): void {
  const [, tick] = useState(0);
  const waiting = until !== null && now() < until;
  useEffect(() => {
    if (!waiting) return;
    const timer = window.setInterval(() => tick((value) => value + 1), SECOND_MS);
    return () => window.clearInterval(timer);
  }, [waiting, until]);
}

function Hit({ hit, query, mode, account, now, open }: { hit: SearchHit; query: string; mode: SearchMode; account: string; now: () => number; open(): void }) {
  const message = hit.message;
  const sender = message.sender ?? message.actor;
  const you = personHandle(account);
  const excerpt = excerptOf(message.body, hit.chunkStart, hit.chunkEnd, query);
  const today = localDay(new Date(now()).toISOString()) === localDay(message.createdAt);
  return <li className="hit" data-hit={`${message.room}#${message.seq}`}>
    <a className="hit-link" href={roomHash(message.room, message.seq)} onClick={open}>
      <span className="hit-head"><span className="chip chip-outline">#{message.room}</span> <span className="h-handle">{sender}</span>{sender === you && <span className="h-you">(you)</span>}{" "}
        {message.senderKind === ParticipantKind.Human ? <span className="chip chip-person">person</span> : <span className="chip chip-outline chip-harness">{message.agent?.harness ?? "agent"}</span>}{" "}
        {message.to.length > 0 && <span className="chip chip-direct"><UiIcon name="mail" small />direct → {message.to.map((handle) => handle === you ? "you" : handle).join(", ")}</span>}
        <span className="hit-meta"><time dateTime={message.createdAt} title={utcTitle(message.createdAt)}>{localTime(message.createdAt)}</time>{today ? "" : ` (${localDay(message.createdAt).slice(5)})`} · #{message.seq}</span></span>
      <span className="hit-excerpt">{excerpt.before && "…"}{excerpt.parts.map((part, index) => part.mark ? <mark key={index}>{part.text}</mark> : <span key={index}>{part.text}</span>)}{excerpt.after && "…"}</span>
      {!excerpt.marked && mode !== SearchMode.Lexical && <span className="hit-note">{SEARCH_WORDS.semanticMatch}</span>}
    </a></li>;
}

/** The form's settings; the scope is the room searched, or `null` for every room of which the account is a member. */
interface Form { query: string; mode: ModeChoice; kind: SearchKind; sender: string; includeArchived: boolean; room: string | null }

function initialForm(search: SearchSnapshot): Form {
  if (search.page !== null) return { ...search.page.spec };
  return { query: "", mode: "automatic", kind: "all", sender: "", includeArchived: false, room: search.scoped ? search.origin : null };
}

export function SearchPage({ search, account, privileged, pacedUntil, offline, updateRequired, notice, now, actions }: SearchPageProps) {
  const [form, setForm] = useState<Form>(() => initialForm(search));
  // The modes offered come from the capabilities, read once the page is shown (and by a search when stale).
  useEffect(() => { actions.wantModes(); }, []);
  const page = search.page;
  const waitUntil = pacedUntil !== null && pacedUntil > now() ? pacedUntil : null;
  useSeconds(page !== null && page.status === "loading" ? waitUntil : null, now);
  const disabled = offline || updateRequired;
  const spec: SearchSpec = { query: form.query, mode: form.mode, kind: form.kind, sender: form.sender, includeArchived: form.includeArchived, room: form.room };
  const submit = (event: FormEvent) => { event.preventDefault(); if (!disabled) actions.submit(spec); };
  /** A filter control changed: a search already made (or refused) runs again with the form as it stands, as Enter does. */
  const change = (next: Partial<Form>) => {
    const changed = { ...form, ...next };
    setForm(changed);
    if ((search.page !== null || search.check !== null) && !disabled) actions.submit({ query: changed.query, mode: changed.mode, kind: changed.kind, sender: changed.sender, includeArchived: changed.includeArchived, room: changed.room });
  };
  const offered = search.capabilities === null ? [SearchMode.Lexical] : offeredModes(search.capabilities, form.kind);
  const origin = search.origin;
  const administrator = form.room !== null && privileged(form.room);
  const shownSpec = page === null ? null : page.spec;

  const scope = administrator
    ? <span className="chip chip-warn"><UiIcon name="shield" small />Room {form.room} (as administrator)</span>
    : <div className="segmented" role="group" aria-label="Scope">
      {origin !== null && <button type="button" aria-pressed={form.room === origin} onClick={() => change({ room: origin })}>This room: {origin}</button>}
      <button type="button" aria-pressed={form.room === null} onClick={() => change({ room: null })}>{SEARCH_WORDS.allRooms}</button></div>;
  const modes = <div className="segmented" role="group" aria-label="Search mode">
    {MODES.map((mode) => {
      const available = mode === "automatic" || offered.includes(mode);
      return <button key={mode} type="button" aria-pressed={form.mode === mode} aria-disabled={available ? undefined : "true"}
        title={mode === "automatic" ? "Hybrid when the server offers it, otherwise lexical" : available ? undefined : "Not offered by this server"}
        onClick={() => { if (available) change({ mode }); }}>{mode === "automatic" ? "Automatic" : MODE_WORDS[mode]}</button>;
    })}</div>;
  const kinds = <div className="segmented" role="group" aria-label="Kind of message">
    {KINDS.map((entry) => <button key={entry.kind} type="button" aria-pressed={form.kind === entry.kind} onClick={() => change({ kind: entry.kind })}>{entry.label}</button>)}</div>;

  // Which rooms the page's search covers (the summary's "in <n> rooms"): the count of the room list when it was made.
  const scopeWords = (shown: Page) => shown.spec.room !== null ? `in ${shown.spec.room}` : shown.scopeRooms === null ? "in your rooms" : roomCount(shown.scopeRooms);
  const done = page !== null && page.status === "done" && page.result !== null && shownSpec !== null ? { page, result: page.result, spec: shownSpec } : null;

  const notices: ReactNode[] = [];
  if (page !== null && page.fallback !== null && page.status !== "failed") notices.push(<div key="fallback" className="notice notice-warn" role="status" data-search-notice="fallback"><UiIcon name="alert" /><div className="grow">{fallbackWords(page.fallback)}</div></div>);
  if (done !== null && done.result.pending > 0n) notices.push(<div key="pending" className="notice" role="status" data-search-notice="pending"><UiIcon name="info" /><div className="grow">{pendingWords(done.result.pending)}</div></div>);
  if (done !== null && done.page.fallback === null && search.capabilities !== null && !offeredModes(search.capabilities, done.spec.kind).some((mode) => mode !== SearchMode.Lexical))
    notices.push(<div key="lexical" className="notice notice-neutral" role="status" data-search-notice="no-semantic"><UiIcon name="info" /><div className="grow">{SEARCH_WORDS.noSemantic}</div></div>);
  // The notice of 9i belongs to the result page and follows its scope; the draft's scope has the chip.
  if (shownSpec !== null && shownSpec.room !== null && privileged(shownSpec.room)) notices.push(<div key="administrator" className="notice notice-warn" role="status" data-search-notice="administrator"><UiIcon name="shield" /><div className="grow"><strong>{SEARCH_WORDS.administrator}</strong>{SEARCH_WORDS.administratorRest}</div></div>);

  return <main className="search-page" id="main" tabIndex={-1}>
    {notice}
    <form className="viewbar" role="search" aria-label="Search messages" id="search-form" onSubmit={submit}>
      <div className="querybar"><UiIcon name="search" /><input type="search" aria-label="Search text" placeholder="Search messages by words or meaning" value={form.query}
        autoFocus={page === null} disabled={offline} aria-describedby={offline ? "search-off" : undefined} onChange={(event) => setForm({ ...form, query: event.target.value })} />
        <button className="btn btn-primary" type="submit" disabled={disabled}>Search</button></div>
    </form>
    {offline && <p className="search-offline" id="search-off"><UiIcon name="alert" small />{SEARCH_WORDS.offline}</p>}
    <div className="filterbar search-filters">
      <span className="eyebrow">Scope</span>{scope}
      <span className="filter-divider hide-sm" aria-hidden="true" />
      <span className="eyebrow">Mode</span>{modes}
      <span className="filter-divider hide-sm" aria-hidden="true" />{kinds}
      <input className="input search-sender" aria-label="Sender account" placeholder="Sender account" form="search-form" value={form.sender} disabled={offline}
        onChange={(event) => setForm({ ...form, sender: event.target.value })} />
      <label className="check"><input type="checkbox" checked={form.includeArchived} disabled={offline} onChange={(event) => change({ includeArchived: event.target.checked })} />Include archived rooms</label>
    </div>
    {search.check !== null && <p className="search-check" role="alert" data-search-check={search.check.kind}>{checkWords(search.check)}</p>}
    {done !== null && <p className="search-summary" data-search-summary="">Mode <strong>{MODE_WORDS[done.page.mode!]}</strong>{` ${done.page.automatic ? "(automatic)" : "(chosen)"} · ${countWords(done)} · ${scopeWords(done.page)}`}</p>}
    {notices.length > 0 && <div className="search-notices">{notices}</div>}
    <section className={`search-results${offline ? " is-stale" : ""}`} aria-label="Search results">
      <Results page={page} account={account} now={now} waitUntil={waitUntil} actions={actions} change={change} />
    </section>
  </main>;
}

function Results({ page, account, now, waitUntil, actions, change }: {
  page: Page | null; account: string; now: () => number; waitUntil: number | null; actions: SearchActions; change(next: Partial<Form>): void;
}) {
  if (page === null) return <div className="empty"><UiIcon name="search" /><h2>{SEARCH_WORDS.idleTitle}</h2><p>{SEARCH_WORDS.idle}</p></div>;
  const spec = page.spec;
  if (page.status === "loading") {
    const wait = waitUntil === null ? null : secondsUntil(waitUntil, now());
    return <>
      {(page.waiting !== null || wait !== null) && <p className="search-wait" role="status" data-search-wait="">{page.waiting !== null ? `${page.waiting}. ` : ""}
        {wait === null ? "Searching again…" : page.waiting !== null ? `Searching again in ${wait} s.` : `The server asked to wait: searching in ${wait} s.`}</p>}
      <ol className="hits" aria-hidden="true">{[1, 2, 3, 4].map((row) => <li key={row} className="hit hit-sk"><span className="skeleton sk-30" /><span className="skeleton" /><span className="skeleton sk-60" /></li>)}</ol>
      <p className="sr-only" role="status">Searching…</p>
      {page.offset > 0 && page.mode !== null && <nav className="list-foot list-end search-paging" aria-label="Pages of results">
        <button type="button" className="btn btn-sm" onClick={() => actions.page(Math.max(0, page.offset - SEARCH_PAGE_LIMIT))}><UiIcon name="arrow-left" small />Previous page</button></nav>}
    </>;
  }
  if (page.status === "failed") {
    if (page.check !== null) return <p className="search-check" role="alert" data-search-check={page.check.kind}>{checkWords(page.check)}</p>;
    if (page.notFound) return <div className="notice notice-warn" role="alert" data-search-failed="not-found"><UiIcon name="alert" /><div className="grow">
      <div className="notice-title">{SEARCH_WORDS.notFoundTitle}</div>The room {spec.room} does not exist, or you may not read it.
      <div className="notice-actions"><button type="button" className="btn btn-sm" onClick={() => change({ room: null })}>Search all my rooms</button></div></div></div>;
    const error = page.error!;
    return <div className="notice notice-danger" role="alert" data-search-failed=""><UiIcon name="alert" /><div className="grow">
      <div className="notice-title">{SEARCH_WORDS.failed}</div>{error.network ? SEARCH_WORDS.noAnswer : SEARCH_WORDS.answered}
      {!error.network && <p className="search-failure-message">{error.message}</p>}
      <div className="notice-actions"><RetryButton retryAt={error.retryAt} now={now} onClick={actions.retry} /></div></div></div>;
  }
  const result = page.result!;
  const mode = page.mode!;
  if (result.hits.length === 0 && page.offset === 0) return <div className="empty" data-search-empty=""><UiIcon name="search" /><h2>{SEARCH_WORDS.noMatch}</h2>
    <p>Nothing matches <code>{spec.query}</code> {spec.room === null ? "in your rooms" : `in ${spec.room}`}.{spec.includeArchived ? "" : " Messages of archived rooms are not searched."}</p>
    <div className="row">{!spec.includeArchived && <button type="button" className="btn" onClick={() => change({ includeArchived: true })}>Include archived rooms</button>}
      {spec.room !== null && <button type="button" className="btn" onClick={() => change({ room: null })}>Search all my rooms</button>}</div></div>;
  const next = nextOffset({ offset: page.offset, result });
  const previous = page.offset > 0 ? Math.max(0, page.offset - SEARCH_PAGE_LIMIT) : null;
  const first = page.offset + 1, last = page.offset + result.hits.length;
  // The end of a ranking mode's candidate window (R42, R43): the result itself reached the window's boundary, whatever
  // `total` says; a result that ended before it ends the list, though the requested range reaches the boundary.
  const windowEnd = next === null && result.countScope === COUNT_SCOPE.window && result.rankingLimit !== undefined && last >= result.rankingLimit;
  const where = result.hits.length === 0 ? SEARCH_WORDS.emptyPage
    : next !== null ? `${formatInt(first)}–${formatInt(last)} of ${formatInt(Number(result.total))}`
    : windowEnd ? `${SEARCH_WORDS.windowEnd} · ${formatInt(first)}–${formatInt(last)}` : `End of list · ${messages(result.total)}`;
  return <>
    {result.hits.length > 0 && <ol className="hits" start={first}>{result.hits.map((hit) => <Hit key={`${hit.message.room}#${hit.message.seq}`} hit={hit} query={spec.query} mode={mode} account={account} now={now}
      open={() => actions.open(hit.message.room, hit.message.seq)} />)}</ol>}
    <nav className="list-foot list-end search-paging" aria-label="Pages of results">
      {previous !== null && <button type="button" className="btn btn-sm" onClick={() => actions.page(previous)}><UiIcon name="arrow-left" small />Previous page</button>}
      <span data-search-where="">{where}</span>
      {next !== null && <button type="button" className="btn btn-sm" onClick={() => actions.page(next)}>Next page<UiIcon name="arrow-right" small /></button>}
    </nav>
  </>;
}
