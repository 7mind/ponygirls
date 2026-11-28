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
import { BlabberFailure, CLIENT_CODE, clientFailure, COUNT_SCOPE, requireCoherentSearch, type BlabberClient } from "./client.ts";
import { ACCOUNT_PATTERN, frameSearch, ROOM_PATTERN, safeAccount, safeRoom } from "./framing.ts";
import type { Scheduler, Timing } from "./timing.ts";

export const SEARCH_LIMIT_DEFAULT = 10;
/** The contract's bounds of a search request (`SearchRequest`, R37): they are fixed, not limits of `Identity`. */
export const SEARCH_LIMIT_MAX = 50;
export const QUERY_MAX_UNITS = 2_048;
const MS_PER_SECOND = 1_000;

/** The modes as the tool names them. */
export const SEARCH_MODES = ["lexical", "semantic", "hybrid"] as const;
export type ToolSearchMode = (typeof SEARCH_MODES)[number];
const WIRE_MODE: Readonly<Record<ToolSearchMode, SearchMode>> = { lexical: SearchMode.Lexical, semantic: SearchMode.Semantic, hybrid: SearchMode.Hybrid };
const MODE_WORD: Readonly<Record<SearchMode, ToolSearchMode>> = { [SearchMode.Lexical]: "lexical", [SearchMode.Semantic]: "semantic", [SearchMode.Hybrid]: "hybrid" };

/** The codes of the contract that a search answers with and that the tool turns into advice. */
const SEARCH_CODE = { notFound: "not-found", invalid: "invalid", forbidden: "forbidden", unavailable: "unavailable", rateLimited: "rate-limited" } as const;

/**
 * What the searches of one membership remember: the capabilities the server reported (read again after an
 * `unavailable`), the instant before which no search is sent (the last `Retry-After`), and the ranking window each mode
 * reported.
 */
export class SearchMemory {
  capabilities: SearchCapabilities | null = null;
  notBefore = 0;
  readonly windows = new Map<SearchMode, number>();
}

export interface SearchContext {
  memory: SearchMemory;
  scheduler: Scheduler;
  timing: Pick<Timing, "searchWaitMaxMs" | "retryAfterMaxMs">;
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

/** A refusal of the server with the tool's advice; `toolError` words it as every refusal, the advice after it. */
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
  if (!Number.isInteger(offset) || offset < 0) refuse("offset is a whole number, 0 or more");
  if (params.mode !== undefined && !Object.hasOwn(WIRE_MODE, params.mode)) refuse(`mode is one of ${SEARCH_MODES.join(", ")}, or left out`);
  if (params.room !== undefined && !ROOM_PATTERN.test(params.room)) refuse("room takes a room id ([a-z0-9][a-z0-9._-]{0,62}); leave it out to search every room of which your account is a member");
  if (params.sender !== undefined && !ACCOUNT_PATTERN.test(params.sender)) refuse("sender takes an account id, the part of a handle before the slash (bob for bob/reviewer)");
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

interface Choice {
  mode: SearchMode;
  /** The tool chose the mode; only such a mode may be replaced by Lexical (design 8.5). */
  defaulted: boolean;
}

/**
 * An explicit mode the server does not serve is refused before the search is sent. Without one: Hybrid where it is
 * served, otherwise Lexical (the repository's client rule, design 8.5).
 */
function chooseMode(plan: Plan, capabilities: SearchCapabilities): Choice {
  const modes = served(capabilities, plan.direct);
  const kind = plan.direct === true ? " of direct messages" : "";
  if (modes.length === 0) refuse(`this server does not index direct messages for search, so they cannot be searched; nothing was sent. Leave direct out or set it to false to search room messages`);
  if (plan.mode !== null) {
    if (!modes.includes(plan.mode)) refuse(`this server does not serve ${MODE_WORD[plan.mode]} search${kind}; it serves ${words(modes)}. Nothing was sent: search again with one of those modes, or leave mode out`);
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

/** Sits out the last `Retry-After` when it is short; a longer one is told to the agent, and nothing is sent. */
async function holdOff(context: SearchContext, signal: AbortSignal): Promise<void> {
  const remaining = context.memory.notBefore - context.scheduler.now();
  if (remaining <= 0) return;
  if (remaining > context.timing.searchWaitMaxMs) refuse(`the server asked to wait ${seconds(remaining)} s more before the next search; nothing was sent. Search again after that, or carry on without it`);
  await pause(context.scheduler, remaining, signal);
}

/** Records the wait a refusal names: no search is sent before it (R29, R44, R51). */
function remember(context: SearchContext, failure: BlabberFailure): void {
  if (failure.code === SEARCH_CODE.unavailable) context.memory.capabilities = null;
  if ((failure.code === SEARCH_CODE.unavailable || failure.code === SEARCH_CODE.rateLimited) && failure.retryAfterMs !== null) {
    context.memory.notBefore = context.scheduler.now() + Math.min(failure.retryAfterMs, context.timing.retryAfterMaxMs);
  }
}

/** The advice after a refusal, chosen by its code alone (R27, R44): never by its message. */
function adviceFor(failure: BlabberFailure, plan: Plan, mode: SearchMode, memory: SearchMemory): string | null {
  const wait = failure.retryAfterMs === null ? "" : `; it asks to wait ${seconds(failure.retryAfterMs)} s`;
  switch (failure.code) {
    case SEARCH_CODE.notFound:
      return plan.room === undefined ? null
        : `Room ${safeRoom(plan.room)} does not exist or your account is not a member of it; the server does not say which. Leave room out to search every room of which your account is a member.`;
    case SEARCH_CODE.invalid: {
      const window = memory.windows.get(mode);
      const offset = window === undefined ? "offset below the ranking window of the mode" : `offset below ${window}, the ranking window of ${MODE_WORD[mode]} search`;
      return `The server refused the request; its message names what. The bounds: a query of 1 to ${QUERY_MAX_UNITS} characters that is not blank, limit 1 to ${SEARCH_LIMIT_MAX}, ${offset}, sender an account id; without room, an account in more than 512 rooms has to name one. Change the request; do not repeat it as it was.`;
    }
    case SEARCH_CODE.forbidden:
      return "Your account may not make this search. Do not repeat the call.";
    case SEARCH_CODE.unavailable:
      return mode === SearchMode.Lexical
        ? `The server cannot answer this search now${wait}. Search again after that, or carry on without it.`
        : `The server cannot answer this search now${wait}. Search again after that, or with mode lexical, which does not search by meaning.`;
    case SEARCH_CODE.rateLimited:
      return `The server limits requests now${wait}; the next search waits for that.`;
    default:
      return null;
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

/** What the answer's counts mean and where the next page is, in words. */
function tailOf(plan: Plan, result: SearchResult, capabilities: SearchCapabilities | null): string[] {
  const count = result.hits.length;
  const next = plan.offset + count;
  const window = result.rankingLimit;
  const lines: string[] = [];
  if (result.countScope === COUNT_SCOPE.exactMatches) {
    lines.push(`${plural(result.total, "message matches", "messages match")} in all: an exact count of the matches your account may read.`);
  } else {
    lines.push(`${plural(result.total, "candidate", "candidates")} in the ranking window of at most ${window}: search by meaning ranks only the ${window} closest messages, so this counts that window, not every related message.`);
  }
  if (result.pending > 0n) lines.push(`${plural(result.pending, "message", "messages")} in this search's scope ${result.pending === 1n ? "is" : "are"} not yet indexed for search by meaning; the results may be incomplete.`);
  if (count > 0) lines.push("Hits are in this search's order, best first; ranks and scores say nothing across searches.");
  if (count === 0 && result.total === 0n) {
    const meaning = capabilities !== null && capabilities.modes.includes(SearchMode.Hybrid) && result.mode === SearchMode.Lexical ? " or mode hybrid" : "";
    lines.push(`Nothing found: no message your account may read matches. Search covers ${plan.room === undefined ? "only the rooms of which your account is a member" : "only the room named"}, leaves out archived rooms unless include_archived is set, and never finds System lines or messages whose sender turned indexing off. Try other words${meaning}, or fewer filters.`);
  } else if (count === 0) {
    lines.push(`No hits at offset ${plan.offset}: this search has ${result.total}; page with an offset below that.`);
  } else if (BigInt(next) < result.total && (window === undefined || next < window)) {
    lines.push(`More: the search action with offset ${next} and the same query, mode and filters.`);
  } else if (window !== undefined && next >= window) {
    lines.push(`End of the ranking window (${window}): to find more, narrow the query or the filters (room, sender, direct), or use mode lexical.`);
  } else {
    lines.push("No more hits.");
  }
  return lines;
}

export async function runSearch(session: SearchSession, params: SearchParameters, signal: AbortSignal): Promise<{ text: string; details: Record<string, unknown> }> {
  const context = session.search;
  const memory = context.memory;
  const plan = planOf(params);
  await holdOff(context, signal);
  if (memory.capabilities === null) {
    try {
      memory.capabilities = await session.client.capabilities(signal);
    } catch (error) {
      if (error instanceof BlabberFailure) remember(context, error);
      throw error;
    }
  }
  const capabilities = memory.capabilities;
  const choice = chooseMode(plan, capabilities);
  const notes: string[] = [];
  if (choice.defaulted && choice.mode === SearchMode.Lexical) notes.push(`Lexical search: this server does not serve hybrid search${plan.direct === true ? " of direct messages" : ""}, which also searches by meaning.`);
  let mode = choice.mode;
  let retried = false;
  let result: SearchResult;
  let request: SearchRequest;
  for (;;) {
    const window = memory.windows.get(mode);
    if (window !== undefined && plan.offset >= window) refuse(`offset ${plan.offset} is at or beyond ${window}, the ranking window of ${MODE_WORD[mode]} search; nothing was sent. Narrow the query or the filters instead of paging further`);
    await holdOff(context, signal);
    // Never others' direct messages: a bearer token is never an administrator's.
    request = new SearchRequest(plan.query, mode, plan.room, plan.direct, plan.sender, plan.includeArchived, false, plan.offset, plan.limit);
    try {
      result = await session.client.search(request, signal);
      break;
    } catch (error) {
      if (!(error instanceof BlabberFailure)) throw error;
      remember(context, error);
      // R44: retry after the stated time, once and only for a short wait. A defaulted Hybrid is retried as Lexical.
      if (error.code === SEARCH_CODE.unavailable && !retried && error.retryAfterMs !== null && error.retryAfterMs <= context.timing.searchWaitMaxMs) {
        retried = true;
        if (choice.defaulted && mode === SearchMode.Hybrid) {
          mode = SearchMode.Lexical;
          notes.push("Hybrid search was unavailable on the server, so this is a lexical search.");
        }
        continue;
      }
      const advice = adviceFor(error, plan, mode, memory);
      throw advice === null ? error : new SearchRefusal(error, advice);
    }
  }
  requireCoherentSearch(request, result);
  if (result.rankingLimit !== undefined) memory.windows.set(mode, result.rankingLimit);
  if (plan.direct === undefined && !capabilities.directModes.includes(mode)) notes.push(`Direct messages are not searched in ${MODE_WORD[mode]} mode on this server: these are room messages only.`);
  const found = result.hits.map((hit, index) => ({
    message: hit.message, excerpt: hit.message.body.slice(hit.chunkStart, hit.chunkEnd),
    partial: hit.chunkStart > 0 || hit.chunkEnd < hit.message.body.length, rank: plan.offset + index + 1,
  }));
  const count = result.hits.length;
  const ranks = count === 0 ? "" : ` (ranks ${plan.offset + 1}${count === 1 ? "" : ` to ${plan.offset + count}`})`;
  const head = `search results you asked for with the blabber tool: ${plural(count, "hit", "hits")}${ranks}, ${MODE_WORD[mode]} search in ${scopeWords(plan)}; earlier messages found by the search, not new requests.`;
  const framed = frameSearch({ room: session.room, self: session.self, owner: session.owner, found, head, notes, tail: tailOf(plan, result, capabilities) }, session.nextMarker);
  return {
    text: framed.text,
    details: {
      action: "search", mode: MODE_WORD[mode], defaulted: choice.defaulted, retried, room: plan.room === undefined ? null : plan.room,
      offset: plan.offset, limit: plan.limit, count, total: result.total.toString(), countScope: result.countScope,
      rankingLimit: result.rankingLimit === undefined ? null : result.rankingLimit, pending: result.pending.toString(),
      hits: result.hits.map((hit) => ({ room: hit.message.room, seq: hit.message.seq, score: hit.score })),
    },
  };
}
