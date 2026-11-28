/**
 * The shell (U15): sign-in and the account pages through the shared module (views 0a, 0c, 0h, 0j), the masthead's
 * menus, Connect an agent (0k), the end of the session (3d: sign-out, the socket's 4401, a request's 401), another
 * account signed in in another tab (3e), and the page under its content security policy.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import { EPOCH, openWorld, PASSWORD, RESET_CODE, type World } from "./harness.ts";
import { lacks, main, message, roster, same, scene, shows, until } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

test("0a, 0c: the shared module's sign-in; a wrong password is its own refusal, the right one opens the room list (1a)", async () => {
  await scene(world, null, "", async ({ page }) => {
    await page.locator("form[data-account-login]").waitFor();
    assert.equal(await page.getByRole("heading", { name: "Sign in to Blabber", exact: true }).count(), 1, "the module names the application");
    await page.getByLabel("Username", { exact: true }).fill("alice");
    await page.getByLabel("Password", { exact: true }).fill("not the password");
    await page.getByRole("button", { name: "Sign in", exact: true }).click();
    await page.getByText("Invalid username or password. Check both and try again.", { exact: true }).waitFor();
    await page.getByLabel("Password", { exact: true }).fill(PASSWORD);
    await page.getByRole("button", { name: "Sign in", exact: true }).click();
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    await page.getByRole("heading", { name: "No rooms yet", exact: true }).waitFor();
    await page.getByRole("link", { name: "Connect an agent", exact: true }).waitFor();
    assert.equal(await page.title(), "Blabber");
  });
});

test("the user menu: Account and Access tokens of the shared module (0h, 0j), Users for an administrator; the page returns as it was", async () => {
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await page.getByRole("button", { name: "alice" }).click();
    const menu = page.getByRole("menu", { name: "Account" });
    same(await menu.getByRole("menuitem").allInnerTexts(), ["Account", "Access tokens", "Sign out"], "the account menu of a person");
    await menu.getByRole("menuitem", { name: "Access tokens" }).click();
    await page.getByRole("heading", { name: "Access tokens", level: 1 }).waitFor();
    assert.equal(await page.evaluate(() => location.hash), "#account/tokens");
    assert.equal(await main(page).isVisible(), false, "the module hides the page while its section is shown");
    await page.goBack();
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
  });
  await scene(world, "operator", "#/rooms", async ({ page }) => {
    await page.getByRole("button", { name: "operator" }).click();
    same(await page.getByRole("menu", { name: "Account" }).getByRole("menuitem").allInnerTexts(), ["Account", "Access tokens", "Users", "Sign out"], "Users for an administrator");
    await shows(page.getByRole("menu", { name: "Account" }), "administrator", "the role in the menu");
  });
});

test("Connect an agent (0k): four steps; the first opens Access tokens; the room switcher links it (N1)", async () => {
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await page.getByRole("button", { name: /^Rooms/ }).click();
    await page.getByRole("menu", { name: "Switch room" }).getByRole("menuitem", { name: "Connect an agent" }).click();
    await page.getByRole("heading", { name: "Connect an agent", level: 1 }).waitFor();
    same(await page.locator(".step-title").allInnerTexts(), ["Issue an access token", "Store it in a file only you can read", "Point the client at it", "Enable it in a session"], "the four steps");
    await shows(main(page), `"endpoint":"${world.origin}"`, "the page's own origin as the endpoint");
    await page.getByRole("button", { name: "Open Access tokens" }).click();
    await page.getByRole("heading", { name: "Access tokens", level: 1 }).waitFor();
  });
});

test("3d: signing out from the menu shows the sign-in card; nothing of the account stays on the page", async () => {
  await world.join("alice", "signout-room");
  await world.say("alice", "signout-room", "visible before the sign-out");
  await scene(world, "alice", "#/room/signout-room", async ({ page }) => {
    await message(page, 1).waitFor();
    await page.getByRole("button", { name: "alice" }).click();
    await page.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: "Sign out" }).click();
    await page.locator("form[data-account-login]").waitFor();
    await lacks(page.locator("body"), "visible before the sign-out", "message text after the sign-out");
    await lacks(page.locator("body"), "signout-room", "the room after the sign-out");
  });
});

test("3d: the server ends the session (the socket closes with 4401, whoami answers 401): the sign-in card, the workspace cleared", async () => {
  await world.join("alice", "ended-room");
  await world.say("alice", "ended-room", "shown until the session ends");
  await scene(world, "alice", "#/room/ended-room", async ({ page, session }) => {
    await message(page, 1).waitFor();
    world.service.signOut(session!);
    await page.locator("form[data-account-login]").waitFor();
    await lacks(page.locator("body"), "shown until the session ends", "message text");
  });
});

test("3d: a request answered 401 ends the workspace as well", async () => {
  await scene(world, "alice", "#/rooms", async ({ page }) => {
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    await page.route("**/api/v1/rooms", (route) => route.fulfill({ status: 401, contentType: "application/json", body: JSON.stringify({ code: "unauthorized", message: "sign in", reason: null }) }));
    await world.advance(60_000);
    await page.locator("form[data-account-login]").waitFor();
  });
});

test("3e: another tab signs out and signs in as bob: this tab is signed out, then signed in as bob with the notice", async () => {
  await world.join("alice", "alice-room");
  await world.say("alice", "alice-room", "alice's own words");
  await world.join("bob", "bob-room");
  await scene(world, "alice", "#/room/alice-room", async ({ context, page, errors }) => {
    await message(page, 1).waitFor();
    const other = await world.tab(context, errors, EPOCH);
    await other.goto(`${world.origin}/#/rooms`);
    await other.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    await other.getByRole("button", { name: "Account: alice" }).click();
    await other.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: "Sign out" }).click();
    await other.locator("form[data-account-login]").waitFor();
    await page.locator("form[data-account-login]").waitFor();
    await lacks(page.locator("body"), "alice's own words", "the previous account's messages while signed out");
    await other.getByLabel("Username", { exact: true }).fill("bob");
    await other.getByLabel("Password", { exact: true }).fill(PASSWORD);
    await other.getByRole("button", { name: "Sign in", exact: true }).click();
    await other.getByRole("button", { name: "Account: bob" }).waitFor();
    await page.getByRole("button", { name: "Account: bob" }).waitFor();
    await shows(main(page), "You are now signed in as bob. What was shown for alice has been cleared, with alice's drafts and unconfirmed messages.", "the notice of 3e");
    assert.equal(await page.evaluate(() => location.hash), "#/rooms");
    await lacks(page.locator("body"), "alice-room", "the previous account's rooms");
    await shows(main(page), "bob-room", "the rooms of bob");
  });
});

/** What the four stores of browser storage hold, as keys and names only (no stored value leaves the page but whether
 * the theme's value is one of its three). */
async function storage(page: Page) {
  return page.evaluate(async () => ({
    local: Object.keys(localStorage).sort(),
    theme: ["system", "light", "dark"].includes(localStorage.getItem("blabber.theme.preference") ?? "system"),
    session: Object.keys(sessionStorage).sort(),
    databases: (await indexedDB.databases()).map((database) => database.name ?? "").sort(),
    caches: (await caches.keys()).sort(),
  }));
}
/** The only key the brief allows: the theme's choice (shared/ui-web/theme-init.js). A failure names keys, never values. */
async function audit(page: Page, when: string): Promise<void> {
  const stored = await storage(page);
  assert.ok(stored.local.every((key) => key === "blabber.theme.preference"), `localStorage holds only the theme's choice ${when}: ${stored.local.join(", ")}`);
  assert.ok(stored.theme, `the theme's value is one of its three ${when}`);
  assert.deepEqual([stored.session, stored.databases, stored.caches], [[], [], []], `sessionStorage, IndexedDB and Cache Storage empty ${when}`);
}

test("R08, TEST-04: browser storage holds the theme's choice and nothing else, while the room is shown and after sign-out", async () => {
  await world.join("alice", "stored-nothing", { topic: "a topic that is no storage" });
  const agent = await world.agent("bob", "storer", "stored-nothing");
  const seq = await agent.post("a message that is no storage");
  const direct = await agent.post("a direct message that is no storage", ["alice/human"]);
  await scene(world, "alice", "#/room/stored-nothing", async ({ page }) => {
    await page.getByRole("button", { name: "Theme" }).click();
    await page.getByRole("menu", { name: "Theme" }).getByRole("menuitemradio", { name: "Dark" }).click();
    await until(page, () => document.documentElement.dataset.theme === "dark", "the dark theme");
    await message(page, direct).waitFor();
    await message(page, seq).waitFor();
    await roster(page).locator(".h-handle").filter({ hasText: "bob/storer" }).waitFor();
    await page.getByRole("button", { name: "Direct only" }).click();
    await audit(page, "while the timeline and the roster are shown");
    await page.evaluate(() => { location.hash = "#/rooms"; });
    await main(page).getByRole("link", { name: /stored-nothing/ }).waitFor();
    await page.evaluate(() => { location.hash = "#/connect"; });
    await page.getByRole("heading", { name: "Connect an agent", level: 1 }).waitFor();
    await page.getByRole("button", { name: "Open Access tokens" }).click();
    await page.getByRole("heading", { name: "Access tokens", level: 1 }).waitFor();
    await page.goBack();
    await page.getByRole("button", { name: "Account: alice" }).click();
    await page.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: "Sign out" }).click();
    await page.locator("form[data-account-login]").waitFor();
    await audit(page, "after sign-out");
    same((await storage(page)).local, ["blabber.theme.preference"], "the theme's choice was kept");
  });
});

test("AUTH-03: a demotion while the Users view is open: the account outlet is mounted anew; the held administrator's read renders nothing", async () => {
  await scene(world, "operator", "#/rooms", async ({ page }) => {
    world.fullAccounts = true;
    await page.locator('button.conn[data-state="connected"]').waitFor();
    world.holdAccount("/admin/users");
    await page.evaluate(() => { location.hash = "#account/users"; });
    await world.accountWaiting("/admin/users");
    // The outlet of the administrator's authority is marked; a new one carries no mark.
    await page.evaluate(() => { (document.querySelector("[data-account-outlet]") as HTMLElement & { authorityMark?: boolean }).authorityMark = true; });
    world.service.changeAccount("operator", "demote");
    await until(page, () => { const outlet = document.querySelector("[data-account-outlet]") as (HTMLElement & { authorityMark?: boolean }) | null; return outlet !== null && outlet.authorityMark !== true; }, "a new account outlet after the demotion");
    world.releaseAccount("/admin/users");
    // Settled: the new area left the Users section (not an administrator), or the old read painted its table.
    await until(page, () => location.hash !== "#account/users" || document.querySelector('[data-list="users"]') !== null, "the account pages settled");
    assert.equal(await page.locator('[data-list="users"]').count(), 0, "no list of users from the read held across the demotion");
  });
});

test("AUTH-04: a reset redeemed in one tab's signed-in outlet replaces the session; the observing tab, signed out meanwhile, is signed in as the new session", async () => {
  await world.join("alice", "reset-room");
  await world.say("alice", "reset-room", "alice's words before the reset");
  await world.join("bob", "bob-after-reset");
  const { context, page: observing, errors } = await world.context();
  world.fullAccounts = true;
  // No live socket in either tab: the redeeming tab's own 4401 would end its outlet, and the module's redemption with
  // it, before the answer (a defect reported apart); the observing tab is signed out by reads answered 401.
  world.liveHeld = true;
  try {
    await world.signIn(context, "alice");
    await observing.goto(`${world.origin}/#/room/reset-room`);
    await message(observing, 1).waitFor();
    // The reset link, opened while signed in: the module shows its form in the signed-in outlet.
    const other = await world.tab(context, errors, EPOCH);
    await other.goto(`${world.origin}/#account-enroll=${RESET_CODE}`);
    const form = other.locator('form[data-view="enrollment"]');
    await form.waitFor();
    assert.equal(await other.locator("[data-account-outlet] form[data-view=enrollment]").count(), 1, "in the signed-in outlet");
    await form.getByLabel("Password", { exact: true }).fill(PASSWORD);
    await form.getByLabel("Enter the 6-digit code the app shows").fill("123456");
    world.holdAccount("/enrollments/redeem");
    await form.getByRole("button", { name: "Replace credentials and sign in" }).click();
    await world.accountWaiting("/enrollments/redeem");
    // The server replaced alice's session; the observing tab reads everything again (the browser's network is back) and
    // is signed out before the new cookie exists. (The clock is the context's: running it would sign the redeeming tab
    // out as well.)
    await observing.evaluate(() => window.dispatchEvent(new Event("online")));
    await observing.locator("form[data-account-login]").waitFor();
    world.releaseAccount("/enrollments/redeem");
    await other.getByRole("button", { name: "Account: bob" }).waitFor();
    await observing.getByRole("button", { name: "Account: bob" }).waitFor();
    await shows(main(observing), "You are now signed in as bob.", "the notice of 3e");
    await lacks(observing.locator("body"), "alice's words before the reset", "the previous account's messages");
    assert.equal(errors.length, 0, `no page error or policy violation (${errors.length})`);
  } finally {
    world.releaseAccounts();
    world.fullAccounts = false;
    await context.close();
  }
});

test("the page under its policy: a hostile body stays text, no policy violation, nothing of a message in browser storage", async () => {
  await world.join("alice", "hostile");
  const agent = await world.agent("bob", "mallory", "hostile");
  const seq = await agent.post("<img src=x onerror=\"document.title='owned'\"> [click](javascript:alert(1)) <script>document.title='owned'</script> https://example.org/safe");
  await scene(world, "alice", "#/room/hostile", async ({ page }) => {
    const shown = message(page, seq);
    await shown.waitFor();
    assert.equal(await shown.locator("img, script, iframe").count(), 0, "no element from the body");
    same(await shown.locator(".msg-body a").evaluateAll((links) => links.map((link) => (link as HTMLAnchorElement).href)), ["https://example.org/safe"], "only the http link is a link");
    await shows(shown, "<script>", "the markup as text");
    assert.notEqual(await page.title(), "owned");
    const stored = await page.evaluate(() => [...Object.keys(localStorage), ...Object.keys(sessionStorage)].map((key) => `${key}=${localStorage.getItem(key) ?? sessionStorage.getItem(key)}`));
    assert.ok(stored.every((entry) => !entry.includes("example.org") && !entry.includes("click")), "no message text in browser storage");
    await until(page, () => document.documentElement.dataset.app === "blabber", "the application's accent");
  });
});

test("U15-01: the credential ends (4401) while whoami waits or fails: the sign-in state at once, nothing of the account on screen", async () => {
  for (const variant of ["held", "unavailable"] as const) {
    await world.join("alice", `ended-${variant}`);
    await world.say("alice", `ended-${variant}`, `shown until the credential ends ${variant}`);
    await scene(world, "alice", `#/room/ended-${variant}`, async ({ page, session }) => {
      await message(page, 1).waitFor();
      let release: () => void = () => undefined;
      const held = new Promise<void>((resolve) => { release = resolve; });
      await page.route("**/api/v1/whoami", async (route) => {
        if (variant === "held") { await held; await route.continue(); return; }
        await route.fulfill({ status: 503, contentType: "application/json", headers: { "Retry-After": "5" }, body: JSON.stringify({ code: "unavailable", message: "service unavailable", reason: null }) });
      });
      world.service.signOut(session!);
      await page.locator("form[data-account-login]").waitFor();
      await lacks(page.locator("body"), `shown until the credential ends ${variant}`, "message text");
      await lacks(page.locator("body"), `ended-${variant}`, "the room");
      assert.equal(await page.locator("button.conn").count(), 0, "no connection indicator, never Connected");
      release();
    });
  }
});

test("U15-02: identity answers out of order: an earlier read is aborted by a newer one; neither its late 401 nor its late success applies", async () => {
  await world.join("alice", "ordered");
  for (const late of ["401", "success after a sign-out"] as const) {
    await scene(world, "alice", "#/room/ordered", async ({ page, session }) => {
      await page.getByRole("heading", { name: "ordered" }).waitFor();
      let calls = 0, arrived: (route: import("playwright-core").Route) => void = () => undefined;
      const first = new Promise<import("playwright-core").Route>((resolve) => { arrived = resolve; });
      await page.route("**/api/v1/whoami", async (route) => { if (++calls === 1) arrived(route); else await route.continue(); });
      await page.evaluate(() => document.dispatchEvent(new Event("account:changed")));
      const held = await first;
      const aborted = page.waitForEvent("requestfailed", (request) => request === held.request());
      const answer = late === "401" ? null : await held.fetch();
      if (late !== "401") world.service.signOut(session!);
      const newer = page.waitForResponse("**/api/v1/whoami");
      await page.evaluate(() => document.dispatchEvent(new Event("account:changed")));
      await newer;
      if (late === "401") await page.getByRole("heading", { name: "ordered" }).waitFor();
      else await page.locator("form[data-account-login]").waitFor();
      // The earlier read was aborted when the newer one started: the page itself gave it up.
      await aborted;
      // Delivering its answer now changes nothing (an aborted request cannot be fulfilled; that is no failure here).
      await (answer === null
        ? held.fulfill({ status: 401, contentType: "application/json", body: JSON.stringify({ code: "unauthorized", message: "sign in", reason: null }) })
        : held.fulfill({ response: answer })).catch(() => undefined);
      if (late === "401") assert.equal(await page.locator("form[data-account-login]").count(), 0, "still signed in");
      else assert.equal(await page.getByRole("heading", { name: "Rooms", level: 1 }).count(), 0, "no workspace after the sign-out");
    });
  }
});
