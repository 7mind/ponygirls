/**
 * The data layer (design 9.5) against the in-memory service behind its HTTP bridge, with the live socket of the
 * service's own model: hints are hints, reads converge, loss of access, the end of a session and another account, the
 * administrator's switch taken back. The page's timers run on a manual clock; the service's on its own.
 */
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
import { test } from "node:test";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { Api } from "../src/api.ts";
import { LIVE_TIMING } from "../src/live.ts";
import { Workspace, WORKSPACE_TIMING, type WorkspaceEnd, type WorkspaceSnapshot } from "../src/workspace.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { browserFetch, openWorld, turns, until, type Person, type World } from "./support.ts";

/** A comparison whose failure names what differs, never a message's text (no message text in a failure). */
function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }

interface Opened { workspace: Workspace; ends: WorkspaceEnd[]; reconnects: number[] }

async function whoami(person: Person): Promise<Identity> {
  return person.api.call("whoami", null, undefined, new AbortController().signal);
}

async function open(world: World, person: Person, options: { live: boolean; api?: Api } = { live: true }): Promise<Opened> {
  const identity = await whoami(person);
  const ends: WorkspaceEnd[] = [];
  const reconnects: number[] = [];
  const workspace = new Workspace(identity, {
    api: options.api ?? person.api, clock: world.page, live: options.live ? world.live(person) : null, timing: WORKSPACE_TIMING,
    ended: (end) => ends.push(end), reconnected: () => reconnects.push(world.page.now()),
  });
  return { workspace, ends, reconnects };
}

const bodies = (snapshot: WorkspaceSnapshot): string[] => (snapshot.room?.timeline.messages ?? []).map((message) => message.body);
const seqs = (snapshot: WorkspaceSnapshot): number[] => (snapshot.room?.timeline.messages ?? []).map((message) => message.seq);
const ascendingUnique = (values: number[]): boolean => values.every((value, index) => index === 0 || value > values[index - 1]!);

async function live(opened: Opened): Promise<void> {
  await until(() => opened.workspace.snapshot().live.kind === "live", "the socket to be live");
}

/** Lets every hint the service owes reach the page and every read it starts finish. */
async function settleAll(world: World): Promise<void> {
  await until(() => world.service.live.idle(), "the service to owe the socket nothing");
  await turns(200);
}

test("a room opens at its newest messages and its roster; an agent's posts arrive by hints, once each, in order", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const post = await world.agent("bob", "reviewer", "deploy-sync");
    await post("first");
    const opened = await open(world, alice);
    await live(opened);
    opened.workspace.openRoom("deploy-sync", null);
    await until(() => bodies(opened.workspace.snapshot()).includes("first"), "the first message");
    await until(() => opened.workspace.snapshot().room?.roster.value !== null, "the roster");
    const roster = opened.workspace.snapshot().room!.roster.value!;
    assert.deepEqual(roster.participants.map((participant) => participant.handle).sort(), ["alice/human", "bob/reviewer"]);
    for (const body of ["second", "third", "fourth"]) await post(body);
    await settleAll(world);
    await until(() => bodies(opened.workspace.snapshot()).includes("fourth"), "the later messages");
    same(bodies(opened.workspace.snapshot()).filter((body) => body !== ""), ["first", "second", "third", "fourth"], "the four messages in order");
    assert.ok(ascendingUnique(seqs(opened.workspace.snapshot())), "oldest first, no message twice");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("late and coalesced hints converge on the same timeline; a hint carries nothing that is shown", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const post = await world.agent("bob", "reviewer", "deploy-sync");
    const opened = await open(world, alice);
    await live(opened);
    opened.workspace.openRoom("deploy-sync", null);
    await until(() => opened.workspace.snapshot().room?.timeline.loading === false, "the first page");
    await settleAll(world);
    world.service.live.delayHints(5_000);
    const posted: string[] = [];
    for (let index = 0; index < 12; index++) { posted.push(`burst ${index}`); await post(`burst ${index}`); }
    await turns(200);
    same(bodies(opened.workspace.snapshot()).filter((body) => body.startsWith("burst")), [], "nothing is read before a hint or a timer");
    await world.scheduler.advance(5_000);
    await settleAll(world);
    await until(() => bodies(opened.workspace.snapshot()).filter((body) => body.startsWith("burst")).length === posted.length, "every message after the late hints");
    same(bodies(opened.workspace.snapshot()).filter((body) => body.startsWith("burst")), posted, "every message of the burst once, in order");
    assert.ok(ascendingUnique(seqs(opened.workspace.snapshot())));
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("reading forward continues page by page until next equals head", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const post = await world.agent("bob", "reviewer", "deploy-sync");
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("deploy-sync", null);
    await until(() => opened.workspace.snapshot().room?.timeline.loading === false, "the first page");
    const historyLimit = opened.workspace.snapshot().identity.limits.historyLimit;
    const count = historyLimit * 2 + 7;
    for (let index = 0; index < count; index++) await post(`m${index}`);
    // Without a socket the page's own timer catches up (every 60 s).
    await world.page.advance(WORKSPACE_TIMING.catchUpMs);
    await until(() => bodies(opened.workspace.snapshot()).filter((body) => body.startsWith("m")).length === count, "every message");
    const reads = world.service.log.filter((call) => call.operation === "history").length;
    assert.ok(reads >= 4, `the catch-up read in pages of historyLimit (${reads} history reads)`);
    assert.ok(ascendingUnique(seqs(opened.workspace.snapshot())));
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("older pages load above, and the start of what retention keeps is reached", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const post = await world.agent("bob", "reviewer", "deploy-sync");
    for (let index = 0; index < WORKSPACE_TIMING.pageSize + 10; index++) await post(`old ${index}`);
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("deploy-sync", null);
    await until(() => opened.workspace.snapshot().room?.timeline.loading === false, "the first page");
    let snapshot = opened.workspace.snapshot();
    assert.equal(snapshot.room!.timeline.messages.length, WORKSPACE_TIMING.pageSize);
    assert.equal(snapshot.room!.timeline.startReached, false);
    opened.workspace.loadOlder("deploy-sync");
    await until(() => opened.workspace.snapshot().room!.timeline.startReached, "the start");
    snapshot = opened.workspace.snapshot();
    assert.ok(ascendingUnique(seqs(snapshot)));
    assert.ok(bodies(snapshot).includes("old 0"));
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("opened at a message: the page around it, the target found; a sequence it may not see opens the newest messages", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const post = await world.agent("bob", "reviewer", "deploy-sync");
    const target = await post("the linked one");
    for (let index = 0; index < WORKSPACE_TIMING.pageSize * 2; index++) await post(`after ${index}`);
    await world.join(world.signIn("carol"), "deploy-sync");
    const direct = await post("between bob and carol", ["carol/human"]);
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("deploy-sync", target);
    await until(() => opened.workspace.snapshot().room?.timeline.loading === false && opened.workspace.snapshot().room?.timeline.target !== null, "the target page");
    let snapshot = opened.workspace.snapshot();
    assert.deepEqual(snapshot.room!.timeline.target, { seq: target, found: true });
    assert.ok(bodies(snapshot).includes("the linked one") && bodies(snapshot).includes(`after ${WORKSPACE_TIMING.pageSize * 2 - 1}`), "the target and everything after it");
    assert.ok(ascendingUnique(seqs(snapshot)));
    opened.workspace.openRoom("deploy-sync", direct);
    await until(() => opened.workspace.snapshot().room?.timeline.target?.seq === direct && opened.workspace.snapshot().room?.timeline.loading === false, "the second target");
    snapshot = opened.workspace.snapshot();
    assert.deepEqual(snapshot.room!.timeline.target, { seq: direct, found: false });
    assert.ok(!bodies(snapshot).includes("between bob and carol"), "a direct message between others is not read");
    assert.equal(snapshot.room!.timeline.messages.at(-1)!.seq, Math.max(...seqs(snapshot)), "the newest messages instead");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a room the account may not read shows nothing of it; a room that leaves the list loses what was cached", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    await world.join(alice, "private-room");
    await world.say(alice, "private-room", "alice's words");
    const opened = await open(world, operator);
    await live(opened);
    opened.workspace.openRoom("private-room", null);
    await until(() => bodies(opened.workspace.snapshot()).includes("alice's words"), "the administrator reading the room");
    assert.equal(opened.workspace.snapshot().room!.access, "readable");
    world.service.changeAccount("operator", "demote");
    await settleAll(world);
    await until(() => opened.workspace.snapshot().room?.access === "not-found", "the room lost on demotion");
    const snapshot = opened.workspace.snapshot();
    assert.equal(snapshot.identity.admin, false);
    assert.equal(snapshot.room!.timeline.messages.length, 0, "no message kept");
    assert.equal(snapshot.room!.roster.value, null);
    const bob = world.signIn("bob");
    const other = await open(world, bob, { live: false });
    other.workspace.openRoom("private-room", null);
    await until(() => other.workspace.snapshot().room?.access === "not-found", "not-found for a non-member");
    assert.equal(bodies(other.workspace.snapshot()).length, 0, "nothing read");
    opened.workspace.dispose(); other.workspace.dispose();
  } finally { await world.close(); }
});

test("the socket is closed: the page reconnects after its back-off and catches up without a gap or a duplicate", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const post = await world.agent("bob", "reviewer", "deploy-sync");
    await post("before");
    const opened = await open(world, alice);
    await live(opened);
    opened.workspace.openRoom("deploy-sync", null);
    await until(() => bodies(opened.workspace.snapshot()).includes("before"), "the first message");
    world.service.live.closeSockets("alice", 1013);
    await until(() => opened.workspace.snapshot().live.kind === "reconnecting", "reconnecting");
    const state = opened.workspace.snapshot().live;
    assert.equal(state.kind, "reconnecting");
    if (state.kind === "reconnecting") assert.ok(state.nextAttemptAt !== null && state.nextAttemptAt > world.page.now(), "a countdown to the next attempt");
    await post("while away 1");
    await post("while away 2");
    await turns(200);
    assert.ok(!bodies(opened.workspace.snapshot()).includes("while away 1"), "nothing arrives while the socket is closed");
    await world.page.advance(LIVE_TIMING.firstRetryMs);
    await live(opened);
    await settleAll(world);
    await until(() => bodies(opened.workspace.snapshot()).includes("while away 2"), "the catch-up after the reconnect");
    same(bodies(opened.workspace.snapshot()).filter((body) => body !== ""), ["before", "while away 1", "while away 2"], "no gap and no duplicate");
    assert.equal(opened.reconnects.length, 1, "the account module is told to re-read its authority");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a pong that does not come ends the socket; after the attempts the page is offline until it reconnects", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    const opened = await open(world, alice);
    await live(opened);
    world.network = "silent";
    world.service.live.closeSockets("alice", 1013);
    await until(() => opened.workspace.snapshot().live.kind === "reconnecting", "reconnecting after the close");
    // The next socket opens but nothing answers its ping: it ends when the pong is overdue.
    const retryAt = (opened.workspace.snapshot().live as { nextAttemptAt: number }).nextAttemptAt;
    await world.page.advance(retryAt - world.page.now());
    await until(() => opened.workspace.snapshot().live.kind === "reconnecting" && (opened.workspace.snapshot().live as { nextAttemptAt: number | null }).nextAttemptAt === null, "the silent socket opening");
    await world.page.advance(LIVE_TIMING.pongMs - 1);
    assert.equal(opened.workspace.snapshot().live.kind, "reconnecting");
    assert.equal((opened.workspace.snapshot().live as { nextAttemptAt: number | null }).nextAttemptAt, null, "still waiting for the pong");
    await world.page.advance(1);
    assert.ok((opened.workspace.snapshot().live as { nextAttemptAt: number | null }).nextAttemptAt !== null, "the overdue pong ended the socket");
    world.network = "down";
    let elapsed = 0;
    while (opened.workspace.snapshot().live.kind !== "offline" && elapsed < 10 * 60_000) {
      await world.page.advance(LIVE_TIMING.maxRetryMs);
      elapsed += LIVE_TIMING.maxRetryMs;
    }
    assert.equal(opened.workspace.snapshot().live.kind, "offline");
    const sockets = world.page.pending();
    world.network = "up";
    await world.page.advance(LIVE_TIMING.maxRetryMs * 4);
    assert.equal(opened.workspace.snapshot().live.kind, "offline", "offline stays until the person reconnects");
    assert.ok(world.page.pending() <= sockets, "no attempt is scheduled while offline");
    opened.workspace.reconnect();
    await live(opened);
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a sign-out ends the workspace (4401, then whoami answers 401); another account signed in ends it with that account", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    const opened = await open(world, alice);
    await live(opened);
    world.service.signOut(alice.cookie.value);
    await until(() => opened.ends.length === 1, "the end");
    assert.deepEqual(opened.ends, [{ kind: "signed-out" }]);

    const carol = world.signIn("carol");
    const second = await open(world, carol);
    await live(second);
    // Another tab of the same browser signs in as bob: the browser's cookie is bob's now, carol's session ended.
    carol.cookie.value = world.service.signIn("bob", carol.cookie.value);
    await until(() => second.ends.length === 1, "the end of carol's workspace");
    const end = second.ends[0]!;
    assert.equal(end.kind, "account-changed");
    if (end.kind === "account-changed") assert.equal(end.identity.userId, "bob");
    assert.ok(second.workspace.snapshot().room === null, "nothing of carol kept");
  } finally { await world.close(); }
});

test("a request refused with actor-mismatch reads the identity again and ends the workspace for the other account", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("deploy-sync", null);
    await until(() => opened.workspace.snapshot().room?.timeline.loading === false, "the room");
    // The cookie is replaced without the page noticing (no socket): its next request carries alice's actor.
    alice.cookie.value = world.service.signIn("carol", alice.cookie.value);
    await world.page.advance(WORKSPACE_TIMING.rosterMs);
    await until(() => opened.ends.length === 1, "the end");
    const end = opened.ends[0]!;
    assert.ok(end.kind === "account-changed" && end.identity.userId === "carol", "ended for carol");
  } finally { await world.close(); }
});

test("the page's timers: the roster every 20 s while a room is open, everything every 60 s", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("deploy-sync", null);
    await until(() => opened.workspace.snapshot().room?.roster.value !== null, "the roster");
    const count = (operation: string) => world.service.log.filter((call) => call.operation === operation).length;
    const rosters = count("roster"), rooms = count("rooms");
    await world.page.advance(WORKSPACE_TIMING.rosterMs - 1);
    assert.equal(count("roster"), rosters, "not before 20 s");
    await world.page.advance(1);
    await until(() => count("roster") === rosters + 1, "a roster read at 20 s");
    await world.page.advance(WORKSPACE_TIMING.catchUpMs - WORKSPACE_TIMING.rosterMs);
    await until(() => count("rooms") > rooms, "the list read again at 60 s");
    opened.workspace.leaveRoom();
    const after = count("roster");
    await world.page.advance(WORKSPACE_TIMING.rosterMs * 2);
    await turns(100);
    assert.ok(count("roster") <= after + 1, "no roster timer without an open room (the catch-up reads no room either)");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the administrator's switch: what it read is held apart and discarded when it goes off, on demotion and with the workspace", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    const bob = world.signIn("bob");
    await world.join(operator, "shared");
    await world.join(alice, "shared");
    await world.join(bob, "shared");
    await world.say(alice, "shared", "room words");
    await world.say(alice, "shared", "alice to bob only", ["bob/human"]);
    const opened = await open(world, operator, { live: false });
    opened.workspace.openRoom("shared", null);
    await until(() => bodies(opened.workspace.snapshot()).includes("room words"), "the room");
    assert.ok(!bodies(opened.workspace.snapshot()).includes("alice to bob only"), "without the switch: not read");
    opened.workspace.setOthersDirect(true);
    await until(() => bodies(opened.workspace.snapshot()).includes("alice to bob only"), "with the switch");
    const shown = opened.workspace.snapshot().room!.timeline;
    const direct = shown.messages.find((message) => message.body === "alice to bob only")!;
    assert.ok(shown.others.has(direct.seq), "held apart");
    assert.ok(!shown.others.has(shown.messages.find((message) => message.body === "room words")!.seq));
    opened.workspace.setOthersDirect(false);
    assert.ok(!bodies(opened.workspace.snapshot()).includes("alice to bob only"), "gone at once when the switch goes off");
    assert.ok(bodies(opened.workspace.snapshot()).includes("room words"), "the room stays readable");

    opened.workspace.setOthersDirect(true);
    await until(() => bodies(opened.workspace.snapshot()).includes("alice to bob only"), "with the switch again");
    world.service.changeAccount("operator", "demote");
    // No socket: the demotion is learned from whoami at the next catch-up.
    await world.page.advance(WORKSPACE_TIMING.catchUpMs);
    await until(() => !opened.workspace.snapshot().othersDirect, "the switch off after the demotion");
    assert.ok(!bodies(opened.workspace.snapshot()).includes("alice to bob only"), "discarded on demotion, in a room that stays readable");
    assert.ok(bodies(opened.workspace.snapshot()).includes("room words"));
    assert.throws(() => opened.workspace.setOthersDirect(true), /administrator/);
    opened.workspace.dispose();
    assert.ok(opened.workspace.snapshot().room === null, "nothing kept after the workspace ended");
  } finally { await world.close(); }
});

test("a timeline page requested with the switch on and answered after it went off is not applied; a forbidden answer discards", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    await world.join(operator, "shared");
    await world.join(alice, "shared");
    await world.join(world.signIn("bob"), "shared");
    await world.say(alice, "shared", "room words");
    await world.say(alice, "shared", "alice to bob only", ["bob/human"]);
    let release: (() => void) | null = null;
    let holding = false;
    const api = new Api(browserFetch(operator.cookie, world.bridge.origin, async (body) => {
      if (holding && body.includes("\"othersDirect\":true")) await new Promise<void>((resolve) => { release = resolve; });
    }), world.bridge.origin);
    const opened = await open(world, operator, { live: false, api });
    opened.workspace.openRoom("shared", null);
    await until(() => bodies(opened.workspace.snapshot()).includes("room words"), "the room");
    holding = true;
    opened.workspace.setOthersDirect(true);
    await until(() => release !== null, "the held request");
    opened.workspace.setOthersDirect(false);
    holding = false;
    (release as unknown as () => void)();
    await turns(300);
    assert.ok(!bodies(opened.workspace.snapshot()).includes("alice to bob only"), "the late answer is not painted");

    // The service stops granting the switch: its forbidden answer turns it off and discards what it read.
    opened.workspace.setOthersDirect(true);
    await until(() => bodies(opened.workspace.snapshot()).includes("alice to bob only"), "with the switch");
    world.service.fault = (operation) => operation === "history" ? new BlabberFailure("forbidden", "othersDirect is not allowed", 403, null, null) : null;
    await world.page.advance(WORKSPACE_TIMING.catchUpMs);
    await until(() => !opened.workspace.snapshot().othersDirect, "the switch off after forbidden");
    world.service.fault = () => null;
    assert.ok(!bodies(opened.workspace.snapshot()).includes("alice to bob only"));
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a read that fails on the network is an error the views show as offline; the data read before stays", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    await world.say(alice, "deploy-sync", "kept");
    let failing = false;
    const flaky = browserFetch(alice.cookie, world.bridge.origin, async () => { if (failing) throw new TypeError("network down"); });
    const opened = await open(world, alice, { live: false, api: new Api(flaky, world.bridge.origin) });
    opened.workspace.openRoom("deploy-sync", null);
    await until(() => bodies(opened.workspace.snapshot()).includes("kept"), "the room");
    failing = true;
    await world.page.advance(WORKSPACE_TIMING.catchUpMs);
    await until(() => opened.workspace.snapshot().rooms.error?.network === true, "the network error");
    assert.ok(bodies(opened.workspace.snapshot()).includes("kept"));
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the administrator's switch is taken back by a demotion announced on the socket (rooms), in a room that stays readable", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    await world.join(operator, "shared");
    await world.join(alice, "shared");
    await world.join(world.signIn("bob"), "shared");
    await world.say(alice, "shared", "room words");
    await world.say(alice, "shared", "alice to bob only", ["bob/human"]);
    const opened = await open(world, operator);
    await live(opened);
    opened.workspace.openRoom("shared", null);
    opened.workspace.setOthersDirect(true);
    await until(() => bodies(opened.workspace.snapshot()).includes("alice to bob only"), "with the switch");
    world.service.changeAccount("operator", "demote");
    await settleAll(world);
    await until(() => !opened.workspace.snapshot().othersDirect, "the switch off after the rooms frame");
    assert.ok(!bodies(opened.workspace.snapshot()).includes("alice to bob only"), "discarded");
    assert.ok(bodies(opened.workspace.snapshot()).includes("room words"), "the room stays readable: the operator is a member");
    assert.equal(opened.workspace.snapshot().room!.access, "readable");
    opened.workspace.dispose();
  } finally { await world.close(); }
});
