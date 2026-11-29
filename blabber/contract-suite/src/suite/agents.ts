/**
 * Agent sessions with a bearer token: attach, post, pull, history, roster, detach. The pilot's cases, kept where
 * contract 0.2.0 kept the behaviour, the pilot's rules that 0.2.0 inherits (`blabber/README.md`), and rulings R1, R9,
 * R11, R13 and R21.
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import type { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { FAILURE_CODE, FAILURE_REASON } from "../client.ts";
import {
  aborted, agent, assertTimestamp, attachAgent, attachRequest, byCodePoint, clockOf, find, HARNESS, head, headsOf, isLeft, joined, never,
  newest, post, presenceOf, pullNow, pullsOf, pullWaiting, RATE_WINDOW_MS, reattach, refusedBecause, refusedWith, reported, requireEntry, rosterOf,
  type Scenario, seqs, sessionKey, signIn, unique,
} from "./world.ts";

const I32_MAX = 2 ** 31 - 1;
const MS_PER_SECOND = 1_000;
/** Longer than the about, topic and nick bounds of the pilot (`Syntax`). */
const TEXT_BOUND = 200;
const NICK_BOUND = 32;

export function agentCases(scenario: Scenario): void {
  scenario("attach creates the room and the participant; the handle is owner/nick, the cursor is the room head, and attach counts as being seen", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const participant = alice.attached.participant;
    assert.equal(alice.attached.room.id, room);
    assertTimestamp(alice.attached.room.createdAt);
    assert.equal(participant.nick, "worker");
    assert.equal(alice.handle, `${participant.owner}/worker`);
    assert.deepEqual([participant.kind, participant.displayName, participant.presence, participant.activity], [ParticipantKind.Agent, "", Presence.Online, Activity.Unknown]);
    assertTimestamp(participant.lastSeenAt);
    assert.equal(participant.ackedSeq, alice.attached.cursor);
    assert.deepEqual(reported(participant.agent), ["tester", "contract-host", "pi", alice.key.slice(3), "provider/model-1", "high"]);
    assert.equal(participant.about, "worker at work");
    assert.equal(alice.attached.cursor, alice.attached.room.lastSeq, "a new participant has no backlog");
    assert.ok(alice.attached.roster.some((member) => member.handle === alice.handle));
    const first = await post(alice, room, [], "before bob joined", undefined);
    assertTimestamp(first.createdAt);
    const bob = await agent(world, "second", room, "reviewer");
    assert.notEqual(bob.owner, alice.owner, "the two accounts are different owners");
    assert.equal(bob.attached.cursor, first.seq, "the cursor of a new participant is the head at that time");
    assert.deepEqual((await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages, []);
    assert.deepEqual(bob.attached.roster.map((member) => member.handle).sort(), [alice.handle, bob.handle].sort());
  });

  scenario("a participant created by attach is of kind agent, for an account of type human and of type agent", [], async (world, room) => {
    for (const [account, nick] of [["first", "person-agent"], ["service", "service-agent"]] as const) {
      const attached = await agent(world, account, room, nick);
      assert.equal(attached.attached.participant.kind, ParticipantKind.Agent);
      assert.equal(find(await rosterOf(attached.client, room), attached.handle).kind, ParticipantKind.Agent);
    }
  });

  scenario("attach refuses with invalid what is malformed and the nick human; the same request with admissible values is accepted", [], async (world, room) => {
    const client = world.token("first");
    const key = sessionKey();
    const id = key.slice(HARNESS.length + 1);
    const plain = new AgentInfo("", "", HARNESS, id, "", "");
    const attempt = (requestKey: string, nick: string, info: AgentInfo, about: string, topic: string | undefined): Promise<AttachResult> =>
      client.attach(new AttachRequest(room, requestKey, info, nick, about, Accept.Room, topic), never);
    await refusedWith(FAILURE_CODE.invalid, attempt(key, "human", plain, "", undefined));
    await refusedWith(FAILURE_CODE.invalid, attempt(`${HARNESS}:${id}-other`, "worker", plain, "", undefined));
    await refusedWith(FAILURE_CODE.invalid, attempt(`claude:${id}`, "worker", plain, "", undefined));
    await refusedWith(FAILURE_CODE.invalid, attempt(key, "n".repeat(NICK_BOUND + 1), plain, "", undefined));
    await refusedWith(FAILURE_CODE.invalid, attempt(key, "Worker", plain, "", undefined));
    await refusedWith(FAILURE_CODE.invalid, attempt(key, "worker", plain, "a".repeat(TEXT_BOUND + 1), undefined));
    await refusedWith(FAILURE_CODE.invalid, attempt(key, "worker", plain, "", "tab\there"));
    await refusedWith(FAILURE_CODE.invalid, attempt(key, "worker", new AgentInfo("two words", "", HARNESS, id, "", ""), "", undefined));
    await refusedWith(FAILURE_CODE.invalid, attempt(key, "worker", new AgentInfo("", "host_name", HARNESS, id, "", ""), "", undefined));
    await refusedWith(FAILURE_CODE.invalid, attempt(key, "worker", new AgentInfo("", "", HARNESS, id, "a model (x)", ""), "", undefined));
    await refusedWith(FAILURE_CODE.invalid, attempt(key, "worker", new AgentInfo("", "", HARNESS, id, "", "High"), "", undefined));
    await refusedWith(FAILURE_CODE.invalid, client.attach(new AttachRequest("Not A Room", key, plain, "worker", "", Accept.Room, undefined), never));
    const attached = await attempt(key, "n".repeat(NICK_BOUND), plain, "a".repeat(TEXT_BOUND), "t".repeat(TEXT_BOUND));
    assert.deepEqual(reported(attached.participant.agent), ["", "", "pi", id, "", ""], "empty values are admitted and kept");
  });

  scenario("a nick held by another active session of the account is conflict; the nick of a participant that left is free", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.nickTaken, agent(world, "first", room, "worker"));
    const other = await agent(world, "second", room, "worker");
    assert.notEqual(other.handle, alice.handle, "another account may use the same nick");
    await alice.client.detach(new DetachRequest(room, alice.key, undefined), never);
    const successor = await agent(world, "first", room, "worker");
    assert.equal(successor.handle, alice.handle);
    const roster = await rosterOf(successor.client, room);
    assert.deepEqual(roster.filter((participant) => participant.handle === alice.handle).map((participant) => participant.presence).sort(), [Presence.Left, Presence.Online].sort());
  });

  scenario("a session that attaches again after leaving takes the new nick and about, reports no activity yet, and has a fresh post limit", [], async (world, room, profile) => {
    const alice = await agent(world, "first", room, "worker");
    await agent(world, "second", room, "reviewer");
    await pullNow(alice, room, alice.attached.cursor, 20, Activity.Busy);
    for (let index = 0; index < profile.limits.postsPerMinute; index++) await post(alice, room, [], `message ${index}`, undefined);
    await refusedWith(FAILURE_CODE.rateLimited, post(alice, room, [], "one too many", undefined));
    await alice.client.detach(new DetachRequest(room, alice.key, undefined), never);
    const back = await reattach(alice, room, "renamed");
    assert.deepEqual([back.participant.handle, back.participant.nick, back.participant.about, back.participant.activity, back.participant.presence],
      [`${alice.owner}/renamed`, "renamed", "renamed again", Activity.Unknown, Presence.Online]);
    await post(alice, room, [], "message 0", undefined);
    await post(alice, room, [], "after attaching again", undefined);
  });

  scenario("detach: one that already left succeeds again; a session key or handle that names no participant is not-found", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    await agent(world, "second", room, "reviewer");
    assert.equal((await alice.client.detach(new DetachRequest(room, alice.key, undefined), never)).ok, true);
    assert.equal((await alice.client.detach(new DetachRequest(room, alice.key, undefined), never)).ok, true);
    assert.equal((await alice.client.detach(new DetachRequest(room, undefined, alice.handle), never)).ok, true);
    await refusedWith(FAILURE_CODE.notFound, alice.client.detach(new DetachRequest(room, sessionKey(), undefined), never));
    await refusedWith(FAILURE_CODE.notFound, alice.client.detach(new DetachRequest(room, undefined, `${alice.owner}/nobody`), never));
    await refusedWith(FAILURE_CODE.notFound, alice.client.detach(new DetachRequest(unique("room"), alice.key, undefined), never));
  });

  scenario("detach needs exactly one of a session key and a handle; a token detaches any participant of its own account and no other account's", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const aliceTwo = await agent(world, "first", room, "helper");
    const bob = await agent(world, "second", room, "reviewer");
    await refusedWith(FAILURE_CODE.invalid, alice.client.detach(new DetachRequest(room, undefined, undefined), never));
    await refusedWith(FAILURE_CODE.invalid, alice.client.detach(new DetachRequest(room, alice.key, alice.handle), never));
    await refusedWith(FAILURE_CODE.forbidden, alice.client.detach(new DetachRequest(room, undefined, bob.handle), never));
    assert.equal(isLeft(await rosterOf(alice.client, room), bob.handle), false, "the refused detach left bob attached");
    assert.equal((await alice.client.detach(new DetachRequest(room, undefined, aliceTwo.handle), never)).ok, true);
    assert.ok(isLeft(await rosterOf(bob.client, room), aliceTwo.handle));
    await refusedWith(FAILURE_CODE.forbidden, pullNow(aliceTwo, room, 0, 20, Activity.Idle));
  });

  scenario("a room message gets the next sequence number and reaches every other participant, ordered by handle; its actor is the sender's account", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const zed = await agent(world, "third", room, "zed");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "second", room, "infra");
    const first = await post(alice, room, [], "migration 0042 is merged", undefined);
    const second = await post(alice, room, [], "rebasing is safe", first.seq);
    assert.equal(second.seq, first.seq + 1);
    assert.equal(first.replayed, false);
    assert.deepEqual(first.recipients.map((recipient) => recipient.handle), [bob.handle, carol.handle, zed.handle].sort(byCodePoint));
    const pulled = await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => [message.seq, message.sender, message.senderKind, message.event, message.actor, message.body, message.to, message.kind, message.room, message.replyTo]), [
      [first.seq, alice.handle, ParticipantKind.Agent, undefined, alice.owner, "migration 0042 is merged", [], MessageKind.Chat, room, undefined],
      [second.seq, alice.handle, ParticipantKind.Agent, undefined, alice.owner, "rebasing is safe", [], MessageKind.Chat, room, first.seq],
    ]);
    assert.equal(pulled.omitted, 0);
    assert.equal(pulled.next, second.seq);
    assert.equal(pulled.messages[0]!.createdAt, first.createdAt);
    const third = await post(carol, room, [], "and the dashboards are green", undefined);
    assert.equal((await newest(bob.client, room, 1)).messages[0]!.actor, carol.owner);
    assert.deepEqual(seqs((await pullNow(alice, room, alice.attached.cursor, 20, Activity.Idle)).messages), [third.seq], "a participant does not receive its own messages");
    assert.deepEqual((await pullNow(bob, room, third.seq, 20, Activity.Idle)).messages, [], "nothing above the returned cursor");
  });

  scenario("a direct message reaches only its recipients, in the order the sender gave without repetitions, and next passes it for everyone else", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const dave = await agent(world, "third", room, "auditor");
    const direct = await post(alice, room, [dave.handle, bob.handle, dave.handle], "which commit?", undefined);
    assert.deepEqual(direct.recipients.map((recipient) => recipient.handle), [dave.handle, bob.handle]);
    const forBob = await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(forBob.messages.map((message) => [message.seq, message.to]), [[direct.seq, [dave.handle, bob.handle]]]);
    const forCarol = await pullNow(carol, room, carol.attached.cursor, 20, Activity.Idle);
    assert.deepEqual([forCarol.messages, forCarol.next], [[], direct.seq], "the cursor moves past a message the caller may not see");
  });

  scenario("an unknown or departed recipient is invalid, naming the room's active handles, and nothing is sent", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const gone = await agent(world, "second", room, "gone");
    await gone.client.detach(new DetachRequest(room, gone.key, undefined), never);
    const unknown = await refusedBecause(FAILURE_CODE.invalid, FAILURE_REASON.recipientNotActive, post(alice, room, [`${bob.owner}/nobody`], "hello?", undefined));
    assert.ok(unknown.detail.includes(bob.handle) && unknown.detail.includes(alice.handle), unknown.detail);
    await refusedBecause(FAILURE_CODE.invalid, FAILURE_REASON.recipientNotActive, post(alice, room, [gone.handle], "are you still there?", undefined));
    await refusedWith(FAILURE_CODE.invalid, post(alice, room, ["Not/A Handle"], "malformed", undefined));
    assert.deepEqual((await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages, []);
  });

  scenario("post refuses an empty body or one with NUL, a body beyond the limit, too many recipients, the sender itself, a malformed request id and an identical body, and stores none", [], async (world, room, profile) => {
    const limits = profile.limits;
    const alice = await agent(world, "first", room, "worker");
    const crowd: string[] = [];
    for (let index = 0; index <= limits.recipients; index++) crowd.push((await agent(world, "second", room, `listener-${index}`)).handle);
    const start = await head(alice.client, room);
    await refusedWith(FAILURE_CODE.invalid, post(alice, room, [], "", undefined));
    await refusedWith(FAILURE_CODE.invalid, post(alice, room, [], "a\u0000b", undefined));
    await refusedWith(FAILURE_CODE.tooLarge, post(alice, room, [], "x".repeat(limits.bodyBytes + 1), undefined));
    await refusedWith(FAILURE_CODE.tooLarge, post(alice, room, [], "é".repeat(limits.bodyBytes / 2) + "x", undefined));
    await refusedWith(FAILURE_CODE.invalid, post(alice, room, crowd, "to too many", undefined));
    await refusedWith(FAILURE_CODE.invalid, post(alice, room, [alice.handle], "to myself", undefined));
    await refusedWith(FAILURE_CODE.invalid, post(alice, room, [crowd[0]!, alice.handle], "to a listener and myself", undefined));
    await refusedWith(FAILURE_CODE.invalid, alice.client.post(new PostRequest(room, alice.key, [], "long id", undefined, "r".repeat(129)), never));
    await refusedWith(FAILURE_CODE.invalid, alice.client.post(new PostRequest(room, alice.key, [], "empty id", undefined, ""), never));
    assert.equal(await head(alice.client, room), start, "a refused post stores nothing");
    const largest = await post(alice, room, [], "y".repeat(limits.bodyBytes), undefined);
    const widest = await post(alice, room, crowd.slice(0, limits.recipients), "to as many as allowed", undefined);
    assert.equal(widest.recipients.length, limits.recipients);
    const once = await post(alice, room, [], "said once", undefined);
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.duplicateBody, post(alice, room, [], "said once", undefined));
    assert.deepEqual([largest.seq, widest.seq, once.seq], [start + 1, start + 2, start + 3]);
    assert.equal(await head(alice.client, room), once.seq);
  });

  scenario("posts beyond the limit per minute are rate-limited with Retry-After", [], async (world, room, profile) => {
    const alice = await agent(world, "first", room, "worker");
    await agent(world, "second", room, "reviewer");
    for (let index = 0; index < profile.limits.postsPerMinute; index++) await post(alice, room, [], `within the limit ${index}`, undefined);
    const limited = await refusedWith(FAILURE_CODE.rateLimited, post(alice, room, [], "beyond the limit", undefined));
    assert.ok(limited.retryAfterMs !== null && limited.retryAfterMs >= 1_000 && limited.retryAfterMs <= RATE_WINDOW_MS, `Retry-After ${limited.retryAfterMs}`);
  });

  scenario("the post limit frees a slot when the oldest post leaves the minute, and an identical body is admitted after the duplicate window", ["clock"], async (world, room, profile) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    await post(alice, room, [], "message 0", undefined);
    await clock.advance(1_000);
    for (let index = 1; index < profile.limits.postsPerMinute; index++) await post(alice, room, [], `message ${index}`, undefined);
    await refusedWith(FAILURE_CODE.rateLimited, post(alice, room, [], "too soon", undefined));
    await clock.advance(RATE_WINDOW_MS - 1_000 - 1);
    await refusedWith(FAILURE_CODE.rateLimited, post(alice, room, [], "still too soon", undefined));
    await clock.advance(1);
    await post(alice, room, [], "the first slot is free", undefined);
    await clock.advance(Math.max(profile.limits.duplicateWindowMs, RATE_WINDOW_MS));
    await post(alice, room, [bob.handle], "message 1", undefined);
  });

  scenario("a room at its limit of active participants refuses attach and join with conflict until one leaves", ["browsers"], async (world, room, profile) => {
    const owners = ["first", "second", "third", "service"] as const;
    const members = [];
    for (let index = 0; index < profile.limits.participantsPerRoom; index++) {
      members.push(await agent(world, owners[index % owners.length]!, room, `member-${index}`));
    }
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomFull, agent(world, "administrator", room, "one-too-many"));
    const person = await signIn(world, "administrator");
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomFull, person.client.join(new JoinRequest(room, "", undefined), never));
    const first = members[0]!;
    assert.equal((await reattach(first, room, "member-0")).participant.handle, first.handle, "an active session attaches again");
    await first.client.detach(new DetachRequest(room, first.key, undefined), never);
    await person.client.join(new JoinRequest(room, "", undefined), never);
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomFull, reattach(first, room, "member-0"));
  });

  scenario("replyTo must name a message the sender's account may see", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const aliceTwo = await agent(world, "first", room, "second-worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const others = await post(bob, room, [carol.handle], "between bob and carol", undefined);
    const toAccount = await post(bob, room, [aliceTwo.handle], "to alice's other session", undefined);
    await refusedWith(FAILURE_CODE.invalid, post(alice, room, [], "a reply to what I cannot see", others.seq));
    await refusedWith(FAILURE_CODE.invalid, post(alice, room, [], "a reply to nothing", toAccount.seq + 5));
    await refusedWith(FAILURE_CODE.invalid, post(alice, room, [], "a reply to zero", 0));
    // A session of a party's account may reply; to a direct message only directly to its parties (ruling R14).
    const reply = await post(alice, room, [bob.handle], "a reply to my account's direct message", toAccount.seq);
    const read = await pullNow(bob, room, toAccount.seq, 20, Activity.Idle);
    assert.deepEqual(read.messages.map((message) => [message.seq, message.replyTo]), [[reply.seq, toAccount.seq]]);
  });

  scenario("a request id replays the stored outcome, recipients and outlooks as they were; request ids are per sender", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    await pullNow(bob, room, bob.attached.cursor, 20, Activity.Busy);
    const directId = unique("request");
    const roomId = unique("request");
    const direct = await alice.client.post(new PostRequest(room, alice.key, [bob.handle], "once to bob", undefined, directId), never);
    const toRoom = await alice.client.post(new PostRequest(room, alice.key, [], "once to the room", undefined, roomId), never);
    assert.deepEqual(direct.recipients.map((recipient) => [recipient.handle, recipient.outlook]), [[bob.handle, Outlook.Busy]]);
    // The state the outlooks came from changes before the replays.
    await pullNow(bob, room, toRoom.seq, 20, Activity.Idle);
    await agent(world, "third", room, "latecomer");
    const directAgain = await alice.client.post(new PostRequest(room, alice.key, [bob.handle], "once to bob", undefined, directId), never);
    const roomAgain = await alice.client.post(new PostRequest(room, alice.key, [], "once to the room", undefined, roomId), never);
    assert.deepEqual(directAgain.toJSON(), direct.with({ replayed: true }).toJSON());
    assert.deepEqual(roomAgain.toJSON(), toRoom.with({ replayed: true }).toJSON());
    // Another sender's request with the same id is its own post.
    const bobs = await bob.client.post(new PostRequest(room, bob.key, [], "bob's own", undefined, directId), never);
    assert.deepEqual([bobs.replayed, bobs.seq], [false, toRoom.seq + 1]);
    assert.deepEqual(seqs((await pullNow(carol, room, carol.attached.cursor, 20, Activity.Idle)).messages), [toRoom.seq, bobs.seq]);
  });

  scenario("a long poll returns a message posted around it, exactly once", [], async (world, room, profile) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const waiting = pullWaiting(bob, room, bob.attached.cursor, profile.limits.pullMaxWaitMs, Activity.Idle, never);
    const posted = await post(alice, room, [bob.handle], "are you there?", undefined);
    const pulled = await waiting;
    assert.deepEqual([seqs(pulled.messages), pulled.next], [[posted.seq], posted.seq]);
    assert.deepEqual((await pullNow(bob, room, pulled.next, 20, Activity.Idle)).messages, [], "nothing is delivered twice");
  });

  scenario("a waiting pull is woken by a post for the caller and answers at once", ["pulls"], async (world, room, profile) => {
    const pulls = pullsOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const waiting = pullWaiting(bob, room, bob.attached.cursor, profile.limits.pullMaxWaitMs, Activity.Idle, never);
    await pulls.armed(1);
    const posted = await post(alice, room, [bob.handle], "are you there?", undefined);
    assert.equal(pulls.waiting(), 0, "the post ended the wait");
    const pulled = await waiting;
    assert.deepEqual([seqs(pulled.messages), pulled.next], [[posted.seq], posted.seq]);
  });

  scenario("an aborted waiting pull is rejected with aborted and leaves no waiter", ["pulls"], async (world, room, profile) => {
    const pulls = pullsOf(world);
    const bob = await agent(world, "second", room, "reviewer");
    const controller = new AbortController();
    const waiting = pullWaiting(bob, room, bob.attached.cursor, profile.limits.pullMaxWaitMs, Activity.Idle, controller.signal);
    await pulls.armed(1);
    controller.abort();
    await aborted(waiting);
    const gone = new AbortController();
    gone.abort();
    await aborted(pullWaiting(bob, room, 0, 0, Activity.Idle, gone.signal));
    // Over HTTP the server learns of the abort when the connection closes.
    await pulls.drained();
  });

  scenario("the sender learns each recipient's outlook from the activity it reported; a session that has not pulled is Unknown", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const fresh = await post(alice, room, [bob.handle], "before bob pulled", undefined);
    assert.equal(fresh.recipients[0]?.outlook, Outlook.Unknown);
    const outlookAfter = async (activity: Activity): Promise<Outlook | undefined> => {
      await pullNow(bob, room, bob.attached.cursor, 1, activity);
      return (await post(alice, room, [bob.handle], `to a ${activity} session`, undefined)).recipients[0]?.outlook;
    };
    assert.equal(await outlookAfter(Activity.Busy), Outlook.Busy);
    assert.equal(await outlookAfter(Activity.Idle), Outlook.Idle);
    assert.equal(await outlookAfter(Activity.IdleNoWake), Outlook.IdleNoWake);
    assert.equal(await outlookAfter(Activity.BlockedOnUser), Outlook.BlockedOnUser);
    assert.equal(await outlookAfter(Activity.IdleHeld), Outlook.Held);
    assert.equal(await outlookAfter(Activity.IdleBudgetSpent), Outlook.BudgetSpent, "another account's message restores no budget");
    assert.equal(await outlookAfter(Activity.Unknown), Outlook.Unknown);
  });

  scenario("a session not seen within the presence window is away, and its outlook is Away", ["clock"], async (world, room, profile) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    await pullNow(bob, room, bob.attached.cursor, 1, Activity.Idle);
    await clock.advance(profile.limits.presenceWindowMs);
    assert.equal(presenceOf(await rosterOf(alice.client, room), bob.handle), Presence.Online, "seen exactly a window ago");
    await clock.advance(1);
    assert.equal(presenceOf(await rosterOf(alice.client, room), bob.handle), Presence.Away);
    assert.equal((await post(alice, room, [bob.handle], "are you there?", undefined)).recipients[0]?.outlook, Outlook.Away);
    await pullNow(bob, room, 0, 1, Activity.Idle);
    assert.equal(presenceOf(await rosterOf(alice.client, room), bob.handle), Presence.Online);
  });

  scenario("every timestamp has exactly three fraction digits, also at a whole second", ["clock"], async (world, room) => {
    const clock = clockOf(world);
    const alice = await agent(world, "first", room, "worker");
    const created = Date.parse(alice.attached.room.createdAt);
    await clock.advance((MS_PER_SECOND - (created % MS_PER_SECOND)) % MS_PER_SECOND);
    const bob = await agent(world, "second", room, "reviewer");
    const posted = await post(alice, room, [], "at a whole second", undefined);
    const whole = posted.createdAt;
    assert.ok(whole.endsWith(".000Z"), `a whole second keeps its three digits, got ${whole}`);
    const atWhole = [
      find(bob.attached.roster, bob.handle).lastSeenAt, ...(await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages.map((message) => message.createdAt),
      ...(await newest(alice.client, room, 20)).messages.map((message) => message.createdAt), (await requireEntry(alice.client, room)).lastVisibleAt,
    ];
    assert.deepEqual(atWhole, [whole, whole, whole, whole]);
    const all = [alice.attached.room.createdAt, ...(await rosterOf(alice.client, room)).map((participant) => participant.lastSeenAt)];
    for (const stamp of all) assertTimestamp(stamp);
    await clock.advance(10);
    const later = await post(bob, room, [], "ten milliseconds later", undefined);
    assert.equal(Date.parse(later.createdAt) - Date.parse(whole), 10);
    assert.ok(later.createdAt.endsWith("0.010Z"), later.createdAt);
  });

  scenario("a session that accepts only its own account receives nothing from others, and they are told", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await attachAgent(world, "second", room, "reviewer", Accept.Own, undefined);
    const carol = await agent(world, "second", room, "infra");
    assert.equal(bob.attached.participant.accept, Accept.Own);
    await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle);
    const foreign = await post(alice, room, [bob.handle], "from another owner", undefined);
    assert.equal(foreign.recipients[0]?.outlook, Outlook.NotAccepting);
    await post(alice, room, [], "to the room from another owner", undefined);
    const own = await post(carol, room, [bob.handle], "from the same owner", undefined);
    assert.equal(own.recipients[0]?.outlook, Outlook.Idle);
    const pulled = await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => message.body), ["from the same owner"]);
    assert.equal(pulled.next, own.seq, "next passes what the policy kept out");
    const again = await bob.client.attach(attachRequest(room, bob.key, "reviewer", Accept.Room, undefined), never);
    assert.deepEqual([again.participant.accept, again.participant.handle], [Accept.Room, bob.handle]);
    const later = await post(alice, room, [bob.handle], "admitted now", undefined);
    assert.notEqual(later.recipients[0]?.outlook, Outlook.NotAccepting);
  });

  scenario("a returning participant gets the sequence it acknowledged as its cursor", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const first = await post(alice, room, [], "one", undefined);
    await post(alice, room, [], "two", undefined);
    await pullNow(bob, room, first.seq, 20, Activity.Idle);
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    const third = await post(alice, room, [], "three, while bob was away", undefined);
    assert.deepEqual(third.recipients, [], "a detached participant is no recipient");
    const back = await reattach(bob, room, "reviewer");
    assert.deepEqual([back.cursor, back.participant.handle], [first.seq, bob.handle]);
    assert.deepEqual((await pullNow(bob, room, back.cursor, 20, Activity.Idle)).messages.map((message) => message.body), ["two", "three, while bob was away"]);
  });

  scenario("history pages the visible messages below a sequence number, oldest first, and next equals head", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const posted: number[] = [];
    for (let index = 0; index < 5; index++) posted.push((await post(alice, room, [], `room ${index}`, undefined)).seq);
    const direct = await post(bob, room, [alice.handle], "direct to alice", undefined);
    const latest = await newest(alice.client, room, 3);
    assert.deepEqual([seqs(latest.messages), latest.head, latest.next], [[posted[3], posted[4], direct.seq], direct.seq, direct.seq]);
    const older = await alice.client.history(new HistoryRequest(room, posted[3], undefined, 2, false), never);
    assert.deepEqual([seqs(older.messages), older.head, older.next], [[posted[1], posted[2]], direct.seq, direct.seq]);
    assert.deepEqual((await alice.client.history(new HistoryRequest(room, posted[0], undefined, 5, false), never)).messages, []);
    const carol = await agent(world, "first", room, "late");
    const dave = await agent(world, "second", room, "later");
    assert.deepEqual(seqs((await newest(carol.client, room, 50)).messages), [...posted, direct.seq], "the account of a recipient sees the direct message");
    assert.equal((await newest(dave.client, room, 50)).messages.length, 6, "and so does the account of its sender");
  });

  scenario("the roster lists the participants with what they reported, and those that left as Left", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await attachAgent(world, "second", room, "reviewer", Accept.Own, undefined);
    const acknowledged = await post(alice, room, [], "something to acknowledge", undefined);
    await pullNow(bob, room, acknowledged.seq, 20, Activity.Busy);
    const roster = await alice.client.roster(new RosterRequest(room), never);
    assert.equal(roster.room.id, room);
    const row = find(roster.participants, bob.handle);
    assert.deepEqual([row.nick, row.about, row.activity, row.accept, row.presence, row.kind, row.ackedSeq],
      ["reviewer", "reviewer at work", Activity.Busy, Accept.Own, Presence.Online, ParticipantKind.Agent, acknowledged.seq]);
    assertTimestamp(row.lastSeenAt);
    assert.deepEqual(reported(row.agent), ["tester", "contract-host", "pi", bob.key.slice(3), "provider/model-1", "high"]);
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    assert.equal(presenceOf(await rosterOf(alice.client, room), bob.handle), Presence.Left);
  });

  scenario("post and pull without the caller's active session are forbidden, also in a room that does not exist; history and roster of a room the account is not in are not-found", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const stranger = world.token("second");
    const key = sessionKey();
    const nowhere = unique("room");
    for (const id of [room, nowhere]) {
      await refusedWith(FAILURE_CODE.forbidden, stranger.post(new PostRequest(id, key, [], "let me in", undefined, unique("request")), never));
      await refusedWith(FAILURE_CODE.forbidden, stranger.pull(new PullRequest(id, key, 0, 20, 0, Activity.Idle), never));
      await refusedWith(FAILURE_CODE.notFound, newest(stranger, id, 20));
      await refusedWith(FAILURE_CODE.notFound, stranger.roster(new RosterRequest(id), never));
    }
    await alice.client.detach(new DetachRequest(room, alice.key, undefined), never);
    await refusedWith(FAILURE_CODE.forbidden, post(alice, room, [], "after leaving", undefined));
    await refusedWith(FAILURE_CODE.forbidden, pullNow(alice, room, 0, 20, Activity.Idle));
  });

  scenario("a message carries its sender's identification as it was when the message was posted", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const before = await post(alice, room, [], "with the first model", undefined);
    const changed = new AgentInfo("", "", HARNESS, alice.key.slice(3), "provider/model-2", "");
    const again = await alice.client.attach(new AttachRequest(room, alice.key, changed, "worker", "worker at work", Accept.Room, undefined), never);
    assert.equal(again.participant.handle, alice.handle);
    assert.deepEqual(reported(again.participant.agent), ["", "", "pi", alice.key.slice(3), "provider/model-2", ""]);
    const after = await post(alice, room, [], "with the second model", undefined);
    const pulled = await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => [message.seq, ...reported(message.agent)]), [
      [before.seq, "tester", "contract-host", "pi", alice.key.slice(3), "provider/model-1", "high"],
      [after.seq, "", "", "pi", alice.key.slice(3), "provider/model-2", ""],
    ]);
    assert.deepEqual((await newest(bob.client, room, 20)).messages.map((message) => message.agent?.model), ["provider/model-1", "provider/model-2"]);
    assert.equal(find(await rosterOf(bob.client, room), alice.handle).agent?.model, "provider/model-2");
  });

  scenario("limits, cursors and sequence numbers out of range, and a malformed room id, are invalid", ["browsers"], async (world, room, profile) => {
    const limits = profile.limits;
    const alice = await agent(world, "first", room, "worker");
    const person = await joined(world, "second", room);
    const pull = (after: number, limit: number, waitMs: number) => alice.client.pull(new PullRequest(room, alice.key, after, limit, waitMs, Activity.Idle), never);
    const history = (before: number | undefined, after: number | undefined, limit: number) => alice.client.history(new HistoryRequest(room, before, after, limit, false), never);
    for (const [after, limit, waitMs] of [[0, 0, 0], [0, limits.pullMaxLimit + 1, 0], [0, 1, -1], [0, 1, limits.pullMaxWaitMs + 1], [-1, 1, 0]] as const) {
      await refusedWith(FAILURE_CODE.invalid, pull(after, limit, waitMs));
    }
    await pull(0, limits.pullMaxLimit, 0);
    for (const [before, after, limit] of [[undefined, undefined, 0], [undefined, undefined, limits.historyMaxLimit + 1], [0, undefined, 1], [undefined, -1, 1], [1, 0, 1]] as const) {
      await refusedWith(FAILURE_CODE.invalid, history(before, after, limit));
    }
    await history(undefined, undefined, limits.historyMaxLimit);
    await refusedWith(FAILURE_CODE.invalid, person.client.readMark(new MarkReadRequest(room, -1), never));
    await refusedWith(FAILURE_CODE.invalid, newest(alice.client, "Not A Room", 1));
  });

  scenario("nothing a client receives shares state with the service", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const requestId = unique("request");
    const recipients = [bob.handle];
    const request = new PostRequest(room, alice.key, recipients, "to bob only", undefined, requestId);
    const posted = await alice.client.post(request, never);
    recipients.push(carol.handle);
    posted.recipients.length = 0;
    const read = await newest(bob.client, room, 1);
    read.messages[0]!.to.length = 0;
    (await rosterOf(bob.client, room)).length = 0;
    assert.deepEqual((await newest(bob.client, room, 1)).messages[0]!.to, [bob.handle]);
    assert.deepEqual((await newest(carol.client, room, 5)).messages, [], "the direct message stays direct");
    const replay = await alice.client.post(new PostRequest(room, alice.key, [bob.handle], "to bob only", undefined, requestId), never);
    assert.deepEqual(replay.recipients.map((recipient) => recipient.handle), [bob.handle]);
    assert.equal((await rosterOf(carol.client, room)).length, 3);
  });

  scenario("a room whose sequence is exhausted refuses with conflict whatever would append, and changes nothing", ["heads", "browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const administrator = await signIn(world, "administrator");
    headsOf(world).setHead(room, I32_MAX - 1);
    const last = await post(alice, room, [], "the last message", undefined);
    assert.equal(last.seq, I32_MAX);
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.sequenceExhausted, post(alice, room, [], "one more", undefined));
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.sequenceExhausted, administrator.client.archive(new ArchiveRequest(room, true), never));
    const entry = await requireEntry(alice.client, room);
    assert.deepEqual([entry.room.archivedAt, entry.room.lastSeq], [undefined, I32_MAX]);
    assert.equal(isLeft(await rosterOf(alice.client, room), alice.handle), false, "a refused archive detaches nobody");
    const key = sessionKey();
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.sequenceExhausted, world.token("second").attach(attachRequest(room, key, "newcomer", Accept.Room, "a new topic"), never));
    const person = await signIn(world, "third");
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.sequenceExhausted, person.client.join(new JoinRequest(room, "", "another topic"), never));
    const roster = await rosterOf(alice.client, room);
    assert.deepEqual(roster.map((participant) => participant.handle), [alice.handle]);
    assert.equal((await requireEntry(alice.client, room)).room.topic, "");
  });
}

