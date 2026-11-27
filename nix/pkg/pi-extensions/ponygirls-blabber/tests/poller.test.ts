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
import { HttpBlabberClient } from "../src/http-client.ts";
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
  async attach(request: AttachRequest, _signal: AbortSignal): Promise<AttachResult> {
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
  /** Attaches the owner completed. */
  attached: number;
  activity: Activity;
  deliveryFault: Error | null;
  /** The model the session has when an attach request is built. */
  model: string;
  /** What the owner's attach returns: a cursor of another membership, or null. */
  attachCursor: number | null;
}

function harness(options: { cursor: number; attach: boolean }): Harness {
  const client = new ScriptedClient();
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const h: Harness = { client, scheduler, delivered: [], notices: [], attached: 0, activity: Activity.Idle, deliveryFault: null, model: "anthropic/claude-opus-5-5", attachCursor: null, poller: undefined as unknown as Poller };
  h.poller = new Poller({
    client, timing: PRODUCTION_TIMING, scheduler, room: ROOM, sessionKey: KEY, cursor: options.cursor,
    // The owner of the poller performs the attach; here with the model the session has at that time.
    attach: options.attach ? async (signal) => {
      await client.attach(new AttachRequest(ROOM, KEY, new AgentInfo("pavel", "build01", "pi", "session-1", h.model, "high"), "p-1", "", Accept.Room, undefined), signal);
      h.attached++;
      return h.attachCursor;
    } : null,
    activity: () => h.activity,
    deliver: (result) => {
      if (h.deliveryFault !== null) throw h.deliveryFault;
      h.delivered.push(result);
    },
    credentialChanged: () => h.notices.push("credential-changed"),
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
  // A cursor far beyond the returned messages is valid: it passes messages the session may not see.
  h.client.answer(new PullResult([message(10), message(12)], 0, 40));
  await settle();
  assert.equal(h.poller.cursor, 40);
  assert.deepEqual(h.delivered.at(-1)?.messages.map((item) => item.seq), [10, 12]);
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
  // A value beyond the bound is cut to it; a missing one falls back to the back-off, here of the third failure.
  h.client.fail(failure("rate-limited", 429, 86_400_000));
  await settle();
  assert.deepEqual(h.scheduler.pending(), [3_600_000]);
  await h.scheduler.advance(3_600_000);
  h.client.fail(failure("rate-limited", 429, null));
  await settle();
  assert.deepEqual(h.scheduler.pending(), [4_000]);
  assert.deepEqual(h.notices, []);
  assert.equal(h.poller.connection.kind, "retrying");
  h.poller.stop();
});

test("a zero or short Retry-After cannot make the loop spin: the local back-off is the floor", async () => {
  const h = await started({ cursor: 0, attach: false });
  const expected = [1_000, 2_000, 4_000, 8_000, 16_000, 32_000];
  for (const [index, delay] of expected.entries()) {
    h.client.fail(failure("rate-limited", 429, index % 2 === 0 ? 0 : 500));
    await settle();
    assert.deepEqual(h.scheduler.pending(), [delay], `after rate limit ${index + 1}`);
    await h.scheduler.advance(delay - 1);
    assert.equal(h.client.pulls.length, index + 1, "no request before the floor has passed");
    await h.scheduler.advance(1);
    assert.equal(h.client.pulls.length, index + 2);
  }
  // A hint above the floor is honoured as given.
  h.client.fail(failure("rate-limited", 429, 90_000));
  await settle();
  assert.deepEqual(h.scheduler.pending(), [90_000]);
  assert.deepEqual(h.notices, []);
  // A success ends the streak: the next rate limit starts at the first step again.
  await h.scheduler.advance(90_000);
  h.client.answer(new PullResult([message(1)], 0, 1));
  await settle();
  h.client.fail(failure("rate-limited", 429, 0));
  await settle();
  assert.deepEqual(h.scheduler.pending(), [1_000]);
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

test("a terminal failure cancels the timers that were armed", async () => {
  const h = await started({ cursor: 0, attach: false });
  h.activity = Activity.Busy;
  h.poller.activityChanged();
  assert.deepEqual(h.scheduler.pending(), [250]);
  h.client.fail(failure("unauthorized", 401, null));
  await settle();
  assert.deepEqual(h.notices, ["stopped unauthorized"]);
  assert.deepEqual(h.scheduler.pending(), [], "the debounce timer does not outlive the loop");
});

function messageOf(room: string, seq: number): Message {
  return new Message(room, seq, MessageKind.Chat, "alice/a", AGENT, [], `body ${seq}`, undefined, "2026-11-26T14:00:00Z");
}

test("a pull result that does not answer its request is not delivered and does not move the cursor", async () => {
  const cases: Array<[string, PullResult]> = [
    ["a message of another room", new PullResult([messageOf("perf-hunt", 11)], 0, 11)],
    ["a cursor of another room, with one of its messages", new PullResult([messageOf(ROOM, 11), messageOf("perf-hunt", 12)], 0, 500)],
    ["a message at the acknowledged sequence", new PullResult([messageOf(ROOM, 10)], 0, 10)],
    ["a message below it", new PullResult([messageOf(ROOM, 3), messageOf(ROOM, 11)], 0, 11)],
    ["messages out of order", new PullResult([messageOf(ROOM, 12), messageOf(ROOM, 11)], 0, 12)],
    ["a repeated message", new PullResult([messageOf(ROOM, 11), messageOf(ROOM, 11)], 0, 11)],
    ["a message beyond next", new PullResult([messageOf(ROOM, 11), messageOf(ROOM, 15)], 0, 12)],
    ["a cursor that moves backwards", new PullResult([], 0, 9)],
    ["more messages than the limit", new PullResult(Array.from({ length: 21 }, (_unused, index) => messageOf(ROOM, 11 + index)), 0, 31)],
    // A truncated result is the newest `limit` messages: a count of left-out ones without them acknowledges a jump and shows nothing.
    ["messages left out and none returned", new PullResult([], 5, 40)],
    ["messages left out of a result that is not full", new PullResult([messageOf(ROOM, 30), messageOf(ROOM, 31)], 5, 31)],
    ["more left out than fit below the first message", new PullResult(Array.from({ length: 20 }, (_unused, index) => messageOf(ROOM, 13 + index)), 3, 32)],
  ];
  for (const [label, result] of cases) {
    const h = await started({ cursor: 10, attach: false });
    h.client.answer(result);
    await settle();
    assert.deepEqual(h.delivered, [], label);
    assert.equal(h.poller.cursor, 10, label);
    assert.deepEqual(h.notices, ["failing outage invalid-response"], label);
    assert.deepEqual(h.scheduler.pending(), [1_000], label);
    h.poller.stop();
  }
});

test("a full result with a count of left-out messages is delivered, and next passes them", async () => {
  const h = await started({ cursor: 10, attach: false });
  // Sequences 11 to 13 were left out; the newest twenty follow.
  h.client.answer(new PullResult(Array.from({ length: 20 }, (_unused, index) => messageOf(ROOM, 14 + index)), 3, 33));
  await settle();
  assert.deepEqual(h.delivered.map((result) => [result.messages.length, result.omitted]), [[20, 3]]);
  assert.equal(h.poller.cursor, 33);
  assert.deepEqual(h.notices, []);
  h.poller.stop();
});

test("a server that keeps returning stale messages is backed off from, not polled in a loop", async () => {
  const h = await started({ cursor: 10, attach: false });
  for (const delay of [1_000, 2_000, 4_000, 8_000]) {
    h.client.answer(new PullResult([messageOf(ROOM, 9), messageOf(ROOM, 10)], 0, 10));
    await settle();
    assert.deepEqual(h.scheduler.pending(), [delay]);
    await h.scheduler.advance(delay - 1);
    const before = h.client.pulls.length;
    await h.scheduler.advance(1);
    assert.equal(h.client.pulls.length, before + 1);
    assert.equal(h.client.open.request.after, 10, "the same acknowledgement is sent again");
  }
  assert.deepEqual(h.delivered, []);
  assert.deepEqual(h.notices, ["failing outage invalid-response"], "one notice for the streak");
  h.client.answer(new PullResult([messageOf(ROOM, 11)], 0, 11));
  await settle();
  assert.equal(h.poller.cursor, 11);
  assert.deepEqual(h.notices, ["failing outage invalid-response", "recovered outage"]);
  h.poller.stop();
});

/** The HTTP client in front of scripted responses, polled by a real poller. */
async function polledOverHttp(response: () => Response): Promise<{ notices: string[]; requests: number; scheduler: ManualScheduler; poller: Poller }> {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const seen = { notices: [] as string[], requests: 0, scheduler, poller: undefined as unknown as Poller };
  const client = new HttpBlabberClient({
    endpoint: "https://blabber.example", readToken: () => "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCdE", timing: PRODUCTION_TIMING, scheduler,
    fetch: async () => {
      seen.requests++;
      return response();
    },
  });
  seen.poller = new Poller({
    client, timing: PRODUCTION_TIMING, scheduler, room: ROOM, sessionKey: KEY, cursor: 0, attach: null, activity: () => Activity.Idle,
    deliver: () => { throw new Error("nothing is delivered in these cases"); },
    credentialChanged: () => seen.notices.push("credential-changed"),
    reporter: {
      failing: (kind, problem) => seen.notices.push(`failing ${kind} ${problem.code}`),
      recovered: (kind) => seen.notices.push(`recovered ${kind}`),
      stopped: (problem) => seen.notices.push(`stopped ${problem.code}`),
    },
  });
  seen.poller.start();
  await settle();
  await settle();
  return seen;
}

test("HTTP 401 and 403 stop polling whatever the body is: another failure code, too large, or cut off", async () => {
  const json = (status: number, body: unknown): Response => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
  const cutOff = (status: number): Response => new Response(new ReadableStream<Uint8Array>({
    start(controller) {
      controller.enqueue(new TextEncoder().encode('{"code":"unav'));
      controller.error(new Error("connection reset"));
    },
  }), { status });
  /** `{"code":…,"message":…,"deep":[[[…]]]}` with `depth` levels, well under the response bound. */
  const nested = (status: number, depth: number): Response => new Response(`{"code":"unavailable","message":"try later","deep":${"[".repeat(depth)}${"]".repeat(depth)}}`,
    { status, headers: { "Content-Type": "application/json" } });
  const cases: Array<[string, () => Response, string]> = [
    ["401 with another code", () => json(401, { code: "invalid-token", message: "the token is not known" }), "unauthorized"],
    ["401 with a retryable code", () => json(401, { code: "unavailable", message: "try later" }), "unauthorized"],
    ["401 with an oversized body", () => new Response("x".repeat(2 * 1024 * 1024 + 1), { status: 401 }), "unauthorized"],
    ["401 with a declared oversized body", () => new Response("{}", { status: 401, headers: { "Content-Length": String(64 * 1024 * 1024) } }), "unauthorized"],
    ["401 cut off", () => cutOff(401), "unauthorized"],
    ["401 with HTML", () => new Response("<html>login</html>", { status: 401 }), "unauthorized"],
    ["403 with another code", () => json(403, { code: "pending-approval", message: "the account awaits approval" }), "forbidden"],
    ["403 cut off", () => cutOff(403), "forbidden"],
    // Under the size bound, parseable or not, and nested far deeper than any recursive walk survives.
    ["401 with deeply nested JSON", () => nested(401, 200_000), "unauthorized"],
    ["403 with deeply nested JSON", () => nested(403, 200_000), "forbidden"],
    ["401 with nesting a recursive walk overflows on", () => nested(401, 5_000), "unauthorized"],
    ["403 with nesting a recursive walk overflows on", () => nested(403, 5_000), "forbidden"],
  ];
  for (const [label, response, code] of cases) {
    const seen = await polledOverHttp(response);
    assert.deepEqual(seen.notices, [`stopped ${code}`], label);
    assert.equal(seen.requests, 1, label);
    assert.deepEqual(seen.scheduler.pending(), [], `${label}: no retry and no deadline timer is left`);
    const connection = seen.poller.connection;
    assert.equal(connection.kind === "stopped" ? connection.failure.code : null, code, label);
    await seen.scheduler.advance(3_600_000);
    assert.equal(seen.requests, 1, label);
  }
});

test("a 401 whose body is still being read when the activity changes stops polling: one request, no reissue", async () => {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  let requests = 0;
  let activity: Activity = Activity.Idle;
  const notices: string[] = [];
  const client = new HttpBlabberClient({
    endpoint: "https://blabber.example", readToken: () => "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCdE", timing: PRODUCTION_TIMING, scheduler,
    fetch: async (_input, init) => {
      requests++;
      const signal = init!.signal!;
      // The status has arrived; the body stalls until the request is withdrawn.
      return new Response(new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(new TextEncoder().encode('{"code":"unauth'));
          signal.addEventListener("abort", () => controller.error(new DOMException("aborted", "AbortError")), { once: true });
        },
      }), { status: 401 });
    },
  });
  const poller = new Poller({
    client, timing: PRODUCTION_TIMING, scheduler, room: ROOM, sessionKey: KEY, cursor: 0, attach: null, activity: () => activity,
    deliver: () => { throw new Error("nothing is delivered in this case"); },
    credentialChanged: () => notices.push("credential-changed"),
    reporter: {
      failing: (kind, problem) => notices.push(`failing ${kind} ${problem.code}`),
      recovered: (kind) => notices.push(`recovered ${kind}`),
      stopped: (problem) => notices.push(`stopped ${problem.code}`),
    },
  });
  poller.start();
  await settle();
  activity = Activity.Busy;
  poller.activityChanged();
  await scheduler.advance(PRODUCTION_TIMING.activityDebounceMs);
  await settle();
  assert.deepEqual(notices, ["stopped unauthorized"]);
  assert.equal(requests, 1);
  assert.deepEqual(scheduler.pending(), []);
  await scheduler.advance(3_600_000);
  assert.equal(requests, 1, "the withdrawal did not turn the answer into a reissue");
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
  assert.equal(h.attached, 1);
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

test("a pull that meets a changed token ends the poller without a report, a back-off or another request, and hands over once", async () => {
  const h = await started({ cursor: 7, attach: false });
  h.client.answer(new PullResult([], 0, 7));
  await settle();
  await h.scheduler.advance(1_000);
  h.client.fail(failure("credential-changed", null, null));
  await settle();
  assert.deepEqual(h.notices, ["credential-changed"]);
  assert.deepEqual(h.scheduler.pending(), []);
  assert.equal(h.poller.cursor, 7, "the cursor is not moved");
  assert.equal(h.client.pulls.length, 2);
  await h.scheduler.advance(600_000);
  assert.equal(h.client.pulls.length, 2, "the ended poller pulls nothing more");
});

test("the outcome of the attach before the first pull: at once without one, the last failure during the back-off, else when the attempt ends", async () => {
  const plain = await started({ cursor: 0, attach: false });
  assert.deepEqual(await plain.poller.attachOutcome(new AbortController().signal), { ok: true });
  plain.poller.stop();
  const h = harness({ cursor: 0, attach: true });
  const gate = new AbortController();
  h.client.attachScript = [failure("network", null, null), null];
  h.poller.start();
  // The first attempt is under way: the outcome waits for it.
  const first = h.poller.attachOutcome(gate.signal);
  await settle();
  const failed = await first;
  assert.equal(failed.ok, false);
  assert.equal(!failed.ok && failed.error instanceof BlabberFailure ? failed.error.code : null, "network");
  assert.equal(h.poller.confirming, true);
  const during = await h.poller.attachOutcome(gate.signal);
  assert.equal(!during.ok && during.error instanceof BlabberFailure ? during.error.code : null, "network", "while backing off, the last failure at once");
  // The next attempt succeeds after the back-off; from then on there is nothing to wait for.
  await h.scheduler.advance(1_000);
  assert.equal(h.poller.confirming, false);
  assert.deepEqual(await h.poller.attachOutcome(gate.signal), { ok: true });
  // A caller that gives up is answered with aborted; so is one whose poller ends.
  const stopped = harness({ cursor: 0, attach: true });
  stopped.poller.start();
  const withdrawn = new AbortController();
  const waiting = stopped.poller.attachOutcome(withdrawn.signal);
  const ending = stopped.poller.attachOutcome(gate.signal);
  withdrawn.abort();
  stopped.poller.stop();
  for (const outcome of [await waiting, await ending]) assert.equal(!outcome.ok && outcome.error instanceof BlabberFailure ? outcome.error.code : null, "aborted");
  h.poller.stop();
});
