// The masthead's navigation at 390 pixels, where it is a strip that scrolls sideways (redesign spec §3.1 shell): the current
// entry stands inside the part of the strip that shows after a load, when another entry becomes current, when the attention
// dot moves the entries behind it and when the strip's own box changes its size (the window becomes that narrow), and the
// strip is the only thing that is scrolled for it. Nothing else moves the strip: a navigation that keeps the entry current
// and the reading place a transcript writes into the address leave it where the reader scrolled it, and the reader's own
// scrolling sets nothing off.
// Behavioral-Active Blackbox / Good Communication: real React app, scripted Chronicle server (SearchFixture).
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';
import { chromium } from 'playwright-core';
import { api } from './fixture.mjs';
import { SearchFixture } from './search-fixture.mjs';

if (!process.env.PLAYWRIGHT_BROWSERS_PATH) throw new Error('Provisioned browsers required; no downloads.');
const server = await createServer({ root: fileURLToPath(new URL('..', import.meta.url)), server: { host: '127.0.0.1', port: 0, watch: null }, logLevel: 'error' });
await server.listen();
const origin = `http://127.0.0.1:${server.httpServer.address().port}`;
const browser = await chromium.launch({ headless: true });
// The production transport deadlines: the short-deadline harness reconnects under host load, which clears views by design.
const PAGE = 'tests-browser/live-archive.html';
const PHONE = { width: 390, height: 844 }, PHONE_TURNED = { width: PHONE.height, height: PHONE.width };
// The entries in the strip's order, by address.
const ENTRIES = { '#/archive': 'Archive', '#/search': 'Search', '#/activity': 'Activity', '#/access': 'Access', '#/mcp': 'MCP' };
const ARCHIVE = '#/archive', ACTIVITY = '#/activity', LAST = '#/mcp', HOME_LABEL = 'Search', ACCOUNT_PAGE = '#account/tokens', JOBS = '#/activity/jobs';
// A message of a transcript's first page, far enough down for the reader to scroll to it.
const READ_TO = 'm6';
// Enough Archive rows and jobs for a document taller than the window, and where the reader leaves it.
const ARCHIVE_ROWS = 60, JOB_ROWS = 40, READING_PLACE = 300;
// Positions are fractions of a pixel and a scroll offset is whole pixels: an edge may stand this far outside.
const EDGE_TOLERANCE_PX = 1;
// How long a wait of this script may last before it fails.
const WAIT_MS = 10_000;
let cases = 0;

// The reply to every Activity read waits for releaseAttention(): the masthead takes the dot beside Activity from one.
class HeldAttention extends SearchFixture {
  #held = []; #released = false;
  handle(operation, envelope, send, entry) {
    if (this.#released || !(operation instanceof api.Operation_Activity)) return super.handle(operation, envelope, send, entry);
    this.#held.push(() => send(new api.Result_Activity(this.activityResult(operation.query))));
    return true;
  }
  releaseAttention() { this.#released = true; for (const reply of this.#held.splice(0)) reply(); }
}
async function run(name, viewport, body) {
  const context = await browser.newContext({ viewport }), page = await context.newPage(), fixture = new HeldAttention(), errors = [];
  page.setDefaultTimeout(WAIT_MS);
  page.on('pageerror', error => errors.push(error.message));
  fixture.archiveRowCount = ARCHIVE_ROWS; fixture.activityJobs = Array.from({ length: JOB_ROWS }, (_, index) => fixture.jobAt(index));
  await fixture.install(page);
  try {
    await body({ page, fixture });
    assert.deepEqual(errors, [], 'no page errors');
  } finally { await context.close(); }
  cases++; console.log(`PASS masthead navigation: ${name}`);
}
const strip = page => page.getByRole('navigation', { name: 'Main navigation', exact: true });
const documentScroll = page => page.evaluate(() => [window.scrollX, window.scrollY]);
const goTo = (page, hash) => page.evaluate(target => { location.hash = target; }, hash);
// Two frames: what a frame's layout sets off (observers) has run when the next frame's callback does.
const frames = page => page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
const scrollRange = page => page.evaluate(() => [document.documentElement.scrollWidth - innerWidth, document.documentElement.scrollHeight - innerHeight]);
/**
 * Scrolls the document to `left`, `top` and returns once the page has been told of it (the router keeps the place of a history
 * entry from scroll events). It first waits until the document can scroll that far (its rows may still be on their way), and it
 * fails, saying what was missing, when the document cannot or when no scroll event follows.
 */
async function scrollDocumentTo(page, left, top) {
  await page.waitForFunction(([x, y]) => document.documentElement.scrollWidth - innerWidth >= x && document.documentElement.scrollHeight - innerHeight >= y, [left, top])
    .catch(async () => assert.fail(`the document cannot scroll to ${left}, ${top}: after ${WAIT_MS} ms its scroll range is ${await scrollRange(page)}`));
  const missing = await page.evaluate(([x, y, wait]) => new Promise(resolve => {
    const timer = setTimeout(() => resolve(`no scroll event within ${wait} ms of scrolling to ${x}, ${y}: the document is at ${scrollX}, ${scrollY}`), wait);
    window.addEventListener('scroll', () => { clearTimeout(timer); resolve(null); }, { once: true });
    window.scrollTo(x, y);
  }), [left, top, WAIT_MS]);
  if (missing !== null) assert.fail(missing);
}
async function load(page, address) {
  await page.goto(`${origin}/${PAGE}${address}`);
  await strip(page).getByRole('link', { name: HOME_LABEL, exact: true }).waitFor();
}
async function showAttention(page, fixture) { fixture.releaseAttention(); await strip(page).locator('.nav-dot').waitFor(); }
/** The reader scrolls the strip back to its start; fails unless that leaves the current entry cut. */
async function scrollStripToStart(page) {
  await strip(page).evaluate(element => { element.scrollLeft = 0; });
  const { shows, entry } = await strip(page).evaluate(measure);
  assert.ok(entry[1] > shows[1] + EDGE_TOLERANCE_PX, `at its start the strip cuts the current entry: ${JSON.stringify({ shows, entry })}`);
}
/** The reader scrolls the strip to its end; fails unless that leaves the current entry cut. Returns the strip's offset there. */
async function scrollStripToEnd(page) {
  const end = await strip(page).evaluate(element => { element.scrollLeft = element.scrollWidth; return element.scrollLeft; });
  const { shows, entry } = await strip(page).evaluate(measure);
  assert.ok(entry[0] < shows[0] - EDGE_TOLERANCE_PX, `at its end the strip cuts the current entry: ${JSON.stringify({ end, shows, entry })}`);
  return end;
}
/** Two frames on, fails unless the entry with the text `label` is still the current one and the strip is still scrolled by `offset` pixels, where the reader put it. */
async function assertStripStays(page, label, offset, when) {
  await frames(page);
  const { current, scrolledBy } = await strip(page).evaluate(element => ({ current: element.querySelector('[aria-current="page"]')?.textContent ?? null, scrolledBy: element.scrollLeft }));
  assert.ok(current === label && scrolledBy === offset, `${when}: the reader had put the strip at ${offset} px with ${label} current; it is at ${scrolledBy} px with ${current} current`);
}
// Runs in the page. The part of a strip that shows is its padding box: there its scrolled content is drawn.
function measure(element) {
  const left = element.getBoundingClientRect().left + element.clientLeft, entry = element.querySelector('[aria-current="page"]');
  const rect = entry.getBoundingClientRect(), topmost = document.elementFromPoint((rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2);
  return { shows: [left, left + element.clientWidth], entry: [rect.left, rect.right], uncovered: topmost !== null && entry.contains(topmost), windowWidth: innerWidth, scrolledBy: element.scrollLeft };
}
/** Waits until the entry with the text `label` is the current one, then fails unless it stands whole in the part of the strip that shows, in the window, with nothing over it. */
async function assertCurrentInView(page, label, when) {
  await page.waitForFunction(text => document.querySelector('nav[aria-label="Main navigation"] [aria-current="page"]')?.textContent === text, label);
  const { shows, entry, uncovered, windowWidth, scrolledBy } = await strip(page).evaluate(measure);
  const within = ([left, right]) => entry[0] >= left - EDGE_TOLERANCE_PX && entry[1] <= right + EDGE_TOLERANCE_PX;
  const span = ([left, right]) => `${left.toFixed(1)} to ${right.toFixed(1)}`;
  assert.ok(within(shows) && within([0, windowWidth]), `${when}: the current entry ${label} (${span(entry)}) is not in view: `
    + `the strip shows ${span(shows)} of a window ${windowWidth} px wide and is scrolled by ${scrolledBy} px`);
  assert.ok(uncovered, `${when}: something covers the current entry ${label}`);
}

try {
  for (const [address, label] of Object.entries(ENTRIES)) {
    await run(`390 px, after a load of ${address} its entry is in view, before and after the attention dot arrives`, PHONE, async ({ page, fixture }) => {
      await load(page, address);
      await assertCurrentInView(page, label, 'after the load, before the attention dot');
      await showAttention(page, fixture);
      await assertCurrentInView(page, label, 'after the load, with the attention dot');
      assert.deepEqual(await documentScroll(page), [0, 0], 'a load leaves the document at its start');
    });
  }

  await run('390 px, when another entry becomes current it is brought into view, only the strip is scrolled for it, and the reader\'s scrolling of the strip stays', PHONE, async ({ page, fixture }) => {
    await load(page, ARCHIVE);
    await showAttention(page, fixture);
    await assertCurrentInView(page, ENTRIES[ARCHIVE], 'after the load');
    // By address, and by Back and Forward: between the first entry and the last, which do not fit the strip together.
    await goTo(page, LAST);
    await assertCurrentInView(page, ENTRIES[LAST], `after the address changed to ${LAST}`);
    await page.goBack();
    await assertCurrentInView(page, ENTRIES[ARCHIVE], `after Back to ${ARCHIVE}`);
    await page.goForward();
    await assertCurrentInView(page, ENTRIES[LAST], `after Forward to ${LAST}`);
    // By a link outside the strip.
    await page.getByRole('link', { name: 'Chronicle home', exact: true }).click();
    await assertCurrentInView(page, HOME_LABEL, 'after the brand link');
    // By an entry of which only an edge shows: clicked at that edge, as a finger would (a locator's click scrolls its target into view first).
    const edge = await strip(page).evaluate(element => {
      const shown = element.getBoundingClientRect().left + element.clientLeft + element.clientWidth;
      const cut = [...element.children].map(entry => ({ label: entry.textContent, rect: entry.getBoundingClientRect() })).find(({ rect }) => rect.left < shown && rect.right > shown);
      return cut === undefined ? null : { label: cut.label, from: cut.rect.left, to: shown, y: (cut.rect.top + cut.rect.bottom) / 2 };
    });
    assert.ok(edge !== null && edge.to - edge.from >= 2, `only an edge of one entry shows: ${JSON.stringify(edge)}`);
    await page.mouse.click((edge.from + edge.to) / 2, edge.y);
    await assertCurrentInView(page, edge.label, `after a click on the edge of ${edge.label}`);

    // The strip is the reader's to scroll: the scrolling itself sets nothing off.
    await goTo(page, ARCHIVE);
    await assertCurrentInView(page, ENTRIES[ARCHIVE], `after the address changed to ${ARCHIVE}`);
    const end = await strip(page).evaluate(element => { element.scrollLeft = element.scrollWidth; return element.scrollLeft; });
    assert.ok(end > 0, 'the strip scrolls');
    await frames(page);
    assert.equal(await strip(page).evaluate(element => element.scrollLeft), end, 'the strip stays where the reader scrolled it');

    // Only the strip is scrolled. The account page covers the Archive and no entry is current; leaving it makes Archive
    // current again where the reader left the strip at its end, and the document returns to where the reader left the list.
    await scrollDocumentTo(page, 0, READING_PLACE);
    assert.deepEqual(await documentScroll(page), [0, READING_PLACE], 'the Archive is scrolled before the account page opens');
    await goTo(page, ACCOUNT_PAGE);
    await page.getByRole('heading', { name: 'Access tokens', exact: true }).waitFor();
    assert.equal(await strip(page).locator('[aria-current="page"]').count(), 0, 'no entry is current on the account page');
    assert.equal(await strip(page).evaluate(element => element.scrollLeft), end, 'the strip is still at its end');
    await page.goBack();
    await assertCurrentInView(page, ENTRIES[ARCHIVE], 'after leaving the account page');
    await page.waitForFunction(top => scrollY === top, READING_PLACE);
    assert.deepEqual(await documentScroll(page), [0, READING_PLACE], 'the document is where the reader left the list: only the strip was scrolled');
  });

  await run('390 px, a navigation that keeps the entry current leaves the strip where the reader scrolled it', PHONE, async ({ page, fixture }) => {
    await load(page, ACTIVITY);
    await showAttention(page, fixture);
    await assertCurrentInView(page, ENTRIES[ACTIVITY], 'after the load');
    // Another section of Activity: Activity stays the current entry, and the strip is the reader's.
    await scrollStripToStart(page);
    await goTo(page, JOBS);
    await page.locator('main[aria-label="Activity"][data-section="jobs"]').waitFor();
    await assertStripStays(page, ENTRIES[ACTIVITY], 0, `after the address changed to ${JOBS}`);
  });

  await run('390 px, the reading place a transcript writes into the address while the reader scrolls it leaves the strip where the reader scrolled it', PHONE, async ({ page, fixture }) => {
    await load(page, ARCHIVE);
    await showAttention(page, fixture);
    await assertCurrentInView(page, ENTRIES[ARCHIVE], 'after the load');
    // A session opened from Archive: Archive stays the current entry.
    await page.getByRole('main', { name: 'Archive', exact: true }).getByRole('table', { name: 'Conversations', exact: true }).locator('tbody tr[data-row-id]').first().getByRole('link').click();
    const transcript = page.getByRole('main', { name: 'Session', exact: true }).locator('[data-pane="transcript"]');
    await transcript.locator(`#message-${READ_TO}`).waitFor();
    const end = await scrollStripToEnd(page);
    await assertStripStays(page, ENTRIES[ARCHIVE], end, 'before the transcript is scrolled');
    // The reader scrolls the transcript: when the scrolling ends, the message at its top is written into the address (`at`).
    const readingPlace = () => page.evaluate(() => new URLSearchParams(location.hash.split('?')[1]).get('at'));
    assert.notEqual(await readingPlace(), READ_TO, `the address does not hold the reading place ${READ_TO} yet`);
    await transcript.evaluate((pane, id) => {
      const message = document.getElementById(`message-${id}`);
      pane.scrollTo({ top: message.getBoundingClientRect().top - pane.getBoundingClientRect().top + pane.scrollTop, behavior: 'instant' });
    }, READ_TO);
    await page.waitForFunction(id => new URLSearchParams(location.hash.split('?')[1]).get('at') === id, READ_TO);
    await assertStripStays(page, ENTRIES[ARCHIVE], end, `after the transcript wrote the reading place ${READ_TO} into the address`);
  });

  await run('a phone turned upright, whose window becomes 390 px wide and makes the strip scroll, brings the current entry into view', PHONE_TURNED, async ({ page, fixture }) => {
    await load(page, LAST);
    await showAttention(page, fixture);
    assert.equal(await strip(page).evaluate(element => element.scrollWidth - element.clientWidth), 0, 'turned on its side the window shows every entry');
    await page.setViewportSize(PHONE);
    await page.waitForFunction(width => innerWidth === width, PHONE.width);
    await frames(page);
    await assertCurrentInView(page, ENTRIES[LAST], 'after the window became 390 px wide');
    assert.deepEqual(await documentScroll(page), [0, 0], 'the document stays at its start');
  });

  await run('390 px, the document is not moved when the attention dot arrives while the reader has scrolled a widened Jobs table sideways', PHONE, async ({ page, fixture }) => {
    await load(page, JOBS);
    const jobs = page.getByRole('main', { name: 'Activity', exact: true }).getByRole('region', { name: 'Jobs', exact: true });
    await jobs.locator('tbody tr[data-row-id]').first().waitFor();
    // Every column at its greatest width: the table is wider than the window.
    for (const resizer of await jobs.getByRole('separator').all()) { await resizer.focus(); await page.keyboard.press('End'); }
    const [sideways] = await scrollRange(page);
    assert.ok(sideways > 0, 'the widened table makes the document scroll sideways');
    await scrollDocumentTo(page, sideways, READING_PLACE);
    const left = await documentScroll(page);
    assert.deepEqual(left, [sideways, READING_PLACE], 'the reader has scrolled to the table\'s end');
    await showAttention(page, fixture);
    assert.deepEqual(await documentScroll(page), left, 'the document is where the reader left the table');
  });
  assert.equal(cases, Object.keys(ENTRIES).length + 5);
  console.log(`PASS ${cases} masthead navigation cases`);
} finally { await browser.close(); await server.close(); }
