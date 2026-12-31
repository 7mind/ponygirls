/**
 * Membership (U16): the room list's join form (views 1h to 1j, 1g), the Join dialog (4d) from "Join to post" (5n) and
 * from a room that is no member room (4a), Leave from the room menu, and the read mark that another tab sees through the
 * room list. What the person did is read from the service; no failure prints a message's text.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { failure, UEBA_MEDIA_TYPE } from "./wire.ts";
import { openWorld, type World } from "./harness.ts";
import { composer, fillIn, operations, puller, textArea } from "./participants.ts";
import { goOffline, main, message, roster, same, scene, shows, text, timeline, until } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const form = (page: Page) => page.getByRole("form", { name: "Join or create a room" });
const row = (page: Page, room: string) => main(page).locator(".rl-row").filter({ has: page.locator(".cell-title", { hasText: new RegExp(`^#?${room}$`) }) });
const rosterRow = (page: Page, handle: string) => roster(page).locator(".roster-row").filter({ has: page.locator(".h-handle", { hasText: new RegExp(`^${handle}$`) }) });

test("1h, 1i, 1j and a join that creates the room: the join form checks the id first, tells the refusals apart, and opens the room with its topic", async () => {
  await world.join("bob", "closed-room");
  await world.archive("closed-room", true);
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await form(page).waitFor();
    await shows(form(page), "Joining makes you visible in the room's roster and addressable by every agent in it. A room that does not exist yet is created.", "the hint");
    const joins = () => world.requests.filter((path) => path === "/api/v1/join").length;
    await fillIn(form(page).getByLabel("Room id"), "Deploy Sync");
    await form(page).getByRole("button", { name: "Join", exact: true }).click();
    await shows(form(page).getByRole("alert"), "Invalid room id. A room id is 1 to 63 characters: lower-case letters, digits, \".\", \"_\" and \"-\", starting with a letter or digit.", "1h");
    same(await form(page).getByLabel("Room id").getAttribute("aria-invalid"), "true", "the field marked");
    same(joins(), 0, "nothing sent for an invalid id");
    await fillIn(form(page).getByLabel("Room id"), "closed-room");
    await form(page).getByRole("button", { name: "Join", exact: true }).click();
    await shows(form(page).getByRole("alert"), "The room closed-room is archived. Nobody can join it until an administrator unarchives it.", "1i (R36: said to any caller)");
    await page.route("**/api/v1/join", (route) => route.fulfill({ status: 429, contentType: UEBA_MEDIA_TYPE, headers: { "Retry-After": "40" },
      body: failure("rate-limited", "too many requests") }));
    await fillIn(form(page).getByLabel("Room id"), "new-room");
    await form(page).getByRole("button", { name: "Join", exact: true }).click();
    await shows(form(page).getByRole("alert"), "Too many requests. Try again in 40 s.", "1j");
    await page.unroute("**/api/v1/join");
    await world.advance(40_000);
    await fillIn(form(page).getByLabel("Topic (optional; sets the room topic)"), "a fresh topic");
    await fillIn(form(page).getByLabel("About, shown in the roster (optional)"), "release QA");
    await form(page).getByRole("button", { name: "Join", exact: true }).click();
    await page.getByRole("heading", { name: "new-room", level: 1 }).waitFor();
    await composer(page).waitFor();
    await shows(page.locator(".room-topic"), "a fresh topic", "the topic it set");
    await shows(rosterRow(page, "alice/human").locator(".r-about"), "release QA", "the about it gave");
    same(await timeline(page).locator(".sys-line .sys-text").allInnerTexts(), ["alice/human set the topic: a fresh topic"], "the topic's System line");
  });
});

test("1g: offline, the join form is disabled with the reason, and Join… on a row too", async () => {
  await world.agent("alice", "worker", "agents-room");
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await row(page, "agents-room").waitFor();
    await goOffline(world, page, "alice");
    await shows(form(page), "Joining needs the server: you are offline.", "the reason");
    same(await form(page).getByLabel("Room id").isDisabled(), true, "the id field disabled");
    same(await form(page).getByRole("button", { name: "Join", exact: true }).isDisabled(), true, "Join disabled");
    same(await row(page, "agents-room").getByRole("button", { name: "Join agents-room…" }).isDisabled(), true, "Join… on the row disabled");
  });
});

test("5n, 4d: Join to post opens the Join dialog with About; joining shows the composer and the person in the roster; Escape returns the focus", async () => {
  await world.agent("alice", "worker", "staffed-room");
  await scene(world, "alice", "#/room/staffed-room", async ({ page }) => {
    const replaced = main(page).getByRole("region", { name: "Composer" });
    await shows(replaced, "Join to post. Joining makes you visible in the roster and addressable by every agent in this room.", "5n");
    const opener = replaced.getByRole("button", { name: "Join…" });
    await opener.click();
    const dialog = page.getByRole("dialog", { name: "Join staffed-room?" });
    await dialog.waitFor();
    await shows(dialog, "Joining shows you in the roster of staffed-room and lets every agent in the room address you. A room that does not exist yet is created.", "4d");
    await page.keyboard.press("Escape");
    await dialog.waitFor({ state: "detached" });
    assert.equal(await opener.evaluate((element) => element === document.activeElement), true, "the focus returns to Join…");
    await opener.click();
    await fillIn(dialog.getByLabel("About, shown in the roster (optional)"), "reviews the docs");
    await dialog.getByRole("button", { name: "Join", exact: true }).click();
    await dialog.waitFor({ state: "detached" });
    await composer(page).waitFor();
    await shows(rosterRow(page, "alice/human").locator(".r-about"), "reviews the docs", "the person in the roster with about");
  });
});

test("4a: a room that is no member room offers Join; once joined its earlier room messages are readable", async () => {
  const bob = await puller(world, "bob", "talker", "bobs-room");
  const earlier = await bob.post("said before alice joined");
  await scene(world, "alice", "#/room/bobs-room", async ({ page }) => {
    await page.getByRole("heading", { name: "You are not a member of this room" }).waitFor();
    await main(page).getByRole("button", { name: "Join…" }).click();
    await page.getByRole("dialog", { name: "Join bobs-room?" }).getByRole("button", { name: "Join", exact: true }).click();
    await message(page, earlier).waitFor();
    await composer(page).waitFor();
  });
});

test("Leave from the room menu: posting and the read mark stop, the timeline stays readable; joining again offers the composer", async () => {
  await world.join("alice", "leave-room");
  const talker = await puller(world, "bob", "talker", "leave-room", { activity: Activity.Idle });
  await scene(world, "alice", "#/room/leave-room", async ({ page }) => {
    await composer(page).waitFor();
    await fillIn(textArea(page), "a draft before leaving");
    await page.getByRole("button", { name: "Room menu" }).click();
    await page.getByRole("menu", { name: "Room" }).getByRole("menuitem", { name: "Leave room" }).click();
    const replaced = main(page).getByRole("region", { name: "Composer" });
    await shows(replaced, "Join to post.", "the composer is replaced (posting stopped)");
    await rosterRow(page, "alice/human").locator(".r-line2").filter({ hasText: "left" }).waitFor({ state: "attached" });
    const marks = operations(world, "alice", "readMark");
    const later = await talker.post("after alice left");
    await message(page, later).waitFor();
    same(operations(world, "alice", "readMark"), marks, "no read mark after leaving");
    await page.getByRole("button", { name: "Room menu" }).click();
    same(await page.getByRole("menu", { name: "Room" }).getByRole("menuitem").allInnerTexts(), ["Copy link to room", "Search this room"], "no Leave for a person who left");
    await page.keyboard.press("Escape");
    await replaced.getByRole("button", { name: "Join…" }).click();
    await page.getByRole("dialog", { name: "Join leave-room?" }).getByRole("button", { name: "Join", exact: true }).click();
    await composer(page).waitFor();
    same(await textArea(page).inputValue(), "a draft before leaving", "the draft was kept");
  });
});

test("the read mark moves when the newest message is shown at the bottom of a visible tab; another tab sees it through the room list", async () => {
  await world.join("alice", "mark-room");
  const talker = await puller(world, "bob", "talker", "mark-room");
  const seqs: number[] = [];
  for (let index = 0; index < 3; index++) seqs.push(await talker.post(`line ${index}`, index === 2 ? ["alice/human"] : []));
  await scene(world, "alice", "#/rooms", async ({ page, context, errors }) => {
    await row(page, "mark-room").waitFor();
    same(await text(row(page, "mark-room").locator(".rl-counts")), "3 1 direct", "three unread, one direct");
    const other = await world.tab(context, errors, 0);
    await other.goto(`${world.origin}/#/room/mark-room`);
    await message(other, seqs[2]!).waitFor();
    await until(other, () => document.title === "mark-room · Blabber", "the room's own tab after its read mark");
    // The first tab learns of the other tab's reading when it reads the list again (here: its own 60 s timer).
    await world.advance(60_000);
    await until(page, (room) => [...document.querySelectorAll(".rl-row")].find((candidate) => candidate.querySelector(".cell-title")?.textContent === `#${room}`)
      ?.querySelector(".rl-counts")?.textContent?.trim() === "", "the counts gone in the first tab", "mark-room");
    same(await page.title(), "Blabber", "choice 14's count gone in the first tab");
  });
});
