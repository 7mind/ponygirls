/**
 * The client contract as a suite over a client factory, so that the same
 * cases run against the in-memory implementation, against the HTTP client
 * in front of it, and later against the real server.
 *
 * The clauses are those of `blabber/models/current.baboon` (with the server
 * patterns of the agent identification) and sections 5.2 and 5.3 of the
 * design draft. Each case uses a room and session keys of its
 * own, so a persistent server can be reused between runs. The contract names
 * no failure codes; a refused call is asserted as a `BlabberFailure`.
 */
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import test from "node:test";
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
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import type { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { BlabberFailure, PROTOCOL_VERSION, type BlabberClient } from "../src/client.ts";

export type ContractAccount = "first" | "second";

export interface ContractWorld {
  /** A client authenticated as one of two different accounts. */
  client(account: ContractAccount): BlabberClient;
  close(): Promise<void>;
}

const LONG_WAIT_MS = 25_000;

function unique(prefix: string): string {
  return `${prefix}-${randomBytes(6).toString("hex")}`;
}

/** One participant of a case: a client, a session key and the handle the server assigned. */
interface Party {
  client: BlabberClient;
  key: string;
  handle: string;
  attached: AttachResult;
}

const HARNESS = "pi";

/** A session id and the session key the contract derives from it. */
function session(): { id: string; key: string } {
  const id = unique("contract");
  return { id, key: `${HARNESS}:${id}` };
}

/** The identification a case's client reports: that of a session with the given key. */
function agentFor(key: string, model: string): AgentInfo {
  return new AgentInfo("tester", "contract-host", HARNESS, key.slice(HARNESS.length + 1), model, "high");
}

function reported(agent: AgentInfo): string[] {
  return [agent.username, agent.hostname, agent.harness, agent.sessionId, agent.model, agent.effort];
}

export function blabberClientContract(label: string, open: () => Promise<ContractWorld>): void {
  const never = new AbortController().signal;

  const scenario = (name: string, body: (world: ContractWorld, room: string) => Promise<void>): void => {
    void test(`${label}: ${name}`, async () => {
      const world = await open();
      try {
        await body(world, unique("contract"));
      } finally {
        await world.close();
      }
    });
  };

  const join = async (world: ContractWorld, account: ContractAccount, room: string, nick: string, accept: Accept): Promise<Party> => {
    const client = world.client(account);
    const { key } = session();
    const attached = await client.attach(new AttachRequest(room, key, agentFor(key, "provider/model-1"), nick, `${nick} at work`, accept, undefined), never);
    return { client, key, handle: attached.participant.handle, attached };
  };
  const say = (party: Party, room: string, to: string[], body: string, replyTo?: number): Promise<PostResult> =>
    party.client.post(new PostRequest(room, party.key, to, body, replyTo, unique("request")), never);
  const poll = (party: Party, room: string, after: number, limit: number, activity: Activity): Promise<PullResult> =>
    party.client.pull(new PullRequest(room, party.key, after, limit, 0, activity), never);
  const refused = async (work: Promise<unknown>): Promise<BlabberFailure> => {
    try {
      await work;
    } catch (error) {
      assert.ok(error instanceof BlabberFailure, `a refusal is a BlabberFailure, got ${String(error)}`);
      assert.notEqual(error.code, "");
      return error;
    }
    return assert.fail("the call was not refused");
  };

  scenario("the server lists the contract version", async (world) => {
    const info = await world.client("first").versions(never);
    assert.ok(info.supported.includes(PROTOCOL_VERSION), `supported: ${info.supported.join(", ")}`);
  });

  scenario("attach creates the room and the participant; the handle is owner/nick and the cursor is the room head", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    assert.equal(alice.attached.room.id, room);
    assert.equal(alice.attached.participant.nick, "worker");
    assert.equal(alice.handle, `${alice.attached.participant.owner}/worker`);
    assert.deepEqual(reported(alice.attached.participant.agent), ["tester", "contract-host", "pi", alice.key.slice(3), "provider/model-1", "high"]);
    assert.equal(alice.attached.participant.about, "worker at work");
    assert.equal(alice.attached.cursor, alice.attached.room.lastSeq, "a new participant has no backlog");
    assert.ok(alice.attached.roster.some((participant) => participant.handle === alice.handle));
    const first = await say(alice, room, [], "before bob joined");
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    assert.notEqual(bob.attached.participant.owner, alice.attached.participant.owner, "the two accounts are different owners");
    assert.equal(bob.attached.cursor, first.seq, "the cursor of a new participant is the head at that time");
    assert.deepEqual((await poll(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages, []);
    assert.deepEqual(bob.attached.roster.map((participant) => participant.handle).sort(), [alice.handle, bob.handle].sort());
  });

  scenario("a participant created by attach is of kind agent, whatever its account's type", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    assert.equal(alice.attached.participant.kind, ParticipantKind.Agent);
    assert.equal(alice.attached.roster.find((participant) => participant.handle === alice.handle)?.kind, ParticipantKind.Agent);
    const roster = await alice.client.roster(new RosterRequest(room), never);
    assert.equal(roster.participants.find((participant) => participant.handle === alice.handle)?.kind, ParticipantKind.Agent);
  });

  scenario("a room message gets the next sequence number and reaches every other participant, not its sender", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const carol = await join(world, "second", room, "infra", Accept.Room);
    const first = await say(alice, room, [], "migration 0042 is merged");
    const second = await say(alice, room, [], "rebasing is safe", first.seq);
    assert.equal(second.seq, first.seq + 1);
    assert.equal(first.replayed, false);
    assert.deepEqual(first.recipients.map((recipient) => recipient.handle).sort(), [bob.handle, carol.handle].sort());
    const pulled = await poll(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => [message.seq, message.sender, message.body, message.to, message.kind, message.room, message.replyTo]), [
      [first.seq, alice.handle, "migration 0042 is merged", [], MessageKind.Chat, room, undefined],
      [second.seq, alice.handle, "rebasing is safe", [], MessageKind.Chat, room, first.seq],
    ]);
    assert.equal(pulled.omitted, 0);
    assert.equal(pulled.next, second.seq);
    assert.equal(pulled.messages[0]!.createdAt, first.createdAt);
    assert.deepEqual((await poll(alice, room, alice.attached.cursor, 20, Activity.Idle)).messages, [], "a participant does not receive its own messages");
    assert.deepEqual((await poll(bob, room, pulled.next, 20, Activity.Idle)).messages, [], "nothing above the returned cursor");
  });

  scenario("a direct message reaches only its recipients, and next passes it for everyone else", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const carol = await join(world, "second", room, "infra", Accept.Room);
    const direct = await say(alice, room, [bob.handle], "which commit?");
    assert.deepEqual(direct.recipients.map((recipient) => recipient.handle), [bob.handle]);
    const forBob = await poll(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(forBob.messages.map((message) => [message.seq, message.to]), [[direct.seq, [bob.handle]]]);
    const forCarol = await poll(carol, room, carol.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(forCarol.messages, []);
    assert.ok(forCarol.next >= direct.seq, "the cursor moves past a message the caller may not see");
  });

  scenario("an unknown recipient fails the post and nothing is sent", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    await refused(say(alice, room, [`${bob.attached.participant.owner}/nobody`], "hello?"));
    assert.deepEqual((await poll(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages, []);
  });

  scenario("the same request id replays the original outcome and sends nothing again", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const requestId = unique("request");
    const original = await alice.client.post(new PostRequest(room, alice.key, [], "once", undefined, requestId), never);
    const replay = await alice.client.post(new PostRequest(room, alice.key, [], "once", undefined, requestId), never);
    assert.equal(original.replayed, false);
    assert.equal(replay.replayed, true);
    assert.equal(replay.seq, original.seq);
    assert.equal(replay.createdAt, original.createdAt);
    assert.deepEqual((await poll(bob, room, bob.attached.cursor, 20, Activity.Idle)).messages.map((message) => message.seq), [original.seq]);
  });

  scenario("a pull over the limit returns the newest messages, oldest first, and the count left out", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const seqs: number[] = [];
    for (let index = 0; index < 7; index++) seqs.push((await say(alice, room, [], `message ${index}`)).seq);
    const pulled = await poll(bob, room, bob.attached.cursor, 3, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => message.seq), seqs.slice(4));
    assert.equal(pulled.omitted, 4);
    assert.equal(pulled.next, seqs[6]);
    assert.deepEqual((await poll(bob, room, pulled.next, 3, Activity.Idle)).messages, [], "the messages left out are passed, not queued");
  });

  scenario("a waiting pull returns as soon as a message for the caller is posted", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const waiting = bob.client.pull(new PullRequest(room, bob.key, bob.attached.cursor, 20, LONG_WAIT_MS, Activity.Idle), never);
    const posted = await say(alice, room, [bob.handle], "are you there?");
    const pulled = await waiting;
    assert.deepEqual(pulled.messages.map((message) => message.body), ["are you there?"]);
    assert.equal(pulled.next, posted.seq);
  });

  scenario("an aborted pull is rejected with the code aborted", async (world, room) => {
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const controller = new AbortController();
    const waiting = bob.client.pull(new PullRequest(room, bob.key, bob.attached.cursor, 20, LONG_WAIT_MS, Activity.Idle), controller.signal);
    controller.abort();
    assert.equal((await refused(waiting)).code, "aborted");
    const already = new AbortController();
    already.abort();
    assert.equal((await refused(bob.client.pull(new PullRequest(room, bob.key, 0, 20, 0, Activity.Idle), already.signal))).code, "aborted");
  });

  scenario("the sender learns each recipient's outlook from the activity it reported", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const outlookAfter = async (activity: Activity): Promise<Outlook | undefined> => {
      const pulled = await poll(bob, room, bob.attached.cursor, 1, activity);
      const sent = await say(alice, room, [bob.handle], `to a ${activity} session`);
      assert.ok(pulled.next >= bob.attached.cursor);
      return sent.recipients[0]?.outlook;
    };
    assert.equal(await outlookAfter(Activity.Busy), Outlook.Busy);
    assert.equal(await outlookAfter(Activity.Idle), Outlook.Idle);
    assert.equal(await outlookAfter(Activity.IdleNoWake), Outlook.IdleNoWake);
    assert.equal(await outlookAfter(Activity.BlockedOnUser), Outlook.BlockedOnUser);
  });

  scenario("a session that accepts only its own owner receives nothing from others, and they are told", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Own);
    const carol = await join(world, "second", room, "infra", Accept.Room);
    assert.equal(bob.attached.participant.accept, Accept.Own);
    await poll(bob, room, bob.attached.cursor, 20, Activity.Idle);
    const foreign = await say(alice, room, [bob.handle], "from another owner");
    assert.equal(foreign.recipients[0]?.outlook, Outlook.NotAccepting);
    await say(alice, room, [], "to the room from another owner");
    const own = await say(carol, room, [bob.handle], "from the same owner");
    assert.equal(own.recipients[0]?.outlook, Outlook.Idle);
    const pulled = await poll(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => message.body), ["from the same owner"]);
    // Attaching again with the other value changes the policy.
    const again = await bob.client.attach(new AttachRequest(room, bob.key, agentFor(bob.key, "provider/model-1"), "reviewer", "reviewer at work", Accept.Room, undefined), never);
    assert.equal(again.participant.accept, Accept.Room);
    assert.equal(again.participant.handle, bob.handle);
    const later = await say(alice, room, [bob.handle], "admitted now");
    assert.notEqual(later.recipients[0]?.outlook, Outlook.NotAccepting);
  });

  scenario("a returning participant gets the sequence it acknowledged as its cursor", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const first = await say(alice, room, [], "one");
    await say(alice, room, [], "two");
    // after acknowledges everything up to it.
    await poll(bob, room, first.seq, 20, Activity.Idle);
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    const third = await say(alice, room, [], "three, while bob was away");
    assert.deepEqual(third.recipients, [], "a detached participant is no recipient");
    const back = await bob.client.attach(new AttachRequest(room, bob.key, agentFor(bob.key, "provider/model-1"), "reviewer", "back", Accept.Room, undefined), never);
    assert.equal(back.cursor, first.seq);
    assert.equal(back.participant.handle, bob.handle);
    assert.deepEqual((await poll(bob, room, back.cursor, 20, Activity.Idle)).messages.map((message) => message.body), ["two", "three, while bob was away"]);
  });

  scenario("history pages the visible messages below a sequence number, oldest first", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const seqs: number[] = [];
    for (let index = 0; index < 5; index++) seqs.push((await say(alice, room, [], `room ${index}`)).seq);
    const direct = await say(bob, room, [alice.handle], "direct to alice");
    const newest = await alice.client.history(new HistoryRequest(room, undefined, 3), never);
    assert.deepEqual(newest.messages.map((message) => message.seq), [seqs[3], seqs[4], direct.seq], "own messages and received direct ones are included");
    const older = await alice.client.history(new HistoryRequest(room, seqs[3], 2), never);
    assert.deepEqual(older.messages.map((message) => message.seq), [seqs[1], seqs[2]]);
    assert.deepEqual((await alice.client.history(new HistoryRequest(room, seqs[0], 5), never)).messages, []);
    // A participant that joins later reads the earlier room messages, not other sessions' direct ones.
    const carol = await join(world, "first", room, "late", Accept.Room);
    const dave = await join(world, "second", room, "later", Accept.Room);
    assert.deepEqual((await carol.client.history(new HistoryRequest(room, undefined, 50), never)).messages.map((message) => message.seq), [...seqs, direct.seq],
      "the owner of a recipient sees the direct message");
    assert.equal((await dave.client.history(new HistoryRequest(room, undefined, 50), never)).messages.length, 6, "and so does the owner of its sender");
  });

  scenario("the roster lists the participants with what they reported", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Own);
    await poll(bob, room, bob.attached.cursor, 20, Activity.Busy);
    const roster = await alice.client.roster(new RosterRequest(room), never);
    assert.equal(roster.room.id, room);
    const row = roster.participants.find((participant) => participant.handle === bob.handle);
    assert.ok(row !== undefined);
    assert.deepEqual([row.nick, row.about, row.activity, row.accept, row.presence], ["reviewer", "reviewer at work", Activity.Busy, Accept.Own, Presence.Online]);
    assert.deepEqual(reported(row.agent), ["tester", "contract-host", "pi", bob.key.slice(3), "provider/model-1", "high"]);
    await bob.client.detach(new DetachRequest(room, bob.key, undefined), never);
    const after = await alice.client.roster(new RosterRequest(room), never);
    const gone = after.participants.find((participant) => participant.handle === bob.handle);
    assert.ok(gone === undefined || gone.presence === Presence.Left, "a detached participant has left");
  });

  scenario("post, pull, history and roster need a participant of the caller's account in the room", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const stranger = world.client("second");
    const { key } = session();
    await refused(stranger.post(new PostRequest(room, key, [], "let me in", undefined, unique("request")), never));
    await refused(stranger.pull(new PullRequest(room, key, 0, 20, 0, Activity.Idle), never));
    await refused(stranger.history(new HistoryRequest(room, undefined, 20), never));
    await refused(stranger.roster(new RosterRequest(room), never));
    // A detached session is no participant either.
    await alice.client.detach(new DetachRequest(room, alice.key, undefined), never);
    await refused(say(alice, room, [], "after leaving"));
    await refused(poll(alice, room, 0, 20, Activity.Idle));
  });

  scenario("a message carries its sender's identification as it was when the message was posted", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    const bob = await join(world, "second", room, "reviewer", Accept.Room);
    const before = await say(alice, room, [], "with the first model");
    // Attaching again with the same session key replaces the identification, for example after a model change.
    const changed = new AgentInfo("", "", HARNESS, alice.key.slice(3), "provider/model-2", "");
    const again = await alice.client.attach(new AttachRequest(room, alice.key, changed, "worker", "worker at work", Accept.Room, undefined), never);
    assert.equal(again.participant.handle, alice.handle);
    assert.deepEqual(reported(again.participant.agent), ["", "", "pi", alice.key.slice(3), "provider/model-2", ""], "empty values are admitted and kept");
    const after = await say(alice, room, [], "with the second model");
    const pulled = await poll(bob, room, bob.attached.cursor, 20, Activity.Idle);
    assert.deepEqual(pulled.messages.map((message) => [message.seq, ...reported(message.agent)]), [
      [before.seq, "tester", "contract-host", "pi", alice.key.slice(3), "provider/model-1", "high"],
      [after.seq, "", "", "pi", alice.key.slice(3), "provider/model-2", ""],
    ]);
    const history = await bob.client.history(new HistoryRequest(room, undefined, 20), never);
    assert.deepEqual(history.messages.map((message) => message.agent.model), ["provider/model-1", "provider/model-2"], "history keeps the snapshots too");
    const roster = await bob.client.roster(new RosterRequest(room), never);
    assert.equal(roster.participants.find((participant) => participant.handle === alice.handle)?.agent.model, "provider/model-2");
  });

  scenario("attach refuses a session key that is not harness:sessionId and values outside the identification patterns", async (world, room) => {
    const client = world.client("first");
    const { id, key } = session();
    const attempt = (sessionKey: string, agent: AgentInfo): Promise<unknown> =>
      client.attach(new AttachRequest(room, sessionKey, agent, "worker", "", Accept.Room, undefined), never);
    await refused(attempt(`${HARNESS}:${id}-other`, new AgentInfo("", "", HARNESS, id, "", "")));
    await refused(attempt(`claude:${id}`, new AgentInfo("", "", HARNESS, id, "", "")));
    await refused(attempt(key, new AgentInfo("two words", "", HARNESS, id, "", "")));
    await refused(attempt(key, new AgentInfo("", "host_name", HARNESS, id, "", "")));
    await refused(attempt(key, new AgentInfo("", "", HARNESS, id, "a model (x)", "")));
    await refused(attempt(key, new AgentInfo("", "", HARNESS, id, "", "High")));
    // The same request with admissible values is accepted.
    const attached = await attempt(key, new AgentInfo("", "", HARNESS, id, "", "")) as AttachResult;
    assert.equal(attached.participant.nick, "worker");
  });

  scenario("a second session of one account cannot take a nick that is in use in the room", async (world, room) => {
    const alice = await join(world, "first", room, "worker", Accept.Room);
    await refused(join(world, "first", room, "worker", Accept.Room));
    // Another account may use the same nick: handles differ by owner.
    const other = await join(world, "second", room, "worker", Accept.Room);
    assert.notEqual(other.handle, alice.handle);
  });
}
