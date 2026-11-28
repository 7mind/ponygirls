/**
 * Search (U18) through the real workspace against the in-memory service behind its bridge: the checks before sending,
 * the modes from `capabilities`, the one retry rule of an `unavailable`, paging inside the ranking window, the pause of
 * the route for every trigger, N40 (`othersDirect` false whatever the switch), and the administrator's search in a room
 * of others held apart (purged at a `rooms` frame, gone after a demotion and with the workspace, an obsolete answer
 * delivered despite the abort never applied). What the service received is read from its log, never from the page.
 * Both clocks stand; a case waits for change notices or a gate's arrivals. No failure prints a message's text or a query.
 */
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
import { test } from "node:test";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import type { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { SearchHit } from "@ponygirls/blabber-api/blabber/api/SearchHit.js";
import { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { Api } from "../src/api.ts";
import type { RequestOf, ResultOf, RouteName } from "../src/wire.ts";
import { excerptOf, nextOffset, SEARCH_PAGE_LIMIT, SEMANTIC_NOT_CONFIGURED, type SearchPage as Page, type SearchSnapshot, type SearchSpec } from "../src/search.ts";
import { SearchPage, type SearchActions } from "../src/SearchPage.tsx";
import { archive, open, type Opened } from "./participating.ts";
import { browserFetch, Gate, heedlessFetch, openWorld, openWorldServing, until, type Person, type World } from "./support.ts";
import type { SearchModes } from "./search-world.ts";

function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }
Object.assign(globalThis, { window: { matchMedia: () => ({ matches: false }) } });

const SEARCH = "/api/v1/search";
const RETRY_AFTER_MS = 5_000;
const MINUTE_MS = 60_000;
const ALL = (): SearchModes => ({ modes: [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], directModes: [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid] });
/** An invented message of R44 (the server's own text is not the page's to parse). */
const CHANGING = "invented: what you may see changed while searching";

/** The page's client, recording each call as it starts with the page's time: a request before a deadline has an earlier
 * time, whenever its answer comes (the page's clock moves only when a case moves it). */
class TimedApi extends Api {
  readonly started: Array<{ at: number; name: RouteName }> = [];
  private readonly clock: { now(): number };
  constructor(fetcher: typeof fetch, origin: string, clock: { now(): number }) { super(fetcher, origin); this.clock = clock; }
  override call<K extends RouteName>(name: K, actor: string | null, request: RequestOf<K>, signal: AbortSignal): Promise<ResultOf<K>> {
    this.started.push({ at: this.clock.now(), name });
    return super.call(name, actor, request, signal);
  }
}
const timed = (world: World, person: Person) => new TimedApi(browserFetch(person.cookie, world.bridge.origin), world.bridge.origin, world.page);
/** The search and capabilities requests the page started since `from`, each with whether it started at `deadline` or later. */
const since = (api: TimedApi, from: number, deadline: number) => api.started.slice(from).filter((call) => call.name === "search" || call.name === "capabilities")
  .map((call) => [call.name, call.at >= deadline]);

const spec = (query: string, over: Partial<SearchSpec> = {}): SearchSpec => ({ query, mode: "automatic", kind: "all", sender: "", includeArchived: false, room: null, ...over });

/** Every search the service received from `account`, as the case compares it (never the query's text). */
function searches(world: World, account: string): SearchRequest[] {
  return world.service.log.filter((call) => call.operation === "search" && call.account === account).map((call) => call.request as SearchRequest);
}
const sent = (request: SearchRequest) => ({ mode: request.mode, room: request.room ?? null, direct: request.direct ?? null, sender: request.sender ?? null,
  includeArchived: request.includeArchived, othersDirect: request.othersDirect, offset: request.offset, limit: request.limit });
const capabilityReads = (world: World, account: string) => world.service.log.filter((call) => call.operation === "capabilities" && call.account === account).length;
const want = (over: Partial<ReturnType<typeof sent>>) => ({ mode: SearchMode.Lexical, room: null, direct: null, sender: null, includeArchived: false, othersDirect: false, offset: 0, limit: SEARCH_PAGE_LIMIT, ...over });

const pageOf = (opened: Opened): Page | null => opened.workspace.snapshot().search.page;
const seqs = (opened: Opened): number[] => (pageOf(opened)?.result?.hits ?? []).map((hit) => hit.message.seq);
async function settled(opened: Opened, what: string): Promise<Page> {
  await until(opened.changes, () => { const page = pageOf(opened); return page !== null && page.status !== "loading"; }, what);
  return pageOf(opened)!;
}
/** A refusal of the service for the next `count` searches of `account` (a fault of the in-memory service). */
function failSearches(world: World, account: string, count: number, failure: () => BlabberFailure): void {
  let left = count;
  world.service.fault = (operation, caller) => {
    if (operation !== "search" || caller !== account || left === 0) return null;
    left--;
    return failure();
  };
}
const unavailable = (message: string) => () => new BlabberFailure("unavailable", message, 503, RETRY_AFTER_MS, null);

/** `count` room messages with `word` in `room`, posted by an agent of bob. */
async function fill(world: World, room: string, word: string, count: number): Promise<number[]> {
  const post = await world.agent("bob", "filler", room);
  const posted: number[] = [];
  for (let index = 0; index < count; index++) posted.push(await post(`${word} number ${index}`));
  return posted;
}

test("checks before sending (R37, R46): blank by trim, beyond 2,048 UTF-16 units, NUL, a sender that is no account id: nothing is sent; 2,048 units and an account id are", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "checked");
    const opened = await open(world, alice);
    const refused: Array<[SearchSpec, string]> = [
      [spec(" \t\n\r\u2028\u2029\uFEFF\u00A0"), "blank"], [spec("x".repeat(2_049)), "too-long"], [spec("a\u0000b"), "nul"],
      [spec("words", { sender: "Bob" }), "sender"], [spec("words", { sender: "bob/human" }), "sender"], [spec("words", { sender: "b".repeat(33) }), "sender"],
    ];
    for (const [asked, kind] of refused) {
      opened.workspace.submitSearch(asked);
      same(opened.workspace.snapshot().search.check?.kind ?? null, kind, `refused before sending: ${kind}`);
    }
    same([searches(world, "alice").length, capabilityReads(world, "alice")], [0, 0], "nothing was sent, not even the capabilities");
    opened.workspace.submitSearch(spec("x".repeat(2_048), { sender: "b".repeat(32) }));
    same(opened.workspace.snapshot().search.check, null, "no refusal");
    const page = await settled(opened, "the search answered");
    same([page.status, searches(world, "alice").length, searches(world, "alice")[0]!.query.length], ["done", 1, 2_048], "sent with its 2,048 units");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("N40 and what the service received: from the masthead and from the room, every kind and a sender, with the administrator's switch on: othersDirect false; no message between other accounts", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator"), alice = world.signIn("alice"), bob = world.signIn("bob");
    for (const person of [operator, alice, bob]) await world.join(person, "ledger");
    const plain = await world.say(alice, "ledger", "ledger in the room");
    const between = await world.say(alice, "ledger", "ledger between others", ["bob/human"]);
    const own = await world.say(alice, "ledger", "ledger to the operator", ["operator/human"]);
    const opened = await open(world, operator);
    opened.workspace.setOthersDirect(true);
    same(opened.workspace.snapshot().othersDirect, true, "the page-wide switch is on");
    const asked: Array<[SearchSpec, ReturnType<typeof want>, number[]]> = [
      [spec("ledger"), want({}), [own, plain]],
      [spec("ledger", { room: "ledger" }), want({ room: "ledger" }), [own, plain]],
      [spec("ledger", { room: "ledger", kind: "room" }), want({ room: "ledger", direct: false }), [plain]],
      [spec("ledger", { room: "ledger", kind: "direct" }), want({ room: "ledger", direct: true }), [own]],
      [spec("ledger", { sender: "alice", includeArchived: true }), want({ sender: "alice", includeArchived: true }), [own, plain]],
    ];
    for (const [index, [search, expected, hits]] of asked.entries()) {
      opened.workspace.submitSearch(search);
      const page = await settled(opened, `search ${index} answered`);
      same(page.status, "done", `search ${index} done`);
      same(sent(searches(world, "operator")[index]!), expected, `search ${index}: what the service received`);
      same(seqs(opened), hits, `search ${index}: the hits, newest first as the service ranks them`);
      assert.ok(!seqs(opened).includes(between), `search ${index}: no message between other accounts`);
      same([page.mode, page.automatic, page.fallback], [SearchMode.Lexical, true, SEMANTIC_NOT_CONFIGURED], `search ${index}: automatic fell back to Lexical, the capabilities' reason`);
    }
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("modes from capabilities: automatic asks for Hybrid when listed; an explicit mode is sent as chosen, refused before sending when not listed, never replaced after an unavailable; stale capabilities are read again", async () => {
  const served = ALL();
  const world = await openWorldServing(served);
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "modes");
    await world.say(alice, "modes", "meaning and words");
    const api = timed(world, alice);
    const opened = await open(world, alice, api);
    opened.workspace.submitSearch(spec("meaning"));
    same([(await settled(opened, "automatic")).mode, pageOf(opened)!.fallback], [SearchMode.Hybrid, null], "automatic: Hybrid, no notice");
    opened.workspace.submitSearch(spec("meaning", { mode: SearchMode.Semantic }));
    same([(await settled(opened, "explicit")).mode, pageOf(opened)!.automatic], [SearchMode.Semantic, false], "explicit: Semantic");
    same([searches(world, "alice").map((request) => request.mode), capabilityReads(world, "alice")], [[SearchMode.Hybrid, SearchMode.Semantic], 1], "one capabilities read for both");
    // The endpoint goes: the capabilities still say Semantic (read less than five minutes ago); the server refuses it.
    served.modes.splice(1);
    served.directModes.splice(1);
    opened.workspace.submitSearch(spec("meaning", { mode: SearchMode.Semantic }));
    await until(opened.changes, () => pageOf(opened)?.waiting !== null && pageOf(opened)?.waiting !== undefined, "the unavailable waited out");
    same(pageOf(opened)!.waiting, SEMANTIC_NOT_CONFIGURED, "the server's message, shown as it is");
    const refused = api.started.length, deadline = world.page.now() + RETRY_AFTER_MS;
    await world.page.advance(RETRY_AFTER_MS);
    const failed = await settled(opened, "the one retry answered");
    same(since(api, refused, deadline), [["capabilities", true], ["search", true]], "after the deadline: the capabilities read again, then one search");
    same([failed.status, failed.error?.network, failed.error?.message, failed.error?.retryAt !== null], ["failed", false, SEMANTIC_NOT_CONFIGURED, true], "a second unavailable ends it, with its wait");
    same(searches(world, "alice").slice(2).map((request) => request.mode), [SearchMode.Semantic, SearchMode.Semantic], "retried once, in the explicit mode");
    same(capabilityReads(world, "alice"), 2, "the capabilities read again for the retry");
    // Now listed: Lexical only; an explicit Hybrid is refused before sending.
    await world.page.advance(RETRY_AFTER_MS);
    opened.workspace.submitSearch(spec("meaning", { mode: SearchMode.Hybrid }));
    same((await settled(opened, "refused")).check, { kind: "mode-not-offered", mode: SearchMode.Hybrid }, "refused by the page");
    same(searches(world, "alice").length, 4, "nothing sent for it");
    // Stale after five minutes: an automatic search reads them again, Lexical with the notice.
    served.modes.push(SearchMode.Semantic, SearchMode.Hybrid);
    await world.page.advance(5 * MINUTE_MS + 1);
    opened.workspace.submitSearch(spec("meaning"));
    same((await settled(opened, "automatic again")).mode, SearchMode.Hybrid, "Hybrid again: the stale capabilities were read again");
    same(capabilityReads(world, "alice"), 3, "read again when stale");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("one retry rule on an automatic first page: an unavailable waits its Retry-After, the capabilities are read again; Hybrid still listed is asked again, else Lexical with the notice carrying the server's message", async () => {
  const served = ALL();
  const world = await openWorldServing(served);
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "retried");
    await world.say(alice, "retried", "retried words");
    const api = timed(world, alice);
    const opened = await open(world, alice, api);
    failSearches(world, "alice", 1, unavailable(CHANGING));
    opened.workspace.submitSearch(spec("retried"));
    await until(opened.changes, () => pageOf(opened)?.waiting === CHANGING, "waiting with the server's message");
    const refused = api.started.length, deadline = world.page.now() + RETRY_AFTER_MS;
    await world.page.advance(RETRY_AFTER_MS);
    const page = await settled(opened, "retried");
    same(since(api, refused, deadline), [["capabilities", true], ["search", true]], "at the deadline: the capabilities read again, then the one retry");
    same([page.status, page.mode, page.fallback, page.waiting], ["done", SearchMode.Hybrid, null, null], "Hybrid again, still listed");
    same([searches(world, "alice").map((request) => request.mode), capabilityReads(world, "alice")], [[SearchMode.Hybrid, SearchMode.Hybrid], 2], "two searches; the capabilities read again");
    // The endpoint goes after the refusal: the retry of the first page falls back, with the server's message.
    failSearches(world, "alice", 1, unavailable(SEMANTIC_NOT_CONFIGURED));
    opened.workspace.submitSearch(spec("retried"));
    await until(opened.changes, () => pageOf(opened)?.waiting === SEMANTIC_NOT_CONFIGURED, "waiting");
    served.modes.splice(1);
    await world.page.advance(RETRY_AFTER_MS);
    const fallen = await settled(opened, "fallen back");
    same([fallen.status, fallen.mode, fallen.automatic, fallen.fallback], ["done", SearchMode.Lexical, true, SEMANTIC_NOT_CONFIGURED], "Lexical with the notice");
    same(searches(world, "alice").slice(2).map((request) => request.mode), [SearchMode.Hybrid, SearchMode.Lexical], "the fallback happened on the retry");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("one retry rule on a later page: retried in the mode its search started in, though Hybrid is no longer listed; a second unavailable ends the page with its wait", async () => {
  const served = ALL();
  const world = await openWorldServing(served);
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "later");
    await fill(world, "later", "paged", SEARCH_PAGE_LIMIT + 5);
    const api = timed(world, alice);
    const opened = await open(world, alice, api);
    opened.workspace.submitSearch(spec("paged"));
    const first = await settled(opened, "the first page");
    same([first.mode, nextOffset({ offset: first.offset, result: first.result! })], [SearchMode.Hybrid, SEARCH_PAGE_LIMIT], "Hybrid, a next page");
    failSearches(world, "alice", 1, unavailable(CHANGING));
    opened.workspace.searchPage(SEARCH_PAGE_LIMIT);
    await until(opened.changes, () => pageOf(opened)?.waiting === CHANGING, "the later page waits");
    served.modes.splice(1);
    const refused = api.started.length, deadline = world.page.now() + RETRY_AFTER_MS;
    await world.page.advance(RETRY_AFTER_MS);
    const failed = await settled(opened, "the retry answered");
    same(since(api, refused, deadline), [["capabilities", true], ["search", true]], "at the deadline: the capabilities read again, then the one retry");
    same(searches(world, "alice").map((request) => [request.mode, request.offset]), [[SearchMode.Hybrid, 0], [SearchMode.Hybrid, SEARCH_PAGE_LIMIT], [SearchMode.Hybrid, SEARCH_PAGE_LIMIT]],
      "the later page retried once, in Hybrid");
    same([failed.status, failed.mode, failed.error?.message, failed.error?.retryAt], ["failed", SearchMode.Hybrid, SEMANTIC_NOT_CONFIGURED, world.page.now() + RETRY_AFTER_MS],
      "the server's second refusal: failed, with its wait");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("pacing: no search before a Retry-After deadline by any trigger (a page control, a mode change, Enter again, Retry); the newest is sent once at the deadline", async () => {
  const world = await openWorldServing(ALL());
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "paced");
    await fill(world, "paced", "paced", SEARCH_PAGE_LIMIT + 5);
    const api = timed(world, alice);
    const opened = await open(world, alice, api);
    opened.workspace.submitSearch(spec("paced"));
    await settled(opened, "the first page");
    failSearches(world, "alice", 1, unavailable(CHANGING));
    opened.workspace.searchPage(SEARCH_PAGE_LIMIT);
    await until(opened.changes, () => pageOf(opened)?.waiting === CHANGING, "paused");
    const deadline = opened.workspace.snapshot().paced.get("search")!;
    same(deadline, world.page.now() + RETRY_AFTER_MS, "the route's deadline");
    const refused = api.started.length;
    // A page control ("Previous page" while the later page waits), a mode change, Enter again with another kind.
    opened.workspace.searchPage(0);
    opened.workspace.submitSearch(spec("paced", { mode: SearchMode.Lexical }));
    opened.workspace.submitSearch(spec("paced", { mode: SearchMode.Lexical, kind: "room" }));
    await world.page.advance(RETRY_AFTER_MS);
    const page = await settled(opened, "the newest search");
    same(since(api, refused, deadline), [["search", true]], "one search, at the deadline: nothing before it");
    same(searches(world, "alice").slice(2).map(sent), [want({ direct: false })], "exactly one search at the deadline: the newest");
    same([page.status, page.mode, page.automatic], ["done", SearchMode.Lexical, false], "its answer shown");
    // rate-limited: Retry waits for the deadline too.
    failSearches(world, "alice", 1, () => new BlabberFailure("rate-limited", "invented: too many searches", 429, RETRY_AFTER_MS, null));
    opened.workspace.submitSearch(spec("paced"));
    const limited = await settled(opened, "rate-limited");
    const limit = world.page.now() + RETRY_AFTER_MS;
    same([limited.status, limited.error?.retryAt], ["failed", limit], "failed with the wait");
    const before = api.started.length;
    opened.workspace.retrySearch();
    await world.page.advance(RETRY_AFTER_MS);
    same((await settled(opened, "retried at the deadline")).status, "done", "sent at it");
    same(since(api, before, limit), [["search", true]], "Retry: one search, at the deadline");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("paging inside the ranking window (R43): Semantic pages up to its window of 1,000 in its mode; no page beyond it, an offset at it is refused before sending", async () => {
  const world = await openWorldServing(ALL());
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "window");
    await fill(world, "window", "windowed", 1_000 + 10);
    const opened = await open(world, alice);
    opened.workspace.submitSearch(spec("windowed", { mode: SearchMode.Semantic }));
    let page = await settled(opened, "the first page");
    for (let next = nextOffset({ offset: page.offset, result: page.result! }); next !== null; next = nextOffset({ offset: page.offset, result: page.result! })) {
      opened.workspace.searchPage(next);
      page = await settled(opened, `the page at ${next}`);
      same(page.status, "done", `the page at ${next}`);
    }
    same([page.offset, page.result!.rankingLimit, page.result!.hits.length], [1_000 - SEARCH_PAGE_LIMIT, 1_000, SEARCH_PAGE_LIMIT], "the last page inside the window");
    const offsets = searches(world, "alice").map((request) => request.offset);
    same(offsets, Array.from({ length: 1_000 / SEARCH_PAGE_LIMIT }, (_, index) => index * SEARCH_PAGE_LIMIT), "every page inside the window, in order");
    assert.ok(searches(world, "alice").every((request) => request.mode === SearchMode.Semantic), "every page in Semantic");
    opened.workspace.searchPage(1_000);
    same(opened.workspace.snapshot().search.check, { kind: "offset" }, "an offset at the window refused by the page");
    same(searches(world, "alice").length, offsets.length, "nothing sent for it");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("R39, R40: an account without rooms and a named archived room without the filter give an empty result, not an error; with the filter the archived room's messages", async () => {
  const world = await openWorld();
  try {
    const carol = world.signIn("carol"), alice = world.signIn("alice");
    await world.join(alice, "kept");
    const posted = await world.say(alice, "kept", "archived words");
    await archive(world, "kept", true);
    const lonely = await open(world, carol);
    lonely.workspace.submitSearch(spec("archived"));
    const empty = await settled(lonely, "carol's search");
    same([empty.status, empty.result?.total, empty.result?.hits.length], ["done", 0n, 0], "an empty scope: empty");
    const opened = await open(world, alice);
    opened.workspace.submitSearch(spec("archived", { room: "kept" }));
    same([(await settled(opened, "the archived room")).status, seqs(opened)], ["done", []], "the named archived room: empty");
    opened.workspace.submitSearch(spec("archived", { room: "kept", includeArchived: true }));
    same([(await settled(opened, "with the filter")).status, seqs(opened)], ["done", [posted]], "with the filter: found");
    opened.workspace.submitSearch(spec("archived", { room: "not-hers" }));
    same([(await settled(opened, "a room she may not read")).notFound, opened.ends], [true, []], "not-found: said, the workspace stays");
    for (const opening of [lonely, opened]) opening.workspace.dispose();
  } finally { await world.close(); }
});

/** The operator, no member of `billing`, where alice wrote room messages and a direct message to bob. */
async function billing(world: World): Promise<{ operator: Person; room: number[]; between: number }> {
  const operator = world.signIn("operator"), alice = world.signIn("alice"), bob = world.signIn("bob");
  await world.join(operator, "own-room");
  await world.join(alice, "billing");
  await world.join(bob, "billing");
  const room = [await world.say(alice, "billing", "backfill started"), await world.say(alice, "billing", "backfill reviewed")];
  const between = await world.say(alice, "billing", "backfill between others", ["bob/human"]);
  return { operator, room, between };
}

test("held apart: an administrator's search in a room of others is privileged; a rooms frame purges its hits and counts at once, nothing is read until the role is confirmed; after a demotion they are gone and the room is not-found; gone with the workspace", async () => {
  const world = await openWorld();
  try {
    const { operator, room, between } = await billing(world);
    const opened = await open(world, operator, operator.api, true);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "live"
      && (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "billing" && !entry.member), "live, billing listed as a room of others");
    opened.workspace.setOthersDirect(true);
    opened.workspace.beginSearch("billing", true);
    opened.workspace.submitSearch(spec("backfill", { room: "billing" }));
    const page = await settled(opened, "the administrator's search");
    same([page.privileged, seqs(opened).sort(), sent(searches(world, "operator").at(-1)!)], [true, [...room].sort(), want({ room: "billing" })], "privileged; room messages only; othersDirect false");
    assert.ok(!seqs(opened).includes(between), "no message between other accounts");
    const violations: string[] = [];
    let guarded = false;
    const stop = opened.changes.subscribe(() => { if (guarded && (pageOf(opened)?.result ?? null) !== null) violations.push("hits shown before the role was confirmed"); });
    const searchesBefore = searches(world, "operator").length;
    const identifies = opened.identifies.length;
    world.service.changeAccount("operator", "demote");
    await until(opened.changes, () => opened.identifies.length > identifies, "the frame asked for the identity");
    guarded = true;
    const purged = pageOf(opened)!;
    same([purged.status, purged.result, purged.privileged], ["loading", null, true], "purged at the frame: no hits, no counts, no pending");
    same(searches(world, "operator").length, searchesBefore, "nothing privileged read while the role awaits its confirmation");
    // The identity read confirms the demotion: the search is read again as an ordinary account's, which may not read the room.
    opened.workspace.authorize(await operator.api.call("whoami", null, undefined, new AbortController().signal));
    const after = await settled(opened, "read again after the demotion");
    stop();
    same(violations, [], "nothing privileged at any change before the confirmation");
    same([after.notFound, after.result, after.privileged], [true, null, false], "the room is not-found now; nothing of it");
    world.service.changeAccount("operator", "promote");
    const again = await open(world, operator);
    again.workspace.submitSearch(spec("backfill", { room: "billing" }));
    await settled(again, "promoted again");
    same(seqs(again).length, room.length, "hits shown");
    again.workspace.dispose();
    const gone = again.workspace.snapshot().search;
    same([gone.spec, gone.page], [null, null], "nothing of the search after the workspace ended (sign-out, another account)");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("an obsolete answer delivered despite the abort is never applied: a privileged search answered after the rooms frame; a search answered after a newer one", async () => {
  const world = await openWorld();
  try {
    const { operator, room } = await billing(world);
    const gate = new Gate();
    const delivered: Array<Promise<unknown>> = [];
    const heedless = heedlessFetch(operator.cookie, world.bridge.origin, gate);
    const api = new Api(async (input, init) => {
      const answer = heedless(input, init);
      if (new URL(String(input)).pathname === SEARCH) delivered.push(answer);
      return answer;
    }, world.bridge.origin);
    const opened = await open(world, operator, api, true);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "live"
      && (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "billing"), "live, billing listed");
    gate.holdAnswers(SEARCH);
    opened.workspace.submitSearch(spec("backfill", { room: "billing" }));
    await gate.arrived(SEARCH);
    const obsolete = delivered.at(-1)!;
    const violations: string[] = [];
    const stop = opened.changes.subscribe(() => { if ((pageOf(opened)?.result ?? null) !== null) violations.push("an obsolete answer applied"); });
    const identifies = opened.identifies.length;
    world.service.changeAccount("operator", "demote");
    await until(opened.changes, () => opened.identifies.length > identifies, "the frame purged and asked for the identity");
    gate.releaseAnswers(SEARCH);
    const answer = await obsolete as Response;
    same(answer.status, 200, "the transport handed the obsolete answer over despite the abort");
    opened.workspace.authorize(await operator.api.call("whoami", null, undefined, new AbortController().signal));
    same((await settled(opened, "read again after the demotion")).notFound, true, "not-found after the demotion");
    stop();
    same(violations, [], "the obsolete privileged answer was never applied");
    // A search answered after a newer one was asked: promoted again (the frame's identity read is the case's).
    const asked = opened.identifies.length;
    world.service.changeAccount("operator", "promote");
    await until(opened.changes, () => opened.identifies.length > asked, "the promotion's frame");
    opened.workspace.authorize(await operator.api.call("whoami", null, undefined, new AbortController().signal));
    gate.holdAnswers(SEARCH);
    const count = gate.count(SEARCH);
    opened.workspace.submitSearch(spec("started", { room: "billing" }));
    await gate.arrivedAll(SEARCH, count + 1);
    opened.workspace.submitSearch(spec("reviewed", { room: "billing" }));
    await gate.arrivedAll(SEARCH, count + 2);
    const late: string[] = [];
    const watch = opened.changes.subscribe(() => { if (seqs(opened).includes(room[0]!)) late.push("the older search's answer applied"); });
    gate.releaseOne(SEARCH);
    gate.releaseAnswers(SEARCH);
    await settled(opened, "the newer search answered");
    watch();
    same([seqs(opened), late], [[room[1]!], []], "only the newer search's hits");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("an answer that is not one of its request is an invalid-response: another mode, a message between other accounts", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "checked-answer");
    await world.say(alice, "checked-answer", "answer words");
    const inner = browserFetch(alice.cookie, world.bridge.origin);
    let rewrite: (body: { mode: string; hits: Array<{ message: { actor: string; to: string[] } }> }) => void = () => undefined;
    const api = new Api(async (input, init) => {
      const response = await inner(input, init);
      if (new URL(String(input)).pathname !== SEARCH || response.status !== 200) return response;
      const body = await response.json() as Parameters<typeof rewrite>[0];
      rewrite(body);
      const headers = new Headers(response.headers);
      headers.delete("content-length");
      return new Response(JSON.stringify(body), { status: 200, headers });
    }, world.bridge.origin);
    const opened = await open(world, alice, api);
    for (const [what, change] of [
      ["another mode", (body: Parameters<typeof rewrite>[0]) => { body.mode = "Hybrid"; }],
      ["a direct message between other accounts", (body: Parameters<typeof rewrite>[0]) => { body.hits[0]!.message.actor = "carol"; body.hits[0]!.message.to = ["bob/human"]; }],
    ] as const) {
      rewrite = change;
      opened.workspace.submitSearch(spec("answer"));
      const page = await settled(opened, what);
      same([page.status, page.result, page.error?.network], ["failed", null, false], `${what}: an answer with an error, nothing of it shown`);
    }
    rewrite = () => undefined;
    opened.workspace.submitSearch(spec("answer"));
    same((await settled(opened, "unchanged")).status, "done", "the unchanged answer is shown");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the excerpt: the chunk of the hit, cut around the first word of the query on character boundaries, the words marked case-insensitively; plain text", () => {
  const body = `${"a".repeat(300)} Backfill of ${"b".repeat(400)} BACKFILL end`;
  const start = 100, end = body.length - 4;
  const excerpt = excerptOf(body, start, end, "backfill");
  const text = excerpt.parts.map((part) => part.text).join("");
  assert.ok(text.length <= 240 && body.slice(start, end).includes(text), "at most 240 units of the chunk");
  same([excerpt.before, excerpt.after, excerpt.marked], [true, true, true], "cut on both sides, a word marked");
  same(excerpt.parts.filter((part) => part.mark).map((part) => part.text), ["Backfill"], "the word as written");
  const whole = excerptOf("schema migration merged", 0, 23, "Migration merged");
  same(whole.parts, [{ text: "schema ", mark: false }, { text: "migration", mark: true }, { text: " ", mark: false }, { text: "merged", mark: true }], "every word of the query marked");
  same([whole.before, whole.after], [false, false], "the whole body");
  const semantic = excerptOf("nothing of the query here", 0, 25, "rollback");
  same([semantic.marked, semantic.parts], [false, [{ text: "nothing of the query here", mark: false }]], "a semantic chunk: nothing marked");
  const astral = `${"x".repeat(59)}😀${"y".repeat(300)} target`;
  const cut = excerptOf(astral, 0, astral.length, "target");
  const shown = cut.parts.map((part) => part.text).join("");
  assert.ok(!/^[\uDC00-\uDFFF]/.test(shown) && !/[\uD800-\uDBFF]$/.test(shown), "no half of a surrogate pair at a cut");
  const marked = "a [link](http://example.test) <b>x</b> `code`";
  same(excerptOf(marked, 0, marked.length, "link").parts.map((part) => part.text).join(""), marked, "Markdown and markup stay text");
});

const NOW = Date.UTC(2026, 10, 27, 12, 0, 0);
function hitOf(seq: number, body: string, to: string[] = []): SearchHit {
  const message = { room: "deploy-sync", seq, kind: MessageKind.Chat, actor: "alice", sender: "alice/human", senderKind: ParticipantKind.Human, agent: undefined, event: undefined, to, body,
    replyTo: undefined, createdAt: "2026-11-27T10:58:00.000Z" } as unknown as Message;
  return new SearchHit(message, 0, body.length, 1);
}
function pageWith(result: SearchResult, over: Partial<Page> = {}): Page {
  return { offset: 0, mode: result.mode, automatic: true, fallback: null, privileged: false, status: "done", waiting: null, result, error: null, check: null, notFound: false, ...over };
}
const NO_ACTIONS: SearchActions = { submit: () => undefined, page: () => undefined, retry: () => undefined, open: () => undefined, wantModes: () => undefined };
function render(search: SearchSnapshot, privileged = false, offline = false): string {
  return renderToStaticMarkup(createElement(SearchPage, { search, account: "alice", rooms: null, privileged: () => privileged, pacedUntil: null, offline, updateRequired: false,
    notice: null, now: () => NOW, actions: NO_ACTIONS }));
}
function snapshot(page: Page | null, asked: SearchSpec, capabilities: SearchCapabilities): SearchSnapshot {
  return { generation: 1, scoped: asked.room !== null, spec: asked, origin: asked.room, check: null, page, capabilities, opened: null };
}

test("the view's words: counts by countScope, pending, the fallback notice, 9j, 9i, 9d, 9l with the server's message, 9m offline; excerpts and failure texts are text", () => {
  const all = new SearchCapabilities([SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid]);
  const lexical = new SearchCapabilities([SearchMode.Lexical], [SearchMode.Lexical]);
  const hits = [hitOf(1033, "Schema migration <b>0042</b> [merged](http://example.test)")];
  const windowed = render(snapshot(pageWith(new SearchResult(hits, SearchMode.Hybrid, "CandidateWindow", 25n, 2_000, 12n)), spec("migration"), all));
  for (const words of ["Mode <strong>Hybrid</strong> (automatic) · 25 messages in the candidate window of 2,000", "12 messages are not yet indexed for semantic search; results may be incomplete",
    "<mark>migration</mark>", "&lt;b&gt;0042&lt;/b&gt; [merged](http://example.test)", "1–1 of 25"]) assert.ok(windowed.includes(words), `shown: ${words.slice(0, 40)}`);
  assert.ok(!windowed.includes("<b>0042") && !windowed.includes('href="http://example.test"'), "the excerpt is no markup");
  const exact = render(snapshot(pageWith(new SearchResult(hits, SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n), { fallback: SEMANTIC_NOT_CONFIGURED }), spec("migration"), lexical));
  for (const words of ["Mode <strong>Lexical</strong> (automatic) · 1 message", "Hybrid search is not available on this server: semantic retrieval is not configured; lexical-only capability; showing lexical results",
    "End of list · 1 message"]) assert.ok(exact.includes(words), `shown: ${words.slice(0, 40)}`);
  assert.ok(!exact.includes("not yet indexed") && !exact.includes("Semantic search is not configured"), "no pending notice; one notice of the fallback");
  const chosen = render(snapshot(pageWith(new SearchResult(hits, SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n), { automatic: false }), spec("migration", { mode: SearchMode.Lexical }), lexical));
  assert.ok(chosen.includes("(chosen)") && chosen.includes("Semantic search is not configured on this server. Lexical search finds messages by their words."), "9j");
  assert.ok(/aria-disabled="true" title="Not offered by this server">Hybrid/.test(chosen), "Hybrid not offered");
  const administrator = render(snapshot(pageWith(new SearchResult(hits, SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n), { privileged: true }), spec("backfill", { room: "billing-migration" }), lexical), true);
  for (const words of ["<strong>Searching as administrator</strong> in one room of which you are not a member. Direct messages between others are not included.", "Room billing-migration (as administrator)"])
    assert.ok(administrator.includes(words), `9i: ${words.slice(0, 40)}`);
  const none = render(snapshot(pageWith(new SearchResult([], SearchMode.Lexical, "ExactMatches", 0n, undefined, 0n)), spec("rollback", { room: "deploy-sync" }), lexical));
  assert.ok(none.includes("No messages match.") && none.includes("Messages of archived rooms are not searched.") && none.includes("Search all my rooms") && none.includes(">Include archived rooms</button>"), "9d");
  const archivedToo = render(snapshot(pageWith(new SearchResult([], SearchMode.Lexical, "ExactMatches", 0n, undefined, 0n)), spec("rollback", { includeArchived: true }), lexical));
  assert.ok(!archivedToo.includes("Messages of archived rooms are not searched."), "9d with archived rooms included does not say they are not searched");
  const failed = render(snapshot(pageWith(new SearchResult([], SearchMode.Lexical, "ExactMatches", 0n, undefined, 0n), { status: "failed", result: null,
    error: { network: false, message: "<i>invented</i> refusal", retryAt: null } }), spec("migration"), lexical));
  assert.ok(failed.includes("Search failed") && failed.includes("The server answered with an error. Your query is unchanged.") && failed.includes("&lt;i&gt;invented&lt;/i&gt; refusal"), "9l with the server's message as text");
  const stale = render(snapshot(pageWith(new SearchResult(hits, SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n)), spec("migration"), lexical), false, true);
  assert.ok(stale.includes("Offline: search needs the server. The results below are from your last search.") && /<input type="search"[^>]*disabled=""/.test(stale)
    && /<button class="btn btn-primary" type="submit" disabled="">Search<\/button>/.test(stale) && stale.includes('class="search-results is-stale"') && stale.includes("data-hit="), "9m: offline, submit disabled, the last results kept");
  const idle = render({ generation: 1, scoped: false, spec: null, origin: null, check: null, page: null, capabilities: null, opened: null });
  assert.ok(idle.includes("Search runs when you press Enter, never while you type."), "9a");
});
