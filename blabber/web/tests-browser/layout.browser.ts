/**
 * Layout and accessibility (U15): the narrow layout's drawers (10a to 10c), both themes (11a, 11b) with the precedent's
 * text audit (no text below 12 px, contrast at least 4.5:1), no horizontal overflow, the keyboard in menus and the log
 * region.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import { openWorld, type World } from "./harness.ts";
import { main, roster, same, scene, timeline, until } from "./scenes.ts";

let world: World;
const MIN_TEXT_PX = 12, MIN_CONTRAST = 4.5;
before(async () => {
  world = await openWorld();
  await world.join("alice", "layout", { topic: "a topic long enough to need the room head to cut it at narrow widths of the page" });
  await world.join("bob", "layout");
  const agent = await world.agent("carol", "release-coordinator-2-4-freeze", "layout", { about: "Holds the 2.4 tag until the cut-over window is confirmed" });
  await agent.post("A long unbroken string: " + "unbroken".repeat(30));
  await agent.post("Direct to alice", ["alice/human"]);
  await world.say("bob", "layout", "```sh\nnpm run build\n```");
});
after(async () => { await world.close(); });

/** Runs in the page: visible text below the size floor or the contrast floor (WCAG 2 formula, opaque grounds). From Haystack's layout check. */
function textAudit({ minPx, minContrast }: { minPx: number; minContrast: number }) {
  const channels = (color: string) => color.match(/[\d.]+/g)!.map(Number);
  const luminance = (color: string) => channels(color).slice(0, 3).map((value) => {
    const c = value / 255;
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  }).reduce((sum, value, index) => sum + value * [0.2126, 0.7152, 0.0722][index]!, 0);
  const ground = (element: Element | null): string => {
    for (let node = element; node !== null; node = node.parentElement) {
      const background = getComputedStyle(node).backgroundColor;
      const [, , , alpha = 1] = channels(background);
      if (alpha > 0) return background;
    }
    return getComputedStyle(document.documentElement).backgroundColor;
  };
  const dimmed = (element: Element | null) => { for (let node = element; node !== null; node = node.parentElement) if (Number(getComputedStyle(node).opacity) < 1) return true; return false; };
  const problems: string[] = [];
  let checked = 0;
  const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  for (let node = walker.nextNode(); node !== null; node = walker.nextNode()) {
    const element = node.parentElement!;
    const rect = element.getBoundingClientRect();
    if ((node.textContent ?? "").trim() === "" || element.getClientRects().length === 0 || rect.width < 2 || dimmed(element) || element.closest(".sr-only") !== null) continue;
    const style = getComputedStyle(element);
    checked++;
    if (parseFloat(style.fontSize) < minPx) problems.push(`${element.className || element.tagName}: ${style.fontSize}`);
    const [fg, bg] = [luminance(style.color), luminance(ground(element))];
    const ratio = (Math.max(fg, bg) + 0.05) / (Math.min(fg, bg) + 0.05);
    if (ratio < minContrast) problems.push(`${element.className || element.tagName}: contrast ${ratio.toFixed(2)}`);
  }
  return { checked, problems };
}

async function audit(page: Page, what: string): Promise<void> {
  const result = await page.evaluate(textAudit, { minPx: MIN_TEXT_PX, minContrast: MIN_CONTRAST });
  assert.ok(result.checked > 20, `${what}: the audit saw the page (${result.checked} texts)`);
  // The problems name classes and sizes, never text.
  same(result.problems, [], `${what}: text size and contrast (${result.problems.join("; ")})`);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `${what}: no horizontal overflow`);
}

for (const colorScheme of ["light", "dark"] as const) {
  for (const width of [1440, 1024, 390]) {
    test(`11${colorScheme === "light" ? "a" : "b"}: the room page and the room list at ${width} px, ${colorScheme}: text size, contrast, no overflow`, async () => {
      await scene(world, "alice", "#/room/layout", async ({ page }) => {
        await timeline(page).locator("article.msg").nth(2).waitFor();
        assert.equal(await page.evaluate(() => document.documentElement.dataset.theme), colorScheme, "the theme follows the system");
        if (width > 720) await roster(page).locator(".roster-row").first().waitFor();
        await audit(page, `room ${width} ${colorScheme}`);
        await page.evaluate(() => { location.hash = "#/rooms"; });
        await main(page).locator(".rl-row").first().waitFor();
        await audit(page, `rooms ${width} ${colorScheme}`);
      }, { width, colorScheme });
    });
  }
}

test("10a to 10c: narrow, the rail and the roster are drawers over the timeline; Escape and the scrim close them", async () => {
  await scene(world, "alice", "#/room/layout", async ({ page }) => {
    await timeline(page).locator("article.msg").first().waitFor();
    assert.equal(await page.locator("#room-rail").isVisible(), false, "10a: the rail is closed");
    assert.equal(await roster(page).isVisible(), false, "10a: the roster is closed");
    const timelineWidth = await timeline(page).evaluate((element) => element.getBoundingClientRect().width);
    assert.ok(timelineWidth >= 380, "the timeline keeps the whole width");
    const railButton = page.getByRole("button", { name: "Rooms", exact: true });
    await railButton.click();
    await page.locator("#room-rail").waitFor();
    assert.equal(await railButton.getAttribute("aria-expanded"), "true", "10b: the rail is open");
    await page.keyboard.press("Escape");
    await page.locator("#room-rail").waitFor({ state: "hidden" });
    const rosterButton = page.getByRole("button", { name: "Roster", exact: true });
    await rosterButton.click();
    await roster(page).waitFor();
    assert.equal(await rosterButton.getAttribute("aria-expanded"), "true", "10c: the roster is open");
    await page.locator(".drawer-scrim").click({ position: { x: 10, y: 300 } });
    await roster(page).waitFor({ state: "hidden" });
  }, { width: 390, height: 844 });
});

test("wide: the roster can be collapsed; menus by the keyboard; the timeline is a log region", async () => {
  await scene(world, "alice", "#/room/layout", async ({ page }) => {
    await roster(page).waitFor();
    const toggle = page.getByRole("button", { name: "Roster", exact: true });
    assert.equal(await toggle.getAttribute("aria-expanded"), "true");
    await toggle.click();
    await roster(page).waitFor({ state: "hidden" });
    await toggle.click();
    await roster(page).waitFor();
    same([await timeline(page).getAttribute("aria-label"), await timeline(page).getAttribute("tabindex")], ["Messages in layout", "0"], "a focusable log region named for the room");
    const theme = page.getByRole("button", { name: "Theme" });
    await theme.focus();
    await page.keyboard.press("Enter");
    const menu = page.getByRole("menu", { name: "Theme" });
    await menu.waitFor();
    assert.equal(await page.evaluate(() => document.activeElement?.textContent), "System", "the checked item has the focus");
    await page.keyboard.press("ArrowDown");
    await page.keyboard.press("ArrowDown");
    await page.keyboard.press("Enter");
    await until(page, () => document.documentElement.dataset.theme === "dark", "the dark theme");
    assert.equal(await theme.evaluate((element) => element === document.activeElement), true, "focus returns to the menu's button");
    await theme.click();
    await menu.waitFor();
    await page.keyboard.press("Escape");
    await menu.waitFor({ state: "detached" });
  });
});

test("A3: narrow, the account button keeps its accessible name and opens its menu by the keyboard", async () => {
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    const account = page.getByRole("button", { name: "Account: alice", exact: true });
    await account.waitFor();
    await account.focus();
    await page.keyboard.press("Enter");
    await page.getByRole("menu", { name: "Account" }).waitFor();
  }, { width: 390, height: 844 });
});
