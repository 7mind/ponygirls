/**
 * Chromium (pinned, `PLAYWRIGHT_BROWSERS_PATH`) against the proxy's origin, on real time: a device is one browser profile
 * with its page; page errors and the browser's error lines are collected as the dashboard's own Chromium cases collect
 * them. Sign-in through the page uses the shared account module's login card; a device signed in by the driver (a
 * `Device` of `http.ts`) gives its session cookie to a profile, as the browser would have stored it.
 */
import { chromium, type APIResponse, type Browser, type BrowserContext, type Page, type Response } from "playwright-core";
import { UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { MAX_RESPONSE_BYTES, PLAIN_HTTP_COOKIE } from "../../contract-suite/src/http.ts";
import { ACCOUNT_API, accountBytes, type Device } from "./http.ts";
import { HOSTNAME } from "./environment.ts";
import { redacted } from "../../web/tests-browser/scenes.ts";

export { redacted };

/** How long one step of the page may take before the scenario fails (a bound, never a wait for an outcome). */
export const UI_BOUND_MS = 30_000;

export interface Tab { context: BrowserContext; page: Page; errors: string[] }

export class Browsers {
  private constructor(readonly browser: Browser, private readonly origin: string) {}

  static async launch(origin: string): Promise<Browsers> {
    return new Browsers(await chromium.launch({ headless: true }), origin);
  }

  watch(page: Page, errors: string[]): void {
    page.setDefaultTimeout(UI_BOUND_MS);
    page.on("pageerror", (error) => errors.push(`page error: ${error.message}`));
    page.on("console", (message) => {
      const line = message.text();
      if (message.type() === "error" && !line.startsWith("Failed to load resource:") && !/^WebSocket connection to '.*' failed/.test(line)) errors.push(`console: ${line}`);
    });
  }

  /** A fresh browser profile and its first page (not yet navigated). */
  async device(): Promise<Tab> {
    const context = await this.browser.newContext({ viewport: { width: 1440, height: 900 }, locale: "en-GB", timezoneId: "UTC", serviceWorkers: "block" });
    const page = await context.newPage();
    const errors: string[] = [];
    this.watch(page, errors);
    return { context, page, errors };
  }

  async tab(context: BrowserContext, errors: string[]): Promise<Page> {
    const page = await context.newPage();
    this.watch(page, errors);
    return page;
  }

  /** The session of `device` in this profile: the cookie the server set, host-only, as the browser stores it. */
  async adopt(context: BrowserContext, device: Device): Promise<void> {
    if (device.cookie === null) throw new Error("the device holds no session");
    await context.addCookies([{ name: PLAIN_HTTP_COOKIE, value: device.cookie, domain: HOSTNAME, path: "/", httpOnly: true, sameSite: "Strict" }]);
  }

  async open(page: Page, hash: string): Promise<void> { await page.goto(`${this.origin}/${hash}`); }

  async close(): Promise<void> { await this.browser.close(); }
}

export const loginCard = (page: Page) => page.locator("form[data-account-login]");
export const userButton = (page: Page, id: string) => page.getByRole("button", { name: `Account: ${id}` });

/** A browser exchange read by the scenario itself, including route.fetch() intercepted answers. */
export async function pageBytes(response: Response | APIResponse): Promise<Buffer> {
  const headers = response.headers();
  if (headers["content-type"]?.toLowerCase() !== UEBA_MEDIA_TYPE || Number(headers["content-length"]) > MAX_RESPONSE_BYTES) {
    throw new Error(`expected a bounded UEBA reply (status ${response.status()})`);
  }
  const bytes = await response.body();
  if (bytes.length > MAX_RESPONSE_BYTES) throw new Error("oversized browser reply");
  return bytes;
}

/** Replace a second tab's account without a page reload or navigating through the sign-in card. */
export async function signInFromTab(page: Page, login: string, password: string): Promise<number> {
  const path = `${ACCOUNT_API}/login`;
  const bytes = accountBytes("POST", path, { login, password });
  let status = 0;
  await redacted(async () => {
    status = await page.evaluate(async ({ path, media, body }) => {
      const response = await fetch(path, { method: "POST", credentials: "same-origin", redirect: "manual",
        headers: { Accept: media, "Content-Type": media, "X-Account-Request": "1" }, body: Uint8Array.from(body) });
      if (response.headers.get("Content-Type")?.toLowerCase() !== media) throw new Error("unexpected account response");
      return response.status;
    }, { path, media: UEBA_MEDIA_TYPE, body: Array.from(bytes) });
  }, `sign ${login} in from the other tab`);
  return status;
}

/** Signs in through the shared module's login card (password, then the code when the account requires one). */
export async function signInThroughPage(page: Page, login: string, password: string, code?: () => string): Promise<void> {
  const card = loginCard(page);
  await card.waitFor();
  await card.getByLabel("Username", { exact: true }).fill(login);
  await redacted(() => card.getByLabel("Password", { exact: true }).fill(password), `type ${login}'s password into the login card`);
  await card.getByRole("button", { name: "Sign in", exact: true }).click();
  if (code !== undefined) {
    const second = page.locator("form[data-account-login-totp]");
    await second.getByRole("heading", { name: "Enter your authenticator code" }).waitFor();
    const value = code();
    await redacted(() => second.getByLabel("6-digit code", { exact: true }).fill(value), `type ${login}'s authenticator code`);
    await second.getByRole("button", { name: "Verify and sign in", exact: true }).click();
  }
}

export async function accountMenu(page: Page, id: string, item: string): Promise<void> {
  await userButton(page, id).click();
  await page.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: item }).click();
}

export async function signOutThroughPage(page: Page, id: string): Promise<void> {
  await accountMenu(page, id, "Sign out");
  await loginCard(page).waitFor();
}

/** Whether the page shows `value` anywhere: its markup, its text, any field's value. Returns a boolean only. */
export const pageHolds = (page: Page, value: string): Promise<boolean> => page.evaluate((wanted) => [document.documentElement.outerHTML, document.body.innerText,
  ...[...document.querySelectorAll("input, textarea")].map((field) => (field as HTMLInputElement).value)].some((text) => text.includes(wanted)), value);

/** Whether browser storage of the page's origin holds `value` in a key or a value (localStorage, sessionStorage), and the
 * names of IndexedDB databases and caches (none expected). Booleans and counts only. */
export const storageHolds = (page: Page, value: string): Promise<{ inStorage: boolean; databases: number; caches: number }> => page.evaluate(async (wanted) => {
  const stores = [localStorage, sessionStorage];
  const inStorage = stores.some((store) => Object.keys(store).some((key) => key.includes(wanted) || (store.getItem(key) ?? "").includes(wanted)));
  return { inStorage, databases: (await indexedDB.databases()).length, caches: (await caches.keys()).length };
}, value);
