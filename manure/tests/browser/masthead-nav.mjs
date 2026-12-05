// The masthead's navigation at 390 px over the real API, where it is a strip that scrolls sideways: the current entry stands
// inside the part of the strip that shows after a load, when another entry becomes current and when the strip's own box
// changes its size (the window becomes that narrow), and the strip is the only thing that is scrolled for it. Nothing else
// moves the strip: a navigation that keeps the entry current leaves it where the reader scrolled it, and the reader's own
// scrolling sets nothing off. At 360 px, where the strip is narrower than an entry, the entry shows from its start.
// Runnable alone: `node masthead-nav.mjs < payload.json` (payload from test_browser_masthead_nav.py).
// Credentials arrive over stdin and never appear in the output.
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import path from "node:path";

let raw = "";
for await (const chunk of process.stdin) raw += chunk;
const input = JSON.parse(raw);
const { chromium } = createRequire(path.join(input.core, "package.json"))("playwright-core");
const browser = await chromium.launch({ executablePath: input.browser, args: ["--no-sandbox", "--no-proxy-server", `--host-resolver-rules=${input.resolver}`] });
const results = [];
const PHONE = { width: 390, height: 844 }, PHONE_TURNED = { width: PHONE.height, height: PHONE.width }, NARROW_PHONE = { width: 360, height: 800 };
// The entries in the strip's order, by address.
const ENTRIES = { "#/artifacts": "Artifacts", "#/search": "Search", "#/upload": "Upload", "#/cli": "CLI" };
const FIRST = "#/artifacts", LAST = "#/cli", ACCOUNT_PAGE = "#account/tokens";
// A tag no fixture artifact has: an expression to apply by address.
const TAG = "masthead";
// Positions are fractions of a pixel and a scroll offset is whole pixels: an edge may stand this far outside.
const EDGE_TOLERANCE_PX = 1;

const strip = (page) => page.getByRole("navigation", { name: "Main navigation", exact: true });
const documentScroll = (page) => page.evaluate(() => [window.scrollX, window.scrollY]);
const goTo = (page, hash) => page.evaluate((target) => { location.hash = target; }, hash);
// Two frames: what a frame's layout sets off (observers) has run when the next frame's callback does.
const frames = (page) => page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
const listed = (page) => page.getByText(`End of list · ${input.records} artifacts`, { exact: true }).waitFor();
async function signIn(page, address) {
  await page.goto(input.base + "/" + address, { waitUntil: "domcontentloaded" });
  await page.locator("[data-account-login] input[name=login]").fill(input.login);
  await page.locator("[data-account-login] input[name=password]").fill(input.loginPassword);
  await page.locator("[data-account-login] button[type=submit]").click();
  await page.getByRole("button", { name: input.userId }).waitFor();
}
// Runs in the page. The part of a strip that shows is its padding box: there its scrolled content is drawn.
function measure(element) {
  const left = element.getBoundingClientRect().left + element.clientLeft, entry = element.querySelector('[aria-current="page"]');
  const rect = entry.getBoundingClientRect(), topmost = document.elementFromPoint((rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2);
  return { shows: [left, left + element.clientWidth], entry: [rect.left, rect.right], uncovered: topmost !== null && entry.contains(topmost), windowWidth: innerWidth, scrolledBy: element.scrollLeft };
}
const currentIs = (page, label) => page.waitForFunction((text) => document.querySelector('nav[aria-label="Main navigation"] [aria-current="page"]')?.textContent === text, label);
/** The reader scrolls the strip to its end; fails unless that leaves the current entry cut. Returns the strip's offset there. */
async function scrollStripToEnd(page) {
  const end = await strip(page).evaluate((element) => { element.scrollLeft = element.scrollWidth; return element.scrollLeft; });
  const { shows, entry } = await strip(page).evaluate(measure);
  assert.ok(entry[0] < shows[0] - EDGE_TOLERANCE_PX, `at its end the strip cuts the current entry: ${JSON.stringify({ end, shows, entry })}`);
  return end;
}
/** Two frames on, fails unless the entry with the text `label` is still the current one and the strip is still scrolled by `offset` pixels, where the reader put it. */
async function assertStripStays(page, label, offset, when) {
  await frames(page);
  const { current, scrolledBy } = await strip(page).evaluate((element) => ({ current: element.querySelector('[aria-current="page"]')?.textContent ?? null, scrolledBy: element.scrollLeft }));
  assert.ok(current === label && scrolledBy === offset, `${when}: the reader had put the strip at ${offset} px with ${label} current; it is at ${scrolledBy} px with ${current} current`);
}
/** Waits until the entry with the text `label` is the current one, then fails unless it stands whole in the part of the strip that shows, in the window, with nothing over it. */
async function assertCurrentInView(page, label, when) {
  await currentIs(page, label);
  const { shows, entry, uncovered, windowWidth, scrolledBy } = await strip(page).evaluate(measure);
  const within = ([left, right]) => entry[0] >= left - EDGE_TOLERANCE_PX && entry[1] <= right + EDGE_TOLERANCE_PX;
  const span = ([left, right]) => `${left.toFixed(1)} to ${right.toFixed(1)}`;
  assert.ok(within(shows) && within([0, windowWidth]), `${when}: the current entry ${label} (${span(entry)}) is not in view: `
    + `the strip shows ${span(shows)} of a window ${windowWidth} px wide and is scrolled by ${scrolledBy} px`);
  assert.ok(uncovered, `${when}: something covers the current entry ${label}`);
}

const check = async (name, viewport, run) => {
  const context = await browser.newContext({ viewport });
  try {
    const page = await context.newPage(), problems = [];
    page.setDefaultTimeout(15000);
    page.on("pageerror", (error) => problems.push("pageerror: " + error.message));
    page.on("dialog", (dialog) => { problems.push("native dialog: " + dialog.type()); dialog.dismiss().catch(() => {}); });
    await run(page);
    assert.deepEqual(problems, []);
    results.push({ name, ok: true });
  } catch (error) {
    results.push({ name, ok: false, error: error.message.split("\n").slice(0, 8).join(" ").split(input.loginPassword).join("[REDACTED]") });
  } finally { await context.close(); }
};

for (const [address, label] of Object.entries(ENTRIES)) {
  await check(`at 390 px the entry of ${address} is in view after signing in there and after a reload`, PHONE, async (page) => {
    await signIn(page, address);
    await assertCurrentInView(page, label, "after signing in");
    await page.reload({ waitUntil: "domcontentloaded" });
    await page.getByRole("button", { name: input.userId }).waitFor();
    await assertCurrentInView(page, label, "after a reload");
    assert.deepEqual(await documentScroll(page), [0, 0], "a load leaves the document at its start");
  });
}

await check("at 390 px when another entry becomes current it is brought into view, only the strip is scrolled for it, and the reader's scrolling of the strip stays", PHONE, async (page) => {
  await signIn(page, FIRST);
  await assertCurrentInView(page, ENTRIES[FIRST], "after signing in");
  // By address, and by Back and Forward: between the first entry and the last, which do not fit the strip together.
  await goTo(page, LAST);
  await assertCurrentInView(page, ENTRIES[LAST], `after the address changed to ${LAST}`);
  await page.goBack();
  await assertCurrentInView(page, ENTRIES[FIRST], `after Back to ${FIRST}`);
  await page.goForward();
  await assertCurrentInView(page, ENTRIES[LAST], `after Forward to ${LAST}`);
  // By a link outside the strip.
  await page.getByRole("banner").getByRole("link", { name: "manure", exact: true }).click();
  await assertCurrentInView(page, ENTRIES[FIRST], "after the brand link");
  // By an entry of which only an edge shows: clicked at that edge, as a finger would (a locator's click scrolls its target into view first).
  const edge = await strip(page).evaluate((element) => {
    const shown = element.getBoundingClientRect().left + element.clientLeft + element.clientWidth;
    const cut = [...element.children].map((entry) => ({ label: entry.textContent, rect: entry.getBoundingClientRect() })).find(({ rect }) => rect.left < shown && rect.right > shown);
    return cut === undefined ? null : { label: cut.label, from: cut.rect.left, to: shown, y: (cut.rect.top + cut.rect.bottom) / 2 };
  });
  assert.ok(edge !== null && edge.to - edge.from >= 2, `only an edge of one entry shows: ${JSON.stringify(edge)}`);
  await page.mouse.click((edge.from + edge.to) / 2, edge.y);
  await assertCurrentInView(page, edge.label, `after a click on the edge of ${edge.label}`);

  // The strip is the reader's to scroll: the scrolling itself sets nothing off.
  await goTo(page, FIRST);
  await assertCurrentInView(page, ENTRIES[FIRST], `after the address changed to ${FIRST}`);
  const end = await strip(page).evaluate((element) => { element.scrollLeft = element.scrollWidth; return element.scrollLeft; });
  assert.ok(end > 0, "the strip scrolls");
  await frames(page);
  assert.equal(await strip(page).evaluate((element) => element.scrollLeft), end, "the strip stays where the reader scrolled it");

  // Only the strip is scrolled. The account page covers the catalogue and no entry is current; leaving it makes Artifacts
  // current again where the reader left the strip at its end, and the document returns to where the reader left the list.
  await listed(page);
  await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
  const left = await documentScroll(page);
  assert.ok(left[1] > 0, "the catalogue is scrolled before the account page opens");
  await goTo(page, ACCOUNT_PAGE);
  await page.getByRole("heading", { name: "Access tokens", exact: true }).waitFor();
  assert.equal(await strip(page).locator('[aria-current="page"]').count(), 0, "no entry is current on the account page");
  assert.equal(await strip(page).evaluate((element) => element.scrollLeft), end, "the strip is still at its end");
  await page.goBack();
  await assertCurrentInView(page, ENTRIES[FIRST], "after leaving the account page");
  assert.deepEqual(await documentScroll(page), left, "the document is where the reader left the catalogue: only the strip was scrolled");
});

await check("at 390 px a navigation that keeps the entry current leaves the strip where the reader scrolled it", PHONE, async (page) => {
  await signIn(page, FIRST);
  await assertCurrentInView(page, ENTRIES[FIRST], "after signing in");
  await listed(page);
  // An expression applied by address in the catalogue: Artifacts stays the current entry and is marked again, and the strip is the reader's.
  const end = await scrollStripToEnd(page);
  await goTo(page, `${FIRST}?query=tag%3A${TAG}`);
  await page.waitForFunction((tag) => document.querySelector("#filter-text").value.includes(tag), TAG);
  await assertStripStays(page, ENTRIES[FIRST], end, "after an expression was applied by address in the catalogue");
});

await check("a phone turned upright, whose window becomes 390 px wide and makes the strip scroll, brings the current entry into view", PHONE_TURNED, async (page) => {
  await signIn(page, LAST);
  await currentIs(page, ENTRIES[LAST]);
  assert.equal(await strip(page).evaluate((element) => element.scrollWidth - element.clientWidth), 0, "turned on its side the window shows every entry");
  await page.setViewportSize(PHONE);
  await page.waitForFunction((width) => innerWidth === width, PHONE.width);
  await frames(page);
  await assertCurrentInView(page, ENTRIES[LAST], "after the window became 390 px wide");
  assert.deepEqual(await documentScroll(page), [0, 0], "the document stays at its start");
});

await check("at 360 px, where the strip is narrower than an entry, the current entry shows from its start, and marking it again leaves the strip where it is", NARROW_PHONE, async (page) => {
  const SEARCH = "#/search";
  // Where the current entry starts in the part of the strip that shows, and how wide the two are.
  const place = () => strip(page).evaluate((element) => {
    const rect = element.querySelector('[aria-current="page"]').getBoundingClientRect();
    return { start: rect.left - element.getBoundingClientRect().left - element.clientLeft, entryWidth: rect.width, shownWidth: element.clientWidth, scrolledBy: element.scrollLeft };
  });
  await signIn(page, SEARCH);
  await currentIs(page, ENTRIES[SEARCH]);
  const first = await place();
  assert.ok(first.entryWidth > first.shownWidth, `the strip is narrower than the entry: ${JSON.stringify(first)}`);
  assert.ok(Math.abs(first.start) <= EDGE_TOLERANCE_PX, `the entry starts where the shown part starts: ${JSON.stringify(first)}`);
  // An expression applied by address in the same view: the entry stays current and is marked again.
  await goTo(page, `${SEARCH}?query=tag%3A${TAG}`);
  await page.waitForFunction((tag) => document.querySelector("#filter-text").value.includes(tag), TAG);
  assert.deepEqual(await place(), first, "the strip is where it was");
});

await browser.close();
process.stdout.write(JSON.stringify(results));
process.exitCode = results.every((result) => result.ok) ? 0 : 1;
