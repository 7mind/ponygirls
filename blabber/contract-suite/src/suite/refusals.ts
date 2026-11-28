/**
 * Rulings R35 and R36: when several refusals apply to one `attach` or `join`, the server's order of checks decides
 * (the credential, the request's syntax, an archived room, a taken nick, a full room, an exhausted sequence); and what a
 * refusal discloses about a room: `attach` and `join` tell anybody that it is archived or full, the routes that need a
 * participant record tell a caller without one nothing, not even whether the room exists.
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { MarkReadRequest } from "@ponygirls/blabber-api/blabber/api/MarkReadRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { FAILURE_CODE, FAILURE_REASON } from "../client.ts";
import {
  agent, type Agent, attachRequest, type ContractWorld, headsOf, joined, never, refused, refusedBecause, refusedWith, type Scenario, sessionKey, signIn, unique,
} from "./world.ts";

const I32_MAX = 2 ** 31 - 1;
const TOPIC = "a new topic";

/** Fills `room` to its limit of active participants; the first is `first`'s session `worker`. */
async function fill(world: ContractWorld, room: string, limit: number): Promise<Agent[]> {
  const owners = ["first", "second", "third", "service"] as const;
  const members = [await agent(world, "first", room, "worker")];
  for (let index = 1; index < limit; index++) members.push(await agent(world, owners[index % owners.length]!, room, `member-${index}`));
  return members;
}

export function refusalCases(scenario: Scenario): void {
  scenario("history judges the room first: an absent and an unreadable room with the same invalid page fields are the same not-found; a readable one answers the fields", [], async (world, room) => {
    await world.token("first").attach(attachRequest(room, sessionKey(), "worker", Accept.Room, undefined), never);
    const own = unique("room");
    await world.token("second").attach(attachRequest(own, sessionKey(), "reviewer", Accept.Room, undefined), never);
    const reader = world.token("second");
    const pages: Array<[number, number | undefined, number | undefined, boolean]> = [[0, undefined, undefined, false], [100_000, undefined, undefined, false],
      [10, 1, 1, false], [10, 0, undefined, false], [10, undefined, undefined, true]];
    const answers = async (id: string): Promise<unknown[][]> => {
      const answered = [];
      for (const [limit, before, after, othersDirect] of pages) {
        const failure = await refused(reader.history(new HistoryRequest(id, before, after, limit, othersDirect), never));
        answered.push([failure.code, failure.status, failure.reason, failure.detail]);
      }
      return answered;
    };
    const absent = await answers(unique("room"));
    assert.deepEqual(await answers(room), absent, "an unreadable room answers as an absent one");
    assert.deepEqual(absent.map((answer) => answer[0]), Array<string>(pages.length).fill(FAILURE_CODE.notFound));
    assert.deepEqual((await answers(own)).map((answer) => answer[0]), [...Array<string>(4).fill(FAILURE_CODE.invalid), FAILURE_CODE.forbidden]);
  });

  scenario("attach: a nick held by another session of the account is refused before a full room (R35)", [], async (world, room, profile) => {
    await fill(world, room, profile.limits.participantsPerRoom);
    const first = world.token("first");
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.nickTaken, first.attach(attachRequest(room, sessionKey(), "worker", Accept.Room, undefined), never));
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomFull, first.attach(attachRequest(room, sessionKey(), "other", Accept.Room, undefined), never));
  });

  scenario("attach and join: a full room is refused before an exhausted sequence, a taken nick before both (R35)", ["heads", "browsers"], async (world, room, profile) => {
    const members = await fill(world, room, profile.limits.participantsPerRoom);
    headsOf(world).setHead(room, I32_MAX);
    const first = world.token("first");
    const third = world.token("third");
    const person = await signIn(world, "third");
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomFull, third.attach(attachRequest(room, sessionKey(), "newcomer", Accept.Room, TOPIC), never));
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomFull, person.client.join(new JoinRequest(room, "", TOPIC), never));
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.nickTaken, first.attach(attachRequest(room, sessionKey(), "worker", Accept.Room, TOPIC), never));
    const last = members.at(-1)!;
    await last.client.detach(new DetachRequest(room, last.key, undefined), never);
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.nickTaken, first.attach(attachRequest(room, sessionKey(), "worker", Accept.Room, TOPIC), never));
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.sequenceExhausted, third.attach(attachRequest(room, sessionKey(), "newcomer", Accept.Room, TOPIC), never));
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.sequenceExhausted, person.client.join(new JoinRequest(room, "", TOPIC), never));
  });

  scenario("attach and join: the request's syntax, then an archived room, before an exhausted sequence (R35)", ["heads", "browsers"], async (world, room) => {
    await agent(world, "first", room, "worker");
    const administrator = await signIn(world, "administrator");
    await administrator.client.archive(new ArchiveRequest(room, true), never);
    headsOf(world).setHead(room, I32_MAX);
    const third = world.token("third");
    const person = await signIn(world, "third");
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomArchived, third.attach(attachRequest(room, sessionKey(), "newcomer", Accept.Room, TOPIC), never));
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.roomArchived, person.client.join(new JoinRequest(room, "", TOPIC), never));
    await refusedWith(FAILURE_CODE.invalid, third.attach(attachRequest(room, sessionKey(), "newcomer", Accept.Room, "tab\there"), never));
    await refusedWith(FAILURE_CODE.invalid, person.client.join(new JoinRequest(room, "tab\there", undefined), never));
  });

  scenario("post, pull, say, read-mark, history and roster without a participant record: an absent, an open and an archived room answer alike (R36)", ["browsers"], async (world, room) => {
    const absent = unique("room");
    const archived = unique("room");
    for (const id of [room, archived]) {
      await world.token("first").attach(attachRequest(id, sessionKey(), "worker", Accept.Room, TOPIC), never);
      await (await joined(world, "first", id)).client.say(new SayRequest(id, [], "something to see", undefined, unique("request")), never);
    }
    const administrator = await signIn(world, "administrator");
    await administrator.client.archive(new ArchiveRequest(archived, true), never);
    const token = world.token("second");
    const key = sessionKey();
    const person = await signIn(world, "second");
    const answers = async (id: string): Promise<unknown[][]> => {
      // Each request is sent when the one before it was answered: none is left without a handler while another waits.
      const refusals = [
        () => token.post(new PostRequest(id, key, [], "hello", undefined, unique("request")), never),
        () => token.pull(new PullRequest(id, key, 0, 1, 0, Activity.Idle), never),
        () => person.client.say(new SayRequest(id, [], "hello", undefined, unique("request")), never),
        () => person.client.readMark(new MarkReadRequest(id, 1), never),
        () => token.history(new HistoryRequest(id, undefined, undefined, 1, false), never),
        () => person.client.history(new HistoryRequest(id, undefined, undefined, 1, false), never),
        () => token.roster(new RosterRequest(id), never),
        () => person.client.roster(new RosterRequest(id), never),
      ];
      const answered = [];
      for (const work of refusals) {
        const failure = await refused(work());
        answered.push([failure.code, failure.status, failure.reason, failure.detail]);
      }
      return answered;
    };
    const fromAbsent = await answers(absent);
    assert.deepEqual(await answers(room), fromAbsent, "an open room");
    assert.deepEqual(await answers(archived), fromAbsent, "an archived room");
    assert.deepEqual(fromAbsent.map((answer) => [answer[0], answer[2]]),
      [...Array<unknown[]>(4).fill([FAILURE_CODE.forbidden, null]), ...Array<unknown[]>(4).fill([FAILURE_CODE.notFound, null])]);
  });
}
