/**
 * Archiving a room (design, section 5.5): the effect at once, the waiting pulls, what an archived room refuses and
 * still answers, the replay of a request that was stored before the archive or before a removal, and unarchiving.
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SystemEvent } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { FAILURE_CODE, type PersonClient } from "../client.ts";
import {
  agent, agentInfo, joined, LONG_WAIT_MS, never, newest, post, pullNow, refused, refusedWith, requireEntry, rosterOf, say, type Scenario,
  sessionKey, signIn, unique,
} from "./world.ts";

function archive(administrator: PersonClient, room: string, archived: boolean) {
  return administrator.archive(new ArchiveRequest(room, archived), never);
}

export function archiveCases(scenario: Scenario): void {
  scenario("archive marks the room, detaches every active participant, ends waiting pulls with forbidden, and records a System message without a sender", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const person = await joined(world, "first", room);
    await post(bob, room, [], "before the archive", undefined);
    const waiting = alice.client.pull(new PullRequest(room, alice.key, (await newest(alice.client, room, 1)).head, 20, LONG_WAIT_MS, Activity.Idle), never);
    await world.waiting(1);
    const administrator = await signIn(world, "administrator");
    const result = await archive(administrator.client, room, true);
    assert.ok(result.room.archivedAt !== undefined && result.room.archivedBy !== undefined);
    await refusedWith(FAILURE_CODE.forbidden, waiting);
    const roster = await rosterOf(bob.client, room);
    assert.ok(roster.every((participant) => participant.presence === Presence.Left), "nobody is active");
    const record = (await newest(bob.client, room, 1)).messages[0]!;
    assert.deepEqual([record.seq, record.kind, record.event, record.sender, record.senderKind, record.agent, record.to, record.body],
      [result.room.lastSeq, MessageKind.System, SystemEvent.Archived, undefined, undefined, undefined, [], ""]);
    const entry = await requireEntry(person.client, room);
    assert.deepEqual([entry.room.archivedAt, entry.member], [result.room.archivedAt, true], "members still list it, marked");
    assert.equal((await requireEntry(administrator.client, room)).room.archivedAt, result.room.archivedAt);
    assert.equal((await newest(person.client, room, 1)).messages[0]!.seq, record.seq, "and read its history");
  });

  scenario("an archived room refuses attach, join and new posts with conflict", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "second", room);
    const administrator = await signIn(world, "administrator");
    await archive(administrator.client, room, true);
    await refusedWith(FAILURE_CODE.conflict, alice.client.attach(new AttachRequest(room, alice.key, agentInfo(alice.key, "provider/model-1"), "worker", "", Accept.Room, undefined), never));
    const fresh = sessionKey();
    await refusedWith(FAILURE_CODE.conflict, world.token("third").attach(new AttachRequest(room, fresh, agentInfo(fresh, "provider/model-1"), "newcomer", "", Accept.Room, undefined), never));
    await refusedWith(FAILURE_CODE.conflict, person.client.join(new JoinRequest(room, "", undefined), never));
    await refusedWith(FAILURE_CODE.conflict, (await signIn(world, "third")).client.join(new JoinRequest(room, "", undefined), never));
    await refusedWith(FAILURE_CODE.conflict, post(alice, room, [], "into the archive", undefined));
    await refusedWith(FAILURE_CODE.conflict, say(person, room, [], "into the archive too", undefined));
  });

  scenario("a post and a say stored before the archive are replayed after it with their original results", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "second", room);
    const postId = unique("request");
    const sayId = unique("request");
    const posted = await alice.client.post(new PostRequest(room, alice.key, [], "just in time", undefined, postId), never);
    const said = await person.client.say(new SayRequest(room, [], "me too", undefined, sayId), never);
    const administrator = await signIn(world, "administrator");
    await archive(administrator.client, room, true);
    const postAgain = await alice.client.post(new PostRequest(room, alice.key, [], "just in time", undefined, postId), never);
    const sayAgain = await person.client.say(new SayRequest(room, [], "me too", undefined, sayId), never);
    assert.deepEqual([postAgain.replayed, postAgain.seq, postAgain.createdAt], [true, posted.seq, posted.createdAt]);
    assert.deepEqual([sayAgain.replayed, sayAgain.seq, sayAgain.createdAt], [true, said.seq, said.createdAt]);
  });

  scenario("a post stored before its sender was removed is replayed; a new one is refused", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const watcher = await agent(world, "second", room, "watcher");
    const requestId = unique("request");
    const posted = await alice.client.post(new PostRequest(room, alice.key, [], "before the removal", undefined, requestId), never);
    const administrator = await signIn(world, "administrator");
    await administrator.client.detach(new DetachRequest(room, undefined, alice.handle), never);
    const again = await alice.client.post(new PostRequest(room, alice.key, [], "before the removal", undefined, requestId), never);
    assert.deepEqual([again.replayed, again.seq], [true, posted.seq]);
    await refused(post(alice, room, [], "after the removal", undefined));
    assert.deepEqual((await pullNow(watcher, room, watcher.attached.cursor, 20, Activity.Idle)).messages.map((message) => message.seq), [posted.seq]);
  });

  scenario("unarchive records a System message, attaches nobody again, and admits attach and join again with the acknowledged cursor", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const seen = await post(bob, room, [], "acknowledged", undefined);
    await pullNow(alice, room, seen.seq, 20, Activity.Idle);
    const administrator = await signIn(world, "administrator");
    await archive(administrator.client, room, true);
    const reopened = await archive(administrator.client, room, false);
    assert.deepEqual([reopened.room.archivedAt, reopened.room.archivedBy], [undefined, undefined]);
    const record = (await newest(bob.client, room, 1)).messages[0]!;
    assert.deepEqual([record.seq, record.kind, record.event, record.sender, record.senderKind, record.to, record.body],
      [reopened.room.lastSeq, MessageKind.System, SystemEvent.Unarchived, undefined, undefined, [], ""]);
    assert.ok((await rosterOf(bob.client, room)).every((participant) => participant.presence === Presence.Left), "nobody is attached again");
    const back = await alice.client.attach(new AttachRequest(room, alice.key, agentInfo(alice.key, "provider/model-1"), "worker", "", Accept.Room, undefined), never);
    assert.equal(back.cursor, seen.seq);
    await joined(world, "third", room);
  });

  scenario("archive is refused for a person who is not an administrator; an administrator who has joined archives without being the sender", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "first", room);
    await refused(archive(person.client, room, true));
    assert.equal((await requireEntry(person.client, room)).room.archivedAt, undefined);
    const administrator = await joined(world, "administrator", room);
    await say(administrator, room, [], "closing this room", undefined);
    await archive(administrator.client, room, true);
    const [closing, record] = (await newest(alice.client, room, 2)).messages;
    assert.deepEqual([record!.event, record!.sender, record!.senderKind], [SystemEvent.Archived, undefined, undefined]);
    assert.equal(record!.actor, closing!.actor, "the actor is the administrator's account");
  });
}
