/**
 * Retention and the absence sweep on a controlled clock (`blabber/README.md`, "Retention" and "Known limits"; design,
 * sections 5.6 and 7.6; ruling R22: absence counts from the later of the last sight and the participant's latest
 * attach or join, one made while it was already active included). Cases only assert what holds whatever the phase of the sweep: nothing goes while it is not
 * older than the retention, and it is gone once a sweep interval has passed after that. No case lets a participant's
 * record expire before a message it sent (a known limit, ruling set 2).
 */
import assert from "node:assert/strict";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { FAILURE_CODE } from "../client.ts";
import {
  type Agent, agent, clockOf, type ContractClock, entryOf, join, joined, MS_PER_DAY, never, newest, post, presenceOf, pullNow, refusedWith, requireEntry,
  rosterOf, type Scenario, seqs, signIn, unique,
} from "./world.ts";

/** How many steps a retention period is crossed in, each followed by a pull of the sessions kept seen. */
const STEPS = 3;

/** Moves the clock forward by `ms` in steps short enough that the sessions in `seen` stay present for the absence sweep. */
async function passKeeping(clock: ContractClock, room: string, ms: number, seen: readonly Agent[]): Promise<void> {
  for (let step = 0; step < STEPS; step++) {
    await clock.advance(ms / STEPS);
    for (const party of seen) await pullNow(party, room, 0, 1, Activity.Idle);
  }
}

export function retentionCases(scenario: Scenario): void {
  scenario("a message is kept while it is not older than its room's retention and deleted at the next sweep after; the room keeps its head", ["clock"], async (world, room, profile) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const retentionMs = alice.attached.room.retentionDays * MS_PER_DAY;
    const old = await post(alice, room, [], "old", undefined);
    await passKeeping(clock, room, retentionMs - MS_PER_DAY, [alice, bob]);
    const young = await post(bob, room, [], "young", undefined);
    await passKeeping(clock, room, MS_PER_DAY, [alice, bob]);
    assert.deepEqual(seqs((await newest(alice.client, room, 10)).messages), [old.seq, young.seq], "not older than the retention yet");
    await passKeeping(clock, room, profile.limits.sweepIntervalMs, [alice, bob]);
    const kept = await newest(alice.client, room, 10);
    assert.deepEqual([seqs(kept.messages), kept.head], [[young.seq], young.seq]);
    assert.equal((await post(alice, room, [], "after the sweep", undefined)).seq, young.seq + 1);
  });

  scenario("a request id is replayed only while its message exists", ["clock"], async (world, room, profile) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const retentionMs = alice.attached.room.retentionDays * MS_PER_DAY;
    const requestId = unique("request");
    const original = await alice.client.post(new PostRequest(room, alice.key, [], "once", undefined, requestId), never);
    await passKeeping(clock, room, retentionMs + profile.limits.sweepIntervalMs, [alice]);
    const again = await alice.client.post(new PostRequest(room, alice.key, [], "once", undefined, requestId), never);
    assert.deepEqual([again.replayed, again.seq], [false, original.seq + 1]);
  });

  scenario("a participant that left is deleted after the retention; an account whose participants are all gone is no member any more", ["clock"], async (world, room, profile) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const retentionMs = alice.attached.room.retentionDays * MS_PER_DAY;
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    await passKeeping(clock, room, retentionMs, [alice]);
    assert.equal(presenceOf(await rosterOf(alice.client, room), bob.handle), Presence.Left, "kept while it left no longer than the retention ago");
    assert.equal((await entryOf(bob.client, room))?.member, true);
    await passKeeping(clock, room, profile.limits.sweepIntervalMs, [alice]);
    assert.deepEqual((await rosterOf(alice.client, room)).map((participant) => participant.handle), [alice.handle]);
    assert.equal(await entryOf(bob.client, room), undefined);
    await refusedWith(FAILURE_CODE.notFound, newest(bob.client, room, 10));
    await refusedWith(FAILURE_CODE.notFound, bob.client.roster(new RosterRequest(room), never));
  });

  scenario("a person never seen is marked as left one retention after it joined; one that left and joined again is measured from its return", ["clock", "browsers"], async (world, room, profile) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const retentionMs = alice.attached.room.retentionDays * MS_PER_DAY;
    const returnMs = 10 * MS_PER_DAY;
    assert.ok(retentionMs > returnMs + profile.limits.sweepIntervalMs, "the case needs a retention longer than ten days and a sweep interval");
    const once = await joined(world, "second", room);
    const back = await joined(world, "third", room);
    const presences = async (): Promise<Presence[]> => {
      const roster = await rosterOf(alice.client, room);
      return [presenceOf(roster, once.handle), presenceOf(roster, back.handle)];
    };
    await passKeeping(clock, room, MS_PER_DAY, [alice]);
    await back.client.leave(new LeaveRequest(room), never);
    await passKeeping(clock, room, returnMs - MS_PER_DAY, [alice]);
    await join(back, room, "back again");
    await passKeeping(clock, room, retentionMs - returnMs, [alice]);
    assert.deepEqual(await presences(), [Presence.Away, Presence.Away], "not absent for longer than the retention yet");
    await passKeeping(clock, room, profile.limits.sweepIntervalMs, [alice]);
    assert.deepEqual(await presences(), [Presence.Left, Presence.Away], "the person that came back is measured from its return");
    await passKeeping(clock, room, returnMs - profile.limits.sweepIntervalMs, [alice]);
    assert.deepEqual(await presences(), [Presence.Left, Presence.Away]);
    await passKeeping(clock, room, profile.limits.sweepIntervalMs, [alice]);
    assert.deepEqual(await presences(), [Presence.Left, Presence.Left]);
  });

  scenario("a person who joins again while joined is measured from that join: kept past one retention after the first join, swept one retention after the second", ["clock", "browsers"], async (world, room, profile) => {
    const clock = clockOf(world);
    const person = await signIn(world, "first");
    const first = await join(person, room, "first visit");
    // The absence period is the room's retention; the sweep runs every sweepIntervalMs of the declared limits.
    const retentionMs = first.room.retentionDays * MS_PER_DAY;
    const intervalMs = profile.limits.sweepIntervalMs;
    assert.ok(retentionMs > 2 * intervalMs, "the case needs a retention longer than two sweep intervals");
    const joinedNow = async (): Promise<boolean> => (await requireEntry(person.client, room)).joined;
    await passKeeping(clock, room, retentionMs - intervalMs, []);
    const again = await join(person, room, "second visit");
    assert.equal(again.participant.presence, Presence.Away, "joined, never seen");
    await passKeeping(clock, room, 2 * intervalMs, []);
    assert.equal(await joinedNow(), true, "a sweep ran after one retention from the first join, and the second join keeps the person");
    await passKeeping(clock, room, retentionMs - 2 * intervalMs, []);
    assert.equal(await joinedNow(), true, "not absent for longer than the retention since the second join");
    await passKeeping(clock, room, intervalMs, []);
    assert.equal(await joinedNow(), false, "swept one retention after the second join");
    assert.equal(presenceOf(await rosterOf(person.client, room), person.handle), Presence.Left);
  });

  scenario("an agent session not seen for longer than its room's retention is marked as left by the sweep", ["clock"], async (world, room, profile) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const retentionMs = alice.attached.room.retentionDays * MS_PER_DAY;
    await passKeeping(clock, room, retentionMs, [alice]);
    assert.equal(presenceOf(await rosterOf(alice.client, room), bob.handle), Presence.Away, "away, not yet left");
    await passKeeping(clock, room, profile.limits.sweepIntervalMs, [alice]);
    const roster = await rosterOf(alice.client, room);
    assert.deepEqual([presenceOf(roster, bob.handle), presenceOf(roster, alice.handle)], [Presence.Left, Presence.Online]);
    await refusedWith(FAILURE_CODE.forbidden, pullNow(bob, room, 0, 1, Activity.Idle));
  });
}
