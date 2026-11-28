/**
 * Search (U18; design 8.5, 8.8, 9.8; the rulings R37 to R48 in the model's comments of `SearchRequest`, `SearchHit`,
 * `SearchResult` and `SearchCapabilities`). One search of the page at a time, read under the workspace's authority:
 *
 * - Checks before sending, with the contract's fixed bounds (`Identity.limits` holds none for search): a query of 1 to
 *   2,048 UTF-16 units, not blank by JavaScript's `trim` (R37), without NUL; `limit` 1 to 50; `offset` from 0 and below
 *   the mode's remembered ranking window (R43); a sender that is an account id (R46). A refused search sends nothing.
 * - Modes come from `capabilities`, read at the first search, again after an `unavailable` and when older than five
 *   minutes. Automatic asks for Hybrid when listed for the kind of message, else Lexical with the fallback notice; an
 *   explicit mode is never replaced.
 * - One retry rule (8.5), by `Failure.code` and `Retry-After`, never by the text: an `unavailable` waits the stated time
 *   (the route's pause of the workspace, P5) and is retried once with the capabilities read again; an automatic first
 *   page chooses its mode again then, a later page stays in the mode its search started in.
 * - N40 (rule 9.22.8): every request carries `othersDirect: false`, whatever the administrator's switch says.
 * - An answer is checked against its request (mode, count scope, at most `limit` hits, Chat messages only, the named
 *   room, the kind and the sender asked for, no message between other accounts, no duplicate, the chunk inside the body);
 *   one that does not match is an `invalid-response`.
 * - What an administrator's search in a named room of which the account is no member read is privileged (rules 9.13.7,
 *   9.16): it belongs to the read authority it was read under and goes with it; the workspace asks (`holdsPrivileged`,
 *   `revised`, `purged`). An answer of an authority or of a search that is no longer current is never applied.
 * - Nothing of a search is written to browser storage; the query is not put into the address either.
 */
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import type { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { Aborted, ApiFailure, FAILURE_CODE, InvalidResponse, NetworkFailure } from "./api.ts";
import type { RequestOf, ResultOf } from "./wire.ts";

/** The contract's fixed bounds of a search (the model's comment of `SearchRequest`; R37, R43). */
export const SEARCH_BOUNDS = Object.freeze({ queryUnits: 2_048, limitMin: 1, limitMax: 50, offsetMax: 2_147_483_647 });
/** Hits per page of the search view (within `SEARCH_BOUNDS`). */
export const SEARCH_PAGE_LIMIT = 20;
/** Capabilities older than this are read again before a search (design 10.3, as the extension does). */
export const CAPABILITIES_MAX_AGE_MS = 300_000;
/** An account id (R46): the syntax of the server's declared ids (`Syntax.UserId`), which the contract suite checks too. */
export const ACCOUNT_ID = /^[a-z0-9][a-z0-9._-]{0,31}$/;
/** `SearchResult.countScope` (R42). */
export const COUNT_SCOPE = Object.freeze({ exact: "ExactMatches", window: "CandidateWindow" });
/**
 * The fixed text of a mode that is served only with an embedding endpoint (design 8.5; the model's comment of
 * `SearchCapabilities`: Semantic and Hybrid are listed only with one). Shown in the fallback notice when the capabilities
 * do not list Hybrid; when an `unavailable` answer caused the fallback, its own message is shown instead.
 */
export const SEMANTIC_NOT_CONFIGURED = "semantic retrieval is not configured; lexical-only capability";

/** The kind filter (Q207): All, Room messages (`direct: false`), Direct messages (`direct: true`). */
export type SearchKind = "all" | "room" | "direct";
export type ModeChoice = "automatic" | SearchMode;

/** A search as the person submitted it. */
export interface SearchSpec {
  readonly query: string;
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
  | { kind: "blank" }
  | { kind: "too-long"; units: number }
  | { kind: "nul" }
  | { kind: "sender" }
  | { kind: "offset" }
  | { kind: "mode-not-offered"; mode: SearchMode }
  /** The capabilities list no mode for the kind asked for (`directModes` is empty when direct messages are not indexed). */
  | { kind: "kind-not-indexed" };

export interface SearchError { network: boolean; message: string; retryAt: number | null }

/** One page of a search: the mode it runs in, its state and what it read. */
export interface SearchPage {
  readonly offset: number;
  /** The mode it is sent in; `null` until an automatic search chose it. */
  mode: SearchMode | null;
  /** The page chose the mode (Automatic). */
  readonly automatic: boolean;
  /** Automatic fell back to Lexical: the text the notice shows (the server's message, or the contract's fixed text). */
  fallback: string | null;
  /** An administrator's search in a room of which the account is no member (rule 9.13.7). */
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
  /** Changes when the person starts a search afresh (the masthead's field, a room's "Search this room"): the form starts
   * from `spec`, or from its defaults with the scope `scoped`. */
  generation: number;
  /** A fresh search page from a room's menu has the scope "This room". */
  scoped: boolean;
  /** The last search submitted, refused or not; `null` before the first. */
  spec: SearchSpec | null;
  /** The room the search was started from or the page shows: "This room: <room>" (choice 10). */
  origin: string | null;
  /** The page's checks refused `spec`: nothing was sent. */
  check: SearchCheck | null;
  page: SearchPage | null;
  capabilities: SearchCapabilities | null;
  /** The hit the person opened last: its room page says when the message is gone (9g). */
  opened: { room: string; seq: number } | null;
}

/** The read authority a request belongs to: its abort signal, and whether it is still the current one. */
export interface ReadAuthority { readonly signal: AbortSignal; current(): boolean }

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
  account(): string;
  /** `forbidden`: the server refuses the page itself; the workspace ends (`true`). */
  refused(error: unknown): boolean;
  /** The deadline of a `rate-limited` or `unavailable` refusal (P5), else `null`. */
  retryAt(error: unknown): number | null;
  changed(): void;
}

/** The modes the capabilities list for a kind of message: direct messages only, or room messages (and both). */
export function offeredModes(capabilities: SearchCapabilities, kind: SearchKind): readonly SearchMode[] {
  return kind === "direct" ? capabilities.directModes : capabilities.modes;
}

/** The checks before sending of a search's own members (R37, R46). */
export function checkSpec(spec: SearchSpec): SearchCheck | null {
  if (spec.query.trim() === "") return { kind: "blank" };
  if (spec.query.length > SEARCH_BOUNDS.queryUnits) return { kind: "too-long", units: spec.query.length };
  if (spec.query.includes("\u0000")) return { kind: "nul" };
  if (spec.sender !== "" && !ACCOUNT_ID.test(spec.sender)) return { kind: "sender" };
  return null;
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
 * where they occur (case-insensitively). It is plain text: a chunk can begin or end inside Markdown (a code fence, a
 * link), so the excerpt is never formatted; the view renders it as text nodes. `before`/`after`: body text precedes or
 * follows what is shown.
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

/** The state of the page's search, owned by the workspace (one credential). */
export class Search {
  private readonly deps: SearchDeps;
  private spec: SearchSpec | null = null;
  private origin: string | null = null;
  private generation = 0;
  private scoped = false;
  private check: SearchCheck | null = null;
  private page: SearchPage | null = null;
  private controller: AbortController | null = null;
  private capabilities: SearchCapabilities | null = null;
  private capabilitiesAt = 0;
  private capabilitiesRead: Promise<SearchCapabilities> | null = null;
  /** The ranking window per mode, as the answers reported it (R43). */
  private readonly windows = new Map<SearchMode, number>();
  private opened: { room: string; seq: number } | null = null;
  private cached: SearchSnapshot | null = null;

  constructor(deps: SearchDeps) { this.deps = deps; }

  snapshot(): SearchSnapshot {
    if (this.cached === null) {
      this.cached = { generation: this.generation, scoped: this.scoped, spec: this.spec, origin: this.origin, check: this.check, page: this.page === null ? null : { ...this.page }, capabilities: this.capabilities, opened: this.opened };
    }
    return this.cached;
  }

  /** A search afresh (choice 10): `origin` is the room "This room" offers; `scoped`: the scope starts as that room (a
   * room's "Search this room"), else as every room of which the account is a member. What an earlier search showed goes. */
  begin(origin: string | null, scoped: boolean): void {
    this.controller?.abort();
    this.controller = null;
    this.generation++;
    this.origin = origin;
    this.scoped = scoped && origin !== null;
    this.spec = null;
    this.page = null;
    this.check = null;
    this.update();
  }

  /** The person pressed Enter (or changed a setting of a submitted search): the first page of `spec`. */
  submit(spec: SearchSpec): void {
    this.spec = spec;
    this.check = checkSpec(spec);
    if (this.check !== null) {
      // Nothing is sent; what was shown of an earlier search stays until a search is sent.
      this.update();
      return;
    }
    this.start(spec, 0, null);
  }

  /** Another page of the search shown, in the mode it started in (also while a page waits: "Previous page"). */
  goTo(offset: number): void {
    const page = this.page;
    if (this.spec === null || page === null || page.mode === null) return;
    const window = this.windows.get(page.mode);
    if (!offsetAllowed(offset, window)) { this.check = { kind: "offset" }; this.update(); return; }
    this.check = null;
    this.start(this.spec, offset, { mode: page.mode, automatic: page.automatic, fallback: page.fallback });
  }

  /** Retry of a failed search: the same page again. */
  retry(): void {
    const page = this.page;
    if (this.spec === null || page === null || page.status !== "failed") return;
    this.start(this.spec, page.offset, page.offset === 0 ? null : { mode: page.mode!, automatic: page.automatic, fallback: page.fallback });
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

  /** Whether the search holds or reads something privileged (rule 9.13.7). */
  holdsPrivileged(): boolean {
    const page = this.page;
    return page !== null && (page.privileged || (this.spec !== null && this.deps.privileged(this.spec.room)));
  }

  /**
   * A new read authority (rule 9.13). `reduce`: what may be shown can have shrunk: what the search read goes, and it is
   * read again under the new authority. Otherwise an answer it shows stays and one it awaited is asked for again. A
   * privileged search is read only once the role is confirmed (`confirming`).
   */
  revised(reduce: boolean): void {
    const page = this.page;
    if (this.spec === null || page === null) return;
    this.controller?.abort();
    if (page.status === "failed" && page.result === null) return;
    if (page.status === "done" && !reduce && !page.privileged) return;
    this.start(this.spec, page.offset, page.mode === null ? null : { mode: page.mode, automatic: page.automatic, fallback: page.fallback });
  }

  /** A `rooms` frame purged privileged data: a privileged search's hits, excerpts and counts go at once; it is read again
   * once the role is confirmed. A search of member rooms is kept (or asked again, if it was under way). */
  purged(): void { this.revised(false); }

  /** The workspace ended: nothing of the search stays. */
  dispose(): void {
    this.controller?.abort();
    this.controller = null;
    this.spec = null;
    this.page = null;
    this.check = null;
    this.opened = null;
    this.cached = null;
  }

  private update(): void {
    this.cached = null;
    this.deps.changed();
  }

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

  private start(spec: SearchSpec, offset: number, carried: { mode: SearchMode; automatic: boolean; fallback: string | null } | null): void {
    this.controller?.abort();
    const controller = new AbortController();
    this.controller = controller;
    const page: SearchPage = {
      offset, mode: carried?.mode ?? null, automatic: carried?.automatic ?? spec.mode === "automatic", fallback: carried?.fallback ?? null,
      privileged: this.deps.privileged(spec.room), status: "loading", waiting: null, result: null, error: null, check: null, notFound: false,
    };
    this.page = page;
    this.update();
    // Nothing privileged is read while the role awaits its confirmation; `revised` starts it once confirmed.
    if (page.privileged && this.deps.confirming()) return;
    const authority = this.deps.authority();
    const abort = () => controller.abort();
    authority.signal.addEventListener("abort", abort, { once: true });
    if (authority.signal.aborted) controller.abort();
    void this.execute(spec, page, controller.signal, authority).catch((defect: unknown) => queueMicrotask(() => { throw defect; }))
      .finally(() => authority.signal.removeEventListener("abort", abort));
  }

  private async execute(spec: SearchSpec, page: SearchPage, signal: AbortSignal, authority: ReadAuthority): Promise<void> {
    const current = () => authority.current() && this.page === page && !signal.aborted;
    /** The `unavailable` that is being retried, and the mode it answered. */
    let retried: { failure: ApiFailure; mode: SearchMode } | null = null;
    try {
      for (;;) {
        if (page.mode === null || retried !== null) {
          const capabilities = retried !== null || !this.fresh() ? await this.readCapabilities(signal, current) : this.capabilities!;
          if (!current()) return;
          const offered = offeredModes(capabilities, spec.kind);
          if (page.mode === null || (page.automatic && page.offset === 0)) {
            if (page.automatic) {
              const hybrid = offered.includes(SearchMode.Hybrid);
              if (!hybrid && !offered.includes(SearchMode.Lexical)) { this.refuse(page, { kind: "kind-not-indexed" }); return; }
              page.mode = hybrid ? SearchMode.Hybrid : SearchMode.Lexical;
              // The fallback's reason: the answer that refused Hybrid, or the capabilities that never listed it.
              page.fallback = hybrid ? null : retried !== null && retried.mode === SearchMode.Hybrid ? retried.failure.message : page.fallback ?? SEMANTIC_NOT_CONFIGURED;
            } else {
              const chosen = spec.mode;
              if (chosen === "automatic") throw new Error("search invariant: a page the person chose the mode of, of an automatic search");
              // An explicit mode the server does not list is refused before sending; never replaced.
              if (retried === null && !offered.includes(chosen)) { this.refuse(page, { kind: "mode-not-offered", mode: chosen }); return; }
              page.mode = chosen;
            }
          }
        }
        const mode = page.mode!;
        if (!offsetAllowed(page.offset, this.windows.get(mode))) { this.refuse(page, { kind: "offset" }); return; }
        const request = searchRequest(spec, mode, page.offset);
        try {
          const result = await this.deps.request("search", request, signal, current);
          if (!current()) return;
          if (!answers(request, result, this.deps.account())) throw new InvalidResponse(200, "the search answer does not match its request");
          if (result.rankingLimit !== undefined) this.windows.set(mode, result.rankingLimit);
          page.result = result;
          page.waiting = null;
          page.status = "done";
          this.update();
          return;
        } catch (error) {
          if (error instanceof Aborted || !current()) return;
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
      if (error instanceof Aborted || !current()) return;
      if (error instanceof ApiFailure && error.code === FAILURE_CODE.notFound && spec.room !== null) page.notFound = true;
      else if (this.deps.refused(error)) return;
      else if (error instanceof ApiFailure) page.error = { network: false, message: error.message, retryAt: this.deps.retryAt(error) };
      else if (error instanceof InvalidResponse) page.error = { network: false, message: error.message, retryAt: null };
      else if (error instanceof NetworkFailure) page.error = { network: true, message: error.message, retryAt: null };
      else throw error;
      page.waiting = null;
      page.status = "failed";
      this.update();
    }
  }

  private refuse(page: SearchPage, check: SearchCheck): void {
    page.check = check;
    page.status = "failed";
    this.update();
  }
}

