/**
 * Search (U18; design 8.5, 8.8, 9.8; the rulings R37 to R48 in the model's comments of `SearchRequest`, `SearchHit`,
 * `SearchResult` and `SearchCapabilities`). One search of the page at a time, read under the workspace's authority:
 *
 * - A search is submitted as one query string (`query.ts`: search text and the terms `room:`, `sender:`, `kind:`,
 *   `archived:`, `mode:`), compiled here to the description the request is built from (`searchOf`); the request's
 *   members are those of the form this string replaced.
 * - Checks before sending: the dialect's refusals (an unknown or repeated name, a value that is none of its term, among
 *   them a sender that is no account id, R46, a malformed string), then the contract's fixed bounds (`Identity.limits`
 *   holds none for search): a search text of 1 to 2,048 UTF-16 units, without NUL, not blank (R37), which a string of
 *   terms alone is; `limit` 1 to 50; `offset` from 0 and below the mode's remembered ranking window (R43). A refused
 *   search sends nothing.
 * - Modes come from `capabilities`, read at the first search, again after an `unavailable` and, when older than five
 *   minutes, before any search request (a page's too, whose ranking keeps its mode). Without a `mode:` term the mode is
 *   automatic: Hybrid when listed for the kind of message, else Lexical with the fallback notice; an explicit mode is
 *   never replaced.
 * - One retry rule (8.5, 10.3), by `Failure.code` and `Retry-After`, never by the text: an `unavailable` waits the
 *   stated time (the route's pause of the workspace, P5) and is retried once with the capabilities read again; an
 *   request that starts an automatic ranking, asked in another mode, is retried as Lexical when Lexical is offered (the
 *   notice shows the answer's message); an explicit mode and a move within a ranking keep their mode.
 * - Each page is bound to the checked, immutable description of the search that made it (`SearchPage.spec`): a
 *   submission the checks refuse (the mode's and the kind's availability included, after the capabilities were read
 *   when they had to be) changes nothing but the refusal shown; Next, Retry and a restart in a new epoch use the page's
 *   own description. An execution writes only into the page it was started for, never into the page on screen.
 * - A page request either starts a ranking (a submission, and Retry or a restart of such a request) or moves within one
 *   (Next, Previous, and Retry or a restart of such a request): only a request that starts an automatic ranking may fall
 *   back to Lexical; a move keeps the ranking's mode, also to the first page.
 * - N40 (rule 9.22.8): every request carries `othersDirect: false`, whatever the administrator's switch says.
 * - An answer is checked against its request (mode, count scope, at most `limit` hits, Chat messages only, the named
 *   room, the kind and the sender asked for, no message between other accounts, no duplicate, the chunk inside the body);
 *   one that does not match is an `invalid-response`.
 * - What an administrator's search in a named room of which the account is no member read is privileged (rules 9.13.7,
 *   9.16): it belongs to the read authority it was read under and goes with it; the workspace asks (`holdsPrivileged`,
 *   `revised`, `purged`), before it starts any read of the new authority or tells anybody. Whether a page is privileged
 *   is the account's membership of its room as the workspace knows it now (`SearchDeps.privileged`), the same answer for
 *   "is something privileged held" and "must this page go". A named room's accepted answer is a read of the room under
 *   its epoch (`ReadAuthority.seen`); its `not-found` is a loss of the room (rule 9.13.8), told to the workspace
 *   (`lost`).
 * - Nothing of a search is written to browser storage; the query is not put into the address either.
 */
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import type { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { Aborted, ApiFailure, FAILURE_CODE, InvalidResponse, NetworkFailure } from "./api.ts";
import { parseQuery, type QueryRefusal } from "./query.ts";
import type { RequestOf, ResultOf } from "./wire.ts";

/** The contract's fixed bounds of a search (the model's comment of `SearchRequest`; R37, R43). */
export const SEARCH_BOUNDS = Object.freeze({ queryUnits: 2_048, limitMin: 1, limitMax: 50, offsetMax: 2_147_483_647 });
/** Hits per page of the search view (within `SEARCH_BOUNDS`). */
export const SEARCH_PAGE_LIMIT = 20;
/** Capabilities older than this are read again before a search (design 10.3, as the extension does). */
export const CAPABILITIES_MAX_AGE_MS = 300_000;
/** `SearchResult.countScope` (R42). */
export const COUNT_SCOPE = Object.freeze({ exact: "ExactMatches", window: "CandidateWindow" });
/**
 * The fixed text of a mode that is served only with an embedding endpoint (design 8.5; the model's comment of
 * `SearchCapabilities`: Semantic and Hybrid are listed only with one). Shown in the fallback notice when the capabilities
 * do not list Hybrid; when an `unavailable` answer caused the fallback, its own message is shown instead.
 */
export const SEMANTIC_NOT_CONFIGURED = "semantic retrieval is not configured; lexical-only capability";

/** The kind of message asked for (Q207): both (no `kind:` term), room messages (`kind:room`, `direct: false`), direct
 * messages (`kind:direct`, `direct: true`). */
export type SearchKind = "all" | "room" | "direct";
export type ModeChoice = "automatic" | SearchMode;

/** A search as the person submitted it: the query string, and what it asks for. */
export interface SearchSpec {
  /** The query string as typed: what the field shows for this search. */
  readonly source: string;
  /** The search text, the request's `query`. */
  readonly query: string;
  /** The search text read plainly, a quoted token as the string it stands for (`Query.plain`): what the excerpt of a
   * hit looks for. */
  readonly plain: string;
  readonly mode: ModeChoice;
  readonly kind: SearchKind;
  /** An account id, or "" for any sender. */
  readonly sender: string;
  readonly includeArchived: boolean;
  /** The one room searched; `null`: every room of which the account is a member. */
  readonly room: string | null;
}

/** Why the page refused to send a search. */
export type SearchCheck =
  /** The string is no query of the dialect. */
  | QueryRefusal
  | { kind: "blank" }
  /** Terms without search text: the server refuses a blank query (R37), and attributes alone are not searched. */
  | { kind: "terms-only" }
  | { kind: "too-long"; units: number }
  | { kind: "nul" }
  | { kind: "offset" }
  | { kind: "mode-not-offered"; mode: SearchMode }
  /** The capabilities list no mode for the kind asked for (`directModes` is empty when direct messages are not indexed). */
  | { kind: "kind-not-indexed" };

export interface SearchError { network: boolean; message: string; retryAt: number | null }

/** One page of a search: the search it belongs to, the mode it runs in, its state and what it read. */
export interface SearchPage {
  /** The search that made the page, as it passed the checks. */
  readonly spec: SearchSpec;
  readonly offset: number;
  /** The mode it is sent in; `null` until an automatic search chose it. */
  mode: SearchMode | null;
  /** The request starts a ranking (only then may an automatic one fall back) or moves within one (it keeps its mode). */
  readonly step: "start" | "move";
  /** For every member room: how many the room list held when the search was made (the summary's "in <n> rooms"); `null`
   * when no list was known then, and for a named room. */
  readonly scopeRooms: number | null;
  /** The page chose the mode (Automatic). */
  readonly automatic: boolean;
  /** Automatic fell back to Lexical: the text the notice shows (the server's message, or the contract's fixed text). */
  fallback: string | null;
  /** An administrator's search in a room of which the account is no member (rule 9.13.7), by the membership as the
   * workspace knows it when the snapshot is made. */
  readonly privileged: boolean;
  status: "loading" | "done" | "failed";
  /** An `unavailable` is waited out before its one retry: its message, shown as it is. */
  waiting: string | null;
  result: SearchResult | null;
  error: SearchError | null;
  /** The page's own check refused it. */
  check: SearchCheck | null;
  /** The named room answered `not-found` (absent, or not readable by the account: R38 gives both the same answer). */
  notFound: boolean;
}

export interface SearchSnapshot {
  /** Changes when the person starts a search afresh (the masthead's field, a room's "Search this room"): the field's
   * draft starts from the page's query string, or empty, or as the term of the room `origin` (`scoped`). */
  generation: number;
  /** A fresh search page from a room's menu: its draft is that room's `room:` term. */
  scoped: boolean;
  /** The room the search was started from or the page shows: "This room: <room>" (choice 10). */
  origin: string | null;
  /** The page's checks refused the last submission (or page): nothing was sent, and the page shown stays as it was. */
  check: SearchCheck | null;
  /** The rejected query text of a fresh submission when no search page exists yet, so the search page preserves what the user typed. */
  draftSource?: string | null;
  page: SearchPage | null;
  capabilities: SearchCapabilities | null;
  /** The hit the person opened last: its room page says when the message is gone (9g). It belongs to the search's
   * state: it goes at a purge, a reduction and with the workspace. */
  opened: { room: string; seq: number } | null;
}

/** The read authority a request belongs to: its abort signal, whether it is still the current one, and the record of a
 * room read under it (a later list without the room, or its `not-found`, is then a loss). */
export interface ReadAuthority { readonly signal: AbortSignal; current(): boolean; seen(room: string): void }

type SearchRoute = "search" | "capabilities";

export interface SearchDeps {
  now(): number;
  authority(): ReadAuthority;
  /** One request of the workspace: its pacing (P5), its end on 401 and `actor-mismatch`; `Aborted` once `current` fails. */
  request<K extends SearchRoute>(name: K, request: RequestOf<K>, signal: AbortSignal, current: () => boolean): Promise<ResultOf<K>>;
  /** Resolves when the route's pause (P5) has ended or `signal` aborted. */
  pause(route: SearchRoute, signal: AbortSignal): Promise<void>;
  /** Whether a search of `room` is privileged now: an administrator's, in a room of which the account is no member. */
  privileged(room: string | null): boolean;
  /** Nothing privileged may be read now: the role awaits its confirmation after a `rooms` frame. */
  confirming(): boolean;
  /** How many member rooms (archived ones only with `includeArchived`) the room list holds now; `null` without a list. */
  scopeRooms(includeArchived: boolean): number | null;
  account(): string;
  /** `forbidden`: the server refuses the page itself; the workspace ends (`true`). */
  refused(error: unknown): boolean;
  /** The deadline of a `rate-limited` or `unavailable` refusal (P5), else `null`. */
  retryAt(error: unknown): number | null;
  /** A named room answered `not-found`: the workspace's handling of a lost room (rule 9.13.8). */
  lost(room: string): void;
  changed(): void;
}

/** The modes the capabilities list for a kind of message: direct messages only, or room messages (and both). */
export function offeredModes(capabilities: SearchCapabilities, kind: SearchKind): readonly SearchMode[] {
  return kind === "direct" ? capabilities.directModes : capabilities.modes;
}

/** A query string compiled: the search it asks for, or the check that refused it. */
export type Compiled = { readonly spec: SearchSpec; readonly check: null } | { readonly spec: null; readonly check: SearchCheck };

/**
 * The search a query string asks for, or why the page refuses it: the dialect's refusal (`query.ts`), else the
 * contract's bounds of the search text (R37). Without a `mode:` term the mode is the page's to choose, without `room:`
 * every room of which the account is a member is searched, without `kind:` both kinds of message, without `sender:`
 * every sender; archived rooms only with `archived:true`.
 */
export function searchOf(source: string): Compiled {
  const refuse = (check: SearchCheck): Compiled => ({ spec: null, check });
  const parsed = parseQuery(source);
  if (parsed.query === null) return refuse(parsed.refusal);
  const { text, plain, terms } = parsed.query;
  // No text token: the search text is empty, R37's blank query (a text token is never blank).
  if (text === "") return refuse({ kind: Object.values(terms).some((value) => value !== null) ? "terms-only" : "blank" });
  if (text.length > SEARCH_BOUNDS.queryUnits) return refuse({ kind: "too-long", units: text.length });
  if (text.includes("\u0000")) return refuse({ kind: "nul" });
  return { spec: { source, query: text, plain, mode: terms.mode ?? "automatic", kind: terms.direct === null ? "all" : terms.direct ? "direct" : "room",
    sender: terms.sender ?? "", includeArchived: terms.archived === true, room: terms.room }, check: null };
}

/** The checks before sending that need the capabilities: an explicit mode they list for the kind, or for Automatic any
 * mode it may ask for (Hybrid or Lexical). */
export function checkMode(spec: SearchSpec, capabilities: SearchCapabilities): SearchCheck | null {
  const offered = offeredModes(capabilities, spec.kind);
  if (spec.mode === "automatic") return offered.includes(SearchMode.Hybrid) || offered.includes(SearchMode.Lexical) ? null : { kind: "kind-not-indexed" };
  return offered.includes(spec.mode) ? null : { kind: "mode-not-offered", mode: spec.mode };
}

/** An offset the page may send in `mode` (R43): from 0, and below the ranking window an answer of the mode reported. */
export function offsetAllowed(offset: number, window: number | undefined): boolean {
  return Number.isInteger(offset) && offset >= 0 && offset <= SEARCH_BOUNDS.offsetMax && (window === undefined || offset < window);
}

const DIRECT_OF: Readonly<Record<SearchKind, boolean | undefined>> = { all: undefined, room: false, direct: true };

/** The request of one page. `othersDirect` is always false (N40). */
export function searchRequest(spec: SearchSpec, mode: SearchMode, offset: number): SearchRequest {
  return new SearchRequest(spec.query, mode, spec.room ?? undefined, DIRECT_OF[spec.kind], spec.sender === "" ? undefined : spec.sender,
    spec.includeArchived, false, offset, SEARCH_PAGE_LIMIT);
}

/** A direct message between other accounts: neither its sender's account nor any recipient's is `account`. */
function betweenOthers(message: Message, account: string): boolean {
  return message.to.length > 0 && message.actor !== account && message.to.every((handle) => handle.split("/")[0] !== account);
}

/** Whether an answer is one of its request (the model's comments of `SearchRequest`, `SearchHit`, `SearchResult`). */
export function answers(request: SearchRequest, result: SearchResult, account: string): boolean {
  const lexical = request.mode === SearchMode.Lexical;
  if (result.mode !== request.mode || result.total < 0n || result.pending < 0n) return false;
  if (lexical ? result.countScope !== COUNT_SCOPE.exact || result.rankingLimit !== undefined
    : result.countScope !== COUNT_SCOPE.window || result.rankingLimit === undefined || result.rankingLimit < 1) return false;
  if (result.hits.length > request.limit) return false;
  const seen = new Set<string>();
  return result.hits.every(({ message, chunkStart, chunkEnd }) => {
    const key = `${message.room}\u0000${message.seq}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return message.kind === MessageKind.Chat && (request.room === undefined || message.room === request.room)
      && (request.direct === undefined || request.direct === message.to.length > 0)
      && (request.sender === undefined || message.actor === request.sender)
      && !betweenOthers(message, account)
      && Number.isInteger(chunkStart) && Number.isInteger(chunkEnd) && chunkStart >= 0 && chunkStart <= chunkEnd && chunkEnd <= message.body.length;
  });
}

/** The page after this one, within the total and the ranking window (R43); `null` at the end. */
export function nextOffset(page: { offset: number; result: SearchResult }): number | null {
  const next = page.offset + SEARCH_PAGE_LIMIT;
  const window = page.result.rankingLimit;
  return BigInt(next) < page.result.total && (window === undefined || next < window) ? next : null;
}

/** One piece of an excerpt: text, marked where it is a word of the query. */
export interface ExcerptPart { text: string; mark: boolean }
export interface Excerpt { parts: readonly ExcerptPart[]; before: boolean; after: boolean; marked: boolean }
/** At most this many UTF-16 units of a chunk are shown. */
export const EXCERPT_UNITS = 240;
/** How much of the chunk before the first word of the query the excerpt keeps when it has to cut. */
const EXCERPT_LEAD = 60;

/** Moves `index` off the second half of a surrogate pair, so that no cut splits a character. */
function boundary(text: string, index: number): number {
  const code = text.charCodeAt(index);
  return index > 0 && index < text.length && code >= 0xdc00 && code <= 0xdfff ? index - 1 : index;
}

/**
 * The excerpt of a hit (design 8.5, 6.3 of the brief): the best chunk (`chunkStart` to `chunkEnd`, UTF-16 units of the
 * body), at most `EXCERPT_UNITS` of it around the first word of the query found in it, with the words of the query marked
 * where they occur (case-insensitively). `query` is the search text read plainly (`SearchSpec.plain`): the words of a
 * quoted token are those of the string it stands for. The excerpt is plain text: a chunk can begin or end inside
 * Markdown (a code fence, a link), so it is never formatted; the view renders it as text nodes. `before`/`after`: body
 * text precedes or follows what is shown.
 */
export function excerptOf(body: string, chunkStart: number, chunkEnd: number, query: string): Excerpt {
  const chunk = body.slice(chunkStart, chunkEnd);
  const words = [...new Set(query.split(/\s+/).filter((word) => word !== ""))].sort((a, b) => b.length - a.length);
  const pattern = words.length === 0 ? null : new RegExp(words.map((word) => word.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")).join("|"), "giu");
  const first = pattern === null ? -1 : chunk.search(pattern);
  let from = 0, to = chunk.length;
  if (chunk.length > EXCERPT_UNITS) {
    from = boundary(chunk, first <= EXCERPT_LEAD ? 0 : first - EXCERPT_LEAD);
    to = boundary(chunk, Math.min(chunk.length, from + EXCERPT_UNITS));
  }
  const shown = chunk.slice(from, to);
  const parts: ExcerptPart[] = [];
  let marked = false;
  if (pattern === null) parts.push({ text: shown, mark: false });
  else {
    let at = 0;
    for (const match of shown.matchAll(pattern)) {
      if (match.index > at) parts.push({ text: shown.slice(at, match.index), mark: false });
      parts.push({ text: match[0], mark: true });
      marked = true;
      at = match.index + match[0].length;
    }
    if (at < shown.length) parts.push({ text: shown.slice(at), mark: false });
  }
  return { parts, before: chunkStart + from > 0, after: chunkStart + to < body.length, marked };
}

/** A page as the search holds it; whether it is privileged is asked when a snapshot is made. */
type HeldPage = Omit<SearchPage, "privileged">;
/** What a request that moves within a ranking carries from the page it moves from. */
interface Carried { mode: SearchMode; automatic: boolean; fallback: string | null }
function carriedOf(page: HeldPage): Carried | null { return page.mode === null ? null : { mode: page.mode, automatic: page.automatic, fallback: page.fallback }; }

/** The state of the page's search, owned by the workspace (one credential). */
export class Search {
  private readonly deps: SearchDeps;
  private origin: string | null = null;
  private generation = 0;
  private scoped = false;
  private check: SearchCheck | null = null;
  private draftSource: string | null = null;
  private page: HeldPage | null = null;
  private controller: AbortController | null = null;
  private capabilities: SearchCapabilities | null = null;
  private capabilitiesAt = 0;
  private capabilitiesRead: Promise<SearchCapabilities> | null = null;
  /** The ranking window per mode, as the answers reported it (R43). */
  private readonly windows = new Map<SearchMode, number>();
  private opened: { room: string; seq: number } | null = null;
  /** Counts the person's acts on the search: a submission that waits for the capabilities goes on only while it is the
   * latest act. */
  private acts = 0;

  constructor(deps: SearchDeps) { this.deps = deps; }

  /** Made anew at every call: whether the page is privileged is the membership as the workspace knows it now. The
   * workspace keeps its own snapshot until it tells its subscribers of a change. */
  snapshot(): SearchSnapshot {
    const page = this.page;
    return { generation: this.generation, scoped: this.scoped, origin: this.origin, check: this.check, draftSource: this.draftSource,
      page: page === null ? null : { ...page, privileged: this.deps.privileged(page.spec.room) }, capabilities: this.capabilities, opened: this.opened };
  }

  /** A search afresh (choice 10): `origin` is the room "This room" offers; `scoped`: the draft starts as that room's
   * term (a room's "Search this room"), else empty. What an earlier search showed goes. */
  begin(origin: string | null, scoped: boolean): void {
    this.acts++;
    this.controller?.abort();
    this.controller = null;
    this.generation++;
    this.origin = origin;
    this.scoped = scoped && origin !== null;
    this.page = null;
    this.check = null;
    this.draftSource = null;
    this.update();
  }

  /** The person pressed Enter (or a scope button of a submitted search): the first page of the query string `source`. A
   * submission the checks refuse sends nothing and changes nothing but the refusal shown: the page on screen and an
   * answer in flight for it stay its own. */
  submit(source: string): void { this.admit(source, null); }

  /** A search afresh with its first page (the masthead's field, choice 10): what an earlier search showed goes once
   * `source` passed every check; a refused one changes nothing but the refusal shown. */
  submitAfresh(origin: string | null, source: string): void { this.admit(source, { origin }); }

  /** Another page of the search shown, in the mode it started in (also while a page waits: "Previous page"). */
  goTo(offset: number): void {
    const page = this.page;
    if (page === null || page.mode === null) return;
    this.acts++;
    const window = this.windows.get(page.mode);
    if (!offsetAllowed(offset, window)) { this.check = { kind: "offset" }; this.update(); return; }
    this.check = null;
    this.start(page.spec, offset, "move", carriedOf(page), page.scopeRooms);
  }

  /** Retry of a failed search: the same page of the same search again; a request that started a ranking starts it again,
   * one that moved within a ranking keeps its mode. */
  retry(): void {
    const page = this.page;
    if (page === null || page.status !== "failed") return;
    this.acts++;
    this.start(page.spec, page.offset, page.step, page.step === "start" ? null : carriedOf(page), page.scopeRooms);
  }

  /** The person opened a hit (its room page tells when the message is gone, 9g). */
  open(room: string, seq: number): void { this.opened = { room, seq }; this.update(); }

  /** Reads the capabilities when they are not known or stale (the view offers the modes from them). */
  wantCapabilities(): void {
    if (this.fresh() || this.capabilitiesRead !== null) return;
    const authority = this.deps.authority();
    void this.readCapabilities(authority.signal, () => authority.current()).catch((error: unknown) => {
      // A failed read leaves the modes as they were; a search reads them again itself.
      if (error instanceof Aborted || error instanceof ApiFailure || error instanceof NetworkFailure) return;
      queueMicrotask(() => { throw error; });
    });
  }

  /** Whether the search holds or reads something privileged (rule 9.13.7), by the membership as the workspace knows it now. */
  holdsPrivileged(): boolean {
    const page = this.page;
    return page !== null && this.deps.privileged(page.spec.room);
  }

  /**
   * A new read authority (rule 9.13); the workspace calls it before it starts any read of the new authority or tells
   * anybody. `reduce`: what may be shown can have shrunk: what the search read goes, with the opened hit's marker, and
   * it is read again under the new authority. Otherwise an answer it shows stays and one it awaited is asked for again.
   * A privileged search is read only once the role is confirmed (`confirming`).
   */
  revised(reduce: boolean): void {
    if (reduce) this.opened = null;
    this.restart(reduce);
  }

  /** A `rooms` frame purged privileged data: a privileged search's hits, excerpts and counts go at once, with the opened
   * hit's marker; it is read again once the role is confirmed. A search of member rooms is kept (or asked again, if it
   * was under way). */
  purged(): void {
    this.opened = null;
    this.restart(false);
  }

  /** The workspace ended: nothing of the search stays. */
  dispose(): void {
    this.acts++;
    this.controller?.abort();
    this.controller = null;
    this.page = null;
    this.check = null;
    this.draftSource = null;
    this.opened = null;
  }

  /** A submission: the query string read and its own checks, then those that need the capabilities (read first when
   * they are not fresh, the page on screen staying as it is meanwhile); only a submission that passed all of them
   * replaces the page. */
  private admit(source: string, afresh: { origin: string | null } | null): void {
    const act = ++this.acts;
    const compiled = searchOf(source);
    if (compiled.spec === null) {
      this.check = compiled.check;
      if (afresh !== null && this.page === null) {
        this.draftSource = source;
        this.origin = afresh.origin;
        this.scoped = false;
        this.generation++;
      }
      this.update();
      return;
    }
    const spec = compiled.spec;
    if (this.fresh()) { this.accept(spec, afresh, this.capabilities!); return; }
    // An earlier refusal is no longer the last submission's; the page on screen stays while the capabilities are read.
    if (this.check !== null) { this.check = null; this.update(); }
    const authority = this.deps.authority();
    const latest = () => this.acts === act;
    void this.readCapabilities(authority.signal, () => authority.current() && latest()).then((capabilities) => { if (latest()) this.accept(spec, afresh, capabilities); }, (error: unknown) => {
      if (!latest()) return;
      if (error instanceof Aborted) {
        if (authority.current()) throw new Error("search invariant: a capabilities read aborted under its current authority");
        // A new authority while they were read: they are read under it.
        this.admit(source, afresh);
      } else if (error instanceof ApiFailure || error instanceof NetworkFailure || error instanceof InvalidResponse) {
        // No capabilities: the search starts and reads them itself, its page showing the failure as its own.
        this.accept(spec, afresh, null);
      } else throw error;
    }).catch((defect: unknown) => queueMicrotask(() => { throw defect; }));
  }

  private accept(spec: SearchSpec, afresh: { origin: string | null } | null, capabilities: SearchCapabilities | null): void {
    const check = capabilities === null ? null : checkMode(spec, capabilities);
    if (check !== null) {
      this.check = check;
      if (afresh !== null && this.page === null) {
        this.draftSource = spec.source;
        this.origin = afresh.origin;
        this.scoped = false;
        this.generation++;
      }
      this.update();
      return;
    }
    if (afresh !== null) {
      this.generation++;
      this.origin = afresh.origin;
      this.scoped = false;
    }
    this.check = null;
    this.draftSource = null;
    this.start(spec, 0, "start", null, spec.room === null ? this.deps.scopeRooms(spec.includeArchived) : null);
  }

  private restart(reduce: boolean): void {
    const page = this.page;
    if (page === null) return;
    this.controller?.abort();
    if (page.status === "failed" && page.result === null) return;
    // One classification: a page privileged now goes, whatever it was when the search was made.
    if (page.status === "done" && !reduce && !this.deps.privileged(page.spec.room)) return;
    this.start(page.spec, page.offset, page.step, carriedOf(page), page.scopeRooms);
  }

  private update(): void { this.deps.changed(); }

  private fresh(): boolean { return this.capabilities !== null && this.deps.now() - this.capabilitiesAt <= CAPABILITIES_MAX_AGE_MS; }

  /** One read of the capabilities at a time; `signal` and `current` belong to the read that waits for it. A shared read
   * that another reader's abort ended is no answer for this one, which reads them itself. */
  private async readCapabilities(signal: AbortSignal, current: () => boolean): Promise<SearchCapabilities> {
    for (;;) {
      const shared = this.capabilitiesRead;
      if (shared === null) {
        const read = this.deps.request("capabilities", undefined, signal, current);
        this.capabilitiesRead = read;
        try {
          const capabilities = await read;
          this.capabilities = capabilities;
          this.capabilitiesAt = this.deps.now();
          this.update();
          return capabilities;
        } finally { if (this.capabilitiesRead === read) this.capabilitiesRead = null; }
      }
      try {
        const capabilities = await shared;
        if (!current()) throw new Aborted();
        return capabilities;
      } catch (error) {
        if (!(error instanceof Aborted) || !current()) throw error;
      }
    }
  }

  private start(spec: SearchSpec, offset: number, step: "start" | "move", carried: Carried | null, scopeRooms: number | null): void {
    this.controller?.abort();
    const controller = new AbortController();
    this.controller = controller;
    const page: HeldPage = {
      spec, offset, mode: carried?.mode ?? null, step, scopeRooms, automatic: carried?.automatic ?? spec.mode === "automatic", fallback: carried?.fallback ?? null,
      status: "loading", waiting: null, result: null, error: null, check: null, notFound: false,
    };
    this.page = page;
    this.update();
    // Nothing privileged is read while the role awaits its confirmation; `revised` starts it once confirmed.
    if (this.deps.privileged(spec.room) && this.deps.confirming()) return;
    const authority = this.deps.authority();
    const abort = () => controller.abort();
    authority.signal.addEventListener("abort", abort, { once: true });
    if (authority.signal.aborted) controller.abort();
    void this.execute(page, controller.signal, authority).catch((defect: unknown) => queueMicrotask(() => { throw defect; }))
      .finally(() => authority.signal.removeEventListener("abort", abort));
  }

  /** Runs `page` to its answer. It writes only into `page`: an answer whose page is no longer on screen changes nothing
   * shown. `request` answers only while `current` holds (else `Aborted`). */
  private async execute(page: HeldPage, signal: AbortSignal, authority: ReadAuthority): Promise<void> {
    const spec = page.spec;
    const current = () => authority.current() && this.page === page && !signal.aborted;
    /** The `unavailable` that is being retried, and the mode it answered. */
    let retried: { failure: ApiFailure; mode: SearchMode } | null = null;
    try {
      for (;;) {
        // Before any search request: capabilities older than their bound are read again (a page's request too); the
        // retry of an `unavailable` reads them again whatever their age.
        const capabilities = retried !== null || !this.fresh() ? await this.readCapabilities(signal, current) : this.capabilities!;
        if (!current()) return;
        const offered = offeredModes(capabilities, spec.kind);
        if (page.mode === null) {
          // Checked at the submission too; the capabilities can have changed since (a Retry, a new epoch).
          const refused = checkMode(spec, capabilities);
          if (refused !== null) { this.refuse(page, refused); return; }
          if (page.automatic) {
            const hybrid = offered.includes(SearchMode.Hybrid);
            page.mode = hybrid ? SearchMode.Hybrid : SearchMode.Lexical;
            page.fallback = hybrid ? null : SEMANTIC_NOT_CONFIGURED;
          } else {
            const chosen = spec.mode;
            if (chosen === "automatic") throw new Error("search invariant: a page the person chose the mode of, of an automatic search");
            // An explicit mode is never replaced.
            page.mode = chosen;
          }
        } else if (retried !== null && page.automatic && page.step === "start" && retried.mode !== SearchMode.Lexical && offered.includes(SearchMode.Lexical)) {
          // The one retry of a request that starts an automatic ranking is Lexical (8.5, 10.3); the notice shows the
          // answer's message.
          page.mode = SearchMode.Lexical;
          page.fallback = retried.failure.message;
        }
        // Otherwise the mode stays: an explicit mode and a move within a ranking are retried as they were asked.
        const mode = page.mode;
        if (!offsetAllowed(page.offset, this.windows.get(mode))) { this.refuse(page, { kind: "offset" }); return; }
        const request = searchRequest(spec, mode, page.offset);
        try {
          const result = await this.deps.request("search", request, signal, current);
          if (!answers(request, result, this.deps.account())) throw new InvalidResponse(200, "the search answer does not match its request");
          if (result.rankingLimit !== undefined) this.windows.set(mode, result.rankingLimit);
          // An accepted answer of a named room is a read of the room under its epoch (a later loss of it reduces).
          if (spec.room !== null) authority.seen(spec.room);
          page.result = result;
          page.waiting = null;
          page.status = "done";
          this.update();
          return;
        } catch (error) {
          if (error instanceof Aborted) return;
          // One retry of an `unavailable`, after its stated wait (the route's pause), with the capabilities read again.
          if (retried === null && error instanceof ApiFailure && error.code === FAILURE_CODE.unavailable && this.deps.retryAt(error) !== null) {
            retried = { failure: error, mode };
            page.waiting = error.message;
            this.update();
            await this.deps.pause("search", signal);
            if (!current()) return;
            continue;
          }
          throw error;
        }
      }
    } catch (error) {
      // What follows reaches beyond the page (the workspace's loss of a room, its end): only for the current page.
      if (error instanceof Aborted || !current()) return;
      if (error instanceof ApiFailure && error.code === FAILURE_CODE.notFound && spec.room !== null) {
        page.notFound = true;
        page.waiting = null;
        page.status = "failed";
        // A loss of the room (rule 9.13.8); the refusal stays and is not asked again by itself.
        this.deps.lost(spec.room);
        this.update();
        return;
      }
      if (this.deps.refused(error)) return;
      if (error instanceof ApiFailure) page.error = { network: false, message: error.message, retryAt: this.deps.retryAt(error) };
      else if (error instanceof InvalidResponse) page.error = { network: false, message: error.message, retryAt: null };
      else if (error instanceof NetworkFailure) page.error = { network: true, message: error.message, retryAt: null };
      else throw error;
      page.waiting = null;
      page.status = "failed";
      this.update();
    }
  }

  private refuse(page: HeldPage, check: SearchCheck): void {
    page.check = check;
    page.status = "failed";
    this.update();
  }
}

