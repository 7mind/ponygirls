/**
 * The shell (U15): sign-in and the account pages through the shared module (views 0a, 0c, 0h, 0j), the masthead's
 * menus, Connect an agent (0k), the end of the session (3d: sign-out, the socket's 4401, a request's 401), another
 * account signed in in another tab (3e), and the page under its content security policy.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import { openWorld, PASSWORD, type World } from "./harness.ts";
import { lacks, main, message, same, scene, shows, until } from "./scenes.ts";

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
    await world.advance(page, 60_000);
    await page.locator("form[data-account-login]").waitFor();
  });
});

test("3e: another account signs in in another tab: this tab shows that account's workspace and says what was cleared", async () => {
  await world.join("alice", "alice-room");
  await world.say("alice", "alice-room", "alice's own words");
  await world.join("bob", "bob-room");
  await scene(world, "alice", "#/room/alice-room", async ({ context, page }) => {
    await message(page, 1).waitFor();
    const other = await context.newPage();
    await other.clock.install({ time: Date.UTC(2026, 10, 26, 14) });
    await other.goto(`${world.origin}/#/rooms`);
    await other.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    const status = await other.evaluate(async (password) => (await fetch("/api/account/v1/login", { method: "POST", headers: { "Content-Type": "application/json", "X-Account-Request": "1" },
      body: JSON.stringify({ login: "bob", password }) })).status, PASSWORD);
    assert.equal(status, 200);
    await page.getByRole("button", { name: "bob" }).waitFor();
    await shows(main(page), "You are now signed in as bob. What was shown for alice has been cleared, with alice's drafts and unconfirmed messages.", "the notice of 3e");
    assert.equal(await page.evaluate(() => location.hash), "#/rooms");
    await lacks(page.locator("body"), "alice's own words", "the previous account's messages");
    await lacks(page.locator("body"), "alice-room", "the previous account's rooms");
    await shows(main(page), "bob-room", "the rooms of bob");
    await other.close();
  });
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
