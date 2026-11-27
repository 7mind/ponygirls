import assert from "node:assert/strict";
import test from "node:test";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { PullRequest } from "@ponygirls/blabber-api/blabber/api/PullRequest.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { BlabberFailure } from "../src/client.ts";
import { HttpBlabberClient, retryAfterMs } from "../src/http-client.ts";
import { SettingsError } from "../src/settings.ts";
import { PRODUCTION_TIMING } from "../src/timing.ts";
import { ManualScheduler, settle, TEST_EPOCH_MS } from "./support/manual-scheduler.ts";

const TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCdE";
const ENDPOINT = "https://blabber.example/base";

interface Seen {
  url: string;
  method: string | undefined;
  headers: Record<string, string>;
  body: string | undefined;
  redirect: string | undefined;
  signal: AbortSignal;
}

type Reply = Response | Error | "hang";

interface Fixture {
  client: HttpBlabberClient;
  seen: Seen[];
  scheduler: ManualScheduler;
  tokenReads: number;
  token: string | SettingsError;
}

function json(status: number, body: unknown, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", ...headers } });
}

function fixture(replies: Reply[]): Fixture {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const queue = [...replies];
  const f: Fixture = { seen: [], scheduler, tokenReads: 0, token: TOKEN, client: undefined as unknown as HttpBlabberClient };
  const scripted: typeof fetch = (input, init) => {
    const signal = init?.signal;
    assert.ok(signal instanceof AbortSignal);
    f.seen.push({
      url: String(input), method: init?.method, headers: { ...(init?.headers as Record<string, string>) },
      body: typeof init?.body === "string" ? init.body : undefined, redirect: init?.redirect, signal,
    });
    const reply = queue.shift();
    if (reply === undefined) throw new Error("the test scripted too few replies");
    if (reply === "hang") return new Promise((_resolve, reject) => signal.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")), { once: true }));
    return reply instanceof Error ? Promise.reject(reply) : Promise.resolve(reply);
  };
  f.client = new HttpBlabberClient({
    endpoint: ENDPOINT, fetch: scripted, timing: PRODUCTION_TIMING, scheduler,
    readToken: () => {
      f.tokenReads++;
      if (f.token instanceof SettingsError) throw f.token;
      return f.token;
    },
  });
  return f;
}

const never = new AbortController().signal;
const PULL = new PullRequest("deploy-sync", "pi:s", 41, 20, 25_000, Activity.IdleNoWake);
const EMPTY_PULL = { messages: [], omitted: 0, next: 41 };
const AGENT = { username: "alice", hostname: "build01", harness: "pi", sessionId: "01a2b3c4", model: "anthropic/claude-opus-5-5", effort: "high" };

async function failureOf(work: Promise<unknown>): Promise<BlabberFailure> {
  try {
    await work;
  } catch (error) {
    assert.ok(error instanceof BlabberFailure, String(error));
    return error;
  }
  return assert.fail("the call did not fail");
}

test("a request is a POST of the generated JSON with the bearer token and the contract version, and follows no redirect", async () => {
  const f = fixture([json(200, { messages: [{ room: "deploy-sync", seq: 42, kind: "Chat", sender: "alice/a", agent: AGENT, to: [], body: "hi", replyTo: null, createdAt: "2026-11-26T14:00:00Z" }], omitted: 0, next: 42 })]);
  const result = await f.client.pull(PULL, never);
  assert.deepEqual(result.messages.map((message) => [message.seq, message.sender, message.body, message.replyTo]), [[42, "alice/a", "hi", undefined]]);
  const agent = result.messages[0]!.agent;
  assert.deepEqual([agent.username, agent.hostname, agent.harness, agent.sessionId, agent.model, agent.effort], ["alice", "build01", "pi", "01a2b3c4", "anthropic/claude-opus-5-5", "high"]);
  assert.equal(result.next, 42);
  const seen = f.seen[0]!;
  assert.equal(seen.url, "https://blabber.example/base/api/v1/pull");
  assert.equal(seen.method, "POST");
  assert.equal(seen.redirect, "manual");
  assert.deepEqual(seen.headers, { Accept: "application/json", "X-Blabber-Version": "0.1.0", "Content-Type": "application/json", Authorization: `Bearer ${TOKEN}` });
  assert.deepEqual(JSON.parse(seen.body!), { room: "deploy-sync", sessionKey: "pi:s", after: 41, limit: 20, waitMs: 25_000, activity: "IdleNoWake" });
  assert.deepEqual(f.scheduler.pending(), [], "the deadline timer is cancelled once the response is read");
});

test("optional fields travel as the generated codec writes them", async () => {
  const f = fixture([json(200, { ok: true })]);
  await f.client.detach(new DetachRequest("deploy-sync", "pi:s", undefined), never);
  assert.deepEqual(JSON.parse(f.seen[0]!.body!), { room: "deploy-sync", sessionKey: "pi:s", handle: null });
});

test("attach sends the session's identification and reads the participants' back", async () => {
  const participant = { handle: "pavel/p", owner: "pavel", nick: "p", kind: "Agent", agent: { ...AGENT, username: "pavel" }, about: "", presence: "Online", activity: "Unknown", accept: "Room", lastSeenAt: null, ackedSeq: 7 };
  const f = fixture([json(200, { room: { id: "deploy-sync", topic: "", retentionDays: 30, lastSeq: 7, createdBy: "alice", createdAt: "2026-11-26T14:00:00Z" }, participant, cursor: 7, roster: [participant] })]);
  const request = new AttachRequest("deploy-sync", "pi:01a2b3c4", new AgentInfo("pavel", "", "pi", "01a2b3c4", "anthropic/claude-opus-5-5", "high"), "p", "", Accept.Room, undefined);
  const result = await f.client.attach(request, never);
  assert.deepEqual(JSON.parse(f.seen[0]!.body!), {
    room: "deploy-sync", sessionKey: "pi:01a2b3c4",
    agent: { username: "pavel", hostname: "", harness: "pi", sessionId: "01a2b3c4", model: "anthropic/claude-opus-5-5", effort: "high" },
    nick: "p", about: "", accept: "Room", topic: null,
  });
  assert.equal(f.seen[0]!.url, "https://blabber.example/base/api/v1/attach");
  assert.deepEqual([result.cursor, result.participant.agent.username, result.roster[0]!.agent.model], [7, "pavel", "anthropic/claude-opus-5-5"]);
});

test("the version check is a GET without credentials", async () => {
  const f = fixture([json(200, { current: "0.1.0", minimum: "0.1.0", supported: ["0.1.0"] })]);
  assert.deepEqual((await f.client.versions(never)).supported, ["0.1.0"]);
  assert.equal(f.seen[0]!.url, "https://blabber.example/base/api/versions");
  assert.equal(f.seen[0]!.method, "GET");
  assert.deepEqual(f.seen[0]!.headers, { Accept: "application/json", "X-Blabber-Version": "0.1.0" });
  assert.equal(f.tokenReads, 0);
});

test("the token is read once per request series and again after any failure", async () => {
  const f = fixture([json(200, EMPTY_PULL), json(200, EMPTY_PULL), json(401, { code: "unauthorized", message: "unauthorized" }), json(200, EMPTY_PULL), new TypeError("fetch failed"), json(200, EMPTY_PULL)]);
  await f.client.pull(PULL, never);
  await f.client.pull(PULL, never);
  assert.equal(f.tokenReads, 1, "a series of successes shares one read");
  const rejected = await failureOf(f.client.pull(PULL, never));
  assert.equal(rejected.code, "unauthorized");
  assert.doesNotMatch(`${rejected.message} ${rejected.detail}`, new RegExp(TOKEN));
  f.token = "zzCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCzz";
  await f.client.pull(PULL, never);
  assert.equal(f.tokenReads, 2, "a failure drops the token");
  assert.equal(f.seen[3]!.headers.Authorization, "Bearer zzCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCzz", "the rotated token is used");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "network");
  await f.client.pull(PULL, never);
  assert.equal(f.tokenReads, 3);
});

test("an unusable token fails the call before anything is sent", async () => {
  const f = fixture([json(200, EMPTY_PULL)]);
  f.token = new SettingsError("invalid-credential", "the token file cannot be opened");
  const failed = await failureOf(f.client.pull(PULL, never));
  assert.equal(failed.code, "invalid-credential");
  assert.equal(f.seen.length, 0);
  f.token = TOKEN;
  await f.client.pull(PULL, never);
  assert.equal(f.seen.length, 1);
});

test("a failure response carries the server's code and message, its status and Retry-After", async () => {
  const f = fixture([
    json(429, { code: "rate-limited", message: "20 messages per minute" }, { "Retry-After": "7" }),
    json(404, { code: "not-found", message: "unknown recipient; the room has alice/a" }),
    new Response("<html>Bad Gateway</html>", { status: 502, headers: { "Content-Type": "text/html", "Retry-After": "5" } }),
    new Response("", { status: 401 }),
    new Response("", { status: 403 }),
    new Response("", { status: 429 }),
    json(418, { unexpected: true }),
  ]);
  const limited = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([limited.code, limited.detail, limited.status, limited.retryAfterMs], ["rate-limited", "20 messages per minute", 429, 7_000]);
  assert.equal(limited.message, "rate-limited: 20 messages per minute");
  const missing = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([missing.code, missing.detail, missing.status, missing.retryAfterMs], ["not-found", "unknown recipient; the room has alice/a", 404, null]);
  const gateway = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([gateway.code, gateway.status, gateway.retryAfterMs], ["unavailable", 502, 5_000]);
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "unauthorized");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "forbidden");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "rate-limited");
  assert.equal((await failureOf(f.client.pull(PULL, never))).code, "invalid-response");
});

test("Retry-After is read in whole seconds only", () => {
  assert.equal(retryAfterMs("7"), 7_000);
  assert.equal(retryAfterMs(" 120 "), 120_000);
  assert.equal(retryAfterMs("0"), 0);
  for (const other of [null, "", "soon", "1.5", "-3", "Wed, 26 Nov 2026 14:00:00 GMT", "7, 8"]) assert.equal(retryAfterMs(other), null, String(other));
});

test("a redirect is refused and a success that is not the contract's JSON is an invalid response", async () => {
  const f = fixture([
    new Response(null, { status: 302, headers: { Location: "https://elsewhere.example/api/v1/pull" } }),
    new Response("not json", { status: 200 }),
    json(200, { messages: "none", omitted: 0, next: 41 }),
    json(200, { messages: [], omitted: 0, next: -1 }),
    json(200, { messages: [{ room: "deploy-sync", seq: 42, kind: "Whisper", sender: "alice/a", agent: AGENT, to: [], body: "hi", replyTo: null, createdAt: "t" }], omitted: 0, next: 42 }),
    json(200, { messages: [], omitted: 0 }),
    json(200, { messages: [{ room: "deploy-sync", seq: 42, kind: "Chat", sender: "alice/a", to: [], body: "hi", replyTo: null, createdAt: "t" }], omitted: 0, next: 42 }),
    json(200, { messages: [{ room: "deploy-sync", seq: 42, kind: "Chat", sender: "alice/a", agent: { ...AGENT, model: null }, to: [], body: "hi", replyTo: null, createdAt: "t" }], omitted: 0, next: 42 }),
  ]);
  const redirected = await failureOf(f.client.pull(PULL, never));
  assert.deepEqual([redirected.code, redirected.status], ["redirect-refused", 302]);
  assert.equal(f.seen.length, 1, "the redirect target is never requested");
  for (let index = 0; index < 7; index++) assert.equal((await failureOf(f.client.pull(PULL, never))).code, "invalid-response", `reply ${index}`);
});

test("a response over the size bound is refused", async () => {
  const oversized = "x".repeat(2 * 1024 * 1024 + 1);
  const f = fixture([
    new Response(oversized, { status: 200 }),
    new Response("{}", { status: 200, headers: { "Content-Length": String(8 * 1024 * 1024) } }),
  ]);
  assert.equal((await failureOf(f.client.pull(PULL, never))).detail, "the response exceeds the size limit");
  assert.equal((await failureOf(f.client.pull(PULL, never))).detail, "the response exceeds the size limit");
});

/** The settlement of a call that the test observes while it moves the clock. */
function watch(call: Promise<unknown>): { state: "pending" | "resolved" | "rejected"; error: unknown } {
  const watched: { state: "pending" | "resolved" | "rejected"; error: unknown } = { state: "pending", error: undefined };
  call.then(() => { watched.state = "resolved"; }, (error: unknown) => { watched.state = "rejected"; watched.error = error; });
  return watched;
}

test("a call ends at its deadline and not before: 15 s for a request, the wait plus 10 s for a long poll", async () => {
  const f = fixture(["hang", "hang"]);
  const roster = watch(f.client.roster(new RosterRequest("deploy-sync"), never));
  await settle();
  assert.deepEqual(f.scheduler.pending(), [15_000]);
  await f.scheduler.advance(14_999);
  assert.equal(roster.state, "pending");
  await f.scheduler.advance(1);
  assert.equal(roster.state, "rejected");
  assert.ok(roster.error instanceof BlabberFailure);
  assert.deepEqual([roster.error.code, roster.error.detail], ["network", "no response before the deadline"]);
  assert.equal(f.seen[0]!.signal.aborted, true, "the request itself is cancelled");
  const polled = watch(f.client.pull(PULL, never));
  await settle();
  assert.deepEqual(f.scheduler.pending(), [35_000]);
  await f.scheduler.advance(34_999);
  assert.equal(polled.state, "pending");
  await f.scheduler.advance(1);
  assert.equal(polled.state, "rejected");
  assert.ok(polled.error instanceof BlabberFailure);
  assert.equal(polled.error.code, "network");
});

test("the caller's signal ends a call with the code aborted and cancels the deadline", async () => {
  const f = fixture(["hang", json(200, EMPTY_PULL)]);
  const controller = new AbortController();
  const pending = failureOf(f.client.pull(PULL, controller.signal));
  await settle();
  controller.abort();
  assert.equal((await pending).code, "aborted");
  assert.deepEqual(f.scheduler.pending(), []);
  assert.equal((await failureOf(f.client.pull(PULL, controller.signal))).code, "aborted");
  assert.equal(f.seen.length, 1, "an already aborted signal sends nothing");
});
