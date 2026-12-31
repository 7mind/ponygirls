/**
 * The participation rules of the second round (P2, P6, U16-11): a direct draft is never a room draft by subtraction, the
 * read mark never passes a message whose row was not in the viewport, and a join's completion acts only on the dialog or
 * form view that started it. What was sent is read from the service; no failure prints a message's text.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import { decodeUeba, encodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { RoomsResult } from "@ponygirls/blabber-api/blabber/api/RoomsResult.js";
import { historyRequest, markRequest } from "./wire.ts";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { actorOf } from "../../contract-suite/src/memory/service.ts";
import { openWorld, type World } from "./harness.ts";
import { composer, fillIn, operations, pendingIn, puller, says, send, textArea } from "./participants.ts";
import { displayEveryRow, handOver, holding, main, message, same, scene, shows, timeline, until } from "./scenes.ts";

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
    // U16-12: the proof is the service's record of the mark at the direct message, after its row entered the viewport.
    const marked = page.waitForResponse((response) => response.url().endsWith("/api/v1/read-mark") && markRequest(response.request()).seq >= direct);
    await message(page, direct).scrollIntoViewIfNeeded();
    await marked;
    assert.ok(world.service.log.some((call) => call.operation === "readMark" && call.account === "alice" && (call.request as { seq: number }).seq >= direct), "the service recorded the mark at the direct message");
    assert.ok(((await world.service.personClient(() => world.service.signIn("alice", undefined), actorOf("alice")).rooms(new AbortController().signal)).rooms
      .find((entry) => entry.room.id === "tall-room")!.readSeq ?? 0) >= direct, "the person's mark in the service's own room list");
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
    assert.equal(await message(page, roomLine).count(), 0, "the room message is hidden");
    assert.ok(await displayedThrough(page) < roomLine, "the mark stops before the hidden room message");
    await until(page, () => document.title.startsWith("(1) "), "the direct count stays lit");
    await page.getByRole("button", { name: "Direct only" }).click();
    await message(page, roomLine).waitFor();
    await until(page, (seq) => Number(document.querySelector('[role="log"]')?.getAttribute("data-displayed-through")) >= seq, "both displayed unfiltered", direct);
    await until(page, () => document.title === "filtered-room · Blabber", "the mark moved past both");
  });
});

/** The person's read mark of `room` in the service's own room list. */
async function readSeq(account: string, room: string): Promise<number> {
  const rooms = await world.service.personClient(() => world.service.signIn(account, undefined), actorOf(account)).rooms(new AbortController().signal);
  return rooms.rooms.find((entry) => entry.room.id === room)!.readSeq ?? 0;
}
/** The read marks of `account` in `room` the service received, in order. */
const marksIn = (account: string, room: string): number[] => world.service.log
  .filter((call) => call.operation === "readMark" && call.account === account && (call.request as { room: string }).room === room)
  .map((call) => (call.request as { seq: number }).seq);
const PAGE_SIZE = 50;

test("P6: more than a page of unread messages, the older page held: no mark until the older rows arrived and were displayed", async () => {
  await world.join("alice", "long-unread");
  const agent = await world.agent("bob", "chatty", "long-unread");
  const seqs: number[] = [];
  for (let index = 0; index < PAGE_SIZE + 10; index++) seqs.push(await agent.post(`unread ${index}`));
  const before = await readSeq("alice", "long-unread");
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    const older = await holding(page, "/api/v1/history", false, (request) => historyRequest(request).before !== undefined);
    await page.evaluate(() => { location.hash = "#/room/long-unread"; });
    await message(page, seqs.at(-1)!).waitFor();
    assert.equal(await message(page, seqs[0]!).count(), 0, "the oldest unread messages are not loaded");
    same(await displayEveryRow(page), before, "every loaded row displayed, the older page held: nothing counts as displayed past the mark");
    await older.arrived;
    same(marksIn("alice", "long-unread"), [], "no read mark while the region below the loaded rows is unread");
    const marked = page.waitForResponse((response) => response.url().endsWith("/api/v1/read-mark")
      && markRequest(response.request()).seq === seqs.at(-1));
    await older.release();
    await message(page, seqs[0]!).waitFor();
    // The rows are displayed one after the other from the oldest: the mark follows them, one request at a time.
    same(await displayEveryRow(page), seqs.at(-1), "once the older rows were displayed, everything is");
    await marked;
    same(marksIn("alice", "long-unread").at(-1), seqs.at(-1), "the service recorded the mark at the newest message");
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

test("U16-07: a room's Join dialog ends with the room's acts when the room is confirmed lost", async () => {
  await world.agent("alice", "worker", "lost-room");
  await world.join("alice", "kept-room");
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    const row = main(page).locator(".rl-row").filter({ has: page.locator(".cell-title", { hasText: /^#lost-room$/ }) });
    await row.getByRole("button", { name: "Join lost-room…" }).click();
    const dialog = page.getByRole("dialog", { name: "Join lost-room?" });
    await dialog.waitFor();
    // The room leaves this account's list (as retention would remove its last record): a fresh, authoritative list.
    await page.route("**/api/v1/rooms", async (route) => {
      const answer = await route.fetch();
      const list = decodeUeba(RoomsResult.binCodec(), await answer.body());
      const body = Buffer.from(encodeUeba(RoomsResult.binCodec(), new RoomsResult(list.rooms.filter((entry) => entry.room.id !== "lost-room"))));
      const headers = { ...answer.headers(), "content-length": String(body.byteLength) };
      // A read the page aborted meanwhile (a newer epoch reads the list again) cannot be fulfilled; nothing else may fail.
      await handOver(route, () => route.fulfill({ response: answer, headers, body }));
    });
    await world.say("alice", "kept-room", "a commit that makes the page read its list again");
    await dialog.waitFor({ state: "detached" });
    // The loss reads the list again, through the route as well: the list after the loss is without the lost room.
    await main(page).locator(".rl-row").filter({ has: page.locator(".cell-title", { hasText: /^#kept-room$/ }) }).waitFor();
    assert.equal(await row.count(), 0, "the list read after the loss is the route's: without the lost room");
  });
});

test("P9, U16-05: a second tab opened with the same credential leaves the first tab's data, draft and unconfirmed send untouched and causes no read there", async () => {
  await world.join("alice", "two-tabs");
  await scene(world, "alice", "#/room/two-tabs", async ({ page, context, errors }) => {
    await composer(page).waitFor();
    await page.route(SAY, async (route) => { await route.fetch(); await route.abort("connectionreset"); });
    await fillIn(textArea(page), "unconfirmed");
    await textArea(page).press("Enter");
    await pendingIn(page, "uncertain").waitFor();
    await page.unroute(SAY);
    await fillIn(textArea(page), "a draft in the first tab");
    const firstTabReads: string[] = [];
    page.on("request", (request) => { if (new URL(request.url()).pathname.startsWith("/api/v1/whoami")) firstTabReads.push(request.url()); });
    // A listener of the test's own on the channel, created after the page's: a message reaches the page's object first.
    const received = page.evaluate(() => new Promise<unknown>((resolve) => {
      const channel = new BroadcastChannel("blabber.identity");
      channel.onmessage = (event) => { channel.close(); resolve(event.data); };
    }));
    const second = await world.tab(context, errors, 0);
    await second.goto(`${world.origin}/#/room/two-tabs`);
    await composer(second).waitFor();
    const notice = await received as { kind: string; userId?: string; tokenId?: string };
    same([notice.kind, notice.userId, typeof notice.tokenId, Object.keys(notice).sort()], ["identity", "alice", "string", ["kind", "tokenId", "userId"]], "P9.2: the ids only");
    // One render of the page after the notice was handled (React schedules through a MessageChannel, not the clock).
    await page.evaluate(() => new Promise((resolve) => { const channel = new MessageChannel(); channel.port1.onmessage = () => resolve(null); channel.port2.postMessage(null); }));
    same(firstTabReads.length, 0, "no identity read in the first tab");
    await pendingIn(page, "uncertain").waitFor();
    same(await textArea(page).inputValue(), "a draft in the first tab", "the draft untouched");
    assert.ok((await page.getByRole("log").locator("article").count()) > 0, "the data untouched");
  });
});
