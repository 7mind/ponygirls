/**
 * An administrator on a browser session (design, section 5.6; rulings R8, R9): every room, room messages and rosters
 * of any room, others' direct messages only on request and only where the service allows it, removal of any
 * participant. A token of the same account is an ordinary token. Who is an administrator is the factory's (Q209).
 */
import assert from "node:assert/strict";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { FAILURE_CODE, type PersonClient, type SessionClient } from "../client.ts";
import {
  type Agent, agent, clockOf, type ContractWorld, entryOf, isLeft, join, joined, never, newest, post, pullsOf, pullWaiting, refusedWith,
  requireEntry, rosterOf, say, type Scenario, seqs, signIn, unique,
} from "./world.ts";

/** Enough for two `createdAt` values to differ at millisecond precision. */
const CLOCK_STEP_MS = 1_000;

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
  scenario("an administrator's browser lists every room, marking those of which the account is not a member", ["browsers"], async (world, room) => {
    await othersRoom(world, room);
    const administrator = await signIn(world, "administrator");
    const entry = await requireEntry(administrator.client, room);
    assert.deepEqual([entry.member, entry.joined, entry.readSeq, entry.unread, entry.unreadDirect], [false, false, undefined, undefined, undefined]);
  });

  scenario("an administrator reads the room messages and the roster of any room, without others' direct messages unless asked", ["browsers"], async (world, room) => {
    const others = await othersRoom(world, room);
    const administrator = await signIn(world, "administrator");
    const history = await newest(administrator.client, room, 20);
    assert.deepEqual([seqs(history.messages), history.head, history.next], [[others.roomSeq], others.directSeq, others.directSeq]);
    const handles = (await rosterOf(administrator.client, room)).map((participant) => participant.handle);
    assert.deepEqual([handles.includes(others.y.handle), handles.includes(others.z.handle)], [true, true]);
  });

  scenario("an administrator's room list takes its time of the last visible message from no direct message between others", ["clock", "browsers"], async (world, room) => {
    const clock = clockOf(world);
    const y = await agent(world, "second", room, "sender");
    const z = await agent(world, "third", room, "recipient");
    const visible = await post(y, room, [], "to the room", undefined);
    await clock.advance(CLOCK_STEP_MS);
    const hidden = await post(y, room, [z.handle], "between the second and the third account", undefined);
    assert.notEqual(hidden.createdAt, visible.createdAt);
    const administrator = await signIn(world, "administrator");
    assert.equal((await entryOf(administrator.client, room))?.lastVisibleAt, visible.createdAt);
  });

  scenario("an administrator who is a party of a direct message reads it without othersDirect", ["browsers"], async (world, room) => {
    const others = await othersRoom(world, room);
    const administrator = await joined(world, "administrator", room);
    const toAdministrator = await post(others.y, room, [administrator.handle], "to the administrator", undefined);
    const history = await newest(administrator.client, room, 20);
    assert.deepEqual(seqs(history.messages), [others.roomSeq, toAdministrator.seq]);
  });

  scenario("othersDirect: an administrator's browser reads direct messages between other accounts where the service allows it, and is forbidden where it does not", ["browsers"], async (world, room, profile) => {
    const others = await othersRoom(world, room);
    const administrator = await signIn(world, "administrator");
    const request = new HistoryRequest(room, undefined, undefined, 20, true);
    if (profile.othersDirect === "allowed") {
      const history = await administrator.client.history(request, never);
      assert.deepEqual([seqs(history.messages), history.next], [[others.roomSeq, others.directSeq], others.directSeq]);
    } else {
      await refusedWith(FAILURE_CODE.forbidden, administrator.client.history(request, never));
    }
  });

  scenario("othersDirect is forbidden for a reader who is not an administrator on a browser session; a room it may not read is not-found first", ["browsers"], async (world, room) => {
    const others = await othersRoom(world, room);
    const person = await joined(world, "second", room);
    await refusedWith(FAILURE_CODE.forbidden, withOthers(person.client, room));
    await refusedWith(FAILURE_CODE.forbidden, withOthers(others.y.client, room));
    const administratorsAgent = await agent(world, "administrator", room, "operator");
    await refusedWith(FAILURE_CODE.forbidden, withOthers(administratorsAgent.client, room));
    const stranger = await signIn(world, "first");
    await refusedWith(FAILURE_CODE.notFound, withOthers(stranger.client, room));
    await refusedWith(FAILURE_CODE.notFound, withOthers(stranger.client, unique("room")));
  });

  scenario("a token of an administrator's account is an ordinary token: no room of which the account is not a member", [], async (world, room) => {
    await othersRoom(world, room);
    const token = world.token("administrator");
    assert.equal((await token.whoami(never)).admin, false);
    assert.equal(await entryOf(token, room), undefined);
    await refusedWith(FAILURE_CODE.notFound, newest(token, room, 10));
    await refusedWith(FAILURE_CODE.notFound, token.roster(new RosterRequest(room), never));
  });

  scenario("an administrator removes any participant by handle; the account's token cannot", ["browsers"], async (world, room) => {
    const others = await othersRoom(world, room);
    const person = await joined(world, "second", room);
    await agent(world, "administrator", room, "operator");
    await refusedWith(FAILURE_CODE.forbidden, world.token("administrator").detach(new DetachRequest(room, undefined, others.z.handle), never));
    const administrator = await signIn(world, "administrator");
    assert.equal((await administrator.client.detach(new DetachRequest(room, undefined, others.z.handle), never)).ok, true);
    assert.equal((await administrator.client.detach(new DetachRequest(room, undefined, person.handle), never)).ok, true);
    const roster = await rosterOf(others.y.client, room);
    assert.deepEqual([isLeft(roster, others.z.handle), isLeft(roster, person.handle), isLeft(roster, others.y.handle)], [true, true, false]);
  });

  scenario("an administrator's removal ends the participant's waiting pull with forbidden", ["pulls", "browsers"], async (world, room, profile) => {
    const pulls = pullsOf(world);
    const others = await othersRoom(world, room);
    const waiting = pullWaiting(others.z, room, others.directSeq, profile.limits.pullMaxWaitMs, Activity.Idle, never);
    await pulls.armed(1);
    const administrator = await signIn(world, "administrator");
    await administrator.client.detach(new DetachRequest(room, undefined, others.z.handle), never);
    assert.equal(pulls.waiting(), 0, "the removal ended the wait");
    await refusedWith(FAILURE_CODE.forbidden, waiting);
  });

  scenario("an administrator who has joined counts no direct message between other accounts as unread", ["browsers"], async (world, room) => {
    const administrator = await signIn(world, "administrator");
    await join(administrator, room, "moderating");
    const others = await othersRoom(world, room);
    await say(administrator, room, [], "moderation note", undefined);
    const entry = await requireEntry(administrator.client, room);
    assert.deepEqual([entry.member, entry.joined, entry.unread, entry.unreadDirect, entry.room.lastSeq], [true, true, 1, 0, others.directSeq + 1]);
  });
}
