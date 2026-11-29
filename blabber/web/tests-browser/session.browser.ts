/**
 * The person's own session change (C3): a password change, and a reset or an invitation link redeemed in the signed-in
 * outlet. In the bad order the server ends the old session before the answer that carries the new cookie arrives, so the
 * page's socket is closed with 4401 first: the page keeps the account outlet (and with it the module's request) until
 * the operation has settled, shows nothing of the workspace and reads nothing meanwhile, then identifies. In the good
 * order the answer arrives first: the page identifies once after the operation and tells the other tabs.
 *
 * The page sees the operation by the module's markup (the submitting form's `aria-busy` in the password section and on
 * the enrollment form), which is no part of the module's host contract: these cases pin it.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import { pathToFileURL } from "node:url";
import type { BrowserContext, Page } from "playwright-core";
import { LIVE_TIMING } from "../src/live.ts";
import { EPOCH, INVITE_CODE, openWorld, PASSWORD, RESET_CODE, type World } from "./harness.ts";
import { indicator, lacks, main, message, redacted, roster, same, shows, timeline } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

/** The failure bound of a wait for something these cases cause. */
const WAIT_MS = 15_000;
/** The shared module's own request deadline, its production value (`AbortSignal.timeout`, which Playwright's clock
 * fakes: the context's clock drives it). */
const { ACCOUNT_REQUEST_TIMEOUT_MS: MODULE_DEADLINE_MS } = await import(pathToFileURL(new URL("../../../shared/account-web/account-client.js", import.meta.url).pathname).href) as { ACCOUNT_REQUEST_TIMEOUT_MS: number };
const SECOND_MS = 1_000;
/** A close of the socket that is no end of the session ("try again later"): the page reconnects. */
const RECONNECT_CLOSE = 1013;
const COOKIE = "blabber-dev";
const OTHER_PASSWORD = "another synthetic password";

/** Whose live session the context's cookie is now (`null`: no cookie, or one that no longer authenticates). */
async function cookieAccount(context: BrowserContext): Promise<string | null> {
  const cookie = (await context.cookies()).find((entry) => entry.name === COOKIE);
  if (cookie === undefined) return null;
  return world.service.liveCaller({ kind: "cookie", session: cookie.value, actor: undefined })?.account ?? null;
}

async function session(context: BrowserContext): Promise<string> {
  const cookie = (await context.cookies()).find((entry) => entry.name === COOKIE);
  if (cookie === undefined) throw new Error("no session cookie");
  return cookie.value;
}

const connected = (page: Page) => page.locator('button.conn[data-state="connected"]');

/** A fresh profile signed in as alice, `tab` at `hash` with its socket connected, everything of the account plane. */
function signedIn(hash: string): Promise<{ context: BrowserContext; tab: Page; errors: string[] }> { return signedInAs("alice", hash); }

async function signedInAs(account: string, hash: string): Promise<{ context: BrowserContext; tab: Page; errors: string[] }> {
  world.releaseAccounts();
  const { context, page: tab, errors } = await world.context();
  world.fullAccounts = true;
  await world.signIn(context, account);
  await tab.goto(`${world.origin}/${hash}`);
  await connected(tab).waitFor();
  return { context, tab, errors };
}

/** Another tab of the context at the room list, connected. */
async function otherTab(context: BrowserContext, errors: string[]): Promise<Page> {
  const other = await world.tab(context, errors, EPOCH);
  await other.goto(`${world.origin}/#/rooms`);
  await connected(other).waitFor();
  return other;
}

/** Records every request of the server's API `page` sends from now on (method and path; no query, body or header). */
function record(page: Page): string[] {
  const requested: string[] = [];
  page.on("request", (request) => { const path = new URL(request.url()).pathname; if (path.startsWith("/api/")) requested.push(`${request.method()} ${path}`); });
  return requested;
}

/** Marks the room page, its timeline and its roster as they are in the document now; `marked` counts those still in it. */
async function markRegions(tab: Page): Promise<void> {
  for (const region of [main(tab), timeline(tab), roster(tab)]) {
    await region.evaluate((element) => { const page = window as unknown as { c3Regions?: Element[] }; page.c3Regions = [...(page.c3Regions ?? []), element]; });
  }
}
const marked = (tab: Page): Promise<{ all: number; connected: number }> => tab.evaluate(() => {
  const regions = (window as unknown as { c3Regions: Element[] }).c3Regions;
  return { all: regions.length, connected: regions.filter((element) => element.isConnected).length };
});

/** From now on, whether the page ever showed its signed-out view (the module's sign-in mount), however briefly. */
async function watchSignedOut(page: Page): Promise<() => Promise<boolean>> {
  await page.evaluate(() => {
    const seen = { signedOut: document.querySelector("[data-account-auth]") !== null };
    (window as unknown as { c3Seen: typeof seen }).c3Seen = seen;
    new MutationObserver((records) => {
      for (const change of records) for (const node of change.addedNodes) {
        if (node instanceof Element && (node.matches("[data-account-auth]") || node.querySelector("[data-account-auth]") !== null)) seen.signedOut = true;
      }
    }).observe(document, { subtree: true, childList: true });
  });
  return () => page.evaluate(() => (window as unknown as { c3Seen: { signedOut: boolean } }).c3Seen.signedOut);
}

/** Changes alice's password in the module's Password section; the requests from the submission on are recorded. */
async function changePassword(tab: Page, current: string): Promise<string[]> {
  await tab.evaluate(() => { location.hash = "#account/password"; });
  await redacted(() => tab.getByLabel("Current password").fill(current), "type the current password");
  await redacted(() => tab.getByLabel("New password").fill(OTHER_PASSWORD), "type the new password");
  const requested = record(tab);
  await tab.getByRole("button", { name: "Change password" }).click();
  return requested;
}

/** Opens the link of `code` in `tab` (its form in the signed-in outlet), then the room `room` beside it. */
async function openLink(tab: Page, code: string, room: string): Promise<void> {
  await redacted(() => tab.goto(`${world.origin}/?link#account-enroll=${code}`), "open the enrollment address");
  await tab.locator('[data-account-outlet] form[data-view="enrollment"]').waitFor();
  await connected(tab).waitFor();
  await tab.evaluate((hash) => { location.hash = hash; }, `#/room/${room}`);
}

/** Redeems the link whose form `tab` shows; the requests from the submission on are recorded. */
async function redeem(tab: Page, after: string): Promise<string[]> {
  const form = tab.locator('form[data-view="enrollment"]');
  if (after === "carol") await form.getByLabel("E-mail").fill("carol@example.net");
  await redacted(() => form.getByLabel("Password", { exact: true }).fill(PASSWORD), "type the password");
  await redacted(() => form.getByLabel("Enter the 6-digit code the app shows").fill("123456"), "type the one-time code");
  const requested = record(tab);
  await form.locator('button[type="submit"]').click();
  return requested;
}

const PASSWORD_CHANGE = ["GET /api/account/v1", "GET /api/account/v1/profile", "POST /api/account/v1/profile/password"];
const WHOAMI = "GET /api/v1/whoami";

const OPERATIONS = [
  { name: "a password change", key: "password", path: "/profile/password", after: "alice", code: null, own: PASSWORD_CHANGE },
  { name: "a reset link redeemed in the signed-in outlet", key: "reset", path: "/enrollments/redeem", after: "bob", code: RESET_CODE, own: ["POST /api/account/v1/enrollments/redeem"] },
  { name: "an invitation link redeemed in the signed-in outlet", key: "invite", path: "/enrollments/redeem", after: "carol", code: INVITE_CODE, own: ["POST /api/account/v1/enrollments/redeem"] },
] as const;

for (const operation of OPERATIONS) {
  test(`C3: ${operation.name}, the session's end reaching the page before the answer: held, nothing of the workspace left; the tab and another tab end signed in on the new session`, async () => {
    const room = `c3-${operation.key}-ended-first`;
    await world.join("alice", room);
    await world.say("alice", room, "alice's words before the change");
    const { context, tab, errors } = await signedIn(`#/room/${room}`);
    try {
      const other = await otherTab(context, errors);
      if (operation.code !== null) await openLink(tab, operation.code, room);
      await message(tab, 1).waitFor();
      await roster(tab).waitFor({ state: "attached" });
      await markRegions(tab);
      // The server's bad order: the old session ends, its sockets are closed with 4401, and only then the answer.
      world.holdAccount(operation.path);
      const requested = operation.code === null ? await changePassword(tab, PASSWORD) : await redeem(tab, operation.after);
      await world.accountWaiting(operation.path);
      await indicator(tab).waitFor({ state: "detached" });
      await other.locator("form[data-account-login]").waitFor();
      // The hold: the outlet with the submitting form stays, nothing of the workspace is in the document, nothing is read.
      assert.equal(await tab.locator("[data-account-outlet] form[aria-busy=true]").count(), 1, "the account outlet with the submitting form stays in the document");
      same(await marked(tab), { all: 3, connected: 0 }, "the room page, its timeline and its roster left the document");
      await lacks(tab.locator("body"), "alice's words before the change", "a message of the ended workspace");
      await lacks(tab.locator("body"), room, "the room of the ended workspace");
      assert.equal(await tab.title(), "Blabber", "no room in the title");
      assert.equal(await tab.locator("form[data-account-login]").count(), 0, "no sign-in card while the change is in flight");
      same(requested, operation.own, "the requests since the submission");
      world.releaseAccount(operation.path);
      await tab.getByRole("button", { name: `Account: ${operation.after}` }).waitFor();
      await other.getByRole("button", { name: `Account: ${operation.after}` }).waitFor();
      assert.equal(await cookieAccount(context), operation.after, "the browser holds the new session");
      if (operation.code === null) {
        same(requested[operation.own.length], WHOAMI, "the page's first request after the change: the identity read");
        // The same account goes on in a new workspace; its outlet is new, so the module renders the section afresh.
        await tab.getByRole("heading", { name: "Password", level: 1 }).waitFor();
        assert.equal(await tab.getByText("Password changed.", { exact: false }).count(), 0, "the module's confirmation went with the old outlet");
        await tab.goBack();
        await message(tab, 1).waitFor();
      } else await shows(other.locator("main#main"), `You are now signed in as ${operation.after}.`, "the notice of 3e in the other tab");
      assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
    } finally {
      world.releaseAccounts();
      world.fullAccounts = false;
      await context.close();
    }
  });

  test(`C3: ${operation.name}, the answer reaching the page before the session's end: the other tab learns the new session from the page; neither is signed out`, async () => {
    const room = `c3-${operation.key}-answered-first`;
    await world.join("alice", room);
    await world.say("alice", room, "alice's words before the change");
    const { context, tab, errors } = await signedIn(`#/room/${room}`);
    world.answerFirst = true;
    try {
      const other = await otherTab(context, errors);
      const signedOutOther = await watchSignedOut(other);
      const old = await session(context);
      if (operation.code === null) {
        await message(tab, 1).waitFor();
        const signedOutTab = await watchSignedOut(tab);
        // Each tab opens a socket of the new credential before the server ends the old session.
        const fresh = [tab, other].map((page) => page.waitForEvent("websocket", { timeout: WAIT_MS }));
        const requested = await changePassword(tab, PASSWORD);
        await Promise.all(fresh);
        await connected(tab).waitFor();
        await connected(other).waitFor();
        world.service.signOut(old);
        await world.quiet();
        same(requested[operation.own.length], WHOAMI, "the page's first request after the change: the identity read");
        assert.equal(await signedOutTab(), false, "the tab never showed its signed-out view");
        assert.equal(await signedOutOther(), false, "the other tab never showed its signed-out view");
        await connected(tab).waitFor();
        await connected(other).waitFor();
        await tab.goBack();
        await message(tab, 1).waitFor();
      } else {
        await openLink(tab, operation.code, room);
        await message(tab, 1).waitFor();
        await redeem(tab, operation.after);
        await tab.getByRole("button", { name: `Account: ${operation.after}` }).waitFor();
        await other.getByRole("button", { name: `Account: ${operation.after}` }).waitFor();
        await shows(other.locator("main#main"), `You are now signed in as ${operation.after}.`, "the notice of 3e in the other tab");
        // (The reloaded tab's earlier document keeps no socket the harness could wait for.)
        await tab.close();
        world.service.signOut(old);
        await world.quiet();
        assert.equal(await signedOutOther(), false, "the other tab never showed its signed-out view");
      }
      assert.equal(await cookieAccount(context), operation.after, "the browser holds the new session");
      assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
    } finally {
      world.answerFirst = false;
      world.releaseAccounts();
      world.fullAccounts = false;
      await context.close();
    }
  });
}

/** Records every failed request of the password change (the module's abort among them). */
function failures(tab: Page): string[] {
  const failed: string[] = [];
  tab.on("requestfailed", (request) => { if (new URL(request.url()).pathname === "/api/account/v1/profile/password") failed.push("the password change failed"); });
  return failed;
}

/** Marks the account outlet in the document now; `outletKept` says whether that node is still the page's outlet. */
async function markOutlet(tab: Page): Promise<void> {
  await tab.locator("[data-account-outlet]").evaluate((element) => { (window as unknown as { c3Outlet: Element }).c3Outlet = element; });
}
const outletKept = (tab: Page): Promise<boolean> => tab.evaluate(() => document.querySelector("[data-account-outlet]") === (window as unknown as { c3Outlet: Element }).c3Outlet);

/** Once the page has concluded after the held change: signed in as `account`, or at sign-in. */
const concluded = (tab: Page, account: string): Promise<void> =>
  tab.locator("form[data-account-login]").or(tab.getByRole("button", { name: `Account: ${account}` })).waitFor();

test("C3: a password change, a `rooms` frame that starts a new authority epoch reaching the page ahead of the session's end: the outlet is not replaced and the request not aborted; the tab ends signed in", async () => {
  const room = "c3-rooms-frame";
  await world.join("alice", room);
  await world.say("alice", room, "alice's words in a room of others");
  // An administrator's page that shows a room of others: a `rooms` frame purges it, a new authority epoch.
  const { context, tab, errors } = await signedInAs("operator", `#/room/${room}`);
  world.answerFirst = true;
  try {
    await message(tab, 1).waitFor();
    const old = await session(context);
    const failed = failures(tab);
    world.holdAccount("/profile/password");
    await changePassword(tab, PASSWORD);
    await world.accountWaiting("/profile/password");
    await markOutlet(tab);
    // A room appears in the administrator's list: the `rooms` frame; the page purges and reads its identity.
    const identified = tab.waitForResponse((response) => new URL(response.url()).pathname === "/api/v1/whoami", { timeout: WAIT_MS });
    await world.join("alice", `${room}-after`);
    await identified;
    assert.equal(await outletKept(tab), true, "the account outlet with the submitting form is not replaced");
    // Only then the server ends the old session (4401), and then its answer arrives.
    world.service.signOut(old);
    await indicator(tab).waitFor({ state: "detached" });
    world.releaseAccount("/profile/password");
    await concluded(tab, "operator");
    same(failed, [], "the password change was not aborted");
    assert.equal(await tab.getByRole("button", { name: "Account: operator" }).count(), 1, "the tab ends signed in");
    assert.equal(await cookieAccount(context), "operator", "the browser holds the new session");
    assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
  } finally {
    world.answerFirst = false;
    world.releaseAccounts();
    world.fullAccounts = false;
    await context.close();
  }
});

test("C3: a password change, the socket opened again with the ended cookie ahead of its 4401: the account module is not made to re-verify, the request not aborted; the tab ends signed in", async () => {
  const { context, tab, errors } = await signedIn("#/rooms");
  world.answerFirst = true;
  try {
    const old = await session(context);
    const failed = failures(tab);
    world.holdAccount("/profile/password");
    await changePassword(tab, PASSWORD);
    await world.accountWaiting("/profile/password");
    // The socket ends (not 4401); its next attempt waits at the server's door while the old session ends.
    world.liveHeld = true;
    world.service.live.closeSockets("alice", RECONNECT_CLOSE);
    await tab.locator('button.conn[data-state="reconnecting"]').waitFor({ state: "attached" });
    const reopened = tab.waitForEvent("websocket", { timeout: WAIT_MS });
    await tab.clock.runFor(LIVE_TIMING.firstRetryMs);
    await reopened;
    world.service.signOut(old);
    // The socket opens with the ended cookie, then the server closes it with 4401.
    world.releaseLive();
    await indicator(tab).waitFor({ state: "detached" });
    world.releaseAccount("/profile/password");
    await concluded(tab, "alice");
    same(failed, [], "the password change was not aborted");
    assert.equal(await tab.getByRole("button", { name: "Account: alice" }).count(), 1, "the tab ends signed in");
    assert.equal(await cookieAccount(context), "alice", "the browser holds the new session");
    assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
  } finally {
    world.answerFirst = false;
    world.liveHeld = false;
    world.releaseLive();
    world.releaseAccounts();
    world.fullAccounts = false;
    await context.close();
  }
});

test("C3 edge: the session ends while nothing of the person's own is in flight: the sign-in card at once, as before", async () => {
  const { context, tab, errors } = await signedIn("#account/password");
  try {
    await tab.getByRole("button", { name: "Change password" }).waitFor();
    world.service.signOut(await session(context));
    await tab.locator("form[data-account-login]").waitFor();
    assert.equal(await tab.locator("[data-account-outlet]").count(), 0, "no account outlet");
    assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
  } finally {
    world.fullAccounts = false;
    await context.close();
  }
});

test("C3 edge: a refused password change changes nothing: the same session, the same socket, the workspace kept; the page identifies once after it", async () => {
  await world.join("alice", "c3-refused");
  await world.say("alice", "c3-refused", "alice's words before the refusal");
  const { context, tab, errors } = await signedIn("#/room/c3-refused");
  try {
    await message(tab, 1).waitFor();
    const before = await session(context);
    const sockets: string[] = [];
    tab.on("websocket", (socket) => sockets.push(socket.url()));
    const identified = tab.waitForResponse((response) => new URL(response.url()).pathname === "/api/v1/whoami", { timeout: WAIT_MS });
    const requested = await changePassword(tab, "not the current password");
    await tab.getByText("Your current password was not accepted.", { exact: true }).waitFor();
    await identified;
    assert.equal(await session(context) === before, true, "the same cookie");
    assert.equal(await cookieAccount(context), "alice", "the session still authenticates");
    await tab.goBack();
    await message(tab, 1).waitFor();
    await connected(tab).waitFor();
    same(sockets, [], "no new socket");
    same(requested, [...PASSWORD_CHANGE, WHOAMI], "the requests since the submission");
    assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
  } finally {
    world.fullAccounts = false;
    await context.close();
  }
});

test("C3 edge: a password change whose answer never comes is held until the module's own request deadline ends it, and not before; then the page identifies: signed out", async () => {
  const { context, tab, errors } = await signedIn("#/rooms");
  try {
    world.holdAccount("/profile/password");
    const events: string[] = [];
    tab.on("requestfailed", (request) => { if (new URL(request.url()).pathname === "/api/account/v1/profile/password") events.push("the change ended without an answer"); });
    tab.on("request", (request) => { if (new URL(request.url()).pathname === "/api/v1/whoami") events.push("an identity read"); });
    const requested = await changePassword(tab, PASSWORD);
    await world.accountWaiting("/profile/password");
    await indicator(tab).waitFor({ state: "detached" });
    // A second before the module's deadline (the context's clock): still held.
    await world.advance(MODULE_DEADLINE_MS - SECOND_MS);
    assert.equal(await tab.locator("[data-account-outlet] form[aria-busy=true]").count(), 1, "held: the outlet with the submitting form");
    assert.equal(await tab.locator("form[data-account-login]").count(), 0, "no sign-in card while held");
    same(events, [], "nothing ended, nothing read while held");
    same(requested, PASSWORD_CHANGE, "the requests since the submission");
    await world.advance(SECOND_MS);
    await tab.locator("form[data-account-login]").waitFor();
    // (Playwright reports a request's failure and the next request on separate channels, in no causal order.)
    same([...events].sort(), ["an identity read", "the change ended without an answer"], "at the deadline the module's request ended, and the page identified once");
    assert.equal(await cookieAccount(context), null, "the answer with the new cookie never came: no live session");
    assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
  } finally {
    world.releaseAccounts();
    world.fullAccounts = false;
    await context.close();
  }
});

test("account:session is no event of the page (the shared module never sends it): dispatched, it reads nothing", async () => {
  const { context, tab, errors } = await signedIn("#/rooms");
  try {
    const requested = record(tab);
    await tab.evaluate(() => document.dispatchEvent(new Event("account:session")));
    // The module's own event does read the identity: once its read is answered, the earlier event had its chance.
    const identified = tab.waitForResponse((response) => new URL(response.url()).pathname === "/api/v1/whoami", { timeout: WAIT_MS });
    await tab.evaluate(() => document.dispatchEvent(new Event("account:changed")));
    await identified;
    same(requested.filter((line) => line === WHOAMI), [WHOAMI], "one identity read: the module's event's");
    assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
  } finally {
    world.fullAccounts = false;
    await context.close();
  }
});
