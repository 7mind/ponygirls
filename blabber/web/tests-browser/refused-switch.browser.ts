/**
 * P10 (rule 9.22.10): a service whose setting does not allow an administrator to read direct messages between other
 * accounts (`administrators.othersDirect`, the in-memory service's policy `refused`). `Identity` does not say so; the
 * page learns it from the `forbidden` to a read with the switch and the identity read that follows (still an
 * administrator): the switch goes off with one line, the entry stays, and choosing it again asks again.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import { openWorldWith, type World } from "./harness.ts";
import { audit, message, same, scene, text, timeline } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorldWith("refused"); });
after(async () => { await world.close(); });

const SWITCH = "Show direct messages of others";
const LINE = "This server does not allow reading direct messages between other accounts; the switch is off.";
const roomMenuButton = (page: Page) => page.getByRole("button", { name: "Room menu" });
const switchEntry = (page: Page) => page.getByRole("menu", { name: "Room" }).getByRole("menuitemcheckbox", { name: SWITCH });
const line = (page: Page) => page.locator("[data-switch-refused]");
const switchedReads = () => world.service.log.filter((call) => call.operation === "history" && call.account === "operator" && (call.request as { othersDirect: boolean }).othersDirect).length;

test("P10: in a member room the entry turns the switch on, the service refuses: the switch off with its line, nothing marked; the entry stays and asks again; Dismiss", async () => {
  await world.join("operator", "refused-member");
  await world.join("alice", "refused-member");
  await world.join("bob", "refused-member");
  const plain = await world.say("alice", "refused-member", "a room message");
  const others = await world.say("alice", "refused-member", "between others", ["bob/human"]);
  await scene(world, "operator", "#/room/refused-member", async ({ page }) => {
    await message(page, plain).waitFor();
    for (const attempt of [1, 2]) {
      await roomMenuButton(page).click();
      assert.equal(await switchEntry(page).getAttribute("aria-checked"), "false", `the entry is offered, off (${attempt})`);
      await switchEntry(page).click();
      await line(page).waitFor();
      same(await text(line(page)), LINE, "the line of P10");
      same(switchedReads(), attempt, "the service was asked each time");
      assert.equal(await page.locator("[data-admin-banner]").count(), 0, "the switch is off: no banner");
      assert.equal(await timeline(page).locator('article[data-others="true"]').count(), 0, "nothing marked");
      assert.equal(await message(page, others).count(), 0, "nothing of others shown");
      await message(page, plain).waitFor();
      await roomMenuButton(page).click();
      assert.equal(await switchEntry(page).getAttribute("aria-checked"), "false", "the entry stays, off");
      await page.keyboard.press("Escape");
    }
    await line(page).getByRole("button", { name: "Dismiss" }).click();
    await line(page).waitFor({ state: "detached" });
    await audit(page, "after the switch was refused");
  });
});

test("P10: in a room of others the banner's switch is refused the same way; the banner stays", async () => {
  await world.join("alice", "refused-theirs");
  const plain = await world.say("alice", "refused-theirs", "a room message");
  await scene(world, "operator", "#/room/refused-theirs", async ({ page }) => {
    await message(page, plain).waitFor();
    const banner = page.locator("[data-admin-banner]");
    await banner.getByRole("checkbox", { name: SWITCH }).click();
    await line(page).waitFor();
    assert.equal(await banner.getByRole("checkbox", { name: SWITCH }).isChecked(), false, "the banner's switch off");
    same(await text(banner.locator(".grow")), "Reading as administrator. You are not a member of this room.", "the banner of a room of others, off");
    await message(page, plain).waitFor();
  });
});
