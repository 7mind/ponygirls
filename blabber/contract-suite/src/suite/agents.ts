/**
 * Agent sessions with a bearer token: attach, post, pull, history, roster, detach by session key. The pilot's cases,
 * kept where contract 0.2.0 kept the behaviour, and the rules that 0.2.0 adds for them.
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import type { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { CLIENT_CODE, FAILURE_CODE } from "../client.ts";
import {
  agent, agentInfo, attachAgent, find, HARNESS, head, isGone, LONG_WAIT_MS, never, newest, post, pullNow, refused, refusedWith,
  reported, rosterOf, type Scenario, sessionKey, unique,
} from "./world.ts";

/** The UTF-8 size limit of a body (design, section 7.6). */
const BODY_LIMIT_BYTES = 8 * 1024;
/** Recipients of one direct message (design, section 7.6). */
const RECIPIENT_LIMIT = 16;

export function agentCases(scenario: Scenario): void {
  scenario("attach creates the room and the participant; the handle is owner/nick and the cursor is the room head", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const participant = alice.attached.participant;
    assert.equal(alice.attached.room.id, room);
    assert.equal(participant.nick, "worker");
    assert.equal(alice.handle, `${participant.owner}/worker`);
    assert.equal(participant.kind, ParticipantKind.Agent);
    assert.equal(participant.displayName, "", "an agent has no display name");
    assert.ok(participant.ackedSeq !== undefined, "an agent's acknowledged sequence is present");
    assert.deepEqual(reported(participant.agent), ["tester", "contract-host", "pi", alice.key.slice(3), "provider/model-1", "high"]);
    assert.equal(participant.about, "worker at work");
    assert.equal(alice.attached.cursor, alice.attached.room.lastSeq, "a new participant has no backlog");
    assert.ok(alice.attached.roster.some((member) => member.handle === alice.handle));
    const first = await post(alice, room, [], "before bob joined", undefined);
    const bob = await agent(world, "second", room, "reviewer");
    assert.notEqual(bob.owner, alice.owner, "the two accounts are different owners");
    assert.equal(bob.attached.cursor, first.seq, "the cursor of a new participant is the head at that time");
    assert.deepEqual((await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages, []);
    assert.deepEqual(bob.attached.roster.map((member) => member.handle).sort(), [alice.handle, bob.handle].sort());
  });

  scenario("a participant created by attach is of kind agent, whatever its account's type", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    assert.equal(alice.attached.participant.kind, ParticipantKind.Agent);
    assert.equal(alice.attached.roster.find((participant) => participant.handle === alice.handle)?.kind, ParticipantKind.Agent);
    assert.equal(find(await rosterOf(alice.client, room), alice.handle).kind, ParticipantKind.Agent);
  });

  scenario("attach refuses the nick human, a session key that is not harness:sessionId, and values outside the identification patterns", async (world, room) => {
    const client = world.token("first");
    const key = sessionKey();
    const id = key.slice(HARNESS.length + 1);
    const attempt = (requestKey: string, nick: string, info: AgentInfo): Promise<AttachResult> =>
      client.attach(new AttachRequest(room, requestKey, info, nick, "", Accept.Room, undefined), never);
    const plain = new AgentInfo("", "", HARNESS, id, "", "");
    await refused(attempt(key, "human", plain));
    await refusedWith(FAILURE_CODE.invalid, attempt(`${HARNESS}:${id}-other`, "worker", plain));
    await refusedWith(FAILURE_CODE.invalid, attempt(`claude:${id}`, "worker", plain));
    await refused(attempt(key, "worker", new AgentInfo("two words", "", HARNESS, id, "", "")));
    await refused(attempt(key, "worker", new AgentInfo("", "host_name", HARNESS, id, "", "")));
    await refused(attempt(key, "worker", new AgentInfo("", "", HARNESS, id, "a model (x)", "")));
    await refused(attempt(key, "worker", new AgentInfo("", "", HARNESS, id, "", "High")));
    // The same request with admissible values is accepted, and the identification is kept as reported.
    const attached = await attempt(key, "worker", plain);
    assert.equal(attached.participant.nick, "worker");
    assert.deepEqual(reported(attached.participant.agent), ["", "", "pi", id, "", ""], "empty values are admitted and kept");
  });

  scenario("a second session of one account cannot take a nick that is in use in the room", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    await refused(agent(world, "first", room, "worker"));
    // Another account may use the same nick: handles differ by owner.
    const other = await agent(world, "second", room, "worker");
    assert.notEqual(other.handle, alice.handle);
  });

  scenario("a room message gets the next sequence number and reaches every other participant, not its sender", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "second", room, "infra");
    const first = await post(alice, room, [], "migration 0042 is merged", undefined);
    const second = await post(alice, room, [], "rebasing is safe", first.seq);
    assert.equal(second.seq, first.seq + 1);
    assert.equal(first.replayed, false);
    assert.deepEqual(first.recipients.map((recipient) => recipient.handle).sort(), [bob.handle, carol.handle].sort());
    const pulled = await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => [message.seq, message.sender, message.senderKind, message.event, message.body, message.to, message.kind, message.room, message.replyTo]), [
      [first.seq, alice.handle, ParticipantKind.Agent, undefined, "migration 0042 is merged", [], MessageKind.Chat, room, undefined],
      [second.seq, alice.handle, ParticipantKind.Agent, undefined, "rebasing is safe", [], MessageKind.Chat, room, first.seq],
    ]);
    assert.equal(pulled.omitted, 0);
    assert.equal(pulled.next, second.seq);
    assert.equal(pulled.messages[0]!.createdAt, first.createdAt);
    // actor is the account that posted: the same for two messages of one account, another for another account's.
    const third = await post(carol, room, [], "and the dashboards are green", undefined);
    const all = (await newest(bob.client, room, 3)).messages;
    assert.equal(all[0]!.actor, all[1]!.actor);
    assert.notEqual(all[0]!.actor, all[2]!.actor);
    assert.notEqual(all[0]!.actor, "");
    assert.equal(all[2]!.seq, third.seq);
    assert.deepEqual((await pullNow(alice, room, alice.attached.cursor, 20, Activity.Idle)).messages.map((message) => message.seq), [third.seq],
      "a participant does not receive its own messages");
    assert.deepEqual((await pullNow(bob, room, third.seq, 20, Activity.Idle)).messages, [], "nothing above the returned cursor");
  });

  scenario("a direct message reaches only its recipients, and next passes it for everyone else", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const direct = await post(alice, room, [bob.handle], "which commit?", undefined);
    assert.deepEqual(direct.recipients.map((recipient) => recipient.handle), [bob.handle]);
    const forBob = await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(forBob.messages.map((message) => [message.seq, message.to]), [[direct.seq, [bob.handle]]]);
    const forCarol = await pullNow(carol, room, carol.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(forCarol.messages, []);
    assert.equal(forCarol.next, direct.seq, "the cursor moves past a message the caller may not see");
  });

  scenario("an unknown recipient fails the post and nothing is sent", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    await refused(post(alice, room, [`${bob.owner}/nobody`], "hello?", undefined));
    assert.deepEqual((await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages, []);
  });

  scenario("post refuses an oversized body, more than 16 recipients, the sender itself and an identical body within 60 s, and stores none of them", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const crowd = [];
    for (let index = 0; index <= RECIPIENT_LIMIT; index++) crowd.push((await agent(world, "second", room, `listener-${index}`)).handle);
    const start = await head(alice.client, room);
    await refused(post(alice, room, [], "x".repeat(BODY_LIMIT_BYTES + 1), undefined));
    await refused(post(alice, room, [], "é".repeat(BODY_LIMIT_BYTES / 2) + "x", undefined));
    await refused(post(alice, room, crowd, "to too many", undefined));
    await refused(post(alice, room, [alice.handle], "to myself", undefined));
    await refused(post(alice, room, [crowd[0]!, alice.handle], "to a listener and myself", undefined));
    assert.equal(await head(alice.client, room), start, "a refused post stores nothing");
    const largest = await post(alice, room, [], "y".repeat(BODY_LIMIT_BYTES), undefined);
    const widest = await post(alice, room, crowd.slice(0, RECIPIENT_LIMIT), "to as many as allowed", undefined);
    assert.equal(widest.recipients.length, RECIPIENT_LIMIT);
    const once = await post(alice, room, [], "said once", undefined);
    await refused(post(alice, room, [], "said once", undefined));
    assert.deepEqual([largest.seq, widest.seq, once.seq], [start + 1, start + 2, start + 3]);
    assert.equal(await head(alice.client, room), once.seq);
  });

  scenario("replyTo must name a message the sender's account may see", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const aliceTwo = await agent(world, "first", room, "second-worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await agent(world, "third", room, "infra");
    const others = await post(bob, room, [carol.handle], "between bob and carol", undefined);
    const toAccount = await post(bob, room, [aliceTwo.handle], "to alice's other session", undefined);
    await refused(post(alice, room, [], "a reply to what I cannot see", others.seq));
    await refused(post(alice, room, [], "a reply to nothing", toAccount.seq + 5));
    // A room message may reply to a direct message that the sender's account is a party to.
    const reply = await post(alice, room, [], "a reply to my account's direct message", toAccount.seq);
    const read = await pullNow(bob, room, toAccount.seq, 20, Activity.Idle);
    assert.deepEqual(read.messages.map((message) => [message.seq, message.replyTo]), [[reply.seq, toAccount.seq]]);
  });

  scenario("the same request id replays the original outcome and sends nothing again", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const requestId = unique("request");
    const original = await alice.client.post(new PostRequest(room, alice.key, [], "once", undefined, requestId), never);
    const replay = await alice.client.post(new PostRequest(room, alice.key, [], "once", undefined, requestId), never);
    assert.equal(original.replayed, false);
    assert.equal(replay.replayed, true);
    assert.equal(replay.seq, original.seq);
    assert.equal(replay.createdAt, original.createdAt);
    assert.deepEqual((await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages.map((message) => message.seq), [original.seq]);
  });

  scenario("a waiting pull returns as soon as a message for the caller is posted", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const waiting = bob.client.pull(new PullRequest(room, bob.key, bob.attached.cursor, 20, LONG_WAIT_MS, Activity.Idle), never);
    await world.waiting(1);
    const posted = await post(alice, room, [bob.handle], "are you there?", undefined);
    const pulled = await waiting;
    assert.deepEqual(pulled.messages.map((message) => message.body), ["are you there?"]);
    assert.equal(pulled.next, posted.seq);
  });

  scenario("an aborted pull is rejected with the code aborted", async (world, room) => {
    const bob = await agent(world, "second", room, "reviewer");
    const controller = new AbortController();
    const waiting = bob.client.pull(new PullRequest(room, bob.key, bob.attached.cursor, 20, LONG_WAIT_MS, Activity.Idle), controller.signal);
    await world.waiting(1);
    controller.abort();
    await refusedWith(CLIENT_CODE.aborted, waiting);
    const already = new AbortController();
    already.abort();
    await refusedWith(CLIENT_CODE.aborted, bob.client.pull(new PullRequest(room, bob.key, 0, 20, 0, Activity.Idle), already.signal));
  });

  scenario("the sender learns each recipient's outlook from the activity it reported", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const outlookAfter = async (activity: Activity): Promise<Outlook | undefined> => {
      await pullNow(bob, room, bob.attached.cursor, 1, activity);
      const sent = await post(alice, room, [bob.handle], `to a ${activity} session`, undefined);
      return sent.recipients[0]?.outlook;
    };
    assert.equal(await outlookAfter(Activity.Busy), Outlook.Busy);
    assert.equal(await outlookAfter(Activity.Idle), Outlook.Idle);
    assert.equal(await outlookAfter(Activity.IdleNoWake), Outlook.IdleNoWake);
    assert.equal(await outlookAfter(Activity.BlockedOnUser), Outlook.BlockedOnUser);
  });

  scenario("a session that accepts only its own account receives nothing from others, and they are told", async (world, room) => {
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
    // Attaching again with the other value changes the policy.
    const again = await bob.client.attach(new AttachRequest(room, bob.key, agentInfo(bob.key, "provider/model-1"), "reviewer", "reviewer at work", Accept.Room, undefined), never);
    assert.equal(again.participant.accept, Accept.Room);
    assert.equal(again.participant.handle, bob.handle);
    const later = await post(alice, room, [bob.handle], "admitted now", undefined);
    assert.notEqual(later.recipients[0]?.outlook, Outlook.NotAccepting);
  });

  scenario("a returning participant gets the sequence it acknowledged as its cursor", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const first = await post(alice, room, [], "one", undefined);
    await post(alice, room, [], "two", undefined);
    // after acknowledges everything up to it.
    await pullNow(bob, room, first.seq, 20, Activity.Idle);
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    const third = await post(alice, room, [], "three, while bob was away", undefined);
    assert.deepEqual(third.recipients, [], "a detached participant is no recipient");
    const back = await bob.client.attach(new AttachRequest(room, bob.key, agentInfo(bob.key, "provider/model-1"), "reviewer", "back", Accept.Room, undefined), never);
    assert.equal(back.cursor, first.seq);
    assert.equal(back.participant.handle, bob.handle);
    assert.deepEqual((await pullNow(bob, room, back.cursor, 20, Activity.Idle)).messages.map((message) => message.body), ["two", "three, while bob was away"]);
  });

  scenario("history pages the visible messages below a sequence number, oldest first, and next equals head", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const seqs: number[] = [];
    for (let index = 0; index < 5; index++) seqs.push((await post(alice, room, [], `room ${index}`, undefined)).seq);
    const direct = await post(bob, room, [alice.handle], "direct to alice", undefined);
    const latest = await newest(alice.client, room, 3);
    assert.deepEqual(latest.messages.map((message) => message.seq), [seqs[3], seqs[4], direct.seq], "own messages and received direct ones are included");
    assert.deepEqual([latest.head, latest.next], [direct.seq, direct.seq]);
    const older = await alice.client.history(new HistoryRequest(room, seqs[3], undefined, 2, false), never);
    assert.deepEqual(older.messages.map((message) => message.seq), [seqs[1], seqs[2]]);
    assert.deepEqual([older.head, older.next], [direct.seq, direct.seq]);
    assert.deepEqual((await alice.client.history(new HistoryRequest(room, seqs[0], undefined, 5, false), never)).messages, []);
    // A participant that joins later reads the earlier room messages, and the direct ones its account is a party to.
    const carol = await agent(world, "first", room, "late");
    const dave = await agent(world, "second", room, "later");
    assert.deepEqual((await newest(carol.client, room, 50)).messages.map((message) => message.seq), [...seqs, direct.seq],
      "the account of a recipient sees the direct message");
    assert.equal((await newest(dave.client, room, 50)).messages.length, 6, "and so does the account of its sender");
  });

  scenario("the roster lists the participants with what they reported", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await attachAgent(world, "second", room, "reviewer", Accept.Own, undefined);
    const acknowledged = await post(alice, room, [], "something to acknowledge", undefined);
    await pullNow(bob, room, acknowledged.seq, 20, Activity.Busy);
    const roster = await alice.client.roster(new RosterRequest(room), never);
    assert.equal(roster.room.id, room);
    const row = find(roster.participants, bob.handle);
    assert.deepEqual([row.nick, row.about, row.activity, row.accept, row.presence, row.kind, row.ackedSeq], ["reviewer", "reviewer at work", Activity.Busy, Accept.Own, Presence.Online, ParticipantKind.Agent, acknowledged.seq]);
    assert.deepEqual(reported(row.agent), ["tester", "contract-host", "pi", bob.key.slice(3), "provider/model-1", "high"]);
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    assert.ok(isGone(await rosterOf(alice.client, room), bob.handle), "a detached participant has left");
  });

  scenario("a room of which the account is not a member answers not-found, as one that does not exist; post and pull need an active session", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const stranger = world.token("second");
    const key = sessionKey();
    await refused(stranger.post(new PostRequest(room, key, [], "let me in", undefined, unique("request")), never));
    await refused(stranger.pull(new PullRequest(room, key, 0, 20, 0, Activity.Idle), never));
    await refusedWith(FAILURE_CODE.notFound, newest(stranger, room, 20));
    await refusedWith(FAILURE_CODE.notFound, stranger.roster(new RosterRequest(room), never));
    const nowhere = unique("room");
    await refusedWith(FAILURE_CODE.notFound, newest(stranger, nowhere, 20));
    await refusedWith(FAILURE_CODE.notFound, stranger.roster(new RosterRequest(nowhere), never));
    // A detached session is no active participant either.
    await alice.client.detach(new DetachRequest(room, alice.key, undefined), never);
    await refused(post(alice, room, [], "after leaving", undefined));
    await refused(pullNow(alice, room, 0, 20, Activity.Idle));
  });

  scenario("a message carries its sender's identification as it was when the message was posted", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const before = await post(alice, room, [], "with the first model", undefined);
    // Attaching again with the same session key replaces the identification, for example after a model change.
    const changed = new AgentInfo("", "", HARNESS, alice.key.slice(3), "provider/model-2", "");
    const again = await alice.client.attach(new AttachRequest(room, alice.key, changed, "worker", "worker at work", Accept.Room, undefined), never);
    assert.equal(again.participant.handle, alice.handle);
    assert.deepEqual(reported(again.participant.agent), ["", "", "pi", alice.key.slice(3), "provider/model-2", ""], "empty values are admitted and kept");
    const after = await post(alice, room, [], "with the second model", undefined);
    const pulled = await pullNow(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => [message.seq, ...reported(message.agent)]), [
      [before.seq, "tester", "contract-host", "pi", alice.key.slice(3), "provider/model-1", "high"],
      [after.seq, "", "", "pi", alice.key.slice(3), "provider/model-2", ""],
    ]);
    const history = await newest(bob.client, room, 20);
    assert.deepEqual(history.messages.map((message) => message.agent?.model), ["provider/model-1", "provider/model-2"], "history keeps the snapshots too");
    assert.equal(find(await rosterOf(bob.client, room), alice.handle).agent?.model, "provider/model-2");
  });

  scenario("detach needs exactly one of a session key and a handle; a token detaches its own account's participants only", async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const aliceTwo = await agent(world, "first", room, "helper");
    const bob = await agent(world, "second", room, "reviewer");
    await refused(alice.client.detach(new DetachRequest(room, undefined, undefined), never));
    await refused(alice.client.detach(new DetachRequest(room, alice.key, alice.handle), never));
    await refused(alice.client.detach(new DetachRequest(room, undefined, bob.handle), never));
    assert.equal(find(await rosterOf(alice.client, room), bob.handle).presence !== Presence.Left, true, "the refused detach left bob attached");
    assert.equal((await alice.client.detach(new DetachRequest(room, undefined, aliceTwo.handle), never)).ok, true);
    assert.ok(isGone(await rosterOf(bob.client, room), aliceTwo.handle));
    await refused(pullNow(aliceTwo, room, 0, 20, Activity.Idle));
  });
}
