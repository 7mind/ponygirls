/**
 * Replies (design, section 5.4; ruling R14). `replyTo` names a message the sender's account may see. A reply to a
 * direct message is itself direct, and each of its recipients belongs to the account of the target's sender or of one
 * of its recipients; otherwise `invalid`. A reply to a room or System message may have any audience. A replay of a
 * stored reply is not checked again. The default recipients of a reply are a rule of the composer; the multi-party
 * case sends what that rule yields.
 */
import assert from "node:assert/strict";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { FAILURE_CODE, FAILURE_REASON } from "../client.ts";
import {
  agent, attachAgent, attachRequest, joined, never, newest, post, pullNow, refusedBecause, refusedWith, say, type Scenario, seqs, unique,
} from "./world.ts";

/** The text of the refusal of ruling R14. */
const REPLY_TO_DIRECT = "a reply to a direct message can only be addressed to its participants";

/** Everybody who took part in a direct message, its sender and its recipients, without the replying participant. */
function replyRecipients(message: Message, replying: string): string[] {
  const sender = message.sender;
  assert.ok(sender !== undefined, "a Chat message has a sender");
  return [sender, ...message.to].filter((handle) => handle !== replying);
}

async function outsideDirect(work: Promise<PostResult>): Promise<void> {
  assert.equal((await refusedBecause(FAILURE_CODE.invalid, FAILURE_REASON.replyAudience, work)).detail, REPLY_TO_DIRECT);
}

export function replyCases(scenario: Scenario): void {
  scenario("a reply to a direct message with several participants reaches its sender and the other recipients; a participant that left cannot be addressed", ["browsers"], async (world, room) => {
    const sender = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const carol = await joined(world, "third", room);
    const owner = await joined(world, "first", room);
    const outsider = await agent(world, "administrator", room, "bystander");
    const question = await post(sender, room, [bob.handle, carol.handle, owner.handle], "who reviews the migration?", undefined);
    const asked = (await newest(carol.client, room, 1)).messages[0]!;
    assert.equal(asked.seq, question.seq);
    const recipients = replyRecipients(asked, carol.handle);
    assert.deepEqual(recipients, [sender.handle, bob.handle, owner.handle]);
    await refusedWith(FAILURE_CODE.invalid, say(carol, room, [...recipients, carol.handle], "including myself", question.seq));
    const reply = await say(carol, room, recipients, "I do", question.seq);
    assert.deepEqual(reply.recipients.map((recipient) => recipient.handle), recipients);
    const forBob = await pullNow(bob, room, question.seq, 20, Activity.Idle);
    assert.deepEqual(forBob.messages.map((message) => [message.seq, message.replyTo, message.to]), [[reply.seq, question.seq, recipients]]);
    assert.deepEqual(seqs((await pullNow(sender, room, question.seq, 20, Activity.Idle)).messages), [reply.seq]);
    assert.ok((await newest(owner.client, room, 5)).messages.some((message) => message.seq === reply.seq));
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    await refusedBecause(FAILURE_CODE.invalid, FAILURE_REASON.recipientNotActive, say(carol, room, recipients, "bob has left", question.seq));
    const remaining = recipients.filter((handle) => handle !== bob.handle);
    const narrowed = await say(carol, room, remaining, "to those who remain", question.seq);
    assert.deepEqual(narrowed.recipients.map((recipient) => recipient.handle), remaining);
    await refusedWith(FAILURE_CODE.invalid, post(outsider, room, [sender.handle], "a reply to what I cannot see", question.seq));
    assert.deepEqual(seqs((await newest(outsider.client, room, 10)).messages), [], "the outsider sees none of it");
  });

  scenario("post: a reply to a direct message goes only to accounts that took part in it, and only directly", [], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const aliceTwo = await agent(world, "first", room, "helper");
    const bob = await agent(world, "second", room, "reviewer");
    const bobTwo = await agent(world, "second", room, "second-reviewer");
    const carol = await agent(world, "third", room, "infra");
    const question = await post(alice, room, [bob.handle], "a question for bob", undefined);
    await outsideDirect(post(bob, room, [], "an answer for the whole room", question.seq));
    await outsideDirect(post(bob, room, [carol.handle], "an answer for carol", question.seq));
    await outsideDirect(post(bob, room, [alice.handle, carol.handle], "an answer for alice and carol", question.seq));
    const answer = await post(bob, room, [alice.handle], "an answer for alice", question.seq);
    const across = await post(bobTwo, room, [aliceTwo.handle], "from bob's other session to alice's", question.seq);
    const ownAccount = await post(bob, room, [bobTwo.handle], "to bob's other session", question.seq);
    assert.deepEqual(seqs((await newest(carol.client, room, 10)).messages), [], "a third account sees neither the message nor its replies");
    assert.deepEqual(seqs((await newest(alice.client, room, 10)).messages), [question.seq, answer.seq, across.seq], "not bob's reply to his own other session");
    assert.deepEqual(seqs((await newest(bobTwo.client, room, 10)).messages), [question.seq, answer.seq, across.seq, ownAccount.seq]);
    const announcement = await post(carol, room, [], "an announcement", undefined);
    const toRoom = await post(bob, room, [], "a reply to the announcement for the room", announcement.seq);
    const toOne = await post(alice, room, [carol.handle], "a reply to the announcement for carol", announcement.seq);
    assert.deepEqual(seqs((await newest(carol.client, room, 10)).messages), [announcement.seq, toRoom.seq, toOne.seq]);
  });

  scenario("say: a reply to a direct message goes only to accounts that took part in it, and only directly; a reply to a System message may go anywhere", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await joined(world, "second", room);
    const carol = await agent(world, "third", room, "infra");
    const question = await post(alice, room, [bob.handle], "a question for bob", undefined);
    await outsideDirect(say(bob, room, [], "an answer for the whole room", question.seq));
    await outsideDirect(say(bob, room, [carol.handle], "an answer for carol", question.seq));
    const answer = await say(bob, room, [alice.handle], "an answer for alice", question.seq);
    assert.deepEqual(seqs((await newest(carol.client, room, 10)).messages), []);
    assert.deepEqual(seqs((await pullNow(alice, room, question.seq, 20, Activity.Idle)).messages), [answer.seq]);
    await carol.client.attach(attachRequest(room, carol.key, "infra", Accept.Room, "a topic"), never);
    const topic = (await newest(carol.client, room, 1)).messages[0]!;
    const onTopic = await say(bob, room, [carol.handle], "about the topic", topic.seq);
    assert.equal((await newest(carol.client, room, 1)).messages[0]!.seq, onTopic.seq);
  });

  scenario("a replay of a stored reply to a direct message is answered from the store without the check", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    const bob = await agent(world, "second", room, "reviewer");
    const person = await joined(world, "second", room);
    await attachAgent(world, "third", room, "infra", Accept.Room, undefined);
    const question = await post(alice, room, [bob.handle], "a question for bob", undefined);
    const postId = unique("request");
    const sayId = unique("request");
    const answer = await bob.client.post(new PostRequest(room, bob.key, [alice.handle], "an answer", question.seq, postId), never);
    const said = await person.client.say(new SayRequest(room, [alice.handle], "an answer too", question.seq, sayId), never);
    // The replayed request's other members are not compared with the original, nor checked again.
    const answerAgain = await bob.client.post(new PostRequest(room, bob.key, [], "an answer", question.seq, postId), never);
    const saidAgain = await person.client.say(new SayRequest(room, [], "an answer too", question.seq, sayId), never);
    assert.deepEqual(answerAgain.toJSON(), answer.with({ replayed: true }).toJSON());
    assert.deepEqual(saidAgain.toJSON(), said.with({ replayed: true }).toJSON());
  });
}
