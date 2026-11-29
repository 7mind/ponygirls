/**
 * People in rooms (design, section 5; rulings R2 to R5, R9, R11 to R13, R19, R20): join, leave, say, the read mark, topics as
 * System messages, two browsers of one person, and removal by handle.
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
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
import { FAILURE_CODE, FAILURE_REASON } from "../client.ts";
import {
  agent, attachAgent, attachRequest, bodies, byCodePoint, find, isLeft, join, joined, never, newest, post, presenceOf, pullNow,
  RATE_WINDOW_MS, refusedBecause, refusedWith, requireEntry, rosterOf, say, type Scenario, seqs, signIn, unique,
} from "./world.ts";

function rowsOfKind(participants: Participant[], kind: ParticipantKind): Participant[] {
  return participants.filter((participant) => participant.kind === kind);
}

export function peopleCases(scenario: Scenario): void {
  scenario("join creates the room and the person's participant: kind human, nick human, the display name, no identification, no read position, away without a live tab", ["browsers"], async (world, room) => {
    const person = await signIn(world, "first");
    const result = await join(person, room, "reading along");
    const participant = result.participant;
    assert.deepEqual(
      [participant.handle, participant.owner, participant.nick, participant.kind, participant.displayName, participant.accept, participant.activity, participant.about, participant.presence],
      [`${person.identity.userId}/human`, person.identity.userId, "human", ParticipantKind.Human, person.identity.displayName, Accept.Room, Activity.Unknown, "reading along", Presence.Away]);
    assert.equal(participant.agent, undefined);
    assert.equal(participant.ackedSeq, undefined, "a person's read position is sent to nobody but the person");
    assert.equal(result.room.id, room);
    assert.equal(result.readSeq, result.room.lastSeq, "the read mark of a new person starts at the room head");
    assert.equal(find(result.roster, person.handle).ackedSeq, undefined);
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.member, entry.joined, entry.readSeq, entry.unread, entry.unreadDirect, entry.people, entry.agents, entry.peopleOnline],
      [true, true, result.readSeq, 0, 0, 1, 0, 0]);
  });

  scenario("a person who joins later reads the earlier room messages and the direct ones of the account, and the read mark starts at the head", ["browsers"], async (world, room) => {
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

  scenario("joining again keeps the participant and the read mark and replaces about; a person who left and joins again has the read mark it had", ["browsers"], async (world, room) => {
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

  scenario("a topic set by attach or join is a System message of the participant that set it, and the new participant's cursor or read mark is behind it", ["browsers"], async (world, room) => {
    const opener = await attachAgent(world, "first", room, "opener", Accept.Room, "release planning");
    const topicSeq = opener.attached.room.lastSeq;
    assert.deepEqual([opener.attached.room.topic, opener.attached.cursor, opener.attached.participant.ackedSeq], ["release planning", topicSeq, topicSeq]);
    const byAgent = (await newest(opener.client, room, 1)).messages[0]!;
    assert.deepEqual([byAgent.seq, byAgent.kind, byAgent.event, byAgent.body, byAgent.sender, byAgent.senderKind, byAgent.to, byAgent.actor, byAgent.replyTo],
      [topicSeq, MessageKind.System, SystemEvent.Topic, "release planning", opener.handle, ParticipantKind.Agent, [], opener.owner, undefined]);
    assert.equal(byAgent.agent?.sessionId, opener.key.slice(3));
    const person = await signIn(world, "second");
    const result = await person.client.join(new JoinRequest(room, "", "release week"), never);
    assert.deepEqual([result.room.topic, result.readSeq, result.room.lastSeq], ["release week", topicSeq + 1, topicSeq + 1]);
    const byPerson = (await newest(opener.client, room, 1)).messages[0]!;
    assert.deepEqual([byPerson.seq, byPerson.kind, byPerson.event, byPerson.body, byPerson.sender, byPerson.senderKind, byPerson.agent, byPerson.to, byPerson.actor],
      [topicSeq + 1, MessageKind.System, SystemEvent.Topic, "release week", person.handle, ParticipantKind.Human, undefined, [], person.identity.userId]);
    assert.deepEqual(seqs((await pullNow(opener, room, topicSeq, 20, Activity.Idle)).messages), [byPerson.seq], "delivered as a room message");
  });

  scenario("an attach that carries the room's current topic records nothing and assigns no sequence number", [], async (world, room) => {
    const fresh = await attachAgent(world, "first", room, "opener", Accept.Room, "");
    assert.deepEqual([fresh.attached.room.topic, fresh.attached.room.lastSeq, fresh.attached.cursor], ["", 0, 0], "the empty topic of a new room is its current one");
    const set = await fresh.client.attach(attachRequest(room, fresh.key, "opener", Accept.Room, "release planning"), never);
    const topicSeq = set.room.lastSeq;
    const second = await attachAgent(world, "second", room, "reviewer", Accept.Room, "release planning");
    assert.deepEqual([second.attached.room.topic, second.attached.room.lastSeq, second.attached.cursor], ["release planning", topicSeq, topicSeq]);
    const again = await fresh.client.attach(attachRequest(room, fresh.key, "opener", Accept.Room, "release planning"), never);
    assert.equal(again.room.lastSeq, topicSeq);
    const history = await newest(second.client, room, 20);
    assert.deepEqual([seqs(history.messages), history.head], [[topicSeq], topicSeq]);
    assert.deepEqual((await pullNow(second, room, 0, 20, Activity.Idle)).messages.map((message) => [message.seq, message.sender]), [[topicSeq, fresh.handle]]);
  });

  scenario("a join that carries the room's current topic records nothing and assigns no sequence number", ["browsers"], async (world, room) => {
    const opener = await attachAgent(world, "first", room, "opener", Accept.Room, "release planning");
    const topicSeq = opener.attached.room.lastSeq;
    const person = await signIn(world, "second");
    const first = await person.client.join(new JoinRequest(room, "", "release planning"), never);
    assert.deepEqual([first.room.topic, first.room.lastSeq, first.readSeq], ["release planning", topicSeq, topicSeq]);
    const again = await person.client.join(new JoinRequest(room, "", "release planning"), never);
    assert.deepEqual([again.room.lastSeq, again.readSeq], [topicSeq, topicSeq]);
    const history = await newest(person.client, room, 20);
    assert.deepEqual([seqs(history.messages), history.head], [[topicSeq], topicSeq]);
  });

  scenario("a topic is delivered to every active participant but the one that set it; a session that accepts own gets it only from its account", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await attachAgent(world, "second", room, "reviewer", Accept.Own, undefined);
    const carol = await agent(world, "second", room, "infra");
    const start = alice.attached.cursor;
    const person = await signIn(world, "first");
    await person.client.join(new JoinRequest(room, "", "from the first account"), never);
    const byPerson = (await newest(alice.client, room, 1)).messages[0]!;
    assert.deepEqual(seqs((await pullNow(alice, room, start, 20, Activity.Idle)).messages), [byPerson.seq]);
    assert.deepEqual(seqs((await pullNow(carol, room, start, 20, Activity.Idle)).messages), [byPerson.seq]);
    assert.deepEqual((await pullNow(bob, room, start, 20, Activity.Idle)).messages, []);
    await carol.client.attach(attachRequest(room, carol.key, "infra", Accept.Room, "from the second account"), never);
    const byAgent = (await newest(alice.client, room, 1)).messages[0]!;
    assert.deepEqual(seqs((await pullNow(bob, room, byPerson.seq, 20, Activity.Idle)).messages), [byAgent.seq]);
    assert.deepEqual((await pullNow(carol, room, byPerson.seq, 20, Activity.Idle)).messages, [], "not to the participant that caused it");
  });

  scenario("a person's message has sender kind human and no identification; a room message goes to every other active participant, a person's outlook is Away without a live tab", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await joined(world, "third", room);
    const dave = await joined(world, "second", room);
    const toRoom = await say(carol, room, [], "hello, room", undefined);
    assert.equal(toRoom.replayed, false);
    assert.deepEqual(toRoom.recipients.map((recipient) => recipient.handle), [alice.handle, bob.handle, dave.handle].sort(byCodePoint));
    assert.equal(toRoom.recipients.find((recipient) => recipient.handle === dave.handle)?.outlook, Outlook.Away);
    const pulled = await pullNow(alice, room, alice.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => [message.seq, message.kind, message.sender, message.senderKind, message.agent, message.event, message.to, message.body, message.actor]),
      [[toRoom.seq, MessageKind.Chat, carol.handle, ParticipantKind.Human, undefined, undefined, [], "hello, room", carol.identity.userId]]);
    const direct = await say(carol, room, [dave.handle, bob.handle], "to dave and bob's agent", undefined);
    assert.deepEqual(direct.recipients.map((recipient) => [recipient.handle, recipient.outlook]), [[dave.handle, Outlook.Away], [bob.handle, Outlook.Unknown]]);
    assert.deepEqual(seqs((await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages), [toRoom.seq, direct.seq]);
    assert.deepEqual((await pullNow(alice, room, pulled.next, 20, Activity.Idle)).messages, []);
    assert.deepEqual(seqs((await newest(dave.client, room, 20)).messages), [toRoom.seq, direct.seq]);
    assert.equal(presenceOf(await rosterOf(alice.client, room), dave.handle), Presence.Away, "joining and saying are not being seen");
  });

  scenario("say without a joined person is forbidden; a person who has not joined, or has left, is an invalid recipient", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await signIn(world, "second");
    await refusedWith(FAILURE_CODE.forbidden, say(person, room, [], "before joining", undefined));
    await refusedWith(FAILURE_CODE.forbidden, say(person, unique("room"), [], "into a room that does not exist", undefined));
    await refusedBecause(FAILURE_CODE.invalid, FAILURE_REASON.recipientNotActive, post(alice, room, [person.handle], "to somebody not here", undefined));
    await join(person, room, "");
    const reached = await post(alice, room, [person.handle], "to the person", undefined);
    assert.deepEqual(reached.recipients.map((recipient) => recipient.handle), [person.handle]);
    await person.client.leave(new LeaveRequest(room), never);
    await refusedWith(FAILURE_CODE.forbidden, say(person, room, [], "after leaving", undefined));
    await refusedBecause(FAILURE_CODE.invalid, FAILURE_REASON.recipientNotActive, post(alice, room, [person.handle], "to somebody who left", undefined));
  });

  scenario("say replays a request id for the person's participant, from any browser of the person, also after leaving", ["browsers"], async (world, room) => {
    const watcher = await agent(world, "first", room, "watcher");
    const tabA = await joined(world, "second", room);
    const tabB = await signIn(world, "second");
    const requestId = unique("request");
    const original = await tabA.client.say(new SayRequest(room, [watcher.handle], "said once", undefined, requestId), never);
    const fromB = await tabB.client.say(new SayRequest(room, [watcher.handle], "said once", undefined, requestId), never);
    assert.deepEqual(fromB.toJSON(), original.with({ replayed: true }).toJSON());
    await tabB.client.leave(new LeaveRequest(room), never);
    const afterLeaving = await tabA.client.say(new SayRequest(room, [watcher.handle], "said once", undefined, requestId), never);
    assert.deepEqual(afterLeaving.toJSON(), original.with({ replayed: true }).toJSON());
    await refusedWith(FAILURE_CODE.forbidden, tabA.client.say(new SayRequest(room, [], "said twice", undefined, unique("request")), never));
    assert.deepEqual(bodies((await pullNow(watcher, room, watcher.attached.cursor, 20, Activity.Idle)).messages), ["said once"]);
  });

  scenario("say replays a request id after an administrator removed the person; a new say is forbidden", ["browsers"], async (world, room) => {
    const watcher = await agent(world, "first", room, "watcher");
    const person = await joined(world, "second", room);
    const requestId = unique("request");
    const original = await person.client.say(new SayRequest(room, [], "before the removal", undefined, requestId), never);
    const administrator = await signIn(world, "administrator");
    await administrator.client.detach(new DetachRequest(room, undefined, person.handle), never);
    assert.ok(isLeft(await rosterOf(watcher.client, room), person.handle));
    const again = await person.client.say(new SayRequest(room, [], "before the removal", undefined, requestId), never);
    assert.deepEqual(again.toJSON(), original.with({ replayed: true }).toJSON());
    await refusedWith(FAILURE_CODE.forbidden, say(person, room, [], "after the removal", undefined));
  });

  scenario("say has the post limits: an identical body is conflict, and beyond the posts per minute rate-limited with Retry-After", ["browsers"], async (world, room, profile) => {
    await agent(world, "first", room, "watcher");
    const person = await joined(world, "second", room);
    await say(person, room, [], "said once", undefined);
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.duplicateBody, say(person, room, [], "said once", undefined));
    for (let index = 1; index < profile.limits.postsPerMinute; index++) await say(person, room, [], `said ${index}`, undefined);
    const limited = await refusedWith(FAILURE_CODE.rateLimited, say(person, room, [], "beyond the limit", undefined));
    assert.ok(limited.retryAfterMs !== null && limited.retryAfterMs >= 1_000 && limited.retryAfterMs <= RATE_WINDOW_MS, `Retry-After ${limited.retryAfterMs}`);
  });

  scenario("leave: the person has left, the account stays a member, the room list carries no read mark; leaving again succeeds, never having joined is not-found", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "second", room);
    assert.equal((await person.client.leave(new LeaveRequest(room), never)).ok, true);
    assert.equal(presenceOf(await rosterOf(alice.client, room), person.handle), Presence.Left);
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.member, entry.joined, entry.readSeq, entry.unread, entry.unreadDirect], [true, false, undefined, undefined, undefined]);
    const later = await post(alice, room, [], "after the person left", undefined);
    assert.deepEqual(seqs((await newest(person.client, room, 10)).messages), [later.seq]);
    assert.equal((await person.client.leave(new LeaveRequest(room), never)).ok, true);
    const stranger = await signIn(world, "third");
    await refusedWith(FAILURE_CODE.notFound, stranger.client.leave(new LeaveRequest(room), never));
    await refusedWith(FAILURE_CODE.notFound, stranger.client.leave(new LeaveRequest(unique("room")), never));
  });

  scenario("read-mark moves forward only: a mark below is kept, one beyond the head is set to the head", ["browsers"], async (world, room) => {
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
    assert.equal((await person.client.readMark(new MarkReadRequest(room, three.seq + 10), never)).readSeq, three.seq);
    assert.deepEqual([(await requireEntry(person.client, room)).readSeq, (await requireEntry(person.client, room)).unread], [three.seq, 0]);
  });

  scenario("read-mark without the caller's joined person is forbidden and leaves every mark as it was", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "second", room);
    const one = await post(alice, room, [], "one", undefined);
    await post(alice, room, [], "two", undefined);
    await person.client.readMark(new MarkReadRequest(room, one.seq), never);
    const member = await signIn(world, "first");
    await refusedWith(FAILURE_CODE.forbidden, member.client.readMark(new MarkReadRequest(room, one.seq + 1), never));
    const stranger = await signIn(world, "third");
    await refusedWith(FAILURE_CODE.forbidden, stranger.client.readMark(new MarkReadRequest(room, one.seq + 1), never));
    await refusedWith(FAILURE_CODE.forbidden, stranger.client.readMark(new MarkReadRequest(unique("room"), 1), never));
    assert.deepEqual([(await requireEntry(person.client, room)).readSeq, (await requireEntry(person.client, room)).unread], [one.seq, 1]);
    await person.client.leave(new LeaveRequest(room), never);
    await refusedWith(FAILURE_CODE.forbidden, person.client.readMark(new MarkReadRequest(room, one.seq + 1), never));
    assert.equal((await join(person, room, "")).readSeq, one.seq);
  });

  scenario("two browsers of one person share one participant and one read mark", ["browsers"], async (world, room) => {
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
    await refusedWith(FAILURE_CODE.forbidden, say(tabA, room, [], "after the other tab left", undefined));
    assert.equal((await requireEntry(tabA.client, room)).joined, false);
  });

  scenario("an agent that accepts only its own account admits its account's person and no other account's", ["browsers"], async (world, room) => {
    const own = await attachAgent(world, "first", room, "private", Accept.Own, undefined);
    await pullNow(own, room, own.attached.cursor, 20, Activity.Idle);
    const owner = await joined(world, "first", room);
    const stranger = await joined(world, "second", room);
    const fromOwner = await say(owner, room, [own.handle], "from my person", undefined);
    assert.equal(fromOwner.recipients[0]?.outlook, Outlook.Idle);
    const fromStranger = await say(stranger, room, [own.handle], "from another account's person", undefined);
    assert.equal(fromStranger.recipients[0]?.outlook, Outlook.NotAccepting);
    await say(stranger, room, [], "to the room from another account's person", undefined);
    assert.deepEqual(bodies((await pullNow(own, room, own.attached.cursor, 20, Activity.Idle)).messages), ["from my person"]);
  });

  scenario("no answer carries a person's read position: rosters, an administrator's included, and join and attach results list it for agents only", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await signIn(world, "second");
    const joinResult = await join(person, room, "");
    const late = await agent(world, "third", room, "late");
    const administrator = await signIn(world, "administrator");
    const rosters = [joinResult.roster, late.attached.roster, await rosterOf(alice.client, room), await rosterOf(person.client, room), await rosterOf(administrator.client, room)];
    for (const roster of rosters) {
      assert.equal(find(roster, person.handle).ackedSeq, undefined);
      assert.ok(find(roster, alice.handle).ackedSeq !== undefined);
    }
  });

  scenario("a browser removes its own account's participants by handle and no other account's, and is forbidden a session key; a token removes its account's person", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const person = await joined(world, "first", room);
    await refusedWith(FAILURE_CODE.forbidden, person.client.detach(new DetachRequest(room, alice.key, undefined), never));
    await refusedWith(FAILURE_CODE.forbidden, person.client.detach(new DetachRequest(room, undefined, bob.handle), never));
    assert.equal(isLeft(await rosterOf(alice.client, room), bob.handle), false);
    assert.equal((await person.client.detach(new DetachRequest(room, undefined, alice.handle), never)).ok, true);
    assert.ok(isLeft(await rosterOf(bob.client, room), alice.handle));
    await refusedWith(FAILURE_CODE.forbidden, pullNow(alice, room, 0, 20, Activity.Idle));
    const helper = await agent(world, "first", room, "helper");
    assert.equal((await helper.client.detach(new DetachRequest(room, undefined, person.handle), never)).ok, true);
    assert.ok(isLeft(await rosterOf(bob.client, room), person.handle));
    assert.equal((await requireEntry(person.client, room)).joined, false);
    await refusedWith(FAILURE_CODE.forbidden, bob.client.detach(new DetachRequest(room, undefined, person.handle), never));
  });
}
