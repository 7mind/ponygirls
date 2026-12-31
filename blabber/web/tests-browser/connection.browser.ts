/**
 * The connection (U15): connecting, live, reconnecting with the countdown to the next attempt (3a), offline with Reconnect
 * (3b), update required (3c), a dropped socket followed by catching up without a gap or a duplicate, and a person's
 * presence by the socket's reports (R31). Signed out (3d) and another account (3e) are in shell.browser.ts.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import { encodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { EPOCH, openWorld, PASSWORD, type World } from "./harness.ts";
import { bar, freshHeartbeat, goOffline, indicator, message, nextAttempt, roster, same, scene, shows, text, timeline, toNextAttempt, until } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const seqsShown = (page: import("playwright-core").Page) => timeline(page).locator("article.msg").evaluateAll((items) => items.map((item) => Number(item.getAttribute("data-seq"))));

test("connecting, then live; the socket drops: reconnecting with the countdown; back, it catches up without a gap or a duplicate", async () => {
  await world.join("alice", "steady");
  const agent = await world.agent("bob", "steady-bot", "steady");
  const first = await agent.post("before the drop");
  await scene(world, "alice", "#/room/steady", async ({ page }) => {
    await message(page, first).waitFor();
    same([await indicator(page).getAttribute("data-state"), await indicator(page).getAttribute("aria-label")], ["connecting", "Connection: Connecting…"], "connecting");
    world.releaseLive();
    await page.locator('button.conn[data-state="connected"]').waitFor();
    assert.equal(await bar(page).count(), 0, "no bar while live");
    world.liveDown = true;
    world.service.live.closeSockets("alice", 1013);
    const reconnecting = bar(page).filter({ hasText: "Reconnecting…" });
    await reconnecting.waitFor();
    assert.match(await text(reconnecting), /^Reconnecting… Last update 14:00:\d\d\.$/, "3a: the bar with the time of the last update");
    const away = [await agent.post("while away 1"), await agent.post("while away 2")];
    await indicator(page).click();
    const popover = page.getByRole("region", { name: "Connection details" });
    await shows(popover, "Next attempt", "the countdown");
    // The back-off doubles: run attempts until a wait of a few seconds, then watch it count down second by second.
    let start = await nextAttempt(page);
    for (let step = 0; step < 10 && start !== null && start < 3; step++) { await toNextAttempt(page); start = await nextAttempt(page); }
    assert.ok(start !== null && start >= 3, "a wait of seconds to the next attempt");
    await page.clock.runFor(1_000);
    await until(page, (was) => (/Next attempt\s*in (\d+) s/.exec(document.querySelector("section.conn-popover")?.textContent ?? "")?.[1] ?? "") === String(was - 1), "one second less", start);
    assert.equal(await message(page, away[0]!).count(), 0, "nothing arrives while the socket is down");
    world.liveDown = false;
    await toNextAttempt(page);
    await page.locator('button.conn[data-state="connected"]').waitFor();
    await page.keyboard.press("Escape");
    await message(page, away[1]!).waitFor();
    same(await seqsShown(page), [first, ...away], "no gap and no duplicate");
    await reconnecting.waitFor({ state: "detached" });
  }, { holdLive: true });
});

test("3b: offline with Reconnect: the bar, the roster marked possibly out of date; Reconnect brings the page back", async () => {
  await world.join("alice", "unplugged");
  await world.agent("bob", "unplugged-bot", "unplugged");
  await scene(world, "alice", "#/room/unplugged", async ({ page }) => {
    await roster(page).locator(".roster-row .h-handle").filter({ hasText: "bob/unplugged-bot" }).waitFor();
    await goOffline(world, page, "alice");
    const offline = bar(page).filter({ hasText: "Offline." });
    await offline.waitFor();
    assert.match(await text(offline), /^Offline\. Last update 14:00:\d\d; what you see may be out of date\. Reconnect$/, "3b: the bar");
    await shows(roster(page), "Possibly out of date: last read 14:00:", "7h: the roster marked stale");
    world.liveDown = false;
    await offline.getByRole("button", { name: "Reconnect" }).click();
    await page.locator('button.conn[data-state="connected"]').waitFor();
    await offline.waitFor({ state: "detached" });
  });
});

const UPDATED = { status: 200, contentType: UEBA_MEDIA_TYPE, body: Buffer.from(encodeUeba(VersionInfo.binCodec(), new VersionInfo("0.3.0", "0.3.0", ["0.3.0"]))) };

test("3c: after a reconnect the server no longer serves this page's version: update required, with Reload", async () => {
  await world.join("alice", "updated");
  await scene(world, "alice", "#/room/updated", async ({ page }) => {
    await page.locator('button.conn[data-state="connected"]').waitFor();
    await page.route("**/api/versions", (route) => route.fulfill(UPDATED));
    world.service.live.closeSockets("alice", 1013);
    await page.locator('button.conn[data-state="reconnecting"]').waitFor();
    await indicator(page).click();
    await toNextAttempt(page);
    const update = bar(page).filter({ hasText: "Blabber was updated." });
    await update.waitFor();
    same(await text(update), "Blabber was updated. Reload to update; this page's version is no longer served. Reload", "3c: the bar");
    assert.equal(await update.getByRole("button", { name: "Reload" }).count(), 1);
  });
});

test("presence (R31): a visible tab showing the room is the person's report; leaving the room ends it at once", async () => {
  await world.join("alice", "present");
  await world.join("bob", "present");
  await scene(world, "bob", "#/room/present", async ({ page: bobs }) => {
    const aliceRow = roster(bobs).locator(".roster-row").filter({ has: bobs.locator(".h-handle", { hasText: "alice/human" }) });
    await aliceRow.waitFor();
    assert.match(await text(aliceRow.locator(".r-line2")), /^away/, "alice has no tab open");
    const { context, page } = await world.context();
    try {
      await world.signIn(context, "alice");
      await page.goto(`${world.origin}/#/room/present`);
      await page.locator('button.conn[data-state="connected"]').waitFor();
      await shows(aliceRow, "has the room open", "alice's report reaches bob's roster");
      await page.evaluate(() => { location.hash = "#/rooms"; });
      await until(bobs, () => /away since \d\d:\d\d/.test([...document.querySelectorAll(".roster-row")].find((row) => row.textContent?.includes("alice/human"))?.textContent ?? ""), "alice away in bob's roster");
    } finally { await context.close(); }
  });
});

test("U15-05: an opted-in plain-HTTP origin that is no loopback (not a secure context): sign-in, then a live heartbeat", async () => {
  await world.join("alice", "insecure");
  const { context, page, errors } = await world.context();
  try {
    await page.goto(`${world.insecureOrigin}/#/room/insecure`);
    await page.locator("form[data-account-login]").waitFor();
    same(await page.evaluate(() => [window.isSecureContext, typeof crypto.randomUUID]), [false, "undefined"], "no secure context, no randomUUID");
    await page.getByLabel("Username", { exact: true }).fill("alice");
    await page.getByLabel("Password", { exact: true }).fill(PASSWORD);
    await page.getByRole("button", { name: "Sign in", exact: true }).click();
    await page.getByRole("heading", { name: "insecure" }).waitFor();
    await page.locator('button.conn[data-state="connected"]').waitFor();
    const upgrades = world.requests.filter((path) => path === "/api/v1/live").length;
    // Past the service's own heartbeat (30 s, answered by the browser) and three of the page's pings.
    const probe = world.probe(page);
    await world.advance(30_000);
    const ping = await probe.answered(EPOCH + 30_000);
    assert.ok(ping.clientTs >= EPOCH + 30_000, "the ping of the last step has its pong on this tab's socket");
    await freshHeartbeat(page);
    assert.equal(world.requests.filter((path) => path === "/api/v1/live").length, upgrades, "no new socket: the heartbeat kept the first");
    assert.equal(errors.length, 0, "no page error");
  } finally { await context.close(); }
});

test("R14: a pong that does not come ends the socket at its deadline, not before; the page reconnects and its pings are answered again", async () => {
  await world.join("alice", "unanswered");
  await scene(world, "alice", "#/room/unanswered", async ({ page }) => {
    await page.locator('button.conn[data-state="connected"]').waitFor();
    const upgrades = world.requests.filter((path) => path === "/api/v1/live").length;
    world.dropPongs = true;
    // The next ping goes out 10 s after the first; its pong is due 5 s later.
    await world.advance(10_000 + 4_000);
    assert.equal(await indicator(page).getAttribute("data-state"), "connected", "before the deadline: still connected");
    await world.advance(1_000);
    await page.locator('button.conn[data-state="reconnecting"]').waitFor();
    world.dropPongs = false;
    await indicator(page).click();
    await toNextAttempt(page);
    await page.locator('button.conn[data-state="connected"]').waitFor();
    assert.equal(world.requests.filter((path) => path === "/api/v1/live").length, upgrades + 1, "a new socket");
    const probe = world.probe(page);
    const since = await page.evaluate(() => Date.now());
    await world.advance(10_000);
    await probe.answered(since + 10_000);
    await freshHeartbeat(page);
  });
});

test("R13: update required is said on the room list and on Connect an agent too, with Reload", async () => {
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await page.locator('button.conn[data-state="connected"]').waitFor();
    await page.route("**/api/versions", (route) => route.fulfill(UPDATED));
    world.service.live.closeSockets("alice", 1013);
    await page.locator('button.conn[data-state="reconnecting"]').waitFor();
    await indicator(page).click();
    await toNextAttempt(page);
    await page.keyboard.press("Escape");
    for (const hash of ["#/rooms", "#/connect"]) {
      await page.evaluate((target) => { location.hash = target; }, hash);
      const update = page.locator("main#main").getByRole("alert").filter({ hasText: "Blabber was updated." });
      await update.waitFor();
      same(await text(update), "Blabber was updated. Reload to update; this page's version is no longer served. Reload", `the notice (${hash})`);
      assert.equal(await update.getByRole("button", { name: "Reload" }).count(), 1);
    }
  });
});
