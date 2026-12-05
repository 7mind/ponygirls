/**
 * Layout and accessibility (U15): the narrow layout's drawers (10a to 10c), both themes (11a, 11b) with the precedent's
 * text audit (no text below 12 px, contrast at least 4.5:1), no horizontal overflow, the keyboard in menus and the log
 * region; a room id of the greatest length (63 characters) in the composer's room chip, in the masthead's room switcher
 * (its menu, and its button in the masthead's row) and in the dialogs that name the room.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Locator, Page } from "playwright-core";
import { openWorld, type World } from "./harness.ts";
import { composer, fillIn, picker } from "./participants.ts";
import { main, message, roster, same, scene, shows, text, timeline, until } from "./scenes.ts";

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

const noOverflow = (page: Page): Promise<boolean> => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth);
/** Whether what `locator` names lies inside the viewport, from its left edge to its right one. */
const inside = (locator: Locator): Promise<boolean> =>
  locator.evaluate((element) => { const box = element.getBoundingClientRect(); return box.width > 0 && box.left >= 0 && box.right <= innerWidth; });

async function audit(page: Page, what: string): Promise<void> {
  const result = await page.evaluate(textAudit, { minPx: MIN_TEXT_PX, minContrast: MIN_CONTRAST });
  assert.ok(result.checked > 20, `${what}: the audit saw the page (${result.checked} texts)`);
  // The problems name classes and sizes, never text.
  same(result.problems, [], `${what}: text size and contrast (${result.problems.join("; ")})`);
  assert.ok(await noOverflow(page), `${what}: no horizontal overflow`);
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

/** The greatest length of a room id (R28; `ROOM_ID` of src/participation.ts). */
const ROOM_ID_CHARS = 63;
/** A room id of the greatest length without a place where a line could break; `tag` tells the cases' rooms apart. */
const longId = (tag: string): string => tag.padEnd(ROOM_ID_CHARS, "w");
const NARROW = { width: 390, height: 844 };
/** Whether what `locator` names lies inside the content box of its ancestor `row`, from that box's left edge to its right
 * one: the row's padding stays free. */
const within = (locator: Locator, row: string): Promise<boolean> => locator.evaluate((element, selector) => {
  const holder = element.closest(selector);
  if (holder === null) throw new Error(`no ancestor ${selector}`);
  const style = getComputedStyle(holder), outer = holder.getBoundingClientRect(), box = element.getBoundingClientRect();
  return box.width > 0 && box.left >= outer.left + parseFloat(style.borderLeftWidth) + parseFloat(style.paddingLeft)
    && box.right <= outer.right - parseFloat(style.borderRightWidth) - parseFloat(style.paddingRight);
}, row);
/** How a label holds a text wider than itself: the lines the text takes, whether it is wider than the label, and what the
 * label does with what does not fit (the computed `overflow-x` and `text-overflow`). */
const cut = (label: Locator) => label.evaluate((element) => {
  const range = document.createRange();
  range.selectNodeContents(element);
  const style = getComputedStyle(element);
  return { lines: new Set([...range.getClientRects()].map((rect) => rect.top)).size, wider: element.scrollWidth > element.clientWidth, overflow: style.overflowX, textOverflow: style.textOverflow };
});
const CUT_WITH_ELLIPSIS = { lines: 1, wider: true, overflow: "hidden", textOverflow: "ellipsis" };

test("a room id of the greatest length at 390 px: the member's room page does not overflow sideways, neither with the composer's room chip nor with Choose the room of a direct draft without a recipient; either ends inside its row, its label cut on one line with an ellipsis, its text and title keeping the whole id", async () => {
  const room = longId("chip");
  await world.join("alice", room);
  await world.join("bob", room);
  const posted = await world.say("bob", room, "words in a room with a long id");
  await scene(world, "alice", `#/room/${room}`, async ({ page }) => {
    await message(page, posted).waitFor();
    const chip = composer(page).locator(".to-room");
    await chip.waitFor();
    same(await noOverflow(page), true, "with the room chip the document does not overflow sideways");
    same([await text(chip), await chip.getAttribute("title"), await within(chip, ".composer-to")], [`Room: everyone in ${room}`, `Room: everyone in ${room}`, true],
      "the room chip keeps the whole id in its text and title and ends inside its row");
    same(await cut(chip.locator(".truncate")), CUT_WITH_ELLIPSIS, "the room chip's label is cut on one line, with an ellipsis");
    // P2: the last recipient removed leaves a direct draft without one, which offers the room as a button.
    await fillIn(picker(page), "bob");
    await page.getByRole("option", { name: /^bob\/human/ }).waitFor();
    await picker(page).press("Enter");
    await composer(page).getByRole("button", { name: "Remove bob/human from recipients" }).click();
    // Found by its accessible name: the whole id.
    const choose = composer(page).getByRole("button", { name: `Choose the room: everyone in ${room}`, exact: true });
    await choose.waitFor();
    same(await noOverflow(page), true, "with Choose the room the document does not overflow sideways");
    same([await choose.getAttribute("title"), await within(choose, ".composer-to")], [`Choose the room: everyone in ${room}`, true], "Choose the room keeps the whole id in its name and title and ends inside its row");
    same(await cut(choose.locator(".truncate")), CUT_WITH_ELLIPSIS, "the label of Choose the room is cut on one line, with an ellipsis");
  }, NARROW);
});

test("a room id of the greatest length at 390 px: with the masthead's room switcher open the document does not overflow sideways; the menu ends inside the masthead's row and the room's entry inside the menu, the entry's label cut on one line with an ellipsis, its text and title keeping the whole id", async () => {
  const room = longId("switcher");
  await world.join("alice", room);
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await page.getByRole("button", { name: /^Rooms/ }).click();
    const menu = page.getByRole("menu", { name: "Switch room" });
    // Found by its accessible name: the whole id.
    const entry = menu.getByRole("menuitem", { name: room, exact: true });
    await entry.waitFor();
    same(await noOverflow(page), true, "with the switcher open the document does not overflow sideways");
    const label = entry.locator(".truncate");
    same([await within(menu, "header.masthead"), await within(entry, '[role="menu"]'), await text(label), await label.getAttribute("title")], [true, true, room, room],
      "the menu ends inside the masthead's row and the entry inside the menu; the entry keeps the whole id in its text and title");
    same(await cut(label), CUT_WITH_ELLIPSIS, "the entry's label is cut on one line, with an ellipsis");
  }, NARROW);
});

/** A width of the narrow layout at which the masthead's row leaves the switcher's menu less than the menu's minimum of
 * 260 px: 36 px lie before the menu and 8 px of the row's padding after it. */
const BELOW_MENU_MIN = 300;

test(`a room id of the greatest length at ${BELOW_MENU_MIN} px, on the room's page: the open switcher's menu ends inside the masthead's row although the row leaves it less than its minimum, and the document does not overflow sideways`, async () => {
  const room = longId("least");
  await world.join("alice", room);
  await scene(world, "alice", `#/room/${room}`, async ({ page }) => {
    await composer(page).waitFor();
    // Both found by their accessible name: the whole id.
    await page.getByRole("button", { name: room, exact: true }).click();
    const menu = page.getByRole("menu", { name: "Switch room" });
    const entry = menu.getByRole("menuitem", { name: room, exact: true });
    await entry.waitFor();
    same(await within(menu, "header.masthead"), true, "the menu ends inside the masthead's row");
    same([await noOverflow(page), await within(entry, '[role="menu"]')], [true, true], "the document does not overflow sideways and the entry ends inside the menu");
    same(await cut(entry.locator(".truncate")), CUT_WITH_ELLIPSIS, "the entry's label is cut on one line, with an ellipsis");
  }, { width: BELOW_MENU_MIN, height: 844 });
});

/** A dialog as it opened: whether it is wider inside than its box, how far it is scrolled sideways, whether every part of
 * it lies inside its box from the left edge to the right one, and whether a part of it holds more than its own width (cut
 * there, or reaching out of it). */
const fit = (dialog: Locator) => dialog.evaluate((element) => {
  const box = element.getBoundingClientRect();
  const parts = [...element.querySelectorAll("*")];
  return {
    wider: element.scrollWidth > element.clientWidth, scrolled: element.scrollLeft,
    inside: parts.every((part) => { const inner = part.getBoundingClientRect(); return inner.left >= box.left && inner.right <= box.right; }),
    overfull: parts.some((part) => part.scrollWidth > part.clientWidth),
  };
});
const FITS = { wider: false, scrolled: 0, inside: true, overfull: false };

for (const width of [390, 1440]) {
  test(`a room id of the greatest length at ${width} px: the Join dialog is not wider inside than its box and does not open scrolled sideways, also with a refusal that names the room; the id wraps, whole, in its heading and its sentences`, async () => {
    const room = longId(`join${width}`);
    await world.join("bob", room);
    await world.archive(room, true);
    await scene(world, "alice", `#/room/${room}`, async ({ page }) => {
      await main(page).getByRole("button", { name: "Join…" }).click();
      // Found by its accessible name: the whole id.
      const dialog = page.getByRole("dialog", { name: `Join ${room}?` });
      await dialog.waitFor();
      same(await fit(dialog), FITS, "the Join dialog holds its heading and its sentence inside its box, not scrolled");
      same(await text(dialog.locator("strong")), room, "the sentence names the room in full");
      // The room is archived: joining is refused in words that name it.
      await dialog.getByRole("button", { name: "Join", exact: true }).click();
      await shows(dialog.getByRole("alert"), `The room ${room} is archived.`, "the refusal names the room in full");
      same(await fit(dialog), FITS, "with the refusal the Join dialog still holds everything inside its box, not scrolled");
    }, { width, height: 844 });
  });

  test(`a room id of the greatest length at ${width} px: the Archive dialog is not wider inside than its box and does not open scrolled sideways; the id wraps, whole, in its heading`, async () => {
    const room = longId(`archive${width}`);
    await world.join("operator", room);
    await scene(world, "operator", `#/room/${room}`, async ({ page }) => {
      await composer(page).waitFor();
      await page.getByRole("button", { name: "Room menu" }).click();
      await page.getByRole("menu", { name: "Room" }).getByRole("menuitem", { name: "Archive room…" }).click();
      // Found by its accessible name: the whole id.
      const dialog = page.getByRole("dialog", { name: `Archive ${room}?` });
      await dialog.waitFor();
      same(await fit(dialog), FITS, "the Archive dialog holds its heading inside its box, not scrolled");
    }, { width, height: 844 });
  });

  test(`a room id of the greatest length at ${width} px: the Remove dialog is not wider inside than its box and does not open scrolled sideways; the id wraps, whole, in its sentence`, async () => {
    const room = longId(`remove${width}`);
    await world.join("operator", room);
    await world.join("bob", room);
    await scene(world, "operator", `#/room/${room}`, async ({ page }) => {
      await composer(page).waitFor();
      // Narrow, the roster is a drawer.
      if (width <= 720) await page.getByRole("button", { name: "Roster", exact: true }).click();
      await roster(page).getByRole("button", { name: "Actions for bob/human" }).click();
      await page.getByRole("menu", { name: "Actions for bob/human" }).getByRole("menuitem", { name: "Remove…" }).click();
      const dialog = page.getByRole("dialog", { name: "Remove bob/human?" });
      await dialog.waitFor();
      same(await fit(dialog), FITS, "the Remove dialog holds its sentence inside its box, not scrolled");
      same(await text(dialog.locator("strong").nth(1)), room, "the sentence names the room in full");
    }, { width, height: 844 });
  });
}

/** The narrowest width of the wide layout (the narrow one ends at 720 px: `NARROW` of src/RoomPage.tsx), where the
 * masthead's row has the least room beside the brand's name and the search field. */
const WIDE_FROM = 721;

test(`a room id of the greatest length at ${WIDE_FROM} px, on the room's page: the masthead's row is not wider than its box and the document does not overflow sideways; the switcher's button gives way, its label cut on one line with an ellipsis, its text and title keeping the whole id, and the account button stays inside the viewport`, async () => {
  const room = longId("row");
  await world.join("alice", room);
  await scene(world, "alice", `#/room/${room}`, async ({ page }) => {
    await composer(page).waitFor();
    // Found by its accessible name: the whole id.
    const button = page.getByRole("button", { name: room, exact: true });
    await button.waitFor();
    same(await noOverflow(page), true, "with the id in the switcher's button the document does not overflow sideways");
    same(await within(page.locator(".masthead-end"), "header.masthead"), true, "the masthead's row holds its last controls inside its content box");
    same([await inside(button), await inside(page.getByRole("button", { name: "Account: alice", exact: true }))], [true, true], "the switcher's button and the account button lie inside the viewport");
    same([await text(button), await button.getAttribute("title")], [room, room], "the switcher's button keeps the whole id in its text and title");
    same(await cut(button.locator(".truncate")), CUT_WITH_ELLIPSIS, "the button's label is cut on one line, with an ellipsis");
  }, { width: WIDE_FROM, height: 844 });
});
