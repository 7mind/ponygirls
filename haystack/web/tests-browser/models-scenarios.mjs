// The Models view of the dashboard (shared/models-web) on the real servers of the find leg: the built dashboard as
// the selected Scala/native server serves it, the server's own /api/models/v1, pinned Chromium. find.mjs runs these
// after its own checks, on its two servers: the one with the stub embedding endpoint has by then embedded the leg's
// records, answered its queries and met the stub's outage, and its loop has usually written a minute or more.
//
// The scenario with a recorded point is the last: it is the only place where the executable's own loop, the plane and
// the page meet, and the loop writes at the minute boundaries of the real clock. A server has no clock to move, so
// that scenario waits in real time, once, and says for what (RECORDED_POINT_MS).
import assert from "node:assert/strict";
import { MODELS_REQUEST_TIMEOUT_MS } from "../../../shared/models-web/models-client.js";
import { modelsViewFlow } from "../../../shared/models-web/tests/e2e/view.mjs";

const DESKTOP = { width: 1440, height: 900 };
/** Low enough for the first page of a list to scroll. */
const SHORT = { width: 1440, height: 500 };
const MODELS_API = "/api/models/v1";
const OUTLET = "[data-models-outlet]";
const POLL_MS = 2000;
/** A fragment of the Models view that also reads as a Browse link with a legacy URL filter, and what the workspace rewrites such a link to. */
const LEGACY_LOOKING = "#models?project=notes";
const MIGRATED = "#/browse?q=project%3A%22notes%22";
/** How long before the deadline of the page's question the scenario of that deadline looks at the page. The page's
 * clock stands still from before the question (PAUSE_AHEAD_MS), so the look is exactly that long before the deadline. */
const BEFORE_DEADLINE_MS = 1;
/** How far ahead of the time the script reads the page's clock is paused (`clock.pauseAt` moves a clock forward to its
 * time and stops it there, never back, and the page's clock has gone on since the script read the time). */
const PAUSE_AHEAD_MS = 60000;
/** The user menu while the page does not know of a view, and with the entry of the view. */
const WITHOUT_ENTRY = ["Account settings", "Access tokens", "Sign out"];
const WITH_ENTRY = ["Account settings", "Access tokens", "Models", "Sign out"];
/**
 * The longest the last scenario waits for what the server's loop writes: one minute boundary of the server's clock
 * (the loop writes there the minute that ended and the index as it is then, and the leg's last records were embedded
 * a moment ago), the loop's write, and a read by the page. It is a bound of this wait alone: no product deadline, and
 * nothing else in the leg waits for it. It is one deadline, from the first reading of the page to the reading that
 * shows the point. What it bounds: the waits for the page, each of which is given what is left of it, and a point
 * that shows late, which is a failure as one that never shows is. What it does not bound: a read of the page that
 * takes no timeout (a count, the texts of the index line and of the tiles, those the failure's own text is made of
 * among them). A page that stops answering such a read is ended by the bound of the whole browser run
 * (haystack/scripts/test-browser.sh), as a failure of that run and not in this scenario's words.
 */
const RECORDED_POINT_MS = 90000;

/**
 * @param {object} leg
 * @param {(name: string, run: () => Promise<void>) => Promise<void>} leg.check  the leg's own check
 * @param {import("playwright-core").Browser} leg.browser
 * @param {string} leg.password  the password of the user `op` on both servers
 * @param {string} leg.configured  the origin of the server with an embedding block (a declared identity)
 * @param {string} leg.lexicalOnly  the origin of the server without one
 * @param {string} leg.model  the title of the embedding card for the configured server's model
 * @param {number} leg.records  the records the leg gave the configured server, all written and all embedded by now
 */
export async function modelsScenarios({ check, browser, password, configured, lexicalOnly, model, records }) {
  /**
   * A signed-in page on `base` at `route`. `clock`: the page's clock is installed before the dashboard loads (the
   * shared scenario moves it); `"paused"`, it is also stopped before the sign-in is sent, so before the page asks its
   * question, and only the scenario moves it from then on. `view`: who answers a request for the view's summary, the
   * first of which is the dashboard's one question whether the server has the view: `server`, the server itself;
   * `none`, 404, as a server without the view; `refused`, 503; `unreachable`, no answer at all; `held`, the server,
   * once `release` was called; `unanswered`, nobody the first request, which stays open, and the server every later
   * one. `answered` is that first request's end (null where nobody answers it), which the page has seen when this
   * returns unless the answer is held; where nobody answers, the page has sent the question when this returns.
   * `asked` lists the resources of the view's API the page asked, in order; `done` asserts that nothing broke the
   * page or its content security policy.
   */
  async function open(base, route, { viewport, clock, view }) {
    const context = await browser.newContext({ viewport });
    await context.addInitScript(() => {
      window.modelsViolations = [];
      document.addEventListener("securitypolicyviolation", (event) => window.modelsViolations.push(`${event.violatedDirective}: ${event.blockedURI}`));
    });
    const refusal = (status, code) => (route) => route.fulfill({ status, contentType: "application/json", body: JSON.stringify({ code, message: code, spans: [], currentRevision: null }) });
    const gate = Promise.withResolvers();
    let summaries = 0;
    if (view === "none") await context.route(`**${MODELS_API}`, refusal(404, "not-found"));
    else if (view === "refused") await context.route(`**${MODELS_API}`, refusal(503, "unavailable"));
    else if (view === "unreachable") await context.route(`**${MODELS_API}`, (route) => route.abort("failed"));
    else if (view === "held") await context.route(`**${MODELS_API}`, async (route) => { await gate.promise; await route.continue(); });
    else if (view === "unanswered") await context.route(`**${MODELS_API}`, async (route) => { if (summaries++ > 0) await route.continue(); });
    else assert.equal(view, "server");
    const page = await context.newPage();
    const errors = [];
    const asked = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.on("request", (request) => {
      const { pathname } = new URL(request.url());
      if (pathname === MODELS_API) asked.push("summary");
      else if (pathname.startsWith(`${MODELS_API}/`)) asked.push(pathname.slice(MODELS_API.length + 1));
    });
    if (clock !== false) await page.clock.install();
    // The dashboard asks once, when it knows who is signed in, whether the server has the view.
    const answered = view === "unanswered" ? null : view === "unreachable" ? page.waitForEvent("requestfailed", question) : page.waitForResponse((response) => question(response.request()));
    await page.goto(`${base}/${route}`);
    await page.getByLabel("Username", { exact: true }).fill("op");
    await page.getByLabel("Password", { exact: true }).fill(password);
    // The page asks its question when its sign-in is answered. Paused, its clock stands still from before that: only
    // an advance of the scenario moves it.
    if (clock === "paused") await page.clock.pauseAt(Date.now() + PAUSE_AHEAD_MS);
    const sent = view === "unanswered" ? page.waitForRequest(question) : null;
    await page.getByRole("button", { name: "Sign in", exact: true }).click();
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    if (view === "unanswered") await sent;
    else if (view !== "held") await answered;
    const done = async () => {
      assert.deepEqual(errors, [], "no page errors");
      assert.deepEqual(await page.evaluate(() => window.modelsViolations), [], "nothing of the page was refused by its content security policy");
      await context.close();
    };
    return { page, asked, answered, release: gate.resolve, done };
  }
  /** A request for the view's summary: the page's question is the first of them. */
  const question = (request) => new URL(request.url()).pathname === MODELS_API;
  const outlet = (page) => page.locator(OUTLET);
  const userMenu = async (page) => {
    await page.locator(".user-button").click();
    return page.getByRole("menu", { name: "Account", exact: true });
  };
  const menuItem = async (page, name) => (await userMenu(page)).getByRole("menuitem", { name, exact: true }).click();
  /** What the user menu offers, read with the menu opened and closed again. */
  const entries = async (page) => { const texts = await (await userMenu(page)).getByRole("menuitem").allInnerTexts(); await page.keyboard.press("Escape"); return texts; };
  const navLink = (page, name) => page.getByRole("navigation", { name: "Main navigation", exact: true }).getByRole("link", { name, exact: true });
  /** The entries of the main navigation that say they are the current page. */
  const current = (page) => page.getByRole("navigation", { name: "Main navigation", exact: true }).locator('a[aria-current="page"]').allInnerTexts();
  /** The list or the Search view that is shown, hidden lists left out. */
  const shownList = (page) => page.locator("section.browse, section.retrieve").filter({ visible: true });
  const heading = (page) => outlet(page).getByRole("heading", { level: 1, name: "Models", exact: true });
  /** The view is open: its page head is shown and the lists of the workspace are not. */
  const opened = async (page) => {
    await heading(page).waitFor();
    assert.equal(await shownList(page).count(), 0, "the workspace is covered while the view is open");
  };
  /** In the page: whether the view is closed, which is the outlet hidden and holding nothing. */
  const isClosed = (selector) => { const found = document.querySelector(selector); return found !== null && found.hidden && found.childElementCount === 0; };
  const closed = (page) => page.waitForFunction(isClosed, OUTLET);
  const address = (page) => page.evaluate(() => window.location.hash);
  /** Two frames of the page: what it does at once with a change is done. */
  const settled = (page) => page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
  /** Nothing in the view is styled inline: the view draws under `style-src 'self'`. */
  const unstyled = async (page) => assert.deepEqual(await page.evaluate((selector) => [document.querySelectorAll(`${selector} [style]`).length, document.querySelectorAll(`${selector} style`).length], OUTLET), [0, 0]);

  await check("Models, a server without the view: when /api/models/v1 is no operation of the server the user menu offers no Models entry, no outlet is rendered, the question is asked once, and #models is read as any unknown fragment, the Browse list; #models?project=notes is then the old Browse link of that filter, set later or loaded first", async () => {
    const { page, asked, done } = await open(configured, "#/browse", { viewport: DESKTOP, clock: false, view: "none" });
    const menu = await userMenu(page);
    assert.deepEqual(await menu.getByRole("menuitem").allInnerTexts(), ["Account settings", "Access tokens", "Sign out"]);
    await page.keyboard.press("Escape");
    assert.equal(await outlet(page).count(), 0);
    await page.evaluate(() => { window.location.hash = "#models"; });
    await page.waitForFunction(() => document.querySelector('main[data-view="list"] [data-list="browse"]:not([hidden]) section.browse') !== null && window.location.hash === "#models");
    assert.deepEqual(await current(page), ["Browse"]);
    assert.equal(await outlet(page).count(), 0);
    // Any unknown fragment with a legacy filter is a Browse link of that filter: so is one that begins #models, here.
    await page.evaluate((hash) => { window.location.hash = hash; }, LEGACY_LOOKING);
    await page.waitForFunction((hash) => window.location.hash === hash, MIGRATED);
    assert.deepEqual(await current(page), ["Browse"]);
    assert.deepEqual(asked, ["summary"], "the server was asked once, and the view asked nothing");
    await done();
    // The same at a first load: the fragment is left alone until the server has answered, and read then.
    const loaded = await open(configured, LEGACY_LOOKING, { viewport: DESKTOP, clock: false, view: "none" });
    await loaded.page.waitForFunction((hash) => window.location.hash === hash, MIGRATED);
    assert.equal(await outlet(loaded.page).count(), 0);
    assert.deepEqual([await current(loaded.page), loaded.asked], [["Browse"], ["summary"]]);
    await loaded.done();
  });

  await check("Models, a server that does not say whether it has the view: answered 503, and not answered at all, the user menu offers the entry all the same (only \"no such operation\" means no view), and the view opened says in its own words what it could not read", async () => {
    for (const [view, notice] of [["refused", "summary-unavailable"], ["unreachable", "summary-failed"]]) {
      const { page, done } = await open(configured, "#/browse", { viewport: DESKTOP, clock: false, view });
      assert.deepEqual(await (await userMenu(page)).getByRole("menuitem").allInnerTexts(), ["Account settings", "Access tokens", "Models", "Sign out"], view);
      await page.keyboard.press("Escape");
      await menuItem(page, "Models");
      await opened(page);
      await outlet(page).locator(`[data-notice="${notice}"]`).waitFor();
      assert.equal(await outlet(page).locator('[data-role="embedding"], [data-chart], .models-tiles').count(), 0, `${view}: nothing is shown that was not read`);
      await done();
    }
  });

  await check("Models, a server that never answers the page's question whether it has the view: loaded at #models on a page whose clock stands still, the page has no entry and no outlet and shows its default list under that address until the view module's own deadline of a request, a millisecond before it too; at the deadline the page ends the request, the outlet is there, the user menu offers the entry, and the view, opened by the address, shows the configured model from its own read of the server", async () => {
    const { page, asked, done } = await open(configured, "#models", { viewport: DESKTOP, clock: "paused", view: "unanswered" });
    // The question is under way on a clock that stands still: nothing of the view, and the fragment is left alone.
    assert.deepEqual([await entries(page), await address(page), await current(page), await outlet(page).count(), asked], [WITHOUT_ENTRY, "#models", ["Browse"], 0, ["summary"]]);
    await page.clock.fastForward(MODELS_REQUEST_TIMEOUT_MS - BEFORE_DEADLINE_MS);
    // The menu is opened and read first: a page that had given the question up by now would have drawn the entry and
    // the outlet meanwhile.
    assert.deepEqual([await entries(page), await address(page), await current(page), await outlet(page).count(), asked], [WITHOUT_ENTRY, "#models", ["Browse"], 0, ["summary"]],
      "a millisecond before the deadline nothing has changed");
    const ended = page.waitForEvent("requestfailed", question);
    await page.clock.fastForward(BEFORE_DEADLINE_MS);
    // At the deadline the page has given the question up, which is not "no such operation".
    await ended;
    await outlet(page).waitFor({ state: "attached" });
    // The deadline is behind: the page's clock goes on again, for what the page and the view draw in frames.
    await page.clock.resume();
    await opened(page);
    await outlet(page).locator('[data-role="embedding"] .model-name').getByText(model, { exact: true }).waitFor();
    assert.deepEqual([await address(page), await current(page), asked.slice(0, 2)], ["#models", [], ["summary", "summary"]], "the address is the view's, and the view's own read followed the question");
    assert.deepEqual(await entries(page), WITH_ENTRY);
    await done();
  });

  await check("Models, a lexical-only server: the entry is offered and the view says that no embedding is configured, without an index, a performance part or a request for a history", async () => {
    const { page, asked, done } = await open(lexicalOnly, "#/browse", { viewport: DESKTOP, clock: false, view: "server" });
    await menuItem(page, "Models");
    await opened(page);
    const card = outlet(page).locator('[data-role="embedding"]');
    assert.equal(await card.getAttribute("data-state"), "not-configured");
    assert.equal(await card.locator(".model-name").innerText(), "Not configured: word search only");
    assert.equal(await outlet(page).locator(".models-index, [data-chart], .models-tiles").count(), 0);
    assert.ok(asked.length >= 2 && asked.every((resource) => resource === "summary"), `only the summary is asked: ${asked.join(", ")}`);
    await unstyled(page);
    await done();
  });

  await check("Models, navigation: a first load at #models opens the view over the default list with no entry of the navigation current; a list reached from it is current again; from a scrolled list, and from a scrolled answer of Search, the view opens at the top and Back returns to the place; signing out on #models leaves no outlet and asks nothing more", async () => {
    const { page, asked, done } = await open(configured, "#models", { viewport: SHORT, clock: false, view: "server" });
    await opened(page);
    assert.equal(await outlet(page).getAttribute("data-models-outlet"), "routed");
    assert.deepEqual(await current(page), []);
    // The module's contract for a routed outlet: it stays a child of the same parent. Kept here for the comparison below.
    await page.evaluate((selector) => { window.modelsOutlet = document.querySelector(selector); window.modelsShell = window.modelsOutlet.parentElement; }, OUTLET);
    await navLink(page, "Browse").click();
    await closed(page);
    await shownList(page).locator("tbody tr[data-row-id]").first().waitFor();
    assert.deepEqual(await current(page), ["Browse"]);
    await page.evaluate(() => window.scrollTo(0, 240));
    assert.equal(await page.evaluate(() => window.scrollY), 240, "the list is long enough to scroll");
    await menuItem(page, "Models");
    await opened(page);
    assert.deepEqual([await current(page), await page.evaluate(() => window.scrollY)], [[], 0]);
    await page.goBack();
    await closed(page);
    await page.waitForFunction(() => window.scrollY === 240);
    assert.deepEqual(await current(page), ["Browse"]);
    // The same from the Search view, which is no list of a preset: the workspace leaves the fragment to the module,
    // so it has not gone to another page of its own under the view, and the answer is where the reader left it.
    await page.evaluate(() => { window.location.hash = "#/search?q=harbour"; });
    await shownList(page).locator("tbody tr[data-row-id], li[data-hit-key]").first().waitFor();
    assert.deepEqual(await current(page), ["Search"]);
    await page.evaluate(() => window.scrollTo(0, 240));
    assert.equal(await page.evaluate(() => window.scrollY), 240, "the answer is long enough to scroll");
    await menuItem(page, "Models");
    await opened(page);
    assert.deepEqual([await current(page), await page.evaluate(() => window.scrollY)], [[], 0]);
    await page.goBack();
    await closed(page);
    await page.waitForFunction(() => window.scrollY === 240);
    assert.deepEqual(await current(page), ["Search"]);
    await menuItem(page, "Models");
    await opened(page);
    // The workspace has rendered again many times since the first load (the view opened, closed and opened, two lists).
    assert.deepEqual(await page.evaluate((selector) => { const found = document.querySelector(selector); return [found === window.modelsOutlet, found.parentElement === window.modelsShell, window.modelsShell.className]; }, OUTLET),
      [true, true, "app-shell"], "the outlet and its parent are the nodes of the first load");
    await menuItem(page, "Sign out");
    await page.getByLabel("Username", { exact: true }).waitFor();
    assert.equal(await outlet(page).count(), 0);
    const before = asked.length;
    // A round trip to the page: a request the view made as it was removed has been reported by now.
    await page.evaluate(() => null);
    assert.equal(asked.length, before);
    await done();
  });

  await check("Models, an address that begins #models and reads as an old Browse link: loaded at #models?project=notes the page shows the view and the address stays as it was; set while the server has not yet said whether it has the view, the address stays, the list under it stays, and the view opens when the server has answered", async () => {
    const loaded = await open(configured, LEGACY_LOOKING, { viewport: DESKTOP, clock: false, view: "server" });
    await opened(loaded.page);
    assert.deepEqual([await address(loaded.page), await current(loaded.page)], [LEGACY_LOOKING, []]);
    await navLink(loaded.page, "Browse").click();
    await closed(loaded.page);
    assert.deepEqual([await address(loaded.page), await current(loaded.page)], ["#/browse", ["Browse"]]);
    await loaded.done();
    const waiting = await open(configured, "#/inbox", { viewport: DESKTOP, clock: false, view: "held" });
    await waiting.page.evaluate((hash) => { window.location.hash = hash; }, LEGACY_LOOKING);
    await settled(waiting.page);
    assert.deepEqual([await address(waiting.page), await current(waiting.page), await outlet(waiting.page).count()], [LEGACY_LOOKING, ["Inbox"], 0], "nothing of the fragment was read while the server had not answered");
    waiting.release();
    await waiting.answered;
    await opened(waiting.page);
    assert.deepEqual([await address(waiting.page), await current(waiting.page)], [LEGACY_LOOKING, []]);
    await waiting.done();
  });

  await check("Models, the scenario of the shared module on the real server: opened from the user menu, the configured model, a range, an account page and back, left, and nothing asked after it was left", async () => {
    const { page, asked, done } = await open(configured, "#/browse", { viewport: DESKTOP, clock: true, view: "server" });
    await modelsViewFlow({ page, mode: "routed", model, requests: () => asked,
      open: () => menuItem(page, "Models"), account: () => menuItem(page, "Account settings"), leave: () => navLink(page, "Browse").click() });
    await done();
  });

  // Last: it may wait for a minute boundary of the real clock.
  await check("Models, what the server recorded: the card of the declared model; the index line, every record of the leg embedded with this model, of that many records; and in the hour's history a recorded point with calls, drawn in the Latency chart and listed in its data", async () => {
    const { page, done } = await open(configured, "#/browse", { viewport: DESKTOP, clock: false, view: "server" });
    await menuItem(page, "Models");
    await opened(page);
    const card = outlet(page).locator('[data-role="embedding"]');
    await card.locator(".model-name").getByText(model, { exact: true }).waitFor();
    assert.equal(await card.getAttribute("data-state"), "in-use");
    assert.match(await card.innerText(), /Declared in configuration/);
    const range = outlet(page).getByRole("group", { name: "Range", exact: true });
    const latency = outlet(page).locator('[data-chart="latency"]');
    const figures = () => outlet(page).locator(".models-index .index-figures > span").allInnerTexts();
    const all = [`${records} records embedded with this model`, "0 waiting", "0 failed", `of ${records} records`];
    const deadline = Date.now() + RECORDED_POINT_MS;
    /** The failure of this wait, in its own words, with what the page reads now: two reads that take no timeout and so are outside the bound. */
    const late = async () => assert.fail(`within ${RECORDED_POINT_MS / 1000} s (one minute boundary, the loop's write and a read) the index line reads ${JSON.stringify(all)} and the hour has a recorded point with a call; after ${Math.round((Date.now() - deadline + RECORDED_POINT_MS) / 1000)} s the line reads ${JSON.stringify(await figures())}, the tiles ${JSON.stringify(await outlet(page).locator(".models-tiles > .tile").allInnerTexts())}`);
    /** One wait of the page that takes a timeout, given what is left of the bound: that it ran out is this wait's failure, said as such. */
    const within = async (wait) => {
      const left = deadline - Date.now();
      if (left <= 0) await late();
      try { await wait(left); } catch (error) {
        if (error instanceof Error && error.name === "TimeoutError") await late();
        throw error;
      }
    };
    /** Whether the page, as it was just read, shows the index with every record embedded and an hour with a completed call. */
    const recorded = async () => {
      await within((timeout) => range.getByRole("button", { name: "1 h", exact: true }).click({ timeout }));
      await within((timeout) => range.locator('button[aria-pressed="true"]').getByText("1 h", { exact: true }).waitFor({ timeout }));
      await within((timeout) => outlet(page).locator(".models-tiles > .tile").first().waitFor({ timeout }));
      // A view just opened draws its plots a frame after its tiles (it measures each chart's width first). Drawn, the
      // plot holds the line of an empty hour or a series: a point alone is a marker, which has no box to be seen by.
      await within((timeout) => latency.locator('svg.chart .chart-empty, svg.chart [class^="marker-"], svg.chart path.series-line').first().waitFor({ state: "attached", timeout }));
      const drawn = await latency.locator('svg.chart [class^="marker-"], svg.chart path.series-line').count() > 0;
      return drawn && JSON.stringify(await figures()) === JSON.stringify(all);
    };
    // The reader reads again by leaving the view and opening it: both resources are asked at an opening.
    while (!(await recorded())) {
      await within((timeout) => new Promise((resolve) => setTimeout(resolve, Math.min(POLL_MS, timeout))));
      await within((timeout) => navLink(page, "Browse").click({ timeout }));
      await within((timeout) => page.waitForFunction(isClosed, OUTLET, { timeout }));
      await within((timeout) => page.locator(".user-button").click({ timeout }));
      await within((timeout) => page.getByRole("menu", { name: "Account", exact: true }).getByRole("menuitem", { name: "Models", exact: true }).click({ timeout }));
      await within((timeout) => heading(page).waitFor({ timeout }));
    }
    // The point is shown: in time, or this wait has failed like one that never showed it. The reads in between took no timeout.
    if (Date.now() > deadline) await late();
    assert.equal(await latency.locator("svg.chart .chart-empty").count(), 0);
    const calls = outlet(page).locator(".models-tiles > .tile").filter({ has: page.locator(".tile-label", { hasText: /^Calls$/ }) }).locator(".tile-value");
    assert.match(await calls.innerText(), /^[1-9][0-9,]*$/, "the tile of the calls counts what the leg's records and queries were embedded with");
    await latency.locator("details.chart-data > summary").click();
    // The table is built when the disclosure has opened.
    await latency.locator('details.chart-data tbody tr[data-recorded="true"]').first().waitFor();
    await unstyled(page);
    await done();
  });
}
