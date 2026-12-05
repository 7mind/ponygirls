// The Search view of the dashboard (results as cards) and its List / Cards switch over the real API, an owned database
// and a controlled embedding endpoint. Runnable alone: `node search-cards.mjs < payload.json` (payload from
// test_browser_search.py). Requests are observed, held or released in the page (test-only); credentials arrive over
// stdin and never appear in the output.
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import path from "node:path";

let raw = "";
for await (const chunk of process.stdin) raw += chunk;
const input = JSON.parse(raw);
const { chromium } = createRequire(path.join(input.core, "package.json"))("playwright-core");
const browser = await chromium.launch({ executablePath: input.browser, args: ["--no-sandbox", "--no-proxy-server"] });
// The list's page of catalogue rows and of ranked hits (app.js PAGE_LIMIT).
const PAGE = 25;
// Published fixture artifacts: every one is named "hayneedle" and tagged "cardfix".
const PUBLISHED = input.records + 1;
const LISTED = "sort:name direction:asc tag:cardfix";
const IDLE_HEADING = "Search artifacts by words, meaning and attributes";
const WAITS = "Press Search to run retrieval. No model query has been sent.";
const EVIDENCE_LABELS = { Name: "Name", ManifestPath: "Manifest path", Tag: "Tag", Hostname: "Hostname", ProjectPath: "Project path" };
const results = [];

const check = async (name, run) => {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  let embeddedSearches = 0;
  const pages = [];
  try {
    const problems = [];
    context.on("page", (page) => {
      pages.push(page);
      page.on("pageerror", (error) => problems.push("pageerror: " + error.message));
      page.on("dialog", (dialog) => { problems.push("native dialog: " + dialog.type()); dialog.dismiss().catch(() => {}); });
    });
    // Every list and search request the page sends, with its answer; one named request can be held until released, and
    // the evidence of the first hit of the next search answer can be replaced.
    await context.addInitScript(() => {
      window.__cards = { sent: [], answers: [], hold: null, release: null, evidence: null, statuses: [] };
      const original = window.fetch.bind(window);
      window.fetch = (url, options) => {
        let command = null;
        try { command = JSON.parse(options?.body || "null")?.command ?? null; } catch (_) { command = null; }
        const read = command?.Search ? { kind: "Search", ...command.Search.query } : command?.ListArtifacts ? { kind: "ListArtifacts", ...command.ListArtifacts.query } : null;
        if (read === null) return original(url, options);
        window.__cards.sent.push(read);
        const response = original(url, options).then(async (answer) => {
          const body = await answer.clone().json();
          window.__cards.answers.push({ kind: read.kind, body });
          if (read.kind !== "Search" || window.__cards.evidence === null) return answer;
          body.result.SearchResults.page.hits[0].evidence = window.__cards.evidence;
          window.__cards.evidence = null;
          return new Response(JSON.stringify(body), { status: answer.status, headers: { "Content-Type": "application/json" } });
        });
        if (window.__cards.hold !== read.kind) return response;
        window.__cards.hold = null;
        return response.then((answer) => new Promise((resolve) => { window.__cards.release = () => resolve(answer); }));
      };
    });
    const page = await context.newPage();
    await page.goto(input.base + "/", { waitUntil: "domcontentloaded" });
    await page.locator("[data-account-login] input[name=login]").fill(input.login);
    await page.locator("[data-account-login] input[name=password]").fill(input.loginPassword);
    await page.locator("[data-account-login] button[type=submit]").click();
    await page.getByRole("button", { name: input.userId }).waitFor();
    await settled(page, "the catalogue of the first view", page.waitForFunction(() => / loaded|No matches/.test(document.querySelector("#list-status").textContent)));
    await run(page, context);
    assert.deepEqual(problems, []);
    results.push({ name, ok: true });
  } catch (error) {
    results.push({ name, ok: false, error: error.message.split("\n").slice(0, 8).join(" ") });
  } finally {
    for (const page of pages) {
      embeddedSearches += await page.evaluate(() => window.__cards.sent.filter((read) => read.kind === "Search" && read.mode !== "Lexical").length).catch(() => 0);
    }
    results.at(-1).embeddedSearches = embeddedSearches;
    await context.close();
  }
};
// Waits name what they waited for and what the page showed instead.
const settled = async (page, what, wait) => {
  try { await wait; }
  catch (error) {
    const shown = await page.evaluate(() => ({ hash: location.hash, status: document.querySelector("#list-status").textContent,
      cards: document.querySelectorAll("#result-cards > li").length, rows: document.querySelectorAll("#catalogue-table tbody > tr[data-artifact-id]").length,
      notice: document.querySelector("#list-notice").hidden ? null : document.querySelector("#list-notice-text").textContent }));
    throw new Error(`${what}: page shows ${JSON.stringify(shown)}: ${error.message.split("\n")[0]}`);
  }
};
const query = (page) => page.getByRole("combobox", { name: "Search artifacts" });
const cards = (page) => page.locator("#result-cards > li");
const rows = (page) => page.locator("#catalogue-table tbody > tr[data-artifact-id]");
const nav = (page, label) => page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name: label, exact: true });
const presentation = (page, label) => page.getByRole("group", { name: "Presentation" }).getByRole("link", { name: label, exact: true });
const sent = (page) => page.evaluate(() => window.__cards.sent);
const searches = async (page) => (await sent(page)).filter((read) => read.kind === "Search");
const lastPage = (page, kind) => page.evaluate((wanted) => {
  const answer = window.__cards.answers.filter((entry) => entry.kind === wanted).at(-1).body.result;
  return (wanted === "Search" ? answer.SearchResults : answer.Catalogue).page;
}, kind);
const statusText = (page) => page.locator("#list-status").textContent();
const noticeText = async (page) => await page.locator("#list-notice").isVisible() ? page.locator("#list-notice-text").textContent() : null;
const summaryText = async (page) => await page.locator("#result-summary").isVisible() ? page.locator("#result-summary").textContent() : null;
// The view and the applied expression the address names.
const onRoute = (page, view, expression) => settled(page, `route #/${view} with ${JSON.stringify(expression)}`, page.waitForFunction(([wantedView, wanted]) =>
  location.hash.split("?")[0] === "#/" + wantedView && (new URLSearchParams(location.hash.split("?")[1] ?? "").get("query") ?? "") === wanted, [view, expression]));
const searchView = (page) => page.locator('[data-view="search"]').waitFor({ state: "visible" });
const cardCount = (page, count) => settled(page, `${count} cards`, page.waitForFunction((wanted) =>
  document.querySelectorAll("#result-cards > li").length === wanted && document.querySelector("#result-cards").getAttribute("aria-busy") === "false", count));
const statusIs = (page, pattern) => settled(page, `status ${pattern}`, page.waitForFunction((source) => new RegExp(source).test(document.querySelector("#list-status").textContent), pattern.source));
const noticeIs = (page, text) => settled(page, `notice ${JSON.stringify(text)}`, page.waitForFunction((wanted) =>
  !document.querySelector("#list-notice").hidden && document.querySelector("#list-notice-text").textContent === wanted, text));
const openSearch = async (page) => { await nav(page, "Search").click(); await searchView(page); };
// Applies an expression that is already in its applied spelling, in the view that is shown.
const apply = async (page, view, expression) => {
  await query(page).fill(expression);
  await query(page).press("Enter");
  await onRoute(page, view, expression);
};
const toEnd = (page) => page.evaluate(() => window.scrollTo(0, document.scrollingElement.scrollHeight));
const shownCards = (page) => cards(page).evaluateAll((nodes) => nodes.map((node) => ({
  id: node.dataset.artifactId,
  title: node.querySelector(".result-card-title").textContent,
  score: node.querySelector(".result-card-score")?.textContent ?? null,
  evidence: [...node.querySelectorAll(".result-card-evidence")].map((line) => [...line.children].map((part) => part.textContent)),
})));
const evidenceLine = (entry) => entry.field === "Name" ? "Name" : EVIDENCE_LABELS[entry.field] + ": " + (entry.field === "ManifestPath" ? entry.path : entry.text);

if (input.stage === "provider") {
  await check("navigation and idle state: the empty query in Search requests nothing; examples and typing only edit the draft", async (page) => {
    assert.deepEqual(await page.getByRole("navigation", { name: "Main navigation" }).getByRole("link").allTextContents(), ["Artifacts", "Search", "Upload", "CLI"]);
    const before = (await sent(page)).length;
    await openSearch(page);
    await page.getByRole("heading", { name: IDLE_HEADING, exact: true }).waitFor();
    assert.equal(await page.evaluate(() => location.hash), "#/search");
    assert.equal(await page.getByRole("navigation", { name: "Main navigation" }).locator('[aria-current="page"]').textContent(), "Search");
    assert.deepEqual(await page.getByRole("group", { name: "Presentation" }).getByRole("link").allTextContents(), ["List", "Cards"]);
    assert.equal(await page.getByRole("group", { name: "Presentation" }).locator('[aria-current="true"]').textContent(), "Cards");
    assert.equal(await statusText(page), "");
    assert.equal(await noticeText(page), null);
    assert.equal(await page.locator("#catalogue-table").isHidden(), true, "no table in the Search view");
    assert.equal(await cards(page).count(), 0);
    // The query bar of the list: field inserters with mode:, clear control and "Query syntax".
    assert.deepEqual(await page.locator("[data-insert-field]").allTextContents(), ["tag:", "hostname:", "project:", "state:", "sort:", "mode:"]);
    await page.getByRole("button", { name: "mode:", exact: true }).click();
    assert.equal(await query(page).inputValue(), "mode:");
    await page.getByRole("option", { name: /^hybrid/ }).waitFor();
    await page.getByRole("button", { name: "Clear search query and focus search" }).click();
    assert.equal(await query(page).inputValue(), "");
    await page.getByRole("button", { name: "Query syntax", exact: true }).first().click();
    await page.getByRole("dialog", { name: "Query syntax" }).getByRole("button", { name: "Close", exact: true }).last().click();
    // An example replaces the draft and focuses the field.
    const example = 'kind:dir hostname:build-host "release notes"';
    await query(page).fill("unsent draft");
    await page.getByRole("button", { name: example, exact: true }).click();
    assert.equal(await query(page).inputValue(), example);
    assert.equal(await page.evaluate(() => document.activeElement.id), "filter-text");
    await page.getByText("Draft changed — press Enter to apply").waitFor();
    // A draft that does not parse is diagnosed as in the list; typing changes neither the address nor what is requested.
    await query(page).fill("tag:");
    assert.equal(await page.locator("#query-diagnostic").textContent(), "Expected a value immediately after the colon.");
    await query(page).fill("");
    await query(page).pressSequentially("tag:cardfix hayneedle");
    assert.equal(await page.locator("#query-diagnostic").isHidden(), true);
    assert.equal(await page.evaluate(() => location.hash), "#/search", "a draft does not change the address");
    assert.equal((await sent(page)).length, before, "entering the idle view, an example and typing send no list or search request");
    // The address alone: after a reload, when the session and the capabilities are known, nothing is requested either.
    await page.reload({ waitUntil: "domcontentloaded" });
    await page.getByRole("heading", { name: IDLE_HEADING, exact: true }).waitFor();
    await page.waitForFunction(() => document.querySelector("#path-mode-warning").dataset.hosting === "path");
    assert.deepEqual(await sent(page), [], "a reload of the idle Search view sends no list or search request");
    assert.equal(await query(page).inputValue(), "");
  });

  await check("a query without search text pages as cards in the order it asks for, with the list's end marker", async (page) => {
    await openSearch(page);
    const before = (await sent(page)).length;
    await apply(page, "search", LISTED);
    await cardCount(page, PAGE);
    assert.equal(await statusText(page), `${PAGE} loaded · more available`);
    assert.equal(await summaryText(page), "Sorted by Name ↑");
    assert.equal(await page.locator("#catalogue-table").isHidden(), true);
    await cards(page).first().locator("a[data-action=details]").focus();
    const focused = await page.evaluate(() => document.activeElement.dataset.artifactId);
    await toEnd(page);
    await cardCount(page, PUBLISHED);
    assert.equal(await page.evaluate(() => document.activeElement.dataset.artifactId), focused, "appending cards keeps keyboard focus");
    assert.equal(await statusText(page), `All ${PUBLISHED} artifacts loaded`);
    await page.getByText(`End of list · ${PUBLISHED} artifacts`, { exact: true }).waitFor();
    const reads = (await sent(page)).slice(before);
    assert.deepEqual(reads.map((read) => [read.kind, read.limit, read.sort, read.direction, read.cursor == null]),
      [["ListArtifacts", PAGE, "Name", "Asc", true], ["ListArtifacts", PAGE, "Name", "Asc", false]], "two catalogue pages of the list's size, no search");
    const shown = await shownCards(page);
    assert.equal(new Set(shown.map((card) => card.id)).size, PUBLISHED, "no duplicates");
    const expected = (await page.evaluate(() => window.__cards.answers.slice(-2).flatMap((answer) => answer.body.result.Catalogue.page.artifacts.map((artifact) => artifact.name))));
    assert.deepEqual(shown.map((card) => card.title), expected, "cards in the order of the catalogue pages");
    const numbered = shown.map((card) => card.title).filter((title) => title.startsWith("cardfix-"));
    assert.deepEqual(numbered, [...numbered].sort(), "name ascending");
    assert.equal(shown.every((card) => card.score === null && card.evidence.length === 0), true, "a catalogue card has neither score nor evidence");
    // One card in full: kind, name, access, ID, files and size, creator, creation and expiry, every tag, provenance, actions.
    const card = cards(page).filter({ has: page.getByRole("link", { name: input.showcase.name, exact: true }) });
    assert.equal(await card.count(), 1);
    assert.equal(await page.locator("#result-cards img, #result-cards script").count(), 0, "a name is text, never markup");
    assert.equal(await card.locator(".kind").getAttribute("title"), "Directory");
    assert.equal(await card.locator(".result-card-head .chip").textContent(), "External");
    const id = await card.getAttribute("data-artifact-id");
    const facts = await card.locator(".result-card-facts > span").allTextContents();
    assert.equal(facts.length, 4);
    assert.equal(facts[0], id);
    assert.match(facts[1], new RegExp(`^${input.showcase.files} files · \\d+ B$`));
    assert.match(facts[2], new RegExp(`^created \\w{3} \\d{1,2} by ${input.userId}$`));
    assert.equal(facts[3], `expires in ${input.showcase.expiresInDays} days`, "a time in words");
    const expiresAt = await page.evaluate((wanted) => window.__cards.answers.flatMap((answer) => answer.kind === "ListArtifacts" ? answer.body.result.Catalogue.page.artifacts : [])
      .find((artifact) => artifact.artifactId === wanted).expiresAt, id);
    assert.equal(await card.locator(".result-card-facts > span").nth(3).getAttribute("title"), new Date(expiresAt).toISOString(), "the title holds this artifact's exact expiry");
    assert.match(await card.locator(".result-card-facts > span").nth(2).getAttribute("title"), /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?Z$/, "the exact creation time is in the title");
    assert.deepEqual(await card.locator(".tag-list .chip").allTextContents(), input.showcase.tags);
    assert.equal(await card.locator(".result-card-provenance").textContent(), `${input.showcase.hostname} · ${input.showcase.projectPath}`);
    assert.equal(await card.getByRole("link", { name: "Open (opens in a new tab)", exact: true }).getAttribute("target"), "_blank");
    await page.evaluate(() => Object.defineProperty(navigator, "clipboard", { configurable: true, value: { writeText: async (text) => { window.__copied = text; } } }));
    await card.getByRole("button", { name: "Copy link" }).click();
    await page.getByText("Content link copied").waitFor();
    assert.match(await page.evaluate(() => window.__copied), new RegExp(`^http://${id}\\.`), "the content link");
    assert.equal(await page.evaluate(() => window.__copied), await card.getByRole("link", { name: "Open (opens in a new tab)", exact: true }).getAttribute("href"), "the link Open leads to, as in the list");
    // A card without tags and provenance shows neither line.
    const plain = cards(page).filter({ has: page.getByRole("link", { name: "cardfix-00 hayneedle", exact: true }) });
    assert.deepEqual(await plain.locator(".tag-list .chip").allTextContents(), ["cardfix"]);
    assert.equal(await plain.locator(".result-card-provenance").count(), 0);
    assert.equal(await plain.locator(".result-card-facts > span").nth(3).textContent(), "never expires");
    // The mark and the words of an expired artifact, which only expired:true lists.
    await apply(page, "search", "expired:true tag:cardfix-expired");
    await cardCount(page, 1);
    assert.equal(await cards(page).locator(".result-card-title").textContent(), "cardfix-expired");
    assert.equal(await cards(page).locator(".status").textContent(), "Expired");
    assert.match(await cards(page).locator(".result-card-facts > span").nth(3).textContent(), /^expired \d+ minutes? ago$/);
    // The marks of an unfinished upload.
    await apply(page, "search", "state:uploading");
    await cardCount(page, 1);
    assert.equal(await cards(page).locator(".result-card-title").textContent(), "cardfix-unfinished");
    assert.equal(await cards(page).locator(".status").textContent(), "Uploading");
    assert.equal(await cards(page).getByRole("link", { name: "Open (opens in a new tab)", exact: true }).getAttribute("aria-disabled"), "true");
    assert.equal(await cards(page).getByRole("button", { name: "Copy link" }).isDisabled(), true);
  });

  await check("an order the table has no column for (sort:kind) lists in both views", async (page) => {
    const ordered = "sort:kind tag:cardfix";
    await apply(page, "artifacts", ordered);
    await statusIs(page, new RegExp(`^${PAGE} loaded · more available$`));
    assert.equal(await page.locator("#sort-summary").textContent(), "Sorted by Kind ↓");
    const listed = (await lastPage(page, "ListArtifacts")).artifacts.map((artifact) => artifact.artifactId);
    assert.deepEqual(await rows(page).evaluateAll((nodes) => nodes.map((node) => node.dataset.artifactId)), listed);
    await presentation(page, "Cards").click();
    await onRoute(page, "search", ordered);
    await cardCount(page, PAGE);
    assert.equal(await summaryText(page), "Sorted by Kind ↓");
    assert.deepEqual((await shownCards(page)).map((card) => card.id), (await lastPage(page, "ListArtifacts")).artifacts.map((artifact) => artifact.artifactId));
    assert.deepEqual((await sent(page)).slice(-2).map((read) => [read.kind, read.sort, read.direction, read.limit]), [["ListArtifacts", "Kind", "Desc", PAGE], ["ListArtifacts", "Kind", "Desc", PAGE]]);
  });

  await check("a ranked query asks for the server's maximum and shows every hit with every evidence line; the list keeps its 25", async (page) => {
    await openSearch(page);
    await apply(page, "search", "hayneedle");
    await cardCount(page, PUBLISHED);
    assert.ok(PUBLISHED > PAGE && PUBLISHED < input.maxListLimit);
    let read = (await searches(page)).at(-1);
    assert.deepEqual([read.mode, read.limit, read.cursor], ["Hybrid", input.maxListLimit, null], "one page of the server's maximum");
    let answer = await lastPage(page, "Search");
    assert.equal(answer.hits.length, PUBLISHED);
    assert.equal(await statusText(page), `${PUBLISHED} hits · hybrid`);
    assert.equal(await summaryText(page), `Mode hybrid (default) · ${answer.total} artifacts in the candidate window of ${answer.rankingLimit}`);
    assert.equal(await page.locator("#result-summary strong").textContent(), "hybrid");
    await page.getByText(`End of results · ${PUBLISHED} hits`, { exact: true }).waitFor();
    assert.equal(await noticeText(page), null);
    let shown = await shownCards(page);
    assert.deepEqual(shown.map((card) => card.id), answer.hits.map((hit) => hit.artifact.artifactId), "cards in relevance order");
    assert.deepEqual(shown.map((card) => card.score), answer.hits.map((hit) => "score " + hit.score.toFixed(4)));
    assert.deepEqual(shown.map((card) => card.evidence), answer.hits.map((hit) => hit.evidence.map((entry) => ["Matched", evidenceLine(entry)])), "one line per matched field");
    assert.equal(await page.locator("#result-cards img, #result-cards script").count(), 0, "evidence and names are text, never markup");
    assert.equal(await cards(page).first().locator(".result-card-evidence .chip").textContent(), "Matched");
    // Typing over shown results sends nothing and keeps them.
    const typed = (await sent(page)).length;
    await query(page).pressSequentially(" tag:cardfix more words");
    await page.getByText("Draft changed — press Enter to apply").waitFor();
    assert.equal((await sent(page)).length, typed, "typing sends no request");
    assert.equal(await cards(page).count(), PUBLISHED);
    assert.equal(await statusText(page), `${PUBLISHED} hits · hybrid`);
    // This server reports one evidence entry per hit; the wire allows several. An answer rewritten in the page shows each
    // on its own line: a name match without its text (the title is that text), every other field with its text or path.
    await page.evaluate(() => { window.__cards.evidence = [
      { field: "Name", path: null, text: "the name as the snapshot has it", score: 0.9 },
      { field: "Tag", path: null, text: "<b>release</b>", score: 0.8 },
      { field: "Hostname", path: null, text: "build-host", score: 0.7 },
      { field: "ProjectPath", path: null, text: "/work/project", score: 0.6 },
      { field: "ManifestPath", path: "reports/2026-q3/numbers.csv", text: "reports/2026-q3/numbers.csv", score: 0.5 }]; });
    await page.getByRole("button", { name: "Refresh", exact: true }).click();
    await settled(page, "five evidence lines", page.waitForFunction(() => document.querySelectorAll("#result-cards > li:first-child .result-card-evidence").length === 5));
    assert.deepEqual((await shownCards(page))[0].evidence, [["Matched", "Name"], ["Matched", "Tag: <b>release</b>"], ["Matched", "Hostname: build-host"],
      ["Matched", "Project path: /work/project"], ["Matched", "Manifest path: reports/2026-q3/numbers.csv"]]);
    assert.equal(await page.locator("#result-cards b").count(), 0, "evidence text is text, never markup");
    // A chosen mode, and the summary of exact matches in the plural and the singular.
    await apply(page, "search", "mode:lexical hayneedle");
    await cardCount(page, PUBLISHED);
    assert.equal(await summaryText(page), `Mode lexical (chosen) · ${PUBLISHED} exact matches`);
    answer = await lastPage(page, "Search");
    assert.deepEqual((await shownCards(page)).map((card) => card.evidence), answer.hits.map((hit) => hit.evidence.map((entry) => ["Matched", evidenceLine(entry)])));
    await apply(page, "search", "mode:lexical showcase");
    await cardCount(page, 1);
    assert.equal(await statusText(page), "1 hits · lexical");
    assert.equal(await summaryText(page), "Mode lexical (chosen) · 1 exact match");
    await apply(page, "search", "mode:lexical hayneedle");
    await cardCount(page, PUBLISHED);
    // The switch leads to the list, which runs the expression it was given and keeps its page of 25.
    const count = (await searches(page)).length;
    await presentation(page, "List").click();
    await onRoute(page, "artifacts", "mode:lexical hayneedle");
    await statusIs(page, new RegExp(`^${PAGE} hits · lexical$`));
    assert.equal(await rows(page).count(), PAGE);
    assert.equal(await page.locator("#result-cards").isHidden(), true, "no cards in the Artifacts view");
    assert.equal(await page.locator("#result-summary").isHidden(), true);
    assert.equal(await query(page).inputValue(), "mode:lexical hayneedle");
    read = (await searches(page)).at(-1);
    assert.equal((await searches(page)).length, count + 1);
    assert.deepEqual([read.mode, read.limit], ["Lexical", PAGE]);
    assert.match(await page.locator("#sort-summary").textContent(), new RegExp(`one page, up to ${PAGE} hits$`));
  });

  await check("a ranked query that arrives by an address waits for Search in both views; the switch carries a run and nothing else", async (page, context) => {
    await page.goto(input.base + "/#/search?query=hayneedle", { waitUntil: "domcontentloaded" });
    await page.reload({ waitUntil: "domcontentloaded" });
    await searchView(page);
    await noticeIs(page, WAITS);
    assert.equal(await statusText(page), "Not searched");
    assert.equal(await query(page).inputValue(), "hayneedle");
    assert.equal(await cards(page).count(), 0);
    assert.equal(await page.getByRole("heading", { name: IDLE_HEADING, exact: true }).isVisible(), false, "an applied expression is not the idle state");
    // Applied but not run: the switch carries no submission, so the list waits as well.
    await presentation(page, "List").click();
    await onRoute(page, "artifacts", "hayneedle");
    await noticeIs(page, WAITS);
    assert.equal(await rows(page).count(), 0);
    assert.deepEqual(await sent(page), [], "an address and the switch from a view that has not run send nothing");
    // Run in the list: the cards run it without another Search, with their own limit.
    await page.getByRole("button", { name: "Search", exact: true }).click();
    await statusIs(page, new RegExp(`^${PAGE} hits · hybrid$`));
    await presentation(page, "Cards").click();
    await onRoute(page, "search", "hayneedle");
    await cardCount(page, PUBLISHED);
    assert.deepEqual((await searches(page)).map((read) => [read.mode, read.limit]), [["Hybrid", PAGE], ["Hybrid", input.maxListLimit]]);
    // And back: run in the cards, the list runs it again.
    await presentation(page, "List").click();
    await onRoute(page, "artifacts", "hayneedle");
    await statusIs(page, new RegExp(`^${PAGE} hits · hybrid$`));
    assert.deepEqual((await searches(page)).map((read) => read.limit), [PAGE, input.maxListLimit, PAGE]);
    // History returns to what each view showed, without a request.
    await page.goBack();
    await onRoute(page, "search", "hayneedle");
    await cardCount(page, PUBLISHED);
    assert.equal(await statusText(page), `${PUBLISHED} hits · hybrid`);
    await page.goBack();
    await onRoute(page, "artifacts", "hayneedle");
    await statusIs(page, new RegExp(`^${PAGE} hits · hybrid$`));
    assert.equal(await rows(page).count(), PAGE);
    assert.equal((await searches(page)).length, 3, "history navigation sends no search");
    // The switch's link opened in a new tab is an address: it waits.
    const href = await presentation(page, "Cards").getAttribute("href");
    assert.equal(href, "#/search?query=hayneedle");
    const tab = await context.newPage();
    await tab.goto(input.base + "/" + href, { waitUntil: "domcontentloaded" });
    await searchView(tab);
    await noticeIs(tab, WAITS);
    assert.deepEqual(await sent(tab), []);
  });

  await check("Back from an artifact restores the cards, scroll and focus; an artifact page opened from a card belongs to Search", async (page) => {
    await openSearch(page);
    await apply(page, "search", LISTED);
    await cardCount(page, PAGE);
    await toEnd(page);
    await cardCount(page, PUBLISHED);
    await page.evaluate(() => window.scrollTo(0, 900));
    const before = await page.evaluate(() => scrollY);
    assert.ok(before > 300, "the cards scrolled");
    const target = await page.evaluate(() => [...document.querySelectorAll("#result-cards > li")].find((card) => card.getBoundingClientRect().top > 200).dataset.artifactId);
    const reads = (await sent(page)).length;
    const open = async () => {
      await page.locator(`#result-cards a[data-action=details][data-artifact-id="${target}"]`).click();
      await settled(page, "artifact page", page.waitForFunction((id) => document.querySelector("#detail-list").textContent.includes(id), target));
    };
    const restored = async (label) => {
      await searchView(page);
      await onRoute(page, "search", LISTED);
      await cardCount(page, PUBLISHED);
      assert.ok(Math.abs(await page.evaluate(() => scrollY) - before) <= 2, `scroll position restored ${label}`);
      assert.equal(await page.evaluate(() => document.activeElement.dataset.artifactId), target, `focus returns to the originating card ${label}`);
      assert.equal((await sent(page)).length, reads, `the cards are not requested again ${label}`);
    };
    await open();
    assert.equal(await page.getByRole("navigation", { name: "Main navigation" }).locator('[aria-current="page"]').textContent(), "Search");
    assert.equal(await page.locator("#detail-back-button").textContent(), "Search");
    assert.equal(await page.locator("#detail-back-button").getAttribute("aria-label"), "Back to search");
    await page.goBack();
    await restored("after browser Back");
    await open();
    await page.locator("#detail-viewbar").getByRole("link", { name: "Back to search", exact: true }).click();
    await restored("after the page's back control");
    // Ranked cards come back without another search.
    await apply(page, "search", "hayneedle");
    await cardCount(page, PUBLISHED);
    const ranked = (await searches(page)).length;
    const first = await cards(page).first().getAttribute("data-artifact-id");
    await cards(page).first().locator("a[data-action=details]").click();
    await settled(page, "artifact page of a hit", page.waitForFunction((id) => document.querySelector("#detail-list").textContent.includes(id), first));
    await page.goBack();
    await cardCount(page, PUBLISHED);
    assert.equal(await statusText(page), `${PUBLISHED} hits · hybrid`);
    assert.equal(await page.evaluate(() => document.activeElement.dataset.artifactId), first);
    assert.equal((await searches(page)).length, ranked, "Back to ranked cards sends no search");
  });

  await check("the answer of a superseded request never renders", async (page) => {
    await openSearch(page);
    const hold = (kind) => page.evaluate((wanted) => { window.__cards.hold = wanted; window.__cards.release = null; }, kind);
    const held = () => settled(page, "held request", page.waitForFunction(() => window.__cards.release !== null));
    await page.evaluate(() => new MutationObserver(() => window.__cards.statuses.push(document.querySelector("#list-status").textContent))
      .observe(document.querySelector("#list-status"), { childList: true, characterData: true, subtree: true }));
    // A catalogue page that arrives after another expression was applied adds no card to it.
    await hold("ListArtifacts");
    await apply(page, "search", LISTED);
    await held();
    assert.equal(await statusText(page), "Loading artifacts…");
    await apply(page, "search", "state:uploading");
    await page.evaluate(() => window.__cards.release());
    await cardCount(page, 1);
    assert.deepEqual((await shownCards(page)).map((card) => card.title), ["cardfix-unfinished"]);
    assert.equal(await statusText(page), "All 1 artifacts loaded");
    // Ranked hits that arrive after another search was applied are never shown.
    await hold("Search");
    await apply(page, "search", "hayneedle");
    await held();
    assert.equal(await statusText(page), "Searching metadata and manifest paths…");
    await apply(page, "search", "mode:lexical showcase");
    await page.evaluate(() => window.__cards.release());
    await cardCount(page, 1);
    assert.equal(await statusText(page), "1 hits · lexical");
    assert.deepEqual(await page.evaluate(() => window.__cards.statuses.filter((text) => / (loaded|hits) · (more|hybrid)/.test(text))), [], "neither superseded answer was shown");
    // Superseded by the switch: the list shows its own page, not the answer the cards were waiting for.
    await hold("Search");
    await apply(page, "search", "mode:lexical hayneedle");
    await held();
    await presentation(page, "List").click();
    await onRoute(page, "artifacts", "mode:lexical hayneedle");
    await page.evaluate(() => window.__cards.release());
    await statusIs(page, new RegExp(`^${PAGE} hits · lexical$`));
    assert.equal(await rows(page).count(), PAGE);
    assert.equal(await cards(page).count(), 0);
    assert.deepEqual((await searches(page)).slice(-2).map((read) => read.limit), [input.maxListLimit, PAGE]);
  });

  await check("the switch carries the applied expression character for character and never a draft; each navigation entry keeps its own expression", async (page) => {
    // The list's field shows an applied expression in its serialised spelling; the cards show that same string.
    await query(page).fill("tag:cardfix access:public");
    await query(page).press("Enter");
    await statusIs(page, /^All 10 artifacts loaded$/);
    assert.equal(await query(page).inputValue(), "access:public tag:cardfix");
    await presentation(page, "Cards").click();
    await onRoute(page, "search", "access:public tag:cardfix");
    await cardCount(page, 10);
    assert.equal(await query(page).inputValue(), "access:public tag:cardfix");
    await presentation(page, "List").click();
    await onRoute(page, "artifacts", "access:public tag:cardfix");
    await statusIs(page, /^All 10 artifacts loaded$/);
    assert.equal(await query(page).inputValue(), "access:public tag:cardfix");
    // Quotes, characters an address must encode, and text beyond the Basic Multilingual Plane.
    const spelled = 'mode:catalogue tag:"a b" hostname:h&x=1 project:"/w#y %z+q?" text:"q \\"x\\" ü 🦄\\\\"';
    await query(page).fill(spelled);
    await query(page).press("Enter");
    await settled(page, "applied in the list", page.waitForFunction(() => document.querySelector("#list-status").textContent === "No matches"));
    const applied = await query(page).inputValue();
    for (const fragment of ['tag:"a b"', "hostname:h&x=1", 'project:"/w#y %z+q?"', '\\"x\\" ü 🦄\\\\']) assert.ok(applied.includes(fragment), `${fragment} in ${applied}`);
    await onRoute(page, "artifacts", applied);
    assert.equal(new URLSearchParams((await presentation(page, "Cards").getAttribute("href")).split("?")[1]).get("query"), applied);
    await query(page).fill(applied + " unapplied");
    await presentation(page, "Cards").click();
    await onRoute(page, "search", applied);
    await searchView(page);
    assert.equal(await query(page).inputValue(), applied, "the cards hold the applied expression, not the draft");
    await statusIs(page, /^No matches$/);
    assert.equal(await page.getByRole("group", { name: "Presentation" }).locator('[aria-current="true"]').textContent(), "Cards");
    await presentation(page, "List").click();
    await onRoute(page, "artifacts", applied);
    await page.locator('[data-view="catalogue"]').waitFor({ state: "visible" });
    assert.equal(await query(page).inputValue(), applied);
    assert.equal(await page.getByRole("group", { name: "Presentation" }).locator('[aria-current="true"]').textContent(), "List");
    // A ranked expression that has not run keeps its raw phrase across the switch too.
    const phrase = 'mode:lexical "two  words" OR -third';
    await page.evaluate((expression) => { location.hash = "#/artifacts?query=" + encodeURIComponent(expression); }, phrase);
    await onRoute(page, "artifacts", phrase);
    await noticeIs(page, WAITS);
    await presentation(page, "Cards").click();
    await onRoute(page, "search", phrase);
    assert.equal(await query(page).inputValue(), phrase);
    await noticeIs(page, WAITS);
    assert.deepEqual(await searches(page), []);
    // Each navigation entry returns to the expression last applied in its own view.
    await apply(page, "search", "tag:cardfix");
    await cardCount(page, PAGE);
    const reads = (await sent(page)).length;
    await nav(page, "Artifacts").click();
    await onRoute(page, "artifacts", phrase);
    await noticeIs(page, WAITS);
    assert.equal(await query(page).inputValue(), phrase);
    await nav(page, "Upload").click();
    await page.getByRole("heading", { name: "Upload", exact: true }).waitFor();
    await nav(page, "Search").click();
    await onRoute(page, "search", "tag:cardfix");
    await cardCount(page, PAGE);
    assert.equal(await query(page).inputValue(), "tag:cardfix");
    assert.equal((await sent(page)).length, reads, "returning to a view's own expression shows its cards again without a request");
  });

  await check("an expression that is not empty but compiles to the defaults is the whole catalogue in Search, never the idle state: applied, by address, after a reload and Back", async (page) => {
    const whole = "mode:catalogue";
    const listed = async (label) => {
      await searchView(page);
      await cardCount(page, PAGE);
      assert.equal(await page.getByRole("heading", { name: IDLE_HEADING, exact: true }).isVisible(), false, `not idle ${label}`);
      assert.equal(await statusText(page), `${PAGE} loaded · more available`);
      assert.equal(await summaryText(page), "Sorted by Created ↓");
      assert.equal(await query(page).inputValue(), whole, `the field holds the catalogue as an expression ${label}`);
    };
    await openSearch(page);
    await query(page).fill("sort:created_at");
    await query(page).press("Enter");
    await onRoute(page, "search", whole);
    await listed("after applying sort:created_at");
    await page.reload({ waitUntil: "domcontentloaded" });
    await listed("after a reload");
    await apply(page, "search", "state:uploading");
    await cardCount(page, 1);
    await page.goBack();
    await onRoute(page, "search", whole);
    await listed("after Back");
    // The same expressions as an address a reader wrote.
    for (const written of ["sort:created_at", "expired:false direction:desc"]) {
      await page.goto(input.base + "/#/search?query=" + encodeURIComponent(written), { waitUntil: "domcontentloaded" });
      await page.reload({ waitUntil: "domcontentloaded" });
      await listed(`at the address of ${written}`);
    }
    // The list entered by the switch shows that string too.
    await presentation(page, "List").click();
    await onRoute(page, "artifacts", whole);
    await statusIs(page, new RegExp(`^${PAGE} loaded · more available$`));
    assert.equal(await query(page).inputValue(), whole);
  });

  await check("an artifact page keeps the view it was opened from with its history entry: Back, its back control and a reload return there, and neither view's expression changes the other's", async (page, context) => {
    const X = "tag:cardfix", Y = "access:public tag:cardfix";
    const current = () => page.getByRole("navigation", { name: "Main navigation" }).locator('[aria-current="page"]').textContent();
    const remembered = async (label) => new URLSearchParams((await nav(page, label).getAttribute("href")).split("?")[1]).get("query");
    const shown = (id) => settled(page, "artifact page", page.waitForFunction((wanted) => !document.querySelector("#detail-section").hidden &&
      document.querySelector("#detail-list").textContent.includes(wanted), id));
    await apply(page, "artifacts", Y);
    await statusIs(page, /^All 10 artifacts loaded$/);
    await openSearch(page);
    await apply(page, "search", X);
    await cardCount(page, PAGE);
    // From a card, to Artifacts by its navigation entry, and Back.
    const card = await cards(page).nth(3).getAttribute("data-artifact-id");
    await page.locator(`#result-cards a[data-action=details][data-artifact-id="${card}"]`).click();
    await shown(card);
    await nav(page, "Artifacts").click();
    await onRoute(page, "artifacts", Y);
    await statusIs(page, /^All 10 artifacts loaded$/);
    const reads = (await sent(page)).length;
    await page.goBack();
    await shown(card);
    assert.equal(await current(), "Search", "Back shows the artifact page of Search");
    assert.equal(await page.locator("#detail-back-button").textContent(), "Search");
    assert.equal(await remembered("Artifacts"), Y, "the artifact's expression is not Artifacts' own");
    await page.locator("#detail-viewbar").getByRole("link", { name: "Back to search", exact: true }).click();
    await onRoute(page, "search", X);
    await cardCount(page, PAGE);
    assert.equal(await page.evaluate(() => document.activeElement.dataset.artifactId), card, "focus returns to the card");
    assert.equal((await sent(page)).length, reads, "the cards of X are shown again without a request");
    assert.equal(await remembered("Artifacts"), Y);
    // The same from a row of the list.
    await nav(page, "Artifacts").click();
    await onRoute(page, "artifacts", Y);
    await statusIs(page, /^All 10 artifacts loaded$/);
    const row = await rows(page).nth(2).getAttribute("data-artifact-id");
    await page.locator(`#artifact-list a[data-action=details][data-artifact-id="${row}"]`).click();
    await shown(row);
    assert.equal(await current(), "Artifacts");
    await nav(page, "Search").click();
    await onRoute(page, "search", X);
    await cardCount(page, PAGE);
    await page.goBack();
    await shown(row);
    assert.equal(await current(), "Artifacts", "Back shows the artifact page of Artifacts");
    assert.equal(await page.locator("#detail-back-button").textContent(), "Artifacts");
    assert.equal(await remembered("Search"), X, "the artifact's expression is not Search's own");
    await page.locator("#detail-viewbar").getByRole("link", { name: "Back to artifacts", exact: true }).click();
    await onRoute(page, "artifacts", Y);
    await statusIs(page, /^All 10 artifacts loaded$/);
    assert.equal(await rows(page).count(), 10);
    assert.equal(await remembered("Search"), X);
    // A reload keeps the origin, also after the page replaced its own entry for an open folder.
    await nav(page, "Search").click();
    await onRoute(page, "search", X);
    await cardCount(page, PAGE);
    const showcase = await cards(page).filter({ has: page.getByRole("link", { name: input.showcase.name, exact: true }) }).getAttribute("data-artifact-id");
    // Another artifact than the showcase. Cards of one second stand in the order of their ids, so the showcase can be any
    // of the first cards, the one that `card` names among them.
    const other = (await cards(page).evaluateAll((nodes) => nodes.map((node) => node.dataset.artifactId))).find((id) => id !== showcase);
    assert.ok(other, "the cards hold another artifact than the showcase");
    await page.locator(`#result-cards a[data-action=details][data-artifact-id="${showcase}"]`).click();
    await shown(showcase);
    await page.locator('#detail-section a[data-folder="catalogue"]').first().click();
    await settled(page, "folder in the address", page.waitForFunction(() => new URLSearchParams(location.hash.split("?")[1]).get("path") === "catalogue"));
    await page.reload({ waitUntil: "domcontentloaded" });
    await shown(showcase);
    assert.equal(await current(), "Search", "a reloaded artifact page keeps its origin");
    assert.equal(await page.locator("#detail-back-button").textContent(), "Search");
    await page.locator("#detail-viewbar").getByRole("link", { name: "Back to search", exact: true }).click();
    await onRoute(page, "search", X);
    await cardCount(page, PAGE);
    // An origin is one artifact's: an entry whose state names another artifact has none.
    await page.locator(`#result-cards a[data-action=details][data-artifact-id="${showcase}"]`).click();
    await shown(showcase);
    assert.deepEqual(await page.evaluate(() => history.state), { origin: "search", artifact: showcase });
    await page.evaluate((other) => history.replaceState({ origin: "search", artifact: other }, "", location.href), other);
    await page.reload({ waitUntil: "domcontentloaded" });
    await shown(showcase);
    assert.equal(await current(), "Artifacts", "an origin recorded for another artifact is none");
    assert.equal(await page.locator("#detail-back-button").textContent(), "Artifacts");
    // The same address opened afresh has no origin: it belongs to Artifacts.
    const tab = await context.newPage();
    await tab.goto(`${input.base}/#/artifact/${showcase}?query=${encodeURIComponent(X)}`, { waitUntil: "domcontentloaded" });
    await settled(tab, "artifact page in a new tab", tab.waitForFunction((wanted) => document.querySelector("#detail-list").textContent.includes(wanted), showcase));
    assert.equal(await tab.getByRole("navigation", { name: "Main navigation" }).locator('[aria-current="page"]').textContent(), "Artifacts");
    assert.equal(await tab.locator("#detail-back-button").textContent(), "Artifacts");
  });

  await check("the view bar holds the switch without horizontal overflow at 1440 px and at 390 px, in both views", async (page) => {
    const fits = async (label) => {
      await page.getByRole("group", { name: "Presentation" }).waitFor();
      for (const [width, height] of [[1440, 900], [390, 844]]) {
        await page.setViewportSize({ width, height });
        const layout = await page.evaluate(() => {
          const box = (node) => { const rect = node.getBoundingClientRect(); return [rect.left, rect.right, rect.width]; };
          return { overflow: document.scrollingElement.scrollWidth - innerWidth, width: innerWidth,
            switch: box(document.querySelector('[role="group"][aria-label="Presentation"]')), submit: box(document.querySelector("#search-submit")) };
        });
        assert.ok(layout.overflow <= 0, `no horizontal document overflow, ${label} at ${width}px (${layout.overflow})`);
        for (const [name, [left, right, size]] of [["switch", layout.switch], ["Search button", layout.submit]]) {
          assert.ok(size > 0 && left >= 0 && right <= layout.width, `the ${name} is inside the viewport, ${label} at ${width}px`);
        }
      }
      await page.setViewportSize({ width: 1440, height: 900 });
    };
    await fits("Artifacts");
    await openSearch(page);
    await page.getByRole("heading", { name: IDLE_HEADING, exact: true }).waitFor();
    await fits("Search idle");
    await apply(page, "search", "hayneedle");
    await cardCount(page, PUBLISHED);
    await fits("Search with ranked cards");
    await query(page).fill("hayneedle changed draft");
    await page.getByText("Draft changed — press Enter to apply").waitFor();
    await fits("Search with a changed draft");
    await apply(page, "search", "state:uploading");
    await cardCount(page, 1);
    await fits("Search with a state mark and a tag, a hostname and a project path wider than the window");
    await apply(page, "search", "hayneedle");
    await cardCount(page, PUBLISHED);
    await presentation(page, "List").click();
    await statusIs(page, new RegExp(`^${PAGE} hits · hybrid$`));
    await fits("Artifacts with ranked rows");
  });
} else if (input.stage === "outage") {
  await check("during a provider outage a defaulted hybrid falls back with the list's notice; a chosen mode fails with the server's reason", async (page) => {
    await openSearch(page);
    await apply(page, "search", "hayneedle");
    await cardCount(page, PUBLISHED);
    assert.equal(await statusText(page), `${PUBLISHED} hits · lexical`);
    assert.equal(await noticeText(page), "Hybrid search is not available on this server: query embedding failed; showing lexical results");
    assert.equal(await summaryText(page), `Mode lexical (default) · ${PUBLISHED} exact matches`);
    assert.deepEqual((await searches(page)).map((read) => [read.mode, read.limit]), [["Hybrid", input.maxListLimit], ["Lexical", input.maxListLimit]], "re-run once lexically");
    await query(page).fill("mode:hybrid hayneedle");
    await query(page).press("Enter");
    await settled(page, "refusal", page.waitForFunction(() => document.querySelector("#list-notice").textContent.includes("search-unavailable")));
    assert.match(await noticeText(page), /^The request failed \(search-unavailable: query embedding failed\)\. No alternate search was sent; the applied query is unchanged\. Retry when ready\.$/);
    assert.equal(await cards(page).count(), 0);
    assert.equal(await summaryText(page), null);
    assert.deepEqual((await searches(page)).map((read) => read.mode), ["Hybrid", "Lexical", "Hybrid"], "a chosen mode is never replaced");
  });
} else if (input.stage === "pending") {
  await check("unindexed items of a hybrid search are noted in the list's words", async (page) => {
    await openSearch(page);
    await apply(page, "search", "hayneedle");
    await cardCount(page, PUBLISHED);
    assert.equal(await statusText(page), `${PUBLISHED} hits · hybrid`);
    assert.equal(await noticeText(page), "1 item is not yet indexed for semantic search; results may be incomplete");
  });
} else if (input.stage === "no-provider") {
  await check("without a provider a chosen semantic mode is refused in the list's words and nothing is sent; search text runs lexically with the notice", async (page) => {
    await page.goto(input.base + "/#/search?query=mode%3Asemantic+hayneedle", { waitUntil: "domcontentloaded" });
    await page.reload({ waitUntil: "domcontentloaded" });
    await searchView(page);
    await noticeIs(page, "Retrieval mode semantic unavailable on this server. No fallback was sent.");
    assert.equal(await statusText(page), "Not loaded");
    assert.equal(await query(page).inputValue(), "mode:semantic hayneedle");
    assert.equal(await page.locator("#query-diagnostic").textContent(), "Retrieval mode semantic unavailable; no fallback will be sent.");
    await page.getByRole("button", { name: "Search", exact: true }).click();
    await noticeIs(page, "Retrieval mode semantic unavailable on this server. No fallback was sent.");
    assert.equal(await cards(page).count(), 0);
    assert.deepEqual(await sent(page), [], "a refused mode sends nothing");
    await apply(page, "search", "hayneedle");
    await cardCount(page, 1);
    assert.equal(await statusText(page), "1 hits · lexical");
    assert.equal(await noticeText(page), "Hybrid search is not available on this server: semantic retrieval is not configured; showing lexical results");
    assert.equal(await summaryText(page), "Mode lexical (default) · 1 exact match");
    assert.deepEqual((await searches(page)).map((read) => [read.mode, read.limit]), [["Lexical", input.maxListLimit]]);
  });
} else {
  throw new Error("unknown stage: " + input.stage);
}

await browser.close();
process.stdout.write(JSON.stringify(results));
process.exitCode = results.some((result) => !result.ok) ? 1 : 0;
