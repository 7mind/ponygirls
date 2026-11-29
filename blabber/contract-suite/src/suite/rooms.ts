/**
 * The room list (`RoomEntry`): membership, exact counts of active and online participants, the time of the last
 * visible message, and the unread counts beside messages the caller may not see, up to their cap (rulings R2, R5, R12).
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import {
  agent, attachRequest, clockOf, entryOf, join, joined, never, newest, post, presenceOf, pullNow, requireEntry, rosterOf, say, type Scenario,
  signIn, unique,
} from "./world.ts";

/** Where `unread` and `unreadDirect` stop counting (the model's comment of `RoomEntry`). */
const UNREAD_CAP = 1_000;
/** Enough for two `createdAt` values to differ at millisecond precision. */
const CLOCK_STEP_MS = 1_000;

export function roomListCases(scenario: Scenario): void {
  scenario("the room list holds the rooms of which the account is a member, through an agent or the person, with exact counts, the same for a token and a browser", ["browsers"], async (world, room) => {
    const throughPerson = unique("room");
    const elsewhere = unique("room");
    await agent(world, "first", room, "worker");
    const person = await signIn(world, "first");
    await join(person, throughPerson, "");
    await agent(world, "second", elsewhere, "reviewer");
    const token = world.token("first");
    const ids = (await token.rooms(never)).rooms.map((entry) => entry.room.id);
    assert.ok(ids.includes(room) && ids.includes(throughPerson), ids.join(", "));
    assert.ok(!ids.includes(elsewhere), "not a room of which the account is not a member");
    const byAgent = await requireEntry(token, room);
    assert.deepEqual([byAgent.member, byAgent.joined, byAgent.readSeq, byAgent.unread, byAgent.unreadDirect, byAgent.people, byAgent.agents, byAgent.peopleOnline, byAgent.agentsOnline],
      [true, false, undefined, undefined, undefined, 0, 1, 0, 1], "attach counts as being seen");
    const byJoin = await requireEntry(token, throughPerson);
    assert.deepEqual([byJoin.member, byJoin.joined, byJoin.people, byJoin.agents, byJoin.peopleOnline, byJoin.readSeq], [true, true, 1, 0, 0, byJoin.room.lastSeq],
      "a person without a live tab is not online");
    for (const id of [room, throughPerson]) {
      assert.deepEqual((await requireEntry(person.client, id)).toJSON(), (await requireEntry(token, id)).toJSON(), "an account sees the same through either credential");
    }
    await agent(world, "second", room, "reviewer");
    await join(await signIn(world, "second"), room, "");
    const counted = await requireEntry(token, room);
    assert.deepEqual([counted.people, counted.agents, counted.peopleOnline, counted.agentsOnline], [1, 2, 0, 2]);
  });

  scenario("online counts follow the presence window: an agent not seen within it is away until it pulls again", ["clock"], async (world, room, profile) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    await clock.advance(profile.limits.presenceWindowMs + 1);
    const away = await requireEntry(alice.client, room);
    assert.deepEqual([away.agents, away.agentsOnline], [2, 0]);
    assert.equal(presenceOf(await rosterOf(alice.client, room), bob.handle), Presence.Away);
    await pullNow(bob, room, 0, 1, Activity.Idle);
    const back = await requireEntry(alice.client, room);
    assert.deepEqual([back.agents, back.agentsOnline], [2, 1]);
  });

  scenario("unread counts the Chat messages above the read mark that the account may see and the person did not post, its agents' included; unreadDirect those that name the person", ["browsers"], async (world, room) => {
    const person = await joined(world, "first", room);
    const mine = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    await post(bob, room, [], "to the room", undefined);
    await post(bob, room, [person.handle], "to the person", undefined);
    await post(bob, room, [carol.handle], "between other accounts", undefined);
    await post(mine, room, [bob.handle], "from the person's own agent to bob", undefined);
    await say(person, room, [], "by the person", undefined);
    await post(mine, room, [], "from the person's own agent to the room", undefined);
    await carol.client.attach(attachRequest(room, carol.key, "infra", Accept.Room, "a new topic"), never);
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.unread, entry.unreadDirect], [4, 1]);
    const head = (await newest(person.client, room, 1)).head;
    assert.equal((await person.client.readMark(new MarkReadRequest(room, head), never)).readSeq, head);
    const read = await requireEntry(person.client, room);
    assert.deepEqual([read.readSeq, read.unread, read.unreadDirect], [head, 0, 0]);
  });

  scenario("unread and unreadDirect stop counting at 1000", ["browsers"], async (world, room, profile) => {
    const limits = profile.limits;
    const senders = Math.ceil((UNREAD_CAP + 1) / limits.postsPerMinute);
    assert.ok(senders + 1 <= limits.participantsPerRoom, "the declared limits let enough senders into one room");
    const person = await joined(world, "first", room);
    let posted = 0;
    let last = 0;
    for (let sender = 0; sender < senders && posted <= UNREAD_CAP; sender++) {
      const party = await agent(world, "second", room, `sender-${sender}`);
      for (let index = 0; index < limits.postsPerMinute && posted <= UNREAD_CAP; index++, posted++) {
        last = (await post(party, room, [person.handle], `message ${posted}`, undefined)).seq;
      }
    }
    const capped = await requireEntry(person.client, room);
    assert.deepEqual([capped.unread, capped.unreadDirect], [UNREAD_CAP, UNREAD_CAP]);
    await person.client.readMark(new MarkReadRequest(room, last - 1), never);
    const counted = await requireEntry(person.client, room);
    assert.deepEqual([counted.unread, counted.unreadDirect], [1, 1]);
  });

  scenario("lastVisibleAt is when the newest message the account may see was posted; a later direct message between others leaves it", ["clock"], async (world, room) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const visible = await post(bob, room, [], "for everybody", undefined);
    assert.equal((await requireEntry(alice.client, room)).lastVisibleAt, visible.createdAt);
    await clock.advance(CLOCK_STEP_MS);
    const hidden = await post(bob, room, [carol.handle], "between other accounts", undefined);
    assert.notEqual(hidden.createdAt, visible.createdAt);
    const entry = await requireEntry(alice.client, room);
    assert.deepEqual([entry.lastVisibleAt, entry.room.lastSeq], [visible.createdAt, hidden.seq], "the head moved and nothing else");
    await clock.advance(CLOCK_STEP_MS);
    const direct = await post(bob, room, [alice.handle], "to alice", undefined);
    assert.equal((await entryOf(alice.client, room))?.lastVisibleAt, direct.createdAt);
  });
}
