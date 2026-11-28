/**
 * Archiving a room (design, section 5.5; rulings R2, R9, R11, R15, R18): the effect at once, the waiting pulls, what an
 * archived room refuses and still answers, what a caller without a participant record of its own learns of it
 * (nothing), the replay of a request stored before the archive or before a removal, archiving with the value the room
 * already has, and unarchiving.
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { FAILURE_CODE, FAILURE_REASON, type PersonClient } from "../client.ts";
import {
  agent, assertTimestamp, attachRequest, joined, never, newest, post, pullNow, pullsOf, pullWaiting, reattach, refusedBecause, refusedWith, requireEntry,
  rosterOf, say, type Scenario, sessionKey, signIn, unique,
} from "./world.ts";

/** The text of a refusal by an archived room (design, section 5.5). */
const ROOM_ARCHIVED = "room is archived";

/**
 * Requests made together, as they are: each has a handler from the moment it was made (that of `Promise.allSettled`,
 * which only observes), so an answer that arrives before an earlier request's is no unhandled rejection. The outcome of
 * each is still the request's own: the case awaits and asserts every one of them.
 */
function together<T>(works: readonly Promise<T>[]): readonly Promise<T>[] {
  void Promise.allSettled(works);
  return works;
}

function archive(administrator: PersonClient, room: string, archived: boolean) {
  return administrator.archive(new ArchiveRequest(room, archived), never);
}

export function archiveCases(scenario: Scenario): void {
  scenario("archive marks the room, detaches every active participant, records a System message without a sender, and members still read it", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const person = await joined(world, "first", room);
    await post(bob, room, [], "before the archive", undefined);
    assert.equal((await requireEntry(person.client, room)).unread, 1);
    const administrator = await signIn(world, "administrator");
    const result = await archive(administrator.client, room, true);
    assertTimestamp(result.room.archivedAt);
    assert.equal(result.room.archivedBy, administrator.identity.userId);
    assert.ok((await rosterOf(bob.client, room)).every((participant) => participant.presence === Presence.Left), "nobody is active");
    const record = (await newest(bob.client, room, 1)).messages[0]!;
    assert.deepEqual([record.seq, record.kind, record.event, record.sender, record.senderKind, record.agent, record.to, record.body, record.actor],
      [result.room.lastSeq, MessageKind.System, SystemEvent.Archived, undefined, undefined, undefined, [], "", administrator.identity.userId]);
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.room.archivedAt, entry.member, entry.joined, entry.readSeq, entry.unread, entry.unreadDirect],
      [result.room.archivedAt, true, false, undefined, undefined, undefined], "members still list it, marked, with no read mark");
    assert.equal((await requireEntry(administrator.client, room)).room.archivedAt, result.room.archivedAt);
    assert.equal((await newest(alice.client, room, 1)).messages[0]!.seq, record.seq, "and read its history");
  });

  scenario("archive ends every waiting pull of the room with forbidden", ["pulls", "browsers"], async (world, room, profile) => {
    const pulls = pullsOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const waitingAlice = pullWaiting(alice, room, alice.attached.cursor, profile.limits.pullMaxWaitMs, Activity.Idle, never);
    const waitingBob = pullWaiting(bob, room, bob.attached.cursor, profile.limits.pullMaxWaitMs, Activity.Idle, never);
    await pulls.armed(2);
    const administrator = await signIn(world, "administrator");
    await archive(administrator.client, room, true);
    assert.equal(pulls.waiting(), 0);
    await refusedWith(FAILURE_CODE.forbidden, waitingAlice);
    await refusedWith(FAILURE_CODE.forbidden, waitingBob);
  });

  scenario("an archived room refuses attach, join and new posts with conflict, room is archived", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "second", room);
    const administrator = await signIn(world, "administrator");
    await archive(administrator.client, room, true);
    const archived = async (work: Promise<unknown>): Promise<void> => {
      assert.equal((await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomArchived, work)).detail, ROOM_ARCHIVED);
    };
    await archived(alice.client.attach(attachRequest(room, alice.key, "worker", Accept.Room, undefined), never));
    await archived(world.token("third").attach(attachRequest(room, sessionKey(), "newcomer", Accept.Room, undefined), never));
    await archived(person.client.join(new JoinRequest(room, "", undefined), never));
    await archived((await signIn(world, "third")).client.join(new JoinRequest(room, "", undefined), never));
    await archived(post(alice, room, [], "into the archive", undefined));
    await archived(say(person, room, [], "into the archive too", undefined));
  });

  scenario("a new post or say in an archived room is conflict whatever the sender's state: removed, or left before the archive", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const removed = await agent(world, "second", room, "removed");
    const person = await joined(world, "third", room);
    const administrator = await signIn(world, "administrator");
    await alice.client.detach(new DetachRequest(room, alice.key, undefined), never);
    await administrator.client.detach(new DetachRequest(room, undefined, removed.handle), never);
    await refusedWith(FAILURE_CODE.forbidden, post(alice, room, [], "left in an open room", undefined));
    await archive(administrator.client, room, true);
    for (const work of together([post(alice, room, [], "left before", undefined), post(removed, room, [], "removed before", undefined), say(person, room, [], "detached by the archive", undefined)])) {
      assert.equal((await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomArchived, work)).detail, ROOM_ARCHIVED);
    }
  });

  scenario("in an archived room a caller without a participant record of its own is forbidden, as in a room that does not exist; one with a record replays first, then conflict", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    await agent(world, "third", room, "infra");
    const person = await joined(world, "first", room);
    const requestId = unique("request");
    const posted = await alice.client.post(new PostRequest(room, alice.key, [], "stored before", undefined, requestId), never);
    const administrator = await signIn(world, "administrator");
    await archive(administrator.client, room, true);
    const nowhere = unique("room");
    /** The refusal in the archived room is the one of a room that does not exist: forbidden, with the same text. */
    const asIfAbsent = async (request: (id: string) => Promise<unknown>): Promise<void> => {
      const absent = await refusedWith(FAILURE_CODE.forbidden, request(nowhere));
      assert.equal((await refusedWith(FAILURE_CODE.forbidden, request(room))).detail, absent.detail);
    };
    // No record for that session key: another session of a member account, a session of another account.
    const sessions = [world.token("first"), world.token("second")];
    for (const client of sessions) {
      const key = sessionKey();
      await asIfAbsent((id) => client.post(new PostRequest(id, key, [], "no record", undefined, unique("request")), never));
      await asIfAbsent((id) => client.pull(new PullRequest(id, key, 0, 20, 0, Activity.Idle), never));
    }
    // No person: an account that never took part, an account with an agent session only.
    for (const account of ["second", "third"] as const) {
      const stranger = await signIn(world, account);
      await asIfAbsent((id) => stranger.client.say(new SayRequest(id, [], "no record", undefined, unique("request")), never));
      await asIfAbsent((id) => stranger.client.readMark(new MarkReadRequest(id, 1), never));
    }
    // A record of its own, ended by the archive: the stored post is replayed, a new message is conflict.
    const again = await alice.client.post(new PostRequest(room, alice.key, [], "stored before", undefined, requestId), never);
    assert.deepEqual(again.toJSON(), posted.with({ replayed: true }).toJSON());
    for (const work of together([post(alice, room, [], "after the archive", undefined), say(person, room, [], "after the archive too", undefined)])) {
      assert.equal((await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomArchived, work)).detail, ROOM_ARCHIVED);
    }
  });

  scenario("a post and a say stored before the archive are replayed after it with their whole stored outcome", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const person = await joined(world, "second", room);
    const postId = unique("request");
    const sayId = unique("request");
    const posted = await alice.client.post(new PostRequest(room, alice.key, [bob.handle], "just in time", undefined, postId), never);
    const said = await person.client.say(new SayRequest(room, [], "me too", undefined, sayId), never);
    const administrator = await signIn(world, "administrator");
    await archive(administrator.client, room, true);
    const postAgain = await alice.client.post(new PostRequest(room, alice.key, [bob.handle], "just in time", undefined, postId), never);
    const sayAgain = await person.client.say(new SayRequest(room, [], "me too", undefined, sayId), never);
    assert.deepEqual(postAgain.toJSON(), posted.with({ replayed: true }).toJSON());
    assert.deepEqual(sayAgain.toJSON(), said.with({ replayed: true }).toJSON());
    assert.equal(said.recipients.length, 2, "the room message went to the other two active participants");
  });

  scenario("a post stored before its sender was removed is replayed; a new one is forbidden", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const watcher = await agent(world, "second", room, "watcher");
    const requestId = unique("request");
    const posted = await alice.client.post(new PostRequest(room, alice.key, [], "before the removal", undefined, requestId), never);
    const administrator = await signIn(world, "administrator");
    await administrator.client.detach(new DetachRequest(room, undefined, alice.handle), never);
    const again = await alice.client.post(new PostRequest(room, alice.key, [], "before the removal", undefined, requestId), never);
    assert.deepEqual(again.toJSON(), posted.with({ replayed: true }).toJSON());
    await refusedWith(FAILURE_CODE.forbidden, post(alice, room, [], "after the removal", undefined));
    assert.deepEqual((await pullNow(watcher, room, watcher.attached.cursor, 20, Activity.Idle)).messages.map((message) => message.seq), [posted.seq]);
  });

  scenario("archive with the value the room already has returns it as it is and records nothing", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const administrator = await signIn(world, "administrator");
    const open = await archive(administrator.client, room, false);
    assert.equal(open.room.archivedAt, undefined);
    const before = (await newest(alice.client, room, 1)).head;
    assert.equal(before, open.room.lastSeq);
    const first = await archive(administrator.client, room, true);
    const second = await archive(administrator.client, room, true);
    assert.deepEqual(second.toJSON(), first.toJSON());
    assert.equal((await newest(alice.client, room, 1)).head, before + 1, "one System message for the two requests");
  });

  scenario("unarchive records a System message and attaches nobody again; attach returns the acknowledged cursor and join continues from the read mark", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const person = await joined(world, "third", room);
    const seen = await post(bob, room, [], "acknowledged", undefined);
    await post(bob, room, [], "unread by the person", undefined);
    await pullNow(alice, room, seen.seq, 20, Activity.Idle);
    await person.client.readMark(new MarkReadRequest(room, seen.seq), never);
    const administrator = await signIn(world, "administrator");
    await archive(administrator.client, room, true);
    const reopened = await archive(administrator.client, room, false);
    assert.deepEqual([reopened.room.archivedAt, reopened.room.archivedBy], [undefined, undefined]);
    const record = (await newest(bob.client, room, 1)).messages[0]!;
    assert.deepEqual([record.seq, record.kind, record.event, record.sender, record.senderKind, record.to, record.body, record.actor],
      [reopened.room.lastSeq, MessageKind.System, SystemEvent.Unarchived, undefined, undefined, [], "", administrator.identity.userId]);
    assert.ok((await rosterOf(bob.client, room)).every((participant) => participant.presence === Presence.Left), "nobody is attached again");
    assert.equal((await reattach(alice, room, "worker")).cursor, seen.seq);
    const rejoined = await person.client.join(new JoinRequest(room, "", undefined), never);
    assert.equal(rejoined.readSeq, seen.seq);
    assert.equal((await requireEntry(person.client, room)).unread, 1);
  });

  scenario("archive is forbidden for a person who is not an administrator; an administrator who has joined archives without being the sender", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "first", room);
    await refusedWith(FAILURE_CODE.forbidden, archive(person.client, room, true));
    await refusedWith(FAILURE_CODE.forbidden, archive(person.client, unique("room"), true));
    assert.equal((await requireEntry(person.client, room)).room.archivedAt, undefined);
    const administrator = await joined(world, "administrator", room);
    await say(administrator, room, [], "closing this room", undefined);
    await archive(administrator.client, room, true);
    const [closing, record] = (await newest(alice.client, room, 2)).messages;
    assert.deepEqual([record!.event, record!.sender, record!.senderKind, record!.actor], [SystemEvent.Archived, undefined, undefined, closing!.actor]);
  });
}
