/**
 * Moderation (U17; design 9.10, rule 9.21 P1; views 7d, 8a, 8b, 8c): removing a participant from the roster, archive and
 * unarchive from the room's menu and the replaced composer, each behind its dialog. What the service received is read
 * from its log (the room and the handle of each `detach`, the room and the value of each `archive`) and its own record
 * of the room. An ordinary account has controls for its own participants only; the service's refusals of what it may
 * not do (another account's participant, archive, unarchive) are shown as refusals, here for an administrator demoted
 * while its dialog was open (the page learns it from the refusal, the `rooms` frame withheld). A dialog acts only on the
 * room and participant it was opened for.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page } from "playwright-core";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { actorOf } from "../../contract-suite/src/memory/service.ts";
import { openWorld, type World } from "./harness.ts";
import { puller, stored } from "./participants.ts";
import { holding, main, roster, same, scene, shows, text, timeline, until } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const roomMenuButton = (page: Page) => page.getByRole("button", { name: "Room menu" });
const roomMenu = (page: Page) => page.getByRole("menu", { name: "Room" });
/** The open dialog of a moderation act. */
const dialog = (page: Page) => page.locator("dialog[data-act][open]");
const row = (page: Page, handle: string) => roster(page).locator(".roster-row").filter({ has: page.locator(".h-handle", { hasText: new RegExp(`^${handle}$`) }) });

function detaches(account: string): Array<[string, string | null]> {
  return world.service.log.filter((call) => call.operation === "detach" && call.account === account)
    .map((call) => { const request = call.request as { room: string; handle?: string }; return [request.room, request.handle ?? null]; });
}
function archives(account: string): Array<[string, boolean]> {
  return world.service.log.filter((call) => call.operation === "archive" && call.account === account)
    .map((call) => { const request = call.request as { room: string; archived: boolean }; return [request.room, request.archived]; });
}
async function presence(room: string, handle: string): Promise<Presence | null> {
  const session = world.service.signIn("operator", undefined);
  const result = await world.service.personClient(() => session, actorOf("operator")).roster(new RosterRequest(room), new AbortController().signal);
  return result.participants.find((participant) => participant.handle === handle)?.presence ?? null;
}
const systemLines = async (room: string) => (await stored(world, "operator", room)).filter((message) => message.event !== undefined).map((message) => message.event);

/** Opens "Remove…" of `handle` from its row menu. */
async function openRemove(page: Page, handle: string): Promise<void> {
  await row(page, handle).getByRole("button", { name: `Actions for ${handle}` }).click();
  await page.getByRole("menu", { name: `Actions for ${handle}` }).getByRole("menuitem", { name: "Remove…" }).click();
  await dialog(page).waitFor();
}
async function menuEntry(page: Page, name: string): Promise<void> {
  await roomMenuButton(page).click();
  await roomMenu(page).getByRole("menuitem", { name }).click();
  await dialog(page).waitFor();
}

/** The operator is an administrator again after a case demoted it (the world is shared by the cases of this file). */
function promoteAgain(): void { world.dropRooms = false; world.service.changeAccount("operator", "promote"); }

test("7d: an ordinary account removes its own agent (row menu and identification); no control for another account's participants, archive or the administrator's list", async () => {
  await world.join("alice", "own-removal");
  await world.join("bob", "own-removal");
  const mine = await world.agent("alice", "helper", "own-removal");
  const second = await world.agent("alice", "second", "own-removal");
  const theirs = await world.agent("bob", "worker", "own-removal");
  await scene(world, "alice", "#/room/own-removal", async ({ page }) => {
    await row(page, theirs.handle).waitFor();
    await row(page, theirs.handle).getByRole("button", { name: `Actions for ${theirs.handle}` }).click();
    assert.equal(await page.getByRole("menu", { name: `Actions for ${theirs.handle}` }).getByRole("menuitem", { name: "Remove…" }).count(), 0, "no Remove for another account's agent");
    await page.keyboard.press("Escape");
    await row(page, "bob/human").getByRole("button", { name: "Actions for bob/human" }).click();
    assert.equal(await page.getByRole("menu", { name: "Actions for bob/human" }).getByRole("menuitem", { name: "Remove…" }).count(), 0, "no Remove for another account's person");
    await page.keyboard.press("Escape");
    assert.equal(await row(page, "alice/human").getByRole("button", { name: "Actions for alice/human" }).count(), 0, "the person's own row: Leave room, not Remove");
    await roomMenuButton(page).click();
    assert.equal(await roomMenu(page).getByRole("menuitem", { name: "Archive room…" }).count(), 0, "no Archive for an ordinary account");
    await page.keyboard.press("Escape");
    await openRemove(page, mine.handle);
    same(await text(dialog(page).getByRole("heading")), `Remove ${mine.handle}?`, "the dialog names the handle");
    await shows(dialog(page), `${mine.handle} is removed from own-removal. The session stops receiving messages from this room; its polling ends with a notice in its terminal.`, "7d's words");
    await shows(dialog(page), "Its messages stay. The session can enable Blabber again.", "7d's second line");
    await dialog(page).getByRole("button", { name: "Remove", exact: true }).click();
    await dialog(page).waitFor({ state: "detached" });
    await roster(page).locator("details.roster-left").locator(".h-handle", { hasText: mine.handle }).waitFor({ state: "attached" });
    same(detaches("alice"), [["own-removal", mine.handle]], "the service received that room and that handle");
    same(await presence("own-removal", mine.handle), Presence.Left, "the agent left");
    // From the identification popover too.
    await row(page, second.handle).getByRole("button", { name: `Identification of ${second.handle}` }).click();
    await page.getByRole("dialog", { name: `Identification of ${second.handle}` }).getByRole("button", { name: "Remove…" }).click();
    await page.getByRole("dialog", { name: `Remove ${second.handle}?` }).getByRole("button", { name: "Remove", exact: true }).click();
    await page.getByRole("dialog", { name: `Remove ${second.handle}?` }).waitFor({ state: "detached" });
    same(detaches("alice"), [["own-removal", mine.handle], ["own-removal", second.handle]], "the second removal, of its own handle");
    same(await presence("own-removal", theirs.handle), Presence.Online, "the other account's agent untouched");
    await page.evaluate(() => { location.hash = "#/rooms"; });
    await page.getByRole("heading", { name: "Rooms", level: 1 }).waitFor();
    assert.equal(await page.getByRole("group", { name: "Which rooms" }).count(), 0, "no All rooms for an ordinary account");
  });
});

test("an administrator removes another account's agent and person; the person's dialog has its own words", async () => {
  await world.join("operator", "admin-removal");
  await world.join("bob", "admin-removal");
  const theirs = await world.agent("bob", "worker", "admin-removal");
  await scene(world, "operator", "#/room/admin-removal", async ({ page }) => {
    await row(page, theirs.handle).waitFor();
    await openRemove(page, theirs.handle);
    await dialog(page).getByRole("button", { name: "Remove", exact: true }).click();
    await dialog(page).waitFor({ state: "detached" });
    await openRemove(page, "bob/human");
    await shows(dialog(page), "bob/human is removed from admin-removal. The person is no longer joined there and can join again.", "a person's removal");
    await dialog(page).getByRole("button", { name: "Remove", exact: true }).click();
    await dialog(page).waitFor({ state: "detached" });
    same(detaches("operator"), [["admin-removal", theirs.handle], ["admin-removal", "bob/human"]], "the service received both, by room and handle");
    same([await presence("admin-removal", theirs.handle), await presence("admin-removal", "bob/human")], [Presence.Left, Presence.Left], "both left");
    await roster(page).locator("details.roster-left").locator(".h-handle", { hasText: "bob/human" }).waitFor({ state: "attached" });
  });
});

/** The log's entries and the System lines of `room` from now on: what a confirmation that follows sent and recorded. */
async function since(room: string): Promise<() => Promise<{ archives: Array<[string, boolean]>; lines: Array<SystemEvent | undefined> }>> {
  const logged = world.service.log.length;
  const lines = (await systemLines(room)).length;
  return async () => ({
    archives: world.service.log.slice(logged).filter((call) => call.operation === "archive" && call.account === "operator")
      .map((call) => { const request = call.request as { room: string; archived: boolean }; return [request.room, request.archived] as [string, boolean]; }),
    lines: (await systemLines(room)).slice(lines),
  });
}

test("8a, 8b, 8c: archive from the menu and unarchive from the replaced composer, each confirmed in its dialog: one act each, its System line", async () => {
  await world.join("operator", "archivable");
  await world.join("alice", "archivable");
  await scene(world, "operator", "#/room/archivable", async ({ page }) => {
    await page.locator("form[data-composer]").waitFor();
    await menuEntry(page, "Archive room…");
    same(await text(dialog(page).getByRole("heading")), "Archive archivable?", "8a");
    await shows(dialog(page), "Every session and person in the room is detached at once. Nothing is deleted: members keep reading the history and the roster.", "8a's words");
    await shows(dialog(page), "While it is archived, nobody can join, attach or post. You can unarchive it later; nobody is attached again by that.", "8a's second line");
    const archiving = await since("archivable");
    await dialog(page).getByRole("button", { name: "Archive room" }).click();
    await dialog(page).waitFor({ state: "detached" });
    await shows(timeline(page).locator(".sys-line"), "archived by operator", "8b: the System line");
    const replaced = page.getByRole("region", { name: "Composer" });
    await shows(replaced, "This room is archived. Its history stays readable; nobody can post or join.", "8b: the composer replaced");
    same(await archiving(), { archives: [["archivable", true]], lines: [SystemEvent.Archived] }, "the service received one archive of that room and recorded its System line");
    await replaced.getByRole("button", { name: "Unarchive…" }).click();
    await dialog(page).waitFor();
    same(await text(dialog(page).getByRole("heading")), "Unarchive archivable?", "8c");
    await shows(dialog(page), "The room admits joins, attaches and new posts again. A system line records it.", "8c's words");
    await shows(dialog(page), "Nobody is attached again: sessions enable Blabber and people join again themselves.", "8c's second line");
    const unarchiving = await since("archivable");
    await dialog(page).getByRole("button", { name: "Unarchive room" }).click();
    await dialog(page).waitFor({ state: "detached" });
    await shows(timeline(page).locator(".sys-line"), "unarchived by operator", "the System line read again");
    same(await unarchiving(), { archives: [["archivable", false]], lines: [SystemEvent.Unarchived] }, "the service received one unarchive of that room and recorded its System line");
    await shows(page.getByRole("region", { name: "Composer" }), "Join to post.", "nobody attached again: the person joins again");
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitem", { name: "Archive room…" }).waitFor();
    await page.keyboard.press("Escape");
  });
});

test("R11: an unarchive confirmed in its dialog after the room was reopened elsewhere, before the page read it, is sent once and records nothing", async () => {
  await world.join("operator", "reopened-elsewhere");
  await world.archive("reopened-elsewhere", true);
  await scene(world, "operator", "#/room/reopened-elsewhere", async ({ page }) => {
    const replaced = page.getByRole("region", { name: "Composer" });
    await replaced.getByRole("button", { name: "Unarchive…" }).click();
    await dialog(page).waitFor();
    // The page reads nothing of the room until the act's answer: the dialog still shows a room it believes archived.
    const reads = await Promise.all(["/api/v1/rooms", "/api/v1/roster", "/api/v1/history"].map((path) => holding(page, path, false, () => true)));
    await world.archive("reopened-elsewhere", false);
    const repeating = await since("reopened-elsewhere");
    await dialog(page).getByRole("button", { name: "Unarchive room" }).click();
    await dialog(page).waitFor({ state: "detached" });
    same(await repeating(), { archives: [["reopened-elsewhere", false]], lines: [] }, "one unarchive received; the room as it was: no System line");
    for (const read of reads) await read.release();
    await shows(replaced, "Join to post.", "the room open");
  });
});

test("the service's refusals: removing another account's participant, archive and unarchive by an account that is no administrator (demoted while the dialog was open) are shown as refusals; nothing changed", async () => {
  await world.join("operator", "refusing");
  await world.join("bob", "refusing");
  const theirs = await world.agent("bob", "worker", "refusing");
  try {
    for (const act of ["remove", "archive", "unarchive"] as const) {
      if (act === "unarchive") await world.archive("refusing", true);
      await scene(world, "operator", "#/room/refusing", async ({ page }) => {
        if (act === "remove") { await row(page, theirs.handle).waitFor(); await openRemove(page, theirs.handle); }
        else if (act === "archive") { await page.locator("form[data-composer]").waitFor(); await menuEntry(page, "Archive room…"); }
        else { await page.getByRole("region", { name: "Composer" }).getByRole("button", { name: "Unarchive…" }).click(); await dialog(page).waitFor(); }
        world.dropRooms = true;
        world.service.changeAccount("operator", "demote");
        // The account outlet is a new node at every reduction of authority: the demotion's, once the page learned it.
        await page.locator("[data-account-outlet]").evaluate((element) => element.setAttribute("data-before-demotion", ""));
        // The reads the refusal causes (P8: the identity and the list) wait until the refusal was read in the dialog.
        const reads = [await holding(page, "/api/v1/whoami", false, () => true), await holding(page, "/api/v1/rooms", false, () => true)];
        await dialog(page).getByRole("button", { name: act === "remove" ? "Remove" : act === "archive" ? "Archive room" : "Unarchive room", exact: true }).click();
        await dialog(page).getByRole("alert").waitFor();
        assert.ok((await text(dialog(page).getByRole("alert"))).length > 0, `${act}: the server's message`);
        for (const read of reads) { await read.arrived; await read.release(); }
        // The refusal made the page read its identity: the role is gone, and with it the control that opened the dialog.
        await dialog(page).waitFor({ state: "detached" });
        await until(page, () => document.querySelector("[data-account-outlet][data-before-demotion]") === null, "the demotion applied");
        await roomMenuButton(page).click();
        await roomMenu(page).waitFor();
        assert.equal(await roomMenu(page).locator(".menu-label").count(), 0, `${act}: no section Administrator once the role is gone`);
        await page.keyboard.press("Escape");
      });
      promoteAgain();
      if (act === "remove") assert.notEqual(await presence("refusing", theirs.handle), Presence.Left, "the agent stayed");
    }
    same(detaches("operator").filter(([room]) => room === "refusing"), [["refusing", theirs.handle]], "the service received the removal");
    // The page's archive (refused), the case's own archive while the operator was an administrator, the page's unarchive (refused).
    same(archives("operator").filter(([room]) => room === "refusing"), [["refusing", true], ["refusing", true], ["refusing", false]], "the service received archive and unarchive");
    same(await systemLines("refusing"), [SystemEvent.Archived], "only the archive the case made itself");
  } finally { promoteAgain(); }
});

test("a dialog acts only on the room and participant it was opened for: across a roster re-read, a list refresh and a room change", async () => {
  await world.join("operator", "target-a");
  await world.join("operator", "target-b");
  const first = await world.agent("bob", "first", "target-a");
  const other = await world.agent("bob", "first", "target-b");
  await scene(world, "operator", "#/room/target-a", async ({ page }) => {
    await row(page, first.handle).waitFor();
    await openRemove(page, first.handle);
    // Re-renders under the open dialog: a new participant listed before it, the roster's timer, a list refresh.
    await world.agent("bob", "aaa-earlier", "target-a");
    await world.say("operator", "target-a", "a message that refreshes the list");
    await world.advance(20_000);
    await row(page, "bob/aaa-earlier").waitFor({ state: "attached" });
    await dialog(page).getByRole("button", { name: "Remove", exact: true }).click();
    await dialog(page).waitFor({ state: "detached" });
    same(detaches("operator").filter(([room]) => room.startsWith("target-")), [["target-a", first.handle]], "that room and that handle, nothing else");
    // A dialog of one room ends when the page shows another: nothing is sent for either room.
    await openRemove(page, "bob/aaa-earlier");
    await page.evaluate(() => { location.hash = "#/room/target-b"; });
    await dialog(page).waitFor({ state: "detached" });
    await row(page, other.handle).waitFor();
    await menuEntry(page, "Archive room…");
    await page.evaluate(() => { location.hash = "#/room/target-a"; });
    await dialog(page).waitFor({ state: "detached" });
    await row(page, "bob/aaa-earlier").waitFor();
    assert.equal(await dialog(page).count(), 0, "no dialog in the room it was not opened in");
    same(detaches("operator").filter(([room]) => room.startsWith("target-")), [["target-a", first.handle]], "nothing more removed");
    same(archives("operator").filter(([room]) => room.startsWith("target-")), [], "nothing archived");
    same(await presence("target-b", other.handle), Presence.Online, "the same handle in the other room untouched");
    await shows(main(page), "target-a", "back in the first room");
  });
});

test("a Remove dialog closes when its handle changes hands (the session left, another session of the account took the nick, the roster read again); nothing is removed", async () => {
  await world.join("operator", "changing-hands");
  const first = await puller(world, "bob", "first", "changing-hands");
  await scene(world, "operator", "#/room/changing-hands", async ({ page }) => {
    await row(page, first.handle).waitFor();
    await openRemove(page, first.handle);
    // Both changes before the page reads the roster again: its reads wait until both happened.
    const rosters = await holding(page, "/api/v1/roster", false, () => true);
    await first.detach();
    await rosters.arrived;
    const second = await puller(world, "bob", "first", "changing-hands");
    same(second.handle, first.handle, "the same handle");
    await puller(world, "bob", "marker", "changing-hands");
    await rosters.release();
    await row(page, "bob/marker").waitFor();
    same(await dialog(page).count(), 0, "the dialog closed: its participant is no longer the one on that row");
    same(detaches("operator").filter(([room]) => room === "changing-hands"), [], "nothing removed");
    same(await presence("changing-hands", second.handle), Presence.Online, "the new session untouched");
  });
});

test("a Remove dialog in a room of others closes at a rooms frame while the identity read waits; the participant's handle is nowhere in the document; it does not come back", async () => {
  await world.join("alice", "others-dialog");
  const theirs = await puller(world, "bob", "unlisted", "others-dialog");
  await scene(world, "operator", "#/room/others-dialog", async ({ page }) => {
    await row(page, theirs.handle).waitFor();
    await openRemove(page, theirs.handle);
    const identity = await holding(page, "/api/v1/whoami", false, () => true);
    // R53: a room created anywhere sends an administrator `rooms`.
    await world.join("carol", "created-for-others-dialog");
    await identity.arrived;
    await dialog(page).waitFor({ state: "detached" });
    assert.ok(!(await page.evaluate(() => document.documentElement.outerHTML)).includes(theirs.handle), "the participant's handle nowhere in the document");
    await identity.release();
    await row(page, theirs.handle).waitFor();
    same(await dialog(page).count(), 0, "the dialog did not come back");
    same(detaches("operator").filter(([room]) => room === "others-dialog"), [], "nothing removed");
  });
});

test("an act sent and held whose opener disappears: the dialog closes, the request completes, the service records it once", async () => {
  await world.join("operator", "held-act");
  const theirs = await puller(world, "bob", "held", "held-act");
  await scene(world, "operator", "#/room/held-act", async ({ page }) => {
    await row(page, theirs.handle).waitFor();
    await openRemove(page, theirs.handle);
    const acts = await holding(page, "/api/v1/detach", true, () => true);
    await dialog(page).getByRole("button", { name: "Remove", exact: true }).click();
    await acts.arrived;
    // The service removed it; the page's next roster read shows the participant left: no row offers Remove any more.
    await dialog(page).waitFor({ state: "detached" });
    const answered = page.waitForEvent("requestfinished", (request) => request.url().endsWith("/api/v1/detach"));
    await acts.release();
    const request = await answered;
    same([request.failure(), (await request.response())?.status() ?? null], [null, 200], "the request completed, not aborted");
    same(detaches("operator").filter(([room]) => room === "held-act"), [["held-act", theirs.handle]], "the service recorded it once");
  });
});

test("an Archive dialog closes when another administrator archives the room meanwhile; nothing is sent", async () => {
  await world.join("operator", "archived-elsewhere");
  try {
    world.service.changeAccount("carol", "promote");
    await scene(world, "operator", "#/room/archived-elsewhere", async ({ page }) => {
      await page.locator("form[data-composer]").waitFor();
      await menuEntry(page, "Archive room…");
      await world.archiveAs("carol", "archived-elsewhere", true);
      await dialog(page).waitFor({ state: "detached" });
      await shows(page.getByRole("region", { name: "Composer" }), "This room is archived.", "the page read the archive");
      same(archives("operator").filter(([room]) => room === "archived-elsewhere"), [], "nothing sent");
    });
  } finally { world.service.changeAccount("carol", "demote"); }
});

test("U17-07: Escape and Cancel of a dialog opened from a row's menu return the focus to that row's action trigger", async () => {
  await world.join("operator", "focus-return");
  const theirs = await puller(world, "bob", "focused", "focus-return");
  await scene(world, "operator", "#/room/focus-return", async ({ page }) => {
    await row(page, theirs.handle).waitFor();
    const trigger = row(page, theirs.handle).getByRole("button", { name: `Actions for ${theirs.handle}` });
    for (const how of ["Escape", "Cancel"] as const) {
      await openRemove(page, theirs.handle);
      if (how === "Escape") await page.keyboard.press("Escape");
      else await dialog(page).getByRole("button", { name: "Cancel" }).click();
      await dialog(page).waitFor({ state: "detached" });
      assert.ok(await trigger.evaluate((element) => element === document.activeElement), `${how}: the focus on the row's action trigger`);
    }
    same(detaches("operator").filter(([room]) => room === "focus-return"), [], "nothing removed");
  });
});

test("an Unarchive dialog closes when the room is reopened elsewhere and the page's fresh roster says so while its list read is held", async () => {
  await world.join("operator", "reopened-roster");
  await world.archive("reopened-roster", true);
  await scene(world, "operator", "#/room/reopened-roster", async ({ page }) => {
    await page.getByRole("region", { name: "Composer" }).getByRole("button", { name: "Unarchive…" }).waitFor();
    await menuEntry(page, "Unarchive room…");
    const lists = await holding(page, "/api/v1/rooms", false, () => true);
    const logged = world.service.log.length;
    await world.archive("reopened-roster", false);
    await lists.arrived;
    await dialog(page).waitFor({ state: "detached" });
    same(world.service.log.slice(logged).filter((call) => call.operation === "archive").length, 1, "only the reopening elsewhere: nothing sent by the page");
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitem", { name: "Archive room…" }).waitFor();
    await page.keyboard.press("Escape");
    await lists.release();
  });
});
