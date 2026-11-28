/**
 * What the browser cases share: a scene (one browser profile signed in or not, its page, its errors), the locators of
 * the dashboard's regions, and assertions whose failure names what differs but never a message's text, a cookie or a
 * secret (the repository's rule for test output). Messages are found by their sequence (`data-seq`).
 */
import assert from "node:assert/strict";
import type { BrowserContext, Locator, Page } from "playwright-core";
import type { World } from "./harness.ts";

export interface Scene { context: BrowserContext; page: Page; errors: string[]; session: string | null }

/** One case: a fresh profile (signed in as `account`, or signed out), its page at `hash`, no page error at the end. */
export async function scene(world: World, account: string | null, hash: string, body: (scene: Scene) => Promise<void>,
  options: { width?: number; height?: number; colorScheme?: "light" | "dark"; holdLive?: boolean } = {}): Promise<void> {
  // Every case starts with the page's origin passing the socket through, whatever an earlier case left.
  world.liveDown = false;
  world.releaseLive();
  world.liveHeld = options.holdLive === true;
  const { context, page, errors } = await world.context(options);
  try {
    const session = account === null ? null : await world.signIn(context, account);
    await page.goto(`${world.origin}/${hash}`);
    await body({ context, page, errors, session });
    assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
  } finally { await context.close(); }
}

export const main = (page: Page): Locator => page.locator("main#main");
export const timeline = (page: Page): Locator => page.getByRole("log");
export const roster = (page: Page): Locator => page.getByRole("complementary", { name: "Roster", exact: true });
export const message = (page: Page, seq: number): Locator => timeline(page).locator(`[data-seq="${seq}"]`);
export const indicator = (page: Page): Locator => page.locator("button.conn");
export const bar = (page: Page): Locator => page.locator(".conn-bar");

/** The page's text of a region contains (or lacks) `text`; the failure names only `what`. */
export async function shows(locator: Locator, text: string, what: string): Promise<void> {
  await locator.page().waitForFunction(([element, wanted]) => (element as HTMLElement).innerText.includes(wanted as string), [await locator.elementHandle(), text] as const, { polling: 50 })
    .catch(() => { throw new assert.AssertionError({ message: `expected ${what}` }); });
}
export async function lacks(locator: Locator, text: string, what: string): Promise<void> {
  assert.ok(!(await locator.innerText()).includes(text), `expected no ${what}`);
}
/** Waits until `holds` (a function run in the page with `arg`; the page's policy forbids evaluating strings) is true;
 * the failure names only `what`. */
export async function until<A>(page: Page, holds: (arg: A) => boolean, what: string, arg?: A): Promise<void> {
  await page.waitForFunction(holds, arg as A, { polling: 50 }).catch((error: unknown) => {
    throw new assert.AssertionError({ message: `expected ${what} (${error instanceof Error ? error.message.split("\n")[0] : "failure"})` });
  });
}
/** The text of an element as read: white space collapsed (flex items have no separators in `innerText`). */
export async function text(locator: Locator): Promise<string> {
  return (await locator.innerText()).replace(/\s+/g, " ").trim();
}
export function same(actual: unknown, expected: unknown, what: string): void {
  assert.ok(JSON.stringify(actual) === JSON.stringify(expected), what);
}
/** Lets the page's socket and reads settle: the service owes it nothing and the page has rendered. */
export async function settle(world: World, page: Page): Promise<void> {
  for (let turn = 0; turn < 10_000 && !world.service.live.idle(); turn++) await new Promise((resolve) => setImmediate(resolve));
  await page.evaluate(() => new Promise((resolve) => queueMicrotask(() => resolve(null))));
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
