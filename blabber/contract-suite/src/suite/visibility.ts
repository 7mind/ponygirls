/** The matrix of section 5.6 of the design for everybody but an administrator on a browser session. */
import assert from "node:assert/strict";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { FAILURE_CODE } from "../client.ts";
import { agent, entryOf, never, newest, post, pullNow, refusedWith, type Scenario, seqs, signIn, unique } from "./world.ts";

export function visibilityCases(scenario: Scenario): void {
  scenario("pull delivers per participant, history shows per account: room messages, the account's direct ones, never others'", ["browsers"], async (world, room) => {
    const y = await agent(world, "second", room, "sender");
    const early = await post(y, room, [], "before the first account came", undefined);
    const p = await agent(world, "first", room, "p");
    const q = await agent(world, "first", room, "q");
    const z = await agent(world, "third", room, "z");
    const toP = await post(y, room, [p.handle], "to p", undefined);
    const toQ = await post(y, room, [q.handle], "to q, a party through its account", undefined);
    const toZ = await post(y, room, [z.handle], "between the second and the third account", undefined);
    const toRoom = await post(y, room, [], "to the room", undefined);
    const fromQ = await post(q, room, [y.handle], "from q to the sender", undefined);
    const pulled = await pullNow(p, room, p.attached.cursor, 20, Activity.Idle);
    assert.deepEqual([seqs(pulled.messages), pulled.next], [[toP.seq, toRoom.seq], fromQ.seq], "P gets what is addressed to it and to the room");
    const ofFirst = [early.seq, toP.seq, toQ.seq, toRoom.seq, fromQ.seq];
    const byToken = await newest(p.client, room, 20);
    assert.deepEqual([seqs(byToken.messages), byToken.head, byToken.next], [ofFirst, fromQ.seq, fromQ.seq], "also what was posted before the account came");
    const person = await signIn(world, "first");
    const byBrowser = await newest(person.client, room, 20);
    assert.deepEqual(byBrowser.messages.map((message) => message.toJSON()), byToken.messages.map((message) => message.toJSON()), "a token and a browser of one account see the same");
    assert.deepEqual(seqs((await newest(z.client, room, 20)).messages), [early.seq, toZ.seq, toRoom.seq]);
  });

  scenario("a room of which the account is not a member does not exist for it, for every credential", ["browsers"], async (world, room) => {
    const alice = await agent(world, "first", room, "worker");
    await post(alice, room, [], "inside", undefined);
    const nowhere = unique("room");
    const outsiders = [world.token("second"), (await signIn(world, "second")).client];
    for (const outsider of outsiders) {
      for (const id of [room, nowhere]) {
        await refusedWith(FAILURE_CODE.notFound, newest(outsider, id, 10));
        await refusedWith(FAILURE_CODE.notFound, outsider.roster(new RosterRequest(id), never));
      }
      assert.equal(await entryOf(outsider, room), undefined);
    }
  });
}
