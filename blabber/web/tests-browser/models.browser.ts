/**
 * The Models view of the dashboard (`shared/models-web`) as Blabber mounts it: whether the page offers it (its one
 * question of the server), the user menu's entry, the routed outlet beside the account's, the router that leaves
 * `#models...` to the view, the document that scrolls under it also over a room, and the page's content security
 * policy. The in-memory service has no such view, as a server whose store keeps no readings: where a case's server has
 * it, the page's origin answers `/api/models/v1` with example answers of the shared plane (`World.models`). So these
 * cases hold the mounting, not what a server measures: the route, its admission and the loop are the server's suites'
 * (`PostgresModelsMountSuite`, `PostgresMainSuite`), and the page on a real server's answers is the integration
 * driver's (`blabber/integration`, part C).
 *
 * The view draws its plots in an animation frame, which the page's paused clock holds back: a case that looks at a
 * plot runs the clock for a frame first (`frame`).
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Locator, Page } from "playwright-core";
import { MODELS_REQUEST_TIMEOUT_MS } from "../../../shared/models-web/models-client.js";
import { MODELS_PATH, openWorld, type ModelsAnswers, type World } from "./harness.ts";
import { holding, main, same, scene, text, until } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const OUTLET = "[data-models-outlet]";
/** A server without an embedding endpoint: the page of the confirmed mockup. */
const NOT_CONFIGURED: ModelsAnswers = { summary: { example: "summary/no-embedding" } };
/** A server whose configuration declares its embedding model, with its readings of every range. */
const DECLARED: ModelsAnswers = {
  summary: { example: "summary/declared" }, "history/1h": { example: "history/1h" }, "history/24h": { example: "history/24h" },
  "history/7d": { example: "history/7d" }, "history/30d": { example: "history/30d" },
};
/** The title of the embedding card for the declared example's model (the last part of its id). */
const DECLARED_MODEL = "declared-embedder";
const FRAME_MS = 50;
/** Low enough for the room list of `ROOMS` rooms, and for the view, to be taller than the window. */
const LOW = { width: 1440, height: 500 };
const ROOMS = 24;
const SCROLLED = 240;

const outlet = (page: Page): Locator => page.locator(OUTLET);
const heading = (page: Page): Locator => outlet(page).getByRole("heading", { level: 1, name: "Models", exact: true });
/** The resources of the view's API the page has asked since `from` (an index into `world.requests`). */
function asked(from: number): string[] {
  return world.requests.slice(from).filter((path) => path === MODELS_PATH || path.startsWith(`${MODELS_PATH}/`))
    .map((path) => path === MODELS_PATH ? "summary" : path.slice(MODELS_PATH.length + 1));
}
/** The page has asked whether the server has the view and has its answer: the first response to a request of the
 * view's resource. */
const answered = (page: Page): Promise<unknown> => page.waitForResponse((response) => new URL(response.url()).pathname === MODELS_PATH);
async function userMenu(page: Page, account: string): Promise<Locator> {
  await page.getByRole("button", { name: account }).click();
  return page.getByRole("menu", { name: "Account" });
}
const menuItem = async (page: Page, account: string, name: string): Promise<void> => (await userMenu(page, account)).getByRole("menuitem", { name, exact: true }).click();
/** The view is open: its page head is shown and the page's own `<main>` is not. */
async function opened(page: Page): Promise<void> {
  await heading(page).waitFor();
  assert.equal(await main(page).isVisible(), false, "the page is covered while the view is open");
}
/** The view is closed: the outlet is hidden and holds nothing. */
const closed = (page: Page): Promise<void> => until(page, (selector: string) => {
  const found = document.querySelector<HTMLElement>(selector);
  return found !== null && found.hidden && found.childElementCount === 0;
}, "the Models view closed", OUTLET);
const address = (page: Page): Promise<string> => page.evaluate(() => location.hash);
/** A bound on a wait that never comes: the case fails instead of hanging (never a wait for an outcome). */
const FAILURE_BOUND_MS = 15_000;
/** The document is scrolled to `top`, now or at a scroll event of the window (a scroll changes nothing of the document
 * that an observer of it sees). */
async function scrolledTo(page: Page, top: number): Promise<void> {
  let bound: ReturnType<typeof setTimeout> | undefined;
  const failure = new Promise<never>((_, reject) => { bound = setTimeout(() => reject(new assert.AssertionError({ message: `expected the document scrolled to ${top}` })), FAILURE_BOUND_MS); });
  const waiting = page.evaluate((wanted) => new Promise<void>((resolve) => {
    const check = () => { if (window.scrollY !== wanted) return; window.removeEventListener("scroll", check); resolve(); };
    window.addEventListener("scroll", check);
    check();
  }), top);
  waiting.catch(() => undefined);
  try { await Promise.race([waiting, failure]); } finally { clearTimeout(bound); }
}
const bodyClass = (page: Page): Promise<string> => page.evaluate(() => document.body.className);
/** One animation frame of the page's clock: the view draws its plots in one. */
const frame = (page: Page): Promise<void> => page.clock.runFor(FRAME_MS);
/** Nothing in the view is styled inline: it draws under `style-src 'self'`. */
async function unstyled(page: Page): Promise<void> {
  same(await page.evaluate((selector) => [document.querySelectorAll(`${selector} [style]`).length, document.querySelectorAll(`${selector} style`).length], OUTLET), [0, 0],
    "nothing in the outlet is styled inline");
}

test("a server without the view: when /api/models/v1 is no operation of the server the user menu offers no Models entry and no outlet is rendered; the question is asked once; #models is replaced by #/rooms as any fragment that is no route, set later or loaded first", async () => {
  let question: Promise<unknown> = Promise.resolve();
  const from = world.requests.length;
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    await question;
    same(await (await userMenu(page, "alice")).getByRole("menuitem").allInnerTexts(), ["Account", "Access tokens", "Sign out"], "the account menu without the entry");
    await page.keyboard.press("Escape");
    assert.equal(await outlet(page).count(), 0, "no outlet");
    await page.evaluate(() => { location.hash = "#models"; });
    await page.waitForURL((url) => url.hash === "#/rooms");
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    same([await outlet(page).count(), asked(from)], [0, ["summary"]], "the server was asked once, and no view asked anything");
  }, { prepare: async (page) => { question = answered(page); } });
  // The same at a first load: the fragment is left alone until the server has answered, and read then.
  const loaded = world.requests.length;
  await scene(world, "alice", "#models?range=7d", async ({ page }) => {
    await page.waitForURL((url) => url.hash === "#/rooms");
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    same([await outlet(page).count(), asked(loaded)], [0, ["summary"]], "no outlet, one question");
  });
});

test("a server whose answer to the page's question never comes: until the view's own deadline for a request has passed on the page's clock there is no entry and no outlet, and a page loaded at #models shows its room list under that address; at the deadline the request is ended, the entry and the outlet are there, and the view opens and shows what the server answers it", async () => {
  const from = world.requests.length;
  const summaries: { sent: number } = { sent: 0 };
  let question: { release(): Promise<void> } | null = null;
  await scene(world, "alice", "#models", async ({ page }) => {
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    same(await (await userMenu(page, "alice")).getByRole("menuitem").allInnerTexts(), ["Account", "Access tokens", "Sign out"], "no entry while the server has not answered");
    await page.keyboard.press("Escape");
    same([summaries.sent, asked(from), await address(page), await outlet(page).count(), await main(page).isVisible()], [1, [], "#models", 0, true],
      "the question is under way and has reached no server: the room list under the address, no outlet");
    await world.advance(MODELS_REQUEST_TIMEOUT_MS - 1_000);
    same([summaries.sent, await outlet(page).count(), await address(page)], [1, 0, "#models"], "a second before the deadline nothing has changed");
    await world.advance(1_000);
    // The outlet is there and the fragment is the view's: it opens by itself and asks the server, which answers now.
    await opened(page);
    await outlet(page).locator('[data-role="embedding"] .model-name').getByText(DECLARED_MODEL, { exact: true }).waitFor();
    same([await address(page), asked(from)[0]], ["#models", "summary"], "the address is the view's, and the view's own read reached the server");
    await page.locator("a.brand").click();
    await closed(page);
    same(await (await userMenu(page, "alice")).getByRole("menuitem").allInnerTexts(), ["Account", "Access tokens", "Models", "Sign out"], "the entry is offered");
    // The held request is the one the page ended: handing it over now finds it aborted.
    if (question === null) throw new Error("the case holds the page's question");
    await question.release();
  }, { models: DECLARED, prepare: async (page) => {
    // The page's first request of the view's resource is held and never answered; every later one goes to the origin.
    question = await holding(page, MODELS_PATH, false, () => { summaries.sent += 1; return summaries.sent === 1; });
  } });
});

test("a server that does not say whether it has the view: answered 503, and not answered at all, the user menu offers the entry all the same (only \"no such operation\" means no view), and the view opened says in its own words what it could not read", async () => {
  for (const [models, notice] of [[{ summary: { status: 503 } }, "summary-unavailable"], [{ summary: null }, "summary-failed"]] as const) {
    await scene(world, "alice", "#/rooms", async ({ page }) => {
      await outlet(page).waitFor({ state: "attached" });
      same(await (await userMenu(page, "alice")).getByRole("menuitem").allInnerTexts(), ["Account", "Access tokens", "Models", "Sign out"], `the entry is offered (${notice})`);
      await page.keyboard.press("Escape");
      await menuItem(page, "alice", "Models");
      await opened(page);
      await outlet(page).locator(`[data-notice="${notice}"]`).waitFor();
      assert.equal(await outlet(page).locator('[data-role="embedding"], [data-chart], .models-tiles').count(), 0, `nothing is shown that was not read (${notice})`);
    }, { models });
  }
});

test("a server without an embedding endpoint (the confirmed page): the entry is in a group of its own before Sign out; the view says \"Not configured: word search only\", without an index, a performance part or a request for a history; nothing in it is styled inline", async () => {
  const from = world.requests.length;
  await scene(world, "operator", "#/rooms", async ({ page }) => {
    await outlet(page).waitFor({ state: "attached" });
    const menu = await userMenu(page, "operator");
    same(await menu.getByRole("menuitem").allInnerTexts(), ["Account", "Access tokens", "Users", "Models", "Sign out"], "an administrator's menu");
    // The entry is the module's plain link, alone between two separators.
    same(await menu.evaluate((element) => [...element.children].slice(-5).map((child) => child.getAttribute("role") === "separator" ? "separator" : `${child.tagName.toLowerCase()} ${child.getAttribute("href") ?? ""}`.trim())),
      ["button", "separator", "a #models", "separator", "button"], "a group of its own between the account entries and Sign out");
    await menu.getByRole("menuitem", { name: "Models", exact: true }).click();
    await opened(page);
    assert.equal(await address(page), "#models");
    const card = outlet(page).locator('[data-role="embedding"]');
    await card.waitFor();
    same([await card.getAttribute("data-state"), await text(card.locator(".model-name"))], ["not-configured", "Not configured: word search only"], "the card of the confirmed page");
    assert.equal(await outlet(page).locator(".models-index, [data-chart], .models-tiles").count(), 0, "no Index and no Performance");
    await frame(page);
    const requests = asked(from);
    assert.ok(requests.length >= 2 && requests.every((resource) => resource === "summary"), `only the summary is asked (${requests.length} requests)`);
    await unstyled(page);
  }, { models: NOT_CONFIGURED });
});

test("a server with an embedding endpoint, a declared model: the card with its identity, the index line in messages, no earlier model, the range and the calls to choose, six tiles and four charts drawn, no choice of a model; nothing in it is styled inline", async () => {
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await outlet(page).waitFor({ state: "attached" });
    await menuItem(page, "alice", "Models");
    await opened(page);
    const card = outlet(page).locator('[data-role="embedding"]');
    await card.locator(".model-name").getByText(DECLARED_MODEL, { exact: true }).waitFor();
    assert.equal(await card.getAttribute("data-state"), "in-use");
    assert.match(await text(card), /Declared in configuration/);
    same(await outlet(page).locator(".models-index .index-figures > span").allInnerTexts(), ["278 messages embedded with this model", "0 waiting", "3 failed", "of 281 messages"],
      "the index line counts messages");
    assert.match(await text(outlet(page)), /No earlier model/);
    await outlet(page).locator(".models-tiles > .tile").first().waitFor();
    same([await outlet(page).locator(".models-tiles > .tile").count(), await outlet(page).locator("[data-chart]").count()], [6, 4], "six tiles and four charts");
    for (const group of ["Range", "Calls"]) assert.equal(await outlet(page).getByRole("group", { name: group, exact: true }).count(), 1, `the control ${group}`);
    assert.equal(await outlet(page).getByRole("group", { name: "Model", exact: true }).count(), 0, "Blabber has no annotation model to choose");
    same(await outlet(page).getByRole("group", { name: "Calls", exact: true }).getByRole("button").allInnerTexts(), ["All", "Documents", "Queries"], "the two purposes of Blabber's clients");
    await frame(page);
    assert.equal(await outlet(page).locator('[data-chart] svg.chart path.series-line, [data-chart] svg.chart [class^="marker-"]').count() > 0, true, "the plots are drawn");
    await unstyled(page);
  }, { models: DECLARED });
});

test("navigation: a first load at #models, with whatever follows the prefix, opens the view over the room list and the address stays; from a scrolled room list the view opens at the top and Back returns to the place, and so does the brand's link after an account page opened from the view (the order of the two modules' scripts); over a room, whose split shell does not scroll, the page under the view is a document that scrolls, and Back returns the room as it was; the outlet stays the same node under the same parent; signing out on #models leaves no outlet and asks nothing more", async () => {
  for (let index = 0; index < ROOMS; index++) await world.join("alice", `room-${String(index).padStart(2, "0")}`);
  await world.say("alice", "room-00", "a message of the room under the view");
  for (const hash of ["#models", "#models?range=7d"]) {
    await scene(world, "alice", hash, async ({ page }) => {
      await opened(page);
      same([await address(page), await outlet(page).getAttribute("data-models-outlet"), await bodyClass(page)], [hash, "routed", "on-canvas"], `the view at ${hash}`);
    }, { models: DECLARED, ...LOW });
  }
  await scene(world, "alice", "#models", async ({ page }) => {
    await opened(page);
    // The module's contract for a routed outlet: it stays a child of the same parent. Kept here for the comparison below.
    await page.evaluate((selector) => { const found = document.querySelector(selector)!; Object.assign(window, { modelsOutlet: found, modelsParent: found.parentElement }); }, OUTLET);
    await page.locator("a.brand").click();
    await closed(page);
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    assert.equal(await address(page), "#/rooms");
    await page.evaluate((top) => window.scrollTo(0, top), SCROLLED);
    assert.equal(await page.evaluate(() => window.scrollY), SCROLLED, "the room list is long enough to scroll");
    await menuItem(page, "alice", "Models");
    await opened(page);
    assert.equal(await page.evaluate(() => window.scrollY), 0, "the view opens at the top");
    await page.goBack();
    await closed(page);
    await scrolledTo(page, SCROLLED);
    // A chain through an account page, left by a link of the page: the place is the one the view was opened from.
    // It comes out so only where the account module's listener of the fragment runs before the view's, which is the
    // order of the two scripts in index.html (the other order leaves the list at its top).
    await menuItem(page, "alice", "Models");
    await opened(page);
    await menuItem(page, "alice", "Access tokens");
    await closed(page);
    await page.locator("[data-account-outlet]:not([hidden])").waitFor();
    await page.locator("a.brand").click();
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    await scrolledTo(page, SCROLLED);
    // Over a room: the split shell fills the window and does not scroll; under the view the page is a document.
    await page.evaluate(() => { location.hash = "#/room/room-00"; });
    await page.getByRole("log").waitFor();
    same([await bodyClass(page), await page.evaluate(() => document.documentElement.scrollHeight <= window.innerHeight)], ["split-shell bb-room", true], "a room's page does not scroll");
    await menuItem(page, "alice", "Models");
    await opened(page);
    await outlet(page).locator(".models-tiles > .tile").first().waitFor();
    assert.equal(await bodyClass(page), "on-canvas", "the page under the view is no split shell");
    assert.equal(await page.evaluate(() => document.documentElement.scrollHeight > window.innerHeight), true, "the view is taller than the window");
    // The reader's own act: a wheel over the page (a script can move a document that a reader cannot scroll).
    await page.mouse.move(LOW.width / 2, LOW.height / 2);
    await page.mouse.wheel(0, SCROLLED);
    await scrolledTo(page, SCROLLED);
    await page.goBack();
    await closed(page);
    await page.getByRole("log").waitFor();
    same([await address(page), await bodyClass(page), await page.evaluate(() => window.scrollY)], ["#/room/room-00", "split-shell bb-room", 0], "the room's page as it was");
    await menuItem(page, "alice", "Models");
    await opened(page);
    // The page has rendered again many times since the first load (the view opened three times, the list, a room).
    same(await page.evaluate((selector) => { const found = document.querySelector(selector)!; const kept = window as unknown as { modelsOutlet: Element; modelsParent: Element };
      return [found === kept.modelsOutlet, found.parentElement === kept.modelsParent, kept.modelsParent.id]; }, OUTLET), [true, true, "root"], "the outlet and its parent are the nodes of the first load");
    await menuItem(page, "alice", "Sign out");
    await page.locator("form[data-account-login]").waitFor();
    assert.equal(await outlet(page).count(), 0, "no outlet once signed out");
    const before = world.requests.length;
    await frame(page);
    same(asked(before), [], "nothing of the view is asked once signed out");
  }, { models: DECLARED, ...LOW });
});

test("the scenario of the shared module in Blabber's page: opened from the user menu, the declared model, another range, an account page and back, left by the brand's link, and nothing asked after it was left", async () => {
  const flow = await import(new URL("../../../shared/models-web/tests/e2e/view.mjs", import.meta.url).href) as {
    modelsViewFlow(flow: { page: Page; mode: "routed"; model: string; requests(): string[]; open(): Promise<void>; account(): Promise<void>; leave(): Promise<void> }): Promise<void>;
  };
  const from = world.requests.length;
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await outlet(page).waitFor({ state: "attached" });
    await flow.modelsViewFlow({ page, mode: "routed", model: DECLARED_MODEL, requests: () => asked(from),
      open: () => menuItem(page, "alice", "Models"), account: () => menuItem(page, "alice", "Account"), leave: () => page.locator("a.brand").click() });
  }, { models: DECLARED });
});
