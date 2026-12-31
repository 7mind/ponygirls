/**
 * The room list (U15): views 1b to 1g (1a in shell.browser.ts; the join form and 1h to 1k belong to U16 and U17), the rail,
 * the title count (choice 14).
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import { failure, UEBA_MEDIA_TYPE } from "./wire.ts";
import { openWorld, type World } from "./harness.ts";
import { goOffline, lacks, main, same, scene, shows, text } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const FAILURE = failure("unavailable", "service unavailable");
const row = (page: import("playwright-core").Page, room: string) => main(page).locator(".rl-row").filter({ has: page.getByRole("link", { name: room, exact: true }) });

test("1b, 1c, 1d: joined, not joined and archived rooms; the two counts with 999+; activity the account may not see changes nothing", async () => {
  await world.join("alice", "deploy-sync", { topic: "release 2.4" });
  await world.join("bob", "deploy-sync");
  await world.join("carol", "deploy-sync");
  const reviewer = await world.agent("bob", "reviewer", "deploy-sync");
  await reviewer.post("unread one");
  await reviewer.post("unread two");
  await reviewer.post("to alice", ["alice/human"]);
  await world.agent("alice", "worker", "agents-only");
  await world.join("alice", "old-plans");
  await world.archive("old-plans", true);
  await world.join("alice", "incident-review");
  const flood = await world.agent("bob", "flood", "incident-review");
  for (let index = 0; index < 1001; index++) await flood.post(`page ${index}`, ["alice/human"]);
  // Attached now: online within the presence window (the flood took the service's clock through many minutes).
  await world.agent("carol", "fresh", "deploy-sync");
  // 1d: a direct message between two other accounts, later than everything alice may see: no count, no time of it.
  await world.say("bob", "deploy-sync", "bob to carol only", ["carol/human"]);
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await row(page, "deploy-sync").waitFor();
    same(await text(row(page, "deploy-sync").locator(".rl-marks")), "joined", "a joined room");
    same(await text(row(page, "deploy-sync").locator(".rl-topic")), "release 2.4", "its topic");
    same(await text(row(page, "deploy-sync").locator(".rl-counts")), "3 1 direct", "unread and, apart, unread direct");
    same(await text(row(page, "deploy-sync").locator(".rl-online")), "0 people · 1 agents online", "who is online");
    same(await text(row(page, "agents-only").locator(".rl-marks")), "not joined", "the account's agent is there, the person is not");
    same(await text(row(page, "agents-only").locator(".rl-counts")), "Join…", "no counts for a room not joined; Join… on its row (N12)");
    same(await text(row(page, "incident-review").locator(".rl-counts")), "999+ 999+ direct", "both counts stop at 1000");
    const archived = main(page).locator("details.rl-group");
    same(await text(archived.locator("summary")), "Archived rooms · 1", "the archived group");
    assert.equal(await archived.getAttribute("open"), null, "collapsed");
    await archived.locator("summary").click();
    same(await text(row(page, "old-plans").locator(".rl-marks")), "not joined archived by operator", "who archived it; the person was detached");
    same(await text(main(page).locator(".list-end")), "End of list · 4 rooms", "the end marker");
    assert.equal(await page.title(), "(999+) Blabber", "choice 14: the direct messages to the person over all rooms");
    same(await text(row(page, "deploy-sync").locator(".rl-last")), "last message 14:00", "1d: the time of the last message alice may see");
    await page.getByRole("button", { name: /^Rooms/ }).click();
    const switcher = page.getByRole("menu", { name: "Switch room" });
    same(await switcher.getByRole("menuitem").allInnerTexts().then((items) => items.map((item) => item.replace(/\s+/g, " ").trim())),
      ["agents-only", "deploy-sync 3", "incident-review 999+", "All rooms", "Connect an agent"], "the switcher: open rooms with their counts");
  });
});

test("1e: loading; 1f: an error with Retry keeps the rows read before", async () => {
  await world.join("alice", "listed");
  await scene(world, "alice", "#/connect", async ({ page }) => {
    let release: () => void = () => undefined;
    const held = new Promise<void>((resolve) => { release = resolve; });
    await page.route("**/api/v1/rooms", async (route) => { await held; await route.continue(); });
    await page.reload();
    await page.evaluate(() => { location.hash = "#/rooms"; });
    await main(page).locator(".rl-sk").first().waitFor();
    await page.getByText("Loading rooms…").waitFor({ state: "attached" });
    release();
    await row(page, "listed").waitFor();
    // The held route stays, passing through (the socket's read of the list may still be in it); this one answers before it.
    let failing = true;
    // No Retry-After: the subject is the notice and its Retry, not the pause (P5's own cases).
    await page.route("**/api/v1/rooms", (route) => failing ? route.fulfill({ status: 503, contentType: UEBA_MEDIA_TYPE, body: FAILURE }) : route.continue());
    await world.advance(60_000);
    const alert = page.getByRole("alert").filter({ hasText: "The room list could not be read" });
    await alert.waitFor();
    await shows(alert, "The server answered with an error. The rooms below are from 14:00:", "the time of the rows");
    await row(page, "listed").waitFor();
    failing = false;
    await alert.getByRole("button", { name: "Retry" }).click();
    await alert.waitFor({ state: "detached" });
  });
});

test("1g: offline: rows stay, marked stale, with Reconnect; the connection comes back", async () => {
  await world.join("alice", "while-offline");
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await row(page, "while-offline").waitFor();
    await goOffline(world, page, "alice");
    const notice = page.getByRole("status").filter({ hasText: "Offline" }).filter({ hasText: "may be out of date" });
    await notice.waitFor();
    await shows(notice, "The list below is from 14:00:", "the time of the rows");
    assert.equal(await main(page).locator("section.rooms-list.is-stale").count(), 1, "the rows are marked stale");
    await row(page, "while-offline").waitFor();
    world.liveDown = false;
    await notice.getByRole("button", { name: "Reconnect" }).click();
    await page.locator('button.conn[data-state="connected"]').waitFor();
    await notice.waitFor({ state: "detached" });
    await lacks(main(page), "may be out of date", "the offline notice");
  });
});
