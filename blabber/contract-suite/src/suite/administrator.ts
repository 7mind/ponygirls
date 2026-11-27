/**
 * An administrator on a browser session (design, section 5.6): every room, room messages and rosters of any room,
 * others' direct messages only on request and only where the service allows it, removal of any participant. A token
 * of the same account is an ordinary token. Who is an administrator is the factory's (Q209).
 */
import assert from "node:assert/strict";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { FAILURE_CODE, type PersonClient, type SessionClient } from "../client.ts";
import {
  type Agent, agent, entryOf, isGone, join, joined, LONG_WAIT_MS, never, newest, post, refused, refusedWith, requireEntry, rosterOf,
  type Scenario, seqs, signIn, type ContractWorld,
} from "./world.ts";

interface OthersRoom {
  y: Agent;
  z: Agent;
  /** A room message and a direct message between the second and the third account, in that order. */
  roomSeq: number;
  directSeq: number;
}

/** A room of the second and the third account, of which the administrator's account is not a member. */
async function othersRoom(world: ContractWorld, room: string): Promise<OthersRoom> {
  const y = await agent(world, "second", room, "sender");
  const z = await agent(world, "third", room, "recipient");
  const roomSeq = (await post(y, room, [], "to the room", undefined)).seq;
  const directSeq = (await post(y, room, [z.handle], "between the second and the third account", undefined)).seq;
  return { y, z, roomSeq, directSeq };
}

function withOthers(client: SessionClient | PersonClient, room: string): Promise<unknown> {
  return client.history(new HistoryRequest(room, undefined, undefined, 20, true), never);
}

export function administratorCases(scenario: Scenario): void {
  scenario("an administrator's browser lists every room, marking those of which the account is not a member", async (world, room) => {
    await othersRoom(world, room);
    const administrator = await signIn(world, "administrator");
    const entry = await requireEntry(administrator.client, room);
    assert.deepEqual([entry.member, entry.joined, entry.readSeq, entry.unread, entry.unreadDirect], [false, false, undefined, undefined, undefined]);
  });

  scenario("an administrator reads the room messages and the roster of any room, without others' direct messages unless asked", async (world, room) => {
    const others = await othersRoom(world, room);
    const administrator = await signIn(world, "administrator");
    const history = await newest(administrator.client, room, 20);
    assert.deepEqual([seqs(history.messages), history.head, history.next], [[others.roomSeq], others.directSeq, others.directSeq]);
    const handles = (await rosterOf(administrator.client, room)).map((participant) => participant.handle);
    assert.ok(handles.includes(others.y.handle) && handles.includes(others.z.handle));
    assert.equal((await entryOf(administrator.client, room))?.lastVisibleAt, history.messages[0]!.createdAt, "the list counts no direct message between others");
  });

  scenario("othersDirect: an administrator's browser reads direct messages between other accounts where the service allows it, and is forbidden where it does not", async (world, room) => {
    const others = await othersRoom(world, room);
    const administrator = await signIn(world, "administrator");
    const request = new HistoryRequest(room, undefined, undefined, 20, true);
    if (world.othersDirect === "allowed") {
      const history = await administrator.client.history(request, never);
      assert.deepEqual([seqs(history.messages), history.next], [[others.roomSeq, others.directSeq], others.directSeq]);
    } else {
      await refusedWith(FAILURE_CODE.forbidden, administrator.client.history(request, never));
    }
  });

  scenario("othersDirect is forbidden for a person who is not an administrator and for every bearer token, an administrator's included", async (world, room) => {
    const others = await othersRoom(world, room);
    const person = await joined(world, "second", room);
    await refusedWith(FAILURE_CODE.forbidden, withOthers(person.client, room));
    await refusedWith(FAILURE_CODE.forbidden, withOthers(others.y.client, room));
    const administratorsAgent = await agent(world, "administrator", room, "operator");
    await refusedWith(FAILURE_CODE.forbidden, withOthers(administratorsAgent.client, room));
  });

  scenario("a token of an administrator's account is an ordinary token: no room of which the account is not a member", async (world, room) => {
    await othersRoom(world, room);
    const token = world.token("administrator");
    assert.equal((await token.whoami(never)).admin, false);
    assert.equal(await entryOf(token, room), undefined);
    await refusedWith(FAILURE_CODE.notFound, newest(token, room, 10));
    await refusedWith(FAILURE_CODE.notFound, token.roster(new RosterRequest(room), never));
  });

  scenario("an administrator removes any participant by handle and its waiting pull ends with forbidden; a person who is not one cannot", async (world, room) => {
    const others = await othersRoom(world, room);
    const person = await joined(world, "first", room);
    await refused(person.client.detach(new DetachRequest(room, undefined, others.y.handle), never));
    const waiting = others.z.client.pull(new PullRequest(room, others.z.key, others.directSeq, 20, LONG_WAIT_MS, Activity.Idle), never);
    await world.waiting(1);
    const administrator = await signIn(world, "administrator");
    assert.equal((await administrator.client.detach(new DetachRequest(room, undefined, others.z.handle), never)).ok, true);
    await refusedWith(FAILURE_CODE.forbidden, waiting);
    const roster = await rosterOf(others.y.client, room);
    assert.ok(isGone(roster, others.z.handle));
    assert.ok(!isGone(roster, others.y.handle), "the refused removal left the sender attached");
  });

  scenario("an administrator who has joined counts no direct message between other accounts as unread", async (world, room) => {
    const administrator = await signIn(world, "administrator");
    await join(administrator, room, "moderating");
    const others = await othersRoom(world, room);
    const entry = await requireEntry(administrator.client, room);
    assert.deepEqual([entry.member, entry.joined, entry.unread, entry.unreadDirect, entry.room.lastSeq], [true, true, 1, 0, others.directSeq]);
  });
}
