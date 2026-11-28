/**
 * The findings of U16's review (U16-01 to U16-12) under the rulings R54 and P1 to P8, through the real workspace against
 * the in-memory service behind its HTTP bridge, on the two controlled clocks, with held requests and answers. What was
 * sent and stored is read from the service. No failure prints a message's text.
 */
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
import { test } from "node:test";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { LeaveRequest } from "@ponygirls/blabber-api/blabber/api/LeaveRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { Api, ApiFailure } from "../src/api.ts";
import { classify } from "../src/participation.ts";
import { joinRefusalWords, sendRefusalWords } from "../src/words.ts";
import { WORKSPACE_TIMING } from "../src/workspace.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { PRODUCTION_LIMITS } from "../../contract-suite/src/limits.ts";
import { browserFetch, Gate, heedlessFetch, openWorld, RecordingApi, until, type Person, type World } from "./support.ts";
import { archive, enter, JOIN, losing, open, outgoing, part, puller, SAY, says, sent, states, stored, type Opened } from "./participating.ts";

function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }
const signal = () => new AbortController().signal;
const READ_MARK = "/api/v1/read-mark", ROOMS = "/api/v1/rooms";
const I32_MAX = 2_147_483_647;

function gated(world: World, person: Person, gate: Gate, heedless = false): RecordingApi {
  return new RecordingApi(heedless ? heedlessFetch(person.cookie, world.bridge.origin, gate) : browserFetch(person.cookie, world.bridge.origin, gate.before, gate.after), world.bridge.origin);
}
const chats = async (world: World, reader: string, room: string, sender: string) => (await stored(world, reader, room)).filter((message) => message.kind === "Chat" && message.sender === sender);
const listed = (opened: Opened, room: string) => (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === room);

test("U16-01, P1: a demotion read by the identity and the loss of another room end none of the person's acts; their answers settle them", async () => {
  for (const reduction of ["a demotion", "the loss of another room"] as const) {
    const world = await openWorld();
    try {
      const operator = world.signIn("operator");
      await world.join(operator, "acts");
      await world.join(operator, "elsewhere");
      const gate = new Gate();
      const api = gated(world, operator, gate, true);
      const opened = await open(world, operator, api);
      await enter(opened, "elsewhere");
      await enter(opened, "acts");
      gate.holdAnswers(SAY);
      gate.holdAnswers(JOIN);
      opened.workspace.setDraft("acts", "an act of the person");
      assert.equal(opened.workspace.send("acts"), true);
      const joining = opened.workspace.join("third-room", "", null);
      await gate.arrived(SAY);
      await gate.arrived(JOIN);
      opened.workspace.setDraft("acts", "the next draft");
      if (reduction === "a demotion") {
        world.service.changeAccount("operator", "demote");
        opened.workspace.authorize(await operator.api.call("whoami", null, undefined, signal()));
      } else {
        // `elsewhere` was read under this epoch; the operator is removed from it and it is read again: not-found.
        const session = world.service.signIn("operator", undefined);
        await world.service.personClient(() => session, (await operator.api.call("whoami", null, undefined, signal())).actor).leave(new LeaveRequest("elsewhere"), signal());
        world.service.fault = (operation) => operation === "roster" && (world.service.log.at(-1)!.request as { room: string }).room === "elsewhere" ? new BlabberFailure("not-found", "no such room", 404, null, null) : null;
        opened.workspace.retryRoster("elsewhere");
        await until(opened.changes, () => !listed(opened, "acts") || opened.workspace.snapshot().rooms.loading, "the epoch reduced");
        world.service.fault = () => null;
      }
      same(states(opened, "acts"), ["sending"], `the message sending stays (${reduction})`);
      same(part(opened, "acts")!.draft.text, "the next draft", `the draft stays (${reduction})`);
      same(api.calls.filter((call) => call.name === "say" || call.name === "join").map((call) => call.signal.aborted), [false, false], `no act aborted (${reduction})`);
      gate.releaseAnswers(SAY);
      gate.releaseAnswers(JOIN);
      same(await joining, { kind: "done" }, `the join settles (${reduction})`);
      await until(opened.changes, () => states(opened, "acts")[0] === "sent", `the send settles as stored (${reduction})`);
      same(says(world, "operator").length, 1, `sent once (${reduction})`);
      opened.workspace.dispose();
    } finally { world.service.fault = () => null; await world.close(); }
  }
});

test("U16-01, P1: a rooms frame with the identity read held: the acts go on; their answers paint nothing privileged; an ordinary hint reduces nothing", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    const alice = world.signIn("alice");
    await world.join(operator, "shared");
    await world.join(alice, "shared");
    await world.join(alice, "admin-only");
    await world.say(alice, "admin-only", "privileged words");
    const gate = new Gate();
    const api = gated(world, operator, gate, true);
    const opened = await open(world, operator, api, true);
    await until(opened.changes, () => opened.workspace.snapshot().live.kind === "live" && listed(opened, "admin-only"), "the socket, and the room only an administrator reads");
    await enter(opened, "shared");
    gate.holdAnswers(SAY);
    gate.holdAnswers(JOIN);
    opened.workspace.setDraft("shared", "while the role changes");
    opened.workspace.send("shared");
    const joining = opened.workspace.join("admin-only", "", null);
    await gate.arrived(SAY);
    await gate.arrived(JOIN);
    // The frame: privileged data goes at once; the identity is never confirmed in this case (the shell's read held).
    world.service.changeAccount("operator", "demote");
    await until(opened.changes, () => !listed(opened, "admin-only"), "the privileged room purged");
    same(states(opened, "shared"), ["sending"], "the act goes on");
    const before = api.calls.length;
    gate.releaseAnswers(SAY);
    gate.releaseAnswers(JOIN);
    same(await joining, { kind: "done" }, "the join settles");
    await until(opened.changes, () => states(opened, "shared")[0] === "sent", "the send settles");
    same(api.calls.slice(before).filter((call) => call.othersDirect).length, 0, "nothing read with the switch");
    same(world.service.log.filter((call) => call.operation === "history" && call.account === "operator" && (call.request as { room: string }).room === "admin-only").length, 0,
      "the room joined while the role awaits confirmation is not read into the shown room");
    // An ordinary hint that reduces nothing: the next send works as before.
    await world.say(alice, "shared", "an ordinary commit");
    opened.workspace.setDraft("shared", "after the hint");
    assert.equal(opened.workspace.send("shared"), true, "Send works");
    await until(opened.changes, () => states(opened, "shared")[1] === "sent", "settled");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("U16-01, P1 (c): the acts of a room go with the room when it leaves the page; another room's acts stay", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "going");
    await world.join(alice, "staying");
    const gate = new Gate();
    const api = gated(world, alice, gate, true);
    const opened = await open(world, alice, api);
    await enter(opened, "staying");
    opened.workspace.setDraft("staying", "a draft that stays");
    await enter(opened, "going");
    gate.holdAnswers(SAY);
    opened.workspace.setDraft("going", "into a room about to go");
    opened.workspace.send("going");
    await gate.arrived(SAY);
    opened.workspace.setDraft("going", "a draft of the room that goes");
    // The room leaves the page: its history answers not-found (retention removed the account's last record).
    world.service.fault = (operation) => operation === "history" ? new BlabberFailure("not-found", "no such room", 404, null, null) : null;
    opened.workspace.retryTimeline("going");
    await until(opened.changes, () => part(opened, "going") === undefined, "the room's acts gone with it");
    world.service.fault = () => null;
    assert.equal(api.calls.find((call) => call.name === "say")!.signal.aborted, true, "its send aborted");
    same(part(opened, "staying")?.draft.text, "a draft that stays", "another room's draft stays");
    gate.releaseAnswers(SAY);
    await api.calls.find((call) => call.name === "say")!.settled;
    opened.workspace.retryRooms();
    await until(opened.changes, () => !opened.workspace.snapshot().rooms.loading, "a read after the answer");
    same(part(opened, "going"), undefined, "its late answer applies nothing");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("U16-02, P2: a direct draft never becomes a room draft by subtraction: the last recipient removed, an empty direct reply cleared", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "private");
    const agent = await puller(world, "bob", "agent", "private");
    const flaky = await puller(world, "bob", "flaky", "private");
    const bob = world.service.sessionClient(world.service.issueToken("bob"));
    const lonely = (await bob.post(new PostRequest("private", "pi:bob-flaky", ["alice/human"], "only for alice", undefined, "lonely-1"), signal())).seq;
    await flaky.detach();
    const opened = await open(world, alice);
    await enter(opened, "private");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.messages.some((message) => message.seq === lonely), "the direct message");
    opened.workspace.addRecipient("private", agent.handle);
    opened.workspace.setDraft("private", "private words");
    opened.workspace.removeRecipient("private", agent.handle);
    assert.equal(opened.workspace.send("private"), false, "removing the last recipient leaves a direct draft without a recipient");
    opened.workspace.reply("private", lonely);
    opened.workspace.cancelReply("private");
    assert.equal(opened.workspace.send("private"), false, "clearing a direct reply with nobody preset leaves it direct");
    same(says(world, "alice").length, 0, "nothing reached the service");
    opened.workspace.chooseRoom("private");
    assert.equal(opened.workspace.send("private"), true, "the room chosen explicitly");
    await until(opened.changes, () => states(opened, "private")[0] === "sent", "sent");
    same(says(world, "alice").map((request) => [...request.to]), [[]], "to the room, as chosen");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("U16-03, R54, P3: after an uncertain attempt a refusal that does not establish the fate keeps the frozen request; the replay is one message", async () => {
  for (const refusal of [new BlabberFailure("rate-limited", "too many posts", 429, 5_000, null), new BlabberFailure("invalid", "a malformed request", 400, null, null),
    new BlabberFailure("forbidden", "refused", 403, null, null), new BlabberFailure("version-mismatch", "version", 400, null, null)]) {
    const world = await openWorld();
    try {
      const alice = world.signIn("alice");
      await world.join(alice, "fate");
      const lose = { path: SAY, when: () => true };
      const opened = await open(world, alice, losing(alice, world, lose));
      await enter(opened, "fate");
      opened.workspace.setDraft("fate", "stored, answer lost");
      opened.workspace.send("fate");
      await until(opened.changes, () => states(opened, "fate")[0] === "uncertain", "not confirmed");
      const requestId = outgoing(opened, "fate")[0]!.send.requestId;
      lose.when = () => false;
      world.service.fault = (operation) => operation === "say" ? refusal : null;
      opened.workspace.retrySend("fate", requestId);
      await until(opened.changes, () => states(opened, "fate")[0] !== "sending", `the retry's answer (${refusal.code})`);
      world.service.fault = () => null;
      same([states(opened, "fate"), part(opened, "fate")!.draft.text], [["uncertain"], ""], `still not confirmed, nothing put back (${refusal.code})`);
      await world.page.advance(5_000);
      opened.workspace.retrySend("fate", requestId);
      await until(opened.changes, () => states(opened, "fate")[0] === "sent", `the replay (${refusal.code})`);
      same(new Set(says(world, "alice").map((request) => request.requestId)), new Set([requestId]), `one request id (${refusal.code})`);
      same((await chats(world, "alice", "fate", "alice/human")).length, 1, `one message in the service's record (${refusal.code})`);
      opened.workspace.dispose();
    } finally { world.service.fault = () => null; await world.close(); }
  }
});

test("P3 as amended: after an uncertain attempt, a refusal evaluated after the lookup (room-archived) shows Not sent with Retry; nothing returns to the composer by itself", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "settled");
    const opened = await open(world, alice);
    await enter(opened, "settled");
    world.service.fault = (operation) => operation === "say" ? new BlabberFailure("unavailable", "outage", 503, 1_000, null) : null;
    opened.workspace.setDraft("settled", "not stored");
    opened.workspace.send("settled");
    await until(opened.changes, () => states(opened, "settled")[0] === "uncertain", "not confirmed (unavailable)");
    world.service.fault = () => null;
    // U16-10: during the 503's Retry-After neither a Send of a non-empty draft nor Retry reaches the service.
    const requests = says(world, "alice").length;
    opened.workspace.setDraft("settled", "another message");
    assert.equal(opened.workspace.send("settled"), false, "the 503's Retry-After paces the route (P3, P5)");
    opened.workspace.retrySend("settled", outgoing(opened, "settled")[0]!.send.requestId);
    same([says(world, "alice").length, states(opened, "settled")], [requests, ["uncertain"]], "neither Send nor Retry during the pause");
    opened.workspace.setDraft("settled", "");
    await archive(world, "settled", true);
    await world.page.advance(1_000);
    opened.workspace.retrySend("settled", outgoing(opened, "settled")[0]!.send.requestId);
    await until(opened.changes, () => states(opened, "settled")[0] === "refused", "settled as not stored by this attempt");
    // P3 as amended: an act that had an uncertain attempt shows "Not sent" with the reason; nothing returns by itself.
    const state = outgoing(opened, "settled")[0]!.state;
    same([state.kind === "refused" && state.refusal.kind, state.kind === "refused" && state.retryable, part(opened, "settled")!.draft.text], ["room-archived", true, ""], "Not sent, Retry kept, the composer untouched");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("U16-04, P3: every attempt has a deadline; a late success of an earlier attempt settles the act; a late refusal of an earlier attempt settles nothing once a later one was sent", async () => {
  for (const late of ["success", "refusal"] as const) {
    const world = await openWorld();
    try {
      const alice = world.signIn("alice");
      await world.join(alice, "deadline");
      const gate = new Gate();
      const opened = await open(world, alice, gated(world, alice, gate));
      await enter(opened, "deadline");
      gate.holdAnswers(SAY);
      if (late === "refusal") world.service.fault = (operation) => operation === "say" && says(world, "alice").length === 1 ? new BlabberFailure("conflict", "identical", 409, null, "duplicate-body") : null;
      opened.workspace.setDraft("deadline", "slow");
      opened.workspace.send("deadline");
      await gate.arrived(SAY);
      await world.page.advance(WORKSPACE_TIMING.attemptMs - 1);
      same(states(opened, "deadline"), ["sending"], "not before the deadline");
      await world.page.advance(1);
      same(states(opened, "deadline"), ["uncertain"], "Not confirmed at the deadline");
      opened.workspace.retrySend("deadline", outgoing(opened, "deadline")[0]!.send.requestId);
      await gate.arrivedAll(SAY, 2);
      world.service.fault = () => null;
      gate.releaseOne(SAY);
      if (late === "success") {
        await until(opened.changes, () => states(opened, "deadline")[0] === "sent", "the first attempt's late success settles the act");
        gate.releaseAnswers(SAY);
      } else {
        await opened.api.call("versions", null, undefined, signal());
        same([states(opened, "deadline"), part(opened, "deadline")!.draft.text], [["sending"], ""], "the earlier attempt's refusal settles nothing");
        gate.releaseAnswers(SAY);
        await until(opened.changes, () => states(opened, "deadline")[0] === "sent", "the later attempt settles it");
      }
      same(new Set(says(world, "alice").map((request) => request.requestId)).size, 1, "one request id");
      opened.workspace.dispose();
    } finally { world.service.fault = () => null; await world.close(); }
  }
});

test("U16-06, P5: one deadline per route, the latest; a read mark due during a pause is sent after it without a newer message", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "paced");
    await puller(world, "bob", "talker", "paced");
    const bob = world.service.sessionClient(world.service.issueToken("bob"));
    const seq = (await bob.post(new PostRequest("paced", "pi:bob-talker", [], "to be read", undefined, "p-1"), signal())).seq;
    const gate = new Gate();
    const opened = await open(world, alice, gated(world, alice, gate));
    await enter(opened, "paced");
    // Two sends answered 429: the longer deadline first, then the shorter: the longer stands.
    gate.holdAnswers(SAY);
    let answers = 0;
    world.service.fault = (operation) => operation === "say" ? new BlabberFailure("rate-limited", "too many posts", 429, ++answers === 1 ? 30_000 : 5_000, null) : null;
    opened.workspace.setDraft("paced", "first");
    opened.workspace.send("paced");
    opened.workspace.setDraft("paced", "second");
    opened.workspace.send("paced");
    await gate.arrivedAll(SAY, 2);
    gate.releaseAnswers(SAY);
    await until(opened.changes, () => outgoing(opened, "paced").every((entry) => entry.state.kind !== "sending"), "both answered");
    world.service.fault = () => null;
    await world.page.advance(6_000);
    opened.workspace.setDraft("paced", "third");
    assert.equal(opened.workspace.send("paced"), false, "the longer deadline stands");
    // The read mark: answered 429, then displayed again during the pause; after it, sent without a newer message.
    world.service.fault = (operation) => operation === "readMark" ? new BlabberFailure("rate-limited", "too many requests", 429, 10_000, null) : null;
    opened.workspace.displayed("paced", seq);
    await until(opened.changes, () => opened.workspace.snapshot().paced.has("readMark"), "paced");
    world.service.fault = () => null;
    const marks = () => world.service.log.filter((call) => call.operation === "readMark").length;
    gate.hold(READ_MARK);
    opened.workspace.displayed("paced", seq);
    same([marks(), gate.count(READ_MARK)], [1, 0], "nothing during the pause");
    gate.release(READ_MARK);
    await world.page.advance(10_000);
    await until(opened.changes, () => opened.workspace.snapshot().rooms.value?.find((entry) => entry.room.id === "paced")?.readSeq === seq, "the mark sent after the pause");
    same(marks(), 2, "once");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("U16-07, P7: after Leave succeeded, no send and no read mark, whatever a held list read says; a refused mark is not sent again on a new display; frozen sends stay replayable", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "left");
    await puller(world, "bob", "talker", "left");
    const bob = world.service.sessionClient(world.service.issueToken("bob"));
    const seq = (await bob.post(new PostRequest("left", "pi:bob-talker", [], "a line", undefined, "l-1"), signal())).seq;
    const gate = new Gate();
    const lose = { path: SAY, when: () => true };
    const inner = browserFetch(alice.cookie, world.bridge.origin, gate.before, gate.after);
    const api = new Api(async (input, init) => { const response = await inner(input, init); if (new URL(String(input)).pathname === SAY && lose.when()) throw new TypeError("reset"); return response; }, world.bridge.origin);
    const opened = await open(world, alice, api);
    await enter(opened, "left");
    // A refused mark: displayed again, not sent again.
    world.service.fault = (operation) => operation === "readMark" ? new BlabberFailure("forbidden", "not joined", 403, null, null) : null;
    opened.workspace.displayed("left", seq);
    // The refusal handled: the room list it asks for has reached the service.
    await until(opened.changes, () => { const at = world.service.log.findIndex((call) => call.operation === "readMark"); return at >= 0 && world.service.log.slice(at).some((call) => call.operation === "rooms"); }, "refused and handled");
    world.service.fault = () => null;
    // A request started reaches the gate synchronously: its count says at once whether one was sent.
    gate.hold(READ_MARK);
    opened.workspace.displayed("left", seq);
    same(gate.count(READ_MARK), 0, "a refused mark is not sent again on a new display");
    gate.release(READ_MARK);
    // A frozen send, then Leave with the list read held.
    opened.workspace.setDraft("left", "before leaving");
    opened.workspace.send("left");
    await until(opened.changes, () => states(opened, "left")[0] === "uncertain", "not confirmed");
    lose.when = () => false;
    gate.holdAnswers(ROOMS);
    same(await opened.workspace.leave("left"), { kind: "done" }, "left");
    opened.workspace.setDraft("left", "after leaving");
    assert.equal(opened.workspace.send("left"), false, "no new message after Leave");
    const later = (await bob.post(new PostRequest("left", "pi:bob-talker", [], "another line", undefined, "l-2"), signal())).seq;
    gate.hold(READ_MARK);
    opened.workspace.displayed("left", later);
    same(gate.count(READ_MARK), 0, "no read mark after Leave");
    gate.release(READ_MARK);
    opened.workspace.retrySend("left", outgoing(opened, "left")[0]!.send.requestId);
    await until(opened.changes, () => states(opened, "left")[0] === "sent", "the frozen send is replayed (R15)");
    gate.releaseAnswers(ROOMS);
    same((await chats(world, "bob", "left", "alice/human")).length, 1, "one message");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

test("U16-09: a late refusal is put back only into a composer unchanged since that send: a recipient-only or reply-only edit keeps the new draft", async () => {
  for (const edit of ["recipient", "reply"] as const) {
    const world = await openWorld();
    try {
      const alice = world.signIn("alice");
      await world.join(alice, "edits");
      const agent = await puller(world, "bob", "agent", "edits");
      const bob = world.service.sessionClient(world.service.issueToken("bob"));
      const target = (await bob.post(new PostRequest("edits", "pi:bob-agent", [], "a room line", undefined, "e-1"), signal())).seq;
      const gate = new Gate();
      const opened = await open(world, alice, gated(world, alice, gate));
      await enter(opened, "edits");
      await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.messages.some((message) => message.seq === target), "the room line");
      world.service.fault = (operation) => operation === "say" ? new BlabberFailure("conflict", "identical", 409, null, "duplicate-body") : null;
      gate.holdAnswers(SAY);
      opened.workspace.setDraft("edits", "refused later");
      opened.workspace.send("edits");
      await gate.arrived(SAY);
      if (edit === "recipient") opened.workspace.addRecipient("edits", agent.handle); else opened.workspace.reply("edits", target);
      const draft = part(opened, "edits")!.draft;
      gate.releaseAnswers(SAY);
      await until(opened.changes, () => states(opened, "edits")[0] === "refused", `kept as Not sent (${edit})`);
      same(part(opened, "edits")!.draft, draft, `the new draft untouched (${edit})`);
      opened.workspace.dispose();
    } finally { world.service.fault = () => null; await world.close(); }
  }
});

test("U16-12: sequence-exhausted for say and for a join that changes the topic; room-full for a join; by code and reason", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "last-seq");
    const opened = await open(world, alice);
    await enter(opened, "last-seq");
    world.service.setHead("last-seq", I32_MAX);
    opened.workspace.setDraft("last-seq", "one too many");
    opened.workspace.send("last-seq");
    await until(opened.changes, () => part(opened, "last-seq")!.refusal !== null, "refused");
    const limits = opened.workspace.snapshot().identity.limits;
    same(part(opened, "last-seq")!.refusal!.refusal.kind, "sequence-exhausted", "say: sequence-exhausted");
    same(sendRefusalWords(part(opened, "last-seq")!.refusal!.refusal, "", limits, [], 0), "This room has used up its sequence numbers: nothing more can be posted in it.", "its words");
    const topic = await opened.workspace.join("last-seq", "", "a new topic");
    assert.ok(topic.kind === "refused" && topic.refusal.kind === "sequence-exhausted", "a join that changes the topic: sequence-exhausted");
    same(joinRefusalWords("last-seq", topic.refusal, 0, limits), "The topic cannot be set: the room last-seq has used up its sequence numbers.", "its words");
    // room-full: the room at its limit of active participants.
    const ci = world.service.sessionClient(world.service.issueToken("ci"));
    for (let index = 0; index < PRODUCTION_LIMITS.participantsPerRoom; index++) {
      await ci.attach(new AttachRequest("crowded", `pi:s${index}`, new AgentInfo("ci", "h", "pi", `s${index}`, "", ""), `n${index}`, "", Accept.Room, undefined), signal());
    }
    const full = await opened.workspace.join("crowded", "", null);
    assert.ok(full.kind === "refused" && full.refusal.kind === "room-full", "room-full");
    same(joinRefusalWords("crowded", full.refusal, 0, limits), `The room crowded is full: it has its limit of ${limits.participantsPerRoom} active participants.`, "its words");
    same(classify(new ApiFailure(400, "invalid", "m", "sequence-exhausted", null), 0).kind, "generic", "the reason only under its code");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("P8: a forbidden to an ordinary act is a refusal of that act with the server's message, and the identity and the rooms are read again", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "refused-act");
    const opened = await open(world, alice);
    await enter(opened, "refused-act");
    const identifies = opened.identifies.length;
    const lists = world.service.log.filter((call) => call.operation === "rooms").length;
    world.service.fault = (operation) => operation === "say" ? new BlabberFailure("forbidden", "the person has not joined the room", 403, null, null) : null;
    opened.workspace.setDraft("refused-act", "refused");
    opened.workspace.send("refused-act");
    await until(opened.changes, () => part(opened, "refused-act")!.refusal !== null, "refused");
    world.service.fault = () => null;
    const refusal = part(opened, "refused-act")!.refusal!.refusal;
    same(refusal, { kind: "generic", code: "forbidden", message: "the person has not joined the room" }, "its code's refusal, the server's message");
    same(opened.ends, [], "the workspace goes on (no refusal of the page)");
    assert.ok(opened.identifies.length > identifies, "the identity is read again");
    await until(opened.changes, () => world.service.log.filter((call) => call.operation === "rooms").length > lists, "the rooms are read again");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});
