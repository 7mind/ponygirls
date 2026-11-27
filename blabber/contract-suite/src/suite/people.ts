/**
 * People in rooms (design, section 5): join, leave, say, the read mark, topics as System messages, two browsers of
 * one person, and removal by handle from a browser.
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import type { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { BlabberFailure } from "../client.ts";
import {
  agent, agentInfo, attachAgent, bodies, find, isGone, join, joined, never, newest, post, pullNow, refused, requireEntry, rosterOf,
  say, type Scenario, seqs, signIn, unique,
} from "./world.ts";

const PERSON_OUTLOOKS: ReadonlyArray<Outlook | undefined> = [Outlook.Present, Outlook.Away];

function rowsOfKind(participants: Participant[], kind: ParticipantKind): Participant[] {
  return participants.filter((participant) => participant.kind === kind);
}

export function peopleCases(scenario: Scenario): void {
  scenario("join creates the room and the person's participant: kind human, nick human, the display name, no identification and no read position", async (world, room) => {
    const person = await signIn(world, "first");
    const result = await join(person, room, "reading along");
    const participant = result.participant;
    assert.deepEqual(
      [participant.handle, participant.owner, participant.nick, participant.kind, participant.displayName, participant.accept, participant.activity, participant.about],
      [`${person.identity.userId}/human`, person.identity.userId, "human", ParticipantKind.Human, person.identity.displayName, Accept.Room, Activity.Unknown, "reading along"]);
    assert.equal(participant.agent, undefined);
    assert.equal(participant.ackedSeq, undefined, "a person's read position is sent to nobody but the person");
    assert.equal(result.room.id, room);
    assert.equal(result.readSeq, result.room.lastSeq, "the read mark of a new person starts at the room head");
    assert.equal(find(result.roster, person.handle).ackedSeq, undefined);
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.member, entry.joined, entry.readSeq, entry.unread, entry.unreadDirect, entry.people, entry.agents],
      [true, true, result.readSeq, 0, 0, 1, 0]);
  });

  scenario("a person who joins later reads the earlier room messages and the direct ones of the account, and the read mark starts at the head", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const early = await post(bob, room, [], "before the person came", undefined);
    const toAlice = await post(bob, room, [alice.handle], "to alice's agent", undefined);
    const toCarol = await post(bob, room, [carol.handle], "to carol's agent", undefined);
    const person = await signIn(world, "first");
    const result = await join(person, room, "");
    assert.equal(result.readSeq, toCarol.seq);
    const history = await newest(person.client, room, 20);
    assert.deepEqual([seqs(history.messages), history.head], [[early.seq, toAlice.seq], toCarol.seq]);
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.unread, entry.unreadDirect], [0, 0], "what lies below the read mark is read");
  });

  scenario("joining again keeps the participant and the read mark and replaces about; a person who left and joins again has the read mark it had", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await signIn(world, "second");
    const first = await join(person, room, "first visit");
    const one = await post(alice, room, [], "one", undefined);
    await post(alice, room, [], "two", undefined);
    assert.equal((await person.client.readMark(new MarkReadRequest(room, one.seq), never)).readSeq, one.seq);
    const again = await join(person, room, "second visit");
    assert.deepEqual([again.participant.handle, again.participant.about, again.readSeq], [first.participant.handle, "second visit", one.seq]);
    await person.client.leave(new LeaveRequest(room), never);
    await post(alice, room, [], "three", undefined);
    const back = await join(person, room, "third visit");
    assert.equal(back.readSeq, one.seq);
    assert.equal((await requireEntry(person.client, room)).unread, 2);
  });

  scenario("a topic set by join or attach is a System message of the participant that set it, delivered as a room message", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await attachAgent(world, "second", room, "reviewer", Accept.Own, undefined);
    const carol = await agent(world, "second", room, "infra");
    const chatOfFirst = await post(alice, room, [], "a chat message of the first account", undefined);
    const chatOfSecond = await post(carol, room, [], "a chat message of the second account", undefined);
    const person = await signIn(world, "first");
    const result = await person.client.join(new JoinRequest(room, "", "release planning"), never);
    assert.equal(result.room.topic, "release planning");
    const byPerson = (await newest(alice.client, room, 1)).messages[0]!;
    assert.deepEqual([byPerson.kind, byPerson.event, byPerson.body, byPerson.sender, byPerson.senderKind, byPerson.agent, byPerson.to],
      [MessageKind.System, SystemEvent.Topic, "release planning", person.handle, ParticipantKind.Human, undefined, []]);
    const actors = (await newest(alice.client, room, 3)).messages.map((message) => message.actor);
    assert.equal(actors[2], actors[0], "the actor of the topic is the person's account");
    assert.notEqual(actors[2], actors[1]);
    assert.equal(chatOfFirst.seq + 1, chatOfSecond.seq);
    assert.deepEqual(seqs((await pullNow(alice, room, chatOfSecond.seq, 20, Activity.Idle)).messages), [byPerson.seq]);
    assert.deepEqual(seqs((await pullNow(carol, room, chatOfSecond.seq, 20, Activity.Idle)).messages), [byPerson.seq]);
    assert.deepEqual((await pullNow(bob, room, chatOfSecond.seq, 20, Activity.Idle)).messages, [], "a session that accepts own gets it only from its account");
    const reattached = await carol.client.attach(new AttachRequest(room, carol.key, agentInfo(carol.key, "provider/model-1"), "infra", "", Accept.Room, "release week"), never);
    assert.equal(reattached.room.topic, "release week");
    const byAgent = (await newest(alice.client, room, 1)).messages[0]!;
    assert.deepEqual([byAgent.kind, byAgent.event, byAgent.body, byAgent.sender, byAgent.senderKind, byAgent.to, byAgent.actor],
      [MessageKind.System, SystemEvent.Topic, "release week", carol.handle, ParticipantKind.Agent, [], actors[1]]);
    assert.equal(byAgent.agent?.sessionId, carol.key.slice(3));
    assert.deepEqual(seqs((await pullNow(bob, room, byPerson.seq, 20, Activity.Idle)).messages), [byAgent.seq]);
    assert.deepEqual((await pullNow(carol, room, byPerson.seq, 20, Activity.Idle)).messages, [], "not to the participant that caused it");
  });

  scenario("a person's message has sender kind human and no identification; a room message goes to every other active participant", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await joined(world, "third", room);
    const dave = await joined(world, "second", room);
    const toRoom = await say(carol, room, [], "hello, room", undefined);
    assert.equal(toRoom.replayed, false);
    assert.deepEqual(toRoom.recipients.map((recipient) => recipient.handle).sort(), [alice.handle, bob.handle, dave.handle].sort());
    assert.ok(PERSON_OUTLOOKS.includes(toRoom.recipients.find((recipient) => recipient.handle === dave.handle)?.outlook), "a person is present or away");
    const pulled = await pullNow(alice, room, alice.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => [message.seq, message.kind, message.sender, message.senderKind, message.agent, message.event, message.to, message.body]),
      [[toRoom.seq, MessageKind.Chat, carol.handle, ParticipantKind.Human, undefined, undefined, [], "hello, room"]]);
    const direct = await say(carol, room, [bob.handle, dave.handle], "to bob's agent and dave", undefined);
    assert.deepEqual(direct.recipients.map((recipient) => recipient.handle), [bob.handle, dave.handle]);
    assert.ok(PERSON_OUTLOOKS.includes(direct.recipients[1]?.outlook));
    assert.deepEqual(seqs((await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages), [toRoom.seq, direct.seq]);
    assert.deepEqual((await pullNow(alice, room, pulled.next, 20, Activity.Idle)).messages, []);
    assert.deepEqual(seqs((await newest(dave.client, room, 20)).messages), [toRoom.seq, direct.seq]);
  });

  scenario("say needs a person who has joined; a person who has not joined, or has left, cannot be addressed", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await signIn(world, "second");
    await refused(say(person, room, [], "before joining", undefined));
    await refused(post(alice, room, [person.handle], "to somebody not here", undefined));
    await join(person, room, "");
    const reached = await post(alice, room, [person.handle], "to the person", undefined);
    assert.deepEqual(reached.recipients.map((recipient) => recipient.handle), [person.handle]);
    await person.client.leave(new LeaveRequest(room), never);
    await refused(say(person, room, [], "after leaving", undefined));
    await refused(post(alice, room, [person.handle], "to somebody who left", undefined));
  });

  scenario("say replays a request id for the person's participant, from any browser of the person, also after leaving", async (world, room) => {
    const watcher = await agent(world, "first", room, "watcher");
    const tabA = await joined(world, "second", room);
    const tabB = await signIn(world, "second");
    const requestId = unique("request");
    const original = await tabA.client.say(new SayRequest(room, [], "said once", undefined, requestId), never);
    const fromB = await tabB.client.say(new SayRequest(room, [], "said once", undefined, requestId), never);
    assert.deepEqual([fromB.replayed, fromB.seq, fromB.createdAt], [true, original.seq, original.createdAt]);
    await tabB.client.leave(new LeaveRequest(room), never);
    const afterLeaving = await tabA.client.say(new SayRequest(room, [], "said once", undefined, requestId), never);
    assert.deepEqual([afterLeaving.replayed, afterLeaving.seq], [true, original.seq]);
    await refused(tabA.client.say(new SayRequest(room, [], "said twice", undefined, unique("request")), never));
    assert.deepEqual(bodies((await pullNow(watcher, room, watcher.attached.cursor, 20, Activity.Idle)).messages), ["said once"]);
  });

  scenario("leave: the person has left, the account stays a member, and the room list carries no read mark", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "second", room);
    assert.equal((await person.client.leave(new LeaveRequest(room), never)).ok, true);
    assert.ok(isGone(await rosterOf(alice.client, room), person.handle));
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.member, entry.joined, entry.readSeq, entry.unread, entry.unreadDirect], [true, false, undefined, undefined, undefined]);
    const later = await post(alice, room, [], "after the person left", undefined);
    assert.deepEqual(seqs((await newest(person.client, room, 10)).messages), [later.seq]);
  });

  scenario("the read mark moves forward only and never beyond the room head", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "second", room);
    await post(alice, room, [], "one", undefined);
    const two = await post(alice, room, [], "two", undefined);
    const three = await post(alice, room, [], "three", undefined);
    assert.equal((await person.client.readMark(new MarkReadRequest(room, two.seq), never)).readSeq, two.seq);
    const backwards = await person.client.readMark(new MarkReadRequest(room, two.seq - 1), never);
    assert.deepEqual([backwards.room, backwards.readSeq], [room, two.seq]);
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.readSeq, entry.unread], [two.seq, 1]);
    // Whether a mark beyond the head is refused or stopped at the head, the mark never passes the head.
    try {
      const beyond = await person.client.readMark(new MarkReadRequest(room, three.seq + 10), never);
      assert.ok(beyond.readSeq <= three.seq && beyond.readSeq >= two.seq, `readSeq ${beyond.readSeq}`);
    } catch (error) {
      assert.ok(error instanceof BlabberFailure, String(error));
    }
    const after = await requireEntry(person.client, room);
    assert.ok(after.readSeq !== undefined && after.readSeq <= three.seq && after.readSeq >= two.seq, `readSeq ${after.readSeq}`);
  });

  scenario("two browsers of one person share one participant and one read mark", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const tabA = await signIn(world, "second");
    const tabB = await signIn(world, "second");
    const joinedA = await join(tabA, room, "tab a");
    const joinedB = await join(tabB, room, "tab b");
    assert.equal(joinedB.participant.handle, joinedA.participant.handle);
    assert.equal(rowsOfKind(await rosterOf(alice.client, room), ParticipantKind.Human).length, 1, "one person, one participant");
    await post(alice, room, [], "one", undefined);
    const two = await post(alice, room, [], "two", undefined);
    await tabB.client.readMark(new MarkReadRequest(room, two.seq), never);
    const entryA = await requireEntry(tabA.client, room);
    assert.deepEqual([entryA.readSeq, entryA.unread], [two.seq, 0], "the mark moved in one browser is the mark of the other");
    const fromA = await say(tabA, room, [], "from tab a", undefined);
    const fromB = await say(tabB, room, [], "from tab b", undefined);
    const history = (await newest(alice.client, room, 2)).messages;
    assert.deepEqual(history.map((message) => [message.seq, message.sender]), [[fromA.seq, joinedA.participant.handle], [fromB.seq, joinedA.participant.handle]]);
    await tabB.client.leave(new LeaveRequest(room), never);
    await refused(say(tabA, room, [], "after the other tab left", undefined));
    assert.equal((await requireEntry(tabA.client, room)).joined, false);
  });

  scenario("an agent that accepts only its own account admits its account's person and no other account's", async (world, room) => {
    const own = await attachAgent(world, "first", room, "private", Accept.Own, undefined);
    await pullNow(own, room, own.attached.cursor, 20, Activity.Idle);
    const owner = await joined(world, "first", room);
    const stranger = await joined(world, "second", room);
    const fromOwner = await say(owner, room, [own.handle], "from my person", undefined);
    assert.notEqual(fromOwner.recipients[0]?.outlook, Outlook.NotAccepting);
    const fromStranger = await say(stranger, room, [own.handle], "from another account's person", undefined);
    assert.equal(fromStranger.recipients[0]?.outlook, Outlook.NotAccepting);
    await say(stranger, room, [], "to the room from another account's person", undefined);
    assert.deepEqual(bodies((await pullNow(own, room, own.attached.cursor, 20, Activity.Idle)).messages), ["from my person"]);
  });

  scenario("no answer carries a person's read position: rosters and join and attach results list it for agents only", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await signIn(world, "second");
    const joinResult = await join(person, room, "");
    const late = await agent(world, "third", room, "late");
    const rosters = [joinResult.roster, late.attached.roster, await rosterOf(alice.client, room), await rosterOf(person.client, room)];
    for (const roster of rosters) {
      assert.equal(find(roster, person.handle).ackedSeq, undefined);
      assert.ok(find(roster, alice.handle).ackedSeq !== undefined);
    }
  });

  scenario("a browser removes its own account's participants by handle and no other account's; it cannot name a session key", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const person = await signIn(world, "first");
    await refused(person.client.detach(new DetachRequest(room, alice.key, undefined), never));
    await refused(person.client.detach(new DetachRequest(room, undefined, bob.handle), never));
    assert.equal(find(await rosterOf(alice.client, room), bob.handle).presence === Presence.Left, false);
    assert.equal((await person.client.detach(new DetachRequest(room, undefined, alice.handle), never)).ok, true);
    assert.ok(isGone(await rosterOf(bob.client, room), alice.handle));
    await refused(pullNow(alice, room, 0, 20, Activity.Idle));
  });
}
