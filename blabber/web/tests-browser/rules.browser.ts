/**
 * The participation rules of the second round (P2, P6, U16-11): a direct draft is never a room draft by subtraction, the
 * read mark never passes a message whose row was not in the viewport, and a join's completion acts only on the dialog or
 * form view that started it. What was sent is read from the service; no failure prints a message's text.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { openWorld, type World } from "./harness.ts";
import { composer, fillIn, operations, pendingIn, puller, says, send, textArea } from "./participants.ts";
import { main, message, same, scene, shows, timeline, until } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const displayedThrough = async (page: Page): Promise<number> => Number(await timeline(page).getAttribute("data-displayed-through"));
const SAY = "**/api/v1/say";

test("P6, U16-10: a tall card of the person's below a new direct message: the message stays unread until its row is in the viewport", async () => {
  await world.join("alice", "tall-room");
  const talker = await puller(world, "bob", "talker", "tall-room", { activity: Activity.Idle });
  await scene(world, "alice", "#/room/tall-room", async ({ page }) => {
    await composer(page).waitFor();
    // A message whose answer is lost: its card stays below everything the timeline reads, as tall as the view.
    await page.route(SAY, async (route) => { await route.fetch(); await route.abort("connectionreset"); });
    await fillIn(textArea(page), Array.from({ length: 80 }, (_, index) => `line ${index}`).join("\n"));
    await textArea(page).press("Enter");
    await pendingIn(page, "uncertain").waitFor();
    await page.unroute(SAY);
    const marks = operations(world, "alice", "readMark");
    const direct = await talker.post("for alice, above the tall card", ["alice/human"]);
    await message(page, direct).waitFor();
    assert.ok(await displayedThrough(page) < direct, "the direct message, out of the viewport, is not counted as displayed");
    assert.ok(await message(page, direct).evaluate((row) => {
      const box = row.closest('[role="log"]')!.getBoundingClientRect(), rect = row.getBoundingClientRect();
      return !(rect.bottom > box.top && rect.top < box.bottom);
    }), "its row is indeed out of the viewport");
    same(operations(world, "alice", "readMark"), marks, "no read mark for it");
    await message(page, direct).scrollIntoViewIfNeeded();
    await until(page, (seq) => Number(document.querySelector('[role="log"]')?.getAttribute("data-displayed-through")) >= seq, "displayed once in the viewport", direct);
    await until(page, () => document.title === "tall-room · Blabber", "the read mark moved past it: the direct count gone");
  }, { height: 700 });
});

test("P6: under Direct only the mark stops before the first hidden unread message; the direct count stays until the room is seen unfiltered", async () => {
  await world.join("alice", "filtered-room");
  const talker = await puller(world, "bob", "talker", "filtered-room", { activity: Activity.Idle });
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await main(page).getByRole("link", { name: /filtered-room/ }).waitFor();
    const roomLine = await talker.post("a room message");
    const direct = await talker.post("a direct one", ["alice/human"]);
    // The filter on before the room message is ever shown: the history is held until the filter is on.
    let release: () => void = () => undefined;
    const held = new Promise<void>((resolve) => { release = resolve; });
    await page.route("**/api/v1/history", async (route) => { await held; await route.continue(); });
    await page.evaluate(() => { location.hash = "#/room/filtered-room"; });
    await page.getByRole("button", { name: "Direct only" }).click();
    release();
    await message(page, direct).waitFor();
    await page.unroute("**/api/v1/history");
    assert.equal(await message(page, roomLine).count(), 0, "the room message is hidden");
    assert.ok(await displayedThrough(page) < roomLine, "the mark stops before the hidden room message");
    await until(page, () => document.title.startsWith("(1) "), "the direct count stays lit");
    await page.getByRole("button", { name: "Direct only" }).click();
    await message(page, roomLine).waitFor();
    await until(page, (seq) => Number(document.querySelector('[role="log"]')?.getAttribute("data-displayed-through")) >= seq, "both displayed unfiltered", direct);
    await until(page, () => document.title === "filtered-room · Blabber", "the mark moved past both");
  });
});

test("P2, U16-02: removing the last recipient, and clearing a direct reply with nobody preset, leave a direct draft; only an explicit choice sends to the room", async () => {
  await world.join("alice", "p2-room");
  const agent = await puller(world, "bob", "agent", "p2-room", { activity: Activity.Idle });
  const flaky = await puller(world, "bob", "flaky", "p2-room");
  const lonely = await flaky.post("only for alice", ["alice/human"]);
  await flaky.detach();
  await scene(world, "alice", "#/room/p2-room", async ({ page }) => {
    await message(page, lonely).waitFor();
    await page.getByRole("button", { name: `Actions for ${agent.handle}` }).click();
    await page.getByRole("menu", { name: `Actions for ${agent.handle}` }).getByRole("menuitem", { name: "Message directly" }).click();
    await fillIn(textArea(page), "private words");
    await composer(page).getByRole("button", { name: `Remove ${agent.handle} from recipients` }).click();
    await shows(composer(page).locator(".composer-why"), "Choose a recipient, or the room", "the last recipient removed");
    same(await textArea(page).getAttribute("placeholder"), "Direct message", "still a direct message");
    await textArea(page).press("Enter");
    // An empty direct reply cleared by Escape stays direct too.
    await message(page, lonely).hover();
    await message(page, lonely).getByRole("button", { name: `Reply to message ${lonely}` }).click();
    await textArea(page).press("Escape");
    assert.equal(await composer(page).locator(".composer-reply").count(), 0, "the reference cleared");
    await shows(composer(page).locator(".composer-why"), "Choose a recipient, or the room", "the reply cleared");
    assert.equal(await send(page).isDisabled(), true, "Send disabled");
    await textArea(page).press("Enter");
    same(says(world, "alice", "p2-room").length, 0, "the service received nothing");
    await composer(page).getByRole("button", { name: "Choose the room: everyone in p2-room" }).click();
    await textArea(page).press("Enter");
    await until(page, () => document.querySelector(".msg-outlook") !== null, "sent");
    same(says(world, "alice", "p2-room").map((request) => request.to), [[]], "to the room, chosen explicitly");
  });
});

test("U16-11: a join's completion acts only on its own dialog and form view: a later dialog and a later navigation stay", async () => {
  await world.agent("alice", "worker", "join-one");
  await world.agent("alice", "worker", "join-two");
  await world.join("alice", "elsewhere-room");
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    const row = (room: string) => main(page).locator(".rl-row").filter({ has: page.locator(".cell-title", { hasText: new RegExp(`^#${room}$`) }) });
    await row("join-one").waitFor();
    let release: () => void = () => undefined;
    const held = new Promise<void>((resolve) => { release = resolve; });
    await page.route("**/api/v1/join", async (route) => { await held; await route.continue(); });
    await row("join-one").getByRole("button", { name: "Join join-one…" }).click();
    await page.getByRole("dialog", { name: "Join join-one?" }).getByRole("button", { name: "Join", exact: true }).click();
    await page.keyboard.press("Escape");
    await page.getByRole("dialog", { name: "Join join-one?" }).waitFor({ state: "detached" });
    await row("join-two").getByRole("button", { name: "Join join-two…" }).click();
    const second = page.getByRole("dialog", { name: "Join join-two?" });
    await fillIn(second.getByLabel("About, shown in the roster (optional)"), "kept while the first completes");
    release();
    await shows(row("join-one").locator(".rl-marks"), "joined", "the first join completed and the list says so");
    assert.equal(await second.isVisible(), true, "the second dialog stays open");
    same(await second.getByLabel("About, shown in the roster (optional)").inputValue(), "kept while the first completes", "with what was typed");
    await page.keyboard.press("Escape");
    // The form: the person goes to another room before the join completes; the page stays there.
    let releaseForm: () => void = () => undefined;
    const heldForm = new Promise<void>((resolve) => { releaseForm = resolve; });
    await page.unroute("**/api/v1/join");
    await page.route("**/api/v1/join", async (route) => { await heldForm; await route.continue(); });
    const form = page.getByRole("form", { name: "Join or create a room" });
    await fillIn(form.getByLabel("Room id"), "formed-room");
    await form.getByRole("button", { name: "Join", exact: true }).click();
    await page.evaluate(() => { location.hash = "#/room/elsewhere-room"; });
    await page.getByRole("heading", { name: "elsewhere-room", level: 1 }).waitFor();
    releaseForm();
    await until(page, () => [...document.querySelectorAll(".rail-room .rail-name")].some((name) => name.textContent === "formed-room"), "the join completed (the rail lists the room)");
    same(await page.evaluate(() => location.hash), "#/room/elsewhere-room", "the later navigation stays");
    await page.unroute("**/api/v1/join");
  });
});
