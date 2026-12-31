// The Models view of the dashboard (shared/models-web) on the real server: the dashboard as the server serves it, the
// server's own /api/models/v1, pinned Chromium. Runnable alone: `node models.mjs < payload.json` (payload from
// test_browser_models.py); credentials arrive over stdin and never appear in the output. Two servers: one with a
// declared embedding block, which has embedded the fixture's artifacts and answered a query before this runs, and one
// without the block.
//
// The scenario with a recorded point is the last: it is the only place where the executable's own loop, the plane and
// the page meet, and the loop writes at the minute boundaries of the real clock. A server has no clock to move, so
// that scenario waits in real time, once, and says for what (RECORDED_POINT_MS).
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import path from "node:path";
import { MODELS_REQUEST_TIMEOUT_MS, formatDay } from "../../../shared/models-web/models-client.js";
import { encodeModelsResponse, UEBA_MEDIA_TYPE } from "../../../shared/models-web/models-ueba.js";
import { posted } from "./wire.mjs";
import { modelsViewFlow } from "../../../shared/models-web/tests/e2e/view.mjs";

let raw = "";
for await (const chunk of process.stdin) raw += chunk;
const input = JSON.parse(raw);
const { chromium } = createRequire(path.join(input.core, "package.json"))("playwright-core");
const browser = await chromium.launch({ executablePath: input.browser, args: ["--no-sandbox", "--no-proxy-server"] });

const DESKTOP = { width: 1440, height: 900 };
/** Low enough for the catalogue of the fixture to scroll. */
const SHORT = { width: 1440, height: 500 };
const MODELS_API = "/api/models/v1";
const OUTLET = "[data-models-outlet]";
const POLL_MS = 2000;
/** How long a wait for the page that is no part of the last scenario's own bound may take, and how often one looks. */
const UI_TIMEOUT_MS = 30000;
const CAPABLE_POLL_MS = 20;
const NIL_REQUEST_ID = "00000000-0000-0000-0000-000000000000";
/** A fragment of the Models view that also reads as a link of the list with the earlier URL filters. */
const FILTER_LOOKING = "#models?project=notes";
/** What the list's field holds when that fragment was read as such a link. */
const FILTER_READ = 'project:notes';
/**
 * The bound of the last scenario, the whole of it: from its first step to its last reading of the page, one outer
 * bound (`bounded`). What the scenario establishes inside it: after its baseline read of the view, the real server's
 * loop wrote at a real minute boundary of the server's clock, and the page showed a recorded point of the hour that
 * was not there at the baseline read, and a higher Calls figure. What it does not establish: which call the new
 * figures count. The fixture's own calls of the same minute, or of the earlier of two minutes when the scenario's
 * search crosses a boundary, are written at the same boundaries and satisfy it as well. That a query through the
 * server is recorded is the process's case of the mount's suites: test_target_models.py,
 * test_a_stopped_server_leaves_its_calls_in_the_store_and_its_view_answers_no_token. Whatever stalls, a wait for
 * the page or a read of it that takes no timeout of its own, the scenario ends at this bound, as a failure in its
 * own words made of what it had read until then: nothing is read of the page for the failure's text. It is no
 * product deadline, and nothing else in the script waits for it.
 */
const RECORDED_POINT_MS = 90000;

/** How long before the page's deadline of its question the scenario of that deadline looks at the page. The page's
 * clock stands still from before the question (PAUSE_AHEAD_MS), so the look is that long before the deadline. */
const BEFORE_DEADLINE_MS = 10000;
/** How far ahead of the time the script reads the page's clock is paused (`clock.pauseAt` moves a clock forward to its
 * time and stops it there, never back, and the page's clock has gone on since the script read the time). */
const PAUSE_AHEAD_MS = 60000;
const MINUTE_MS = 60000;
/** A semantic search of the fixture's word: one text for the embedding service. The last scenario makes it so
 * that a minute after its baseline read is not empty. */
const OWN_QUERY = "mode:semantic hayneedle";

/**
 * `run` under one outer bound: it ends with `run`'s own outcome, or at `ms` with a failure that `late` words from
 * what `run` noted in `seen` until then. A `run` that is given up goes on until the browser closes; what it ends
 * with then is nobody's.
 */
const bounded = async (ms, late, run) => {
  const seen = {};
  let timer;
  const expired = new Promise((_, reject) => { timer = setTimeout(() => reject(new assert.AssertionError({ message: late(seen) })), ms); });
  const running = run(seen);
  running.catch(() => {});
  try { return await Promise.race([running, expired]); } finally { clearTimeout(timer); }
};

const results = [];
const check = async (name, run) => {
  try { await run(); results.push({ name, ok: true }); }
  catch (error) { results.push({ name, ok: false, error: (error instanceof Error ? error.message : String(error)).split("\n").slice(0, 12).join(" ") }); }
};

/**
 * A signed-in page on `server` (its origin and the sign-in of its one user) at `route`. `clock`: the page's clock is installed before the dashboard loads (the
 * shared scenario moves it); `"paused"`, it is also stopped before the sign-in is sent, so before the page asks its
 * question, and only the scenario moves it from then on. `view`: who answers a request for the view's summary, the first of which is the
 * dashboard's one question whether the server has the view: `server`, the server itself; `none`, 404, as a server
 * without the view would (every server of Manure has it: this answer exists in the browser only); `refused`, 503;
 * `unreachable`, no answer at all; `held`, the server, once `release` was called; `none-held`, 404, once `release`
 * was called; `unanswered`, nobody, ever: the request stays open. `answered` is that first request's end (null where nobody answers), which the page has seen when this returns unless the answer
 * is held. `asked` lists the resources of the view's API the page asked, in order, `listed` the catalogue requests
 * it sent; `sent` (where nobody answers) ends when the page has sent its question; `capabilitiesAnswered` ends when
 * the page has every answer about the server's capabilities that it asked for, and `capable` when it has also drawn
 * two frames after that (it reads its route again when such an answer arrives); `done` asserts that nothing broke the page or its content security policy.
 */
async function open(server, route, { viewport, clock, view }) {
  const context = await browser.newContext({ viewport });
  await context.addInitScript(() => {
    window.modelsViolations = [];
    document.addEventListener("securitypolicyviolation", (event) => window.modelsViolations.push(`${event.violatedDirective}: ${event.blockedURI}`));
  });
  const refusal = (status, code, retryAfterSeconds) => (intercepted) => intercepted.fulfill({ status, contentType: UEBA_MEDIA_TYPE,
    body: Buffer.from(encodeModelsResponse(MODELS_API, status, { requestId: NIL_REQUEST_ID, result: { Error: { failure: { code, message: code, retryAfterSeconds } } } })) });
  const gate = Promise.withResolvers();
  if (view === "none") await context.route(`**${MODELS_API}`, refusal(404, "NotFound", null));
  else if (view === "refused") await context.route(`**${MODELS_API}`, refusal(503, "Unavailable", 5));
  else if (view === "unreachable") await context.route(`**${MODELS_API}`, (intercepted) => intercepted.abort("failed"));
  else if (view === "held") await context.route(`**${MODELS_API}`, async (intercepted) => { await gate.promise; await intercepted.continue(); });
  else if (view === "none-held") await context.route(`**${MODELS_API}`, async (intercepted) => { await gate.promise; await refusal(404, "NotFound", null)(intercepted); });
  else if (view === "unanswered") await context.route(`**${MODELS_API}`, () => {});
  else assert.equal(view, "server");
  const page = await context.newPage();
  const errors = [];
  const asked = [];
  const listed = [];
  const capabilities = new Set();
  page.on("pageerror", (error) => errors.push(error.message));
  page.on("request", (request) => {
    const { pathname } = new URL(request.url());
    if (pathname === MODELS_API) asked.push("summary");
    else if (pathname.startsWith(`${MODELS_API}/`)) asked.push(pathname.slice(MODELS_API.length + 1));
    else if (pathname === "/api/current") {
      const command = posted(request)?.command;
      if (command?.ListArtifacts) listed.push(JSON.stringify(command.ListArtifacts));
      else if (command?.GetCapabilities) capabilities.add(request);
    }
  });
  for (const ended of ["requestfinished", "requestfailed"]) page.on(ended, (request) => capabilities.delete(request));
  const capabilitiesAnswered = async () => {
    const deadline = Date.now() + UI_TIMEOUT_MS;
    while (capabilities.size > 0) {
      assert.ok(Date.now() < deadline, "the server's capabilities were answered");
      await new Promise((resolve) => setTimeout(resolve, CAPABLE_POLL_MS));
    }
  };
  const capable = async () => { await capabilitiesAnswered(); await settled(page); };
  if (clock !== false) await page.clock.install();
  // The dashboard asks once, when it knows who is signed in, whether the server has the view.
  const question = (request) => new URL(request.url()).pathname === MODELS_API;
  const answered = view === "unanswered" ? null : view === "unreachable" ? page.waitForEvent("requestfailed", question) : page.waitForResponse((response) => question(response.request()));
  await page.goto(`${server.base}/${route}`, { waitUntil: "domcontentloaded" });
  await page.locator("[data-account-login] input[name=login]").fill(server.login);
  await page.locator("[data-account-login] input[name=password]").fill(server.loginPassword);
  // The page asks its question when its sign-in is answered. Paused, its clock stands still from before that: only
  // an advance of the scenario moves it.
  if (clock === "paused") await page.clock.pauseAt(Date.now() + PAUSE_AHEAD_MS);
  const sent = view === "unanswered" ? page.waitForRequest(question) : null;
  await page.locator("[data-account-login] button[type=submit]").click();
  await page.getByRole("button", { name: input.userId }).waitFor();
  if (view !== "held" && view !== "none-held" && view !== "unanswered") await answered;
  const done = async () => {
    assert.deepEqual(errors, [], "no page errors");
    assert.deepEqual(await page.evaluate(() => window.modelsViolations), [], "nothing of the page was refused by its content security policy");
    await context.close();
  };
  return { page, asked, listed, answered, sent, capable, capabilitiesAnswered, release: gate.resolve, done };
}
const outlet = (page) => page.locator(OUTLET);
const userMenu = async (page) => {
  await page.locator("#user-menu-button").click();
  return page.getByRole("menu", { name: "Account", exact: true });
};
const menuItem = async (page, name) => (await userMenu(page)).getByRole("menuitem", { name, exact: true }).click();
const navLink = (page, name) => page.getByRole("navigation", { name: "Main navigation", exact: true }).getByRole("link", { name, exact: true });
/** The entries of the main navigation that say they are the current page. */
const current = (page) => page.getByRole("navigation", { name: "Main navigation", exact: true }).locator('a[aria-current="page"]').allInnerTexts();
const rows = (page) => page.locator("#catalogue-table tbody > tr[data-artifact-id]");
/** The catalogue is shown with rows of the fixture. */
const listed = (page) => rows(page).first().waitFor();
const heading = (page) => outlet(page).getByRole("heading", { level: 1, name: "Models", exact: true });
/** The view is open: its page head is shown and the workspace is not. */
const opened = async (page) => {
  await heading(page).waitFor();
  assert.equal(await page.locator("#main").isVisible(), false, "the workspace is covered while the view is open");
};
/** In the page: whether the view is closed, which is the outlet hidden and holding nothing. */
const isClosed = (selector) => { const found = document.querySelector(selector); return found !== null && found.hidden && found.childElementCount === 0; };
const closed = (page) => page.waitForFunction(isClosed, OUTLET);
const address = (page) => page.evaluate(() => window.location.hash);
/** What the list's field holds: the applied expression, or a draft. */
const field = (page) => page.locator("#filter-text").inputValue();
/** The workspace view under whatever is shown. */
const workspaceView = (page) => page.evaluate(() => document.querySelector("#main").dataset.currentView);
/** Two frames of the page: what it does at once with a change is done. */
const settled = (page) => page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
/** Nothing in the view is styled inline: the view draws under `style-src 'self'`. */
const unstyled = async (page) => assert.deepEqual(await page.evaluate((selector) => [document.querySelectorAll(`${selector} [style]`).length, document.querySelectorAll(`${selector} style`).length], OUTLET), [0, 0]);
const entries = async (page) => { const texts = await (await userMenu(page)).getByRole("menuitem").allInnerTexts(); await page.keyboard.press("Escape"); return texts; };

await check("Models, the server's question answered \"no such operation\": the user menu offers no Models entry, no outlet is made, the question is asked once, and #models is read as every fragment that names no view, the list; #models?project=notes is then a link of the list with that filter, set later or loaded first", async () => {
  const { page, asked, done } = await open(input.configured, "#/artifacts", { viewport: DESKTOP, clock: false, view: "none" });
  assert.deepEqual(await entries(page), ["Account settings", "Access tokens", "Sign out"]);
  assert.equal(await outlet(page).count(), 0);
  await listed(page);
  await page.evaluate(() => { window.location.hash = "#models"; });
  await settled(page);
  await listed(page);
  assert.deepEqual([await address(page), await current(page), await page.locator("#main").isVisible(), await outlet(page).count()], ["#models", ["Artifacts"], true, 0]);
  // Any fragment that names no view is the list with its parameters read: so is one that begins #models, here.
  await page.evaluate((hash) => { window.location.hash = hash; }, FILTER_LOOKING);
  await page.waitForFunction((wanted) => document.querySelector("#filter-text").value === wanted, FILTER_READ);
  assert.deepEqual([await current(page), asked], [["Artifacts"], ["summary"]], "the server was asked once, and the view asked nothing");
  await done();
  // The same at a first load: the fragment is left alone until the server has answered, whatever else the page has
  // learned by then, and is read when the answer comes.
  const loaded = await open(input.configured, FILTER_LOOKING, { viewport: DESKTOP, clock: false, view: "none-held" });
  await loaded.capable();
  assert.deepEqual([await address(loaded.page), await field(loaded.page), await outlet(loaded.page).count()], [FILTER_LOOKING, "", 0], "nothing of the fragment is read before the server has answered");
  loaded.release();
  await loaded.answered;
  await loaded.page.waitForFunction((wanted) => document.querySelector("#filter-text").value === wanted, FILTER_READ);
  assert.deepEqual([await outlet(loaded.page).count(), await current(loaded.page), loaded.asked], [0, ["Artifacts"], ["summary"]]);
  await loaded.done();
});

await check("Models, a server that does not say whether it has the view: answered 503 in the server's own envelope, and not answered at all, the user menu offers the entry all the same (only \"no such operation\" means no view), and the view opened says in its own words what it could not read; the server's 503 leaves the connection live", async () => {
  for (const [view, notice] of [["refused", "summary-unavailable"], ["unreachable", "summary-failed"]]) {
    const { page, done } = await open(input.configured, "#/artifacts", { viewport: DESKTOP, clock: false, view });
    assert.deepEqual(await entries(page), ["Account settings", "Access tokens", "Models", "Sign out"], view);
    await menuItem(page, "Models");
    await opened(page);
    await outlet(page).locator(`[data-notice="${notice}"]`).waitFor();
    assert.equal(await outlet(page).locator('[data-role="embedding"], [data-chart], .models-tiles').count(), 0, `${view}: nothing is shown that was not read`);
    if (view === "refused") assert.equal(await page.locator("#connection-button").getAttribute("data-state"), "live", "a refusal of Manure is an answer of Manure");
    await done();
  }
});

await check("Models, a lexical-only server: the entry is offered and the view says that no embedding is configured, without an index, a performance part or a request for a history", async () => {
  const { page, asked, done } = await open(input.lexicalOnly, "#/artifacts", { viewport: DESKTOP, clock: false, view: "server" });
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

await check("Models, navigation: a first load at #models opens the view with no entry of the navigation current; the list reached from it is current again; from the scrolled list the view opens at the top and Back returns to the place, with no request for the list in between; from the Upload page the workspace under the view stays that page; through an account page and back no entry is current; the outlet stays the node it was under body; signing out on #models leaves no outlet and asks nothing more", async () => {
  const { page, asked, listed: requests, done } = await open(input.configured, "#models", { viewport: SHORT, clock: false, view: "server" });
  await opened(page);
  assert.equal(await outlet(page).getAttribute("data-models-outlet"), "routed");
  assert.deepEqual(await current(page), []);
  // The module's contract for a routed outlet: it stays a child of the same parent. Kept here for the comparison below.
  await page.evaluate((selector) => { window.modelsOutlet = document.querySelector(selector); }, OUTLET);
  await navLink(page, "Artifacts").click();
  await closed(page);
  await listed(page);
  assert.deepEqual(await current(page), ["Artifacts"]);
  await page.evaluate(() => window.scrollTo(0, 240));
  assert.equal(await page.evaluate(() => window.scrollY), 240, "the list is long enough to scroll");
  const before = requests.length;
  await menuItem(page, "Models");
  await opened(page);
  assert.deepEqual([await current(page), await page.evaluate(() => window.scrollY)], [[], 0]);
  await page.goBack();
  await closed(page);
  await page.waitForFunction(() => window.scrollY === 240);
  assert.deepEqual([await current(page), requests.length], [["Artifacts"], before], "the workspace kept its list under the view and asked for none");
  // The same from a page that is no list: the workspace leaves the fragment to the module, so it has not gone to
  // another view of its own under the Models page.
  await navLink(page, "Upload").click();
  await page.waitForFunction(() => document.querySelector("#main").dataset.currentView === "upload");
  await menuItem(page, "Models");
  await opened(page);
  assert.deepEqual([await workspaceView(page), await current(page)], ["upload", []]);
  await page.goBack();
  await closed(page);
  assert.deepEqual([await workspaceView(page), await current(page), requests.length], ["upload", ["Upload"], before]);
  await menuItem(page, "Models");
  await opened(page);
  // Through an account page and back, one module's page closes under the other's: no entry is current under either.
  await menuItem(page, "Account settings");
  await page.waitForFunction((selector) => window.location.hash.startsWith("#account") && document.querySelector(selector).hidden, OUTLET);
  await settled(page);
  assert.deepEqual(await current(page), [], "no entry is current under the account page that was opened from the view");
  await page.goBack();
  await opened(page);
  await settled(page);
  assert.deepEqual([await workspaceView(page), await current(page)], ["upload", []], "nor under the view it returned to");
  assert.deepEqual(await page.evaluate((selector) => { const found = document.querySelector(selector); return [found === window.modelsOutlet, found.parentElement === document.body]; }, OUTLET),
    [true, true], "the outlet is the node of the first load, a child of body");
  await menuItem(page, "Sign out");
  await page.locator("[data-account-login] input[name=login]").waitFor();
  assert.equal(await outlet(page).count(), 0);
  const asks = asked.length;
  // A round trip to the page: a request the view made as it was removed has been reported by now.
  await page.evaluate(() => null);
  assert.equal(asked.length, asks);
  await done();
});

await check("Models, an address that begins #models and reads as a link of the list with a filter: loaded at #models?project=notes the page shows the view, the address stays as it was and the list reached from it is the whole catalogue, unfiltered; set while the server has not yet said whether it has the view, the address stays, nothing of it is read into the list, and the view opens when the server has answered", async () => {
  const loaded = await open(input.configured, FILTER_LOOKING, { viewport: DESKTOP, clock: false, view: "server" });
  await opened(loaded.page);
  assert.deepEqual([await address(loaded.page), await current(loaded.page)], [FILTER_LOOKING, []]);
  await navLink(loaded.page, "Artifacts").click();
  await closed(loaded.page);
  await listed(loaded.page);
  assert.deepEqual([await address(loaded.page), await current(loaded.page), await field(loaded.page), await rows(loaded.page).count()], ["#/artifacts", ["Artifacts"], "", input.records]);
  assert.ok(loaded.listed.every((request) => !request.includes("notes")), "no list was asked for with the fragment's filter");
  await loaded.done();
  const waiting = await open(input.configured, "#/artifacts", { viewport: DESKTOP, clock: false, view: "held" });
  await listed(waiting.page);
  await waiting.page.evaluate((hash) => { window.location.hash = hash; }, FILTER_LOOKING);
  await settled(waiting.page);
  assert.deepEqual([await address(waiting.page), await field(waiting.page), await outlet(waiting.page).count(), await rows(waiting.page).count()], [FILTER_LOOKING, "", 0, input.records],
    "nothing of the fragment was read while the server had not answered");
  waiting.release();
  await waiting.answered;
  await opened(waiting.page);
  assert.deepEqual([await address(waiting.page), await current(waiting.page), await field(waiting.page)], [FILTER_LOOKING, [], ""]);
  await waiting.done();
});

await check("Models, the scenario of the shared module on the real server: opened from the user menu, the configured model, a range, an account page and back, left, and nothing asked after it was left", async () => {
  const { page, asked, done } = await open(input.configured, "#/artifacts", { viewport: DESKTOP, clock: true, view: "server" });
  await modelsViewFlow({ page, mode: "routed", model: input.model, requests: () => asked,
    open: () => menuItem(page, "Models"), account: () => menuItem(page, "Account settings"), leave: () => navLink(page, "Artifacts").click() });
  await done();
});

await check("Models, a server that never answers the question whether it has the view: on a link that begins #models the page waits for the view module's own deadline of a request and no longer; the rest of the page is answered meanwhile; then the entry is in the user menu, the outlet is there, and the view is open and says of its own read that it was not answered", async () => {
  assert.equal(MODELS_REQUEST_TIMEOUT_MS, 15000, "the production deadline of a request of the view, which the page's question is given");
  const { page, asked, sent, capabilitiesAnswered, done } = await open(input.configured, "#models", { viewport: DESKTOP, clock: "paused", view: "unanswered" });
  // The question is sent on a clock that stands still, and the rest of the page is answered.
  await sent;
  await capabilitiesAnswered();
  // Short of the deadline the question is open, and nothing of the view is offered.
  await page.clock.fastForward(MODELS_REQUEST_TIMEOUT_MS - BEFORE_DEADLINE_MS);
  assert.deepEqual([asked, await outlet(page).count(), await page.locator("#models-menu-item").isHidden()], [["summary"], 0, true]);
  // At it the page has given the question up, which is not "no such operation".
  await page.clock.fastForward(BEFORE_DEADLINE_MS);
  assert.equal(await outlet(page).count(), 1);
  // The deadline is behind: the page's clock goes on again, for what the page and the view draw in frames.
  await page.clock.resume();
  await opened(page);
  assert.ok((await entries(page)).includes("Models"), "the user menu offers the view");
  // The view's own read of the summary is not answered either, and the view says so when its own deadline has
  // passed: a notice of the summary, and no card of a model. That deadline is the browser's (`AbortSignal.timeout`
  // in the view's client), which no clock of the page moves, so this wait is 15 s of real time, under the wait's
  // own 30 s. It stays here: no other check of the repository shows this notice for a request that is never
  // answered (shared/models-web/tests/models-client.test.mjs ends such a read as `failed`, without a page;
  // shared/models-web/tests/browser.mjs shows the notice for an answer of 500).
  const notice = outlet(page).locator('[data-notice^="summary-"]');
  await notice.waitFor();
  assert.deepEqual([await notice.getAttribute("data-notice"), await outlet(page).locator("[data-role]").count()], ["summary-failed", 0]);
  await unstyled(page);
  await done();
});

// Last: it waits for a minute boundary of the real clock.
await check("Models, what the real server's loop writes at a real minute boundary, shown on the page: the card of the declared model; then, after the scenario's baseline read of the view, a recorded point of the hour that was not there before and a higher Calls figure, within one bound of 90 s, with the index line of every artifact of the fixture embedded (which call the new figures count is not established here)", async () => {
  /** The scenario's failure at its bound, from what it had read until then. */
  const late = (seen) => `within ${RECORDED_POINT_MS / 1000} s (the baseline read of the view, a search of the scenario's own, a minute boundary, the loop's write and a read) the hour's history has no recorded point, of the minutes of that search, that was not there at the baseline read. Read until then: ${JSON.stringify(seen)}`;
  await bounded(RECORDED_POINT_MS, late, async (seen) => {
    const { page, done } = await open(input.configured, "#/artifacts", { viewport: DESKTOP, clock: false, view: "server" });
    const range = outlet(page).getByRole("group", { name: "Range", exact: true });
    const latency = outlet(page).locator('[data-chart="latency"]');
    const all = [`${input.records} artifacts embedded with this model`, "0 waiting", "0 failed", `of ${input.records} artifacts`];
    const number = (text) => { assert.match(text, /^[0-9][0-9,]*$/, "a count the page states exactly"); return Number(text.replaceAll(",", "")); };
    /** The view opened from the user menu at the hour, read as it is: the index line, the tile of the calls, and the
     * recorded points of the hour, each the time of its minute with the calls that ended in it. */
    const read = async () => {
      await menuItem(page, "Models");
      await opened(page);
      await range.getByRole("button", { name: "1 h", exact: true }).click();
      await range.locator('button[aria-pressed="true"]').getByText("1 h", { exact: true }).waitFor();
      await outlet(page).locator(".models-tiles > .tile").first().waitFor();
      // A view just opened draws its plots a frame after its tiles (it measures each chart's width first).
      await latency.locator('svg.chart .chart-empty, svg.chart [class^="marker-"], svg.chart path.series-line').first().waitFor({ state: "attached" });
      // The table is built when the disclosure has opened: a row for each of the hour's sixty points.
      if (!(await latency.locator("details.chart-data").evaluate((details) => details.open))) await latency.locator("details.chart-data > summary").click();
      await latency.locator("details.chart-data tbody tr").first().waitFor();
      const points = new Map((await latency.locator('details.chart-data tbody tr[data-recorded="true"]').evaluateAll((rows) => rows.map((row) => [row.cells[0].textContent, row.cells[1].textContent])))
        .map(([time, calls]) => [time, number(calls)]));
      const tile = await outlet(page).locator(".models-tiles > .tile").filter({ has: page.locator(".tile-label", { hasText: /^Calls$/ }) }).locator(".tile-value").innerText();
      const index = await outlet(page).locator(".models-index .index-figures > span").allInnerTexts();
      return { points, calls: tile === "–" ? 0 : number(tile), index };
    };
    const leave = async () => { await navLink(page, "Artifacts").click(); await page.waitForFunction(isClosed, OUTLET); };
    const note = (name, reading) => { seen[name] = { calls: reading.calls, points: [...reading.points], index: reading.index }; };

    // The baseline read: the view as it is. The card of the model does not wait for the loop.
    const before = await read();
    note("before", before);
    const card = outlet(page).locator('[data-role="embedding"]');
    await card.locator(".model-name").getByText(input.model, { exact: true }).waitFor();
    assert.equal(await card.getAttribute("data-state"), "in-use");
    assert.match(await card.innerText(), /Declared in configuration/);
    await unstyled(page);
    await leave();

    // The scenario's own search, through the server. Its reason: it embeds one text, so a minute after the baseline
    // read is not empty, and the loop has a point to write at the boundary that ends that minute. It was made
    // between the two readings of the clock, which the server shares; neither of their minutes has a recorded point
    // at the baseline read, since a minute is written at the boundary that ends it. The scenario then waits for a
    // recorded point of one of them. Which call that point counts it does not establish (RECORDED_POINT_MS).
    const asked = Date.now();
    await page.locator("#filter-text").fill(OWN_QUERY);
    await page.locator("#search-submit").evaluate((button) => button.click());
    await page.locator("#list-status").filter({ hasText: `${input.records} hits · semantic` }).waitFor();
    const found = Date.now();
    const minutes = [...new Set([asked, found].map((at) => formatDay(Math.floor(at / MINUTE_MS) * MINUTE_MS)))];
    seen.minutes = minutes;
    assert.deepEqual(minutes.filter((minute) => before.points.has(minute)), [], "no recorded point of the search's minutes at the baseline read");

    // The reader reads again by leaving the view and opening it: both resources are asked at an opening.
    let after = await read();
    while (!minutes.some((minute) => after.points.has(minute))) {
      note("last", after);
      await leave();
      await new Promise((resolve) => setTimeout(resolve, POLL_MS));
      after = await read();
    }
    note("last", after);
    assert.ok(minutes.some((minute) => after.points.get(minute) >= 1), "the recorded point that was not there at the baseline read counts a call");
    assert.ok(after.calls > before.calls, `the tile of the calls counts ${after.calls} after ${before.calls}`);
    assert.deepEqual(after.index, all, "the index as the loop read it at that boundary");
    // Drawn, the plot holds a series: a point alone is a marker, which has no box to be seen by.
    assert.equal(await latency.locator("svg.chart .chart-empty").count(), 0);
    assert.ok(await latency.locator('svg.chart [class^="marker-"], svg.chart path.series-line').count() > 0, "the recorded point is drawn in the Latency chart");
    await unstyled(page);
    await done();
  });
});

// The report first: a browser that does not close keeps nothing of it back, and the run ends all the same.
process.stdout.write(JSON.stringify(results));
await Promise.race([browser.close(), new Promise((resolve) => setTimeout(resolve, UI_TIMEOUT_MS))]);
process.exit(results.some((result) => !result.ok) ? 1 : 0);
