// Behavioral blackbox: the built dashboard (web/dist) in pinned Chromium against a controlled API
// (page routes and a routed live socket), not a backend. Shell of spec §3.2/§5/§8: preset and record routes,
// state-preserving Back, masthead at three widths, live changes, the account outlet in the degraded mode
// of today's servers (five account endpoints) and module-owned sign-out; no native dialogs anywhere.
// Runs alone: HAYSTACK_CHROMIUM=/abs/chrome node tests-browser/shell.mjs (after `npm run build`).
import assert from "node:assert/strict";
import http from "node:http";
import path from "node:path";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright-core";

const executablePath = process.env.HAYSTACK_CHROMIUM;
assert.ok(typeof executablePath === "string" && executablePath.startsWith("/"), "HAYSTACK_CHROMIUM must name the pinned browser executable");
const dist = fileURLToPath(new URL("../dist/", import.meta.url));
const TYPES = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".svg": "image/svg+xml", ".woff2": "font/woff2", ".txt": "text/plain" };
const USER = "op";
/** The account whose session replaces the first one's in the same document. */
const OTHER_USER = "alice";
const PAGE = 20;
const PRESET_QUERIES = { Browse: "", Inbox: "human-attention:required", Upstream: "type:github-issue OR type:github-pr", "Skill drafts": "type:skill-draft", Archive: "archived:true" };
const PRESET_PATHS = { Browse: "browse", Inbox: "inbox", Upstream: "upstream", "Skill drafts": "skills", Archive: "archive" };
const WIDTHS = [1440, 1024, 390];
const INVALID_QUERY_PREFIX = "bad:";
const INVALID_SPAN = { message: "unexpected end of expression", start: 4, end: 5 };
const FIND_PATH = "/api/v1/find";
/** The one record of the fixture that links to another. */
const LINK = { from: "notes:record-04", to: "notes:record-05" };
const HEIGHT = 900;

const summary = (key, title, extra) => ({ key, project: key.split(":")[0], item: key.split(":")[1], revision: 1, title, docType: "fact", status: "actual", importance: "low",
  humanAttention: "cleared", tags: [], modifiedAt: "2026-11-17T21:00:00.000Z", modifiedBy: "agent", ...extra });
function corpus() {
  const records = Array.from({ length: 70 }, (_, i) => summary(`notes:record-${String(i).padStart(2, "0")}`, `Record ${String(i).padStart(2, "0")}`, {}));
  return {
    "": records,
    "human-attention:required": Array.from({ length: 25 }, (_, i) => summary(`todo:review-${String(i).padStart(2, "0")}`, `Review ${i}`, { docType: "todo", humanAttention: "required" })),
    "type:github-issue OR type:github-pr": [summary("upstream:issue-1", "Upstream issue", { docType: "github-issue" })],
    "type:skill-draft": [summary("skills:draft-1", "Skill draft", { docType: "skill-draft" })],
    "archived:true": [summary("notes:old", "Archived note", { status: "archived" })],
  };
}

const server = http.createServer(async (request, response) => {
  const name = new URL(request.url, "http://fixture.invalid").pathname.slice(1) || "index.html";
  const file = path.resolve(dist, name);
  if (!file.startsWith(dist)) { response.writeHead(404).end(); return; }
  try {
    const body = await readFile(file);
    response.writeHead(200, { "Content-Type": TYPES[path.extname(file)] ?? "application/octet-stream", "Cache-Control": "no-store" }).end(body);
  } catch { response.writeHead(404).end(); }
});
await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
const base = `http://127.0.0.1:${server.address().port}`;

/**
 * One signed-in browser context with the controlled API; `searches` records every request body of the lists' search (`find`).
 * `session` is the session of the browser's cookie, null when signed out: a request belongs to the one it arrived under.
 */
async function open(browser, { width, colorScheme }) {
  const context = await browser.newContext({ viewport: { width, height: HEIGHT }, colorScheme });
  const state = { session: { user: USER }, data: corpus(), searches: [], logouts: 0, dialogs: [], sockets: [], holds: [] };
  // Defers the response to the next request to `path` whose body matches `match` until `release()`; `seen` resolves when it
  // arrives. A request released after its session ended is answered as any request of an ended session: 401.
  state.hold = (path, match) => {
    const hold = { path, match };
    hold.seen = new Promise((resolve) => { hold.arrived = resolve; });
    hold.released = new Promise((resolve) => { hold.release = resolve; });
    state.holds.push(hold);
    return hold;
  };
  await context.addInitScript(() => {
    window.nativeDialogs = [];
    for (const name of ["alert", "confirm", "prompt"]) window[name] = (...args) => { window.nativeDialogs.push([name, ...args]); return null; };
  });
  const json = (route, status, value) => route.fulfill({ status, contentType: "application/json", headers: { "Cache-Control": "no-store" }, body: JSON.stringify(value) });
  const notFound = (route) => json(route, 404, { error: { code: "not-found", message: "not-found" } });
  const unauthorized = (route) => json(route, 401, { code: "unauthorized", message: "unauthorized", spans: [], currentRevision: null });
  await context.route(/\/api\//, async (route) => {
    const url = new URL(route.request().url());
    const body = route.request().method() === "POST" ? route.request().postDataJSON() : null;
    if (url.pathname === "/api/account/v1/logout") { state.logouts++; state.session = null; await json(route, 200, { ok: true }); return; }
    const session = state.session;
    if (session === null) { await unauthorized(route); return; }
    const user = { id: session.user, login: session.user, displayName: "Operator", actor: `actor-${session.user}` };
    /** Waits while a hold matches this request; resolves to whether its session ended meanwhile, which is then the answer. */
    const heldToSessionEnd = async () => {
      const hold = state.holds.find((candidate) => candidate.path === url.pathname && candidate.match(body));
      if (hold === undefined) return false;
      state.holds.splice(state.holds.indexOf(hold), 1);
      hold.arrived();
      await hold.released;
      if (state.session === session) return false;
      await unauthorized(route);
      return true;
    };
    /** The page of the fixture's rows that `body` asks for, and the cursor of the next one. */
    const pageOf = () => {
      const rows = body.query.startsWith("linked-to:") ? [] : state.data[body.query] ?? [];
      const start = body.cursor === null ? 0 : Number(body.cursor);
      const end = start + body.limit;
      return { rows: rows.slice(start, end), cursor: end < rows.length ? String(end) : null };
    };
    switch (url.pathname) {
      case "/api/v1/whoami": if (await heldToSessionEnd()) return; await json(route, 200, { userId: session.user, userType: "human", tokenId: "browser", activityProjectId: "corporate-activity" }); return;
      // The masthead's Inbox count and the links of a record.
      case "/api/v1/search": { if (await heldToSessionEnd()) return; const { rows, cursor } = pageOf(); await json(route, 200, { items: rows, cursor }); return; }
      // The lists. Every query of this fixture is one of attribute terms: the answer names no mode and is in column order.
      case FIND_PATH: {
        state.searches.push(body);
        if (body.query.startsWith(INVALID_QUERY_PREFIX)) {
          await json(route, 400, { code: "invalid-query", message: "invalid query", spans: [INVALID_SPAN], currentRevision: null });
          return;
        }
        if (await heldToSessionEnd()) return;
        const { rows, cursor } = pageOf();
        await json(route, 200, { records: rows.map((row) => ({ summary: row, score: null, description: { text: "d", cut: false }, evidence: [] })), cursor,
          mode: null, defaulted: false, fallbackReason: null, relevanceOrdered: false, total: null, nearestPerText: null, pending: "0" });
        return;
      }
      case "/api/v1/get": if (await heldToSessionEnd()) return; await json(route, 200, { key: body.key, revision: 1, document: { json: JSON.stringify({ title: `Title of ${body.key}`, description: "d", fields: {}, type: "fact", status: "actual", importance: "low", "human-attention": "cleared",
          links: body.key === LINK.from ? [["relates-to", LINK.to]] : [], tags: [] }) },
        metadata: { createdAt: "2026-11-17T21:00:00.000Z", createdBy: "agent", modifiedAt: "2026-11-17T21:00:00.000Z", modifiedBy: "agent" } }); return;
      case "/api/v1/history": if (await heldToSessionEnd()) return; await json(route, 200, { revisions: [{ revision: 1, modifiedAt: "2026-11-17T21:00:00.000Z", modifiedBy: "agent", tokenId: "default" }] }); return;
      case "/api/v1/complete": if (await heldToSessionEnd()) return; await json(route, 200, { suggestions: [] }); return;
      case "/api/v1/find-analyze": if (await heldToSessionEnd()) return; await json(route, 200, { valid: true, spans: [] }); return;
      case "/api/account/v1": await json(route, 200, { user, tokens: [], scopes: ["api"] }); return;
      default: await notFound(route);
    }
  });
  await context.routeWebSocket(/\/api\/v1\/live$/, (socket) => {
    state.sockets.push(socket);
    socket.onMessage((message) => {
      const frame = JSON.parse(String(message));
      if (frame.kind === "ping") socket.send(JSON.stringify({ kind: "pong", key: null, revision: null, nonce: frame.nonce, clientTs: frame.clientTs, serverTs: Date.now() }));
    });
  });
  const page = await context.newPage();
  page.on("dialog", (dialog) => { state.dialogs.push(dialog.message()); void dialog.dismiss(); });
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  state.noNativeDialogs = async () => {
    assert.deepEqual(state.dialogs, [], "no native dialog opens");
    assert.deepEqual(await page.evaluate(() => window.nativeDialogs), [], "window.alert/confirm/prompt are never called");
    assert.deepEqual(errors, [], "no page errors");
  };
  return { context, page, state };
}

const nav = (page) => page.getByRole("navigation", { name: "Main navigation" });
const records = (page) => page.getByRole("region", { name: "Record results" });
const rowCount = (page) => page.getByRole("region", { name: "Record results" }).getByRole("row").count().then((rows) => rows - 1);
// Rows of the shown list only: lists kept for other routes stay mounted, hidden.
const waitRows = (page, rows) => page.waitForFunction((n) => [...document.querySelectorAll('[aria-label="Record results"]')]
  .some((region) => region.getClientRects().length > 0 && region.querySelectorAll("tbody tr").length === n), rows);
const frames = (page) => page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
const current = (page) => nav(page).locator('[aria-current="page"]').allTextContents();
async function signIn(page, hash) {
  await page.goto(`${base}/${hash}`);
  await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
}
async function loadBatches(page, batches) {
  for (let batch = 1; batch < batches; batch++) {
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
    await waitRows(page, PAGE * (batch + 1));
  }
}

let browser;
const results = [];
async function check(name, run) {
  await run();
  results.push(name);
  console.log(`ok - ${name}`);
}
try {
  browser = await chromium.launch({ executablePath, args: ["--no-sandbox"] });

  await check("shell: the five presets and records are routes; Back to a preset, to a previous query or sort, or from a record restores its loaded rows, scroll and focus", async () => {
    const { context, page, state } = await open(browser, { width: 1440, colorScheme: "light" });
    try {
      await signIn(page, "#/browse?q=tag%3Astart");
      for (const [label, query] of Object.entries(PRESET_QUERIES)) {
        const searched = page.waitForRequest((request) => request.url().endsWith("/api/v1/find") && request.postDataJSON().query === query && request.postDataJSON().limit === PAGE);
        await nav(page).getByRole("link", { name: label, exact: true }).click();
        await searched;
        assert.equal(new URL(page.url()).hash, `#/${PRESET_PATHS[label]}`);
        assert.deepEqual(await current(page), [label === "Inbox" ? "Inbox25" : label], `${label} is the only current entry`);
      }
      // Inbox: open a record from the third batch; the record keeps Inbox current; Back restores rows, scroll and focus.
      await nav(page).getByRole("link", { name: "Inbox", exact: true }).click();
      await waitRows(page, PAGE);
      assert.equal(await nav(page).getByRole("link", { name: "Inbox", exact: true }).getAttribute("aria-describedby") !== null, true, "the inbox count is described");
      await page.goto(`${base}/#/browse`);
      await waitRows(page, PAGE);
      await loadBatches(page, 3);
      await page.evaluate(() => window.scrollTo(0, 700));
      const opener = page.getByRole("button", { name: "notes:record-45", exact: true });
      await opener.focus();
      const listSearches = () => state.searches.filter((search) => search.query === "").length;
      const before = { searches: listSearches(), rows: await rowCount(page), page: await page.evaluate(() => window.scrollY) };
      assert.ok(before.page > 0, "the list is scrolled before opening a record");
      await page.keyboard.press("Enter");
      await page.getByRole("heading", { name: "Title of notes:record-45", exact: true }).waitFor();
      assert.equal(new URL(page.url()).hash, "#/item/notes%3Arecord-45");
      assert.deepEqual(await current(page), ["Browse"], "the record keeps its originating entry current");
      assert.equal(await page.evaluate(() => window.scrollY), 0, "a record opens at its top");
      await page.getByRole("button", { name: "Back to Browse", exact: true }).click();
      await waitRows(page, before.rows);
      assert.equal(new URL(page.url()).hash, "#/browse");
      const pageAfter = await page.evaluate(() => window.scrollY);
      assert.ok(Math.abs(pageAfter - before.page) <= 2, `page scroll is restored: ${before.page} → ${pageAfter}`);
      assert.equal(await opener.evaluate((element) => element === document.activeElement), true, "focus returns to the originating row");
      assert.equal(listSearches(), before.searches, "Back does not reload the list");
      // Preset round trip: an unsubmitted query draft, three batches and the scroll survive Inbox and browser Back.
      const query = page.getByRole("combobox", { name: "Query", exact: true });
      await query.fill("draft not submitted");
      await page.evaluate(() => window.scrollTo(0, 800));
      const left = { page: await page.evaluate(() => window.scrollY) };
      await nav(page).getByRole("link", { name: "Inbox", exact: true }).click();
      await page.getByRole("button", { name: "todo:review-00", exact: true }).waitFor();
      await page.goBack();
      await waitRows(page, before.rows);
      assert.equal(new URL(page.url()).hash, "#/browse");
      assert.equal(await query.inputValue(), "draft not submitted", "the query draft is kept");
      assert.ok(Math.abs(await page.evaluate(() => window.scrollY) - left.page) <= 2, "page scroll is kept across presets");
      // Focus in the list (an address change keeps it there) returns with the list.
      const row = page.getByRole("button", { name: "notes:record-30", exact: true });
      await row.focus();
      await page.evaluate(() => { location.hash = "#/upstream"; });
      await page.getByRole("button", { name: "upstream:issue-1", exact: true }).waitFor();
      await page.goBack();
      await waitRows(page, before.rows);
      assert.equal(await row.evaluate((element) => element === document.activeElement), true, "focus returns to the row it left");
      assert.equal(listSearches(), before.searches, "the round trips do not reload the list");
      // Sort and query round trips within the list: Back restores the previous route's chain and scroll instead of
      // searching it again; only the new sort's first page is searched.
      const keptRoute = async () => {
        await page.evaluate(() => window.scrollTo(0, 600));
        return { page: await page.evaluate(() => window.scrollY), searches: listSearches() };
      };
      const backTo = async (route, searched, what) => {
        await page.goBack();
        await waitRows(page, before.rows);
        assert.equal(new URL(page.url()).hash, "#/browse", what);
        assert.ok(Math.abs(await page.evaluate(() => window.scrollY) - route.page) <= 2, `${what}: page scroll is restored`);
        assert.equal(listSearches(), route.searches + searched, `${what}: Back does not search the previous route again`);
      };
      // Clicked through the DOM: a pointer click would first scroll the control into view and move the page.
      let route = await keptRoute();
      await page.getByRole("button", { name: "Sort by Record", exact: true }).evaluate((button) => button.click());
      await page.waitForFunction(() => location.hash.includes("sort=title"));
      await waitRows(page, PAGE);
      await backTo(route, 1, "sort round trip");
      await query.fill("tag:missing");
      route = await keptRoute();
      await page.getByRole("button", { name: "Search", exact: true }).evaluate((button) => button.click());
      await page.getByRole("heading", { name: "No matching records", exact: true }).waitFor();
      await backTo(route, 0, "query round trip");
      assert.equal(await query.inputValue(), "", "the restored route shows its own query");
      // Edit is a route: Cancel returns to the record, Back from the record to the list; a reload keeps the editor.
      await page.getByRole("button", { name: "notes:record-03", exact: true }).click();
      await page.getByRole("button", { name: "Edit", exact: true }).click();
      await page.getByLabel("Title", { exact: true }).waitFor();
      assert.equal(new URL(page.url()).hash, "#/item/notes%3Arecord-03/edit");
      await page.reload();
      await page.getByLabel("Title", { exact: true }).waitFor();
      await page.getByRole("button", { name: "Cancel", exact: true }).click();
      await page.getByRole("button", { name: "Edit", exact: true }).waitFor();
      assert.equal(new URL(page.url()).hash, "#/item/notes%3Arecord-03");
      await page.getByRole("button", { name: "Back to Browse", exact: true }).click();
      await page.waitForFunction(() => location.hash === "#/browse");
      await waitRows(page, PAGE); // the reload above started a new document: the list loads afresh
      // Browser Back and Forward between a preset and a record.
      await nav(page).getByRole("link", { name: "Skill drafts", exact: true }).click();
      await page.getByRole("button", { name: "skills:draft-1", exact: true }).click();
      await page.getByRole("button", { name: "Edit", exact: true }).waitFor();
      assert.deepEqual(await current(page), ["Skill drafts"]);
      await page.goBack();
      await page.getByRole("button", { name: "skills:draft-1", exact: true }).waitFor();
      assert.equal(new URL(page.url()).hash, "#/skills");
      await page.goForward();
      await page.getByRole("button", { name: "Edit", exact: true }).waitFor();
      assert.deepEqual(await current(page), ["Skill drafts"]);
      await state.noNativeDialogs();
    } finally { await context.close(); }
  });

  await check("shell: masthead fits 1440, 1024 and 390 pixels in light and dark; menus and popover close with Escape", async () => {
    for (const width of WIDTHS) for (const colorScheme of ["light", "dark"]) {
      const { context, page, state } = await open(browser, { width, colorScheme });
      try {
        await signIn(page, "#/browse");
        assert.equal(await page.evaluate(() => document.documentElement.dataset.theme), colorScheme);
        const banner = page.getByRole("banner");
        const height = await page.evaluate(() => {
          const probe = document.body.appendChild(document.createElement("div"));
          probe.style.setProperty("height", "var(--masthead-h)");
          const value = probe.getBoundingClientRect().height;
          probe.remove();
          return value;
        });
        assert.equal((await banner.boundingBox()).height, height, `${width}/${colorScheme}: masthead height is the token`);
        assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `${width}/${colorScheme}: no horizontal document overflow`);
        const controls = [page.getByRole("button", { name: "Connection: Live", exact: true }), page.getByRole("button", { name: "Theme", exact: true }), page.getByRole("button", { name: USER, exact: true })];
        const boxes = [];
        for (const control of controls) {
          const box = await control.boundingBox();
          assert.ok(box !== null && box.x >= 0 && box.x + box.width <= width, `${width}: masthead control is inside the viewport`);
          boxes.push(box);
        }
        const navBox = await nav(page).boundingBox();
        const apart = (a, b) => a.x + a.width <= b.x || b.x + b.width <= a.x || a.y + a.height <= b.y || b.y + b.height <= a.y;
        for (const [index, box] of boxes.entries()) {
          assert.ok(apart(box, navBox), `${width}: masthead control ${index} does not cover the navigation`);
          if (index > 0) assert.ok(apart(box, boxes[index - 1]), `${width}: masthead controls do not overlap`);
        }
        for (const label of Object.keys(PRESET_QUERIES)) {
          const link = nav(page).getByRole("link", { name: label, exact: true });
          await link.scrollIntoViewIfNeeded();
          assert.ok(await link.evaluate((element) => {
            const rect = element.getBoundingClientRect();
            const target = document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2);
            return rect.left >= 0 && rect.right <= innerWidth && target !== null && element.contains(target);
          }), `${width}: ${label} is reachable and not covered`);
        }
        const connection = controls[0];
        await connection.click();
        const details = page.getByRole("region", { name: "Connection details", exact: true });
        const box = await details.boundingBox();
        assert.ok(box.x >= 0 && box.x + box.width <= width, `${width}: connection details fit the viewport`);
        await details.getByRole("button", { name: "Reconnect now", exact: true }).waitFor();
        await page.keyboard.press("Escape");
        assert.equal(await details.count(), 0);
        assert.equal(await connection.evaluate((element) => element === document.activeElement), true, "Escape returns focus to the indicator");
        const user = controls[2];
        await user.click();
        const menu = page.getByRole("menu", { name: "Account", exact: true });
        for (const item of ["Account settings", "Access tokens", "Sign out"]) await menu.getByRole("menuitem", { name: item, exact: true }).waitFor();
        assert.equal(await menu.getByRole("menuitem", { name: "Users", exact: true }).count(), 0, "Users is offered to administrators only");
        assert.equal(await menu.getByRole("menuitem", { name: "Account settings", exact: true }).evaluate((element) => element === document.activeElement), true, "an opened menu focuses its first item");
        const menuBox = await menu.boundingBox();
        assert.ok(menuBox.x >= 0 && menuBox.x + menuBox.width <= width, `${width}: the user menu fits the viewport`);
        await page.keyboard.press("Escape");
        assert.equal(await menu.count(), 0);
        assert.equal(await user.evaluate((element) => element === document.activeElement), true, "Escape returns focus to the user button");
        if (width === WIDTHS[0] && colorScheme === "light") {
          const theme = controls[1];
          await theme.click();
          await page.getByRole("menuitemradio", { name: "Dark", exact: true }).click();
          assert.equal(await page.evaluate(() => document.documentElement.dataset.theme), "dark");
          await page.reload();
          await connection.waitFor();
          assert.equal(await page.evaluate(() => document.documentElement.dataset.theme), "dark", "the theme choice persists");
          await theme.click();
          assert.equal(await page.getByRole("menuitemradio", { checked: true }).textContent(), "Dark", "the menu shows the current choice");
          await page.getByRole("menuitemradio", { name: "System", exact: true }).click();
          assert.equal(await page.evaluate(() => document.documentElement.dataset.theme), "light");
        }
        await state.noNativeDialogs();
      } finally { await context.close(); }
    }
  });

  await check("shell: a live change never resets a scrolled list, Show merges it in place keeping the first visible row; an untouched list refreshes in place", async () => {
    const { context, page, state } = await open(browser, { width: 1440, colorScheme: "light" });
    try {
      await signIn(page, "#/browse");
      await waitRows(page, PAGE);
      const send = (key) => state.sockets.at(-1).send(JSON.stringify({ kind: "changed", key, revision: 2, nonce: null, clientTs: null, serverTs: null }));
      state.data[""].unshift(summary("notes:fresh", "Fresh record", {}));
      const refreshed = page.waitForRequest((request) => request.url().endsWith("/api/v1/find") && request.postDataJSON().query === "");
      send("notes:fresh");
      await refreshed;
      await page.getByRole("button", { name: "notes:fresh", exact: true }).waitFor();
      assert.equal(await page.getByRole("button", { name: "Records changed · Show", exact: true }).count(), 0, "an untouched list needs no announcement");
      await loadBatches(page, 3);
      await page.evaluate(() => window.scrollTo(0, 900));
      const listSearches = () => state.searches.filter((search) => search.query === "").length;
      const searches = listSearches();
      state.data[""].unshift(summary("notes:later", "Later record", {}));
      send("notes:later");
      const pill = page.getByRole("button", { name: "Records changed · Show", exact: true });
      await pill.waitFor();
      await frames(page);
      assert.equal(await rowCount(page), PAGE * 3, "rows are kept");
      assert.equal(await page.evaluate(() => window.scrollY), 900, "scroll is kept");
      assert.equal(listSearches(), searches, "the list is not reloaded until the reader asks");
      // The first row below the sticky table header (its cells stick, not <thead>).
      const firstVisible = () => records(page).evaluate((element) => {
        const top = element.querySelector("thead th").getBoundingClientRect().bottom;
        const row = [...element.querySelectorAll("tbody tr")].find((candidate) => candidate.getBoundingClientRect().bottom > top);
        return { key: row.dataset.rowId, top: row.getBoundingClientRect().top };
      });
      const anchor = await firstVisible();
      await pill.click();
      await records(page).getByRole("button", { name: "notes:later", exact: true }).waitFor({ state: "attached" });
      await frames(page);
      assert.equal(await pill.count(), 0);
      assert.equal(await rowCount(page), PAGE * 3, "Show reloads the loaded chain in place instead of restarting it");
      const after = await records(page).evaluate((element, key) => element.querySelector(`tbody tr[data-row-id="${CSS.escape(key)}"]`).getBoundingClientRect().top, anchor.key);
      assert.ok(Math.abs(after - anchor.top) <= 2, `the first visible row keeps its place: ${anchor.top} → ${after}`);
      await state.noNativeDialogs();
    } finally { await context.close(); }
  });

  await check("shell: Access tokens open in the account outlet over a kept list (degraded server) and Sign out is module-owned", async () => {
    const { context, page, state } = await open(browser, { width: 1440, colorScheme: "light" });
    try {
      await signIn(page, "#/inbox");
      await waitRows(page, PAGE);
      await page.evaluate(() => window.scrollTo(0, 100));
      // The document is the list's scroller: scrolling near its end may load the next batch; let it settle.
      await frames(page);
      await page.waitForFunction(() => [...document.querySelectorAll("section.browse")].every((view) => view.getClientRects().length === 0 || view.getAttribute("aria-busy") === "false"));
      const shownRows = await rowCount(page);
      const scrolled = await page.evaluate(() => window.scrollY);
      const row = page.getByRole("button", { name: "todo:review-00", exact: true });
      await row.evaluate((element) => { element.keptProbe = true; });
      await page.getByRole("button", { name: USER, exact: true }).click();
      await page.getByRole("menuitem", { name: "Access tokens", exact: true }).click();
      await page.getByRole("heading", { name: "Access tokens", exact: true }).waitFor();
      assert.equal(new URL(page.url()).hash, "#account/tokens");
      assert.doesNotMatch(await page.locator("[data-account-outlet]").innerText(), /\bnull\b/, "sections the server does not offer are absent, not rendered as text");
      assert.equal(await page.getByRole("main").count(), 0, "the host main is hidden under the account page");
      assert.deepEqual(await current(page), [], "no workspace entry is current on the account page");
      await nav(page).getByRole("link", { name: "Inbox", exact: true }).click();
      await page.getByRole("heading", { name: "Access tokens", exact: true }).waitFor({ state: "hidden" });
      await page.getByRole("main").waitFor();
      assert.equal(await rowCount(page), shownRows, "the list is shown again with its rows");
      assert.ok(Math.abs(await page.evaluate(() => window.scrollY) - scrolled) <= 2, "leaving the account page restores the list scroll");
      assert.deepEqual(await current(page), ["Inbox25"]);
      assert.equal(await row.evaluate((element) => element.keptProbe), true, "the list stayed mounted under the account page");
      await page.getByRole("button", { name: USER, exact: true }).click();
      await page.getByRole("menuitem", { name: "Sign out", exact: true }).click();
      await page.getByLabel("Username", { exact: true }).waitFor();
      assert.equal(state.logouts, 1, "the account module posts the sign-out");
      assert.equal(await page.getByRole("banner").getByRole("link", { name: "Browse" }).count(), 0, "the signed-out masthead has no navigation");
      await state.noNativeDialogs();
    } finally { await context.close(); }
  });
  await check("shell: only settled searches are kept: a failed route returns with its diagnostics, an interrupted initial search runs again, an interrupted append keeps its rows and continues", async () => {
    const { context, page, state } = await open(browser, { width: 1440, colorScheme: "light" });
    try {
      await signIn(page, "#/browse");
      await waitRows(page, PAGE);
      const query = page.getByRole("combobox", { name: "Query", exact: true });
      const submit = async (text) => { await query.fill(text); await page.getByRole("button", { name: "Search", exact: true }).click(); };
      const searchesOf = (match) => state.searches.filter(match).length;
      const finished = (match) => page.waitForResponse((response) => response.url().endsWith("/api/v1/find") && match(response.request().postDataJSON()));
      // A failed route comes back exactly as shown: error and diagnostics, no empty-result text, no new search.
      const invalid = `${INVALID_QUERY_PREFIX}(`;
      await submit(invalid);
      const diagnostics = page.getByRole("list", { name: "Search errors" });
      await diagnostics.getByText(INVALID_SPAN.message, { exact: false }).waitFor();
      await submit("");
      await waitRows(page, PAGE);
      const invalidSearches = searchesOf((body) => body.query === invalid);
      await page.goBack();
      await diagnostics.getByText(INVALID_SPAN.message, { exact: false }).waitFor();
      await page.getByRole("alert").filter({ hasText: "Invalid search query." }).waitFor();
      assert.equal(await page.getByRole("heading", { name: "No matching records", exact: true }).count(), 0, "a failed route is not shown as an empty result");
      assert.equal(searchesOf((body) => body.query === invalid), invalidSearches, "the failed route is restored, not searched again");
      // An initial search left in flight is not kept: returning searches once more and renders its rows.
      const skills = (body) => body.query === "type:skill-draft" && body.cursor === null;
      const held = state.hold(FIND_PATH, skills);
      await submit("type:skill-draft");
      await held.seen;
      await page.goBack();
      await diagnostics.waitFor();
      const superseded = finished(skills);
      held.release();
      await superseded;
      const before = searchesOf(skills);
      await page.goForward();
      await page.getByRole("button", { name: "skills:draft-1", exact: true }).waitFor();
      await frames(page);
      assert.equal(searchesOf(skills), before + 1, "exactly one new search for the route left while it was searching");
      // An append left in flight keeps the settled rows and continuation: not the end, and the next append works.
      await submit("");
      await waitRows(page, PAGE);
      const settled = await records(page).locator("tbody tr").evaluateAll((rows) => rows.map((row) => row.dataset.rowId));
      const append = (body) => body.query === "" && body.cursor === String(PAGE);
      const heldAppend = state.hold(FIND_PATH, append);
      await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
      await heldAppend.seen;
      await submit("type:skill-draft");
      await page.getByRole("button", { name: "skills:draft-1", exact: true }).waitFor();
      const interrupted = finished(append);
      heldAppend.release();
      await interrupted;
      const appendsBefore = searchesOf(append);
      await page.goBack();
      await waitRows(page, PAGE * 2);
      const rows = await records(page).locator("tbody tr").evaluateAll((elements) => elements.map((row) => row.dataset.rowId));
      assert.deepEqual(rows.slice(0, PAGE), settled, "the settled rows are kept");
      assert.equal(new Set(rows).size, rows.length, "the continued chain has no duplicates");
      assert.equal(searchesOf(append), appendsBefore + 1, "the next append follows the settled continuation");
      assert.equal(await page.getByText(/^All \d+ records loaded/).count(), 0, "the interrupted append did not end the list");
      await state.noNativeDialogs();
    } finally { await context.close(); }
  });
  await check("shell: a 401 ends the session whichever request it answers: one superseded meanwhile (a search left by Back, the analysis of a query left for another list, a completion left with the query field, the history, the incoming links and a link's target of a record that was left), and the read of a link's target while its record is shown", async () => {
    /**
     * A list on Browse; `act` puts a request to `path` that matches `match` in flight and asks for nothing else, in most
     * scenarios by superseding it. Then the session ends and that request is answered: the sign-in page shows.
     */
    const sessionEnds = async (what, path, match, act) => {
      const { context, page, state } = await open(browser, { width: 1440, colorScheme: "light" });
      // Chromium reports a change of its network estimate shortly after a load, at which the dashboard replaces its live
      // connection and reloads the list: no request but the held one may meet the ended session.
      await context.addInitScript(() => { Object.defineProperty(Navigator.prototype, "connection", { get: () => undefined }); });
      try {
        await signIn(page, "#/browse");
        await waitRows(page, PAGE);
        const held = state.hold(path, match);
        await act(page, held);
        state.session = null;
        const answered = page.waitForResponse((response) => new URL(response.url()).pathname === path && response.status() === 401);
        held.release();
        await answered;
        await page.getByLabel("Username", { exact: true }).waitFor().catch(() => assert.fail(`${what}: the 401 was not taken for the session's end`));
        assert.equal(await page.getByRole("banner").getByRole("link", { name: "Browse" }).count(), 0, `${what}: the signed-out masthead has no navigation`);
        await state.noNativeDialogs();
      } finally { await context.close(); }
    };
    const query = (page) => page.getByRole("combobox", { name: "Query", exact: true });
    const openRecord = async (page, held) => {
      await page.getByRole("button", { name: "notes:record-03", exact: true }).click();
      await page.getByRole("heading", { name: "Title of notes:record-03", exact: true }).waitFor();
      await held.seen;
      await page.getByRole("button", { name: "Back to Browse", exact: true }).click();
      await waitRows(page, PAGE);
    };
    // Back returns to the kept list of Browse, which asks nothing.
    await sessionEnds("a search left by Back", FIND_PATH, (body) => body.query === "type:skill-draft", async (page, held) => {
      await query(page).fill("type:skill-draft");
      await page.getByRole("button", { name: "Search", exact: true }).click();
      await held.seen;
      await page.goBack();
      await waitRows(page, PAGE);
    });
    await sessionEnds("the analysis of a query left for another list", "/api/v1/find-analyze", () => true, async (page, held) => {
      await query(page).fill("type:skill-draft");
      await page.getByRole("button", { name: "Search", exact: true }).click();
      await held.seen;
      await nav(page).getByRole("link", { name: "Inbox", exact: true }).click();
      await page.getByRole("button", { name: "todo:review-00", exact: true }).waitFor();
      await waitRows(page, PAGE);
    });
    await sessionEnds("a completion left with the query field", "/api/v1/complete", (body) => body.query === "ty", async (page, held) => {
      await query(page).click();
      await query(page).pressSequentially("ty");
      await held.seen;
      await query(page).blur();
      await frames(page);
    });
    await sessionEnds("the history of a record that was left", "/api/v1/history", () => true, openRecord);
    await sessionEnds("the incoming links of a record that was left", "/api/v1/search", (body) => body.query.startsWith("linked-to:"), openRecord);
    // The read of a link's target: its 401 is no statement about the store ("No record has this key").
    const target = (body) => body.key === LINK.to;
    const openLinked = async (page, held) => {
      await page.getByRole("button", { name: LINK.from, exact: true }).click();
      await page.getByRole("heading", { name: `Title of ${LINK.from}`, exact: true }).waitFor();
      await held.seen;
    };
    await sessionEnds("the target of a link while its record is shown", "/api/v1/get", target, openLinked);
    await sessionEnds("the target of a link of a record that was left", "/api/v1/get", target, async (page, held) => {
      await openLinked(page, held);
      await page.getByRole("button", { name: "Back to Browse", exact: true }).click();
      await waitRows(page, PAGE);
    });
  });
  await check("shell: a 401 ends the session its request was made under and no other: after another account's session replaced it in the document, the late 401 of the first account's completion (left with the query field, or still awaited) leaves the other account signed in", async () => {
    /** A completion of the first account is in flight (`leave` may supersede it) when the other account's session replaces its session. */
    const replaced = async (what, leave) => {
      const { context, page, state } = await open(browser, { width: 1440, colorScheme: "light" });
      // As above: no request but the held ones is in flight when the session is replaced.
      await context.addInitScript(() => { Object.defineProperty(Navigator.prototype, "connection", { get: () => undefined }); });
      try {
        await signIn(page, "#/browse");
        await waitRows(page, PAGE);
        const query = page.getByRole("combobox", { name: "Query", exact: true });
        const completion = state.hold("/api/v1/complete", (body) => body.query === "ty");
        await query.click();
        await query.pressSequentially("ty");
        await completion.seen;
        await leave(page, query);
        // The other account signed in elsewhere in this browser; the account module announces the change, and the dashboard asks who it is.
        state.session = { user: OTHER_USER };
        const identity = state.hold("/api/v1/whoami", () => true);
        await page.evaluate(() => { document.dispatchEvent(new Event("account:changed")); });
        await identity.seen;
        const refused = page.waitForResponse((response) => new URL(response.url()).pathname === "/api/v1/complete" && response.status() === 401);
        completion.release();
        await refused;
        await frames(page);
        identity.release();
        const signedOut = page.getByLabel("Username", { exact: true });
        const account = page.getByRole("button", { name: OTHER_USER, exact: true });
        await signedOut.or(account).first().waitFor();
        assert.equal(await signedOut.count(), 0, `${what}: the 401 of the replaced session's request ended the other account's session`);
        await page.locator('[role="status"]', { hasText: "Signed-in identity changed" }).waitFor();
        await waitRows(page, PAGE);
        assert.equal(await signedOut.count(), 0, `${what}: the other account stays signed in`);
        await state.noNativeDialogs();
      } finally { await context.close(); }
    };
    await replaced("a completion left with the query field", async (page, query) => { await query.blur(); await frames(page); });
    await replaced("a completion still awaited", async () => {});
  });
  await check("shell: a list that is gone accepts nothing: the answer to the analysis of a draft, arriving after a 401 ended the session and the list with it, does not write the draft to the address", async () => {
    const { context, page, state } = await open(browser, { width: 1440, colorScheme: "light" });
    // As above: no request but the held ones is in flight when the session ends.
    await context.addInitScript(() => { Object.defineProperty(Navigator.prototype, "connection", { get: () => undefined }); });
    try {
      await signIn(page, "#/browse");
      await waitRows(page, PAGE);
      const query = page.getByRole("combobox", { name: "Query", exact: true });
      const completion = state.hold("/api/v1/complete", (body) => body.query === "ty");
      const analysis = state.hold("/api/v1/find-analyze", (body) => body.query === "ty");
      await query.click();
      await query.pressSequentially("ty");
      await completion.seen;
      await page.getByRole("button", { name: "Search", exact: true }).click();
      await analysis.seen;
      const address = new URL(page.url()).hash;
      state.session = null;
      completion.release();
      await page.getByLabel("Username", { exact: true }).waitFor();
      const answered = page.waitForResponse((response) => new URL(response.url()).pathname === "/api/v1/find-analyze");
      analysis.release();
      await answered;
      await frames(page);
      assert.equal(new URL(page.url()).hash, address, "the list that is gone did not apply the draft whose analysis it had asked for");
      assert.equal(state.searches.filter((body) => body.query === "ty").length, 0, "and searched nothing");
      await state.noNativeDialogs();
    } finally { await context.close(); }
  });
} finally {
  if (browser !== undefined) await browser.close();
  await new Promise((resolve) => server.close(resolve));
}
assert.equal(results.length, 8);
