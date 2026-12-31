// The masthead's navigation at 390 px over the real API, where it is a strip that scrolls sideways: the current entry stands
// inside the part of the strip that shows after a load, when another entry becomes current and when the strip's own box
// changes its size (the window becomes that narrow), and the strip is the only thing that is scrolled for it. Nothing else
// moves the strip: a navigation that keeps the entry current leaves it where the reader scrolled it, and the reader's own
// scrolling sets nothing off. At 360 px, where the strip is narrower than an entry, the entry shows from its start.
// With path-mode hosting, in a window of 1100 px and narrower, the hosting chip shows its warning icon and the connection
// pill its dot without their labels: the masthead then fits the window for the fixture's user (masthead-hostings.mjs: its
// end group is no wider than with subdomain hosting for the same user) and at 390 px the strip has room. Above that width,
// and with subdomain hosting, the labels show and the boxes that the cases compare are the desktop's. For the chip of
// unknown isolation the labels show; its case checks nothing else: the geometry of that state is not compared.
// Runnable alone: `node masthead-nav.mjs < payload.json` (payload from test_browser_masthead_nav.py).
// Credentials arrive over stdin and never appear in the output.
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import path from "node:path";
import { posted } from "./wire.mjs";

let raw = "";
for await (const chunk of process.stdin) raw += chunk;
const input = JSON.parse(raw);
const { chromium } = createRequire(path.join(input.core, "package.json"))("playwright-core");
const browser = await chromium.launch({ executablePath: input.browser, args: ["--no-sandbox", "--no-proxy-server", `--host-resolver-rules=${input.resolver}`] });
const results = [];
// The fixture server's hosting: every artifact on an origin of its own ("separate"), or all under the dashboard's origin
// ("path"), of which the masthead warns with a chip.
const PATH_MODE = { separate: false, path: true }[input.hosting];
assert.equal(typeof PATH_MODE, "boolean", `the hosting is "separate" or "path": ${input.hosting}`);
const PHONE = { width: 390, height: 844 }, PHONE_TURNED = { width: PHONE.height, height: PHONE.width }, NARROW_PHONE = { width: 360, height: 800 };
const DESKTOP = { width: 1440, height: 900 };
// With path-mode hosting the chip and the pill show without their labels in a window this wide and narrower.
const LABELS_CLIPPED_TO = 1100;
// Widths between the phone's and that one, of which the first two did not hold the path-mode masthead with its labels.
const BETWEEN = [721, 800, 1000];
// In a window this wide and narrower the phone layout clips the user's name from view and gives the strip what is left.
const PHONE_LAYOUT_TO = 720;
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
// The masthead is complete: the account button is there, and the read of the capabilities has been answered or has
// failed, which decides the hosting chip and with it the room of the strip.
async function signedIn(page) {
  await page.getByRole("button", { name: input.userId }).waitFor();
  await page.waitForFunction(() => document.querySelector("#path-mode-warning").dataset.hosting !== undefined);
}
async function signIn(page, address) {
  await page.goto(input.base + "/" + address, { waitUntil: "domcontentloaded" });
  await page.locator("[data-account-login] input[name=login]").fill(input.login);
  await page.locator("[data-account-login] input[name=password]").fill(input.loginPassword);
  await page.locator("[data-account-login] button[type=submit]").click();
  await signedIn(page);
}
async function resize(page, width) {
  await page.setViewportSize({ width, height: PHONE.height });
  await page.waitForFunction((expected) => innerWidth === expected, width);
  await frames(page);
}
// Runs in the page: the hosting chip and the connection pill as the reader sees them, and what they leave to the rest. A label
// that is clipped from view is a box of one pixel; one that shows has the size of its text.
function mastheadEnd() {
  const shows = (element) => { const rect = element.getBoundingClientRect(); return rect.width > 1 && rect.height > 1; };
  const chip = document.querySelector("#path-mode-warning"), pill = document.querySelector("#connection-button"), strip = document.querySelector("#main-nav");
  const account = document.querySelector("#user-menu-button"), end = document.querySelector(".masthead-end").getBoundingClientRect();
  const icon = chip.querySelector("svg").getBoundingClientRect(), chipBox = chip.getBoundingClientRect(), stripBox = strip.getBoundingClientRect();
  // A control of the end group, measured from the group's start.
  const within = (element) => { const rect = element.getBoundingClientRect(); return { from: rect.left - end.left, width: rect.width, height: rect.height }; };
  return { windowWidth: innerWidth, documentWidth: document.documentElement.scrollWidth, accountEndsAt: account.getBoundingClientRect().right,
    stripShows: strip.clientWidth, widestEntry: Math.max(...[...strip.children].map((entry) => entry.getBoundingClientRect().width)),
    chip: chip.hidden ? null : { width: chipBox.width, hosting: chip.dataset.hosting, title: chip.title, label: chip.querySelector("#path-mode-label").textContent,
      labelShows: shows(chip.querySelector("#path-mode-label")), iconShows: icon.width > 1 && icon.left >= chipBox.left && icon.right <= chipBox.right },
    pill: { width: pill.getBoundingClientRect().width, label: pill.querySelector(".conn-text").textContent, labelShows: shows(pill.querySelector(".conn-text")),
      dotWidth: parseFloat(getComputedStyle(pill, "::before").width) },
    // Every control of the end group, the group measured from the window's end, and the strip measured from the window's start.
    boxes: { chip: chip.hidden ? null : within(chip), pill: within(pill), theme: within(document.querySelector("#theme-button")), account: within(account),
      end: { beforeWindowEnd: innerWidth - end.right, width: end.width }, strip: { from: stripBox.left, width: stripBox.width, height: stripBox.height } } };
}
/** The masthead's end group once the connection is Live (the pill's last label). */
async function settledEnd(page) {
  await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
  await frames(page);
  return page.evaluate(mastheadEnd);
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
    await signedIn(page);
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

// With subdomain hosting only: with path-mode hosting the strip is wider than every entry at this width.
if (!PATH_MODE) await check("at 360 px, where the strip is narrower than an entry, the current entry shows from its start, and marking it again leaves the strip where it is", NARROW_PHONE, async (page) => {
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

if (PATH_MODE) {
  for (const width of [LABELS_CLIPPED_TO, PHONE.width]) {
    await check(`with path-mode hosting at ${width} px the hosting chip shows its warning icon and the connection pill its dot without their labels, and each keeps its name and what it opens`, { width, height: PHONE.height }, async (page) => {
      await signIn(page, FIRST);
      const end = await settledEnd(page);
      assert.ok(end.chip !== null && end.chip.hosting === "path" && end.chip.label === "Path-mode hosting", `the chip of path-mode hosting is in the masthead: ${JSON.stringify(end.chip)}`);
      assert.ok(!end.chip.labelShows && end.chip.iconShows, `the chip shows its icon and not its label: ${JSON.stringify(end.chip)}`);
      assert.ok(!end.pill.labelShows && end.pill.dotWidth > 0 && end.pill.width > end.pill.dotWidth, `the pill shows its dot and not its label: ${JSON.stringify(end.pill)}`);
      // The names assistive technology reads, and the chip's tooltip (the pill has none).
      assert.equal(await page.getByRole("button", { name: "Path-mode hosting", exact: true }).getAttribute("id"), "path-mode-warning", "the chip is named by its label");
      assert.equal(await page.getByRole("button", { name: "Connection: Live", exact: true }).getAttribute("id"), "connection-button", "the pill is named by its state");
      assert.ok(end.chip.title.startsWith("Low-security path hosting"), `the chip has its tooltip: ${end.chip.title}`);
      // What they open: the chip its explanation, the pill the connection's details inside the window.
      await page.locator("#path-mode-warning").click();
      const explanation = page.locator("dialog[open]");
      await explanation.getByText("same origin as the dashboard").waitFor();
      await explanation.locator(".dialog-foot").getByRole("button", { name: "Close", exact: true }).click();
      await explanation.waitFor({ state: "detached" });
      await page.locator("#connection-button").click();
      const details = page.getByRole("region", { name: "Connection details", exact: true });
      await details.waitFor();
      const box = await details.boundingBox();
      assert.ok(box.x >= 0 && box.x + box.width <= width, `the connection's details are inside the window: ${JSON.stringify(box)}`);
    });
  }

  await check(`with path-mode hosting the masthead fits the window for the fixture's user at ${[PHONE.width, ...BETWEEN].join(", ")} px, and at ${PHONE.width} px the strip has room for its widest entry`, PHONE, async (page) => {
    await signIn(page, FIRST);
    for (const width of [PHONE.width, ...BETWEEN]) {
      await resize(page, width);
      const end = await settledEnd(page);
      assert.ok(end.chip !== null && end.chip.hosting === "path", `at ${width} px the chip of path-mode hosting is in the masthead: ${JSON.stringify(end.chip)}`);
      assert.ok(end.documentWidth <= end.windowWidth, `at ${width} px the document is ${end.documentWidth} px wide in a window of ${end.windowWidth} px`);
      assert.ok(end.accountEndsAt <= end.windowWidth, `at ${width} px the account button ends at ${end.accountEndsAt} px in a window of ${end.windowWidth} px`);
      if (width === PHONE.width) assert.ok(end.stripShows >= end.widestEntry, `at ${width} px the strip shows ${end.stripShows} px and its widest entry is ${end.widestEntry} px wide`);
    }
  });

  await check(`with path-mode hosting above ${LABELS_CLIPPED_TO} px nothing changes: at ${LABELS_CLIPPED_TO + 1} px the chip and the pill show their labels, and the end group's controls and the strip have their boxes of ${DESKTOP.width} px`, DESKTOP, async (page) => {
    await signIn(page, FIRST);
    const desktop = await settledEnd(page);
    assert.ok(desktop.chip !== null && desktop.chip.labelShows && desktop.pill.labelShows, `at ${DESKTOP.width} px the chip and the pill show their labels: ${JSON.stringify(desktop)}`);
    await resize(page, LABELS_CLIPPED_TO + 1);
    const above = await settledEnd(page);
    assert.ok(above.chip !== null && above.chip.labelShows && above.pill.labelShows, `at ${LABELS_CLIPPED_TO + 1} px the chip and the pill show their labels: ${JSON.stringify(above)}`);
    assert.deepEqual(above.boxes, desktop.boxes, `the end group's controls and the strip are where and as large as on a desktop: ${JSON.stringify(above.boxes)} against ${JSON.stringify(desktop.boxes)}`);
  });
} else {
  await check(`with subdomain hosting nothing changes at ${[PHONE.width, ...BETWEEN, DESKTOP.width].join(", ")} px: no hosting chip, the connection pill shows its label, and the end group's controls and the strip have their boxes of a desktop`, DESKTOP, async (page) => {
    await signIn(page, FIRST);
    const desktop = await settledEnd(page);
    for (const width of [PHONE.width, ...BETWEEN, DESKTOP.width]) {
      await resize(page, width);
      const end = await settledEnd(page);
      assert.equal(end.chip, null, `at ${width} px there is no hosting chip`);
      assert.ok(end.pill.labelShows && end.pill.label === "Live", `at ${width} px the pill shows its label: ${JSON.stringify(end.pill)}`);
      // Measured from the end group's start, the pill and the theme button are the desktop's boxes and the account button starts
      // where it does there. Above the phone layout the account button and the strip have their size of a desktop as well.
      const against = `${JSON.stringify(end.boxes)} against ${JSON.stringify(desktop.boxes)}`;
      assert.deepEqual([end.boxes.pill, end.boxes.theme, end.boxes.account.from], [desktop.boxes.pill, desktop.boxes.theme, desktop.boxes.account.from],
        `at ${width} px the pill, the theme button and the start of the account button are the desktop's: ${against}`);
      if (width > PHONE_LAYOUT_TO) assert.deepEqual([end.boxes.account, end.boxes.strip.width, end.boxes.strip.height], [desktop.boxes.account, desktop.boxes.strip.width, desktop.boxes.strip.height],
        `at ${width} px the account button and the strip are as large as on a desktop: ${against}`);
    }
  });
}

// The chip of unknown isolation is not the chip of path-mode hosting: whatever the hosting, it and the pill keep their labels.
await check(`at ${PHONE.width} px the chip of unknown isolation, after a failed read of the capabilities, shows its label, and the connection pill its own`, PHONE, async (page) => {
  await page.route("**/api/current", (route) => Object.hasOwn(posted(route.request()).command, "GetCapabilities") ? route.abort() : route.continue());
  await signIn(page, LAST);
  await frames(page);
  const end = await page.evaluate(mastheadEnd);
  assert.ok(end.chip !== null && end.chip.hosting === "unknown" && end.chip.label === "Isolation unknown", `the chip of unknown isolation is in the masthead: ${JSON.stringify(end.chip)}`);
  assert.ok(end.chip.labelShows && end.pill.labelShows, `the chip and the pill show their labels: ${JSON.stringify(end)}`);
});

await browser.close();
process.stdout.write(JSON.stringify(results));
process.exitCode = results.every((result) => result.ok) ? 0 : 1;
