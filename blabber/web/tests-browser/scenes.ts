/**
 * What the browser cases share: a scene (one browser profile signed in or not, its page, its errors), the locators of
 * the dashboard's regions, and assertions whose failure names what differs but never a message's text, a cookie or a
 * secret (the repository's rule for test output). Messages are found by their sequence (`data-seq`).
 */
import assert from "node:assert/strict";
import type { BrowserContext, Locator, Page, Route } from "playwright-core";
import type { ModelsAnswers, World } from "./harness.ts";

export interface Scene { context: BrowserContext; page: Page; errors: string[]; session: string | null }

/** One case: a fresh profile (signed in as `account`, or signed out), its page at `hash`, no page error at the end.
 * `models`: what the page's origin answers of the Models view (`World.models`); without it the server has no view. */
export async function scene(world: World, account: string | null, hash: string, body: (scene: Scene) => Promise<void>,
  options: { width?: number; height?: number; colorScheme?: "light" | "dark"; holdLive?: boolean; prepare?: (page: Page) => Promise<void>; models?: ModelsAnswers } = {}): Promise<void> {
  // Every case starts with the page's origin passing the socket through, whatever an earlier case left.
  world.liveDown = false;
  world.dropPongs = false;
  world.dropRooms = false;
  world.releaseLive();
  world.releaseAccounts();
  world.fullAccounts = false;
  world.models = options.models ?? null;
  world.liveHeld = options.holdLive === true;
  const { context, page, errors } = await world.context(options);
  try {
    const session = account === null ? null : await world.signIn(context, account);
    // What the page meets from its first request on (a route of the case), before it loads.
    if (options.prepare !== undefined) await options.prepare(page);
    await page.goto(`${world.origin}/${hash}`);
    await body({ context, page, errors, session });
    // The page's routes go here, once, with Playwright's waiting removal: no handler is dispatched to any more, the
    // invocations still running finish, then the interception ends (`unroute` cuts off an invocation still running).
    if (!page.isClosed()) await page.unrouteAll({ behavior: "wait" });
    assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
  } finally { await context.close(); }
}

export const main = (page: Page): Locator => page.locator("main#main");
export const timeline = (page: Page): Locator => page.getByRole("log");
export const roster = (page: Page): Locator => page.getByRole("complementary", { name: "Roster", exact: true });
export const message = (page: Page, seq: number): Locator => timeline(page).locator(`[data-seq="${seq}"]`);
export const indicator = (page: Page): Locator => page.locator("button.conn");
export const bar = (page: Page): Locator => page.locator(".conn-bar");

/** A bound on a wait that never comes: the case fails instead of hanging (never a wait for an outcome). */
const FAILURE_BOUND_MS = 15_000;

/**
 * A page function that resolves once `holds(arg)` is true: checked at once and at every change of the document (a
 * MutationObserver: no polling, and the page's paused clock does not matter). It is composed here because the page's
 * policy forbids evaluating strings in the page; Playwright sends a function by its source.
 */
function observing<A>(holds: (arg: A) => boolean): (arg: A) => Promise<boolean> {
  return new Function(`return (arg) => new Promise((resolve) => {
    const holds = ${holds.toString()};
    const check = () => { try { return holds(arg) === true; } catch { return false; } };
    if (check()) { resolve(true); return; }
    const observer = new MutationObserver(() => { if (check()) { observer.disconnect(); resolve(true); } });
    observer.observe(document, { subtree: true, childList: true, attributes: true, characterData: true });
  });`)() as (arg: A) => Promise<boolean>;
}

/** Waits until `holds(arg)` is true in the page (see `observing`); the failure names only `what`. */
export async function until<A>(page: Page, holds: (arg: A) => boolean, what: string, arg?: A): Promise<void> {
  let bound: ReturnType<typeof setTimeout> | undefined;
  const failure = new Promise<never>((_, reject) => { bound = setTimeout(() => reject(new assert.AssertionError({ message: `expected ${what}` })), FAILURE_BOUND_MS); });
  const waiting = page.evaluate(observing(holds) as (arg: unknown) => Promise<boolean>, arg as unknown);
  waiting.catch(() => undefined);
  try { await Promise.race([waiting, failure]); } finally { clearTimeout(bound); }
}

/**
 * An element `locator` names shows `text` (its visible text, white space as rendered), now or once the page changes;
 * the failure names only `what`. The locator is evaluated again at every observation (Playwright's own waiting): a
 * replacement that shows the text satisfies it, an element that stopped matching or is hidden does not.
 */
export async function shows(locator: Locator, text: string, what: string): Promise<void> {
  const escaped = text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  try { await locator.filter({ hasText: new RegExp(escaped) }).first().waitFor({ state: "visible", timeout: FAILURE_BOUND_MS }); }
  catch { throw new assert.AssertionError({ message: `expected ${what}` }); }
}
export async function lacks(locator: Locator, text: string, what: string): Promise<void> {
  assert.ok(!(await locator.innerText()).includes(text), `expected no ${what}`);
}
/** The text of an element as read: white space collapsed (flex items have no separators in `innerText`). */
export async function text(locator: Locator): Promise<string> {
  return (await locator.innerText()).replace(/\s+/g, " ").trim();
}
export function same(actual: unknown, expected: unknown, what: string): void {
  assert.ok(JSON.stringify(actual) === JSON.stringify(expected), what);
}

const SECOND_MS = 1000;
const OFFLINE_STEPS = 40;
const WAITING = /Next attempt\s*in (\d+) s/;

/** With the connection popover open: the seconds the page waits for its next attempt, once it waits; `null` once the
 * page is connected or offline. */
export async function nextAttempt(page: Page): Promise<number | null> {
  await until(page, () => ["connected", "offline"].includes(document.querySelector("button.conn")?.getAttribute("data-state") ?? "")
    || /Next attempt\s*in \d+ s/.test(document.querySelector("section.conn-popover")?.textContent ?? ""), "the page waiting for its next attempt");
  const state = await indicator(page).getAttribute("data-state");
  if (state === "connected" || state === "offline") return null;
  return Number(WAITING.exec((await page.locator("section.conn-popover").textContent()) ?? "")![1]);
}

/** Runs the page's clock to its next attempt (never further: an attempt that opens is not timed out by the clock). */
export async function toNextAttempt(page: Page): Promise<boolean> {
  const seconds = await nextAttempt(page);
  if (seconds === null) return false;
  await page.clock.runFor(Math.max(1, seconds) * SECOND_MS);
  return true;
}

/**
 * The socket ends (1013) while new ones cannot connect (`world.liveDown`): the page's clock is run through its back-off,
 * attempt by attempt, until the page is offline.
 */
export async function goOffline(world: World, page: Page, account: string): Promise<void> {
  world.liveDown = true;
  world.service.live.closeSockets(account, 1013);
  await page.locator('button.conn[data-state="reconnecting"]').waitFor();
  await indicator(page).click();
  for (let step = 0; step < OFFLINE_STEPS && await toNextAttempt(page); step++) { /* the next attempt fails too */ }
  assert.equal(await indicator(page).getAttribute("data-state"), "offline", "offline after the attempts");
  await page.getByRole("region", { name: "Connection details" }).getByRole("button", { name: "Reconnect" }).waitFor();
  await page.keyboard.press("Escape");
}

/**
 * The page itself has observed a fresh heartbeat: connected, and its connection popover says the last pong was answered
 * 0 s ago on its clock, which stands (the pong of the ping sent at this time). The popover is closed again.
 */
export async function freshHeartbeat(page: Page): Promise<void> {
  if (await indicator(page).getAttribute("aria-expanded") !== "true") await indicator(page).click();
  const popover = page.getByRole("region", { name: "Connection details" });
  await shows(popover, "answered 0 s ago", "a heartbeat the page observed now");
  assert.equal(await indicator(page).getAttribute("data-state"), "connected", "connected");
  await page.keyboard.press("Escape");
  await popover.waitFor({ state: "detached" });
}

/** What the four stores of browser storage hold, as keys and names only (no stored value leaves the page but whether
 * the theme's value is one of its three). */
export async function storage(page: Page) {
  return page.evaluate(async () => ({
    local: Object.keys(localStorage).sort(),
    theme: ["system", "light", "dark"].includes(localStorage.getItem("blabber.theme.preference") ?? "system"),
    session: Object.keys(sessionStorage).sort(),
    databases: (await indexedDB.databases()).map((database) => database.name ?? "").sort(),
    caches: (await caches.keys()).sort(),
  }));
}
/** The only key the brief allows: the theme's choice (shared/ui-web/theme-init.js). A failure names keys, never values. */
export async function audit(page: Page, when: string): Promise<void> {
  const stored = await storage(page);
  // A failure names the store and a count, never a key, a name or a value (U16-13).
  const others = stored.local.filter((key) => key !== "blabber.theme.preference").length;
  assert.ok(others === 0, `localStorage holds only the theme's choice ${when}: ${others} other keys`);
  assert.ok(stored.theme, `the theme's value is one of its three ${when}`);
  for (const [store, entries] of [["sessionStorage", stored.session], ["IndexedDB", stored.databases], ["Cache Storage", stored.caches]] as const) {
    assert.ok(entries.length === 0, `${store} empty ${when}: ${entries.length} entries`);
  }
}

/**
 * An action that carries text of a message (typing, pressing into a field holding it): Playwright's own failure (its
 * call log names the value) is replaced by one that names only `what`.
 */
export async function redacted(action: () => Promise<unknown>, what: string): Promise<void> {
  try { await action(); } catch { throw new assert.AssertionError({ message: `could not ${what}` }); }
}

/** Chromium's record of a request the page aborted. */
const ABORTED = "net::ERR_ABORTED";

/**
 * Hands a request of the page that a case held on (`act`: its fulfilment or continuation). A failure is accepted only for
 * a request the page aborted meanwhile, as the browser recorded it (the request's failure is the abort); anything else,
 * no recorded failure or another one, is thrown.
 */
export async function handOver(route: Route, act: () => Promise<void>): Promise<void> {
  try { await act(); } catch (error) {
    if (route.request().failure()?.errorText !== ABORTED) throw error;
  }
}

/** Holds the page's requests of `path` (those whose body satisfies `where`) until `release`; `answered`: the service
 * answers each at once and the answer is held (an answer of the state before a change, handed over after it). Released,
 * the route passes every request through; it goes where the scene ends. */
export async function holding(page: Page, path: string, answered: boolean, where: (body: string) => boolean): Promise<{ arrived: Promise<void>; release(): Promise<void> }> {
  const held: Array<() => Promise<void>> = [];
  let arrive: () => void = () => undefined;
  const arrived = new Promise<void>((resolve) => { arrive = resolve; });
  let releasing = false;
  await page.route(`**${path}`, async (route) => {
    if (releasing || !where(route.request().postData() ?? "")) { await handOver(route, () => route.continue()); return; }
    if (answered) {
      const response = await route.fetch();
      const handing = () => handOver(route, () => route.fulfill({ response }));
      // Released while the service answered: nothing hands it over later.
      if (releasing) { await handing(); return; }
      held.push(handing);
    } else held.push(() => handOver(route, () => route.continue()));
    arrive();
  });
  return {
    arrived,
    async release() {
      releasing = true;
      for (const handing of held.splice(0)) await handing();
    },
  };
}

/** Brings every row of the timeline into its viewport in turn, from the top, each followed by the log's scroll event (the
 * page counts what is in the viewport at a scroll, P6); the log's `data-displayed-through` after the last. */
export async function displayEveryRow(page: Page): Promise<number> {
  return timeline(page).evaluate((log) => {
    for (const row of log.querySelectorAll<HTMLElement>("[data-seq]")) { row.scrollIntoView({ block: "nearest" }); log.dispatchEvent(new Event("scroll")); }
    return Number(log.getAttribute("data-displayed-through"));
  });
}
