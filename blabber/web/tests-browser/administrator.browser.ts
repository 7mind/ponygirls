/**
 * The administrator's views (U17; rule 9.22, views 1k, 4b, 4c, 4e to 4j): the switch "Show direct messages of others"
 * in the banner of a room of others and in the menu of a member room, one state per page, never stored; the marking
 * of what it shows; and the taking back of the administrator's view (section 9.5), quoted from the design's U15 exit
 * check: in a room of which the administrator stays a member, others' direct messages are gone from the timeline and
 * from browser storage after the switch goes off, after a demotion announced by a `rooms` frame, by a `forbidden`
 * answer and by `whoami`, after another account signs in and after sign-out; a timeline page requested with the switch
 * on and answered after it went off is not painted. In a room of others: after the switch goes off the room stays;
 * after a demotion (a `rooms` frame or `whoami`) its reads are `not-found` and it leaves the page.
 *
 * The operator is the administrator; alice and bob write direct messages to each other (the others'), and to the
 * operator (its own). Messages are found by their sequence; no failure prints a message's text.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import { openWorld, type World } from "./harness.ts";
import { actorOf } from "../../contract-suite/src/memory/service.ts";
import { audit, displayEveryRow, holding, lacks, main, message, roster, same, scene, shows, text, timeline } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const SWITCH = "Show direct messages of others";
const MEMBER_ON = "Reading as administrator. Direct messages of others are shown and marked \"not addressed to you\".";
const OTHERS_OFF = "Reading as administrator. You are not a member of this room.";
const OTHERS_ON = "Reading as administrator. You are not a member of this room. Direct messages of others are shown and marked \"not addressed to you\".";

export const roomMenuButton = (page: Page) => page.getByRole("button", { name: "Room menu" });
export const roomMenu = (page: Page) => page.getByRole("menu", { name: "Room" });
export const switchEntry = (page: Page) => roomMenu(page).getByRole("menuitemcheckbox", { name: SWITCH });
export const banner = (page: Page) => page.locator("[data-admin-banner]");
export const bannerSwitch = (page: Page) => banner(page).getByRole("checkbox", { name: SWITCH });
/** The banner as read: its words, whether it holds the switch (and its state), whether it offers Join…. */
async function bannerReads(page: Page): Promise<[string, boolean | null, boolean]> {
  await banner(page).waitFor();
  const holds = await bannerSwitch(page).count() === 1;
  return [await text(banner(page).locator(".grow")), holds ? await bannerSwitch(page).isChecked() : null, await banner(page).getByRole("button", { name: "Join…" }).count() === 1];
}
const marked = (page: Page) => timeline(page).locator('article[data-others="true"]');
const loading = (page: Page) => timeline(page).locator(".tl-sk[aria-busy=\"true\"]");

/** The switch turned over through the member room's menu (4e to 4j): choosing the entry closes the menu. */
export async function switchByMenu(page: Page): Promise<void> {
  await roomMenuButton(page).click();
  await switchEntry(page).click();
  await roomMenu(page).waitFor({ state: "detached" });
}

interface Seeded { room: number; others: number[]; own: number[] }

/** `room`: the operator, alice and bob joined (the operator only when `member`); a room message, two direct messages
 * between alice and bob, and two of the operator's own (one sent, one received). */
async function seed(room: string, member: boolean): Promise<Seeded> {
  if (member) await world.join("operator", room);
  await world.join("alice", room);
  await world.join("bob", room);
  const plain = await world.say("alice", room, "a room message");
  const first = await world.say("alice", room, "between others, first", ["bob/human"]);
  const own: number[] = [];
  if (member) own.push(await world.say("operator", room, "the operator's own, sent", ["alice/human"]));
  const second = await world.say("bob", room, "between others, second", ["alice/human"]);
  if (member) own.push(await world.say("alice", room, "the operator's own, received", ["operator/human"]));
  return { room: plain, others: [first, second], own };
}

async function othersShown(page: Page, seeded: Seeded): Promise<void> {
  for (const seq of seeded.others) await message(page, seq).waitFor();
  assert.equal(await marked(page).count(), seeded.others.length, "exactly the others' direct messages are marked");
  for (const seq of seeded.others) {
    assert.equal(await message(page, seq).getAttribute("data-others"), "true", `#${seq} marked`);
    await shows(message(page, seq), "not addressed to you", `the chip on #${seq}`);
    assert.equal(await message(page, seq).getByRole("button", { name: `Reply to message ${seq}` }).count(), 0, `no Reply on #${seq}`);
    same(await message(page, seq).evaluate((element) => getComputedStyle(element).borderLeftStyle), "dashed", `the dashed left rule of #${seq}`);
  }
  for (const seq of seeded.own) assert.equal(await message(page, seq).getAttribute("data-others"), null, `the operator's own #${seq} unmarked`);
}

async function othersGone(page: Page, seeded: Seeded, when: string): Promise<void> {
  for (const seq of seeded.others) await message(page, seq).waitFor({ state: "detached" });
  assert.equal(await marked(page).count(), 0, `nothing marked ${when}`);
  await audit(page, when);
}

/** The operator is an administrator again after a case demoted it (the world is shared by the cases of this file). */
function promoteAgain(): void { world.dropRooms = false; world.service.changeAccount("operator", "promote"); }

test("4e, 4f, 4j: the entry in the menu's section Administrator above Archive room…; choosing it closes the menu; the banner with its words and switch; marked, no Reply, own unmarked; off by the banner; storage", async () => {
  const seeded = await seed("admin-member", true);
  await scene(world, "operator", "#/room/admin-member", async ({ page }) => {
    await message(page, seeded.room).waitFor();
    for (const seq of seeded.own) await message(page, seq).waitFor();
    for (const seq of seeded.others) assert.equal(await message(page, seq).count(), 0, `#${seq} not shown while the switch is off`);
    assert.equal(await banner(page).count(), 0, "4e: no banner while off");
    await roomMenuButton(page).click();
    same(await roomMenu(page).locator('[role="menuitem"], [role="menuitemcheckbox"]').allInnerTexts().then((items) => items.map((item) => item.trim())),
      ["Copy link to room", "Search this room", "Leave room", SWITCH, "Archive room…"], "the menu's entries (4e), the switch above Archive room…");
    same(await text(roomMenu(page).locator(".menu-label")), "Administrator", "the section Administrator");
    assert.equal(await switchEntry(page).getAttribute("aria-checked"), "false", "the entry off");
    await switchEntry(page).click();
    await roomMenu(page).waitFor({ state: "detached" });
    assert.equal(await roomMenuButton(page).getAttribute("aria-expanded"), "false", "choosing it closed the menu");
    await banner(page).waitFor();
    same(await bannerReads(page), [MEMBER_ON, true, false], "4j: the banner's words and its switch");
    assert.equal(await bannerSwitch(page).isChecked(), true, "the banner's switch on");
    await othersShown(page, seeded);
    await audit(page, "while others' direct messages are shown");
    await roomMenuButton(page).click();
    assert.equal(await switchEntry(page).getAttribute("aria-checked"), "true", "4f: the entry on");
    await page.keyboard.press("Escape");
    await roomMenu(page).waitFor({ state: "detached" });
    await bannerSwitch(page).click();
    await banner(page).waitFor({ state: "detached" });
    await othersGone(page, seeded, "after the switch went off by the banner");
    for (const seq of [seeded.room, ...seeded.own]) await message(page, seq).waitFor();
  });
});

test("taking back: the switch off by the menu; N39: Direct only with the switch on shows others' direct messages, marked; one state per page, member rooms and a room of others; off after a reload, nothing stored", async () => {
  const one = await seed("state-one", true);
  const two = await seed("state-two", true);
  const theirs = await seed("state-theirs", false);
  await scene(world, "operator", "#/room/state-one", async ({ page }) => {
    await message(page, one.room).waitFor();
    await switchByMenu(page);
    await othersShown(page, one);
    await page.getByRole("button", { name: "Direct only" }).click();
    await othersShown(page, one);
    assert.equal(await message(page, one.room).count(), 0, "N39: the room message hidden by the filter");
    await page.getByRole("button", { name: "Direct only" }).click();
    await page.evaluate(() => { location.hash = "#/room/state-two"; });
    await othersShown(page, two);
    same(await bannerReads(page), [MEMBER_ON, true, false], "one state per page: on in another member room");
    await page.evaluate(() => { location.hash = "#/room/state-theirs"; });
    await othersShown(page, theirs);
    same(await bannerReads(page), [OTHERS_ON, true, true], "4c: on in a room of others");
    await page.evaluate(() => { location.hash = "#/room/state-one"; });
    await othersShown(page, one);
    await switchByMenu(page);
    await othersGone(page, one, "after the switch went off by the menu");
    await switchByMenu(page);
    await othersShown(page, one);
    await page.reload();
    await message(page, one.room).waitFor();
    assert.equal(await banner(page).count(), 0, "off after the page is loaded again");
    assert.equal(await marked(page).count(), 0, "nothing marked after the reload");
    await audit(page, "after the reload");
    await page.evaluate(() => { location.hash = "#/room/state-theirs"; });
    await banner(page).waitFor();
    same(await bannerReads(page), [OTHERS_OFF, false, true], "4b: off in a room of others after the reload");
    assert.equal(await bannerSwitch(page).isChecked(), false, "the banner's switch off");
    for (const seq of theirs.others) assert.equal(await message(page, seq).count(), 0, `#${seq} not shown`);
  });
});

test("1k, 4b, 4c: the administrator's list with all rooms; a room of others with the banner and Join…; off, its others' messages go and the room stays; the rail holds member rooms only", async () => {
  await world.join("operator", "list-mine");
  const theirs = await seed("list-theirs", false);
  await scene(world, "operator", "#/rooms", async ({ page }) => {
    const which = page.getByRole("group", { name: "Which rooms" });
    await which.waitFor();
    assert.equal(await which.getByRole("button", { name: "My rooms" }).getAttribute("aria-pressed"), "true", "My rooms first");
    await main(page).getByRole("link", { name: /list-mine/ }).waitFor();
    assert.equal(await main(page).getByRole("link", { name: /list-theirs/ }).count(), 0, "a room of others is not among my rooms");
    await which.getByRole("button", { name: "All rooms" }).click();
    await shows(main(page), "Every room on this server. Rooms marked \"not a member\" are read as administrator.", "1k's line");
    const row = main(page).locator(".rl-row").filter({ has: page.getByRole("link", { name: /list-theirs/ }) });
    await shows(row, "not a member", "the mark of a room of others");
    await row.getByRole("link", { name: /list-theirs/ }).click();
    await banner(page).waitFor();
    same(await bannerReads(page), [OTHERS_OFF, false, true], "4b");
    await message(page, theirs.room).waitFor();
    assert.equal(await page.getByRole("navigation", { name: "Rooms" }).getByRole("link", { name: /list-theirs/ }).count(), 0, "the rail holds member rooms only");
    await roomMenuButton(page).click();
    same(await roomMenu(page).locator('[role="menuitem"], [role="menuitemcheckbox"]').allInnerTexts().then((items) => items.map((item) => item.trim())),
      ["Copy link to room", "Search this room", "Archive room…"], "a room of others: no switch in the menu (the banner holds it), Archive room…");
    await page.keyboard.press("Escape");
    await bannerSwitch(page).click();
    await othersShown(page, theirs);
    same(await bannerReads(page), [OTHERS_ON, true, true], "4c");
    await bannerSwitch(page).click();
    await othersGone(page, theirs, "after the switch went off in a room of others");
    await message(page, theirs.room).waitFor();
    same(await bannerReads(page), [OTHERS_OFF, false, true], "the room stays, with its banner");
  });
});

test("4g: a member who is no administrator has no section Administrator and no switch; nothing marked; no All rooms", async () => {
  const seeded = await seed("bobs-view", true);
  await scene(world, "bob", "#/room/bobs-view", async ({ page }) => {
    await message(page, seeded.room).waitFor();
    await roomMenuButton(page).click();
    same(await roomMenu(page).locator('[role="menuitem"], [role="menuitemcheckbox"]').allInnerTexts().then((items) => items.map((item) => item.trim())),
      ["Copy link to room", "Search this room", "Leave room"], "the menu of a member (4g)");
    assert.equal(await roomMenu(page).locator(".menu-label").count(), 0, "no section Administrator");
    await page.keyboard.press("Escape");
    assert.equal(await banner(page).count(), 0, "no banner");
    assert.equal(await marked(page).count(), 0, "nothing marked");
    await page.evaluate(() => { location.hash = "#/rooms"; });
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    assert.equal(await page.getByRole("group", { name: "Which rooms" }).count(), 0, "no My rooms | All rooms");
  });
});

test("4h, 4i: narrow, the menu opens from ⋯ within the width; the banner with its switch", async () => {
  const seeded = await seed("narrow-admin", true);
  await scene(world, "operator", "#/room/narrow-admin", async ({ page }) => {
    await message(page, seeded.room).waitFor();
    await roomMenuButton(page).click();
    await switchEntry(page).waitFor();
    const box = (await roomMenu(page).boundingBox())!;
    assert.ok(box.x >= 0 && box.x + box.width <= 390, "the menu within the width");
    await switchEntry(page).click();
    await roomMenu(page).waitFor({ state: "detached" });
    await banner(page).waitFor();
    const bannerBox = (await banner(page).boundingBox())!;
    const switchBox = (await bannerSwitch(page).boundingBox())!;
    assert.ok(bannerBox.x >= 0 && bannerBox.x + bannerBox.width <= 390 && switchBox.x + switchBox.width <= 390, "the banner and its switch within the width");
    await othersShown(page, seeded);
  }, { width: 390, height: 844 });
});

test("taking back after a demotion announced by a rooms frame: in a member room the others' messages go and the room stays; in a room of others the room leaves the page", async () => {
  const member = await seed("demoted-member", true);
  const theirs = await seed("demoted-theirs", false);
  try {
    await scene(world, "operator", "#/room/demoted-member", async ({ page }) => {
      await switchByMenu(page);
      await othersShown(page, member);
      world.service.changeAccount("operator", "demote");
      await othersGone(page, member, "after a demotion announced by a rooms frame");
      await banner(page).waitFor({ state: "detached" });
      for (const seq of [member.room, ...member.own]) await message(page, seq).waitFor();
      await roomMenuButton(page).click();
      assert.equal(await switchEntry(page).count(), 0, "no entry once the demotion is confirmed");
      await page.keyboard.press("Escape");
    });
    promoteAgain();
    await scene(world, "operator", "#/room/demoted-theirs", async ({ page }) => {
      await bannerSwitch(page).click();
      await othersShown(page, theirs);
      world.service.changeAccount("operator", "demote");
      await main(page).getByRole("heading", { name: "You are not a member of this room" }).waitFor();
      for (const seq of [theirs.room, ...theirs.others]) assert.equal(await message(page, seq).count(), 0, `#${seq} gone with the room`);
      assert.equal(await banner(page).count(), 0, "no banner");
      await audit(page, "after the room of others left the page");
    });
  } finally { promoteAgain(); }
});

test("taking back after a demotion announced by a forbidden answer to a read with the switch (a member room; in a room of others the server answers not-found first)", async () => {
  const member = await seed("forbidden-member", true);
  try {
    await scene(world, "operator", "#/room/forbidden-member", async ({ page }) => {
      await switchByMenu(page);
      await othersShown(page, member);
      world.dropRooms = true;
      const switchedReads = () => world.service.log.filter((call) => call.operation === "history" && call.account === "operator" && (call.request as { othersDirect: boolean }).othersDirect).length;
      const before = switchedReads();
      world.service.changeAccount("operator", "demote");
      // A message: its hint makes the page read forward, with the switch: forbidden.
      const later = await world.say("alice", "forbidden-member", "a later room message");
      await othersGone(page, member, "after a demotion announced by a forbidden answer");
      await message(page, later).waitFor();
      await banner(page).waitFor({ state: "detached" });
      assert.equal(await page.locator("[data-switch-refused]").count(), 0, "a demotion, not a refusal of the switch: no line of P10");
      assert.ok(switchedReads() > before, "a read with the switch reached the service after the demotion (and was refused)");
    });
  } finally { promoteAgain(); }
});

test("taking back after a demotion read by whoami: a member room keeps its room messages; a room of others leaves the page", async () => {
  const member = await seed("whoami-member", true);
  const theirs = await seed("whoami-theirs", false);
  try {
    for (const [hash, seeded, stays] of [["#/room/whoami-member", member, true], ["#/room/whoami-theirs", theirs, false]] as const) {
      await scene(world, "operator", hash, async ({ page }) => {
        if (stays) await switchByMenu(page); else await bannerSwitch(page).click();
        await othersShown(page, seeded);
        // No frame; the reads of the timeline wait, so that the identity read is what tells the page.
        world.dropRooms = true;
        world.service.changeAccount("operator", "demote");
        const history = await holding(page, "/api/v1/history", false, () => true);
        await world.advance(60_000);
        if (stays) {
          await othersGone(page, seeded, "after a demotion read by whoami");
          await banner(page).waitFor({ state: "detached" });
          await history.release();
          for (const seq of [seeded.room, ...seeded.own]) await message(page, seq).waitFor();
        } else {
          for (const seq of seeded.others) await message(page, seq).waitFor({ state: "detached" });
          await history.release();
          await main(page).getByRole("heading", { name: "You are not a member of this room" }).waitFor();
          assert.equal(await message(page, seeded.room).count(), 0, "the room's messages gone with it");
          await audit(page, "after the room of others left the page");
        }
      });
      promoteAgain();
    }
  } finally { promoteAgain(); }
});

test("taking back after another account signs in in this browser, and after sign-out", async () => {
  const seeded = await seed("signed-over", true);
  await scene(world, "operator", "#/room/signed-over", async ({ page, context }) => {
    await switchByMenu(page);
    await othersShown(page, seeded);
    await world.signIn(context, "carol");
    // The next read of the page carries the operator's actor with carol's cookie: actor-mismatch.
    await world.say("alice", "signed-over", "a message after carol signed in");
    await page.getByRole("button", { name: "Account: carol" }).waitFor();
    assert.equal(await timeline(page).count(), 0, "carol sees the room list, not the operator's room");
    await lacks(page.locator("body"), "between others", "others' direct messages after another account signed in");
    await audit(page, "after another account signed in");
  });
  await scene(world, "operator", "#/room/signed-over", async ({ page }) => {
    await switchByMenu(page);
    await othersShown(page, seeded);
    await page.getByRole("button", { name: "Account: operator" }).click();
    await page.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: "Sign out" }).click();
    await page.locator("form[data-account-login]").waitFor();
    await lacks(page.locator("body"), "between others", "others' direct messages after sign-out");
    await audit(page, "after sign-out");
  });
});

test("a timeline page requested with the switch on and answered after it went off is not painted", async () => {
  const seeded = await seed("late-page", true);
  await scene(world, "operator", "#/room/late-page", async ({ page }) => {
    await message(page, seeded.room).waitFor();
    const switched = await holding(page, "/api/v1/history", true, (body) => (JSON.parse(body) as { othersDirect: boolean }).othersDirect);
    await switchByMenu(page);
    await switched.arrived;
    await bannerSwitch(page).click();
    await banner(page).waitFor({ state: "detached" });
    await message(page, seeded.room).waitFor();
    await switched.release();
    // A later read of the page (a hint) shows that nothing of the late page was painted meanwhile.
    const later = await world.say("alice", "late-page", "after the late page");
    await message(page, later).waitFor();
    assert.equal(await marked(page).count(), 0, "nothing marked");
    for (const seq of seeded.others) assert.equal(await message(page, seq).count(), 0, `#${seq} not painted`);
    await audit(page, "after the late page");
  });
});

test("P11: after a rooms frame with the switch on, while the identity read waits: the entry and the banner keep the choice, the timeline loads, nothing privileged; confirmed, the switch reads again; it can be turned off meanwhile", async () => {
  const seeded = await seed("awaiting-role", true);
  await scene(world, "operator", "#/room/awaiting-role", async ({ page }) => {
    await switchByMenu(page);
    await othersShown(page, seeded);
    for (const turnOff of [false, true]) {
      const identity = await holding(page, "/api/v1/whoami", false, () => true);
      // R53: a room created anywhere sends an administrator `rooms`.
      await world.join("carol", `created-${turnOff}`);
      await identity.arrived;
      await loading(page).waitFor();
      assert.equal(await marked(page).count(), 0, "nothing privileged while the role awaits its confirmation");
      same(await bannerReads(page), [MEMBER_ON, true, false], "the banner keeps the choice");
      await roomMenuButton(page).click();
      assert.equal(await switchEntry(page).getAttribute("aria-checked"), "true", "the entry keeps the choice");
      if (turnOff) {
        await switchEntry(page).click();
        await banner(page).waitFor({ state: "detached" });
      } else await page.keyboard.press("Escape");
      await identity.release();
      if (turnOff) {
        await message(page, seeded.room).waitFor();
        assert.equal(await marked(page).count(), 0, "off: nothing marked after the confirmation");
      } else await othersShown(page, seeded);
    }
  });
});

test("the roster of a room of others for an administrator offers Remove on every active participant but the person", async () => {
  await seed("roster-theirs", false);
  await world.agent("bob", "worker", "roster-theirs");
  await scene(world, "operator", "#/room/roster-theirs", async ({ page }) => {
    await roster(page).locator(".h-handle").filter({ hasText: "bob/worker" }).waitFor();
    for (const handle of ["alice/human", "bob/human", "bob/worker"]) {
      await roster(page).getByRole("button", { name: `Actions for ${handle}` }).click();
      await page.getByRole("menu", { name: `Actions for ${handle}` }).getByRole("menuitem", { name: "Remove…" }).waitFor();
      await page.keyboard.press("Escape");
    }
  });
});

/** The operator's read mark of `room` in the service's own room list. */
async function readSeq(room: string): Promise<number> {
  const rooms = await world.service.personClient(() => world.service.signIn("operator", undefined), actorOf("operator")).rooms(new AbortController().signal);
  return rooms.rooms.find((entry) => entry.room.id === room)!.readSeq ?? 0;
}
/** The operator's read marks of `room` the service received, in order. */
const marksIn = (room: string): number[] => world.service.log
  .filter((call) => call.operation === "readMark" && call.account === "operator" && (call.request as { room: string }).room === room)
  .map((call) => (call.request as { seq: number }).seq);
const PAGE_SIZE = 50;
type HistoryBody = { othersDirect: boolean; before: number | null };

test("P6 with the switch: a switched page of others' direct messages only, an older unread room message not loaded and the older page held: no mark; once that message was displayed, the mark is it", async () => {
  await world.join("operator", "mark-hidden");
  await world.join("alice", "mark-hidden");
  const unread = await world.say("alice", "mark-hidden", "an unread room message");
  const writer = await world.agent("bob", "writer", "mark-hidden");
  const others: number[] = [];
  for (let index = 0; index < PAGE_SIZE + 5; index++) others.push(await writer.post(`between others ${index}`, ["alice/human"]));
  const before = await readSeq("mark-hidden");
  assert.ok(before < unread, "the room message is unread");
  await scene(world, "operator", "#/rooms", async ({ page }) => {
    // Nothing of the room is read without the switch (that page is held, then aborted); the older switched page is held.
    const held = await holding(page, "/api/v1/history", false, (body) => { const request = JSON.parse(body) as HistoryBody; return !request.othersDirect || typeof request.before === "number"; });
    await page.evaluate(() => { location.hash = "#/room/mark-hidden"; });
    await switchByMenu(page);
    await message(page, others.at(-1)!).waitFor();
    assert.equal(await message(page, unread).count(), 0, "the room message is not loaded");
    same(await displayEveryRow(page), before, "every loaded row displayed: nothing counts as displayed past the mark");
    same(marksIn("mark-hidden"), [], "no read mark");
    const marked = page.waitForResponse((response) => response.url().endsWith("/api/v1/read-mark"));
    await held.release();
    await message(page, unread).waitFor();
    same(await displayEveryRow(page), unread, "once the room message was displayed, the mark is it, not a row marked \"not addressed to you\"");
    same(JSON.parse((await marked).request().postData() ?? "{}").seq, unread, "the mark sent");
    same(marksIn("mark-hidden"), [unread], "the service recorded that one mark");
  });
});

test("P6 with the switch: rows of both kinds displayed: the mark is the highest row that is not marked \"not addressed to you\"", async () => {
  await world.join("operator", "mark-mixed");
  await world.join("alice", "mark-mixed");
  await world.join("bob", "mark-mixed");
  const first = await world.say("alice", "mark-mixed", "a room message");
  await world.say("alice", "mark-mixed", "between others", ["bob/human"]);
  const second = await world.say("bob", "mark-mixed", "another room message");
  const top = await world.say("bob", "mark-mixed", "between others again", ["alice/human"]);
  assert.ok(await readSeq("mark-mixed") < first, "all unread");
  await scene(world, "operator", "#/rooms", async ({ page }) => {
    const unswitched = await holding(page, "/api/v1/history", false, (body) => !(JSON.parse(body) as HistoryBody).othersDirect);
    await page.evaluate(() => { location.hash = "#/room/mark-mixed"; });
    const marked = page.waitForResponse((response) => response.url().endsWith("/api/v1/read-mark"));
    await switchByMenu(page);
    await message(page, top).waitFor();
    same(await timeline(page).getAttribute("data-displayed-through"), String(second), "displayed through the highest unmarked row");
    same(JSON.parse((await marked).request().postData() ?? "{}").seq, second, "the mark sent");
    same(marksIn("mark-mixed"), [second], "the service recorded the mark at the highest unmarked row");
    await unswitched.release();
  });
});

test("a cold direct link of an administrator whose room list cannot be read: the list's failure with a paced Retry in the main area, nothing of the room", async () => {
  await world.join("alice", "cold-link");
  const seq = await world.say("alice", "cold-link", "a room message");
  let failing = true;
  const prepare = async (page: Page): Promise<void> => {
    await page.route("**/api/v1/rooms", (route) => failing
      ? route.fulfill({ status: 503, contentType: "application/json", headers: { "Retry-After": "5" }, body: JSON.stringify({ code: "unavailable", message: "service unavailable", reason: null }) })
      : route.continue());
  };
  await scene(world, "operator", "#/room/cold-link", async ({ page }) => {
    const alert = main(page).getByRole("alert").filter({ hasText: "The room list could not be read" });
    await alert.waitFor();
    await alert.getByRole("button", { name: "Retry in 5 s" }).waitFor();
    same([await timeline(page).count(), await roster(page).count(), await banner(page).count()], [0, 0, 0], "nothing of the room");
    // The socket's opening read the list again during the pause: that read, due meanwhile, is sent at the deadline.
    failing = false;
    await world.advance(5_000);
    await message(page, seq).waitFor();
    assert.equal(await alert.count(), 0, "the failure gone");
    same(await bannerReads(page), [OTHERS_OFF, false, true], "the room of others with its banner");
    await page.unroute("**/api/v1/rooms");
  }, { prepare });
});

test("after the purge of an open room of others, the identity read held, nothing read about that room is in the document", async () => {
  await world.join("alice", "purged-room", { topic: "a topic read from the server" });
  await world.join("bob", "purged-room");
  const agent = await world.agent("bob", "purged-agent", "purged-room");
  const seq = await world.say("alice", "purged-room", "words read from the server");
  await scene(world, "operator", "#/room/purged-room", async ({ page }) => {
    await message(page, seq).waitFor();
    await roster(page).locator(".h-handle", { hasText: agent.handle }).waitFor();
    const identity = await holding(page, "/api/v1/whoami", false, () => true);
    // R53: a room created anywhere sends an administrator `rooms`.
    await world.join("carol", "created-for-purged-room");
    await identity.arrived;
    await message(page, seq).waitFor({ state: "detached" });
    const html = await page.evaluate(() => document.documentElement.outerHTML);
    for (const [what, value] of [["the topic", "a topic read from the server"], ["the message", "words read from the server"], ["alice's handle", "alice/human"],
      ["bob's handle", "bob/human"], ["the agent's handle", agent.handle]] as const) assert.ok(!html.includes(value), `${what} not in the document`);
    same(await text(page.getByRole("button", { name: "Roster", exact: true })), "0", "no count read about the room");
    await identity.release();
    await message(page, seq).waitFor();
  });
});
