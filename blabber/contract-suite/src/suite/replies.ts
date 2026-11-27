/**
 * Replies to a direct message with several participants (design, section 5.4). The default recipients are a rule of
 * the composer; the server only requires that `replyTo` names a message the sender's account may see and that every
 * recipient is another active participant. These cases send what the composer's rule yields and its variants.
 */
import assert from "node:assert/strict";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { agent, joined, never, newest, post, pullNow, refused, say, type Scenario } from "./world.ts";

/** Everybody who took part in a direct message, its sender and its recipients, without the replying participant. */
function replyRecipients(message: Message, replying: string): string[] {
  const sender = message.sender;
  assert.ok(sender !== undefined, "a Chat message has a sender");
  return [sender, ...message.to].filter((handle) => handle !== replying);
}

export function replyCases(scenario: Scenario): void {
  scenario("a reply to a direct message with several participants reaches its sender and the other recipients; a participant that left cannot be addressed", async (world, room) => {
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
    await refused(say(carol, room, [...recipients, carol.handle], "including myself", question.seq));
    const reply = await say(carol, room, recipients, "I do", question.seq);
    assert.deepEqual(reply.recipients.map((recipient) => recipient.handle), recipients);
    const forBob = await pullNow(bob, room, question.seq, 20, Activity.Idle);
    assert.deepEqual(forBob.messages.map((message) => [message.seq, message.replyTo, message.to]), [[reply.seq, question.seq, recipients]]);
    assert.deepEqual((await pullNow(sender, room, question.seq, 20, Activity.Idle)).messages.map((message) => message.seq), [reply.seq]);
    assert.ok((await newest(owner.client, room, 5)).messages.some((message) => message.seq === reply.seq));
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    await refused(say(carol, room, recipients, "bob has left", question.seq));
    const remaining = recipients.filter((handle) => handle !== bob.handle);
    const narrowed = await say(carol, room, remaining, "to those who remain", question.seq);
    assert.deepEqual(narrowed.recipients.map((recipient) => recipient.handle), remaining);
    // A reply may also go to the room, and only an account that is a party may reply to the direct message.
    const toRoom = await say(carol, room, [], "for the record: I review it", question.seq);
    assert.equal((await newest(outsider.client, room, 1)).messages[0]?.seq, toRoom.seq);
    await refused(post(outsider, room, [], "a reply to what I cannot see", question.seq));
  });
}
