// Behavioral blackbox: the built dashboard (web/dist) in pinned Chromium against a controlled API (page routes and a
// routed live socket), not a backend. The masthead's navigation at 390 pixels, where it is a strip that scrolls sideways:
// the current entry stands inside the part of the strip that shows after a load, when another entry becomes current,
// when the Inbox count moves the entries behind it and when the strip's own box changes its size (the window becomes
// that narrow), and the strip is the only thing that is scrolled for it. Nothing else moves the strip: a navigation
// that keeps the entry current leaves it where the reader scrolled it, and the reader's own scrolling sets nothing off.
// Runs alone: HAYSTACK_CHROMIUM=/abs/chrome node tests-browser/masthead-nav.mjs (after `npm run build`).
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
const PHONE = { width: 390, height: 844 }, PHONE_TURNED = { width: PHONE.height, height: PHONE.width };
// One page of a list: taller than the window, so the document scrolls.
const ROWS = 20;
const INBOX = 3;
// The entries in the strip's order, by address. Inbox shows its count behind its label once the count is known.
const ENTRIES = { browse: "Browse", search: "Search", inbox: "Inbox", upstream: "Upstream", skills: "Skill drafts", archive: "Archive" };
const COUNTED = { ...ENTRIES, inbox: `${ENTRIES.inbox}${INBOX}` };
// Positions are fractions of a pixel and a scroll offset is whole pixels: an edge may stand this far outside.
const EDGE_TOLERANCE_PX = 1;
// A record whose one field is a Markdown table far wider than the window: its page makes the document scroll sideways.
const WIDE_RECORD = "notes:wide-table";
const WIDE_TABLE = [" column ", "---", " value "].map((cell) => `|${Array.from({ length: 40 }, () => cell).join("|")}|`).join("\n");

const summary = (index, extra) => ({ key: `notes:record-${index}`, project: "notes", item: `record-${index}`, revision: 1, title: `Record ${index}`, docType: "fact", status: "actual",
  importance: "low", humanAttention: "cleared", tags: [], modifiedAt: "2026-11-17T21:00:00.000Z", modifiedBy: "agent", ...extra });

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

/** One signed-in page with the controlled API. The answer to the masthead's Inbox count waits for `inbox.release()`. */
async function open(browser, viewport) {
  const context = await browser.newContext({ viewport });
  const inbox = {};
  inbox.released = new Promise((resolve) => { inbox.release = resolve; });
  const json = (route, status, value) => route.fulfill({ status, contentType: "application/json", headers: { "Cache-Control": "no-store" }, body: JSON.stringify(value) });
  await context.route(/\/api\//, async (route) => {
    const body = route.request().method() === "POST" ? route.request().postDataJSON() : null;
    switch (new URL(route.request().url()).pathname) {
      case "/api/v1/whoami": await json(route, 200, { userId: USER, userType: "human", tokenId: "browser", activityProjectId: "corporate-activity" }); return;
      // The links of a record, which has none, and the masthead's Inbox count.
      case "/api/v1/search":
        if (body.query.startsWith("linked-to:")) { await json(route, 200, { items: [], cursor: null }); return; }
        await inbox.released;
        await json(route, 200, { items: Array.from({ length: INBOX }, (_, index) => summary(index, { humanAttention: "required" })), cursor: null });
        return;
      case "/api/v1/get": await json(route, 200, { key: body.key, revision: 1, document: { json: JSON.stringify({ title: `Title of ${body.key}`, description: "d", fields: body.key === WIDE_RECORD ? { table: { type: "md", content: WIDE_TABLE } } : {},
        type: "fact", status: "actual", importance: "low", "human-attention": "cleared", links: [], tags: [] }) },
        metadata: { createdAt: "2026-11-17T21:00:00.000Z", createdBy: "agent", modifiedAt: "2026-11-17T21:00:00.000Z", modifiedBy: "agent" } }); return;
      case "/api/v1/history": await json(route, 200, { revisions: [{ revision: 1, modifiedAt: "2026-11-17T21:00:00.000Z", modifiedBy: "agent", tokenId: "default" }] }); return;
      case "/api/v1/find": await json(route, 200, { records: Array.from({ length: ROWS }, (_, index) => ({ summary: summary(index, {}), score: null, description: { text: "d", cut: false }, evidence: [] })),
        cursor: null, mode: null, defaulted: false, fallbackReason: null, relevanceOrdered: false, total: null, nearestPerText: null, pending: "0" }); return;
      case "/api/v1/complete": await json(route, 200, { suggestions: [] }); return;
      case "/api/v1/find-analyze": await json(route, 200, { valid: true, spans: [] }); return;
      case "/api/account/v1": await json(route, 200, { user: { id: USER, login: USER, displayName: "Operator", actor: "actor-op" }, tokens: [], scopes: ["api"] }); return;
      default: await json(route, 404, { error: { code: "not-found", message: "not-found" } });
    }
  });
  await context.routeWebSocket(/\/api\/v1\/live$/, (socket) => {
    socket.onMessage((message) => {
      const frame = JSON.parse(String(message));
      if (frame.kind === "ping") socket.send(JSON.stringify({ kind: "pong", key: null, revision: null, nonce: frame.nonce, clientTs: frame.clientTs, serverTs: Date.now() }));
    });
  });
  const page = await context.newPage();
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  return { context, page, inbox, errors };
}

const strip = (page) => page.getByRole("navigation", { name: "Main navigation" });
const rows = (page) => page.waitForFunction((count) => [...document.querySelectorAll('[aria-label="Record results"]')]
  .some((region) => region.getClientRects().length > 0 && region.querySelectorAll("tbody tr").length === count), ROWS);
const documentScroll = (page) => page.evaluate(() => [window.scrollX, window.scrollY]);
// Runs in the page. The part of a strip that shows is its padding box: there its scrolled content is drawn.
function measure(element) {
  const left = element.getBoundingClientRect().left + element.clientLeft, entry = element.querySelector('[aria-current="page"]');
  const rect = entry.getBoundingClientRect(), topmost = document.elementFromPoint((rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2);
  return { shows: [left, left + element.clientWidth], entry: [rect.left, rect.right], uncovered: topmost !== null && entry.contains(topmost), windowWidth: innerWidth, scrolledBy: element.scrollLeft };
}
/** Waits until the entry with the text `label` is the current one, then fails unless it stands whole in the part of the strip that shows, in the window, with nothing over it. */
async function assertCurrentInView(page, label, when) {
  await page.waitForFunction((text) => document.querySelector('nav[aria-label="Main navigation"] [aria-current="page"]')?.textContent === text, label);
  const { shows, entry, uncovered, windowWidth, scrolledBy } = await strip(page).evaluate(measure);
  const within = ([left, right]) => entry[0] >= left - EDGE_TOLERANCE_PX && entry[1] <= right + EDGE_TOLERANCE_PX;
  const span = ([left, right]) => `${left.toFixed(1)} to ${right.toFixed(1)}`;
  assert.ok(within(shows) && within([0, windowWidth]), `${when}: the current entry ${label} (${span(entry)}) is not in view: `
    + `the strip shows ${span(shows)} of a window ${windowWidth} px wide and is scrolled by ${scrolledBy} px`);
  assert.ok(uncovered, `${when}: something covers the current entry ${label}`);
}
// Every address but Search's shows a list at once; Search waits for a query.
async function load(page, address) {
  await page.goto(`${base}/#/${address}`);
  await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
  if (address !== "search") await rows(page);
}
const goTo = (page, hash) => page.evaluate((target) => { location.hash = target; }, hash);
// Two frames: what a frame's layout sets off (observers) has run when the next frame's callback does.
const frames = (page) => page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
/** The reader scrolls the strip back to its start; fails unless that leaves the current entry cut. */
async function scrollStripToStart(page) {
  await strip(page).evaluate((element) => { element.scrollLeft = 0; });
  const { shows, entry } = await strip(page).evaluate(measure);
  assert.ok(entry[1] > shows[1] + EDGE_TOLERANCE_PX, `at its start the strip cuts the current entry: ${JSON.stringify({ shows, entry })}`);
}
/** Two frames on, fails unless the entry with the text `label` is still the current one and the strip is still scrolled by `offset` pixels, where the reader put it. */
async function assertStripStays(page, label, offset, when) {
  await frames(page);
  const { current, scrolledBy } = await strip(page).evaluate((element) => ({ current: element.querySelector('[aria-current="page"]')?.textContent ?? null, scrolledBy: element.scrollLeft }));
  assert.ok(current === label && scrolledBy === offset, `${when}: the reader had put the strip at ${offset} px with ${label} current; it is at ${scrolledBy} px with ${current} current`);
}

let browser;
const results = [];
async function check(name, viewport, run) {
  const { context, page, inbox, errors } = await open(browser, viewport);
  try {
    await run(page, inbox);
    assert.deepEqual(errors, [], "no page errors");
  } finally { await context.close(); }
  results.push(name);
  console.log(`ok - ${name}`);
}
try {
  browser = await chromium.launch({ executablePath, args: ["--no-sandbox"] });

  for (const address of Object.keys(ENTRIES)) {
    await check(`masthead navigation at 390 px: after a load of #/${address} its entry is in view, before and after the Inbox count arrives`, PHONE, async (page, inbox) => {
      await load(page, address);
      await assertCurrentInView(page, ENTRIES[address], "after the load, before the Inbox count");
      inbox.release();
      await strip(page).locator(".count").waitFor();
      await assertCurrentInView(page, COUNTED[address], "after the load, with the Inbox count");
      assert.deepEqual(await documentScroll(page), [0, 0], "a load leaves the document at its start");
    });
  }

  await check("masthead navigation at 390 px: when another entry becomes current it is brought into view, only the strip is scrolled for it, and the reader's scrolling of the strip stays", PHONE, async (page, inbox) => {
    inbox.release();
    await load(page, "browse");
    await assertCurrentInView(page, ENTRIES.browse, "after the load");
    // By address, and by Back and Forward: between the first entry and the last, which do not fit the strip together.
    await goTo(page, "#/archive");
    await assertCurrentInView(page, ENTRIES.archive, "after the address changed to #/archive");
    await page.goBack();
    await assertCurrentInView(page, ENTRIES.browse, "after Back to #/browse");
    await page.goForward();
    await assertCurrentInView(page, ENTRIES.archive, "after Forward to #/archive");
    // By a link outside the strip.
    await page.getByRole("banner").getByRole("link", { name: "haystack", exact: true }).click();
    await assertCurrentInView(page, ENTRIES.browse, "after the brand link");
    // By the entry itself, of which only an edge shows: clicked at that edge, as a finger would (a locator's click scrolls its target into view first).
    const edge = await strip(page).evaluate((element) => {
      const rect = element.querySelector('a[href="#/archive"]').getBoundingClientRect(), shown = element.getBoundingClientRect().left + element.clientLeft + element.clientWidth;
      return { from: rect.left, to: Math.min(rect.right, shown), y: (rect.top + rect.bottom) / 2, whole: rect.right <= shown };
    });
    assert.ok(!edge.whole && edge.to - edge.from >= 2, `on #/browse only an edge of Archive shows: ${JSON.stringify(edge)}`);
    await page.mouse.click((edge.from + edge.to) / 2, edge.y);
    await assertCurrentInView(page, ENTRIES.archive, "after a click on the edge of Archive");

    // The strip is the reader's to scroll: the scrolling itself sets nothing off.
    await strip(page).evaluate((element) => { element.scrollLeft = 0; });
    await frames(page);
    assert.equal(await strip(page).evaluate((element) => element.scrollLeft), 0, "the strip stays where the reader scrolled it");

    // Only the strip is scrolled. The account page covers the list and no entry is current; leaving it makes Archive current
    // again where the reader left the strip at its start, and the document returns to where the reader left the list.
    await rows(page);
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
    const left = await documentScroll(page);
    assert.ok(left[1] > 0, "the list is scrolled before the account page opens");
    await goTo(page, "#account/tokens");
    await page.getByRole("heading", { name: "Access tokens", exact: true }).waitFor();
    assert.equal(await strip(page).locator('[aria-current="page"]').count(), 0, "no entry is current on the account page");
    assert.equal(await strip(page).evaluate((element) => element.scrollLeft), 0, "the strip is still at its start");
    await page.goBack();
    await assertCurrentInView(page, ENTRIES.archive, "after leaving the account page");
    assert.deepEqual(await documentScroll(page), left, "the document is where the reader left the list: only the strip was scrolled");
  });

  await check("masthead navigation at 390 px: a navigation that keeps the entry current leaves the strip where the reader scrolled it", PHONE, async (page, inbox) => {
    inbox.release();
    await load(page, "archive");
    await strip(page).locator(".count").waitFor();
    await assertCurrentInView(page, ENTRIES.archive, "after the load");
    // A record opened from Archive, and the way back to the list: Archive stays the current entry, and the strip is the reader's.
    const record = summary(0, {}).key;
    await scrollStripToStart(page);
    await page.getByRole("button", { name: record, exact: true }).click();
    await page.getByRole("heading", { name: `Title of ${record}`, exact: true }).waitFor();
    await assertStripStays(page, ENTRIES.archive, 0, "after a record was opened from Archive");
    await page.getByRole("button", { name: "Back to Archive", exact: true }).click();
    await rows(page);
    await assertStripStays(page, ENTRIES.archive, 0, "after the way back to Archive");
  });

  await check("masthead navigation: a phone turned upright, whose window becomes 390 px wide and makes the strip scroll, brings the current entry into view", PHONE_TURNED, async (page, inbox) => {
    inbox.release();
    await load(page, "archive");
    await strip(page).locator(".count").waitFor();
    assert.equal(await strip(page).evaluate((element) => element.scrollWidth - element.clientWidth), 0, "turned on its side the window shows every entry");
    await page.setViewportSize(PHONE);
    await page.waitForFunction((width) => innerWidth === width, PHONE.width);
    await frames(page);
    await assertCurrentInView(page, ENTRIES.archive, "after the window became 390 px wide");
    assert.deepEqual(await documentScroll(page), [0, 0], "the document stays at its start");
  });

  await check("masthead navigation at 390 px: the document is not moved when the Inbox count arrives while the reader has scrolled a record's wide table sideways", PHONE, async (page, inbox) => {
    await page.goto(`${base}/#/item/${encodeURIComponent(WIDE_RECORD)}`);
    await page.getByRole("heading", { name: `Title of ${WIDE_RECORD}`, exact: true }).waitFor();
    const wrap = page.locator(".md-table-wrap").first();
    await wrap.locator("table").waitFor();
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, "the wide table scrolls inside its wrapper without overflowing the document");
    const left = await wrap.evaluate((element) => { element.scrollLeft = element.scrollWidth; return element.scrollLeft; });
    assert.ok(left > 0, "the record's table scrolls sideways inside its wrapper");
    inbox.release();
    await strip(page).locator(".count").waitFor();
    assert.equal(await wrap.evaluate((element) => element.scrollLeft), left, "the table stays where the reader left it");
    assert.deepEqual(await documentScroll(page), [0, 0], "the document stays at its start");
  });
} finally {
  if (browser !== undefined) await browser.close();
  await new Promise((resolve) => server.close(resolve));
}
assert.equal(results.length, Object.keys(ENTRIES).length + 4);
