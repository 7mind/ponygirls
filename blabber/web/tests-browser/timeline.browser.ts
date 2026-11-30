/**
 * The timeline (U15): views 2a to 2j and 4a. Messages are found by their sequence; failures name what differs, never a
 * message's text.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import { openWorld, type World } from "./harness.ts";
import { bar, holding, lacks, main, message, same, scene, shows, text, timeline, until } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const FAILURE = JSON.stringify({ code: "unavailable", message: "service unavailable", reason: null });

test("2b: a busy room: harness and person chips, direct messages, a reply, the three system lines, code, links, times", async () => {
  await world.join("operator", "busy", { topic: "release 2.4" });
  await world.join("alice", "busy");
  const pi = await world.agent("bob", "reviewer", "busy", { harness: "pi" });
  const claude = await world.agent("carol", "infra", "busy", { harness: "claude" });
  const codex = await world.agent("bob", "codex-bot", "busy", { harness: "codex" });
  const first = await pi.post("Review of **0042** is done: `two comments`, see [the notes](https://example.org/notes).");
  const code = await claude.post("```ts\nconst ready = true;\n```");
  const reply = await world.say("alice", "busy", "Thanks, merging now.", [], first);
  const direct = await codex.post("Only for you.", ["alice/human"]);
  const mine = await world.say("alice", "busy", "- one\n- two");
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await main(page).getByRole("link", { name: /busy/ }).waitFor();
    assert.equal(await page.title(), "(1) Blabber", "choice 14: the unread direct message in the title");
    await page.evaluate(() => { location.hash = "#/room/busy"; });
    await message(page, mine).waitFor();
    same(await timeline(page).locator(".sys-line .sys-text").allInnerTexts(), ["operator/human set the topic: release 2.4"], "the topic line");
    same(await message(page, first).locator(".chip-harness").innerText(), "pi", "the pi chip");
    same(await message(page, code).locator(".chip-harness").innerText(), "claude", "the claude chip");
    same(await message(page, direct).locator(".chip-harness").innerText(), "codex", "the codex chip");
    same(await text(message(page, reply).locator(".msg-who")), "alice/human Alice (you) person", "a person: handle, display name, (you), chip");
    same(await message(page, reply).locator(".msg-reply").getAttribute("href"), `#/room/busy/m/${first}`, "the reply reference");
    assert.equal(await message(page, direct).getAttribute("data-direct"), "true");
    same(await text(message(page, direct).locator(".msg-to")), "direct → alice/human (you)", "the direct chip with its recipient");
    same(await text(message(page, first).locator(".msg-to")), "→ room", "a room message");
    same(await message(page, first).locator("strong, code").allInnerTexts(), ["0042", "two comments"], "emphasis and inline code");
    same(await message(page, first).locator(".link-addr").innerText(), "(example.org/notes)", "a link shows its address");
    same(await message(page, code).locator(".message-code-bar span").first().innerText(), "ts", "the code block's language");
    assert.equal(await message(page, code).getByRole("button", { name: "Copy code" }).count(), 1);
    same(await message(page, mine).locator("li").count(), 2, "a list");
    same(await message(page, first).locator("time").innerText(), "14:00", "local time");
    same(await message(page, first).locator("time").getAttribute("title"), "2026-11-26 14:00:00 UTC", "the UTC time on hover");
    same(await timeline(page).locator(".day-sep").allInnerTexts(), ["Thursday, 26 November 2026"], "one day separator");
    same(await message(page, first).locator(".msg-seq").getAttribute("href"), `#/room/busy/m/${first}`, "the link of a message");
    // Choice 4: displayed at the bottom of this visible tab, the read mark moves, and the count of choice 14 with it.
    await until(page, () => document.title === "busy · Blabber", "the read mark moved past the direct message (choice 14's count gone)");
  });
  await world.archive("busy", true);
  await world.archive("busy", false);
  await scene(world, "alice", "#/room/busy", async ({ page }) => {
    await until(page, () => document.querySelectorAll(".sys-line").length === 3, "three system lines");
    same(await timeline(page).locator(".sys-line .sys-text").allInnerTexts(), ["operator/human set the topic: release 2.4", "archived by operator", "unarchived by operator"], "the system lines");
  });
});

test("2a: an empty room; 4a: a room the account is not a member of shows nothing of it", async () => {
  await world.join("alice", "quiet");
  await scene(world, "alice", "#/room/quiet", async ({ page }) => {
    await timeline(page).getByText("No messages yet.", { exact: true }).waitFor();
  });
  await world.join("bob", "bobs-only", { topic: "secret plans" });
  await world.say("bob", "bobs-only", "bob alone");
  await scene(world, "alice", "#/room/bobs-only", async ({ page }) => {
    await page.getByRole("heading", { name: "You are not a member of this room" }).waitFor();
    await shows(page.locator("main"), "If the room does not exist yet, joining creates it.", "the explanation");
    await lacks(page.locator("main"), "secret plans", "the topic");
    await lacks(page.locator("main"), "bob alone", "a message");
    assert.equal(await page.getByRole("complementary", { name: "Roster" }).count(), 0, "no roster");
  });
});

test("2c, 7f: loading; 2j: an error with Retry keeps what was read", async () => {
  await world.join("alice", "slow");
  const seq = await world.say("alice", "slow", "already here");
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    let release: () => void = () => undefined;
    const held = new Promise<void>((resolve) => { release = resolve; });
    await page.route("**/api/v1/history", async (route) => { await held; await route.continue(); });
    await page.route("**/api/v1/roster", async (route) => { await held; await route.continue(); });
    await page.evaluate(() => { location.hash = "#/room/slow"; });
    await timeline(page).locator(".tl-sk").waitFor();
    await page.getByText("Loading messages…").waitFor({ state: "attached" });
    await page.locator(".roster-sk").waitFor();
    await page.getByText("Loading the roster…").waitFor({ state: "attached" });
    release();
    await message(page, seq).waitFor();
    // The held routes stay and pass everything through (a later read of the room may still be in them); the route below
    // answers history first.
    let failing = true;
    // No Retry-After: the subject is the notice and its Retry, not the pause (P5's own cases).
    await page.route("**/api/v1/history", (route) => failing ? route.fulfill({ status: 503, contentType: "application/json", body: FAILURE }) : route.continue());
    const later = await world.say("alice", "slow", "after the error");
    const alert = page.getByRole("alert").filter({ hasText: "New messages could not be read" });
    await alert.waitFor();
    await shows(alert, "The server answered with an error. The messages below stay.", "the error's text");
    await message(page, seq).waitFor();
    failing = false;
    await alert.getByRole("button", { name: "Retry" }).click();
    await message(page, later).waitFor();
    assert.equal(await alert.count(), 0, "the notice goes once the read succeeds");
  });
});

test("a refusal that is not a Failure of the contract on a room's read is an answer with an error (invalid-response), not offline, not an empty or lost room", async () => {
  await world.join("alice", "askew");
  const seq = await world.say("alice", "askew", "already here");
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    // A not-found without its reason: no Failure of the contract, so neither a lost room nor an empty one.
    let refusing = true;
    await page.route("**/api/v1/history", (route) => refusing
      ? route.fulfill({ status: 404, contentType: "application/json", body: JSON.stringify({ code: "not-found", message: "no such room" }) })
      : route.continue());
    await page.evaluate(() => { location.hash = "#/room/askew"; });
    // The server answered: the notice of an answer with an error, not the connection bar's "Offline".
    const alert = page.getByRole("alert").filter({ hasText: "New messages could not be read" });
    await alert.waitFor();
    await shows(alert, "The server answered with an error.", "the notice's text");
    assert.equal(await bar(page).count(), 0, "no connection bar: the server did answer");
    same(await page.locator("button.conn").getAttribute("data-state"), "connected", "the connection indicator stays connected");
    await page.getByRole("heading", { name: "askew" }).waitFor();
    assert.equal(await page.getByRole("heading", { name: "You are not a member of this room" }).count(), 0, "not a lost room");
    assert.equal(await timeline(page).getByText("No messages yet.", { exact: true }).count(), 0, "not an empty room");
    assert.equal(await message(page, seq).count(), 0);
    refusing = false;
    await alert.getByRole("button", { name: "Retry" }).click();
    await message(page, seq).waitFor();
    await alert.waitFor({ state: "detached" });
  });
});

test("2d, 2e: older messages load above without moving the first visible one; the start of retention is marked", async () => {
  await world.join("alice", "long");
  const agent = await world.agent("bob", "chatty", "long");
  const seqs: number[] = [];
  for (let index = 0; index < 80; index++) seqs.push(await agent.post(`line ${index}\nwith a second line to take some room`));
  await scene(world, "alice", "#/room/long", async ({ page }) => {
    await message(page, seqs.at(-1)!).waitFor();
    assert.equal(await message(page, seqs[0]!).count(), 0, "only the newest page at first");
    let release: () => void = () => undefined;
    const held = new Promise<void>((resolve) => { release = resolve; });
    await page.route("**/api/v1/history", async (route) => { if ((route.request().postData() ?? "").includes("\"before\":")) await held; await route.continue(); });
    const firstShown = await timeline(page).locator("article.msg").first().getAttribute("data-seq");
    await timeline(page).evaluate((element) => { element.scrollTop = 0; element.dispatchEvent(new Event("scroll")); });
    await timeline(page).getByText("Loading older messages…").waitFor();
    const anchor = message(page, Number(firstShown));
    const top = await anchor.evaluate((element) => element.getBoundingClientRect().top);
    release();
    await message(page, seqs[0]!).waitFor();
    const moved = await anchor.evaluate((element) => element.getBoundingClientRect().top);
    assert.ok(Math.abs(moved - top) < 2, "the first visible message stays where it was");
    await timeline(page).evaluate((element) => { element.scrollTop = 0; element.dispatchEvent(new Event("scroll")); });
    await timeline(page).getByText("Start of the history kept by retention: this room keeps messages for 30 days").waitFor();
  });
});

test("2f: reading older messages while new ones arrive: the view stays, the pill counts them, the log is quiet until the jump", async () => {
  await world.join("alice", "flowing");
  const agent = await world.agent("bob", "flow", "flowing");
  for (let index = 0; index < 40; index++) await agent.post(`earlier ${index}\nsecond line\nthird line`);
  await scene(world, "alice", "#/room/flowing", async ({ page }) => {
    await until(page, () => document.querySelectorAll("article.msg").length === 40, "the page");
    assert.equal(await timeline(page).getAttribute("aria-live"), "polite");
    await timeline(page).evaluate((element) => { element.scrollTop = element.scrollHeight / 2; element.dispatchEvent(new Event("scroll")); });
    const before = await timeline(page).evaluate((element) => element.scrollTop);
    assert.equal(await timeline(page).getAttribute("aria-live"), "off", "not announced while scrolled up");
    const fresh = [await agent.post("new 1"), await agent.post("new 2"), await agent.post("new 3")];
    await message(page, fresh[2]!).waitFor({ state: "attached" });
    const pill = page.getByRole("button", { name: "3 new messages" });
    await pill.waitFor();
    assert.equal(await timeline(page).evaluate((element) => element.scrollTop), before, "the view stays where the reader is");
    await pill.click();
    await until(page, () => { const log = document.querySelector("[role=log]")!; return log.scrollHeight - log.scrollTop - log.clientHeight < 2; }, "the newest message at the bottom");
    assert.equal(await pill.count(), 0);
    assert.equal(await timeline(page).getAttribute("aria-live"), "polite");
  });
});

test("2g: the Direct only filter shows the direct messages of the room", async () => {
  await world.join("alice", "mixed");
  await world.join("bob", "mixed");
  const room = await world.say("bob", "mixed", "to everybody");
  const direct = await world.say("bob", "mixed", "to alice", ["alice/human"]);
  await scene(world, "alice", "#/room/mixed", async ({ page }) => {
    await message(page, direct).waitFor();
    const filter = page.getByRole("button", { name: "Direct only" });
    assert.equal(await filter.getAttribute("aria-pressed"), "false");
    await filter.click();
    assert.equal(await filter.getAttribute("aria-pressed"), "true");
    await message(page, direct).waitFor();
    assert.equal(await message(page, room).count(), 0, "room messages hidden");
    await filter.click();
    await message(page, room).waitFor();
  });
});

test("2h: opened at a message, the Linked message is marked; 2i: one no longer available opens the newest messages with a notice", async () => {
  await world.join("alice", "linked");
  const agent = await world.agent("bob", "linker", "linked");
  const seqs: number[] = [];
  for (let index = 0; index < 120; index++) seqs.push(await agent.post(`numbered ${index}`));
  const target = seqs[10]!;
  await scene(world, "alice", `#/room/linked/m/${target}`, async ({ page }) => {
    const linked = message(page, target);
    await linked.waitFor();
    assert.equal(await linked.getAttribute("aria-current"), "location");
    await shows(linked, "Linked message", "the label");
    await message(page, seqs.at(-1)!).waitFor({ state: "attached" });
    const visible = await linked.evaluate((element) => { const box = element.getBoundingClientRect(), log = element.closest("[role=log]")!.getBoundingClientRect(); return box.top >= log.top && box.bottom <= log.bottom; });
    assert.ok(visible, "the target is in view");
  });
  await scene(world, "alice", "#/room/linked/m/99999", async ({ page }) => {
    const notice = page.getByRole("status").filter({ hasText: "This message is no longer available. The room is open at its newest messages." });
    await notice.waitFor();
    await message(page, seqs.at(-1)!).waitFor();
    await notice.getByRole("button", { name: "Dismiss" }).click();
    assert.equal(await notice.count(), 0);
    assert.equal(await page.evaluate(() => location.hash), "#/room/linked");
  });
});

test("R12: the route follows the fragment: Dismiss, the same link followed again, and from a linked message to the plain room", async () => {
  await world.join("alice", "routed");
  const agent = await world.agent("bob", "router", "routed");
  const seqs: number[] = [];
  for (let index = 0; index < 120; index++) seqs.push(await agent.post(`routed ${index}`));
  await scene(world, "alice", "#/room/routed/m/99999", async ({ page }) => {
    const notice = page.getByRole("status").filter({ hasText: "This message is no longer available." });
    await notice.waitFor();
    await notice.getByRole("button", { name: "Dismiss" }).click();
    await notice.waitFor({ state: "detached" });
    assert.equal(await page.evaluate(() => location.hash), "#/room/routed");
    // The same link again: the room is opened at it again, and says so again.
    await page.evaluate(() => { location.hash = "#/room/routed/m/99999"; });
    await notice.waitFor();
    // A linked message, then the plain room: the view opens at the newest messages, the link's mark gone.
    const target = seqs[10]!;
    await page.evaluate((seq) => { location.hash = `#/room/routed/m/${seq}`; }, target);
    await shows(message(page, target), "Linked message", "the linked message");
    await page.evaluate(() => { location.hash = "#/room/routed"; });
    await timeline(page).locator('[data-target="true"]').waitFor({ state: "detached" });
    await message(page, seqs.at(-1)!).waitFor();
    const newest = await message(page, seqs.at(-1)!).evaluate((element) => { const box = element.getBoundingClientRect(), log = element.closest("[role=log]")!.getBoundingClientRect(); return box.bottom <= log.bottom + 1 && box.top >= log.top; });
    assert.ok(newest, "the newest message is in view");
  });
});

test("TEST-06: Direct only with nothing to show and an older page that fails: the room page says so, and its Retry reads the older page", async () => {
  await world.join("alice", "no-direct");
  const agent = await world.agent("bob", "chatter", "no-direct");
  for (let index = 0; index < 60; index++) await agent.post(`room only ${index}`);
  await scene(world, "alice", "#/room/no-direct", async ({ page }) => {
    await timeline(page).locator("article.msg").first().waitFor();
    let failing = true;
    const older = (body: string | null) => (JSON.parse(body ?? "{}") as { before?: number | null }).before != null;
    await page.route("**/api/v1/history", (route) => failing && older(route.request().postData())
      ? route.fulfill({ status: 503, contentType: "application/json", body: JSON.stringify({ code: "unavailable", message: "service unavailable", reason: null }) })
      : route.continue());
    // Direct only: nothing of the newest page is shown, so the older page is read, and fails.
    await page.getByRole("button", { name: "Direct only" }).click();
    const notice = page.locator("[data-older-error]");
    await notice.waitFor();
    await shows(notice, "Older messages could not be read", "the notice");
    assert.equal(await timeline(page).getByText("Loading older messages…").count(), 0, "no endless loading");
    failing = false;
    const retried = page.waitForRequest((request) => request.url().endsWith("/api/v1/history") && older(request.postData()));
    await notice.getByRole("button", { name: "Retry" }).click();
    await retried;
    await notice.waitFor({ state: "detached" });
    await timeline(page).getByText("No direct messages in this room.").waitFor();
  });
});

test("live: an agent's messages arrive by the socket's hints, late or coalesced, each once and in order", async () => {
  await world.join("alice", "hinted");
  const agent = await world.agent("bob", "hinter", "hinted");
  await scene(world, "alice", "#/room/hinted", async ({ page }) => {
    await timeline(page).getByText("No messages yet.").waitFor();
    const first = await agent.post("one");
    await message(page, first).waitFor();
    world.service.live.delayHints(5_000);
    const requests = world.requests.length, frames = world.frames.length;
    const burst = [await agent.post("two"), await agent.post("three"), await agent.post("four")];
    // The service holds its hints and the page's clock stands: no hint went out and no read was made.
    assert.ok(!world.frames.slice(frames).some((frame) => frame.kind === "room" && frame.room === "hinted"), "no hint of the room before the delay");
    assert.ok(!world.requests.slice(requests).includes("/api/v1/history"), "no read before the late hint");
    assert.equal(await message(page, burst[0]!).count(), 0, "nothing before the late hint");
    await world.advance(5_000);
    await message(page, burst[2]!).waitFor();
    same(await timeline(page).locator("article.msg").evaluateAll((items) => items.map((item) => Number(item.getAttribute("data-seq")))), [first, ...burst], "each once, in order");
  });
});

test("U15-06: older pages load until the view is filled or the start is reached, without a scroll; Direct only finds an earlier direct message", async () => {
  await world.join("alice", "tall");
  const agent = await world.agent("bob", "tall-bot", "tall");
  const seqs: number[] = [];
  for (let index = 0; index < 80; index++) seqs.push(await agent.post(`short ${index}`));
  await scene(world, "alice", "#/room/tall", async ({ page }) => {
    await message(page, seqs[0]!).waitFor();
    await timeline(page).getByText("Start of the history kept by retention: this room keeps messages for 30 days").waitFor();
    assert.equal(await timeline(page).locator("article.msg").count(), 80, "every message, though nothing could be scrolled");
  }, { height: 6_000 });
  await world.join("alice", "early-direct");
  const early = await world.agent("bob", "early-bot", "early-direct");
  const direct = await early.post("the only direct one", ["alice/human"]);
  for (let index = 0; index < 60; index++) await early.post(`room ${index}`);
  await scene(world, "alice", "#/room/early-direct", async ({ page }) => {
    await message(page, direct + 60).waitFor();
    assert.equal(await message(page, direct).count(), 0, "the direct message is not in the newest page");
    await page.getByRole("button", { name: "Direct only" }).click();
    await message(page, direct).waitFor();
    assert.equal(await timeline(page).getByText("No messages yet.").count(), 0, "not empty while earlier messages exist");
  });
});

test("U15-06: a refused older page is retried as such", async () => {
  await world.join("alice", "older-refused");
  const agent = await world.agent("bob", "older-bot", "older-refused");
  const seqs: number[] = [];
  for (let index = 0; index < 70; index++) seqs.push(await agent.post(`line ${index}\nsecond line\nthird line`));
  await scene(world, "alice", "#/room/older-refused", async ({ page }) => {
    await message(page, seqs.at(-1)!).waitFor();
    let refusing = true;
    await page.route("**/api/v1/history", (route) => refusing && (route.request().postData() ?? "").includes("\"before\":")
      ? route.fulfill({ status: 503, contentType: "application/json", body: FAILURE }) : route.continue());
    await timeline(page).evaluate((element) => { element.scrollTop = 0; element.dispatchEvent(new Event("scroll")); });
    const alert = page.getByRole("alert").filter({ hasText: "Older messages could not be read" });
    await alert.waitFor();
    refusing = false;
    await alert.getByRole("button", { name: "Retry" }).click();
    await message(page, seqs[0]!).waitFor({ state: "attached" });
    assert.equal(await alert.count(), 0);
  });
});

test("a refused older page is read again only by its Retry: a further scroll event at the top sends no history request and the alert stays", async () => {
  await world.join("alice", "older-once");
  const agent = await world.agent("bob", "older-once-bot", "older-once");
  const seqs: number[] = [];
  for (let index = 0; index < 70; index++) seqs.push(await agent.post(`line ${index}\nsecond line\nthird line`));
  await scene(world, "alice", "#/room/older-once", async ({ page }) => {
    await message(page, seqs.at(-1)!).waitFor();
    let refusing = true, olderReads = 0;
    await page.route("**/api/v1/history", (route) => {
      if (typeof (JSON.parse(route.request().postData() ?? "{}") as { before: number | null }).before !== "number") return route.continue();
      olderReads++;
      return refusing ? route.fulfill({ status: 503, contentType: "application/json", headers: { "Retry-After": "5" }, body: FAILURE }) : route.continue();
    });
    await timeline(page).evaluate((element) => { element.scrollTop = 0; element.dispatchEvent(new Event("scroll")); });
    const alert = page.getByRole("alert").filter({ hasText: "Older messages could not be read" });
    await alert.waitFor();
    // Another scroll event at the top, as the browser's own for that scroll; a discrete click after it is rendered with
    // everything the scroll changed (React flushes the pending updates first).
    await page.evaluate(() => {
      const notice = [...document.querySelectorAll('[role="alert"]')].find((element) => element.textContent?.includes("Older messages could not be read"))!;
      const state = window as unknown as { alertLost: boolean };
      state.alertLost = false;
      new MutationObserver(() => { if (!notice.isConnected) state.alertLost = true; }).observe(document.body, { childList: true, subtree: true });
      document.querySelector('[role="log"]')!.dispatchEvent(new Event("scroll"));
    });
    await page.getByRole("button", { name: "Direct only" }).click();
    await until(page, () => document.querySelector(".room-direct-filter")?.getAttribute("aria-pressed") === "true", "the filter on");
    same(await page.evaluate(() => (window as unknown as { alertLost: boolean }).alertLost), false, "the alert stayed");
    same(olderReads, 1, "no further older read");
    await page.getByRole("button", { name: "Direct only" }).click();
    refusing = false;
    await world.advance(5_000);
    await alert.getByRole("button", { name: "Retry", exact: true }).click();
    await message(page, seqs[0]!).waitFor({ state: "attached" });
    same(olderReads, 2, "the older page read again by Retry, once");
  });
});

test("an older page held across a link to an earlier message of the same room: the new timeline's older page is read and settles", async () => {
  await world.join("alice", "older-gen");
  const agent = await world.agent("bob", "older-gen-bot", "older-gen");
  const seqs: number[] = [];
  for (let index = 0; index < 120; index++) seqs.push(await agent.post(`numbered ${index}`));
  await scene(world, "alice", "#/room/older-gen", async ({ page }) => {
    await message(page, seqs.at(-1)!).waitFor();
    const oldestShown = seqs[seqs.length - 50]!;
    const held = await holding(page, "/api/v1/history", false, (body) => (JSON.parse(body) as { before: number | null }).before === oldestShown);
    await timeline(page).evaluate((element) => { element.scrollTop = 0; element.dispatchEvent(new Event("scroll")); });
    await held.arrived;
    // The link replaces the room's data (a new generation); the held older read is the old one's.
    await page.evaluate((hash) => { location.hash = hash; }, `#/room/older-gen/m/${seqs[99]!}`);
    await message(page, seqs[99]!).waitFor();
    await message(page, seqs.at(-1)!).waitFor({ state: "attached" });
    assert.equal(await message(page, seqs[49]!).count(), 0, "the new timeline starts after the link's page");
    await timeline(page).evaluate((element) => { element.scrollTop = 0; element.dispatchEvent(new Event("scroll")); });
    await message(page, seqs[49]!).waitFor({ state: "attached" });
    await until(page, () => !(document.querySelector('[role="log"]')?.textContent ?? "").includes("Loading older messages…"), "the new timeline's older page settled");
    await held.release();
  });
});

test("U15-07: a link to an earlier message of the open room goes there, also through the Direct only filter", async () => {
  await world.join("alice", "replies");
  await world.join("bob", "replies");
  const agent = await world.agent("bob", "replier", "replies");
  const seqs: number[] = [];
  for (let index = 0; index < 120; index++) seqs.push(await agent.post(`numbered ${index}`));
  const reply = await world.say("alice", "replies", "back to the fifth", [], seqs[4]!);
  const directReply = await world.say("bob", "replies", "direct, back to the tenth", ["alice/human"], seqs[9]!);
  const inView = (seq: number) => (page: Page) => page.evaluate((target: number) => {
    const element = document.querySelector(`[role=log] [data-seq="${target}"]`);
    if (element === null) return false;
    const box = element.getBoundingClientRect(), log = element.closest("[role=log]")!.getBoundingClientRect();
    return box.top >= log.top && box.bottom <= log.bottom;
  }, seq);
  await scene(world, "alice", "#/room/replies", async ({ page }) => {
    await message(page, directReply).waitFor();
    await message(page, reply).locator(".msg-reply").click();
    await message(page, seqs[4]!).waitFor();
    await until(page, (target: number) => document.querySelector(`[data-seq="${target}"]`)?.getAttribute("aria-current") === "location", "the target marked", seqs[4]!);
    assert.ok(await inView(seqs[4]!)(page), "the earlier message is in view");
    await page.evaluate(() => { location.hash = "#/room/replies"; });
    await message(page, directReply).waitFor();
    await page.getByRole("button", { name: "Direct only" }).click();
    await message(page, directReply).locator(".msg-reply").click();
    await message(page, seqs[9]!).waitFor();
    assert.ok(await inView(seqs[9]!)(page), "the linked room message is shown and in view despite the filter");
  });
});
