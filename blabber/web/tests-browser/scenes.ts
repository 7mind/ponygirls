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
  options: { width?: number; height?: number; colorScheme?: "light" | "dark" } = {}): Promise<void> {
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
