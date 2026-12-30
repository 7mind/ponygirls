/**
 * The search page (U18; design 9.8; choice 10, notes N16, N17; the mockup of the search unification, page 11, in place
 * of the form of views 9a to 9g, 9i to 9m). One field holds the whole query: the search text and the terms `room:`,
 * `sender:`, `kind:` (Q207), `archived:` and `mode:` (`query.ts`). The shortcut row under it only edits that string:
 * "This room" and "All my rooms" set or remove its `room:` term and are shown pressed by what the draft holds (an
 * administrator's one room of others has its chip beside them, 9i); an inserter per term puts the field into the draft
 * and the caret after it, or selects the value of a term the draft already holds; "Query syntax" opens the dialect in
 * short. A search runs when the person presses Enter (or presses Search, or a scope button once a search was made or
 * refused, which submits the draft as it then stands, exactly as Enter does), never while they type and never by an
 * inserter. What the results say (summary, scope, query, the not-found room, the administrator's notice) is the page's
 * own search, never the draft, whose scope has its own indicators (the pressed button, the chip of 9i). Handles, room
 * ids, the server's messages and excerpts are plain text; an excerpt is a chunk of a Markdown body, cut anywhere, so it
 * is shown as text with the words of the search text marked, never formatted (`excerptOf`).
 */
import { Fragment, useEffect, useId, useLayoutEffect, useMemo, useRef, useState, type FormEvent, type KeyboardEvent, type ReactNode } from "react";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import type { SearchHit } from "@ponygirls/blabber-api/blabber/api/SearchHit.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import {
  createHoverIntent, highlightMatchParts, isComposingEvent, isPrimaryPointerEvent, measureCaretAnchor,
  moveActiveIndex, nextEscapeAction, positionPopupVertical, preselectedIndex, scrollOptionIntoView,
} from "ui-web/query-combobox.js";
import { UiIcon } from "./Masthead.tsx";
import { useOverlay } from "./overlay.ts";
import { draftScope, parseQuery, TERM_NAMES, withArchived, withField, withoutRoom, withRoom, type TermName } from "./query.ts";
import { RetryButton } from "./Retry.tsx";
import { roomHash } from "./router.ts";
import { COUNT_SCOPE, excerptOf, nextOffset, offeredModes, SEARCH_BOUNDS, SEARCH_PAGE_LIMIT, type SearchCheck, type SearchPage as Page, type SearchSnapshot } from "./search.ts";
import { formatInt, localDay, localTime, personHandle, secondsUntil, utcTitle } from "./words.ts";

const SECOND_MS = 1000;
export const MODE_WORDS: Readonly<Record<SearchMode, string>> = { [SearchMode.Lexical]: "Lexical", [SearchMode.Semantic]: "Semantic", [SearchMode.Hybrid]: "Hybrid" };
/** The terms as a refusal names them: "room:, sender:, kind:, archived: and mode:". */
const TERM_LIST = `${TERM_NAMES.slice(0, -1).map((name) => `${name}:`).join(", ")} and ${TERM_NAMES[TERM_NAMES.length - 1]}:`;
/** What each term takes, said for a value that is none of it (the ids' syntax: R28, R46). */
const VALUE_WORDS: Readonly<Record<TermName, string>> = {
  room: 'room: takes a room id: 1 to 63 characters, lower-case letters, digits, ".", "_" and "-", starting with a letter or digit.',
  sender: 'sender: takes an account id: 1 to 32 characters, lower-case letters, digits, ".", "_" and "-", starting with a letter or digit.',
  kind: "kind: takes room or direct, in lower case.",
  archived: "archived: takes true or false, in lower case.",
  mode: "mode: takes lexical, semantic or hybrid, in lower case.",
};
/** The dialect in short, for "Query syntax" (`query.ts` holds its rules). */
const SYNTAX_WORDS = Object.freeze({
  text: 'Words and "quoted text" are searched. Terms narrow the search; each may be given once, anywhere in the query.',
  terms: [
    { term: "room:<room id>", says: "one room; without it, all your rooms" },
    { term: "sender:<account id>", says: "messages of one account" },
    { term: "kind:room|direct", says: "room messages only, or direct messages only" },
    { term: "archived:true", says: "archived rooms too" },
    { term: "mode:lexical|semantic|hybrid", says: "the mode as chosen; without it hybrid when the server offers it, otherwise lexical" },
  ],
  colon: 'A word with a colon is read as a term: text that holds a colon goes into quotes, "error: timeout". Attributes alone are not searched.',
});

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
    case "terms-only": return `Attributes alone are not searched. Add the words to search for: ${TERM_LIST} only narrow a search.`;
    case "unknown-name": return `A word with a colon is read as a term, and its name is not one of ${TERM_LIST}. Text that holds a colon goes into quotes: "error: timeout".`;
    case "repeated-name": return `${check.name}: is given twice; a query takes each term at most once.`;
    case "invalid-value": return VALUE_WORDS[check.name];
    case "unclosed-string": return "A quoted text has no closing double quote.";
    case "invalid-string": return 'A quoted text is a JSON string: a backslash is written \\\\, a double quote \\", and a tab or a line break as an escape.';
    case "unpaired-surrogate": return "A quoted text holds half of a surrogate pair, which is no character.";
    case "stray-quote": return 'A double quote stands inside a word. A quoted text starts and ends with a double quote, with white space around it; a term may quote its whole value: sender:"alice".';
    case "too-long": return `The search text has ${formatInt(check.units)} characters; at most ${formatInt(SEARCH_BOUNDS.queryUnits)} are allowed.`;
    case "nul": return "The search text may not contain a NUL character.";
    case "offset": return "This page lies beyond the ranking window of the search.";
    case "mode-not-offered": return `${MODE_WORDS[check.mode]} search is not offered by this server.`;
    case "kind-not-indexed": return "Direct messages are not indexed for search on this server.";
  }
}

export interface SearchActions {
  /** The first page of a query string. */
  submit(query: string): void;
  page(offset: number): void;
  retry(): void;
  open(room: string, seq: number): void;
  wantModes(): void;
}

export interface SearchPageProps {
  search: SearchSnapshot;
  account: string;
  /** Known rooms for `room:` IntelliSense completion. */
  rooms?: readonly RoomEntry[] | null;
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

const TERM_DETAILS: Readonly<Record<TermName, string>> = {
  room: "limit to one room",
  sender: "messages from one account",
  kind: "room or direct messages",
  archived: "include archived rooms",
  mode: "lexical, semantic, or hybrid",
};

interface Suggestion {
  readonly label: string;
  readonly insertText: string;
  readonly description: string;
  readonly appendSpace: boolean;
  readonly disabled?: boolean;
}

interface CompletionSite {
  readonly kind: "field" | "value";
  readonly field?: TermName;
  readonly start: number;
  readonly end: number;
  readonly query: string;
  readonly items: readonly Suggestion[];
}

function usedTermsExcluding(draft: string, activeStart: number, activeEnd: number): Set<TermName> {
  const used = new Set<TermName>();
  const re = /\S+/g;
  let match: RegExpExecArray | null;
  while ((match = re.exec(draft)) !== null) {
    const start = match.index, end = start + match[0].length;
    if (start === activeStart && end === activeEnd) continue;
    const colon = match[0].indexOf(":");
    if (colon > 0 && !match[0].slice(0, colon).includes('"')) {
      const name = match[0].slice(0, colon).toLowerCase() as TermName;
      if ((TERM_NAMES as readonly string[]).includes(name)) used.add(name);
    }
  }
  return used;
}

function computeCompletions(
  draft: string,
  caret: number,
  rooms: readonly RoomEntry[] | null | undefined,
  account: string,
  capabilities: SearchSnapshot["capabilities"],
  manual: boolean,
): CompletionSite | null {
  if (caret < 0 || caret > draft.length) return null;
  // Find token boundaries around caret; skip if inside quotes.
  let inQuote = false, escaped = false;
  for (let i = 0; i < caret; i++) {
    const ch = draft[i]!;
    if (escaped) { escaped = false; continue; }
    if (inQuote && ch === "\\") { escaped = true; continue; }
    if (ch === '"') inQuote = !inQuote;
  }
  if (inQuote) return null;

  let start = caret;
  while (start > 0 && !/\s/u.test(draft[start - 1]!)) start--;
  let end = caret;
  while (end < draft.length && !/\s/u.test(draft[end]!)) end++;
  const token = draft.slice(start, end);
  const beforeCaret = draft.slice(start, caret);
  const used = usedTermsExcluding(draft, start, end);
  const colon = beforeCaret.indexOf(":");

  if (colon === -1) {
    const query = beforeCaret.toLowerCase();
    if (query === "" && !manual) return null;
    const items: Suggestion[] = TERM_NAMES
      .filter((name) => !used.has(name) && `${name}:`.startsWith(query))
      .map((name) => ({ label: `${name}:`, insertText: `${name}:`, description: TERM_DETAILS[name], appendSpace: false }));
    return items.length > 0 ? { kind: "field", start, end, query, items } : null;
  }

  const name = beforeCaret.slice(0, colon).toLowerCase();
  if (!(TERM_NAMES as readonly string[]).includes(name) || used.has(name as TermName)) return null;
  const typedValue = beforeCaret.slice(colon + 1);
  const lower = typedValue.toLowerCase();
  const candidates: Array<{ value: string; description: string }> = [];

  if (name === "kind") {
    candidates.push({ value: "room", description: "room messages only" }, { value: "direct", description: "direct messages only" });
  } else if (name === "archived") {
    candidates.push({ value: "true", description: "include archived rooms" }, { value: "false", description: "active rooms only" });
  } else if (name === "mode") {
    const parsed = parseQuery(draft);
    const kind = parsed.query === null ? "all" : parsed.query.terms.direct === true ? "direct" : parsed.query.terms.direct === false ? "room" : "all";
    const allowed = capabilities === null ? [SearchMode.Hybrid, SearchMode.Lexical, SearchMode.Semantic] : offeredModes(capabilities, kind);
    const order: Array<{ mode: SearchMode; value: string; description: string }> = [
      { mode: SearchMode.Hybrid, value: "hybrid", description: "words and meaning" },
      { mode: SearchMode.Lexical, value: "lexical", description: "exact words" },
      { mode: SearchMode.Semantic, value: "semantic", description: "meaning" },
    ];
    for (const entry of order) {
      if (allowed.includes(entry.mode)) candidates.push({ value: entry.value, description: entry.description });
    }
  } else if (name === "room") {
    for (const entry of rooms ?? []) {
      candidates.push({ value: entry.room.id, description: entry.room.archivedAt !== undefined ? "archived room" : entry.joined ? "joined" : "room" });
    }
  } else if (name === "sender") {
    candidates.push({ value: account, description: "your account" });
  }

  const matched = candidates.filter((entry) => entry.value.toLowerCase().startsWith(lower));
  if (matched.length === 0) return null;
  if (!manual && matched.length === 1 && matched[0]!.value.toLowerCase() === lower && end === caret) return null;
  const items: Suggestion[] = matched.slice(0, 16).map((entry) => ({
    label: entry.value,
    insertText: `${name}:${entry.value}`,
    description: entry.description,
    appendSpace: true,
  }));
  return { kind: "value", field: name as TermName, start, end, query: lower, items };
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
  const room = `#${message.room}`;
  return <li className="hit" data-hit={`${message.room}#${message.seq}`}>
    <a className="hit-link" href={roomHash(message.room, message.seq)} onClick={open}>
      <span className="hit-head"><span className="chip chip-outline hit-room" title={room}><span className="truncate">{room}</span></span> <span className="h-handle">{sender}</span>{sender === you && <span className="h-you">(you)</span>}{" "}
        {message.senderKind === ParticipantKind.Human ? <span className="chip chip-person">person</span> : <span className="chip chip-outline chip-harness">{message.agent?.harness ?? "agent"}</span>}{" "}
        {message.to.length > 0 && <span className="chip chip-direct"><UiIcon name="mail" small />direct → {message.to.map((handle) => handle === you ? "you" : handle).join(", ")}</span>}
        <span className="hit-meta"><time dateTime={message.createdAt} title={utcTitle(message.createdAt)}>{localTime(message.createdAt)}</time>{today ? "" : ` (${localDay(message.createdAt).slice(5)})`} · #{message.seq}</span></span>
      <span className="hit-excerpt">{excerpt.before && "…"}{excerpt.parts.map((part, index) => part.mark ? <mark key={index}>{part.text}</mark> : <span key={index}>{part.text}</span>)}{excerpt.after && "…"}</span>
      {!excerpt.marked && mode !== SearchMode.Lexical && <span className="hit-note">{SEARCH_WORDS.semanticMatch}</span>}
    </a></li>;
}

/** The draft a search page starts with: the query string of the page's search, the term of the room whose menu opened
 * it and a space (choice 10), or nothing. */
function initialDraft(search: SearchSnapshot): string {
  if (search.page !== null) return search.page.spec.source;
  if (search.check !== null && search.draftSource !== undefined && search.draftSource !== null) return search.draftSource;
  return search.scoped && search.origin !== null ? withRoom("", search.origin) : "";
}

/** A selection of the field in UTF-16 units; a caret when `start` equals `end`. */
interface Selection { readonly start: number; readonly end: number }

/** "Query syntax": the dialect in short, in a popover (closed by Escape and by a press or focus outside it). */
function QuerySyntax() {
  const overlay = useOverlay();
  return <div className="anchor" ref={overlay.anchor}>
    <button type="button" ref={overlay.trigger} className="link-button" aria-haspopup="dialog" aria-expanded={overlay.open} onClick={overlay.toggle}>Query syntax</button>
    {overlay.open && <section className="popover search-syntax" role="dialog" aria-label="Query syntax">
      <p>{SYNTAX_WORDS.text}</p>
      <dl className="dl dl-stack">{SYNTAX_WORDS.terms.map((entry) => <Fragment key={entry.term}><dt>{entry.term}</dt><dd>{entry.says}</dd></Fragment>)}</dl>
      <p>{SYNTAX_WORDS.colon}</p>
    </section>}
  </div>;
}

export function SearchPage({ search, account, rooms, privileged, pacedUntil, offline, updateRequired, notice, now, actions }: SearchPageProps) {
  const [draft, setDraft] = useState(() => initialDraft(search));
  // A search afresh starts with the caret at the end of its draft; a page shown again keeps the focus where it is.
  const [selection, select] = useState<Selection | null>(() => search.page === null ? { start: draft.length, end: draft.length } : null);
  const field = useRef<HTMLInputElement>(null);
  const barRef = useRef<HTMLDivElement>(null);
  const popupRef = useRef<HTMLDivElement>(null);
  const listRef = useRef<HTMLUListElement>(null);
  const hoverIntent = useRef(createHoverIntent());
  const composing = useRef(false);
  const listId = useId();
  const [caret, setCaret] = useState(() => draft.length);
  const [suggestOpen, setSuggestOpen] = useState(false);
  const [manualOpen, setManualOpen] = useState(false);
  const [active, setActive] = useState<number | null>(null);
  const [escapeArmed, setEscapeArmed] = useState(false);

  const site = useMemo(
    () => suggestOpen && !offline ? computeCompletions(draft, caret, rooms, account, search.capabilities, manualOpen) : null,
    [suggestOpen, offline, draft, caret, rooms, account, search.capabilities, manualOpen],
  );
  const items = site?.items ?? [];
  const popupShown = site !== null && items.length > 0;

  useEffect(() => {
    if (!popupShown || site === null) { setActive(null); return; }
    setActive(preselectedIndex(site.kind, site.items));
    hoverIntent.current.reset();
  }, [popupShown, site?.kind, site?.start, site?.query, items.length]);

  useLayoutEffect(() => {
    if (!popupShown || site === null) return;
    measureCaretAnchor(field.current, barRef.current, popupRef.current, site.start);
    positionPopupVertical(popupRef.current, barRef.current);
  }, [popupShown, site?.start, items.length]);

  useEffect(() => {
    if (!popupShown || active === null) return;
    hoverIntent.current.markProgrammaticScroll();
    scrollOptionIntoView(listRef.current, active);
  }, [popupShown, active]);

  // With the render that put an edit's draft into the field, before anything else sees the document: the field has the
  // focus and the edit's selection.
  useLayoutEffect(() => {
    if (selection === null) return;
    const input = field.current;
    if (input === null) throw new Error("search invariant: a selection for a field that is not in the document");
    input.focus();
    input.setSelectionRange(selection.start, selection.end);
    setCaret(selection.end);
  }, [selection]);
  // The capabilities are read once the page is shown (and by a search when stale).
  useEffect(() => { actions.wantModes(); }, []);
  const page = search.page;
  const waitUntil = pacedUntil !== null && pacedUntil > now() ? pacedUntil : null;
  useSeconds(page !== null && page.status === "loading" ? waitUntil : null, now);
  const disabled = offline || updateRequired;
  const isDraftModified = page !== null && draft !== page.spec.source;

  const acceptSuggestion = (item: Suggestion) => {
    if (site === null) return;
    const after = draft.slice(site.end);
    const pad = item.appendSpace && (after === "" || !/^\s/u.test(after)) ? " " : "";
    const next = draft.slice(0, site.start) + item.insertText + pad + after;
    const nextCaret = site.start + item.insertText.length + pad.length;
    setDraft(next);
    setCaret(nextCaret);
    select({ start: nextCaret, end: nextCaret });
    setEscapeArmed(false);
    if (!item.appendSpace) {
      setSuggestOpen(true);
      setManualOpen(true);
    } else {
      setSuggestOpen(false);
      setManualOpen(false);
    }
  };

  /** Submits `query`; when the dialect refuses it, the range of what is wrong is selected in the field (the same
   * reading of the string as the search's own check before sending, whose refusal the page shows). */
  const submit = (query: string) => {
    setSuggestOpen(false);
    setManualOpen(false);
    actions.submit(query);
    const refusal = parseQuery(query).refusal;
    if (refusal !== null) select({ start: refusal.start, end: refusal.end });
  };
  const submitForm = (event: FormEvent) => { event.preventDefault(); if (!disabled && !composing.current) submit(draft); };

  const onInputKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (isComposingEvent(event, composing.current)) return;
    if (event.key === " " && event.ctrlKey && !event.altKey && !event.metaKey) {
      event.preventDefault();
      setCaret(event.currentTarget.selectionEnd ?? draft.length);
      setSuggestOpen(true);
      setManualOpen(true);
      setEscapeArmed(false);
      return;
    }
    if (popupShown) {
      if (event.key === "ArrowDown") {
        event.preventDefault();
        setActive((prev) => moveActiveIndex(prev, 1, items));
        return;
      }
      if (event.key === "ArrowUp") {
        event.preventDefault();
        setActive((prev) => moveActiveIndex(prev, -1, items));
        return;
      }
      if (event.key === "Tab" && items.length > 0) {
        event.preventDefault();
        acceptSuggestion(items[active ?? 0]!);
        return;
      }
      if (event.key === "Enter" && active !== null && items[active] !== undefined) {
        event.preventDefault();
        acceptSuggestion(items[active]!);
        return;
      }
    } else if (event.key === "ArrowDown" && !event.altKey && !event.ctrlKey && !event.metaKey) {
      const nextSite = computeCompletions(draft, event.currentTarget.selectionEnd ?? draft.length, rooms, account, search.capabilities, true);
      if (nextSite !== null && nextSite.items.length > 0) {
        event.preventDefault();
        setCaret(event.currentTarget.selectionEnd ?? draft.length);
        setSuggestOpen(true);
        setManualOpen(true);
        return;
      }
    }
    if (event.key === "Escape") {
      const action = nextEscapeAction(popupShown, draft.length > 0, escapeArmed);
      if (action === "dismiss") {
        event.preventDefault();
        setSuggestOpen(false);
        setManualOpen(false);
        setEscapeArmed(false);
      } else if (action === "arm") {
        event.preventDefault();
        setEscapeArmed(true);
      } else if (action === "clear") {
        event.preventDefault();
        setDraft("");
        setCaret(0);
        setEscapeArmed(false);
      }
      return;
    }
    if (escapeArmed) setEscapeArmed(false);
  };
  /** A scope button edited the draft: a search already made (or refused) runs again with the draft as it then stands,
   * as Enter does. */
  const rescope = (edited: string) => {
    setSuggestOpen(false);
    setManualOpen(false);
    setDraft(edited);
    if ((search.page !== null || search.check !== null) && !disabled) submit(edited);
  };
  /** An inserter: an edit of the draft alone, at the field's caret. */
  const insert = (name: TermName) => {
    const caretPos = field.current === null ? null : field.current.selectionEnd;
    if (caretPos === null) throw new Error("search invariant: an inserter without the field's caret");
    const edit = withField(draft, caretPos, name);
    setDraft(edit.text);
    setCaret(edit.end);
    select({ start: edit.start, end: edit.end });
    setSuggestOpen(true);
    setManualOpen(true);
  };
  const origin = search.origin;
  const scope = draftScope(draft);
  // An administrator's room of which the account is no member, as the draft's one room: term names it (9i).
  const theirs = scope.kind === "room" && privileged(scope.room) ? `Room ${scope.room} (as administrator)` : null;
  const shownSpec = page === null ? null : page.spec;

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

  const describedBy = [offline ? "search-off" : null, search.check !== null ? "search-check-msg" : null].filter(Boolean).join(" ") || undefined;
  const activeOptionId = popupShown && active !== null ? `${listId}-opt-${active}` : undefined;

  return <main className="search-page" id="main" tabIndex={-1}>
    {notice}
    <form className="viewbar" role="search" aria-label="Search messages" id="search-form" onSubmit={submitForm}>
      <div className="querybar" ref={barRef} data-invalid={search.check !== null ? "true" : undefined}>
        <UiIcon name="search" />
        <input ref={field} type="search" role="combobox" aria-label="Search text" aria-autocomplete="list"
          aria-expanded={popupShown} aria-controls={popupShown ? listId : undefined} aria-activedescendant={activeOptionId}
          aria-invalid={search.check !== null || undefined} aria-describedby={describedBy}
          placeholder="Search messages by words or meaning" value={draft} disabled={offline} autoComplete="off" spellCheck={false}
          onCompositionStart={() => { composing.current = true; }}
          onCompositionEnd={(event) => { composing.current = false; setCaret(event.currentTarget.selectionEnd ?? event.currentTarget.value.length); }}
          onChange={(event) => {
            const val = event.target.value;
            setDraft(val);
            setCaret(event.target.selectionEnd ?? val.length);
            setSuggestOpen(true);
            setManualOpen(false);
            setEscapeArmed(false);
          }}
          onSelect={(event) => setCaret(event.currentTarget.selectionEnd ?? draft.length)}
          onBlur={() => { setSuggestOpen(false); setManualOpen(false); setEscapeArmed(false); }}
          onKeyDown={onInputKeyDown} />
        {isDraftModified && <span className="chip search-draft" title="Draft differs from the results shown">Draft</span>}
        {draft.length > 0 && !offline && <button type="button" tabIndex={-1} className="btn btn-ghost btn-sm btn-icon" aria-label="Clear search" title="Clear search"
          onClick={() => { setDraft(""); setCaret(0); setSuggestOpen(false); setManualOpen(false); setEscapeArmed(false); field.current?.focus(); }}><UiIcon name="x" small /></button>}
        <button className="btn btn-primary" type="submit" disabled={disabled}>Search</button>
        {popupShown && site !== null && <div ref={popupRef} className="query-suggest">
          <div className="suggest-head">
            <span>{site.kind === "value" && site.field !== undefined ? `${site.field}: values` : "Search filters"}</span>
            <span>{`${items.length} ${items.length === 1 ? "option" : "options"}`}</span>
          </div>
          <ul ref={listRef} role="listbox" id={listId} aria-label="Query suggestions">
            {items.map((item, index) => {
              const parts = highlightMatchParts(item.label, site.query);
              const kind = site.kind === "value" ? "value" : "field";
              return <li key={item.insertText} id={`${listId}-opt-${index}`} role="option" aria-label={item.label} aria-selected={active === index}
                onMouseMove={(event) => { if (hoverIntent.current.shouldActivate(event.clientX, event.clientY)) setActive(index); }}
                onPointerDown={(event) => {
                  if (!isPrimaryPointerEvent(event)) return;
                  event.preventDefault();
                  acceptSuggestion(item);
                }}>
                <span className="suggest-main">
                  <span className="suggest-label">{parts.map((part, pIndex) => part.match ? <mark key={pIndex}>{part.text}</mark> : <Fragment key={pIndex}>{part.text}</Fragment>)}</span>
                  <span className="suggest-desc">{item.description}</span>
                </span>
                <span className="suggest-meta">
                  <span className="suggest-kind" data-kind={kind}>{kind}</span>
                </span>
              </li>;
            })}
          </ul>
          <footer className="suggest-foot" aria-hidden="true">
            <span><kbd className="kbd">↑</kbd> <kbd className="kbd">↓</kbd> select</span>
            <span><kbd className="kbd">Ctrl</kbd>+<kbd className="kbd">Space</kbd> reopen</span>
            <span><kbd className="kbd">Esc</kbd> close</span>
            <span className="suggest-enter">Enter → {active !== null ? "Insert" : "Search"}</span>
          </footer>
        </div>}
      </div>
    </form>
    {offline && <p className="search-offline" id="search-off"><UiIcon name="alert" small />{SEARCH_WORDS.offline}</p>}
    {/* The row edits the field: its scope buttons and inserters are disabled while the field is. A label that holds a
        room id is cut where the row ends; its title holds the id whole. */}
    <div className="filterbar search-filters" role="group" aria-label="Filter shortcuts">
      {origin !== null && <button type="button" className="filter" aria-pressed={scope.kind === "room" && scope.room === origin} title={`room:${origin}`} disabled={offline}
        onClick={() => rescope(withRoom(draft, origin))}><span className="truncate">{`This room: ${origin}`}</span></button>}
      <button type="button" className="filter" aria-pressed={scope.kind === "all"} disabled={offline} onClick={() => rescope(withoutRoom(draft))}>{SEARCH_WORDS.allRooms}</button>
      {theirs !== null && <span className="chip chip-warn" title={theirs}><UiIcon name="shield" small /><span className="truncate">{theirs}</span></span>}
      <span className="filter-divider hide-sm" aria-hidden="true" />
      {TERM_NAMES.map((name) => <button key={name} type="button" className="filter filter-field" aria-label={`Add ${name} filter`} disabled={offline} onClick={() => insert(name)}>{`${name}:`}</button>)}
      <div className="sortline"><QuerySyntax /></div>
    </div>
    {search.check !== null && <div id="search-check-msg"><p className="search-check" role="alert" data-search-check={search.check.kind}>{checkWords(search.check)}</p></div>}
    {done !== null && <p className="search-summary" data-search-summary="">Mode <strong>{MODE_WORDS[done.page.mode!]}</strong>{` ${done.page.automatic ? "(automatic)" : "(chosen)"} · ${countWords(done)} · ${scopeWords(done.page)}`}</p>}
    {notices.length > 0 && <div className="search-notices">{notices}</div>}
    <section className={`search-results${offline ? " is-stale" : ""}`} aria-label="Search results">
      <Results page={page} account={account} now={now} waitUntil={waitUntil} actions={actions} allRooms={() => rescope(withoutRoom(draft))} archivedToo={() => rescope(withArchived(draft))} />
    </section>
  </main>;
}

/** `allRooms`, `archivedToo`: the result's own buttons, which edit the draft's `room:` or `archived:` term and submit it. */
function Results({ page, account, now, waitUntil, actions, allRooms, archivedToo }: {
  page: Page | null; account: string; now: () => number; waitUntil: number | null; actions: SearchActions; allRooms(): void; archivedToo(): void;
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
      <div className="notice-actions"><button type="button" className="btn btn-sm" onClick={allRooms}>Search all my rooms</button></div></div></div>;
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
    <div className="row">{!spec.includeArchived && <button type="button" className="btn" onClick={archivedToo}>Include archived rooms</button>}
      {spec.room !== null && <button type="button" className="btn" onClick={allRooms}>Search all my rooms</button>}</div></div>;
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
    {result.hits.length > 0 && <ol className="hits" start={first}>{result.hits.map((hit) => <Hit key={`${hit.message.room}#${hit.message.seq}`} hit={hit} query={spec.plain} mode={mode} account={account} now={now}
      open={() => actions.open(hit.message.room, hit.message.seq)} />)}</ol>}
    <nav className="list-foot list-end search-paging" aria-label="Pages of results">
      {previous !== null && <button type="button" className="btn btn-sm" onClick={() => actions.page(previous)}><UiIcon name="arrow-left" small />Previous page</button>}
      <span data-search-where="">{where}</span>
      {next !== null && <button type="button" className="btn btn-sm" onClick={() => actions.page(next)}>Next page<UiIcon name="arrow-right" small /></button>}
    </nav>
  </>;
}
