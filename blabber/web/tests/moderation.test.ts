/**
 * Moderation and the administrator's switch (U17) through the real workspace and shell against the in-memory service:
 * removing a participant, archive and unarchive, as acts of the person (P1) whose refusals the service decides and the
 * page classifies by `Failure.code`; the switch refused by the service (P10); the switch while the role awaits its
 * confirmation (P11), with an obsolete privileged page delivered despite the abort.
 *
 * What the service received is read from its log (`detach` with its room and handle, `archive` with its room and value)
 * and its own record of the room, never from what the page shows. Time stands on both clocks; a case waits for change
 * notices, a gate's arrivals or a call's settlement. No failure prints a message's text.
 */
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
import { test } from "node:test";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import type { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import type { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { FAILURE_CODE } from "../src/api.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { RoomPage } from "../src/RoomPage.tsx";
import { SWITCH_REFUSED } from "../src/Moderation.tsx";
import { Shell, SHELL_TIMING, type ShellState } from "../src/shell.ts";
import { WORKSPACE_TIMING, type Workspace, type WorkspaceSnapshot } from "../src/workspace.ts";
import { enter, open, puller, stored, type Opened } from "./participating.ts";
import { Gate, heedlessFetch, NO_OWN_OPERATION, openWorld, openWorldWith, RecordingApi, until, type Changes, type World } from "./support.ts";
import { READING_ROOM } from "./view-props.ts";

function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }
// The room page asks the window whether the layout is narrow; on the server it is not.
Object.assign(globalThis, { window: { matchMedia: () => ({ matches: false }) } });
const MINUTE_MS = 60_000;
const POSTS_PER_MINUTE = 20;

const DETACH = "/api/v1/detach", HISTORY = "/api/v1/history", WHOAMI = "/api/v1/whoami";
const RETRY_MS = 30_000;

/** What the service received of `operation` from `account`: the room and the handle, or the room and the value. */
function detaches(world: World, account: string): Array<[string, string | null]> {
  return world.service.log.filter((call) => call.operation === "detach" && call.account === account).map((call) => {
    const request = call.request as DetachRequest;
    return [request.room, request.handle ?? null];
  });
}
function archives(world: World, account: string): Array<[string, boolean]> {
  return world.service.log.filter((call) => call.operation === "archive" && call.account === account).map((call) => {
    const request = call.request as ArchiveRequest;
    return [request.room, request.archived];
  });
}
const rosterOf = (opened: Opened) => opened.workspace.snapshot().room?.roster.value?.participants ?? [];
const presenceOf = (opened: Opened, handle: string) => rosterOf(opened).find((participant) => participant.handle === handle)?.presence ?? null;

test("U17: an ordinary account removes its own agent; the roster is read again; the service received the room and the handle", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "own-agents");
    const helper = await puller(world, "alice", "helper", "own-agents");
    const opened = await open(world, alice);
    await enter(opened, "own-agents");
    same(presenceOf(opened, helper.handle) === Presence.Left, false, "the agent is active");
    const outcome = await opened.workspace.detach("own-agents", helper.handle);
    same(outcome, { kind: "done" }, "the removal is done");
    same(detaches(world, "alice"), [["own-agents", helper.handle]], "one detach, of that room and handle");
    await until(opened.changes, () => presenceOf(opened, helper.handle) === Presence.Left, "the roster read again: the agent left");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("U17: an ordinary account's removal of another account's participant, archive and unarchive are refused by the service (forbidden); the identity is read again; nothing changed", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "not-hers");
    const theirs = await puller(world, "bob", "worker", "not-hers");
    const opened = await open(world, alice);
    await enter(opened, "not-hers");
    for (const [what, act] of [
      ["another account's participant", () => opened.workspace.detach("not-hers", theirs.handle)],
      ["archive", () => opened.workspace.archive("not-hers", true)],
      ["unarchive", () => opened.workspace.archive("not-hers", false)],
    ] as const) {
      const identifies = opened.identifies.length;
      const outcome = await act();
      assert.ok(outcome.kind === "refused" && outcome.refusal.kind === "generic" && outcome.refusal.code === FAILURE_CODE.forbidden, `${what}: a refusal classified by its code`);
      assert.ok(opened.identifies.length > identifies, `${what}: the identity is read again (P8)`);
    }
    same(detaches(world, "alice"), [["not-hers", theirs.handle]], "the service received the removal of that handle in that room");
    same(archives(world, "alice"), [["not-hers", true], ["not-hers", false]], "the service received archive and unarchive of that room");
    same((await stored(world, "alice", "not-hers")).filter((message) => message.event !== undefined).length, 0, "no System line");
    await until(opened.changes, () => presenceOf(opened, theirs.handle) !== null, "the roster");
    same(presenceOf(opened, theirs.handle) === Presence.Left, false, "the other account's agent is still active");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("U17: an administrator removes any participant, archives (System line, archived mark) and reopens; the repeat of a value the room has is done and records nothing (R11)", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const bob = world.signIn("bob");
    await world.join(operator, "moderated");
    await world.join(bob, "moderated");
    const theirs = await puller(world, "bob", "worker", "moderated");
    const opened = await open(world, operator);
    await enter(opened, "moderated");
    same(await opened.workspace.detach("moderated", theirs.handle), { kind: "done" }, "another account's agent removed");
    same(await opened.workspace.detach("moderated", "bob/human"), { kind: "done" }, "another account's person removed");
    same(detaches(world, "operator"), [["moderated", theirs.handle], ["moderated", "bob/human"]], "the service received both, by room and handle");
    await until(opened.changes, () => presenceOf(opened, theirs.handle) === Presence.Left && presenceOf(opened, "bob/human") === Presence.Left, "both left in the roster read again");
    const systemLines = async () => (await stored(world, "operator", "moderated")).filter((message) => message.event !== undefined).map((message) => message.event);
    same(await opened.workspace.archive("moderated", true), { kind: "done" }, "archived");
    same(await opened.workspace.archive("moderated", true), { kind: "done" }, "archived again: the room as it is");
    same(await systemLines(), [SystemEvent.Archived], "one System line Archived");
    await until(opened.changes, () => {
      const snapshot = opened.workspace.snapshot();
      const entry = (snapshot.rooms.value ?? []).find((candidate) => candidate.room.id === "moderated");
      return entry?.room.archivedBy === "operator" && snapshot.room!.timeline.messages.some((message) => message.event === SystemEvent.Archived);
    }, "the list's archived mark and the System line read again");
    same(await opened.workspace.archive("moderated", false), { kind: "done" }, "reopened");
    same(await opened.workspace.archive("moderated", false), { kind: "done" }, "reopened again: the room as it is");
    same(await systemLines(), [SystemEvent.Archived, SystemEvent.Unarchived], "one System line each");
    same(archives(world, "operator"), [["moderated", true], ["moderated", true], ["moderated", false], ["moderated", false]], "the service received each act once");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("P1: a moderation act settles across a change of read authority (the switch on and off); one held when its actor ends settles nothing, also delivered despite the abort; none is sent again", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    await world.join(operator, "acts");
    const first = await puller(world, "bob", "first", "acts");
    const second = await puller(world, "bob", "second", "acts");
    const gate = new Gate();
    const api = new RecordingApi(heedlessFetch(operator.cookie, world.bridge.origin, gate), world.bridge.origin);
    const opened = await open(world, operator, api);
    await enter(opened, "acts");
    gate.holdAnswers(DETACH);
    const settling = opened.workspace.detach("acts", first.handle);
    await gate.arrived(DETACH);
    opened.workspace.setOthersDirect(true);
    opened.workspace.setOthersDirect(false);
    gate.releaseAnswers(DETACH);
    same(await settling, { kind: "done" }, "the act's answer settles it after two new read epochs");
    gate.holdAnswers(DETACH);
    const ending = opened.workspace.detach("acts", second.handle);
    await gate.arrived(DETACH);
    opened.workspace.dispose();
    gate.releaseAnswers(DETACH);
    same(await ending, { kind: "aborted" }, "its actor ended: the answer delivered despite the abort settles nothing");
    same(detaches(world, "operator"), [["acts", first.handle], ["acts", second.handle]], "each act sent once, never again");
  } finally { await world.close(); }
});

test("P5: a moderation act answered rate-limited or unavailable with Retry-After pauses its route for every trigger until the deadline", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    await world.join(operator, "paced-acts");
    const first = await puller(world, "bob", "first", "paced-acts");
    const opened = await open(world, operator);
    await enter(opened, "paced-acts");
    for (const [code, status] of [["rate-limited", 429], ["unavailable", 503]] as const) {
      world.service.fault = (operation) => operation === "detach" ? new BlabberFailure(code, "wait", status, RETRY_MS, null) : null;
      const refused = await opened.workspace.detach("paced-acts", first.handle);
      world.service.fault = () => null;
      const sent = detaches(world, "operator").length;
      assert.ok(refused.kind === "refused", `${code}: a refusal`);
      const paced = await opened.workspace.detach("paced-acts", first.handle);
      assert.ok(paced.kind === "refused" && paced.refusal.kind === "rate-limited", `${code}: refused by the page before the deadline`);
      same(detaches(world, "operator").length, sent, `${code}: nothing sent before the deadline`);
      await world.page.advance(RETRY_MS);
      same(await opened.workspace.detach("paced-acts", first.handle), { kind: "done" }, `${code}: sent after the deadline`);
    }
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

/** `open` with the shell's part: the identity reads it asks for are made and handed to `authorize`. */
function authorizing(opened: Opened): () => Promise<void> {
  let done = opened.identifies.length;
  return async () => {
    while (opened.identifies.length > done) {
      done = opened.identifies.length;
      opened.workspace.authorize(await opened.api.call("whoami", null, undefined, new AbortController().signal));
    }
  };
}

/** The operator in `shared` with direct messages between alice and bob; a page of the operator's workspace. */
async function adminScene(world: World): Promise<Opened> {
  const operator = world.signIn("operator");
  const alice = world.signIn("alice");
  const bob = world.signIn("bob");
  for (const person of [operator, alice, bob]) await world.join(person, "shared");
  await world.say(alice, "shared", "room words", []);
  await world.say(alice, "shared", "alice to bob", ["bob/human"]);
  const opened = await open(world, operator);
  await enter(opened, "shared");
  return opened;
}
const othersShown = (snapshot: WorkspaceSnapshot) => (snapshot.room?.timeline.messages ?? []).filter((message) => message.to.includes("bob/human")).length;
const historyWith = (world: World) => world.service.log.filter((call) => call.operation === "history" && call.account === "operator" && (call.request as { othersDirect: boolean }).othersDirect).length;

test("P10: a read with the switch refused while the identity still says administrator turns the switch off with its line; turning it on again asks again", async () => {
  const world = await openWorldWith("refused");
  try {
    const opened = await adminScene(world);
    const identify = authorizing(opened);
    opened.workspace.setOthersDirect(true);
    await until(opened.changes, () => !opened.workspace.snapshot().othersDirect, "the switch off after the refusal");
    same(historyWith(world), 1, "one read with the switch was asked");
    same(opened.workspace.snapshot().switchRefused, false, "nothing said before the identity read");
    await identify();
    const snapshot = opened.workspace.snapshot();
    same([snapshot.switchRefused, snapshot.othersDirect, snapshot.identity.admin], [true, false, true], "the line, the switch off, the role kept");
    same(othersShown(snapshot), 0, "nothing read with the switch");
    const markup = renderToStaticMarkup(createElement(RoomPage, roomPage(snapshot, true, () => undefined)));
    assert.ok(markup.includes(SWITCH_REFUSED), "the page says it in one line");
    opened.workspace.setOthersDirect(true);
    same(opened.workspace.snapshot().switchRefused, false, "the line goes when the person asks again");
    await until(opened.changes, () => !opened.workspace.snapshot().othersDirect, "refused again");
    same(historyWith(world), 2, "asked again");
    await identify();
    same(opened.workspace.snapshot().switchRefused, true, "said again");
    opened.workspace.dismissSwitchRefusal();
    same(opened.workspace.snapshot().switchRefused, false, "dismissed");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("P10: a refusal of the switch followed by an identity without the role is a demotion: the switch off, no line", async () => {
  const world = await openWorld();
  try {
    const opened = await adminScene(world);
    const identify = authorizing(opened);
    opened.workspace.setOthersDirect(true);
    await until(opened.changes, () => othersShown(opened.workspace.snapshot()) === 1, "others' direct messages shown");
    world.service.changeAccount("operator", "demote");
    opened.workspace.retryTimeline("shared");
    await until(opened.changes, () => !opened.workspace.snapshot().othersDirect, "the switch off after the refusal");
    await identify();
    const snapshot = opened.workspace.snapshot();
    same([snapshot.switchRefused, snapshot.othersDirect, snapshot.identity.admin, othersShown(snapshot)], [false, false, false, 0], "demoted: no line, nothing of the switch");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

/** The room page's props for `snapshot` as the shell renders them for an administrator (`member`). */
function roomPage(snapshot: WorkspaceSnapshot, member: boolean, toggle: () => void) {
  return {
    view: snapshot.room!, entry: null, rooms: null, account: snapshot.identity.userId, bar: null, stale: false, now: () => 0,
    loadOlder: () => undefined, retryTimeline: () => undefined, retryOlder: () => undefined, retryRoster: () => undefined, dismissTarget: () => undefined, ...READING_ROOM,
    admin: { member, switchOn: snapshot.othersDirect, toggle, refused: snapshot.switchRefused, dismissRefused: () => undefined, archive: () => undefined, unarchive: () => undefined },
  };
}

const signedIn = (state: ShellState): Workspace | null => state.kind === "signed-in" ? state.workspace : null;

test("P11: after a rooms frame with the switch on and the identity read held, the switch keeps its choice, the timeline loads and nothing privileged is shown at any change until the workspace is handed the confirmation, also when an obsolete privileged page arrives despite the abort; confirmed, the switch reads again", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    const bob = world.signIn("bob");
    for (const person of [operator, alice, bob]) await world.join(person, "shared");
    await world.say(alice, "shared", "room words", []);
    for (let index = 1; index <= WORKSPACE_TIMING.pageSize + 2; index++) {
      if (index % POSTS_PER_MINUTE === 0) await world.scheduler.advance(MINUTE_MS);
      await world.say(alice, "shared", `alice to bob ${index}`, ["bob/human"]);
    }
    const gate = new Gate();
    const api = new RecordingApi(heedlessFetch(operator.cookie, world.bridge.origin, gate), world.bridge.origin);
    const shell = new Shell({ api, clock: world.page, live: world.live(operator), identity: SHELL_TIMING, identified: () => undefined, timing: WORKSPACE_TIMING,
      signedOut: () => undefined, reconnected: () => undefined, own: NO_OWN_OPERATION });
    const changes: Changes = { subscribe(listener) {
      let inner: (() => void) | null = null;
      const follow = () => { inner?.(); inner = signedIn(shell.snapshot())?.subscribe(listener) ?? null; };
      follow();
      const outer = shell.subscribe(() => { follow(); listener(); });
      return () => { outer(); inner?.(); };
    } };
    const shown = () => signedIn(shell.snapshot())?.snapshot() ?? null;
    shell.identify();
    await until(changes, () => shown()?.live.kind === "live", "the operator's workspace, live");
    const workspace = signedIn(shell.snapshot())!;
    workspace.openRoom("shared", null);
    workspace.setOthersDirect(true);
    await until(changes, () => othersShown(shown()!) === WORKSPACE_TIMING.pageSize && !shown()!.room!.timeline.loading, "others' direct messages shown");
    // An older privileged page, answered by the server and held; then the identity read after the frame is held.
    gate.holdAnswers(HISTORY);
    workspace.loadOlder("shared");
    await gate.arrived(HISTORY);
    const obsolete = api.calls.filter((call) => call.othersDirect).at(-1)!;
    gate.hold(WHOAMI);
    const violations: string[] = [];
    let guarded = false;
    const stop = changes.subscribe(() => { if (guarded && othersShown(shown()!) > 0) violations.push("others' direct messages shown before the role was confirmed"); });
    // The guard holds until the shell hands the workspace the identity that confirms the role: whatever the obsolete work
    // does after its answer, it does before that (a barrier the workspace observes, not a number of turns).
    const authorize = workspace.authorize.bind(workspace);
    workspace.authorize = (identity) => { guarded = false; authorize(identity); };
    // R53: a room created anywhere sends an administrator `rooms`.
    await world.join(alice, "created-meanwhile");
    // The identity read starts after the frame's purge: from here on nothing privileged may be shown.
    await gate.arrived(WHOAMI);
    guarded = true;
    same(othersShown(shown()!), 0, "purged at the frame");
    assert.equal(obsolete.signal.aborted, true, "the privileged read was aborted at the frame");
    gate.releaseAnswers(HISTORY);
    await obsolete.settled;
    const waiting = shown()!;
    same([waiting.othersDirect, waiting.room!.timeline.loading, waiting.room!.timeline.messages.length], [true, true, 0], "the switch keeps its choice; the timeline in its loading state, empty");
    const markup = renderToStaticMarkup(createElement(RoomPage, roomPage(waiting, true, () => undefined)));
    assert.ok(markup.includes("Direct messages of others are shown"), "the banner keeps the person's choice");
    assert.ok(!markup.includes('data-others="true"'), "nothing marked as read through the switch is rendered");
    gate.release(WHOAMI);
    await until(changes, () => othersShown(shown()!) === WORKSPACE_TIMING.pageSize && !shown()!.room!.timeline.loading, "confirmed: read with the switch again");
    stop();
    same(violations, [], "nothing privileged at any change before the confirmation");
    shell.dispose();
  } finally { await world.close(); }
});

test("P11: navigating to a room of others listed before, while the role awaits its confirmation, shows the timeline's loading state; confirmed, it is read", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    await world.join(operator, "own-room");
    await world.join(alice, "theirs");
    await world.say(alice, "theirs", "a room message", []);
    const opened = await open(world, operator, operator.api, true);
    const identify = authorizing(opened);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "live"
      && (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "theirs" && !entry.member), "live, the room of others listed");
    await enter(opened, "own-room");
    const authority = opened.workspace.snapshot().authority;
    // R53: a room created anywhere sends an administrator `rooms`; the identity read it asks for waits (the case makes it).
    await world.join(alice, "created-meanwhile");
    await until(opened.changes, () => opened.workspace.snapshot().authority > authority, "the privileged data purged at the frame");
    opened.workspace.openRoom("theirs", null);
    const waiting = opened.workspace.snapshot().room!;
    same([waiting.id, waiting.timeline.loading, waiting.timeline.messages.length], ["theirs", true, 0], "the timeline in its loading state, empty");
    await identify();
    await until(opened.changes, () => {
      const room = opened.workspace.snapshot().room!;
      return room.id === "theirs" && !room.timeline.loading && room.timeline.messages.length > 0;
    }, "confirmed: the room of others read");
    opened.workspace.dispose();
  } finally { await world.close(); }
});
