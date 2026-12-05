/**
 * The search view (U18; design 9.8; the mockup of the search unification, page 11) in Chromium against the in-memory
 * service: one field with the query string (search text and the terms room:, sender:, kind:, archived:, mode:), the
 * shortcut row that edits it, a refusal shown without a request, a search from the masthead and from a room, the
 * fallback notice of a service without an embedding endpoint, paging up to the ranking window, an `unavailable` on a later page retried in its mode after its
 * wait with nothing sent before the deadline by any trigger, a jump to a message and to one retention removed, N40 with
 * the page-wide switch on, and the taking back of an administrator's search in a room of others (a demotion, sign-out, an
 * answer that comes after the demotion). What was sent is read from the service's log; messages are found by their
 * sequence; no failure prints a message's text, a query or a cookie.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import type { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { openWorld, openWorldServing, type World } from "./harness.ts";
import { audit, holding, main, message, redacted, same, scene, shows, text, until } from "./scenes.ts";
import { composer } from "./participants.ts";

let world: World;
/** What a service with an embedding endpoint serves: Lexical, Semantic and Hybrid for both kinds. */
const EVERY_MODE = { modes: [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], directModes: [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid] };
/** A world whose service has an embedding endpoint. */
let semantic: World;
before(async () => {
  world = await openWorld();
  semantic = await openWorldServing(EVERY_MODE);
});
after(async () => { await world.close(); await semantic.close(); });

const PAGE_LIMIT = 20;
const RETRY_AFTER_MS = 5_000;
const DAY_MS = 86_400_000;
const FALLBACK = "Hybrid search is not available on this server: semantic retrieval is not configured; lexical-only capability; showing lexical results";
const NO_SEMANTIC = "Semantic search is not configured on this server. Lexical search finds messages by their words.";
const ADMINISTRATOR = "Searching as administrator in one room of which you are not a member. Direct messages between others are not included.";
const GONE = "This message is no longer available: retention removed it after your search. The room is open at its newest messages.";

const mastField = (page: Page) => page.getByRole("searchbox", { name: "Search messages in all your rooms" });
const field = (page: Page) => page.getByRole("searchbox", { name: "Search text" });
const hits = (page: Page) => page.locator("li[data-hit]");
const hit = (page: Page, room: string, seq: number) => page.locator(`li[data-hit="${room}#${seq}"]`);
const row = (page: Page) => page.getByRole("group", { name: "Filter shortcuts" });
const scopeButton = (page: Page, name: string) => row(page).getByRole("button", { name, exact: true });
const inserter = (page: Page, name: string) => row(page).getByRole("button", { name: `Add ${name} filter`, exact: true });
const syntaxButton = (page: Page) => row(page).getByRole("button", { name: "Query syntax", exact: true });
const syntax = (page: Page) => page.getByRole("dialog", { name: "Query syntax" });
const refusal = (page: Page, kind: string) => page.locator(`[data-search-check="${kind}"]`);
const notice = (page: Page, kind: string) => page.locator(`[data-search-notice="${kind}"]`);
const where = (page: Page) => page.locator("[data-search-where]");
const roomMenuButton = (page: Page) => page.getByRole("button", { name: "Room menu" });
const roomMenu = (page: Page) => page.getByRole("menu", { name: "Room" });
const SWITCH = "Show direct messages of others";

/** Every search the service received from `account`: the whole request but the query, which is never compared here. */
function received(on: World, account: string): Array<{ mode: SearchMode; room: string | null; direct: boolean | null; sender: string | null; includeArchived: boolean; othersDirect: boolean; offset: number; limit: number }> {
  return on.service.log.filter((call) => call.operation === "search" && call.account === account).map((call) => {
    const request = call.request as SearchRequest;
    return { mode: request.mode, room: request.room ?? null, direct: request.direct ?? null, sender: request.sender ?? null, includeArchived: request.includeArchived,
      othersDirect: request.othersDirect, offset: request.offset, limit: request.limit };
  });
}
const asked = (over: Partial<ReturnType<typeof received>[number]>) => ({ mode: SearchMode.Lexical, room: null, direct: null, sender: null, includeArchived: false, othersDirect: false, offset: 0, limit: PAGE_LIMIT, ...over });
/** The searches the service received from `account` since `from` (a count taken just before the person's act): exactly `expected`. */
function sentSince(on: World, account: string, from: number, expected: ReadonlyArray<ReturnType<typeof asked>>, what: string): void {
  same(received(on, account).slice(from), expected, what);
}

/** The query of the last search the service received from `account` is `text` (the query itself is never printed). */
const lastQueryIs = (on: World, account: string, text: string): boolean =>
  (on.service.log.filter((call) => call.operation === "search" && call.account === account).at(-1)?.request as SearchRequest | undefined)?.query === text;
const noOverflow = (page: Page): Promise<boolean> => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth);
/** Whether what `locator` names lies inside the viewport, from its left edge to its right one. */
const inside = (locator: ReturnType<typeof field>): Promise<boolean> =>
  locator.evaluate((element) => { const box = element.getBoundingClientRect(); return box.width > 0 && box.left >= 0 && box.right <= innerWidth; });

/** The sequences of the hits shown, in the answer's order. */
async function shownHits(page: Page): Promise<string[]> {
  return hits(page).evaluateAll((items) => items.map((item) => item.getAttribute("data-hit") ?? ""));
}
/** Replaces what `field` holds by `query` (no request may follow) and presses Enter. */
async function search(page: Page, into: ReturnType<typeof field>, query: string): Promise<void> {
  await redacted(() => into.fill(query), "type the query");
  await redacted(() => into.press("Enter"), "press Enter");
}
/** Types `text` at the caret of the search page's field, as the person does after a room's menu left its term there,
 * and presses Enter. The page gives the field the focus with the render that shows it: the keys wait for that render. */
async function typeOn(page: Page, text: string): Promise<void> {
  await field(page).waitFor();
  await redacted(() => page.keyboard.type(text), "type at the caret");
  await redacted(() => page.keyboard.press("Enter"), "press Enter");
}
/** The page's field as the person has it: its draft, its selection and whether it has the focus. */
async function fieldState(page: Page): Promise<{ draft: string; start: number | null; end: number | null; focused: boolean }> {
  return field(page).evaluate((element) => {
    const input = element as HTMLInputElement;
    return { draft: input.value, start: input.selectionStart, end: input.selectionEnd, focused: document.activeElement === input };
  });
}
/** A draft with the caret at its end, in the focused field. */
const caretAfter = (draft: string) => ({ draft, start: draft.length, end: draft.length, focused: true });
/** Every search request the page issues from now on, by its method (none may be issued for a refused query). */
function issued(page: Page): string[] {
  const requests: string[] = [];
  page.on("request", (request) => { if (request.url().endsWith("/api/v1/search")) requests.push(request.method()); });
  return requests;
}
/** Waits until the search shows its answer (hits, no messages, a failure) after the summary or the state changed. */
async function answered(page: Page): Promise<void> {
  await until(page, () => document.querySelector("[data-search-summary], [data-search-failed], [data-search-check]") !== null
    && document.querySelector(".hit-sk") === null, "the search answered");
}

test("9a, 9c, 9k, the kind: term: from the masthead, Enter searches every room of the account, typing sends nothing; room, sender, time and the excerpt with the query marked; kind:room, kind:direct, no kind: term", async () => {
  await world.join("alice", "deploy-sync");
  await world.join("bob", "deploy-sync");
  await world.join("alice", "api-schema");
  const plain = await world.say("alice", "deploy-sync", "Schema migration 0042 is merged");
  const direct = await world.say("bob", "deploy-sync", "the migration plan, for you", ["alice/human"]);
  const other = await world.say("alice", "api-schema", "The migration plan for the public contract");
  await scene(world, "alice", "#/search", async ({ page }) => {
    const start = received(world, "alice").length;
    await shows(main(page), "Search runs when you press Enter, never while you type.", "9a before a query");
    await redacted(() => mastField(page).pressSequentially("migration"), "type into the masthead");
    same(received(world, "alice").length, start, "typing sent nothing");
    await redacted(() => mastField(page).press("Enter"), "press Enter");
    await answered(page);
    sentSince(world, "alice", start, [asked({})], "the first search: every room of the account, automatic as Lexical, othersDirect false");
    same(await page.evaluate(() => location.hash), "#/search", "the search page");
    same(await shownHits(page), [`api-schema#${other}`, `deploy-sync#${direct}`, `deploy-sync#${plain}`], "9c: hits across the rooms, in the answer's order");
    const head = hit(page, "deploy-sync", direct).locator(".hit-head");
    same([await head.locator(".chip").allInnerTexts(), await head.locator(".h-handle").innerText(), await head.locator(".hit-meta time").count()],
      [["#deploy-sync", "person", "direct → you"], "bob/human", 1], "9c: room, sender, its kind, direct to you, time");
    assert.ok((await head.locator(".hit-meta").innerText()).endsWith(`· #${direct}`), "9c: the sequence");
    same(await hit(page, "deploy-sync", plain).locator(".hit-excerpt mark").allInnerTexts(), ["migration"], "the query's word marked in the excerpt");
    same(await text(page.locator("[data-search-summary]")), "Mode Lexical (automatic) · 3 messages · in 2 rooms", "the summary");
    assert.ok(await field(page).inputValue() === "migration", "the page's field holds the query");
    for (const [typed, expected, shownSeqs] of [["kind:room migration", false, [`api-schema#${other}`, `deploy-sync#${plain}`]], ["migration KIND:direct", true, [`deploy-sync#${direct}`]],
      ["migration", null, [`api-schema#${other}`, `deploy-sync#${direct}`, `deploy-sync#${plain}`]]] as const) {
      const count = received(world, "alice").length;
      await search(page, field(page), typed);
      await until(page, (want) => JSON.stringify([...document.querySelectorAll("li[data-hit]")].map((item) => item.getAttribute("data-hit"))) === want, `the hits of direct ${String(expected)}`, JSON.stringify(shownSeqs));
      sentSince(world, "alice", count, [asked({ direct: expected })], `one search, direct ${String(expected)}`);
      same([(await fieldState(page)).draft === typed, await hit(page, "deploy-sync", expected === true ? direct : plain).locator(".hit-excerpt mark").allInnerTexts()], [true, ["migration"]],
        `direct ${String(expected)}: the field keeps the string as typed; the word of the search text is marked, no term`);
    }
    same(await page.getByRole("group", { name: "Kind of message" }).count() + await page.getByRole("group", { name: "Search mode" }).count() + await page.getByRole("textbox", { name: "Sender account" }).count()
      + await page.getByRole("checkbox", { name: "Include archived rooms" }).count(), 0, "no control of kind, mode, sender or archived rooms beside the field");
    await audit(page, "with results on screen");
  });
});

test("9b, 9d, choice 10: Search this room opens the page with the room's term as the draft and the caret after it; a scope button after a search submits the draft as it then stands, an inserter never does; no results, whose buttons edit the draft's term and search again", async () => {
  await world.join("alice", "scoped");
  await world.join("alice", "elsewhere");
  const here = await world.say("alice", "scoped", "rollout window tonight");
  const there = await world.say("alice", "elsewhere", "rollout window tomorrow");
  await scene(world, "alice", "#/room/scoped", async ({ page }) => {
    const start = received(world, "alice").length;
    const scopes = async () => [await scopeButton(page, "This room: scoped").getAttribute("aria-pressed"), await scopeButton(page, "All my rooms").getAttribute("aria-pressed")];
    await message(page, here).waitFor();
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitem", { name: "Search this room" }).click();
    await field(page).waitFor();
    same(await fieldState(page), caretAfter("room:scoped "), "9b: the draft is the room's term, the caret after it");
    same(await scopes(), ["true", "false"], "9b: This room is pressed by what the draft holds");
    await typeOn(page, "rollout");
    await answered(page);
    same(await shownHits(page), [`scoped#${here}`], "the room's hit only");
    same(await text(page.locator("[data-search-summary]")), "Mode Lexical (automatic) · 1 message · in scoped", "in the room");
    sentSince(world, "alice", start, [asked({ room: "scoped" })], "the room only");
    same((await fieldState(page)).draft, "room:scoped rollout", "the field keeps the string as typed");
    const scoped = received(world, "alice").length;
    await scopeButton(page, "All my rooms").click();
    await until(page, () => document.querySelectorAll("li[data-hit]").length === 2, "every room searched again");
    sentSince(world, "alice", scoped, [asked({})], "a scope button after a search: the draft as it then stands, every room");
    same([(await fieldState(page)).draft, await scopes()], ["rollout", ["false", "true"]], "the room: term is gone from the draft; All my rooms pressed");
    same(await shownHits(page), [`elsewhere#${there}`, `scoped#${here}`], "both hits");
    const back = received(world, "alice").length;
    await scopeButton(page, "This room: scoped").click();
    await until(page, () => document.querySelectorAll("li[data-hit]").length === 1, "the room searched again");
    sentSince(world, "alice", back, [asked({ room: "scoped" })], "This room after a search: the draft with its term, the room");
    same([(await fieldState(page)).draft, await scopes()], ["room:scoped rollout", ["true", "false"]], "the room: term is back, put first; This room pressed");
    const edited = received(world, "alice").length;
    await inserter(page, "sender").click();
    same(await fieldState(page), caretAfter("room:scoped rollout sender:"), "an inserter: the field in the draft, the caret after it");
    sentSince(world, "alice", edited, [], "an inserter only edits, also after a search");
    same(await shownHits(page), [`scoped#${here}`], "the page on screen is the search's, not the draft's");
    const absent = received(world, "alice").length;
    await search(page, field(page), "room:scoped absent-word");
    await page.locator("[data-search-empty]").waitFor();
    sentSince(world, "alice", absent, [asked({ room: "scoped" })], "one search of the room");
    await shows(main(page), "No messages match.", "9d");
    await shows(main(page), "Messages of archived rooms are not searched.", "9d's sentence");
    // The draft is changed and not submitted: a result's button edits the draft's term and submits the draft, not the
    // page's search (ruling 12).
    await redacted(() => field(page).fill("room:elsewhere kind:direct other-absent"), "change the draft");
    const archived = received(world, "alice").length;
    await page.locator("[data-search-empty]").getByRole("button", { name: "Include archived rooms" }).click();
    await until(page, () => document.querySelector("[data-search-empty]")?.textContent?.includes("Messages of archived rooms are not searched.") === false, "searched again with archived rooms");
    sentSince(world, "alice", archived, [asked({ room: "elsewhere", direct: true, includeArchived: true })], "the draft's room and kind, with includeArchived: the draft was submitted, not the page's search");
    same([(await fieldState(page)).draft, lastQueryIs(world, "alice", "other-absent")], ["archived:true room:elsewhere kind:direct other-absent", true], "Include archived rooms put its term into the draft; the draft's text was searched");
    await redacted(() => field(page).fill("archived:true room:elsewhere sender:alice third-absent"), "change the draft again");
    const everywhere = received(world, "alice").length;
    await page.locator("[data-search-empty]").getByRole("button", { name: "Search all my rooms" }).click();
    await until(page, () => document.querySelector("[data-search-empty]")?.textContent?.includes("in your rooms") === true, "searched again in every room");
    sentSince(world, "alice", everywhere, [asked({ sender: "alice", includeArchived: true })], "every room, with the draft's sender and archived rooms: the draft was submitted");
    same([(await fieldState(page)).draft, lastQueryIs(world, "alice", "third-absent"), await scopes()], ["archived:true sender:alice third-absent", true, ["false", "true"]],
      "Search all my rooms took the room: term out of the draft; the draft's text was searched");
  });
});

test("9e, 9j: against a service without an embedding endpoint, automatic falls back to Lexical with the notice; mode:semantic and mode:hybrid are refused without a request; mode:lexical says semantic search is not configured", async () => {
  await world.join("alice", "fallback");
  await world.say("alice", "fallback", "fallback words");
  await scene(world, "alice", "#/search", async ({ page }) => {
    const start = received(world, "alice").length;
    const requests = issued(page);
    await search(page, field(page), "fallback");
    await answered(page);
    sentSince(world, "alice", start, [asked({})], "automatic: Lexical");
    same(await text(notice(page, "fallback")), FALLBACK, "9e: the fallback notice");
    same(await notice(page, "no-semantic").count(), 0, "one notice");
    const count = received(world, "alice").length, before = requests.length;
    for (const [mode, words] of [["semantic", "Semantic search is not offered by this server."], ["hybrid", "Hybrid search is not offered by this server."]] as const) {
      await search(page, field(page), `mode:${mode} fallback`);
      await shows(refusal(page, "mode-not-offered"), words, `mode:${mode} is refused, in words`);
    }
    same([received(world, "alice").length, requests.length], [count, before], "a mode the server does not offer is never asked for");
    same([await text(notice(page, "fallback")), await hits(page).count()], [FALLBACK, 1], "the page on screen stays");
    await search(page, field(page), "mode:lexical fallback");
    await notice(page, "no-semantic").waitFor();
    sentSince(world, "alice", count, [asked({})], "Lexical chosen: one search");
    same(await text(notice(page, "no-semantic")), NO_SEMANTIC, "9j");
    same(await notice(page, "fallback").count(), 0, "no fallback: the mode was chosen");
    assert.ok((await text(page.locator("[data-search-summary]"))).startsWith("Mode Lexical (chosen) · 1 message · in "), "chosen");
    sentSince(world, "alice", start, [asked({}), asked({})], "both searches Lexical, nothing else");
  });
});

test("paging up to the ranking window: Semantic pages of 20 in their mode until the end of the candidate window of 1,000, an answer shaped as the contract says (total equal to rankingLimit)", async () => {
  await semantic.join("alice", "windowed");
  const agent = await semantic.agent("bob", "filler", "windowed");
  // Exactly the window: the in-memory service counts every match as its total, which the contract bounds by rankingLimit.
  for (let index = 0; index < 1_000; index++) await agent.post(`windowed line ${index}`);
  await scene(semantic, "alice", "#/search", async ({ page }) => {
    const start = received(semantic, "alice").length;
    await search(page, field(page), "mode:semantic windowed");
    await answered(page);
    sentSince(semantic, "alice", start, [asked({ mode: SearchMode.Semantic })], "the first page");
    same(await text(page.locator("[data-search-summary]")), "Mode Semantic (chosen) · 1,000 messages in the candidate window of 1,000 · in 1 room", "the count by its scope (R42)");
    for (let offset = PAGE_LIMIT; offset < 1_000; offset += PAGE_LIMIT) {
      const before = received(semantic, "alice").length;
      await page.getByRole("navigation", { name: "Pages of results" }).getByRole("button", { name: "Next page" }).click();
      await until(page, (first) => document.querySelector("ol.hits")?.getAttribute("start") === first && document.querySelector(".hit-sk") === null, `the page at ${offset}`, String(offset + 1));
      sentSince(semantic, "alice", before, [asked({ mode: SearchMode.Semantic, offset })], `the page at ${offset}`);
    }
    same(await text(where(page)), "End of the candidate window · 981–1,000", "the end of the window");
    same(await page.getByRole("button", { name: "Next page" }).count(), 0, "no page beyond the window");
    const sent = received(semantic, "alice").slice(start);
    same(sent, Array.from({ length: 1_000 / PAGE_LIMIT }, (_, index) => asked({ mode: SearchMode.Semantic, offset: index * PAGE_LIMIT })), "every page in Semantic, inside the window");
  });
});

test("an unavailable with its wait on a later page is retried in the same mode; while the route waits, Previous page, Enter with another mode and a scope button send nothing; the newest is sent once at the deadline", async () => {
  // A world of its own: Semantic and Hybrid count every embedded message in scope, so in the shared `semantic` this search
  // of all of alice's rooms would count the 1,000 messages of the window case's room too.
  const semantic = await openWorldServing(EVERY_MODE);
  await semantic.join("alice", "retried");
  const agent = await semantic.agent("bob", "retrier", "retried");
  for (let index = 0; index < PAGE_LIMIT + 5; index++) await agent.post(`retried line ${index}`);
  const refuse = (count: number) => {
    let left = count;
    semantic.service.fault = (operation, account) => {
      if (operation !== "search" || account !== "alice" || left === 0) return null;
      left--;
      return new BlabberFailure("unavailable", "invented: what you may see is changing", 503, RETRY_AFTER_MS, null);
    };
  };
  try {
    await scene(semantic, "alice", "#/search", async ({ page }) => {
      const requests = issued(page);
      const start = received(semantic, "alice").length;
      await search(page, field(page), "retried");
      await answered(page);
      sentSince(semantic, "alice", start, [asked({ mode: SearchMode.Hybrid })], "automatic: Hybrid");
      same(await text(page.locator("[data-search-summary]")), "Mode Hybrid (automatic) · 25 messages in the candidate window of 2,000 · in 1 room", "automatic: Hybrid");
      refuse(1);
      const next = received(semantic, "alice").length;
      await page.getByRole("button", { name: "Next page" }).click();
      const waiting = page.locator("[data-search-wait]");
      await shows(waiting, "invented: what you may see is changing. Searching again in 5 s.", "the server's message and the wait");
      const count = requests.length;
      await semantic.advance(RETRY_AFTER_MS - 1_000);
      same(requests.length, count, "nothing before the deadline");
      await semantic.advance(1_000);
      await until(page, () => document.querySelector("ol.hits")?.getAttribute("start") === "21", "the later page, retried");
      sentSince(semantic, "alice", next, [asked({ mode: SearchMode.Hybrid, offset: PAGE_LIMIT }), asked({ mode: SearchMode.Hybrid, offset: PAGE_LIMIT })], "refused, then retried once, in Hybrid");
      same(await text(where(page)), "End of list · 25 messages", "the last page");
      const previous = received(semantic, "alice").length;
      await page.getByRole("button", { name: "Previous page" }).click();
      await until(page, () => document.querySelector("ol.hits")?.getAttribute("start") === "1", "the first page again");
      sentSince(semantic, "alice", previous, [asked({ mode: SearchMode.Hybrid })], "the first page, in Hybrid");
      // The pause again; every trigger meanwhile waits for its deadline.
      refuse(1);
      const paused = received(semantic, "alice").length;
      await page.getByRole("button", { name: "Next page" }).click();
      await waiting.waitFor();
      sentSince(semantic, "alice", paused, [asked({ mode: SearchMode.Hybrid, offset: PAGE_LIMIT })], "the refused later page");
      const before = requests.length;
      const log = received(semantic, "alice").length;
      await page.getByRole("button", { name: "Previous page" }).click();
      await search(page, field(page), "mode:lexical retried");
      await scopeButton(page, "All my rooms").click();
      await semantic.advance(RETRY_AFTER_MS - 1_000);
      same(requests.length, before, "no search request before the deadline: Previous page, Enter with another mode, a scope button");
      await semantic.advance(1_000);
      await until(page, () => document.querySelector("[data-search-summary]")?.textContent?.includes("(chosen)") === true && document.querySelector(".hit-sk") === null, "the newest search answered");
      same(requests.length, before + 1, "one request at the deadline");
      sentSince(semantic, "alice", log, [asked({ mode: SearchMode.Lexical })], "the newest: Lexical, the first page");
      await audit(page, "after the retries");
    });
  } finally { await semantic.close(); }
});

test("9g, N16: a hit opens the room at the message; one that retention removed says so, and Back to results returns to the results", async () => {
  await world.join("alice", "incident-review");
  const kept = await world.say("alice", "incident-review", "root cause: the queue migration");
  await scene(world, "alice", "#/search", async ({ page }) => {
    const start = received(world, "alice").length;
    await search(page, field(page), "queue");
    await answered(page);
    sentSince(world, "alice", start, [asked({})], "one search");
    await hit(page, "incident-review", kept).locator("a").click();
    await until(page, (seq) => location.hash === `#/room/incident-review/m/${seq}`, "the room at the message", kept);
    await shows(message(page, kept), "Linked message", "the message, linked");
    await page.goBack();
    await hit(page, "incident-review", kept).waitFor();
    // Retention removes the message (the service alone moves past it; the page's socket is down meanwhile).
    world.liveDown = true;
    world.service.live.closeSockets("alice", 1013);
    await world.scheduler.advance(31 * DAY_MS);
    await hit(page, "incident-review", kept).locator("a").click();
    const gone = page.locator("[data-gone-hit]");
    await gone.waitFor();
    same(await text(gone), `${GONE} Back to results`, "9g: the words and Back to results");
    await gone.getByRole("link", { name: "Back to results" }).click();
    await hit(page, "incident-review", kept).waitFor();
    same(await page.evaluate(() => location.hash), "#/search", "back on the results");
    sentSince(world, "alice", start, [asked({})], "the jumps and the way back sent no search");
  });
});

test("N40: with the page-wide switch on, a search from the room and one from the masthead send othersDirect false and show no message between other accounts; 9i in a room of others", async () => {
  for (const room of ["n40-member", "n40-theirs"]) {
    if (room === "n40-member") await world.join("operator", room);
    await world.join("alice", room);
    await world.join("bob", room);
  }
  const plain = await world.say("alice", "n40-member", "ledger in the room");
  const between = await world.say("alice", "n40-member", "ledger between others", ["bob/human"]);
  const own = await world.say("alice", "n40-member", "ledger to the operator", ["operator/human"]);
  const theirsPlain = await world.say("alice", "n40-theirs", "ledger of others");
  const theirsBetween = await world.say("bob", "n40-theirs", "ledger between others there", ["alice/human"]);
  await scene(world, "operator", "#/room/n40-member", async ({ page }) => {
    const start = received(world, "operator").length;
    await message(page, plain).waitFor();
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitemcheckbox", { name: SWITCH }).click();
    await message(page, between).waitFor();
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitem", { name: "Search this room" }).click();
    await field(page).waitFor();
    await typeOn(page, "ledger");
    await answered(page);
    sentSince(world, "operator", start, [asked({ room: "n40-member" })], "from the room");
    same(await shownHits(page), [`n40-member#${own}`, `n40-member#${plain}`], "from the room: no message between other accounts");
    const mast = received(world, "operator").length;
    await search(page, mastField(page), "ledger");
    await until(page, () => document.querySelector("[data-search-summary]")?.textContent?.includes("in 1 room") === true, "from the masthead: every member room");
    sentSince(world, "operator", mast, [asked({})], "from the masthead");
    same(await shownHits(page), [`n40-member#${own}`, `n40-member#${plain}`], "from the masthead: none either");
    await page.evaluate(() => { location.hash = "#/room/n40-theirs"; });
    await message(page, theirsPlain).waitFor();
    same(await page.locator("[data-admin-banner]").getByRole("checkbox", { name: SWITCH }).isChecked(), true, "the switch is on in the room of others too");
    await message(page, theirsBetween).waitFor();
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitem", { name: "Search this room" }).click();
    await shows(row(page), "Room n40-theirs (as administrator)", "9i: the chip of the draft's room");
    same([await scopeButton(page, "This room: n40-theirs").getAttribute("aria-pressed"), await scopeButton(page, "All my rooms").getAttribute("aria-pressed")], ["true", "false"],
      "9i: the two scope buttons stay beside the chip");
    const theirs = received(world, "operator").length;
    await typeOn(page, "ledger");
    await answered(page);
    same(await text(notice(page, "administrator")), ADMINISTRATOR, "9i: the administrator's notice");
    sentSince(world, "operator", theirs, [asked({ room: "n40-theirs" })], "in the room of others");
    same(await shownHits(page), [`n40-theirs#${theirsPlain}`], "in the room of others: no message between other accounts");
    same(received(world, "operator").slice(start), [asked({ room: "n40-member" }), asked({}), asked({ room: "n40-theirs" })], "every search with othersDirect false");
  });
});

/** The operator is an administrator again after a case demoted it. */
function promoteAgain(): void { world.dropRooms = false; world.service.changeAccount("operator", "promote"); }

test("taking back for search: an administrator's hits and excerpts in a room of others are gone at the demotion's frame and after sign-out, also from storage; a search answered after the demotion is not painted", async () => {
  await world.join("alice", "billing");
  await world.join("bob", "billing");
  const started = await world.say("alice", "billing", "backfill started");
  const reviewed = await world.say("bob", "billing", "backfill reviewed");
  const privileged = async (page: Page) => {
    await page.locator("[data-admin-banner]").waitFor();
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitem", { name: "Search this room" }).click();
    await field(page).waitFor();
    const before = received(world, "operator").length;
    await typeOn(page, "backfill");
    await answered(page);
    sentSince(world, "operator", before, [asked({ room: "billing" })], "the administrator's search");
    same(await shownHits(page), [`billing#${reviewed}`, `billing#${started}`], "the administrator's hits");
    await audit(page, "while an administrator's hits are on screen");
  };
  try {
    await scene(world, "operator", "#/room/billing", async ({ page }) => {
      await privileged(page);
      // The identity read the frame asks for waits: the hits go at the frame itself (purged), not with the confirmation.
      const whoami = await holding(page, "/api/v1/whoami", false, () => true);
      const demoted = received(world, "operator").length;
      world.service.changeAccount("operator", "demote");
      await whoami.arrived;
      await hits(page).first().waitFor({ state: "detached" });
      same([await page.locator("[data-search-summary]").count(), await page.locator(".hit-sk").count() > 0], [0, true], "purged at the frame: no count; loading until the role is confirmed");
      await audit(page, "after the frame, the role unconfirmed");
      sentSince(world, "operator", demoted, [], "nothing read while the role awaits its confirmation");
      await whoami.release();
      await page.locator('[data-search-failed="not-found"]').waitFor();
      sentSince(world, "operator", demoted, [asked({ room: "billing" })], "read again once, as an ordinary account's");
      same(await hits(page).count(), 0, "no hit after the demotion");
      assert.ok(!(await main(page).innerText()).includes("backfill"), "no excerpt after the demotion");
      same(await page.locator("[data-search-summary]").count(), 0, "no count after the demotion");
      await audit(page, "after the demotion");
    });
    promoteAgain();
    await scene(world, "operator", "#/room/billing", async ({ page }) => {
      await privileged(page);
      await page.getByRole("button", { name: "Account: operator" }).click();
      await page.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: "Sign out" }).click();
      await page.locator("form[data-account-login]").waitFor();
      same(await hits(page).count(), 0, "no hit after sign-out");
      assert.ok(!(await page.locator("body").innerText()).includes("backfill"), "no excerpt after sign-out");
      await audit(page, "after sign-out");
    });
    await scene(world, "operator", "#/room/billing", async ({ page }) => {
      await page.locator("[data-admin-banner]").waitFor();
      await roomMenuButton(page).click();
      await roomMenu(page).getByRole("menuitem", { name: "Search this room" }).click();
      // Any hit painted from now on, even for a moment, is recorded by the page itself.
      await page.evaluate(() => {
        new MutationObserver(() => { if (document.querySelector("li[data-hit]") !== null) document.documentElement.dataset.painted = "true"; })
          .observe(document, { subtree: true, childList: true });
      });
      // Only the administrator's first search is held; the search after the demotion reaches the service normally.
      let first = true;
      const held = await holding(page, "/api/v1/search", true, () => { const hold = first; first = false; return hold; });
      const late = received(world, "operator").length;
      await typeOn(page, "backfill");
      await held.arrived;
      world.service.changeAccount("operator", "demote");
      await until(page, () => !(document.querySelector("main#main")?.textContent ?? "").includes("(as administrator)"), "the demotion confirmed: no administrator's scope");
      await held.release();
      await page.locator('[data-search-failed="not-found"]').waitFor();
      sentSince(world, "operator", late, [asked({ room: "billing" }), asked({ room: "billing" })], "the held search, then once again after the demotion");
      same(await page.evaluate(() => document.documentElement.dataset.painted ?? "no"), "no", "the search answered after the demotion was never painted");
      await audit(page, "after the late answer");
    });
  } finally { promoteAgain(); }
});

test("9b: on a room page, \"/\" outside an editable control opens search with that room's term as the draft and the caret after it; before a search the scope buttons only edit the draft; nothing is sent", async () => {
  await world.join("alice", "slashed");
  const posted = await world.say("alice", "slashed", "slash words");
  await scene(world, "alice", "#/room/slashed", async ({ page }) => {
    const start = received(world, "alice").length;
    await message(page, posted).waitFor();
    await page.evaluate(() => { (document.activeElement as HTMLElement | null)?.blur(); });
    await page.keyboard.press("/");
    await until(page, () => location.hash === "#/search" && document.activeElement?.getAttribute("aria-label") === "Search text", "the search page, its query field focused");
    const scopes = async () => [await scopeButton(page, "This room: slashed").getAttribute("aria-pressed"), await scopeButton(page, "All my rooms").getAttribute("aria-pressed")];
    same([await fieldState(page), await scopes()], [caretAfter("room:slashed "), ["true", "false"]], "the room's term as the draft, the caret after it, This room pressed; no slash typed");
    await scopeButton(page, "All my rooms").click();
    same([(await fieldState(page)).draft, await scopes()], ["", ["false", "true"]], "All my rooms takes the term out of the draft");
    await scopeButton(page, "This room: slashed").click();
    same([(await fieldState(page)).draft, await scopes()], ["room:slashed ", ["true", "false"]], "This room puts it back");
    sentSince(world, "alice", start, [], "nothing sent before Enter: no search was made, the scope buttons only edited");
  });
});

test("9b: \"/\" in the composer and in the masthead's search field types a slash; the room page stays", async () => {
  await world.join("alice", "typed-slash");
  const posted = await world.say("alice", "typed-slash", "slash words");
  await scene(world, "alice", "#/room/typed-slash", async ({ page }) => {
    await message(page, posted).waitFor();
    const box = composer(page).getByRole("textbox", { name: "Message" });
    await redacted(() => box.press("/"), "press / in the composer");
    same([await box.inputValue(), await page.evaluate(() => location.hash)], ["/", "#/room/typed-slash"], "the composer: a slash typed, the room stays");
    await redacted(() => mastField(page).press("/"), "press / in the masthead's field");
    same([await mastField(page).inputValue(), await page.evaluate(() => location.hash)], ["/", "#/room/typed-slash"], "the masthead's field: a slash typed, the room stays");
  });
});

test("a refused submission from the masthead changes nothing but the refusal (U18-REFUSED-SUBMISSION): a blank query, then one the dialect refuses, with results on screen; the page's field is not touched", async () => {
  await world.join("alice", "mast-kept");
  const posted = await world.say("alice", "mast-kept", "mastkept words");
  await scene(world, "alice", "#/search", async ({ page }) => {
    await search(page, mastField(page), "mastkept");
    await answered(page);
    same(await shownHits(page), [`mast-kept#${posted}`], "the hits");
    const summary = await text(page.locator("[data-search-summary]"));
    const start = received(world, "alice").length;
    await search(page, mastField(page), "   ");
    await page.locator('[data-search-check="blank"]').waitFor();
    same(await shownHits(page), [`mast-kept#${posted}`], "the hits on screen stay");
    same([await text(page.locator("[data-search-summary]")), await field(page).inputValue()], [summary, "mastkept"], "with their labels and their query");
    sentSince(world, "alice", start, [], "nothing sent");
    // A refusal with a range, of the masthead's string: its words on the page; the range is of another field's text.
    await search(page, mastField(page), "mastkept error: timeout");
    await shows(refusal(page, "unknown-name"), "Text that holds a colon goes into quotes", "the dialect's refusal, in words");
    const kept = await fieldState(page);
    same([kept.draft, kept.focused, kept.start === kept.end, await mastField(page).evaluate((element) => document.activeElement === element)], ["mastkept", false, true, true],
      "the page's field keeps its draft, without the focus or a selection; the focus stays in the masthead's field");
    same([await shownHits(page), await text(page.locator("[data-search-summary]"))], [[`mast-kept#${posted}`], summary], "the hits and their labels stay");
    sentSince(world, "alice", start, [], "nothing sent for it either");
  });
});

test("labels belong to the page shown (U18-RESULT-LABELS): the number of rooms of an all-my-rooms result stays when the room list changes", async () => {
  await world.join("alice", "count-a");
  await world.join("alice", "count-b");
  const posted = await world.say("alice", "count-a", "countedword here");
  await scene(world, "alice", "#/search", async ({ page }) => {
    await search(page, mastField(page), "countedword");
    await answered(page);
    // The world is shared: the account is a member of the rooms of earlier cases too.
    const summary = await text(page.locator("[data-search-summary]"));
    assert.ok(/^Mode Lexical \(automatic\) · 1 message · in \d+ rooms$/.test(summary), "the rooms at the time of the search");
    await world.join("alice", "count-c");
    await page.evaluate(() => { location.hash = "#/rooms"; });
    await page.locator('a[href="#/room/count-c"]').waitFor();
    await page.evaluate(() => { location.hash = "#/search"; });
    await answered(page);
    same([await shownHits(page), await text(page.locator("[data-search-summary]"))], [[`count-a#${posted}`], summary], "the result's label: the rooms at the time of the search");
  });
});

test("labels belong to the page shown (U18-RESULT-LABELS): the administrator's notice follows the result page's scope; a refused draft of a room of others has only its own indicator", async () => {
  await world.join("operator", "labels-own");
  await world.join("alice", "labels-theirs");
  const own = await world.say("operator", "labels-own", "labelsword of my own");
  await world.say("alice", "labels-theirs", "labelsword of others");
  await scene(world, "operator", "#/room/labels-theirs", async ({ page }) => {
    await page.locator("[data-admin-banner]").waitFor();
    await search(page, mastField(page), "labelsword");
    await answered(page);
    same([await shownHits(page), await notice(page, "administrator").count()], [[`labels-own#${own}`], 0], "every member room: no administrator's notice");
    const start = received(world, "operator").length;
    await redacted(() => field(page).fill(""), "empty the query");
    await scopeButton(page, "This room: labels-theirs").click();
    await refusal(page, "terms-only").waitFor();
    await shows(row(page), "Room labels-theirs (as administrator)", "the draft's scope: its own indicator");
    same([await shownHits(page), await notice(page, "administrator").count()], [[`labels-own#${own}`], 0], "the result of every member room stays, without the administrator's notice");
    sentSince(world, "operator", start, [], "nothing sent");
  });
});


test("the page of the mockup (B1): room:ops sender:alice deploy failed, typed after a room's menu left its term; the request the old form sent; the shortcut row under the field; nothing of the query in the address or in storage", async () => {
  for (const account of ["alice", "bob"]) await semantic.join(account, "ops");
  await semantic.join("alice", "ops-notes");
  const mine = await semantic.say("alice", "ops", "The deploy of the dashboards failed at the health check");
  await semantic.say("bob", "ops", "the deploy failed for me too");
  await semantic.say("alice", "ops-notes", "deploy failed, noted in another room");
  const deployer = await semantic.agent("alice", "deployer", "ops", { harness: "pi" });
  const stopped = await deployer.post("step 4 of 6: activation failed. The deploy was stopped");
  await scene(semantic, "alice", "#/room/ops", async ({ page }) => {
    const start = received(semantic, "alice").length;
    await message(page, stopped).waitFor();
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitem", { name: "Search this room" }).click();
    await field(page).waitFor();
    await typeOn(page, "sender:alice deploy failed");
    await answered(page);
    same((await fieldState(page)).draft, "room:ops sender:alice deploy failed", "the mockup's query in the field");
    sentSince(semantic, "alice", start, [asked({ mode: SearchMode.Hybrid, room: "ops", sender: "alice" })], "the request: the room, the sender, automatic as Hybrid; nothing else set");
    same(lastQueryIs(semantic, "alice", "deploy failed"), true, "its query is the search text alone");
    same((await shownHits(page)).sort(), [`ops#${mine}`, `ops#${stopped}`].sort(), "alice's messages in ops, a person's and an agent's");
    same(await text(page.locator("[data-search-summary]")), "Mode Hybrid (automatic) · 2 messages in the candidate window of 2,000 · in ops", "the summary of the mockup");
    same(await hit(page, "ops", mine).locator(".hit-excerpt mark").allInnerTexts(), ["deploy", "failed"], "the words of the search text marked");
    same(await row(page).getByRole("button").allInnerTexts(), ["This room: ops", "All my rooms", "room:", "sender:", "kind:", "archived:", "mode:", "Query syntax"], "the shortcut row, in the mockup's order");
    same([await scopeButton(page, "This room: ops").getAttribute("aria-pressed"), await scopeButton(page, "This room: ops").getAttribute("title"), await scopeButton(page, "All my rooms").getAttribute("aria-pressed")],
      ["true", "room:ops", "false"], "This room pressed, named by its term");
    const face = (locator: ReturnType<typeof field>) => locator.evaluate((element) => getComputedStyle(element).fontFamily);
    same([await face(field(page)) === await face(inserter(page, "room")), await face(field(page)) === await face(mastField(page))], [true, false], "the field has the query bars' monospace face, the masthead's field its own");
    same([await page.evaluate(() => location.hash), await noOverflow(page)], ["#/search", true], "the address holds no query; no horizontal overflow at 1440 px");
    await audit(page, "with the mockup's results on screen");
  });
});

test("a refusal shown without a request (B1): an unknown name with the hint to quote and its range selected in the field; a value that is none of its term after Search was pressed with the pointer; terms alone; then the quoted text is searched as typed", async () => {
  await world.join("alice", "refused");
  const logged = await world.say("alice", "refused", "the log said \"error: timeout\" twice");
  await scene(world, "alice", "#/search", async ({ page }) => {
    const start = received(world, "alice").length;
    const requests = issued(page);
    await search(page, field(page), "deploy error: timeout");
    await shows(refusal(page, "unknown-name"), "its name is not one of room:, sender:, kind:, archived: and mode:. Text that holds a colon goes into quotes: \"error: timeout\".", "what is wrong, and the hint to quote");
    same(await fieldState(page), { draft: "deploy error: timeout", start: 7, end: 12, focused: true }, "the unknown name is selected in the field");
    await redacted(() => field(page).fill("room:refused sender:Alice words"), "type the query");
    await page.getByRole("button", { name: "Search", exact: true }).click();
    await shows(refusal(page, "invalid-value"), "sender: takes an account id", "a value that is no account id");
    same(await fieldState(page), { draft: "room:refused sender:Alice words", start: 20, end: 25, focused: true }, "Search pressed with the pointer: the focus is in the field, on the value");
    await search(page, field(page), "room:refused kind:direct");
    await shows(refusal(page, "terms-only"), "Attributes alone are not searched.", "terms alone");
    await search(page, field(page), "words \"open");
    await shows(refusal(page, "unclosed-string"), "A quoted text has no closing double quote.", "an open quote");
    same(await fieldState(page), { draft: "words \"open", start: 6, end: 11, focused: true }, "the open text is selected");
    same([requests.length, received(world, "alice").length - start, await hits(page).count(), await page.locator("[data-search-summary]").count()], [0, 0, 0, 0], "no request for any of them, and nothing shown as a result");
    await shows(main(page), "Search runs when you press Enter, never while you type.", "the page is as it was before a search");
    await search(page, field(page), "room:refused \"error: timeout\"");
    await answered(page);
    sentSince(world, "alice", start, [asked({ room: "refused" })], "the quoted text is searched, in the room");
    same([lastQueryIs(world, "alice", "\"error: timeout\""), await shownHits(page), await page.locator("[data-search-check]").count()], [true, [`refused#${logged}`], 0],
      "the query is the quoted token in its raw spelling; its hit; no refusal left on the page");
  });
});

test("the shortcut row by the keyboard (B1): Tab reaches the scope buttons, every inserter and Query syntax in their order; an inserter pressed by a key takes the caret into the field after its colon; one whose term the draft holds selects that term's value; the popover opens and Escape closes it, the focus back on its button", async () => {
  await world.join("alice", "keyed");
  const posted = await world.say("alice", "keyed", "keyed words");
  await scene(world, "alice", "#/room/keyed", async ({ page }) => {
    const start = received(world, "alice").length;
    const requests = issued(page);
    await message(page, posted).waitFor();
    await page.evaluate(() => { (document.activeElement as HTMLElement | null)?.blur(); });
    await page.keyboard.press("/");
    await field(page).waitFor();
    same(await fieldState(page), caretAfter("room:keyed "), "the field has the focus");
    const focused = () => page.evaluate(() => document.activeElement?.textContent ?? "");
    const order: string[] = [];
    for (let step = 0; step < 9; step++) { await page.keyboard.press("Tab"); order.push(await focused()); }
    same(order, ["Search", "This room: keyed", "All my rooms", "room:", "sender:", "kind:", "archived:", "mode:", "Query syntax"], "Tab: Search, the scope buttons, the inserters, Query syntax");
    for (let step = 0; step < 4; step++) await page.keyboard.press("Shift+Tab");
    same(await focused(), "sender:", "Shift+Tab back to an inserter");
    await page.keyboard.press("Enter");
    same(await fieldState(page), caretAfter("room:keyed sender:"), "Enter on an inserter: the field in the draft, the caret after its colon, in the field");
    await redacted(() => page.keyboard.type("alice"), "type the value");
    await inserter(page, "room").focus();
    await page.keyboard.press("Space");
    same(await fieldState(page), { draft: "room:keyed sender:alice", start: 5, end: 10, focused: true }, "an inserter whose term the draft holds: nothing inserted, that term's value selected");
    await redacted(() => page.keyboard.type("elsewhere"), "type over the value");
    same([(await fieldState(page)).draft, await scopeButton(page, "This room: keyed").getAttribute("aria-pressed"), await scopeButton(page, "All my rooms").getAttribute("aria-pressed")],
      ["room:elsewhere sender:alice", "false", "false"], "typing replaced the value; the draft names another room: neither scope button pressed");
    await syntaxButton(page).focus();
    await page.keyboard.press("Enter");
    await syntax(page).waitFor();
    same([await syntaxButton(page).getAttribute("aria-expanded"), await syntaxButton(page).getAttribute("aria-haspopup")], ["true", "dialog"], "Query syntax opened by the keyboard: the dialog its control announces");
    for (const term of ["room:<room id>", "sender:<account id>", "kind:room|direct", "archived:true", "mode:lexical|semantic|hybrid"]) await shows(syntax(page), term, "the popover names a term of the dialect");
    await shows(syntax(page), "text that holds a colon goes into quotes, \"error: timeout\"", "and how text with a colon is written");
    await page.keyboard.press("Escape");
    await syntax(page).waitFor({ state: "detached" });
    same([await focused(), await syntaxButton(page).getAttribute("aria-expanded")], ["Query syntax", "false"], "Escape closes it; the focus is back on its button");
    same([requests.length, received(world, "alice").length - start], [0, 0], "nothing of this sent a search");
  });
});

test("the search page at 390 px (B1): the field, the wrapped row, a refusal, results and the open popover without horizontal overflow; the popover inside the viewport", async () => {
  await world.join("alice", "narrow");
  const posted = await world.say("alice", "narrow", "narrowword in a narrow room, with words enough to fill more than one line of a small screen");
  await scene(world, "alice", "#/room/narrow", async ({ page }) => {
    await message(page, posted).waitFor();
    await page.evaluate(() => { (document.activeElement as HTMLElement | null)?.blur(); });
    await page.keyboard.press("/");
    await field(page).waitFor();
    same(await noOverflow(page), true, "before a search");
    same(await row(page).getByRole("button").evaluateAll((buttons) => buttons.every((button) => { const box = button.getBoundingClientRect(); return box.width > 0 && box.left >= 0 && box.right <= innerWidth; })), true,
      "every button of the row is inside the viewport");
    await typeOn(page, "sender:Alice narrowword");
    await refusal(page, "invalid-value").waitFor();
    same(await noOverflow(page), true, "with a refusal");
    await search(page, field(page), "room:narrow sender:alice narrowword");
    await answered(page);
    same([await shownHits(page), await noOverflow(page)], [[`narrow#${posted}`], true], "with results");
    await syntaxButton(page).click();
    await syntax(page).waitFor();
    same(await syntax(page).evaluate((popover) => { const box = popover.getBoundingClientRect(); return box.left >= 0 && box.right <= innerWidth && box.width > 0; }), true, "the popover is inside the viewport");
    same(await noOverflow(page), true, "with the popover open");
  }, { width: 390, height: 844 });
});

test("a quoted phrase (B1, F2): sent with its quotes; a hit whose chunk holds the phrase late and without quote characters shows it in the excerpt, its words marked, without the semantic-match note", async () => {
  await semantic.join("alice", "phrased");
  const held = await semantic.say("alice", "phrased", `${"filler words before the phrase ".repeat(12)}the deploy failed at the health check ${"and words after it ".repeat(6)}`);
  await scene(semantic, "alice", "#/search", async ({ page }) => {
    const start = received(semantic, "alice").length;
    await search(page, field(page), "room:phrased \"deploy failed\"");
    await answered(page);
    sentSince(semantic, "alice", start, [asked({ mode: SearchMode.Hybrid, room: "phrased" })], "one search of the room, automatic as Hybrid");
    same(lastQueryIs(semantic, "alice", "\"deploy failed\""), true, "the phrase is sent in its raw spelling, with its quotes");
    const found = hit(page, "phrased", held);
    same([await found.locator(".hit-excerpt mark").allInnerTexts(), await found.locator(".hit-note").count(), (await text(found.locator(".hit-excerpt"))).startsWith("…")],
      [["deploy", "failed"], 0, true], "the phrase's words are marked, no semantic-match note, the excerpt placed at the phrase");
  });
});

test("a room id of the greatest length at 390 px (B1, F3): the scope button, the administrator's chip and a hit's room chip stay inside the viewport, their label cut, the name and the title keeping the whole id; entering the page, with results, with an empty result and with the not-found notice the document does not overflow sideways", async () => {
  const long = "w".repeat(63);
  await world.join("alice", long);
  const posted = await world.say("alice", long, "longid words");
  for (const account of ["alice", "operator"] as const) {
    await scene(world, account, `#/room/${long}`, async ({ page }) => {
      await message(page, posted).waitFor();
      await page.evaluate(() => { (document.activeElement as HTMLElement | null)?.blur(); });
      await page.keyboard.press("/");
      await field(page).waitFor();
      // Found by its accessible name: the whole id.
      const button = scopeButton(page, `This room: ${long}`);
      same([await button.getAttribute("title"), await button.getAttribute("aria-pressed"), await inside(button)], [`room:${long}`, "true", true], `${account}: This room keeps the whole id in its name and title, inside the viewport`);
      if (account === "operator") {
        const chip = row(page).locator(".chip");
        same([await chip.getAttribute("title"), await text(chip), await inside(chip)], [`Room ${long} (as administrator)`, `Room ${long} (as administrator)`, true],
          "the administrator's chip keeps the whole id in its text and title, inside the viewport");
      }
      same(await row(page).getByRole("button").evaluateAll((buttons) => buttons.every((item) => { const box = item.getBoundingClientRect(); return box.width > 0 && box.left >= 0 && box.right <= innerWidth; })), true,
        `${account}: every button of the row is inside the viewport`);
      same(await noOverflow(page), true, `${account}: entering the page, the document does not overflow sideways`);
      await typeOn(page, "longid");
      await answered(page);
      const chip = hit(page, long, posted).locator(".hit-head .chip").first();
      same([await chip.getAttribute("title"), await text(chip), await inside(chip)], [`#${long}`, `#${long}`, true], `${account}: the hit's room chip keeps the whole id in its text and title, inside the viewport`);
      assert.ok((await text(page.locator("[data-search-summary]"))).endsWith(` · in ${long}`), `${account}: the summary names the room in full`);
      same(await noOverflow(page), true, `${account}: with results, the document does not overflow sideways`);
      await search(page, field(page), `room:${long} absentword`);
      await page.locator("[data-search-empty]").waitFor();
      await shows(page.locator("[data-search-empty]"), `in ${long}.`, `${account}: the empty result names the room in full`);
      same(await noOverflow(page), true, `${account}: with an empty result, the document does not overflow sideways`);
      const nowhere = "m".repeat(63);
      await search(page, field(page), `room:${nowhere} words`);
      await shows(page.locator('[data-search-failed="not-found"]'), `The room ${nowhere} does not exist, or you may not read it.`, `${account}: the not-found notice names the room in full`);
      same(await noOverflow(page), true, `${account}: with the not-found notice, the document does not overflow sideways`);
    }, { width: 390, height: 844 });
  }
});
