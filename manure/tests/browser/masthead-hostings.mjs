// The masthead's end group under the two hostings, side by side, over the real API. With path-mode hosting, in a window of
// 1100 px and narrower, the hosting chip shows its warning icon and the connection pill its dot without their labels, and
// the end group is then no wider than with subdomain hosting for the same user: the masthead fits the window wherever it
// fits there. For the fixture's user, and for one whose name is as wide as the masthead lets a name be.
// Runnable alone: `node masthead-hostings.mjs < payload.json` (payload from test_browser_masthead_nav.py).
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
// Windows above the phone layout, where the user's name shows, and no wider than the path-mode masthead without its labels.
const WIDTHS = [721, 800, 1000], HEIGHT = 844;
// The fixture servers by their hosting, with the chip each puts in the masthead: none, and the chip of path-mode hosting.
const CHIPS = { separate: null, path: "path" };
// A name is cut where it is wider than the masthead lets a name be.
const USERS = [{ id: input.users.fixture, called: "the fixture's user", nameCut: false }, { id: input.users.wide, called: "a user whose name has the greatest width", nameCut: true }];

// Two frames: what a frame's layout sets off (observers) has run when the next frame's callback does.
const frames = (page) => page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
// Runs in the page.
function endGroup() {
  const name = document.querySelector("#whoami-text"), chip = document.querySelector("#path-mode-warning");
  return { windowWidth: innerWidth, documentWidth: document.documentElement.scrollWidth, endWidth: document.querySelector(".masthead-end").getBoundingClientRect().width,
    nameCut: name.scrollWidth > name.clientWidth, chip: chip.hidden ? null : chip.dataset.hosting };
}
/** The end group of the masthead that `userId` sees under `hosting`, at each of the widths. */
async function endGroups(hosting, userId, problems) {
  const context = await browser.newContext({ viewport: { width: WIDTHS[0], height: HEIGHT } });
  try {
    const page = await context.newPage(), byWidth = {};
    page.setDefaultTimeout(15000);
    page.on("pageerror", (error) => problems.push("pageerror: " + error.message));
    page.on("dialog", (dialog) => { problems.push("native dialog: " + dialog.type()); dialog.dismiss().catch(() => {}); });
    await page.goto(input.bases[hosting] + "/#/cli", { waitUntil: "domcontentloaded" });
    await page.locator("[data-account-login] input[name=login]").fill(userId);
    await page.locator("[data-account-login] input[name=password]").fill(input.loginPassword);
    await page.locator("[data-account-login] button[type=submit]").click();
    // The masthead is complete: the account button, the answer to the read of the capabilities, and the pill's last label.
    await page.getByRole("button", { name: userId }).waitFor();
    await page.waitForFunction(() => document.querySelector("#path-mode-warning").dataset.hosting !== undefined);
    await page.getByRole("button", { name: "Connection: Live", exact: true }).waitFor();
    for (const width of WIDTHS) {
      await page.setViewportSize({ width, height: HEIGHT });
      await page.waitForFunction((expected) => innerWidth === expected, width);
      await frames(page);
      byWidth[width] = await page.evaluate(endGroup);
    }
    return byWidth;
  } finally { await context.close(); }
}

for (const user of USERS) {
  const name = `for ${user.called} the masthead's end group is no wider with path-mode hosting than with subdomain hosting at ${WIDTHS.join(", ")} px, and the masthead fits wherever it fits there`;
  try {
    const problems = [], subdomain = await endGroups("separate", user.id, problems), pathMode = await endGroups("path", user.id, problems);
    for (const width of WIDTHS) {
      const [there, here] = [subdomain[width], pathMode[width]];
      assert.deepEqual([there.chip, here.chip], [CHIPS.separate, CHIPS.path], `at ${width} px the masthead has the chip of its hosting`);
      assert.deepEqual([there.nameCut, here.nameCut], [user.nameCut, user.nameCut], `at ${width} px the name is ${user.nameCut ? "cut at its greatest width" : "shown whole"}`);
      assert.ok(here.endWidth <= there.endWidth, `at ${width} px the end group is ${here.endWidth} px wide with path-mode hosting and ${there.endWidth} px with subdomain hosting`);
      if (there.documentWidth <= there.windowWidth) assert.ok(here.documentWidth <= here.windowWidth, `at ${width} px the masthead fits with subdomain hosting, and with path-mode hosting the document is ${here.documentWidth} px wide`);
    }
    // The comparison of fitting is made at least once: at the widest of these windows the masthead fits with subdomain hosting.
    const widest = subdomain[WIDTHS.at(-1)];
    assert.ok(widest.documentWidth <= widest.windowWidth, `at ${WIDTHS.at(-1)} px the document is ${widest.documentWidth} px wide with subdomain hosting`);
    assert.deepEqual(problems, []);
    results.push({ name, ok: true });
  } catch (error) {
    results.push({ name, ok: false, error: error.message.split("\n").slice(0, 8).join(" ").split(input.loginPassword).join("[REDACTED]") });
  }
}

await browser.close();
process.stdout.write(JSON.stringify(results));
process.exitCode = results.every((result) => result.ok) ? 0 : 1;
