/**
 * The data layer (design 9.5) against the in-memory service behind its HTTP bridge, with the live socket of the
 * service's own model: hints are hints, reads converge, loss of access, the end of a credential and another account, the
 * administrator's switch taken back. The page's timers run on a manual clock; the service's on its own. A case waits for
 * an outcome by the workspace's own change notices, a held request by its gate, an answer by its call; never by a count
 * of event-loop turns.
 */
import assert from "node:assert/strict";
import { READING } from "./view-props.ts";
import { isDeepStrictEqual } from "node:util";
import { test } from "node:test";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { Api } from "../src/api.ts";
import { decodeUeba } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { RequestOf, ResultOf, RouteName } from "../src/wire.ts";
import { LIVE_TIMING } from "../src/live.ts";
import { Workspace, WORKSPACE_TIMING, type WorkspaceEnd, type WorkspaceSnapshot } from "../src/workspace.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { Timeline } from "../src/Timeline.tsx";
import { browserFetch, Gate, openWorld, RecordingApi, until, type Changes, type Person, type World } from "./support.ts";

/** A comparison whose failure names what differs, never a message's text (no message text in a failure). */
function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }

/** `changes`: the workspace's change notices and its end (after which it announces nothing). `identifies`: the page's
 * times at which the workspace asked the shell for fresh authority (the shell's reads are shell.test.ts and
 * authority.test.ts). */
interface Opened { workspace: Workspace; ends: WorkspaceEnd[]; reconnects: number[]; identifies: number[]; changes: Changes }

async function whoami(person: Person): Promise<Identity> {
  return person.api.call("whoami", null, undefined, new AbortController().signal);
}

async function open(world: World, person: Person, options: { live: boolean; api?: Api } = { live: true }): Promise<Opened> {
  const identity = await whoami(person);
  const ends: WorkspaceEnd[] = [];
  const reconnects: number[] = [];
  const identifies: number[] = [];
  const listeners = new Set<() => void>();
  const workspace = new Workspace(identity, {
    api: options.api ?? person.api, clock: world.page, live: options.live ? world.live(person) : null, timing: WORKSPACE_TIMING,
    ended: (end) => { ends.push(end); for (const listener of [...listeners]) listener(); }, reconnected: () => reconnects.push(world.page.now()),
    identify: () => identifies.push(world.page.now()),
  });
  const changes: Changes = { subscribe(listener) { listeners.add(listener); const stop = workspace.subscribe(listener); return () => { listeners.delete(listener); stop(); }; } };
  return { workspace, ends, reconnects, identifies, changes };
}

/** A person whose requests and answers pass a gate the case holds. */
function gated(world: World, person: Person, gate: Gate): RecordingApi {
  return new RecordingApi(browserFetch(person.cookie, world.bridge.origin, gate.before, gate.after), world.bridge.origin);
}

const bodies = (snapshot: WorkspaceSnapshot): string[] => (snapshot.room?.timeline.messages ?? []).map((message) => message.body);
const seqs = (snapshot: WorkspaceSnapshot): number[] => (snapshot.room?.timeline.messages ?? []).map((message) => message.seq);
const ascendingUnique = (values: number[]): boolean => values.every((value, index) => index === 0 || value > values[index - 1]!);
const shown = (opened: Opened, body: string) => bodies(opened.workspace.snapshot()).includes(body);
const historyCalls = (world: World, account: string) => world.service.log.filter((call) => call.operation === "history" && call.account === account).length;

async function live(opened: Opened): Promise<void> {
  await until(opened.changes, () => opened.workspace.snapshot().live.kind === "live", "the socket to be live");
}
async function loaded(opened: Opened): Promise<void> {
  await until(opened.changes, () => opened.workspace.snapshot().room?.timeline.loading === false && opened.workspace.snapshot().room?.roster.value !== null, "the room");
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
    await until(opened.changes, () => shown(opened, "first") && opened.workspace.snapshot().room?.roster.value !== null, "the first message and the roster");
    const roster = opened.workspace.snapshot().room!.roster.value!;
    same(roster.participants.map((participant) => participant.handle).sort(), ["alice/human", "bob/reviewer"], "the roster");
    for (const body of ["second", "third", "fourth"]) await post(body);
    await until(opened.changes, () => shown(opened, "fourth"), "the later messages");
    same(bodies(opened.workspace.snapshot()).filter((body) => body !== ""), ["first", "second", "third", "fourth"], "the four messages in order");
    assert.ok(ascendingUnique(seqs(opened.workspace.snapshot())), "oldest first, no message twice");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("late and coalesced hints converge on the same timeline; nothing is read before a hint or a timer", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const post = await world.agent("bob", "reviewer", "deploy-sync");
    // Every hint is held from the start, the one of the person's own report included: no read is under way below.
    world.service.live.delayHints(5_000);
    const opened = await open(world, alice);
    await live(opened);
    opened.workspace.openRoom("deploy-sync", null);
    await loaded(opened);
    const reads = historyCalls(world, "alice");
    const posted: string[] = [];
    for (let index = 0; index < 12; index++) { posted.push(`burst ${index}`); await post(`burst ${index}`); }
    assert.equal(historyCalls(world, "alice"), reads, "no read without a hint: the hints are held and the page's clock stands");
    await world.scheduler.advance(5_000);
    await until(opened.changes, () => bodies(opened.workspace.snapshot()).filter((body) => body.startsWith("burst")).length === posted.length, "every message after the late hints");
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
    await loaded(opened);
    const historyLimit = opened.workspace.snapshot().identity.limits.historyLimit;
    const count = historyLimit * 2 + 7;
    for (let index = 0; index < count; index++) await post(`m${index}`);
    // Without a socket the page's own timer catches up (every 60 s).
    await world.page.advance(WORKSPACE_TIMING.catchUpMs);
    await until(opened.changes, () => bodies(opened.workspace.snapshot()).filter((body) => body.startsWith("m")).length === count, "every message");
    assert.ok(historyCalls(world, "alice") >= 4, "the catch-up read in pages of historyLimit");
    assert.ok(ascendingUnique(seqs(opened.workspace.snapshot())));
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("older pages load above, and the start of what retention keeps is reached; a failed older read is retried as such", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const post = await world.agent("bob", "reviewer", "deploy-sync");
    for (let index = 0; index < WORKSPACE_TIMING.pageSize + 10; index++) await post(`old ${index}`);
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("deploy-sync", null);
    await loaded(opened);
    assert.equal(opened.workspace.snapshot().room!.timeline.messages.length, WORKSPACE_TIMING.pageSize);
    assert.equal(opened.workspace.snapshot().room!.timeline.startReached, false);
    world.service.fault = (operation) => operation === "history" ? new BlabberFailure("unavailable", "service unavailable", 503, 5_000, null) : null;
    opened.workspace.loadOlder("deploy-sync");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.olderError !== null, "the older read refused");
    world.service.fault = () => null;
    // P5: the route waits for the server's Retry-After.
    await world.page.advance(5_000);
    opened.workspace.retryOlder("deploy-sync");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.startReached, "the start, by the retried older read");
    assert.ok(shown(opened, "old 0") && opened.workspace.snapshot().room!.timeline.olderError === null);
    assert.ok(ascendingUnique(seqs(opened.workspace.snapshot())));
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
    await until(opened.changes, () => opened.workspace.snapshot().room?.timeline.loading === false && opened.workspace.snapshot().room?.timeline.target !== null, "the target page");
    let snapshot = opened.workspace.snapshot();
    same(snapshot.room!.timeline.target, { seq: target, found: true }, "the target found");
    assert.ok(shown(opened, "the linked one") && shown(opened, `after ${WORKSPACE_TIMING.pageSize * 2 - 1}`), "the target and everything after it");
    assert.ok(ascendingUnique(seqs(snapshot)));
    opened.workspace.openRoom("deploy-sync", direct);
    await until(opened.changes, () => opened.workspace.snapshot().room?.timeline.target?.seq === direct && opened.workspace.snapshot().room?.timeline.loading === false, "the second target");
    snapshot = opened.workspace.snapshot();
    same(snapshot.room!.timeline.target, { seq: direct, found: false }, "not visible to alice");
    assert.ok(!shown(opened, "between bob and carol"), "a direct message between others is not read");
    assert.equal(snapshot.room!.timeline.messages.at(-1)!.seq, Math.max(...seqs(snapshot)), "the newest messages instead");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a deep link at the largest sequence: missing in a short room, found where the room's head is there; no out-of-range read", async () => {
  const world = await openWorld();
  try {
    const I32_MAX = 2_147_483_647;
    const alice = world.signIn("alice");
    await world.join(alice, "short");
    await world.say(alice, "short", "only message");
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("short", I32_MAX);
    await until(opened.changes, () => opened.workspace.snapshot().room?.timeline.target !== null && opened.workspace.snapshot().room?.timeline.loading === false, "the target");
    same(opened.workspace.snapshot().room!.timeline.target, { seq: I32_MAX, found: false }, "no such message");
    assert.ok(shown(opened, "only message") && opened.workspace.snapshot().room!.timeline.error === null, "the newest messages, no refused read");
    await world.join(alice, "full");
    world.service.setHead("full", I32_MAX - 1);
    const last = await world.say(alice, "full", "the last sequence");
    assert.equal(last, I32_MAX);
    opened.workspace.openRoom("full", I32_MAX);
    await until(opened.changes, () => opened.workspace.snapshot().room?.id === "full" && opened.workspace.snapshot().room?.timeline.target !== null && opened.workspace.snapshot().room?.timeline.loading === false, "the target at the ceiling");
    same(opened.workspace.snapshot().room!.timeline.target, { seq: I32_MAX, found: true }, "found at the ceiling");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a room the account may not read shows nothing of it; on demotion the room leaves the list and the page at once", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    await world.join(alice, "private-room");
    await world.say(alice, "private-room", "alice's words");
    const gate = new Gate();
    const opened = await open(world, operator, { live: true, api: gated(world, operator, gate) });
    await live(opened);
    opened.workspace.openRoom("private-room", null);
    await until(opened.changes, () => shown(opened, "alice's words") && opened.workspace.snapshot().room?.roster.value !== null, "the administrator reading the room");
    // The list's refresh is held: the not-found of the room's own read is enough to take it off the list and the page.
    gate.hold("/api/v1/rooms");
    world.service.changeAccount("operator", "demote");
    await world.page.advance(WORKSPACE_TIMING.rosterMs);
    await until(opened.changes, () => opened.workspace.snapshot().room?.access === "not-found", "the room lost on demotion");
    const snapshot = opened.workspace.snapshot();
    assert.equal(snapshot.room!.timeline.messages.length, 0, "no message kept");
    assert.equal(snapshot.room!.roster.value, null, "no roster kept");
    assert.ok(!(snapshot.rooms.value ?? []).some((entry) => entry.room.id === "private-room"), "no entry of the room in the list while its refresh waits");
    gate.release("/api/v1/rooms");
    const bob = world.signIn("bob");
    const other = await open(world, bob, { live: false });
    other.workspace.openRoom("private-room", null);
    await until(other.changes, () => other.workspace.snapshot().room?.access === "not-found", "not-found for a non-member");
    assert.equal(bodies(other.workspace.snapshot()).length, 0, "nothing read");
    opened.workspace.dispose(); other.workspace.dispose();
  } finally { await world.close(); }
});

test("a read refused as forbidden concerns the page's origin or session: the workspace ends with nothing of it kept", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "kept-until-refused");
    await world.say(alice, "kept-until-refused", "on screen before");
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("kept-until-refused", null);
    await loaded(opened);
    world.service.fault = (operation) => operation === "roster" ? new BlabberFailure("forbidden", "disallowed origin", 403, null, null) : null;
    await world.page.advance(WORKSPACE_TIMING.rosterMs);
    await until(opened.changes, () => opened.ends.length === 1, "the end");
    const end = opened.ends[0]!;
    assert.ok(end.kind === "refused" && end.message === "disallowed origin", "refused, with the server's message");
    assert.ok(opened.workspace.snapshot().room === null && opened.workspace.snapshot().rooms.value === null, "nothing kept");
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
    await until(opened.changes, () => shown(opened, "before"), "the first message");
    world.service.live.closeSockets("alice", 1013);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "reconnecting", "reconnecting");
    const state = opened.workspace.snapshot().live;
    assert.ok(state.kind === "reconnecting" && state.nextAttemptAt !== null && state.nextAttemptAt > world.page.now(), "a countdown to the next attempt");
    const reads = historyCalls(world, "alice");
    await post("while away 1");
    await post("while away 2");
    assert.equal(historyCalls(world, "alice"), reads, "nothing is read while the socket is closed and the page's clock stands");
    await world.page.advance(LIVE_TIMING.firstRetryMs);
    await live(opened);
    await until(opened.changes, () => shown(opened, "while away 2"), "the catch-up after the reconnect");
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
    const waiting = () => { const state = opened.workspace.snapshot().live; return state.kind === "reconnecting" ? state.nextAttemptAt : null; };
    world.network = "silent";
    world.service.live.closeSockets("alice", 1013);
    await until(opened.changes, () => waiting() !== null, "reconnecting after the close");
    // The next socket opens but nothing answers its ping: it ends when the pong is overdue.
    await world.page.advance(waiting()! - world.page.now());
    const opens = world.opened;
    await until(world.sockets, () => world.opened > opens, "the silent socket open");
    assert.ok(opened.workspace.snapshot().live.kind === "reconnecting" && waiting() === null, "opening, not yet answered");
    await world.page.advance(LIVE_TIMING.pongMs - 1);
    assert.ok(opened.workspace.snapshot().live.kind === "reconnecting" && waiting() === null, "still waiting for the pong");
    await world.page.advance(1);
    assert.ok(waiting() !== null, "the overdue pong ended the socket");
    world.network = "down";
    for (let attempt = 0; attempt < LIVE_TIMING.attempts && opened.workspace.snapshot().live.kind !== "offline"; attempt++) {
      await until(opened.changes, () => waiting() !== null || opened.workspace.snapshot().live.kind === "offline", "the wait for the next attempt");
      if (opened.workspace.snapshot().live.kind === "offline") break;
      await world.page.advance(waiting()! - world.page.now());
      await until(opened.changes, () => waiting() !== null || opened.workspace.snapshot().live.kind === "offline", "the attempt failed");
    }
    assert.equal(opened.workspace.snapshot().live.kind, "offline");
    const timers = world.page.pending();
    world.network = "up";
    await world.page.advance(LIVE_TIMING.maxRetryMs * 4);
    assert.equal(opened.workspace.snapshot().live.kind, "offline", "offline stays until the person reconnects");
    assert.ok(world.page.pending() <= timers, "no attempt is scheduled while offline");
    opened.workspace.reconnect();
    await live(opened);
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a credential that ends (4401) clears the list, the timeline and the roster at once, whether whoami waits, fails or names the same account", async () => {
  const world = await openWorld();
  try {
    for (const variant of ["whoami held", "whoami unavailable", "the same account signed in again"] as const) {
      const alice = world.signIn("alice");
      await world.join(alice, `ended-${variant.length}`);
      const gate = new Gate();
      const opened = await open(world, alice, { live: true, api: gated(world, alice, gate) });
      await live(opened);
      opened.workspace.openRoom(`ended-${variant.length}`, null);
      await loaded(opened);
      if (variant === "whoami held") gate.hold("/api/v1/whoami");
      if (variant === "whoami unavailable") world.service.fault = (operation) => operation === "whoami" ? new BlabberFailure("unavailable", "service unavailable", 503, 5_000, null) : null;
      if (variant === "the same account signed in again") alice.cookie.value = world.service.signIn("alice", alice.cookie.value);
      else world.service.signOut(alice.cookie.value);
      await until(opened.changes, () => opened.ends.length === 1, `the end (${variant})`);
      // The socket's 4401 or a request that was under way with the ended credential (401), whichever comes first.
      assert.ok(opened.ends.length === 1 && ["credential-ended", "signed-out"].includes(opened.ends[0]!.kind), `the credential ended (${variant})`);
      const snapshot = opened.workspace.snapshot();
      assert.ok(snapshot.room === null && snapshot.rooms.value === null, `nothing kept (${variant})`);
      assert.notEqual(snapshot.live.kind, "live", `the socket is not live (${variant})`);
      gate.release("/api/v1/whoami");
      world.service.fault = () => null;
    }
  } finally { await world.close(); }
});

test("a request refused with actor-mismatch ends the workspace: the browser's credential is another account's", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("deploy-sync", null);
    await loaded(opened);
    // The cookie is replaced without the page noticing (no socket): its next request carries alice's actor.
    alice.cookie.value = world.service.signIn("carol", alice.cookie.value);
    await world.page.advance(WORKSPACE_TIMING.rosterMs);
    await until(opened.changes, () => opened.ends.length === 1, "the end");
    assert.equal(opened.ends[0]!.kind, "credential-replaced", "ended: the credential was replaced");
    assert.ok(opened.workspace.snapshot().room === null && opened.workspace.snapshot().rooms.value === null, "nothing kept");
  } finally { await world.close(); }
});

test("the page's timers: the roster every 20 s while a room is open, everything every 60 s, no roster timer without a room", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "deploy-sync");
    const opened = await open(world, alice, { live: false });
    opened.workspace.openRoom("deploy-sync", null);
    await loaded(opened);
    const count = (operation: string) => world.service.log.filter((call) => call.operation === operation).length;
    const rosters = count("roster"), rooms = count("rooms");
    await world.page.advance(WORKSPACE_TIMING.rosterMs - 1);
    assert.equal(count("roster"), rosters, "not before 20 s");
    await world.page.advance(1);
    await until(opened.changes, () => count("roster") === rosters + 1 && opened.workspace.snapshot().room?.roster.loading === false, "a roster read at 20 s");
    await world.page.advance(WORKSPACE_TIMING.catchUpMs - WORKSPACE_TIMING.rosterMs);
    await until(opened.changes, () => count("rooms") > rooms && opened.workspace.snapshot().rooms.loading === false, "the list read again at 60 s");
    opened.workspace.leaveRoom();
    assert.equal(world.page.pending(), 1, "only the catch-up timer is left without an open room");
    opened.workspace.dispose();
    assert.equal(world.page.pending(), 0, "no timer after the workspace ended");
  } finally { await world.close(); }
});

/** A shared room: the operator (an administrator and a member), alice and bob; three room messages, then more direct
 * messages between alice and bob than one page holds. */
async function adminRoom(world: World): Promise<{ operator: Person; rooms: string[] }> {
  const operator = world.signIn("operator");
  const alice = world.signIn("alice");
  const bob = world.signIn("bob");
  await world.join(operator, "shared");
  await world.join(alice, "shared");
  await world.join(bob, "shared");
  const rooms: string[] = [];
  let said = 0;
  // Alice's posts per minute are kept by moving the service's clock a minute on (no socket is open yet).
  const say = async (body: string, to: string[]) => { if (said > 0 && said % 20 === 0) await world.scheduler.advance(60_000); said++; await world.say(alice, "shared", body, to); };
  for (let index = 0; index < 3; index++) { rooms.push(`room words ${index}`); await say(`room words ${index}`, []); }
  for (let index = 0; index < WORKSPACE_TIMING.pageSize + 5; index++) await say(`alice to bob ${index}`, ["bob/human"]);
  return { operator, rooms };
}
/** The production timeline component as it renders the workspace's snapshot now (its markup, not its text). */
function rendered(opened: Opened): string {
  const room = opened.workspace.snapshot().room!;
  return renderToStaticMarkup(createElement(Timeline, { room: room.id, view: room.timeline, names: { account: "operator", displayName: () => null },
    directOnly: false, retentionDays: 30, loadOlder: () => undefined, ...READING }));
}
const markedOthers = (markup: string): number => markup.split('data-others="true"').length - 1;
const privileged = (opened: Opened) => bodies(opened.workspace.snapshot()).filter((body) => body.startsWith("alice to bob")).length;
const ordinary = (opened: Opened) => bodies(opened.workspace.snapshot()).filter((body) => body.startsWith("room words"));

test("the administrator's switch: its reads are a timeline of their own; off, the ordinary history is whole again, even after a full privileged page", async () => {
  const world = await openWorld();
  try {
    const { operator, rooms } = await adminRoom(world);
    const opened = await open(world, operator, { live: false });
    opened.workspace.openRoom("shared", null);
    await until(opened.changes, () => ordinary(opened).length === 3, "the room");
    assert.equal(privileged(opened), 0, "without the switch: not read");
    opened.workspace.setOthersDirect(true);
    await until(opened.changes, () => privileged(opened) === WORKSPACE_TIMING.pageSize && opened.workspace.snapshot().room?.timeline.loading === false, "a full page of others' direct messages");
    const view = opened.workspace.snapshot().room!.timeline;
    assert.ok(view.messages.filter((message) => message.body.startsWith("alice to bob")).every((message) => view.others.has(message.seq)), "each marked as read through the switch");
    assert.equal(markedOthers(rendered(opened)), WORKSPACE_TIMING.pageSize, "the timeline marks each \"not addressed to you\"");
    opened.workspace.setOthersDirect(false);
    assert.equal(privileged(opened), 0, "gone at once when the switch goes off");
    const markup = rendered(opened);
    assert.ok(markedOthers(markup) === 0 && !markup.includes("alice to bob"), "nothing of it in the rendered timeline");
    await until(opened.changes, () => ordinary(opened).length === 3 && opened.workspace.snapshot().room?.timeline.loading === false, "the ordinary history again");
    same(ordinary(opened), rooms, "the ordinary history whole");
    assert.equal(opened.workspace.snapshot().room!.timeline.others.size, 0);
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a privileged page answered after the switch went off is not applied; the ordinary history does not wait for it", async () => {
  const world = await openWorld();
  try {
    const { operator } = await adminRoom(world);
    const gate = new Gate();
    const api = gated(world, operator, gate);
    const opened = await open(world, operator, { live: false, api });
    opened.workspace.openRoom("shared", null);
    await until(opened.changes, () => ordinary(opened).length === 3, "the room");
    for (const way of ["held before it is sent", "answered and held"] as const) {
      // Only the reads made with the switch are held.
      if (way === "held before it is sent") gate.holdWhere("/api/v1/history", (body) => decodeUeba(HistoryRequest.binCodec(), body).othersDirect);
      else gate.holdAnswers("/api/v1/history");
      opened.workspace.setOthersDirect(true);
      await gate.arrived("/api/v1/history");
      const held = api.calls.filter((call) => call.othersDirect).at(-1)!;
      opened.workspace.setOthersDirect(false);
      if (way === "answered and held") gate.releaseAnswers("/api/v1/history");
      // R05: the ordinary history is read while the privileged read still waits (a read of the new epoch waits behind
      // no read of the old one).
      await until(opened.changes, () => opened.workspace.snapshot().room?.timeline.loading === false && ordinary(opened).length === 3, `the ordinary history (${way})`);
      if (way === "held before it is sent") { assert.equal(gate.count("/api/v1/history"), 1, "the privileged read still waits"); gate.release("/api/v1/history"); }
      await held.settled;
      assert.equal(privileged(opened), 0, `the late privileged answer is not painted (${way})`);
    }
    assert.equal(privileged(opened), 0, "the late privileged answer is not painted");
    assert.ok(!rendered(opened).includes("alice to bob"), "nor rendered");
    assert.equal(opened.workspace.snapshot().room!.timeline.others.size, 0);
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
    await until(opened.changes, () => shown(opened, "kept"), "the room");
    failing = true;
    await world.page.advance(WORKSPACE_TIMING.catchUpMs);
    await until(opened.changes, () => opened.workspace.snapshot().rooms.error?.network === true && !opened.workspace.snapshot().rooms.loading, "the network error");
    assert.ok(shown(opened, "kept"));
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("R04: a room-list answer of a request made before a room was lost does not bring the room back", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    await world.join(alice, "private-room");
    await world.say(alice, "private-room", "alice's words");
    const gate = new Gate();
    const opened = await open(world, operator, { live: false, api: gated(world, operator, gate) });
    opened.workspace.openRoom("private-room", null);
    await until(opened.changes, () => shown(opened, "alice's words") && opened.workspace.snapshot().rooms.value?.some((entry) => entry.room.id === "private-room") === true, "the administrator reading the room");
    // The list is read and answered while the operator still administers; the answer is handed over after the loss.
    gate.holdAnswers("/api/v1/rooms");
    opened.workspace.retryRooms();
    await gate.arrived("/api/v1/rooms");
    world.service.changeAccount("operator", "demote");
    opened.workspace.retryRoster("private-room");
    await until(opened.changes, () => opened.workspace.snapshot().room?.access === "not-found", "the room lost by its roster's not-found");
    const roomsSettled = until(opened.changes, () => !opened.workspace.snapshot().rooms.loading, "the held list answer handed over");
    gate.releaseAnswers("/api/v1/rooms");
    await roomsSettled;
    assert.ok(!(opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "private-room"), "the stale answer does not restore the room's entry");
    assert.equal(opened.workspace.snapshot().room!.access, "not-found");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("R09: rate-limited with Retry-After: no request of the route before the deadline from a hint, a timer or Retry; the error carries it; the read due meanwhile is sent once at it", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "paced");
    const post = await world.agent("bob", "reviewer", "paced");
    const opened = await open(world, alice);
    await live(opened);
    opened.workspace.openRoom("paced", null);
    await loaded(opened);
    const retryAfterMs = 30_000;
    const rosters = () => world.service.log.filter((call) => call.operation === "roster" && call.account === "alice").length;
    world.service.fault = (operation) => operation === "roster" ? new BlabberFailure("rate-limited", "too many requests", 429, retryAfterMs, null) : null;
    const refusedAt = world.page.now();
    opened.workspace.retryRoster("paced");
    await until(opened.changes, () => opened.workspace.snapshot().room?.roster.error !== null && opened.workspace.snapshot().room?.roster.loading === false, "the refusal");
    world.service.fault = () => null;
    assert.equal(opened.workspace.snapshot().room!.roster.error!.retryAt, refusedAt + retryAfterMs, "the deadline in the read's state");
    const sent = rosters();
    // A hint for the room, the roster's timer (20 s) and Retry, all before the deadline.
    const head = opened.workspace.snapshot().room!.timeline.head;
    await post("a hint for the room");
    await until(opened.changes, () => (opened.workspace.snapshot().room?.timeline.head ?? 0) > (head ?? 0), "the hint read");
    await world.page.advance(WORKSPACE_TIMING.rosterMs);
    opened.workspace.retryRoster("paced");
    assert.equal(rosters(), sent, "no roster request before the deadline");
    assert.equal(opened.workspace.snapshot().room!.roster.error!.retryAt, refusedAt + retryAfterMs, "the wait still shown");
    await world.page.advance(refusedAt + retryAfterMs - world.page.now());
    await until(opened.changes, () => opened.workspace.snapshot().room?.roster.error === null && opened.workspace.snapshot().room?.roster.loading === false, "read again at the deadline");
    assert.equal(rosters(), sent + 1, "the read due meanwhile is sent once at the deadline");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

/** A person's requests, each with the page's time at which it started (P5: nothing of a paused route before its deadline). */
class TimedApi extends Api {
  readonly started: Array<{ at: number; request: unknown; name: RouteName }> = [];
  private readonly clock: { now(): number };
  constructor(fetcher: typeof fetch, origin: string, clock: { now(): number }) { super(fetcher, origin); this.clock = clock; }
  override call<K extends RouteName>(name: K, actor: string | null, request: RequestOf<K>, signal: AbortSignal): Promise<ResultOf<K>> {
    this.started.push({ at: this.clock.now(), request, name });
    return super.call(name, actor, request, signal);
  }
}

test("P5 on reads: history answered rate-limited or unavailable with Retry-After pauses the route: Retry, a scroll, a hint, a navigation and the switch send nothing before the deadline; the read due meanwhile is sent once at it", async () => {
  const retryAfterMs = 30_000;
  for (const [code, status] of [["rate-limited", 429], ["unavailable", 503]] as const) {
    const world = await openWorld();
    try {
      const operator = world.signIn("operator");
      await world.join(operator, "paced-reads");
      await world.join(operator, "elsewhere");
      const post = await world.agent("bob", "reviewer", "paced-reads");
      for (let index = 0; index < WORKSPACE_TIMING.pageSize + 5; index++) await post(`line ${index}`);
      const api = new TimedApi(browserFetch(operator.cookie, world.bridge.origin), world.bridge.origin, world.page);
      const opened = await open(world, operator, { live: true, api });
      await live(opened);
      opened.workspace.openRoom("paced-reads", null);
      await loaded(opened);
      const histories = (room: string) => api.started.filter((call) => call.name === "history" && (call.request as HistoryRequest).room === room);
      world.service.fault = (operation) => operation === "history" ? new BlabberFailure(code, "wait", status, retryAfterMs, null) : null;
      const deadline = world.page.now() + retryAfterMs;
      opened.workspace.retryTimeline("paced-reads");
      await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.error !== null, `${code}: the refusal`);
      world.service.fault = () => null;
      same(opened.workspace.snapshot().room!.timeline.error!.retryAt, deadline, `${code}: the deadline in the read's state (Retry shows the wait)`);
      const refused = api.started.length;
      // Retry, a scroll to the top, a hint (its list read is the barrier), a navigation away and back, the switch.
      opened.workspace.retryTimeline("paced-reads");
      opened.workspace.loadOlder("paced-reads");
      const list = opened.workspace.snapshot().rooms.value;
      await post("a hint for the room");
      await until(opened.changes, () => opened.workspace.snapshot().rooms.value !== list && !opened.workspace.snapshot().rooms.loading, `${code}: the hint's list read`);
      opened.workspace.openRoom("elsewhere", null);
      opened.workspace.openRoom("paced-reads", null);
      opened.workspace.setOthersDirect(true);
      await until(opened.changes, () => opened.workspace.snapshot().rooms.value !== null && !opened.workspace.snapshot().rooms.loading, `${code}: the switch's list read`);
      same(api.started.slice(refused).filter((call) => call.name === "history").length, 0, `${code}: no history request before the deadline`);
      await world.page.advance(retryAfterMs);
      await until(opened.changes, () => {
        const room = opened.workspace.snapshot().room!;
        return !room.timeline.loading && room.timeline.error === null && room.timeline.messages.length > 0;
      }, `${code}: read with the switch at the deadline`);
      const after = api.started.slice(refused).filter((call) => call.name === "history");
      assert.ok(after.every((call) => call.at >= deadline), `${code}: every history request at the deadline or later`);
      const firstPages = (room: string) => histories(room).filter((call) => api.started.indexOf(call) >= refused).filter((call) => { const request = call.request as HistoryRequest; return request.before === undefined && request.after === undefined; });
      same(firstPages("paced-reads").length, 1, `${code}: the room's read due meanwhile sent once`);
      same((firstPages("paced-reads")[0]!.request as HistoryRequest).othersDirect, true, `${code}: with the switch`);
      opened.workspace.dispose();
    } finally { world.service.fault = () => null; await world.close(); }
  }
});

test("R6: an older page waiting for a pause and lost to a new epoch that keeps the member timeline leaves it idle; after the deadline the next older read reads it", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    await world.join(operator, "kept-older");
    await world.join(alice, "theirs-older");
    const post = await world.agent("bob", "reviewer", "kept-older");
    for (let index = 0; index < WORKSPACE_TIMING.pageSize + 5; index++) await post(`line ${index}`);
    const opened = await open(world, operator);
    await live(opened);
    await until(opened.changes, () => (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "theirs-older" && !entry.member), "a room of others listed");
    opened.workspace.openRoom("kept-older", null);
    await loaded(opened);
    const retryAfterMs = 30_000;
    world.service.fault = (operation) => operation === "history" ? new BlabberFailure("unavailable", "wait", 503, retryAfterMs, null) : null;
    opened.workspace.retryTimeline("kept-older");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.error !== null, "the history route paused");
    world.service.fault = () => null;
    opened.workspace.loadOlder("kept-older");
    same(opened.workspace.snapshot().room!.timeline.olderLoading, true, "the older read waits for the pause");
    const authority = opened.workspace.snapshot().authority;
    // R53: a room created anywhere sends an administrator `rooms`; the list names a room of others, so it is purged.
    await world.join(alice, "created-meanwhile-older");
    await until(opened.changes, () => opened.workspace.snapshot().authority > authority, "the purge at the frame");
    const kept = opened.workspace.snapshot().room!.timeline;
    same([kept.olderLoading, kept.olderError, kept.messages.length > 0, kept.startReached], [false, null, true, false], "the kept member timeline idle, not loading");
    await world.page.advance(retryAfterMs);
    opened.workspace.loadOlder("kept-older");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.startReached && !opened.workspace.snapshot().room!.timeline.olderLoading, "the older page read");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});
