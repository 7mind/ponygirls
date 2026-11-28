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
import { stored } from "./participants.ts";
import { main, roster, same, scene, shows, text, timeline, until } from "./scenes.ts";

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

test("8a, 8b, 8c: archive from the menu and unarchive from the replaced composer, with their dialogs and System lines; the repeat of a value the room has is done once (R11)", async () => {
  await world.join("operator", "archivable");
  await world.join("alice", "archivable");
  await scene(world, "operator", "#/room/archivable", async ({ page }) => {
    await page.locator("form[data-composer]").waitFor();
    await menuEntry(page, "Archive room…");
    same(await text(dialog(page).getByRole("heading")), "Archive archivable?", "8a");
    await shows(dialog(page), "Every session and person in the room is detached at once. Nothing is deleted: members keep reading the history and the roster.", "8a's words");
    await shows(dialog(page), "While it is archived, nobody can join, attach or post. You can unarchive it later; nobody is attached again by that.", "8a's second line");
    await dialog(page).getByRole("button", { name: "Archive room" }).click();
    await dialog(page).waitFor({ state: "detached" });
    await shows(timeline(page).locator(".sys-line"), "archived by operator", "8b: the System line");
    const replaced = page.getByRole("region", { name: "Composer" });
    await shows(replaced, "This room is archived. Its history stays readable; nobody can post or join.", "8b: the composer replaced");
    same(archives("operator"), [["archivable", true]], "the service received archive of that room");
    // The repeat: archived meanwhile elsewhere is the room as it is; then unarchive.
    await replaced.getByRole("button", { name: "Unarchive…" }).click();
    await dialog(page).waitFor();
    same(await text(dialog(page).getByRole("heading")), "Unarchive archivable?", "8c");
    await shows(dialog(page), "The room admits joins, attaches and new posts again. A system line records it.", "8c's words");
    await shows(dialog(page), "Nobody is attached again: sessions enable Blabber and people join again themselves.", "8c's second line");
    await world.archive("archivable", false);
    await dialog(page).getByRole("button", { name: "Unarchive room" }).click();
    await dialog(page).waitFor({ state: "detached" });
    same(await systemLines("archivable"), [SystemEvent.Archived, SystemEvent.Unarchived], "one System line each: the repeat recorded nothing");
    same(archives("operator").at(-1), ["archivable", false], "the service received unarchive of that room");
    await shows(page.getByRole("region", { name: "Composer" }), "Join to post.", "nobody attached again: the person joins again");
    await roomMenuButton(page).click();
    await roomMenu(page).getByRole("menuitem", { name: "Archive room…" }).waitFor();
    await page.keyboard.press("Escape");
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
        await dialog(page).getByRole("button", { name: act === "remove" ? "Remove" : act === "archive" ? "Archive room" : "Unarchive room", exact: true }).click();
        await dialog(page).getByRole("alert").waitFor();
        assert.ok((await text(dialog(page).getByRole("alert"))).length > 0, `${act}: the server's message`);
        await dialog(page).getByRole("button", { name: "Cancel" }).click();
        await dialog(page).waitFor({ state: "detached" });
        // The refusal made the page read its identity: the administrator's controls are gone.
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
