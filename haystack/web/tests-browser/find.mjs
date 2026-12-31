// Behavioral blackbox: the unified search of the dashboard on the real operation (find specification, section 14 and
// case J2 of docs/drafts/20261204-2350-haystack-find-spec.md) — the built dashboard (web/dist) served by the selected
// Scala/native server, pinned Chromium. Two servers with their own owned databases: one with a loopback STUB embedding
// endpoint started here (embedding-stub.mjs: deterministic vectors, requests recorded, no external network) and one
// lexical-only. The stub's outage is a real stop of its listener. Records are seeded through the authenticated public
// API. What a view asks and draws for every answer is find-controlled.mjs; here the answers are the server's.
// The leg ends with the Models view on the same two servers (models-scenarios.mjs): by then the configured one has
// embedded, answered and met an outage, which is what that view shows.
// Runs alone (after `npm run build`):
//   HAYSTACK_SERVER_COMMAND=… HAYSTACK_CHROMIUM=… HAYSTACK_TEST_PG=… HAYSTACK_FIXTURE_ADMIN_AUTHORIZED=1 \
//     node --import ../scripts/register-generated.mjs tests-browser/find.mjs
import assert from "node:assert/strict";
import os from "node:os";
import path from "node:path";
import { isDeepStrictEqual } from "node:util";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { createHash, randomBytes } from "node:crypto";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright-core";
import { prerequisites } from "./prerequisites.mjs";
import { writePasswordHash } from "./credentials.mjs";
import { ownedDatabase, configFor, atomicConfig, startServer, stopServer, publicClient, freePort } from "./native.mjs";
import { startEmbeddingStub, stubEmbeddingConfig, QUERY_PREFIX, STUB_MODEL } from "./embedding-stub.mjs";
import { modelsScenarios } from "./models-scenarios.mjs";
import { decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from "../../generated/typescript/BaboonSharedRuntime.ts";
import { requestValue } from "./wire.mjs";
import { RetrievalMode, RetrieveRequest, RetrieveResult } from "../../generated/typescript/haystack/api/index.ts";

const PAGE = 20;
/** The harbour notes of the configured server: each has the word, the tag and the project. */
const HARBOUR = 25;
/** Its records that are not archived. Fewer than the 100 nearest a search text takes: by meaning each of them is found. */
const VISIBLE = HARBOUR + 2;
/** Its records that contain the word "harbour" (the archived one excluded). */
const LEXICAL = HARBOUR + 1;
/** The records of the lexical-only server that contain the word. */
const PLAIN = 4;
/** An excerpt is at most this long (find specification R34). */
const EXCERPT_CHARS = 240;
const DESKTOP = { width: 1440, height: 900 };
/** Bound on waiting for the worker to publish (or re-publish) the seeded records; state is polled, not slept on. */
const INDEXING_DEADLINE_MS = 60000;
const POLL_MS = 100;
const NOT_CONFIGURED = "semantic retrieval is not configured; lexical-only capability";
const EMBEDDING_FAILED = "query embedding failed";
const lexicalNotice = (reason) => `Hybrid search is not available on this server: ${reason}; showing lexical results`;
const HYBRID_LINE = "Mode hybrid (default) · records containing every word, and the 100 nearest in meaning";
/** The score of a record that is the nearest in meaning of one search text and has none of its words (R19: rank 1). */
const RANK_ONE = "0.016393442622950819672131147541";
const MODIFIED = { field: "modified-at", direction: "desc" };
const webRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");

await prerequisites("main");

let dir; let stub; let browser;
const databases = []; const backends = [];
const cleanup = async () => {
  if (browser) await browser.close();
  for (const backend of backends) await stopServer(backend);
  for (const database of databases) await database.close();
  if (stub) await stub.close();
  if (dir) await rm(dir, { recursive: true, force: true });
};
process.once("SIGTERM", () => { void cleanup().finally(() => process.exit(143)); });
let failures = 0;
const results = [];
async function check(name, run) {
  console.log(`# check - ${name}`);
  try {
    await run();
    results.push(name);
    console.log(`ok - ${name}`);
  } catch (error) {
    failures++;
    console.log(`FAIL - ${name}: ${String(error.message).split("\n")[0]}`);
    console.error(error);
  }
}

try {
  dir = await mkdtemp(path.join(os.tmpdir(), "haystack-find-"));
  stub = await startEmbeddingStub();
  const password = randomBytes(32).toString("base64url");
  await writePasswordHash(path.join(dir, "human.password"), password);
  const agentToken = randomBytes(32).toString("base64url");
  await writeFile(path.join(dir, "agent.sha"), createHash("sha256").update(agentToken, "ascii").digest("hex") + "\n");
  /** One server with its own database; `embedding` null is lexical-only. */
  async function server(name, embedding) {
    const database = await ownedDatabase({ connectionString: process.env.HAYSTACK_TEST_PG, dir });
    databases.push(database);
    const port = await freePort();
    const base = `http://127.0.0.1:${port}`;
    const auth = {
      activityProjectId: "agent-activity",
      users: [
        { id: "op", type: "human", displayName: "Op", enabled: true, login: "op", passwordHashFile: path.join(dir, "human.password"), tokens: [] },
        { id: "agent", type: "agent", displayName: "Agent", tokens: [{ id: "default", hashFile: path.join(dir, "agent.sha") }] },
      ],
      cookieSecure: true, allowedHosts: ["127.0.0.1"], allowedOrigins: [base], insecureHttpOrigins: [base], rateLimit: { windowMs: 60000, max: 6000 },
    };
    const config = await configFor({ database: database.runtime, port, webRoot: path.join(webRoot, "dist"), auth });
    config.retrieval.embedding = embedding;
    const configFile = path.join(dir, `${name}.json`);
    await atomicConfig(configFile, config);
    backends.push(await startServer(configFile, port, path.join(dir, `${name}.log`)));
    return { base, client: publicClient(base, agentToken) };
  }
  const configured = await server("configured", await stubEmbeddingConfig(stub, dir));
  const lexicalOnly = await server("lexical-only", null);
  let requests = 0;
  const rid = () => `0193e8d5-6f5c-7a1b-8c2d-${String(++requests).padStart(12, "0")}`;
  const docOf = (over) => JSON.stringify({ title: "t", description: "d", fields: {}, type: "fact", status: "actual", importance: "low", "human-attention": "cleared", links: [], tags: [], ...over });
  /** The records each server was given: what its index is to hold, since the one account that writes allows indexing. */
  const written = new Map();
  const put = (target, key, over) => { written.set(target, (written.get(target) ?? 0) + 1); return target.client.put({ key, documentJson: docOf(over), expectedRevision: 0, requestId: rid() }); };
  const note = (index) => `harbour:note-${String(index).padStart(2, "0")}`;
  // Written in this order: of the records that are not archived the newest is fleet:car, then notes:markup, then the notes from the last to the first.
  for (let index = 0; index < HARBOUR; index++) {
    await put(configured, note(index), { title: `Harbour note ${index}`, description: "Crane schedule for the harbour", tags: ["harbour"] });
  }
  await put(configured, "notes:markup", { title: "Escaping <b>markup</b> in harbour notes", description: "<i>harbour</i> & <script>notes</script>" });
  await put(configured, "fleet:car", { title: "Company car pool", description: "Booking the car for site visits" });
  await put(configured, "notes:old", { title: "Archived harbour plan", status: "archived" });
  for (const index of [1, 2, 3]) await put(lexicalOnly, `harbour:plain-${index}`, { title: `Harbour plain ${index}`, description: "Lexical only" });
  // Only its description matches: the evidence is that long text, shown as a bounded excerpt.
  await put(lexicalOnly, "notes:long", { title: "Long plain", description: `harbour ${"long evidence ".repeat(40)}` });

  /** The configured server's own answer (agent token): `pending` of the whole scope. */
  async function pending(project) {
    const response = await fetch(`${configured.base}/api/v1/retrieve`, { method: "POST", signal: AbortSignal.timeout(15000),
      headers: { Accept: UEBA_MEDIA_TYPE, "Content-Type": UEBA_MEDIA_TYPE, "X-Haystack-Version": "1.0.0", Authorization: `Bearer ${agentToken}` },
      body: encodeUeba(RetrieveRequest.binCodec(), new RetrieveRequest("harbour", RetrievalMode.Hybrid, project, true, 0, 1)) });
    assert.equal(response.status, 200);
    assert.equal(response.headers.get("Content-Type"), UEBA_MEDIA_TYPE);
    return decodeUeba(RetrieveResult.binCodec(), new Uint8Array(await response.arrayBuffer())).pending;
  }
  async function indexed(project) {
    const deadline = Date.now() + INDEXING_DEADLINE_MS;
    while ((await pending(project)) !== 0n) {
      assert.ok(Date.now() < deadline, "the worker publishes the seeded records within the deadline");
      await new Promise((resolve) => setTimeout(resolve, POLL_MS));
    }
  }
  await indexed(undefined);

  browser = await chromium.launch({ executablePath: process.env.HAYSTACK_CHROMIUM, args: ["--no-sandbox", "--no-proxy-server"] });
  /** The view shown: lists of other routes and Search stay mounted, hidden. */
  const shown = (page) => page.locator("section.browse, section.retrieve").filter({ visible: true });
  const input = (page) => shown(page).getByRole("combobox", { name: "Query", exact: true });
  const searchButton = (page) => shown(page).getByRole("button", { name: "Search", exact: true });
  const counter = (page) => shown(page).locator(".viewbar-meta");
  const modeLine = (page) => shown(page).locator(".retrieve-summary");
  /** The results of the view shown, by their accessible region: the table of a list, the cards of Search. */
  const rows = (page) => shown(page).getByRole("region", { name: "Record results", exact: true });
  const cards = (page) => shown(page).getByRole("region", { name: "Search results", exact: true });
  const region = (page) => shown(page).getByRole("region", { name: /^(Record|Search) results$/ });
  /** A notice by its role and its kind: the lexical, the pending and the earlier-Search notice are statuses, a refusal is an alert. */
  const status = (page, kind) => shown(page).getByRole("status").and(shown(page).locator(`[data-notice="${kind}"]`));
  const refusalNotice = (page) => shown(page).getByRole("alert").and(shown(page).locator('[data-notice="unavailable"]'));
  /** Any notice of a kind, whatever its role: for a check that none is shown. */
  const noticed = (page, kind) => shown(page).locator(`[data-notice="${kind}"]`);
  /** The announcement of a change: a control inside a live status. */
  const pill = (page) => shown(page).getByRole("status").getByRole("button", { name: "Records changed · Show", exact: true });
  const orderGroup = (page) => shown(page).getByRole("group", { name: "Result order", exact: true });
  const order = (page) => orderGroup(page).getByRole("button").evaluateAll((buttons) => buttons.map((button) => [button.textContent, button.getAttribute("aria-pressed")]));
  const sorted = (page) => shown(page).locator("th[aria-sort]").evaluateAll((cells) => cells.map((cell) => [cell.innerText, cell.getAttribute("aria-sort")]));
  const presentation = (page, name) => page.getByRole("group", { name: "Presentation", exact: true }).getByRole("link", { name, exact: true });
  const options = (page) => page.getByRole("listbox", { name: "Query suggestions" }).getByRole("option");
  const keys = (page) => region(page).locator("tbody tr[data-row-id], li[data-hit-key]").evaluateAll((rows) => rows.map((row) => row.dataset.rowId ?? row.dataset.hitKey));
  const card = (page, key) => cards(page).locator(`li[data-hit-key="${key}"]`);
  /** The kinds of the evidence lines of each card, in the cards' order. */
  const cardEvidence = (page) => cards(page).locator("li[data-hit-key]").evaluateAll((cards) => cards.map((element) => [...element.querySelectorAll(".hit-row-evidence")].map((line) => line.dataset.match)));
  /** The exact score texts of the cards, in their order. */
  const scores = (page) => cards(page).locator("li[data-hit-key] .hit-row-score").evaluateAll((elements) => elements.map((element) => element.title.replace(/^score /, "")));
  const hash = (page) => new URL(page.url()).hash;
  const listHash = (params) => `#/browse?${new URLSearchParams(params)}`;
  const searchHash = (query) => `#/search?${new URLSearchParams({ q: query })}`;
  const toEnd = (page) => page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
  const frames = (page) => page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
  /** The view of `kind` is shown and settled on `query` with `rows` rows or cards: its field holds the query and nothing is in flight. */
  const showing = (page, kind, query, count) => page.waitForFunction(([selector, text, count]) => [...document.querySelectorAll(selector)].some((view) =>
    view.getClientRects().length > 0 && view.getAttribute("aria-busy") === "false" && view.querySelector('input[role="combobox"]').value === text
      && view.querySelectorAll('[role="region"] tbody tr[data-row-id], [role="region"] li[data-hit-key]').length === count), [kind, query, count]);
  const LIST = "section.browse";
  const CARDS = "section.retrieve";
  /** The view shown is settled with `rows` rows or cards of an answer in `mode` (a generated `RetrievalMode` name). */
  const answered = (page, mode, count) => page.waitForFunction(([wanted, expected]) => [...document.querySelectorAll("section.browse, section.retrieve")].some((view) =>
    view.getClientRects().length > 0 && view.getAttribute("aria-busy") === "false" && view.querySelector(`[data-effective-mode="${wanted}"]`) !== null
      && view.querySelectorAll('[role="region"] tbody tr[data-row-id], [role="region"] li[data-hit-key]').length === expected), [mode, count]);
  /** What a view without a column in force asks for a first page (R41): every member of the request. */
  const first = (query, over = {}) => ({ query, limit: PAGE, cursor: null, sort: MODIFIED, preferRelevance: true, evidence: true, ...over });
  /** A page of the same chain after its first: the cursor is the server's. */
  const later = (request, query) => typeof request.cursor === "string" && isDeepStrictEqual({ ...request, cursor: null }, first(query));
  /**
   * A signed-in page on `base`; requests of the unified search are recorded as the page sends them; `done` asserts no
   * native dialogs or page errors. Chromium reports a change of its network estimate shortly after a load, at which the
   * dashboard replaces its live connection and a view whose search failed asks again: with `quietNetwork` that source of
   * events is taken away, for a journey that counts the requests of a failed view.
   */
  async function open(base, route, { quietNetwork }) {
    const context = await browser.newContext({ viewport: DESKTOP });
    if (quietNetwork) await context.addInitScript(() => { Object.defineProperty(Navigator.prototype, "connection", { get: () => undefined }); });
    await context.addInitScript(() => {
      window.nativeDialogs = [];
      for (const name of ["alert", "confirm", "prompt"]) window[name] = (...args) => { window.nativeDialogs.push([name, ...args]); return null; };
      window.finds = [];
      window.analysed = [];
      const send = window.fetch.bind(window);
      window.fetch = (resource, init) => {
        if (String(resource).endsWith("/api/v1/find")) window.finds.push(Array.from(init.body));
        if (String(resource).endsWith("/api/v1/find-analyze")) window.analysed.push(Array.from(init.body));
        return send(resource, init);
      };
    });
    const page = await context.newPage();
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.on("dialog", (dialog) => { errors.push(`native dialog: ${dialog.message()}`); void dialog.dismiss(); });
    await page.goto(`${base}/${route}`);
    await page.getByLabel("Username", { exact: true }).fill("op");
    await page.getByLabel("Password", { exact: true }).fill(password);
    await page.getByRole("button", { name: "Sign in", exact: true }).click();
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    const done = async () => {
      assert.deepEqual(errors, [], "no page errors or native dialogs");
      assert.deepEqual(await page.evaluate(() => window.nativeDialogs), [], "window.alert/confirm/prompt are never called");
      await context.close();
    };
    return { page, done,
      finds: async () => (await page.evaluate(() => window.finds)).map((bytes) => requestValue("/api/v1/find", Uint8Array.from(bytes))),
      analysed: async () => (await page.evaluate(() => window.analysed)).map((bytes) => requestValue("/api/v1/find-analyze", Uint8Array.from(bytes)).query) };
  }
  /** The query embeddings the server asked the stub for since `from`. */
  const embedded = (from) => stub.requests.slice(from).flat().filter((text) => text.startsWith(QUERY_PREFIX)).map((text) => text.slice(QUERY_PREFIX.length));

  await check("attribute terms in Search: before a query nothing is asked; a query without search text is cards in column order with the description's beginning, no mode and no model call; an attribute term bounds a search by meaning", async () => {
    const { page, done, finds, analysed } = await open(configured.base, "#/search", { quietNetwork: true });
    await cards(page).locator('[data-empty="idle"]').waitFor();
    const nav = page.getByRole("navigation", { name: "Main navigation" });
    assert.deepEqual((await nav.getByRole("link").allTextContents()).slice(0, 2), ["Browse", "Search"]);
    assert.equal(await nav.getByRole("link", { name: "Search", exact: true }).getAttribute("aria-current"), "page");
    assert.deepEqual(await finds(), [], "nothing is asked before a query is applied");
    const queried = stub.requests.length;
    const attributes = "project:harbour tag:harbour";
    await input(page).fill(attributes);
    await input(page).press("Enter");
    await showing(page, CARDS, attributes, PAGE);
    assert.equal(hash(page), searchHash(attributes));
    assert.deepEqual(await analysed(), [attributes], "checked by find-analyze before it is applied");
    assert.deepEqual(await finds(), [first(attributes)], "one first page: the applied text and the cards' order, nothing else");
    assert.equal(await modeLine(page).innerText(), "No search text: ordered by Modified, newest first");
    assert.equal(await modeLine(page).getAttribute("data-effective-mode"), null, "a query without search text has no mode");
    assert.equal(await orderGroup(page).count(), 0);
    assert.deepEqual(await keys(page), Array.from({ length: PAGE }, (_, index) => note(HARBOUR - 1 - index)), "Modified, newest first");
    assert.equal(await cards(page).locator(".hit-row-score, .hit-row-evidence").count(), 0, "no score and no evidence without search text");
    assert.deepEqual(await cards(page).locator(".hit-row-description").allInnerTexts(), Array(PAGE).fill("Crane schedule for the harbour"));
    assert.equal(await counter(page).innerText(), `${PAGE} loaded · more available`);
    await toEnd(page);
    await showing(page, CARDS, attributes, HARBOUR);
    assert.equal(await counter(page).innerText(), `All ${HARBOUR} records loaded`);
    assert.equal(await region(page).locator("[data-list-end]").innerText(), `End of list · ${HARBOUR} records`);
    assert.deepEqual(embedded(queried), [], "no model is called for a query without search text");
    // No record has the word: the one record of the project is found by meaning (the stub maps "automobile" to "car").
    const bounded = "project:fleet automobile";
    await input(page).fill(bounded);
    await input(page).press("Enter");
    await answered(page, "Hybrid", 1);
    assert.equal(await modeLine(page).innerText(), HYBRID_LINE);
    assert.deepEqual(await keys(page), ["fleet:car"]);
    assert.deepEqual(await cardEvidence(page), [["meaning"]]);
    assert.match(await card(page, "fleet:car").locator(".hit-row-source").innerText(), /^(title|description) · revision 1$/);
    assert.deepEqual(await scores(page), [RANK_ONE]);
    assert.equal(await card(page, "fleet:car").locator(".hit-row-score").innerText(), `score ${RANK_ONE.slice(0, 6)}`);
    assert.equal(await counter(page).innerText(), "All 1 record loaded");
    assert.deepEqual(embedded(queried), ["automobile"], "the search text is embedded, the attribute term is not");
    await done();
  });

  await check("text and mode: in the list: search text is answered in relevance order with the mode line, the total and the first reason under each row; mode:lexical and mode:semantic, written from the keyboard, are served as chosen; Result order and a column heading give column order, Relevance gives relevance back", async () => {
    const queried = stub.requests.length;
    const { page, done, finds } = await open(configured.base, listHash({ q: "harbour" }), { quietNetwork: false });
    await answered(page, "Hybrid", PAGE);
    assert.equal(await modeLine(page).innerText(), HYBRID_LINE);
    assert.equal(await counter(page).innerText(), `${VISIBLE} records · ${PAGE} loaded`);
    assert.deepEqual(await sorted(page), [], "no column is marked under a relevance-ordered answer");
    assert.deepEqual(await order(page), [["Relevance", "true"], ["Modified", "false"]]);
    assert.deepEqual(await finds(), [first("harbour")]);
    assert.equal(await noticed(page, "lexical").count(), 0);
    assert.equal(await noticed(page, "pending").count(), 0, "every record in scope is published");
    const matches = rows(page).locator("tbody tr .rec-match");
    assert.equal(await matches.count(), PAGE, "one line a row: its first reason");
    // The mode as a term, from the keyboard: the dashboard's completion of the directive.
    await input(page).focus();
    await input(page).press("End");
    await input(page).pressSequentially(" mode:");
    await options(page).filter({ hasText: "mode:semantic" }).waitFor();
    assert.deepEqual(await options(page).evaluateAll((items) => items.map((item) => item.firstChild.textContent)), ["mode:hybrid", "mode:lexical", "mode:semantic"]);
    await input(page).press("ArrowDown");
    await input(page).press("Enter");
    const lexical = "harbour mode:lexical ";
    assert.equal(await input(page).inputValue(), lexical);
    await input(page).press("Enter");
    await answered(page, "Lexical", PAGE);
    assert.equal(hash(page), listHash({ q: lexical }));
    assert.equal(await modeLine(page).innerText(), "Mode lexical (chosen) · records containing every word");
    assert.equal(await counter(page).innerText(), `${LEXICAL} records · ${PAGE} loaded`);
    assert.equal(await noticed(page, "lexical").count(), 0, "a chosen lexical search is no fallback");
    assert.ok((await matches.allInnerTexts()).every((line) => line.startsWith("Words · ")), "every row is found by its words");
    assert.deepEqual(await matches.first().locator("mark").allInnerTexts().then((marks) => marks.map((mark) => mark.toLowerCase())), ["harbour"]);
    // The inserter selects the value of the directive the draft holds: typing replaces it.
    await shown(page).getByRole("button", { name: "Add mode filter", exact: true }).click();
    await page.keyboard.type("semantic");
    const semantic = "harbour mode:semantic ";
    assert.equal(await input(page).inputValue(), semantic);
    await input(page).press("Enter");
    await answered(page, "Semantic", PAGE);
    assert.equal(await modeLine(page).innerText(), "Mode semantic (chosen) · the 100 nearest in meaning");
    assert.equal(await counter(page).innerText(), `${VISIBLE} records · ${PAGE} loaded`);
    assert.ok((await matches.allInnerTexts()).every((line) => line.startsWith("Meaning · ")), "every row is found by meaning");
    assert.deepEqual(embedded(queried), ["harbour", "harbour"], "the hybrid and the semantic answer each embedded the search text; the lexical one called no model");
    // Result order: Modified.
    await orderGroup(page).getByRole("button", { name: "Modified", exact: true }).click();
    await page.waitForFunction(() => document.querySelector('section.browse th[aria-sort="descending"]') !== null);
    await answered(page, "Semantic", PAGE);
    assert.equal(hash(page), listHash({ q: semantic, sort: "modified-at", direction: "desc" }));
    assert.deepEqual((await finds()).at(-1), first(semantic, { preferRelevance: false }));
    assert.deepEqual(await sorted(page), [["Modified", "descending"]]);
    assert.deepEqual(await order(page), [["Relevance", "false"], ["Modified ↓", "true"]]);
    assert.equal(await counter(page).innerText(), `${PAGE} loaded · more available`);
    assert.equal(await modeLine(page).innerText(), "Mode semantic (chosen) · the 100 nearest in meaning", "the mode still selects in column order");
    assert.deepEqual(await keys(page), ["fleet:car", "notes:markup", ...Array.from({ length: PAGE - 2 }, (_, index) => note(HARBOUR - 1 - index))], "the selected records, newest first");
    // A column heading.
    await shown(page).getByRole("button", { name: "Sort by Record", exact: true }).click();
    await page.waitForFunction(() => document.querySelector('section.browse th[aria-sort="ascending"]') !== null);
    await answered(page, "Semantic", PAGE);
    assert.equal(hash(page), listHash({ q: semantic, sort: "title", direction: "asc" }));
    assert.deepEqual((await finds()).at(-1), first(semantic, { preferRelevance: false, sort: { field: "title", direction: "asc" } }));
    assert.deepEqual(await order(page), [["Relevance", "false"], ["Record ↑", "true"]], "the second option names the column in force");
    assert.deepEqual((await rows(page).locator("tbody .cell-title").allTextContents()).slice(0, 3), ["Company car pool", "Escaping <b>markup</b> in harbour notes", "Harbour note 0"]);
    // Relevance.
    await orderGroup(page).getByRole("button", { name: "Relevance", exact: true }).click();
    await page.waitForFunction(() => document.querySelector("section.browse th[aria-sort]") === null);
    await answered(page, "Semantic", PAGE);
    assert.equal(hash(page), listHash({ q: semantic }));
    assert.deepEqual((await finds()).at(-1), first(semantic));
    assert.equal(await counter(page).innerText(), `${VISIBLE} records · ${PAGE} loaded`);
    await done();
  });

  await check("List and Cards are two presentations of one query: the cards of the list's query come in the list's order with their scores and one line a reason, escaped and bounded, to an end marker; a card opens its record and Back restores the cards; the list of a preset carries its expression", async () => {
    const { page, done, finds } = await open(configured.base, listHash({ q: "harbour" }), { quietNetwork: false });
    await answered(page, "Hybrid", PAGE);
    const listed = await keys(page);
    assert.equal(await presentation(page, "List").getAttribute("aria-current"), "true");
    await presentation(page, "Cards").click();
    await showing(page, CARDS, "harbour", PAGE);
    assert.equal(hash(page), searchHash("harbour"));
    assert.equal(await presentation(page, "Cards").getAttribute("aria-current"), "true");
    assert.equal(await page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name: "Search", exact: true }).getAttribute("aria-current"), "page");
    assert.deepEqual(await finds(), [first("harbour"), first("harbour")], "the same request from the list and from the cards");
    assert.deepEqual(await keys(page), listed, "the same records in the same order");
    assert.equal(await modeLine(page).innerText(), HYBRID_LINE);
    assert.equal(await counter(page).innerText(), `${VISIBLE} records · ${PAGE} loaded`);
    assert.equal(await orderGroup(page).count(), 0, "the cards have no column order");
    await toEnd(page);
    await showing(page, CARDS, "harbour", VISIBLE);
    assert.equal(new Set(await keys(page)).size, VISIBLE, "appended pages carry no duplicates");
    assert.equal(await counter(page).innerText(), `All ${VISIBLE} records loaded`);
    assert.equal(await region(page).locator("[data-list-end]").innerText(), `End of list · ${VISIBLE} records`);
    const requested = await finds();
    assert.equal(requested.length, 3);
    assert.ok(later(requested[2], "harbour"), "the next page is the same request with the server's cursor");
    // Relevance order: every score is the server's exact decimal, and none is above the one before it.
    const exact = await scores(page);
    assert.equal(exact.length, VISIBLE);
    for (const score of exact) assert.match(score, /^0\.[0-9]{30}$/);
    assert.deepEqual(exact, [...exact].sort().reverse(), "descending");
    // One line a reason: words first, then meaning; the record without the word is found by meaning alone.
    const evidence = Object.fromEntries((await keys(page)).map((key, index) => [key, index]));
    const lines = await cardEvidence(page);
    assert.deepEqual(lines[evidence["fleet:car"]], ["meaning"]);
    assert.deepEqual(lines.filter((_, index) => index !== evidence["fleet:car"]), Array(LEXICAL).fill(["words", "meaning"]));
    const markup = card(page, "notes:markup");
    const words = markup.locator('.hit-row-evidence[data-match="words"]');
    assert.equal(await words.locator(".hit-row-excerpt").innerText(), "Escaping <b>markup</b> in harbour notes", "markup in the evidence is shown as text");
    assert.equal(await words.locator(".hit-row-excerpt *:not(mark)").count(), 0, "evidence text is escaped, never markup");
    assert.deepEqual(await words.locator("mark").allInnerTexts(), ["harbour"]);
    assert.equal(await words.locator(".hit-row-source").innerText(), "title");
    assert.match(await markup.locator('.hit-row-evidence[data-match="meaning"] .hit-row-source').innerText(), /^(title|description) · revision 1$/, "the field and the revision that is indexed");
    const scrollers = await page.evaluate(() => [...document.querySelectorAll("body *")].filter((element) => {
      const style = getComputedStyle(element);
      return /(auto|scroll)/.test(style.overflowY) && element.scrollHeight > element.clientHeight + 1 && element.getBoundingClientRect().height > 0;
    }).length);
    assert.equal(scrollers, 0, "no element scrolls vertically but the document");
    await page.evaluate(() => window.scrollTo(0, 600));
    assert.equal(await page.evaluate(() => document.querySelector("section.retrieve .viewbar").getBoundingClientRect().top),
      await page.evaluate(() => document.querySelector(".masthead").getBoundingClientRect().height), "the view bar sticks under the masthead");
    // A card opens its record; Back returns to the cards as they were, without searching again.
    const key = (await keys(page))[PAGE + 2];
    const link = card(page, key).locator("a.hit-row-title");
    await link.scrollIntoViewIfNeeded();
    await page.evaluate(() => window.scrollBy(0, -120));
    const scrollY = await page.evaluate(() => window.scrollY);
    assert.ok(scrollY > 0);
    await link.click();
    await page.getByRole("button", { name: "Back to Search", exact: true }).first().waitFor();
    assert.equal(hash(page), `#/item/${encodeURIComponent(key)}`);
    assert.equal(await page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name: "Search", exact: true }).getAttribute("aria-current"), "page",
      "the record keeps its originating view highlighted");
    await page.goBack();
    await showing(page, CARDS, "harbour", VISIBLE);
    await answered(page, "Hybrid", VISIBLE);
    assert.equal(await modeLine(page).innerText(), HYBRID_LINE, "the restored answer names its mode");
    assert.equal(hash(page), searchHash("harbour"));
    assert.ok(Math.abs(await page.evaluate(() => window.scrollY) - scrollY) <= 2, "the scroll position is restored");
    assert.equal(await link.evaluate((element) => element === document.activeElement), true, "focus returns to the opened card");
    assert.equal((await finds()).length, 3, "the loaded cards are kept, not searched again");
    // Cards to List opens Browse with the query of the cards.
    await presentation(page, "List").click();
    await showing(page, LIST, "harbour", PAGE);
    assert.equal(hash(page), listHash({ q: "harbour" }));
    assert.deepEqual(await keys(page), listed);
    // The list of a preset: the cards get its expression.
    await page.getByRole("navigation", { name: "Main navigation" }).getByRole("link", { name: "Archive", exact: true }).click();
    await showing(page, LIST, "archived:true", 1);
    await presentation(page, "Cards").click();
    await showing(page, CARDS, "archived:true", 1);
    assert.equal(hash(page), searchHash("archived:true"));
    assert.deepEqual(await keys(page), ["notes:old"]);
    assert.match(await card(page, "notes:old").locator(".hit-row-facts").innerText(), /^notes:old\s*fact · project notes\s*archived\s*modified /);
    await done();
  });

  await check("the fallback notice on a lexical-only server: search text without a mode is answered lexically with the server's reason, in the list and in the cards; a long reason is a bounded excerpt", async () => {
    const { page, done, finds } = await open(lexicalOnly.base, listHash({ q: "harbour" }), { quietNetwork: false });
    await answered(page, "Lexical", PLAIN);
    assert.equal(await modeLine(page).innerText(), "Mode lexical (default) · records containing every word");
    assert.equal(await status(page, "lexical").innerText(), lexicalNotice(NOT_CONFIGURED));
    assert.equal(await counter(page).innerText(), `All ${PLAIN} records loaded`);
    assert.deepEqual(await order(page), [["Relevance", "true"], ["Modified", "false"]]);
    assert.deepEqual(await finds(), [first("harbour")], "one request, and the dashboard asks for no mode: the server chose");
    await presentation(page, "Cards").click();
    await showing(page, CARDS, "harbour", PLAIN);
    assert.deepEqual(await finds(), [first("harbour"), first("harbour")], "the cards ask the same once");
    assert.equal(await modeLine(page).innerText(), "Mode lexical (default) · records containing every word");
    assert.equal(await status(page, "lexical").innerText(), lexicalNotice(NOT_CONFIGURED));
    assert.equal(await region(page).locator("[data-list-end]").innerText(), `End of list · ${PLAIN} records`);
    assert.deepEqual(await cardEvidence(page), Array(PLAIN).fill(["words"]));
    const long = await card(page, "notes:long").locator(".hit-row-excerpt").innerText();
    assert.ok(long.length === EXCERPT_CHARS + 1 && long.startsWith("harbour long evidence") && long.endsWith("…"), "long evidence is cut to a bounded excerpt");
    await done();
  });

  await check("the refusal on a lexical-only server: a mode the query names is refused with the server's reason and never replaced; Search lexically instead rewrites the term in the visible query and applies it", async () => {
    const refused = "mode:semantic harbour";
    // The connection is verified on the idle cards before the refused query is opened: a view whose search failed asks
    // again at a resynchronisation, and none follows here.
    const { page, done, finds, analysed } = await open(lexicalOnly.base, "#/search", { quietNetwork: true });
    await cards(page).locator('[data-empty="idle"]').waitFor();
    await page.evaluate((route) => { location.hash = route; }, listHash({ q: refused }));
    const refusal = refusalNotice(page);
    await refusal.waitFor();
    assert.match(await refusal.innerText(), new RegExp(`^Semantic search is unavailable\\s+The server answered: ${NOT_CONFIGURED}\\. No other mode was used\\.\\s+Search lexically instead$`));
    assert.equal(await counter(page).innerText(), "Not loaded");
    assert.equal(await modeLine(page).count(), 0);
    assert.deepEqual(await keys(page), []);
    assert.equal(await noticed(page, "lexical").count(), 0);
    assert.equal(await shown(page).getByText("Records could not be loaded").count(), 0, "a refusal is no outage");
    await frames(page);
    assert.deepEqual(await finds(), [first(refused)], "the query's mode is requested exactly, once, never substituted");
    await refusal.getByRole("button", { name: "Search lexically instead", exact: true }).click();
    await answered(page, "Lexical", PLAIN);
    assert.deepEqual(await finds(), [first(refused), first("mode:lexical harbour")], "one request for the reader's action: the rewritten query from its first page, the same limit and order");
    assert.deepEqual(await analysed(), [], "the rewritten query is applied as it is");
    assert.equal(await input(page).inputValue(), "mode:lexical harbour");
    assert.equal(hash(page), listHash({ q: "mode:lexical harbour" }));
    assert.equal(await modeLine(page).innerText(), "Mode lexical (chosen) · records containing every word");
    assert.equal(await noticed(page, "lexical").count(), 0, "a chosen lexical search has no fallback notice");
    assert.equal(await noticed(page, "unavailable").count(), 0);
    await done();
  });

  await check("the fallback notice when the query embedding fails: with the stub stopped a search without a mode is answered lexically, once, with the server's reason; Search of the applied query, at an address spelled otherwise, searches again; an outage is reported and Retry searches again", async () => {
    const { page, done, finds } = await open(configured.base, "#/search?q=harbour%20note", { quietNetwork: true });
    await answered(page, "Hybrid", PAGE);
    await stub.stop();
    try {
      await searchButton(page).click();
      // Rendered proof that a search ran: with the stub stopped the server falls back.
      await status(page, "lexical").waitFor();
      await answered(page, "Lexical", PAGE);
      assert.equal(await status(page, "lexical").innerText(), lexicalNotice(EMBEDDING_FAILED));
      assert.equal(await modeLine(page).innerText(), "Mode lexical (default) · records containing every word");
      assert.equal(await counter(page).innerText(), `${HARBOUR} records · ${PAGE} loaded`);
      assert.deepEqual(await finds(), [first("harbour note"), first("harbour note")], "one request an answer: the server falls back, the dashboard asks for no other mode");
      await page.route("**/api/v1/find", (route) => route.abort());
      await searchButton(page).click();
      const failure = shown(page).getByRole("alert").filter({ hasText: "Records could not be loaded" });
      await failure.waitFor();
      assert.match(await failure.innerText(), /Server unreachable/);
      assert.equal(await input(page).inputValue(), "harbour note", "the query is unchanged");
      await frames(page);
      assert.deepEqual(await finds(), Array(3).fill(first("harbour note")), "the Search that met the outage: one request, and none by itself after it");
      await page.unroute("**/api/v1/find");
      await failure.getByRole("button", { name: "Retry", exact: true }).click();
      await answered(page, "Lexical", PAGE);
      assert.equal(await status(page, "lexical").innerText(), lexicalNotice(EMBEDDING_FAILED));
      assert.deepEqual(await finds(), Array(4).fill(first("harbour note")), "Retry: one request, the same first page");
      await done();
    } finally { await stub.start(); }
  });

  await check("the refusal when the query embedding fails: a mode the query names is refused with the reason, in the cards; Search lexically instead replaces the value of the term where it stands", async () => {
    await stub.stop();
    try {
      const refused = "harbour mode:semantic";
      const { page, done, finds } = await open(configured.base, "#/search", { quietNetwork: true });
      await cards(page).locator('[data-empty="idle"]').waitFor();
      await page.evaluate((route) => { location.hash = route; }, searchHash(refused));
      const refusal = refusalNotice(page);
      await refusal.waitFor();
      assert.match(await refusal.innerText(), new RegExp(`^Semantic search is unavailable\\s+The server answered: ${EMBEDDING_FAILED}\\. No other mode was used\\.\\s+Search lexically instead$`));
      assert.deepEqual(await keys(page), []);
      assert.equal(await noticed(page, "lexical").count(), 0, "a mode the query names is not replaced");
      await frames(page);
      assert.deepEqual(await finds(), [first(refused)], "one request, in the mode the query names");
      await refusal.getByRole("button", { name: "Search lexically instead", exact: true }).click();
      await answered(page, "Lexical", PAGE);
      assert.deepEqual(await finds(), [first(refused), first("harbour mode:lexical")], "one request for the reader's action: the rewritten query from its first page, the same limit and order");
      assert.equal(await input(page).inputValue(), "harbour mode:lexical");
      assert.equal(hash(page), searchHash("harbour mode:lexical"));
      assert.equal(await modeLine(page).innerText(), "Mode lexical (chosen) · records containing every word");
      assert.equal(await counter(page).innerText(), `${LEXICAL} records · ${PAGE} loaded`);
      assert.equal(await noticed(page, "lexical").count(), 0);
      await done();
    } finally { await stub.start(); }
  });

  await check("a refused next page: a query that names its mode keeps its cards under the refusal, which offers the lexical search and loads the same page again; a query that names none keeps its rows under the server's reason and asks nothing until Search again, which asks for the first page", async () => {
    {
      const chosen = "mode:hybrid harbour";
      const { page, done, finds } = await open(configured.base, searchHash(chosen), { quietNetwork: false });
      await answered(page, "Hybrid", PAGE);
      await stub.stop();
      try {
        await toEnd(page);
        const refusal = refusalNotice(page);
        await refusal.waitFor();
        assert.match(await refusal.innerText(), new RegExp(`^The next results could not be loaded: Hybrid search is unavailable\\.\\s+The server answered: ${EMBEDDING_FAILED}\\. The ${PAGE} records above are kept; no other mode was used\\.\\s+Automatic loading is paused\\.\\s+Search lexically instead\\s+Retry loading results$`));
        assert.equal((await keys(page)).length, PAGE, "the loaded cards stay");
        assert.equal(await noticed(page, "lexical").count(), 0, "a mode the query names is not replaced");
        await toEnd(page);
        await frames(page);
        const asked = await finds();
        assert.equal(asked.length, 2, "a refused page is not asked again in an observer loop");
        assert.ok(isDeepStrictEqual(asked[0], first(chosen)) && later(asked[1], chosen));
        await stub.start();
        await refusal.getByRole("button", { name: "Retry loading results", exact: true }).click();
        await answered(page, "Hybrid", VISIBLE);
        assert.deepEqual((await finds())[2], asked[1], "the same page again");
        assert.equal(new Set(await keys(page)).size, VISIBLE);
        assert.equal(await noticed(page, "unavailable").count(), 0);
        // The same query once more, and its next page refused again: this time the reader takes the lexical search.
        await searchButton(page).click();
        await answered(page, "Hybrid", PAGE);
        await stub.stop();
        await toEnd(page);
        await refusal.waitFor();
        await refusal.getByRole("button", { name: "Search lexically instead", exact: true }).click();
        await answered(page, "Lexical", PAGE);
        const lexically = "mode:lexical harbour";
        assert.equal(await input(page).inputValue(), lexically);
        assert.equal(hash(page), searchHash(lexically));
        assert.equal(await modeLine(page).innerText(), "Mode lexical (chosen) · records containing every word");
        assert.equal(await noticed(page, "unavailable").count(), 0);
        const all = await finds();
        assert.equal(all.length, 6, "one request for each action of the reader");
        assert.ok(isDeepStrictEqual(all[3], first(chosen)) && later(all[4], chosen));
        assert.deepEqual(all[5], first(lexically), "the rewritten query from its first page: no cursor, the same limit and order");
        await done();
      } finally { await stub.start(); }
    }
    {
      const { page, done, finds } = await open(configured.base, listHash({ q: "harbour" }), { quietNetwork: false });
      await answered(page, "Hybrid", PAGE);
      const loaded = await keys(page);
      await stub.stop();
      try {
        await toEnd(page);
        const refusal = refusalNotice(page);
        await refusal.waitFor();
        assert.match(await refusal.innerText(), new RegExp(`^The next records could not be loaded\\.\\s+The server answered: ${EMBEDDING_FAILED}\\. The ${PAGE} records above are kept\\.\\s+Automatic loading is paused\\.\\s+Search again$`));
        assert.deepEqual(await keys(page), loaded, "the loaded rows stay");
        assert.equal(await noticed(page, "lexical").count(), 0);
        await toEnd(page);
        await frames(page);
        const asked = await finds();
        assert.equal(asked.length, 2, "nothing is asked by itself after the refusal");
        assert.ok(isDeepStrictEqual(asked[0], first("harbour")) && later(asked[1], "harbour"));
        await refusal.getByRole("button", { name: "Search again", exact: true }).click();
        await status(page, "lexical").waitFor();
        await answered(page, "Lexical", PAGE);
        assert.deepEqual((await finds()).slice(2), [first("harbour")], "the first page once, without a cursor");
        // The lexical answer's rows in its order (equal scores: the newest first) have replaced the rows that were shown.
        const replaced = ["notes:markup", ...Array.from({ length: PAGE - 1 }, (_, index) => note(HARBOUR - 1 - index))];
        assert.deepEqual(await keys(page), replaced);
        assert.notDeepEqual(loaded, replaced, "the hybrid page that was shown had another order");
        assert.equal(await status(page, "lexical").innerText(), lexicalNotice(EMBEDDING_FAILED));
        assert.equal(await counter(page).innerText(), `${LEXICAL} records · ${PAGE} loaded`);
        assert.equal(await noticed(page, "unavailable").count(), 0);
        await done();
      } finally { await stub.start(); }
    }
  });

  await check("an old Search link becomes one visible query, once, and says that its text is now read as a query: the mode, the project and archived as terms after the old text in parentheses", async () => {
    const migrated = "(harbour) project:notes archived:all mode:lexical";
    const { page, done, finds } = await open(configured.base, `#/search?${new URLSearchParams({ q: "harbour", mode: "lexical", project: "notes", archived: "true" })}`, { quietNetwork: false });
    await answered(page, "Lexical", 2);
    assert.equal(await input(page).inputValue(), migrated);
    assert.equal(hash(page), searchHash(migrated), "the address is rewritten to the query");
    assert.match(await status(page, "earlier-search").innerText(), /^This link was made for the earlier Search\. Its text is now read as a query/);
    assert.equal(await modeLine(page).innerText(), "Mode lexical (chosen) · records containing every word");
    assert.deepEqual(await finds(), [first(migrated)], "the visible query is what is searched, once");
    assert.deepEqual((await keys(page)).sort(), ["notes:markup", "notes:old"], "the project and archived:all select as the old controls did");
    assert.match(await card(page, "notes:old").locator(".hit-row-facts").innerText(), /\barchived\b/);
    for (const control of [page.getByRole("group", { name: "Search mode" }), page.getByRole("textbox", { name: "Project (exact)" }), page.getByRole("checkbox")]) assert.equal(await control.count(), 0, "no control beside the field");
    await done();
  });

  // Last on the configured server: it writes records.
  await check("a live change under a relevance-ordered answer is announced and not applied: no request until Show, which reloads the loaded rows; a record not yet indexed for meaning is found by its words and declared by the pending notice", async () => {
    await put(configured, "lamp:first", { title: "Lighthouse lamp log" });
    await indexed("lamp");
    const text = "project:lamp lighthouse";
    const { page, done, finds } = await open(configured.base, listHash({ q: text }), { quietNetwork: false });
    await answered(page, "Hybrid", 1);
    assert.equal(await noticed(page, "pending").count(), 0);
    const hold = stub.hold((document) => document.includes("fresh-marker"));
    try {
      await put(configured, "lamp:second", { title: "Lighthouse relay fresh-marker" });
      await pill(page).waitFor();
      await frames(page);
      assert.deepEqual(await keys(page), ["lamp:first"], "the rows are kept until the reader applies the change");
      assert.deepEqual(await finds(), [first(text)], "a relevance-ordered answer is not reloaded by itself");
      await pill(page).click();
      await answered(page, "Hybrid", 2);
      assert.deepEqual(await finds(), [first(text), first(text)], "Show reloads the loaded rows");
      assert.equal(await shown(page).getByRole("button", { name: "Records changed · Show", exact: true }).count(), 0);
      assert.deepEqual((await keys(page)).sort(), ["lamp:first", "lamp:second"]);
      assert.equal(await counter(page).innerText(), "All 2 records loaded");
      assert.equal(await status(page, "pending").innerText(), "1 record is not yet indexed for semantic search; results may be incomplete");
      assert.equal(await rows(page).locator('tr[data-row-id="lamp:second"] .rec-match').innerText(), "Words · title: Lighthouse relay fresh-marker");
      // A held record that does not have the word, in a project with no published record: nothing is found by words or
      // by meaning, and the notice says that the answer may be incomplete.
      await put(configured, "fresh:new", { title: "Arrival fresh-marker" });
      const unmatched = "project:fresh lighthouse";
      await input(page).fill(unmatched);
      await input(page).press("Enter");
      await answered(page, "Hybrid", 0);
      assert.equal(await input(page).inputValue(), unmatched);
      assert.equal(await status(page, "pending").innerText(), "1 record is not yet indexed for semantic search; results may be incomplete");
      assert.equal(await region(page).locator('[data-empty="no-matches"]').getByRole("heading", { name: "No matching records", exact: true }).count(), 1, "the pending notice stands beside the empty result");
      assert.equal(await counter(page).innerText(), "No matches");
      // The same in the cards.
      await presentation(page, "Cards").click();
      await showing(page, CARDS, unmatched, 0);
      await answered(page, "Hybrid", 0);
      assert.equal(hash(page), searchHash(unmatched));
      assert.equal(await status(page, "pending").innerText(), "1 record is not yet indexed for semantic search; results may be incomplete");
      assert.equal(await cards(page).locator('[data-empty="no-matches"]').getByRole("heading", { name: "No matching records", exact: true }).count(), 1, "also in the cards");
      assert.equal(await counter(page).innerText(), "No matches");
      await done();
    } finally { hold.release(); }
    await indexed("lamp");
    await indexed("fresh");
  });

  // After everything the leg makes its servers embed: the Models view of both (the last scenario may wait for a minute boundary).
  await modelsScenarios({ check, browser, password, configured: configured.base, lexicalOnly: lexicalOnly.base, model: STUB_MODEL, records: written.get(configured) });
} finally { await cleanup(); }
console.log(`# ${results.length} checks; ${failures} failures; 0 skipped`);
process.exit(failures === 0 ? 0 : 1);
