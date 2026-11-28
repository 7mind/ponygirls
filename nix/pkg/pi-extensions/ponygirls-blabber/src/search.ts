/**
 * The tool's `search` action (unit U5b; design section 8.6; the comments of `SearchRequest`, `SearchResult` and
 * `SearchCapabilities`, rulings R37 to R48). A bearer token searches the rooms of which its account is a member, or one
 * of them by name (Q208); it is never an administrator's, so others' direct messages are never asked for. A search
 * delivers nothing and wakes nobody: it only answers the call.
 */
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { BlabberFailure, CLIENT_CODE, clientFailure, COUNT_SCOPE, requireCoherentCapabilities, requireCoherentSearch, type BlabberClient } from "./client.ts";
import { frameSearch, ROOM_PATTERN, safeAccount, safeRoom } from "./framing.ts";
import type { Scheduler, Timing } from "./timing.ts";

export const SEARCH_LIMIT_DEFAULT = 10;
/** The contract's bounds of a search request (`SearchRequest`, R37): they are fixed, not limits of `Identity`. */
export const SEARCH_LIMIT_MAX = 50;
export const QUERY_MAX_UNITS = 2_048;
/** `offset` is an `i32` on the wire. */
export const OFFSET_MAX = 2 ** 31 - 1;
/**
 * An account id, as `sender` takes it: the contract leaves its grammar to the server's declared ids
 * (`blabber/README.md`, `users[].id`), which the contract suite's service checks the same way.
 */
export const SENDER_PATTERN = /^[a-z0-9][a-z0-9._-]{0,31}$/;
/** The bound of the text of one answer, in UTF-16 units, every line of the framing included. */
export const SEARCH_TEXT_MAX_CHARS = 24_000;
const MS_PER_SECOND = 1_000;

/** The modes as the tool names them, in the order the tool offers them. */
export const SEARCH_MODES = ["lexical", "semantic", "hybrid"] as const;
export type ToolSearchMode = (typeof SEARCH_MODES)[number];
const WIRE_MODE: Readonly<Record<ToolSearchMode, SearchMode>> = { lexical: SearchMode.Lexical, semantic: SearchMode.Semantic, hybrid: SearchMode.Hybrid };
const MODE_WORD: Readonly<Record<SearchMode, ToolSearchMode>> = { [SearchMode.Lexical]: "lexical", [SearchMode.Semantic]: "semantic", [SearchMode.Hybrid]: "hybrid" };

/** The codes the action words advice for: the contract's, and the ones this client produces. */
const CODE = {
  notFound: "not-found", invalid: "invalid", forbidden: "forbidden", unauthorized: "unauthorized", versionMismatch: "version-mismatch",
  unavailable: "unavailable", rateLimited: "rate-limited",
} as const;

/**
 * What the searches of one membership remember: the capabilities the server reported and when they were read (read
 * again after an `unavailable` and once they are older than `Timing.capabilitiesMaxAgeMs`), the instant before which no
 * request of the action is sent (the latest wait any answer asked for), and the ranking window each mode reported.
 */
export class SearchMemory {
  capabilities: SearchCapabilities | null = null;
  capabilitiesAt = 0;
  notBefore = 0;
  readonly windows = new Map<SearchMode, number>();
}

export interface SearchContext {
  memory: SearchMemory;
  scheduler: Scheduler;
  timing: Pick<Timing, "searchWaitMaxMs" | "retryAfterMaxMs" | "retryAfterMinMs" | "capabilitiesMaxAgeMs">;
}

/** The modes the tool offers for the capabilities a membership read: Lexical, which the contract serves always, until then. */
export function offeredModes(capabilities: SearchCapabilities | null): ToolSearchMode[] {
  if (capabilities === null) return ["lexical"];
  return SEARCH_MODES.filter((mode) => capabilities.modes.includes(WIRE_MODE[mode]) || capabilities.directModes.includes(WIRE_MODE[mode]));
}

/** The members of the tool's parameters the search action reads. */
export interface SearchParameters {
  query?: string;
  mode?: ToolSearchMode;
  room?: string;
  direct?: boolean;
  sender?: string;
  include_archived?: boolean;
  offset?: number;
  limit?: number;
}

export interface SearchSession {
  client: BlabberClient;
  /** The session's room. */
  room: string;
  self: string | null;
  owner: string | null;
  nextMarker(): string;
  search: SearchContext;
}

/** A failure on the way with the tool's advice; `toolError` words it as every failure, the advice after it. */
export class SearchRefusal extends Error {
  readonly failure: BlabberFailure;
  readonly advice: string;

  constructor(failure: BlabberFailure, advice: string) {
    super(`${failure.code}: ${failure.detail}`);
    this.name = "SearchRefusal";
    this.failure = failure;
    this.advice = advice;
  }
}

/** A search as the parameters ask for it, checked against the contract's bounds before anything is sent. */
interface Plan {
  query: string;
  mode: SearchMode | null;
  room: string | undefined;
  direct: boolean | undefined;
  sender: string | undefined;
  includeArchived: boolean;
  offset: number;
  limit: number;
}

function refuse(text: string): never {
  throw new Error(`blabber search: ${text}`);
}

function planOf(params: SearchParameters): Plan {
  const query = params.query;
  if (query === undefined || query.trim() === "") refuse("needs a query with words in it; nothing was sent");
  if (query.length > QUERY_MAX_UNITS) refuse(`the query exceeds ${QUERY_MAX_UNITS} characters (UTF-16 units); shorten it`);
  if (query.includes("\u0000")) refuse("the query contains a NUL character; remove it");
  const limit = params.limit === undefined ? SEARCH_LIMIT_DEFAULT : params.limit;
  if (!Number.isInteger(limit) || limit < 1 || limit > SEARCH_LIMIT_MAX) refuse(`limit is 1 to ${SEARCH_LIMIT_MAX}`);
  const offset = params.offset === undefined ? 0 : params.offset;
  if (!Number.isInteger(offset) || offset < 0 || offset > OFFSET_MAX) refuse(`offset is a whole number from 0 to ${OFFSET_MAX}`);
  if (params.mode !== undefined && !Object.hasOwn(WIRE_MODE, params.mode)) refuse(`mode is one of ${SEARCH_MODES.join(", ")}, or left out`);
  if (params.room !== undefined && !ROOM_PATTERN.test(params.room)) refuse("room takes a room id ([a-z0-9][a-z0-9._-]{0,62}); leave it out to search every room of which your account is a member");
  if (params.sender !== undefined && !SENDER_PATTERN.test(params.sender)) refuse("sender takes an account id ([a-z0-9][a-z0-9._-]{0,31}), the part of a handle before the slash (bob for bob/reviewer)");
  return {
    query, mode: params.mode === undefined ? null : WIRE_MODE[params.mode], room: params.room, direct: params.direct, sender: params.sender,
    includeArchived: params.include_archived === true, offset, limit,
  };
}

function words(modes: readonly SearchMode[]): string {
  return modes.length === 0 ? "none" : modes.map((mode) => MODE_WORD[mode]).join(", ");
}

function seconds(ms: number): number {
  return Math.ceil(ms / MS_PER_SECOND);
}

/** The modes the capabilities list for the kind of message asked for: direct ones only, or room messages (and both). */
function served(capabilities: SearchCapabilities, direct: boolean | undefined): readonly SearchMode[] {
  return direct === true ? capabilities.directModes : capabilities.modes;
}

function kindOf(plan: Plan): string {
  return plan.direct === true ? " of direct messages" : "";
}

interface Choice {
  mode: SearchMode;
  /** The tool chose the mode; only such a mode may be replaced by Lexical (design 8.5), and only on a first page. */
  defaulted: boolean;
}

/**
 * An explicit mode the server does not serve is refused before the search is sent. Without one: Hybrid where it is
 * served, otherwise Lexical (the repository's client rule, design 8.5).
 */
function chooseMode(plan: Plan, capabilities: SearchCapabilities): Choice {
  const modes = served(capabilities, plan.direct);
  if (modes.length === 0) refuse("this server does not index direct messages for search, so they cannot be searched; nothing was sent. Leave direct out or set it to false to search room messages");
  if (plan.mode !== null) {
    if (!modes.includes(plan.mode)) refuse(`this server does not serve ${MODE_WORD[plan.mode]} search${kindOf(plan)}; it serves ${words(modes)}. Nothing was sent: search again with one of those modes, or leave mode out`);
    return { mode: plan.mode, defaulted: false };
  }
  const preferred = [SearchMode.Hybrid, SearchMode.Lexical].find((mode) => modes.includes(mode));
  return { mode: preferred === undefined ? modes[0]! : preferred, defaulted: true };
}

function pause(scheduler: Scheduler, ms: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    const cancelled = (): BlabberFailure => clientFailure(CLIENT_CODE.aborted, "the search was cancelled while it waited for the server's Retry-After");
    if (signal.aborted) {
      reject(cancelled());
      return;
    }
    const abort = (): void => {
      scheduler.clearTimeout(timer);
      reject(cancelled());
    };
    const timer = scheduler.setTimeout(() => {
      signal.removeEventListener("abort", abort);
      resolve();
    }, ms);
    signal.addEventListener("abort", abort, { once: true });
  });
}

/**
 * Called immediately before every request of the action: sits out the recorded wait when it is short, and looks again
 * after each pause, since a parallel call may have recorded a later one. A longer wait is told, and nothing is sent.
 */
async function holdOff(context: SearchContext, signal: AbortSignal): Promise<void> {
  for (;;) {
    const remaining = context.memory.notBefore - context.scheduler.now();
    if (remaining <= 0) return;
    if (remaining > context.timing.searchWaitMaxMs) {
      refuse(`an earlier answer of the server asked to wait; ${seconds(remaining)} s remain, and nothing was sent. Search again after that, or carry on without it`);
    }
    await pause(context.scheduler, remaining, signal);
  }
}

/** The wait an answer asked for, as the tool keeps it. */
interface Wait {
  /** What the tool waits from now: the latest recorded instant, this answer's included. */
  remainingMs: number;
  /** What this answer stated, null when it stated nothing usable. */
  statedMs: number | null;
  /** This answer's wait as the tool takes it: the minimum for nothing usable, the cap for more than the cap. */
  takenMs: number;
}

/**
 * One rule for every answer that asks to wait (`unavailable`, `rate-limited`; R29, R44, R51): a missing, zero or
 * unparseable `Retry-After` is the tool's minimum, a longer one than its cap is the cap, and a later instant already
 * recorded is kept. After an `unavailable` the capabilities are read again.
 */
function remember(context: SearchContext, failure: BlabberFailure): Wait | null {
  if (failure.code === CODE.unavailable) context.memory.capabilities = null;
  if (failure.code !== CODE.unavailable && failure.code !== CODE.rateLimited) return null;
  const timing = context.timing;
  const stated = failure.retryAfterMs !== null && failure.retryAfterMs > 0 ? failure.retryAfterMs : null;
  const taken = stated === null ? timing.retryAfterMinMs : Math.min(Math.max(stated, timing.retryAfterMinMs), timing.retryAfterMaxMs);
  const now = context.scheduler.now();
  context.memory.notBefore = Math.max(context.memory.notBefore, now + taken);
  return { remainingMs: context.memory.notBefore - now, statedMs: stated, takenMs: taken };
}

function waitWords(wait: Wait, timing: SearchContext["timing"]): string {
  const asked = wait.statedMs === null ? ` (the server named no usable wait; ${seconds(timing.retryAfterMinMs)} s is the tool's minimum)`
    : wait.statedMs > timing.retryAfterMaxMs ? ` (the server asked for ${seconds(wait.statedMs)} s; ${seconds(timing.retryAfterMaxMs)} s is the tool's cap)`
      : wait.remainingMs > wait.takenMs ? " (an earlier answer asked for longer)" : "";
  return `searches wait ${seconds(wait.remainingMs)} s${asked}`;
}

/** Which request failed: what the advice may say depends on it. */
type Route = "capabilities" | "search";

/**
 * The advice after a failure, chosen by its code (R27, R44): never by its message. A reason, where a refusal has one,
 * is shown with the code by `toolError`; no refusal of search has one in the contract.
 */
function adviceFor(failure: BlabberFailure, route: Route, plan: Plan, mode: SearchMode | null, wait: Wait | null, context: SearchContext): string {
  const waited = wait === null ? "" : `; ${waitWords(wait, context.timing)}`;
  switch (failure.code) {
    case CODE.notFound:
      if (route === "capabilities") return "This server does not offer search (its capabilities route is not there). Do not search again in this session; tell your user if you need it.";
      return plan.room === undefined ? "The server answered that the search's scope does not exist. Do not repeat the call unchanged."
        : `Room ${safeRoom(plan.room)} does not exist or your account is not a member of it; the server does not say which. Leave room out to search every room of which your account is a member.`;
    case CODE.invalid: {
      if (route === "capabilities") return "The server refused the capabilities request as malformed. Do not repeat it; tell your user.";
      const window = mode === null ? undefined : context.memory.windows.get(mode);
      const offset = window === undefined || mode === null ? "offset below the candidate window of semantic and hybrid search" : `offset below ${window}, the candidate window of ${MODE_WORD[mode]} search`;
      return `The server refused the request; its message names what. The bounds: a query of 1 to ${QUERY_MAX_UNITS} characters that is not blank, limit 1 to ${SEARCH_LIMIT_MAX}, ${offset}, sender an account id; without room, an account in more than 512 rooms has to name one. Change the request; do not repeat it as it was.`;
    }
    case CODE.forbidden:
      return "Your account may not make this search with this session's credential. Do not repeat the call.";
    case CODE.unauthorized:
      return "The server no longer accepts this session's credential (revoked, disabled or replaced): no blabber action works until your user renews it (/blabber shows the state; /blabber enable reads the token again). Do not repeat the call; tell your user.";
    case CODE.versionMismatch:
      return "The server does not speak this extension's contract version now. Do not repeat the call; tell your user.";
    case CODE.unavailable: {
      const now = `The server cannot answer now${waited}.`;
      if (route === "capabilities" || mode === null || mode === SearchMode.Lexical) return `${now} Search again after that, or carry on without it.`;
      return plan.offset === 0
        ? `${now} Search again after that, or with mode lexical, which does not search by meaning.`
        : `${now} Search again after that to continue this ${MODE_WORD[mode]} ranking; a page of another mode does not continue it: paging in mode lexical starts from the beginning, at offset 0.`;
    }
    case CODE.rateLimited:
      return `The server limits requests now${waited}; the next search waits for that.`;
    case CLIENT_CODE.network:
      return "Search again later, or carry on without it.";
    case CLIENT_CODE.aborted:
      return "The call was cancelled; nothing more is waited for.";
    case CLIENT_CODE.invalidResponse:
      return "Nothing of the answer is shown. Do not rely on it; search again later, and tell your user if it happens again.";
    case CLIENT_CODE.redirectRefused:
      return "The extension follows no redirect; the configured endpoint may be wrong. Tell your user.";
    case CLIENT_CODE.invalidCredential:
      return "The session's token cannot be used. Tell your user (/blabber shows the settings).";
    default:
      return "The server refused the search with a code this tool does not know. Do not repeat the call unchanged.";
  }
}

function scopeWords(plan: Plan): string {
  const parts = [plan.room === undefined ? "every room of which your account is a member" : `room ${safeRoom(plan.room)}`];
  if (plan.direct === true) parts.push("direct messages only");
  if (plan.direct === false) parts.push("room messages only");
  if (plan.sender !== undefined) parts.push(`sent by account ${safeAccount(plan.sender)}`);
  parts.push(plan.includeArchived ? "archived rooms included" : "archived rooms left out");
  return parts.join(", ");
}

function plural(count: number | bigint, one: string, many: string): string {
  return `${count} ${count === 1 || count === 1n ? one : many}`;
}

/** What the answer's counts mean and where the next page is, in words; `shown` of the page's hits fit the bound. */
function tailOf(plan: Plan, mode: SearchMode, result: SearchResult, shown: number, capabilities: SearchCapabilities): string[] {
  const count = result.hits.length;
  const next = plan.offset + shown;
  const window = result.rankingLimit;
  const word = MODE_WORD[mode];
  const lines: string[] = [];
  if (result.countScope === COUNT_SCOPE.exactMatches) {
    lines.push(`${plural(result.total, "message matches", "messages match")} in all: an exact count of the matches your account may read.`);
  } else {
    lines.push(`${plural(result.total, "candidate", "candidates")} in the candidate window of ${word} search, whose size is ${window}: this mode ranks a bounded set of candidates, and the count is of that set, not of every message that matches.`);
  }
  if (result.pending > 0n) lines.push(`${plural(result.pending, "message", "messages")} in this search's scope ${result.pending === 1n ? "is" : "are"} not yet embedded for semantic search; the results may be incomplete.`);
  if (shown > 0) lines.push("The hits are ordered by rank within each part above, your user's part first; ranks and scores order this search only and say nothing across searches.");
  if (shown < count) {
    lines.push(`${plural(count - shown, "more hit of this page is", "more hits of this page are")} not shown, to keep the answer within ${SEARCH_TEXT_MAX_CHARS} characters: the search action with mode ${word}, offset ${next} and the same query and filters shows ${count - shown === 1 ? "it" : "them"}.`);
  } else if (count === 0 && result.total === 0n) {
    const meaning = capabilities.modes.includes(SearchMode.Hybrid) && mode === SearchMode.Lexical ? " or mode hybrid" : "";
    lines.push(`Nothing found: no message your account may read matches. Search covers ${plan.room === undefined ? "only the rooms of which your account is a member" : "only the room named"}, leaves out archived rooms unless include_archived is set, and never finds System lines or messages whose sender turned indexing off. Try other words${meaning}, or fewer filters.`);
  } else if (count === 0) {
    lines.push(`No hits at offset ${plan.offset}: this ${word} search has ${result.total}; page with mode ${word} and an offset below that.`);
  } else if (BigInt(next) < result.total && (window === undefined || next < window)) {
    lines.push(`More: the search action with mode ${word}, offset ${next} and the same query and filters.`);
  } else if (window !== undefined && next >= window) {
    lines.push(`End of the candidate window of ${word} search (${window}): to find more, narrow the query or the filters (room, sender, direct), or search in mode lexical from offset 0.`);
  } else {
    lines.push("No more hits.");
  }
  return lines;
}

/** Reads the capabilities when the membership has none, or none younger than their bound. */
async function capabilitiesOf(session: SearchSession, plan: Plan, signal: AbortSignal): Promise<SearchCapabilities> {
  const context = session.search;
  const memory = context.memory;
  if (memory.capabilities !== null && context.scheduler.now() - memory.capabilitiesAt <= context.timing.capabilitiesMaxAgeMs) return memory.capabilities;
  let capabilities: SearchCapabilities;
  try {
    await holdOff(context, signal);
    capabilities = await session.client.capabilities(signal);
    requireCoherentCapabilities(capabilities);
  } catch (error) {
    if (!(error instanceof BlabberFailure)) throw error;
    const wait = remember(context, error);
    throw new SearchRefusal(error, adviceFor(error, "capabilities", plan, null, wait, context));
  }
  memory.capabilities = capabilities;
  memory.capabilitiesAt = context.scheduler.now();
  return capabilities;
}

/**
 * The mode of the one retry after a short `unavailable`, judged against the capabilities read again: an explicit mode
 * only as it was; a mode the tool chose falls back to Lexical on a first page only, since a later page continues the
 * ranking it started in.
 */
function retryMode(plan: Plan, choice: Choice, mode: SearchMode, capabilities: SearchCapabilities): { mode: SearchMode; fallback: boolean } {
  const modes = served(capabilities, plan.direct);
  if (choice.defaulted && plan.offset === 0 && mode !== SearchMode.Lexical && modes.includes(SearchMode.Lexical)) return { mode: SearchMode.Lexical, fallback: true };
  if (modes.includes(mode)) return { mode, fallback: false };
  const others = modes.length === 0 ? "" : ` It serves ${words(modes)}`;
  if (plan.offset > 0) refuse(`${MODE_WORD[mode]} search${kindOf(plan)}, whose ranking this page continues, is not served by the server now, so nothing more was sent.${others}: paging in another mode starts from the beginning, at offset 0`);
  refuse(`${MODE_WORD[mode]} search${kindOf(plan)} is not served by the server now, so nothing more was sent.${others}: search again with one of those modes, or leave mode out`);
}

export async function runSearch(session: SearchSession, params: SearchParameters, signal: AbortSignal): Promise<{ text: string; details: Record<string, unknown> }> {
  const context = session.search;
  const memory = context.memory;
  const plan = planOf(params);
  let capabilities = await capabilitiesOf(session, plan, signal);
  const choice = chooseMode(plan, capabilities);
  const notes: string[] = [];
  if (choice.defaulted && choice.mode === SearchMode.Lexical) notes.push(`Lexical search: this server does not serve hybrid search${kindOf(plan)}, which also searches by meaning.`);
  let mode = choice.mode;
  let retried = false;
  let result: SearchResult;
  let request: SearchRequest;
  for (;;) {
    const window = memory.windows.get(mode);
    if (window !== undefined && plan.offset >= window) refuse(`offset ${plan.offset} is at or beyond ${window}, the candidate window of ${MODE_WORD[mode]} search; nothing was sent. Narrow the query or the filters instead of paging further`);
    // Never others' direct messages: a bearer token is never an administrator's.
    request = new SearchRequest(plan.query, mode, plan.room, plan.direct, plan.sender, plan.includeArchived, false, plan.offset, plan.limit);
    try {
      await holdOff(context, signal);
      result = await session.client.search(request, signal);
      requireCoherentSearch(request, result);
      break;
    } catch (error) {
      if (!(error instanceof BlabberFailure)) throw error;
      const wait = remember(context, error);
      // R44: retry after the stated time, once and only for a short wait, in a mode the capabilities read again serve.
      if (error.code === CODE.unavailable && !retried && wait !== null && wait.remainingMs <= context.timing.searchWaitMaxMs) {
        retried = true;
        capabilities = await capabilitiesOf(session, plan, signal);
        const next = retryMode(plan, choice, mode, capabilities);
        if (next.fallback) notes.push(`The ${MODE_WORD[mode]} search was unavailable on the server, so this is a lexical search.`);
        mode = next.mode;
        continue;
      }
      throw new SearchRefusal(error, adviceFor(error, "search", plan, mode, wait, context));
    }
  }
  if (result.rankingLimit !== undefined) memory.windows.set(mode, result.rankingLimit);
  if (plan.direct === undefined && !capabilities.directModes.includes(mode)) notes.push(`Direct messages are not searched in ${MODE_WORD[mode]} mode on this server: these are room messages only.`);
  const found = result.hits.map((hit, index) => ({
    message: hit.message, excerpt: hit.message.body.slice(hit.chunkStart, hit.chunkEnd),
    partial: hit.chunkStart > 0 || hit.chunkEnd < hit.message.body.length, rank: plan.offset + index + 1,
  }));
  const count = result.hits.length;
  const head = (shown: number): string => {
    const ranks = shown === 0 ? "" : ` (ranks ${plan.offset + 1}${shown === 1 ? "" : ` to ${plan.offset + shown}`})`;
    const of = shown === count ? "" : ` of ${count} on this page`;
    return `search results you asked for with the blabber tool: ${plural(shown, "hit", "hits")}${of}${ranks}, ${MODE_WORD[mode]} search in ${scopeWords(plan)}; earlier messages found by the search, not new requests.`;
  };
  const final = capabilities;
  const framed = frameSearch({
    room: session.room, self: session.self, owner: session.owner, found, head, notes,
    tail: (shown) => tailOf(plan, mode, result, shown, final), maxChars: SEARCH_TEXT_MAX_CHARS,
  }, session.nextMarker);
  return {
    text: framed.text,
    details: {
      action: "search", mode: MODE_WORD[mode], defaulted: choice.defaulted, retried, filterRoom: plan.room === undefined ? null : plan.room,
      offset: plan.offset, limit: plan.limit, count, shown: framed.shown, total: result.total.toString(), countScope: result.countScope,
      rankingLimit: result.rankingLimit === undefined ? null : result.rankingLimit, pending: result.pending.toString(),
      hits: result.hits.slice(0, framed.shown).map((hit) => ({ room: hit.message.room, seq: hit.message.seq, score: hit.score })),
    },
  };
}
