// The list and the cards of the unified search against controlled answers (find specification R41 to R45 of
// docs/drafts/20261204-2350-haystack-find-spec.md): what a view asks for each interaction and what it draws from an
// answer. Behavioral, blackbox/group: actual React UI and pinned Chromium; `api.find`, `api.findAnalyze` and
// `api.complete` are answered by this script, the live socket by a stand-in that answers pings and sends the changes a
// check asks for. This does not establish server or protocol acceptance: the client's reading of the wire is
// tests/api.test.ts, the journeys against the executable are find.mjs.
// Runs alone: HAYSTACK_CHROMIUM=… node tests-browser/find-controlled.mjs
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { chromium } from "playwright-core";
import { liveBytes, liveValue } from "./wire.mjs";

const executablePath = process.env.HAYSTACK_CHROMIUM;
assert.ok(typeof executablePath === "string" && executablePath.startsWith("/"), "HAYSTACK_CHROMIUM must name the pinned browser executable");
const PAGE = 20;
const DESKTOP = { width: 1440, height: 900 };
const MOBILE = { width: 390, height: 844 };
/** The query input at 390 px must hold a term such as `human-attention:required` (24 characters of the 13 px monospace face). */
const MIN_QUERY_INPUT_PX = 190;
const DEADLINE_MS = 15000;
const POLL_MS = 20;
const NOT_CONFIGURED = "semantic retrieval is not configured; lexical-only capability";
const EMBEDDING_FAILED = "query embedding failed";
const MODIFIED = { field: "modified-at", direction: "desc" };
/** The server's answer to a cursor it does not continue (HTTP 400; its message is the code with a space). */
const INVALID_CURSOR = { fault: { status: 400, code: "invalid-cursor", message: "invalid cursor" } };

const summary = (n, over) => ({ project: "ops", item: `note-${String(n).padStart(3, "0")}`, revision: 4, title: `Harbour note ${n}`, type: "fact", status: "actual",
  importance: "normal", humanAttention: "cleared", tags: ["staging", "deploy", "runbook"], modifiedAt: "2026-12-02T15:48:31Z", modifiedBy: "pavel-agent", ...over });
const WORDS = { kind: "Words", field: "description", pointer: "/description", revision: 4, excerpt: "steps for the rollback of a failed deploy on the staging host", cutBefore: true, cutAfter: true,
  marks: [{ start: 14, end: 22 }, { start: 28, end: 34 }, { start: 35, end: 41 }] };
const MEANING = { kind: "Meaning", field: "title", pointer: "/title", revision: 4, excerpt: "Staging deploys: how to roll back", cutBefore: false, cutAfter: false, marks: [] };
const EARLIER = { ...MEANING, field: "description", pointer: "/description", revision: 3, excerpt: "How the last working version is brought back." };
/** A score of the n-th record of a relevance-ordered answer: decimal text of 30 fractional digits, descending. */
const score = (n) => `0.0${String(32786 - n).padStart(5, "0")}885245901639344262295082`;
const found = (n, evidence, scored, over = {}) => ({ summary: summary(n, over), score: scored ? score(n) : undefined, description: { text: `Description of note ${n}.`, cut: false }, evidence });
const several = (from, count, make) => Array.from({ length: count }, (_, index) => make(from + index));
/** What an answer says of itself: a defaulted hybrid in relevance order; a query without search text. */
const HYBRID = { mode: "Hybrid", defaulted: true, fallbackReason: undefined, relevanceOrdered: true, total: 41, nearestPerText: 100, pending: 0 };
const NO_TEXT = { mode: undefined, defaulted: false, fallbackReason: undefined, relevanceOrdered: false, total: undefined, nearestPerText: undefined, pending: 0 };
const listHash = (params) => `#/browse?${new URLSearchParams(params)}`;
const searchHash = (query) => `#/search?${new URLSearchParams({ q: query })}`;

const root = fileURLToPath(new URL("../", import.meta.url));
const vite = await createServer({ root, optimizeDeps: { include: ["react", "react-dom/client"] }, server: { host: "127.0.0.1", port: 0 }, plugins: [{
  name: "controlled-find-fixture",
  resolveId(id) { if (id === "/controlled-entry.js") return "\0controlled-entry"; },
  load(id) {
    if (id !== "\0controlled-entry") return;
    return `import React from 'react';
        import { createRoot } from 'react-dom/client';
        import { App } from '/src/App.tsx'; import { api, ApiError, NetworkError, RetrievalUnavailable } from '/src/api.ts';
        import '/src/styles.css'; import '/src/browse.css'; import '/src/record.css'; import '/src/edit.css'; import '/src/retrieve.css';
        api.whoami = async () => ({userId:'operator',type:'human',tokenId:'test',activityProjectId:'corporate-activity'});
        // The masthead's Inbox count: it is read again at every live change.
        api.search = async () => { await window.controlledInbox(); return {items:[],cursor:undefined}; };
        api.complete = async (fragment) => ({suggestions: await window.controlledComplete(fragment)});
        api.findAnalyze = async (query) => { const diagnostics = await window.controlledAnalyze(query); return {valid: diagnostics.length === 0, diagnostics}; };
        api.find = async (request) => {
          const answer = await window.controlledFind(request);
          if ('refusal' in answer) throw new RetrievalUnavailable(answer.refusal);
          if ('outage' in answer) throw new NetworkError();
          if ('diagnostics' in answer) throw new ApiError(400, {code:'invalid-query', message:'invalid query', spans:answer.diagnostics});
          if ('fault' in answer) throw new ApiError(answer.fault.status, {code:answer.fault.code, message:answer.fault.message, spans:[]});
          return answer;
        };
        createRoot(document.getElementById('root')).render(React.createElement(App));`;
  },
  configureServer(server) {
    server.middlewares.use("/controlled.html", async (_req, res) => {
      res.setHeader("Content-Type", "text/html");
      res.end(await server.transformIndexHtml("/controlled.html", '<!doctype html><html data-app="haystack"><head><meta name="viewport" content="width=device-width, initial-scale=1"><script src="/ui/theme-init.js"></script><link rel="stylesheet" href="/ui/tokens.css"><link rel="stylesheet" href="/ui/components.css"><script type="module" src="/@vite/client"></script></head><body><div id="root"></div><script type="module" src="/controlled-entry.js"></script></body></html>'));
    });
  },
}] });

let failures = 0;
const results = [];
async function check(name, run) {
  console.log(`# check - ${name}`);
  try {
    const note = await run();
    results.push(name);
    console.log(`ok - ${name}${typeof note === "string" ? ` (${note})` : ""}`);
  } catch (error) {
    failures++;
    console.log(`FAIL - ${name}: ${String(error.message).split("\n")[0]}`);
    console.error(error);
  }
}
async function until(condition, what) {
  const deadline = Date.now() + DEADLINE_MS;
  while (!condition()) {
    assert.ok(Date.now() < deadline, `timed out waiting until ${what}`);
    await new Promise((resolve) => setTimeout(resolve, POLL_MS));
  }
}

let browser;
try {
  await vite.listen();
  const origin = vite.resolvedUrls.local[0];
  browser = await chromium.launch({ executablePath, args: ["--no-sandbox"] });
  /** The view shown: lists of other routes and Search stay mounted, hidden. */
  const shown = (page) => page.locator("section.browse, section.retrieve").filter({ visible: true });
  const input = (page) => shown(page).getByRole("combobox", { name: "Query", exact: true });
  const counter = (page) => shown(page).locator(".viewbar-meta");
  const modeLine = (page) => shown(page).locator(".retrieve-summary");
  const notice = (page, kind) => shown(page).locator(`[data-notice="${kind}"]`);
  const pill = (page) => shown(page).getByRole("button", { name: "Records changed · Show", exact: true });
  const orderGroup = (page) => shown(page).getByRole("group", { name: "Result order", exact: true });
  const order = (page) => orderGroup(page).getByRole("button").evaluateAll((buttons) => buttons.map((button) => [button.textContent, button.getAttribute("aria-pressed")]));
  const sorted = (page) => shown(page).locator("th[aria-sort]").evaluateAll((cells) => cells.map((cell) => [cell.innerText, cell.getAttribute("aria-sort")]));
  const keys = (page) => shown(page).locator("tbody tr[data-row-id], li[data-hit-key]").evaluateAll((rows) => rows.map((row) => row.dataset.rowId ?? row.dataset.hitKey));
  const hash = (page) => new URL(page.url()).hash;
  const toEnd = (page) => page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
  const frames = (page) => page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
  const fits = (page) => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth);
  /** Settled with `rows` rows or cards. */
  const settled = (page, rows) => page.waitForFunction((count) => [...document.querySelectorAll("section.browse, section.retrieve")].some((view) =>
    view.getClientRects().length > 0 && view.getAttribute("aria-busy") === "false" && view.querySelectorAll("tbody tr[data-row-id], li[data-hit-key]").length === count), rows);
  /** A view of `kind` (any by default) is shown and settled on `query`: its field holds it and nothing is in flight. */
  const showing = (page, query, kind = "section.browse, section.retrieve") => page.waitForFunction(([text, selector]) => [...document.querySelectorAll(selector)].some((view) =>
    view.getClientRects().length > 0 && view.getAttribute("aria-busy") === "false" && view.querySelector('input[role="combobox"]').value === text), [query, kind]);
  /** A view of `kind` is shown and settled on `query` with `rows` rows or cards. */
  const showingRows = (page, query, kind, rows) => page.waitForFunction(([text, selector, count]) => [...document.querySelectorAll(selector)].some((view) =>
    view.getClientRects().length > 0 && view.getAttribute("aria-busy") === "false" && view.querySelector('input[role="combobox"]').value === text
      && view.querySelectorAll("tbody tr[data-row-id], li[data-hit-key]").length === count), [query, kind, rows]);
  /**
   * A page on `hash`. `find`, `analyze` and `complete` answer the view's requests, which are recorded as the view made
   * them (`cursor` null: a first page); `change` sends a live change, `inbox` counts the reads that follow one.
   */
  async function open(hash, { find, analyze = () => [], complete = () => [], viewport = DESKTOP, heldLive = false, quietNetwork = false }) {
    const context = await browser.newContext({ viewport });
    // Chromium reports a change of its network estimate shortly after a load, at which the dashboard replaces its
    // connection: a check that counts requests exactly takes that source of events away and makes its own.
    if (quietNetwork) await context.addInitScript(() => { Object.defineProperty(Navigator.prototype, "connection", { get: () => undefined }); });
    const page = await context.newPage();
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    const requests = [], analysed = [], completed = [], inbox = [];
    await page.exposeFunction("controlledFind", (request) => { requests.push({ ...request, cursor: request.cursor ?? null }); return find(requests.at(-1), requests.length); });
    await page.exposeFunction("controlledAnalyze", (query) => { analysed.push(query); return analyze(query); });
    await page.exposeFunction("controlledComplete", (fragment) => { completed.push(fragment); return complete(fragment); });
    await page.exposeFunction("controlledInbox", () => { inbox.push(Date.now()); });
    const sockets = [];
    // With `heldLive` the stand-in answers no ping until `live.verify()`: the connection is not verified yet.
    let held = heldLive;
    const unanswered = [];
    await page.routeWebSocket("**/api/v1/live", (socket) => {
      sockets.push(socket);
      socket.onMessage((message) => {
        const frame = liveValue(message);
        if (frame.kind !== "ping") return;
        const pong = () => socket.send(liveBytes({ kind: "pong", key: null, revision: null, nonce: frame.nonce, clientTs: frame.clientTs, serverTs: Date.now() }));
        if (held) unanswered.push(pong); else pong();
      });
    });
    await page.goto(`${origin}controlled.html${hash}`);
    const verified = () => page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    if (!heldLive) await verified();
    /** Resolves when the dashboard has taken what `act` makes the live connection say (the Inbox count is read again). */
    const taken = async (act) => {
      const before = inbox.length;
      await act();
      await until(() => inbox.length > before, "the live event is taken");
      await frames(page);
    };
    const live = {
      /** The connection's first verification after the page's load. */
      verify: async () => { held = false; for (const pong of unanswered.splice(0)) pong(); await verified(); await frames(page); },
      /** A record changed. */
      change: () => taken(() => sockets.at(-1).send(liveBytes({ kind: "changed", key: "ops:note-000", revision: 5, nonce: null, clientTs: null, serverTs: null }))),
      /** The dashboard replaces its connection while the old one is alive, as it does when the browser reports a network change. */
      replace: () => taken(() => page.evaluate(() => { window.dispatchEvent(new Event("online")); })),
      /** The connection is lost and the dashboard connects again. */
      drop: () => taken(() => sockets.at(-1).close({ code: 1011, reason: "controlled outage" })),
    };
    const done = async () => { assert.deepEqual(errors, [], "no page errors"); await context.close(); };
    return { page, requests, analysed, completed, live, done };
  }
  const first = (query, over = {}) => ({ query, limit: PAGE, cursor: null, sort: MODIFIED, preferRelevance: true, ...over });
  /** Resolves when the views have made `expected` among their requests: a hidden list in column order may reload beside the view shown. */
  const asked = (requests, expected) => until(() => requests.some((request) => isDeepStrictEqual(request, expected)), `a view asks for ${JSON.stringify(expected)}`);

  await check("list: search text is answered in relevance order with the mode line, the counter from the total, the pending notice and the first evidence entry under a row; Result order and a column heading ask for the first page in column order, Relevance back; reload and Back restore the order", async () => {
    const text = "type:fact rollback of a failed deploy";
    const { page, requests, done } = await open(listHash({ q: text }), { find: (request) => request.preferRelevance
      ? { ...HYBRID, pending: 3, cursor: "relevance-2", records: several(0, PAGE, (n) => found(n, n === 0 ? [WORDS, MEANING] : [EARLIER], true)) }
      : { ...HYBRID, relevanceOrdered: false, total: undefined, cursor: "column-2", records: several(0, PAGE, (n) => found(n, [WORDS], false)) } });
    await settled(page, PAGE);
    assert.deepEqual(requests, [first(text)]);
    assert.equal(await modeLine(page).innerText(), "Mode hybrid (default) · records containing every word, and the 100 nearest in meaning");
    assert.equal(await modeLine(page).getAttribute("data-effective-mode"), "Hybrid");
    assert.equal(await counter(page).innerText(), "41 records · 20 loaded");
    assert.equal(await notice(page, "pending").innerText(), "3 records are not yet indexed for semantic search; results may be incomplete");
    assert.deepEqual(await sorted(page), [], "no column is marked under a relevance-ordered answer");
    assert.deepEqual(await order(page), [["Relevance", "true"], ["Modified", "false"]]);
    const matches = shown(page).locator("tbody tr .rec-match");
    assert.equal(await matches.count(), PAGE, "one line a row: its first entry");
    assert.equal(await matches.nth(0).innerText(), "Words · description: …steps for the rollback of a failed deploy on the staging host…");
    assert.deepEqual(await matches.nth(0).locator("mark").allInnerTexts(), ["rollback", "failed", "deploy"]);
    assert.equal(await matches.nth(1).innerText(), "Meaning · description · revision 3: How the last working version is brought back.");
    await orderGroup(page).getByRole("button", { name: "Modified", exact: true }).click();
    await settled(page, PAGE);
    assert.deepEqual(requests.at(-1), first(text, { preferRelevance: false }));
    assert.equal(hash(page), listHash({ q: text, sort: "modified-at", direction: "desc" }));
    assert.equal(await counter(page).innerText(), "20 loaded · more available");
    assert.deepEqual(await order(page), [["Relevance", "false"], ["Modified ↓", "true"]], "the second option names the column in force");
    assert.deepEqual(await sorted(page), [["Modified", "descending"]]);
    assert.equal(await modeLine(page).innerText(), "Mode hybrid (default) · records containing every word, and the 100 nearest in meaning", "the mode still selects in column order");
    await shown(page).getByRole("button", { name: "Sort by Record", exact: true }).click();
    await settled(page, PAGE);
    assert.deepEqual(requests.at(-1), first(text, { preferRelevance: false, sort: { field: "title", direction: "asc" } }));
    assert.deepEqual(await order(page), [["Relevance", "false"], ["Record ↑", "true"]]);
    await shown(page).getByRole("button", { name: "Sort by Record", exact: true }).click();
    await settled(page, PAGE);
    assert.deepEqual(requests.at(-1), first(text, { preferRelevance: false, sort: { field: "title", direction: "desc" } }), "again: the other direction");
    assert.equal(hash(page), listHash({ q: text, sort: "title", direction: "desc" }));
    await orderGroup(page).getByRole("button", { name: "Relevance", exact: true }).click();
    await settled(page, PAGE);
    assert.deepEqual(requests.at(-1), first(text));
    assert.equal(hash(page), listHash({ q: text }));
    assert.deepEqual(await sorted(page), []);
    // A relevance-ordered answer marks no column: Modified starts with its own direction, not the other one.
    await shown(page).getByRole("button", { name: "Sort by Modified", exact: true }).click();
    await settled(page, PAGE);
    assert.deepEqual(requests.at(-1), first(text, { preferRelevance: false }));
    await page.reload();
    await settled(page, PAGE);
    assert.deepEqual(requests.at(-1), first(text, { preferRelevance: false }), "a reload restores the column");
    assert.deepEqual(await order(page), [["Relevance", "false"], ["Modified ↓", "true"]]);
    await page.goBack();
    await settled(page, PAGE);
    assert.equal(hash(page), listHash({ q: text }));
    assert.deepEqual(requests.at(-1), first(text), "Back restores the relevance preference");
    assert.deepEqual(await order(page), [["Relevance", "true"], ["Modified", "false"]]);
    await done();
  });

  await check("list: attribute terms alone are a filtered list as before: no mode line, no order control, Modified marked, the counter from the loaded rows", async () => {
    const { page, requests, done } = await open(listHash({ q: "type:decision project:ops" }), { find: () => ({ ...NO_TEXT, cursor: undefined, records: several(0, 3, (n) => found(n, [], false)) }) });
    await settled(page, 3);
    assert.deepEqual(requests, [first("type:decision project:ops")], "the relevance preference is sent; the answer has no search text to rank");
    assert.equal(await modeLine(page).count(), 0);
    assert.equal(await orderGroup(page).count(), 0);
    assert.deepEqual(await sorted(page), [["Modified", "descending"]]);
    assert.equal(await counter(page).innerText(), "All 3 records loaded");
    assert.equal(await shown(page).locator(".rec-match").count(), 0);
    assert.equal(await shown(page).locator(".retrieve-notices").evaluate((element) => element.childElementCount), 0);
    await done();
  });

  await check("editor: mode: is an inserter; the dashboard completes mode: and its three values with their meaning and does not ask the server; a changed query goes to find-analyze first, and an invalid one is not applied", async () => {
    const { page, requests, analysed, completed, done } = await open("#/browse", {
      find: () => ({ ...NO_TEXT, cursor: undefined, records: several(0, 3, (n) => found(n, [], false)) }),
      analyze: (query) => query.includes("mode:fast") ? [{ message: "mode must be lexical, semantic, or hybrid", start: 12, end: 16 }] : [],
      complete: (fragment) => fragment === "mo" ? ["modified-by:", "modified-at"] : [] });
    await settled(page, 3);
    await shown(page).getByRole("button", { name: "Add mode filter", exact: true }).click();
    assert.equal(await input(page).inputValue(), "mode:");
    const options = page.getByRole("listbox", { name: "Query suggestions" }).getByRole("option");
    await options.nth(2).waitFor();
    assert.deepEqual(await options.evaluateAll((items) => items.map((item) => [item.firstChild.textContent, item.querySelector("span").textContent, item.getAttribute("aria-selected")])),
      [["mode:hybrid", "words and meaning (default)", "true"], ["mode:lexical", "every word must occur", "false"], ["mode:semantic", "nearest in meaning", "false"]]);
    await input(page).press("ArrowDown");
    await input(page).press("Enter");
    assert.equal(await input(page).inputValue(), "mode:lexical ");
    assert.deepEqual(completed.filter((fragment) => fragment.toLowerCase().startsWith("mode:")), [], "the server is not asked about the directive");
    assert.equal(requests.length, 1, "a completion applies nothing");
    await input(page).pressSequentially("harbour");
    await input(page).press("Enter");
    await until(() => requests.length === 2, "the valid query is applied");
    assert.deepEqual(analysed, ["mode:lexical harbour"], "analysed before it is applied");
    assert.deepEqual(requests.at(-1), first("mode:lexical harbour"));
    await settled(page, 3);
    await input(page).fill("deploy mode:fast");
    await input(page).press("Enter");
    const rejection = shown(page).getByRole("alert").filter({ hasText: "Invalid search query." });
    await rejection.waitFor();
    assert.match(await rejection.innerText(), /The query was not applied; the list below still shows the previous query\.[\s\S]*position 13: mode must be lexical, semantic, or hybrid/);
    assert.deepEqual(analysed, ["mode:lexical harbour", "deploy mode:fast"]);
    assert.equal(requests.length, 2, "an invalid query is not sent to find");
    assert.equal(await counter(page).innerText(), "Query not applied · 3 loaded");
    await input(page).fill("mo");
    await options.nth(2).waitFor();
    assert.deepEqual(await options.locator(".suggest-label").allInnerTexts(), ["modified-by:", "modified-at", "mode:"], "mode: joins the server's field names for a beginning of it");
    await input(page).fill("deploy MODE:Hybrid");
    // The suggestions of the token at the caret lie over the shortcut row: they are dismissed first.
    await options.nth(2).waitFor();
    await input(page).press("Escape");
    await shown(page).getByRole("button", { name: "Add mode filter", exact: true }).click();
    assert.equal(await input(page).inputValue(), "deploy MODE:Hybrid", "a draft that holds a directive gets no second one");
    assert.deepEqual(await input(page).evaluate((element) => [element === document.activeElement, element.selectionStart, element.selectionEnd]), [true, 12, 18], "the value of its directive is selected");
    await done();
  });

  await check("List and Cards carry the applied query, also from a preset; one Presentation group is exposed at every width; at 390 px it stands in the shortcut row and the query input keeps its width", async () => {
    const text = "type:fact rollback";
    const { page, requests, done } = await open(listHash({ q: text, sort: "title", direction: "asc" }), { find: (request) => request.preferRelevance
      ? { ...HYBRID, total: 3, cursor: undefined, records: several(0, 3, (n) => found(n, [WORDS], true)) }
      : { ...HYBRID, relevanceOrdered: false, total: undefined, cursor: undefined, records: several(0, 3, (n) => found(n, [WORDS], false)) } });
    await settled(page, 3);
    const group = () => page.getByRole("group", { name: "Presentation", exact: true });
    const link = (name) => group().getByRole("link", { name, exact: true });
    /** The switches drawn, by the class of what holds them, and their links that can take the focus. */
    const drawn = () => page.evaluate(() => [...document.querySelectorAll('[aria-label="Presentation"]')].filter((element) => element.getClientRects().length > 0)
      .map((element) => [element.parentElement.className, [...element.querySelectorAll("a[href]")].filter((anchor) => anchor.getClientRects().length > 0).map((anchor) => anchor.textContent)]));
    assert.equal(await group().count(), 1);
    assert.deepEqual(await drawn(), [["viewbar", ["List", "Cards"]]]);
    assert.equal(await link("List").getAttribute("aria-current"), "true");
    assert.equal(await link("Cards").getAttribute("aria-current"), null);
    assert.equal(requests.some((request) => request.preferRelevance), false, "the list was asked in its column order only");
    await link("Cards").click();
    // The cards ask for the same query, in relevance order.
    await asked(requests, first(text));
    await settled(page, 3);
    assert.equal(hash(page), searchHash(text));
    assert.equal(await shown(page).evaluate((element) => element.className), "retrieve");
    assert.equal(await shown(page).locator("li[data-hit-key]").count(), 3);
    assert.equal(await group().count(), 1, "the hidden list's switch is not exposed");
    assert.equal(await link("Cards").getAttribute("aria-current"), "true");
    assert.equal(await page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name: "Search", exact: true }).getAttribute("aria-current"), "page");
    await link("List").click();
    await showingRows(page, text, "section.browse", 3);
    assert.equal(hash(page), listHash({ q: text }), "the list of the cards' query is Browse");
    await page.evaluate(() => { location.hash = "#/inbox"; });
    await showingRows(page, "human-attention:required", "section.browse", 3);
    assert.equal(await link("Cards").getAttribute("href"), searchHash("human-attention:required"), "a preset's expression is the query it applies");
    await link("Cards").click();
    await showingRows(page, "human-attention:required", "section.retrieve", 3);
    assert.equal(hash(page), searchHash("human-attention:required"));
    await page.setViewportSize(MOBILE);
    await frames(page);
    assert.equal(await group().count(), 1, "one group in the accessibility tree at 390 px");
    assert.deepEqual(await drawn(), [["sortline", ["List", "Cards"]]], "in the shortcut row, and only there in the tab order");
    const width = await input(page).evaluate((element) => element.getBoundingClientRect().width);
    assert.ok(width >= MIN_QUERY_INPUT_PX, `the query input is ${width} px wide at 390 px`);
    assert.ok(await fits(page), "no horizontal overflow of the cards at 390 px");
    await link("List").click();
    await showingRows(page, "human-attention:required", "section.browse", 3);
    assert.deepEqual(await drawn(), [["sortline", ["List", "Cards"]]]);
    assert.ok(await fits(page), "no horizontal overflow of the list with its order control and the switch at 390 px");
    await done();
    return `query input ${Math.round(width)} px wide at 390 px`;
  });

  await check("cards: before a query nothing is asked, and an example fills the draft and sends nothing; a result is a card with a line for each entry, the score and an earlier revision named; without search text the description's beginning in column order", async () => {
    const { page, requests, analysed, done } = await open("#/search", { find: (request) => request.query.startsWith("tag:")
      ? { ...NO_TEXT, cursor: "more", records: several(0, 2, (n) => found(n, [], false)) }
      : { ...HYBRID, total: 2, cursor: undefined, records: [found(0, [WORDS, EARLIER], true), found(1, [MEANING], true, { status: "archived" })] } });
    const idle = shown(page).locator('[data-empty="idle"]');
    await idle.waitFor();
    assert.equal(await shown(page).locator(".retrieve-results").getAttribute("data-state"), "idle");
    assert.equal(await counter(page).innerText(), "");
    assert.deepEqual(await idle.getByRole("button").allInnerTexts(), ["rollback of a failed deploy", "type:decision deploy", 'tag:nix "flake lock"', "mode:lexical project:ponygirls migration -draft"]);
    await idle.getByRole("button", { name: "rollback of a failed deploy", exact: true }).click();
    await frames(page);
    assert.equal(await input(page).inputValue(), "rollback of a failed deploy");
    assert.equal(await input(page).evaluate((element) => element === document.activeElement), true, "the focus moves into the field");
    assert.deepEqual([requests, analysed], [[], []], "an example sends nothing");
    assert.equal(hash(page), "#/search");
    await input(page).press("Enter");
    await settled(page, 2);
    assert.deepEqual([analysed, requests], [["rollback of a failed deploy"], [first("rollback of a failed deploy")]]);
    assert.equal(hash(page), searchHash("rollback of a failed deploy"));
    assert.equal(await notice(page, "earlier-search").count(), 0);
    assert.equal(await counter(page).innerText(), "All 2 records loaded");
    assert.equal(await modeLine(page).innerText(), "Mode hybrid (default) · records containing every word, and the 100 nearest in meaning");
    assert.equal(await orderGroup(page).count(), 0, "the cards have no column order");
    const card = shown(page).locator('li[data-hit-key="ops:note-000"]');
    assert.equal(await card.getByRole("link", { name: "Harbour note 0", exact: true }).getAttribute("href"), "#/item/ops%3Anote-000");
    assert.equal(await card.locator(".hit-row-score").innerText(), "score 0.0327");
    assert.equal(await card.locator(".hit-row-score").getAttribute("title"), `score ${score(0)}`);
    assert.deepEqual(await card.locator(".hit-row-evidence").evaluateAll((lines) => lines.map((line) => [...line.children].map((part) => part.innerText))), [
      ["Words", "description", "…steps for the rollback of a failed deploy on the staging host…"],
      ["Meaning", "description · revision 3 · the current revision is 4", "How the last working version is brought back."],
    ]);
    assert.deepEqual(await card.locator("mark").allInnerTexts(), ["rollback", "failed", "deploy"]);
    assert.equal(await card.locator(".hit-row-description").count(), 0);
    const second = shown(page).locator('li[data-hit-key="ops:note-001"]');
    assert.equal(await second.locator(".hit-row-source").innerText(), "title · revision 4");
    assert.match(await second.locator(".hit-row-facts").innerText(), /^ops:note-001\s*fact · project ops\s*archived\s*deploy\s*runbook\s*\+1\s*modified \S+ \S+ by pavel-agent$/);
    await input(page).fill("tag:nix");
    await input(page).press("Enter");
    // Modified, newest first, is the cards' column order.
    await asked(requests, first("tag:nix"));
    await settled(page, 2);
    assert.equal(await modeLine(page).innerText(), "No search text: ordered by Modified, newest first");
    assert.equal(await counter(page).innerText(), "2 loaded · more available");
    assert.deepEqual(await shown(page).locator(".hit-row-description").allInnerTexts(), ["Description of note 0.", "Description of note 1."]);
    assert.equal(await shown(page).locator(".hit-row-score, .hit-row-evidence").count(), 0);
    await done();
  });

  await check("a defaulted lexical answer shows its mode line and the notice with the server's reason", async () => {
    const { page, done } = await open(listHash({ q: "harbour" }), { find: () => ({ ...HYBRID, mode: "Lexical", nearestPerText: undefined, fallbackReason: NOT_CONFIGURED, total: 3, cursor: undefined,
      records: several(0, 3, (n) => found(n, [WORDS], true)) }) });
    await settled(page, 3);
    assert.equal(await modeLine(page).innerText(), "Mode lexical (default) · records containing every word");
    assert.equal(await notice(page, "lexical").innerText(), `Hybrid search is not available on this server: ${NOT_CONFIGURED}; showing lexical results`);
    assert.equal(await notice(page, "pending").count(), 0);
    assert.deepEqual(await order(page), [["Relevance", "true"], ["Modified", "false"]]);
    await done();
  });

  await check("a refused mode of the query: the refusal names the mode and the server's reason and nothing else is asked; Search lexically instead rewrites the directive in the visible query", async () => {
    const text = "mode:semantic rollback of a failed deploy";
    const { page, requests, analysed, done } = await open(listHash({ q: text }), { find: (request) => request.query.startsWith("mode:semantic") ? { refusal: NOT_CONFIGURED }
      : { ...HYBRID, mode: "Lexical", defaulted: false, nearestPerText: undefined, total: 3, cursor: undefined, records: several(0, 3, (n) => found(n, [WORDS], true)) } });
    const refusal = notice(page, "unavailable");
    await refusal.waitFor();
    assert.match(await refusal.innerText(), new RegExp(`^Semantic search is unavailable\\s+The server answered: ${NOT_CONFIGURED}\\. No other mode was used\\.\\s+Search lexically instead$`));
    assert.equal(await refusal.getAttribute("role"), "alert");
    assert.equal(await counter(page).innerText(), "Not loaded");
    assert.equal(await modeLine(page).count(), 0);
    assert.equal(await shown(page).getByText("Records could not be loaded").count(), 0, "a refusal is no outage");
    await frames(page);
    assert.ok(requests.every((request) => isDeepStrictEqual(request, first(text))), "no other mode is asked for");
    await refusal.getByRole("button", { name: "Search lexically instead", exact: true }).click();
    await settled(page, 3);
    assert.equal(await input(page).inputValue(), "mode:lexical rollback of a failed deploy");
    assert.equal(hash(page), listHash({ q: "mode:lexical rollback of a failed deploy" }));
    await asked(requests, first("mode:lexical rollback of a failed deploy"));
    assert.equal(await modeLine(page).innerText(), "Mode lexical (chosen) · records containing every word");
    assert.equal(await refusal.count(), 0);
    assert.deepEqual(analysed, []);
    await done();
  });

  await check("a refused next page: with a directive the loaded cards stay under the refusal, which offers the lexical search and a retry of the same page; without one the refusal is shown under the loaded rows and nothing is asked until Search again, which asks for the first page once, without a cursor", async () => {
    {
      const text = "mode:hybrid harbour";
      let refuse = true;
      const { page, requests, done } = await open(searchHash(text), { find: (request) => request.cursor === null
        ? { ...HYBRID, defaulted: false, cursor: "second", records: several(0, PAGE, (n) => found(n, [MEANING], true)) }
        : refuse ? { refusal: EMBEDDING_FAILED } : { ...HYBRID, defaulted: false, cursor: undefined, records: several(PAGE, 3, (n) => found(n, [MEANING], true)) } });
      await settled(page, PAGE);
      await toEnd(page);
      const refusal = notice(page, "unavailable");
      await refusal.waitFor();
      assert.match(await refusal.innerText(), new RegExp(`^The next results could not be loaded: Hybrid search is unavailable\\.\\s+The server answered: ${EMBEDDING_FAILED}\\. The 20 records above are kept; no other mode was used\\.\\s+Automatic loading is paused\\.\\s+Search lexically instead\\s+Retry loading results$`));
      assert.equal((await keys(page)).length, PAGE, "the loaded cards stay");
      assert.equal(await notice(page, "lexical").count(), 0, "a mode the query names is not replaced");
      await frames(page);
      assert.deepEqual(requests, [first(text), first(text, { cursor: "second" })]);
      refuse = false;
      await refusal.getByRole("button", { name: "Retry loading results", exact: true }).click();
      await settled(page, PAGE + 3);
      assert.deepEqual(requests.at(-1), first(text, { cursor: "second" }), "the same page again");
      assert.equal(await shown(page).locator("[data-list-end]").innerText(), "End of list · 23 records");
      await done();
    }
    {
      const text = "harbour";
      const { page, requests, live, done } = await open(listHash({ q: text }), { quietNetwork: true, find: (request, nth) => nth === 1
        ? { ...HYBRID, cursor: "second", records: several(0, PAGE, (n) => found(n, [MEANING], true)) }
        : request.cursor !== null ? { refusal: EMBEDDING_FAILED }
        : { ...HYBRID, mode: "Lexical", nearestPerText: undefined, fallbackReason: EMBEDDING_FAILED, total: 5, cursor: undefined, records: several(100, 5, (n) => found(n, [WORDS], true)) } });
      await settled(page, PAGE);
      await toEnd(page);
      const refusal = notice(page, "unavailable");
      await refusal.waitFor();
      assert.match(await refusal.innerText(), new RegExp(`^The next records could not be loaded\\.\\s+The server answered: ${EMBEDDING_FAILED}\\. The 20 records above are kept\\.\\s+Automatic loading is paused\\.\\s+Search again$`));
      assert.equal(await refusal.getAttribute("role"), "alert");
      assert.deepEqual(await keys(page), several(0, PAGE, (n) => `ops:note-${String(n).padStart(3, "0")}`), "the loaded rows stay");
      assert.equal(await notice(page, "lexical").count(), 0);
      // The end of the list is in view again, and a changed record is taken: neither asks for anything.
      await toEnd(page);
      await live.change();
      assert.deepEqual(requests, [first(text), first(text, { cursor: "second" })], "the refused page starts nothing by itself");
      await pill(page).waitFor();
      await refusal.getByRole("button", { name: "Search again", exact: true }).click();
      await notice(page, "lexical").waitFor();
      await settled(page, 5);
      await frames(page);
      assert.deepEqual(requests, [first(text), first(text, { cursor: "second" }), first(text)], "Search again: the first page once, without a cursor");
      assert.deepEqual(await keys(page), several(100, 5, (n) => `ops:note-${n}`), "rankings are not mixed: the rows are those of the new answer");
      assert.equal(await notice(page, "lexical").innerText(), `Hybrid search is not available on this server: ${EMBEDDING_FAILED}; showing lexical results`);
      assert.equal(await notice(page, "unavailable").count(), 0);
      await done();
    }
  });

  await check("a refused cursor: the loaded rows stay under the failure, which offers Search again and not the same page, in the list, on its route shown again, in the cards of a query that names its mode and after a reload of the loaded rows, where Show, which would repeat the reload, is not offered either; Search again asks for the first page once, without a cursor", async () => {
    const said = (what, loaded, paused) => new RegExp(`^The ${what} could not be loaded\\.\\s+Search failed: invalid cursor\\. The ${loaded} records above are kept\\.${paused ? "\\s+Automatic loading is paused\\." : ""}\\s+Search again$`);
    const failed = (page) => shown(page).getByRole("alert").filter({ hasText: "could not be loaded" });
    const offered = (page) => failed(page).getByRole("button").allInnerTexts();
    {
      const text = "harbour";
      const { page, requests, live, done } = await open(listHash({ q: text }), { quietNetwork: true, find: (request) => request.query !== text ? { ...NO_TEXT, cursor: undefined, records: [found(300, [], false)] }
        : request.cursor === null ? { ...HYBRID, cursor: "second", records: several(0, PAGE, (n) => found(n, [MEANING], true)) } : INVALID_CURSOR });
      const chain = [first(text), first(text, { cursor: "second" })];
      await settled(page, PAGE);
      await toEnd(page);
      await failed(page).waitFor();
      assert.match(await failed(page).innerText(), said("next records", PAGE, true));
      assert.deepEqual(await offered(page), ["Search again"], "the page of the refused cursor is not offered again");
      assert.deepEqual(await keys(page), several(0, PAGE, (n) => `ops:note-${String(n).padStart(3, "0")}`), "the loaded rows stay");
      // The end of the list is in view again, and a changed record is taken: neither sends the cursor again.
      await toEnd(page);
      await live.change();
      assert.deepEqual(requests, chain, "the refused cursor was sent once");
      // The route is left and shown again as it was kept: the same offer, and still no request.
      await input(page).fill("type:fact");
      await input(page).press("Enter");
      await showingRows(page, "type:fact", "section.browse", 1);
      await page.goBack();
      await showingRows(page, text, "section.browse", PAGE);
      assert.match(await failed(page).innerText(), said("next records", PAGE, true));
      assert.deepEqual(await offered(page), ["Search again"]);
      await toEnd(page);
      await frames(page);
      assert.deepEqual(requests, [...chain, first("type:fact")]);
      await failed(page).getByRole("button", { name: "Search again", exact: true }).click();
      await until(() => requests.length > chain.length + 1, "Search again asks for the first page");
      await settled(page, PAGE);
      assert.deepEqual(requests, [...chain, first("type:fact"), first(text)], "the first page once, without a cursor");
      assert.equal(await failed(page).count(), 0);
      await done();
    }
    {
      // A query that names its mode: the mode was not refused, so no other one is offered.
      const text = "mode:hybrid harbour";
      const { page, requests, done } = await open(searchHash(text), { quietNetwork: true, find: (request) => request.cursor === null
        ? { ...HYBRID, defaulted: false, cursor: "second", records: several(0, PAGE, (n) => found(n, [MEANING], true)) } : INVALID_CURSOR });
      await settled(page, PAGE);
      await toEnd(page);
      await failed(page).waitFor();
      assert.match(await failed(page).innerText(), said("next results", PAGE, true));
      assert.deepEqual(await offered(page), ["Search again"]);
      assert.equal(await notice(page, "unavailable").count(), 0);
      await toEnd(page);
      await frames(page);
      assert.deepEqual(requests, [first(text), first(text, { cursor: "second" })]);
      await failed(page).getByRole("button", { name: "Search again", exact: true }).click();
      await until(() => requests.length > 2, "Search again asks for the first page");
      await settled(page, PAGE);
      assert.deepEqual(requests.at(-1), first(text));
      await done();
    }
    {
      // A reload of more rows than one page holds: the cursor of its second page is refused.
      const loaded = 6 * PAGE, limit = 100;
      const { page, requests, live, done } = await open(listHash({ q: "harbour" }), { quietNetwork: true, find: (request) => {
        if (request.limit === limit && request.cursor !== null) return INVALID_CURSOR;
        const from = request.cursor === null ? 0 : Number(request.cursor);
        return { ...HYBRID, total: 200, cursor: String(from + request.limit), records: several(from, request.limit, (n) => found(n, [MEANING], true)) };
      } });
      for (let pages = 1; pages <= loaded / PAGE; pages++) { await settled(page, pages * PAGE); await toEnd(page); }
      await settled(page, loaded + PAGE);
      const before = requests.length;
      await live.change();
      await pill(page).click();
      await failed(page).waitFor();
      assert.match(await failed(page).innerText(), said("changed records", loaded + PAGE, false));
      assert.deepEqual(await offered(page), ["Search again"]);
      assert.deepEqual(requests.slice(before), [first("harbour", { limit }), first("harbour", { limit, cursor: String(limit) })]);
      // Show would reload the same rows and send that cursor again: it is not offered while the refusal stands, nor is it after another change.
      assert.equal(await pill(page).count(), 0, "Show is not offered after the cursor of its reload was refused");
      await live.change();
      assert.equal(await pill(page).count(), 0, "nor when another record changes");
      assert.equal(requests.length, before + 2, "the refused cursor was sent once");
      await failed(page).getByRole("button", { name: "Search again", exact: true }).click();
      await settled(page, PAGE);
      assert.deepEqual(requests.at(-1), first("harbour"), "the first page, with the limit of a first page");
      assert.equal(requests.length, before + 3);
      assert.equal(await pill(page).count(), 0, "the rows are those of the new answer: nothing is announced");
      await done();
    }
  });

  await check("a live change: a relevance-ordered answer is announced and not reloaded, and Show reloads the loaded chain with one limit that its later pages keep; a replaced connection announces nothing, a lost one does; a column-ordered first page reloads in place; idle cards announce nothing", async () => {
    /** Records by offset: a cursor names where its page starts. */
    const chain = (answer, total) => (request) => {
      const from = request.cursor === null ? 0 : Number(request.cursor);
      const count = Math.min(request.limit, total - from);
      return { ...answer, total: answer.relevanceOrdered ? total : undefined, cursor: from + count < total ? String(from + count) : undefined, records: several(from, count, (n) => found(n, [MEANING], answer.relevanceOrdered)) };
    };
    {
      const { page, requests, live, done } = await open(listHash({ q: "harbour" }), { find: chain(HYBRID, 200) });
      await settled(page, PAGE);
      // The connection stayed live while it was replaced: no change can have been missed, and none is announced.
      await live.replace();
      assert.equal(await pill(page).count(), 0, "a replacement of a live connection is no change");
      assert.deepEqual(requests, [first("harbour")]);
      await live.change();
      await pill(page).waitFor();
      assert.deepEqual(requests, [first("harbour")], "an untouched first page in relevance order is not reloaded by itself");
      await pill(page).click();
      await until(() => requests.length === 2, "Show reloads");
      await settled(page, PAGE);
      assert.deepEqual(requests.at(-1), first("harbour"));
      assert.equal(await pill(page).count(), 0);
      await toEnd(page);
      await settled(page, 2 * PAGE);
      assert.deepEqual(requests.at(-1), first("harbour", { cursor: "20" }));
      await live.change();
      await pill(page).waitFor();
      assert.equal(requests.length, 3);
      await pill(page).click();
      await until(() => requests.length === 4, "Show reloads the chain");
      await settled(page, 2 * PAGE);
      assert.deepEqual(requests.at(-1), first("harbour", { limit: 2 * PAGE }), "the loaded chain in one page");
      await toEnd(page);
      await settled(page, 4 * PAGE);
      assert.deepEqual(requests.at(-1), first("harbour", { limit: 2 * PAGE, cursor: "40" }), "a cursor is used with the limit of its chain");
      assert.equal(await pill(page).count(), 0);
      // The connection was lost for a time: changes may have been missed, which is announced.
      await live.drop();
      await pill(page).waitFor();
      assert.equal(requests.length, 5, "and still not reloaded by itself");
      await done();
    }
    {
      const { page, requests, live, done } = await open(listHash({ q: "type:fact" }), { find: chain(NO_TEXT, 3) });
      await settled(page, 3);
      const loaded = requests.length;
      await live.change();
      await until(() => requests.length === loaded + 1, "the column-ordered first page reloads in place");
      assert.deepEqual(requests.at(-1), first("type:fact"));
      await settled(page, 3);
      assert.equal(await pill(page).count(), 0);
      await done();
    }
    {
      const { page, requests, live, done } = await open("#/search", { find: chain(HYBRID, 3) });
      await shown(page).locator('[data-empty="idle"]').waitFor();
      await live.change();
      assert.equal(await pill(page).count(), 0);
      assert.deepEqual(requests, []);
      await done();
    }
  });

  await check("a view without an answer: a retained answer shown again counts only the events that qualify; an announcement of a pending first page goes when the page fails; a failed view asks again at every live event; invalid-query on a later page or a reload clears the result", async () => {
    const few = (answer) => ({ ...answer, total: answer.relevanceOrdered ? 3 : undefined, cursor: undefined, records: several(0, 3, (n) => found(n, [MEANING], answer.relevanceOrdered)) });
    {
      const { page, requests, live, done } = await open(listHash({ q: "harbour" }), { find: () => few(HYBRID) });
      await showing(page, "harbour");
      await input(page).fill("other");
      await input(page).press("Enter");
      await asked(requests, first("other"));
      await showing(page, "other");
      // The answer for "harbour" is retained. A connection that stayed live is replaced meanwhile.
      await live.replace();
      await page.goBack();
      await showing(page, "harbour");
      assert.equal(requests.length, 2, "the retained answer is shown without asking again");
      assert.equal(await pill(page).count(), 0, "no change was missed while it was retained");
      await page.goForward();
      await showing(page, "other");
      await live.change();
      await pill(page).waitFor();
      await page.goBack();
      await showing(page, "harbour");
      await pill(page).waitFor();
      assert.equal(requests.length, 2, "a record changed while it was retained: announced, not reloaded");
      await done();
    }
    {
      let fail;
      const pending = new Promise((resolve) => { fail = () => resolve({ outage: true }); });
      const { page, live, done } = await open(listHash({ q: "harbour" }), { find: () => pending });
      await shown(page).locator("[data-skeleton]").waitFor();
      await live.change();
      await pill(page).waitFor();
      fail();
      await shown(page).getByText("Records could not be loaded").waitFor();
      assert.equal(await pill(page).count(), 0, "the announcement goes with the first page that failed");
      await done();
    }
    {
      let refuse = true;
      const { page, requests, live, done } = await open(listHash({ q: "mode:semantic harbour" }), { find: () => refuse ? { refusal: NOT_CONFIGURED } : few({ ...HYBRID, mode: "Semantic", defaulted: false }) });
      await notice(page, "unavailable").waitFor();
      let before = requests.length;
      await live.replace();
      await until(() => requests.length > before, "a failed view asks again on a resynchronisation");
      before = requests.length;
      await live.change();
      await until(() => requests.length > before, "and on a changed record");
      assert.equal(await pill(page).count(), 0);
      assert.equal(await notice(page, "unavailable").count(), 1);
      refuse = false;
      await live.change();
      await settled(page, 3);
      assert.equal(await notice(page, "unavailable").count(), 0, "the answer arrives without the reader asking");
      await done();
    }
    {
      const spans = [{ message: "a semantic or hybrid query has at most 8 search texts; use mode:lexical for more", start: 0, end: 7 }];
      let invalid = false;
      const { page, requests, live, done } = await open(listHash({ q: "harbour" }), { find: (request) => request.cursor !== null || invalid ? { diagnostics: spans }
        : { ...HYBRID, total: 200, cursor: "second", records: several(0, PAGE, (n) => found(n, [MEANING], true)) } });
      await settled(page, PAGE);
      await toEnd(page);
      const failure = shown(page).getByRole("alert").filter({ hasText: "Invalid search query." });
      await failure.waitFor();
      assert.match(await failure.innerText(), /position 1: a semantic or hybrid query has at most 8 search texts/);
      assert.equal(await failure.locator(".diag-span").innerText(), "harbour", "the span is drawn on the applied text");
      assert.equal((await keys(page)).length, 0, "the result is cleared");
      assert.equal(await counter(page).innerText(), "Query not applied");
      assert.equal(await shown(page).locator(".list-foot").count(), 0, "and its continuation");
      await shown(page).getByRole("button", { name: "Search", exact: true }).click();
      await settled(page, PAGE);
      invalid = true;
      await live.change();
      await pill(page).click();
      await failure.waitFor();
      assert.equal((await keys(page)).length, 0, "a reload that is refused clears the result too");
      assert.equal(await pill(page).count(), 0);
      assert.equal(await modeLine(page).count(), 0);
      await done();
    }
  });

  await check("the first verification of the connection is no event that qualifies for a retained answer; a view whose search failed asks again exactly once at a resynchronisation, also at the first one and when scrolled, and announces nothing; a server that refuses every continuation receives exactly the requests the reader's actions cause", async () => {
    const few = (answer) => ({ ...answer, total: answer.relevanceOrdered ? 3 : undefined, cursor: undefined, records: several(0, 3, (n) => found(n, [MEANING], answer.relevanceOrdered)) });
    {
      // Settle A, apply B, then the connection is verified for the first time, then Back.
      const { page, requests, live, done } = await open(listHash({ q: "harbour" }), { find: () => few(HYBRID), heldLive: true, quietNetwork: true });
      await showing(page, "harbour");
      await input(page).fill("other");
      await input(page).press("Enter");
      await asked(requests, first("other"));
      await showing(page, "other");
      await live.verify();
      await page.goBack();
      await showing(page, "harbour");
      assert.equal(await pill(page).count(), 0, "the first verification after the load announces nothing on a retained answer");
      assert.equal(requests.length, 2);
      await done();
    }
    {
      const { page, requests, live, done } = await open(listHash({ q: "harbour" }), { find: () => ({ outage: true }), heldLive: true, quietNetwork: true, viewport: { width: 1440, height: 320 } });
      await shown(page).getByText("Records could not be loaded").waitFor();
      await frames(page);
      assert.equal(requests.length, 1, "nothing is asked again without an event");
      await live.verify();
      await until(() => requests.length >= 2, "the failed view asks again at the first resynchronisation");
      await shown(page).getByText("Records could not be loaded").waitFor();
      await frames(page);
      assert.equal(requests.length, 2, "exactly one request more");
      await live.replace();
      await until(() => requests.length >= 3, "and at a later one");
      await frames(page);
      assert.equal(requests.length, 3, "exactly one request more");
      await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
      assert.ok(await page.evaluate(() => window.scrollY > 0), "the failed view is scrolled below its top");
      await live.replace();
      await until(() => requests.length >= 4, "also when it is scrolled");
      await frames(page);
      assert.equal(requests.length, 4, "exactly one request more");
      assert.equal(await pill(page).count(), 0, "a view without an answer announces nothing");
      await done();
    }
    {
      // Every first page comes with a cursor; every continuation is refused.
      const { page, requests, done } = await open(listHash({ q: "harbour" }), { quietNetwork: true, find: (request) => request.cursor !== null ? { refusal: EMBEDDING_FAILED }
        : { ...HYBRID, total: 200, cursor: "second", records: several(0, PAGE, (n) => found(n, [MEANING], true)) } });
      const refusal = notice(page, "unavailable");
      const again = refusal.getByRole("button", { name: "Search again", exact: true });
      const chain = [first("harbour"), first("harbour", { cursor: "second" })];
      await settled(page, PAGE);
      await toEnd(page);
      await refusal.waitFor();
      await toEnd(page);
      await frames(page);
      assert.deepEqual(requests, chain, "the reader's scroll asked for the next page once");
      await again.click();
      await until(() => requests.length >= 3, "Search again asks for the first page");
      await settled(page, PAGE);
      assert.equal(await refusal.count(), 0);
      await toEnd(page);
      await refusal.waitFor();
      await toEnd(page);
      await frames(page);
      assert.deepEqual(requests, [...chain, ...chain], "each action of the reader caused one request, and the refusals none");
      assert.equal((await keys(page)).length, PAGE);
      await done();
    }
  });

  await check("the end of a relevance-ordered chain: the counter says that all records are loaded when the last page's total is the number loaded, and names the total beside the loaded count when it is another number: a record was inserted behind the cursor, or a loaded one left the result", async () => {
    /** A chain of 41 records in three pages; `last` is the total its last page reports. */
    const chain = (last) => (request) => request.cursor === null ? { ...HYBRID, total: 41, cursor: "20", records: several(0, PAGE, (n) => found(n, [MEANING], true)) }
      : request.cursor === "20" ? { ...HYBRID, total: 41, cursor: "40", records: several(PAGE, PAGE, (n) => found(n, [MEANING], true)) }
      : { ...HYBRID, total: last, cursor: undefined, records: [found(2 * PAGE, [MEANING], true)] };
    for (const [last, said] of [[41, "All 41 records loaded"], [42, "42 records · 41 loaded"], [40, "40 records · 41 loaded"]]) {
      const { page, requests, done } = await open(listHash({ q: "harbour" }), { quietNetwork: true, find: chain(last) });
      await settled(page, PAGE);
      assert.equal(await counter(page).innerText(), "41 records · 20 loaded");
      await toEnd(page);
      await settled(page, 2 * PAGE);
      await toEnd(page);
      await settled(page, 2 * PAGE + 1);
      assert.equal(await shown(page).locator("[data-list-end]").innerText(), "End of list · 41 records");
      assert.equal(await counter(page).innerText(), said, `the last page's total is ${last}`);
      assert.deepEqual(requests, [first("harbour"), first("harbour", { cursor: "20" }), first("harbour", { cursor: "40" })]);
      await done();
    }
  });

  await check("an empty result of a query the structural gate accepts offers Include archived exactly when the server's default for archived records applies to the query: the text archived: in a string or in another term's value does not hide it; an archived: predicate or status:archived, at any depth, does", async () => {
    // No reload of its own may take the empty result away between the wait for it and the reading of its buttons.
    const { page, requests, done } = await open(listHash({ q: "harbour" }), { quietNetwork: true, find: () => ({ ...NO_TEXT, cursor: undefined, records: [] }) });
    const state = shown(page).locator('[data-empty="no-matches"]');
    /** Resolves when the empty result of `query` is drawn: it names the applied query, so it is not the one of the query before, also when `query` was applied earlier. */
    const emptyOf = (query) => page.waitForFunction((text) => [...document.querySelectorAll('[data-empty="no-matches"]')].some((empty) =>
      empty.getClientRects().length > 0 && empty.querySelector("code").textContent === text), query);
    /** The buttons of the empty result of `query`, applied through the field; applying it asks for its first page, once. */
    const offered = async (query) => {
      const before = requests.length;
      await input(page).fill(query);
      await input(page).press("Enter");
      await emptyOf(query);
      assert.deepEqual(requests.slice(before), [first(query)], `what applying ${JSON.stringify(query)} asks for`);
      return state.getByRole("button").allInnerTexts();
    };
    await emptyOf("harbour");
    assert.deepEqual(requests, [first("harbour")]);
    assert.deepEqual(await state.getByRole("button").allInnerTexts(), ["Clear query", "Include archived", "Query syntax"]);
    for (const query of ['"archived: yes"', "tag:x\u00a0archived:true", "tag: archived:true", 'tag:"status:archived"', "status:Archived"])
      assert.deepEqual(await offered(query), ["Clear query", "Include archived", "Query syntax"], `the default applies to ${JSON.stringify(query)}`);
    for (const query of ["status:archived", "type:fact archived:false", "(type:fact OR -archived:true)", '"x"archived:true', 'NOT status:"archived"'])
      assert.deepEqual(await offered(query), ["Clear query", "Query syntax"], `${JSON.stringify(query)} selects by archive state`);
    // The offer conjoins the selector with the whole applied query and applies it.
    assert.deepEqual(await offered('"archived: yes"'), ["Clear query", "Include archived", "Query syntax"]);
    const before = requests.length;
    await state.getByRole("button", { name: "Include archived", exact: true }).click();
    const included = '("archived: yes") archived:"all"';
    await emptyOf(included);
    assert.deepEqual(requests.slice(before), [first(included)], "the offer asks for the first page of the conjoined query, once");
    assert.deepEqual(await state.getByRole("button").allInnerTexts(), ["Clear query", "Query syntax"]);
    await done();
  });

  await check("an old Search link becomes one visible query, once: the old text in parentheses, project, archived and the mode as terms, and a text that holds a directive as it is, the terms after it; one that cannot be composed runs nothing and says so", async () => {
    const migrated = "(harbour notes) project:ops archived:all mode:semantic";
    {
      const chosen = "mode:lexical harbour";
      const { page, requests, done } = await open(`#/search?${new URLSearchParams({ q: "harbour notes", mode: "semantic", project: "ops", archived: "true" })}`,
        { find: (request) => request.query === chosen ? { ...HYBRID, mode: "Lexical", defaulted: false, nearestPerText: undefined, total: 2, cursor: undefined, records: several(0, 2, (n) => found(n, [WORDS], true)) }
          : { ...HYBRID, mode: "Semantic", defaulted: false, total: 1, cursor: undefined, records: [found(0, [MEANING], true)] } });
      await settled(page, 1);
      assert.equal(hash(page), searchHash(migrated), "the address is rewritten to the route of the query");
      assert.equal(await notice(page, "earlier-search").count(), 1);
      assert.equal(await input(page).inputValue(), migrated);
      assert.deepEqual(requests, [first(migrated)]);
      assert.equal(await modeLine(page).innerText(), "Mode semantic (chosen) · the 100 nearest in meaning");
      assert.equal(await shown(page).getByRole("group", { name: "Search mode" }).count() + await shown(page).getByRole("checkbox").count(), 0, "no control beside the field");
      // A reload reads the rewritten address: the same query and mode, asked again; it is no link of the earlier Search.
      await page.reload();
      await showingRows(page, migrated, "section.retrieve", 1);
      assert.equal(hash(page), searchHash(migrated));
      assert.deepEqual(requests, [first(migrated), first(migrated)]);
      assert.equal(await modeLine(page).innerText(), "Mode semantic (chosen) · the 100 nearest in meaning");
      assert.equal(await notice(page, "earlier-search").count(), 0);
      // Back and Forward between the migrated query and a query that names its mode restore each with its answer.
      await input(page).fill(chosen);
      await input(page).press("Enter");
      await showingRows(page, chosen, "section.retrieve", 2);
      await page.goBack();
      await showingRows(page, migrated, "section.retrieve", 1);
      assert.equal(await modeLine(page).innerText(), "Mode semantic (chosen) · the 100 nearest in meaning");
      await page.goForward();
      await showingRows(page, chosen, "section.retrieve", 2);
      assert.equal(hash(page), searchHash(chosen));
      assert.equal(await modeLine(page).innerText(), "Mode lexical (chosen) · records containing every word");
      assert.deepEqual(requests, [first(migrated), first(migrated), first(chosen)], "Back and Forward show the answers the view holds");
      // Forward to the migrated query: it is applied again, left by Back and returned to by Forward.
      await input(page).fill(migrated);
      await input(page).press("Enter");
      await showingRows(page, migrated, "section.retrieve", 1);
      await page.goBack();
      await showingRows(page, chosen, "section.retrieve", 2);
      await page.goForward();
      await showingRows(page, migrated, "section.retrieve", 1);
      assert.equal(hash(page), searchHash(migrated));
      assert.equal(await input(page).inputValue(), migrated);
      assert.equal(await modeLine(page).innerText(), "Mode semantic (chosen) · the 100 nearest in meaning");
      assert.equal(await notice(page, "earlier-search").count(), 0);
      assert.deepEqual(requests, [first(migrated), first(migrated), first(chosen), first(migrated)], "one request for the Search; Back and Forward show the answers the view holds");
      await page.goBack();
      await showingRows(page, chosen, "section.retrieve", 2);
      await page.reload();
      await showingRows(page, chosen, "section.retrieve", 2);
      assert.equal(await input(page).inputValue(), chosen, "a reload restores the chosen query");
      assert.equal(await modeLine(page).innerText(), "Mode lexical (chosen) · records containing every word");
      assert.deepEqual(requests.at(-1), first(chosen));
      await done();
    }
    {
      // The text was words to the earlier Search and is an attribute term to the query language: the view says so.
      const { page, requests, done } = await open("#/search?q=type%3Atodo&mode=lexical", { find: () => ({ ...NO_TEXT, cursor: undefined, records: [found(0, [], false)] }) });
      await settled(page, 1);
      assert.equal(await input(page).inputValue(), "(type:todo) mode:lexical");
      assert.equal(hash(page), searchHash("(type:todo) mode:lexical"));
      assert.deepEqual(requests, [first("(type:todo) mode:lexical")], "shown and run as the query it now is");
      const told = notice(page, "earlier-search");
      assert.match(await told.innerText(), /made for the earlier Search[\s\S]*now read as a query/);
      await input(page).fill("type:fact");
      await input(page).press("Enter");
      await asked(requests, first("type:fact"));
      await showing(page, "type:fact");
      assert.equal(await told.count(), 0, "a query the reader applies is the reader's own");
      await done();
    }
    {
      // A text in which the query language reads a directive is never put into parentheses (R43): the terms stand after it.
      const migrated = "mode:lexical needle project:p";
      const { page, requests, done } = await open("#/search?q=mode%3Alexical+needle&project=p",
        { find: () => ({ ...HYBRID, mode: "Lexical", defaulted: false, nearestPerText: undefined, total: 1, cursor: undefined, records: [found(0, [WORDS], true)] }) });
      await settled(page, 1);
      assert.equal(await input(page).inputValue(), migrated);
      assert.equal(hash(page), searchHash(migrated));
      assert.deepEqual(requests, [first(migrated)], "the directive is at the top level of what is asked");
      assert.equal(await modeLine(page).innerText(), "Mode lexical (chosen) · records containing every word");
      assert.equal(await notice(page, "earlier-search").count(), 1);
      await done();
    }
    {
      // The notice is decided by the arrival: the old link is opened while the route of its query is already shown.
      const { page, done } = await open(searchHash("(type:todo) mode:lexical"), { find: () => ({ ...NO_TEXT, cursor: undefined, records: [found(0, [], false)] }) });
      await showing(page, "(type:todo) mode:lexical");
      const told = notice(page, "earlier-search");
      assert.equal(await told.count(), 0);
      await page.evaluate(() => { location.hash = "#/search?q=type%3Atodo&mode=lexical"; });
      await told.waitFor();
      assert.equal(hash(page), searchHash("(type:todo) mode:lexical"));
      await done();
    }
    {
      const { page, requests, done } = await open(`#/search?${new URLSearchParams({ q: '"unfinished phrase', mode: "lexical" })}`, { find: () => ({ ...HYBRID, records: [] }) });
      const failure = shown(page).getByRole("alert");
      await failure.waitFor();
      assert.match(await failure.innerText(), /Cannot safely migrate legacy URL filters into this query\. No search was run\. Open Search to reset/);
      assert.equal(await input(page).inputValue(), '"unfinished phrase');
      assert.equal(await counter(page).innerText(), "Not loaded");
      assert.equal(await shown(page).getByRole("button", { name: "Search", exact: true }).isDisabled(), true);
      await frames(page);
      assert.deepEqual(requests, []);
      await done();
    }
  });

  await check("a query that find refuses shows the server's diagnostics on the applied text and nothing as its result", async () => {
    const text = "a b c d e f g h i";
    const { page, done } = await open(searchHash(text), { find: () => ({ diagnostics: [{ message: "a semantic or hybrid query has at most 8 search texts; use mode:lexical for more", start: 16, end: 17 }] }) });
    const failure = shown(page).getByRole("alert").filter({ hasText: "Invalid search query." });
    await failure.waitFor();
    assert.match(await failure.innerText(), /position 17: a semantic or hybrid query has at most 8 search texts; use mode:lexical for more/);
    assert.equal(await failure.locator(".diag-span").innerText(), "i");
    assert.equal(await counter(page).innerText(), "Query not applied");
    assert.equal((await keys(page)).length, 0);
    assert.equal(await modeLine(page).count(), 0);
    await done();
  });
} finally { if (browser) await browser.close(); await vite.close(); }
console.log(`# ${results.length} checks; ${failures} failures; 0 skipped`);
process.exit(failures === 0 ? 0 : 1);
