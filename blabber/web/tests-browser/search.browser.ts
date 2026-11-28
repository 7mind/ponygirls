/**
 * The search view (U18; design 9.8; views 9a to 9g and 9i to 9k of the confirmed mockup) in Chromium against the in-memory
 * service: a search from the masthead and from a room, the kind filter, the fallback notice of a service without an
 * embedding endpoint, paging up to the ranking window, an `unavailable` on a later page retried in its mode after its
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
const modeButton = (page: Page, name: string) => page.getByRole("group", { name: "Search mode" }).getByRole("button", { name, exact: true });
const kindButton = (page: Page, name: string) => page.getByRole("group", { name: "Kind of message" }).getByRole("button", { name, exact: true });
const scopeButton = (page: Page, name: string) => page.getByRole("group", { name: "Scope" }).getByRole("button", { name, exact: true });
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

/** The sequences of the hits shown, in the answer's order. */
async function shownHits(page: Page): Promise<string[]> {
  return hits(page).evaluateAll((items) => items.map((item) => item.getAttribute("data-hit") ?? ""));
}
/** Types `query` into `field` (no request may follow) and presses Enter. */
async function search(page: Page, into: ReturnType<typeof field>, query: string): Promise<void> {
  await redacted(() => into.fill(query), "type the query");
  await redacted(() => into.press("Enter"), "press Enter");
}
/** Waits until the search shows its answer (hits, no messages, a failure) after the summary or the state changed. */
async function answered(page: Page): Promise<void> {
  await until(page, () => document.querySelector("[data-search-summary], [data-search-failed], [data-search-check]") !== null
    && document.querySelector(".hit-sk") === null, "the search answered");
}

test("9a, 9c, 9k, the kind filter: from the masthead, Enter searches every room of the account, typing sends nothing; room, sender, time and the excerpt with the query marked; All, Room messages, Direct messages", async () => {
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
    for (const [kind, expected, shownSeqs] of [["Room messages", false, [`api-schema#${other}`, `deploy-sync#${plain}`]], ["Direct messages", true, [`deploy-sync#${direct}`]],
      ["All", null, [`api-schema#${other}`, `deploy-sync#${direct}`, `deploy-sync#${plain}`]]] as const) {
      const count = received(world, "alice").length;
      await kindButton(page, kind).click();
      await until(page, (want) => JSON.stringify([...document.querySelectorAll("li[data-hit]")].map((item) => item.getAttribute("data-hit"))) === want, `the hits of ${kind}`, JSON.stringify(shownSeqs));
      sentSince(world, "alice", count, [asked({ direct: expected })], `${kind}: one search, direct ${String(expected)}`);
      same(await kindButton(page, kind).getAttribute("aria-pressed"), "true", `${kind} pressed`);
    }
    await audit(page, "with results on screen");
  });
});

test("9b, 9d, choice 10: Search this room from the room's menu scopes the search to the room; All my rooms searches again; no results, with Include archived rooms", async () => {
  await world.join("alice", "scoped");
  await world.join("alice", "elsewhere");
  const here = await world.say("alice", "scoped", "rollout window tonight");
  const there = await world.say("alice", "elsewhere", "rollout window tomorrow");
  await scene(world, "alice", "#/room/scoped", async ({ page }) => {
    const start = received(world, "alice").length;
    await message(page, here).waitFor();
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitem", { name: "Search this room" }).click();
    await field(page).waitFor();
    same(await scopeButton(page, "This room: scoped").getAttribute("aria-pressed"), "true", "9b: the scope is the room");
    await search(page, field(page), "rollout");
    await answered(page);
    same(await shownHits(page), [`scoped#${here}`], "the room's hit only");
    same(await text(page.locator("[data-search-summary]")), "Mode Lexical (automatic) · 1 message · in scoped", "in the room");
    sentSince(world, "alice", start, [asked({ room: "scoped" })], "the room only");
    const scoped = received(world, "alice").length;
    await scopeButton(page, "All my rooms").click();
    await until(page, () => document.querySelectorAll("li[data-hit]").length === 2, "every room searched again");
    sentSince(world, "alice", scoped, [asked({})], "then every room");
    same(await shownHits(page), [`elsewhere#${there}`, `scoped#${here}`], "both hits");
    const absent = received(world, "alice").length;
    await search(page, field(page), "absent-word");
    await page.locator("[data-search-empty]").waitFor();
    sentSince(world, "alice", absent, [asked({})], "one search of every room");
    await shows(main(page), "No messages match.", "9d");
    await shows(main(page), "Messages of archived rooms are not searched.", "9d's sentence");
    const archived = received(world, "alice").length;
    await page.locator("[data-search-empty]").getByRole("button", { name: "Include archived rooms" }).click();
    await until(page, () => document.querySelector("[data-search-empty]")?.textContent?.includes("Messages of archived rooms are not searched.") === false, "searched again with archived rooms");
    sentSince(world, "alice", archived, [asked({ includeArchived: true })], "every room, with includeArchived");
  });
});

test("9e, 9j: against a service without an embedding endpoint, automatic falls back to Lexical with the notice; Semantic and Hybrid are not offered; Lexical chosen says semantic search is not configured", async () => {
  await world.join("alice", "fallback");
  await world.say("alice", "fallback", "fallback words");
  await scene(world, "alice", "#/search", async ({ page }) => {
    const start = received(world, "alice").length;
    await search(page, field(page), "fallback");
    await answered(page);
    sentSince(world, "alice", start, [asked({})], "automatic: Lexical");
    same(await text(notice(page, "fallback")), FALLBACK, "9e: the fallback notice");
    same(await notice(page, "no-semantic").count(), 0, "one notice");
    for (const mode of ["Semantic", "Hybrid"]) same([await modeButton(page, mode).getAttribute("aria-disabled"), await modeButton(page, mode).getAttribute("title")], ["true", "Not offered by this server"], `${mode} not offered`);
    const count = received(world, "alice").length;
    // Playwright does not click what is aria-disabled by itself: forced, the page's own handler must ignore it.
    await modeButton(page, "Hybrid").click({ force: true });
    same([received(world, "alice").length, await modeButton(page, "Hybrid").getAttribute("aria-pressed")], [count, "false"], "a mode not offered cannot be chosen");
    await modeButton(page, "Lexical").click();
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
    await modeButton(page, "Semantic").waitFor();
    await until(page, () => document.querySelector('[aria-label="Search mode"] button[title="Not offered by this server"]') === null, "the capabilities read: every mode offered");
    await modeButton(page, "Semantic").click();
    await search(page, field(page), "windowed");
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

test("an unavailable with its wait on a later page is retried in the same mode; while the route waits, Previous page, a mode change and Enter send nothing; the newest is sent once at the deadline", async () => {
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
      const issued: string[] = [];
      const start = received(semantic, "alice").length;
      page.on("request", (request) => { if (request.url().endsWith("/api/v1/search")) issued.push(request.method()); });
      await search(page, field(page), "retried");
      await answered(page);
      sentSince(semantic, "alice", start, [asked({ mode: SearchMode.Hybrid })], "automatic: Hybrid");
      same(await text(page.locator("[data-search-summary]")), "Mode Hybrid (automatic) · 25 messages in the candidate window of 2,000 · in 1 room", "automatic: Hybrid");
      refuse(1);
      const next = received(semantic, "alice").length;
      await page.getByRole("button", { name: "Next page" }).click();
      const waiting = page.locator("[data-search-wait]");
      await shows(waiting, "invented: what you may see is changing. Searching again in 5 s.", "the server's message and the wait");
      const count = issued.length;
      await semantic.advance(RETRY_AFTER_MS - 1_000);
      same(issued.length, count, "nothing before the deadline");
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
      const before = issued.length;
      const log = received(semantic, "alice").length;
      await page.getByRole("button", { name: "Previous page" }).click();
      await modeButton(page, "Lexical").click();
      await redacted(() => field(page).press("Enter"), "press Enter");
      await semantic.advance(RETRY_AFTER_MS - 1_000);
      same(issued.length, before, "no search request before the deadline: Previous page, a mode change, Enter");
      await semantic.advance(1_000);
      await until(page, () => document.querySelector("[data-search-summary]")?.textContent?.includes("(chosen)") === true && document.querySelector(".hit-sk") === null, "the newest search answered");
      same(issued.length, before + 1, "one request at the deadline");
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
    await search(page, field(page), "ledger");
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
    await shows(main(page), "Room n40-theirs (as administrator)", "9i: the scope");
    const theirs = received(world, "operator").length;
    await search(page, field(page), "ledger");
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
    const before = received(world, "operator").length;
    await search(page, field(page), "backfill");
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
      // Only the administrator's search is held: a request that reached the hold while it was released would be sent to
      // the service a second time (the route's own fetch, then the browser's after the route is gone).
      let first = true;
      const held = await holding(page, "/api/v1/search", true, () => { const hold = first; first = false; return hold; });
      const late = received(world, "operator").length;
      await search(page, field(page), "backfill");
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

test("9b: on a room page, \"/\" outside an editable control opens search for that room with the query field focused; nothing is sent", async () => {
  await world.join("alice", "slashed");
  const posted = await world.say("alice", "slashed", "slash words");
  await scene(world, "alice", "#/room/slashed", async ({ page }) => {
    const start = received(world, "alice").length;
    await message(page, posted).waitFor();
    await page.evaluate(() => { (document.activeElement as HTMLElement | null)?.blur(); });
    await page.keyboard.press("/");
    await until(page, () => location.hash === "#/search" && document.activeElement?.getAttribute("aria-label") === "Search text", "the search page, its query field focused");
    same([await scopeButton(page, "This room: slashed").getAttribute("aria-pressed"), await field(page).inputValue()], ["true", ""], "scoped to the room; no slash typed");
    sentSince(world, "alice", start, [], "nothing sent before Enter");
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

test("a refused submission from the masthead changes nothing but the refusal (U18-REFUSED-SUBMISSION): a blank query with results on screen", async () => {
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
    await page.locator('[data-search-check="blank"]').waitFor();
    await shows(main(page), "Room labels-theirs (as administrator)", "the draft's scope: its own indicator");
    same([await shownHits(page), await notice(page, "administrator").count()], [[`labels-own#${own}`], 0], "the result of every member room stays, without the administrator's notice");
    sentSince(world, "operator", start, [], "nothing sent");
  });
});
