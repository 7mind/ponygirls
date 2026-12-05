// The Models view of the dashboard (shared/models-web) on the real servers of the find leg: the built dashboard as
// the selected Scala/native server serves it, the server's own /api/models/v1, pinned Chromium. find.mjs runs these
// after its own checks, on its two servers: the one with the stub embedding endpoint has by then embedded the leg's
// records, answered its queries and met the stub's outage, and its loop has usually written a minute or more.
//
// The scenario with a recorded point is the last: it is the only place where the executable's own loop, the plane and
// the page meet, and the loop writes at the minute boundaries of the real clock. A server has no clock to move, so
// that scenario waits in real time, once, and says for what (RECORDED_POINT_MS).
import assert from "node:assert/strict";
import { modelsViewFlow } from "../../../shared/models-web/tests/e2e/view.mjs";

const DESKTOP = { width: 1440, height: 900 };
/** Low enough for the first page of a list to scroll. */
const SHORT = { width: 1440, height: 500 };
const MODELS_API = "/api/models/v1";
const OUTLET = "[data-models-outlet]";
const POLL_MS = 2000;
/**
 * The longest the last scenario waits for what the server's loop writes: one minute boundary of the server's clock
 * (the loop writes there the minute that ended and the index as it is then, and the leg's last records were embedded
 * a moment ago), the loop's write, and a read by the page. It is a bound of this wait alone: no product deadline, and
 * nothing else in the leg waits for it.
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
   * shared scenario moves it). `noView`: the server is answered for as one that has no Models view. `asked` lists the
   * resources of the view's API the page asked, in order; `done` asserts that nothing broke the page or its content
   * security policy.
   */
  async function open(base, route, { viewport, clock, noView }) {
    const context = await browser.newContext({ viewport });
    await context.addInitScript(() => {
      window.modelsViolations = [];
      document.addEventListener("securitypolicyviolation", (event) => window.modelsViolations.push(`${event.violatedDirective}: ${event.blockedURI}`));
    });
    if (noView) await context.route(`**${MODELS_API}`, (route) => route.fulfill({ status: 404, contentType: "application/json", body: JSON.stringify({ code: "not-found", message: "not found", spans: [], currentRevision: null }) }));
    const page = await context.newPage();
    const errors = [];
    const asked = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.on("request", (request) => {
      const { pathname } = new URL(request.url());
      if (pathname === MODELS_API) asked.push("summary");
      else if (pathname.startsWith(`${MODELS_API}/`)) asked.push(pathname.slice(MODELS_API.length + 1));
    });
    if (clock) await page.clock.install();
    // The dashboard asks once, when it knows who is signed in, whether the server has the view.
    const probed = page.waitForResponse((response) => new URL(response.url()).pathname === MODELS_API);
    await page.goto(`${base}/${route}`);
    await page.getByLabel("Username", { exact: true }).fill("op");
    await page.getByLabel("Password", { exact: true }).fill(password);
    await page.getByRole("button", { name: "Sign in", exact: true }).click();
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    await probed;
    const done = async () => {
      assert.deepEqual(errors, [], "no page errors");
      assert.deepEqual(await page.evaluate(() => window.modelsViolations), [], "nothing of the page was refused by its content security policy");
      await context.close();
    };
    return { page, asked, done };
  }
  const outlet = (page) => page.locator(OUTLET);
  const userMenu = async (page) => {
    await page.locator(".user-button").click();
    return page.getByRole("menu", { name: "Account", exact: true });
  };
  const menuItem = async (page, name) => (await userMenu(page)).getByRole("menuitem", { name, exact: true }).click();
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
  /** The view is closed: the outlet is hidden and holds nothing. */
  const closed = (page) => page.waitForFunction((selector) => { const found = document.querySelector(selector); return found !== null && found.hidden && found.childElementCount === 0; }, OUTLET);
  /** Nothing in the view is styled inline: the view draws under `style-src 'self'`. */
  const unstyled = async (page) => assert.deepEqual(await page.evaluate((selector) => [document.querySelectorAll(`${selector} [style]`).length, document.querySelectorAll(`${selector} style`).length], OUTLET), [0, 0]);

  await check("Models, a server without the view: when /api/models/v1 is no operation of the server the user menu offers no Models entry, no outlet is rendered, the question is asked once, and #models is read as any unknown fragment, the Browse list", async () => {
    const { page, asked, done } = await open(configured, "#/browse", { viewport: DESKTOP, clock: false, noView: true });
    const menu = await userMenu(page);
    assert.deepEqual(await menu.getByRole("menuitem").allInnerTexts(), ["Account settings", "Access tokens", "Sign out"]);
    await page.keyboard.press("Escape");
    assert.equal(await outlet(page).count(), 0);
    await page.evaluate(() => { window.location.hash = "#models"; });
    await page.waitForFunction(() => document.querySelector('main[data-view="list"] [data-list="browse"]:not([hidden]) section.browse') !== null && window.location.hash === "#models");
    assert.deepEqual(await current(page), ["Browse"]);
    assert.equal(await outlet(page).count(), 0);
    assert.deepEqual(asked, ["summary"], "the server was asked once, and the view asked nothing");
    await done();
  });

  await check("Models, a lexical-only server: the entry is offered and the view says that no embedding is configured, without an index, a performance part or a request for a history", async () => {
    const { page, asked, done } = await open(lexicalOnly, "#/browse", { viewport: DESKTOP, clock: false, noView: false });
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
    const { page, asked, done } = await open(configured, "#models", { viewport: SHORT, clock: false, noView: false });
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

  await check("Models, the scenario of the shared module on the real server: opened from the user menu, the configured model, a range, an account page and back, left, and nothing asked after it was left", async () => {
    const { page, asked, done } = await open(configured, "#/browse", { viewport: DESKTOP, clock: true, noView: false });
    await modelsViewFlow({ page, mode: "routed", model, requests: () => asked,
      open: () => menuItem(page, "Models"), account: () => menuItem(page, "Account settings"), leave: () => navLink(page, "Browse").click() });
    await done();
  });

  // Last: it may wait for a minute boundary of the real clock.
  await check("Models, what the server recorded: the card of the declared model; the index line, every record of the leg embedded with this model, of that many records; and in the hour's history a recorded point with calls, drawn in the Latency chart and listed in its data", async () => {
    const { page, done } = await open(configured, "#/browse", { viewport: DESKTOP, clock: false, noView: false });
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
    /** Whether the page, as it was just read, shows the index with every record embedded and an hour with a completed call. */
    const recorded = async () => {
      await range.getByRole("button", { name: "1 h", exact: true }).click();
      await range.locator('button[aria-pressed="true"]').getByText("1 h", { exact: true }).waitFor();
      await outlet(page).locator(".models-tiles > .tile").first().waitFor();
      // A view just opened draws its plots a frame after its tiles (it measures each chart's width first). Drawn, the
      // plot holds the line of an empty hour or a series: a point alone is a marker, which has no box to be seen by.
      await latency.locator('svg.chart .chart-empty, svg.chart [class^="marker-"], svg.chart path.series-line').first().waitFor({ state: "attached" });
      const drawn = await latency.locator('svg.chart [class^="marker-"], svg.chart path.series-line').count() > 0;
      return drawn && JSON.stringify(await figures()) === JSON.stringify(all);
    };
    // The reader reads again by leaving the view and opening it: both resources are asked at an opening.
    const deadline = Date.now() + RECORDED_POINT_MS;
    while (!(await recorded())) {
      assert.ok(Date.now() < deadline, `within ${RECORDED_POINT_MS / 1000} s (one minute boundary, the loop's write and a read) the index line reads ${JSON.stringify(all)} and the hour has a recorded point with a call; the line reads ${JSON.stringify(await figures())}, the tiles ${JSON.stringify(await outlet(page).locator(".models-tiles > .tile").allInnerTexts())}`);
      await new Promise((resolve) => setTimeout(resolve, POLL_MS));
      await navLink(page, "Browse").click();
      await closed(page);
      await menuItem(page, "Models");
      await opened(page);
    }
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
