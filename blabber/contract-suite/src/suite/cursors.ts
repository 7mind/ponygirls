/**
 * The two cursor rules of section 7.3 of the design, as the comments of `PullRequest` and `HistoryRequest` state
 * them: an invisible gap, a truncated answer, an exactly full page, a cursor beyond the head, the wake and the
 * deadline of a waiting pull, and the end of a wait by a detach.
 */
import assert from "node:assert/strict";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { FAILURE_CODE } from "../client.ts";
import {
  agent, clockOf, find, forwards, never, newest, post, presenceOf, pullNow, pullsOf, pullWaiting, reattach, refusedWith, rosterOf,
  type Scenario, seqs, signIn,
} from "./world.ts";

/** A wait that the case ends by moving the clock. */
const SHORT_WAIT_MS = 1_000;
/** When, during a long wait, the case commits a message the waiting session may not see: this part of the wait. */
const WAKE_AFTER_PART = 2;

function later(iso: string | undefined, ms: number): string {
  assert.ok(iso !== undefined);
  return new Date(Date.parse(iso) + ms).toISOString();
}

export function pullCursorCases(scenario: Scenario): void {
  scenario("pull acknowledges min(after, head), never backwards; a cursor beyond the head delivers nothing and next, the head, is below it", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const acked = async (): Promise<number | undefined> => find(await rosterOf(alice.client, room), bob.handle).ackedSeq;
    const one = await post(alice, room, [], "one", undefined);
    const two = await post(alice, room, [], "two", undefined);
    const three = await post(alice, room, [], "three", undefined);
    assert.deepEqual(seqs((await pullNow(bob, room, two.seq, 20, Activity.Idle)).messages), [three.seq]);
    assert.equal(await acked(), two.seq);
    const again = await pullNow(bob, room, one.seq, 20, Activity.Idle);
    assert.deepEqual(seqs(again.messages), [two.seq, three.seq], "a smaller cursor reads again what lies above it");
    assert.equal(await acked(), two.seq, "and does not move the acknowledgement backwards");
    const beyond = await pullNow(bob, room, three.seq + 100, 20, Activity.Idle);
    assert.deepEqual([beyond.messages, beyond.omitted, beyond.next], [[], 0, three.seq]);
    assert.equal(await acked(), three.seq, "the acknowledgement stops at the head");
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    assert.equal((await reattach(bob, room, "reviewer")).cursor, three.seq);
  });

  scenario("with nothing deliverable above the cursor the answer is empty, and next is the head that passes what the caller may not see", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    await post(alice, room, [bob.handle], "first to bob", undefined);
    const last = await post(alice, room, [bob.handle], "second to bob", undefined);
    const pulled = await pullNow(carol, room, carol.attached.cursor, 20, Activity.Idle);
    assert.deepEqual([pulled.messages, pulled.omitted, pulled.next], [[], 0, last.seq]);
  });

  scenario("a truncated pull holds the newest deliverable messages; omitted counts only deliverable ones, and next is the head", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    await post(alice, room, [], "room 1", undefined);
    await post(alice, room, [carol.handle], "hidden 1", undefined);
    await post(alice, room, [], "room 2", undefined);
    const room3 = await post(alice, room, [], "room 3", undefined);
    await post(alice, room, [carol.handle], "hidden 2", undefined);
    const room4 = await post(alice, room, [bob.handle], "direct to bob", undefined);
    await post(alice, room, [carol.handle], "hidden 3", undefined);
    const room5 = await post(alice, room, [], "room 5", undefined);
    const last = await post(alice, room, [carol.handle], "hidden 4", undefined);
    const pulled = await pullNow(bob, room, bob.attached.cursor, 3, Activity.Idle);
    assert.deepEqual([seqs(pulled.messages), pulled.omitted, pulled.next], [[room3.seq, room4.seq, room5.seq], 2, last.seq]);
    assert.deepEqual((await pullNow(bob, room, pulled.next, 3, Activity.Idle)).messages, [], "the messages left out are passed, not queued");
  });

  scenario("a waiting pull is not ended by a commit it may not see, and returns at the first one it may", ["pulls"], async (world, room, profile) => {
    const pulls = pullsOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const waiting = pullWaiting(bob, room, bob.attached.cursor, profile.limits.pullMaxWaitMs, Activity.Idle, never);
    await pulls.armed(1);
    await post(alice, room, [carol.handle], "not for bob", undefined);
    assert.equal(pulls.waiting(), 1, "the pull still waits");
    const visible = await post(alice, room, [], "for everybody", undefined);
    assert.equal(pulls.waiting(), 0);
    const pulled = await waiting;
    assert.deepEqual([seqs(pulled.messages), pulled.omitted, pulled.next], [[visible.seq], 0, visible.seq]);
  });

  scenario("at its deadline a waiting pull is read once more: empty, with next at the head that passed a commit it may not see", ["clock", "pulls"], async (world, room) => {
    const pulls = pullsOf(world);
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const waiting = pullWaiting(bob, room, bob.attached.cursor, SHORT_WAIT_MS, Activity.Idle, never);
    await pulls.armed(1);
    const hidden = await post(alice, room, [carol.handle], "not for bob", undefined);
    await clock.advance(SHORT_WAIT_MS - 1);
    assert.equal(pulls.waiting(), 1, "the pull waits until its deadline");
    await clock.advance(1);
    assert.equal(pulls.waiting(), 0, "and answers at it");
    const pulled = await waiting;
    assert.deepEqual([pulled.messages, pulled.omitted, pulled.next], [[], 0, hidden.seq]);
  });

  scenario("a waiting pull with a cursor beyond the head acknowledges the head its answer reports", ["clock", "pulls"], async (world, room) => {
    const pulls = pullsOf(world);
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const start = alice.attached.room.lastSeq;
    const waiting = pullWaiting(bob, room, start + 100, SHORT_WAIT_MS, Activity.Idle, never);
    await pulls.armed(1);
    const committed = await post(alice, room, [], "below bob's cursor", undefined);
    assert.equal(pulls.waiting(), 1, "a message at or below the cursor is not delivered");
    await clock.advance(SHORT_WAIT_MS);
    const pulled = await waiting;
    assert.deepEqual([pulled.messages, pulled.next], [[], committed.seq]);
    assert.equal(find(await rosterOf(alice.client, room), bob.handle).ackedSeq, pulled.next, "the acknowledgement of the state that produced the answer");
  });

  scenario("every wake and the deadline of a waiting pull record the session as seen", ["clock", "pulls"], async (world, room, profile) => {
    const pulls = pullsOf(world);
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const seenAt = bob.attached.participant.lastSeenAt;
    const waiting = pullWaiting(bob, room, bob.attached.cursor, profile.limits.pullMaxWaitMs, Activity.Busy, never);
    const wakeAfterMs = Math.floor(profile.limits.pullMaxWaitMs / WAKE_AFTER_PART);
    await pulls.armed(1);
    await clock.advance(wakeAfterMs);
    await post(alice, room, [carol.handle], "wakes bob's pull without being for it", undefined);
    assert.equal(pulls.waiting(), 1);
    assert.equal(find(await rosterOf(alice.client, room), bob.handle).lastSeenAt, later(seenAt, wakeAfterMs));
    await clock.advance(profile.limits.pullMaxWaitMs - wakeAfterMs);
    assert.deepEqual((await waiting).messages, []);
    const row = find(await rosterOf(alice.client, room), bob.handle);
    assert.deepEqual([row.lastSeenAt, row.activity], [later(seenAt, profile.limits.pullMaxWaitMs), Activity.Busy]);
    await clock.advance(profile.limits.presenceWindowMs);
    assert.equal(presenceOf(await rosterOf(alice.client, room), bob.handle), Presence.Online, "seen at the deadline");
    await clock.advance(1);
    assert.equal(presenceOf(await rosterOf(alice.client, room), bob.handle), Presence.Away);
  });

  scenario("a session detached while its pull waits gets forbidden; the other waiting pulls of the room keep waiting", ["pulls"], async (world, room, profile) => {
    const pulls = pullsOf(world);
    await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const waiting = pullWaiting(bob, room, bob.attached.cursor, profile.limits.pullMaxWaitMs, Activity.Idle, never);
    const other = new AbortController();
    const carolWaiting = pullWaiting(carol, room, carol.attached.cursor, profile.limits.pullMaxWaitMs, Activity.Idle, other.signal).catch((error: unknown) => error);
    await pulls.armed(2);
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    assert.equal(pulls.waiting(), 1, "the detach ended bob's wait and only bob's");
    await refusedWith(FAILURE_CODE.forbidden, waiting);
    other.abort();
    await carolWaiting;
  });
}

export function historyCursorCases(scenario: Scenario): void {
  scenario("history after a cursor pages forwards: the oldest limit visible messages with next at the last one, then the rest with next at the head", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const start = alice.attached.cursor;
    const v1 = await post(alice, room, [], "visible 1", undefined);
    await post(bob, room, [carol.handle], "hidden 1", undefined);
    const v2 = await post(bob, room, [], "visible 2", undefined);
    const v3 = await post(bob, room, [alice.handle], "visible 3, direct to alice", undefined);
    await post(bob, room, [carol.handle], "hidden 2", undefined);
    await post(bob, room, [carol.handle], "hidden 3", undefined);
    const v4 = await post(alice, room, [], "visible 4", undefined);
    const v5 = await post(bob, room, [], "visible 5", undefined);
    const last = await post(bob, room, [carol.handle], "hidden 4", undefined);
    const page1 = await forwards(alice.client, room, start, 2);
    assert.deepEqual([seqs(page1.messages), page1.next, page1.head], [[v1.seq, v2.seq], v2.seq, last.seq]);
    const page2 = await forwards(alice.client, room, page1.next, 2);
    assert.deepEqual([seqs(page2.messages), page2.next, page2.head], [[v3.seq, v4.seq], v4.seq, last.seq], "nothing visible is skipped");
    const page3 = await forwards(alice.client, room, page2.next, 2);
    assert.deepEqual([seqs(page3.messages), page3.next, page3.head], [[v5.seq], last.seq, last.seq], "the last page passes the hidden messages: caught up");
    const page4 = await forwards(alice.client, room, page3.next, 2);
    assert.deepEqual([page4.messages, page4.next, page4.head], [[], last.seq, last.seq]);
  });

  scenario("history after a cursor with exactly limit visible messages followed only by hidden ones returns them with next at the head", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const start = alice.attached.cursor;
    const visible = [];
    for (let index = 0; index < 3; index++) visible.push((await post(bob, room, [], `visible ${index}`, undefined)).seq);
    await post(bob, room, [carol.handle], "hidden 1", undefined);
    const last = await post(bob, room, [carol.handle], "hidden 2", undefined);
    const page = await forwards(alice.client, room, start, 3);
    assert.deepEqual([seqs(page.messages), page.next, page.head], [visible, last.seq, last.seq]);
  });

  scenario("history after a cursor with only invisible messages above it is empty with next at the head; beyond the head it is empty and next is below the cursor", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const seen = await post(alice, room, [], "seen", undefined);
    const hidden = await post(bob, room, [carol.handle], "hidden", undefined);
    const gap = await forwards(alice.client, room, seen.seq, 10);
    assert.deepEqual([gap.messages, gap.next, gap.head], [[], hidden.seq, hidden.seq]);
    const beyond = await forwards(alice.client, room, hidden.seq + 50, 10);
    assert.deepEqual([beyond.messages, beyond.next, beyond.head], [[], hidden.seq, hidden.seq]);
  });

  scenario("history takes at most one of before and after", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const one = await post(alice, room, [], "one", undefined);
    await post(alice, room, [], "two", undefined);
    await refusedWith(FAILURE_CODE.invalid, alice.client.history(new HistoryRequest(room, one.seq + 1, one.seq - 1, 10, false), never));
  });

  scenario("an account whose participants have all left stays a member: it reads the history, also what was posted later, and keeps the room in its list", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const person = await signIn(world, "second");
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    const later = await post(alice, room, [], "posted after bob left", undefined);
    assert.deepEqual(seqs((await newest(bob.client, room, 10)).messages), [later.seq]);
    assert.deepEqual(seqs((await newest(person.client, room, 10)).messages), [later.seq], "for every credential of the account");
    const entry = (await bob.client.rooms(never)).rooms.find((candidate) => candidate.room.id === room);
    assert.equal(entry?.member, true);
  });
}
