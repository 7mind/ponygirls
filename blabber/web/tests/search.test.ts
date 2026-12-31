/**
 * Search (U18; the query string of unit B1) through the real workspace against the in-memory service behind its bridge:
 * the query string compiled to the request the old form sent, the checks before sending, the modes from `capabilities`, the one retry rule of an `unavailable`, paging inside the ranking window, the pause of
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
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { decodeUeba, encodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { SearchHit } from "@ponygirls/blabber-api/blabber/api/SearchHit.js";
import { SearchCapabilities } from "@ponygirls/blabber-api/blabber/api/SearchCapabilities.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { Api } from "../src/api.ts";
import { LIVE_TIMING } from "../src/live.ts";
import type { RequestOf, ResultOf, RouteName } from "../src/wire.ts";
import { excerptOf, nextOffset, Search, searchOf, SEARCH_PAGE_LIMIT, searchRequest, SEMANTIC_NOT_CONFIGURED, type SearchCheck, type SearchDeps, type SearchPage as Page, type SearchSnapshot, type SearchSpec } from "../src/search.ts";
import { checkWords, SearchPage, type SearchActions } from "../src/SearchPage.tsx";
import { archive, open, type Opened } from "./participating.ts";
import { browserFetch, Gate, heedlessFetch, openWorld, openWorldServing, until, type Person, type World } from "./support.ts";
import type { SearchModes } from "./search-world.ts";

function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }
Object.assign(globalThis, { window: { matchMedia: () => ({ matches: false }) } });

const SEARCH = "/api/v1/search";
const ROOMS = "/api/v1/rooms";
const RETRY_AFTER_MS = 5_000;
const MINUTE_MS = 60_000;
const DAY_MS = 86_400_000;
const ALL = (): SearchModes => ({ modes: [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], directModes: [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid] });
/** An invented message of R44 (the server's own text is not the page's to parse). */
const CHANGING = "invented: what you may see changed while searching";
/** The fixed text of a failed query embedding (design 8.5). */
const EMBEDDING_FAILED = "query embedding failed";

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

/** The search a query string asks for, as the page compiles it; the case's string is one the page accepts. */
function spec(source: string): SearchSpec {
  const compiled = searchOf(source);
  assert.ok(compiled.spec !== null, `a query string the page accepts, refused as ${compiled.check?.kind}`);
  return compiled.spec;
}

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

/** All nine members of a request, by name. */
const members = (request: SearchRequest) => ({ query: request.query, mode: request.mode, room: request.room, direct: request.direct, sender: request.sender,
  includeArchived: request.includeArchived, othersDirect: request.othersDirect, offset: request.offset, limit: request.limit });

test("the compiled request: for each choice the old form's controls offered, the query string that says it gives the request the form sent, member for member; the mode sent is the term's, or the automatic rule's", () => {
  // What the old form sent for a choice (scope, mode, kind, sender, archived rooms), written out member by member.
  const formSent = (query: string, mode: SearchMode, room: string | undefined, direct: boolean | undefined, sender: string | undefined, includeArchived: boolean, offset: number) =>
    ({ query, mode, room, direct, sender, includeArchived, othersDirect: false, offset, limit: 20 });
  const cases: ReadonlyArray<[name: string, source: string, chosen: "automatic" | SearchMode, sent: ReturnType<typeof formSent>]> = [
    ["the form's defaults: All my rooms, Automatic, All, any sender, no archived rooms", "deploy failed", "automatic", formSent("deploy failed", SearchMode.Hybrid, undefined, undefined, undefined, false, 0)],
    ["Lexical", "mode:lexical deploy failed", SearchMode.Lexical, formSent("deploy failed", SearchMode.Lexical, undefined, undefined, undefined, false, 0)],
    ["Semantic", "deploy mode:semantic failed", SearchMode.Semantic, formSent("deploy failed", SearchMode.Semantic, undefined, undefined, undefined, false, 0)],
    ["Hybrid", "deploy failed mode:hybrid", SearchMode.Hybrid, formSent("deploy failed", SearchMode.Hybrid, undefined, undefined, undefined, false, 0)],
    ["This room", "room:ops deploy failed", "automatic", formSent("deploy failed", SearchMode.Hybrid, "ops", undefined, undefined, false, 0)],
    ["Room messages", "kind:room deploy failed", "automatic", formSent("deploy failed", SearchMode.Hybrid, undefined, false, undefined, false, 0)],
    ["Direct messages", "kind:direct deploy failed", "automatic", formSent("deploy failed", SearchMode.Hybrid, undefined, true, undefined, false, 0)],
    ["a sender account", "sender:alice deploy failed", "automatic", formSent("deploy failed", SearchMode.Hybrid, undefined, undefined, "alice", false, 0)],
    ["Include archived rooms", "archived:true deploy failed", "automatic", formSent("deploy failed", SearchMode.Hybrid, undefined, undefined, undefined, true, 0)],
    ["archived rooms not included, said", "archived:false deploy failed", "automatic", formSent("deploy failed", SearchMode.Hybrid, undefined, undefined, undefined, false, 0)],
    ["the mockup's query", "room:ops sender:alice deploy failed", "automatic", formSent("deploy failed", SearchMode.Hybrid, "ops", undefined, "alice", false, 0)],
    ["every control at once", 'ROOM:"ops" Kind:direct sender:alice ARCHIVED:true mode:semantic deploy   failed', SearchMode.Semantic, formSent("deploy failed", SearchMode.Semantic, "ops", true, "alice", true, 0)],
    ["a quoted phrase with a colon, as the form's field took it", 'room:ops "error: timeout" deploy', "automatic", formSent('"error: timeout" deploy', SearchMode.Hybrid, "ops", undefined, undefined, false, 0)],
    // The other accepted cases of the dialect's table (`query.test.ts`) that have search text.
    ["white space of every kind", " \tdeploy \u00a0\n failed\u2028again\r\n", "automatic", formSent("deploy failed again", SearchMode.Hybrid, undefined, undefined, undefined, false, 0)],
    ["a room id of 63 characters", `room:a.b_c-9${"x".repeat(56)} deploy`, "automatic", formSent("deploy", SearchMode.Hybrid, `a.b_c-9${"x".repeat(56)}`, undefined, undefined, false, 0)],
    ["an account id of 32 characters", `sender:${"b".repeat(32)} deploy`, "automatic", formSent("deploy", SearchMode.Hybrid, undefined, undefined, "b".repeat(32), false, 0)],
    ["every term between the words", "deploy mode:hybrid room:ops failed kind:direct sender:bob archived:true again", SearchMode.Hybrid, formSent("deploy failed again", SearchMode.Hybrid, "ops", true, "bob", true, 0)],
    ["names in upper and mixed case", "ROOM:ops Sender:alice KIND:room Archived:false mOdE:lexical deploy", SearchMode.Lexical, formSent("deploy", SearchMode.Lexical, "ops", false, "alice", false, 0)],
    ["values as JSON strings", 'room:"ops" sender:"alice" kind:"direct" archived:"true" mode:"semantic" deploy', SearchMode.Semantic, formSent("deploy", SearchMode.Semantic, "ops", true, "alice", true, 0)],
    ["a JSON value with an escape", 'sender:"\\u0061lice" deploy', "automatic", formSent("deploy", SearchMode.Hybrid, undefined, undefined, "alice", false, 0)],
    ["quoted text that spells a term", '"room:ops" deploy', "automatic", formSent('"room:ops" deploy', SearchMode.Hybrid, undefined, undefined, undefined, false, 0)],
    ["quoted text with inner white space and an escape", '"deploy   \\t failed"   now', "automatic", formSent('"deploy   \\t failed" now', SearchMode.Hybrid, undefined, undefined, undefined, false, 0)],
    ["the order of the text tokens", 'b a "c d" room:ops a', "automatic", formSent('b a "c d" a', SearchMode.Hybrid, "ops", undefined, undefined, false, 0)],
    ["an escaped surrogate pair in a quoted text", '"\\ud83d\\ude00" deploy', "automatic", formSent('"\\ud83d\\ude00" deploy', SearchMode.Hybrid, undefined, undefined, undefined, false, 0)],
    ["a character outside the BMP", "😀 deploy", "automatic", formSent("😀 deploy", SearchMode.Hybrid, undefined, undefined, undefined, false, 0)],
    ["an empty quoted text", '""', "automatic", formSent('""', SearchMode.Hybrid, undefined, undefined, undefined, false, 0)],
  ];
  for (const [name, source, chosen, sent] of cases) {
    const asked = spec(source);
    same([asked.source, asked.mode], [source, chosen], `${name}: the string as typed is kept; the mode is the term's, else automatic`);
    // An automatic search is sent as Hybrid when Hybrid is offered (the modes case sends it through the service).
    const request = searchRequest(asked, chosen === "automatic" ? SearchMode.Hybrid : chosen, sent.offset);
    same(members(request), sent, `${name}: the request, member for member`);
    same(request, new SearchRequest(sent.query, sent.mode, sent.room, sent.direct, sent.sender, sent.includeArchived, sent.othersDirect, sent.offset, sent.limit), `${name}: the request the form built`);
  }
  // A later page, and the automatic rule's other outcome (Lexical): only `mode` and `offset` differ.
  same(members(searchRequest(spec("room:ops sender:alice deploy failed"), SearchMode.Lexical, 40)), formSent("deploy failed", SearchMode.Lexical, "ops", undefined, "alice", false, 40), "a later page of a fallen-back search");
});

test("checks before sending (R37, R46, the dialect): no search text, text beyond 2,048 UTF-16 units, NUL, a sender or a room that is no id, an unknown or repeated name, a malformed string: nothing is sent; terms alone are refused in words of their own; 2,048 units of text beside its terms are sent", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "checked");
    const opened = await open(world, alice);
    const refused: ReadonlyArray<[source: string, check: SearchCheck]> = [
      ["", { kind: "blank" }], [" \t\n\r\u2028\u2029\uFEFF\u00A0", { kind: "blank" }],
      ["room:checked", { kind: "terms-only" }], ["room:checked sender:bob kind:direct archived:true mode:lexical", { kind: "terms-only" }],
      ["x".repeat(2_049), { kind: "too-long", units: 2_049 }], [`room:checked ${"x".repeat(1_024)}  ${"y".repeat(1_024)}`, { kind: "too-long", units: 2_049 }],
      ["a\u0000b", { kind: "nul" }],
      ["sender:Bob words", { kind: "invalid-value", name: "sender", start: 7, end: 10 }], ["sender:bob/human words", { kind: "invalid-value", name: "sender", start: 7, end: 16 }],
      [`words sender:${"b".repeat(33)}`, { kind: "invalid-value", name: "sender", start: 13, end: 46 }],
      ["room:Checked words", { kind: "invalid-value", name: "room", start: 5, end: 12 }], ["kind:all words", { kind: "invalid-value", name: "kind", start: 5, end: 8 }],
      ["archived:yes words", { kind: "invalid-value", name: "archived", start: 9, end: 12 }], ["mode:automatic words", { kind: "invalid-value", name: "mode", start: 5, end: 14 }],
      ["words error: timeout", { kind: "unknown-name", start: 6, end: 11 }], ["room:checked words room:checked", { kind: "repeated-name", name: "room", start: 19, end: 31 }],
      ['words "open', { kind: "unclosed-string", start: 6, end: 11 }], ['"a\\qb" words', { kind: "invalid-string", start: 0, end: 6 }],
      ['"\\ud800" words', { kind: "unpaired-surrogate", start: 0, end: 8 }], ['wo"r"ds', { kind: "stray-quote", start: 0, end: 7 }],
    ];
    for (const [index, [source, check]] of refused.entries()) {
      // From the page's field and from the masthead's: one reading of the string.
      if (index % 2 === 0) opened.workspace.submitSearch(source); else opened.workspace.submitSearchAfresh(null, source);
      same(opened.workspace.snapshot().search.check, check, `refused before sending: case ${index}, ${check.kind}`);
      same(opened.workspace.snapshot().search.page, null, `case ${index}: no page`);
    }
    same(checkWords({ kind: "terms-only" }), "Attributes alone are not searched. Add the words to search for: room:, sender:, kind:, archived: and mode: only narrow a search.", "terms alone: said in words of their own");
    assert.ok(checkWords({ kind: "blank" }) !== checkWords({ kind: "terms-only" }), "not the words of an empty query");
    same([searches(world, "alice").length, capabilityReads(world, "alice")], [0, 0], "nothing was sent, not even the capabilities");
    opened.workspace.submitSearch(`sender:${"b".repeat(32)} room:checked ${"x".repeat(1_024)}   ${"y".repeat(1_023)} kind:room`);
    same(opened.workspace.snapshot().search.check, null, "no refusal");
    const page = await settled(opened, "the search answered");
    same([page.status, searches(world, "alice").length, searches(world, "alice")[0]!.query.length], ["done", 1, 2_048], "sent with its 2,048 units of search text");
    same(sent(searches(world, "alice")[0]!), want({ room: "checked", sender: "b".repeat(32), direct: false }), "and with what its terms say");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("N40 and what the service received: from the masthead and from the room, every kind, a sender and archived rooms as terms, with the administrator's switch on: the search text alone as the query, othersDirect false; no message between other accounts", async () => {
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
    const asked: Array<[string, ReturnType<typeof want>, number[]]> = [
      ["ledger", want({}), [own, plain]],
      ["room:ledger ledger", want({ room: "ledger" }), [own, plain]],
      ["room:ledger kind:room ledger", want({ room: "ledger", direct: false }), [plain]],
      ["ledger KIND:direct room:\"ledger\"", want({ room: "ledger", direct: true }), [own]],
      ["sender:alice archived:true ledger", want({ sender: "alice", includeArchived: true }), [own, plain]],
      ["archived:false sender:alice ledger", want({ sender: "alice" }), [own, plain]],
    ];
    for (const [index, [search, expected, hits]] of asked.entries()) {
      // From the masthead's field and from the page's: the string as typed, compiled the same way.
      if (index % 2 === 0) opened.workspace.submitSearchAfresh(null, search); else opened.workspace.submitSearch(search);
      const page = await settled(opened, `search ${index} answered`);
      same(page.status, "done", `search ${index} done`);
      same([page.spec.source === search, searches(world, "operator")[index]!.query === "ledger"], [true, true], `search ${index}: the string as typed is kept, the search text alone is the query`);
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
    opened.workspace.submitSearch("meaning");
    same([(await settled(opened, "automatic")).mode, pageOf(opened)!.fallback], [SearchMode.Hybrid, null], "automatic: Hybrid, no notice");
    opened.workspace.submitSearch("mode:semantic meaning");
    same([(await settled(opened, "explicit")).mode, pageOf(opened)!.automatic], [SearchMode.Semantic, false], "explicit: Semantic");
    same([searches(world, "alice").map((request) => request.mode), capabilityReads(world, "alice")], [[SearchMode.Hybrid, SearchMode.Semantic], 1], "one capabilities read for both");
    // The endpoint goes: the capabilities still say Semantic (read less than five minutes ago); the server refuses it.
    served.modes.splice(1);
    served.directModes.splice(1);
    opened.workspace.submitSearch("mode:semantic meaning");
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
    opened.workspace.submitSearch("mode:hybrid meaning");
    same(opened.workspace.snapshot().search.check, { kind: "mode-not-offered", mode: SearchMode.Hybrid }, "refused by the page");
    same(searches(world, "alice").length, 4, "nothing sent for it");
    // Stale after five minutes: an automatic search reads them again, Lexical with the notice.
    served.modes.push(SearchMode.Semantic, SearchMode.Hybrid);
    await world.page.advance(5 * MINUTE_MS + 1);
    opened.workspace.submitSearch("meaning");
    await until(opened.changes, () => pageOf(opened)?.automatic === true, "the automatic search started after the capabilities");
    same((await settled(opened, "automatic again")).mode, SearchMode.Hybrid, "Hybrid again: the stale capabilities were read again");
    same(capabilityReads(world, "alice"), 3, "read again when stale");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("one retry rule on an automatic first page (8.5, 10.3): an unavailable waits its Retry-After, the capabilities are read again, and the one retry is Lexical with the notice carrying the server's message, though Hybrid is still listed; an explicit Hybrid keeps its mode", async () => {
  const served = ALL();
  const world = await openWorldServing(served);
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "retried");
    await world.say(alice, "retried", "retried words");
    const api = timed(world, alice);
    const opened = await open(world, alice, api);
    // The endpoint keeps advertising Hybrid and every query embedding fails (the fixed text of 8.5).
    world.service.fault = (operation, caller) => operation === "search" && caller === "alice"
      && (world.service.log.at(-1)!.request as SearchRequest).mode === SearchMode.Hybrid ? unavailable(EMBEDDING_FAILED)() : null;
    opened.workspace.submitSearch("retried");
    await until(opened.changes, () => pageOf(opened)?.waiting === EMBEDDING_FAILED, "waiting with the server's message");
    const refused = api.started.length, deadline = world.page.now() + RETRY_AFTER_MS;
    await world.page.advance(RETRY_AFTER_MS);
    const page = await settled(opened, "retried");
    same(since(api, refused, deadline), [["capabilities", true], ["search", true]], "at the deadline: the capabilities read again, then the one retry");
    same(opened.workspace.snapshot().search.capabilities?.modes.includes(SearchMode.Hybrid), true, "Hybrid is still listed");
    same([page.status, page.mode, page.automatic, page.fallback, page.waiting], ["done", SearchMode.Lexical, true, EMBEDDING_FAILED, null], "Lexical, with the server's message in the notice");
    same(searches(world, "alice").map(sent), [want({ mode: SearchMode.Hybrid }), want({})], "Hybrid, then the one retry as Lexical");
    // An explicit Hybrid is retried once as it was, never replaced.
    const before = searches(world, "alice").length;
    await world.page.advance(RETRY_AFTER_MS);
    opened.workspace.submitSearch("retried mode:hybrid");
    await until(opened.changes, () => pageOf(opened)?.waiting === EMBEDDING_FAILED, "the explicit search waits");
    await world.page.advance(RETRY_AFTER_MS);
    const explicit = await settled(opened, "the explicit search's retry answered");
    same([explicit.status, explicit.mode, explicit.fallback], ["failed", SearchMode.Hybrid, null], "the explicit mode kept: failed");
    same(searches(world, "alice").slice(before).map(sent), [want({ mode: SearchMode.Hybrid }), want({ mode: SearchMode.Hybrid })], "retried once in Hybrid");
    // The endpoint goes after the refusal: the retry of the first page falls back, with the server's message.
    await world.page.advance(RETRY_AFTER_MS);
    world.service.fault = () => null;
    failSearches(world, "alice", 1, unavailable(SEMANTIC_NOT_CONFIGURED));
    const gone = searches(world, "alice").length;
    opened.workspace.submitSearch("retried");
    await until(opened.changes, () => pageOf(opened)?.waiting === SEMANTIC_NOT_CONFIGURED, "waiting");
    served.modes.splice(1);
    await world.page.advance(RETRY_AFTER_MS);
    const fallen = await settled(opened, "fallen back");
    same([fallen.status, fallen.mode, fallen.automatic, fallen.fallback], ["done", SearchMode.Lexical, true, SEMANTIC_NOT_CONFIGURED], "Lexical with the notice");
    same(searches(world, "alice").slice(gone).map((request) => request.mode), [SearchMode.Hybrid, SearchMode.Lexical], "the fallback happened on the retry");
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
    opened.workspace.submitSearch("paged");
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
    opened.workspace.submitSearch("paced");
    await settled(opened, "the first page");
    failSearches(world, "alice", 1, unavailable(CHANGING));
    opened.workspace.searchPage(SEARCH_PAGE_LIMIT);
    await until(opened.changes, () => pageOf(opened)?.waiting === CHANGING, "paused");
    const deadline = opened.workspace.snapshot().paced.get("search")!;
    same(deadline, world.page.now() + RETRY_AFTER_MS, "the route's deadline");
    const refused = api.started.length;
    // A page control ("Previous page" while the later page waits), a mode change, Enter again with another kind.
    opened.workspace.searchPage(0);
    opened.workspace.submitSearch("mode:lexical paced");
    opened.workspace.submitSearch("mode:lexical kind:room paced");
    await world.page.advance(RETRY_AFTER_MS);
    const page = await settled(opened, "the newest search");
    same(since(api, refused, deadline), [["search", true]], "one search, at the deadline: nothing before it");
    same(searches(world, "alice").slice(2).map(sent), [want({ direct: false })], "exactly one search at the deadline: the newest");
    same([page.status, page.mode, page.automatic], ["done", SearchMode.Lexical, false], "its answer shown");
    // rate-limited: Retry waits for the deadline too.
    failSearches(world, "alice", 1, () => new BlabberFailure("rate-limited", "invented: too many searches", 429, RETRY_AFTER_MS, null));
    opened.workspace.submitSearch("paced");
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
    opened.workspace.submitSearch("mode:semantic windowed");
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
    lonely.workspace.submitSearch("archived");
    const empty = await settled(lonely, "carol's search");
    same([empty.status, empty.result?.total, empty.result?.hits.length], ["done", 0n, 0], "an empty scope: empty");
    const opened = await open(world, alice);
    opened.workspace.submitSearch("room:kept archived");
    same([(await settled(opened, "the archived room")).status, seqs(opened)], ["done", []], "the named archived room: empty");
    opened.workspace.submitSearch("room:kept archived:true archived");
    same([(await settled(opened, "with the filter")).status, seqs(opened)], ["done", [posted]], "with the filter: found");
    opened.workspace.submitSearch("room:not-hers archived");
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
    opened.workspace.submitSearch("room:billing backfill");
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
    again.workspace.submitSearch("room:billing backfill");
    await settled(again, "promoted again");
    same(seqs(again).length, room.length, "hits shown");
    again.workspace.dispose();
    const gone = again.workspace.snapshot().search;
    same([gone.page, gone.check, gone.opened], [null, null, null], "nothing of the search after the workspace ended (sign-out, another account)");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("an answer delivered despite the abort reaches no page on screen, through the workspace: a privileged search answered after the rooms frame; a search answered after a newer one", async () => {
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
    opened.workspace.submitSearch("room:billing backfill");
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
    opened.workspace.submitSearch("room:billing started");
    await gate.arrivedAll(SEARCH, count + 1);
    opened.workspace.submitSearch("reviewed room:billing");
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
    let rewrite: (body: SearchResult) => SearchResult = (body) => body;
    const api = new Api(async (input, init) => {
      const response = await inner(input, init);
      if (new URL(String(input)).pathname !== SEARCH || response.status !== 200) return response;
      const result = decodeUeba(SearchResult.binCodec(), new Uint8Array(await response.arrayBuffer()));
      const headers = new Headers(response.headers);
      headers.delete("content-length");
      return new Response(encodeUeba(SearchResult.binCodec(), rewrite(result)), { status: 200, headers });
    }, world.bridge.origin);
    const opened = await open(world, alice, api);
    for (const [what, change] of [
      ["another mode", (body: SearchResult) => body.with({ mode: SearchMode.Hybrid })],
      ["a direct message between other accounts", (body: SearchResult) => body.with({ hits: body.hits.map((hit) =>
        hit.with({ message: hit.message.with({ actor: "carol", to: ["bob/human"] }) })) })],
    ] as const) {
      rewrite = change;
      opened.workspace.submitSearch("answer");
      const page = await settled(opened, what);
      same([page.status, page.result, page.error?.network], ["failed", null, false], `${what}: an answer with an error, nothing of it shown`);
    }
    rewrite = (body) => body;
    opened.workspace.submitSearch("answer");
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
function hitOf(seq: number, body: string, to: string[] = [], room = "deploy-sync"): SearchHit {
  const message = { room, seq, kind: MessageKind.Chat, actor: "alice", sender: "alice/human", senderKind: ParticipantKind.Human, agent: undefined, event: undefined, to, body,
    replyTo: undefined, createdAt: "2026-11-27T10:58:00.000Z" } as unknown as Message;
  return new SearchHit(message, 0, body.length, 1);
}
/** A page of `result`, for the search the snapshot names. */
function pageWith(result: SearchResult, over: Partial<Page> = {}): (asked: SearchSpec) => Page {
  return (asked) => ({ spec: asked, offset: 0, mode: result.mode, step: "start", scopeRooms: null, automatic: true, fallback: null, privileged: false, status: "done", waiting: null, result, error: null, check: null, notFound: false, ...over });
}
const NO_ACTIONS: SearchActions = { submit: () => undefined, page: () => undefined, retry: () => undefined, open: () => undefined, wantModes: () => undefined };
function render(search: SearchSnapshot, privileged = false, offline = false, updateRequired = false): string {
  return renderToStaticMarkup(createElement(SearchPage, { search, account: "alice", privileged: () => privileged, pacedUntil: null, offline, updateRequired,
    notice: null, now: () => NOW, actions: NO_ACTIONS }));
}
function snapshot(page: (asked: SearchSpec) => Page, asked: SearchSpec, capabilities: SearchCapabilities): SearchSnapshot {
  return { generation: 1, scoped: asked.room !== null, origin: asked.room, check: null, page: page(asked), capabilities, opened: null };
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
  const chosen = render(snapshot(pageWith(new SearchResult(hits, SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n), { automatic: false }), spec("mode:lexical migration"), lexical));
  assert.ok(chosen.includes("(chosen)") && chosen.includes("Semantic search is not configured on this server. Lexical search finds messages by their words."), "9j");
  const administrator = render(snapshot(pageWith(new SearchResult(hits, SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n), { privileged: true }), spec("room:billing-migration backfill"), lexical), true);
  for (const words of ["<strong>Searching as administrator</strong> in one room of which you are not a member. Direct messages between others are not included.", "Room billing-migration (as administrator)"])
    assert.ok(administrator.includes(words), `9i: ${words.slice(0, 40)}`);
  const none = render(snapshot(pageWith(new SearchResult([], SearchMode.Lexical, "ExactMatches", 0n, undefined, 0n)), spec("room:deploy-sync rollback"), lexical));
  assert.ok(none.includes("No messages match.") && none.includes("Messages of archived rooms are not searched.") && none.includes("Search all my rooms") && none.includes(">Include archived rooms</button>"), "9d");
  const archivedToo = render(snapshot(pageWith(new SearchResult([], SearchMode.Lexical, "ExactMatches", 0n, undefined, 0n)), spec("archived:true rollback"), lexical));
  assert.ok(!archivedToo.includes("Messages of archived rooms are not searched."), "9d with archived rooms included does not say they are not searched");
  const failed = render(snapshot(pageWith(new SearchResult([], SearchMode.Lexical, "ExactMatches", 0n, undefined, 0n), { status: "failed", result: null,
    error: { network: false, message: "<i>invented</i> refusal", retryAt: null } }), spec("migration"), lexical));
  assert.ok(failed.includes("Search failed") && failed.includes("The server answered with an error. Your query is unchanged.") && failed.includes("&lt;i&gt;invented&lt;/i&gt; refusal"), "9l with the server's message as text");
  const stale = render(snapshot(pageWith(new SearchResult(hits, SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n)), spec("migration"), lexical), false, true);
  assert.ok(stale.includes("Offline: search needs the server. The results below are from your last search.") && /<input type="search"[^>]*disabled=""/.test(stale)
    && /<button class="btn btn-primary" type="submit" disabled="">Search<\/button>/.test(stale) && stale.includes('class="search-results is-stale"') && stale.includes("data-hit="), "9m: offline, submit disabled, the last results kept");
  const idle = render({ generation: 1, scoped: false, origin: null, check: null, page: null, capabilities: null, opened: null });
  assert.ok(idle.includes("Search runs when you press Enter, never while you type."), "9a");
});

/** The summary line of a rendered search page (mode, count, scope), or `null` without one. */
const summaryOf = (html: string): string | null => /data-search-summary="">(.*?)<\/p>/.exec(html)?.[1] ?? null;

/** The opening tag of the button of a rendered page whose text is `label`; `null` without one. */
const buttonOf = (html: string, label: string): string | null =>
  new RegExp(`(<button[^>]*>)(?:<span class="truncate">)?${label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}(?:</span>)?</button>`).exec(html)?.[1] ?? null;
const pressed = (html: string, label: string): string | null => / aria-pressed="(true|false)"/.exec(buttonOf(html, label) ?? "")?.[1] ?? null;
const disabledButton = (html: string, label: string): boolean => (buttonOf(html, label) ?? "").includes(' disabled=""');
const INSERTERS = ["room", "sender", "kind", "archived", "mode"] as const;
const IDLE: SearchSnapshot = { generation: 1, scoped: false, origin: null, check: null, page: null, capabilities: null, opened: null };

test("the search page of the mockup (B1): one field with the query string as typed; the shortcut row in place of the filter bar, its scope buttons pressed by what the draft holds, an inserter per term, Query syntax; no control of mode, kind, sender or archived rooms", () => {
  const all = new SearchCapabilities([SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid]);
  const result = new SearchResult([hitOf(1482, "The deploy of the dashboards failed for alice in ops")], SearchMode.Hybrid, "CandidateWindow", 12n, 2_000, 0n);
  const mock = render(snapshot(pageWith(result), spec("room:ops sender:alice deploy failed"), all));
  assert.ok(/<input type="search"[^>]* value="room:ops sender:alice deploy failed"/.test(mock), "the field shows what was searched, as typed");
  same(summaryOf(mock), "Mode <strong>Hybrid</strong> (automatic) · 12 messages in the candidate window of 2,000 · in ops", "the summary is the search's");
  same([...mock.matchAll(/<mark>(.*?)<\/mark>/g)].map((match) => match[1]), ["deploy", "failed"], "the words of the search text are marked, none of a term");
  assert.ok(mock.includes('role="group" aria-label="Filter shortcuts"'), "the shortcut row");
  same([pressed(mock, "This room: ops"), pressed(mock, "All my rooms")], ["true", "false"], "the draft holds room:ops: This room pressed");
  assert.ok((buttonOf(mock, "This room: ops") ?? "").includes(' title="room:ops"'), "This room names its term");
  for (const name of INSERTERS) assert.ok((buttonOf(mock, `${name}:`) ?? "").includes(` aria-label="Add ${name} filter"`), `the inserter of ${name}:`);
  assert.ok((buttonOf(mock, "Query syntax") ?? "").includes(' aria-haspopup="dialog"'), "Query syntax opens a popover");
  for (const gone of ['aria-label="Scope"', 'aria-label="Search mode"', 'aria-label="Kind of message"', 'aria-label="Sender account"', 'type="checkbox"', ">Automatic<", ">Direct messages<"])
    assert.ok(!mock.includes(gone), `no separate control: ${gone}`);
  // Pressed by what the draft holds: no room: term, a term of another room, no origin room.
  const everywhere = render({ ...snapshot(pageWith(result), spec("deploy failed"), all), origin: "ops" });
  same([pressed(everywhere, "This room: ops"), pressed(everywhere, "All my rooms")], ["false", "true"], "no room: term: All my rooms pressed");
  const elsewhere = render({ ...snapshot(pageWith(result), spec("room:dev deploy failed"), all), origin: "ops" });
  same([pressed(elsewhere, "This room: ops"), pressed(elsewhere, "All my rooms")], ["false", "false"], "a term of another room: neither pressed");
  const unscoped = render({ ...snapshot(pageWith(result), spec("deploy failed"), all), origin: null });
  same([/>This room: /.test(unscoped), pressed(unscoped, "All my rooms")], [false, "true"], "without an origin room there is no This room");
});

test("the excerpt of a quoted text (B1, F2): the page looks for the words of the string a quoted token stands for: a phrase late in a long chunk, without quote characters there, is in the excerpt with its words marked, and a hit of a ranking mode has no semantic-match note; what is sent keeps the quotes", () => {
  const all = new SearchCapabilities([SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid]);
  const marks = (html: string) => [...html.matchAll(/<mark>(.*?)<\/mark>/g)].map((match) => match[1]);
  const hybrid = (body: string) => pageWith(new SearchResult([hitOf(7, body)], SearchMode.Hybrid, "CandidateWindow", 1n, 2_000, 0n));
  const late = `${"filler words before the phrase ".repeat(12)}the deploy failed at the health check ${"and words after it ".repeat(6)}`;
  assert.ok(late.indexOf("deploy failed") > 240, "the phrase lies beyond the first 240 units of the chunk");
  const asked = spec('room:ops "deploy failed"');
  const phrase = render(snapshot(hybrid(late), asked, all));
  same(marks(phrase), ["deploy", "failed"], "the phrase's words are marked");
  assert.ok(/<span class="hit-excerpt">…<span>/.test(phrase), "the excerpt is placed at the phrase: the chunk's start is cut");
  assert.ok(!phrase.includes("a semantic match"), "no semantic-match note: the chunk holds the words");
  same([asked.query, asked.plain], ['"deploy failed"', "deploy failed"], "sent with its quotes; looked for as the string it stands for");
  same(excerptOf(late, 0, late.length, asked.plain).marked, true, "the excerpt of the plain text finds them");
  same(marks(render(snapshot(hybrid("the log said error: timeout twice"), spec('"error: timeout"'), all))), ["error:", "timeout"], "a quoted text with a colon: its words marked");
  same(marks(render(snapshot(hybrid("a tab\tseparated pair"), spec('"tab\\tseparated"'), all))), ["tab", "separated"], "an escape is read as JSON reads it: the words on both sides of the tab");
  const none = render(snapshot(hybrid("nothing of it in this chunk"), asked, all));
  same([marks(none), none.includes("No word of the query in this chunk: a semantic match.")], [[], true], "a chunk without any of the words keeps the note");
});

test("a room id of the greatest length (B1, F3): the scope button, the administrator's chip and a hit's room chip hold their label in a part that is cut with an ellipsis; a title keeps the whole id", () => {
  const lexical = new SearchCapabilities([SearchMode.Lexical], [SearchMode.Lexical]);
  const long = "w".repeat(63);
  const page = render({ ...IDLE, generation: 2, scoped: true, origin: long }, true);
  assert.ok(page.includes(` title="room:${long}"`) && page.includes(`<span class="truncate">This room: ${long}</span></button>`), "This room: the whole id as its text and in its title");
  assert.ok(page.includes(`<span class="chip chip-warn" title="Room ${long} (as administrator)">`) && page.includes(`<span class="truncate">Room ${long} (as administrator)</span></span>`),
    "the chip: the whole id as its text and in its title");
  same([pressed(page, `This room: ${long}`), pressed(page, "All my rooms")], ["true", "false"], "pressed as with any id");
  assert.ok(render(snapshot(pageWith(new SearchResult([], SearchMode.Lexical, "ExactMatches", 0n, undefined, 0n)), spec(`room:${long} words`), lexical)).includes(`in ${long}`), "the result's own words name the room in full");
  const found = render(snapshot(pageWith(new SearchResult([hitOf(7, "words here", [], long)], SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n)), spec(`room:${long} words`), lexical));
  assert.ok(found.includes(`<span class="chip chip-outline hit-room" title="#${long}"><span class="truncate">#${long}</span></span>`), "a hit's room chip: the whole id as its text and in its title");
});

test("entering the page (B1): from a room's menu or \"/\" the draft is the room's term and a space; afresh without a room it is empty; with a page it is the page's string", () => {
  const entered = render({ ...IDLE, generation: 2, scoped: true, origin: "ops" });
  assert.ok(/<input type="search"[^>]* value="room:ops "/.test(entered), "the draft room:ops and a space");
  same([pressed(entered, "This room: ops"), pressed(entered, "All my rooms")], ["true", "false"], "This room pressed");
  assert.ok(entered.includes("Search runs when you press Enter, never while you type."), "nothing searched yet");
  const plain = render({ ...IDLE, origin: "ops" });
  assert.ok(/<input type="search"[^>]* value=""/.test(plain), "an empty draft");
  same([pressed(plain, "This room: ops"), pressed(plain, "All my rooms")], ["false", "true"], "All my rooms pressed");
});

test("the administrator's chip (ruling 10): beside the two scope buttons, which stay, while the draft's one room: term names a room that is no member room", () => {
  const lexical = new SearchCapabilities([SearchMode.Lexical], [SearchMode.Lexical]);
  const result = new SearchResult([hitOf(7, "backfill started")], SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n);
  const CHIP = "Room billing (as administrator)";
  const theirs = render(snapshot(pageWith(result, { privileged: true }), spec("room:billing backfill"), lexical), true);
  const at = (text: string) => theirs.indexOf(text);
  assert.ok(at(">This room: billing</span></button>") !== -1 && at(">All my rooms</button>") > at(">This room: billing</span></button>"), "both scope buttons stay");
  assert.ok(at(CHIP) > at(">All my rooms</button>") && at(CHIP) < at(">room:</button>"), "the chip follows them, before the inserters");
  same([pressed(theirs, "This room: billing"), pressed(theirs, "All my rooms")], ["true", "false"], "This room pressed");
  // The same administrator, a draft without a room: term: no chip; an ordinary account: no chip.
  assert.ok(!render({ ...snapshot(pageWith(result), spec("backfill"), lexical), origin: "billing" }, true).includes("(as administrator)"), "no room: term: no chip");
  assert.ok(!render(snapshot(pageWith(result), spec("room:billing backfill"), lexical), false).includes("(as administrator)"), "a member room: no chip");
});

test("the shortcut row with the field (ruling 11): offline the field is disabled and so are the scope buttons and the inserters; once the page's version is no longer served only Search is", () => {
  const lexical = new SearchCapabilities([SearchMode.Lexical], [SearchMode.Lexical]);
  const page = snapshot(pageWith(new SearchResult([hitOf(7, "ledger words")], SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n)), spec("room:ops ledger"), lexical);
  const editing = ["This room: ops", "All my rooms", ...INSERTERS.map((name) => `${name}:`)];
  const states = (html: string) => [/<input type="search"[^>]* disabled=""/.test(html), disabledButton(html, "Search"), editing.map((label) => disabledButton(html, label)), disabledButton(html, "Query syntax")];
  same(states(render(page)), [false, false, editing.map(() => false), false], "connected: everything enabled");
  same(states(render(page, false, true)), [true, true, editing.map(() => true), false], "offline: the field, Search and every edit of the draft disabled; Query syntax stays");
  same(states(render(page, false, false, true)), [false, true, editing.map(() => false), false], "the version no longer served: Search disabled, the draft still edited");
});

test("a refusal's words on the page (B1): what is wrong, said under the field; terms alone, an unknown name with the hint to quote, a mode the server does not offer", () => {
  const refused = (check: SearchCheck) => render({ ...IDLE, check });
  const paragraph = (html: string) => /<p class="search-check" role="alert" data-search-check="([^"]*)">(.*?)<\/p>/.exec(html)?.slice(1) ?? null;
  same(paragraph(refused({ kind: "terms-only" })), ["terms-only", "Attributes alone are not searched. Add the words to search for: room:, sender:, kind:, archived: and mode: only narrow a search."], "terms alone");
  same(paragraph(refused({ kind: "unknown-name", start: 0, end: 5 })), ["unknown-name",
    "A word with a colon is read as a term, and its name is not one of room:, sender:, kind:, archived: and mode:. Text that holds a colon goes into quotes: &quot;error: timeout&quot;."], "an unknown name");
  same(paragraph(refused({ kind: "mode-not-offered", mode: SearchMode.Hybrid })), ["mode-not-offered", "Hybrid search is not offered by this server."], "mode:hybrid where Hybrid is not listed");
  same(paragraph(render(IDLE)), null, "no refusal: no paragraph");
});
const lastSent = (world: World, account: string, query: string) => { const request = searches(world, account).at(-1)!; return { ...sent(request), sameQuery: request.query === query }; };

test("a page belongs to the search that made it (U18-04): a refused submission changes nothing but the refusal shown; Next, Retry and a restart after an epoch change send the page's own search", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "north");
    await world.join(alice, "south");
    await fill(world, "north", "ledger", SEARCH_PAGE_LIMIT + 5);
    const opened = await open(world, alice);
    opened.workspace.submitSearch("room:north ledger");
    await settled(opened, "the first page");
    const shown = summaryOf(render(opened.workspace.snapshot().search));
    const hitsShown = seqs(opened);
    same(shown?.endsWith(" · in north") ?? false, true, "the page's scope in its summary");
    const refuse = () => {
      opened.workspace.submitSearch(" room:south kind:direct mode:lexical ");
      same(opened.workspace.snapshot().search.check?.kind ?? null, "terms-only", "refused before sending");
    };
    refuse();
    same([summaryOf(render(opened.workspace.snapshot().search)), seqs(opened)], [shown, hitsShown], "the page keeps its labels and hits");
    const count = searches(world, "alice").length;
    opened.workspace.searchPage(SEARCH_PAGE_LIMIT);
    same((await settled(opened, "the next page")).status, "done", "the next page answered");
    same([searches(world, "alice").length - count, lastSent(world, "alice", "ledger")], [1, { ...want({ room: "north", offset: SEARCH_PAGE_LIMIT }), sameQuery: true }], "Next: the page's own search");
    // A refusal of the service without a wait fails the page; a refused submission; Retry sends the page's own search.
    failSearches(world, "alice", 1, () => new BlabberFailure("unavailable", "invented: no wait", 503, null, null));
    opened.workspace.searchPage(0);
    same((await settled(opened, "the refused page")).status, "failed", "failed");
    refuse();
    opened.workspace.retrySearch();
    same((await settled(opened, "the retry")).status, "done", "the retry answered");
    same(lastSent(world, "alice", "ledger"), { ...want({ room: "north" }), sameQuery: true }, "Retry: the page's own search");
    // A refused submission, then a new epoch: the page is read again as it was asked.
    refuse();
    const before = searches(world, "alice").length;
    opened.workspace.reduceReads();
    same((await settled(opened, "read again in the new epoch")).status, "done", "read again");
    same([searches(world, "alice").length - before, lastSent(world, "alice", "ledger")], [1, { ...want({ room: "north" }), sameQuery: true }], "the restart: the page's own search");
    same(summaryOf(render(opened.workspace.snapshot().search)), shown, "and its own labels");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("a page belongs to the search that made it (U18-04): an answer in flight when a submission is refused still applies to its page, with that page's labels", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "north");
    await world.join(alice, "south");
    const posted = await fill(world, "north", "ledger", 3);
    const gate = new Gate();
    const opened = await open(world, alice, new Api(browserFetch(alice.cookie, world.bridge.origin, gate.before, gate.after), world.bridge.origin));
    gate.holdAnswers(SEARCH);
    opened.workspace.submitSearch("room:north ledger");
    await gate.arrived(SEARCH);
    opened.workspace.submitSearch("room:south");
    same(opened.workspace.snapshot().search.check?.kind ?? null, "terms-only", "refused before sending");
    gate.releaseAnswers(SEARCH);
    const page = await settled(opened, "the answer in flight");
    same([page.status, seqs(opened)], ["done", [...posted].reverse()], "applied to its page");
    same(summaryOf(render(opened.workspace.snapshot().search)), "Mode <strong>Lexical</strong> (automatic) · 3 messages · in north", "with that page's labels");
    same(searches(world, "alice").map(sent), [want({ room: "north" })], "one search");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the order at an authority change (U18-02): the first notification of a purged or reduced authority already holds no hit, count or pending of the old search", async () => {
  const world = await openWorld();
  try {
    const { operator } = await billing(world);
    await world.say(operator, "own-room", "backfill of my own");
    const opened = await open(world, operator, operator.api, true);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "live"
      && (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "billing" && !entry.member), "live, billing listed as a room of others");
    const watch = () => {
      const authority = opened.workspace.snapshot().authority;
      const seen: string[] = [];
      const stop = opened.changes.subscribe(() => {
        const snapshot = opened.workspace.snapshot();
        if (snapshot.authority !== authority) seen.push(snapshot.search.page?.result === null ? "nothing of the old search" : "the old search's answer");
      });
      return () => { stop(); return seen; };
    };
    // A reduction: the switch goes off with a search of the account's own rooms on screen.
    opened.workspace.setOthersDirect(true);
    opened.workspace.submitSearch("backfill");
    same((await settled(opened, "the search of own rooms")).result?.total, 1n, "shown");
    const reduction = watch();
    opened.workspace.setOthersDirect(false);
    const reduced = reduction();
    same([reduced.length > 0, reduced.filter((entry) => entry !== "nothing of the old search")], [true, []], "the reduced authority's notifications: nothing of the old search");
    await settled(opened, "read again");
    // A purge: an administrator's search in a room of others on screen, then a rooms frame.
    opened.workspace.submitSearch("room:billing backfill");
    same((await settled(opened, "the administrator's search")).privileged, true, "privileged");
    const purge = watch();
    const identifies = opened.identifies.length;
    world.service.changeAccount("operator", "demote");
    await until(opened.changes, () => opened.identifies.length > identifies, "the frame asked for the identity");
    const purged = purge();
    same([purged.length > 0, purged.filter((entry) => entry !== "nothing of the old search")], [true, []], "the suspended authority's notifications: nothing of the old search");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a named room's not-found is a loss (rule 9.13.8, U18-03): a room that was listed reduces the epoch and asks for the identity; the refusal stays and nothing is asked again; a room never seen under the epoch does not reduce", async () => {
  const world = await openWorld();
  try {
    const { operator } = await billing(world);
    // No socket: the demotion is not announced; the search's not-found is the first read to learn it.
    const opened = await open(world, operator);
    await until(opened.changes, () => (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "billing" && !entry.member), "billing listed as a room of others");
    opened.workspace.submitSearch("room:billing backfill");
    same((await settled(opened, "the administrator's search")).status, "done", "readable");
    world.service.changeAccount("operator", "demote");
    const identifies = opened.identifies.length, authority = opened.workspace.snapshot().authority, count = searches(world, "operator").length;
    opened.workspace.submitSearch("room:billing backfill");
    const page = await settled(opened, "the search's not-found");
    same([page.notFound, opened.identifies.length > identifies, opened.workspace.snapshot().authority > authority], [true, true, true], "not-found: the epoch reduced, the identity asked for");
    await until(opened.changes, () => opened.workspace.snapshot().rooms.value !== null && !opened.workspace.snapshot().rooms.loading, "the list read again");
    same((opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "billing"), false, "billing is no longer listed");
    same([pageOf(opened)?.notFound, searches(world, "operator").length - count, opened.ends], [true, 1, []], "the refusal stays, nothing asked again, the workspace stays");
    // A room the page never read under this epoch: no reduction.
    const asked = opened.identifies.length, now = opened.workspace.snapshot().authority;
    opened.workspace.submitSearch("room:nowhere backfill");
    same((await settled(opened, "a room never seen")).notFound, true, "not-found");
    same([opened.identifies.length, opened.workspace.snapshot().authority, opened.ends], [asked, now, []], "no reduction, no identity read");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("stale capabilities are read again before a page request (U18-06), and the ranking keeps its mode", async () => {
  const served: SearchModes = { modes: [SearchMode.Lexical], directModes: [SearchMode.Lexical] };
  const world = await openWorldServing(served);
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "stale");
    await fill(world, "stale", "paged", SEARCH_PAGE_LIMIT + 5);
    const api = timed(world, alice);
    const opened = await open(world, alice, api);
    opened.workspace.submitSearch("paged");
    same([(await settled(opened, "the first page")).mode, pageOf(opened)!.fallback], [SearchMode.Lexical, SEMANTIC_NOT_CONFIGURED], "automatic: Lexical, Hybrid not listed");
    served.modes.push(SearchMode.Semantic, SearchMode.Hybrid);
    await world.page.advance(5 * MINUTE_MS + 1);
    const from = api.started.length;
    opened.workspace.searchPage(SEARCH_PAGE_LIMIT);
    const page = await settled(opened, "the next page");
    same(since(api, from, world.page.now()), [["capabilities", true], ["search", true]], "the stale capabilities read again before the page's request");
    same(opened.workspace.snapshot().search.capabilities?.modes, [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], "the modes offered now");
    same([page.status, page.mode, sent(searches(world, "alice").at(-1)!)], ["done", SearchMode.Lexical, want({ offset: SEARCH_PAGE_LIMIT })], "the page in its ranking's mode");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the marker of an opened hit belongs to the search (U18-01): cleared at a reduction, at a purge and with the workspace", async () => {
  const world = await openWorld();
  try {
    const { operator, room } = await billing(world);
    const own = await world.say(operator, "own-room", "backfill of my own");
    const opened = await open(world, operator, operator.api, true);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "live"
      && (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "billing" && !entry.member), "live, billing listed as a room of others");
    opened.workspace.setOthersDirect(true);
    opened.workspace.submitSearch("backfill");
    await settled(opened, "the search of own rooms");
    opened.workspace.openHit("own-room", own);
    same(opened.workspace.snapshot().search.opened, { room: "own-room", seq: own }, "opened");
    opened.workspace.setOthersDirect(false);
    same(opened.workspace.snapshot().search.opened, null, "cleared at the reduction");
    opened.workspace.submitSearch("room:billing backfill");
    await settled(opened, "the administrator's search");
    opened.workspace.openHit("billing", room[0]!);
    const identifies = opened.identifies.length;
    world.service.changeAccount("operator", "demote");
    await until(opened.changes, () => opened.identifies.length > identifies, "the frame purged");
    same(opened.workspace.snapshot().search.opened, null, "cleared at the purge");
    opened.workspace.openHit("own-room", own);
    same(opened.workspace.snapshot().search.opened, { room: "own-room", seq: own }, "opened again before the end");
    opened.workspace.dispose();
    same(opened.workspace.snapshot().search.opened, null, "none after the workspace ended");
  } finally { await world.close(); }
});

test("the foot of a candidate window (U18-08): an answer shaped as the contract says (total equal to rankingLimit) ends with the candidate window; a window not filled ends the list", () => {
  const all = new SearchCapabilities([SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid]);
  const hits = Array.from({ length: SEARCH_PAGE_LIMIT }, (_, index) => hitOf(2_000 - index, "windowed words"));
  const full = render(snapshot(pageWith(new SearchResult(hits, SearchMode.Semantic, "CandidateWindow", 1_000n, 1_000, 0n), { offset: 1_000 - SEARCH_PAGE_LIMIT, automatic: false }),
    spec("mode:semantic windowed"), all));
  same([summaryOf(full), /data-search-where="">(.*?)<\/span>/.exec(full)?.[1]], ["Mode <strong>Semantic</strong> (chosen) · 1,000 messages in the candidate window of 1,000 · in your rooms",
    "End of the candidate window · 981–1,000"], "the window's end at its boundary");
  assert.ok(!full.includes("Next page"), "no page beyond the window");
  const partial = render(snapshot(pageWith(new SearchResult(hits.slice(0, 5), SearchMode.Hybrid, "CandidateWindow", 25n, 2_000, 0n), { offset: SEARCH_PAGE_LIMIT }), spec("windowed"), all));
  same(/data-search-where="">(.*?)<\/span>/.exec(partial)?.[1], "End of list · 25 messages", "a window not filled: the end of the list");
});

test("an answer is written only into the page it was asked for, never into the page on screen: Search alone, its answers delivered when the case wants, whatever is current", async () => {
  const lexical = new SearchCapabilities([SearchMode.Lexical], [SearchMode.Lexical]);
  const asked: Array<{ query: string; answer(result: SearchResult): void }> = [];
  const arrivals = new Set<() => void>();
  const notices = new Set<() => void>();
  const deps: SearchDeps = {
    now: () => NOW,
    authority: () => ({ signal: new AbortController().signal, current: () => true, seen: () => undefined }),
    // Heedless: an answer is delivered also after its page was replaced (the workspace's `request` would make it `Aborted`).
    request: (name, request) => name === "capabilities" ? Promise.resolve(lexical) as never : new Promise((resolve) => {
      asked.push({ query: (request as SearchRequest).query, answer: resolve as (result: SearchResult) => void });
      for (const arrival of [...arrivals]) arrival();
    }),
    pause: async () => undefined, privileged: () => false, confirming: () => false, scopeRooms: () => null, account: () => "alice",
    refused: () => false, retryAt: () => null, lost: () => undefined,
    changed: () => { for (const notice of [...notices]) notice(); },
  };
  const search = new Search(deps);
  const changes = { subscribe(listener: () => void) { notices.add(listener); return () => { notices.delete(listener); }; } };
  const arrived = (count: number) => asked.length >= count ? Promise.resolve() : new Promise<void>((resolve) => {
    const check = () => { if (asked.length >= count) { arrivals.delete(check); resolve(); } };
    arrivals.add(check);
  });
  const shown = () => (search.snapshot().page?.result?.hits ?? []).map((hit) => hit.message.seq);
  const violations: string[] = [];
  const stop = changes.subscribe(() => { if (shown().includes(1)) violations.push("the first search's answer on screen"); });
  search.submit("first");
  await arrived(1);
  search.submit("second");
  await arrived(2);
  const result = (seq: number) => new SearchResult([hitOf(seq, "first second")], SearchMode.Lexical, "ExactMatches", 1n, undefined, 0n);
  asked[0]!.answer(result(1));
  asked[1]!.answer(result(2));
  await until(changes, () => search.snapshot().page?.status === "done", "the second search answered");
  stop();
  same([asked.map((entry) => entry.query), shown(), violations], [["first", "second"], [2], []], "the page on screen shows its own answer only");
  same(search.snapshot().page?.spec.query, "second", "the page on screen is the second search's");
});

test("one classification of privileged (U18-PURGE-MEMBERSHIP): a search of a member room whose membership went before the rooms frame is purged at the frame by the membership now; nothing is read until the role is confirmed", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator"), alice = world.signIn("alice");
    await world.join(operator, "north");
    await world.join(alice, "north");
    await world.say(alice, "north", "ledger of the north");
    const opened = await open(world, operator, operator.api, true);
    const listed = (member: boolean) => (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "north" && entry.member === member);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "live" && listed(true), "live, north a member room");
    opened.workspace.submitSearch("room:north ledger");
    same([(await settled(opened, "the search of a member room")).status, seqs(opened).length], ["done", 1], "shown");
    same(await opened.workspace.leave("north"), { kind: "done" }, "left");
    // Retention removes the account's last record of the room. The socket did not outlive the service's month: the page
    // connects again (its back-off on its own clock) and reads everything, the list showing north as a room of others.
    await world.scheduler.advance(31 * DAY_MS);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "reconnecting", "the socket lost");
    await world.page.advance(LIVE_TIMING.firstRetryMs);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "live" && listed(false) && !opened.workspace.snapshot().rooms.loading, "live again, north listed as a room of others");
    const identifies = opened.identifies.length, count = searches(world, "operator").length;
    world.service.changeAccount("operator", "demote");
    await until(opened.changes, () => opened.identifies.length > identifies, "the frame asked for the identity");
    // The identity read is held (the case never answers it): the role is unconfirmed.
    const page = pageOf(opened)!;
    same([page.status, page.result, page.privileged], ["loading", null, true], "purged at the frame: no hit, count or pending");
    same(searches(world, "operator").length, count, "nothing read while the role awaits its confirmation");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("an authority transition is published once, at its end (U18-LOSS-ORDER): a room that left the list and a replaced credential: no notification holds the old search's answer with the new state", async () => {
  const world = await openWorld();
  try {
    const { operator, room } = await billing(world);
    // Without a socket: the demotion is not announced; the list read again finds billing gone (a loss).
    const opened = await open(world, operator);
    await until(opened.changes, () => (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "billing" && !entry.member), "billing listed as a room of others");
    opened.workspace.submitSearch("room:billing backfill");
    same((await settled(opened, "the administrator's search")).result?.total, BigInt(room.length), "shown");
    const losses = () => opened.workspace.snapshot().participation.losses.get("billing") ?? 0;
    const before = losses();
    const lost: string[] = [];
    const stopLost = opened.changes.subscribe(() => { if (losses() > before && (pageOf(opened)?.result ?? null) !== null) lost.push("the old answer with the loss"); });
    world.service.changeAccount("operator", "demote");
    opened.workspace.retryRooms();
    await until(opened.changes, () => losses() > before, "billing lost");
    stopLost();
    same(lost, [], "the loss: no notification with the old answer");
    opened.workspace.dispose();
    // A replaced credential of the same account, with a socket (its stop is told).
    const alice = world.signIn("alice");
    const connected = await open(world, alice, alice.api, true);
    await until(connected.changes, () => connected.workspace.snapshot().live.kind === "live", "live");
    connected.workspace.submitSearch("room:billing backfill");
    const searched = await settled(connected, "alice's search");
    same([searched.status, (searched.result?.hits.length ?? 0) > 0], ["done", true], "shown");
    const fresh = await world.signIn("alice").api.call("whoami", null, undefined, new AbortController().signal);
    assert.ok(fresh.tokenId !== connected.workspace.snapshot().identity.tokenId, "another credential");
    const replaced: string[] = [];
    let told = 0;
    const stopReplaced = connected.changes.subscribe(() => {
      const snapshot = connected.workspace.snapshot();
      if (snapshot.identity !== fresh) return;
      told++;
      if ((snapshot.search.page?.result ?? null) !== null) replaced.push("the old answer with the new credential");
    });
    connected.workspace.replaceCredential(fresh);
    stopReplaced();
    same([told > 0, replaced], [true, []], "the replaced credential: no notification with the old answer");
    connected.workspace.dispose();
  } finally { await world.close(); }
});

test("a named search that was answered has read its room (U18-SEARCH-ROOM-SEEN): after a reduction it is the only read of the room; a fresh list without the room, or a later not-found, is a loss and the hits go", async () => {
  for (const ending of ["a fresh list", "a not-found"] as const) {
    const world = await openWorld();
    const gate = new Gate();
    try {
      const { operator, room } = await billing(world);
      const opened = await open(world, operator, new Api(browserFetch(operator.cookie, world.bridge.origin, gate.before, gate.after), world.bridge.origin));
      await until(opened.changes, () => (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "billing" && !entry.member), "billing listed as a room of others");
      // A reduction whose list read waits: the named search is the only read of billing under the new epoch.
      gate.hold(ROOMS);
      opened.workspace.reduceReads();
      await gate.arrived(ROOMS);
      opened.workspace.submitSearch("room:billing backfill");
      same([(await settled(opened, `${ending}: the named search`)).status, seqs(opened).sort()], ["done", [...room].sort()], `${ending}: answered`);
      world.service.changeAccount("operator", "demote");
      const identifies = opened.identifies.length, authority = opened.workspace.snapshot().authority;
      if (ending === "a fresh list") {
        gate.release(ROOMS);
        await until(opened.changes, () => opened.workspace.snapshot().rooms.value !== null && !opened.workspace.snapshot().rooms.loading, "a fresh list");
        same([opened.workspace.snapshot().authority > authority, opened.identifies.length > identifies, pageOf(opened)?.result ?? null], [true, true, null],
          "a fresh list without billing: a loss; the epoch reduced, the identity asked for, the hits gone");
      } else {
        opened.workspace.submitSearch("room:billing backfill");
        const page = await settled(opened, "the not-found");
        same([page.notFound, opened.workspace.snapshot().authority > authority, opened.identifies.length > identifies], [true, true, true], "a not-found: a loss; the epoch reduced, the identity asked for");
      }
      opened.workspace.dispose();
    } finally { gate.release(ROOMS); await world.close(); }
  }
});

test("a refused submission changes nothing but the refusal (U18-REFUSED-SUBMISSION): explicit Hybrid with hits, then kind Direct where direct messages have no Hybrid; also when the capabilities are read first", async () => {
  const served: SearchModes = { modes: [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], directModes: [SearchMode.Lexical] };
  const world = await openWorldServing(served);
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "kinds");
    await fill(world, "kinds", "ledger", 3);
    const opened = await open(world, alice);
    opened.workspace.submitSearch("mode:hybrid ledger");
    const shown = await settled(opened, "explicit Hybrid");
    const hitsShown = seqs(opened), count = searches(world, "alice").length;
    same([shown.status, hitsShown.length], ["done", 3], "hits shown");
    const kept = (what: string) => same([pageOf(opened)?.spec, pageOf(opened)?.status, seqs(opened), searches(world, "alice").length], [shown.spec, "done", hitsShown, count], what);
    opened.workspace.submitSearch("mode:hybrid kind:direct ledger");
    same(opened.workspace.snapshot().search.check, { kind: "mode-not-offered", mode: SearchMode.Hybrid }, "refused: Hybrid is not offered for direct messages");
    kept("the page on screen stays");
    // Stale capabilities: read first, then the refusal; the page stays meanwhile and after.
    opened.workspace.submitSearch(" ");
    same(opened.workspace.snapshot().search.check?.kind ?? null, "blank", "another refusal");
    await world.page.advance(5 * MINUTE_MS + 1);
    const reads = capabilityReads(world, "alice");
    opened.workspace.submitSearch("mode:hybrid kind:direct ledger");
    kept("the page stays while the capabilities are read");
    await until(opened.changes, () => opened.workspace.snapshot().search.check?.kind === "mode-not-offered", "the refusal after the capabilities");
    same(capabilityReads(world, "alice"), reads + 1, "the capabilities read again");
    kept("the page on screen stays");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a ranking keeps its mode on every page request (U18-PREVIOUS-MODE): Previous to the first page of an automatic Hybrid ranking and its Retry stay Hybrid after an unavailable", async () => {
  const world = await openWorldServing(ALL());
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "previous");
    await fill(world, "previous", "paged", SEARCH_PAGE_LIMIT + 5);
    const opened = await open(world, alice);
    opened.workspace.submitSearch("paged");
    same((await settled(opened, "the first page")).mode, SearchMode.Hybrid, "automatic: Hybrid");
    opened.workspace.searchPage(SEARCH_PAGE_LIMIT);
    same((await settled(opened, "the second page")).status, "done", "the second page");
    failSearches(world, "alice", 2, unavailable(CHANGING));
    opened.workspace.searchPage(0);
    await until(opened.changes, () => pageOf(opened)?.waiting === CHANGING, "Previous waits");
    await world.page.advance(RETRY_AFTER_MS);
    const failed = await settled(opened, "Previous retried");
    same([failed.status, failed.mode, failed.fallback], ["failed", SearchMode.Hybrid, null], "retried in the ranking's mode; failed again");
    await world.page.advance(RETRY_AFTER_MS);
    opened.workspace.retrySearch();
    const retried = await settled(opened, "Retry");
    same([retried.status, retried.mode, retried.fallback], ["done", SearchMode.Hybrid, null], "Retry in the ranking's mode");
    same(searches(world, "alice").map((request) => [request.mode, request.offset]),
      [[SearchMode.Hybrid, 0], [SearchMode.Hybrid, SEARCH_PAGE_LIMIT], [SearchMode.Hybrid, 0], [SearchMode.Hybrid, 0], [SearchMode.Hybrid, 0]], "every request of the ranking in Hybrid");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("the foot says where the result ended (U18-WINDOW-FOOT): window 1,000, total 981, offset 980: the end of the list, not of the candidate window", () => {
  const all = new SearchCapabilities([SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid]);
  const short = render(snapshot(pageWith(new SearchResult([hitOf(19, "windowed words")], SearchMode.Semantic, "CandidateWindow", 981n, 1_000, 0n), { offset: 980, automatic: false }),
    spec("mode:semantic windowed"), all));
  same(/data-search-where="">(.*?)<\/span>/.exec(short)?.[1], "End of list · 981 messages", "the result ended at 981, before the window");
  assert.ok(!short.includes("Next page"), "no next page");
});
