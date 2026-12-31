// The Models view of the dashboard (shared/models-web) on the real servers of the find leg: the built dashboard as
// the selected Scala/native server serves it, the server's own /api/models/v1, pinned Chromium. find.mjs runs these
// after its own checks, on its two servers: the one with the stub embedding endpoint has by then embedded the leg's
// records, answered its queries and met the stub's outage; whether its loop has written a minute by then depends on
// where the minute's boundary fell.
//
// The scenario with a recorded point is the last: it is the only place where the executable's own loop, the plane and
// the page meet, and the loop writes at the minute boundaries of the real clock. A server has no clock to move, so
// that scenario waits in real time, once, and says for what (RECORDED_POINT_MS).
import assert from "node:assert/strict";
import { reply, UEBA_MEDIA_TYPE } from "./wire.mjs";
import { readFileSync } from "node:fs";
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

const MINUTE_MS = 60000;
/** The last scenario's own search, by meaning: one text for the embedding service, through the server. It is made so
 * that the loop has a call to write after the baseline read. */
const OWN_SEARCH = `#/search?${new URLSearchParams({ q: "mode:semantic harbour" })}`;
/** The server loop's own wait for its probe of the index, which precedes its write (`ModelReadingsWriter.ProbeDeadline`). */
const PROBE_DEADLINE_MS = 5000;
/** What the last scenario allows the loop beside its probe: to wake at the boundary and to write the minute. The
 * server gives no bound for it. */
const WRITE_ALLOWANCE_MS = 3000;
/** What the last scenario allows one reading of the page: the view left where it is open, opened from the user menu,
 * the hour chosen, the rows of its data, the tile and the index line read (without the leaving: 0.3 to 0.4 s in three
 * runs of 2026-12-06 at loads of 9 to 52). No bound of the server's or of the page's. */
const READING_ALLOWANCE_MS = 2500;
/** What it allows its own search: the view left, the address set, the answer by meaning shown (0.1 s in the same runs). */
const SEARCH_ALLOWANCE_MS = 2500;
/**
 * The one bound of the last scenario's check, in real time: it begins when the servers are ready and the page is
 * open and signed in, and ends with the last check. Setup is before it and keeps its own bounds (the page's waits,
 * the whole run's in haystack/scripts/test-browser.sh). A server has no clock to move, so the scenario waits for one
 * minute boundary of the server. `BUDGET` is what the scenario allows each part of that, term by term, and their sum
 * is below the bound. The terms are allowances, not a server's guarantees: only the minute and the loop's own
 * deadline for its probe are fixed; the loop's wake and write, a reading of the page and the search are the
 * scenario's own figures, set above what was measured (from the boundary to a reading that listed the point: 0.3 to
 * 1.6 s in three runs of 2026-12-06 at loads of 9 to 52, where the terms allow 15 s). A part that takes longer than
 * its allowance makes the scenario fail at the bound. The failure's message gives what was measured: each part's
 * time against its allowance, the step under way at the bound among them, whether the loop's write had shown, and
 * the host's 1-minute load as a figure beside it. Where a part of the scenario's own is over its allowance, the
 * failure says nothing of the view. It is no product deadline, and nothing else in the leg waits for it.
 *
 * What the scenario observes inside it: a later reading of the view lists a recorded point with a call that the
 * baseline reading did not list (a minute that is not among the baseline's recorded points, or is there with fewer
 * calls), and a higher Calls figure, with the index line of the leg's records. A point that the baseline reading
 * lists with as many calls cannot satisfy it. What that is taken to show, on a host whose clock does not step back
 * between the two readings: the server's loop wrote a row of its readings after the server had read the store for
 * the baseline reading, at a real boundary of its clock, and the page showed it. What it does not establish: which
 * call the new point counts; whether the boundary came before or after the scenario's own search (a call of the leg
 * that the recorder holds at the baseline reading is written at the first boundary after it, and a loop that wakes a
 * little late at a boundary takes a call made just after it into the minute before); that the write came after the
 * page had shown the baseline; and anything on a host whose clock steps back. The plane answers the rows up to the
 * minute in progress by the server's clock (`ModelsPlane`), so after a step back a later reading can list a row that
 * was written before the baseline reading, and the check can pass on it. The scenario's search is there so that
 * there is a call to write. That a query through the server is recorded as a call of its minute is the first case of
 * `PostgresModelsMountTest` (haystack/server/src/test/scala/haystack/ModelsMountTest.scala).
 *
 * Whatever stalls, a wait for the page or a read of it that takes no timeout of its own, the scenario ends at this
 * bound (`bounded`), as a failure in its own words made of what it had noted until then: nothing is read of the page
 * for the failure's text.
 */
const RECORDED_POINT_MS = 90000;
/** The bound's arithmetic: what the scenario allows each part, in the order they follow one another. */
const BUDGET = {
  /** The baseline: one reading of the page, with the card of the model. */
  baseline: READING_ALLOWANCE_MS,
  /** The scenario's own search. */
  search: SEARCH_ALLOWANCE_MS,
  /** From the search's end to the next minute boundary, where the loop's pass takes what the recorder holds, the
   * search's call unless an earlier pass took it: at most a minute. */
  toBoundary: MINUTE_MS,
  /** The loop at the boundary: its probe of the index, then its wake and its write of the minute. */
  probe: PROBE_DEADLINE_MS,
  write: WRITE_ALLOWANCE_MS,
  /** Until a reading shows the point and the index line: the reading under way when the write lands (it may have
   * asked the summary before the write and the history after it), the pause, the next reading. The last checks read
   * the page as that reading left it. */
  shown: READING_ALLOWANCE_MS + POLL_MS + READING_ALLOWANCE_MS,
};
const BUDGET_MS = Object.values(BUDGET).reduce((sum, term) => sum + term, 0);
assert.ok(BUDGET_MS < RECORDED_POINT_MS, `the bound's terms (${BUDGET_MS} ms) are below the bound (${RECORDED_POINT_MS} ms)`);

const seconds = (ms) => (ms / 1000).toFixed(1);
const minuteOf = (ms) => Math.floor(ms / MINUTE_MS);
const loadAverage = () => readFileSync("/proc/loadavg", "utf8").split(" ")[0];
/**
 * `run` under one outer bound: it ends with `run`'s own outcome, or at `ms` with a failure that `late` words. A `run`
 * that is given up goes on until the browser closes; what it ends with then is nobody's.
 */
const bounded = async (ms, late, run) => {
  let timer;
  const expired = new Promise((_, reject) => { timer = setTimeout(() => reject(new assert.AssertionError({ message: late() })), ms); });
  const running = run();
  running.catch(() => {});
  try { return await Promise.race([running, expired]); } finally { clearTimeout(timer); }
};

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
    const refusal = (status, code) => (route) => reply(route, status, { code, message: code, spans: [], currentRevision: null });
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
      if (pathname === MODELS_API || pathname.startsWith(`${MODELS_API}/`)) assert.equal(request.headers().accept, UEBA_MEDIA_TYPE);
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

  // Last: it waits for a minute boundary of the real clock.
  await check("Models, the view read again on the real server until it lists a new recorded point: the card of the declared model; then, after the scenario's baseline reading of the view and one search by meaning of its own, a later reading lists in the hour's history a recorded point with a call that the baseline reading did not list, with a higher Calls figure, a Latency chart of the hour that is drawn and not empty, and the index line of every record of the leg embedded with this model, within one bound of 90 s from the page's opening (on a host whose clock does not step back between the readings this is taken as a row that the server's loop wrote after the server had read the store for the baseline; which call the point counts, whether its boundary came before or after the search, and that the write came after the page had shown the baseline are not established)", async () => {
    const { page, done } = await open(configured, "#/browse", { viewport: DESKTOP, clock: false, view: "server" });
    // The bound begins here: the servers are ready and the page is open.
    const all = [`${records} records embedded with this model`, "0 waiting", "0 failed", `of ${records} records`];
    const indexed = (reading) => JSON.stringify(reading.index) === JSON.stringify(all);
    /** What the scenario notes as it goes, for the failure at its bound: the step under way and when it began, the
     * steps that ended with what each took, when the search ended, and what the page listed at the baseline read and
     * at the last reading that ended, with the points of that reading that the baseline read did not list. */
    const seen = { under: null, ended: [], searched: null, before: null, last: null, fresh: [] };
    /** One step of the scenario's own, with what it is allowed (null: no allowance of its own). */
    const step = async (name, allowed, work) => {
      const began = Date.now();
      seen.under = { name, allowed, began };
      const result = await work();
      seen.ended.push({ name, allowed, ms: Date.now() - began });
      seen.under = null;
      return result;
    };
    const exceeds = (part) => part.allowed !== null && part.ms > part.allowed;
    const measured = (part) => `${seconds(part.ms)} s${part.allowed === null ? "" : ` of ${seconds(part.allowed)} s allowed`}`;
    const listed = (reading) => reading === null ? "nothing read yet" : `Calls ${reading.calls}, the recorded points ${JSON.stringify([...reading.points])}, the index line ${JSON.stringify(reading.index)}`;
    /**
     * The scenario's failure at its bound, from what it had noted until then: what was measured, and no cause. It is
     * in one of five states, and the first sentence says which: the baseline read has not ended; no reading after the
     * search has ended; the last reading that ended lists no new point; it lists one beside another index line; it
     * lists one beside the expected index line, and what has not ended are the checks after it.
     */
    const late = () => {
      const now = Date.now();
      const both = seen.last !== null && seen.fresh.length > 0 && indexed(seen.last);
      const missing = seen.before === null ? "the baseline read has not ended"
        : seen.last === null ? "no reading after the scenario's search has ended"
        : seen.fresh.length === 0 ? "the last reading that ended lists no recorded point with a call that the baseline read did not list: the loop's write had not shown at that reading"
        : !both ? `the last reading that ended lists a recorded point with a call that the baseline read did not list (${seen.fresh.join(", ")}), and its index line is not ${JSON.stringify(all)}: the loop's reading of the index had not shown at that reading`
        : `the last reading that ended lists a recorded point with a call that the baseline read did not list (${seen.fresh.join(", ")}) and the expected index line, and the checks after that reading have not ended`;
      const readings = seen.ended.filter((part) => part.name.startsWith("reading "));
      const ended = seen.ended.filter((part) => part.allowed !== null && !readings.includes(part)).map((part) => `${part.name} took ${measured(part)}`);
      if (readings.length > 0) ended.push(`${readings.length} readings after the search ended, the longest in ${measured(readings.reduce((longest, part) => part.ms > longest.ms ? part : longest))}`);
      const under = seen.under === null ? null : { ...seen.under, ms: now - seen.under.began };
      const overdue = [...seen.ended.filter(exceeds).map((part) => part.name), ...(under !== null && exceeds(under) ? [`${under.name} (not ended)`] : [])];
      const boundary = seen.searched === null ? null : (minuteOf(seen.searched) + 1) * MINUTE_MS;
      // Said while something of the loop's has not shown: once a reading has the point and the index line it is beside the matter.
      const passed = boundary === null || both ? "" : now < boundary ? " The first minute boundary after the search has not come."
        : ` ${seconds(now - boundary)} s have passed since the first minute boundary after the search, where the terms allow the loop's probe and write and the readings ${seconds(BUDGET.probe + BUDGET.write + BUDGET.shown)} s.`;
      return `within ${RECORDED_POINT_MS / 1000} s of the page's opening ${missing} (the bound's terms come to ${BUDGET_MS / 1000} s). `
        + `Ended: ${ended.length === 0 ? "no step" : ended.join("; ")}. `
        + `Under way at the bound: ${under === null ? "no step" : `${under.name}, for ${measured(under)} so far, not ended`}. `
        + (overdue.length > 0 ? `Over its allowance: ${overdue.join(", ")}. A part of the scenario's own that is over its allowance says nothing of the view.` : "No step of the scenario's own is over an allowance.")
        + passed
        + ` The host's 1-minute load is ${loadAverage()}. At the baseline read: ${listed(seen.before)}. At the last reading that ended: ${listed(seen.last)}`;
    };
    await bounded(RECORDED_POINT_MS, late, async () => {
      const range = outlet(page).getByRole("group", { name: "Range", exact: true });
      const latency = outlet(page).locator('[data-chart="latency"]');
      const data = latency.locator("details.chart-data");
      const number = (text) => { assert.match(text, /^[0-9][0-9,]*$/, "a count the page states exactly"); return Number(text.replaceAll(",", "")); };
      /** The view opened from the user menu at the hour, read as it is: the recorded points of the hour, each the
       * label of its minute with the calls that ended in it, the tile of the calls, and the index line. */
      const read = async () => {
        await menuItem(page, "Models");
        await opened(page);
        await range.getByRole("button", { name: "1 h", exact: true }).click();
        await range.locator('button[aria-pressed="true"]').getByText("1 h", { exact: true }).waitFor();
        await outlet(page).locator(".models-tiles > .tile").first().waitFor();
        // A view just opened draws its plots a frame after its tiles (it measures each chart's width first). Drawn, the
        // plot holds the line of an empty hour or a series: a point alone is a marker, which has no box to be seen by.
        await latency.locator('svg.chart .chart-empty, svg.chart [class^="marker-"], svg.chart path.series-line').first().waitFor({ state: "attached" });
        // The table is built when the disclosure has opened: a row for each of the hour's sixty points.
        if (!(await data.evaluate((details) => details.open))) await data.locator("summary").click();
        await data.locator("tbody tr").first().waitFor();
        const points = new Map((await data.locator('tbody tr[data-recorded="true"]').evaluateAll((rows) => rows.map((row) => [row.cells[0].textContent, row.cells[1].textContent])))
          .map(([minute, calls]) => [minute, number(calls)]));
        const tile = await outlet(page).locator(".models-tiles > .tile").filter({ has: page.locator(".tile-label", { hasText: /^Calls$/ }) }).locator(".tile-value").innerText();
        const index = await outlet(page).locator(".models-index .index-figures > span").allInnerTexts();
        return { points, calls: tile === "–" ? 0 : number(tile), index };
      };
      // The reader reads again by leaving the view and opening it: both resources are asked at an opening.
      const leave = async () => { await navLink(page, "Browse").click(); await page.waitForFunction(isClosed, OUTLET); };

      // The baseline read: the view as it is. The card of the model does not wait for the loop.
      const before = await step("the baseline read", BUDGET.baseline, async () => {
        const reading = await read();
        const card = outlet(page).locator('[data-role="embedding"]');
        await card.locator(".model-name").getByText(model, { exact: true }).waitFor();
        assert.equal(await card.getAttribute("data-state"), "in-use");
        assert.match(await card.innerText(), /Declared in configuration/);
        await unstyled(page);
        return reading;
      });
      seen.before = before;
      /** The recorded points with a call that a reading lists and the baseline reading did not: a minute that is not
       * among the baseline's recorded points, or is there with fewer calls. It compares two listings of the page and
       * nothing else: what that is taken to show, and on which host, stands beside RECORDED_POINT_MS. */
      const fresh = (reading) => [...reading.points].filter(([minute, calls]) => calls > (before.points.get(minute) ?? 0)).map(([minute]) => minute);

      // The scenario's own search, through the server. Its reason: it embeds one text, so the recorder holds a call
      // after the baseline read, and the loop has a point with a call to write at its next boundary. Which call the
      // new point counts, and which boundary wrote it, the scenario does not establish (RECORDED_POINT_MS).
      await step("the scenario's own search", BUDGET.search, async () => {
        await leave();
        await page.evaluate((hash) => { window.location.hash = hash; }, OWN_SEARCH);
        await page.waitForFunction(() => [...document.querySelectorAll("section.retrieve")].some((view) => view.getClientRects().length > 0 && view.getAttribute("aria-busy") === "false"
          && view.querySelector('[data-effective-mode="Semantic"]') !== null && view.querySelector("li[data-hit-key]") !== null));
      });
      seen.searched = Date.now();

      // The readings go on until one has both a point that the baseline read did not list and the index line of the
      // leg's records. The page asks the summary, which holds the index line, before the history: a write that lands
      // between the two gives the new point beside the earlier line, and the next reading has both.
      let after = null;
      for (let count = 1; after === null || seen.fresh.length === 0 || !indexed(after); count++) {
        if (after !== null) await step("the pause between two readings", null, () => new Promise((resolve) => setTimeout(resolve, POLL_MS)));
        const viewOpen = after !== null;
        after = await step(`reading ${count} after the search`, READING_ALLOWANCE_MS, async () => { if (viewOpen) await leave(); return read(); });
        seen.last = after;
        seen.fresh = fresh(after);
      }
      // What that reading listed.
      await step("the last checks", null, async () => {
        assert.ok(after.calls > before.calls, `the tile of the calls counts ${after.calls} after ${before.calls} at the baseline read`);
        // Drawn, the plot holds a series: a point alone is a marker, which has no box to be seen by.
        assert.equal(await latency.locator("svg.chart .chart-empty").count(), 0);
        assert.ok(await latency.locator('svg.chart [class^="marker-"], svg.chart path.series-line').count() > 0, "the Latency chart draws a point or a line");
        await unstyled(page);
        await done();
      });
    });
  });
}
