// An answer of the dashboard and the route it was asked for (app.js routeIs and pumpRead; detail.js showDetail,
// loadFiles, loadProgress), over the real API. Runnable alone: `node response-address.mjs < payload.json` (payload
// from test_browser_response_address.py). Answers are held in the page (test-only); credentials arrive over stdin and
// never appear in the output.
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import path from "node:path";

let raw = "";
for await (const chunk of process.stdin) raw += chunk;
const input = JSON.parse(raw);
const { chromium } = createRequire(path.join(input.core, "package.json"))("playwright-core");
const browser = await chromium.launch({ executablePath: input.browser, args: ["--no-sandbox", "--no-proxy-server", `--host-resolver-rules=${input.resolver}`] });
// The list's page of catalogue rows (app.js PAGE_LIMIT).
const PAGE = 25;
const ALPHA = Object.keys(input.alpha).sort();
const BETA = Object.keys(input.beta).sort();
const [ALPHA_NAME, ALPHA_ID] = Object.entries(input.alpha)[0];
const [BETA_NAME, BETA_ID] = Object.entries(input.beta)[0];
// The expression every case leaves for, and the one of the artifacts whose list has a further page.
const OTHER = "mode:catalogue beta";
const PAGED = "mode:catalogue gamma";
const FURTHER_PAGE = "ListArtifacts after the first page";
// More microtask turns than the dashboard takes from a completed body to its judgement of the answer (a dozen at most).
const JUDGED_AFTER_TURNS = 200;
// The microtask turns after a completed body at which a case changes the address, one by one. They reach past the turn
// in which the dashboard paints a list, which the case asserts.
const TURNS_TRIED = 8;
const results = [];

// hybridOffered: the capabilities the page receives say that the server offers hybrid search. This fixture's server has
// no provider: it refuses a hybrid request, which is what a defaulted hybrid is run again lexically for.
const scenario = async (name, hybridOffered, run) => {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  try {
    // Content is on other origins. A case that finds the tab sent there must still be able to say so: the request is
    // aborted, which leaves the tab on the dashboard.
    await context.route((url) => url.hostname.endsWith("." + input.suffix), (route) => route.abort("aborted"));
    const page = await context.newPage();
    const problems = [];
    page.on("pageerror", (error) => problems.push("pageerror: " + error.message));
    page.on("console", (message) => { if (/Content Security Policy/i.test(message.text())) problems.push("console: " + message.text()); });
    page.on("dialog", (dialog) => { problems.push("native dialog: " + dialog.type()); dialog.dismiss().catch(() => {}); });
    await page.addInitScript(([further, offerHybrid]) => {
      // hold: the request whose next answer is held (null: none): a command, or FURTHER_PAGE for a list's page after
      // its first, which "ListArtifacts" does not name. The request is sent and answered, and the dashboard is handed
      // the answer at once (failing: a controlled failure in its place); reading its body, the last thing the dashboard
      // waits for, completes when the case calls release (null: nothing is held). A release in the task that changes
      // the address therefore reaches the dashboard after the address changed and before `hashchange`, as an answer
      // does that arrives in between.
      // fault: { request, how } for the next request of that kind (null: none). how "refuse": a controlled failure
      // answers it and it is not sent; "lose": it is sent and its answer is lost.
      // sent: the requests sent; records: what the workspace showed after each change, with the address at that moment,
      // and each `hashchange` with what it showed then, before the dashboard handles it (this listener is added before
      // the dashboard's). toasts: the toasts shown; departures: the navigations of the tab to another origin.
      const state = window.__answers = { hold: null, failing: false, release: null, fault: null, sent: [], records: [], toasts: [], departures: [] };
      const artifactPage = () => document.querySelector('[data-view="artifact"]');
      const shown = () => ({
        address: location.hash,
        status: document.querySelector("#list-status").textContent,
        names: [...document.querySelectorAll('#catalogue-table a[data-action="details"], #result-cards a[data-action="details"]')].map((link) => link.textContent),
        empty: !document.querySelector("#empty-state").hidden,
        notice: document.querySelector("#list-notice").hidden ? null : document.querySelector("#list-notice-text").textContent,
        artifact: artifactPage().hidden ? null : artifactPage().querySelector("h1").textContent,
        page: artifactPage().hidden ? null : artifactPage().dataset.state,
        pageNotice: artifactPage().hidden || document.querySelector("#detail-notice").hidden ? null : document.querySelector("#detail-status").textContent,
        files: [...document.querySelectorAll('[data-list="manifest"] > tr')].map((row) => row.dataset.path),
        filesStatus: document.querySelector("#files-status").textContent,
        progress: document.querySelector("#upload-received").textContent,
      });
      state.shown = shown;
      state.watch = () => {
        new MutationObserver(() => state.records.push(shown()))
          .observe(document.querySelector("#main"), { subtree: true, childList: true, characterData: true, attributes: true });
        new MutationObserver((changes) => changes.forEach((change) => change.addedNodes.forEach((node) => {
          if (node.nodeType === Node.ELEMENT_NODE && node.classList.contains("toast")) state.toasts.push(node.textContent);
        }))).observe(document.body, { subtree: true, childList: true });
      };
      window.addEventListener("hashchange", () => state.records.push({ hashchange: location.hash, shown: shown() }));
      window.navigation.addEventListener("navigate", (event) => {
        const destination = new URL(event.destination.url);
        if (destination.origin !== location.origin) state.departures.push(destination.pathname);
      });
      const original = window.fetch.bind(window);
      window.fetch = (url, options) => {
        let envelope = null;
        try { envelope = JSON.parse(options?.body || "null"); } catch (_) { envelope = null; }
        const command = new URL(String(url), location.href).pathname === "/api/current" ? envelope?.command ?? null : null;
        if (command === null) return original(url, options);
        const kind = command.ListArtifacts && command.ListArtifacts.query.cursor != null ? further : Object.keys(command)[0];
        state.sent.push(kind);
        if (kind === "GetCapabilities" && offerHybrid) {
          return original(url, options).then(async (answer) => {
            const body = JSON.parse(await answer.text());
            body.result.CapabilityInfo.capabilities.searchModes = ["Lexical", "Hybrid"];
            return new Response(JSON.stringify(body), { status: answer.status, headers: { "Content-Type": "application/json" } });
          });
        }
        const failure = () => new Response(JSON.stringify({ requestId: envelope.requestId, result: { Error: { failure: { code: "Unavailable", message: "controlled fixture", retryAfterSeconds: 1 } } } }),
          { status: 503, headers: { "Content-Type": "application/json" } });
        if (state.fault !== null && state.fault.request === kind) {
          const how = state.fault.how;
          state.fault = null;
          if (how === "refuse") return Promise.resolve(failure());
          return original(url, options).then((answer) => answer.text()).then(() => { throw new Error("test-response-lost"); });
        }
        if (state.hold !== kind) return original(url, options);
        state.hold = null;
        const failing = state.failing;
        return original(url, options).then(async (answer) => {
          const body = failing ? await failure().text() : await answer.text();
          const held = new Response(body, { status: failing ? 503 : answer.status, headers: { "Content-Type": "application/json" } });
          held.text = () => new Promise((resolve) => { state.release = () => resolve(body); });
          return held;
        });
      };
    }, [FURTHER_PAGE, hybridOffered]);
    await page.goto(input.base + "/", { waitUntil: "domcontentloaded" });
    await page.locator("[data-account-login] input[name=login]").fill(input.login);
    await page.locator("[data-account-login] input[name=password]").fill(input.loginPassword);
    await page.locator("[data-account-login] button[type=submit]").click();
    await page.getByRole("button", { name: input.userId }).waitFor();
    await settled(page, "the list of the first view", page.waitForFunction(() => / loaded/.test(document.querySelector("#list-status").textContent)));
    await page.evaluate(() => window.__answers.watch());
    await run(page);
    assert.deepEqual(problems, []);
    results.push({ name, ok: true });
  } catch (error) {
    results.push({ name, ok: false, error: error.message.split("\n").slice(0, 8).join(" ") });
  } finally { await context.close(); }
};
const check = (name, run) => scenario(name, false, run);
// Waits name what they waited for and what the page showed instead.
const settled = async (page, what, wait) => {
  try { await wait; }
  catch (error) {
    const shown = await page.evaluate(() => ({ hash: location.hash, status: document.querySelector("#list-status").textContent,
      names: document.querySelectorAll('#catalogue-table a[data-action="details"], #result-cards a[data-action="details"]').length,
      artifact: document.querySelector('[data-view="artifact"]').hidden ? null : document.querySelector('[data-view="artifact"] h1').textContent,
      held: window.__answers.release !== null }));
    throw new Error(`${what}: page shows ${JSON.stringify(shown)}: ${error.message.split("\n")[0]}`);
  }
};
const address = (view, expression) => "#/" + view + "?query=" + encodeURIComponent(expression);
const artifactAddress = (id) => "#/artifact/" + id;
const query = (page) => page.getByRole("combobox", { name: "Search artifacts" });
const statusText = (page) => page.locator("#list-status").textContent();
const names = async (page) => (await page.locator('#catalogue-table a[data-action="details"], #result-cards a[data-action="details"]').allTextContents()).sort();
const records = (page) => page.evaluate(() => window.__answers.records);
const sent = (page, request) => page.evaluate((wanted) => window.__answers.sent.filter((kind) => kind === wanted).length, request);
// The view of a list: the navigation entry leads to it.
const enter = async (page, view) => {
  await page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name: view === "search" ? "Search" : "Artifacts", exact: true }).click();
  await page.locator(`[data-view="${view === "search" ? "search" : "catalogue"}"]`).waitFor({ state: "visible" });
};
const apply = async (page, expression) => {
  await query(page).fill(expression);
  await query(page).press("Enter");
};
// The next answer of a request is held (holdFailure: a controlled failure in its place); what the workspace showed
// before is of no interest to the case.
const holdAnswer = (page, request, failing) => page.evaluate(([wanted, failure]) => {
  window.__answers.hold = wanted; window.__answers.failing = failure; window.__answers.release = null;
  window.__answers.records.length = 0; window.__answers.departures.length = 0;
}, [request, failing]);
const hold = (page, request) => holdAnswer(page, request, false);
const holdFailure = (page, request) => holdAnswer(page, request, true);
const fault = (page, request, how) => page.evaluate((spec) => { window.__answers.fault = spec; }, { request, how });
const held = (page) => settled(page, "a held answer", page.waitForFunction(() => window.__answers.release !== null));
// One task changes the address and completes the held answer.
const releaseAt = (page, next) => page.evaluate((hash) => { location.hash = hash; window.__answers.release(); }, next);
// The list (rows or cards) of exactly these artifacts, loaded.
const listed = (page, wanted) => settled(page, `the list of ${JSON.stringify(wanted)}`, page.waitForFunction((expected) => {
  const shown = [...document.querySelectorAll('#catalogue-table a[data-action="details"], #result-cards a[data-action="details"]')].map((link) => link.textContent).sort();
  return JSON.stringify(shown) === JSON.stringify(expected) && / loaded$| hits · /.test(document.querySelector("#list-status").textContent);
}, wanted));
// A list view that is shown and no longer waits for an answer.
const idleList = async (page, view) => {
  await page.locator(`[data-view="${view === "search" ? "search" : "catalogue"}"]`).waitFor({ state: "visible" });
  await settled(page, "a list that waits for no answer", page.waitForFunction(() =>
    document.querySelector("#catalogue-table").getAttribute("aria-busy") === "false" && document.querySelector("#result-cards").getAttribute("aria-busy") === "false"));
};
const artifactShown = (page, name) => settled(page, `the page of ${name}`, page.getByRole("heading", { level: 1, name, exact: true }).waitFor());
// What the workspace showed while the address was `at` that only the held answer could put there (none: []).
const renderedUnder = async (page, at, rendered, what) => (await records(page)).filter((record) => record.address === at && rendered(record)).slice(0, 1)
  .map((record) => `${what} was rendered under ${at}: ${JSON.stringify({ status: record.status, artifacts: record.names.length, notice: record.notice, artifact: record.artifact, page: record.page,
    pageNotice: record.pageNotice, files: record.files, filesStatus: record.filesStatus, progress: record.progress })}`);
// An artifact's page, loaded.
const open = async (page, id, name) => {
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(id));
  await artifactShown(page, name);
};
// The delete of the artifact shown, confirmed in its dialog.
const confirmDelete = async (page) => {
  await page.getByRole("button", { name: "Delete artifact…", exact: true }).click();
  await page.getByRole("dialog", { name: "Delete artifact?" }).getByRole("button", { name: "Delete artifact", exact: true }).click();
};
// The toasts with this text that were shown, and the wait for one more of them.
const toasts = (page, text) => page.evaluate((wanted) => window.__answers.toasts.filter((shown) => shown === wanted).length, text);
const toasted = (page, text, before) => settled(page, `the toast ${JSON.stringify(text)}`, page.waitForFunction(([wanted, count]) =>
  window.__answers.toasts.filter((shown) => shown === wanted).length === count + 1, [text, before]));
// The tasks that the last step queued in the page have run.
const turnOver = (page) => page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
const departures = (page) => page.evaluate(() => window.__answers.departures);
const openAccountPage = async (page) => {
  await page.getByRole("button", { name: input.userId }).click();
  await page.getByRole("menuitem", { name: "Access tokens" }).click();
  await page.getByRole("heading", { name: "Access tokens", exact: true }).waitFor();
};
const toEnd = (page) => page.evaluate(() => window.scrollTo(0, document.scrollingElement.scrollHeight));

for (const [what, view, expression, command] of [
  ["the list", "artifacts", "mode:catalogue alpha", "ListArtifacts"],
  ["the cards", "search", "mode:catalogue alpha", "ListArtifacts"],
  ["the ranked list", "artifacts", "mode:lexical alpha", "Search"],
  ["the ranked cards", "search", "mode:lexical alpha", "Search"]]) {
  await check(`an answer of ${what} is not rendered under the address of another expression`, async (page) => {
    await enter(page, view);
    await hold(page, command);
    await apply(page, expression);
    await held(page);
    const next = address(view, OTHER);
    await releaseAt(page, next);
    await listed(page, BETA);
    assert.deepEqual(await renderedUnder(page, next, (record) => record.names.some((name) => ALPHA.includes(name)), `the answer of ${expression}`), []);
  });
}

// The first page of the list that has a further one. The list that was shown before may have a page of rows as well:
// the status is the one of this expression's first page.
const firstPage = async (page) => {
  await apply(page, PAGED);
  await settled(page, "the first page", page.waitForFunction(([count, expression]) => document.querySelectorAll("#artifact-list > tr").length === count &&
    new URLSearchParams(location.hash.split("?")[1]).get("query") === expression && document.querySelector("#list-status").textContent === count + " loaded · more available", [PAGE, PAGED]));
};
// Back shows the rows that were loaded (the page after them may follow at once).
const backToRows = async (page) => {
  await page.goBack();
  await page.locator('[data-view="catalogue"]').waitFor({ state: "visible" });
  await settled(page, "the rows that were loaded", page.waitForFunction(([count, expression]) => document.querySelectorAll("#artifact-list > tr").length >= count &&
    new URLSearchParams(location.hash.split("?")[1]).get("query") === expression, [PAGE, PAGED]));
};
// The list continues after the rows that were loaded, to its end.
const continues = async (page) => {
  await toEnd(page);
  await settled(page, "the whole list", page.waitForFunction((count) => document.querySelectorAll("#artifact-list > tr").length === count, input.paged));
  assert.equal(await statusText(page), `All ${input.paged} artifacts loaded`);
  assert.equal(new Set(await names(page)).size, input.paged, "no duplicates");
};

await check("an answer is painted in the step that accepts it: an address that changes any number of microtasks after the body completed has no answer painted under it", async (page) => {
  const next = address("artifacts", OTHER);
  const outcomes = [];
  for (let turns = 1; turns <= TURNS_TRIED; turns += 1) {
    await hold(page, "ListArtifacts");
    await apply(page, "mode:catalogue alpha");
    await held(page);
    // One task completes the held answer and, `turns` microtasks later, changes the address; what the list showed just
    // before the change is kept, and the `hashchange` record has what it showed when the change was about to be handled.
    await page.evaluate(([other, wait]) => {
      let left = wait;
      const turn = () => { left -= 1; if (left > 0) { queueMicrotask(turn); return; } window.__answers.before = window.__answers.shown().names.length; location.hash = other; };
      window.__answers.release(); queueMicrotask(turn);
    }, [next, turns]);
    await settled(page, "hashchange", page.waitForFunction((hash) => window.__answers.records.some((record) => record.hashchange === hash), next));
    const [before, after] = await page.evaluate((hash) => [window.__answers.before, window.__answers.records.find((record) => record.hashchange === hash).shown.names.length], next);
    outcomes.push(before === 0 && after === 0 ? "refused" : before === ALPHA.length && after === ALPHA.length ? "painted before the change" : `turn ${turns}: ${before} artifacts before the change, ${after} after it`);
    await listed(page, BETA);
  }
  // Refused up to some turn, painted under its own address from the next one on, and nothing between the two.
  const painted = outcomes.indexOf("painted before the change");
  assert.deepEqual(outcomes, outcomes.map((_outcome, index) => painted !== -1 && index >= painted ? "painted before the change" : "refused"));
  assert.ok(painted > 0, `the turns tried reach from a refused answer to a painted one: ${JSON.stringify(outcomes)}`);
});

await check("a further page of one expression is not rendered under the address of another, and the rows before it are kept", async (page) => {
  await firstPage(page);
  await hold(page, FURTHER_PAGE);
  await toEnd(page);
  await held(page);
  const next = address("artifacts", OTHER);
  await releaseAt(page, next);
  await listed(page, BETA);
  assert.deepEqual(await renderedUnder(page, next, (record) => record.names.length > PAGE, `a further page of ${PAGED}`), []);
  // The discarded page lost nothing: Back shows the rows that were loaded, and the list continues after them.
  await backToRows(page);
  await continues(page);
});

await check("a further page discarded because an artifact was opened from a row leaves the rows and the place: Back returns to them", async (page) => {
  await firstPage(page);
  await hold(page, FURTHER_PAGE);
  await toEnd(page);
  await held(page);
  // One task opens the artifact of the first row and completes the held page.
  const opened = await page.evaluate(() => {
    const link = document.querySelector('#artifact-list a[data-action="details"]');
    link.click(); window.__answers.release();
    return { id: link.dataset.artifactId, name: link.textContent };
  });
  await artifactShown(page, opened.name);
  assert.deepEqual(await renderedUnder(page, await page.evaluate(() => location.hash), (record) => record.names.length > PAGE, `a further page of ${PAGED}`), []);
  await backToRows(page);
  assert.equal(await page.evaluate(() => document.activeElement.dataset.artifactId), opened.id, "focus returns to the row the artifact was opened from");
  await continues(page);
});

await check("an answer discarded because the address left the list settles nothing: on return the list, and a ranked query that the reader had submitted, are requested again, once", async (page) => {
  const upload = () => page.getByRole("heading", { name: "Upload", exact: true }).waitFor();
  const handled = () => page.evaluate(() => window.__answers.records.filter((record) => record.hashchange !== undefined).length);
  // What the list shows after Back to its address, and the requests that the return made.
  const onReturn = async (request, what) => {
    const requests = await sent(page, request);
    const before = await handled();
    await page.goBack();
    await settled(page, "the list's address, handled", page.waitForFunction((count) => window.__answers.records.filter((record) => record.hashchange !== undefined).length > count, before));
    await idleList(page, "artifacts");
    return `${what}: ${await statusText(page)}, ${(await names(page)).length} artifacts, ${await sent(page, request) - requests} requests on return`;
  };
  // Leaves the list in the task that completes the held answer, for an address that shows `elsewhere`, and comes back.
  const leaveAndReturn = async (request, expression, next, elsewhere, where) => {
    await hold(page, request);
    await apply(page, expression);
    await held(page);
    await releaseAt(page, next);
    await elsewhere();
    const withoutMatches = (await records(page)).some((record) => record.address === "#/upload" && record.empty);
    return await onReturn(request, `${expression}, left for ${where}`) + (withoutMatches ? ", after a list without matches was shown" : "");
  };
  const outcomes = [await leaveAndReturn("ListArtifacts", "mode:catalogue alpha", "#/upload", upload, "the Upload view"),
    await leaveAndReturn("Search", "mode:lexical alpha", "#/upload", upload, "the Upload view"),
    await leaveAndReturn("Search", "mode:lexical alpha", address("artifacts", OTHER), () => listed(page, BETA), "another expression"),
    await leaveAndReturn("Search", "mode:lexical alpha", artifactAddress(BETA_ID), () => artifactShown(page, BETA_NAME), "an artifact's page")];
  // A ranked expression that only arrived by an address was never run: it waits for Search, before and after the visit.
  await page.evaluate((hash) => { location.hash = hash; }, address("artifacts", "mode:lexical beta"));
  await settled(page, "a ranked address", page.waitForFunction(() => document.querySelector("#list-status").textContent === "Not searched"));
  await page.evaluate(() => { location.hash = "#/upload"; });
  await upload();
  outcomes.push(await onReturn("Search", "a ranked address that was not run"));
  // A ranked query that the reader left before its answer came waits for Search as well: its answer was not refused
  // for the route, it came after the list had been left.
  await hold(page, "Search");
  await apply(page, "mode:lexical beta");
  await held(page);
  await page.evaluate(() => { location.hash = "#/upload"; });
  await upload();
  await page.evaluate(() => window.__answers.release());
  outcomes.push(await onReturn("Search", "a ranked query left before its answer"));
  const answered = `${ALPHA.length} hits · lexical, ${ALPHA.length} artifacts, 1 requests on return`;
  assert.deepEqual(outcomes, [`mode:catalogue alpha, left for the Upload view: All ${ALPHA.length} artifacts loaded, ${ALPHA.length} artifacts, 1 requests on return`,
    `mode:lexical alpha, left for the Upload view: ${answered}`,
    `mode:lexical alpha, left for another expression: ${answered}`,
    `mode:lexical alpha, left for an artifact's page: ${answered}`,
    "a ranked address that was not run: Not searched, 0 artifacts, 0 requests on return",
    "a ranked query left before its answer: Not searched, 0 artifacts, 0 requests on return"]);
});

await check("an artifact's page is not rendered under the address of another artifact or of the list", async (page) => {
  const rendered = [];
  await hold(page, "GetArtifact");
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(ALPHA_ID));
  await held(page);
  await releaseAt(page, artifactAddress(BETA_ID));
  await artifactShown(page, BETA_NAME);
  rendered.push(...await renderedUnder(page, artifactAddress(BETA_ID), (record) => record.artifact === ALPHA_NAME, `the page of ${ALPHA_NAME}`));
  await hold(page, "GetArtifact");
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(ALPHA_ID));
  await held(page);
  await releaseAt(page, "#/artifacts");
  await idleList(page, "artifacts");
  rendered.push(...await renderedUnder(page, "#/artifacts", (record) => record.artifact === ALPHA_NAME, `the page of ${ALPHA_NAME}`));
  assert.deepEqual(rendered, []);
});

await check("an artifact's manifest and upload progress are not rendered under the address of another artifact", async (page) => {
  const rendered = [];
  await hold(page, "GetManifest");
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(ALPHA_ID));
  await held(page);
  await artifactShown(page, ALPHA_NAME);
  await releaseAt(page, artifactAddress(BETA_ID));
  await artifactShown(page, BETA_NAME);
  await page.getByRole("table", { name: "Content manifest" }).getByText("beta-notes.txt", { exact: true }).waitFor();
  rendered.push(...await renderedUnder(page, artifactAddress(BETA_ID), (record) => record.files.includes("alpha-notes.txt"), `the manifest of ${ALPHA_NAME}`));
  await hold(page, "GetUploadStatus");
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(input.uploading));
  await held(page);
  await releaseAt(page, artifactAddress(ALPHA_ID));
  await artifactShown(page, ALPHA_NAME);
  rendered.push(...await renderedUnder(page, artifactAddress(ALPHA_ID), (record) => record.progress !== "", "the upload progress of the unfinished artifact"));
  assert.deepEqual(rendered, []);
});

await check("a failure released in the task that changes the address is not reported under the new address: the list, an artifact's page, its manifest and its upload progress", async (page) => {
  const reported = [];
  await holdFailure(page, "ListArtifacts");
  await apply(page, "mode:catalogue alpha");
  await held(page);
  const next = address("artifacts", OTHER);
  await releaseAt(page, next);
  await listed(page, BETA);
  reported.push(...await renderedUnder(page, next, (record) => record.notice !== null, "the failure of mode:catalogue alpha"));
  await holdFailure(page, "GetArtifact");
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(ALPHA_ID));
  await held(page);
  await releaseAt(page, artifactAddress(BETA_ID));
  await artifactShown(page, BETA_NAME);
  reported.push(...await renderedUnder(page, artifactAddress(BETA_ID), (record) => record.page === "error", `the failure of the page of ${ALPHA_NAME}`));
  await holdFailure(page, "GetManifest");
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(ALPHA_ID));
  await held(page);
  await releaseAt(page, artifactAddress(BETA_ID));
  await artifactShown(page, BETA_NAME);
  await page.getByRole("table", { name: "Content manifest" }).getByText("beta-notes.txt", { exact: true }).waitFor();
  reported.push(...await renderedUnder(page, artifactAddress(BETA_ID), (record) => record.filesStatus.startsWith("Files could not be loaded"), `the failure of the manifest of ${ALPHA_NAME}`));
  await holdFailure(page, "GetUploadStatus");
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(input.uploading));
  await held(page);
  await releaseAt(page, artifactAddress(ALPHA_ID));
  await artifactShown(page, ALPHA_NAME);
  reported.push(...await renderedUnder(page, artifactAddress(ALPHA_ID), (record) => record.progress !== "", "the failure of the upload progress of the unfinished artifact"));
  assert.deepEqual(reported, []);
});

await check("a list whose answer was discarded under another address loads again when the address returns before that other address was handled", async (page) => {
  await hold(page, "ListArtifacts");
  await apply(page, "mode:catalogue alpha");
  await held(page);
  const requests = await sent(page, "ListArtifacts");
  const away = address("artifacts", OTHER);
  // One task: the address leaves, the held answer completes, and when the dashboard has judged it the address returns.
  await page.evaluate(([other, turns]) => {
    const own = location.hash;
    let left = turns;
    const turn = () => { left -= 1; if (left > 0) { queueMicrotask(turn); } else { location.hash = own; } };
    location.hash = other; window.__answers.release(); queueMicrotask(turn);
  }, [away, JUDGED_AFTER_TURNS]);
  await listed(page, ALPHA);
  assert.deepEqual(await renderedUnder(page, away, (record) => record.names.some((name) => ALPHA.includes(name)), "the answer of mode:catalogue alpha"), []);
  assert.equal(await sent(page, "ListArtifacts"), requests + 1, "the list was requested again, once");
});

await check("the re-read after a delete that could not be confirmed writes nothing into a page shown under another address, and names the artifact it was asked for", async (page) => {
  const other = artifactAddress(BETA_ID);
  const outcomes = [];
  // The delete was refused and the artifact is still there: off its page the failure is reported in the list's notice.
  await open(page, input.staying, "address staying");
  await fault(page, "DeleteArtifact", "refuse");
  await hold(page, "GetArtifact");
  await confirmDelete(page);
  await held(page);
  await releaseAt(page, other);
  await artifactShown(page, BETA_NAME);
  outcomes.push(...await renderedUnder(page, other, (record) => record.pageNotice !== null && record.pageNotice.startsWith("Delete could not be confirmed"), "the failed delete of address staying"));
  outcomes.push("the list's notice: " + await page.locator("#list-notice-text").textContent());
  // The delete was applied and its answer lost: the artifact is gone, which the toast says; the other artifact is not
  // reported as missing.
  await open(page, input.vanishing, "address vanishing");
  await fault(page, "DeleteArtifact", "lose");
  await hold(page, "GetArtifact");
  await confirmDelete(page);
  await held(page);
  await releaseAt(page, other);
  await artifactShown(page, BETA_NAME);
  await page.getByText("Artifact deleted", { exact: true }).waitFor();
  outcomes.push(...await renderedUnder(page, other, (record) => record.page === "not-found", "the missing page of address vanishing"));
  // Under an account page the artifact's page beneath is the workspace's route: it says which artifact is gone.
  await open(page, input.fading, "address fading");
  await fault(page, "DeleteArtifact", "lose");
  await hold(page, "GetArtifact");
  await confirmDelete(page);
  await held(page);
  await openAccountPage(page);
  await page.evaluate(() => window.__answers.release());
  await settled(page, "the missing page beneath the account page", page.waitForFunction(() => document.querySelector('[data-view="artifact"]').dataset.state === "not-found"));
  outcomes.push("beneath the account page: " + await page.locator("#detail-missing-text").textContent());
  assert.deepEqual(outcomes, ["the list's notice: Delete could not be confirmed (unavailable). The artifact still exists.",
    `beneath the account page: No artifact has the ID ${input.fading}. It may have been deleted, or the link is incomplete.`]);
});

await check("a confirmed delete takes the reader to the list only from the artifact's own address: another address and an account page stay", async (page) => {
  const [first, second] = Object.entries(input.removed);
  const other = artifactAddress(BETA_ID);
  const outcomes = [];
  let deleted = await toasts(page, "Artifact deleted");
  await open(page, first[1], first[0]);
  await hold(page, "DeleteArtifact");
  await confirmDelete(page);
  await held(page);
  await releaseAt(page, other);
  await toasted(page, "Artifact deleted", deleted);
  await settled(page, "hashchange", page.waitForFunction(() => window.__answers.records.some((record) => record.hashchange !== undefined)));
  outcomes.push("after the address went to another artifact: " + await page.evaluate(() => location.hash));
  deleted = await toasts(page, "Artifact deleted");
  await open(page, second[1], second[0]);
  await hold(page, "DeleteArtifact");
  await confirmDelete(page);
  await held(page);
  await openAccountPage(page);
  await page.evaluate(() => window.__answers.release());
  await toasted(page, "Artifact deleted", deleted);
  await turnOver(page);
  outcomes.push("under an account page: " + await page.evaluate(() => location.hash));
  assert.deepEqual(outcomes, ["after the address went to another artifact: " + other, "under an account page: #account/tokens"]);
  // The account page is still shown, and on return the artifact's page says that it is gone.
  await page.getByRole("heading", { name: "Access tokens", exact: true }).waitFor();
  await page.goBack();
  await settled(page, "the missing page", page.waitForFunction(() => document.querySelector('[data-view="artifact"]').dataset.state === "not-found"));
});

await check("an artifact's content is opened only from the artifact's own address: a grant answered under another address or an account page is not posted, and its failure not reported there", async (page) => {
  const other = artifactAddress(BETA_ID);
  const opening = (id) => page.evaluate((hash) => { location.hash = hash; }, artifactAddress(id) + "?open");
  const outcomes = [];
  // The grant of an internal artifact, answered in the task that names another artifact.
  await hold(page, "CreateGrant");
  await opening(ALPHA_ID);
  await held(page);
  await releaseAt(page, other);
  await artifactShown(page, BETA_NAME);
  outcomes.push("grant answered under another artifact's address: " + JSON.stringify(await departures(page)));
  // Its failure.
  await holdFailure(page, "CreateGrant");
  await opening(ALPHA_ID);
  await held(page);
  await releaseAt(page, other);
  await artifactShown(page, BETA_NAME);
  outcomes.push(...await renderedUnder(page, other, (record) => record.pageNotice !== null && record.pageNotice.startsWith("Open failed"), `the failed opening of ${ALPHA_NAME}`));
  // The grant answered under an account page.
  await hold(page, "CreateGrant");
  await opening(ALPHA_ID);
  await held(page);
  await openAccountPage(page);
  await page.evaluate(() => window.__answers.release());
  await turnOver(page);
  outcomes.push("grant answered under an account page: " + JSON.stringify(await departures(page)) + " at " + await page.evaluate(() => location.hash));
  // A public artifact needs no grant: its page's answer would take the tab to the content.
  await hold(page, "GetArtifact");
  await opening(input.public);
  await held(page);
  await openAccountPage(page);
  await page.evaluate(() => window.__answers.release());
  await turnOver(page);
  outcomes.push("public artifact answered under an account page: " + JSON.stringify(await departures(page)) + " at " + await page.evaluate(() => location.hash));
  assert.deepEqual(outcomes, ["grant answered under another artifact's address: []", "grant answered under an account page: [] at #account/tokens",
    "public artifact answered under an account page: [] at #account/tokens"]);
});

await check("a manifest answered for a folder that does not exist corrects the address only while the address still names that folder: not an account page's, not another folder's", async (page) => {
  const folders = artifactAddress(input.folders);
  const missing = () => page.evaluate((hash) => { location.hash = hash; }, folders + "?path=missing");
  const outcomes = [];
  await hold(page, "GetManifest");
  await missing();
  await held(page);
  await openAccountPage(page);
  await page.evaluate(() => window.__answers.release());
  await turnOver(page);
  outcomes.push("under an account page: " + await page.evaluate(() => location.hash));
  await hold(page, "GetManifest");
  await missing();
  await held(page);
  await releaseAt(page, folders + "?path=docs");
  await settled(page, "hashchange", page.waitForFunction(() => window.__answers.records.some((record) => record.hashchange !== undefined)));
  outcomes.push("after the address went to another folder: " + await page.evaluate(() => location.hash));
  assert.deepEqual(outcomes, ["under an account page: #account/tokens", "after the address went to another folder: " + folders + "?path=docs"]);
  // The folder that was asked for is shown; and under its own address a folder that does not exist is corrected as before.
  await page.getByRole("table", { name: "Content manifest" }).getByText("guide.md", { exact: true }).waitFor();
  await missing();
  await settled(page, "the corrected address", page.waitForFunction((hash) => location.hash === hash, folders));
});

await check("an answer released in the task that respells the address of its own route is rendered at once, and the list is not requested again", async (page) => {
  const before = async (rendered, hash) => {
    await settled(page, "hashchange", page.waitForFunction((wanted) => window.__answers.records.some((record) => record.hashchange === wanted), hash));
    const seen = await records(page);
    const at = seen.findIndex(rendered);
    assert.ok(at !== -1 && at < seen.findIndex((record) => record.hashchange === hash), `the answer was rendered before hashchange: ${JSON.stringify(seen.map((record) => record.hashchange ?? record.address))}`);
  };
  await hold(page, "ListArtifacts");
  await apply(page, "mode:catalogue alpha");
  await held(page);
  const requests = await sent(page, "ListArtifacts");
  const respelled = await page.evaluate(() => location.hash) + "&again=1";
  await releaseAt(page, respelled);
  await listed(page, ALPHA);
  await before((record) => record.address === respelled && record.names.length === ALPHA.length, respelled);
  assert.equal(await sent(page, "ListArtifacts"), requests, "the list was not requested again");
  await hold(page, "GetArtifact");
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(ALPHA_ID));
  await held(page);
  await releaseAt(page, artifactAddress(ALPHA_ID) + "?again=1");
  await artifactShown(page, ALPHA_NAME);
  await before((record) => record.address === artifactAddress(ALPHA_ID) + "?again=1" && record.artifact === ALPHA_NAME, artifactAddress(ALPHA_ID) + "?again=1");
});

await check("the list that follows a delete on an artifact's page loads, also when its expression was spelled otherwise than the dashboard writes it", async (page) => {
  // `expired:false` repeats a default: the dashboard writes this expression as `mode:catalogue doomed`, and so the
  // address of the list after the delete, which no navigation handles.
  await page.evaluate((hash) => { location.hash = hash; }, artifactAddress(input.doomed) + "?query=" + encodeURIComponent("expired:false doomed"));
  await artifactShown(page, "address doomed");
  await confirmDelete(page);
  await idleList(page, "artifacts");
  assert.equal(await page.evaluate(() => location.hash), "#/artifacts?query=mode%3Acatalogue+doomed");
  assert.equal(await statusText(page), "No matches");
});

await check("an answer that arrives while an account page is open is there on return, in the Search view as in the Artifacts view", async (page) => {
  const variants = [["search", "mode:catalogue alpha", "ListArtifacts", `All ${ALPHA.length} artifacts loaded`],
    ["search", "mode:lexical alpha", "Search", `${ALPHA.length} hits · lexical`],
    ["artifacts", "mode:catalogue alpha", "ListArtifacts", `All ${ALPHA.length} artifacts loaded`]];
  const onReturn = [];
  for (const [view, expression, command] of variants) {
    await enter(page, view);
    await hold(page, command);
    await apply(page, expression);
    await held(page);
    const requests = await sent(page, command);
    await openAccountPage(page);
    await page.evaluate(() => window.__answers.release());
    await page.goBack();
    await idleList(page, view);
    onReturn.push(`#/${view} ${expression}: ${await statusText(page)}, ${(await names(page)).length} artifacts, ${await sent(page, command) - requests} further requests`);
  }
  // The answer that arrived under the account page is the one shown: nothing was requested again.
  assert.deepEqual(onReturn, variants.map(([view, expression, _command, status]) => `#/${view} ${expression}: ${status}, ${ALPHA.length} artifacts, 0 further requests`));
});

await scenario("a defaulted hybrid that the server refuses is run again lexically only for the list still shown, and the answer of that lexical request is not rendered under another address", true, async (page) => {
  const refused = "Hybrid search is not available on this server: semantic retrieval is not configured; showing lexical results";
  const outcomes = [];
  // Under its own address the refusal is followed by the lexical request, whose answer is shown with the notice.
  await hold(page, "Search");
  await apply(page, "alpha");
  await held(page);
  let searches = await sent(page, "Search");
  await page.evaluate(() => window.__answers.release());
  await listed(page, ALPHA);
  outcomes.push(`under its own address: ${await statusText(page)}, ${await page.locator("#list-notice-text").textContent()}, ${await sent(page, "Search") - searches} lexical requests`);
  // Released in the task that names another expression, the refusal is followed by nothing.
  await hold(page, "Search");
  await apply(page, "beta");
  await held(page);
  searches = await sent(page, "Search");
  const paged = address("artifacts", PAGED);
  await releaseAt(page, paged);
  await settled(page, "the other list", page.waitForFunction((count) => document.querySelectorAll("#artifact-list > tr").length === count && / loaded/.test(document.querySelector("#list-status").textContent), PAGE));
  outcomes.push(`the refusal released under another address: ${await sent(page, "Search") - searches} lexical requests`,
    ...await renderedUnder(page, paged, (record) => record.notice !== null || record.names.some((name) => BETA.includes(name)), "the refusal or the lexical answer of beta"));
  // The lexical request that was made under its own address, answered in the task that names another expression: the
  // refusal is let through while the request that follows it is held.
  await hold(page, "Search");
  await apply(page, "alpha");
  await held(page);
  await page.evaluate(() => { const refusal = window.__answers.release; window.__answers.hold = "Search"; window.__answers.release = null; refusal(); });
  await held(page);
  const other = address("artifacts", OTHER);
  await releaseAt(page, other);
  await listed(page, BETA);
  outcomes.push(...await renderedUnder(page, other, (record) => record.notice !== null || record.names.some((name) => ALPHA.includes(name)), "the lexical answer of alpha"));
  assert.deepEqual(outcomes, [`under its own address: ${ALPHA.length} hits · lexical, ${refused}, 1 lexical requests`, "the refusal released under another address: 0 lexical requests"]);
});

await browser.close();
process.stdout.write(JSON.stringify(results));
process.exitCode = results.some((result) => !result.ok) ? 1 : 0;
