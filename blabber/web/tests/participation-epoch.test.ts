/**
 * The lifetimes of the person's acts (P1) in `Participation` alone, with a transport of the case's own that answers when the case says so,
 * also after the abort (TEST-01's rule: what keeps an obsolete answer out is the page's own check, not the abort). The
 * workspace's cases (participation.test.ts) run the same through the HTTP bridge; here every effect of an applied answer
 * is counted: the reads it asks for, a second request, a change of state.
 */
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
import { test } from "node:test";
import { Limits } from "@ponygirls/blabber-api/blabber/api/Limits.js";
import { MarkReadResult } from "@ponygirls/blabber-api/blabber/api/MarkReadResult.js";
import { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { ApiFailure, NetworkFailure } from "../src/api.ts";
import { Participation, type MutationRoute, type ParticipationSnapshot } from "../src/participation.ts";
import type { RequestOf, ResultOf } from "../src/wire.ts";
import { PRODUCTION_LIMITS } from "../../contract-suite/src/limits.ts";
import { WORKSPACE_TIMING } from "../src/workspace.ts";
import { PageClock } from "./support.ts";

function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }

const LIMITS = new Limits(PRODUCTION_LIMITS.bodyBytes, PRODUCTION_LIMITS.recipients, PRODUCTION_LIMITS.postsPerMinute, PRODUCTION_LIMITS.duplicateWindowMs,
  PRODUCTION_LIMITS.participantsPerRoom, PRODUCTION_LIMITS.aboutChars, PRODUCTION_LIMITS.topicChars, PRODUCTION_LIMITS.pullMaxLimit, PRODUCTION_LIMITS.pullMaxWaitMs,
  PRODUCTION_LIMITS.historyMaxLimit);

/** One request the case answers: `answer` resolves or rejects it whenever the case wants, whatever its signal. */
interface Held { name: MutationRoute; request: unknown; signal: AbortSignal; answer(result: unknown): Promise<void>; refuse(error: unknown): Promise<void> }

function harness() {
  const clock = new PageClock(0);
  const held: Held[] = [];
  const effects: string[] = [];
  let changes = 0;
  const participation = new Participation({
    mutate<K extends MutationRoute>(name: K, request: RequestOf<K>, signal: AbortSignal): Promise<ResultOf<K>> {
      let resolve: (value: ResultOf<K>) => void = () => undefined, reject: (error: unknown) => void = () => undefined;
      const promise = new Promise<ResultOf<K>>((settle, fail) => { resolve = settle; reject = fail; });
      // The page attached its reaction to the promise before the case can answer: a reaction the case attaches when it
      // answers runs after the page's (reactions run in the order they were attached), so the case observes afterwards.
      const reacted = () => promise.then(() => undefined, () => undefined);
      held.push({
        name, request, signal,
        answer: async (result) => { resolve(result as ResultOf<K>); await reacted(); },
        refuse: async (error) => { reject(error); await reacted(); },
      });
      return promise;
    },
    pacedUntil: () => null, clock, attemptMs: WORKSPACE_TIMING.attemptMs, limits: () => LIMITS, account: () => "alice",
    changed: () => { changes++; }, mayMark: () => true, forbidden: () => effects.push("forbidden"),
    sent: (room) => effects.push(`sent ${room}`), joined: (room) => effects.push(`joined ${room}`),
    left: (room) => effects.push(`left ${room}`), marked: (room) => effects.push(`marked ${room}`), moderated: (room) => effects.push(`moderated ${room}`),
  });
  return { participation, held, effects, changes: () => changes };
}
const snapshot = (participation: Participation): ParticipationSnapshot => participation.snapshot();
const posted = new PostResult(4, "2026-11-26T14:00:00.000Z", [], false);

test("after its room left the page an obsolete success, refusal or no answer of a send applies nothing and asks for nothing; Retry cannot send it again", async () => {
  for (const kind of ["success", "refusal", "no answer"] as const) {
    const { participation, held, effects } = harness();
    participation.setText("room", "words");
    assert.equal(participation.send("room"), true);
    const request = held[0]!;
    participation.setText("other", "another room's draft");
    participation.forget("room");
    assert.equal(request.signal.aborted, true, `aborted with its room (${kind})`);
    const before = snapshot(participation);
    same(before.rooms.has("room"), false, `dropped at once (${kind})`);
    same(before.rooms.get("other")?.draft.text, "another room's draft", `another room's acts stay (${kind})`);
    if (kind === "success") await request.answer(posted);
    else if (kind === "refusal") await request.refuse(new ApiFailure(409, "conflict", "identical", "duplicate-body", null));
    else await request.refuse(new NetworkFailure("the connection was reset"));
    assert.equal(snapshot(participation), before, `no change of state (${kind})`);
    same(effects, [], `no read asked for (${kind})`);
    participation.retry("room", (request.request as { requestId: string }).requestId);
    same(held.length, 1, `nothing sent again (${kind})`);
  }
});

test("after the end of the workspace (the actor) obsolete answers of a send, a join, a leave and a read mark apply nothing", async () => {
  const { participation, held, effects } = harness();
  participation.setText("room", "words");
  participation.send("room");
  const joining = participation.join("other", "", null);
  const leaving = participation.leave("room");
  participation.displayed("room", 9, 0);
  same(held.map((entry) => entry.name), ["say", "join", "leave", "readMark"], "four requests under way");
  participation.dispose();
  same(held.map((entry) => entry.signal.aborted), [true, true, true, true], "all aborted");
  same(snapshot(participation).rooms.size, 0, "everything dropped at once");
  await held[0]!.answer(posted);
  await held[1]!.answer(undefined);
  await held[2]!.answer(undefined);
  await held[3]!.answer(new MarkReadResult("room", 9));
  same([await joining, await leaving], [{ kind: "aborted" }, { kind: "aborted" }], "the dialogs learn nothing of the obsolete answers");
  same(snapshot(participation).rooms.size, 0, "the success applied nothing");
  same(effects, [], "no read asked for");
});

test("within one epoch: a confirmed send asks for the reads; Retry of an uncertain one sends the same frozen request", async () => {
  const { participation, held, effects } = harness();
  participation.addRecipient("room", "bob/agent");
  participation.setText("room", "words");
  participation.send("room");
  await held[0]!.refuse(new NetworkFailure("the connection was reset"));
  const entry = snapshot(participation).rooms.get("room")!.outgoing[0]!;
  same(entry.state, { kind: "uncertain", why: "no-answer", refusal: null }, "not confirmed");
  participation.setText("room", "changed meanwhile");
  participation.removeRecipient("room", "bob/agent");
  participation.retry("room", entry.send.requestId);
  const [first, second] = [held[0]!.request, held[1]!.request] as Array<{ room: string; to: string[]; body: string; replyTo: number | undefined; requestId: string }>;
  same([second!.room, [...second!.to], second!.body, second!.replyTo, second!.requestId], [first!.room, [...first!.to], first!.body, first!.replyTo, first!.requestId], "the same request");
  same([...second!.to], ["bob/agent"], "with the recipients shown at Send");
  await held[1]!.answer(posted);
  same(snapshot(participation).rooms.get("room")!.outgoing[0]!.state, { kind: "sent", result: posted }, "confirmed");
  same(effects, ["sent room"], "the room is read again");
});
