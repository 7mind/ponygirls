/**
 * The live socket (`GET /api/v1/live`, the comment of `LiveFrame`; rulings R30 to R33; design, section 7.2) and a
 * person's presence by its sockets' reports (ruling R31; R22 for the absence sweep).
 *
 * Frames are hints: a case asserts what a client may rely on, never an order between rooms, how many hints a burst of
 * commits gives, or a frame on (re)connecting. It asserts: a hint for a room of the account carries the room's head and
 * nothing of what was committed; the last hint of a burst carries the head after it; heads of a room never go back; a
 * socket of an account that may not read a room gets nothing of it; `rooms` when the account's list changes; the close
 * codes with their causes; after a reconnect everything is learned over the ordinary routes. A pong is the barrier for a
 * ping's report (it is answered after the report is recorded); the end of a socket's report is observed after the
 * socket has settled, in a world that observes the service (`pulls`).
 *
 * Over `wire`, the route itself: the order of its refusals before a socket exists (the version, the caller, the origin,
 * the handshake), which the real server shows today. A person's socket needs a browser session (`browsers`).
 */
import assert from "node:assert/strict";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import type { LiveFrame } from "@ponygirls/blabber-api/blabber/api/LiveFrame.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { FAILURE_CODE, FAILURE_STATUS, type FailureCode, PROTOCOL_VERSION } from "../client.ts";
import { VERSION_HEADER } from "../http.ts";
import { LIVE_CLOSE, LIVE_KIND, LIVE_PATH, type LiveClient, type LiveEvent, pingText } from "../live.ts";
import { type LiveAnswer, requestLive, upgradeHeaders, websocketKey } from "../websocket.ts";
import {
  agent, assertTimestamp, clockOf, type ContractBrowser, type ContractWorld, find, forwards, join, MS_PER_DAY, never, type Person, type PersonAccount, post,
  requireEntry, rosterOf, type Scenario, unique, wireOf,
} from "./world.ts";

/** An origin that is not the service's. */
const FOREIGN_ORIGIN = "http://other.test";
/** A client time in epoch milliseconds, as a browser sends it. */
const CLIENT_TS = 1_764_183_600_000;

/** A browser signed in as `account`, and the tab that signed in. */
async function browserOf(world: ContractWorld, account: PersonAccount): Promise<{ browser: ContractBrowser; person: Person }> {
  const browser = world.browser();
  const client = await browser.signIn(account);
  const identity = await client.whoami(never);
  return { browser, person: { client, identity, handle: `${identity.userId}/human` } };
}

/** The frames up to and including the first that `wanted` accepts; fails at a close, or when nothing more comes. */
async function until(socket: LiveClient, wanted: (frame: LiveFrame) => boolean, what: string): Promise<LiveFrame[]> {
  const seen: LiveFrame[] = [];
  for (;;) {
    const event = await socket.next().catch((error: unknown) => assert.fail(`${what}: ${String(error)}; before it: ${seen.map((frame) => JSON.stringify(frame.toJSON())).join(", ")}`));
    if (event.kind === "closed") assert.fail(`${what}: the socket closed with ${event.code}`);
    seen.push(event.frame);
    if (wanted(event.frame)) return seen;
  }
}

/** Pings and waits for its pong, after which the ping's report is recorded. */
async function report(socket: LiveClient, room: string | undefined): Promise<LiveFrame> {
  const nonce = unique("tab");
  socket.ping(nonce, CLIENT_TS, room);
  const frames = await until(socket, (frame) => frame.kind === LIVE_KIND.pong && frame.nonce === nonce, `the pong of ${nonce}`);
  return frames[frames.length - 1]!;
}

/** Reads events until the socket closes; frames before the close are allowed (hints and pongs). */
async function closesWith(socket: LiveClient, code: number): Promise<void> {
  for (;;) {
    const event = await socket.next();
    if (event.kind === "closed") {
      assert.equal(event.code, code, `the socket closes with ${code}`);
      return;
    }
  }
}

function roomHints(frames: LiveFrame[], room: string): LiveFrame[] {
  return frames.filter((frame) => frame.kind === LIVE_KIND.room && frame.room === room);
}

function framesOf(events: LiveEvent[]): LiveFrame[] {
  return events.flatMap((event) => (event.kind === "frame" ? [event.frame] : []));
}

/** A hint names a room and its head and nothing else (frames are hints). */
function assertHint(frame: LiveFrame, room: string): void {
  assert.deepEqual([frame.kind, frame.room, frame.nonce, frame.clientTs, frame.serverTs], [LIVE_KIND.room, room, undefined, undefined, undefined], JSON.stringify(frame.toJSON()));
  assert.ok(Number.isInteger(frame.head), "a room hint gives the room's head");
}

/** The open socket answers a ping. */
async function assertOpen(socket: LiveClient): Promise<void> {
  await report(socket, undefined);
}

/** A participant's presence and last sight in the roster, and the people online in the room list, as `viewer` reads them. */
async function presenceIn(viewer: Person, room: string, handle: string): Promise<{ presence: Presence; lastSeenAt: string | undefined; online: number }> {
  const row = find(await rosterOf(viewer.client, room), handle);
  const entry = await requireEntry(viewer.client, room);
  return { presence: row.presence, lastSeenAt: row.lastSeenAt, online: entry.peopleOnline };
}

function upgrade(wire: { origin: string }, headers: Array<[string, string]>): Promise<LiveAnswer> {
  return requestLive(wire.origin, "GET", LIVE_PATH, headers, null);
}

function assertRefused(answer: LiveAnswer, code: FailureCode, what: string): void {
  assert.equal(answer.kind, "refused", `${what}: not switched`);
  if (answer.kind !== "refused") return;
  assert.equal(answer.status, FAILURE_STATUS[code], `${what}: ${answer.body}`);
  assert.deepEqual([answer.failure?.code, answer.failure?.reason], [code, undefined], `${what}: ${answer.body}`);
  assert.match(answer.body, /"reason":null/, `${what}: a refusal of the live route has no reason`);
}

async function switched(answer: LiveAnswer, what: string): Promise<LiveClient> {
  if (answer.kind === "refused") return assert.fail(`${what}: refused with ${answer.status} ${answer.body}`);
  return answer.socket.connection;
}

/** Invalid pings (each closes with 1007): not JSON, not a ping, a member missing, extra or twice, a member of a wrong value. */
function invalidPings(): string[] {
  const valid = pingText("n", 1, undefined);
  return [
    "{", "[]", "{\"kind\":\"ping\",\"nonce\":\"n\",\"clientTs\":1}", valid.replace("\"ping\"", "\"pong\""), pingText("", 1, undefined),
    pingText("n".repeat(65), 1, undefined), valid.replace("\"clientTs\":1", "\"clientTs\":null"), pingText("n", 1, "Not A Room"),
    valid.replace("\"serverTs\":null", "\"serverTs\":1"), valid.replace("\"head\":null", "\"head\":1"), valid.replace("}", ",\"extra\":1}"),
    valid.replace("\"clientTs\":1", "\"clientTs\":1e400"), valid.replace("\"head\":null", "\"head\":null,\"head\":null"),
  ];
}

export function liveCases(scenario: Scenario): void {
  // The route, before a socket exists.

  scenario("live: an upgrade with a bearer token is refused with forbidden and not switched, whatever its origin and handshake", ["live", "wire"], async (world) => {
    const wire = wireOf(world);
    const bearer: [string, string] = ["Authorization", `Bearer ${wire.token("first")}`];
    assertRefused(await upgrade(wire, [bearer, ["Origin", wire.origin], ...upgradeHeaders(websocketKey())]), FAILURE_CODE.forbidden, "a valid upgrade");
    assertRefused(await upgrade(wire, [bearer, ["Origin", FOREIGN_ORIGIN], ...upgradeHeaders(websocketKey())]), FAILURE_CODE.forbidden, "another origin");
    assertRefused(await upgrade(wire, [bearer]), FAILURE_CODE.forbidden, "no upgrade at all");
  });

  scenario("live: the version header is judged before the credential: another version, or the header twice, is version-mismatch", ["live", "wire"], async (world) => {
    const wire = wireOf(world);
    const request = (credential: Array<[string, string]>, versions: string[]): Promise<LiveAnswer> =>
      upgrade(wire, [...credential, ...versions.map((version): [string, string] => [VERSION_HEADER, version]), ["Origin", wire.origin], ...upgradeHeaders(websocketKey())]);
    for (const credential of [[["Authorization", `Bearer ${wire.token("second")}`]] as Array<[string, string]>, []]) {
      assertRefused(await request(credential, ["0.1.0"]), FAILURE_CODE.versionMismatch, "another version");
      assertRefused(await request(credential, [PROTOCOL_VERSION, PROTOCOL_VERSION]), FAILURE_CODE.versionMismatch, "the header twice");
    }
  });

  scenario("live: the route is GET only; POST /api/v1/live is not-found", ["live", "wire"], async (world) => {
    const wire = wireOf(world);
    const answer = await requestLive(wire.origin, "POST", LIVE_PATH, [["Authorization", `Bearer ${wire.token("first")}`]], null);
    assertRefused(answer, FAILURE_CODE.notFound, "POST");
  });

  scenario("live: an upgrade without a credential from another origin, without an Origin or with two is refused with forbidden", ["live", "wire"], async (world) => {
    const wire = wireOf(world);
    assertRefused(await upgrade(wire, [["Origin", FOREIGN_ORIGIN], ...upgradeHeaders(websocketKey())]), FAILURE_CODE.forbidden, "another origin");
    assertRefused(await upgrade(wire, upgradeHeaders(websocketKey())), FAILURE_CODE.forbidden, "no Origin");
    assertRefused(await upgrade(wire, [["Origin", wire.origin], ["Origin", wire.origin], ...upgradeHeaders(websocketKey())]), FAILURE_CODE.forbidden, "two Origins");
  });

  scenario("live: from the service's own origin, an upgrade without a valid credential is switched and closed with 4401", ["live", "wire", "browsers"], async (world) => {
    const wire = wireOf(world);
    const none = await switched(await upgrade(wire, [["Origin", wire.origin], ...upgradeHeaders(websocketKey())]), "no credential");
    await closesWith(none, LIVE_CLOSE.signedOut);
    const session = await wire.session("first");
    const unknown = session.cookie.replace(/=.*$/, `=${unique("no-such-session")}`);
    const stale = await switched(await upgrade(wire, [["Origin", wire.origin], ["Cookie", unknown], ...upgradeHeaders(websocketKey())]), "an unknown session");
    await closesWith(stale, LIVE_CLOSE.signedOut);
  });

  scenario("live: a browser session's request that is not a valid upgrade is invalid: no upgrade (R33), a malformed key, another WebSocket version", ["live", "wire", "browsers"], async (world) => {
    const wire = wireOf(world);
    const { cookie } = await wire.session("first");
    const browser: Array<[string, string]> = [["Origin", wire.origin], ["Cookie", cookie]];
    assertRefused(await upgrade(wire, browser), FAILURE_CODE.invalid, "no upgrade");
    const key = websocketKey();
    assertRefused(await upgrade(wire, [...browser, ...upgradeHeaders(key).map(([name, value]): [string, string] => [name, name === "Sec-WebSocket-Key" ? "not-a-key" : value])]),
      FAILURE_CODE.invalid, "a malformed key");
    assertRefused(await upgrade(wire, [...browser, ...upgradeHeaders(key).map(([name, value]): [string, string] => [name, name === "Sec-WebSocket-Version" ? "8" : value])]),
      FAILURE_CODE.invalid, "version 8");
  });

  scenario("live: a browser session's upgrade from the service's own origin needs no actor header; its socket answers a ping", ["live", "wire", "browsers"], async (world) => {
    const wire = wireOf(world);
    const { cookie } = await wire.session("second");
    const socket = await switched(await upgrade(wire, [["Origin", wire.origin], ["Cookie", cookie], ...upgradeHeaders(websocketKey())]), "a browser session");
    await assertOpen(socket);
    socket.close();
    await closesWith(socket, LIVE_CLOSE.peerClosed);
  });

  // The socket: frames and close codes.

  scenario("live: a ping is answered by a pong that echoes its nonce and client time exactly and adds the server's time", ["live", "browsers"], async (world) => {
    const { browser } = await browserOf(world, "first");
    const socket = await browser.live();
    for (const clientTs of [CLIENT_TS, 12.5, 1e-10]) {
      const nonce = unique("tab");
      socket.ping(nonce, clientTs, undefined);
      const pong = (await until(socket, (frame) => frame.kind === LIVE_KIND.pong, "a pong")).at(-1)!;
      assert.deepEqual([pong.nonce, pong.clientTs, pong.room, pong.head], [nonce, clientTs, undefined, undefined]);
      assert.ok(pong.serverTs !== undefined && Number.isFinite(pong.serverTs), "the server's time");
    }
  });

  scenario("live: a commit in a room of the account reaches its socket as a room hint with the room's head, carrying nothing of the message", ["live", "browsers"], async (world, room) => {
    const { browser, person } = await browserOf(world, "first");
    await join(person, room, "reading");
    const socket = await browser.live();
    const bob = await agent(world, "second", room, "reviewer");
    const posted = await post(bob, room, [person.handle], "a direct message to the person", undefined);
    const hint = (await until(socket, (frame) => frame.kind === LIVE_KIND.room && frame.room === room && frame.head === posted.seq, "the hint of the post")).at(-1)!;
    assertHint(hint, room);
  });

  scenario("live: hints of a burst may be coalesced; the last carries the head after it, and a room's heads never go back", ["live", "browsers"], async (world, room) => {
    const { browser, person } = await browserOf(world, "first");
    await join(person, room, "reading");
    const socket = await browser.live();
    const bob = await agent(world, "second", room, "reviewer");
    let last = 0;
    for (const body of ["one", "two", "three", "four"]) last = (await post(bob, room, [], body, undefined)).seq;
    const hints = roomHints(await until(socket, (frame) => frame.kind === LIVE_KIND.room && frame.room === room && frame.head === last, "the hint of the last post"), room);
    for (const hint of hints) assertHint(hint, room);
    const heads = hints.map((hint) => hint.head!);
    assert.deepEqual(heads, [...heads].sort((a, b) => a - b), "heads never go back");
    assert.ok(heads.every((head) => head <= last), "no head beyond the room's");
  });

  scenario("live: a socket of an account that may not read a room gets nothing of its commits", ["live", "browsers", "pulls"], async (world, room) => {
    const { browser } = await browserOf(world, "third");
    const socket = await browser.live();
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    await post(alice, room, [], "between others", undefined);
    await post(bob, room, [alice.handle], "direct, between others", undefined);
    await socket.settled();
    const frames = framesOf(socket.drain());
    assert.deepEqual(frames.filter((frame) => frame.room === room || frame.kind === LIVE_KIND.rooms), [], "no hint of the room and no change of the list");
  });

  scenario("live: joining a room changes the account's list: rooms is sent", ["live", "browsers"], async (world, room) => {
    const { browser, person } = await browserOf(world, "first");
    const socket = await browser.live();
    await assertOpen(socket);
    await join(person, room, "new here");
    await until(socket, (frame) => frame.kind === LIVE_KIND.rooms, "rooms after the join");
  });

  scenario("live: leaving, being removed and the room's archive keep the account a member, and its hints go on (R32)", ["live", "browsers"], async (world, room) => {
    const { browser, person } = await browserOf(world, "first");
    await join(person, room, "reading");
    const socket = await browser.live();
    const bob = await agent(world, "second", room, "reviewer");
    await person.client.leave(new LeaveRequest(room), never);
    const afterLeave = await post(bob, room, [], "after the person left", undefined);
    await until(socket, (frame) => frame.kind === LIVE_KIND.room && frame.room === room && frame.head === afterLeave.seq, "a hint after leaving");
    await join(person, room, "back");
    const administrator = await browserOf(world, "administrator");
    await administrator.person.client.detach(new DetachRequest(room, undefined, person.handle), never);
    const afterRemoval = await post(bob, room, [], "after the person was removed", undefined);
    await until(socket, (frame) => frame.kind === LIVE_KIND.room && frame.room === room && frame.head === afterRemoval.seq, "a hint after the removal");
    const archived = await administrator.person.client.archive(new ArchiveRequest(room, true), never);
    await until(socket, (frame) => frame.kind === LIVE_KIND.room && frame.room === room && frame.head === archived.room.lastSeq, "a hint of the archive");
  });

  scenario("live: no frame is the only carrier of a fact: after a reconnect, history and rooms give what was committed while no socket was open", ["live", "browsers"], async (world, room) => {
    const { browser, person } = await browserOf(world, "first");
    const joined = await join(person, room, "reading");
    const first = await browser.live();
    await assertOpen(first);
    first.close();
    await closesWith(first, LIVE_CLOSE.peerClosed);
    const bob = await agent(world, "second", room, "reviewer");
    const missed = await post(bob, room, [], "while the tab was offline", undefined);
    const second = await browser.live();
    await assertOpen(second);
    const caughtUp = await forwards(person.client, room, joined.readSeq, 20);
    assert.deepEqual([caughtUp.messages.map((message) => message.seq), caughtUp.next, caughtUp.head], [[missed.seq], missed.seq, missed.seq]);
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.room.lastSeq, entry.lastVisibleAt, entry.unread], [missed.seq, missed.createdAt, 1]);
  });

  scenario("live: the client's close is answered with 1000", ["live", "browsers"], async (world) => {
    const { browser } = await browserOf(world, "second");
    const socket = await browser.live();
    await assertOpen(socket);
    socket.close();
    await closesWith(socket, LIVE_CLOSE.peerClosed);
  });

  scenario("live: anything but a valid ping closes the socket: 1003 a frame that is not text, 1009 a fragment or a lone continuation, 1007 an invalid ping", ["live", "browsers"], async (world) => {
    const { browser } = await browserOf(world, "first");
    const closing = async (send: (socket: LiveClient) => void, code: number, what: string): Promise<void> => {
      const socket = await browser.live();
      send(socket);
      await closesWith(socket, code).catch((error: unknown) => assert.fail(`${what}: ${String(error)}`));
    };
    await closing((socket) => socket.sendBinary(), LIVE_CLOSE.unsupported, "a binary frame");
    await closing((socket) => socket.sendText("{", false), LIVE_CLOSE.fragmented, "a fragment");
    await closing((socket) => socket.sendContinuation(), LIVE_CLOSE.fragmented, "a continuation");
    for (const text of invalidPings()) await closing((socket) => socket.sendText(text, true), LIVE_CLOSE.invalid, text);
  });

  scenario("live: the end of a session closes its sockets with 4401 at once: another sign-in in the browser", ["live", "browsers"], async (world) => {
    const { browser } = await browserOf(world, "first");
    const socket = await browser.live();
    await assertOpen(socket);
    await browser.signIn("second");
    await closesWith(socket, LIVE_CLOSE.signedOut);
  });

  scenario("live: a socket beyond the session's or the account's limit is closed with 1013; a closed socket frees its place", ["live", "browsers"], async (world, _room, profile) => {
    const { socketsPerSession, socketsPerAccount } = profile.limits.live;
    const { browser } = await browserOf(world, "third");
    const open: LiveClient[] = [];
    for (let i = 0; i < socketsPerSession; i++) {
      const socket = await browser.live();
      await assertOpen(socket);
      open.push(socket);
    }
    await closesWith(await browser.live(), LIVE_CLOSE.tryLater);
    open[0]!.close();
    await closesWith(open[0]!, LIVE_CLOSE.peerClosed);
    const again = await browser.live();
    await assertOpen(again);
    open[0] = again;
    while (open.length < socketsPerAccount) {
      const other = (await browserOf(world, "third")).browser;
      for (let i = 0; i < socketsPerSession && open.length < socketsPerAccount; i++) {
        const socket = await other.live();
        await assertOpen(socket);
        open.push(socket);
      }
    }
    await closesWith(await (await browserOf(world, "third")).browser.live(), LIVE_CLOSE.tryLater);
    for (const socket of open) await assertOpen(socket);
  });

  scenario("live: the server pings every heartbeat; a socket that did not answer the previous ping is closed with 1001 at the next, not before", ["live", "browsers", "clock", "pulls"], async (world, room, profile) => {
    const clock = clockOf(world);
    const heartbeatMs = profile.limits.live.heartbeatMs;
    const answering = await (await browserOf(world, "second")).browser.live();
    const { browser, person } = await browserOf(world, "first");
    await join(person, room, "reading");
    const silent = await browser.live();
    silent.answerHeartbeats(false);
    await report(silent, room);
    await clock.advance(heartbeatMs);
    await Promise.all([answering.settled(), silent.settled()]);
    assert.deepEqual([answering.heartbeats, silent.heartbeats], [1, 1], "one control ping each");
    await clock.advance(heartbeatMs - 1);
    await silent.settled();
    assert.deepEqual(silent.drain().filter((event) => event.kind === "closed"), [], "not closed before the next heartbeat");
    await clock.advance(1);
    await closesWith(silent, LIVE_CLOSE.heartbeatMissed);
    await Promise.all([answering.settled(), silent.settled()]);
    assert.equal(answering.heartbeats, 2);
    await assertOpen(answering);
    assert.equal((await presenceIn(person, room, person.handle)).presence, Presence.Away, "the end of the socket ended its report");
  });

  // A person's presence (ruling R31).

  scenario("live: a ping naming the room makes the person Online in the roster, the room list and the outlook; one naming none makes it Away there at once, keeping the last sight",
    ["live", "browsers"], async (world, room) => {
      const { browser, person } = await browserOf(world, "first");
      await join(person, room, "reading");
      const bob = await agent(world, "second", room, "reviewer");
      const socket = await browser.live();
      const outlook = async (body: string): Promise<Outlook | undefined> => (await post(bob, room, [person.handle], body, undefined)).recipients[0]?.outlook;
      assert.deepEqual(await presenceIn(person, room, person.handle), { presence: Presence.Away, lastSeenAt: undefined, online: 0 }, "joined, never reported");
      await report(socket, room);
      const shown = await presenceIn(person, room, person.handle);
      assert.deepEqual([shown.presence, shown.online], [Presence.Online, 1]);
      assertTimestamp(shown.lastSeenAt);
      assert.equal(find(await rosterOf(bob.client, room), person.handle).presence, Presence.Online, "every member sees it");
      assert.equal(await outlook("are you reading?"), Outlook.Present);
      await report(socket, undefined);
      const hidden = await presenceIn(person, room, person.handle);
      assert.deepEqual([hidden.presence, hidden.online, hidden.lastSeenAt], [Presence.Away, 0, shown.lastSeenAt], "Away at once; the last sight is kept");
      assert.equal(await outlook("still there?"), Outlook.Away);
    });

  scenario("live: a ping naming another room moves the report: Away in the first room, Online in the second", ["live", "browsers"], async (world, room) => {
    const other = unique("room");
    const { browser, person } = await browserOf(world, "first");
    await join(person, room, "reading");
    await join(person, other, "reading too");
    const socket = await browser.live();
    await report(socket, room);
    assert.deepEqual([(await presenceIn(person, room, person.handle)).presence, (await presenceIn(person, other, person.handle)).presence], [Presence.Online, Presence.Away]);
    await report(socket, other);
    assert.deepEqual([(await presenceIn(person, room, person.handle)).presence, (await presenceIn(person, other, person.handle)).presence], [Presence.Away, Presence.Online]);
  });

  scenario("live: another socket's report keeps the person Online; it is Away when the last report of the room ends", ["live", "browsers"], async (world, room) => {
    const first = await browserOf(world, "first");
    await join(first.person, room, "reading");
    const second = await browserOf(world, "first");
    const one = await first.browser.live();
    const two = await second.browser.live();
    const three = await second.browser.live();
    await report(one, room);
    await report(two, room);
    await report(three, room);
    await report(one, undefined);
    assert.equal((await presenceIn(first.person, room, first.person.handle)).presence, Presence.Online, "two reports stand");
    await report(two, unique("room"));
    assert.equal((await presenceIn(first.person, room, first.person.handle)).presence, Presence.Online, "one report stands");
    await report(three, undefined);
    assert.equal((await presenceIn(first.person, room, first.person.handle)).presence, Presence.Away, "the last report ended");
  });

  scenario("live: the end of a socket ends its report, however it ends: the client's close, an invalid frame, a fragment, a frame that is not text, the end of the session",
    ["live", "browsers", "pulls"], async (world, room) => {
      const viewer = await browserOf(world, "first");
      await join(viewer.person, room, "reading");
      const ending = async (what: string, end: (socket: LiveClient, browser: ContractBrowser) => Promise<void>, code: number): Promise<void> => {
        const { browser } = await browserOf(world, "first");
        const socket = await browser.live();
        await report(socket, room);
        assert.equal((await presenceIn(viewer.person, room, viewer.person.handle)).presence, Presence.Online, `${what}: the report stands`);
        await end(socket, browser);
        await closesWith(socket, code);
        await socket.settled();
        assert.equal((await presenceIn(viewer.person, room, viewer.person.handle)).presence, Presence.Away, `${what}: the report ended`);
      };
      await ending("the client's close", async (socket) => socket.close(), LIVE_CLOSE.peerClosed);
      await ending("an invalid ping", async (socket) => socket.sendText("{", true), LIVE_CLOSE.invalid);
      await ending("a fragment", async (socket) => socket.sendText("{", false), LIVE_CLOSE.fragmented);
      await ending("a binary frame", async (socket) => socket.sendBinary(), LIVE_CLOSE.unsupported);
      await ending("the end of the session", async (_socket, browser) => { await browser.signIn("second"); }, LIVE_CLOSE.signedOut);
    });

  scenario("live: pings that keep naming the room keep the person Online beyond the presence window", ["live", "browsers", "clock", "pulls"], async (world, room, profile) => {
    const clock = clockOf(world);
    const { browser, person } = await browserOf(world, "first");
    await join(person, room, "reading");
    const socket = await browser.live();
    // Below the presence window and the heartbeat, as a browser's ping interval is.
    const stepMs = Math.min(profile.limits.presenceWindowMs / 4, profile.limits.live.heartbeatMs / 2);
    await report(socket, room);
    for (let elapsed = 0; elapsed <= 3 * profile.limits.presenceWindowMs; elapsed += stepMs) {
      await clock.advance(stepMs);
      await socket.settled();
      assert.equal((await presenceIn(person, room, person.handle)).presence, Presence.Online, `after ${elapsed + stepMs} ms`);
      await report(socket, room);
    }
  });

  scenario("live: the absence sweep measures a person from its last sight, which the end of its report keeps (R22)", ["live", "browsers", "clock", "pulls"], async (world, room, profile) => {
    const clock = clockOf(world);
    const { browser, person } = await browserOf(world, "first");
    const joined = await join(person, room, "reading");
    const retentionMs = joined.room.retentionDays * MS_PER_DAY;
    const beforeSight = retentionMs / 3;
    await clock.advance(beforeSight);
    const socket = await browser.live();
    await report(socket, room);
    socket.close();
    await closesWith(socket, LIVE_CLOSE.peerClosed);
    await socket.settled();
    await clock.advance(retentionMs - beforeSight + profile.limits.sweepIntervalMs);
    assert.equal((await presenceIn(person, room, person.handle)).presence, Presence.Away, "a retention after the join, but not after the sight");
    await clock.advance(beforeSight);
    assert.equal(find(await rosterOf(person.client, room), person.handle).presence, Presence.Left, "a retention and a sweep after the last sight");
  });
}
