/**
 * The administrator's view against the real server.
 *
 * - taking-back-administrator-view (U19's table): U17's and U18's cases of taking back, against the native executable:
 *   nothing read with the switch remains on screen or in browser storage after the switch goes off (in a member room
 *   and in a room of others), a demotion or a sign-out; and (the brief's wording) no hit or excerpt of a search in a room of others remains after a demotion or a
 *   sign-out. The administrator is gina, an imperative account the operator invites and makes an administrator, because
 *   a demotion is the operator's act on the account plane (a declared administrator's flag is the configuration's).
 *   U17's further cases run too where the real server allows them: another account signing in in another tab of the
 *   browser, and a page read with the switch on and answered after it went off (held by Playwright's routing) is never
 *   painted; U18's search answered after the demotion is never painted. A held answer is judged before the authority is
 *   taken back: a success holding the seeded rows or hit, else the scenario fails; its arrival has a deadline. The demotion is announced as the server
 *   announces it (its `rooms` frame); the variants announced only by a `forbidden` answer or by `whoami` need a server
 *   that withholds the frame and are the dashboard's own Chromium cases.
 *   "Remains" is checked for every text the switch or the search showed: the page's markup, text and fields, and
 *   localStorage and sessionStorage keys and values, with the dashboard's own storage audit (only the theme's key, no
 *   IndexedDB database, no cache).
 * - administrator-room-of-others (Q209): others' direct messages appear only with the switch on.
 * - administrator-member-room (Q234, Q238): with the page-wide switch off, others' direct messages appear only after
 *   the switch is turned on in the room's menu, marked, with the banner; entering another member room with the switch
 *   already on shows them, marked, without another toggle.
 */
import assert from "node:assert/strict";
import type { Page } from "playwright-core";
import { audit } from "../../web/tests-browser/scenes.ts";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { pageHolds, redacted, signOutThroughPage, storageHolds, UI_BOUND_MS, userButton } from "../lib/browser.ts";
import { within } from "../lib/deadline.ts";
import { holdAnswers, type HeldAnswer } from "../lib/held.ts";
import { requestId, type Device } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import { invite, seed, setAdmin, type Seeded } from "../lib/people.ts";
import type { Scenario, World } from "../lib/world.ts";

const SWITCH = "Show direct messages of others";
const roomMenuButton = (page: Page) => page.getByRole("button", { name: "Room menu" });
const roomMenu = (page: Page) => page.getByRole("menu", { name: "Room" });
const banner = (page: Page) => page.locator("[data-admin-banner]");
const bannerSwitch = (page: Page) => banner(page).getByRole("checkbox", { name: SWITCH });
const timeline = (page: Page) => page.getByRole("log");
const message = (page: Page, seq: number) => timeline(page).locator(`[data-seq="${seq}"]`);
const hits = (page: Page) => page.locator("li[data-hit]");
const never = new AbortController().signal;
/** How long the page's request that the scenario holds may take to arrive before the scenario fails. */
const ARRIVAL_BOUND_MS = UI_BOUND_MS;
const NOT_NEEDED = "the held answer was not what the scenario needs";

/** The held answer, judged before the authority is taken back: a success holding every one of `wanted` (by the
 * function that reads the keys of its rows or hits). A failure names the status and counts only. */
function judgeHeld(answer: HeldAnswer, keys: (body: unknown) => string[], wanted: string[]): void {
  let found: string[] = [];
  try { if (answer.status === 200) found = keys(JSON.parse(answer.body)); } catch { found = []; }
  const present = wanted.filter((key) => found.includes(key)).length;
  if (answer.status !== 200 || present !== wanted.length) {
    throw new assert.AssertionError({ message: `${NOT_NEEDED} (status ${answer.status}, ${found.length} rows, ${present} of ${wanted.length} seeded)` });
  }
}
const historyKeys = (body: unknown): string[] => (body as { messages: Array<{ room: string; seq: number }> }).messages.map((entry) => `${entry.room}#${entry.seq}`);
const searchKeys = (body: unknown): string[] => (body as { hits: Array<{ message: { room: string; seq: number } }> }).hits.map((hit) => `${hit.message.room}#${hit.message.seq}`);

/** From now on the page itself records whether an element `selector` names was ever in its document (painted). The
 * observer stops at the first match: its own mark is a mutation it would otherwise answer forever. */
async function recordPainted(page: Page, selector: string): Promise<void> {
  await page.evaluate((wanted) => {
    const observer = new MutationObserver(() => {
      if (document.querySelector(wanted) === null) return;
      observer.disconnect();
      document.documentElement.dataset.painted = "true";
    });
    observer.observe(document, { subtree: true, childList: true, attributes: true });
  }, selector);
}
const painted = (page: Page) => page.evaluate(() => document.documentElement.dataset.painted ?? "no");

async function switchByMenu(page: Page): Promise<void> {
  await roomMenuButton(page).click();
  await roomMenu(page).getByRole("menuitemcheckbox", { name: SWITCH }).click();
  await roomMenu(page).waitFor({ state: "detached" });
}

/** Others' direct messages shown, each marked "not addressed to you"; the member's own unmarked. */
async function othersShown(page: Page, seeded: Seeded): Promise<void> {
  for (const shown of seeded.others) {
    await message(page, shown.seq).waitFor();
    assert.equal(await message(page, shown.seq).getAttribute("data-others"), "true", `#${shown.seq} marked as not addressed to the administrator`);
  }
  for (const own of seeded.own) assert.equal(await message(page, own.seq).getAttribute("data-others"), null, `the member's own #${own.seq} unmarked`);
}

/** Nothing of `texts` on the page or in its storage; the dashboard's storage audit. */
async function nothingRemains(page: Page, texts: string[], when: string): Promise<void> {
  for (const [index, text] of texts.entries()) {
    assert.equal(await pageHolds(page, text), false, `text ${index + 1} of what was read is not on the page ${when}`);
    const stored = await storageHolds(page, text);
    assert.equal(stored.inStorage, false, `text ${index + 1} is not in browser storage ${when}`);
  }
  await audit(page, when);
}

async function othersAbsent(page: Page, seeded: Seeded, when: string): Promise<void> {
  for (const shown of seeded.others) await message(page, shown.seq).waitFor({ state: "detached" });
  await nothingRemains(page, seeded.others.map((shown) => shown.body), when);
}

async function adminTab(world: World, device: Device, hash: string): Promise<Page> {
  const { page } = await world.signedInTab(device, hash);
  await userButton(page, device.user!.id).waitFor();
  return page;
}

async function search(page: Page, query: string): Promise<void> {
  await roomMenuButton(page).click();
  await roomMenu(page).getByRole("menuitem", { name: "Search this room" }).click();
  const field = page.getByRole("searchbox", { name: "Search text" });
  await redacted(() => field.fill(query), "type the query into the room's search");
  await redacted(() => field.press("Enter"), "submit the room's search");
}

async function runTakingBack(world: World, journal: Journal): Promise<void> {
  const operator = await world.signedIn("operator");
  const gina = await invite(world, operator, "gina");
  await setAdmin(world, operator, "gina", true);
  const member = world.unique("member");
  const theirs = world.unique("theirs");
  const inMember = await seed(world, member, { device: gina.device, id: "gina" });
  const inTheirs = await seed(world, theirs, null);
  const signIn = async (): Promise<Device> => { const device = world.device(); await device.signIn("gina", gina.password); return device; };

  journal.step("member room: the switch on by the menu, then off by the banner");
  let page = await adminTab(world, gina.device, `#/room/${member}`);
  await message(page, inMember.plain.seq).waitFor();
  await switchByMenu(page);
  await othersShown(page, inMember);
  await bannerSwitch(page).click();
  await othersAbsent(page, inMember, "after the switch went off");
  journal.check("switch off: others' direct messages gone from the page and storage");

  journal.step("member room: the switch on, then the operator revokes gina's administrator rights");
  await switchByMenu(page);
  await othersShown(page, inMember);
  await setAdmin(world, operator, "gina", false);
  await othersAbsent(page, inMember, "after the demotion");
  await message(page, inMember.plain.seq).waitFor();
  journal.check("demotion: others' direct messages gone; the member room stays");
  await setAdmin(world, operator, "gina", true);

  journal.step("member room: the switch on, then sign-out");
  page = await adminTab(world, await signIn(), `#/room/${member}`);
  await message(page, inMember.plain.seq).waitFor();
  await switchByMenu(page);
  await othersShown(page, inMember);
  await signOutThroughPage(page, "gina");
  await nothingRemains(page, inMember.others.map((shown) => shown.body), "after sign-out");
  journal.check("sign-out: nothing read with the switch remains");

  journal.step("room of others: the switch on by the banner, then off by the banner");
  page = await adminTab(world, await signIn(), `#/room/${theirs}`);
  await message(page, inTheirs.plain.seq).waitFor();
  await bannerSwitch(page).click();
  await othersShown(page, inTheirs);
  await bannerSwitch(page).click();
  await othersAbsent(page, inTheirs, "after the switch went off, in a room of others");
  await message(page, inTheirs.plain.seq).waitFor();
  journal.check("switch off in a room of others: others' direct messages gone from the page and storage; the room stays");

  journal.step("room of others: the switch on by the banner, then the demotion");
  await bannerSwitch(page).click();
  await othersShown(page, inTheirs);
  await setAdmin(world, operator, "gina", false);
  await message(page, inTheirs.plain.seq).waitFor({ state: "detached" });
  await nothingRemains(page, [inTheirs.plain.body, ...inTheirs.others.map((shown) => shown.body)], "after the demotion, in a room of others");
  journal.check("demotion in a room of others: the room and everything read in it gone");
  await setAdmin(world, operator, "gina", true);

  journal.step("search in a room of others: hits and excerpts, then the demotion; again, then sign-out");
  const word = inTheirs.plain.body.split(" ").at(-1)!;
  for (const trigger of ["demotion", "sign-out"] as const) {
    page = await adminTab(world, await signIn(), `#/room/${theirs}`);
    await message(page, inTheirs.plain.seq).waitFor();
    await search(page, word);
    await page.locator(`li[data-hit="${theirs}#${inTheirs.plain.seq}"]`).waitFor();
    assert.ok(await pageHolds(page, inTheirs.plain.body), "the hit's excerpt shows the message");
    if (trigger === "demotion") {
      await setAdmin(world, operator, "gina", false);
      await hits(page).first().waitFor({ state: "detached" });
    } else {
      await signOutThroughPage(page, "gina");
    }
    assert.equal(await hits(page).count(), 0, `no hit after the ${trigger}`);
    assert.equal(await page.locator(".hit-excerpt").count(), 0, `no excerpt after the ${trigger}`);
    // The query the administrator typed may stay in its field: it is not something read; the hit's text may not.
    await nothingRemains(page, [inTheirs.plain.body], `after the ${trigger}, of a search in a room of others`);
    journal.check(`search in a room of others: nothing remains after the ${trigger}`);
    if (trigger === "demotion") await setAdmin(world, operator, "gina", true);
  }

  journal.step("search in a room of others answered after the demotion: never painted");
  page = await adminTab(world, await signIn(), `#/room/${theirs}`);
  await banner(page).waitFor();
  await roomMenuButton(page).click();
  await roomMenu(page).getByRole("menuitem", { name: "Search this room" }).click();
  await recordPainted(page, "li[data-hit]");
  let first = true;
  const heldSearch = await holdAnswers(page, "/api/v1/search", () => { const hold = first; first = false; return hold; });
  const field = page.getByRole("searchbox", { name: "Search text" });
  await redacted(() => field.fill(word), "type the query into the room's search");
  await redacted(() => field.press("Enter"), "submit the room's search");
  judgeHeld(await within(heldSearch.arrived, ARRIVAL_BOUND_MS, "the page's search request did not arrive"), searchKeys, [`${theirs}#${inTheirs.plain.seq}`]);
  await setAdmin(world, operator, "gina", false);
  await userButton(page, "gina").click();
  await page.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: "Users" }).waitFor({ state: "detached" });
  await page.keyboard.press("Escape");
  await heldSearch.release();
  await page.locator('[data-search-failed="not-found"]').waitFor();
  assert.equal(await painted(page), "no", "the search answered after the demotion was never painted");
  await nothingRemains(page, [inTheirs.plain.body], "after the late search answer");
  journal.check("the late search answer was not painted; the search read again is not-found");
  await setAdmin(world, operator, "gina", true);

  journal.step("member room: a timeline page read with the switch on, answered after it went off: never painted");
  page = await adminTab(world, await signIn(), `#/room/${member}`);
  await message(page, inMember.plain.seq).waitFor();
  await recordPainted(page, 'article[data-others="true"]');
  const heldPage = await holdAnswers(page, "/api/v1/history", (body) => body.includes('"othersDirect":true'));
  await switchByMenu(page);
  judgeHeld(await within(heldPage.arrived, ARRIVAL_BOUND_MS, "the page's history request with the switch on did not arrive"), historyKeys,
    inMember.others.map((shown) => `${member}#${shown.seq}`));
  await bannerSwitch(page).click();
  await banner(page).waitFor({ state: "detached" });
  await heldPage.release();
  const bob = await world.signedIn("bob");
  const later = await bob.person().say(new SayRequest(member, [], world.body("a later room message"), undefined, requestId()), never);
  await message(page, later.seq).waitFor();
  assert.equal(await painted(page), "no", "the page read with the switch on and answered after it went off was never painted");
  await nothingRemains(page, inMember.others.map((shown) => shown.body), "after the late page");
  journal.check("the late page was not painted");

  journal.step("member room: the switch on, then another account signs in in another tab of the browser");
  const jules = await invite(world, operator, "jules");
  const tab = await world.signedInTab(await signIn(), `#/room/${member}`);
  page = tab.page;
  await message(page, inMember.plain.seq).waitFor();
  await switchByMenu(page);
  await othersShown(page, inMember);
  const other = await world.browsers.tab(tab.context, tab.errors);
  await world.open(other, "");
  await userButton(other, "gina").waitFor();
  let status = 0;
  await redacted(async () => { status = await other.evaluate(async ({ login, password }) => (await fetch("/api/account/v1/login", { method: "POST", credentials: "same-origin",
    headers: { Accept: "application/json", "Content-Type": "application/json", "X-Account-Request": "1" }, body: JSON.stringify({ login, password }) })).status,
    { login: "jules", password: jules.password }); }, "sign jules in from the other tab");
  assert.equal(status, 200, "jules's sign-in in the other tab");
  await other.reload();
  await userButton(other, "jules").waitFor();
  await userButton(page, "jules").waitFor();
  await othersAbsent(page, inMember, "after another account signed in");
  journal.check("another account's sign-in: nothing read with the switch remains");
}

async function runRoomOfOthers(world: World, journal: Journal): Promise<void> {
  const operator = await world.signedIn("operator");
  const theirs = world.unique("others");
  const seeded = await seed(world, theirs, null);
  journal.step("the operator opens a room of alice and bob");
  const page = await adminTab(world, operator, `#/room/${theirs}`);
  await message(page, seeded.plain.seq).waitFor();
  await banner(page).waitFor();
  assert.equal(await bannerSwitch(page).isChecked(), false, "the switch is off at page load");
  for (const shown of seeded.others) {
    assert.equal(await message(page, shown.seq).count(), 0, `#${shown.seq} not shown while the switch is off`);
    assert.equal(await pageHolds(page, shown.body), false, `the text of #${shown.seq} not on the page while the switch is off`);
  }
  journal.step("the switch on in the banner");
  await bannerSwitch(page).click();
  await othersShown(page, seeded);
  journal.check("others' direct messages appear only with the switch on, marked");
}

async function runMemberRoom(world: World, journal: Journal): Promise<void> {
  const operator = await world.signedIn("operator");
  const first = await seed(world, world.unique("member"), { device: operator, id: "operator" });
  const second = await seed(world, world.unique("member"), { device: operator, id: "operator" });
  journal.step("the operator, a member, opens the first room: the switch is off");
  const page = await adminTab(world, operator, `#/room/${first.room}`);
  await message(page, first.plain.seq).waitFor();
  for (const own of first.own) await message(page, own.seq).waitFor();
  assert.equal(await banner(page).count(), 0, "no banner while the switch is off");
  for (const shown of first.others) assert.equal(await message(page, shown.seq).count(), 0, `#${shown.seq} not shown while the switch is off`);
  journal.step("the switch on in the room's menu");
  await switchByMenu(page);
  await banner(page).waitFor();
  assert.equal(await bannerSwitch(page).isChecked(), true, "the banner's switch is on");
  await othersShown(page, first);
  journal.step("entering the second member room with the switch on");
  await page.evaluate((room) => { location.hash = `#/room/${room}`; }, second.room);
  await message(page, second.plain.seq).waitFor();
  await othersShown(page, second);
  await banner(page).waitFor();
  assert.equal(await bannerSwitch(page).isChecked(), true, "the switch is still on in the second room, without another toggle");
  journal.check("shown, marked, with the banner, in both member rooms");
}

export const takingBack: Scenario = {
  name: "taking-back-administrator-view",
  part: "A",
  criterion: "U17's and U18's cases of taking back, run against the native executable: nothing read with the switch remains on screen or in browser storage after the switch goes off, a demotion or a sign-out (and after another account signs in; a page answered after the switch went off is not painted); no hit or excerpt of a search in a room of others remains after a demotion or a sign-out, and a search answered after the demotion is not painted.",
  run: runTakingBack,
};
export const roomOfOthers: Scenario = {
  name: "administrator-room-of-others",
  part: "A",
  criterion: "An administrator opens a room of others: others' direct messages appear only with the switch on (Q209).",
  run: runRoomOfOthers,
};
export const memberRoom: Scenario = {
  name: "administrator-member-room",
  part: "A",
  criterion: "With the page-wide switch off, others' direct messages appear only after the switch is turned on in the room's menu, marked, with the banner; entering a room with the switch already on shows them, marked, without another toggle (Q234, Q238; rule 9.22).",
  run: runMemberRoom,
};
