import assert from "node:assert/strict";
import test from "node:test";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Ack } from "@ponygirls/blabber-api/blabber/api/Ack.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { AttachResult } from "@ponygirls/blabber-api/blabber/api/AttachResult.js";
import { HistoryResult } from "@ponygirls/blabber-api/blabber/api/HistoryResult.js";
import { Message } from "@ponygirls/blabber-api/blabber/api/Message.js";
import { MessageKind } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import type { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { PullResult } from "@ponygirls/blabber-api/blabber/api/PullResult.js";
import { RoomInfo } from "@ponygirls/blabber-api/blabber/api/RoomInfo.js";
import { RosterResult } from "@ponygirls/blabber-api/blabber/api/RosterResult.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { BlabberFailure, type BlabberClient } from "../src/client.ts";
import { classifyFailure, Poller, type PollFailure, type StreakKind } from "../src/poller.ts";
import { PRODUCTION_TIMING } from "../src/timing.ts";
import { ManualScheduler, settle, TEST_EPOCH_MS } from "./support/manual-scheduler.ts";

const ROOM = "deploy-sync";
const KEY = "pi:session-1";

interface PendingPull {
  request: PullRequest;
  signal: AbortSignal;
  resolve(result: PullResult): void;
  reject(error: unknown): void;
}

function failure(code: string, status: number | null, retryAfterMs: number | null): BlabberFailure {
  return new BlabberFailure(code, `${code} detail`, status, retryAfterMs);
}

const ROOM_INFO = new RoomInfo(ROOM, "", 30, 0, "alice", "2026-11-26T14:00:00Z");
const AGENT = new AgentInfo("pavel", "build01", "pi", "session-1", "anthropic/claude-opus-5-5", "high");
const SELF = new Participant("pavel/p-1", "pavel", "p-1", ParticipantKind.Agent, AGENT, "", Presence.Online, Activity.Unknown, Accept.Room, undefined, 0);

/** A client whose pulls the test settles one by one, and whose other calls follow a script. */
class ScriptedClient implements BlabberClient {
  readonly pulls: PendingPull[] = [];
  readonly calls: string[] = [];
  readonly attachRequests: AttachRequest[] = [];
  supported: string[] = ["0.1.0"];
  /** Outcomes of the next attach calls; an empty script succeeds. */
  attachScript: Array<BlabberFailure | null> = [];

  async versions(): Promise<VersionInfo> {
    this.calls.push("versions");
    return new VersionInfo("0.1.0", "0.1.0", this.supported);
  }
  async attach(request: AttachRequest): Promise<AttachResult> {
    this.calls.push("attach");
    this.attachRequests.push(request);
    const outcome = this.attachScript.shift();
    if (outcome !== undefined && outcome !== null) throw outcome;
    return new AttachResult(ROOM_INFO, SELF, 99, [SELF]);
  }
  pull(request: PullRequest, signal: AbortSignal): Promise<PullResult> {
    this.calls.push("pull");
    return new Promise((resolve, reject) => {
      this.pulls.push({ request, signal, resolve, reject });
      signal.addEventListener("abort", () => reject(failure("aborted", null, null)), { once: true });
    });
  }
  async detach(): Promise<Ack> { throw new Error("not scripted"); }
  async post(): Promise<PostResult> { throw new Error("not scripted"); }
  async history(): Promise<HistoryResult> { throw new Error("not scripted"); }
  async roster(): Promise<RosterResult> { throw new Error("not scripted"); }

  /** The single pull that is in flight. */
  get open(): PendingPull {
    const open = this.pulls.filter((pull) => !pull.signal.aborted && !this.settled.has(pull));
    assert.equal(open.length, 1, "exactly one long poll is in flight");
    return open[0]!;
  }
  private readonly settled = new Set<PendingPull>();
  answer(result: PullResult): void {
    const pull = this.open;
    this.settled.add(pull);
    pull.resolve(result);
  }
  fail(error: unknown): void {
    const pull = this.open;
    this.settled.add(pull);
    pull.reject(error);
  }
}

function message(seq: number, to: string[] = []): Message {
  return new Message(ROOM, seq, MessageKind.Chat, "alice/a", AGENT, to, `body ${seq}`, undefined, "2026-11-26T14:00:00Z");
}

interface Harness {
  client: ScriptedClient;
  scheduler: ManualScheduler;
  poller: Poller;
  delivered: PullResult[];
  notices: string[];
  attached: AttachResult[];
  activity: Activity;
  deliveryFault: Error | null;
  /** The model the session has when an attach request is built. */
  model: string;
}

function harness(options: { cursor: number; attach: boolean }): Harness {
  const client = new ScriptedClient();
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const h: Harness = { client, scheduler, delivered: [], notices: [], attached: [], activity: Activity.Idle, deliveryFault: null, model: "anthropic/claude-opus-5-5", poller: undefined as unknown as Poller };
  h.poller = new Poller({
    client, timing: PRODUCTION_TIMING, scheduler, room: ROOM, sessionKey: KEY, cursor: options.cursor,
    attach: options.attach ? () => new AttachRequest(ROOM, KEY, new AgentInfo("pavel", "build01", "pi", "session-1", h.model, "high"), "p-1", "", Accept.Room, undefined) : null,
    activity: () => h.activity,
    deliver: (result) => {
      if (h.deliveryFault !== null) throw h.deliveryFault;
      h.delivered.push(result);
    },
    attached: (result) => { h.attached.push(result); },
    reporter: {
      failing: (kind: StreakKind, problem: PollFailure) => h.notices.push(`failing ${kind} ${problem.code}`),
      recovered: (kind: StreakKind) => h.notices.push(`recovered ${kind}`),
      stopped: (problem: PollFailure) => h.notices.push(`stopped ${problem.code}`),
    },
  });
  return h;
}

async function started(options: { cursor: number; attach: boolean }): Promise<Harness> {
  const h = harness(options);
  h.poller.start();
  await settle();
  return h;
}

function fields(request: PullRequest): Record<string, unknown> {
  return { room: request.room, sessionKey: request.sessionKey, after: request.after, limit: request.limit, waitMs: request.waitMs, activity: request.activity };
}

test("one long poll at a time carries the cursor, limit 20, the 25 s wait and the activity", async () => {
  const h = await started({ cursor: 5, attach: false });
  assert.deepEqual(h.client.calls, ["pull"], "a session enabled just now does not attach again");
  assert.deepEqual(fields(h.client.open.request), { room: ROOM, sessionKey: KEY, after: 5, limit: 20, waitMs: 25_000, activity: Activity.Idle });
  assert.deepEqual(h.poller.connection, { kind: "connected" });
  h.client.answer(new PullResult([message(6), message(7)], 0, 7));
  await settle();
  assert.equal(h.delivered.length, 1);
  assert.equal(h.poller.cursor, 7);
  assert.deepEqual(fields(h.client.open.request), { room: ROOM, sessionKey: KEY, after: 7, limit: 20, waitMs: 25_000, activity: Activity.Idle });
  assert.equal(h.client.pulls.length, 2);
  assert.deepEqual(h.notices, []);
  h.poller.stop();
});

test("the cursor follows next even when no message was returned", async () => {
  const h = await started({ cursor: 5, attach: false });
  await h.scheduler.advance(25_000);
  h.client.answer(new PullResult([], 0, 9));
  await settle();
  assert.equal(h.poller.cursor, 9);
  assert.equal(h.client.open.request.after, 9);
  // A next below the cursor never moves it back.
  h.client.answer(new PullResult([message(10)], 0, 4));
  await settle();
  assert.equal(h.poller.cursor, 9);
  h.poller.stop();
});

test("failures back off from 1 s to 5 min, with one notice for the outage and one for the recovery", async () => {
  const h = await started({ cursor: 0, attach: false });
  const expected = [1_000, 2_000, 4_000, 8_000, 16_000, 32_000, 64_000, 128_000, 256_000, 300_000, 300_000];
  for (const [index, delay] of expected.entries()) {
    // Alternate the kinds of failure that count as an outage.
    h.client.fail(index % 3 === 0 ? failure("network", null, null) : index % 3 === 1 ? failure("unavailable", 503, 5_000) : failure("internal", 500, null));
    await settle();
    assert.deepEqual(h.scheduler.pending(), [delay], `delay after failure ${index + 1}`);
    assert.equal(h.poller.connection.kind, "retrying");
    await h.scheduler.advance(delay - 1);
    assert.equal(h.client.pulls.length, index + 1, "no attempt before the delay has passed");
    await h.scheduler.advance(1);
    assert.equal(h.client.pulls.length, index + 2, "one attempt once it has");
    assert.equal(h.client.open.request.waitMs, 0, "the attempt after a failure does not wait, so recovery shows at once");
  }
  assert.deepEqual(h.notices, ["failing outage network"]);
  const connection = h.poller.connection;
  assert.equal(connection.kind === "retrying" ? connection.since : null, TEST_EPOCH_MS, "the streak is dated by its first failure");
  h.client.answer(new PullResult([message(1)], 0, 1));
  await settle();
  assert.deepEqual(h.notices, ["failing outage network", "recovered outage"]);
  assert.deepEqual(h.poller.connection, { kind: "connected" });
  assert.equal(h.client.open.request.waitMs, 25_000);
  // The next outage starts the sequence and the notices anew.
  h.client.fail(failure("network", null, null));
  await settle();
  assert.deepEqual(h.scheduler.pending(), [1_000]);
  assert.deepEqual(h.notices, ["failing outage network", "recovered outage", "failing outage network"]);
  h.poller.stop();
});

test("rate-limited waits for Retry-After, without an outage notice", async () => {
  const h = await started({ cursor: 0, attach: false });
  h.client.fail(failure("rate-limited", 429, 7_000));
  await settle();
  assert.deepEqual(h.scheduler.pending(), [7_000]);
  await h.scheduler.advance(6_999);
  assert.equal(h.client.pulls.length, 1);
  await h.scheduler.advance(1);
  assert.equal(h.client.pulls.length, 2);
  // A value beyond the bound is cut to it; a missing one falls back to the back-off.
  h.client.fail(failure("rate-limited", 429, 86_400_000));
  await settle();
  assert.deepEqual(h.scheduler.pending(), [3_600_000]);
  await h.scheduler.advance(3_600_000);
  h.client.fail(failure("rate-limited", 429, null));
  await settle();
  assert.deepEqual(h.scheduler.pending(), [1_000]);
  assert.deepEqual(h.notices, []);
  assert.equal(h.poller.connection.kind, "retrying");
  h.poller.stop();
});

test("unauthorized, forbidden and an incompatible server stop polling with one notice", async () => {
  for (const code of ["unauthorized", "forbidden", "version-mismatch", "invalid-credential"]) {
    const h = await started({ cursor: 0, attach: false });
    h.client.fail(failure(code, 401, null));
    await settle();
    assert.deepEqual(h.notices, [`stopped ${code}`], code);
    assert.deepEqual(h.scheduler.pending(), [], "no retry is scheduled");
    assert.equal(h.client.pulls.length, 1);
    const connection = h.poller.connection;
    assert.equal(connection.kind === "stopped" ? connection.failure.code : null, code);
    await h.scheduler.advance(3_600_000);
    assert.equal(h.client.pulls.length, 1, "nothing is polled later either");
    h.poller.activityChanged();
    assert.deepEqual(h.scheduler.pending(), []);
  }
});

test("failures are classified by code", () => {
  const of = (code: string): string => classifyFailure({ code, detail: "", retryAfterMs: null });
  assert.deepEqual(["unauthorized", "forbidden", "version-mismatch", "invalid-credential", "ambiguous-credentials"].map(of), ["stop", "stop", "stop", "stop", "stop"]);
  assert.equal(of("rate-limited"), "rate-limited");
  assert.deepEqual(["network", "unavailable", "invalid-response", "not-found", "bad-envelope", "anything-else"].map(of), ["retry", "retry", "retry", "retry", "retry", "retry"]);
});

test("a changed activity reissues the running poll after the debounce interval, once", async () => {
  const h = await started({ cursor: 3, attach: false });
  const first = h.client.open;
  assert.equal(first.request.activity, Activity.Idle);
  h.activity = Activity.Busy;
  h.poller.activityChanged();
  h.poller.activityChanged();
  h.poller.activityChanged();
  assert.deepEqual(h.scheduler.pending(), [250], "one debounce timer");
  await h.scheduler.advance(249);
  assert.equal(first.signal.aborted, false, "not before the interval has passed");
  assert.equal(h.client.pulls.length, 1);
  await h.scheduler.advance(1);
  assert.equal(first.signal.aborted, true);
  assert.equal(h.client.pulls.length, 2);
  assert.deepEqual(fields(h.client.open.request), { room: ROOM, sessionKey: KEY, after: 3, limit: 20, waitMs: 25_000, activity: Activity.Busy });
  assert.deepEqual(h.notices, [], "a withdrawn poll is not a failure");
  assert.deepEqual(h.poller.connection, { kind: "connected" });
  assert.deepEqual(h.scheduler.pending(), []);
  h.poller.stop();
});

test("an activity that returns to the reported one within the interval reissues nothing", async () => {
  const h = await started({ cursor: 3, attach: false });
  const first = h.client.open;
  h.activity = Activity.Busy;
  h.poller.activityChanged();
  await h.scheduler.advance(100);
  h.activity = Activity.Idle;
  h.poller.activityChanged();
  await h.scheduler.advance(150);
  assert.equal(first.signal.aborted, false);
  assert.equal(h.client.pulls.length, 1);
  // A later change is debounced on its own.
  h.activity = Activity.IdleNoWake;
  h.poller.activityChanged();
  await h.scheduler.advance(250);
  assert.equal(first.signal.aborted, true);
  assert.equal(h.client.open.request.activity, Activity.IdleNoWake);
  h.poller.stop();
});

test("when handing the result to Pi throws, nothing advances and the same pull is repeated after the back-off", async () => {
  const h = await started({ cursor: 10, attach: false });
  h.deliveryFault = new Error("session storage refused the entry");
  h.client.answer(new PullResult([message(11), message(12)], 0, 12));
  await settle();
  assert.equal(h.poller.cursor, 10);
  assert.deepEqual(h.notices, ["failing delivery error"]);
  assert.deepEqual(h.scheduler.pending(), [1_000]);
  assert.equal(h.client.pulls.length, 1);
  await h.scheduler.advance(999);
  assert.equal(h.client.pulls.length, 1);
  await h.scheduler.advance(1);
  assert.equal(h.client.open.request.after, 10, "the acknowledgement did not move");
  h.client.answer(new PullResult([message(11), message(12)], 0, 12));
  await settle();
  assert.equal(h.poller.cursor, 10);
  assert.deepEqual(h.scheduler.pending(), [2_000], "repeated failures keep backing off");
  assert.deepEqual(h.notices, ["failing delivery error"], "one notice per streak");
  await h.scheduler.advance(2_000);
  h.deliveryFault = null;
  h.client.answer(new PullResult([message(11), message(12)], 0, 12));
  await settle();
  assert.equal(h.poller.cursor, 12);
  assert.equal(h.delivered.length, 1);
  assert.deepEqual(h.notices, ["failing delivery error", "recovered delivery"]);
  assert.equal(h.client.open.request.after, 12);
  h.poller.stop();
});

test("a resumed session checks the version and attaches before its first pull, retrying both", async () => {
  const h = harness({ cursor: 42, attach: true });
  h.client.attachScript = [failure("network", null, null), failure("unavailable", 503, null), null];
  assert.deepEqual(h.poller.connection, { kind: "connecting" });
  h.poller.start();
  await settle();
  assert.deepEqual(h.client.calls, ["versions", "attach"]);
  assert.deepEqual(h.notices, ["failing outage network"]);
  assert.deepEqual(h.scheduler.pending(), [1_000]);
  h.model = "openai/gpt-6";
  await h.scheduler.advance(1_000);
  assert.deepEqual(h.client.calls, ["versions", "attach", "versions", "attach"]);
  assert.deepEqual(h.client.attachRequests.map((request) => request.agent.model), ["anthropic/claude-opus-5-5", "openai/gpt-6"], "each attempt sends the request as it is then");
  assert.deepEqual(h.scheduler.pending(), [2_000]);
  await h.scheduler.advance(2_000);
  assert.deepEqual(h.client.calls, ["versions", "attach", "versions", "attach", "versions", "attach", "pull"]);
  assert.equal(h.attached.length, 1);
  assert.equal(h.client.open.request.after, 42, "the cursor is the session's own, not the one attach returned");
  h.client.answer(new PullResult([], 0, 42));
  await settle();
  assert.deepEqual(h.notices, ["failing outage network", "recovered outage"]);
  await h.scheduler.advance(1_000);
  assert.deepEqual(h.client.calls.slice(-2), ["pull", "pull"], "attached once; later pulls do not attach again");
  h.poller.stop();
});

test("a resumed session stops when the server does not support the contract version", async () => {
  const h = harness({ cursor: 0, attach: true });
  h.client.supported = ["0.2.0"];
  h.poller.start();
  await settle();
  assert.deepEqual(h.client.calls, ["versions"]);
  assert.deepEqual(h.notices, ["stopped version-mismatch"]);
  assert.deepEqual(h.scheduler.pending(), []);
});

test("an empty result that came at once is followed by a pause; one that took its time is not", async () => {
  const h = await started({ cursor: 0, attach: false });
  h.client.answer(new PullResult([], 0, 0));
  await settle();
  assert.equal(h.client.pulls.length, 1, "the loop does not spin");
  assert.deepEqual(h.scheduler.pending(), [1_000]);
  await h.scheduler.advance(999);
  assert.equal(h.client.pulls.length, 1);
  await h.scheduler.advance(1);
  assert.equal(h.client.pulls.length, 2);
  await h.scheduler.advance(25_000);
  h.client.answer(new PullResult([], 0, 0));
  await settle();
  assert.equal(h.client.pulls.length, 3, "after a full wait the next poll is issued at once");
  assert.deepEqual(h.scheduler.pending(), []);
  h.poller.stop();
});

test("stop aborts the running poll, cancels every timer and makes no further callback", async () => {
  const h = await started({ cursor: 0, attach: false });
  const open = h.client.open;
  h.activity = Activity.Busy;
  h.poller.activityChanged();
  h.poller.stop();
  await settle();
  assert.equal(open.signal.aborted, true);
  assert.deepEqual(h.scheduler.pending(), []);
  assert.deepEqual(h.notices, []);
  assert.equal(h.client.pulls.length, 1);
  // Stopping during a back-off releases the loop as well.
  const second = await started({ cursor: 0, attach: false });
  second.client.fail(failure("network", null, null));
  await settle();
  assert.deepEqual(second.scheduler.pending(), [1_000]);
  second.poller.stop();
  await second.scheduler.advance(10_000);
  assert.equal(second.client.pulls.length, 1);
  assert.deepEqual(second.notices, ["failing outage network"]);
  assert.throws(() => second.poller.start(), /starts once/);
});
