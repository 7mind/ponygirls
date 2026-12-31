/**
 * The roster (U15): views 7a, 7b, 7c, 7e, 7g, 7i (7f with the loading timeline, 7h offline in connection.browser.ts; the
 * remove dialog 7d is U17's), and presence ageing on the page's own timer.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { failure, UEBA_MEDIA_TYPE } from "./wire.ts";
import { openWorld, type World } from "./harness.ts";
import { roster, same, scene, shows, text, until } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const row = (page: import("playwright-core").Page, handle: string) =>
  roster(page).locator(".roster-row").filter({ has: page.locator(".h-handle", { hasText: new RegExp(`^${handle}$`) }) });

test("7a, 7i, 7b: people and agents in every activity; own agents, own-account-only, about; the identification popover", async () => {
  await world.join("alice", "staffed", { about: "release notes" });
  await world.join("bob", "staffed");
  const agents: Array<[string, string, Activity | null, Accept]> = [
    ["alice", "busy-one", Activity.Busy, Accept.Room], ["alice", "idle-one", Activity.Idle, Accept.Room], ["alice", "wake-off", Activity.IdleNoWake, Accept.Own],
    ["bob", "spent", Activity.IdleBudgetSpent, Accept.Room], ["carol", "held", Activity.IdleHeld, Accept.Room], ["carol", "asking", Activity.BlockedOnUser, Accept.Room],
    ["bob", "silent", null, Accept.Room],
  ];
  for (const [account, nick, activity, accept] of agents) {
    const agent = await world.agent(account, nick, "staffed", { accept, about: nick === "busy-one" ? "API service: schema migrations" : "" });
    if (activity !== null) await agent.report(activity);
  }
  await scene(world, "alice", "#/room/staffed", async ({ page }) => {
    await row(page, "bob/silent").waitFor();
    same(await roster(page).locator(".roster-group").allInnerTexts(), ["PEOPLE · 2", "AGENTS · 7"], "the groups");
    same(await text(row(page, "alice/human").locator(".r-line1")), "alice/human Alice (you) person", "the person: handle, display name, (you)");
    same(await text(row(page, "alice/human").locator(".r-about")), "release notes", "about");
    same(await text(row(page, "bob/human").locator(".r-line2")), "away", "a person without an open tab");
    const lines: Array<[string, string]> = [
      ["alice/busy-one", "online busy"], ["alice/idle-one", "online idle, wakes on a direct message"], ["alice/wake-off", "online idle, waking by chat is off"],
      ["bob/spent", "online idle, wake budget spent"], ["carol/held", "online held: waits for a prompt in its terminal"], ["carol/asking", "online waiting for its user"],
      ["bob/silent", "online activity not reported"],
    ];
    for (const [handle, words] of lines) same(await text(row(page, handle).locator(".r-line2")), words, `the state of ${handle}`);
    assert.equal(await row(page, "carol/held").locator(".r-activity.is-attention").count(), 1, "held is the attention state, with its icon");
    same(await text(row(page, "alice/busy-one").locator(".r-line1")), "alice/busy-one pi yours", "an own agent is marked yours");
    same(await text(row(page, "alice/wake-off").locator(".r-line1")), "alice/wake-off pi yours own account only", "accepts its own account only");
    same(await text(row(page, "bob/spent").locator(".r-line1")), "bob/spent pi", "another account's agent");
    same(await text(row(page, "alice/busy-one").locator(".r-about")), "API service: schema migrations", "an agent's about");
    const trigger = row(page, "carol/held").getByRole("button", { name: "Identification of carol/held" });
    await trigger.click();
    const popover = page.getByRole("dialog", { name: "Identification of carol/held" });
    await popover.waitFor();
    same(await popover.locator("dt").allInnerTexts(), ["State", "OS user, host", "Model", "Effort", "Session", "Accepts"], "the rows");
    same(await popover.locator("dd").allInnerTexts().then((values) => values.map((value) => value.replace(/\s+/g, " ").trim())),
      ["online · held: waits for a prompt in its terminal", "carol@devbox-7", "model-x", "high", "…89abcdef", "messages of every room member"], "the values");
    assert.equal(await popover.locator(".ident-held").count(), 1, "7i: the held state in the attention colour");
    await shows(popover, "Reported by the session; not verified by the server.", "the note");
    assert.equal(await popover.getByRole("button", { name: "Copy the whole session id carol-held-0123456789abcdef" }).count(), 1, "the whole id to copy");
    await page.keyboard.press("Escape");
    await popover.waitFor({ state: "detached" });
    assert.equal(await trigger.evaluate((element) => element === document.activeElement), true, "focus returns to the trigger");
    assert.equal(await row(page, "alice/human").getByRole("button", { name: /Identification/ }).count(), 0, "no identification for a person");
  });
});

test("7c: those who left, collapsed; 7e: nobody active", async () => {
  await world.join("alice", "emptying");
  const leaving = await world.agent("bob", "leaving", "emptying");
  await leaving.detach();
  await scene(world, "alice", "#/room/emptying", async ({ page }) => {
    const left = roster(page).locator("details.roster-left");
    await left.waitFor();
    same(await text(left.locator("summary")), "LEFT · 1", "the group of those who left");
    assert.equal(await left.getAttribute("open"), null, "collapsed");
    await left.locator("summary").click();
    same(await text(row(page, "bob/leaving").locator(".r-line2")), "left", "left");
  });
  const solo = await world.agent("alice", "solo", "deserted");
  await solo.detach();
  await scene(world, "alice", "#/room/deserted", async ({ page }) => {
    await roster(page).getByText("Nobody here yet.", { exact: true }).waitFor();
    same(await text(roster(page).locator("details.roster-left summary")), "LEFT · 1", "those who left stay listed");
    same(await text(roster(page).locator(".roster-head .muted")), "0 active", "the head's count");
  });
});

test("7g: the roster could not be read: the list read before stays, with its time and Retry", async () => {
  await world.join("alice", "flaky-roster");
  await scene(world, "alice", "#/room/flaky-roster", async ({ page }) => {
    await row(page, "alice/human").waitFor();
    let failing = true;
    // No Retry-After: the subject is the notice and its Retry, not the pause (P5's own cases).
    await page.route("**/api/v1/roster", (route) => failing ? route.fulfill({ status: 503, contentType: UEBA_MEDIA_TYPE,
      body: failure("unavailable", "service unavailable") }) : route.continue());
    await world.advance(20_000);
    const alert = roster(page).getByRole("alert");
    await alert.waitFor();
    assert.match(await text(alert), /^The roster could not be read The list below is from 14:00:\d\d\. Retry$/, "the notice");
    await row(page, "alice/human").waitFor();
    failing = false;
    await alert.getByRole("button", { name: "Retry" }).click();
    await alert.waitFor({ state: "detached" });
  });
});

test("presence ages without a commit: the roster is read again on the page's timer", async () => {
  await world.join("alice", "ageing");
  await world.agent("bob", "fading", "ageing");
  await scene(world, "alice", "#/room/ageing", async ({ page }) => {
    await row(page, "bob/fading").waitFor();
    same(await text(row(page, "bob/fading").locator(".r-line2")), "online activity not reported", "online at first");
    await world.advance(80_000);
    await until(page, () => /^away since \d\d:\d\d/.test([...document.querySelectorAll(".roster-row")].find((element) => element.querySelector(".h-handle")?.textContent === "bob/fading")
      ?.querySelector(".r-line2")?.textContent ?? ""), "bob/fading away");
  });
});
