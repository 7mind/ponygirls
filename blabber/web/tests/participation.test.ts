/**
 * The person's part (U16) through the real workspace against the in-memory service behind its HTTP bridge: join, leave,
 * sending to the room and directly, replies under R14, the frozen retry of an uncertain send, every refusal of `say` by
 * its code and reason, read marks, and the authority epoch of mutations.
 *
 * What the service received is read from the service itself: its log of requests (each `say` with its recipients,
 * reply link and `requestId`) and its record of the room (a history read of its own), never from what the page shows.
 * Uncertain sends come from a transport that loses the answer after the server acted; obsolete answers from one that
 * delivers them despite an abort (`heedlessFetch`). Time stands on both clocks unless a case moves it; a case waits
 * for change notices, a gate's arrivals or a call's settlement. No failure prints a message's text.
 */
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
import { test } from "node:test";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import type { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { RecipientOutlook } from "@ponygirls/blabber-api/blabber/api/RecipientOutlook.js";
import type { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { Api, ApiFailure } from "../src/api.ts";
import { classify, replyDraft, type Outgoing, type RoomParticipation } from "../src/participation.ts";
import { outlookLine, ownAgentsLines, sendRefusalWords } from "../src/words.ts";
import { Workspace, WORKSPACE_TIMING, type WorkspaceEnd } from "../src/workspace.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { PRODUCTION_LIMITS } from "../../contract-suite/src/limits.ts";
import { actorOf } from "../../contract-suite/src/memory/service.ts";
import { browserFetch, Gate, heedlessFetch, openWorld, RecordingApi, until, type Changes, type Person, type World } from "./support.ts";

/** A comparison whose failure names what differs, never a message's text. */
function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }

const SAY = "/api/v1/say", JOIN = "/api/v1/join";
const signal = () => new AbortController().signal;
const MINUTE_MS = 60_000;

interface Opened { workspace: Workspace; ends: WorkspaceEnd[]; changes: Changes; api: Api }

async function open(world: World, person: Person, api: Api = person.api): Promise<Opened> {
  const identity: Identity = await person.api.call("whoami", null, undefined, signal());
  const ends: WorkspaceEnd[] = [];
  const listeners = new Set<() => void>();
  const workspace = new Workspace(identity, {
    api, clock: world.page, live: null, timing: WORKSPACE_TIMING, reconnected: () => undefined, identify: () => undefined,
    ended: (end) => { ends.push(end); for (const listener of [...listeners]) listener(); },
  });
  const changes: Changes = { subscribe(listener) { listeners.add(listener); const stop = workspace.subscribe(listener); return () => { listeners.delete(listener); stop(); }; } };
  return { workspace, ends, changes, api };
}

/** Opens `room` and waits for its timeline, roster and list entry. */
async function enter(opened: Opened, room: string): Promise<void> {
  opened.workspace.openRoom(room, null);
  await until(opened.changes, () => {
    const snapshot = opened.workspace.snapshot();
    return snapshot.room?.timeline.loading === false && snapshot.room.roster.value !== null && (snapshot.rooms.value ?? []).some((entry) => entry.room.id === room);
  }, "the room, its roster and its list entry");
}

const part = (opened: Opened, room: string): RoomParticipation | undefined => opened.workspace.snapshot().participation.rooms.get(room);
const outgoing = (opened: Opened, room: string): readonly Outgoing[] => part(opened, room)?.outgoing ?? [];
const states = (opened: Opened, room: string): string[] => outgoing(opened, room).map((entry) => entry.state.kind);

/** Every `say` the service received from `account`, in order. */
function says(world: World, account: string): SayRequest[] {
  return world.service.log.filter((call) => call.operation === "say" && call.account === account).map((call) => call.request as SayRequest);
}
const sent = (request: SayRequest) => ({ room: request.room, to: [...request.to], replyTo: request.replyTo ?? null, requestId: request.requestId });

/** The service's own record of the room, as `account` may read it. */
async function stored(world: World, account: string, room: string): Promise<Message[]> {
  const session = world.service.signIn(account, undefined);
  return (await world.service.personClient(() => session, actorOf(account)).history(new HistoryRequest(room, undefined, undefined, PRODUCTION_LIMITS.historyMaxLimit, false), signal())).messages;
}

/** An agent session that attaches and pulls (reporting `activity`). */
async function puller(world: World, account: string, nick: string, room: string, options: { accept?: Accept } = {}) {
  const client = world.service.sessionClient(world.service.issueToken(account));
  const sessionKey = `pi:${account}-${nick}`;
  await client.attach(new AttachRequest(room, sessionKey, new AgentInfo(account, "host-1.example", "pi", `${account}-${nick}`, "model-x", "high"), nick, "", options.accept ?? Accept.Room, undefined), signal());
  let cursor = 0;
  return {
    handle: `${account}/${nick}`,
    async pull(activity: Activity = Activity.Idle): Promise<Message[]> {
      const result = await client.pull(new PullRequest(room, sessionKey, cursor, PRODUCTION_LIMITS.pullMaxLimit, 0, activity), signal());
      cursor = result.next;
      return result.messages;
    },
    async detach(): Promise<void> { await client.detach(new DetachRequest(room, sessionKey, undefined), signal()); },
  };
}

/** A browser transport that loses the answer of requests to `path` matching `lose` after the server acted on them (the
 * connection failed after the request left): the page gets no answer; the service has acted. */
function losing(person: Person, world: World, lose: { path: string; when: () => boolean }): Api {
  const inner = browserFetch(person.cookie, world.bridge.origin);
  return new Api(async (input, init) => {
    const response = await inner(input, init);
    if (new URL(String(input)).pathname === lose.path && lose.when()) throw new TypeError("the connection was reset");
    return response;
  }, world.bridge.origin);
}

async function archive(world: World, room: string, archived: boolean): Promise<void> {
  const session = world.service.signIn("operator", undefined);
  await world.service.personClient(() => session, actorOf("operator")).archive(new ArchiveRequest(room, archived), signal());
}

test("join creates the room, with a topic; the person's read mark starts at the head after its topic; a room message is pulled by an attached session", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    const opened = await open(world, alice);
    const outcome = await opened.workspace.join("fresh-room", "release notes", "release 2.4");
    same(outcome, { kind: "done" }, "the join is done");
    await until(opened.changes, () => (opened.workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "fresh-room" && entry.joined), "the room listed as joined");
    const entry = opened.workspace.snapshot().rooms.value!.find((candidate) => candidate.room.id === "fresh-room")!;
    same([entry.room.topic, entry.readSeq, entry.room.lastSeq], ["release 2.4", 1, 1], "the topic, its System message, and the mark after it (R3, R19, R20)");
    const agent = await puller(world, "bob", "reviewer", "fresh-room");
    await enter(opened, "fresh-room");
    opened.workspace.setDraft("fresh-room", "to everyone");
    assert.equal(opened.workspace.send("fresh-room"), true, "sent");
    await until(opened.changes, () => states(opened, "fresh-room")[0] === "sent", "confirmed");
    same(says(world, "alice").map(sent), [{ room: "fresh-room", to: [], replyTo: null, requestId: outgoing(opened, "fresh-room")[0]!.send.requestId }], "one say, to the room");
    const pulled = await agent.pull();
    same(pulled.filter((message) => message.kind === "Chat").map((message) => [message.sender, message.to]), [["alice/human", []]], "the attached session pulls the room message");
    same((await stored(world, "bob", "fresh-room")).filter((message) => message.kind === "Chat").length, 1, "one message in the service's record");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.messages.some((message) => message.sender === "alice/human"), "the timeline read it");
    same(part(opened, "fresh-room")!.draft.text, "", "the composer is empty again");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a direct message reaches exactly the recipients chosen; one not addressed does not pull it; recipients stay with the draft", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "dm-room");
    const one = await puller(world, "bob", "one", "dm-room");
    const two = await puller(world, "carol", "two", "dm-room");
    const other = await puller(world, "carol", "other", "dm-room");
    const opened = await open(world, alice);
    await enter(opened, "dm-room");
    opened.workspace.addRecipient("dm-room", one.handle);
    opened.workspace.addRecipient("dm-room", two.handle);
    opened.workspace.addRecipient("dm-room", "alice/human");
    opened.workspace.setDraft("dm-room", "for two of you");
    assert.equal(opened.workspace.send("dm-room"), true);
    await until(opened.changes, () => states(opened, "dm-room")[0] === "sent", "confirmed");
    same(says(world, "alice").map((request) => [...request.to]), [[one.handle, two.handle]], "the service received the two recipients, in order, never the person");
    same((await one.pull()).map((message) => message.to), [[one.handle, two.handle]], "the first recipient pulls it");
    same((await two.pull()).map((message) => message.to), [[one.handle, two.handle]], "the second recipient pulls it");
    same((await other.pull()).length, 0, "a session not addressed pulls nothing");
    same(part(opened, "dm-room")!.draft.to, [one.handle, two.handle], "the recipients stay shown for the next message");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a reply to a direct message goes to its participants without the person, those who left taken out and named; 'Send without the reply link' keeps them and drops the link", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    const carol = world.signIn("carol");
    await world.join(alice, "replies");
    await world.join(carol, "replies");
    const reviewer = await puller(world, "bob", "reviewer", "replies");
    const flaky = await puller(world, "bob", "flaky", "replies");
    const bystander = await puller(world, "ci", "bystander", "replies");
    const reviewerClient = world.service.sessionClient(world.service.issueToken("bob"));
    const target = (await reviewerClient.post(new PostRequest("replies", "pi:bob-reviewer",
      ["alice/human", "carol/human", flaky.handle], "a direct question", undefined, "dm-1"), signal())).seq;
    await flaky.detach();
    const opened = await open(world, alice);
    await enter(opened, "replies");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.messages.some((message) => message.seq === target), "the direct message");
    opened.workspace.reply("replies", target);
    const draft = part(opened, "replies")!.draft;
    same(draft.to, [reviewer.handle, "carol/human"], "choice 8: everybody who took part, without the person, without the one that left");
    same(draft.note, { kind: "left", left: [flaky.handle], nobody: false, parties: ["bob", "alice", "carol"] }, "the one that left is named");
    same(draft.reply?.parties, ["bob", "alice", "carol"], "R14: the accounts that took part");
    opened.workspace.addRecipient("replies", bystander.handle);
    same(part(opened, "replies")!.draft.to, [reviewer.handle, "carol/human"], "R14: another account's session is not added to a reply to a direct message");
    opened.workspace.setDraft("replies", "the reply");
    assert.equal(opened.workspace.send("replies"), true);
    await until(opened.changes, () => states(opened, "replies")[0] === "sent", "the reply confirmed");
    // A second reply, then without its link: the recipients stay and are free again; another account may be added.
    opened.workspace.reply("replies", target);
    opened.workspace.unlinkReply("replies");
    same(part(opened, "replies")!.draft.note, { kind: "unlinked", seq: target }, "the note of 5t");
    opened.workspace.addRecipient("replies", bystander.handle);
    opened.workspace.setDraft("replies", "without the link");
    assert.equal(opened.workspace.send("replies"), true);
    await until(opened.changes, () => states(opened, "replies")[1] === "sent", "the unlinked message confirmed");
    // A reply to a room message: to the room.
    const roomMessage = (await reviewerClient.post(new PostRequest("replies", "pi:bob-reviewer", [], "a room note", undefined, "room-1"), signal())).seq;
    opened.workspace.retryTimeline("replies");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.messages.some((message) => message.seq === roomMessage), "the room message");
    opened.workspace.reply("replies", roomMessage);
    same(part(opened, "replies")!.draft.to, [], "a reply to a room message goes to the room");
    opened.workspace.setDraft("replies", "to the room, linked");
    assert.equal(opened.workspace.send("replies"), true);
    await until(opened.changes, () => states(opened, "replies")[2] === "sent", "the room reply confirmed");
    same(says(world, "alice").map((request) => ({ to: [...request.to], replyTo: request.replyTo ?? null })), [
      { to: [reviewer.handle, "carol/human"], replyTo: target },
      { to: [reviewer.handle, "carol/human", bystander.handle], replyTo: null },
      { to: [], replyTo: roomMessage },
    ], "what the service received for each of the three");
    same((await bystander.pull()).filter((message) => message.sender === "alice/human").map((message) => message.replyTo ?? null), [null, roomMessage],
      "the other account's session got only the unlinked message and the room reply");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("5f: a reply whose only other participant left presets nobody; Send waits for a recipient", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "alone");
    const flaky = await puller(world, "bob", "flaky", "alone");
    const client = world.service.sessionClient(world.service.issueToken("bob"));
    const target = (await client.post(new PostRequest("alone", "pi:bob-flaky", ["alice/human"], "retried", undefined, "dm-2"), signal())).seq;
    await flaky.detach();
    const opened = await open(world, alice);
    await enter(opened, "alone");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.messages.some((message) => message.seq === target), "the direct message");
    opened.workspace.reply("alone", target);
    same(part(opened, "alone")!.draft.note, { kind: "left", left: [flaky.handle], nobody: true, parties: ["bob", "alice"] }, "nobody preset, named");
    opened.workspace.setDraft("alone", "anyone?");
    assert.equal(opened.workspace.send("alone"), false, "Send waits for a recipient (R14: not the room)");
    same(says(world, "alice").length, 0, "nothing was sent");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the frozen retry: an uncertain send is retried with the same requestId, recipients, text and reply link; one message, also after an archive", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "frozen");
    const agent = await puller(world, "bob", "reader", "frozen");
    const lose = { path: SAY, when: () => true };
    const opened = await open(world, alice, losing(alice, world, lose));
    await enter(opened, "frozen");
    opened.workspace.addRecipient("frozen", agent.handle);
    opened.workspace.setDraft("frozen", "exactly once");
    assert.equal(opened.workspace.send("frozen"), true);
    await until(opened.changes, () => states(opened, "frozen")[0] === "uncertain", "not confirmed");
    const frozen = outgoing(opened, "frozen")[0]!.send;
    // The person changes the composer meanwhile: the frozen message does not follow it.
    opened.workspace.removeRecipient("frozen", agent.handle);
    opened.workspace.setDraft("frozen", "another draft");
    await archive(world, "frozen", true);
    lose.when = () => false;
    opened.workspace.retrySend("frozen", frozen.requestId);
    await until(opened.changes, () => states(opened, "frozen")[0] === "sent", "confirmed by the replay");
    const confirmed = outgoing(opened, "frozen")[0]!.state;
    assert.ok(confirmed.kind === "sent" && confirmed.result.replayed, "the server replayed the stored post (R15)");
    const requests = says(world, "alice").map(sent);
    same(requests, [sent(says(world, "alice")[0]!), sent(says(world, "alice")[0]!)], "the retry is the same request");
    same(requests[0], { room: "frozen", to: [agent.handle], replyTo: null, requestId: frozen.requestId }, "with the recipients shown at Send");
    same(says(world, "alice").map((request) => request.body === "exactly once"), [true, true], "and the frozen text");
    same((await stored(world, "bob", "frozen")).filter((message) => message.kind === "Chat" && message.sender === "alice/human").length, 1, "one message in the service's record");
    same(part(opened, "frozen")!.draft.text, "another draft", "the draft typed meanwhile is untouched");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the frozen retry after the person was removed: the stored post is replayed; nothing new is created", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "removed");
    const lose = { path: SAY, when: () => true };
    const opened = await open(world, alice, losing(alice, world, lose));
    await enter(opened, "removed");
    opened.workspace.setDraft("removed", "before the removal");
    opened.workspace.send("removed");
    await until(opened.changes, () => states(opened, "removed")[0] === "uncertain", "not confirmed");
    const session = world.service.signIn("operator", undefined);
    await world.service.personClient(() => session, actorOf("operator")).detach(new DetachRequest("removed", undefined, "alice/human"), signal());
    lose.when = () => false;
    opened.workspace.retrySend("removed", outgoing(opened, "removed")[0]!.send.requestId);
    await until(opened.changes, () => states(opened, "removed")[0] === "sent", "confirmed by the replay");
    same((await stored(world, "operator", "removed")).filter((message) => message.kind === "Chat" && message.sender === "alice/human").length, 1, "one message");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("every refusal of say by its code and reason: the message comes back to the composer with the words of 5i to 5l and 5o, the server's message otherwise", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "refusals");
    const leaving = await puller(world, "bob", "leaving", "refusals");
    const opened = await open(world, alice);
    await enter(opened, "refusals");
    const limits = opened.workspace.snapshot().identity.limits;
    const attempt = async (text: string, to: string[] = []): Promise<RoomParticipation> => {
      for (const handle of to) opened.workspace.addRecipient("refusals", handle);
      opened.workspace.setDraft("refusals", text);
      const before = says(world, "alice").length;
      assert.equal(opened.workspace.send("refusals"), true, "sent");
      await until(opened.changes, () => says(world, "alice").length > before && outgoing(opened, "refusals").every((entry) => entry.state.kind !== "sending"), "the answer");
      return part(opened, "refusals")!;
    };
    const words = (current: RoomParticipation, left: string[] = []) => sendRefusalWords(current.refusal!.refusal, current.refusal!.send.body, limits, left, world.page.now());
    const clear = () => { for (const handle of part(opened, "refusals")!.draft.to) opened.workspace.removeRecipient("refusals", handle); opened.workspace.setDraft("refusals", ""); };

    // duplicate-body (conflict): the same text twice within the window.
    await attempt("same words");
    let current = await attempt("same words");
    same([current.refusal?.refusal.kind, current.draft.text, current.outgoing.filter((entry) => entry.state.kind !== "sent").length], ["duplicate-body", "same words", 0], "back in the composer");
    same(words(current), "You sent the same text less than a minute ago. Change it, or wait.", "5k");
    clear();
    // recipient-not-active (invalid): the recipient detached after it was chosen.
    opened.workspace.addRecipient("refusals", leaving.handle);
    await leaving.detach();
    opened.workspace.retryRoster("refusals");
    current = await attempt("to one who left");
    same([current.refusal?.refusal.kind, current.draft.to], ["recipient-not-active", [leaving.handle]], "the frozen recipients come back");
    await until(opened.changes, () => opened.workspace.snapshot().room!.roster.value!.participants.some((participant) => participant.handle === leaving.handle && participant.presence === "Left"), "the roster read again");
    same(words(current, [leaving.handle]), `${leaving.handle} has left the room. Remove it from the recipients to send.`, "5l");
    // The person corrects the restored draft and sends it: a new act of sending with the recipients shown now.
    const refusedId = says(world, "alice").at(-1)!.requestId;
    opened.workspace.removeRecipient("refusals", leaving.handle);
    opened.workspace.addRecipient("refusals", "carol/human");
    await world.join(world.signIn("carol"), "refusals");
    opened.workspace.retryRoster("refusals");
    current = await attempt("to one who left");
    same([sent(says(world, "alice").at(-1)!).to, current.refusal], [["carol/human"], null], "sent to the recipient shown, confirmed");
    assert.notEqual(says(world, "alice").at(-1)!.requestId, refusedId, "a refused request id is not used for the corrected message");
    clear();
    // Injected where the page itself prevents the cause: too-large (413), reply-audience, a reason the page does not know.
    const injected: Array<[BlabberFailure, string, string]> = [
      [new BlabberFailure("too-large", "body exceeds the limit", 413, null, null), "too-large", `Too large: 5 bytes; a message may have at most ${limits.bodyBytes.toLocaleString("en-GB")} bytes.`],
      [new BlabberFailure("invalid", "a reply to a direct message can only be addressed to its participants", 400, null, "reply-audience"), "reply-audience", "a reply to a direct message can only be addressed to its participants"],
      [new BlabberFailure("conflict", "a refusal of a later version", 409, null, "a-reason-of-tomorrow"), "generic", "a refusal of a later version"],
      [new BlabberFailure("invalid", "not this way", 400, null, "duplicate-body"), "generic", "not this way"],
    ];
    for (const [failure, kind, expected] of injected) {
      world.service.fault = (operation) => operation === "say" ? failure : null;
      current = await attempt("small");
      world.service.fault = () => null;
      same(current.refusal?.refusal.kind, kind, `classified by code first, then reason (${kind})`);
      same(words(current), expected, `the words of ${kind}`);
      clear();
    }
    // room-archived (conflict).
    await archive(world, "refusals", true);
    current = await attempt("into an archived room");
    same([current.refusal?.refusal.kind, words(current)], ["room-archived", "This room is archived. Its history stays readable; nobody can post or join."], "5o");
    await archive(world, "refusals", false);
    // The archive detached everybody; nobody is attached again by reopening (5.5).
    await world.join(alice, "refusals");
    clear();
    // rate-limited (429, Retry-After): the posts per minute; nothing of say is sent before the deadline.
    let posted = 0;
    for (; posted < limits.postsPerMinute + 1; posted++) {
      current = await attempt(`burst ${posted}`);
      if (current.refusal !== null) break;
    }
    assert.ok(current.refusal?.refusal.kind === "rate-limited", "rate-limited");
    const until_ = current.refusal.refusal.retryAt;
    assert.ok(until_ > world.page.now(), "the deadline of Retry-After");
    same(words(current), sendRefusalWords({ kind: "rate-limited", retryAt: until_ }, "", limits, [], world.page.now()), "5i");
    assert.ok(/^Rate limit: 20 messages per minute\. You can send again in \d+ s\.$/.test(words(current)), "5i's words");
    const count = says(world, "alice").length;
    assert.equal(opened.workspace.send("refusals"), false, "Send does nothing before the deadline");
    same(says(world, "alice").length, count, "nothing sent before the deadline");
    await world.page.advance(until_ - world.page.now());
    await world.scheduler.advance(MINUTE_MS);
    assert.equal(opened.workspace.send("refusals"), true, "Send works after the deadline");
    await until(opened.changes, () => outgoing(opened, "refusals").at(-1)!.state.kind === "sent", "the message after the wait");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("a refusal while the composer holds a new draft stays in the timeline as refused; the new draft is untouched", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "busy-composer");
    const gate = new Gate();
    const opened = await open(world, alice, new Api(browserFetch(alice.cookie, world.bridge.origin, gate.before, gate.after), world.bridge.origin));
    await enter(opened, "busy-composer");
    world.service.fault = (operation) => operation === "say" ? new BlabberFailure("conflict", "identical message", 409, null, "duplicate-body") : null;
    gate.holdAnswers(SAY);
    opened.workspace.setDraft("busy-composer", "first");
    opened.workspace.send("busy-composer");
    await gate.arrived(SAY);
    opened.workspace.setDraft("busy-composer", "typed meanwhile");
    gate.releaseAnswers(SAY);
    await until(opened.changes, () => states(opened, "busy-composer")[0] === "refused", "refused in the timeline");
    same(part(opened, "busy-composer")!.draft.text, "typed meanwhile", "the new draft is untouched");
    opened.workspace.dismissSend("busy-composer", outgoing(opened, "busy-composer")[0]!.send.requestId);
    same(outgoing(opened, "busy-composer").length, 0, "dismissed");
    world.service.fault = () => null;
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the epoch: an obsolete success or refusal of a send, delivered despite the abort after a demotion, is not applied; nothing is sent again", async () => {
  for (const answer of ["success", "refusal", "no answer"] as const) {
    const world = await openWorld();
    try {
      const operator = world.signIn("operator");
      await world.join(operator, "epoch");
      const gate = new Gate();
      const api = new RecordingApi(heedlessFetch(operator.cookie, world.bridge.origin, gate), world.bridge.origin);
      const opened = await open(world, operator, api);
      await enter(opened, "epoch");
      if (answer === "refusal") world.service.fault = (operation) => operation === "say" ? new BlabberFailure("conflict", "identical message", 409, null, "duplicate-body") : null;
      if (answer === "no answer") world.service.fault = (operation) => operation === "say" ? new BlabberFailure("unavailable", "outage", 503, 1000, null) : null;
      gate.holdAnswers(SAY);
      opened.workspace.setDraft("epoch", "under the old authority");
      opened.workspace.send("epoch");
      await gate.arrived(SAY);
      const call = api.calls.find((candidate) => candidate.name === "say")!;
      // The demotion, read by the shell's identity read: a confirmed reduction of authority.
      world.service.changeAccount("operator", "demote");
      opened.workspace.authorize(await operator.api.call("whoami", null, undefined, signal()));
      assert.equal(call.signal.aborted, true, `the send was aborted at the reduction (${answer})`);
      same(outgoing(opened, "epoch").length, 0, `the message sending is dropped at once (${answer})`);
      same(part(opened, "epoch")!.draft.note, { kind: "dropped" }, "the composer says so");
      same(part(opened, "epoch")!.draft.text, "", "its text is not put back to be sent as a new message");
      gate.releaseAnswers(SAY);
      await call.settled;
      world.service.fault = () => null;
      opened.workspace.retrySend("epoch", "any");
      same(outgoing(opened, "epoch").length, 0, `the obsolete answer applied nothing (${answer})`);
      same(says(world, "operator").length, 1, `nothing was sent again (${answer})`);
      opened.workspace.dispose();
    } finally { await world.close(); }
  }
});

test("the epoch: a join answered after a reduction is aborted for its dialog; a send answered after the workspace ended applies nothing", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    await world.join(operator, "seen");
    const gate = new Gate();
    const api = new RecordingApi(heedlessFetch(operator.cookie, world.bridge.origin, gate), world.bridge.origin);
    const opened = await open(world, operator, api);
    await enter(opened, "seen");
    gate.holdAnswers(JOIN);
    const joining = opened.workspace.join("elsewhere", "", null);
    await gate.arrived(JOIN);
    const epoch = opened.workspace.snapshot().participation.epoch;
    world.service.changeAccount("operator", "demote");
    opened.workspace.authorize(await operator.api.call("whoami", null, undefined, signal()));
    assert.ok(opened.workspace.snapshot().participation.epoch > epoch, "a new mutation epoch: the dialogs of the old one are discarded");
    gate.releaseAnswers(JOIN);
    same(await joining, { kind: "aborted" }, "the join's success is not applied for its dialog");
    // The workspace ends (another account) with a send under way: its success applies nothing, nothing is sent again.
    gate.holdAnswers(SAY);
    opened.workspace.setDraft("seen", "last words");
    opened.workspace.send("seen");
    await gate.arrived(SAY);
    const call = api.calls.find((candidate) => candidate.name === "say")!;
    opened.workspace.dispose();
    assert.equal(call.signal.aborted, true, "aborted with the workspace");
    same(opened.workspace.snapshot().participation.rooms.size, 0, "drafts and messages gone at once");
    const historyBefore = api.calls.filter((candidate) => candidate.name === "history").length;
    gate.releaseAnswers(SAY);
    await call.settled;
    same(opened.workspace.snapshot().participation.rooms.size, 0, "the success applied nothing");
    same(api.calls.filter((candidate) => candidate.name === "history").length, historyBefore, "and read nothing");
    same(says(world, "operator").length, 1, "nothing was sent again");
  } finally { await world.close(); }
});

test("a retry refused with actor-mismatch (another account signed in in this browser) ends the workspace with everything of it; nothing is stored for either account", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "two-accounts");
    const lose = { path: SAY, when: () => true };
    const opened = await open(world, alice, losing(alice, world, lose));
    await enter(opened, "two-accounts");
    opened.workspace.setDraft("two-accounts", "not confirmed");
    opened.workspace.send("two-accounts");
    await until(opened.changes, () => states(opened, "two-accounts")[0] === "uncertain", "not confirmed");
    lose.when = () => false;
    opened.workspace.setDraft("two-accounts", "a draft of alice");
    // bob signs in in the same browser: the cookie is bob's now.
    alice.cookie.value = world.service.signIn("bob", undefined);
    opened.workspace.retrySend("two-accounts", outgoing(opened, "two-accounts")[0]!.send.requestId);
    await until(opened.changes, () => opened.ends.length > 0, "the workspace ended");
    same(opened.ends, [{ kind: "credential-replaced" }], "actor-mismatch");
    same(opened.workspace.snapshot().participation.rooms.size, 0, "alice's pending message and draft are gone");
    same(says(world, "bob").length, 0, "no say was admitted for bob");
    same((await stored(world, "alice", "two-accounts")).filter((message) => message.kind === "Chat").map((message) => message.sender), ["alice/human"],
      "the one message of alice's first send, which the server stored; nothing under bob");
  } finally { await world.close(); }
});

test("leave: posting and read marks stop, the timeline stays readable, a second leave succeeds; join again continues the mark", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "leaving");
    await puller(world, "bob", "talker", "leaving");
    const bobClient = world.service.sessionClient(world.service.issueToken("bob"));
    const post = async (body: string) => (await bobClient.post(new PostRequest("leaving", "pi:bob-talker", [], body, undefined, `p-${body}`), signal())).seq;
    const opened = await open(world, alice);
    await enter(opened, "leaving");
    same(await opened.workspace.leave("leaving"), { kind: "done" }, "left");
    await until(opened.changes, () => opened.workspace.snapshot().rooms.value!.some((entry) => entry.room.id === "leaving" && entry.member && !entry.joined), "listed as a member room, not joined (R32)");
    const later = await post("after the leave");
    opened.workspace.retryTimeline("leaving");
    await until(opened.changes, () => opened.workspace.snapshot().room!.timeline.messages.some((message) => message.seq === later), "the timeline still reads the room");
    opened.workspace.displayed("leaving", later);
    same(world.service.log.filter((call) => call.operation === "readMark").length, 0, "no read mark from a person who left");
    opened.workspace.setDraft("leaving", "after leaving");
    world.service.fault = () => null;
    assert.equal(opened.workspace.send("leaving"), true, "the data layer sends what the view offers; the view offers no composer");
    await until(opened.changes, () => part(opened, "leaving")!.refusal !== null, "refused");
    same(part(opened, "leaving")!.refusal!.refusal.kind, "generic", "forbidden: the person has not joined (its code's generic refusal)");
    same(await opened.workspace.leave("leaving"), { kind: "done" }, "a second leave succeeds");
    same(await opened.workspace.join("leaving", "", null), { kind: "done" }, "join again");
    await until(opened.changes, () => opened.workspace.snapshot().rooms.value!.some((entry) => entry.room.id === "leaving" && entry.joined), "joined again");
    same(opened.workspace.snapshot().rooms.value!.find((entry) => entry.room.id === "leaving")!.unread, 1, "the kept mark: the message after the leave is unread (R2)");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the read mark: forward only, one request at a time, only in a visible tab; another tab sees it through the room list", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "marks");
    const bobClient = world.service.sessionClient(world.service.issueToken("bob"));
    await puller(world, "bob", "talker", "marks");
    const seqs: number[] = [];
    for (let index = 0; index < 3; index++) seqs.push((await bobClient.post(new PostRequest("marks", "pi:bob-talker", [], `line ${index}`, undefined, `m-${index}`), signal())).seq);
    const gate = new Gate();
    const opened = await open(world, alice, new Api(browserFetch(alice.cookie, world.bridge.origin, gate.before, gate.after), world.bridge.origin));
    const other = await open(world, alice);
    await enter(opened, "marks");
    other.workspace.retryRooms();
    await until(other.changes, () => other.workspace.snapshot().rooms.value?.find((entry) => entry.room.id === "marks")?.unread === 3, "the other tab counts three unread");
    opened.workspace.setVisible(false);
    opened.workspace.displayed("marks", seqs[2]!);
    same(world.service.log.filter((call) => call.operation === "readMark").length, 0, "a hidden tab moves nothing");
    opened.workspace.setVisible(true);
    gate.hold("/api/v1/read-mark");
    opened.workspace.displayed("marks", seqs[0]!);
    await gate.arrived("/api/v1/read-mark");
    opened.workspace.displayed("marks", seqs[2]!);
    opened.workspace.displayed("marks", seqs[1]!);
    same(gate.count("/api/v1/read-mark"), 1, "one request of the room at a time");
    gate.release("/api/v1/read-mark");
    await until(opened.changes, () => opened.workspace.snapshot().rooms.value?.find((entry) => entry.room.id === "marks")?.readSeq === seqs[2], "the mark at the newest displayed");
    same(world.service.log.filter((call) => call.operation === "readMark").map((call) => (call.request as { seq: number }).seq), [seqs[0], seqs[2]], "forward only, the newest wanted next");
    opened.workspace.displayed("marks", seqs[1]!);
    same(world.service.log.filter((call) => call.operation === "readMark").length, 2, "never backwards");
    other.workspace.retryRooms();
    await until(other.changes, () => other.workspace.snapshot().rooms.value?.find((entry) => entry.room.id === "marks")?.unread === 0, "the other tab learns the mark from the room list");
    same(other.workspace.snapshot().rooms.value!.find((entry) => entry.room.id === "marks")!.readSeq, seqs[2], "its mark");
    opened.workspace.dispose();
    other.workspace.dispose();
  } finally { await world.close(); }
});

test("drafts are kept per room when the page shows another room (9.6)", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "first-room");
    await world.join(alice, "second-room");
    const opened = await open(world, alice);
    await enter(opened, "first-room");
    opened.workspace.setDraft("first-room", "a draft of the first room");
    await enter(opened, "second-room");
    same(part(opened, "second-room")?.draft.text ?? "", "", "the second room's own draft");
    await enter(opened, "first-room");
    same(part(opened, "first-room")!.draft.text, "a draft of the first room", "the first room's draft is there on return (9.6)");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("the words: outlook lines of 6a to 6f, the composer's lines of Q210 and Q213, a refusal's code first", () => {
  const result = (recipients: Array<[string, Outlook]>, seq = 1047) => new PostResult(seq, "2026-11-27T14:10:00.000Z", recipients.map(([handle, outlook]) => new RecipientOutlook(handle, outlook)), false);
  same(outlookLine(result([["bob/reviewer", Outlook.Busy], ["alice/docs-bot", Outlook.IdleNoWake], ["carol/infra", Outlook.NotAccepting], ["erin/human", Outlook.Away], ["alice/api-worker", Outlook.Idle]]), true, "alice"),
    "Sent as #1047 · bob/reviewer: sees it at its next turn · alice/docs-bot: reads it at its next run, treats it as coming from you · carol/infra: does not accept messages from other accounts · erin/human: a person, away · alice/api-worker: will be woken, treats it as coming from you", "6b");
  same(outlookLine(result([["alice/docs-bot", Outlook.BudgetRestored]]), true, "alice"), "Sent as #1047 · alice/docs-bot: wake budget restored, will be woken, treats it as coming from you", "6c");
  same(outlookLine(result([["alice/docs-bot", Outlook.Held]]), true, "alice"), "Sent as #1047 · alice/docs-bot: held: waits for a prompt in its terminal, treats it as coming from you", "6d");
  same(outlookLine(result([["erin/qa-runner", Outlook.BudgetSpent], ["dmitri/bench", Outlook.Held]]), true, "alice"), "Sent as #1047 · erin/qa-runner: idle, will not wake · dmitri/bench: idle, will not wake", "6f");
  same(outlookLine(result([["alice/api-worker", Outlook.Busy], ["bob/reviewer", Outlook.Idle], ["erin/qa-runner", Outlook.BudgetSpent], ["dmitri/bench", Outlook.Held], ["alice/docs-bot", Outlook.IdleNoWake],
    ["carol/release", Outlook.BlockedOnUser], ["carol/infra", Outlook.NotAccepting], ["dmitri/load", Outlook.Unknown], ["bob/human", Outlook.Present], ["erin/human", Outlook.Away]]), false, "alice"),
    "Sent as #1047 · 10 others: 1 busy, 1 idle, 2 idle and will not wake, 1 reads it at its next run, 1 waiting for its user, 1 does not accept messages from other accounts, 1 activity not reported; people: 1 has the room open, 1 away · your own agents alice/api-worker and alice/docs-bot treat it as coming from you", "6a");
  same(outlookLine(result([]), false, "alice"), "Sent as #1047 · nobody else is in the room", "a room message with nobody else");
  const agent = (handle: string, activity: Activity) => ({ handle, owner: handle.split("/")[0]!, kind: "Agent", presence: "Online", activity }) as never;
  same(ownAgentsLines(["alice/docs-bot"], true, [agent("alice/docs-bot", Activity.IdleBudgetSpent)], "alice"),
    { line: "alice/docs-bot is your own agent: it treats this as coming from you, and it may change what it is working on.", states: [{ text: "alice/docs-bot has spent its wake budget; your message restores it and wakes it.", attention: false }] }, "5u");
  same(ownAgentsLines(["alice/docs-bot"], true, [agent("alice/docs-bot", Activity.IdleHeld)], "alice").states, [{ text: "alice/docs-bot is held: you aborted its run, or it restarted. It reads this when you type a prompt in its terminal; a message from here does not wake it.", attention: true }], "5v");
  same(ownAgentsLines(["alice/docs-bot"], true, [agent("alice/docs-bot", Activity.IdleNoWake)], "alice").states, [{ text: "alice/docs-bot has waking by chat switched off; it reads this at its next run.", attention: false }], "5w");
  same(ownAgentsLines(["bob/reviewer"], true, [agent("bob/reviewer", Activity.Idle)], "alice"), { line: null, states: [] }, "5r: no own agent, no line");
  same(ownAgentsLines([], true, [agent("alice/a", Activity.Idle), agent("alice/b", Activity.Busy), agent("bob/c", Activity.Idle)], "alice").line, "Your own agents in this room (2) read this at their next run and treat it as coming from you.", "5q");
  same(ownAgentsLines(["alice/a", "alice/b"], true, [], "alice").line, "alice/a and alice/b are your own agents: they treat this as coming from you, and it may change what they are working on.", "5p, two");
  // A reason is read only under the code that defines it.
  same(classify(new ApiFailure(409, "conflict", "m", "room-archived", null), 0).kind, "room-archived", "conflict room-archived");
  same(classify(new ApiFailure(400, "invalid", "m", "room-archived", null), 0).kind, "generic", "a reason under another code is no reason");
  same(classify(new ApiFailure(429, "rate-limited", "m", null, 3000), 10), { kind: "rate-limited", retryAt: 3010 }, "the wait of Retry-After");
  const message = { seq: 9, to: ["alice/human", "bob/x"], sender: "alice/human", actor: "alice", body: "line one\nline two" } as unknown as Message;
  same(replyDraft(message, "alice", null, "kept"), { text: "kept", to: ["bob/x"], reply: { seq: 9, sender: "alice/human", firstLine: "line one", parties: ["alice", "bob"] }, note: null }, "a reply to the person's own direct message");
});
